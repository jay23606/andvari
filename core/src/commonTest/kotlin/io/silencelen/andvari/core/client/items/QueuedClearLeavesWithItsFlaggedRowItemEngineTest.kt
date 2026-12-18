package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.engine.EngineVault
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A clear of a conflict flag that the sync queued on its own, planned over the flagged row this device held, waits in the
 * queue because the item's versions cannot be read; meanwhile a pull serves another row of the item in place of that
 * flagged row. On the item engine (the engine of the desktop and Android apps and the command line).
 *
 * The rule these tests hold the engine to: a pull that replaces the flagged row a waiting clear of the sync's own was
 * planned over takes that clear out of the queue, in the pull's transaction, whether a live row of the item, flagged or
 * not, is served at another revision or the item is served deleted. The clear is known by its content and its revision,
 * never by its change id. Sent from its stale base, it would go over whatever replaced the flagged row: a deletion made
 * elsewhere since, another writer's clear of the same content, or a newer edit this device already pulled.
 *
 * Each test plays a scripted server that grades as the real one does ([FakeItemServer]: one server-wide revision count;
 * a put at a stale base is kept and flagged, the displaced row handed back; a put over a deletion is answered with the
 * deletion and brings the item back unflagged), against a real engine on a wire of the test's own ([Wire]). Every
 * assertion reads the server's rows, the changes the server was sent, or the device's notices.
 */
class QueuedClearLeavesWithItsFlaggedRowItemEngineTest {
    private val g = ItemCounterRig()
    private val x: String = g.r.id()

    /** The rig's first device, on a wire of its own. */
    private val a = Dev(g.a.cache)

    /** A device's way to the rig's server: every call goes through to it, the item versions route only while it answers. */
    private class Wire(private val server: FakeItemServer) : ItemTransport by server {
        /** While true, the item versions route gives this device no answer. */
        var versionsDown = false

        override suspend fun versions(itemId: String): WireResult<List<ItemVersion>> =
            if (versionsDown) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else server.versions(itemId)
    }

    /** One device of the account: a real item engine over [cache], on a wire of its own. */
    private inner class Dev(val cache: VaultCache) {
        val wire = Wire(g.server)
        val engine = ItemEngine(wire, g.r.keys, g.r.gate, cache, g.r.userId, g.r.crypto, { g.r.now })

        /** One sync, minutes after the last; its answer is not judged. */
        fun sync() {
            g.r.now += MINUTES_APART
            runBlocking { engine.sync() }
        }

        fun syncs(n: Int) = repeat(n) { sync() }

        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

        fun lists(itemId: String): Boolean = engine.items().any { it.itemId == itemId }

        /** The row this device holds of [itemId], as stored. */
        fun held(itemId: String): SyncItem? = engine.envelopes().firstOrNull { it.itemId == itemId }

        fun said(): List<String> = DeleteDuringSyncSeam.said(engine)
    }

    // ==== the scene ====

    /**
     * The device holds version 5 of the item (written by a co-writer at counter 2, then 5). The server writes its archived
     * version 2 back as the live row with the conflict flag, and the device pulls it while the item's versions cannot be
     * read: the copy of version 5 lands, and the sync's own clear of the flag waits in the device's queue, planned over the
     * flagged row. Answers that row.
     */
    private fun clearWaits(): SyncItem {
        g.peerWrites(x, itemAt(2), 2)
        a.sync()
        g.peerWrites(x, itemAt(5), 5)
        a.sync()
        assertEquals(passwordAt(5), a.password(x), "rig: the device holds the item at counter 5")
        val flagged = g.replay(x, 2, conflict = true)
        a.wire.versionsDown = true
        a.syncs(SETTLE)
        assertEquals(listOf(passwordAt(5)), copies(), "rig: the copy of version 5 is on the server: ${rowsLine()}")
        assertEquals(flagged.rev, g.server.itemRows.getValue(x).rev, "rig: the server still holds the flagged row: the clear waits")
        val clears = a.cache.pending().filter { it.itemId == x && it.op == MutationOp.PUT }
        assertEquals(listOf(flagged.rev), clears.map { it.baseItemRev }, "rig: the sync's own clear waits in the device's queue, planned over the flagged row")
        return flagged
    }

    /** The device's next pull serves [row] in place of the flagged row, while the item's versions still cannot be read. */
    private fun pulledInPlace(row: SyncItem) {
        a.sync()
        assertEquals(row.rev, a.held(x)?.rev, "rig: the device's pull took the row served in place of the flagged one")
    }

    // ==== what is read ====

    private fun passwordOfRow(row: SyncItem): String? = runCatching { g.openRow(row).login?.password }.getOrNull()

    private fun passwordOfPut(m: Mutation): String? = runCatching { g.openPut(m).login?.password }.getOrNull()

    /** The live rows of the vault other than the item, each as the password it opens to: its conflict copies. */
    private fun copies(): List<String?> = g.copiesOf(x).map { passwordOfRow(it) }

    private fun rowLine(row: SyncItem? = g.server.itemRows[x]): String = when {
        row == null -> "no row"
        row.deleted -> "a deletion at rev ${row.rev}"
        else -> "a live row at rev ${row.rev}${if (row.conflict) ", flagged" else ""}, ${passwordOfRow(row)}"
    }

    private fun rowsLine(): String = "the item: ${rowLine()}; copies: ${copies()}"

    private fun sentSoFar(): Int = g.server.pushes.flatten().size

    /** The puts of the item the server was sent from index [from] of every change it was sent on. */
    private fun putsOfTheItemSince(from: Int): List<Mutation> =
        g.server.pushes.flatten().drop(from).filter { it.itemId == x && it.op == MutationOp.PUT }

    // ==== a pull replaces the flagged row the waiting clear was planned over ====

    /**
     * PROVES: a pull that serves a peer's edit (version 7) in place of the flagged row takes the waiting clear out of the
     * queue. The item is then deleted elsewhere, and the item's versions can be read again. The item stays deleted on the
     * server and out of the device's list, no clear of the item reaches the server, and the only line said is the
     * older-won line, once: nothing says the item was brought back.
     *
     * RED TODAY: without the drop on the pull's road for a live row (applyPull), the clear stays in the queue; only a
     * served deletion takes it out (applyPull, dropOwnClears). Its base row no longer flagged, sealQueuedAboveArchived no
     * longer holds it, and the next drain sends it from the flagged row's revision, over the deletion. ownClearOver no
     * longer knows it as this device's own, so the answer is said as an item brought back (settleBatch,
     * noteBroughtBack) and nothing deletes the item again. "The item stays deleted on the server" fails.
     *
     * GREEN WITH: the pull that serves the edit at another revision takes the clear out with the flagged row it was
     * planned over, in the pull's transaction (applyPull, dropOwnClears), so no clear is left to go over the deletion.
     */
    @Test
    fun aWaitingClearWhoseFlaggedRowAPeersEditReplaced_thenADeletionElsewhere_theItemStaysDeleted_noClearGoes_nothingSaid() {
        clearWaits()
        val from = sentSoFar()
        pulledInPlace(g.peerWrites(x, itemAt(7), 7))
        g.peerDeletes(x)
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "a peer's edit pulled in place of the flagged row, then a deletion made elsewhere"
        val row = g.server.itemRows.getValue(x)
        assertTrue(row.deleted, "the item stays deleted on the server ($why); the server holds ${rowLine(row)}")
        assertFalse(a.lists(x), "the item stays out of the device's list ($why)")
        assertEquals(emptyList(), putsOfTheItemSince(from).map { passwordOfPut(it) }, "no clear of the item is sent ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else: nothing says the item was brought back ($why)")
    }

    /**
     * PROVES: a pull that serves another writer's clear of the same flag (the flagged row's document, sealed at a new
     * counter, without the flag) in place of the flagged row takes the waiting clear out of the queue. Once the item's
     * versions can be read again, no conflict copy is made (the vault's copies stay exactly [version 5]), and the item
     * holds that content, unflagged, on the server and here.
     *
     * RED TODAY: the clear goes from the flagged row's revision, since sealQueuedAboveArchived no longer holds it, and is
     * answered with a conflict that displaced the other writer's clear. ownClearOver no longer knows it as this device's
     * own, so the displaced version takes the copy road (settleBatch, materializeConflictFromServerItem) and a copy of
     * the same older text is made. "No conflict copy is made" fails.
     *
     * GREEN WITH: the pull that serves the other writer's clear at another revision takes this device's clear out with
     * the flagged row it was planned over, in the pull's transaction (applyPull, dropOwnClears), so nothing is sent and
     * nothing is copied.
     */
    @Test
    fun aWaitingClearWhoseFlaggedRowAnotherWritersClearReplaced_makesNoCopy_theItemHoldsThatContentUnflagged() {
        clearWaits()
        pulledInPlace(g.peerWrites(x, itemAt(2), 6))
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "another writer's clear of the same content pulled in place of the flagged row"
        assertEquals(listOf(passwordAt(5)), copies(), "no conflict copy is made: the vault's copies stay exactly [version 5] ($why): ${rowsLine()}")
        val row = g.server.itemRows.getValue(x)
        assertEquals(passwordAt(2), passwordOfRow(row), "the item holds that content on the server ($why): ${rowLine(row)}")
        assertFalse(row.conflict, "the item is unflagged on the server ($why)")
        assertEquals(passwordAt(2), a.password(x), "the item holds that content here ($why)")
        assertEquals(false, a.held(x)?.conflict, "the item is unflagged here ($why)")
    }

    /**
     * PROVES: a pull that serves a peer's real edit (version 7) in place of the flagged row takes the waiting clear out of
     * the queue. Once the item's versions can be read again, the item holds the edit on the server and here; nothing
     * reverts (no write goes over the edit on the server); and no copy is made, of the older text or of the edit (the
     * vault's copies stay exactly [version 5]).
     *
     * RED TODAY: the clear goes from the flagged row's revision, since sealQueuedAboveArchived no longer holds it, and is
     * answered with a conflict: the server keeps the clear's older text and hands back the edit as the displaced
     * version. ownClearOver no longer knows the clear as this device's own, so the edit takes the copy road (settleBatch,
     * materializeConflictFromServerItem) and the item reverts to version 2. "The item holds the peer's edit on the
     * server" fails.
     *
     * GREEN WITH: the pull that serves the edit at another revision takes the clear out with the flagged row it was
     * planned over, in the pull's transaction (applyPull, dropOwnClears), so nothing goes over the edit.
     */
    @Test
    fun aWaitingClearWhoseFlaggedRowAPeersEditReplaced_theEditStands_nothingReverts_noCopyOfTheOlderText() {
        clearWaits()
        val edit = g.peerWrites(x, itemAt(7), 7)
        pulledInPlace(edit)
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "a peer's edit pulled in place of the flagged row"
        val row = g.server.itemRows.getValue(x)
        assertEquals(passwordAt(7), passwordOfRow(row), "the item holds the peer's edit on the server ($why): ${rowLine(row)}")
        assertEquals(edit.rev, row.rev, "nothing reverts: no write goes over the edit on the server ($why)")
        assertEquals(passwordAt(7), a.password(x), "the item holds the peer's edit here ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "no copy of the older text, nor of the edit: the vault's copies stay exactly [version 5] ($why)")
    }

    /**
     * PROVES, a control: the clear waits, then the item's versions can be read again while the device still holds the
     * flagged row the clear was planned over. The clear goes, once, from the flagged row's revision: the item ends
     * unflagged, holding the flagged row's document (version 2, the older version that won), the vault's copies are
     * exactly [version 5], and the older-won line is said once, with nothing else.
     *
     * TODAY: green (sealQueuedAboveArchived holds the clear while its flagged base row is held, and lets it go once the
     * versions are read).
     *
     * GREEN WITH: green: no pull serves another row of the item while the clear waits, so the drop on the pull's
     * road for a live row (applyPull, dropOwnClears) leaves it in the queue.
     */
    @Test
    fun control_aWaitingClearWhoseFlaggedRowIsStillHeld_goesOnce_whenTheVersionsCanBeReadAgain() {
        val flagged = clearWaits()
        val from = sentSoFar()
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "the flagged row still held when the item's versions can be read again"
        assertEquals(listOf(flagged.rev), putsOfTheItemSince(from).map { it.baseItemRev }, "the clear goes, once, from the flagged row's revision ($why)")
        val row = g.server.itemRows.getValue(x)
        assertFalse(row.conflict, "the item ends unflagged ($why): ${rowLine(row)}")
        assertEquals(passwordAt(2), passwordOfRow(row), "the item holds the flagged row's document ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies are exactly [version 5] ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else ($why)")
    }

    // ==== the vault does not read when another row or a deletion is served in place of the flagged row ====

    /** The password the person types over the flagged row in the controls below. */
    private val personsPassword = "the person's own password"

    /**
     * The vault's key withdrawn from the device: its entry taken out of the keys the rig offers ([FakeKeys.open]), so the
     * vault neither reads here nor takes a send. Answers the entry, for [keyBack].
     */
    private fun keyWithdrawn(): FakeKeys.Entry = g.r.keys.open.remove(g.shared) ?: throw AssertionError("rig: the vault's key is offered")

    /** The vault's key offered again, as it was before [keyWithdrawn]. */
    private fun keyBack(entry: FakeKeys.Entry) {
        g.r.keys.open[g.shared] = entry
    }

    /**
     * The device's next pull, while the vault does not read and the item's versions cannot be read, serves [row] in place
     * of [flagged]: the row cannot be judged here, so it is parked, and the device still holds the flagged row.
     */
    private fun parkedInPlace(row: SyncItem, flagged: SyncItem) {
        a.sync()
        assertEquals(row.rev, a.cache.itemUnjudged(x)?.rev, "rig: the device's pull parked the row served in place of the flagged one")
        assertEquals(flagged.rev, a.held(x)?.rev, "rig: the device still holds the flagged row")
    }

    /** The device's next pull, while the vault does not read and the item's versions cannot be read, serves the item deleted. */
    private fun deletedInPlace() {
        a.sync()
        assertEquals(null, a.held(x), "rig: the device's pull took the deletion")
    }

    /**
     * The person changes the item's password over [flagged], the flagged row the device holds, while the clear waits: the
     * clear folds into the person's put, which waits in the queue as the clear did (the item's versions cannot be read).
     */
    private fun personChanges(flagged: SyncItem) {
        val doc = a.engine.open(x)?.doc ?: throw AssertionError("rig: the device shows the item")
        runBlocking { a.engine.save(x, doc.copy(login = doc.login?.copy(password = personsPassword)), g.shared) }
        val waiting = a.cache.pending().filter { it.itemId == x }
        assertEquals(listOf(flagged.rev), waiting.map { it.baseItemRev }, "rig: one change of the item waits, made over the flagged row")
        assertEquals(personsPassword, a.password(x), "rig: the device shows the person's change")
    }

    /**
     * PROVES: while the vault does not read, a pull serves a peer's edit (version 7) in place of the flagged row the
     * waiting clear was planned over; the edit cannot be judged here and is parked. The key is offered again and the
     * item's versions can be read again. The edit stands on the server and here, no put of the item goes from the flagged
     * row's revision, and no copy of the older text is made (the vault's copies stay exactly [version 5]).
     *
     * RED TODAY: the pull's drop opens nothing while the vault does not read (applyPull, the ring.open in
     * dropOwnClears), and the edit is parked (parkUnjudged) with the flagged row still held. The next sync drains before
     * it pulls (cycle): sealQueuedAboveArchived still finds the flagged base (flaggedBase), lets the clear go once the
     * versions read, and nextBatch sends it from the old base over the edit the server holds. The server keeps the clear
     * and hands the edit back, which is only copied (settleBatch, materializeConflictFromServerItem): the item reverts.
     * "The peer's edit stands on the server" fails.
     *
     * GREEN WITH: the pull keeps the flagged row aside while a put made over it waits and the vault does not read
     * (dropOwnClears); the drain holds such a put while that record stands, and the first drain or judgment after the
     * vault reads takes the sync's own clear out of the queue, before anything is sent and before the parked edit is
     * applied (settleReplacedFlagged).
     */
    @Test
    fun aWaitingClear_aPeersEditServedWhileTheVaultDoesNotRead_theEditStands_noClearFromTheOldBase_noCopyOfTheOlderText() {
        val flagged = clearWaits()
        val from = sentSoFar()
        val entry = keyWithdrawn()
        val edit = g.peerWrites(x, itemAt(7), 7)
        parkedInPlace(edit, flagged)
        keyBack(entry)
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "a peer's edit parked while the vault did not read, then the key back and the versions read again"
        val row = g.server.itemRows.getValue(x)
        assertEquals(passwordAt(7), passwordOfRow(row), "the peer's edit stands on the server ($why): ${rowLine(row)}")
        assertEquals(edit.rev, row.rev, "nothing goes over the edit on the server ($why)")
        assertEquals(emptyList(), putsOfTheItemSince(from).filter { it.baseItemRev == flagged.rev }.map { passwordOfPut(it) }, "no put of the item goes from the flagged row's revision ($why)")
        assertEquals(passwordAt(7), a.password(x), "the item holds the peer's edit here ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "no copy of the older text: the vault's copies stay exactly [version 5] ($why)")
    }

    /**
     * PROVES: while the vault does not read, a pull serves the item deleted elsewhere in place of the flagged row the
     * waiting clear was planned over. The key is offered again and the item's versions can be read again. The item stays
     * deleted on the server and out of the device's list, no put of the item reaches the server, and the only line said
     * is the older-won line, once: nothing says the item was brought back.
     *
     * RED TODAY: the pull's drop at the deletion opens nothing while the vault does not read (applyPull, the ring.open in
     * dropOwnClears), and the item is deleted here (applyPull) with the clear still queued. Once the vault reads,
     * flaggedBase finds no row, nothing holds the clear, and the next drain sends it (nextBatch) over the deletion: the
     * server brings the item back and, with no row held here, the answer is not known as this device's own clear
     * (settleBatch, isOwnClear) and is said as brought back (noteBroughtBack). "The item stays deleted on the server"
     * fails.
     *
     * GREEN WITH: the pull keeps the deleted flagged row aside while a put made over it waits and the vault does not read
     * (dropOwnClears); the drain holds such a put while that record stands, and the first drain or judgment after the
     * vault reads compares the clear with the kept row and takes it out of the queue before anything is sent
     * (settleReplacedFlagged).
     */
    @Test
    fun aWaitingClear_theItemServedDeletedWhileTheVaultDoesNotRead_staysDeleted_noClearGoes_nothingSaidBroughtBack() {
        clearWaits()
        val from = sentSoFar()
        val entry = keyWithdrawn()
        g.peerDeletes(x)
        deletedInPlace()
        keyBack(entry)
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "the item deleted elsewhere, served while the vault did not read, then the key back and the versions read again"
        val row = g.server.itemRows.getValue(x)
        assertTrue(row.deleted, "the item stays deleted on the server ($why); the server holds ${rowLine(row)}")
        assertFalse(a.lists(x), "the item stays out of the device's list ($why)")
        assertEquals(emptyList(), putsOfTheItemSince(from).map { passwordOfPut(it) }, "no put of the item is sent ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else: nothing says the item was brought back ($why)")
    }

    /**
     * PROVES, a control: the person changes the item over the flagged row while the clear waits (the clear folds into the
     * person's put, which waits as the clear did); while the vault does not read, a pull serves a peer's edit in place
     * of the flagged row, and it is parked. The key is offered again and the item's versions can be read again. The
     * person's change is not lost: it stands on the server and here.
     *
     * TODAY: green: once the versions read, the person's put goes from the flagged row's revision over the edit, the
     * server keeps it, and the edit is copied, as any change of the person's over a newer row.
     *
     * GREEN WITH: green: the put is held while the vault does not read and compared once it reads; it holds other content
     * than the flagged row, so it stays in the queue and goes as before (settleReplacedFlagged, ownClearOver).
     */
    @Test
    fun control_aPersonsChangeOverTheFlaggedRow_aPeersEditServedWhileTheVaultDoesNotRead_thePersonsChangeIsNotLost() {
        val flagged = clearWaits()
        personChanges(flagged)
        val entry = keyWithdrawn()
        parkedInPlace(g.peerWrites(x, itemAt(7), 7), flagged)
        keyBack(entry)
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "the person's change over the flagged row, then a peer's edit parked while the vault did not read"
        val row = g.server.itemRows.getValue(x)
        assertEquals(personsPassword, passwordOfRow(row), "the person's change stands on the server ($why): ${rowLine(row)}")
        assertEquals(personsPassword, a.password(x), "the person's change stands here ($why)")
    }

    /**
     * PROVES, a control: the person changes the item over the flagged row while the clear waits (the clear folds into the
     * person's put, which waits as the clear did); while the vault does not read, a pull serves the item deleted
     * elsewhere. The key is offered again and the item's versions can be read again. The person's change is not lost: it
     * brings the item back, and stands on the server and here.
     *
     * TODAY: green: once the vault reads, the person's put goes over the deletion as any put does, and the server brings
     * the item back holding it.
     *
     * GREEN WITH: green: the put is held while the vault does not read and compared with the kept flagged row once it
     * reads; it holds other content, so it stays in the queue and goes as before (settleReplacedFlagged, ownClearOver).
     */
    @Test
    fun control_aPersonsChangeOverTheFlaggedRow_theItemServedDeletedWhileTheVaultDoesNotRead_thePersonsChangeIsNotLost() {
        val flagged = clearWaits()
        personChanges(flagged)
        val entry = keyWithdrawn()
        g.peerDeletes(x)
        deletedInPlace()
        keyBack(entry)
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "the person's change over the flagged row, then the item deleted elsewhere, served while the vault did not read"
        val row = g.server.itemRows.getValue(x)
        assertEquals(personsPassword, passwordOfRow(row), "the person's change stands on the server ($why): ${rowLine(row)}")
        assertEquals(personsPassword, a.password(x), "the person's change stands here ($why)")
    }

    // ==== the queue carried into another cache while the flagged row is kept aside ====

    /** The platform's file of the copy at rest, over [copy]: it opens as [copy] is, and nothing is deleted here. */
    private class CopyAtRest(private val copy: VaultCache) : VaultCacheFiles {
        override fun open(fileName: String, userId: String): VaultCache = copy

        override fun delete(fileName: String): Boolean = false
    }

    /** The name the copy at rest goes by in [carried]: one file per account, as the platform names it. */
    private val copyName = "the account's copy at rest"

    /**
     * What waits in the device's cache, read by the real builder of a carry from a copy at rest ([EngineVault.waitingAtRest],
     * as an opening in memory reads the copy at rest once the platform's consent to keep one is off), written into
     * [target] by the real carry (QueuedCarry.into).
     */
    private fun carried(target: VaultCache) {
        val files = CopyAtRest(a.cache)
        val carry = EngineVault.waitingAtRest(files, "https://a.example", g.r.userId, copyName, files.holdsUnsent(copyName, g.r.userId))
            ?: throw AssertionError("rig: the copy at rest reads")
        carry.into(target)
    }

    /**
     * A device of the account over [cache], whose next pull is the whole list as the server holds it now (vaults, grants
     * and every row), as the first pull of a cache that starts from the server.
     */
    private fun startsFromTheServer(cache: VaultCache): Dev {
        g.r.server.queue.add(
            g.r.response(
                g.r.server.rev, full = true, vaults = listOf(g.personalRow(), g.sharedRow()),
                grants = listOf(g.r.personalGrant, g.r.grantRow(g.r.shared, "writer")), items = g.r.server.itemRows.values.toList(),
            ),
        )
        return Dev(cache)
    }

    /** The device's pull kept [flagged] aside (its vault did not read), and one put of the item waits, made over it. */
    private fun keptAsideWithAPutOver(flagged: SyncItem) {
        assertEquals(listOf(flagged.rev), a.cache.itemsReplacedFlagged().filter { it.itemId == x }.map { it.rev }, "rig: the device's pull kept the flagged row aside")
        val waiting = a.cache.pending().filter { it.itemId == x && it.op == MutationOp.PUT }
        assertEquals(listOf(flagged.rev), waiting.map { it.baseItemRev }, "rig: one put of the item waits, made over the flagged row")
    }

    /**
     * The platform's consent to keep a copy at rest turned off: the next opening is in memory, and takes what waits in the
     * copy at rest (the device's cache) into a fresh cache, by the real builder and the real carry. Answers the device of
     * that opening, its versions still unread; its first pull is the whole list.
     */
    private fun carriedIntoMemory(flagged: SyncItem): Dev {
        val memory = InMemoryVaultCache()
        carried(memory)
        assertEquals(listOf(flagged.rev), memory.pending().filter { it.itemId == x }.map { it.baseItemRev }, "rig: the put made over the flagged row waits in the opening in memory")
        return startsFromTheServer(memory).also { it.wire.versionsDown = true }
    }

    /** [m] syncs while the vault's key is away (nothing of the item is sent), then the key is offered again and it syncs on. */
    private fun keyAwayThenBack(m: Dev, entry: FakeKeys.Entry, from: Int) {
        m.syncs(QUIET)
        assertEquals(emptyList(), putsOfTheItemSince(from).map { passwordOfPut(it) }, "rig: nothing of the item is sent while the key is away")
        keyBack(entry)
        m.wire.versionsDown = false
        m.syncs(QUIET)
    }

    /**
     * PROVES: the item is served deleted elsewhere while the vault does not read, in place of the flagged row a waiting clear
     * of the sync's own was planned over: the pull keeps that row aside and the clear waits. The platform's consent to keep
     * a copy at rest then turns off, and the next opening, in memory, takes what waits in the copy at rest into a fresh
     * cache. Once the key is offered again and the item's versions read, the item stays deleted on the server and out of
     * that opening's list, and no put of the item goes from the flagged row's revision.
     *
     * RED TODAY: the carry takes the queue and leaves the kept row behind (EngineVault.waitingAtRest, QueuedCarry.into).
     * The fresh cache holds neither that row nor the flagged base, so nothing holds the clear (sealQueuedAboveArchived);
     * once the vault reads, it goes from the flagged row's revision over the deletion (nextBatch) and the server brings
     * the item back. "The item stays deleted on the server" fails.
     *
     * GREEN WITH: every carry built from a cache takes its kept flagged rows and writes them into the cache it joins: the
     * opening in memory holds the clear while the vault does not read, and drops it once it reads (settleReplacedFlagged).
     */
    @Test
    fun aWaitingClear_theItemServedDeletedWhileTheVaultDoesNotRead_carriedIntoAnOpeningInMemory_staysDeleted_noPutFromTheFlaggedRevision() {
        val flagged = clearWaits()
        val from = sentSoFar()
        val entry = keyWithdrawn()
        g.peerDeletes(x)
        deletedInPlace()
        keptAsideWithAPutOver(flagged)
        val m = carriedIntoMemory(flagged)
        keyAwayThenBack(m, entry, from)

        val why = "the item served deleted while the vault did not read, then the queue carried into an opening in memory"
        val row = g.server.itemRows.getValue(x)
        assertTrue(row.deleted, "the item stays deleted on the server ($why); the server holds ${rowLine(row)}")
        assertEquals(emptyList(), putsOfTheItemSince(from).filter { it.baseItemRev == flagged.rev }.map { passwordOfPut(it) }, "no put of the item goes from the flagged row's revision ($why)")
        assertFalse(m.lists(x), "the item stays out of the list of the opening in memory ($why)")
    }

    /**
     * PROVES: a peer's edit (version 7) is served while the vault does not read, in place of the flagged row a waiting clear
     * of the sync's own was planned over: the edit is parked, the pull keeps the flagged row aside and the clear waits. The
     * queue is then carried into an opening in memory, as above. Once the key is offered again and the item's versions
     * read, the edit stands on the server and no put of the item goes from the flagged row's revision.
     *
     * RED TODAY: the kept row is left behind by the carry (EngineVault.waitingAtRest, QueuedCarry.into). The opening in
     * memory holds the edit at its own revision, not the flagged base, so nothing holds the clear
     * (sealQueuedAboveArchived); once the vault reads it goes from the flagged row's revision (nextBatch), the server
     * keeps it over the edit and hands the edit back. "The peer's edit stands on the server" fails.
     *
     * GREEN WITH: the carry takes the kept row into the opening in memory, which holds the clear while the vault does not
     * read and drops it once it reads (settleReplacedFlagged), before anything is sent.
     */
    @Test
    fun aWaitingClear_aPeersEditServedWhileTheVaultDoesNotRead_carriedIntoAnOpeningInMemory_theEditStands_noPutFromTheFlaggedRevision() {
        val flagged = clearWaits()
        val from = sentSoFar()
        val entry = keyWithdrawn()
        val edit = g.peerWrites(x, itemAt(7), 7)
        parkedInPlace(edit, flagged)
        keptAsideWithAPutOver(flagged)
        val m = carriedIntoMemory(flagged)
        keyAwayThenBack(m, entry, from)

        val why = "a peer's edit served while the vault did not read, then the queue carried into an opening in memory"
        val row = g.server.itemRows.getValue(x)
        assertEquals(passwordAt(7), passwordOfRow(row), "the peer's edit stands on the server ($why): ${rowLine(row)}")
        assertEquals(edit.rev, row.rev, "nothing goes over the edit on the server ($why)")
        assertEquals(emptyList(), putsOfTheItemSince(from).filter { it.baseItemRev == flagged.rev }.map { passwordOfPut(it) }, "no put of the item goes from the flagged row's revision ($why)")
    }

    /**
     * PROVES, a control: the person changes the item over the flagged row while the clear waits (the clear folds into the
     * person's put); the item is served deleted while the vault does not read, and the queue is carried into an opening in
     * memory as above. Once the key is offered again and the versions read, the person's change is not lost: it brings
     * the item back on the server, holding the person's password.
     *
     * TODAY: green: the carried put goes as any put over a deletion does.
     *
     * GREEN WITH: green: the kept row comes with the carry; the put is held while the vault does not read and compared with
     * it once it reads; it holds other content, so it stays in the queue and goes (settleReplacedFlagged, ownClearOver).
     */
    @Test
    fun control_aPersonsChangeOverTheFlaggedRow_theItemServedDeletedWhileTheVaultDoesNotRead_carriedIntoAnOpeningInMemory_isNotLost() {
        val flagged = clearWaits()
        personChanges(flagged)
        val from = sentSoFar()
        val entry = keyWithdrawn()
        g.peerDeletes(x)
        deletedInPlace()
        keptAsideWithAPutOver(flagged)
        val m = carriedIntoMemory(flagged)
        keyAwayThenBack(m, entry, from)

        val why = "the person's change over the flagged row, the item served deleted, then the queue carried into an opening in memory"
        val row = g.server.itemRows.getValue(x)
        assertEquals(personsPassword, passwordOfRow(row), "the person's change stands on the server ($why): ${rowLine(row)}")
    }

    /**
     * PROVES, a control: the person changes the item over the flagged row while the clear waits (the clear folds into the
     * person's put); a peer's edit is served while the vault does not read and parked, and the queue is carried into an
     * opening in memory as above. Once the key is offered again and the versions read, the person's change is not lost: it
     * stands on the server.
     *
     * TODAY: green: the carried put goes from the flagged row's revision; the server keeps it over the edit.
     *
     * GREEN WITH: green: the kept row comes with the carry; the put holds other content than that row, so it stays in the
     * queue and goes once the vault reads (settleReplacedFlagged, ownClearOver).
     */
    @Test
    fun control_aPersonsChangeOverTheFlaggedRow_aPeersEditServedWhileTheVaultDoesNotRead_carriedIntoAnOpeningInMemory_isNotLost() {
        val flagged = clearWaits()
        personChanges(flagged)
        val from = sentSoFar()
        val entry = keyWithdrawn()
        parkedInPlace(g.peerWrites(x, itemAt(7), 7), flagged)
        keptAsideWithAPutOver(flagged)
        val m = carriedIntoMemory(flagged)
        keyAwayThenBack(m, entry, from)

        val why = "the person's change over the flagged row, a peer's edit parked, then the queue carried into an opening in memory"
        val row = g.server.itemRows.getValue(x)
        assertEquals(personsPassword, passwordOfRow(row), "the person's change stands on the server ($why): ${rowLine(row)}")
    }

    // ==== a carry lands in a cache that holds a flagged row of the item of its own ====

    /** Another cache of the account, past its first pull (the whole list as the server holds it): a device of its own. */
    private fun otherCache(): Dev = startsFromTheServer(DurableCache()).also { it.sync() }

    /**
     * Two flagged rows of the item, one in each cache, each with a put waiting over it. Both caches hold version 5. The
     * server writes its archived version 2 back as the live row with the conflict flag, and the device pulls it while the
     * item's versions cannot be read: its own clear waits, planned over that row (with [personsChange], the person then
     * changes the item over it, and the clear folds into that put). A co-writer's flagged row of version 3 then takes its
     * place on the server at a later revision, and [b] pulls it while its versions cannot be read: the copy of version 5
     * lands from [b] as well, and [b]'s own clear waits, planned over its row. The device does not pull meanwhile. Answers
     * the device's flagged row and [b]'s.
     */
    private fun twoFlaggedRows(b: Dev, personsChange: Boolean): Pair<SyncItem, SyncItem> {
        g.peerWrites(x, itemAt(2), 2)
        a.sync()
        b.sync()
        g.peerWrites(x, itemAt(5), 5)
        a.sync()
        b.sync()
        assertEquals(passwordAt(5), a.password(x), "rig: the device holds the item at counter 5")
        assertEquals(passwordAt(5), b.password(x), "rig: so does the other cache")
        val first = g.replay(x, 2, conflict = true)
        a.wire.versionsDown = true
        a.syncs(SETTLE)
        assertEquals(first.rev, a.held(x)?.rev, "rig: the device holds the flagged row of version 2")
        assertEquals(listOf(first.rev), a.cache.pending().filter { it.itemId == x && it.op == MutationOp.PUT }.map { it.baseItemRev }, "rig: the device's own clear waits, planned over that row")
        if (personsChange) personChanges(first)
        val second = g.peerWrites(x, itemAt(3), 3, conflict = true)
        b.wire.versionsDown = true
        b.syncs(SETTLE)
        assertEquals(second.rev, b.held(x)?.rev, "rig: the other cache holds the flagged row of version 3")
        assertEquals(listOf(second.rev), b.cache.pending().filter { it.itemId == x && it.op == MutationOp.PUT }.map { it.baseItemRev }, "rig: its own clear waits, planned over that row")
        return first to second
    }

    /**
     * While the vault does not read: the device's pull parks [second] and keeps [first] aside; what waits in the device's
     * cache is carried into [b]'s (the same builder and carry as above, landing in a cache that holds rows of its own); then
     * a peer's edit (version 7) takes [second]'s place on the server and [b]'s pull parks it and keeps [second] aside.
     * Answers the edit.
     */
    private fun carriedOverTheOtherCachesOwnRow(b: Dev, first: SyncItem, second: SyncItem): SyncItem {
        parkedInPlace(second, first)
        keptAsideWithAPutOver(first)
        carried(b.cache)
        assertEquals(listOf(second.rev, first.rev), b.cache.pending().filter { it.itemId == x && it.op == MutationOp.PUT }.map { it.baseItemRev }, "rig: the carried put waits in the other cache, beside its own clear")
        val edit = g.peerWrites(x, itemAt(7), 7)
        b.sync()
        assertEquals(edit.rev, b.cache.itemUnjudged(x)?.rev, "rig: the other cache's pull parked the edit served in place of its own flagged row")
        assertTrue(second.rev in b.cache.itemsReplacedFlagged().filter { it.itemId == x }.map { it.rev }, "rig: and kept its own flagged row aside")
        return edit
    }

    /**
     * PROVES: a clear of the sync's own, waiting over a flagged row the device's pull kept aside while the vault did not
     * read, is carried into another cache that holds a flagged row of the same item of its own, at another revision, with
     * its own clear waiting over it. A pull of that cache then replaces its own flagged row while the vault does not read.
     * While the vault does not read, the carried clear still waits and nothing of the item is sent; once the vault reads
     * and the versions read, the carried clear is dropped: no put of the item goes from the carried flagged row's revision,
     * and the server's row (the peer's edit) stands.
     *
     * RED TODAY: no carry takes the kept rows (EngineVault.waitingAtRest, QueuedCarry.into), so the other cache holds no
     * record of the carried row. Once the vault reads, its own kept row's settle drops only its own clear (a put made over
     * that row: dropOwnClears, settleReplacedFlagged); the carried clear is made over another revision, no flagged base
     * holds it (sealQueuedAboveArchived), and it goes over the edit (nextBatch). "No put goes from the carried flagged
     * row's revision" fails.
     *
     * GREEN WITH: the carry writes the carried row beside the cache's own kept rows, and the pull's own write keeps its
     * revision's row beside the others, never in place of one: a row leaves only at the settle, once no put made over it
     * waits. The carried clear is then held while the vault does not read and dropped by its own row's settle.
     */
    @Test
    fun aCarriedClear_inACacheThatKeepsItsOwnFlaggedRowOfTheItem_waitsWhileTheVaultDoesNotRead_isDroppedOnceItReads_theServersRowStands() {
        val b = otherCache()
        val (first, second) = twoFlaggedRows(b, personsChange = false)
        val from = sentSoFar()
        val entry = keyWithdrawn()
        val edit = carriedOverTheOtherCachesOwnRow(b, first, second)
        b.syncs(QUIET)

        val why = "a clear carried into a cache whose own flagged row of the item a pull replaced while the vault did not read"
        assertEquals(emptyList(), putsOfTheItemSince(from).map { passwordOfPut(it) }, "the carried clear still waits: nothing of the item is sent while the vault does not read ($why)")
        assertTrue(b.cache.pending().any { it.itemId == x && it.baseItemRev == first.rev }, "the carried clear still waits in the queue while the vault does not read ($why)")
        keyBack(entry)
        b.wire.versionsDown = false
        b.syncs(QUIET)

        assertEquals(emptyList(), putsOfTheItemSince(from).filter { it.baseItemRev == first.rev }.map { passwordOfPut(it) }, "the carried clear is dropped once the vault reads: no put of the item goes from the carried flagged row's revision ($why)")
        val row = g.server.itemRows.getValue(x)
        assertEquals(edit.rev, row.rev, "the server's row stands: nothing goes over the edit ($why): ${rowLine(row)}")
        assertEquals(passwordAt(7), passwordOfRow(row), "the server's row holds the peer's edit ($why)")
        assertFalse(b.cache.pending().any { it.itemId == x && it.baseItemRev == first.rev }, "the carried clear waits no more ($why)")
    }

    /**
     * PROVES, a control: as above, but the person changed the item over the device's flagged row (the clear folded into
     * that put) before the carry. Once the vault reads and the versions read, the person's change is not lost: it stands
     * on the server.
     *
     * TODAY: green: the carried put goes from the device's flagged row's revision; the server keeps it over the edit.
     *
     * GREEN WITH: green: the put is held while the vault does not read, compared with the carried row once it reads, holds
     * other content, and goes (settleReplacedFlagged, ownClearOver); the other cache's own clear leaves with its own row.
     */
    @Test
    fun control_aPersonsChangeCarriedIntoACacheThatKeepsItsOwnFlaggedRowOfTheItem_isNotLost() {
        val b = otherCache()
        val (first, second) = twoFlaggedRows(b, personsChange = true)
        val from = sentSoFar()
        val entry = keyWithdrawn()
        carriedOverTheOtherCachesOwnRow(b, first, second)
        b.syncs(QUIET)
        keyBack(entry)
        b.wire.versionsDown = false
        b.syncs(QUIET)

        val why = "the person's change carried into a cache whose own flagged row of the item a pull replaced while the vault did not read"
        val row = g.server.itemRows.getValue(x)
        assertEquals(personsPassword, passwordOfRow(row), "the person's change stands on the server ($why): ${rowLine(row)}")
        assertTrue(putsOfTheItemSince(from).any { passwordOfPut(it) == personsPassword }, "the person's change was sent ($why)")
    }

    private companion object {
        /** The line that the older version won, as [DeleteDuringSyncSeam.said] writes it. */
        const val OLDER_WON_LINE = ItemCounterSeam.KIND + "/" + ItemCounterSeam.OLDER_WON

        /** Syncs that set a scene up: enough for a copy and its pull, with room. */
        const val SETTLE = 3

        /** Syncs after the event: enough for a clear, a copy, a clear sent again and the pull of each, with room. */
        const val QUIET = 4

        /** The time between two syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L
    }
}
