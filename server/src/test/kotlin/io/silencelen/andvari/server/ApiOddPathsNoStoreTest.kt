package io.silencelen.andvari.server

import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Routing reads a path by its segments: it skips empty ones and decodes each. So `//api/...` (a client whose base
 * address ends in a slash) and `/%61pi/...` reach the same API routes as `/api/...`, and their answers must say not to
 * keep them just the same. The web app's own page keeps its caching.
 */
class ApiOddPathsNoStoreTest {

    /** The test client reads a path that starts `//` as an address with a host, so each path goes with the host written out. */
    private fun at(path: String) = "http://localhost$path"

    @Test
    fun anApiPathWrittenAnotherWay_reachesTheSameRoute_andAnswersNoStore() = testApplication {
        val w = noStoreWorld()
        val c = w.c
        Flow.finishSetup(c, w.s)
        val me = Flow.member(c, w.s, "member@example.com", platform = "web")
        val wrong = ArrayList<String>()
        val keysWays = listOf("//api/v1/account/keys", "/%61pi/v1/account/keys", "/a%70i/v1/account/keys", "//api//v1/account/keys")
        for (path in keysWays) {
            val r = c.call(HttpMethod.Get, at(path), token = me.token, client = "web/1.0.0")
            // 200 is the keys route's answer, so the account's keys are in it.
            if (r.status.value != 200 || "no-store" !in NoStoreWorld.cacheDirectives(r)) wrong += NoStoreWorld.line(path, r)
        }
        for (path in listOf("//api/v1/client-policy", "/api")) {
            val r = c.call(HttpMethod.Get, at(path), client = "web/1.0.0")
            if ("no-store" !in NoStoreWorld.cacheDirectives(r)) wrong += NoStoreWorld.line(path, r)
        }
        // Control: the page is not an API answer and keeps its own caching.
        val page = c.call(HttpMethod.Get, at("/"))
        if ("no-store" in NoStoreWorld.cacheDirectives(page)) wrong += "the page: " + NoStoreWorld.line("/", page)
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
    }
}
