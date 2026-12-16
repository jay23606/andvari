package io.silencelen.andvari.core.client.onboard

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.net.KtorWireClient
import io.silencelen.andvari.core.client.net.ProvedCalls
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Through the real transport, a request on a proof names the origin its proof was signed for, so that a server that
 * has moved can tell it apart from a wrong password before any check; and the server's moved answer is read as its
 * refusal, sent once.
 *
 * Every request that carries `X-Andvari-Proof` (a sign-in over a prelogin nonce, a session route over a row-94 nonce)
 * names exactly the origin the client dials, and its proof verifies over M built with that very string. The moved
 * answer is a refusal with its status and code, never "no answer", and the request is not sent again.
 */
class ProofNamesItsOriginTest {
    private val o = "https://h.example"
    private val crypto = createCryptoProvider()
    private val keys = crypto.signKeypairFromSeed(ByteArray(32) { 7 })
    private val userId = "0b6c2f0e-4f1a-4c3e-9d2b-5a7e8f901234"
    private val email = "alice@example.com"

    private class Seen(val path: String, val proof: String?, val declared: String?, val body: ByteArray)

    private fun client(seen: MutableList<Seen>, answer: (String) -> Pair<HttpStatusCode, String>): KtorWireClient {
        val engine = MockEngine { req ->
            val bytes = (req.body as? OutgoingContent.ByteArrayContent)?.bytes() ?: ByteArray(0)
            seen += Seen(req.url.encodedPath, req.headers[AuthProof.HEADER], OriginMovedClientSeam.declaredOrigin(req.headers), bytes)
            val (status, text) = answer(req.url.encodedPath)
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        return KtorWireClient(o, HttpClient(engine), "linux", null)
    }

    @Test
    fun everyRequestOnAProof_namesTheOriginItsProofWasSignedFor() = runBlocking<Unit> {
        val nonce = ByteArray(32) { (it * 5 + 3).toByte() }
        val seen = mutableListOf<Seen>()
        val c = client(seen) { path ->
            if (path == WireRoute.ACCOUNT_CHALLENGE.path) HttpStatusCode.OK to """{"nonce":"${Bytes.toB64(nonce)}","expiresAt":120000}"""
            else HttpStatusCode.OK to "{}"
        }
        val loginBody = """{"email":"$email","device":{"platform":"linux","name":"laptop","deviceSecret":"${Bytes.toB64(ByteArray(32) { 1 })}"}}"""
        ProvedCalls.withNonce(c, crypto, keys.privateKey, AuthProof.LOGIN, email, nonce, WireRoute.LOGIN, bodyJson = loginBody) { it }
        ProvedCalls.reauth(c, crypto, keys.privateKey, userId, WireRoute.REQUIRE_LINK, emptyMap(), """{"enabled":false}""") { it }

        val proved = seen.filter { it.proof != null }
        assertEquals(listOf(WireRoute.LOGIN.path, WireRoute.REQUIRE_LINK.path), proved.map { it.path }, "the two requests on a proof")
        for (x in proved) {
            assertEquals(o, x.declared, "${x.path}: names the origin the client dials")
            val (purpose, subject) = if (x.path == WireRoute.LOGIN.path) AuthProof.LOGIN to email
            else AuthProof.reauthPurpose(WireRoute.REQUIRE_LINK.method, WireRoute.REQUIRE_LINK.path) to userId
            val parts = x.proof!!.split('.')
            val m = AuthProof.message(crypto, purpose, x.declared!!, subject, Bytes.fromB64(parts[0]), x.body)
            assertTrue(crypto.signVerifyDetached(keys.publicKey, Bytes.fromB64(parts[1]), m), "${x.path}: the proof was signed for the origin it names")
        }
    }

    @Test
    fun theMovedAnswer_isTheServersRefusal_sentOnce() = runBlocking<Unit> {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { HttpStatusCode.fromValue(OriginMovedClientSeam.MOVED_STATUS) to """{"error":"${OriginMovedClientSeam.MOVED_CODE}","message":"moved"}""" }
        val r = ProvedCalls.withNonce(c, crypto, keys.privateKey, AuthProof.LOGIN, email, ByteArray(32) { 2 }, WireRoute.LOGIN, bodyJson = """{"email":"$email"}""") { it }
        val refused = assertIs<WireResult.Refused>(r, "a refusal, not no answer: $r")
        assertEquals(OriginMovedClientSeam.MOVED_STATUS, refused.status)
        assertEquals(OriginMovedClientSeam.MOVED_CODE, refused.code)
        assertEquals(1, seen.size, "sent once: ${seen.map { it.path }}")
    }
}
