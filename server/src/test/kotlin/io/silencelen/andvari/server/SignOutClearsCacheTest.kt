package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.request.request
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The answer to the browser that signs out, or that deletes its account, tells that browser to empty its HTTP cache for
 * this origin (`Clear-Site-Data: "cache"`): whatever an older server, a proxy or the browser itself kept of an answer
 * before `no-store` goes with the session. It names the cache only: never "storage" or the wildcard, which would also
 * empty the pins and trust records a sign-out keeps on purpose, and every other account's offline copy on the browser.
 * The header goes only to the browser that signed out: no other answer carries it, the other devices of the same
 * account included.
 */
class SignOutClearsCacheTest {
    private val get = HttpMethod.Get
    private val post = HttpMethod.Post

    private fun assertClearsTheCacheOnly(what: String, r: HttpResponse) {
        val types = NoStoreWorld.clearSiteTypes(r)
        assertTrue(NoStoreSeam.CACHE_TYPE in types, "$what: ${NoStoreSeam.CLEAR_SITE_DATA} names the cache (it names $types)")
        assertEquals(emptySet(), types intersect NoStoreSeam.NEVER_TYPES, "$what: names only what a sign-out may empty")
    }

    @Test
    fun theSignOutAnswer_tellsThatBrowserToEmptyItsCache() = testApplication {
        val w = noStoreWorld()
        Flow.finishSetup(w.c, w.s)
        val me = Flow.member(w.c, w.s, "leaving@example.com", platform = "web")
        val r = w.c.call(post, "/api/v1/auth/logout", token = me.token, client = "web/1.0.0")
        assertEquals(200, r.status.value, r.bodyAsText())
        assertClearsTheCacheOnly("the sign-out", r)
    }

    @Test
    fun theAccountDeletionsAnswer_tellsThatBrowserToEmptyItsCache() = testApplication {
        val w = noStoreWorld()
        Flow.finishSetup(w.c, w.s)
        val me = Flow.member(w.c, w.s, "gone@example.com", platform = "web")
        val r = w.c.proved(post, "/api/v1/account/delete", """{"confirmEmail":"${me.email}","currentAuthKey":"${me.authKey}","leaves":[]}""", me.token, client = "web/1.0.0")
        assertEquals(200, r.status.value, r.bodyAsText())
        assertClearsTheCacheOnly("the account deletion", r)
    }

    /**
     * Control. No other answer carries the header: the sign-in, a refresh, the reads of a session, a sign-out and a
     * deletion that were refused (they ended nothing), another device's answers after this one signed out, and the
     * web app's own files. The end of one tab's session follows the decision recorded in the seam.
     */
    @Test
    fun noOtherAnswer_carriesIt() = testApplication {
        val w = noStoreWorld()
        val c = w.c
        Flow.finishSetup(c, w.s)
        val me = Flow.member(c, w.s, "staying@example.com", platform = "web")
        val other = c.login(me)
        val refreshed = c.login(me)
        val rows = listOf(
            "login" to c.signIn(me.loginBody(secret = b32()), client = "web/1.0.0"),
            "refresh" to c.call(post, "/api/v1/auth/refresh", """{"refreshToken":"${refreshed.refreshToken}"}""", client = "web/1.0.0"),
            "account keys" to c.call(get, "/api/v1/account/keys", token = me.token, client = "web/1.0.0"),
            "sync" to c.call(get, "/api/v1/sync?since=0", token = me.token, client = "web/1.0.0"),
            "a sign-out without a session" to c.call(post, "/api/v1/auth/logout", client = "web/1.0.0"),
            "a deletion with the wrong address" to c.proved(post, "/api/v1/account/delete", """{"confirmEmail":"someone@example.com","currentAuthKey":"${me.authKey}","leaves":[]}""", me.token, client = "web/1.0.0"),
            "the page" to c.request("/"),
            "a hashed file" to c.request("/assets/index.abcd.js"),
            "the health check" to c.request("/healthz"),
        )
        assertEquals(401, rows[4].second.status.value, "the rig: a sign-out without a session is refused")
        assertEquals(400, rows[5].second.status.value, "the rig: a deletion with the wrong address is refused")
        val carrying = rows.filter { (_, r) -> NoStoreWorld.clearSiteTypes(r).isNotEmpty() }.map { (what, r) -> "$what: ${NoStoreWorld.clearSiteTypes(r)}" }
        assertEquals(emptyList(), carrying, "answers that are not a sign-out")

        // This browser signs out; the account's other device goes on, and its answers carry nothing.
        assertEquals(200, c.call(post, "/api/v1/auth/logout", token = me.token, client = "web/1.0.0").status.value)
        val after = c.call(get, "/api/v1/sync?since=0", token = other.accessToken, client = "web/1.0.0")
        assertEquals(200, after.status.value, after.bodyAsText())
        assertEquals(emptySet(), NoStoreWorld.clearSiteTypes(after), "another device of the account")

        // The end of one tab's session: as the seam's decision says.
        val end = c.call(post, "/api/v1/auth/end-session", """{"refreshToken":"${other.refreshToken}"}""", client = "web/1.0.0")
        assertEquals(200, end.status.value, end.bodyAsText())
        if (NoStoreSeam.endSessionClearsCache) assertClearsTheCacheOnly("the end of one session", end)
        else assertEquals(emptySet(), NoStoreWorld.clearSiteTypes(end), "the end of one session")
    }
}
