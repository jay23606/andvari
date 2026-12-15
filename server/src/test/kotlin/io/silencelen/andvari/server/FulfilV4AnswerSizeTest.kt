package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HybridSizes
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.AnswerToken
import io.silencelen.andvari.core.trust.AssistedRecovery
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `POST /admin/recovery-requests/{requestId}/fulfil` (spec 03 §18.6) takes a version-4 answer as the tool seals it: the
 * hybrid seal under recovery-answer to both request keys, without its id byte, of exactly the one size for the account's
 * address ([AnswerToken.sealedBytes], [HybridSizes.answerSealedBytes]). The same answer cut by one byte, or with one byte
 * added, is `400 bad_sealed`, and nothing is stored. Three addresses cover the three lengths of a base64url tail.
 */
class FulfilV4AnswerSizeTest {
    private class Fixture(val c: HttpClient, val s: Services, val clock: MutableClock, val op: Me, val me: Me)

    private fun app(email: String, block: suspend (Fixture) -> Unit) = testApplication {
        val clock = MutableClock()
        val key = TestKit.Identity().curvePub
        val s = TestKit.services(TestKit.config(recoveryKey = key), clock)
        application { andvariModule(s) }
        val op = Flow.finishSetup(client, s)
        val me = Me(email)
        Flow.register(client, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, TestKit.recoveryFp(key)))
        Flow.sink(s)
        block(Fixture(client, s, clock, op, me))
    }

    /** A request opened with genuine keys (both public halves sent) and verified; past its hold. */
    private class Request(val id: String, val rPub: ByteArray, val rKem: ByteArray)

    private suspend fun openVerified(f: Fixture): Request {
        val rPub = TestKit.crypto.boxKeypairFromSeed(TestKit.crypto.randomBytes(32)).publicKey
        val rKem = MlKem768.keypairFromSeed(TestKit.crypto, TestKit.crypto.randomBytes(64)).publicKey
        val poll = TestKit.crypto.randomBytes(32)
        val body = """{"email":"${f.me.email}","rPub":"${Bytes.toB64(rPub)}","rKem":"${Bytes.toB64(rKem)}","pollHash":"${sha256Hex(poll)}","platform":"android"}"""
        val id = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), f.c.proved(HttpMethod.Post, "/api/v1/recovery/requests", body).bodyAsText()).requestId
        val code = Flow.codeIn(Flow.sink(f.s).last { it.first == "recovery_request_code" }.third)
        assertEquals(200, f.c.call(HttpMethod.Post, "/api/v1/recovery/requests/$id/verify", """{"code":"$code"}""").status.value)
        f.clock.advance(Assisted.HOLD_MS)
        return Request(id, rPub, rKem)
    }

    /** The answer as the tool seals it for [req], signed by a recovery key, naming the account's address. */
    private fun sealedAnswer(f: Fixture, req: Request, commit: ByteArray): ByteArray {
        val signer = TestKit.crypto.signKeypairFromSeed(TestKit.crypto.randomBytes(32))
        val fields = AssistedRecoveryFields(
            "12345678-1234-4234-8234-123456789abc", f.me.userId, req.id, Bytes.toB64(req.rPub), TestKit.crypto.randomBytes(32), 1_800_000_000_000L,
            email = f.me.email, commit = commit,
        )
        val frame = AssistedRecovery.sign(TestKit.crypto, signer, fields)
        return AssistedRecovery.seal(TestKit.crypto, req.rPub, req.rKem, frame)
    }

    private fun fresh(f: Fixture): String = f.s.db.tx { c -> f.s.sessions.issue(c, f.op.userId, f.op.deviceId, "linux", passwordLogin = true).accessToken }

    private suspend fun upload(f: Fixture, req: Request, sealed: ByteArray, commitHash: String): io.ktor.client.statement.HttpResponse {
        // A route of this kind takes 5 a minute per account: each upload waits its turn.
        f.clock.advance(13_000)
        val body = """{"sealed":"${Bytes.toB64(sealed)}","requestKey":"${Bytes.toB64(req.rPub)}","commitHash":"$commitHash","currentAuthKey":"${f.op.authKey}"}"""
        return f.c.proved(HttpMethod.Post, "/api/v1/admin/recovery-requests/${req.id}/fulfil", body, fresh(f))
    }

    private fun stored(f: Fixture, req: Request): String? =
        f.s.db.read { c -> c.queryOne("SELECT sealed FROM recovery_requests WHERE requestId=?", req.id) { it.getString(1) } }

    private fun theOneSizeIsTakenAndOneByteEitherSideIsNot(email: String) = app(email) { f ->
        val req = openVerified(f)
        val commit = TestKit.crypto.randomBytes(32)
        val hash = AssistedRecovery.commitHash(TestKit.crypto, commit)
        val answer = sealedAnswer(f, req, commit)
        val octets = email.encodeToByteArray().size
        assertEquals(AnswerToken.sealedBytes(email), answer.size, "$email: the tool's answer is the one size")
        assertEquals(HybridSizes.answerSealedBytes(octets), answer.size, "$email: the same size from the seal's own table")
        for ((what, wrong) in listOf(
            "one byte cut" to answer.copyOf(answer.size - 1),
            "one byte added" to answer + byteArrayOf(0),
        )) {
            val r = upload(f, req, wrong, hash)
            assertEquals(400, r.status.value, "$email, $what")
            assertEquals("bad_sealed", r.errorCode(), "$email, $what")
            assertEquals(null, stored(f, req), "$email, $what: nothing is stored")
        }
        assertEquals(200, upload(f, req, answer, hash).status.value, "$email: the one size is taken")
        assertEquals(Bytes.toB64(answer), stored(f, req), "$email: the answer is stored as sent")
    }

    @Test
    fun anAddressWhoseLengthIsAMultipleOfThree() = theOneSizeIsTakenAndOneByteEitherSideIsNot("ann@example.com")

    @Test
    fun anAddressOneOctetOverAMultipleOfThree() = theOneSizeIsTakenAndOneByteEitherSideIsNot("anna@example.com")

    @Test
    fun anAddressTwoOctetsOverAMultipleOfThree() = theOneSizeIsTakenAndOneByteEitherSideIsNot("me@example.com")
}
