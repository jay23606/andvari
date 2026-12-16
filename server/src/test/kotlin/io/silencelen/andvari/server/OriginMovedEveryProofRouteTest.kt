package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Every route that takes a signed proof answers a proof for the old address alike, and keeps what it would have spent.
 *
 * The routes, read from the server's code: the sign-in (row 10), the device-link pickup (row 66), the kit's verify and
 * commit (rows 32 and 33), the legacy upgrade's commit (row 96; its verify, row 95, takes `authKey` and no proof), and
 * every session route on a password proof (the † rows and row 14). On each, a moved try is the one moved answer, byte
 * for byte the sign-in's, at no cost and with no trace, also where the route would otherwise first have looked up a
 * link, a kit row or a ticket (a link or ticket that does not exist gets the same answer). What the route would have
 * spent is left as it was: the prelogin or row-94 nonce, the kit ticket and the upgrade ticket each still carry the
 * member's own right-origin request afterwards.
 */
class OriginMovedEveryProofRouteTest {
    private val k = OriginMovedKit
    private val old = OriginMovedSpec.OLD_ORIGIN

    private class Route(val name: String, val send: suspend () -> HttpResponse)

    @Test
    fun everyRouteBeforeASession_answersTheOldAddressAlike_andKeepsItsNonceOrTicket() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val canonical = k.canonical(s)
        val m = k.member(c, s, "member@example.com")
        val kit = m.me.recoveryAuthKey
        val legacy = SigninKit.seedLegacy(s, "legacy@example.com")
        val (linkId, linkProof) = k.approvedLink(c, s, clock, m.token, m.authKey)
        val unknownLink = Bytes.toB64(TestKit.crypto.randomBytes(16))

        // Everything a moved try is sent over is taken first, as the device would hold it.
        val loginNonce = k.preloginNonce(c, m.email)
        val pickupNonce = k.preloginNonce(c, m.email, AuthProof.pickupPurpose(linkId))
        val unknownLinkNonce = k.preloginNonce(c, m.email, AuthProof.pickupPurpose(unknownLink))
        val kitNonce = k.preloginNonce(c, m.email, AuthProof.RECOVERY_VERIFY)
        val strangerKitNonce = k.preloginNonce(c, "nobody@example.com", AuthProof.RECOVERY_VERIFY)
        val kitTicket = k.kitTicket(c, s, m)
        val upgradeTicket = k.upgradeTicket(c, s, legacy)
        val who = k.who(s, "session@example.com")
        val sessionStep = OriginMovedKit.Step("row 28", HttpMethod.Put, "/api/v1/account/require-link", "{\"enabled\":false}", who)
        val sessionNonce = k.challenge(c, s, who, k.purposeOf(sessionStep))

        val routes = listOf(
            Route("row 10, a member's known device") { k.onDevice(c, m, old, nonce = loginNonce) },
            Route("row 66, a link a known device approved") { k.pickup(c, m.email, linkId, linkProof, m.authKey, old, nonce = pickupNonce) },
            Route("row 66, a link that does not exist") { k.pickup(c, m.email, unknownLink, b32(), m.authKey, old, nonce = unknownLinkNonce) },
            Route("row 32, a member's kit") { k.kitVerify(c, m.email, kit, old, nonce = kitNonce) },
            Route("row 32, an unknown address") { k.kitVerify(c, "nobody@example.com", b32(), old, nonce = strangerKitNonce) },
            Route("row 33, a real ticket") { k.kitCommit(c, m.email, kit, kitTicket, old) },
            Route("row 33, a made-up ticket") { k.kitCommit(c, m.email, kit, b32(), old) },
            Route("row 96, a real ticket") { k.upgradeCommit(c, legacy, upgradeTicket, old, clock.now()) },
            Route("row 96, a made-up ticket") { k.upgradeCommit(c, legacy, b32(), old, clock.now()) },
            Route("row 28, a session's password proof") { k.reauth(c, s, sessionStep, who.acct.keys!!, old, old, sessionNonce) },
        )
        var ref: OriginMovedKit.Answer? = null
        for (route in routes) {
            val before = k.trace(s)
            val (r, cost) = k.measured { route.send() }
            val a = k.moved(r, s, route.name)
            if (ref == null) ref = a else assertEquals(ref, a, "${route.name}: the same answer, byte for byte, as ${routes[0].name}")
            assertEquals(OriginMovedKit.NOTHING, cost, "${route.name}: no proof check and no hashing")
            assertEquals(before, k.trace(s), "${route.name}: no audit row, no nonce kept or taken, no device, no session, no mail")
        }
        assertEquals(0L, OriginMovedSeam.addressLockedUntil(s, m.email), "nothing counted on the member's address")
        assertEquals(0L, OriginMovedSeam.approverLockedUntil(s, m.deviceId), "nothing counted on the approving device")
        assertEquals(0L, OriginMovedSeam.proofLockedUntil(s, who.device), "nothing counted on the session device's proofs")

        // What each moved try was sent over still carries the member's own right-origin request.
        val signIn = k.onDevice(c, m, canonical, nonce = loginNonce)
        assertEquals(200, signIn.status.value, "row 10 over the kept nonce: ${signIn.bodyAsText()}")
        val verified = k.kitVerify(c, m.email, kit, canonical, nonce = kitNonce)
        assertEquals(200, verified.status.value, "row 32 over the kept nonce: ${verified.bodyAsText()}")
        val picked = k.pickup(c, m.email, linkId, linkProof, m.authKey, canonical, nonce = pickupNonce)
        assertEquals(200, picked.status.value, "row 66 over the kept nonce: ${picked.bodyAsText()}")
        val proven = k.reauth(c, s, sessionStep, who.acct.keys!!, canonical, canonical, sessionNonce)
        assertFalse(k.gateRefused(proven), "row 28 over the kept nonce reaches the route: ${proven.status.value} ${proven.bodyAsText()}")
        val committed = k.kitCommit(c, m.email, kit, kitTicket, canonical)
        assertEquals(200, committed.status.value, "row 33 on the kept kit ticket: ${committed.bodyAsText()}")
        val upgraded = k.upgradeCommit(c, legacy, upgradeTicket, canonical, clock.now())
        assertEquals(200, upgraded.status.value, "row 96 on the kept upgrade ticket: ${upgraded.bodyAsText()}")
    }

    @Test
    fun everySessionRouteOnAPasswordProof_answersTheOldAddressAlike_andKeepsItsNonce() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val canonical = k.canonical(s)
        val op = k.who(s, "operator@example.org", role = "operator")
        val me = k.who(s, "member@example.org")
        val (otherDevice, _) = SigninKit.mintSession(s, me.acct.userId)
        val target = SigninKit.seedSigning(s, "target@example.org").userId
        val requestId = SigninKit.b64(SigninKit.random(16))
        // Two-step sign-in on, so rows 14, 16 and 31 reach their code checks, which come after the proof.
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", "JBSWY3DPEHPK3PXP", me.acct.userId) }
        s.limiter.clear()
        val policy = c.call(HttpMethod.Get, "/api/v1/admin/policy", null, op.token).bodyAsText()
        assertTrue(policy.startsWith("{"), policy)
        val ref = k.moved(k.login(c, "nobody@example.org", b32(), old), s, "a moved sign-in, the reference")

        for (step in OriginMovedSeam.reauthRoutes(op, me, target, otherDevice, requestId, policy)) {
            val n = k.challenge(c, s, step.who, k.purposeOf(step))
            val before = k.trace(s)
            val (r, cost) = k.measured { k.reauth(c, s, step, step.who.acct.keys!!, old, old, n) }
            assertEquals(ref, k.moved(r, s, step.name), "${step.name}: the same answer, byte for byte, as a moved sign-in")
            assertEquals(OriginMovedKit.NOTHING, cost, "${step.name}: no proof check and no hashing")
            assertEquals(before, k.trace(s), "${step.name}: no audit row, no nonce kept or taken, no device, no session, no mail")
            assertEquals(0L, OriginMovedSeam.proofLockedUntil(s, step.who.device), "${step.name}: nothing counted on the device's proofs")
            // The nonce was not taken: the right-origin proof over it reaches the route's own checks.
            val right = k.reauth(c, s, step, step.who.acct.keys!!, canonical, canonical, n)
            assertFalse(k.gateRefused(right), "${step.name} over the kept nonce reaches the route: ${right.status.value} ${right.bodyAsText()}")
        }
    }
}
