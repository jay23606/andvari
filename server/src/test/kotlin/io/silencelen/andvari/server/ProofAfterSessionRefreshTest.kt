package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A client whose access token went stale sends a re-authenticated request, gets `401` for the session, refreshes, and
 * sends the very same request with the very same proof once more (spec 03 §0.1, §2.1). The session is checked before
 * the proof, so the `401` spends no nonce and counts nothing on the device's proof back-off: the second send goes
 * through. The proof is then spent, and a third send of it is refused.
 */
class ProofAfterSessionRefreshTest {
    private val post = HttpMethod.Post
    private val put = HttpMethod.Put

    private suspend fun proofFor(c: HttpClient, s: Services, a: SigninKit.Acct, device: String, token: String, path: String, body: String): String {
        val purpose = SigninSpec.reauthPurpose(put.value, path)
        SigninKit.fresh(s, deviceId = device)
        val r = c.call(post, SigninSpec.CHALLENGE, "{\"purpose\":\"$purpose\"}", token)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 94 for $purpose: $text")
        val n = SigninKit.unb64(WireJson.json.parseToJsonElement(text).jsonObject["nonce"]!!.jsonPrimitive.content)
        return SigninKit.proofOver(a.keys!!, purpose, s.config.canonicalOrigin, a.userId, n, body)
    }

    private fun requireLink(s: Services, userId: String) =
        s.db.read { c -> c.queryOne("SELECT requireLink FROM users WHERE userId=?", userId) { it.bool("requireLink") } }

    @Test
    fun aStaleSession_spendsNoNonce_andCountsNoBackoff_thenTheSameProofGoesThroughOnce() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "refresh-proof@example.org")
        val (device, stale) = SigninKit.mintSession(s, a.userId)
        val path = "/api/v1/account/require-link"
        val body = "{\"enabled\":true}"
        val proof = proofFor(c, s, a, device, stale, path, body)

        // The premise: the fifth failure on a device's counter arms its lock (checked on another device's counter).
        val (other, _) = SigninKit.mintSession(s, a.userId)
        val otherCounter = s.deviceCounterKey(other)
        repeat(5) { s.proofBackoff.fail(otherCounter) }
        assertTrue(s.proofBackoff.lockedUntil(otherCounter) > 0, "five failures lock a device's proofs")

        // Four failures stand on this device's counter: one more counted try would lock it.
        val counter = s.deviceCounterKey(device)
        repeat(4) { s.proofBackoff.fail(counter) }
        assertEquals(0L, s.proofBackoff.lockedUntil(counter), "four failures do not lock")

        // The access token goes stale: the request is refused for the session, before its proof is looked at.
        s.db.tx { it.exec("UPDATE sessions SET accessExpiresAt=1 WHERE deviceId=?", device) }
        s.limiter.clear()
        val first = SigninKit.send(c, put, path, body, proof, stale)
        assertEquals(401, first.status.value, first.bodyAsText())
        assertEquals(0L, s.proofBackoff.lockedUntil(counter), "the stale session counted nothing on the proof back-off")

        // The refresh gives a new token on the same device; the same bytes and the same proof go through.
        val fresh = s.db.tx { c2 -> s.sessions.issue(c2, a.userId, device, "linux", passwordLogin = true).accessToken }
        s.limiter.clear()
        val second = SigninKit.send(c, put, path, body, proof, fresh)
        assertEquals(200, second.status.value, "the nonce was not spent by the stale session: ${second.bodyAsText()}")
        assertEquals(true, requireLink(s, a.userId))

        // The proof is spent now: a third send of it is refused as a used proof.
        s.limiter.clear()
        val third = SigninKit.send(c, put, path, body, proof, fresh)
        val text = third.bodyAsText()
        assertEquals(403, third.status.value, text)
        assertTrue("\"reauth_failed\"" in text, text)
    }
}
