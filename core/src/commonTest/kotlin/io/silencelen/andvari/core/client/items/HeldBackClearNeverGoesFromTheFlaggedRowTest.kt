package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.EngineHeldStore
import io.silencelen.andvari.core.app.engine.HeldBackedCache
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.model.Mutation as QueuedChange
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A clear of a conflict flag that the sync queued on its own, planned over the flagged row of an item in a shared vault,
 * held back from the queue after a pull served the item deleted in that row's place: parked with the vault's held copy
 * in the held store at rest, carried there by a server's rule that forbids the offline copy and taken back once a rule
 * allows it again, snapshotted with the vault when the server took it away, or refused while the vault was taken away
 * and kept for a replay.
 *
 * The rule these tests hold the engine to: wherever such a clear waited, it is never sent from the flagged row's
 * revision, and the item stays deleted on the server. Sent from that stale base over the deletion, it brings the item
 * back.
 *
 * Each test plays the scripted server of [ItemCounterRig] (a put over a deletion is answered with the deletion and brings
 * the item back unflagged) against a real item engine on a wire of the test's own, whose item versions route answers
 * only while the test lets it. An opening under a rule that forbids the offline copy is the app's own: its vaults in
 * memory, its holding area in the held store at rest ([HeldBackedCache]), on a platform whose files outlast the process.
 * Every rule line reads the server's rows and the changes the server was sent.
 */
class HeldBackClearNeverGoesFromTheFlaggedRowTest {
    private val g = ItemCounterRig()
    private val x: String = g.r.id()

    /** The platform's files: each at rest, kept across a process end until it is deleted. */
    private val files = Files()

    /** The app, as far as the held store reads it: its files, its device state and its clock. */
    private val app: EngineAppApi = EngineAppApi(
        AppEngine(
            AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(ORIGIN to NoServer(ORIGIN))), MemoryDeviceState(), MemoryDeviceState(), g.r.crypto,
            { g.r.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { false }, contentStores = ContentStores(g.r.crypto, Records()),
        ),
    ).also { it.start() }

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()

        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }

        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /** No server behind the app itself: nothing these tests run calls one. */
    private class NoServer(override val origin: String) : WireClient {
        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
    }

    /** A device's way to the rig's server: every call goes through to it, the item versions route only while it answers. */
    private class Wire(private val server: FakeItemServer) : ItemTransport by server {
        /** While true, the item versions route gives this device no answer: the vault's items do not read. */
        var versionsDown = false

        override suspend fun versions(itemId: String): WireResult<List<ItemVersion>> =
            if (versionsDown) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else server.versions(itemId)
    }

    /** The device: a real item engine over [opening]. A process end opens another cache, on the same wire, keys and server. */
    private inner class Dev(opening: VaultCache) {
        val wire = Wire(g.server)
        var cache: VaultCache = opening
            private set
        var engine: ItemEngine = engineOver(opening)
            private set

        private fun engineOver(c: VaultCache) = ItemEngine(wire, g.r.keys, g.r.gate, c, g.r.userId, g.r.crypto, { g.r.now })

        /** The process ends; the next one opens [next] with an engine of its own. */
        fun processEndsThenOpens(next: VaultCache) {
            cache = next
            engine = engineOver(next)
        }

        /** One sync, minutes after the last; its answer is not judged. */
        fun sync() {
            g.r.now += MINUTES_APART
            runBlocking { engine.sync() }
        }

        fun syncs(n: Int) = repeat(n) { sync() }

        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

        /** The row this device holds of [itemId], as stored. */
        fun held(itemId: String): SyncItem? = engine.envelopes().firstOrNull { it.itemId == itemId }
    }

    // ==== the scenes ====

    /**
     * Under a rule that forbids the offline copy, the shared vault does not read (its key withdrawn): a pull serves the
     * item deleted in place of the flagged row while the clear waits, and the opening keeps that row aside, in memory. The
     * vault departs for a reason the device verified, so the clear is parked with its held copy in the held store at rest.
     * The process ends, and the next opening is in memory again. The vault comes back with access, its key and its items
     * read.
     */
    @Test
    fun aClearParkedInTheHeldStoreIsNeverSentFromTheFlaggedRowAfterTheProcessEnds() {
        val d = Dev(heldBacked())
        firstPull(d, withShared = true)
        val flagged = clearWaits(d)
        deletedOverTheFlaggedRow(d, flagged)
        sharedDeparts(d)
        assertTrue(heldStoreParks(flagged), "rig: the clear is parked in the held store at rest: ${heldStoreLine()}")
        assertEquals(listOf(PARKED_WITH_SHARED), whereTheClearIs(d, flagged), "rig: the clear left the queue for the vault's held copy")
        d.processEndsThenOpens(heldBacked())
        firstPull(d, withShared = false)
        assertTrue(heldStoreParks(flagged), "rig: the held store still parks the clear after the process ended: ${heldStoreLine()}")
        sharedServedAgain(d)
        d.syncs(QUIET)

        assertEquals(
            emptyList<String>(), fromFlagged(flagged),
            "the clear parked across the process end was sent from the flagged row's revision ${flagged.rev}; ${rowsLine()}",
        )
        assertTrue(g.server.itemRows.getValue(x).deleted, "the item stays deleted on the server; seen: ${rowsLine()}")
    }

    /**
     * A copy at rest keeps the flagged row aside and parks the clear with the vault's held copy, as above. A server's rule
     * then forbids the offline copy: its removal carries the copy's held copies to the held store, and the copy is
     * deleted. A rule allows the copy again: a new copy at rest takes the held copies back. The vault comes back with
     * access and its items read.
     */
    @Test
    fun aClearCarriedToTheHeldStoreAndTakenBackIsNeverSentFromTheFlaggedRow() {
        val first = files.open(FIRST_COPY, g.r.userId)
        val d = Dev(first)
        firstPull(d, withShared = true)
        val flagged = clearWaits(d)
        deletedOverTheFlaggedRow(d, flagged)
        sharedDeparts(d)
        assertEquals(listOf(PARKED_WITH_SHARED), whereTheClearIs(d, flagged), "rig: the copy at rest parks the clear with the vault's held copy")
        assertTrue(flagged.rev in keptRows(d), "rig: the copy at rest keeps the flagged row aside: ${keptRows(d)}")
        assertTrue(EngineHeldStore.carry(app, ORIGIN, g.r.userId, first), "rig: the rule's removal carried the copy's held copies to a store that lasts")
        assertTrue(heldStoreParks(flagged), "rig: the held store parks the clear: ${heldStoreLine()}")
        assertTrue(files.delete(FIRST_COPY) && FIRST_COPY !in files.caches, "rig: the copy at rest is deleted")
        val second = files.open(SECOND_COPY, g.r.userId)
        EngineHeldStore.takeBack(app, ORIGIN, g.r.userId, second)
        assertFalse(EngineHeldStore.kept(app, ORIGIN, g.r.userId), "rig: the held store went once the new copy took its held copies back")
        d.processEndsThenOpens(second)
        firstPull(d, withShared = false)
        assertEquals(listOf(PARKED_WITH_SHARED), whereTheClearIs(d, flagged), "rig: the new copy at rest parks the clear it took back")
        sharedServedAgain(d)
        d.syncs(QUIET)

        assertEquals(
            emptyList<String>(), fromFlagged(flagged),
            "the clear carried to the held store and taken back was sent from the flagged row's revision ${flagged.rev}; ${rowsLine()}",
        )
        assertTrue(g.server.itemRows.getValue(x).deleted, "the item stays deleted on the server; seen: ${rowsLine()}")
    }

    /**
     * Under a rule that forbids the offline copy, while the clear waits, the server takes the vault away with no reason the
     * device verifies: the opening keeps it in place, and the held store snapshots it with the clear. The vault then does
     * not read (its key withdrawn) when a pull serves the item deleted in place of the flagged row: the row is kept aside
     * and the clear still waits. The vault reads again: the drain's settle takes the clear, the sync's own, out of the
     * queue, never sent. The process ends while the vault is still taken away, and the next opening is served it again.
     */
    @Test
    fun aClearTheSettleDroppedNeverComesBackFromTheSnapshotOfAVaultTakenAway() {
        val live = InMemoryVaultCache()
        val opening = heldBacked(live)
        val d = Dev(opening)
        firstPull(d, withShared = true)
        val flagged = clearWaits(d)
        sharedTakenAway(d)
        assertTrue(opening.parkedInPlace().any { isClear(it, flagged) }, "rig: the held store snapshotted the clear with the vault taken away: ${heldStoreLine()}")
        val entry = deletedOverTheFlaggedRow(d, flagged)
        g.r.keys.open[g.shared] = entry
        d.wire.versionsDown = false
        d.sync()
        assertEquals(emptyList<String>(), whereTheClearIs(d, flagged), "rig: the drain's settle took the clear out of the queue once the items read")
        assertEquals(emptyList<String>(), fromFlagged(flagged), "rig: the settle dropped the clear; it was never sent")
        assertEquals("1", live.clientState(ItemStore.TAKEN_AWAY_PREFIX + g.shared), "rig: the vault is still taken away when the process ends")
        d.processEndsThenOpens(heldBacked())
        firstPull(d, withShared = false)
        sharedServedAgain(d)

        assertEquals(emptyList<String>(), whereTheClearIs(d, flagged), "the clear the settle dropped came back when the vault was served again; ${heldStoreLine()}")
        d.syncs(QUIET)
        assertEquals(
            emptyList<String>(), fromFlagged(flagged),
            "the clear the settle dropped was sent from the flagged row's revision ${flagged.rev}; ${rowsLine()}",
        )
        assertTrue(g.server.itemRows.getValue(x).deleted, "the item stays deleted on the server; seen: ${rowsLine()}")
    }

    /**
     * The clear waits while the item's versions cannot be read. The server takes the vault away with no reason the device
     * verifies and refuses every change into it; the versions read again, so the next sync sends the clear, denied and kept for a
     * verdict, while the same sync's pull keeps the vault in place, taken away. A peer deletes the item. The vault is served
     * again with the deletion.
     */
    @Test
    fun aDeniedClearKeptWhileTheVaultWasTakenAwayIsNeverSentOverAPeersDeletion() {
        val d = Dev(g.a.cache)
        val flagged = clearWaits(d)
        d.wire.versionsDown = false
        sharedTakenAway(d)
        assertEquals(1, fromFlagged(flagged).size, "rig: the clear was sent once from the flagged row's revision: ${fromFlagged(flagged)}")
        assertEquals(flagged.rev, g.server.itemRows.getValue(x).rev, "rig: the server denied it and still holds the flagged row: ${rowsLine()}")
        assertEquals(listOf(KEPT_AFTER_DENIAL), whereTheClearIs(d, flagged), "rig: the denied clear is kept out of the queue for a verdict")
        val sentBefore = sentSoFar()
        g.peerDeletes(x)
        assertTrue(g.server.itemRows.getValue(x).deleted, "rig: a peer deleted the item on the server: ${rowsLine()}")
        sharedServedAgain(d, items = listOf(g.server.itemRows.getValue(x)))
        d.syncs(QUIET)

        assertEquals(
            emptyList<String>(), fromFlagged(flagged, since = sentBefore),
            "the denied clear was sent again from the flagged row's revision ${flagged.rev} after the vault was served again; ${rowsLine()}",
        )
        assertTrue(g.server.itemRows.getValue(x).deleted, "the item stays deleted on the server, as the peer left it; seen: ${rowsLine()}")
    }

    // ==== the stage ====

    /** A new opening over [live] (memory) under a rule that forbids the offline copy: its holding area is the held store. */
    private fun heldBacked(live: VaultCache = InMemoryVaultCache()) = HeldBackedCache(app, ORIGIN, g.r.userId, live)

    /** The first pull of a new opening: the whole list, the shared vault in it or not. */
    private fun firstPull(d: Dev, withShared: Boolean) {
        val vaults = if (withShared) listOf(g.personalRow(), g.sharedRow()) else listOf(g.personalRow())
        val grants = if (withShared) listOf(g.r.personalGrant, g.r.grantRow(g.shared, "writer")) else listOf(g.r.personalGrant)
        val items = if (withShared) g.server.itemRows.values.toList() else emptyList()
        g.server.queue.add(g.r.response(g.server.rev, full = true, vaults = vaults, grants = grants, items = items))
        d.sync()
        assertTrue(g.server.queue.isEmpty(), "rig: the opening's first pull took the whole list")
    }

    /**
     * The device holds version 5 of the item (written by a co-writer at counter 2, then 5). The server writes its archived
     * version 2 back as the live row with the conflict flag, and the device pulls it while the item's versions cannot be
     * read: the copy of version 5 lands, and the sync's own clear of the flag waits in the device's queue, planned over the
     * flagged row. Answers that row.
     */
    private fun clearWaits(d: Dev): SyncItem {
        g.peerWrites(x, itemAt(2), 2)
        d.sync()
        g.peerWrites(x, itemAt(5), 5)
        d.sync()
        assertEquals(passwordAt(5), d.password(x), "rig: the device holds the item at counter 5")
        val flagged = g.replay(x, 2, conflict = true)
        d.wire.versionsDown = true
        d.syncs(SETTLE)
        assertEquals(listOf(passwordAt(5)), copies(), "rig: the copy of version 5 is on the server: ${rowsLine()}")
        assertEquals(flagged.rev, g.server.itemRows.getValue(x).rev, "rig: the server still holds the flagged row: the clear waits")
        val clears = d.cache.pending().filter { it.itemId == x && it.op == MutationOp.PUT }
        assertEquals(listOf(flagged.rev), clears.map { it.baseItemRev }, "rig: the sync's own clear waits in the device's queue, planned over the flagged row")
        return flagged
    }

    /**
     * The vault's key withdrawn from the device (its entry taken out of the keys the rig offers), so the vault does not read
     * here; a co-writer deletes the item, and the device's next pull serves the deletion in place of the flagged row, the
     * item's versions unread too. Answers the withdrawn entry; the key stays withdrawn.
     */
    private fun deletedOverTheFlaggedRow(d: Dev, flagged: SyncItem): FakeKeys.Entry {
        val entry = g.r.keys.open.remove(g.shared) ?: throw AssertionError("rig: the vault's key is offered")
        g.peerDeletes(x)
        d.sync()
        assertTrue(g.server.itemRows.getValue(x).deleted, "rig: the server holds the item deleted: ${rowsLine()}")
        assertEquals(null, d.held(x), "rig: the device's pull took the deletion")
        assertEquals(listOf(QUEUED), whereTheClearIs(d, flagged), "rig: the clear still waits in the device's queue")
        assertTrue(flagged.rev in keptRows(d), "rig: the device keeps the flagged row aside, as replaced: ${keptRows(d)}")
        assertEquals(emptyList<String>(), fromFlagged(flagged), "rig: nothing was sent from the flagged row's revision while the clear waited")
        return entry
    }

    /** The shared vault departs for a reason the trust engine verified (its owner removed this account). */
    private fun sharedDeparts(d: Dev) {
        g.r.keys.depart(g.shared, VaultDeparture.REMOVED)
        d.sync()
    }

    /**
     * The server takes the shared vault away from the device with no reason the device verifies, and refuses every change
     * into it from now on: the device keeps it in place, taken away.
     */
    private fun sharedTakenAway(d: Dev) {
        g.server.denyVaults += g.shared
        g.r.keys.onServed = { g.r.keys.open[g.shared]?.standing = VaultStanding.WITHHELD }
        g.server.queue.add(g.r.response(g.server.rev, removed = listOf(g.shared)))
        d.sync()
        g.r.keys.onServed = null
        assertTrue(g.server.queue.isEmpty(), "rig: the device's pull took the answer that takes the shared vault away")
        assertEquals("1", d.cache.clientState(ItemStore.TAKEN_AWAY_PREFIX + g.shared), "rig: the device keeps the shared vault in place, taken away")
    }

    /**
     * The shared vault is served to the device again with its grant, and [items] beside it: the account's access verified
     * again, changes into it taken again, its items read.
     */
    private fun sharedServedAgain(d: Dev, items: List<SyncItem> = emptyList()) {
        g.r.keys.put(g.shared, g.r.sharedKey, "writer", VaultStanding.VERIFIED, HEAD)
        g.server.denyVaults -= g.shared
        d.wire.versionsDown = false
        g.server.queue.add(g.r.response(g.server.rev, vaults = listOf(g.sharedRow()), grants = listOf(g.r.grantRow(g.shared, "writer")), items = items))
        d.sync()
        assertTrue(g.server.queue.isEmpty(), "rig: the device's pull took the answer that serves the shared vault again")
    }

    // ==== what is read ====

    /** [m] is the sync's own clear of the item's flag, planned over [flagged]. */
    private fun isClear(m: QueuedChange, flagged: SyncItem): Boolean = m.itemId == x && m.op == MutationOp.PUT && m.baseItemRev == flagged.rev

    /** Where the device still holds the clear back: in its queue, kept after a denial, or parked with a held copy it shows. */
    private fun whereTheClearIs(d: Dev, flagged: SyncItem): List<String> =
        d.cache.pending().filter { isClear(it, flagged) }.map { QUEUED } +
            d.cache.stagedDenied().filter { isClear(it, flagged) }.map { KEPT_AFTER_DENIAL } +
            d.cache.heldVaults().filter { h -> h.parked.any { isClear(it, flagged) } }.map { "parked with the held copy of ${vaultName(it.vault.vaultId)}" }

    /** The held store at rest parks the clear with one of its held copies. */
    private fun heldStoreParks(flagged: SyncItem): Boolean = EngineHeldStore.parked(app, ORIGIN, g.r.userId).any { isClear(it, flagged) }

    private fun heldStoreLine(): String =
        "the held store: " + EngineHeldStore.records(app, ORIGIN, g.r.userId).joinToString(prefix = "[", postfix = "]") { "${vaultName(it.vault.vaultId)} with ${it.parked.size} parked" }

    /** The revisions of the item's rows the device keeps aside as replaced flagged rows. */
    private fun keptRows(d: Dev): List<Long> = d.cache.itemsReplacedFlagged().filter { it.itemId == x }.map { it.rev }

    private fun vaultName(id: String): String = if (id == g.shared) "the shared vault" else id

    /** Every put of the item the server was sent from the flagged row's revision, past the first [since] changes sent. */
    private fun fromFlagged(flagged: SyncItem, since: Int = 0): List<String> =
        g.server.pushes.flatten().drop(since).filter { it.itemId == x && it.op == MutationOp.PUT && it.baseItemRev == flagged.rev }
            .map { "a put from rev ${it.baseItemRev}, ${passwordOfPut(it)}" }

    private fun sentSoFar(): Int = g.server.pushes.flatten().size

    private fun passwordOfRow(row: SyncItem): String? = runCatching { g.openRow(row).login?.password }.getOrNull()

    private fun passwordOfPut(m: Mutation): String? = runCatching { g.openPut(m).login?.password }.getOrNull()

    /** The live rows of the vault other than the item, each as the password it opens to: its conflict copies. */
    private fun copies(): List<String?> = g.copiesOf(x).map { passwordOfRow(it) }

    private fun rowLine(row: SyncItem? = g.server.itemRows[x]): String = when {
        row == null -> "no row"
        row.deleted -> "a deletion at rev ${row.rev}"
        else -> "a live row at rev ${row.rev}${if (row.conflict) ", flagged" else ""}, ${passwordOfRow(row)}"
    }

    private fun rowsLine(): String = "the item on the server: ${rowLine()}; copies: ${copies()}"

    private companion object {
        const val ORIGIN = "https://h.example"
        const val FIRST_COPY = "copy-at-rest-1"
        const val SECOND_COPY = "copy-at-rest-2"

        const val QUEUED = "queued"
        const val KEPT_AFTER_DENIAL = "kept after a denial"
        const val PARKED_WITH_SHARED = "parked with the held copy of the shared vault"

        /** The shared vault's log head as the rig's trust stand-in verified it. */
        val HEAD = LogHeadStamp(3, "ab".repeat(32))

        /** Syncs that set a scene up: enough for a copy and its pull, with room. */
        const val SETTLE = 3

        /** Syncs after the event: enough for a clear sent and its pull, with room. */
        const val QUIET = 4

        /** The time between two syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L
    }

    // ==== a person's edit, parked with the snapshot of a vault taken away ====

    /**
     * The person saves an edit of the item as the server takes the vault away with no reason the device verifies: the held
     * store parks the edit with the vault's snapshot. A co-writer deletes the item, and the deletion is served while the
     * vault is kept in place. The process ends while the vault is still taken away, and the next opening is served it again:
     * the snapshot is put back. On the live road a put of the person's own stays in the queue when its item is served
     * deleted, it is sent, and the server's answer brings the item back with it and makes no copy; the person is told once,
     * in one notice for the vault that names the item. The parked edit fares the same: never dropped, never skipped unsaid.
     */
    @Test
    fun aPersonsEditParkedWithAVaultTakenAwayStandsOverADeletionServedMeanwhileAndIsSaidAsOnTheLiveRoad() {
        val mine = "mine"
        val live = InMemoryVaultCache()
        val opening = heldBacked(live)
        val d = Dev(opening)
        firstPull(d, withShared = true)
        g.peerWrites(x, withPassword("theirs"), 2)
        d.sync()
        assertEquals("theirs", d.password(x), "rig: the device holds the co-writer's version of the item")
        val edit = editParkedAsTheVaultIsTakenAway(d, opening, mine)
        g.peerDeletes(x)
        d.sync()
        assertTrue(g.server.itemRows.getValue(x).deleted, "rig: the server holds the item deleted: ${rowsLine()}")
        assertEquals(null, d.held(x), "rig: the device's pull took the deletion")
        assertEquals(
            "1", live.clientState(ItemStore.TAKEN_AWAY_PREFIX + g.shared),
            "rig: the deletion was served while the vault was kept in place, taken away; the edit is ${whereTheEditIs(d, edit)}",
        )
        d.processEndsThenOpens(heldBacked())
        val since = sentSoFar()
        assertEquals(
            listOf(parkedAtRest), whereTheEditIs(d, edit),
            "rig: the process ended with the edit parked in the held store at rest, and none of it in the next opening",
        )
        firstPull(d, withShared = false)
        sharedServedAgain(d)
        assertTrue(
            d.engine.notices().any { it.vaultId == g.shared && it.kind == ItemNotice.RESTORED },
            "rig: the reinstate ran when the vault was served again; notices seen: ${noticesLine(d)}; the edit is ${whereTheEditIs(d, edit)}",
        )
        d.syncs(QUIET)

        assertEquals(
            listOf<Any?>(mine, mine, emptyList<String?>()), listOf<Any?>(passwordOfRow(g.server.itemRows.getValue(x)), d.password(x), copies()),
            "the person's edit does not stand where a put over a deletion stands on the live road: on the item's own row, on the server " +
                "and on this device, with no copy (the server's row, this device's password, the copies); seen: ${rowsLine()}",
        )
        assertEquals(
            listOf("${ItemNotice.ITEM_BROUGHT_BACK}, the shared vault, 1, ${withPassword(mine).name}"), toldOfChanges(d),
            "the person is not told as the live road tells a put over a deletion: once, in one notice for the vault that counts " +
                "it and names the item, and nothing said refused; notices seen: ${noticesLine(d)}",
        )
        val where = whereTheEditIs(d, edit)
        assertTrue(
            g.server.pushes.flatten().drop(since).any { it.itemId == x && it.op == MutationOp.PUT && passwordOfPut(it) == mine },
            "the person's edit was never sent once the vault was served again, as the live road sends a put over a deletion: " +
                (if (where.isEmpty()) "held nowhere here, dropped" else "skipped, ${where.joinToString()}") + "; notices seen: ${noticesLine(d)}",
        )
    }

    /** How [whereTheEditIs] names the held store at rest. */
    private val parkedAtRest = "parked in the held store at rest"

    /** The item as [itemAt] makes it, with [password] as its password. */
    private fun withPassword(password: String) = itemAt(2).let { it.copy(login = it.login?.copy(password = password)) }

    /**
     * The person saves [password] into the item while the server takes the vault away with no reason the device verifies and
     * refuses every change into it (no save goes into a vault already taken away: it is not writable then). The save's own
     * sync sends the put, refused, and its pull keeps the vault in place, taken away, so the held store snapshots the put
     * with the vault. Answers the put it parked.
     */
    private fun editParkedAsTheVaultIsTakenAway(d: Dev, opening: HeldBackedCache, password: String): QueuedChange {
        g.server.denyVaults += g.shared
        g.r.keys.onServed = { g.r.keys.open[g.shared]?.standing = VaultStanding.WITHHELD }
        g.server.queue.add(g.r.response(g.server.rev, removed = listOf(g.shared)))
        g.r.now += MINUTES_APART
        val saved = runBlocking { d.engine.save(x, withPassword(password), g.shared) }
        g.r.keys.onServed = null
        assertTrue(g.server.queue.isEmpty(), "rig: the save's own sync took the answer that takes the vault away; the save answered $saved")
        assertEquals("1", d.cache.clientState(ItemStore.TAKEN_AWAY_PREFIX + g.shared), "rig: the device keeps the vault in place, taken away")
        val parked = opening.parkedInPlace().filter { it.itemId == x && it.op == MutationOp.PUT }
        assertEquals(
            1, parked.size,
            "rig: the edit was parked with the snapshot of the vault taken away; ${heldStoreLine()}; the device's queue holds " +
                "${d.cache.pending().count { it.itemId == x }} change(s) of the item; the save answered $saved",
        )
        return parked.single()
    }

    /** Where the device holds [edit] back: in its queue, kept after a denial, or parked in the held store at rest. */
    private fun whereTheEditIs(d: Dev, edit: QueuedChange): List<String> =
        d.cache.pending().filter { it.mutationId == edit.mutationId }.map { QUEUED } +
            d.cache.stagedDenied().filter { it.mutationId == edit.mutationId }.map { KEPT_AFTER_DENIAL } +
            EngineHeldStore.parked(app, ORIGIN, g.r.userId).filter { it.mutationId == edit.mutationId }.map { parkedAtRest }

    /** What the person is told of the fate of a change of theirs: it brought an item back, or it was refused. */
    private fun toldOfChanges(d: Dev): List<String> =
        d.engine.notices().filter { it.kind == ItemNotice.ITEM_BROUGHT_BACK || it.kind == ItemNotice.WRITE_DENIED || it.kind == ItemNotice.REPLAY_DENIED }
            .map { noticeLine(it) }

    private fun noticeLine(n: ItemNotice): String = listOfNotNull(n.kind, vaultName(n.vaultId), n.count?.toString(), n.itemName).joinToString(", ")

    private fun noticesLine(d: Dev): String = d.engine.notices().joinToString(prefix = "[", postfix = "]") { noticeLine(it) }
}
