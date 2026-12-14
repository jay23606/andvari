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
 * A re-authenticated route checks its proof first, before the body's shape and before it looks up anything the
 * request names (spec 03 §0.1). A valid proof is spent by the request it came with, whatever the route answers after
 * it: sent again with the very same bytes, after a refusal for the body's shape or for an id that names nothing, it is
 * refused as a used proof, and nothing changes. A request with no proof at all is `403 reauth_required`.
 */
class ProofSpentOnShapeRefusalTest {
    private val post = HttpMethod.Post
    private val put = HttpMethod.Put

    private class Who(val acct: SigninKit.Acct, val device: String, val token: String)

    private fun seed(s: Services, email: String, role: String = "member"): Who {
        val a = SigninKit.seedSigning(s, email, role)
        val (dev, token) = SigninKit.mintSession(s, a.userId)
        return Who(a, dev, token)
    }

    /** A proof over [method] [path] and [body] with a fresh row-94 nonce of [who]'s session. */
    private suspend fun proofFor(c: HttpClient, s: Services, who: Who, method: HttpMethod, path: String, body: String?): String {
        val purpose = SigninSpec.reauthPurpose(method.value, path)
        SigninKit.fresh(s, deviceId = who.device)
        val r = c.call(post, SigninSpec.CHALLENGE, "{\"purpose\":\"$purpose\"}", who.token)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 94 for $purpose: $text")
        val n = SigninKit.unb64(WireJson.json.parseToJsonElement(text).jsonObject["nonce"]!!.jsonPrimitive.content)
        return SigninKit.proofOver(who.acct.keys!!, purpose, s.config.canonicalOrigin, who.acct.userId, n, body)
    }

    private suspend fun send(c: HttpClient, s: Services, who: Who, method: HttpMethod, path: String, body: String?, proof: String?): Pair<Int, String> {
        SigninKit.fresh(s, deviceId = who.device)
        val r = SigninKit.send(c, method, path, body, proof, who.token)
        return r.status.value to r.bodyAsText()
    }

    private fun requireLink(s: Services, userId: String) =
        s.db.read { c -> c.queryOne("SELECT requireLink FROM users WHERE userId=?", userId) { it.bool("requireLink") } }

    @Test
    fun aValidProofSpentOnAShapeRefusal_isUsed_andItsReplayIsRefused() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val me = seed(s, "member@example.org")
        val path = "/api/v1/account/require-link"
        val badShape = "{\"enabled\":\"yes\"}"

        val proof = proofFor(c, s, me, put, path, badShape)
        val first = send(c, s, me, put, path, badShape, proof)
        assertEquals(400, first.first, first.second)
        assertTrue("\"bad_request\"" in first.second, first.second)
        val replay = send(c, s, me, put, path, badShape, proof)
        assertEquals(403, replay.first, replay.second)
        assertTrue("\"reauth_failed\"" in replay.second, "the proof was spent by the refused request: ${replay.second}")
        assertEquals(false, requireLink(s, me.acct.userId))

        // No proof at all: reauth_required, before the body is looked at.
        val missing = send(c, s, me, put, path, badShape, null)
        assertEquals(403, missing.first, missing.second)
        assertTrue("\"reauth_required\"" in missing.second, missing.second)
    }

    @Test
    fun aValidProofSpentOnAnIdThatNamesNothing_isUsed_andItsReplayIsRefused() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = seed(s, "operator@example.org", role = "operator")
        val path = "/api/v1/admin/accounts/${java.util.UUID.randomUUID()}/disable"
        val body = "{\"reason\":\"abuse\"}"

        val proof = proofFor(c, s, op, post, path, body)
        val first = send(c, s, op, post, path, body, proof)
        assertEquals(400, first.first, first.second)
        assertTrue("\"no_such_user\"" in first.second, first.second)
        val replay = send(c, s, op, post, path, body, proof)
        assertEquals(403, replay.first, replay.second)
        assertTrue("\"reauth_failed\"" in replay.second, "the proof was spent by the refused request: ${replay.second}")
    }
}
