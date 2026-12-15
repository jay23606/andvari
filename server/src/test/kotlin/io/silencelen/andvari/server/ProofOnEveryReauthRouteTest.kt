package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every re-authenticated route takes the signed proof (spec 03 §0.1, §2.1). A proof over the route's own
 * `reauth|<METHOD>|<path>`, made with a row-94 nonce, lets the request on to the route's own checks with no
 * `currentAuthKey` in the body; a body that still carries one is the one `403 reauth_failed` beside an equally valid
 * proof. An id in the URL that is not in its canonical form never yields the template's purpose. The device-link
 * pickup (row 66) signs `device-link-pickup|<linkId>` with a prelogin nonce, and a body that still carries `authKey`
 * is refused as a wrong key is.
 */
class ProofOnEveryReauthRouteTest {
    private class Who(val acct: SigninKit.Acct, val device: String, val token: String)
    private class Step(val name: String, val method: HttpMethod, val path: String, val body: String?, val who: Who)

    private suspend fun challenge(c: HttpClient, s: Services, who: Who, purpose: String): ByteArray {
        SigninKit.fresh(s, deviceId = who.device)
        val r = c.call(HttpMethod.Post, SigninSpec.CHALLENGE, "{\"purpose\":\"$purpose\"}", who.token)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 94 for $purpose: $text")
        return SigninKit.unb64(WireJson.json.parseToJsonElement(text).jsonObject["nonce"]!!.jsonPrimitive.content)
    }

    /** [step] sent to [path] with a fresh proof over the step's canonical purpose, its subject and [body]. */
    private suspend fun proven(c: HttpClient, s: Services, step: Step, body: String? = step.body, path: String = step.path, signed: String = step.path): HttpResponse {
        val n = challenge(c, s, step.who, SigninSpec.reauthPurpose(step.method.value, step.path))
        val proof = SigninKit.proofOver(step.who.acct.keys!!, SigninSpec.reauthPurpose(step.method.value, signed), s.config.canonicalOrigin, step.who.acct.userId, n, body)
        SigninKit.fresh(s, deviceId = step.who.device)
        return SigninKit.send(c, step.method, path, body, proof, step.who.token)
    }

    private fun withOldKey(body: String?): String = when {
        body == null || body == "{}" -> "{\"currentAuthKey\":\"AAAA\"}"
        else -> "{\"currentAuthKey\":\"AAAA\"," + body.trim().removePrefix("{")
    }

    private fun seed(s: Services, email: String, role: String = "member"): Who {
        val a = SigninKit.seedSigning(s, email, role)
        val (dev, token) = SigninKit.mintSession(s, a.userId)
        return Who(a, dev, token)
    }

    @Test
    fun eachReauthRoute_takesTheProof_andRefusesABodyThatCarriesTheOldKey() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = seed(s, "operator@example.org", role = "operator")
        val me = seed(s, "member@example.org")
        val (otherDevice, _) = SigninKit.mintSession(s, me.acct.userId)
        val target = SigninKit.seedSigning(s, "target@example.org").userId
        val (targetDevice, _) = SigninKit.mintSession(s, target)
        val requestId = SigninKit.b64(SigninKit.random(16))
        // Two-step sign-in on, so rows 14, 16 and 31 reach their code checks, which come after the proof.
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", "JBSWY3DPEHPK3PXP", me.acct.userId) }
        SigninKit.fresh(s, deviceId = op.device)
        val policy = c.call(HttpMethod.Get, "/api/v1/admin/policy", null, op.token).bodyAsText()
        assertTrue(policy.startsWith("{"), policy)
        val steps = listOf(
            Step("row 74", HttpMethod.Post, "/api/v1/admin/accounts/$target/disable", "{\"reason\":\"abuse\"}", op),
            Step("row 75", HttpMethod.Post, "/api/v1/admin/accounts/$target/enable", null, op),
            Step("row 78", HttpMethod.Post, SigninSpec.adminRevokePath(targetDevice), SigninTestSeam.ADMIN_REVOKE_BODY.ifEmpty { null }, op),
            Step("row 76", HttpMethod.Post, "/api/v1/admin/accounts/$target/delete", "{}", op),
            Step("row 79", HttpMethod.Put, "/api/v1/admin/accounts/$target/quota", "{\"accountBytes\":null,\"items\":null,\"ownedSharedVaults\":null,\"openLinks\":null}", op),
            Step("row 81", HttpMethod.Put, "/api/v1/admin/policy", policy, op),
            Step("row 85", HttpMethod.Post, "/api/v1/admin/accounts/$target/escrow", null, op),
            Step("row 86", HttpMethod.Post, "/api/v1/admin/recovery-requests/$requestId/fulfil", "{\"sealed\":\"AAAA\"}", op),
            Step("row 3", HttpMethod.Put, "/api/v1/instance/card", "{\"card\":\"AAAA\"}", op),
            Step("row 4", HttpMethod.Put, "/api/v1/instance/rotation", "{\"statement\":\"AAAA\"}", op),
            Step("row 21", HttpMethod.Put, "/api/v1/account/password", ProofKit.withPubs("{\"newAuthKey\":\"AAAA\",\"newKdfSalt\":\"AAAA\",\"newKdfParams\":{},\"newWrappedUvk\":\"AAAA\"}"), me),
            Step("row 22", HttpMethod.Put, "/api/v1/account/recovery", "{\"posture\":\"private\",\"accountState\":{\"sealedState\":\"AAAA\",\"baseSeq\":0}}", me),
            Step("row 34", HttpMethod.Put, "/api/v1/recovery/self-setup", "{}", me),
            Step("row 27", HttpMethod.Post, "/api/v1/account/devices/$otherDevice/revoke", null, me),
            Step("row 28", HttpMethod.Put, "/api/v1/account/require-link", "{\"enabled\":false}", me),
            Step("row 14", HttpMethod.Post, "/api/v1/account/totp/setup", "{}", me),
            Step("row 16", HttpMethod.Post, "/api/v1/account/totp/disable", "{\"code\":\"000000\"}", me),
            Step("row 31", HttpMethod.Post, "/api/v1/account/delete", "{\"confirmEmail\":\"member@example.org\",\"leaves\":[]}", me),
            Step("row 65", HttpMethod.Post, "/api/v1/device-links/${SigninKit.b64(SigninKit.random(16))}/approve", "{\"outer\":\"QUFBQUFB\",\"inner\":\"SU5ORVJJ\",\"approveMac\":\"${SigninKit.b64(SigninKit.random(32))}\"}", me),
        )
        // Every † route of the server and row 14 (a plain session route that also takes a proof), each once.
        ReauthRoutes.assertTheWholeReauthSet(steps.map { it.method.value to it.path }, alsoOnAProof = setOf(WireRoute.TOTP_SETUP))
        for (step in steps) {
            val old = proven(c, s, step, body = withOldKey(step.body))
            val oldText = old.bodyAsText()
            assertEquals(403, old.status.value, "${step.name} with the old key in the body: $oldText")
            assertTrue("\"reauth_failed\"" in oldText, "${step.name} with the old key in the body: $oldText")
            val r = proven(c, s, step)
            val text = r.bodyAsText()
            val gateRefused = r.status.value == 401 || r.status.value == 429 ||
                listOf("\"reauth_failed\"", "\"reauth_required\"", "\"bad_request\"").any { it in text }
            assertTrue(!gateRefused, "${step.name} with a valid proof and no old key reaches the route's own checks: ${r.status.value} $text")
        }
    }

    @Test
    fun anUpperCaseIdInTheUrl_neverYieldsTheTemplatesPurpose_andTheDeviceStays() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = seed(s, "operator@example.org", role = "operator")
        val member = seed(s, "member@example.org")
        val canonical = SigninSpec.adminRevokePath(member.device)
        val upper = SigninSpec.adminRevokePath(member.device.uppercase())
        val step = Step("row 78", HttpMethod.Post, canonical, SigninTestSeam.ADMIN_REVOKE_BODY.ifEmpty { null }, op)
        val revokedAt = { s.db.read { c2 -> c2.queryOne("SELECT revokedAt FROM devices WHERE deviceId=?", member.device) { r -> r.getLong(1).takeIf { !r.wasNull() } } } }
        for ((what, r) in listOf(
            "the canonical purpose" to proven(c, s, step, path = upper),
            "the upper-case purpose" to proven(c, s, step, path = upper, signed = upper),
        )) {
            val text = r.bodyAsText()
            assertEquals(403, r.status.value, "an upper-case id in the URL, signed over $what: $text")
            assertTrue("\"reauth_failed\"" in text, text)
            assertNull(revokedAt(), "the device stays after $what")
        }
        val ok = proven(c, s, step)
        assertEquals(200, ok.status.value, ok.bodyAsText())
        assertNotNull(revokedAt(), "the canonical URL and purpose revoke the device")
    }

    @Test
    fun thePickupTakesTheProofOverItsOwnLink_andRefusesABodyThatCarriesTheOldKey() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val e = seed(s, "linker@example.org")
        fun b32() = SigninKit.b64(SigninKit.random(32))
        val linkId = SigninKit.b64(SigninKit.random(16))
        val base = "/api/v1/device-links/$linkId"
        SigninKit.fresh(s, deviceId = e.device)
        val created = c.call(HttpMethod.Post, "/api/v1/device-links", "{\"linkId\":\"$linkId\",\"expiresAt\":${clock.now() + 3_600_000}}", e.token)
        assertEquals(201, created.status.value, created.bodyAsText())
        val linkProof = b32()
        val claim = "{\"nPub\":\"${b32()}\",\"nKem\":\"${TestKit.nKem}\",\"name\":\"${Grammar.nameOf("Pixel 9")!!}\",\"platform\":\"android\",\"commitN\":\"${"c".repeat(64)}\",\"mac\":\"${b32()}\"}"
        assertEquals(200, c.call(HttpMethod.Post, "$base/claim", claim).status.value)
        assertEquals(200, c.call(HttpMethod.Post, "$base/nonce", "{\"nonceE\":\"${b32()}\",\"proofHash\":\"${sha256Hex(linkProof)}\"}", e.token).status.value)
        assertEquals(200, c.call(HttpMethod.Post, "$base/reveal", "{\"nonceN\":\"${b32()}\",\"proof\":\"$linkProof\"}").status.value)
        assertEquals(200, proven(c, s, Step("row 65", HttpMethod.Post, "$base/approve", "{\"outer\":\"QUFBQUFB\",\"inner\":\"SU5ORVJJ\",\"approveMac\":\"${b32()}\"}", e)).status.value)
        val purpose = "device-link-pickup|$linkId"
        val email = e.acct.email
        suspend fun pickup(body: String, signed: String = purpose): HttpResponse {
            val n = SigninKit.issue(c, s, email, purpose).nonce
            val proof = SigninKit.proofOver(e.acct.keys!!, signed, s.config.canonicalOrigin, email, n, body)
            SigninKit.fresh(s, email)
            return SigninKit.send(c, HttpMethod.Post, "$base/pickup", body, proof)
        }
        val body = "{\"proof\":\"$linkProof\",\"device\":{\"deviceSecret\":\"${b32()}\"}}"
        val oldBody = "{\"proof\":\"$linkProof\",\"authKey\":\"${e.acct.authKey}\",\"device\":{\"deviceSecret\":\"${b32()}\"}}"
        val otherLink = "device-link-pickup|" + SigninKit.b64(SigninKit.random(16))
        for ((what, r) in listOf(
            "a body with the old key" to pickup(oldBody),
            "a proof over another link" to pickup(body, signed = otherLink),
            "a proof over the sign-in purpose" to pickup(body, signed = SigninSpec.P_LOGIN),
        )) {
            val text = r.bodyAsText()
            assertEquals(401, r.status.value, "$what: $text")
            assertTrue("\"invalid_credentials\"" in text, "$what: $text")
        }
        val ok = pickup(body)
        assertEquals(200, ok.status.value, ok.bodyAsText())
        assertTrue("\"inner\":\"SU5ORVJJ\"" in ok.bodyAsText(), ok.bodyAsText())
    }
}
