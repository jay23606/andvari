package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.ktor.client.request.header
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Reset bodies for the kit commit (row 33) and the assisted commit (row 72), with or without each public key. */
internal object KitBodies {
    /**
     * The body after the ticket or the poll secret: the new sign-in key, KDF, wrap, new kit and device. Only the public
     * keys are sent (never the old `newAuthKey` or `recoveryAuthKey`); [authPub] or [kitPub] false leaves that key out.
     */
    fun resetTail(newKey: String, newKit: String, authPub: Boolean = true, kitPub: Boolean = true): String {
        val auth = if (authPub) "\"newAuthPub\":\"${ProofKit.authPubOf(newKey)}\"," else ""
        val kit = if (kitPub) ",\"recoverySignPub\":\"${ProofKit.kitPubOf(newKit)}\"" else ""
        val salt = Bytes.toB64(ByteArray(16) { 5 })
        return "$auth\"newKdfSalt\":\"$salt\",\"newKdfParams\":{\"v\":1,\"alg\":\"argon2id13\",\"ops\":1,\"memBytes\":8388608}," +
            "\"newWrappedUvk\":\"AAAA\",\"newMemberRecovery\":{\"recoveryWrappedUvk\":\"AAAA\"$kit}," +
            "\"device\":{\"platform\":\"linux\",\"name\":\"x\",\"deviceSecret\":\"${b32()}\"}"
    }

    /** The stored signing form of a kit made from [kitText]. */
    fun kitVerifierOf(kitText: String): String = SigninSpec.VERIFIER_PREFIX + ProofKit.kitPubOf(kitText)
}

/**
 * The recovery kit on its signing proof (spec 03 §12, rows 32, 33, 34): a kit in the signing form proves with a
 * `recovery-verify` proof, the commit with a `recovery-commit` proof over the ticket's own bytes, and every write of a
 * sign-in key or a kit key stores the signing form only.
 */
class KitProofRoutesTest {
    private val post = HttpMethod.Post
    private val put = HttpMethod.Put

    private fun verifyBody(email: String, kitText: String) = "{\"email\":\"$email\",\"recoveryAuthKey\":\"$kitText\"}"

    private suspend fun ticketOf(c: HttpClient, s: Services, email: String, kitText: String): String {
        s.limiter.clear()
        val r = c.kitProved(post, SigninSpec.RECOVERY_VERIFY, verifyBody(email, kitText))
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 32 with the kit's proof: $text")
        return WireJson.json.decodeFromString(RecoveryVerifyResponse.serializer(), text).recoveryTicket
    }

    private suspend fun commit(c: HttpClient, s: Services, body: String): SigninKit.Answer {
        s.limiter.clear()
        return SigninKit.answer(c.kitProved(post, "/api/v1/recovery/self/commit", body))
    }

    @Test
    fun aSigningKit_opensWithItsProofOnly_andEveryRefusalIsOneShape() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "kit-proof@example.com")
        s.limiter.clear()
        val ok = c.kitProved(post, SigninSpec.RECOVERY_VERIFY, verifyBody(me.email, me.recoveryAuthKey))
        val okText = ok.bodyAsText()
        assertEquals(200, ok.status.value, okText)
        assertEquals(me.userId, WireJson.json.decodeFromString(RecoveryVerifyResponse.serializer(), okText).userId)
        val before = SigninKit.snapshot(s, me.userId)
        s.limiter.clear()
        val unknown = SigninKit.answer(c.kitProved(post, SigninSpec.RECOVERY_VERIFY, verifyBody("nobody@example.com", me.recoveryAuthKey)))
        assertEquals(401, unknown.status, unknown.body)
        assertTrue("\"invalid_credentials\"" in unknown.body, unknown.body)
        // The kit's key sent as the old field, with no proof: refused, as an unknown address is.
        s.limiter.clear()
        val oldField = SigninKit.answer(c.call(post, SigninSpec.RECOVERY_VERIFY, verifyBody(me.email, me.recoveryAuthKey)))
        SigninKit.assertSameRefusal(unknown, oldField, "the kit's key in the body, no proof")
        // A proof by another kit key.
        s.limiter.clear()
        val other = SigninKit.answer(c.kitProved(post, SigninSpec.RECOVERY_VERIFY, verifyBody(me.email, b32())))
        SigninKit.assertSameRefusal(unknown, other, "a proof by another kit key")
        assertEquals(before, SigninKit.snapshot(s, me.userId), "no refusal wrote anything")
    }

    @Test
    fun theKitCommit_takesTheKitsProofOverTheTicket_andStoresBothSigningForms() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "kit-commit@example.com")
        val newKey = b32()
        val newKit = b32()
        val before = SigninKit.snapshot(s, me.userId)
        // No proof: the ticket is spent and nothing is written.
        val t1 = ticketOf(c, s, me.email, me.recoveryAuthKey)
        s.limiter.clear()
        KitUpgradeSteps.assertInvalidTicket(
            SigninKit.answer(c.call(post, "/api/v1/recovery/self/commit", "{\"recoveryTicket\":\"$t1\",${KitBodies.resetTail(newKey, newKit)}}")),
            "a commit with no proof",
        )
        // A proof by another kit key over the ticket.
        val t2 = ticketOf(c, s, me.email, me.recoveryAuthKey)
        val body2 = "{\"recoveryTicket\":\"$t2\",${KitBodies.resetTail(newKey, newKit)}}"
        val forged = AuthProof.sign(TestKit.crypto, kitKeysOf(b32()).privateKey, AuthProof.RECOVERY_COMMIT, TestKit.ORIGIN, me.email, Bytes.fromB64(t2), body2.encodeToByteArray())
        s.limiter.clear()
        KitUpgradeSteps.assertInvalidTicket(
            SigninKit.answer(c.call(post, "/api/v1/recovery/self/commit", body2) { header(AuthProof.HEADER, forged) }),
            "a commit proved by another kit key",
        )
        assertEquals(before, SigninKit.snapshot(s, me.userId), "the refused commits wrote nothing")
        // A body with no new sign-in public key, or with no public sign key for the new kit: refused, nothing written.
        val t3 = ticketOf(c, s, me.email, me.recoveryAuthKey)
        val noNewAuthPub = commit(c, s, "{\"recoveryTicket\":\"$t3\",${KitBodies.resetTail(newKey, newKit, authPub = false)}}")
        assertEquals(400, noNewAuthPub.status, noNewAuthPub.body)
        assertTrue("\"bad_auth_pub\"" in noNewAuthPub.body, noNewAuthPub.body)
        val t4 = ticketOf(c, s, me.email, me.recoveryAuthKey)
        val noKitSignPub = commit(c, s, "{\"recoveryTicket\":\"$t4\",${KitBodies.resetTail(newKey, newKit, kitPub = false)}}")
        assertEquals(400, noKitSignPub.status, noKitSignPub.body)
        assertTrue("\"bad_recovery_pub\"" in noKitSignPub.body, noKitSignPub.body)
        assertEquals(before, SigninKit.snapshot(s, me.userId), "the refused commits wrote nothing")
        // The right proof: both new keys stored in the signing form.
        val t5 = ticketOf(c, s, me.email, me.recoveryAuthKey)
        val ok = commit(c, s, "{\"recoveryTicket\":\"$t5\",${KitBodies.resetTail(newKey, newKit)}}")
        assertEquals(200, ok.status, ok.body)
        val after = SigninKit.snapshot(s, me.userId)
        assertEquals(ProofKit.verifierOf(newKey), after.verifier)
        assertEquals(KitBodies.kitVerifierOf(newKit), after.kitVerifier)
        // The new password signs in, the new kit opens and the old kit does not.
        assertEquals(200, c.signIn(Me(me.email, authKey = newKey).loginBody(), s).status.value)
        ticketOf(c, s, me.email, newKit)
        s.limiter.clear()
        assertEquals(401, c.kitProved(post, SigninSpec.RECOVERY_VERIFY, verifyBody(me.email, me.recoveryAuthKey)).status.value)
    }

    @Test
    fun aLegacyKitOfALegacyAccount_commitsOnItsTicket_andWritesTheSigningFormForBoth() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "legacy-kit@example.org")
        val rak = SigninKit.legacyKit(s, a.userId)
        val ticket = KitUpgradeSteps.kitTicket(c, s, a.email, rak)
        val newKey = b32()
        val newKit = b32()
        s.limiter.clear()
        val r = SigninKit.answer(c.call(post, "/api/v1/recovery/self/commit", "{\"recoveryTicket\":\"$ticket\",${KitBodies.resetTail(newKey, newKit)}}"))
        assertEquals(200, r.status, r.body)
        val after = SigninKit.snapshot(s, a.userId)
        assertEquals(ProofKit.verifierOf(newKey), after.verifier)
        assertEquals(KitBodies.kitVerifierOf(newKit), after.kitVerifier)
        assertNotEquals("legacy", SigninTestSeam.verifierForm(after.verifier))
    }

    @Test
    fun row34_storesTheKitInTheSigningForm_andRefusesABodyWithOnlyTheOldKey() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "kit-setup@example.com")
        val before = SigninKit.snapshot(s, me.userId)
        val k = b32()
        val oldOnly = c.proved(put, "/api/v1/recovery/self-setup", """{"currentAuthKey":"${me.authKey}","memberRecovery":{"recoveryWrappedUvk":"AAAA","recoveryAuthKey":"$k"}}""", me.token)
        assertEquals(400, oldOnly.status.value, oldOnly.bodyAsText())
        assertEquals("old_sign_in_key", oldOnly.errorCode())
        assertEquals(before.kitVerifier, SigninKit.snapshot(s, me.userId).kitVerifier, "nothing written")
        val ok = c.proved(put, "/api/v1/recovery/self-setup", ProofKit.withPubs("""{"currentAuthKey":"${me.authKey}","memberRecovery":{"recoveryWrappedUvk":"AAAA","recoveryAuthKey":"$k"}}"""), me.token)
        assertEquals(200, ok.status.value, ok.bodyAsText())
        assertEquals(KitBodies.kitVerifierOf(k), SigninKit.snapshot(s, me.userId).kitVerifier)
        ticketOf(c, s, me.email, k)
    }

    /** [body] with the text member [field] set to [value], every other byte as it was. */
    private fun withField(body: String, field: String, value: String): String {
        val m = ProofKit.keyIn(body, field) ?: error("no $field in the body")
        return body.replaceRange(m.range, "\"$field\":\"$value\"")
    }

    @Test
    fun theKitCommit_refusesAProofOverAnotherTicket_underTheVerifyPurpose_orByTheSignInKey() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "kit-commit-binding@example.com")
        val kit = kitKeysOf(me.recoveryAuthKey).privateKey
        val signIn = ProofKit.keysOf(me.authKey).privateKey
        val before = SigninKit.snapshot(s, me.userId)
        val wrongProofs = listOf<Triple<String, ByteArray, (String, String) -> Pair<String, ByteArray>>>(
            // (what, signing key, (ticket, other ticket) -> (purpose, nonce))
            Triple("a kit proof over another ticket", kit) { _, other -> AuthProof.RECOVERY_COMMIT to Bytes.fromB64(other) },
            Triple("a kit proof under the verify purpose", kit) { t, _ -> AuthProof.RECOVERY_VERIFY to Bytes.fromB64(t) },
            Triple("a proof by the sign-in key", signIn) { t, _ -> AuthProof.RECOVERY_COMMIT to Bytes.fromB64(t) },
        )
        for ((what, key, bind) in wrongProofs) {
            val other = ticketOf(c, s, me.email, me.recoveryAuthKey)
            val t = ticketOf(c, s, me.email, me.recoveryAuthKey)
            assertNotEquals(other, t)
            val body = "{\"recoveryTicket\":\"$t\",${KitBodies.resetTail(b32(), b32())}}"
            val (purpose, nonce) = bind(t, other)
            val proof = AuthProof.sign(TestKit.crypto, key, purpose, TestKit.ORIGIN, me.email, nonce, body.encodeToByteArray())
            s.limiter.clear()
            KitUpgradeSteps.assertInvalidTicket(
                SigninKit.answer(c.call(post, "/api/v1/recovery/self/commit", body) { header(AuthProof.HEADER, proof) }),
                what,
            )
            assertEquals(before, SigninKit.snapshot(s, me.userId), "$what wrote nothing")
        }
        // The kit's own proof over its ticket still commits.
        val t = ticketOf(c, s, me.email, me.recoveryAuthKey)
        val newKey = b32()
        val ok = commit(c, s, "{\"recoveryTicket\":\"$t\",${KitBodies.resetTail(newKey, b32())}}")
        assertEquals(200, ok.status, ok.body)
        assertEquals(ProofKit.verifierOf(newKey), SigninKit.snapshot(s, me.userId).verifier)
    }

    @Test
    fun rows33and34_refuseAMalformedKitKey_withBadRecoveryPub_andWriteNothing() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "kit-bad-pub@example.com")
        val before = SigninKit.snapshot(s, me.userId)
        for (bad in BadAuthPubTest.BAD_KEYS) {
            val t = ticketOf(c, s, me.email, me.recoveryAuthKey)
            val r33 = commit(c, s, withField("{\"recoveryTicket\":\"$t\",${KitBodies.resetTail(b32(), b32())}}", "recoverySignPub", bad))
            assertEquals(400, r33.status, "row 33 with $bad: ${r33.body}")
            assertTrue("\"bad_recovery_pub\"" in r33.body, r33.body)
            s.limiter.clear()
            val setup = ProofKit.withPubs("""{"currentAuthKey":"${me.authKey}","memberRecovery":{"recoveryWrappedUvk":"AAAA","recoveryAuthKey":"${b32()}"}}""")
            val r34 = c.proved(put, "/api/v1/recovery/self-setup", withField(setup, "recoverySignPub", bad), me.token)
            assertEquals(400, r34.status.value, "row 34 with $bad: ${r34.bodyAsText()}")
            assertEquals("bad_recovery_pub", r34.errorCode(), bad)
            assertEquals(before, SigninKit.snapshot(s, me.userId), "nothing written for $bad")
        }
    }

    @Test
    fun afterTheUpgrade_theNewKitMadeAtOnce_opensAndCommits() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "upgrade-then-kit@example.org")
        SigninKit.legacyKit(s, a.userId)
        val session = WireJson.json.decodeFromString(SessionResponse.serializer(), KitUpgradeSteps.upgrade(c, s, a))
        // The new kit, made on the session the upgrade gave, with the new key's proof.
        val k = b32()
        val path = "/api/v1/recovery/self-setup"
        val body = "{\"memberRecovery\":{\"recoveryWrappedUvk\":\"AAAA\",\"recoverySignPub\":\"${ProofKit.kitPubOf(k)}\"}}"
        val purpose = SigninSpec.reauthPurpose("PUT", path)
        s.limiter.clear()
        val nonce = ProofKit.nonceOf(c.call(post, "/api/v1/account/challenge", "{\"purpose\":\"$purpose\"}", session.accessToken))
        val proof = SigninKit.proofOver(a.keys!!, purpose, s.config.canonicalOrigin, a.userId, nonce, body)
        val setup = SigninKit.answer(SigninKit.send(c, put, path, body, proof, session.accessToken))
        assertEquals(200, setup.status, setup.body)
        val ticket = ticketOf(c, s, a.email, k)
        val newKey = b32()
        val ok = commit(c, s, "{\"recoveryTicket\":\"$ticket\",${KitBodies.resetTail(newKey, b32())}}")
        assertEquals(200, ok.status, ok.body)
        assertEquals(ProofKit.verifierOf(newKey), SigninKit.snapshot(s, a.userId).verifier)
    }
}
