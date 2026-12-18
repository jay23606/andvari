package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Row 95 takes the two-step code, as a sign-in does (spec 03 §2.2): for an account with two-step sign-in on, a right
 * password and no code is `401 totp_required` and nothing else (no ticket, no wrapped account key, no seed); a wrong code
 * is the uniform `401` and stays counted on the address's sign-in back-off; a right code is consumed (single use) and
 * only then come the ticket and the keys. Row 96 then needs no code: holding the ticket is the proof. An account
 * without two-step is answered as before.
 */
class UpgradeVerifyTwoStepTest {
    private val post = HttpMethod.Post
    private val twoStepKey = "JBSWY3DPEHPK3PXP"

    private suspend fun verify(c: HttpClient, s: Services, a: SigninKit.Acct, totp: String? = null): SigninKit.Answer {
        s.limiter.clear()
        val code = totp?.let { ",\"totp\":\"$it\"" } ?: ""
        return SigninKit.answer(c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"$code}"))
    }

    /** Row 96 for [a] on [t], every part right, with no code. */
    private suspend fun commit(c: HttpClient, s: Services, a: SigninKit.Acct, t: String): SigninKit.Answer {
        val keys = SigninKit.newKeys()
        val origin = s.config.canonicalOrigin
        val frame = SigninKit.b64(
            SigninKit.frame(
                a.identity.sign.publicKey, a.identity.sign.privateKey, SigninSpec.UPGRADE_CODE,
                SigninKit.upgradeStatement(a.userId, origin, keys.pubB64, t, s.clock.now()),
            ),
        )
        val device = "\"device\":{\"platform\":\"linux\",\"name\":\"cli\",\"deviceSecret\":\"${SigninKit.b64(SigninKit.random(32))}\"}"
        val body = "{\"upgradeTicket\":\"$t\",\"newAuthPub\":\"${keys.pubB64}\",\"statement\":\"$frame\",$device}"
        val proof = SigninKit.proofOver(keys, SigninSpec.P_UPGRADE, origin, a.email, SigninKit.unb64(t), body)
        s.limiter.clear()
        return SigninKit.answer(SigninKit.send(c, post, SigninSpec.UPGRADE_COMMIT, body, proof))
    }

    private fun twoStep(s: Services, a: SigninKit.Acct) {
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", twoStepKey, a.userId) }
        SigninKit.fresh(s, a.email)
    }

    /** A six-digit code that is none of the codes the window around [now] accepts. */
    private fun wrongCode(now: Long): String {
        val right = (-1..1).map { Flow.totp(twoStepKey, now + it * 30_000L) }.toSet()
        return (0..9).map { d -> "$d$d$d$d$d$d" }.first { it !in right }
    }

    /** The tickets row 95 holds now, all accounts (read from the store: nothing in its interface counts them). */
    private fun ticketsHeld(s: Services): Int {
        val f = UpgradeTickets::class.java.getDeclaredField("byTicket").also { it.isAccessible = true }
        return (f.get(s.upgradeTickets) as Map<*, *>).size
    }

    /** No key, seed or ticket in [body]. */
    private fun assertNothingHandedOut(body: String, what: String) {
        for (field in listOf("upgradeTicket", "wrappedUvk", "encryptedIdentitySeed", "identityPub", "kdfSalt")) {
            assertFalse("\"$field\"" in body, "$what: $field handed out: $body")
        }
    }

    @Test
    fun aRightPasswordWithNoCode_isTotpRequired_andNothingElse() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "two-step-nocode@example.org")
        twoStep(s, a)
        val r = verify(client, s, a)
        assertEquals(401, r.status, r.body)
        assertTrue("\"totp_required\"" in r.body, r.body)
        assertNothingHandedOut(r.body, "no code")
        assertEquals(0, ticketsHeld(s), "no ticket is minted without the code")
    }

    @Test
    fun aWrongCode_isRefused_countedOnTheSignInBackoff_andHandsOutNothing() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "two-step-wrong@example.org", role = "operator")
        twoStep(s, a)
        // Five tries, each with the right password and a wrong code: as five wrong codes at sign-in, they lock the address.
        for (i in 1..5) {
            val r = verify(client, s, a, wrongCode(clock.now()))
            assertEquals(401, r.status, "try $i: ${r.body}")
            assertTrue("\"invalid_credentials\"" in r.body, "try $i: ${r.body}")
            assertNothingHandedOut(r.body, "try $i")
        }
        assertEquals(0, ticketsHeld(s), "no ticket is minted for a wrong code")
        assertTrue(s.loginBackoff.blocked(a.email), "five wrong codes lock the address as at sign-in")
        val locked = verify(client, s, a, Flow.totp(twoStepKey, clock.now()))
        assertEquals(429, locked.status, "row 95 while the address is locked, even with the right code: ${locked.body}")
        assertNothingHandedOut(locked.body, "locked")
    }

    @Test
    fun aRightCode_handsOutTheKeysAndTheTicket_onceOnly_andTheCommitNeedsNoCode() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "two-step-right@example.org")
        twoStep(s, a)
        val code = Flow.totp(twoStepKey, clock.now())
        val r = verify(client, s, a, code)
        assertEquals(200, r.status, r.body)
        val fields = WireJson.json.parseToJsonElement(r.body).jsonObject
        for (field in listOf("upgradeTicket", "wrappedUvk", "encryptedIdentitySeed")) assertTrue(field in fields, "$field: ${r.body}")
        assertFalse(s.loginBackoff.blocked(a.email), "the right code clears the address's back-off")

        // The same code again is refused: it was consumed.
        val again = verify(client, s, a, code)
        assertEquals(401, again.status, again.body)
        assertNothingHandedOut(again.body, "the same code again")

        // The ticket alone carries the commit through: no code is sent at row 96.
        val done = commit(client, s, a, fields["upgradeTicket"]!!.jsonPrimitive.content)
        assertEquals(200, done.status, done.body)
        assertTrue("accessToken" in done.body, done.body)
        assertTrue(SigninKit.verifierOf(s, a.userId).startsWith(SigninSpec.VERIFIER_PREFIX), "the swap committed")
    }

    @Test
    fun noTicketIsGotWithoutTheCode_byAnyRoadOfRow95() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "two-step-noticket@example.org")
        twoStep(s, a)
        for ((what, code) in listOf("no code" to null, "an empty code" to "", "a wrong code" to wrongCode(clock.now()), "letters" to "abcdef")) {
            val r = verify(client, s, a, code)
            assertTrue(r.status == 401 || r.status == 400, "$what: ${r.body}")
            assertNothingHandedOut(r.body, what)
        }
        assertEquals(0, ticketsHeld(s), "no ticket is minted without a right code")
    }

    @Test
    fun anAccountWithoutTwoStep_isAnsweredAsBefore() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "no-two-step@example.org")
        SigninKit.fresh(s, a.email)
        val r = verify(client, s, a)
        assertEquals(200, r.status, r.body)
        val fields = WireJson.json.parseToJsonElement(r.body).jsonObject
        for (field in listOf("upgradeTicket", "userId", "wrappedUvk", "encryptedIdentitySeed", "identityPub", "kdfSalt", "kdfParams")) {
            assertTrue(field in fields, "$field: ${r.body}")
        }
        assertEquals(1, ticketsHeld(s))
        assertFalse(s.loginBackoff.blocked(a.email))
        val done = commit(client, s, a, fields["upgradeTicket"]!!.jsonPrimitive.content)
        assertEquals(200, done.status, done.body)
    }
}
