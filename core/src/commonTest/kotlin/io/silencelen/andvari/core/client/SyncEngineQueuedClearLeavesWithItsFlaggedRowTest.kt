package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.DeleteDuringSyncSeam
import io.silencelen.andvari.core.client.items.ItemCounterSeam
import io.silencelen.andvari.core.client.items.counterIn
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.ItemVersion
import io.silencelen.andvari.core.model.ItemVersionsResponse
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.MutationResult
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.PushResponse
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A clear of a conflict flag that the sync queued on its own, planned over the flagged row this device held, waits in the
 * queue because the item's versions cannot be read; meanwhile a pull serves another row of the item in place of that
 * flagged row. On the sync engine (the engine of the iPhone app and the AutoFill vault). The rule is that of
 * QueuedClearLeavesWithItsFlaggedRowItemEngineTest, the item engine's twin: a pull that replaces the flagged row a waiting
 * clear of the sync's own was planned over takes that clear out of the queue, in the pull's transaction, whether a live
 * row of the item, flagged or not, is served at another revision or the item is served deleted. The clear is known by its
 * content and its revision, never by its change id. Sent from its stale base, it would go over whatever replaced the
 * flagged row: a deletion made elsewhere since, another writer's clear of the same content, or a newer edit this device
 * already pulled.
 *
 * The server here grades as the real one does: one revision count for the whole server; a put at a stale base is kept
 * and flagged, the displaced row handed back; a put over a deletion is answered with the deletion and brings the item
 * back unflagged; every applied or conflicting answer is journaled. The device dials it on a link of its own ([Link]).
 * Every assertion reads the server's rows, the changes it was sent, or the device's notices.
 */
class SyncEngineQueuedClearLeavesWithItsFlaggedRowTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    /** A cache that says it is kept on disk, as a phone's is. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /** The device's way to the server, and what the test does to it. */
    private class Link {
        /** The item versions route fails with no answer while true. */
        var versionsDown = false
    }

    /** The server; see the class comment. */
    private class Server(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()

        /** Each item's archived rows, newest first. */
        val versions = HashMap<String, MutableList<WireItem>>()
        val grants = HashMap<String, WireGrant>()

        /** Every change the device sent that reached the server, in order. */
        val pushed = ArrayList<Mutation>()
        private val journal = HashMap<String, MutationResult>()

        fun archive(prev: WireItem?) {
            if (prev?.blob == null) return
            versions.getOrPut(prev.itemId) { ArrayList() }.add(0, prev)
        }

        /** [blob] as the live row of [itemId] at a new rev, the row before it archived. */
        fun write(itemId: String, blob: String, conflict: Boolean = false): WireItem {
            val prev = rows[itemId]
            archive(prev)
            val r = ++rev
            val row = WireItem(itemId, vault.vaultId, r, prev?.createdAt ?: r, r, false, conflict, 1, emptyList(), blob)
            rows[itemId] = row
            return row
        }

        /** [itemId] deleted by a co-writer: its last row archived, a tombstone at a new rev. */
        fun tombstone(itemId: String): WireItem {
            val prev = rows.getValue(itemId)
            archive(prev)
            val r = ++rev
            val row = prev.copy(rev = r, updatedAt = r, deleted = true, conflict = false, attachmentIds = emptyList(), blob = null)
            rows[itemId] = row
            return row
        }

        private fun apply(m: Mutation): MutationResult {
            val prev = rows[m.itemId]
            val up = m.item
            if (m.op != "put" || up == null) {
                if (prev == null || prev.deleted) return MutationResult(m.mutationId, "applied")
                if (m.baseItemRev < prev.rev) return MutationResult(m.mutationId, "conflict", prev.rev, serverItem = prev)
                archive(prev)
                val r = ++rev
                rows[m.itemId] = prev.copy(rev = r, updatedAt = r, deleted = true, conflict = false, attachmentIds = emptyList(), blob = null)
                return MutationResult(m.mutationId, "applied", r)
            }
            val conflict = prev != null && (m.baseItemRev < prev.rev || prev.deleted)
            archive(prev)
            val r = ++rev
            rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: r, r, false, conflict && !prev.deleted, up.formatVersion, up.attachmentIds, up.blob)
            return if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = prev) else MutationResult(m.mutationId, "applied", r)
        }

        /** The answer to [m]: from the journal where it was answered before, else graded now. */
        fun answer(m: Mutation): MutationResult {
            pushed += m
            journal[m.mutationId]?.let { return it }
            return apply(m).also { if (it.status == "applied" || it.status == "conflict") journal[m.mutationId] = it }
        }

        fun sync(userId: String, since: Long): SyncResponse =
            if (since == 0L) SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            else SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since }, emptyList())

        fun api(userId: String, link: Link): AndvariApi {
            val engine = MockEngine { req ->
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                val path = req.url.encodedPath
                val versionsOf = Regex("/api/v1/items/([^/]+)/versions").matchEntire(path)
                when {
                    path == "/api/v1/sync" ->
                        respond(json.encodeToString(SyncResponse.serializer(), sync(userId, req.url.parameters["since"]?.toLong() ?: 0L)), HttpStatusCode.OK, jsonHeaders)
                    path == "/api/v1/sync/push" -> {
                        val ms = json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()).mutations
                        val answers = ms.map { answer(it) }
                        respond(json.encodeToString(PushResponse.serializer(), PushResponse(rev, answers)), HttpStatusCode.OK, jsonHeaders)
                    }
                    versionsOf != null -> {
                        if (link.versionsDown) throw IOException("no answer")
                        val id = versionsOf.groupValues[1]
                        val list = versions[id].orEmpty().map { ItemVersion(it.rev, it.blob!!, it.formatVersion, it.updatedAt) }
                        respond(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, list)), HttpStatusCode.OK, jsonHeaders)
                    }
                    else -> respond("""{"error":"not_found","message":"not_found"}""", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    // ==== the scene: the owner's shared vault "Family", written by a member's device and by co-writers ====

    private val owner = enroll("owner@example.com")
    private val member = enroll("member@example.com")
    private val nv = owner.buildCreateSharedVault("Family")
    private val v: String = nv.vaultId
    private val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))

    /** The vault key, as the real share gives it: the owner's wrap opened under the owner's key. */
    private val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))
    private val x: String = owner.newItemId()

    /** The engine's clock: it moves only when a test moves it. */
    private var now = 1_763_164_800_000L

    init {
        server.grants[member.userId] = WireGrant(v, member.userId, "writer", Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(v, member.userId)), 3, null)
    }

    /** The member's device: a real sync engine over a durable cache of its own, past its first pull. */
    private inner class Dev(account: Account) {
        val link = Link()
        val cache = DurableCache()
        val engine: SyncEngine

        init {
            // A member from before: this device persisted that the vault came to it as a member.
            cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
            engine = SyncEngine(server.api(account.userId, link), account, cache, clock = { now })
            runBlocking { engine.sync() }
        }

        /** One sync, minutes after the last; its outcome is not judged. */
        fun sync() {
            now += MINUTES_APART
            runBlocking { runCatching { engine.sync() } }
        }

        fun syncs(n: Int) = repeat(n) { sync() }

        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

        fun lists(itemId: String): Boolean = engine.items().any { it.itemId == itemId }

        /** The row this device holds of [itemId], as stored. */
        fun held(itemId: String): WireItem? = engine.envelopes().firstOrNull { it.itemId == itemId }

        fun said(): List<String> = DeleteDuringSyncSeam.said(engine)
    }

    private val a = Dev(member)

    /** A co-writer's version [n] of the item at counter [k], sealed in the test, as the live row. */
    private fun write(n: Long, k: Long = n): WireItem =
        server.write(x, sealWithCounter(crypto, vk, v, x, itemAt(n), k.toString()))

    /** The server writes its archived version of the item at counter [k] back as the live row, with the flag. */
    private fun replay(k: Long): WireItem {
        val old = server.versions[x].orEmpty().firstOrNull { counterOf(it) == k } ?: throw AssertionError("rig: the server keeps no version of the item at counter $k")
        return server.write(x, old.blob!!, conflict = true)
    }

    private fun counterOf(row: WireItem): Long? = runCatching { counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!) }.getOrNull()

    /** JSON as an opened item document is read here. */
    private val docJson = Json { ignoreUnknownKeys = true }

    /** [row] opened in the test under the vault key, as a member opens it; null when it does not open. */
    private fun open(row: WireItem?): ItemDoc? {
        val blob = row?.blob ?: return null
        return runCatching {
            docJson.decodeFromString(ItemDoc.serializer(), Envelope.openB64(crypto, vk, blob, Ad.item(v, row.itemId, row.formatVersion)).decodeToString())
        }.getOrNull()
    }

    private fun passwordOfRow(row: WireItem?): String? = open(row)?.login?.password

    private fun passwordOfPut(m: Mutation): String? = m.item?.let { up -> passwordOfRow(WireItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)) }

    /** The live rows of the vault other than the item, each as its password: its conflict copies. */
    private fun copies(): List<String?> = server.rows.values.filter { !it.deleted && it.itemId != x }.map { passwordOfRow(it) }

    private fun rowLine(row: WireItem? = server.rows[x]): String = when {
        row == null -> "no row"
        row.deleted -> "a deletion at rev ${row.rev}"
        else -> "a live row at rev ${row.rev}${if (row.conflict) ", flagged" else ""}, ${passwordOfRow(row)}"
    }

    private fun rowsLine(): String = "the item: ${rowLine()}; copies: ${copies()}"

    /** The puts of the item the server was sent from index [from] of every change it was sent on. */
    private fun putsOfTheItemSince(from: Int): List<Mutation> = server.pushed.drop(from).filter { it.itemId == x && it.op == "put" }

    /**
     * The device holds version 5 of the item (written by a co-writer at counter 2, then 5). The server writes its archived
     * version 2 back as the live row with the conflict flag, and the device pulls it while the item's versions cannot be
     * read: the copy of version 5 lands, and the sync's own clear of the flag waits in the device's queue, planned over the
     * flagged row. Answers that row.
     */
    private fun clearWaits(): WireItem {
        write(2)
        a.sync()
        write(5)
        a.sync()
        assertEquals(passwordAt(5), a.password(x), "rig: the device holds the item at counter 5")
        val flagged = replay(2)
        a.link.versionsDown = true
        a.syncs(SETTLE)
        assertEquals(listOf(passwordAt(5)), copies(), "rig: the copy of version 5 is on the server: ${rowsLine()}")
        assertEquals(flagged.rev, server.rows.getValue(x).rev, "rig: the server still holds the flagged row: the clear waits")
        val clears = a.cache.pending().filter { it.itemId == x && it.op == "put" }
        assertEquals(listOf(flagged.rev), clears.map { it.baseItemRev }, "rig: the sync's own clear waits in the device's queue, planned over the flagged row")
        return flagged
    }

    /** The device's next pull serves [row] in place of the flagged row, while the item's versions still cannot be read. */
    private fun pulledInPlace(row: WireItem) {
        a.sync()
        assertEquals(row.rev, a.held(x)?.rev, "rig: the device's pull took the row served in place of the flagged one")
    }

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
     * longer knows it as this device's own, so the deletion the answer serves goes to the copy road (pushBatch), where it
     * does not open (materializeConflictFromServerItem): the item is back, silently, and nothing deletes it again. "The
     * item stays deleted on the server" fails.
     *
     * GREEN WITH: the pull that serves the edit at another revision takes the clear out with the flagged row it was
     * planned over, in the pull's transaction (applyPull, dropOwnClears), so no clear is left to go over the deletion.
     */
    @Test
    fun aWaitingClearWhoseFlaggedRowAPeersEditReplaced_thenADeletionElsewhere_theItemStaysDeleted_noClearGoes_nothingSaid() {
        clearWaits()
        val from = server.pushed.size
        pulledInPlace(write(7))
        server.tombstone(x)
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "a peer's edit pulled in place of the flagged row, then a deletion made elsewhere"
        val row = server.rows.getValue(x)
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
     * own, so the displaced version takes the copy road (pushBatch, materializeConflictFromServerItem) and a copy of the
     * same older text is made. "No conflict copy is made" fails.
     *
     * GREEN WITH: the pull that serves the other writer's clear at another revision takes this device's clear out with
     * the flagged row it was planned over, in the pull's transaction (applyPull, dropOwnClears), so nothing is sent and
     * nothing is copied.
     */
    @Test
    fun aWaitingClearWhoseFlaggedRowAnotherWritersClearReplaced_makesNoCopy_theItemHoldsThatContentUnflagged() {
        clearWaits()
        pulledInPlace(write(2, k = 6))
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "another writer's clear of the same content pulled in place of the flagged row"
        assertEquals(listOf(passwordAt(5)), copies(), "no conflict copy is made: the vault's copies stay exactly [version 5] ($why): ${rowsLine()}")
        val row = server.rows.getValue(x)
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
     * version. ownClearOver no longer knows the clear as this device's own, so the edit takes the copy road (pushBatch,
     * materializeConflictFromServerItem) and the item reverts to version 2. "The item holds the peer's edit on the
     * server" fails.
     *
     * GREEN WITH: the pull that serves the edit at another revision takes the clear out with the flagged row it was
     * planned over, in the pull's transaction (applyPull, dropOwnClears), so nothing goes over the edit.
     */
    @Test
    fun aWaitingClearWhoseFlaggedRowAPeersEditReplaced_theEditStands_nothingReverts_noCopyOfTheOlderText() {
        clearWaits()
        val edit = write(7)
        pulledInPlace(edit)
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "a peer's edit pulled in place of the flagged row"
        val row = server.rows.getValue(x)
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
        val from = server.pushed.size
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "the flagged row still held when the item's versions can be read again"
        assertEquals(listOf(flagged.rev), putsOfTheItemSince(from).map { it.baseItemRev }, "the clear goes, once, from the flagged row's revision ($why)")
        val row = server.rows.getValue(x)
        assertFalse(row.conflict, "the item ends unflagged ($why): ${rowLine(row)}")
        assertEquals(passwordAt(2), passwordOfRow(row), "the item holds the flagged row's document ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies are exactly [version 5] ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else ($why)")
    }

    // ==== the vault does not read when another row or a deletion is served in place of the flagged row ====

    /** The password the person types over the flagged row in the controls below. */
    private val personsPassword = "the person's own password"

    /**
     * The vault's key withdrawn from the member's account ([Account.removeVault]): nothing of the vault opens here. The
     * engine takes the key again from the grant this device keeps at the end of the next sync (its pass over the kept
     * grants after the pull), so the key stays away for the drain and the pull of that one sync.
     */
    private fun keyWithdrawn() {
        member.removeVault(v)
        assertFalse(member.hasVault(v), "rig: the account holds no key for the vault")
    }

    /**
     * The device's next sync, while the vault does not read and the item's versions cannot be read, pulls [row] in place
     * of [flagged]: the row cannot be judged here, so it is parked, and the device still holds the flagged row. The key is
     * back once that sync ends.
     */
    private fun parkedInPlace(row: WireItem, flagged: WireItem) {
        a.sync()
        assertEquals(row.rev, a.cache.itemUnjudged(x)?.rev, "rig: the device's pull parked the row served in place of the flagged one")
        assertEquals(flagged.rev, a.held(x)?.rev, "rig: the device still holds the flagged row")
        assertTrue(member.hasVault(v), "rig: the account took the key again at the end of that sync")
    }

    /** The device's next sync, while the vault does not read, pulls the item deleted. The key is back once that sync ends. */
    private fun deletedInPlace() {
        a.sync()
        assertEquals(null, a.held(x), "rig: the device's pull took the deletion")
        assertTrue(member.hasVault(v), "rig: the account took the key again at the end of that sync")
    }

    /**
     * The person changes the item's password over [flagged], the flagged row the device holds, while the clear waits: the
     * clear folds into the person's put, which waits in the queue as the clear did (the item's versions cannot be read).
     */
    private fun personChanges(flagged: WireItem) {
        val doc = a.engine.open(x)?.doc ?: throw AssertionError("rig: the device shows the item")
        runBlocking { runCatching { a.engine.save(x, doc.copy(login = doc.login?.copy(password = personsPassword)), v) } }
        val waiting = a.cache.pending().filter { it.itemId == x }
        assertEquals(listOf(flagged.rev), waiting.map { it.baseItemRev }, "rig: one change of the item waits, made over the flagged row")
        assertEquals(listOf(personsPassword), waiting.map { passwordOfPut(it) }, "rig: it holds the person's change")
    }

    /**
     * PROVES: while the vault does not read, a pull serves a peer's edit (version 7) in place of the flagged row the
     * waiting clear was planned over; the edit cannot be judged here and is parked. The key is back and the item's
     * versions can be read again. The edit stands on the server and here, no put of the item goes from the flagged row's
     * revision, and no copy of the older text is made (the vault's copies stay exactly [version 5]).
     *
     * RED TODAY: the pull's drop decrypts nothing while the key is away (applyPull, dropOwnClears, ownClearOver), and the
     * edit is parked (parkUnjudged) with the flagged row still held. The next sync drains before it pulls (sync):
     * sealQueuedAboveArchived still finds the flagged base (flaggedBase), lets the clear go once the versions read, and
     * the drain sends it from the old base (drain) over the edit the server holds. The server keeps the clear and hands
     * the edit back, which is only copied: the item reverts. "The peer's edit stands on the server" fails.
     *
     * GREEN WITH: the pull keeps the flagged row aside while a put made over it waits and the vault does not read
     * (dropOwnClears); the drain holds such a put while that record stands, and the first drain or judgment after the
     * vault reads takes the sync's own clear out of the queue, before anything is sent and before the parked edit is
     * applied (settleReplacedFlagged).
     */
    @Test
    fun aWaitingClear_aPeersEditServedWhileTheVaultDoesNotRead_theEditStands_noClearFromTheOldBase_noCopyOfTheOlderText() {
        val flagged = clearWaits()
        val from = server.pushed.size
        keyWithdrawn()
        val edit = write(7)
        parkedInPlace(edit, flagged)
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "a peer's edit parked while the vault did not read, then the key back and the versions read again"
        val row = server.rows.getValue(x)
        assertEquals(passwordAt(7), passwordOfRow(row), "the peer's edit stands on the server ($why): ${rowLine(row)}")
        assertEquals(edit.rev, row.rev, "nothing goes over the edit on the server ($why)")
        assertEquals(emptyList(), putsOfTheItemSince(from).filter { it.baseItemRev == flagged.rev }.map { passwordOfPut(it) }, "no put of the item goes from the flagged row's revision ($why)")
        assertEquals(passwordAt(7), a.password(x), "the item holds the peer's edit here ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "no copy of the older text: the vault's copies stay exactly [version 5] ($why)")
    }

    /**
     * PROVES: while the vault does not read, a pull serves the item deleted elsewhere in place of the flagged row the
     * waiting clear was planned over. The key is back and the item's versions can be read again. The item stays deleted
     * on the server and out of the device's list, no put of the item reaches the server, and the only line said is the
     * older-won line, once: nothing says the item was brought back.
     *
     * RED TODAY: the pull's drop at the deletion decrypts nothing while the key is away (applyPull, dropOwnClears,
     * ownClearOver), and the item is deleted here (applyPull) with the clear still queued. At the next drain flaggedBase
     * finds no row, nothing holds the clear, and the drain sends it (drain) over the deletion: the server brings the item
     * back unflagged, the answer is not known as this device's own clear (pushBatch, isOwnClear), and the deletion it
     * serves goes to the copy road (pushBatch), where it does not open (materializeConflictFromServerItem): the item is
     * back. "The item stays deleted on the server" fails.
     *
     * GREEN WITH: the pull keeps the deleted flagged row aside while a put made over it waits and the vault does not read
     * (dropOwnClears); the drain holds such a put while that record stands, and the first drain or judgment after the
     * vault reads compares the clear with the kept row and takes it out of the queue before anything is sent
     * (settleReplacedFlagged).
     */
    @Test
    fun aWaitingClear_theItemServedDeletedWhileTheVaultDoesNotRead_staysDeleted_noClearGoes_nothingSaidBroughtBack() {
        clearWaits()
        val from = server.pushed.size
        keyWithdrawn()
        server.tombstone(x)
        deletedInPlace()
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "the item deleted elsewhere, served while the vault did not read, then the key back and the versions read again"
        val row = server.rows.getValue(x)
        assertTrue(row.deleted, "the item stays deleted on the server ($why); the server holds ${rowLine(row)}")
        assertFalse(a.lists(x), "the item stays out of the device's list ($why)")
        assertEquals(emptyList(), putsOfTheItemSince(from).map { passwordOfPut(it) }, "no put of the item is sent ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else: nothing says the item was brought back ($why)")
    }

    /**
     * PROVES: as the parked edit above, but the key stays away for one sync more, in which the item's versions can be
     * read: that sync's drain runs while the vault does not read and the edit is still parked. Nothing of the item goes
     * then, and once the key is back the clear leaves the queue. The edit stands on the server and here, no put of the
     * item goes from the flagged row's revision, and no copy of the older text is made.
     *
     * RED TODAY: the drain sends a vault's puts whether or not its key is held (drain). With the flagged row still held,
     * sealQueuedAboveArchived finds the flagged base (flaggedBase), counts no archived version that opens (archivedTop),
     * reads no counter of the clear's own and lets it go: the clear goes from the old base over the edit the server
     * holds, and the server keeps it. "The peer's edit stands on the server" fails.
     *
     * GREEN WITH: the drain holds a put made over the kept flagged row while the vault does not read
     * (sealQueuedAboveArchived), and the first drain or judgment after it reads takes the sync's own clear out of the
     * queue (settleReplacedFlagged).
     */
    @Test
    fun aWaitingClear_aPeersEditParkedWhileTheVaultDoesNotRead_nothingGoesWhileItStillDoesNot_thenTheEditStands() {
        val flagged = clearWaits()
        val from = server.pushed.size
        keyWithdrawn()
        val edit = write(7)
        parkedInPlace(edit, flagged)
        keyWithdrawn()
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "a peer's edit parked while the vault did not read, the versions read again one sync before the key"
        val row = server.rows.getValue(x)
        assertEquals(passwordAt(7), passwordOfRow(row), "the peer's edit stands on the server ($why): ${rowLine(row)}")
        assertEquals(edit.rev, row.rev, "nothing goes over the edit on the server ($why)")
        assertEquals(emptyList(), putsOfTheItemSince(from).filter { it.baseItemRev == flagged.rev }.map { passwordOfPut(it) }, "no put of the item goes from the flagged row's revision ($why)")
        assertEquals(passwordAt(7), a.password(x), "the item holds the peer's edit here ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "no copy of the older text: the vault's copies stay exactly [version 5] ($why)")
    }

    /**
     * PROVES: as the deletion above, but the key stays away for one sync more: that sync's drain runs while the vault
     * does not read and the item is deleted here. Nothing of the item goes then, and once the key is back the clear
     * leaves the queue. The item stays deleted on the server and out of the device's list, no put of the item reaches the
     * server, and only the older-won line is said, once.
     *
     * RED TODAY: with the item deleted here, flaggedBase finds no row: nothing holds the clear, and the very next drain
     * sends it (drain), the key held or not, over the deletion. The server brings the item back. "The item stays deleted
     * on the server" fails.
     *
     * GREEN WITH: the drain holds a put made over the kept flagged row while the vault does not read
     * (sealQueuedAboveArchived), and the first drain or judgment after it reads compares the clear with the kept row and
     * takes it out of the queue (settleReplacedFlagged).
     */
    @Test
    fun aWaitingClear_theItemDeletedWhileTheVaultDoesNotRead_nothingGoesWhileItStillDoesNot_thenItStaysDeleted() {
        clearWaits()
        val from = server.pushed.size
        keyWithdrawn()
        server.tombstone(x)
        deletedInPlace()
        keyWithdrawn()
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "the item deleted elsewhere, served while the vault did not read, the key away one sync more"
        val row = server.rows.getValue(x)
        assertTrue(row.deleted, "the item stays deleted on the server ($why); the server holds ${rowLine(row)}")
        assertFalse(a.lists(x), "the item stays out of the device's list ($why)")
        assertEquals(emptyList(), putsOfTheItemSince(from).map { passwordOfPut(it) }, "no put of the item is sent ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else: nothing says the item was brought back ($why)")
    }

    /**
     * PROVES, a control: the person changes the item over the flagged row while the clear waits (the clear folds into the
     * person's put, which waits as the clear did); while the vault does not read, a pull serves a peer's edit in place
     * of the flagged row, and it is parked. The key is back and the item's versions can be read again. The person's
     * change is not lost: it stands on the server and here.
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
        keyWithdrawn()
        parkedInPlace(write(7), flagged)
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "the person's change over the flagged row, then a peer's edit parked while the vault did not read"
        val row = server.rows.getValue(x)
        assertEquals(personsPassword, passwordOfRow(row), "the person's change stands on the server ($why): ${rowLine(row)}")
        assertEquals(personsPassword, a.password(x), "the person's change stands here ($why)")
    }

    /**
     * PROVES, a control: the person changes the item over the flagged row while the clear waits (the clear folds into the
     * person's put, which waits as the clear did); while the vault does not read, a pull serves the item deleted
     * elsewhere. The key is back and the item's versions can be read again. The person's change is not lost: it brings
     * the item back, and stands on the server and here.
     *
     * TODAY: green: at the next drain the person's put goes over the deletion as any put does, and the server brings the
     * item back holding it.
     *
     * GREEN WITH: green: the put is held while the vault does not read and compared with the kept flagged row once it
     * reads; it holds other content, so it stays in the queue and goes as before (settleReplacedFlagged, ownClearOver).
     */
    @Test
    fun control_aPersonsChangeOverTheFlaggedRow_theItemServedDeletedWhileTheVaultDoesNotRead_thePersonsChangeIsNotLost() {
        val flagged = clearWaits()
        personChanges(flagged)
        keyWithdrawn()
        server.tombstone(x)
        deletedInPlace()
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "the person's change over the flagged row, then the item deleted elsewhere, served while the vault did not read"
        val row = server.rows.getValue(x)
        assertEquals(personsPassword, passwordOfRow(row), "the person's change stands on the server ($why): ${rowLine(row)}")
        assertEquals(personsPassword, a.password(x), "the person's change stands here ($why)")
    }

    private companion object {
        const val OLDER_WON_LINE = ItemCounterSeam.KIND + "/" + ItemCounterSeam.OLDER_WON
        const val SETTLE = 3
        const val QUIET = 4
        const val MINUTES_APART = 6 * 60_000L
    }
}
