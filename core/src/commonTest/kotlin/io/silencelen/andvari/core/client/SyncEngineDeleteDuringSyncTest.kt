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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A delete the person makes while a sync writes on its own, and two writers clearing one conflict flag at the same time,
 * on the sync engine (the engine of the iPhone app and the AutoFill vault). The rules are those of
 * DeleteDuringSyncItemEngineTest, the item engine's twin:
 * 1. No write the sync makes on its own goes over an item this device holds as deleted, or has a delete queued or taken
 *    for since that write was planned: the flag is dropped, the delete stands, and a copy of a newer version still owed
 *    goes by its own job, made once and said once. A clear answered with a deletion made elsewhere leaves the delete
 *    standing again, silently.
 * 2. A delete the server refuses because the item changed elsewhere first is said once, and the item shows as it stands
 *    on the server; a delete beaten only by the same content written again is sent again and stands, silently.
 * 3. A delete waiting here goes before any clear of the same item, and no clear goes after it.
 * 4. A second clear of the same flag makes no further copy of the older text (the writer answered with a conflict
 *    compares the displaced version with what its own clear carried, apart from the seal, the item counter and a shared
 *    vault's log head; another writer that meets such a flag makes no copy, says nothing, and clears it only on its
 *    second sync that sees the same flagged revision).
 *
 * The server here grades as the real one does: one revision count for the whole server; a put at a stale base is kept
 * and flagged, the displaced row handed back; a put over a deletion is answered with the deletion and brings the item
 * back unflagged; a delete at a stale base is refused with the live row and stores nothing; every applied or conflicting
 * answer is journaled (a refused delete sent again is answered with the row live then). Each device of a member dials it
 * on a link of its own ([Link]). Every assertion reads the server's rows, the changes it was sent, or a device's notices.
 *
 * Change an assertion only with a written security review.
 */
class SyncEngineDeleteDuringSyncTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long, name: String = "Router") = ItemDoc(type = "login", name = name, login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    /** A cache that says it is kept on disk, as a phone's is. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /** One device's way to the server, and what the test does to it. */
    private class Link {
        /** Every call fails with no answer while true. */
        var offline = false

        /** The item versions route fails with no answer while true. */
        var versionsDown = false

        /** Runs once, at this device's next read of [holdItem]'s versions, before the server answers it. */
        var hold: (suspend () -> Unit)? = null
        var holdItem: String? = null

        /** After the read [hold] ran at is answered, the versions route gives no answer ([versionsDown]). */
        var downAfterHold = false

        /** A push carrying a change this picks is applied by the server and its answer is lost on the way back, once. */
        var loseAnswerTo: ((Mutation) -> Boolean)? = null
        var lost = false

        /** Runs after the server answered a push, before the answer leaves. */
        var afterPush: ((List<Mutation>, List<MutationResult>) -> Unit)? = null

        /** Every change this device sent, in order, answered or not. */
        val tried = ArrayList<Mutation>()

        /** Each change whose answer reached this device, with that answer. */
        val handed = ArrayList<Pair<Mutation, MutationResult>>()
    }

    /** The server; see the class comment. */
    private class Server(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()

        /** Each item's archived rows, newest first. */
        val versions = HashMap<String, MutableList<WireItem>>()
        val grants = HashMap<String, WireGrant>()

        /** Every change any device sent that reached the server, in order. */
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
            rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: r, r, false, conflict && prev?.deleted != true, up.formatVersion, up.attachmentIds, up.blob)
            return if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = prev) else MutationResult(m.mutationId, "applied", r)
        }

        /** The answer to [m]: from the journal where it was answered before, else graded now. */
        fun answer(m: Mutation): MutationResult {
            pushed += m
            val done = journal[m.mutationId]
            if (done != null) {
                val live = rows[m.itemId]
                return if (m.op == "delete" && done.status == "conflict") done.copy(newItemRev = live?.rev, serverItem = live) else done
            }
            return apply(m).also { if (it.status == "applied" || it.status == "conflict") journal[m.mutationId] = it }
        }

        fun sync(userId: String, since: Long): SyncResponse =
            if (since == 0L) SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            else SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since }, emptyList())

        fun api(userId: String, link: Link): AndvariApi {
            val engine = MockEngine { req ->
                if (link.offline) throw IOException("offline")
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                val path = req.url.encodedPath
                val versionsOf = Regex("/api/v1/items/([^/]+)/versions").matchEntire(path)
                when {
                    path == "/api/v1/sync" ->
                        respond(json.encodeToString(SyncResponse.serializer(), sync(userId, req.url.parameters["since"]?.toLong() ?: 0L)), HttpStatusCode.OK, jsonHeaders)
                    path == "/api/v1/sync/push" -> {
                        val ms = json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()).mutations
                        link.tried += ms
                        val answers = ms.map { answer(it) }
                        link.afterPush?.invoke(ms, answers)
                        val lose = link.loseAnswerTo
                        if (lose != null && ms.any(lose)) {
                            link.loseAnswerTo = null
                            link.lost = true
                            throw IOException("no answer")
                        }
                        ms.zip(answers).forEach { link.handed += it }
                        respond(json.encodeToString(PushResponse.serializer(), PushResponse(rev, answers)), HttpStatusCode.OK, jsonHeaders)
                    }
                    versionsOf != null -> {
                        val id = versionsOf.groupValues[1]
                        val h = link.hold
                        var held = false
                        if (h != null && id == link.holdItem) {
                            link.hold = null
                            held = true
                            h()
                        }
                        if (link.versionsDown) throw IOException("no answer")
                        val list = versions[id].orEmpty().map { ItemVersion(it.rev, it.blob!!, it.formatVersion, it.updatedAt) }
                        if (held && link.downAfterHold) link.versionsDown = true
                        respond(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, list)), HttpStatusCode.OK, jsonHeaders)
                    }
                    else -> respond("""{"error":"not_found","message":"not_found"}""", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    // ==== the scene: the owner's shared vault "Family", written by two members, each on a device of their own ====

    private val owner = enroll("owner@example.com")
    private val members = listOf(enroll("member1@example.com"), enroll("member2@example.com"))
    private val nv = owner.buildCreateSharedVault("Family")
    private val v: String = nv.vaultId
    private val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))

    /** The vault key, as the real share gives it: the owner's wrap opened under the owner's key. */
    private val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))
    private val x: String = owner.newItemId()

    /** The engines' clock: it moves only when a test moves it. */
    private var now = 1_763_164_800_000L

    init {
        for (m in members) server.grants[m.userId] = WireGrant(v, m.userId, "writer", Envelope.sealB64(crypto, m.uvkCopyForPlatformWrap(), vk, Ad.vk(v, m.userId)), 3, null)
    }

    /** A member's device: a real sync engine over a durable cache of its own, past its first pull. */
    private inner class Dev(val account: Account) {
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

        /** The person deletes [itemId]; the outcome is not judged. */
        fun remove(itemId: String) {
            runBlocking { runCatching { engine.remove(itemId) } }
        }

        /** The person saves [doc] as [itemId] in the shared vault; the outcome is not judged. */
        fun save(itemId: String, doc: ItemDoc) {
            runBlocking { runCatching { engine.save(itemId, doc, v) } }
        }

        fun shown(itemId: String): ItemDoc? = engine.open(itemId)?.doc

        fun password(itemId: String): String? = shown(itemId)?.login?.password

        fun lists(itemId: String): Boolean = engine.items().any { it.itemId == itemId }

        fun said(): List<String> = DeleteDuringSyncSeam.said(engine)

        fun putsOf(itemId: String, from: Int = 0): List<Mutation> = link.tried.drop(from).filter { it.itemId == itemId && it.op == "put" }

        fun clearsAnsweredConflict(): List<Mutation> = link.handed.filter { (m, r) -> m.itemId == x && m.op == "put" && r.status == "conflict" }.map { it.first }
    }

    private val a = Dev(members[0])

    /** A co-writer's version [n] of [itemId] at counter [k], sealed in the test, as the live row. */
    private fun write(n: Long, k: Long = n, itemId: String = x, name: String = "Router", conflict: Boolean = false): WireItem =
        server.write(itemId, sealWithCounter(crypto, vk, v, itemId, itemAt(n, name), k.toString()), conflict)

    /** The server writes its archived version of the item at counter [k] back as the live row, with the flag. */
    private fun replay(k: Long): WireItem {
        val old = server.versions[x].orEmpty().firstOrNull { counterOf(it) == k } ?: throw AssertionError("rig: the server keeps no version of the item at counter $k")
        return server.write(x, old.blob!!, conflict = true)
    }

    private fun counterOf(row: WireItem): Long? = runCatching { counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!) }.getOrNull()

    /** [row] opened in the test under the vault key, as a member opens it; null when it does not open. */
    private fun open(row: WireItem?): ItemDoc? {
        val blob = row?.blob ?: return null
        return runCatching {
            Json { ignoreUnknownKeys = true }.decodeFromString(ItemDoc.serializer(), Envelope.openB64(crypto, vk, blob, Ad.item(v, row.itemId, row.formatVersion)).decodeToString())
        }.getOrNull()
    }

    private fun passwordOfRow(row: WireItem?): String? = open(row)?.login?.password

    private fun passwordOfPut(m: Mutation): String? = m.item?.let { up -> passwordOfRow(WireItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)) }

    /** The ids of the vault's rows written by the scene itself (other items): never a copy. */
    private val others = HashSet<String>()

    /** The live rows of the vault other than the item and the scene's other items, each as its password: its copies. */
    private fun copies(): List<String?> = server.rows.values.filter { !it.deleted && it.itemId != x && it.itemId !in others }.map { passwordOfRow(it) }

    private fun rowLine(row: WireItem? = server.rows[x]): String = when {
        row == null -> "no row"
        row.deleted -> "a deletion at rev ${row.rev}"
        else -> "a live row at rev ${row.rev}${if (row.conflict) ", flagged" else ""}, ${passwordOfRow(row)}"
    }

    private fun rowsLine(): String = "the item: ${rowLine()}; copies: ${copies()}"

    private fun isCopyPut(m: Mutation): Boolean = m.op == "put" && m.itemId != x && m.vaultId == v && passwordOfPut(m) == passwordAt(5)

    private fun assertDeleted(d: Dev, why: String) {
        val row = server.rows[x]
        assertTrue(row != null && row.deleted, "the item stays deleted on the server ($why); the server holds ${rowLine(row)}")
        assertFalse(d.lists(x), "the item stays out of the device's list ($why)")
    }

    private fun assertNoPutOfTheItemSince(from: Int, why: String) {
        val late = server.pushed.drop(from).filter { it.itemId == x && it.op == "put" }
        assertTrue(late.isEmpty(), "no write of the sync lands on the item after the delete ($why); puts of the item the server was sent after it: ${late.size}, ${late.map { passwordOfPut(it) }}")
    }

    private fun assertNewerCopiedOnce(why: String) {
        assertEquals(1, copies().count { it == passwordAt(5) }, "exactly one copy holds the newer version ($why): ${rowsLine()}")
    }

    /** [d] sees the item at counter 2, then at 5: it holds version 5. */
    private fun heldAt5After2(d: Dev) {
        write(2)
        d.sync()
        write(5)
        d.sync()
        assertEquals(passwordAt(5), d.password(x), "rig: the device holds the item at counter 5")
    }

    /** [d] holds version 5, then pulls the older version 2 flagged while the item's versions cannot be read. */
    private fun clearWaits(d: Dev) {
        heldAt5After2(d)
        replay(2)
        d.link.versionsDown = true
        d.syncs(SETTLE)
        assertEquals(1, copies().count { it == passwordAt(5) }, "rig: the copy of version 5 is on the server: ${rowsLine()}")
        assertTrue(server.rows.getValue(x).conflict, "rig: the item is still flagged on the server: its clear waits")
        assertTrue(d.cache.pending().any { it.itemId == x && it.op == "put" }, "rig: the sync's own clear waits in the device's queue")
    }

    /** [d] pulls the item at counter 4; then a co-writer's real edit (version 5) lands, not pulled here. */
    private fun editedElsewhereAfter4(d: Dev) {
        write(4)
        d.sync()
        write(5)
    }

    private fun ownEdit(d: Dev): ItemDoc {
        val doc = d.shown(x) ?: throw AssertionError("rig: the device shows the item")
        return doc.copy(login = doc.login?.copy(password = OWN_EDIT))
    }

    // ==== rule 1 and 3: a delete while the sync writes on its own ====

    /**
     * PROVES: the pull road, a delete queued here while the sync's own clear waits (the item's versions cannot be read):
     * the item stays deleted on the server and out of the list, no put of the item reaches the server after the delete,
     * one copy of version 5, and only the older-won line, once.
     *
     * RED TODAY: this engine's delete does not fold the waiting clear: the queue sends the clear first, then the delete
     * from the flagged revision, which the clear has just moved past; the server refuses the delete and the device drops
     * it without a word. "No write of the sync lands on the item after the delete" fails.
     */
    @Test
    fun pullRoad_aDeleteQueuedHere_whileTheSyncsOwnClearWaits_staysDeleted_andNoClearFollowsIt() {
        clearWaits(a)
        val from = server.pushed.size
        a.link.offline = true
        a.remove(x)
        a.link.offline = false
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "a delete queued here while the sync's own clear waited"
        assertNoPutOfTheItemSince(from, why)
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    /**
     * PROVES: the pull road, a delete made here online while the sync's own clear waits. The same end as above.
     *
     * RED TODAY: the delete waits behind the clear (every row of the item waits while its versions cannot be read), then
     * goes after it and is refused, as above. "No write of the sync lands on the item after the delete" fails.
     */
    @Test
    fun pullRoad_aDeleteMadeHereOnline_whileTheSyncsOwnClearWaits_staysDeleted_andNoClearFollowsIt() {
        clearWaits(a)
        val from = server.pushed.size
        a.remove(x)
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "a delete made here online while the sync's own clear waited"
        assertNoPutOfTheItemSince(from, why)
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    /**
     * PROVES: the pull road, a deletion made elsewhere and pulled here as a tombstone while the sync's own clear waits:
     * the clear never goes, the server's row stays the deletion, one copy of version 5, the older-won line once.
     *
     * RED TODAY: the waiting clear goes once the versions can be read and brings the item back with version 2. "No write
     * of the sync lands on the item after the delete" fails.
     */
    @Test
    fun pullRoad_aDeletionServedAsATombstone_whileTheSyncsOwnClearWaits_theClearNeverGoes() {
        clearWaits(a)
        val tomb = server.tombstone(x)
        a.sync()
        assertTrue(a.engine.envelopes().none { it.itemId == x && !it.deleted }, "rig: the device pulled the tombstone: it holds no live row of the item")
        val from = server.pushed.size
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "a tombstone pulled while the sync's own clear waited"
        assertNoPutOfTheItemSince(from, why)
        assertEquals(tomb.rev, server.rows[x]?.rev, "the server's row stays the deletion it was ($why): ${rowLine()}")
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    /**
     * PROVES: the pull road, a deletion made elsewhere between the sync planning its clear and sending it: after the
     * syncs the item stays deleted, one copy of version 5, the older-won line once, and nothing else is said.
     *
     * RED TODAY: the clear brings the item back live with version 2. "The item stays deleted on the server" fails.
     */
    @Test
    fun pullRoad_aDeletionMadeElsewhere_betweenTheClearsPlanAndItsSend_theDeleteStands_silently() {
        heldAt5After2(a)
        replay(2)
        var tomb: WireItem? = null
        a.link.holdItem = x
        a.link.hold = { tomb = server.tombstone(x) }
        a.syncs(QUIET)

        val why = "a deletion made elsewhere while the sync sealed its clear"
        assertNotNull(tomb, "rig: the item was deleted elsewhere while the device sealed its clear")
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    /**
     * PROVES: the push-answer road: the device's own edit of version 4 is kept flagged over a co-writer's version 5, which
     * the device copies; a deletion made elsewhere lands between the device planning the flag's clear and sending it.
     * After the syncs the item stays deleted, version 5 is copied once, and nothing is said.
     *
     * RED TODAY: the clear brings the item back live with the device's edit. "The item stays deleted on the server" fails.
     */
    @Test
    fun pushRoad_aDeletionMadeElsewhere_betweenTheClearsPlanAndItsSend_theDeleteStands_silently() {
        editedElsewhereAfter4(a)
        var tomb: WireItem? = null
        a.link.holdItem = x
        a.link.hold = { tomb = server.tombstone(x) }
        a.save(x, ownEdit(a))
        a.syncs(QUIET)

        val why = "the push answer's flag, a deletion made elsewhere while the sync sealed its clear"
        assertNotNull(tomb, "rig: the item was deleted elsewhere while the device sealed its clear")
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    /**
     * PROVES: the push-answer road, a delete made here while the flag's clear waits: the item stays deleted, no put of
     * the item after the delete, version 5 copied once, nothing said.
     *
     * RED TODAY: the clear goes first and the delete, from the flagged revision, is refused and dropped. "No write of the
     * sync lands on the item after the delete" fails.
     */
    @Test
    fun pushRoad_aDeleteMadeHere_whileTheClearWaits_staysDeleted_andNoClearFollowsIt() {
        editedElsewhereAfter4(a)
        // The clear is planned on an answered read of the item's history; every read of the versions after it (the
        // floor's) gets no answer, so the clear waits in the queue.
        a.link.holdItem = x
        a.link.hold = {}
        a.link.downAfterHold = true
        a.save(x, ownEdit(a))
        a.syncs(SETTLE)
        assertTrue(a.cache.pending().any { it.itemId == x && it.op == "put" }, "rig: the flag's clear waits in the device's queue")
        val from = server.pushed.size
        a.remove(x)
        a.link.versionsDown = false
        a.syncs(QUIET)

        val why = "a delete made here while the push answer's clear waited"
        assertNoPutOfTheItemSince(from, why)
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    /**
     * PROVES: the held copy's road: the copy of version 5 is applied and its answer lost, so it is still owed here when
     * the person deletes the item. After the syncs the item stays deleted, no put of the item after the delete, the copy
     * of version 5 is on the server once, and the older-won line is said once.
     *
     * TODAY: green at this base, as on the item engine: the copy's job ends on its own answer and says the line once.
     * It must stay green.
     */
    @Test
    fun heldCopyRoad_aDeleteMadeHere_whileTheCopyIsStillOwed_staysDeleted_theCopyGoesOnce() {
        heldAt5After2(a)
        replay(2)
        a.link.loseAnswerTo = { isCopyPut(it) }
        repeat(SETTLE) { if (!a.link.lost) a.sync() }
        assertTrue(a.link.lost, "rig: the copy's put was applied and its answer lost")
        val from = server.pushed.size
        a.remove(x)
        a.syncs(QUIET)

        val why = "a delete made here while the held copy was still owed"
        assertNoPutOfTheItemSince(from, why)
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    // ==== rule 2 ====

    /**
     * PROVES: a delete the server refuses because a real edit landed first is said once (a notice of the kind the seam
     * names, in the item's vault), the item shows as it stands on the server (version 5), the other item's edit queued
     * with it still lands, and nothing else is said.
     *
     * RED TODAY: the refused delete is dropped without a word. "A delete the server refused is said once" fails.
     */
    @Test
    fun aDeleteTheServerRefuses_becauseARealEditLandedFirst_isSaidOnce_andTheItemShowsTheEdit() {
        val y = owner.newItemId()
        others += y
        write(4)
        write(1, itemId = y, name = "Another login")
        a.sync()
        write(5)
        assertEquals(passwordAt(4), a.password(x), "rig: the device still holds version 4")
        a.link.offline = true
        val other = a.shown(y) ?: throw AssertionError("rig: the device shows the other item")
        a.save(y, other.copy(login = other.login?.copy(password = OTHER_EDIT)))
        a.remove(x)
        a.link.offline = false
        a.syncs(QUIET)

        val why = "a delete refused because a real edit landed first"
        assertFalse(server.rows.getValue(x).deleted, "rig: the server kept the item")
        val refused = DeleteDuringSyncSeam.refused(a.engine)
        assertEquals(1, refused.size, "a delete the server refused is said once ($why); the device said ${a.said()}")
        assertEquals(v, refused.single().vaultId, "in the item's vault ($why)")
        assertTrue(refused.single().count == null || refused.single().count == 1, "about one delete ($why)")
        assertEquals(passwordAt(5), a.password(x), "the item shows as it stands on the server ($why)")
        assertEquals(OTHER_EDIT, passwordOfRow(server.rows[y]), "nothing else is dropped: the other item's edit lands ($why)")
        assertEquals(listOf(DeleteDuringSyncSeam.REFUSED_DELETE_KIND), a.said(), "nothing else is said ($why)")
    }

    /**
     * PROVES: a delete beaten only by a clean-up (another writer wrote the same document again at a new counter, between
     * the device's view and its delete) is sent again from the current revision and stands: deleted on the server and out
     * of the list, no copy, nothing said.
     *
     * RED TODAY: the delete answered with a conflict is dropped and the item comes back at the next pull. "The item stays
     * deleted on the server" fails.
     */
    @Test
    fun aDeleteBeatenOnlyByACleanUp_isSentAgain_andStands_silently() {
        write(4)
        a.sync()
        write(4, k = 5)
        a.remove(x)
        a.syncs(QUIET)

        val why = "a delete beaten only by the same document written again"
        assertDeleted(a, why)
        assertEquals(emptyList(), copies(), "no copy ($why)")
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    /**
     * PROVES: a delete never loses to this device's own earlier unsent edit of the same item. Offline, the device edits
     * the item and deletes it; another item's change lands meanwhile; back online, the item is deleted on the server,
     * nothing is said, and nothing comes back.
     *
     * RED TODAY: this engine's delete does not fold the unsent edit: the edit goes first and moves the item's revision,
     * and the delete from the older revision is refused and dropped. "The item stays deleted on the server" fails.
     */
    @Test
    fun anOfflineEditThenADeleteOfTheSameItem_theDeleteStands_nothingSaid_nothingComesBack() {
        write(4)
        a.sync()
        a.link.offline = true
        a.save(x, ownEdit(a))
        a.remove(x)
        a.link.offline = false
        val y = owner.newItemId()
        others += y
        write(1, itemId = y, name = "Another login")
        a.syncs(QUIET)

        val why = "an offline edit, then a delete of the same item"
        assertDeleted(a, why)
        assertEquals(emptyList(), copies(), "nothing of the item comes back as a copy ($why)")
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    // ==== rule 4 ====

    /**
     * Device [a] (member 1) holds version 5; device b (member 2) holds only version 2. Both meet version 2 flagged. While
     * [a] seals its clear, [during] runs (by default b syncs whole: it pulls the flag and [a]'s copy, and its clear lands
     * first). Answers b.
     */
    private fun twoClears(during: (suspend (Dev) -> Unit)? = null, before: () -> Unit = {}): Dev {
        write(2)
        a.sync()
        val b = Dev(members[1])
        write(5)
        a.sync()
        assertEquals(passwordAt(5), a.password(x), "rig: the first device holds version 5")
        assertEquals(passwordAt(2), b.password(x), "rig: the second device holds version 2")
        replay(2)
        a.link.holdItem = x
        a.link.hold = { if (during != null) during(b) else runCatching { b.engine.sync() } }
        before()
        repeat(SETTLE) { if (a.link.hold != null) a.sync() }
        assertTrue(a.link.hold == null, "rig: the first device sealed its clear")
        return b
    }

    /**
     * PROVES: two clears of one flag, the other device's first: no copy of the older text anywhere; the copies are exactly
     * [version 5]; the item ends unflagged; the device whose clear lost clears at most once more; it says the older-won
     * line once; the other says nothing.
     *
     * RED TODAY: the conflict answer to the second clear makes a copy of the other clear's older text. "The vault's copies
     * are exactly [version 5]" fails.
     */
    @Test
    fun twoClears_theOtherLandsFirst_noCopyOfTheOlderText_theNewerCopiedOnce_andItEnds() {
        val b = twoClears()
        assertTrue(b.link.handed.any { (m, r) -> m.itemId == x && m.op == "put" && r.status == "applied" }, "rig: the other device's clear landed first")
        val conflicted = a.clearsAnsweredConflict()
        assertEquals(1, conflicted.size, "rig: the first device's clear was answered with a conflict")
        val afterConflict = a.link.tried.indexOf(conflicted.single()) + 1
        repeat(QUIET) {
            a.sync()
            b.sync()
        }

        val why = "two clears of one flag, the other device's first"
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies are exactly [the newer version] ($why): ${rowsLine()}")
        assertFalse(server.rows.getValue(x).conflict, "the item ends unflagged ($why)")
        assertTrue(a.putsOf(x, afterConflict).size <= 1, "the device whose clear lost clears at most once more ($why): ${a.putsOf(x, afterConflict).size}")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the first device says the older-won line once, and nothing else ($why)")
        assertEquals(emptyList(), b.said(), "the other device says nothing ($why)")
    }

    /**
     * PROVES, the control: a third writer's real edit (version 7) lands in that window instead; the clear displaces it, so
     * it is kept once as a copy, beside the copy of version 5, with no copy of the older text; the item ends unflagged; the
     * older-won line is said once.
     *
     * TODAY: green (an ordinary conflict, its copy owed); it must stay green.
     */
    @Test
    fun twoClears_control_aRealEditDisplacedInstead_isCopiedOnce() {
        heldAt5After2(a)
        replay(2)
        a.link.holdItem = x
        a.link.hold = { write(7) }
        a.syncs(QUIET)

        val why = "a real edit displaced by the device's clear"
        assertEquals(1, copies().count { it == passwordAt(7) }, "the displaced edit is kept once, as a copy ($why): ${rowsLine()}")
        assertNewerCopiedOnce(why)
        assertEquals(0, copies().count { it == passwordAt(2) }, "no copy of the older text ($why): ${rowsLine()}")
        assertFalse(server.rows.getValue(x).conflict, "the item ends unflagged ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else ($why)")
    }

    /**
     * PROVES: the loser never returns (its clear is applied, its answer lost, and it never syncs again). The other device
     * alone ends the mark: on its first sync that meets it, it sends nothing; on its second it clears; no copy, no line;
     * the copies stay exactly [version 5].
     *
     * RED TODAY: on its first sync the other device copies the flagged older text and clears at once. "On its first sync
     * that meets the flag, the other device sends nothing" fails.
     */
    @Test
    fun twoClears_theLoserNeverReturns_theOtherEndsTheMarkOnItsSecondSync_noCopy_noLine() {
        val b = twoClears(before = { a.link.loseAnswerTo = { it.itemId == x && it.op == "put" } })
        assertTrue(a.link.lost, "rig: the first device's clear was applied and its answer lost")
        assertTrue(server.rows.getValue(x).conflict, "rig: the second clear left the item flagged")
        val t = b.link.tried.size
        b.sync()
        val first = b.link.tried.drop(t)

        val why = "the device whose clear lost never returns"
        assertEquals(emptyList(), first.map { if (it.itemId == x) "a clear" else "a copy, ${passwordOfPut(it)}" }, "on its first sync that meets the flag, the other device sends nothing ($why)")
        b.sync()
        assertFalse(server.rows.getValue(x).conflict, "the other device ends the mark on its second sync ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies stay exactly [the newer version] ($why): ${rowsLine()}")
        assertEquals(emptyList(), b.said(), "the other device says nothing ($why)")
    }

    /**
     * PROVES: the bound. A server flags the item again after every put of it that lands (the put written back as the live
     * row with the flag). Over six syncs the device sends at most one clear of the item per sync, never a copy, and says
     * nothing.
     *
     * RED TODAY: every new flagged revision gets a copy of its own text. "Never a copy" fails.
     */
    @Test
    fun aServerThatFlagsTheItemAgainAtEveryRound_costsAtMostOneClearPerSync_neverACopyOrALine() {
        write(4)
        a.sync()
        server.write(x, server.rows.getValue(x).blob!!, conflict = true)
        a.link.afterPush = { ms, rs ->
            for ((m, r) in ms.zip(rs)) {
                val up = m.item
                if (m.itemId == x && m.op == "put" && up != null && (r.status == "applied" || r.status == "conflict")) server.write(x, up.blob, conflict = true)
            }
        }
        val perSync = ArrayList<Int>()
        repeat(ROUNDS) {
            val t = a.link.tried.size
            a.sync()
            perSync += a.putsOf(x, t).size
        }

        val why = "a server that flags the item again at every round"
        assertTrue(perSync.all { it <= 1 }, "at most one clear of the item per sync ($why): $perSync")
        assertEquals(emptyList(), copies(), "never a copy ($why): ${rowsLine()}")
        assertEquals(emptyList(), a.said(), "never a line ($why)")
    }

    // ==== controls ====

    /**
     * PROVES, a control: a delete with no race is deleted and nothing is said.
     *
     * TODAY: green; it must stay green.
     */
    @Test
    fun control_aDeleteWithNoRace_isDeleted_andNothingIsSaid() {
        write(4)
        a.sync()
        a.remove(x)
        a.syncs(2)
        assertDeleted(a, "a delete with no race")
        assertEquals(emptyList(), a.said(), "nothing is said (a delete with no race)")
    }

    /**
     * PROVES, a control: one device clears the flag alone, as today: one clear, the item unflagged, the copy of version 5
     * once, the older-won line once and nothing else.
     *
     * TODAY: green; it must stay green.
     */
    @Test
    fun control_aFlagClearedAlone_goesOnce_theNewerCopiedOnce_andTheLineSaidOnce() {
        heldAt5After2(a)
        replay(2)
        val t = a.link.tried.size
        a.syncs(QUIET)

        val why = "one device clearing the flag alone"
        assertEquals(1, a.putsOf(x, t).size, "one clear of the item ($why)")
        assertFalse(server.rows.getValue(x).conflict, "the item ends unflagged ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies are exactly [the newer version] ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else ($why)")
    }

    /**
     * PROVES, a control: an ordinary conflict copy still goes as today: the device's edit at a stale base is the item,
     * unflagged at the end, the displaced version 5 is kept once as a copy, and nothing is said.
     *
     * TODAY: green; it must stay green.
     */
    @Test
    fun control_anOrdinaryConflictCopy_ofThisDevicesEditAtAStaleBase_goesAsToday() {
        editedElsewhereAfter4(a)
        a.save(x, ownEdit(a))
        a.syncs(QUIET)

        val why = "an ordinary conflict"
        assertEquals(listOf(passwordAt(5)), copies(), "the displaced version is kept once, as a copy ($why)")
        val row = server.rows.getValue(x)
        assertFalse(row.conflict, "the item ends unflagged ($why)")
        assertEquals(OWN_EDIT, passwordOfRow(row), "the item holds the device's edit ($why)")
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    private companion object {
        const val OLDER_WON_LINE = ItemCounterSeam.KIND + "/" + ItemCounterSeam.OLDER_WON
        const val OWN_EDIT = "the password this device wrote"
        const val OTHER_EDIT = "the other item's new password"
        const val SETTLE = 3
        const val QUIET = 4
        const val ROUNDS = 6
        const val MINUTES_APART = 6 * 60_000L
    }
}
