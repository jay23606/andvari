package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.testNowMs
import io.silencelen.andvari.core.newTempDir
import io.silencelen.andvari.core.deleteDir
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.LifecycleProof
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.AccountStatePut
import io.silencelen.andvari.core.model.AccountStateResponse
import io.silencelen.andvari.core.model.AttachmentMeta
import io.silencelen.andvari.core.model.DeletedVaultSummary
import io.silencelen.andvari.core.model.DeletedItem
import io.silencelen.andvari.core.model.DeletedItemsResponse
import io.silencelen.andvari.core.model.ItemRestoreResponse
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.ItemVersion
import io.silencelen.andvari.core.model.ItemVersionsResponse
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.MutationResult
import io.silencelen.andvari.core.model.PendingTransfer
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.PushResponse
import io.silencelen.andvari.core.model.RemovedGrantInfo
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.TransferOfferRequest
import io.silencelen.andvari.core.model.TransferRecord
import io.silencelen.andvari.core.model.UserLookupResponse
import io.silencelen.andvari.core.model.VaultMemberSummary
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lifecycle (Skipti, spec 03 §11) SyncEngine tests against the REAL Account crypto and a
 * fake server (ktor MockEngine — the jvmTest fake-api style of AndvariApiRefreshTest).
 * Mirrors web/src/vault/store.lifecycle.test.ts: proof-verify tri-state, holding-area
 * park/reinstate/replay (F21), consumed-deleteId recognition, transfer offer/completion
 * verification, and the F19 copy-leg-first sequencing.
 */
class SyncEngineLifecycleTest {

    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192) // test-speed argon2id (web test parity)
    private val doc = ItemDoc(type = "login", name = "Shared login", login = LoginData(username = "fam", password = "hunter2"))

    private fun enroll(email: String): Account {
        val recovery = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val fp = Escrow.fingerprint(crypto, recovery.publicKey)
        return Account.enroll("test-invite", email, email, "pw $email", kdf, recovery.publicKey, fp, "test-device", crypto).account
    }

    /** Fake server: sync queue + push knobs, same drive pattern as the web FakeApi. */
    private class FakeServer {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val queue = ArrayDeque<SyncResponse>()
        val pushes = mutableListOf<List<Mutation>>()
        var rev = 1L

        /** Deny every push whose mutation targets one of these vaults (role violation). */
        val denyVaults = mutableSetOf<String>()

        /** Return `conflict` for a push (put or delete) of one of these itemIds. */
        val conflictItems = mutableSetOf<String>()

        /** PDD-1: one-shot `conflict` carrying the DISPLACED (losing) serverItem + winner rev, keyed by itemId. */
        val conflictWithLosing = mutableMapOf<String, Pair<WireItem, Long>>()

        /** Return an unknown/future per-mutation status for pushes targeting these vaults. */
        val unknownStatusVaults = mutableSetOf<String>()

        /** Return an EMPTY results array for pushes targeting these vaults (malformed reply). */
        val emptyResultsVaults = mutableSetOf<String>()

        /** Fail the next GET /sync with a 500 (transport-ish failure mid-cycle). */
        var failNextSync = false

        /** Fail the next POST /sync/push with a 500 (leaves the mutation queued client-side). */
        var failNextPush = false

        /** When set, the next GET /sync completes [syncEntered] then suspends until
         *  [syncRelease] — lets a test hold one sync open while another interleaves. */
        var syncEntered: CompletableDeferred<Unit>? = null
        var syncRelease: CompletableDeferred<Unit>? = null

        val attachments = HashMap<String, ByteArray>()
        val itemVersionsById = HashMap<String, List<ItemVersion>>() // item history: archived versions the server holds
        val deletedItemsList = mutableListOf<DeletedItem>() // undelete: tombstoned items the server would list
        val restoreCalls = mutableListOf<Pair<String, ItemUpload>>() // undelete: captured restore POSTs
        var deletedList: List<DeletedVaultSummary> = emptyList()
        val calls = mutableListOf<String>()
        val transferOffers = mutableListOf<TransferOfferRequest>() // captured offer POST bodies

        /** Opt-in: serve `/account/state` (a test that needs this account's record read back, or pins written). */
        var accountStateOn = false
        var accountSealed: String? = null
        var accountSeq = 0L

        /** What `/vaults/{id}/members` lists, by vault. */
        val members = HashMap<String, List<VaultMemberSummary>>()

        /** Refuse every transfer offer POST with a 409. */
        var refuseOffers = false

        fun emptySync(rev: Long) = SyncResponse(rev, false, emptyList(), emptyList(), emptyList(), emptyList())

        private fun handleSync(): SyncResponse {
            val resp = queue.removeFirstOrNull() ?: emptySync(rev)
            rev = maxOf(rev, resp.rev)
            return resp
        }

        private fun handlePush(req: PushRequest): PushResponse {
            pushes.add(req.mutations)
            if (req.mutations.any { it.vaultId in emptyResultsVaults }) return PushResponse(++rev, emptyList())
            val results = req.mutations.map { m ->
                val losing = conflictWithLosing.remove(m.itemId) // PDD-1: one-shot displaced-value conflict
                if (losing != null) {
                    MutationResult(m.mutationId, "conflict", losing.second, serverItem = losing.first)
                } else {
                    val status = when {
                        m.vaultId in denyVaults -> "denied"
                        m.itemId in conflictItems -> "conflict"
                        m.vaultId in unknownStatusVaults -> "rate_limited" // a future status this client doesn't know
                        else -> "applied"
                    }
                    MutationResult(m.mutationId, status, if (status == "conflict") null else 1L)
                }
            }
            return PushResponse(++rev, results)
        }

        fun api(): AndvariApi {
            val engine = MockEngine { req ->
                val path = req.url.encodedPath
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                fun ok(body: String) = respond(body, HttpStatusCode.OK, jsonHeaders)
                when {
                    path == "/api/v1/sync" -> {
                        syncEntered?.let { gate -> syncEntered = null; gate.complete(Unit); syncRelease?.await() }
                        if (failNextSync) {
                            failNextSync = false
                            respond("""{"error":"boom","message":"transient server failure"}""", HttpStatusCode.InternalServerError, jsonHeaders)
                        } else {
                            ok(json.encodeToString(SyncResponse.serializer(), handleSync()))
                        }
                    }
                    path == "/api/v1/sync/push" -> {
                        if (failNextPush) {
                            failNextPush = false
                            respond("""{"error":"boom","message":"transient push failure"}""", HttpStatusCode.InternalServerError, jsonHeaders)
                        } else {
                            val body = json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString())
                            ok(json.encodeToString(PushResponse.serializer(), handlePush(body)))
                        }
                    }
                    path.startsWith("/api/v1/attachments/") && req.method.value == "POST" -> {
                        val id = path.removePrefix("/api/v1/attachments/")
                        attachments[id] = req.body.toByteArray()
                        ok(json.encodeToString(AttachmentMeta.serializer(), AttachmentMeta(id, "", "", 0, "")))
                    }
                    path.startsWith("/api/v1/attachments/") -> {
                        val b = attachments[path.removePrefix("/api/v1/attachments/")]
                        if (b == null) {
                            respond("""{"error":"not_found","message":"no such attachment"}""", HttpStatusCode.NotFound, jsonHeaders)
                        } else {
                            respond(b, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
                        }
                    }
                    path == "/api/v1/items/deleted" -> {
                        ok(json.encodeToString(DeletedItemsResponse.serializer(), DeletedItemsResponse(deletedItemsList.toList())))
                    }
                    path.startsWith("/api/v1/items/") && path.endsWith("/restore") -> {
                        val id = path.removePrefix("/api/v1/items/").removeSuffix("/restore")
                        val upload = json.decodeFromString(ItemUpload.serializer(), req.body.toByteArray().decodeToString())
                        restoreCalls.add(id to upload)
                        deletedItemsList.removeAll { it.itemId == id } // un-tombstoned
                        ok(json.encodeToString(ItemRestoreResponse.serializer(), ItemRestoreResponse(++rev)))
                    }
                    path.startsWith("/api/v1/items/") && path.endsWith("/versions") -> {
                        val id = path.removePrefix("/api/v1/items/").removeSuffix("/versions")
                        ok(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, itemVersionsById[id] ?: emptyList())))
                    }
                    path == "/api/v1/vaults/deleted" -> {
                        calls.add("deletedVaults")
                        ok(json.encodeToString(ListSerializer(DeletedVaultSummary.serializer()), deletedList))
                    }
                    path.endsWith("/delete") -> { calls.add("deleteVault"); ok("""{"rev":${++rev},"purgeAt":${testNowMs() + 7L * 86_400_000}}""") }
                    path.endsWith("/restore") -> { calls.add("restoreVault"); ok("""{"rev":${++rev}}""") }
                    path.endsWith("/leave") -> { calls.add("leaveVault"); ok("""{"rev":${++rev}}""") }
                    path == "/api/v1/account/state" && accountStateOn -> {
                        if (req.method.value == "PUT") {
                            val put = json.decodeFromString(AccountStatePut.serializer(), req.body.toByteArray().decodeToString())
                            if (put.baseSeq != accountSeq) {
                                return@MockEngine respond("""{"error":"stale_state","message":"stale"}""", HttpStatusCode.Conflict, jsonHeaders)
                            }
                            accountSealed = put.sealedState
                            accountSeq += 1
                        }
                        ok(json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(accountSealed, accountSeq)))
                    }
                    path.startsWith("/api/v1/vaults/") && path.endsWith("/members") && req.method.value == "GET" -> {
                        val id = path.removePrefix("/api/v1/vaults/").removeSuffix("/members")
                        ok(json.encodeToString(ListSerializer(VaultMemberSummary.serializer()), members[id].orEmpty()))
                    }
                    path.endsWith("/transfer/accept") -> { calls.add("acceptTransfer"); ok("""{"rev":${++rev}}""") }
                    path.endsWith("/transfer") && req.method.value == "POST" && refuseOffers ->
                        respond("""{"error":"transfer_pending","message":"refused"}""", HttpStatusCode.Conflict, jsonHeaders)
                    path.endsWith("/transfer") && req.method.value == "POST" -> {
                        calls.add("offerTransfer")
                        transferOffers.add(json.decodeFromString(TransferOfferRequest.serializer(), req.body.toByteArray().decodeToString()))
                        ok("""{"rev":${++rev},"expiresAt":0}""")
                    }
                    path.endsWith("/transfer") && req.method.value == "DELETE" -> { calls.add("cancelTransfer"); ok("""{"rev":${++rev}}""") }
                    path.endsWith("/meta") -> { calls.add("updateVaultMeta"); ok("""{"rev":${++rev}}""") }
                    else -> respond("""{"error":"not_found","message":"unexpected $path"}""", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    private class Seed(
        val owner: Account,
        val member: Account,
        val engine: SyncEngine,
        val server: FakeServer,
        val cache: InMemoryVaultCache,
        val vaultId: String,
        val itemId: String,
        val vault: WireVault,
        val grant: WireGrant,
        val item: WireItem,
    )

    /** The member's own UVK self-wrap of an owner-created vault's key: the owner's wrap opened under the owner's
     *  UVK, then sealed under the member's UVK for the member's row. */
    private fun memberSelfWrap(owner: Account, member: Account, vaultId: String, ownerWrappedVk: String): String {
        val vk = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), ownerWrappedVk, Ad.vk(vaultId, owner.userId))
        return Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(vaultId, member.userId))
    }

    /** A member holding a shared vault (owner-created, the member's row carrying its own UVK self-wrap) at cursor 5. */
    private fun seededMember(role: String = "writer"): Seed {
        val owner = enroll("owner@example.com")
        val member = enroll("member@example.com")
        val nv = owner.buildCreateSharedVault("Family")
        val vaultId = nv.vaultId
        val itemId = owner.newItemId()
        val vault = WireVault(vaultId, "shared", 2, nv.request.metaBlob, 0)
        val grant = WireGrant(vaultId, member.userId, role, memberSelfWrap(owner, member, vaultId, nv.request.wrappedVk), 3, null)
        val item = WireItem(itemId, vaultId, 4, 0, 0, false, false, 1, emptyList(), owner.encryptItem(vaultId, itemId, doc).blob)
        val server = FakeServer()
        val cache = InMemoryVaultCache()
        // A member from before: this device persisted that the vault came to it as a member.
        cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(vaultId)))
        val engine = SyncEngine(server.api(), member, cache)
        server.queue.add(SyncResponse(5, true, listOf(vault), listOf(grant), listOf(item), emptyList()))
        runBlocking { engine.sync() }
        return Seed(owner, member, engine, server, cache, vaultId, itemId, vault, grant, item)
    }

    private fun Seed.key(): ByteArray = owner.lifecycleKeyFor(vaultId)

    private fun uuid() = io.silencelen.andvari.core.crypto.Bytes.uuidV4FromBytes(crypto.randomBytes(16))

    // ==== tri-state removedGrants (spec 03 §11) ====

    @Test
    fun validDeleteProof_softHidesWithAttributedNotice() = runBlocking<Unit> {
        val s = seededMember()
        val deleteId = uuid()
        val purgeAt = testNowMs() + 7L * 86_400_000
        s.server.queue.add(
            SyncResponse(
                6, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = purgeAt, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, s.key(), s.vaultId, deleteId))),
            ),
        )
        s.engine.sync()

        assertNull(s.engine.item(s.itemId))
        assertFalse(s.member.hasVault(s.vaultId))
        val held = s.engine.heldVaultInfos().find { it.vaultId == s.vaultId }
        assertNotNull(held)
        assertTrue(held.verified)
        assertEquals(purgeAt, held.purgeAt)
        assertEquals("Family", held.name) // re-derived via the retained grant, never persisted
        val n = s.engine.notices().find { it.vaultId == s.vaultId }
        assertEquals("deleted", n?.kind)
        assertEquals(purgeAt, n?.purgeAt)
    }

    @Test
    fun invalidDeleteProof_anomalyWarningUnverifiedHolding() = runBlocking<Unit> {
        val s = seededMember()
        s.server.queue.add(
            SyncResponse(
                6, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = testNowMs() + 1000, deleteId = uuid(), deleteProof = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")),
            ),
        )
        s.engine.sync()
        assertEquals("anomaly", s.engine.notices().find { it.vaultId == s.vaultId }?.kind)
        assertEquals(false, s.engine.heldVaultInfos().find { it.vaultId == s.vaultId }?.verified)
    }

    @Test
    fun bareRevocationOfHeldVault_anomaly() = runBlocking<Unit> {
        val s = seededMember()
        s.server.queue.add(SyncResponse(6, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId)))
        s.engine.sync()
        assertEquals("anomaly", s.engine.notices().find { it.vaultId == s.vaultId }?.kind)
        assertNotNull(s.engine.heldVaultInfos().find { it.vaultId == s.vaultId })
    }

    @Test
    fun unknownVaultRevocation_silentNoOp() = runBlocking<Unit> {
        val s = seededMember()
        // (A10: ids are UUID-checked at the wire, so the unknown vault must at least be a well-formed id.)
        s.server.queue.add(SyncResponse(6, false, emptyList(), emptyList(), emptyList(), listOf(uuid())))
        s.engine.sync()
        assertTrue(s.engine.notices().isEmpty())
        assertTrue(s.engine.heldVaultInfos().isEmpty())
        assertNotNull(s.engine.item(s.itemId)) // our real vault is untouched
    }

    @Test
    fun sinceZeroPull_neverNotices() = runBlocking<Unit> {
        val member = enroll("member@example.com")
        val server = FakeServer()
        val engine = SyncEngine(server.api(), member, InMemoryVaultCache())
        // First pull (since=0) already carries removedGrants for a vault this device never held.
        val goneVault = uuid() // A10: a well-formed id (a malformed one is refused at the wire with its own notice)
        server.queue.add(
            SyncResponse(
                5, true, emptyList(), emptyList(), emptyList(), listOf(goneVault),
                listOf(RemovedGrantInfo(goneVault, "deleted", deleteId = "x", deleteProof = "y")),
            ),
        )
        engine.sync()
        assertTrue(engine.notices().isEmpty())
        assertTrue(engine.heldVaultInfos().isEmpty())
    }

    @Test
    fun leftReason_calmNotice() = runBlocking<Unit> {
        val s = seededMember()
        s.server.queue.add(
            SyncResponse(6, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId), listOf(RemovedGrantInfo(s.vaultId, "left"))),
        )
        s.engine.sync()
        assertEquals("left", s.engine.notices().find { it.vaultId == s.vaultId }?.kind)
    }

    @Test
    fun removedWithValidProof_attributed_withoutProof_anomaly() = runBlocking<Unit> {
        val s = seededMember()
        val nonce = uuid()
        s.server.queue.add(
            SyncResponse(
                6, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "removed", removeProof = LifecycleProof.remove(crypto, s.key(), s.vaultId, s.member.userId, nonce), removeNonce = nonce)),
            ),
        )
        s.engine.sync()
        assertEquals("removed", s.engine.notices().find { it.vaultId == s.vaultId }?.kind)

        // A second held vault, removed WITHOUT a proof → anomaly.
        val s2 = seededMember()
        s2.server.queue.add(
            SyncResponse(6, false, emptyList(), emptyList(), emptyList(), listOf(s2.vaultId), listOf(RemovedGrantInfo(s2.vaultId, "removed"))),
        )
        s2.engine.sync()
        assertEquals("anomaly", s2.engine.notices().find { it.vaultId == s2.vaultId }?.kind)
    }

    // ==== holding area: park, reinstate, replay (F21) ====

    @Test
    fun deniedEditParked_notThrown_replayedOnRestoreWithSameMutationId() = runBlocking<Unit> {
        val s = seededMember("writer")
        val deleteId = uuid()
        val purgeAt = testNowMs() + 7L * 86_400_000

        // The owner deletes mid-edit: the member's save is DENIED, then the delete lands
        // in the SAME cycle's pull (F21 one-cycle fix).
        s.server.denyVaults.add(s.vaultId)
        s.server.queue.add(
            SyncResponse(
                6, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = purgeAt, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, s.key(), s.vaultId, deleteId))),
            ),
        )

        // Must NOT throw — the edit is parked, not lost, and the pull is never aborted.
        s.engine.save(s.itemId, doc.copy(name = "edited in-flight"), s.vaultId)
        val n = s.engine.notices().find { it.vaultId == s.vaultId }
        assertEquals("deleted", n?.kind)
        assertEquals(1, n?.parkedCount)
        assertNotNull(s.engine.heldVaultInfos().find { it.vaultId == s.vaultId })
        val deniedMutation = s.server.pushes.flatten().first { it.itemId == s.itemId && it.op == "put" }

        // Restore: a live grant + the restore-marked vault + the item re-arrive → reinstate
        // + replay the parked mutation with its ORIGINAL mutationId.
        s.server.denyVaults.remove(s.vaultId)
        val restoredVault = s.vault.copy(rev = 8, restoreProof = LifecycleProof.restore(crypto, s.key(), s.vaultId, deleteId), deleteId = deleteId)
        s.server.queue.add(SyncResponse(9, false, listOf(restoredVault), listOf(s.grant.copy(rev = 9)), listOf(s.item.copy(rev = 9)), emptyList()))
        s.engine.sync()

        val replays = s.server.pushes.flatten().filter { it.mutationId == deniedMutation.mutationId }
        assertEquals(2, replays.size, "the parked edit must replay with the SAME mutationId")
        assertNotNull(s.engine.item(s.itemId))
        assertTrue(s.engine.heldVaultInfos().isEmpty())
        assertTrue(s.engine.notices().any { it.vaultId == s.vaultId && it.kind == "restored" })
    }

    /**
     * The day a held copy is kept until ends it only when nothing of the person's waits in it: a copy with an edit parked
     * stays past its day (a device clock that runs ahead included), at a sync and at a read of the list alike; a copy
     * with nothing parked ends on its day as before.
     */
    @Test
    fun aHeldCopyWithAParkedEdit_staysPastItsDay_andOneWithNothingParkedEnds() = runBlocking<Unit> {
        val s = seededMember("writer")
        val deleteId = uuid()
        val purgeAt = testNowMs() + 7L * 86_400_000
        s.server.denyVaults.add(s.vaultId)
        s.server.queue.add(
            SyncResponse(
                6, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = purgeAt, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, s.key(), s.vaultId, deleteId))),
            ),
        )
        s.engine.save(s.itemId, doc.copy(name = "edited in-flight"), s.vaultId)
        val held = assertNotNull(s.cache.getHeld(s.vaultId))
        assertEquals(1, held.parked.size)
        s.cache.putHeld(held.copy(expungeAt = testNowMs() - 1))
        assertNotNull(s.engine.heldVaultInfos().find { it.vaultId == s.vaultId }, "kept past its day: an edit waits in it")
        s.engine.sync()
        assertEquals(1, s.cache.getHeld(s.vaultId)?.parked?.size, "the parked edit is still here after a sync")
        assertNotNull(s.engine.heldVaultInfos().find { it.vaultId == s.vaultId })

        val quiet = seededMember()
        val otherDelete = uuid()
        quiet.server.queue.add(
            SyncResponse(
                6, false, emptyList(), emptyList(), emptyList(), listOf(quiet.vaultId),
                listOf(RemovedGrantInfo(quiet.vaultId, "deleted", purgeAt = purgeAt, deleteId = otherDelete, deleteProof = LifecycleProof.delete(crypto, quiet.key(), quiet.vaultId, otherDelete))),
            ),
        )
        quiet.engine.sync()
        val nothingParked = assertNotNull(quiet.cache.getHeld(quiet.vaultId))
        assertTrue(nothingParked.parked.isEmpty())
        assertNotNull(quiet.engine.heldVaultInfos().find { it.vaultId == quiet.vaultId }, "kept until its day")
        quiet.cache.putHeld(nothingParked.copy(expungeAt = testNowMs() - 1))
        assertTrue(quiet.engine.heldVaultInfos().none { it.vaultId == quiet.vaultId }, "nothing waits: its day ends it")
        assertEquals(null, quiet.cache.getHeld(quiet.vaultId))
    }

    @Test
    fun readerDeniedEditOnLiveVault_rethrows() = runBlocking<Unit> {
        val s = seededMember("reader")
        s.server.denyVaults.add(s.vaultId)
        // No delete arrives — the reconcile pull is empty, so the vault stays live.
        val e = assertFailsWith<ApiException> { s.engine.save(s.itemId, doc.copy(name = "reader edit"), s.vaultId) }
        assertEquals("denied", e.code)
        assertTrue(s.engine.heldVaultInfos().isEmpty())
    }

    @Test
    fun pushSideMaterializesConflictCopyFromLosingServerItem() = runBlocking<Unit> {
        val s = seededMember("writer")
        // The DISPLACED (losing) value the server returns on our conflicting push — a concurrent
        // edit by another device, encrypted under the shared VK.
        val losingDoc = doc.copy(login = LoginData(username = "fam", password = "THEIRS-lost"))
        val losing = WireItem(
            s.itemId, s.vaultId, 6, 0, 1_690_000_000_000, false, false, 1, emptyList(),
            s.owner.encryptItem(s.vaultId, s.itemId, losingDoc).blob,
        )
        s.server.conflictWithLosing[s.itemId] = losing to 9L
        val pushesBefore = s.server.pushes.size

        // Our edit — the winner. save() pushes it; the server keeps ours live (LWW) and returns
        // the losing value, so the push side must materialize the copy FROM THE LOSING value.
        s.engine.save(s.itemId, doc.copy(login = LoginData(username = "fam", password = "OURS-wins")), s.vaultId)

        // A copy was pushed, keyed by the deterministic id over the WINNER rev (9) — the SAME id
        // the pull-side fallback uses, so the two converge (spec 03 §5, PDD-1).
        val copyId = ConflictCopy.id(crypto, s.itemId, 9L)
        val copyMut = s.server.pushes.drop(pushesBefore).flatten().find { it.itemId == copyId }
        assertNotNull(copyMut, "a conflict copy must be materialized from the losing serverItem")
        assertEquals(0L, copyMut.baseItemRev, "the copy is a fresh item, not a rewrite of the winner")
        // Its content is the LOSING value, dated — NOT ours.
        val copyDoc = s.member.decryptItem(
            WireItem(copyId, s.vaultId, 1, 0, 0, false, false, copyMut.item!!.formatVersion, copyMut.item!!.attachmentIds, copyMut.item!!.blob),
        )
        assertEquals("THEIRS-lost", copyDoc.login?.password, "the copy must carry the LOSING value, not the winner")
        assertTrue(copyDoc.name.contains("(conflict ") && copyDoc.name.endsWith(")"), "copy name should be dated: ${copyDoc.name}")
    }

    @Test
    fun deleteThatLosesToNewerEdit_materializesNoSpuriousCopy() = runBlocking<Unit> {
        val s = seededMember("writer")
        // A delete that loses to a newer concurrent edit returns conflict + serverItem, but there
        // serverItem is the SURVIVING winner, not a displaced value — the push side must NOT copy it.
        val survivor = WireItem(s.itemId, s.vaultId, 7, 0, 0, false, false, 1, emptyList(), s.owner.encryptItem(s.vaultId, s.itemId, doc).blob)
        s.server.conflictWithLosing[s.itemId] = survivor to 7L
        val pushesBefore = s.server.pushes.size

        s.engine.remove(s.itemId)

        val copyId = ConflictCopy.id(crypto, s.itemId, 7L)
        val spurious = s.server.pushes.drop(pushesBefore).flatten().find { it.itemId == copyId }
        assertNull(spurious, "a losing delete must not spawn a conflict-copy duplicate")
    }

    @Test
    fun resealEscrowFor_bindsPubkeyToVerifiedFingerprint_andRoundTrips() {
        // F57: after a recovery-key re-ceremony the client re-seals its UVK to the NEW key.
        // Enroll against recovery key #1.
        val rec1 = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val fp1 = Escrow.fingerprint(crypto, rec1.publicKey)
        val (reg, account) = Account.enroll("inv", "u@e.com", "u", "pw", kdf, rec1.publicKey, fp1, "dev", crypto)
        // Oracle: the UVK recovered from the ORIGINAL escrow (sealed to key #1).
        // The account's own ID as the anchor, and its identity file with its genesis, as the server serves them.
        val seed = io.silencelen.andvari.core.crypto.EscrowAnchorRig.seedOf(crypto, account.uvkCopyForPlatformWrap(), reg.userId, reg.encryptedIdentitySeed)
        val anchor = io.silencelen.andvari.core.crypto.EscrowAnchorRig.accountF3(crypto, seed)
        val idCheck = io.silencelen.andvari.core.crypto.EscrowAnchorRig.check(crypto, seed, reg.userId, reg.encryptedIdentitySeed)
        seed.fill(0)
        val uvkFrom1 = Escrow.open(crypto, rec1, Bytes.fromB64(reg.escrow!!.sealed), reg.userId, anchor, idCheck).uvk

        // Re-ceremony rotates to recovery key #2. The user confirmed fp2 against the new sheet.
        val rec2 = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val fp2 = Escrow.fingerprint(crypto, rec2.publicKey)
        val upload = account.resealEscrowFor(Bytes.toB64(rec2.publicKey), fp2)
        assertEquals(fp2, upload.fingerprint)
        // The re-sealed blob opens with key #2 and yields the SAME UVK (data stays recoverable).
        val opened2 = Escrow.open(crypto, rec2, Bytes.fromB64(upload.sealed), reg.userId, anchor, idCheck)
        assertEquals(io.silencelen.andvari.core.crypto.EscrowFormat.V2, opened2.format, "the re-seal is escrow v2")
        assertContentEquals(uvkFrom1, opened2.uvk, "re-sealed escrow must recover the identical UVK")

        // SECURITY: refuse to seal if the fetched pubkey doesn't match the sheet-verified
        // fingerprint — a hostile server cannot redirect the UVK escrow to an attacker key.
        assertFailsWith<IllegalArgumentException> { account.resealEscrowFor(Bytes.toB64(rec2.publicKey), fp1) }
    }

    @Test
    fun decryptItemVersion_opensArchivedVersionUnderCurrentVk() {
        // Feature: item history — an archived version's ciphertext (AD bound to vaultId+itemId+
        // formatVersion, not rev) decrypts under the VK the member already holds.
        val member = enroll("hist@example.com")
        val vaultId = member.personalVaultId
        val itemId = member.newItemId()
        val old = doc.copy(name = "Netflix", login = LoginData(username = "fam", password = "last-week-pw"))
        val enc = member.encryptItem(vaultId, itemId, old) // the "archived" ciphertext blob
        val version = ItemVersion(rev = 7, blob = enc.blob, formatVersion = enc.formatVersion, archivedAt = 1_690_000_000_000L)

        val decoded = member.decryptItemVersion(vaultId, itemId, version)
        assertEquals("Netflix", decoded.name)
        assertEquals("last-week-pw", decoded.login?.password, "the old version decrypts to its historical secret")
    }

    @Test
    fun itemVersions_fetchesDecryptsNewestFirst_dropsUndecryptable() = runBlocking<Unit> {
        // Item history end-to-end through the engine: fetch the server's archive + decrypt each.
        val s = seededMember("writer")
        val v1 = doc.copy(login = LoginData(username = "fam", password = "old-1"))
        val v2 = doc.copy(login = LoginData(username = "fam", password = "old-2"))
        s.server.itemVersionsById[s.itemId] = listOf(
            ItemVersion(rev = 8L, blob = s.owner.encryptItem(s.vaultId, s.itemId, v2).blob, formatVersion = 1, archivedAt = 1_690_000_100_000L),
            ItemVersion(rev = 7L, blob = s.owner.encryptItem(s.vaultId, s.itemId, v1).blob, formatVersion = 1, archivedAt = 1_690_000_000_000L),
            // A blob this key can't open (e.g. sealed under a superseded VK) is silently dropped.
            ItemVersion(rev = 6L, blob = Bytes.toB64(ByteArray(8)), formatVersion = 1, archivedAt = 1_680_000_000_000L),
        )

        val versions = s.engine.itemVersions(s.itemId, s.vaultId)
        assertEquals(listOf(8L, 7L), versions.map { it.rev }, "decrypted, newest first; the undecryptable version dropped")
        assertEquals("old-2", versions[0].doc.login?.password)
        assertEquals("old-1", versions[1].doc.login?.password)
    }

    @Test
    fun deletedItems_namesFromLastVersion_andRestoreDropsAttachments() = runBlocking<Unit> {
        // Undelete end-to-end through the engine: list a tombstone, name it from its last archived
        // version, then restore (re-encrypt under the held VK, attachment refs stripped).
        val s = seededMember("writer")
        val lastDoc = doc.copy(attachments = listOf(AttachmentRef("att-1", "recovery.txt", 10L, "k")))
        s.server.deletedItemsList.add(DeletedItem(s.itemId, s.vaultId, 1_690_000_000_000L))
        s.server.itemVersionsById[s.itemId] = listOf(
            ItemVersion(rev = 9L, blob = s.owner.encryptItem(s.vaultId, s.itemId, lastDoc).blob, formatVersion = 1, archivedAt = 1_690_000_000_000L),
        )

        val trash = s.engine.deletedItems()
        assertEquals(1, trash.size)
        assertEquals("Shared login", trash[0].doc?.name, "named from its last archived version")

        s.engine.restoreDeleted(s.itemId, s.vaultId, trash[0].doc!!)
        assertEquals(listOf(s.itemId), s.server.restoreCalls.map { it.first })
        assertTrue(s.server.restoreCalls[0].second.attachmentIds.isEmpty(), "attachment refs dropped on restore (blobs gone at tombstone)")
        assertTrue(s.engine.deletedItems().isEmpty(), "restored item leaves the trash")
    }

    // ==== consumed-deleteId recognition ====

    @Test
    fun replayedTombstoneWithConsumedDeleteId_recognizedNotRewarned() = runBlocking<Unit> {
        val s = seededMember("writer")
        val deleteId = uuid()

        // The vault re-arrives carrying a valid restore marker → the deleteId is consumed.
        val rProof = LifecycleProof.restore(crypto, s.key(), s.vaultId, deleteId)
        s.server.queue.add(SyncResponse(6, false, listOf(s.vault.copy(rev = 6, restoreProof = rProof, deleteId = deleteId)), emptyList(), emptyList(), emptyList()))
        s.engine.sync()

        // A stale/malicious server now replays the OLD tombstone bearing that deleteId.
        s.server.queue.add(
            SyncResponse(
                7, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = testNowMs() + 1000, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, s.key(), s.vaultId, deleteId))),
            ),
        )
        s.engine.sync()

        // Recognized as stale: the vault stays live, nothing held, no notice.
        assertNotNull(s.engine.item(s.itemId))
        assertTrue(s.engine.heldVaultInfos().isEmpty())
        assertFalse(s.engine.notices().any { it.vaultId == s.vaultId })
    }

    // ==== transfer verification (spec 03 §11) ====

    @Test
    fun incomingOfferSurfacesOnlyAfterProofVerifies() = runBlocking<Unit> {
        val s = seededMember("writer")
        val offerId = uuid()
        val expiresAt = testNowMs() + 14L * 86_400_000
        val goodProof = LifecycleProof.offer(crypto, s.key(), s.vaultId, offerId, s.member.userId, expiresAt, 1)

        s.server.queue.add(
            SyncResponse(
                6, false, listOf(s.vault.copy(rev = 6, pendingTransfer = PendingTransfer(s.member.userId, offerId, goodProof, expiresAt, 1))),
                emptyList(), emptyList(), emptyList(),
            ),
        )
        s.engine.sync()
        assertTrue(s.engine.incomingTransfers().map { it.vaultId }.contains(s.vaultId))

        // A tampered proof on a new offer → NOT surfaced (consent screen never renders).
        val s2 = seededMember("writer")
        s2.server.queue.add(
            SyncResponse(
                6, false, listOf(s2.vault.copy(rev = 6, pendingTransfer = PendingTransfer(s2.member.userId, uuid(), "AAAA", expiresAt, 1))),
                emptyList(), emptyList(), emptyList(),
            ),
        )
        s2.engine.sync()
        assertTrue(s2.engine.incomingTransfers().isEmpty())
    }

    @Test
    fun unverifiedCompletionWarns_doesNotBurnSeq_verifiedRedeliveryRetracts() = runBlocking<Unit> {
        val s = seededMember("writer")
        val offerId = uuid()
        val seq = 1L
        val wrapHash = "00".repeat(32)

        // Bogus acceptProof (server-side ownership rewrite): anomaly warning, no completion.
        s.server.queue.add(
            SyncResponse(
                6, false, listOf(s.vault.copy(rev = 6, lastTransfer = TransferRecord(offerId, s.member.userId, "AAAA", seq, wrapHash))),
                emptyList(), emptyList(), emptyList(),
            ),
        )
        s.engine.sync()
        assertEquals("transfer-anomaly", s.engine.notices().find { it.vaultId == s.vaultId }?.kind)

        // The same row re-delivered later WITH the genuine proof: the unverified sighting
        // must not have marked the seq seen — the real completion notice still fires, and
        // the earlier anomaly warning is retracted.
        val goodAccept = LifecycleProof.acceptFromHash(crypto, s.key(), s.vaultId, offerId, s.member.userId, seq, wrapHash)
        s.server.queue.add(
            SyncResponse(
                7, false, listOf(s.vault.copy(rev = 7, lastTransfer = TransferRecord(offerId, s.member.userId, goodAccept, seq, wrapHash))),
                emptyList(), emptyList(), emptyList(),
            ),
        )
        s.engine.sync()
        val kinds = s.engine.notices().filter { it.vaultId == s.vaultId }.map { it.kind }
        assertTrue("transfer-complete" in kinds)
        assertFalse("transfer-anomaly" in kinds)
    }

    // ==== sharing review 2026-11: whose handover it is (finding 1), the offer shown (item 2), untrusted keys (item 3) ====

    /** This account owns [Seed.vaultId] by its own record, and [target] is a member verified on this device. */
    private fun Seed.asOwnerWithVerifiedMember(target: Account) = runBlocking {
        server.accountStateOn = true
        engine.accountState.update { AccountState.withOwned(it, vaultId, 1) }
        server.members[vaultId] = listOf(VaultMemberSummary(target.userId, "t@example.com", "Tess", "writer", Bytes.toB64(target.identityPub), 1))
        assertNotNull(engine.verifyMemberTyped(UserLookupResponse(target.userId, "Tess", Bytes.toB64(target.identityPub)), target.identityFingerprintShort()))
    }

    /** The server reports [offerId] to [to] completed at [seq], with an accept proof that checks under the vault's key. */
    private fun Seed.completed(offerId: String, to: String, seq: Long = 1, rev: Long = 20) {
        val wrapHash = "00".repeat(32)
        val accept = LifecycleProof.acceptFromHash(crypto, key(), vaultId, offerId, to, seq, wrapHash)
        server.queue.add(SyncResponse(rev, false, listOf(vault.copy(rev = rev, lastTransfer = TransferRecord(offerId, to, accept, seq, wrapHash))), emptyList(), emptyList(), emptyList()))
    }

    @Test
    fun aHandoverOfAnOfferThisAccountMadeEndsItsOwnership() = runBlocking<Unit> {
        val s = seededMember()
        val tess = enroll("t@example.com")
        s.asOwnerWithVerifiedMember(tess)
        s.engine.offerTransfer(s.vaultId, tess.userId)
        val offer = s.server.transferOffers.single()
        assertTrue(s.engine.isOwnLiveOffer(s.vaultId, offer.offerId, tess.userId), "on record before it was sent")
        assertTrue(s.engine.accountState.doc.ownOffers.any { it.offerId == offer.offerId && it.cancelledAt == null }, "in account state too")

        s.completed(offer.offerId, tess.userId)
        s.engine.sync()
        assertEquals("transfer-complete", s.engine.notices().single { it.vaultId == s.vaultId }.kind)
        assertFalse(s.engine.ownsVault(s.vaultId), "this account's ownership record ends with its own handover")
    }

    @Test
    fun aHandoverOfAnOfferThisAccountCancelledIsWarnedOfAndTheOwnershipRecordIsKept() = runBlocking<Unit> {
        // Finding 1(a): the owner cancels; the server keeps serving the unexpired offer and the target accepts it.
        val s = seededMember()
        val tess = enroll("t@example.com")
        s.asOwnerWithVerifiedMember(tess)
        s.engine.offerTransfer(s.vaultId, tess.userId)
        val offer = s.server.transferOffers.single()
        s.engine.cancelTransfer(s.vaultId)
        assertTrue("cancelTransfer" in s.server.calls)
        assertFalse(s.engine.isOwnLiveOffer(s.vaultId, offer.offerId, tess.userId), "on record as cancelled")

        s.completed(offer.offerId, tess.userId)
        s.engine.sync()
        val n = s.engine.notices().single { it.vaultId == s.vaultId }
        assertEquals("transfer-anomaly", n.kind)
        assertEquals(SyncEngine.TRANSFER_NOT_OFFERED, n.reason)
        assertEquals(tess.userId, n.newOwnerUserId)
        assertTrue(s.engine.ownsVault(s.vaultId), "kept on this account's devices")
        assertEquals(0L, s.cache.lastVerifiedTransferSeq(s.vaultId), "not taken as a verified handover")
        assertTrue(LifecycleNoticeCopy.body(n).second, "a warning")
    }

    @Test
    fun aHandoverOfAnOfferThisAccountNeverMadeIsWarnedOf() = runBlocking<Unit> {
        // Finding 1(b): a member holds the vault's key, so it can make an owner-to-itself offer and accept it.
        val s = seededMember()
        val tess = enroll("t@example.com")
        s.asOwnerWithVerifiedMember(tess)
        s.completed(uuid(), tess.userId)
        s.engine.sync()
        assertEquals(SyncEngine.TRANSFER_NOT_OFFERED, s.engine.notices().single { it.vaultId == s.vaultId }.reason)
        assertTrue(s.engine.ownsVault(s.vaultId))
        // To another member than the offer named: not this account's offer either.
        val s2 = seededMember()
        val other = enroll("o@example.com")
        s2.asOwnerWithVerifiedMember(tess)
        s2.server.members[s2.vaultId] = s2.server.members.getValue(s2.vaultId) + VaultMemberSummary(other.userId, "o@example.com", "O", "writer", Bytes.toB64(other.identityPub), 1)
        s2.engine.offerTransfer(s2.vaultId, tess.userId)
        s2.completed(s2.server.transferOffers.single().offerId, other.userId)
        s2.engine.sync()
        assertEquals(SyncEngine.TRANSFER_NOT_OFFERED, s2.engine.notices().single { it.vaultId == s2.vaultId }.reason)
        assertTrue(s2.engine.ownsVault(s2.vaultId))
    }

    @Test
    fun aHandoverWaitsForTheAccountsOwnRecordOfItsOffers() = runBlocking<Unit> {
        // The offer was made on another device of this account: this device learns of it from account state, read after
        // the pull that reported the handover. It is decided then, never warned of first.
        val s = seededMember()
        val tess = enroll("t@example.com")
        s.asOwnerWithVerifiedMember(tess)
        val offerId = uuid()
        val other = assertNotNull(s.server.accountSealed).let { s.member.openAccountState(it) }
        s.server.accountSealed = s.member.sealAccountState(AccountState.withOwnOffers(other, listOf(OwnOffer(s.vaultId, offerId, tess.userId, 5))).copy(seq = other.seq + 1))
        s.server.accountSeq += 1
        assertFalse(s.engine.isOwnLiveOffer(s.vaultId, offerId, tess.userId), "not on this device yet")

        s.completed(offerId, tess.userId)
        s.engine.sync()
        assertEquals("transfer-complete", s.engine.notices().single { it.vaultId == s.vaultId }.kind)
        assertFalse(s.engine.ownsVault(s.vaultId))

        // While the record cannot be read, the handover is not decided: neither applied nor warned of.
        val s2 = seededMember()
        s2.asOwnerWithVerifiedMember(tess)
        s2.server.accountStateOn = false
        s2.completed(uuid(), tess.userId)
        s2.engine.sync()
        assertTrue(s2.engine.notices().none { it.vaultId == s2.vaultId })
        assertTrue(s2.engine.ownsVault(s2.vaultId))
    }

    @Test
    fun anOfferTheServerRefusesIsOnRecordAsCancelledAndOnlyVerifiedMembersAreOffered() = runBlocking<Unit> {
        val s = seededMember()
        val tess = enroll("t@example.com")
        s.asOwnerWithVerifiedMember(tess)
        // Item 4: someone the server lists but this device never verified is refused before anything is recorded or sent.
        val stranger = enroll("x@example.com")
        s.server.members[s.vaultId] = s.server.members.getValue(s.vaultId) + VaultMemberSummary(stranger.userId, "x@example.com", "X", "writer", Bytes.toB64(stranger.identityPub), 1)
        assertFailsWith<MemberNotVerifiedException> { s.engine.offerTransfer(s.vaultId, stranger.userId) }
        // A verified member whose key the server now serves differently is refused too.
        s.server.members[s.vaultId] = listOf(VaultMemberSummary(tess.userId, "t@example.com", "Tess", "writer", Bytes.toB64(stranger.identityPub), 1))
        assertFailsWith<MemberNotVerifiedException> { s.engine.offerTransfer(s.vaultId, tess.userId) }
        assertTrue(s.server.transferOffers.isEmpty())
        assertTrue(s.engine.ownOffers().isEmpty())

        // An offer the server refuses does not stand: it is on record as cancelled, so a handover of it is warned of.
        s.server.members[s.vaultId] = listOf(VaultMemberSummary(tess.userId, "t@example.com", "Tess", "writer", Bytes.toB64(tess.identityPub), 1))
        s.server.refuseOffers = true
        assertFailsWith<ApiException> { s.engine.offerTransfer(s.vaultId, tess.userId) }
        val refused = s.engine.ownOffers().single()
        assertEquals(tess.userId, refused.toUserId)
        assertNotNull(refused.cancelledAt)
        assertNotNull(s.engine.accountState.doc.ownOffers.single().cancelledAt, "in account state too")
    }

    @Test
    fun acceptingTakesTheOfferShownAndNoOther() = runBlocking<Unit> {
        // Item 2: the offer accepted is the one listed, newer than the last handover this device verified.
        val s = seededMember()
        val expiresAt = testNowMs() + 14L * 86_400_000
        fun offer(offerId: String, seq: Long) = PendingTransfer(s.member.userId, offerId, LifecycleProof.offer(crypto, s.key(), s.vaultId, offerId, s.member.userId, expiresAt, seq), expiresAt, seq)
        val first = offer(uuid(), 1)
        s.server.queue.add(SyncResponse(6, false, listOf(s.vault.copy(rev = 6, pendingTransfer = first)), emptyList(), emptyList(), emptyList()))
        s.engine.sync()
        assertEquals(first.offerId, s.engine.incomingTransfers().single().offerId)
        assertFailsWith<ApiException> { s.engine.acceptTransfer(s.vaultId, uuid()) }
        assertTrue("acceptTransfer" !in s.server.calls)

        // The server swaps the offer: the one shown before is no longer the one pending, and is not accepted.
        val second = offer(uuid(), 1)
        s.server.queue.add(SyncResponse(7, false, listOf(s.vault.copy(rev = 7, pendingTransfer = second)), emptyList(), emptyList(), emptyList()))
        s.engine.sync()
        assertFailsWith<ApiException> { s.engine.acceptTransfer(s.vaultId, first.offerId) }
        assertTrue("acceptTransfer" !in s.server.calls)
        s.engine.acceptTransfer(s.vaultId, second.offerId)
        assertTrue("acceptTransfer" in s.server.calls)

        // An offer whose seq is not past the last verified handover is never listed, so never accepted.
        val s2 = seededMember()
        s2.completed(uuid(), uuid(), seq = 3, rev = 6) // another member's handover
        s2.engine.sync()
        assertEquals(3L, s2.cache.lastVerifiedTransferSeq(s2.vaultId))
        val staleId = uuid()
        val stale = PendingTransfer(s2.member.userId, staleId, LifecycleProof.offer(crypto, s2.key(), s2.vaultId, staleId, s2.member.userId, expiresAt, 3), expiresAt, 3)
        s2.server.queue.add(SyncResponse(8, false, listOf(s2.vault.copy(rev = 8, pendingTransfer = stale)), emptyList(), emptyList(), emptyList()))
        s2.engine.sync()
        assertTrue(s2.engine.incomingTransfers().isEmpty())
        assertFailsWith<ApiException> { s2.engine.acceptTransfer(s2.vaultId, stale.offerId) }
    }

    // ==== transfer actions on the DURABLE cache (v3 wireJson row) ====

    @Test
    fun acceptTransferOnSqliteCache_offerSurvivesRestartThenAcceptSucceeds() = runBlocking<Unit> {
        // The accept/consent surfaces read pendingTransfer straight off cache.vaults(),
        // so the durable cache must hand the full row back — and a restart mid-offer must
        // rebuild the consent surface from it (the row is never re-delivered while the
        // offer merely pends).
        val tmp = newTempDir("andvari-transfer")
        val dbPath = "$tmp/vault.db"
        val owner = enroll("owner@example.com")
        val member = enroll("member@example.com")
        val nv = owner.buildCreateSharedVault("Family")
        val vaultId = nv.vaultId
        val vault = WireVault(vaultId, "shared", 2, nv.request.metaBlob, 0)
        val grant = WireGrant(vaultId, member.userId, "writer", memberSelfWrap(owner, member, vaultId, nv.request.wrappedVk), 3, null)
        val server = FakeServer()
        val key = owner.lifecycleKeyFor(vaultId)

        val offerId = uuid()
        val expiresAt = testNowMs() + 14L * 86_400_000
        val proof = LifecycleProof.offer(crypto, key, vaultId, offerId, member.userId, expiresAt, 1)
        val cache1 = sqliteVaultCache(dbPath, member.userId)
        // A member from before: this device persisted that the vault came to it as a member.
        cache1.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(vaultId)))
        val engine1 = SyncEngine(server.api(), member, cache1)
        server.queue.add(
            SyncResponse(
                5, true, listOf(vault.copy(pendingTransfer = PendingTransfer(member.userId, offerId, proof, expiresAt, 1))),
                listOf(grant), emptyList(), emptyList(),
            ),
        )
        engine1.sync()
        assertNotNull(engine1.pendingTransferFor(vaultId), "the owner-chip surface reads through the durable cache")
        assertEquals(listOf(vaultId), engine1.incomingTransfers().map { it.vaultId })
        engine1.close() // "process death" mid-offer

        val cache2 = sqliteVaultCache(dbPath, member.userId)
        val engine2 = SyncEngine(server.api(), member, cache2)
        engine2.hydrate()
        assertEquals(listOf(vaultId), engine2.incomingTransfers().map { it.vaultId }, "hydrate must rebuild the consent surface")
        engine2.acceptTransfer(vaultId, offerId) // must NOT throw transfer_not_pending
        assertTrue(server.calls.contains("acceptTransfer"))
        assertTrue(engine2.incomingTransfers().isEmpty())
        engine2.close()
        deleteDir(tmp)
    }

    @Test
    fun offerSeqChainsPastCompletedTransferOnSqliteCache() = runBlocking<Unit> {
        // seq = cached lastTransfer.seq + 1. The server relays transferSeq+1 while the
        // proof HMAC binds the CLIENT's seq — a cache that strips lastTransfer would mint
        // seq=1 forever and every second+ offer would silently fail target verification.
        val tmp = newTempDir("andvari-transfer-seq")
        val dbPath = "$tmp/vault.db"
        val owner = enroll("owner@example.com")
        val member = enroll("member@example.com")
        val nv = owner.buildCreateSharedVault("Family")
        val vaultId = nv.vaultId
        val vault = WireVault(vaultId, "shared", 2, nv.request.metaBlob, 0)
        val grant = WireGrant(vaultId, member.userId, "writer", memberSelfWrap(owner, member, vaultId, nv.request.wrappedVk), 3, null)
        val server = FakeServer()
        val key = owner.lifecycleKeyFor(vaultId)

        // A COMPLETED transfer (seq=1, verified via the relayed wrapHash) is delivered.
        val doneOffer = uuid()
        val wrapHash = "00".repeat(32)
        val acceptProof = LifecycleProof.acceptFromHash(crypto, key, vaultId, doneOffer, member.userId, 1, wrapHash)
        val cache = sqliteVaultCache(dbPath, member.userId)
        // A member from before: this device persisted that the vault came to it as a member.
        cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(vaultId)))
        val engine = SyncEngine(server.api(), member, cache)
        server.queue.add(
            SyncResponse(
                5, true, listOf(vault.copy(lastTransfer = TransferRecord(doneOffer, member.userId, acceptProof, 1, wrapHash))),
                listOf(grant), emptyList(), emptyList(),
            ),
        )
        engine.sync()
        // A6b: the accept was made on another device of this account, which recorded the ownership in account state.
        server.accountStateOn = true
        engine.accountState.update { AccountState.withOwned(it, vaultId, 1) }
        // Sharing review 2026-11 (item 4): the next owner is someone verified on this device.
        val next = enroll("next@example.com")
        server.members[vaultId] = listOf(VaultMemberSummary(next.userId, "next@example.com", "Next", "writer", Bytes.toB64(next.identityPub), 1))
        assertNotNull(engine.verifyMemberTyped(UserLookupResponse(next.userId, "Next", Bytes.toB64(next.identityPub)), next.identityFingerprintShort()))

        engine.offerTransfer(vaultId, next.userId)
        val sent = server.transferOffers.single()
        val expected = LifecycleProof.offer(crypto, key, vaultId, sent.offerId, next.userId, sent.expiresAt, 2)
        assertTrue(LifecycleProof.verify(expected, sent.proof), "the offer proof must bind seq=2 (lastTransfer.seq+1)")
        engine.close()
        deleteDir(tmp)
    }

    // ==== F19 move/copy copy-leg-first sequencing (design §8) ====

    @Test
    fun deniedCopyLeg_abortsSourceUntouched_noDeleteLeg() = runBlocking<Unit> {
        val s = seededMember("writer")
        val target = s.member.personalVaultId
        s.server.denyVaults.add(target)
        val g = s.engine.newMoveGesture(s.itemId, target, del = true)
        assertFailsWith<CopyDeniedException> { s.engine.runGesture(g) }
        assertEquals(1, s.server.pushes.size) // ONLY the copy leg — the delete leg never ran
        assertNotNull(s.engine.item(s.itemId)) // source untouched
    }

    @Test
    fun deleteLegConflict_abortsWithoutDeletingSource() = runBlocking<Unit> {
        val s = seededMember("writer")
        s.server.conflictItems.add(s.itemId) // the delete of the SOURCE conflicts (source moved on)
        val g = s.engine.newMoveGesture(s.itemId, s.member.personalVaultId, del = true)
        assertFailsWith<ItemChangedException> { s.engine.runGesture(g) }
        assertTrue(s.server.pushes.size >= 2) // copy leg applied, delete leg attempted
        assertNotNull(s.engine.item(s.itemId)) // source NOT deleted
    }

    @Test
    fun deleteLegUsesRevOfContentCopied_notCacheRev() = runBlocking<Unit> {
        val s = seededMember("writer")
        val g = s.engine.newMoveGesture(s.itemId, s.member.personalVaultId, del = true)
        s.engine.runGesture(g)
        val delLeg = s.server.pushes.first { it.firstOrNull()?.op == "delete" }.first()
        assertEquals(s.item.rev, delLeg.baseItemRev)
        assertNull(s.engine.item(s.itemId)) // moved out
    }

    @Test
    fun unknownCopyStatus_abortsSourceUntouched() = runBlocking<Unit> {
        val s = seededMember("writer")
        val target = s.member.personalVaultId
        s.server.unknownStatusVaults.add(target) // future/unknown per-mutation status on the copy
        val g = s.engine.newMoveGesture(s.itemId, target, del = true)
        val e = assertFailsWith<ApiException> { s.engine.runGesture(g) }
        assertEquals("copy_unconfirmed", e.code)
        assertEquals(1, s.server.pushes.size) // the delete leg never ran
        assertNotNull(s.engine.item(s.itemId))
    }

    @Test
    fun emptyCopyResults_abortsSourceUntouched() = runBlocking<Unit> {
        val s = seededMember("writer")
        val target = s.member.personalVaultId
        s.server.emptyResultsVaults.add(target) // malformed reply — no per-mutation result at all
        val g = s.engine.newMoveGesture(s.itemId, target, del = true)
        val e = assertFailsWith<ApiException> { s.engine.runGesture(g) }
        assertEquals("copy_unconfirmed", e.code)
        assertEquals(1, s.server.pushes.size)
        assertNotNull(s.engine.item(s.itemId))
    }

    @Test
    fun copyRetryReusesGestureDerivedMutationId() = runBlocking<Unit> {
        val s = seededMember("writer")
        val g = s.engine.newMoveGesture(s.itemId, s.member.personalVaultId, del = false) // copy only
        s.engine.runGesture(g)
        val firstCopyId = s.server.pushes.first { it.firstOrNull()?.itemId == g.newItemId }.first().mutationId
        val before = s.server.pushes.size
        s.engine.runGesture(g) // the SAME gesture again (a retry)
        assertTrue(s.server.pushes.size > before)
        val retryCopyId = s.server.pushes.drop(before).first { it.firstOrNull()?.itemId == g.newItemId }.first().mutationId
        assertEquals(firstCopyId, retryCopyId) // deterministic from gestureId → server dedup converges
    }

    @Test
    fun bulkCopyMemoizesGesturesPerSourceItem_retryConverges() = runBlocking<Unit> {
        val s = seededMember("writer")
        val copied = s.engine.copyAllToPersonal(s.vaultId)
        assertEquals(1, copied)
        val firstIds = s.server.pushes.flatten().filter { it.op == "put" && it.vaultId == s.member.personalVaultId }.map { it.mutationId }
        val before = s.server.pushes.size
        s.engine.copyAllToPersonal(s.vaultId) // a retry of the same bulk rescue
        val retryIds = s.server.pushes.drop(before).flatten().filter { it.op == "put" && it.vaultId == s.member.personalVaultId }.map { it.mutationId }
        assertEquals(firstIds, retryIds) // memoized gestures → identical mutationIds → dedup, not duplicates
    }

    @Test
    fun bulkCopyRemintsGestureWhenSourceRevChanges() = runBlocking<Unit> {
        // #5: a gesture memo is only valid for UNCHANGED source content — a rev bump must
        // remint (fresh ids), or a replayed stale gesture would copy a stale snapshot.
        val s = seededMember("writer")
        s.engine.copyAllToPersonal(s.vaultId)
        val firstIds = s.server.pushes.flatten().filter { it.op == "put" && it.vaultId == s.member.personalVaultId }.map { it.mutationId }.toSet()
        // The source item changes on another device (rev bump re-delivered).
        val newBlob = s.owner.encryptItem(s.vaultId, s.itemId, doc.copy(name = "changed upstream")).blob
        s.server.queue.add(SyncResponse(9, false, emptyList(), emptyList(), listOf(s.item.copy(rev = 9, blob = newBlob)), emptyList()))
        s.engine.sync()
        val before = s.server.pushes.size
        s.engine.copyAllToPersonal(s.vaultId)
        val retryIds = s.server.pushes.drop(before).flatten().filter { it.op == "put" && it.vaultId == s.member.personalVaultId }.map { it.mutationId }.toSet()
        assertTrue(retryIds.isNotEmpty() && firstIds.intersect(retryIds).isEmpty(), "changed source ⇒ fresh gesture ⇒ new mutationIds")
    }

    // ==== review fixes: concurrency, durability, and error-surfacing (#0–#4, #6) ====

    @Test
    fun interleavedSyncs_parkableEditIsNeverClassifiedOffAStalePull() = runBlocking<Unit> {
        // #0: a background sync whose snapshot PREDATES the delete must never classify the
        // save's staged denial — the whole cycle is mutex-serialized (epoch guard as belt).
        val s = seededMember("writer")
        val deleteId = uuid()
        val purgeAt = testNowMs() + 7L * 86_400_000

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        s.server.syncEntered = entered
        s.server.syncRelease = release
        s.server.queue.add(s.server.emptySync(6)) // background sync A's STALE response (pre-delete)
        s.server.denyVaults.add(s.vaultId)
        s.server.queue.add(
            SyncResponse(
                7, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = purgeAt, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, s.key(), s.vaultId, deleteId))),
            ),
        )

        val a = async { runCatching { s.engine.sync() } }
        entered.await() // A is mid-pull (holding the sync serialization)
        val b = async { runCatching { s.engine.save(s.itemId, doc.copy(name = "mid-flight edit"), s.vaultId) } }
        delay(50) // give B every chance to misbehave if serialization were missing
        release.complete(Unit)
        assertTrue(a.await().isSuccess)
        assertTrue(b.await().isSuccess, "the denied edit must be PARKED, never thrown-and-dropped")

        val n = s.engine.notices().find { it.vaultId == s.vaultId }
        assertEquals("deleted", n?.kind)
        assertEquals(1, n?.parkedCount)
        assertEquals(1, s.cache.getHeld(s.vaultId)?.parked?.size)
    }

    @Test
    fun genuineDenialOfUnrelatedEditSurfacesThroughLifecycleReconcile() = runBlocking<Unit> {
        // #1: deleting vault V must not SWALLOW the denial verdict for a queued edit to an
        // unrelated vault W — the delete stands, but the dropped-edit info must propagate.
        val s = seededMember("writer")
        val personal = s.member.personalVaultId

        // Queue an edit to W (= personal) that fails transport-side → stays queued.
        s.server.failNextPush = true
        assertFailsWith<ApiException> { s.engine.save(null, doc.copy(name = "queued edit"), vaultId = personal) }
        assertEquals(1, s.cache.pending().size)

        // The server now denies writes to W (role change), and V's tombstone arrives on
        // the delete's own reconcile pull (self-initiated → clean drop, no banner).
        s.server.denyVaults.add(personal)
        val deleteId = uuid()
        s.server.queue.add(
            SyncResponse(
                8, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = testNowMs() + 1000, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, s.key(), s.vaultId, deleteId))),
            ),
        )
        val e = assertFailsWith<ApiException> { s.engine.deleteSharedVault(s.vaultId) }
        assertEquals("denied", e.code)
        // The delete itself stands: V left the live view, the server call was made.
        assertTrue(s.server.calls.contains("deleteVault"))
        assertNull(s.engine.item(s.itemId))
        // The genuinely denied W-edit was durably dropped — nothing queued, nothing staged.
        assertTrue(s.cache.pending().isEmpty())
        assertTrue(s.cache.stagedDenied().isEmpty())
    }

    @Test
    fun stagedDenialSurvivesProcessDeath_thenParksOnTheNextPull() = runBlocking<Unit> {
        // #2: the denial→classifying-pull window must be crash-durable — process death in
        // between must not destroy the edit F21 promises to park.
        val tmp = newTempDir("andvari-park")
        val dbPath = "$tmp/vault.db"
        val owner = enroll("owner@example.com")
        val member = enroll("member@example.com")
        val nv = owner.buildCreateSharedVault("Family")
        val vaultId = nv.vaultId
        val itemId = owner.newItemId()
        val vault = WireVault(vaultId, "shared", 2, nv.request.metaBlob, 0)
        val grant = WireGrant(vaultId, member.userId, "writer", memberSelfWrap(owner, member, vaultId, nv.request.wrappedVk), 3, null)
        val item = WireItem(itemId, vaultId, 4, 0, 0, false, false, 1, emptyList(), owner.encryptItem(vaultId, itemId, doc).blob)
        val server = FakeServer()

        val cache1 = sqliteVaultCache(dbPath, member.userId)
        // A member from before: this device persisted that the vault came to it as a member.
        cache1.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(vaultId)))
        val engine1 = SyncEngine(server.api(), member, cache1)
        server.queue.add(SyncResponse(5, true, listOf(vault), listOf(grant), listOf(item), emptyList()))
        engine1.sync()

        // The denial lands, but its classifying pull FAILS — then the process dies.
        server.denyVaults.add(vaultId)
        server.failNextSync = true
        assertFailsWith<ApiException> { engine1.save(itemId, doc.copy(name = "edited before death"), vaultId) }
        assertEquals(1, cache1.stagedDenied().size) // durably staged, not lost with the dequeue
        engine1.close() // "process death"

        // Relaunch on the same db: hydrate reloads the staged denial; the delete arrives.
        val cache2 = sqliteVaultCache(dbPath, member.userId)
        val engine2 = SyncEngine(server.api(), member, cache2)
        engine2.hydrate()
        val deleteId = uuid()
        val key = owner.lifecycleKeyFor(vaultId)
        server.queue.add(
            SyncResponse(
                7, false, emptyList(), emptyList(), emptyList(), listOf(vaultId),
                listOf(RemovedGrantInfo(vaultId, "deleted", purgeAt = testNowMs() + 7L * 86_400_000, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, key, vaultId, deleteId))),
            ),
        )
        engine2.sync()
        val held = cache2.getHeld(vaultId)
        assertEquals(1, held?.parked?.size, "the pre-death edit must be parked, not destroyed")
        val n = engine2.notices().find { it.vaultId == vaultId }
        assertEquals("deleted", n?.kind)
        assertEquals(1, n?.parkedCount)
        engine2.close()
    }

    @Test
    fun replayDeniedOnLiveVault_calmNoticeNotAThrow() = runBlocking<Unit> {
        // #3+#6: parked edits replay through the durable queue on reinstate; a replay
        // denied on the now-live vault (re-added as READER) is a calm one-time notice.
        val s = seededMember("writer")
        val deleteId = uuid()
        s.server.denyVaults.add(s.vaultId)
        s.server.queue.add(
            SyncResponse(
                6, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = testNowMs() + 7L * 86_400_000, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, s.key(), s.vaultId, deleteId))),
            ),
        )
        s.engine.save(s.itemId, doc.copy(name = "edited in-flight"), s.vaultId) // parked, not thrown

        // Restore arrives but our grant comes back as READER — the replay will be denied.
        val restoredVault = s.vault.copy(rev = 8, restoreProof = LifecycleProof.restore(crypto, s.key(), s.vaultId, deleteId), deleteId = deleteId)
        s.server.queue.add(SyncResponse(9, false, listOf(restoredVault), listOf(s.grant.copy(role = "reader", rev = 9)), listOf(s.item.copy(rev = 9)), emptyList()))
        s.engine.sync() // must NOT throw — the replay denial is a notice, not a failure

        // LC-1: the replay is denied by the flush that pull() runs right AFTER reinstating — i.e.
        // after this pull's snapshot was fetched. Classifying it against that same snapshot is the
        // unsound step the old fast-path took (and the race that let a re-delete destroy the edit).
        // The verdict now waits for a pull that STARTED after the denial: this sync leaves the edit
        // staged — never dropped, never re-pushed — and the next one settles it.
        assertTrue("restored" in s.engine.notices().filter { it.vaultId == s.vaultId }.map { it.kind })
        assertNotNull(s.engine.item(s.itemId)) // the vault is live again
        assertTrue(s.cache.pending().isEmpty(), "a staged denial is never re-pushed (no retry loop)")
        assertEquals(1, s.cache.stagedDenied().size, "the edit is held for the classifying pull, not dropped")

        val before = s.server.pushes.size
        s.engine.sync() // a fresh pull completes → the verdict lands: vault LIVE → calm drop
        assertEquals(before, s.server.pushes.size) // no retry loop

        val kinds = s.engine.notices().filter { it.vaultId == s.vaultId }.map { it.kind }
        assertTrue("replay-denied" in kinds, "got $kinds")
        assertTrue(s.cache.pending().isEmpty() && s.cache.stagedDenied().isEmpty()) // durably dropped
    }

    @Test
    fun failedReconcileNeverLeavesAStaleSelfInitiationMarker() = runBlocking<Unit> {
        // #4: a delete whose reconcile pull fails must not leave a suppressDrop entry that
        // later misreads a GENUINE removal as self-initiated (holding-area bypass).
        val s = seededMember("writer")
        s.server.failNextSync = true
        s.engine.deleteSharedVault(s.vaultId) // reconcile fails (transport) → swallowed
        assertNull(s.engine.item(s.itemId)) // local fallback drop ran

        // The vault is restored elsewhere and re-delivered live.
        s.server.queue.add(SyncResponse(8, false, listOf(s.vault.copy(rev = 8)), listOf(s.grant.copy(rev = 8)), listOf(s.item.copy(rev = 8)), emptyList()))
        s.engine.sync()
        assertNotNull(s.engine.item(s.itemId))
        // Re-added by the account's own wrap, the vault never awaits review: "Accept" is refused, typed, and nothing
        // changes (no vouch recorded, no notice, the key still opens it).
        val vouchesBefore = s.cache.clientState(SyncEngine.LEGACY_AUTHORIZED_KEY)
        val noticesBefore = s.engine.notices()
        assertFailsWith<VaultNotAwaitingReviewException> { s.engine.acceptLegacyVault(s.vaultId) }
        assertFalse(s.member.isLegacyReadOnly(s.vaultId))
        assertTrue(s.member.hasVault(s.vaultId))
        assertEquals(vouchesBefore, s.cache.clientState(SyncEngine.LEGACY_AUTHORIZED_KEY))
        assertEquals(noticesBefore, s.engine.notices())

        // A LATER genuine delete must park + notice — never a silent self-initiated drop.
        val deleteId = uuid()
        s.server.queue.add(
            SyncResponse(
                9, false, emptyList(), emptyList(), emptyList(), listOf(s.vaultId),
                listOf(RemovedGrantInfo(s.vaultId, "deleted", purgeAt = testNowMs() + 7L * 86_400_000, deleteId = deleteId, deleteProof = LifecycleProof.delete(crypto, s.key(), s.vaultId, deleteId))),
            ),
        )
        s.engine.sync()
        // H71: the live re-delivery above (a vault this device no longer held the key for)
        // also minted the calm "added" notice first — the web F20 twin does the same — so
        // look for the delete notice by kind rather than taking the vault's first notice.
        assertEquals("added", s.engine.notices().first { it.vaultId == s.vaultId }.kind)
        assertTrue(s.engine.notices().any { it.vaultId == s.vaultId && it.kind == "deleted" })
        assertNotNull(s.cache.getHeld(s.vaultId))
    }
}
