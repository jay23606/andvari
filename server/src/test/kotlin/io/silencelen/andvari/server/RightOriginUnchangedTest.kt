package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A proof checked against the canonical origin is checked exactly as before, whether the request names that origin or
 * names nothing (a guard: green before the fix and after it).
 *
 * The right password from a known device gets in on that row; a wrong one is the one `401 invalid_credentials`, after
 * exactly one check, the same bytes either way, and the address locks after the same number of wrong tries either way.
 * A request that names the canonical origin while its proof was signed for the old address (a client that names what
 * it did not sign) is no moved try: it is checked once against the canonical origin and refused and counted as any wrong
 * password; and a request that names nothing and was signed for the old address (a client from before the fix) is
 * refused and counted the same way, since the server cannot tell it from a wrong password. Session proofs, the pickup
 * and the kit's verify are likewise unchanged.
 */
class RightOriginUnchangedTest {
    private val k = OriginMovedKit
    private val old = OriginMovedSpec.OLD_ORIGIN

    @Test
    fun aSignInForTheCanonicalOrigin_isCheckedAsToday_namedOrNot() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val canonical = k.canonical(s)
        val m = k.member(c, s, "member@example.com")

        for ((what, declared) in listOf("naming the canonical origin" to canonical, "naming nothing" to null)) {
            val r = k.onDevice(c, m, canonical, declared = declared)
            val text = r.bodyAsText()
            assertEquals(200, r.status.value, "the right password from the known device, $what: $text")
            assertEquals(m.deviceId, WireJson.json.decodeFromString(SessionResponse.serializer(), text).deviceId, "$what: on the known row")
            assertNull(r.headers[HttpHeaders.RetryAfter], what)
        }

        val (named, namedCost) = k.measured { k.answer(k.onDevice(c, m, canonical, key = b32())) }
        assertEquals(401, named.status, named.body)
        assertTrue("\"invalid_credentials\"" in named.body, named.body)
        assertEquals(OriginMovedKit.ONE_CHECK, namedCost, "a wrong password naming the canonical origin: one check")
        for ((what, send) in listOf(
            "a wrong password naming nothing" to suspend { k.onDevice(c, m, canonical, key = b32(), declared = null) },
            "the right password signed for the old address, naming the canonical origin" to suspend { k.onDevice(c, m, old, declared = canonical) },
            "the right password signed for the old address, naming nothing" to suspend { k.onDevice(c, m, old, declared = null) },
        )) {
            val (a, cost) = k.measured { k.answer(send()) }
            assertEquals(named, a, "$what: the same refusal, byte for byte")
            assertEquals(OriginMovedKit.ONE_CHECK, cost, "$what: one check")
        }
    }

    @Test
    fun anAddressLocksAfterTheSameWrongTries_namedOrNot_andAnOldProofNamingTheCanonicalOriginIsOneOfThem() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val canonical = k.canonical(s)
        val named = k.member(c, s, "named@example.com")
        val unnamed = k.member(c, s, "unnamed@example.com")
        val mixed = k.member(c, s, "mixed@example.com")
        val unnamedOld = k.member(c, s, "unnamed-old@example.com")
        assertEquals(OriginMovedSpec.FREE_TRIES, k.addressWalk(c, s, named.email, named = true), "wrong tries naming the canonical origin")
        assertEquals(OriginMovedSpec.FREE_TRIES, k.addressWalk(c, s, unnamed.email, named = false), "wrong tries naming nothing")
        // Four tries with the right password signed for the old address: two naming the canonical origin, two naming
        // nothing. Each is checked and counted like a wrong password, so one more wrong try is left.
        for (who in listOf(mixed, unnamedOld)) {
            for ((i, declared) in listOf(canonical, null, canonical, null).withIndex()) {
                val r = k.login(c, who.email, who.authKey, old, declared = if (who === mixed) declared else null)
                assertEquals(401, r.status.value, "${who.email}, old-address try $i: ${r.bodyAsText()}")
            }
            assertEquals(1, k.addressWalk(c, s, who.email), "${who.email}: the four old-address tries were counted")
        }
    }

    @Test
    fun sessionProofsThePickupAndTheKit_forTheCanonicalOrigin_areCheckedAsToday() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val canonical = k.canonical(s)

        // A session proof: the right key reaches the route, a wrong one is the one 403 and is counted.
        val who = k.who(s, "session@example.com")
        val step = OriginMovedKit.Step("row 28", HttpMethod.Put, "/api/v1/account/require-link", "{\"enabled\":false}", who)
        for (declared in listOf(canonical, null)) {
            val ok = k.reauth(c, s, step, who.acct.keys!!, canonical, declared, k.challenge(c, s, who, k.purposeOf(step)))
            assertFalse(k.gateRefused(ok), "a right proof naming ${declared ?: "nothing"}: ${ok.status.value} ${ok.bodyAsText()}")
        }
        val wrongNamed = k.answer(k.reauth(c, s, step, SigninKit.newKeys(), canonical, canonical, k.challenge(c, s, who, k.purposeOf(step))))
        val wrongUnnamed = k.answer(k.reauth(c, s, step, SigninKit.newKeys(), canonical, null, k.challenge(c, s, who, k.purposeOf(step))))
        assertEquals(403, wrongNamed.status, wrongNamed.body)
        assertTrue("\"reauth_failed\"" in wrongNamed.body, wrongNamed.body)
        assertEquals(wrongNamed, wrongUnnamed, "a wrong proof, named or not: the same refusal")
        val oldNamedCanonical = k.answer(k.reauth(c, s, step, who.acct.keys!!, old, canonical, k.challenge(c, s, who, k.purposeOf(step))))
        assertEquals(wrongNamed, oldNamedCanonical, "a proof for the old address naming the canonical origin: refused as a wrong proof")
        assertTrue(OriginMovedSeam.proofLockedUntil(s, who.device) == 0L, "three wrong proofs do not lock yet")
        assertEquals(OriginMovedSpec.FREE_TRIES - 3, k.proofWalk(c, s, step), "the three wrong proofs were counted")

        // The pickup and the kit's verify, named: as before.
        val m = k.member(c, s, "member@example.com")
        val (linkId, linkProof) = k.approvedLink(c, s, clock, m.token, m.authKey)
        val picked = k.pickup(c, m.email, linkId, linkProof, m.authKey, canonical)
        assertEquals(200, picked.status.value, "a right-origin pickup naming the canonical origin: ${picked.bodyAsText()}")
        val verified = k.kitVerify(c, m.email, m.me.recoveryAuthKey, canonical)
        assertEquals(200, verified.status.value, "a right-origin kit verify naming the canonical origin: ${verified.bodyAsText()}")
        val nonce = k.preloginNonce(c, m.email, AuthProof.RECOVERY_VERIFY)
        val unnamedKit = k.kitVerify(c, m.email, m.me.recoveryAuthKey, canonical, declared = null, nonce = nonce)
        assertEquals(200, unnamedKit.status.value, "a right-origin kit verify naming nothing: ${unnamedKit.bodyAsText()}")
    }
}
