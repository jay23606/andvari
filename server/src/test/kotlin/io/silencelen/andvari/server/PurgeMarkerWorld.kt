package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.silencelen.andvari.core.model.wire.DeletedItemsResponse
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.RevResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.withTimeout
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One server for one test, set up, on a clock the test moves by hand, driven through its real routes. A "device" of a
 * member is the cursor it last synced at: a pull with that `since` is what that device sees next. People made with
 * [member] get a fresh access token on the same device whenever [later] moves the clock (an access token lives one
 * hour).
 */
class PurgeMarkerWorld(val app: ApplicationTestBuilder, val s: Services, val clock: MutableClock, val c: HttpClient) {
    private val people = ArrayList<Me>()

    suspend fun member(email: String): Me = Flow.member(c, s, email).also { people += it }

    /** Move the clock by [ms] and give every person a fresh access token on the same device. */
    fun later(ms: Long) {
        clock.advance(ms)
        for (me in people) {
            val token = s.db.tx { db -> s.sessions.issue(db, me.userId, me.deviceId, "linux", passwordLogin = true).accessToken }
            me.session = me.session!!.copy(accessToken = token)
        }
    }

    /**
     * Live until [t] as a server does: the clock moves at most a day at a time, and the janitor's whole sweep (the job the
     * server runs once a day) runs after each move, so its paced clock keeps up with the host's.
     */
    fun liveUntil(t: Long) {
        while (clock.now() < t) {
            later(minOf(Clock.DAY_MS, t - clock.now()))
            s.janitor.sweep(clock.now())
        }
    }

    /** A shared vault owned by [owner], with each of [writers] added as a writer. */
    suspend fun sharedVault(owner: Me, vararg writers: Me): SharedVault =
        SharedVault(c, s, owner).create().also { v -> for (w in writers) v.add(w, MemberRole.WRITER) }

    /** One push `put` of [itemId] with a short [blob]: the single result. */
    suspend fun put(
        me: Me, vaultId: String, itemId: String, base: Long, blob: String = "QUJD", files: List<String> = emptyList(), mutationId: String = uuid(),
    ): MutationResult {
        val ids = files.joinToString(",", "[", "]") { "\"$it\"" }
        val body = """{"mutations":[{"mutationId":"$mutationId","op":"put","itemId":"$itemId","vaultId":"$vaultId","baseItemRev":$base,"item":{"formatVersion":2,"attachmentIds":$ids,"blob":"$blob"}}]}"""
        val r = c.call(HttpMethod.Post, "/api/v1/sync/push", body, me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(PushResponse.serializer(), r.bodyAsText()).results.single()
    }

    /** A put that must be applied: its new rev. */
    suspend fun save(me: Me, vaultId: String, itemId: String, base: Long, blob: String = "QUJD", files: List<String> = emptyList()): Long {
        val r = put(me, vaultId, itemId, base, blob, files)
        assertEquals(MutationStatus.APPLIED, r.status, "the save is applied: ${r.reason}")
        return r.newItemRev!!
    }

    /** A move into the trash that must be applied: the tombstone's rev. */
    suspend fun delete(me: Me, vaultId: String, itemId: String, base: Long): Long {
        val r = c.deleteItem(me, vaultId, itemId, base)
        assertEquals(MutationStatus.APPLIED, r.status, "the delete is applied: ${r.reason}")
        return r.newItemRev!!
    }

    /** "Delete forever" of a trashed item; it must be taken. The rev the answer carries. */
    suspend fun deleteForever(me: Me, itemId: String): Long {
        val r = c.call(HttpMethod.Post, "/api/v1/items/$itemId/purge", null, me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(RevResponse.serializer(), r.bodyAsText()).rev
    }

    /** Upload a small file bound to [itemId] in [vaultId]; it must be taken. Its id. */
    suspend fun send(me: Me, vaultId: String, itemId: String): String {
        val id = uuid()
        val r = c.upload(me.token, id, vaultId, itemId)
        assertEquals(200, r.status.value, r.bodyAsText())
        return id
    }

    /** The raw answer of a pull from cursor [since]. */
    suspend fun pullAnswer(me: Me, since: Long): HttpResponse = c.call(HttpMethod.Get, "/api/v1/sync?since=$since", token = me.token)

    /** A pull from cursor [since]; it must be answered 200. */
    suspend fun pull(me: Me, since: Long): SyncResponse {
        val r = pullAnswer(me, since)
        assertEquals(200, r.status.value, r.bodyAsText().take(300))
        return WireJson.json.decodeFromString(SyncResponse.serializer(), r.bodyAsText())
    }

    /** The row for [itemId] in a pull, or null. */
    fun SyncResponse.rowOf(itemId: String): SyncItem? = items.singleOrNull { it.itemId == itemId }

    /** The global rev now. */
    fun globalRev(): Long = s.db.read { currentRev(it) }

    /** Whatever the server stores for [itemId] in its item rows, or null. */
    fun storedRow(itemId: String): SyncItem? = s.db.read { db -> Items.byId(db, itemId) }

    /** How many earlier versions the server keeps for [itemId]. */
    fun versionsKept(itemId: String): Long = s.db.read { db -> db.count("SELECT COUNT(*) FROM item_versions WHERE itemId=?", itemId) }

    /** [row] holds no item content: a deletion, no blob, no file ids. */
    fun assertNoContent(row: SyncItem, what: String) {
        assertTrue(row.deleted, "$what: it is a deletion")
        assertNull(row.blob, "$what: it carries no blob")
        assertEquals(emptyList(), row.attachmentIds, "$what: it names no file")
        assertTrue(!row.conflict, "$what: it is not marked as a conflict")
    }

    /**
     * Nobody gets [itemId] back as a live item: not a full pull of any of [people], not their pull from [since], and not
     * the server's stored row.
     */
    suspend fun assertNotLiveForAnyone(itemId: String, since: Long, what: String) {
        storedRow(itemId)?.let { assertNoContent(it, "$what: the server's stored row") }
        for (me in people) {
            pull(me, 0).rowOf(itemId)?.let { assertNoContent(it, "$what: ${me.email}'s full pull") }
            pull(me, since).rowOf(itemId)?.let { assertNoContent(it, "$what: ${me.email}'s pull from $since") }
        }
    }

    /** The item ids of [me]'s trash list. */
    suspend fun trash(me: Me): List<String> {
        val r = c.call(HttpMethod.Get, "/api/v1/items/deleted", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(DeletedItemsResponse.serializer(), r.bodyAsText()).items.map { it.itemId }
    }

    /** An events socket of [me], open and registered (it has answered a ping). */
    suspend fun socket(me: Me): DefaultClientWebSocketSession =
        app.createClient { install(WebSockets) }.webSocketSession("/api/v1/events") { header("Authorization", "Bearer ${me.token}") }.also {
            it.send(Frame.Text("ping"))
            assertEquals("pong", (withTimeout(5_000) { it.incoming.receive() } as Frame.Text).readText())
        }

    /** The socket's next frame is exactly the bell for [rev]. */
    suspend fun DefaultClientWebSocketSession.expectBell(rev: Long, what: String) {
        val f = withTimeout(5_000) { incoming.receive() }
        assertEquals("""{"type":"rev","rev":$rev}""", (f as Frame.Text).readText(), what)
    }
}

/** One test on a fresh server whose instance is set up, with a clock at a fixed start. */
fun purgeMarkerTest(body: suspend PurgeMarkerWorld.() -> Unit) = testApplication {
    val clock = MutableClock(1_800_000_000_000L)
    val s = TestKit.services(clock = clock)
    application { andvariModule(s) }
    Flow.finishSetup(client, s)
    PurgeMarkerWorld(this, s, clock, client).body()
}
