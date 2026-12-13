package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.MutationResult
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.PushResponse
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Audit 2026-09-13 — the "queue that cannot drain" rows (H03, H19), the G23 finish (H17,
 * H18) and the natives' missing "added" notice (H71), pinned against the REAL Account crypto
 * and a fake server (the SyncEngineLifecycleTest MockEngine style). Web twins: the
 * `rejected` / bisect cases in store.offline-writes.test.ts.
 *
 * The defect these guard: one queue row the server could never accept (a put whose
 * attachment refs a peer's delete had swept; a 200-row import chunk over the 8 MiB body cap)
 * used to make EVERY later sync throw at the same batch BEFORE its pull, so the device
 * stopped receiving anything until a sign-out that also wiped every other queued edit.
 */
class SyncEngineQueueDrainTest {

    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)
    private val doc = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = "hunter2"))

    private fun enroll(email: String): Account {
        val recovery = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val fp = Escrow.fingerprint(crypto, recovery.publicKey)
        return Account.enroll("test-invite", email, email, "pw $email", kdf, recovery.publicKey, fp, "test-device", crypto).account
    }

    /** An in-memory cache that CLAIMS durability — the H18 success-as-QUEUED gate, without SQLite. */
    private class DurableFakeCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /** Fake server: sync queue + the push refusal knobs this suite needs. */
    private class FakeServer {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val queue = ArrayDeque<SyncResponse>()
        val pushes = mutableListOf<List<Mutation>>()
        var syncs = 0
        var rev = 1L

        /** Every request throws a transport IOException while true. */
        var offline = false
        /** Answer the next push normally, then go offline (the reconcile pull dies). */
        var offlineAfterNextPush = false

        /** Per-row `rejected` (the H03 server amendment): itemId → reason. */
        val rejectItems = mutableMapOf<String, String>()

        /** Pre-H03 server shape: a batch containing any of these itemIds 400s WHOLE. */
        val refuseBatchIfContains = mutableSetOf<String>()

        /** App.kt body cap twin: a push body over this many bytes 413s before the handler. */
        var refuseBodyOverBytes: Long? = null

        /** R39: answer every push with this HTTP status (a 5xx / 429 — TRANSIENT, never a verdict). */
        var refuseWithStatus: HttpStatusCode? = null

        /** A13 review RF4: runs while an attachment upload is in flight — what a concurrent pull could change meanwhile. */
        var onUpload: (() -> Unit)? = null

        fun applied(): Set<String> = pushes.flatten().map { it.itemId }.filter { it !in rejectItems && it !in refuseBatchIfContains }.toSet()

        /**
         * H37: the server's ITEM rows, so a push is graded the way Service.applyPut grades it
         * rather than by a canned "applied". Two properties matter and only the real shape has
         * them: [rev] is GLOBAL (Repo.nextRev = the rowid of the `changes` table — every write
         * by anyone advances it), and the conflict test is `m.baseItemRev < existing.rev`
         * against that global value. A per-item counter would let a second queued put "match"
         * and hide exactly the defect H37 is about. `serverItem` is the DISPLACED row, complete
         * with its real blob, so the client can actually decrypt and materialize the copy.
         */
        val itemRows = mutableMapOf<String, WireItem>()

        private fun applyMutation(m: Mutation): MutationResult {
            val existing = itemRows[m.itemId]
            val newRev = ++rev
            if (m.op == "delete") {
                if (existing == null || existing.deleted) return MutationResult(m.mutationId, "applied")
                if (m.baseItemRev < existing.rev) return MutationResult(m.mutationId, "conflict", existing.rev, serverItem = existing)
                itemRows[m.itemId] = existing.copy(rev = newRev, deleted = true, blob = null, attachmentIds = emptyList())
                return MutationResult(m.mutationId, "applied", newRev)
            }
            val up = m.item ?: return MutationResult(m.mutationId, "applied", newRev)
            val conflict = existing != null && (m.baseItemRev < existing.rev || existing.deleted)
            itemRows[m.itemId] = WireItem(
                m.itemId, m.vaultId, newRev, existing?.createdAt ?: 0, newRev, false, conflict,
                up.formatVersion, up.attachmentIds, up.blob,
            )
            return if (conflict) MutationResult(m.mutationId, "conflict", newRev, serverItem = existing)
            else MutationResult(m.mutationId, "applied", newRev)
        }

        fun api(): AndvariApi {
            val engine = MockEngine { req ->
                if (offline) throw IOException("offline")
                val path = req.url.encodedPath
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                fun ok(body: String) = respond(body, HttpStatusCode.OK, jsonHeaders)
                fun err(status: HttpStatusCode, code: String) = respond("""{"error":"$code","message":"$code"}""", status, jsonHeaders)
                when (path) {
                    "/api/v1/sync" -> {
                        syncs++
                        val resp = queue.removeFirstOrNull() ?: SyncResponse(rev, false, emptyList(), emptyList(), emptyList(), emptyList())
                        rev = maxOf(rev, resp.rev)
                        ok(json.encodeToString(SyncResponse.serializer(), resp))
                    }
                    "/api/v1/sync/push" -> {
                        val bytes = req.body.toByteArray()
                        val cap = refuseBodyOverBytes
                        val transient = refuseWithStatus
                        if (transient != null) {
                            err(transient, "transient_${transient.value}")
                        } else if (cap != null && bytes.size > cap) {
                            err(HttpStatusCode.PayloadTooLarge, "body_too_large")
                        } else {
                            val body = json.decodeFromString(PushRequest.serializer(), bytes.decodeToString())
                            if (body.mutations.any { it.itemId in refuseBatchIfContains }) {
                                err(HttpStatusCode.BadRequest, "unknown_attachment")
                            } else {
                                pushes.add(body.mutations)
                                if (offlineAfterNextPush) { offlineAfterNextPush = false; offline = true }
                                val results = body.mutations.map { m ->
                                    val reason = rejectItems[m.itemId]
                                    if (reason != null) MutationResult(m.mutationId, "rejected", reason = reason)
                                    else applyMutation(m)
                                }
                                ok(json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                            }
                        }
                    }
                    else -> if (path.startsWith("/api/v1/attachments/")) {
                        onUpload?.invoke()
                        val q = req.url.parameters
                        ok("""{"attachmentId":"${path.substringAfterLast('/')}","itemId":"${q["itemId"]}","vaultId":"${q["vaultId"]}","size":1,"sha256":"00"}""")
                    } else {
                        err(HttpStatusCode.NotFound, "not_found")
                    }
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    private class Seed(val account: Account, val server: FakeServer, val engine: SyncEngine, val cache: VaultCache)

    /** An enrolled member past its first pull (cursor 5), personal vault row delivered. */
    private fun seeded(cache: VaultCache = InMemoryVaultCache()): Seed {
        val account = enroll("member@example.com")
        val server = FakeServer()
        val engine = SyncEngine(server.api(), account, cache)
        server.queue.add(SyncResponse(5, true, listOf(WireVault(account.personalVaultId, "personal", 1, "", 0)), emptyList(), emptyList(), emptyList()))
        runBlocking { engine.sync() }
        return Seed(account, server, engine, cache)
    }

    private fun planned(name: String, noteBytes: Int = 0): CsvImport.PlannedItem {
        val d = if (noteBytes > 0) doc.copy(name = name, notes = "x".repeat(noteBytes)) else doc.copy(name = name)
        return CsvImport.PlannedItem(crypto.let { io.silencelen.andvari.core.crypto.Bytes.uuidV4FromBytes(it.randomBytes(16)) }, d)
    }

    // ==== H03: the server's per-row `rejected` verdict ====

    @Test
    fun rejectedRow_isDroppedSiblingsLandAndThePullProceeds() = runBlocking<Unit> {
        val s = seeded()
        val good = planned("good")
        val poison = planned("poison")
        s.server.rejectItems[poison.itemId] = "unknown_attachment"
        val syncsBefore = s.server.syncs

        s.engine.importAll(listOf(good, poison))

        assertEquals(1, s.server.pushes.size, "one batch carried both rows")
        assertTrue(s.cache.pending().isEmpty(), "the rejected row is dropped durably, not left at the head of the queue")
        assertEquals(syncsBefore + 1, s.server.syncs, "the drain proceeded to the pull")
        val n = s.engine.notices().single()
        assertEquals("write-rejected", n.kind)
        assertEquals(1, n.parkedCount)
        assertEquals("unknown_attachment", n.reason)
        // And the queue is not wedged: the next cycle sends nothing and pulls again.
        s.engine.sync()
        assertEquals(1, s.server.pushes.size)
        assertEquals(syncsBefore + 2, s.server.syncs)
    }

    @Test
    fun directSave_ofARejectedRow_throwsTheHonestReason() = runBlocking<Unit> {
        val s = seeded()
        val id = "11111111-2222-4333-8444-555555555555"
        s.server.rejectItems[id] = "attachment_mismatch"

        val e = assertFailsWith<ApiException> { s.engine.saveWithUploads(null, doc, emptyList(), newItemId = id) }
        assertEquals(400, e.status)
        assertEquals("attachment_mismatch", e.code)
        assertEquals(HouseholdCopy.SAVE_REJECTED_ATTACHMENT, HouseholdCopy.forSaveError(e))
        assertTrue(s.cache.pending().isEmpty())
        assertNull(s.engine.item(id), "nothing is projected for a row the server refused")
        assertEquals("write-rejected", s.engine.notices().single().kind)
        // The verdict is consumed by the save that sent it — a later background cycle is clean.
        s.engine.sync()
        assertEquals("write-rejected", s.engine.notices().single().kind)
    }

    // ==== H03 fallback / H19: a whole-batch refusal is bisected, never re-sent forever ====

    @Test
    fun legacyWholeBatch400_isBisectedDownToThePoisonRow() = runBlocking<Unit> {
        val s = seeded()
        val items = (1..5).map { planned("item $it") }
        val poison = items[2]
        s.server.refuseBatchIfContains.add(poison.itemId)

        s.engine.importAll(items)

        assertTrue(s.cache.pending().isEmpty(), "the poison row was isolated and dropped; nothing stays queued")
        assertEquals(items.filter { it !== poison }.map { it.itemId }.toSet(), s.server.applied(), "every healthy sibling landed")
        val n = s.engine.notices().single()
        assertEquals("write-rejected", n.kind)
        assertEquals(1, n.parkedCount)
        assertEquals("unknown_attachment", n.reason)
        // The bisect never re-sends a row the server already applied more than the dedup
        // window absorbs: each healthy id was applied exactly once.
        assertEquals(4, s.server.pushes.flatten().size)
    }

    @Test
    fun oversizedRow413_isDroppedAloneAndTheQueueDrains() = runBlocking<Unit> {
        val s = seeded()
        s.server.refuseBodyOverBytes = 600_000
        val small1 = planned("small 1")
        val big = planned("big", noteBytes = 700_000)
        val small2 = planned("small 2")

        s.engine.importAll(listOf(small1, big, small2))

        assertTrue(s.cache.pending().isEmpty(), "the over-cap row is dropped, not left at the head of the queue")
        assertEquals(setOf(small1.itemId, small2.itemId), s.server.applied())
        val n = s.engine.notices().single()
        assertEquals("write-rejected", n.kind)
        assertEquals("body_too_large", n.reason)
        // Later edits are no longer stuck behind it.
        s.engine.save(null, doc.copy(name = "after"))
        assertTrue(s.cache.pending().isEmpty())
    }

    @Test
    fun batches_areBoundedByEncodedBytesNotOnlyByCount() = runBlocking<Unit> {
        val s = seeded()
        val twoMiB = 2 * 1024 * 1024
        val items = (1..3).map { planned("big $it", noteBytes = twoMiB) }

        s.engine.importAll(items)

        assertEquals(2, s.server.pushes.size, "three ~2.7 MiB rows split under the 6 MiB soft cap: [2, 1]")
        assertEquals(listOf(2, 1), s.server.pushes.map { it.size })
        for (p in s.server.pushes) {
            val bytes = p.sumOf { (it.item?.blob?.length ?: 0).toLong() }
            assertTrue(bytes <= SyncEngine.PUSH_BODY_SOFT_CAP_BYTES, "batch blob bytes $bytes under the soft cap")
        }
        assertTrue(s.cache.pending().isEmpty())
    }

    @Test
    fun transientFailures_stillKeepTheRowsQueued() = runBlocking<Unit> {
        // The poison-row path must not widen into "any error drops the row": a transport
        // failure keeps the row queued for the next drain.
        val s = seeded(DurableFakeCache())
        s.server.offline = true
        assertEquals(SaveOutcome.QUEUED, s.engine.save(null, doc))
        assertEquals(1, s.cache.pending().size)
        s.server.offline = false
        s.engine.sync()
        assertTrue(s.cache.pending().isEmpty())
    }

    /** R39: the HTTP statuses the poison path must NEVER widen to. isWholeBatchRefusal is
     *  `400 || 413` on purpose; "any 4xx" or "any >= 400" would start DISCARDING rows on a
     *  rate limit or a server hiccup — with a write-rejected notice blaming the user's edit. */
    @Test
    fun aFiveHundredOrATwentyNineOnThePush_keepsTheRowQueuedAndMintsNoRejectedNotice() = runBlocking<Unit> {
        for (status in listOf(HttpStatusCode.InternalServerError, HttpStatusCode.TooManyRequests, HttpStatusCode.ServiceUnavailable)) {
            val s = seeded(DurableFakeCache())
            s.server.offline = true
            assertEquals(SaveOutcome.QUEUED, s.engine.save(null, doc))
            s.server.offline = false
            s.server.refuseWithStatus = status
            val e = assertFailsWith<ApiException>("$status must surface as the transient failure it is") { s.engine.sync() }
            assertEquals(status.value, e.status)
            assertEquals(1, s.cache.pending().size, "$status: the row stays queued")
            assertTrue(s.engine.notices().none { it.kind == "write-rejected" }, "$status: no write-rejected notice — nothing was refused")
            // …and the next drain lands it.
            s.server.refuseWithStatus = null
            s.engine.sync()
            assertTrue(s.cache.pending().isEmpty(), "$status: drained once the server recovers")
        }
    }

    // ==== H18 / H17: success-as-QUEUED only over a durable queue ====

    @Test
    fun offlineSave_onADurableCache_returnsQueued_projectsTheRow_andFlushesLater() = runBlocking<Unit> {
        val s = seeded(DurableFakeCache())
        s.server.offline = true

        val outcome = s.engine.saveWithUploads(null, doc.copy(name = "train wifi"), emptyList(), newItemId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")

        assertEquals(SaveOutcome.QUEUED, outcome)
        val row = s.engine.items().single()
        assertEquals("train wifi", row.doc.name, "the queued save is visible in the list at once")
        assertEquals(0, row.rev)
        assertTrue(s.engine.hasPendingSync(row.itemId))
        assertEquals(setOf(row.itemId), s.engine.pendingSyncItemIds())
        assertNotNull(s.engine.item(row.itemId))
        // An offline EDIT of the queued (never-sent) item is the SAME new item: the newer doc
        // supersedes the queued one — one row, not two puts that would land as a conflict copy.
        assertEquals(SaveOutcome.QUEUED, s.engine.save(row.itemId, doc.copy(name = "train wifi 2"), s.account.personalVaultId))
        assertEquals("train wifi 2", s.engine.item(row.itemId)?.doc?.name)
        assertEquals(1, s.cache.pending().size, "the older queued put of a never-sent new item is coalesced away")
        // Reconnect: the drain sends the row; the mark clears.
        s.server.offline = false
        s.engine.sync()
        assertTrue(s.cache.pending().isEmpty())
        assertEquals(1, s.server.pushes.flatten().size, "exactly one put reached the server")
        assertEquals("train wifi 2", s.account.decryptItem(WireItem(row.itemId, row.vaultId, 1, 0, 0, false, false, s.server.pushes.single().single().item!!.formatVersion, emptyList(), s.server.pushes.single().single().item!!.blob)).name)
        assertFalse(s.engine.hasPendingSync(row.itemId))
    }

    @Test
    fun removingAQueuedNewItem_dropsItsQueuedPut_andNothingReachesTheServer() = runBlocking<Unit> {
        val s = seeded(DurableFakeCache())
        s.server.offline = true
        assertEquals(SaveOutcome.QUEUED, s.engine.saveWithUploads(null, doc, emptyList(), newItemId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"))
        assertEquals(SaveOutcome.APPLIED, s.engine.remove("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"))
        assertTrue(s.cache.pending().isEmpty())
        assertTrue(s.engine.items().isEmpty())
        s.server.offline = false
        s.engine.sync()
        assertTrue(s.server.pushes.isEmpty())
    }

    @Test
    fun offlineEditAndDelete_onADurableCache_projectIntoTheList() = runBlocking<Unit> {
        val s = seeded(DurableFakeCache())
        // Seed one server-confirmed item.
        val id = s.account.newItemId()
        val up = s.account.encryptItem(s.account.personalVaultId, id, doc)
        s.server.queue.add(SyncResponse(6, false, emptyList(), emptyList(), listOf(WireItem(id, s.account.personalVaultId, 6, 0, 0, false, false, up.formatVersion, emptyList(), up.blob)), emptyList()))
        s.engine.sync()
        assertEquals("Router", s.engine.item(id)?.doc?.name)

        s.server.offline = true
        assertEquals(SaveOutcome.QUEUED, s.engine.save(id, doc.copy(name = "Router (edited offline)"), s.account.personalVaultId))
        assertEquals("Router (edited offline)", s.engine.item(id)?.doc?.name, "the queued edit overlays the cached row")
        assertEquals(6, s.engine.item(id)?.rev, "the overlay keeps the server rev — LWW stays server-relative")
        assertEquals(SaveOutcome.QUEUED, s.engine.remove(id))
        assertNull(s.engine.item(id), "a queued delete hides the row")
        assertTrue(s.engine.items().none { it.itemId == id })
    }

    // ==== H37: two offline edits of ONE item are ONE put, not a junk copy of the draft ====

    /** Seed one server-confirmed item at global rev 6, on BOTH sides (server row + client cache). */
    private fun Seed.seedItem(id: String, name: String = "Router", rev: Long = 6): WireItem {
        val up = account.encryptItem(account.personalVaultId, id, doc.copy(name = name))
        val row = WireItem(id, account.personalVaultId, rev, 0, 0, false, false, up.formatVersion, emptyList(), up.blob)
        server.itemRows[id] = row
        server.queue.add(SyncResponse(rev, false, emptyList(), emptyList(), listOf(row), emptyList()))
        runBlocking { engine.sync() }
        return row
    }

    /** The plaintext name inside a pushed put — what actually reached the server. */
    private fun Seed.pushedName(m: Mutation): String {
        val up = m.item!!
        return account.decryptItem(WireItem(m.itemId, m.vaultId, 1, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)).name
    }

    @Test
    fun twoOfflineEditsOfOneItem_drainAsASinglePut_atTheOriginalBaseRev() = runBlocking<Unit> {
        // The train-ride case. Pre-H37 BOTH queued puts carried baseItemRev 6; the drain landed
        // the first at a fresh GLOBAL rev, the second was stale by construction, and the server
        // handed our own intermediate draft back as the displaced value — which the client then
        // materialized as "Router (conflict YYYY-MM-DD)". One item, two edits, two rows.
        val s = seeded(DurableFakeCache())
        val id = s.account.newItemId()
        s.seedItem(id)
        assertEquals("Router", s.engine.item(id)?.doc?.name)
        val pushesBefore = s.server.pushes.size

        s.server.offline = true
        assertEquals(SaveOutcome.QUEUED, s.engine.save(id, doc.copy(name = "draft 1"), s.account.personalVaultId))
        assertEquals(SaveOutcome.QUEUED, s.engine.save(id, doc.copy(name = "draft 2"), s.account.personalVaultId))
        assertEquals(1, s.cache.pending().size, "the two queued puts of one item coalesce into one")
        assertEquals("draft 2", s.engine.item(id)?.doc?.name, "the list shows the LATEST draft")

        s.server.offline = false
        s.engine.sync()

        val sent = s.server.pushes.drop(pushesBefore).flatten()
        assertEquals(1, sent.size, "exactly one put reached the server")
        assertEquals(6L, sent.single().baseItemRev, "sent at the base the burst was minted against, not a bumped one")
        assertEquals("draft 2", s.pushedName(sent.single()), "and it carries the newest draft")
        assertFalse(s.server.itemRows.getValue(id).conflict, "the server graded it a clean write")
        // The server's own row set is the honest surface here: a materialized conflict copy is a
        // second PUSHED item (the pull side only learns of it later), so pre-H37 this is 2.
        assertEquals(setOf(id), s.server.itemRows.keys, "no junk copy of the user's own draft was created")
        assertTrue(sent.none { s.pushedName(it).contains("(conflict") })
        assertTrue(s.cache.pending().isEmpty())
    }

    @Test
    fun coalescingKeepsTheOriginalBaseRev_soAPeersEditStillConflicts() = runBlocking<Unit> {
        // The other half of the rule: coalescing must NOT re-base onto whatever the cache now
        // holds. Between the two offline saves a PEER's edit lands in the cache (rev 9). Taking
        // the cache's rev would make our put "clean" and silently bury the peer's change with no
        // copy at all — strictly worse than the bug H37 fixes. The ORIGINAL base keeps the
        // genuine conflict (peer vs. us) while the false one (us vs. us) is gone.
        val s = seeded(DurableFakeCache())
        val id = s.account.newItemId()
        s.seedItem(id)

        s.server.offline = true
        assertEquals(SaveOutcome.QUEUED, s.engine.save(id, doc.copy(name = "draft 1"), s.account.personalVaultId))
        // Stand in for a pull that succeeded while the push leg stayed down: the peer's row is
        // now the cache's truth AND the server's, but our queued put still carries base 6.
        val peerUp = s.account.encryptItem(s.account.personalVaultId, id, doc.copy(name = "peer edit"))
        val peerRow = WireItem(id, s.account.personalVaultId, 9, 0, 0, false, false, peerUp.formatVersion, emptyList(), peerUp.blob)
        s.cache.upsertItem(peerRow, VaultItem(id, s.account.personalVaultId, 9, 0, doc.copy(name = "peer edit")))
        s.server.itemRows[id] = peerRow
        s.server.rev = 9

        assertEquals(SaveOutcome.QUEUED, s.engine.save(id, doc.copy(name = "draft 2"), s.account.personalVaultId))
        assertEquals(1, s.cache.pending().size)
        assertEquals(6L, s.cache.pending().single().baseItemRev, "the burst's original base, NOT the peer's rev 9")

        s.server.offline = false
        s.engine.sync()

        assertTrue(s.server.itemRows.getValue(id).conflict, "the server saw a genuine cross-device conflict")
        val copyMut = s.server.pushes.flatten().find { it.itemId != id && it.op == "put" }
        assertNotNull(copyMut, "the peer's displaced edit is preserved as a conflict copy")
        val copyName = s.pushedName(copyMut)
        assertTrue(copyName.startsWith("peer edit"), "the copy carries the PEER's value, not our draft: $copyName")
        assertTrue(copyName.contains("(conflict "))
    }

    // ==== A13 review RF4 (the core twin of web q54): the fold never outlives the put it was folded into ====

    /** One queued offline edit ("draft 1", base 6) of a server-confirmed item, then a save WITH an upload, back online. */
    private suspend fun Seed.queuedDraftThenUpload(id: String, onUpload: () -> Unit): Result<SaveOutcome> {
        server.offline = true
        assertEquals(SaveOutcome.QUEUED, engine.save(id, doc.copy(name = "draft 1"), account.personalVaultId))
        server.offline = false
        server.onUpload = onUpload
        val ref = AttachmentRef(account.newItemId(), "note.txt", 3, io.silencelen.andvari.core.crypto.Bytes.toB64(account.newFileKey()))
        return runCatching {
            engine.saveWithUploads(id, doc.copy(name = "draft 2", attachments = listOf(ref)), listOf(PendingUpload(ref, "abc".encodeToByteArray())), account.personalVaultId)
        }.also { server.onUpload = null }
    }

    @Test
    fun aSealThatRefusesAfterTheFold_leavesTheOfflineBacklogQueued_andItStillDrains() = runBlocking<Unit> {
        // saveWithUploads folds the item's queued puts (H37) and only then seals the new one. The seal can still refuse:
        // here the item's home moved while the upload was in flight, so sealFor throws ItemChangedVaultsException. The
        // fold used to have DURABLY dequeued the backlog by then, so the member's offline edit was simply gone.
        val s = seeded(DurableFakeCache())
        val id = s.account.newItemId()
        s.seedItem(id)
        val other = s.account.newItemId()
        val res = s.queuedDraftThenUpload(id) { s.cache.setItemHome(id, other) }
        assertTrue(res.exceptionOrNull() is ItemChangedVaultsException, "the seal refused: ${res.exceptionOrNull()}")
        val left = s.cache.pending()
        assertEquals(1, left.size, "the folded offline edit is still queued, not destroyed by a refused seal")
        assertEquals(6L, left.single().baseItemRev)
        assertEquals("draft 1", s.pushedName(left.single()))

        // Once the item is home again, the backlog drains as it would have: draft 1, once, at the original base.
        s.cache.setItemHome(id, s.account.personalVaultId)
        val pushesBefore = s.server.pushes.size
        s.engine.sync()
        val sent = s.server.pushes.drop(pushesBefore).flatten()
        assertEquals(listOf("draft 1"), sent.map { s.pushedName(it) })
        assertEquals(6L, sent.single().baseItemRev)
        assertTrue(s.cache.pending().isEmpty())
    }

    @Test
    fun aSealWithNoKeyAfterTheFold_leavesTheOfflineBacklogQueued() = runBlocking<Unit> {
        // The other refusal the review names: a pull dropped the vault during the upload awaits, so the seal finds no key.
        val s = seeded(DurableFakeCache())
        val id = s.account.newItemId()
        s.seedItem(id)
        val res = s.queuedDraftThenUpload(id) { s.account.removeVault(s.account.personalVaultId) }
        assertTrue(res.isFailure, "a seal with no vault key cannot succeed")
        val left = s.cache.pending()
        assertEquals(1, left.size, "the folded offline edit is still queued")
        assertEquals(6L, left.single().baseItemRev)
    }

    @Test
    fun offlineSave_onAnInMemoryCache_throwsAndQueuesNothing() = runBlocking<Unit> {
        // H17: desktop before cache consent / org-forbid mode — the queue dies with the
        // session, so "queued" would be a false safety claim. The engine throws, nothing is
        // left in the in-memory queue, and the copy says so honestly.
        val s = seeded(InMemoryVaultCache())
        s.server.offline = true

        val e = assertFailsWith<IOException> { s.engine.save(null, doc) }

        assertTrue(s.cache.pending().isEmpty(), "no ghost row for a later same-session flush to land after a hand re-save")
        assertTrue(s.engine.items().isEmpty())
        val copy = HouseholdCopy.forSaveError(e)
        assertEquals(HouseholdCopy.SAVE_FAILED_OFFLINE, copy)
        assertFalse(copy.contains("queued"), "never promise a queue that does not exist")
    }

    @Test
    fun aFailedReconcilePull_doesNotFailALandedSave() = runBlocking<Unit> {
        // The push lands, then the network dies before the reconcile pull: the write is on
        // the server, so the save is APPLIED (web: "save committed but the reconcile pull
        // failed — local apply kept"). Reporting it as failed would invite the duplicate
        // re-save G23 exists to prevent.
        val s = seeded(DurableFakeCache())
        s.server.offlineAfterNextPush = true
        assertEquals(SaveOutcome.APPLIED, s.engine.save(null, doc.copy(name = "landed")))
        assertTrue(s.cache.pending().isEmpty())
        assertEquals(1, s.server.pushes.size)
        assertTrue(s.server.offline, "the reconcile pull did hit the dead network")
        // A server ANSWER from the reconcile pull still propagates (nothing swallowed but transport).
        s.server.offline = false
    }
}
