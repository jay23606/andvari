package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The signing sign-in, test 4: the nonce store of spec 03 §2.1, through the real routes on the test clock.
 * Single use (removed at the first check, whatever its outcome); valid while now < issuedAt + 120 000 ms; at most 8 live
 * per (account, purpose), a 9th issue dropping the oldest; an unknown email (or a purpose the account cannot use) gets a
 * nonce of the same shape and NOTHING is stored; a nonce is bound to one account and one exact purpose; prelogin issues
 * only its own purposes; a restart drops every nonce. Every refusal is the route's uniform one.
 */
class ProofNonceStoreTest {
    private val post = HttpMethod.Post

    private suspend fun expect401(r: HttpResponse, what: String) {
        val text = r.bodyAsText()
        assertEquals(401, r.status.value, "$what: $text")
        assertTrue("\"invalid_credentials\"" in text, "$what: the uniform invalid_credentials: $text")
    }

    private suspend fun expect200(r: HttpResponse, what: String) = assertEquals(200, r.status.value, "$what: ${r.bodyAsText()}")

    @Test
    fun aNonce_passesOnce_andASecondUseIsRefused_nothingWritten() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "once@example.org")
        val n = SigninKit.issue(c, s, a.email).nonce
        expect200(SigninKit.login(c, s, a.email, a.keys!!, n), "first use")
        val after = SigninKit.snapshot(s, a.userId)
        // The same nonce, a fresh correct signature over a fresh body: refused.
        expect401(SigninKit.login(c, s, a.email, a.keys!!, n), "second use")
        assertEquals(after, SigninKit.snapshot(s, a.userId), "a refused replay writes nothing")
    }

    @Test
    fun aFailedCheck_consumesTheNonce() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "consumed@example.org")
        val n = SigninKit.issue(c, s, a.email).nonce
        expect401(SigninKit.login(c, s, a.email, SigninKit.newKeys(), n), "a wrong signature")
        expect401(SigninKit.login(c, s, a.email, a.keys!!, n), "the right signature on a nonce a failed check took")
    }

    @Test
    fun aNonceLives120Seconds_on_theTestClock() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "clock@example.org")
        val first = SigninKit.issue(c, s, a.email)
        assertEquals(clock.now() + SigninSpec.NONCE_LIFE_MS, first.expiresAt, "expiresAt = issuedAt + 120 000 ms")
        clock.advance(SigninSpec.NONCE_LIFE_MS - 1)
        expect200(SigninKit.login(c, s, a.email, a.keys!!, first.nonce), "at 119 999 ms")
        val second = SigninKit.issue(c, s, a.email)
        clock.advance(SigninSpec.NONCE_LIFE_MS)
        expect401(SigninKit.login(c, s, a.email, a.keys!!, second.nonce), "at 120 000 ms")
        val third = SigninKit.issue(c, s, a.email)
        clock.advance(10 * SigninSpec.NONCE_LIFE_MS)
        expect401(SigninKit.login(c, s, a.email, a.keys!!, third.nonce), "long after")
    }

    @Test
    fun theNinthIssue_dropsTheOldest_andKeepsTheOtherEight() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "nine@example.org")
        val b = SigninKit.seedSigning(s, "bystander@example.org")
        val m1 = SigninKit.issue(c, s, b.email).nonce
        val before = SigninTestSeam.liveNonceCount(s)
        val ns = (1..SigninSpec.NONCES_PER_PAIR + 1).map { SigninKit.issue(c, s, a.email).nonce }
        assertEquals(before + SigninSpec.NONCES_PER_PAIR, SigninTestSeam.liveNonceCount(s), "at most 8 live per (account, purpose)")
        expect401(SigninKit.login(c, s, a.email, a.keys!!, ns.first()), "the 1st after a 9th issue")
        for ((i, n) in ns.drop(1).withIndex()) expect200(SigninKit.login(c, s, a.email, a.keys!!, n), "nonce ${i + 2} of 9")
        // Nine issues for A never touched B's.
        expect200(SigninKit.login(c, s, b.email, b.keys!!, m1), "another account's nonce")
    }

    @Test
    fun anUnknownEmail_getsANonceOfTheSameShape_andNothingIsStored() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "known@example.org")
        val known = SigninKit.issue(c, s, a.email)
        val before = SigninTestSeam.liveNonceCount(s)
        val unknown = SigninKit.issue(c, s, "unknown@example.org")
        assertEquals(before, SigninTestSeam.liveNonceCount(s), "an unknown email's nonce is not stored")
        assertEquals(known.json.keys, unknown.json.keys, "one shape for known and unknown")
        assertEquals(clock.now() + SigninSpec.NONCE_LIFE_MS, unknown.expiresAt, "the same expiresAt rule")
        assertTrue(!known.nonce.contentEquals(unknown.nonce))
        // A kit purpose for an account with no kit row: answered the same, stored nothing.
        val noKit = SigninKit.issue(c, s, a.email, SigninSpec.P_RECOVERY_VERIFY)
        assertEquals(known.json.keys, noKit.json.keys)
        assertEquals(before, SigninTestSeam.liveNonceCount(s), "a purpose the account cannot use stores nothing")
        // The unknown email's nonce then fails like a wrong signature does.
        val wrong = SigninKit.answer(SigninKit.login(c, s, a.email, SigninKit.newKeys(), SigninKit.issue(c, s, a.email).nonce))
        val got = SigninKit.answer(SigninKit.login(c, s, "unknown@example.org", SigninKit.newKeys(), unknown.nonce))
        SigninKit.assertSameRefusal(wrong, got, "an unknown email's nonce")
    }

    /** Prelogin issues login, device-link-pickup|<linkId> and recovery-verify only; anything else is 400 bad_purpose and stores nothing. */
    @Test
    fun prelogin_refusesEveryOtherPurpose_andStoresNothing() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "purposes@example.org")
        SigninKit.signingKit(s, a.userId)
        val before = SigninTestSeam.liveNonceCount(s)
        for (p in listOf(SigninSpec.P_UPGRADE, "recovery-commit", "reauth|PUT|/api/v1/account/password", "LOGIN", "login ")) {
            s.limiter.clear()
            val r = SigninKit.prelogin(c, a.email, p)
            val text = r.bodyAsText()
            assertEquals(400, r.status.value, "prelogin purpose '$p': $text")
            assertTrue("\"bad_purpose\"" in text, "prelogin purpose '$p' is bad_purpose: $text")
        }
        assertEquals(before, SigninTestSeam.liveNonceCount(s), "a refused purpose stores nothing")
    }

    @Test
    fun aNonceIsBoundToItsPurpose_bothWays() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "purpose@example.org")
        val kit = SigninKit.signingKit(s, a.userId)
        val origin = s.config.canonicalOrigin
        // A recovery-verify nonce (stored: the account has a kit row) offered at login under a login proof.
        val forKit = SigninKit.issue(c, s, a.email, SigninSpec.P_RECOVERY_VERIFY).nonce
        expect401(SigninKit.login(c, s, a.email, a.keys!!, forKit), "a recovery-verify nonce at login")
        // A login nonce offered at the kit's verify under a recovery-verify proof by the kit key.
        val forLogin = SigninKit.issue(c, s, a.email).nonce
        val body = "{\"email\":\"${a.email}\"}"
        SigninKit.fresh(s, a.email)
        expect401(SigninKit.send(c, post, SigninSpec.RECOVERY_VERIFY, body, SigninKit.proofOver(kit, SigninSpec.P_RECOVERY_VERIFY, origin, a.email, forLogin, body)), "a login nonce at the kit's verify")
        // Controls: each nonce at its own route passes.
        val k2 = SigninKit.issue(c, s, a.email, SigninSpec.P_RECOVERY_VERIFY).nonce
        SigninKit.fresh(s, a.email)
        expect200(SigninKit.send(c, post, SigninSpec.RECOVERY_VERIFY, body, SigninKit.proofOver(kit, SigninSpec.P_RECOVERY_VERIFY, origin, a.email, k2, body)), "the kit's own nonce")
        expect200(SigninKit.login(c, s, a.email, a.keys!!, SigninKit.issue(c, s, a.email).nonce), "a login nonce at login")
    }

    @Test
    fun aNonceIsBoundToItsAccount() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "alice@example.org")
        val b = SigninKit.seedSigning(s, "bob@example.org")
        val before = SigninKit.snapshot(s, b.userId)
        val forA = SigninKit.issue(c, s, a.email).nonce
        // B signs a correct proof for B, around A's nonce.
        expect401(SigninKit.login(c, s, b.email, b.keys!!, forA), "A's nonce under B's subject and key")
        assertEquals(before, SigninKit.snapshot(s, b.userId))
        // Taken by that check, whatever its outcome: A cannot use it either.
        expect401(SigninKit.login(c, s, a.email, a.keys!!, forA), "A's nonce after B's attempt took it")
    }

    @Test
    fun aRestart_refusesEveryNonceIssuedBeforeIt() {
        val dir = TestKit.tempDir()
        val clock = MutableClock()
        var acct: SigninKit.Acct? = null
        var old: ByteArray? = null
        testApplication {
            val s = TestKit.services(TestKit.config(dir = dir), clock)
            application { andvariModule(s) }
            val a = SigninKit.seedSigning(s, "restart@example.org")
            old = SigninKit.issue(client, s, a.email).nonce
            acct = a
            s.db.close()
        }
        testApplication {
            val s = TestKit.services(TestKit.config(dir = dir), clock)
            application { andvariModule(s) }
            val a = acct!!
            assertEquals(0, SigninTestSeam.liveNonceCount(s), "a new process starts with no nonce")
            expect401(SigninKit.login(client, s, a.email, a.keys!!, old!!), "a nonce from before the restart")
            expect200(SigninKit.login(client, s, a.email, a.keys!!, SigninKit.issue(client, s, a.email).nonce), "a fresh nonce after the restart")
            s.db.close()
        }
    }
}
