package io.silencelen.andvari.server

import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every answer under `/api/` says it is not to be kept: `Cache-Control: no-store`, on a success and on a refusal, on
 * JSON, plain text and an attachment's bytes alike. A browser keeps an answer that says nothing in its HTTP cache on
 * disk, and a sign-out empties local storage and IndexedDB, not that cache: the account's wrapped key with its salt and
 * cost, and the vault's sealed items, would stay on a shared computer for whoever uses the profile next, on a browser
 * that never chose the offline copy. A bearer header does not stop a browser from keeping an answer.
 *
 * The routes are read from the server's own routing tree, so a route added later, in any way, is held to this too.
 */
class ApiAnswersNoStoreTest {
    private val get = HttpMethod.Get
    private val post = HttpMethod.Post

    /** The answers of [rows] that do not carry `no-store`, one line each. */
    private suspend fun withoutNoStore(rows: List<Pair<String, HttpResponse>>): List<String> =
        rows.filter { (_, r) -> "no-store" !in NoStoreWorld.cacheDirectives(r) }.map { (what, r) -> NoStoreWorld.line(what, r) }

    /** The walk reads the routing tree itself: it finds every `/api/` route of the route table, and the routes outside it. */
    @Test
    fun theWalk_findsEveryApiRouteOfTheTable_andTheOnesRegisteredBesideIt() = testApplication {
        val w = noStoreWorld()
        val walked = w.apiLeaves().toSet()
        val table = WireRoute.entries.filter { it.path.startsWith("/api/") }.map { ApiLeaf(it.method, it.path) }
        assertEquals(emptyList(), table.filter { it !in walked }, "routes of the table the walk did not find")
        // Registered outside the table's helper: the end of one tab's session, and the JSON 404 for any other /api/ path.
        assertTrue(ApiLeaf("POST", "/api/v1/auth/end-session") in walked, walked.toString())
        assertTrue(ApiLeaf("GET", "/api/{path...}") in walked, walked.toString())
        assertTrue(walked.size >= table.size, "${walked.size} leaves")
    }

    /**
     * A request no route takes as far as its handler: no client version (`426`), or a path no route owns (`404`). The
     * answer is the server's refusal, and it is still not to be kept.
     */
    @Test
    fun everyApiRoute_refusedBeforeItsHandler_answersNoStore() = testApplication {
        val w = noStoreWorld()
        val rows = ArrayList<Pair<String, HttpResponse>>()
        for (leaf in w.apiLeaves()) {
            val p = NoStoreWorld.pathOf(leaf)
            val r = w.c.request(p) {
                method = HttpMethod(leaf.method)
                header("X-Forwarded-For", randomIp())
            }
            rows += "$leaf, no client version" to r
        }
        assertTrue(rows.size > WireRoute.entries.count { it.path.startsWith("/api/") }, "the walk reached ${rows.size} routes")
        val missing = withoutNoStore(rows)
        assertEquals(emptyList(), missing, missing.joinToString("\n"))
    }

    /**
     * Every route, called with a live session of a browser and an empty body: whatever the handler answers (a success,
     * `400`, `403`, `404`, `409`), the answer is not to be kept. A fresh session per route, so a sign-out on one route
     * does not change what the next one answers.
     */
    @Test
    fun everyApiRoute_withASession_answersNoStore_whateverItAnswers() = testApplication {
        val w = noStoreWorld()
        val account = TestKit.seedAccount(w.s, "walker@example.com")
        val rows = ArrayList<Pair<String, HttpResponse>>()
        for (leaf in w.apiLeaves()) {
            val token = TestKit.session(w.s, account, platform = "web")
            val m = HttpMethod(leaf.method)
            val body = if (m == get || m == HttpMethod.Delete) null else "{}"
            val r = w.c.call(m, NoStoreWorld.pathOf(leaf), body, token, client = "web/1.0.0")
            rows += "$leaf, with a session" to r
        }
        val missing = withoutNoStore(rows)
        assertEquals(emptyList(), missing, missing.joinToString("\n"))
    }

    /**
     * The answers that carry what a stranger at a shared computer must not find in the browser's cache, each answered
     * `200` on a real account: the tokens of a sign-in and a refresh, the account's keys (salt, cost, wrapped key), the
     * vault's sealed items, the account's sealed state, an item's earlier versions, an attachment's sealed bytes, the
     * devices, the trash, the usage record, the deletion preview, the events ticket, the operator's status.
     */
    @Test
    fun theAnswersThatCarryTheAccount_answerNoStore() = testApplication {
        val w = noStoreWorld()
        val c = w.c
        val op = Flow.finishSetup(c, w.s)
        val me = Flow.member(c, w.s, "member@example.com", platform = "web")
        val pv = me.personalVaultId
        val itemId = uuid()
        val first = c.putItem(me, pv, itemId)
        c.putItem(me, pv, itemId, blob = "QUJE", base = first.newItemRev!!)
        val aid = uuid()
        assertEquals(200, c.upload(me.token, aid, pv, itemId).status.value)

        val signIn = c.signIn(me.loginBody(secret = b32()), client = "web/1.0.0")
        val session = WireJson.json.decodeFromString(SessionResponse.serializer(), signIn.bodyAsText())
        val rows = listOf(
            "prelogin" to c.call(post, "/api/v1/auth/prelogin", """{"email":"${me.email}"}""", client = "web/1.0.0"),
            "login (a token pair)" to signIn,
            "refresh (a token pair)" to c.call(post, "/api/v1/auth/refresh", """{"refreshToken":"${session.refreshToken}"}""", client = "web/1.0.0"),
            "account keys" to c.call(get, "/api/v1/account/keys", token = me.token, client = "web/1.0.0"),
            "sync from 0" to c.call(get, "/api/v1/sync?since=0", token = me.token, client = "web/1.0.0"),
            "account state" to c.call(get, "/api/v1/account/state", token = me.token, client = "web/1.0.0"),
            "item versions" to c.call(get, "/api/v1/items/$itemId/versions", token = me.token, client = "web/1.0.0"),
            "attachment bytes" to c.call(get, "/api/v1/attachments/$aid", token = me.token, client = "web/1.0.0"),
            "devices" to c.call(get, "/api/v1/account/devices", token = me.token, client = "web/1.0.0"),
            "trash" to c.call(get, "/api/v1/items/deleted", token = me.token, client = "web/1.0.0"),
            "usage" to c.call(get, "/api/v1/usage", token = me.token, client = "web/1.0.0"),
            "deletion preview" to c.call(get, "/api/v1/account/delete/preview", token = me.token, client = "web/1.0.0"),
            "events ticket" to c.call(post, "/api/v1/events/ticket", token = me.token, client = "web/1.0.0"),
            "operator status" to c.call(get, "/api/v1/admin/status", token = op.token),
        )
        val notServed = rows.filter { (_, r) -> r.status.value != 200 }.map { (what, r) -> NoStoreWorld.line(what, r) }
        assertEquals(emptyList(), notServed, "the rig: each of these is served")
        val missing = withoutNoStore(rows)
        assertEquals(emptyList(), missing, missing.joinToString("\n"))
    }

    /**
     * Refusals made before any route runs, or by the limits: a body over its cap (`413`), a limit reached (`429`), a
     * path or a method no route owns (`404`), and the events path asked without a socket upgrade.
     */
    @Test
    fun refusalsBeforeAnyRoute_andByTheLimits_answerNoStore() = testApplication {
        val w = noStoreWorld()
        val c = w.c
        val rows = ArrayList<Pair<String, HttpResponse>>()
        rows += "a body over its cap" to c.call(post, "/api/v1/auth/prelogin", "{\"email\":\"" + "a".repeat(BODY_CAP_DEFAULT.toInt()) + "\"}")
        val ip = randomIp()
        var limited: HttpResponse? = null
        repeat(70) {
            val r = c.call(get, "/api/v1/client-policy", ip = ip)
            if (r.status.value == 429 && limited == null) limited = r
        }
        rows += "a limit reached" to (limited ?: error("the rig: the client-policy limit was never reached"))
        rows += "GET of a path no route owns" to c.call(get, "/api/v1/nothing-here")
        rows += "POST of a path no route owns" to c.call(post, "/api/v1/nothing-here", "{}")
        rows += "PUT of a route that is GET only" to c.call(HttpMethod.Put, "/api/v1/sync", "{}")
        rows += "the events path without an upgrade" to c.call(get, EVENTS_PATH)
        assertEquals(413, rows[0].second.status.value, "the rig: the cap refused the body")
        val missing = withoutNoStore(rows)
        assertEquals(emptyList(), missing, missing.joinToString("\n"))
    }
}
