package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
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
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A delete that folds the item's waiting puts goes from the revision this device holds at the delete (what the person
 * sees), never from an older folded put's base, on the sync engine (the engine of the iPhone app and the AutoFill
 * vault). A member's edit waits in the queue (its push was answered with no result for it) while a pull brings a newer
 * revision of the item from the co-writer; the member then deletes the item. The delete folds the waiting edit and goes
 * from the revision held: the server takes it.
 *
 * The server here grades as the real one does: one revision count for the whole server; a put at a stale base is kept
 * and flagged, the displaced row handed back; a delete at a stale base is refused with the live row and stores nothing.
 * While [noResults] is true it answers a push with no result for any of its rows and applies none of them.
 */
class SyncEngineDeleteFromTheHeldRevisionTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account =
        Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account

    private val owner = enroll("owner@example.com")
    private val member = enroll("member@example.com")
    private val nv = owner.buildCreateSharedVault("Family")
    private val v: String = nv.vaultId

    /** The vault key, as the real share gives it: the owner's wrap opened under the owner's key. */
    private val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))
    private val x: String = owner.newItemId()

    /** The engine's clock: it moves only when the test moves it. */
    private var now = 1_763_164_800_000L

    // ==== the server ====

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val vault = WireVault(v, "shared", 2, nv.request.metaBlob, 0)
    private val grant = WireGrant(v, member.userId, "writer", Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(v, member.userId)), 3, null)
    private var rev = 10L
    private val rows = LinkedHashMap<String, WireItem>()

    /** Every change the device sent, in order, answered or not. */
    private val sent = ArrayList<Mutation>()

    /** While true, a push is answered with no result for any of its rows, and none of them is applied. */
    private var noResults = false

    private fun itemAt(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    /** The co-writer's version [n] of the item, sealed in the test at counter [n], as the live row at a new revision. */
    private fun write(n: Long) {
        val prev = rows[x]
        val r = ++rev
        rows[x] = WireItem(x, v, r, prev?.createdAt ?: r, r, false, false, 1, emptyList(), sealWithCounter(crypto, vk, v, x, itemAt(n), n.toString()))
    }

    private fun apply(m: Mutation): MutationResult {
        val prev = rows[m.itemId]
        val up = m.item
        if (m.op != "put" || up == null) {
            if (prev == null || prev.deleted) return MutationResult(m.mutationId, "applied")
            if (m.baseItemRev < prev.rev) return MutationResult(m.mutationId, "conflict", prev.rev, serverItem = prev)
            val r = ++rev
            rows[m.itemId] = prev.copy(rev = r, updatedAt = r, deleted = true, conflict = false, attachmentIds = emptyList(), blob = null)
            return MutationResult(m.mutationId, "applied", r)
        }
        val conflict = prev != null && (m.baseItemRev < prev.rev || prev.deleted)
        val r = ++rev
        rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: r, r, false, conflict && prev?.deleted != true, up.formatVersion, up.attachmentIds, up.blob)
        return if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = prev) else MutationResult(m.mutationId, "applied", r)
    }

    private fun served(since: Long): SyncResponse =
        if (since == 0L) SyncResponse(rev, true, listOf(vault), listOf(grant), rows.values.toList(), emptyList())
        else SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since }, emptyList())

    private fun api(): AndvariApi {
        val engine = MockEngine { req ->
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            val path = req.url.encodedPath
            when {
                path == "/api/v1/sync" ->
                    respond(json.encodeToString(SyncResponse.serializer(), served(req.url.parameters["since"]?.toLong() ?: 0L)), HttpStatusCode.OK, jsonHeaders)
                path == "/api/v1/sync/push" -> {
                    val ms = json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()).mutations
                    sent += ms
                    val results = if (noResults) emptyList() else ms.map { apply(it) }
                    respond(json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)), HttpStatusCode.OK, jsonHeaders)
                }
                path.startsWith("/api/v1/items/") && path.endsWith("/versions") -> {
                    val id = path.removePrefix("/api/v1/items/").removeSuffix("/versions")
                    respond(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, emptyList())), HttpStatusCode.OK, jsonHeaders)
                }
                else -> respond("""{"error":"not_found","message":"not_found"}""", HttpStatusCode.NotFound, jsonHeaders)
            }
        }
        return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
    }

    // ==== the member's device ====

    /** A member from before: this device persisted that the vault came to it as a member. */
    private val cache = InMemoryVaultCache().also { it.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v))) }
    private val engine = SyncEngine(api(), member, cache, clock = { now })

    /** One sync, minutes after the last; its outcome is not judged. */
    private fun sync() {
        now += MINUTES_APART
        runBlocking { runCatching { engine.sync() } }
    }

    @Test
    fun aWaitingPutOlderThanTheHeldRevision_foldedIntoADelete_leavesTheDeleteTaken() {
        write(4)
        runBlocking { engine.sync() }
        val shown = engine.open(x)?.doc ?: throw AssertionError("rig: the device shows the item")
        assertEquals(passwordAt(4), shown.login?.password, "rig: the device holds version 4")
        // The push of the member's edit gets no result for it: the edit waits in the queue.
        noResults = true
        runBlocking { runCatching { engine.save(x, shown.copy(login = shown.login?.copy(password = WAITING_EDIT)), v) } }
        // A newer revision lands from the co-writer; the device's next pull brings it while the edit still waits.
        write(5)
        sync()
        val waiting = cache.pending().filter { it.itemId == x }
        val held = cache.envelope(x) ?: throw AssertionError("rig: the device holds the item")
        assertTrue(waiting.size == 1 && waiting.single().op == "put", "rig: the edit waits in the queue: ${waiting.map { it.op }}")
        assertTrue(!held.deleted && waiting.single().baseItemRev < held.rev, "rig: the waiting edit is older than the revision held: base ${waiting.single().baseItemRev}, held ${held.rev}")
        noResults = false
        val from = sent.size
        runBlocking { runCatching { engine.remove(x) } }
        repeat(2) { sync() }

        val row = rows.getValue(x)
        assertTrue(row.deleted, "the delete is taken: the item is deleted on the server (a live row at rev ${row.rev})")
        val after = sent.drop(from).filter { it.itemId == x }
        assertEquals(listOf("delete"), after.map { it.op }, "the edit folds into the delete: only the delete is sent")
        assertEquals(held.rev, after.single().baseItemRev, "the delete goes from the revision held at the delete")
        assertFalse(engine.items().any { it.itemId == x }, "the item stays out of the device's list")
        assertEquals(emptyList(), engine.notices().map { it.kind }, "nothing is said")
    }

    private companion object {
        /** The password of the member's waiting edit. */
        const val WAITING_EDIT = "the password of the waiting edit"

        /** The time between two syncs. */
        const val MINUTES_APART = 6 * 60_000L
    }
}
