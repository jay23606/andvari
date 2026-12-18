package io.silencelen.andvari.cli

import com.sun.net.httpserver.HttpServer
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.onboard.PasswordKeys
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.server.ServerCrypto
import io.silencelen.andvari.server.decodeParams
import io.silencelen.andvari.server.exec
import io.silencelen.andvari.server.queryOne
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
import kotlin.test.assertTrue

/**
 * `upgrade-sign-in` names, at its first step (row 95), the origin it sends to and signs for, as a sign-in names it on
 * its proof (spec 03 section 2.1, "The named origin"; section 2.2). So a server that has moved answers that step with
 * `421 origin_moved` before any password is checked, and the command then does what the sign-in does on that answer:
 * it reads the card chain again at the same origin, sends nothing else (no commit, so no session), and says the
 * sign-in's line for a moved server.
 */
class UpgradeSignInOriginMovedTest {
    private val crypto = createCryptoProvider()

    /** A request the proxy passed on: method, path, every `X-Andvari-Origin` it carried, and the status that came back. */
    private data class Seen(val method: String, val path: String, val named: List<String>, val status: Int) {
        fun isRoute(r: WireRoute) = method == r.method && path == r.path
        override fun toString() = "$method $path $named -> $status"
    }

    /** A proxy in front of [s] that passes every request on as it is and records it. */
    private class Proxy(private val s: TestServer) : AutoCloseable {
        val seen: MutableList<Seen> = Collections.synchronizedList(ArrayList())
        private val http = HttpClient.newHttpClient()
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50).apply {
            createContext("/") { ex ->
                try {
                    val body = ex.requestBody.readBytes()
                    val req = HttpRequest.newBuilder(URI.create(s.origin + ex.requestURI.toString()))
                        .method(ex.requestMethod, HttpRequest.BodyPublishers.ofByteArray(body))
                    for ((k, vs) in ex.requestHeaders) if (k.lowercase() !in RESTRICTED) vs.forEach { req.header(k, it) }
                    val r = http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray())
                    seen += Seen(ex.requestMethod, ex.requestURI.rawPath, ex.requestHeaders[AuthProof.ORIGIN_HEADER].orEmpty().toList(), r.statusCode())
                    for ((k, vs) in r.headers().map()) if (k.lowercase() !in RESTRICTED && k != ":status") vs.forEach { ex.responseHeaders.add(k, it) }
                    val answer = r.body()
                    ex.sendResponseHeaders(r.statusCode(), if (answer.isEmpty()) -1 else answer.size.toLong())
                    if (answer.isNotEmpty()) ex.responseBody.write(answer)
                } finally {
                    ex.close()
                }
            }
            start()
        }
        val address = "http://127.0.0.1:${server.address.port}"
        override fun close() = server.stop(0)

        companion object {
            val RESTRICTED = setOf("host", "content-length", "connection", "transfer-encoding", "upgrade", "expect", "keep-alive")
        }
    }

    private fun verifier(s: TestServer, email: String): String =
        s.services.db.read { c -> c.queryOne("SELECT verifier FROM users WHERE email=?", email) { it.getString(1) } }!!

    /** The account's sessions and devices on the server. */
    private fun sessionsAndDevices(s: TestServer, email: String): Pair<Long, Long> = s.services.db.read { c ->
        val sessions = c.queryOne("SELECT COUNT(*) FROM sessions WHERE userId=(SELECT userId FROM users WHERE email=?)", email) { it.getLong(1) }!!
        val devices = c.queryOne("SELECT COUNT(*) FROM devices WHERE userId=(SELECT userId FROM users WHERE email=?)", email) { it.getLong(1) }!!
        sessions to devices
    }

    /** The account of [email] back on the old sign-in form, as a pre-signing server wrote it. */
    private fun makeLegacy(s: TestServer, email: String) {
        val (salt, params) = s.services.db.read { c ->
            c.queryOne("SELECT kdfSalt,kdfParams FROM users WHERE email=?", email) { it.getString(1) to it.getString(2) }
        }!!
        val keys = PasswordKeys.derive(crypto, Steps.PASSWORD.toCharArray(), Bytes.fromB64(salt), decodeParams(params), served = false)!!
        val legacy = try { ServerCrypto.hashVerifier(keys.authKeyB64) } finally { keys.wipe() }
        s.services.db.tx { it.exec("UPDATE users SET verifier=? WHERE email=?", legacy, email) }
        assertFalse(verifier(s, email).startsWith("ed25519:"), "the account is on the old form")
    }

    private fun upgrade(w: CliWorld, home: File, email: String, dial: String) =
        w.run(home, "upgrade-sign-in", "--email", email, "--trust-card", w.card0, dial = dial)

    @Test fun theFirstStep_namesTheOriginTheToolSendsTo() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "names-origin@example.org"
            val home = w.account(email)
            makeLegacy(s, email)
            Proxy(s).use { p ->
                s.advance(61_000)
                val r = upgrade(w, home, email, p.address)
                assertEquals(0, r.code, r.out + r.err)
                val verify = p.seen.filter { it.isRoute(WireRoute.AUTH_UPGRADE_VERIFY) }
                assertEquals(1, verify.size, p.seen.toString())
                assertEquals(listOf(s.origin), verify.single().named, "row 95 names the origin the tool sends to: ${p.seen}")
                assertEquals(listOf(s.origin), p.seen.single { it.isRoute(WireRoute.AUTH_UPGRADE_COMMIT) }.named, "row 96 as before: ${p.seen}")
            }
        }
    }

    @Test fun aMovedAnswerAtTheFirstStep_readsTheChainAtTheSameOrigin_sendsNothingElse_andSaysTheSignInsLine() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "moved-at-verify@example.org"
            w.account(email)
            // A device that passed the Trust Gate for the address before the move: its pin is a password pin, so the
            // command sends without a new Trust Gate (an enrol pin would take the Trust Gate again, which stops at the move).
            val home = File(w.tmp, "desk")
            w.run(home, "sign-in", "--email", email, "--trust-card", w.card0).ok()
            makeLegacy(s, email)
            // The operator signs the move, then the server's canonical origin is set to the new address.
            val moved = "http://localhost:${s.originPort}"
            assertTrue(w.run(w.op, "card", "sign", "--move-to", moved).ok().contains("card 1 stored"))
            s.restart(mapOf("ANDVARI_CANONICAL_ORIGIN" to moved))
            val verifierBefore = verifier(s, email)
            val accountBefore = sessionsAndDevices(s, email)
            Proxy(s).use { p ->
                s.advance(61_000)
                val r = upgrade(w, home, email, p.address)
                assertEquals(1, r.code, r.out + r.err)
                assertTrue(r.err.contains(fill(SIGN_IN_SERVER_MOVED, moved)), r.err)
                assertFalse((r.out + r.err).contains("Done:"), r.out + r.err)
                val seen = p.seen.toList()
                val at = seen.indexOfFirst { it.isRoute(WireRoute.AUTH_UPGRADE_VERIFY) }
                assertTrue(at >= 0, "row 95 was sent: $seen")
                assertEquals(421, seen[at].status, "row 95 got the moved answer: $seen")
                assertEquals(listOf(s.origin), seen[at].named, "row 95 named the origin the tool sends to: $seen")
                val after = seen.drop(at + 1)
                assertTrue(after.isNotEmpty() && after.all { it.isRoute(WireRoute.INSTANCE) }, "after the moved answer only the card chain is read: $seen")
                assertTrue(seen.none { it.isRoute(WireRoute.AUTH_UPGRADE_COMMIT) }, "no commit: $seen")
                assertEquals(1, seen.count { it.isRoute(WireRoute.AUTH_UPGRADE_VERIFY) }, "row 95 once: $seen")
                assertEquals(verifierBefore, verifier(s, email), "nothing changed: the old sign-in form stays")
                assertEquals(accountBefore, sessionsAndDevices(s, email), "no session and no device were made")
            }
        }
    }
}
