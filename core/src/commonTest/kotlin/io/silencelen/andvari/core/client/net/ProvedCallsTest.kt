package io.silencelen.andvari.core.client.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ChallengeRequest
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A `†` request on a proof, through the real transport: the row-94 nonce is asked for the route's own purpose, the
 * proof signs exactly the bytes that are sent, and the header carries the served nonce. A refused or malformed
 * nonce signs and sends nothing more.
 */
class ProvedCallsTest {
    private val o = "https://h.example"
    private val crypto = createCryptoProvider()
    private val keys = crypto.signKeypairFromSeed(ByteArray(32) { 7 })
    private val userId = "0b6c2f0e-4f1a-4c3e-9d2b-5a7e8f901234"
    private val deviceId = "5d1e7a2c-8b3f-4e6d-a0c9-1f2e3d4c5b6a"

    private class Seen(val path: String, val proof: String?, val body: ByteArray)

    private fun client(seen: MutableList<Seen>, challenge: () -> Pair<HttpStatusCode, String>): KtorWireClient {
        val engine = MockEngine { req ->
            val bytes = (req.body as? OutgoingContent.ByteArrayContent)?.bytes() ?: ByteArray(0)
            seen += Seen(req.url.encodedPath, req.headers[AuthProof.HEADER], bytes)
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            if (req.url.encodedPath == WireRoute.ACCOUNT_CHALLENGE.path) {
                val (status, text) = challenge()
                respond(text, status, json)
            } else {
                respond("{}", HttpStatusCode.OK, json)
            }
        }
        return KtorWireClient(o, HttpClient(engine), "linux", null)
    }

    @Test fun theProofSignsTheSentBytes_underTheRoutesTemplatePurpose() = runBlocking<Unit> {
        val nonce = ByteArray(32) { (it * 3 + 1).toByte() }
        val seen = mutableListOf<Seen>()
        val c = client(seen) { HttpStatusCode.OK to """{"nonce":"${Bytes.toB64(nonce)}","expiresAt":120000}""" }
        // A body with a letter outside ASCII: the bytes signed are its UTF-8 bytes, as sent.
        val body = """{"name":"café"}"""
        val r = ProvedCalls.reauth(c, crypto, keys.privateKey, userId, WireRoute.DEVICE_REVOKE, mapOf("deviceId" to deviceId), body) { it }
        assertIs<WireResult.Ok<String>>(r)
        assertEquals(2, seen.size)
        val purpose = "reauth|POST|/api/v1/account/devices/$deviceId/revoke"
        assertEquals(purpose, WireJson.json.decodeFromString(ChallengeRequest.serializer(), seen[0].body.decodeToString()).purpose)
        assertNull(seen[0].proof)
        val sent = seen[1]
        assertEquals("/api/v1/account/devices/$deviceId/revoke", sent.path)
        assertContentEquals(body.encodeToByteArray(), sent.body)
        val header = sent.proof!!
        val parts = header.split('.')
        assertEquals(2, parts.size)
        assertContentEquals(nonce, Bytes.fromB64(parts[0]))
        val m = AuthProof.message(crypto, purpose, o, userId, nonce, sent.body)
        assertTrue(crypto.signVerifyDetached(keys.publicKey, Bytes.fromB64(parts[1]), m))
        assertEquals(AuthProof.sign(crypto, keys.privateKey, purpose, o, userId, nonce, body.encodeToByteArray()), header)
    }

    @Test fun aRefusedChallenge_isTheAnswer_andNothingProvedIsSent() = runBlocking<Unit> {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { HttpStatusCode.Forbidden to """{"error":"totp_enrollment_required","message":"m"}""" }
        val r = ProvedCalls.reauth(c, crypto, keys.privateKey, userId, WireRoute.REQUIRE_LINK, emptyMap(), """{"requireLink":true}""") { it }
        assertEquals("totp_enrollment_required", assertIs<WireResult.Refused>(r).code)
        assertEquals(1, seen.size)
    }

    @Test fun aServedNonceThatIsNot32Bytes_signsAndSendsNothing() = runBlocking<Unit> {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { HttpStatusCode.OK to """{"nonce":"${Bytes.toB64(ByteArray(16) { 1 })}","expiresAt":1}""" }
        val r = ProvedCalls.reauth(c, crypto, keys.privateKey, userId, WireRoute.REQUIRE_LINK, emptyMap(), """{"requireLink":true}""") { it }
        assertEquals(ProvedCalls.BAD_NONCE, assertIs<WireResult.Refused>(r).code)
        assertEquals(1, seen.size)
        val short = ProvedCalls.withNonce(c, crypto, keys.privateKey, AuthProof.LOGIN, "a@example.com", ByteArray(31), WireRoute.LOGIN, bodyJson = "{}") { it }
        assertEquals(ProvedCalls.BAD_NONCE, assertIs<WireResult.Refused>(short).code)
        assertEquals(1, seen.size)
    }

    @Test fun aPreSessionProof_usesItsGivenNonce_purposeAndSubject() = runBlocking<Unit> {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { HttpStatusCode.InternalServerError to "" }
        val nonce = ByteArray(32) { 9 }
        val body = """{"email":"a@example.com"}"""
        ProvedCalls.withNonce(c, crypto, keys.privateKey, AuthProof.LOGIN, "a@example.com", nonce, WireRoute.LOGIN, bodyJson = body) { it }
        assertEquals(1, seen.size)
        assertEquals(AuthProof.sign(crypto, keys.privateKey, AuthProof.LOGIN, o, "a@example.com", nonce, body.encodeToByteArray()), seen[0].proof)
    }
}
