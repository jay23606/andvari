package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The signing sign-in, test 5 (the path half: a raw path never stands for the route) and the reauth nonces of test 4 (row 94): a † proof on the operator
 * route `POST /admin/devices/{deviceId}/revoke` (row 78), the route the vector file signs with an EMPTY body.
 * `reauth|<METHOD>|<path>` is built by the server from the route TEMPLATE with the parsed, canonical parameters; a proof
 * over a raw-path purpose (a percent-encoded id, an upper-case id, a double slash, a trailing slash), another device's
 * path, another method, another subject, origin, key or body hash is the one `403 reauth_failed`, byte for byte, and the
 * device stays. A row-94 nonce is bound to its exact purpose and to the session's device. A body that still carries
 * `currentAuthKey` is refused even beside a valid proof. Row 94 issues only † purposes (`400 bad_purpose`).
 */
class ReauthProofBindingTest {
    private val post = HttpMethod.Post

    private class Fx(val c: HttpClient, val s: Services, val op: SigninKit.Acct, val opDevice: String, val opToken: String, val target: String)

    private suspend fun fixture(c: HttpClient, s: Services): Fx {
        val op = SigninKit.seedSigning(s, "operator@example.org", role = "operator")
        val (dev, token) = SigninKit.mintSession(s, op.userId)
        val member = SigninKit.seedSigning(s, "member@example.org")
        val (target, _) = SigninKit.mintSession(s, member.userId)
        return Fx(c, s, op, dev, token, target)
    }

    private fun purposeFor(deviceId: String, method: String = "POST") = SigninSpec.reauthPurpose(method, SigninSpec.adminRevokePath(deviceId))

    private suspend fun challenge(f: Fx, purpose: String, token: String = f.opToken, device: String = f.opDevice): ByteArray {
        SigninKit.fresh(f.s, deviceId = device)
        val r = f.c.call(post, SigninSpec.CHALLENGE, "{\"purpose\":\"$purpose\"}", token)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 94 for $purpose: $text")
        val o = WireJson.json.parseToJsonElement(text).jsonObject
        assertEquals(f.s.clock.now() + SigninSpec.NONCE_LIFE_MS, o["expiresAt"]!!.jsonPrimitive.content.toLong(), "row 94 expiresAt")
        return SigninKit.unb64(o["nonce"]!!.jsonPrimitive.content).also { assertEquals(32, it.size) }
    }

    private suspend fun revoke(f: Fx, target: String, proof: String?, body: String = SigninTestSeam.ADMIN_REVOKE_BODY, token: String = f.opToken, device: String = f.opDevice): HttpResponse {
        SigninKit.fresh(f.s, deviceId = device)
        return SigninKit.send(f.c, post, SigninSpec.adminRevokePath(target), body.ifEmpty { null }, proof, token)
    }

    private fun revokedAt(s: Services, deviceId: String): Long? =
        s.db.read { c -> c.queryOne("SELECT revokedAt FROM devices WHERE deviceId=?", deviceId) { r -> r.getLong(1).takeIf { !r.wasNull() } } }

    private fun proofFor(f: Fx, n: ByteArray, purpose: String = purposeFor(f.target), subject: String = f.op.userId, o: String = f.s.config.canonicalOrigin, hash: ByteArray = SigninKit.bodyHash(SigninTestSeam.ADMIN_REVOKE_BODY), key: SigninKit.Keys = f.op.keys!!) =
        SigninKit.proof(key, purpose, o, subject, n, hash)

    @Test
    fun aProofOverAnyOtherPurposeSubjectOriginKeyOrBody_isTheOne403_andTheDeviceStays() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val f = fixture(client, s)
        val other = SigninKit.mintSession(s, SigninKit.seedSigning(s, "third@example.org").userId).first
        val t = f.target
        // The reference refusal: a proof by another key over the canonical message.
        val reference = SigninKit.answer(revoke(f, t, proofFor(f, challenge(f, purposeFor(t)), key = SigninKit.newKeys())))
        assertEquals(403, reference.status, reference.body)
        assertTrue("\"reauth_failed\"" in reference.body, reference.body)
        val variants = listOf<Pair<String, (ByteArray) -> String>>(
            // Raw paths never yield the template's purpose.
            "a percent-encoded id" to { n -> proofFor(f, n, purpose = purposeFor(t.replace("-", "%2D"))) },
            "an upper-case id" to { n -> proofFor(f, n, purpose = purposeFor(t.uppercase())) },
            "a double slash" to { n -> proofFor(f, n, purpose = SigninSpec.reauthPurpose("POST", SigninSpec.adminRevokePath(t).replace("/admin/", "/admin//"))) },
            "a trailing slash" to { n -> proofFor(f, n, purpose = purposeFor(t) + "/") },
            "the template itself" to { n -> proofFor(f, n, purpose = purposeFor("{deviceId}")) },
            "another device's path" to { n -> proofFor(f, n, purpose = purposeFor(other)) },
            "another method" to { n -> proofFor(f, n, purpose = purposeFor(t, "PUT")) },
            "the owner's own revoke route" to { n -> proofFor(f, n, purpose = SigninSpec.reauthPurpose("POST", "/api/v1/account/devices/$t/revoke")) },
            "the path without /api/v1" to { n -> proofFor(f, n, purpose = SigninSpec.reauthPurpose("POST", "/admin/devices/$t/revoke")) },
            "the sign-in purpose" to { n -> proofFor(f, n, purpose = SigninSpec.P_LOGIN) },
            // The subject is the session's userId for reauth.
            "the operator's address as subject" to { n -> proofFor(f, n, subject = f.op.email) },
            "the userId in upper case" to { n -> proofFor(f, n, subject = f.op.userId.uppercase()) },
            // The canonical origin and the exact body bytes.
            "another origin" to { n -> proofFor(f, n, o = "https://vault.example.org") },
            "the empty body hashed as 32 zero bytes" to { n -> proofFor(f, n, hash = ByteArray(32)) },
            "a body of {} hashed" to { n -> proofFor(f, n, hash = SigninKit.bodyHash("{}")) },
            // One key, one use.
            "the identity key" to { n ->
                SigninKit.header(n, SigninKit.sign(f.op.identity.sign.privateKey, SigninKit.message(purposeFor(t), f.s.config.canonicalOrigin, f.op.userId, n, SigninKit.bodyHash(SigninTestSeam.ADMIN_REVOKE_BODY))))
            },
        )
        for ((name, make) in variants) {
            val n = challenge(f, purposeFor(t))
            SigninKit.assertSameRefusal(reference, SigninKit.answer(revoke(f, t, make(n))), name)
            assertNull(revokedAt(s, t), "$name: the device must stay")
        }
        // The control: the canonical proof removes the device.
        val ok = revoke(f, t, proofFor(f, challenge(f, purposeFor(t))))
        assertEquals(200, ok.status.value, ok.bodyAsText())
        assertTrue(revokedAt(s, t) != null, "the canonical proof removes the device")
    }

    @Test
    fun aRow94Nonce_isBoundToItsExactPurpose_andToTheSessionsDevice() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val f = fixture(client, s)
        val t = f.target
        val other = SigninKit.mintSession(s, SigninKit.seedSigning(s, "third@example.org").userId).first
        // A nonce issued for device X's revoke, used (with a correct proof) to revoke device Y.
        val forOther = challenge(f, purposeFor(other))
        val r1 = revoke(f, t, proofFor(f, forOther))
        assertEquals(403, r1.status.value, r1.bodyAsText())
        assertNull(revokedAt(s, t))
        // A nonce issued on the operator's session on device D1, used on the operator's session on device D2.
        val (d2, token2) = SigninKit.mintSession(s, f.op.userId)
        val onD1 = challenge(f, purposeFor(t))
        val r2 = revoke(f, t, proofFor(f, onD1), token = token2, device = d2)
        assertEquals(403, r2.status.value, r2.bodyAsText())
        assertNull(revokedAt(s, t), "a nonce of another device of the same account")
        // Single use on this route too.
        val once = challenge(f, purposeFor(t))
        val proof = proofFor(f, once)
        assertEquals(200, revoke(f, t, proof).status.value)
        // The very same request again: the proof is checked first, and its nonce is gone.
        val again = revoke(f, t, proof)
        assertEquals(403, again.status.value, again.bodyAsText())
    }

    @Test
    fun aRow94Nonce_expiresAt120Seconds() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val f = fixture(client, s)
        val n = challenge(f, purposeFor(f.target))
        clock.advance(SigninSpec.NONCE_LIFE_MS)
        val r = revoke(f, f.target, proofFor(f, n))
        assertEquals(403, r.status.value, r.bodyAsText())
        assertNull(revokedAt(s, f.target))
    }

    /** A † body that still carries currentAuthKey is refused before anything else, a valid proof beside it or not. */
    @Test
    fun aBodyWithCurrentAuthKey_isRefused_evenBesideAValidProof() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val f = fixture(client, s)
        val body = "{\"currentAuthKey\":\"${f.op.authKey}\"}"
        val n = challenge(f, purposeFor(f.target))
        val r = revoke(f, f.target, proofFor(f, n, hash = SigninKit.bodyHash(body)), body = body)
        val text = r.bodyAsText()
        assertEquals(403, r.status.value, text)
        assertTrue("\"reauth_failed\"" in text, text)
        assertNull(revokedAt(s, f.target))
    }

    /** Row 94 issues a nonce only for a † purpose (or row 14's); anything else is 400 bad_purpose. */
    @Test
    fun row94_refusesANonReauthPurpose() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val f = fixture(client, s)
        for (p in listOf(SigninSpec.P_LOGIN, SigninSpec.P_UPGRADE, SigninSpec.P_RECOVERY_VERIFY, SigninSpec.reauthPurpose("GET", "/api/v1/account/keys"), purposeFor(f.target) + "/")) {
            SigninKit.fresh(s, deviceId = f.opDevice)
            val r = client.call(post, SigninSpec.CHALLENGE, "{\"purpose\":\"$p\"}", f.opToken)
            val text = r.bodyAsText()
            assertEquals(400, r.status.value, "row 94 purpose '$p': $text")
            assertTrue("\"bad_purpose\"" in text, "row 94 purpose '$p': $text")
        }
    }
}
