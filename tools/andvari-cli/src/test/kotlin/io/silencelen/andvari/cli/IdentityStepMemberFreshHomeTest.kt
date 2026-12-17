package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.server.queryAll
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `account identity-step` for a member on a home with no record of the address (spec 01 §5.7.1 step 1). The home cannot
 * decide before it sends, so the command signs in; right after the sign-in's answer, before anything of the account is
 * opened, it finds that no operator pair this home holds (its pinned card's) names the account: a member, whatever its
 * genesis version. Its own line (never the identity fault, never "no step needed"), a non-zero exit, the session the
 * sign-in opened ended at once, and nothing kept. The server sees one sign-in (its prelogin nonce and the login) and one
 * session end; the only other requests are the credential-free reads of the card by this new home's Trust Gate.
 */
class IdentityStepMemberFreshHomeTest {

    @Test fun aVersion3Member_onAHomeWithNoRecordOfTheAddress_getsItsOwnLine_nonZero_oneSignInAndOneSessionEnd() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val carol = "carol@example.com"
            t.w.account(carol)
            assertRefusedOnAFreshHome(t, carol, "a version-3 member")
        }
    }

    @Test fun aVersion2Member_onAHomeWithNoRecordOfTheAddress_getsTheSameLine_notTheIdentityFault() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val bob = "bob@example.com"
            val home = t.w.account(bob)
            t.plantVersion2(bob, t.seedOf(home, bob))
            assertRefusedOnAFreshHome(t, bob, "a version-2 member")
        }
    }

    private fun assertRefusedOnAFreshHome(t: IdentityStepWorld, email: String, what: String) {
        val userId = t.stored(email).userId
        val fresh = File(t.w.tmp, "fresh-" + email.substringBefore('@'))
        assertFalse(fresh.exists(), "$what: the fixture: a home never used before")
        val before = sessionsOf(t, userId)
        val seen = RecordingProxy(t.s).use { p ->
            t.s.advance(61_000)
            val r = t.w.run(fresh, *AccountIdentityStepSeam.command(email), "--trust-card", t.w.card0, dial = p.address)
            val said = r.out + r.err
            assertNotEquals(0, r.code, "$what: a non-zero exit: $said")
            assertTrue(said.contains(IDENTITY_STEP_NOT_OPERATOR), "$what: the member's own line: $said")
            assertFalse(said.contains(IDENTITY_STEP_FAULT.substringBefore("{verdict}")), "$what: not the identity fault: $said")
            assertFalse(said.contains(identityStepNotNeeded(email)), "$what: not the line of a step not needed: $said")
            p.requests()
        }
        // One sign-in and one session end, nothing else but the card's credential-free reads.
        assertEquals(listOf(PRELOGIN, LOGIN, END_SESSION), seen.filter { it != CARD_READ }, "$what: the requests the server saw: $seen")
        assertEquals(END_SESSION, seen.last(), "$what: the session end is the last request: $seen")
        // At the server: the one session the sign-in made is ended; every earlier session of the account is as it was.
        val after = sessionsOf(t, userId)
        val made = after.keys - before.keys
        assertEquals(1, made.size, "$what: the sign-in made one session: $after")
        assertNotNull(after.getValue(made.single()), "$what: and it is ended")
        assertEquals(before, after - made, "$what: every earlier session as it was")
        // Nothing of the account is kept on the new home, and no step is stored or kept.
        val state = CliRun.home(fresh).deviceState()
        val naming = state.keys().filter { k -> k.contains(userId) || state.get(k)?.contains(userId) == true }
        assertEquals(emptyList(), naming, "$what: no record on the new home names the account")
        t.assertNothingStoredOrKept(fresh, userId, what)
    }

    /** Each session of [userId] at the server: its id, to when it was ended (null while it is live). */
    private fun sessionsOf(t: IdentityStepWorld, userId: String): Map<String, Long?> = t.s.services.db.read { c ->
        c.queryAll("SELECT sessionId,revokedAt FROM sessions WHERE userId=?", userId) { it.getString(1) to it.getString(2)?.toLong() }
    }.toMap()

    /** A listener in front of [s] that passes every request of a run on unchanged and records each one, `METHOD path`. */
    private class RecordingProxy(private val s: TestServer) : AutoCloseable {
        private val seen = Collections.synchronizedList(ArrayList<String>())
        private val http = HttpClient.newHttpClient()
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50).apply {
            createContext("/") { ex ->
                try {
                    seen += "${ex.requestMethod} ${ex.requestURI.rawPath}"
                    val sent = ex.requestBody.readBytes()
                    val req = HttpRequest.newBuilder(URI.create(s.origin + ex.requestURI.toString()))
                        .method(ex.requestMethod, HttpRequest.BodyPublishers.ofByteArray(sent))
                    for ((k, vs) in ex.requestHeaders) if (k.lowercase() !in RESTRICTED) vs.forEach { req.header(k, it) }
                    val r = http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray())
                    for ((k, vs) in r.headers().map()) if (k.lowercase() !in RESTRICTED && k != ":status") vs.forEach { ex.responseHeaders.add(k, it) }
                    val bytes = r.body()
                    ex.sendResponseHeaders(r.statusCode(), if (bytes.isEmpty()) -1 else bytes.size.toLong())
                    if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
                } finally {
                    ex.close()
                }
            }
            start()
        }
        val address = "http://127.0.0.1:${server.address.port}"

        fun requests(): List<String> = synchronized(seen) { seen.toList() }

        override fun close() = server.stop(0)
    }

    private companion object {
        val RESTRICTED = setOf("host", "content-length", "connection", "transfer-encoding", "upgrade", "expect", "keep-alive")
        const val CARD_READ = "GET /api/v1/instance"
        const val PRELOGIN = "POST /api/v1/auth/prelogin"
        const val LOGIN = "POST /api/v1/auth/login"
        const val END_SESSION = "POST /api/v1/auth/end-session"
    }
}
