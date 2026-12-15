package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.KeyPairBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The device-link approval (row 65) is a † route: it takes a fresh password proof on the approving session, made over
 * a row-94 nonce for `reauth|POST|/api/v1/device-links/<linkId>/approve` and the exact body.
 *
 * With no proof it is `403 reauth_required`, with any wrong proof `403 reauth_failed`, each byte for byte what row 28
 * answers. Either way nothing is approved: the link stays `revealed` with nothing stored on it, no device, session,
 * mail or approval record appears, the approving session stays alive, and the same link is then approved by a right
 * proof. A missing proof costs no verify and writes no row; a refused proof writes the one row every † route writes.
 */
class ApproveNeedsProofTest {
    private val k = LinkApproveKit

    private class Bed(val c: HttpClient, val s: Services, val clock: MutableClock, val me: Me, val other: Me)

    private suspend fun bed(c: HttpClient, s: Services, clock: MutableClock): Bed {
        Flow.finishSetup(c, s)
        return Bed(c, s, clock, k.member(c, s, "e@example.com"), k.member(c, s, "b@example.com"))
    }

    /** The link and the account exactly as they were before a refused approval, the session still alive. */
    private suspend fun assertNothingApproved(b: Bed, link: LinkApproveKit.Link, trace: LinkApproveKit.Trace, what: String) {
        val row = k.linkRow(b.s, link.id)
        assertEquals("revealed", row?.state, "$what: the link stays revealed")
        assertNull(row?.outer, "$what: no sealed offer stored"); assertNull(row?.inner, "$what: no bundle stored")
        assertNull(row?.approveMac, "$what: no approval stored"); assertNull(row?.approvedAt, what); assertNull(row?.approvedBy, what)
        assertEquals(trace, k.trace(b.s, b.me.userId), "$what: no device, session or mail, and the link row is the same one")
        assertTrue(k.sessionLives(b.c, b.s, b.me), "$what: the approving session is not ended")
        assertEquals("revealed", k.viewState(b.c, b.s, link, b.me.token), "$what: the approver still sees the link pending")
    }

    @Test
    fun anApprovalWithNoProof_isReauthRequired_asOnEveryReauthRoute_andChangesNothing() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val b = bed(client, s, clock)
        val me = b.me
        val link = k.link(b.c, s, clock, me.token)
        val required = k.reference403Required(b.c, s, me)
        val trace = k.trace(s, me.userId)
        val audit = k.audit(s, me.userId)
        for ((what, body) in listOf<Pair<String, String?>>(
            "the approval body" to link.body,
            "an empty object" to "{}",
            "no body at all" to null,
        )) {
            val (r, cost) = k.measured { SigninKit.answer(k.approveWith(b.c, s, link, me.token, proof = null, body = body)) }
            SigninKit.assertSameRefusal(required, r, "no proof, $what")
            assertEquals(0L, cost.verifies, "no proof, $what: nothing is verified")
            assertEquals(0L, cost.argon2, "no proof, $what: nothing is hashed")
            assertEquals(0L, LinkApproveSeam.proofLockedUntil(s, me.deviceId), "no proof, $what: nothing is counted")
            assertEquals(emptyMap(), k.auditDelta(audit, k.audit(s, me.userId)), "no proof, $what: no audit row")
            assertNothingApproved(b, link, trace, "no proof, $what")
        }
        // The same link, the right proof: approved.
        val ok = k.approve(b.c, s, me, link)
        assertEquals(200, ok.status.value, ok.bodyAsText())
        assertEquals("approved", k.linkRow(s, link.id)?.state)
    }

    @Test
    fun everyWrongProof_isReauthFailed_asOnEveryReauthRoute_andChangesNothing() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val b = bed(client, s, clock)
        val me = b.me
        val c = b.c
        val origin = s.config.canonicalOrigin
        val link = k.link(c, s, clock, me.token)
        val p = link.purpose
        val body = link.body
        val elsewhere = k.id16()
        val (_, secondToken) = SigninKit.mintSession(s, me.userId)
        val failed = k.reference403Failed(c, s, me)
        SigninKit.fresh(s, deviceId = me.deviceId)
        val trace = k.trace(s, me.userId)
        val mine: KeyPairBytes = k.keysOf(me)
        val theirs: KeyPairBytes = k.keysOf(b.other)
        val oldKeyBody = "{\"currentAuthKey\":\"${me.authKey}\"," + body.removePrefix("{")

        /** One wrong try: the proof [make] builds over a fresh nonce of the approving session for this link, unless it takes its own. */
        class Wrong(val name: String, val sent: String = body, val sends: Int = 1, val make: suspend () -> String)
        suspend fun n(token: String = me.token, purpose: String = p) = k.nonce(c, s, token, purpose)
        val wrongs = listOf(
            // The key.
            Wrong("a key of no account") { k.sign(k.strangerKeys(), p, origin, me.userId, n(), body) },
            Wrong("the account's identity key") { k.sign(me.identity.sign, p, origin, me.userId, n(), body) },
            Wrong("another account's key, naming this account") { k.sign(theirs, p, origin, me.userId, n(), body) },
            Wrong("another account's key and subject") { k.sign(theirs, p, origin, b.other.userId, n(), body) },
            Wrong("another account's whole proof, its own nonce for this link") { k.sign(theirs, p, origin, b.other.userId, n(b.other.token), body) },
            // The subject.
            Wrong("this key, another account as subject") { k.sign(mine, p, origin, b.other.userId, n(), body) },
            Wrong("this key, the address as subject") { k.sign(mine, p, origin, me.email, n(), body) },
            Wrong("this key, the userId in upper case") { k.sign(mine, p, origin, me.userId.uppercase(), n(), body) },
            // The purpose.
            Wrong("the purpose of row 28") { k.sign(mine, LinkApproveSpec.REQUIRE_LINK_PURPOSE, origin, me.userId, n(), body) },
            Wrong("the pickup's purpose for this link") { k.sign(mine, "device-link-pickup|${link.id}", origin, me.userId, n(), body) },
            Wrong("the sign-in purpose") { k.sign(mine, "login", origin, me.userId, n(), body) },
            Wrong("another method") { k.sign(mine, LinkApproveSpec.reauthPurpose("PUT", link.path), origin, me.userId, n(), body) },
            Wrong("the path without /api/v1") { k.sign(mine, LinkApproveSpec.reauthPurpose("POST", link.path.removePrefix("/api/v1")), origin, me.userId, n(), body) },
            Wrong("a trailing slash") { k.sign(mine, "$p/", origin, me.userId, n(), body) },
            Wrong("the template itself") { k.sign(mine, LinkApproveSpec.approvePurpose("{linkId}"), origin, me.userId, n(), body) },
            // The link the proof names.
            Wrong("a proof over another link, on this link's nonce") { k.sign(mine, LinkApproveSpec.approvePurpose(elsewhere), origin, me.userId, n(), body) },
            Wrong("another link's nonce and proof") {
                val other = LinkApproveSpec.approvePurpose(elsewhere)
                k.sign(mine, other, origin, me.userId, n(purpose = other), body)
            },
            Wrong("another link's nonce, a proof over this link") { k.sign(mine, p, origin, me.userId, n(purpose = LinkApproveSpec.approvePurpose(elsewhere)), body) },
            Wrong("a nonce of row 28") { k.sign(mine, p, origin, me.userId, n(purpose = LinkApproveSpec.REQUIRE_LINK_PURPOSE), body) },
            // The origin.
            Wrong("another origin") { k.sign(mine, p, "https://vault.example.org", me.userId, n(), body) },
            Wrong("the origin with a trailing slash") { k.sign(mine, p, "$origin/", me.userId, n(), body) },
            // The body.
            Wrong("a proof over another approval body") { k.sign(mine, p, origin, me.userId, n(), LinkApproveSeam.approveBody("QUFBQUFB", "SU5ORVJJ", k.b32())) },
            Wrong("a proof over no body") { k.sign(mine, p, origin, me.userId, n(), null) },
            Wrong("a valid proof beside a body that still names currentAuthKey", sent = oldKeyBody) { k.sign(mine, p, origin, me.userId, n(), oldKeyBody) },
            // The session's device.
            Wrong("a nonce of this account's other device") { k.sign(mine, p, origin, me.userId, n(secondToken), body) },
            // The nonce's life.
            Wrong("a nonce never issued") { k.sign(mine, p, origin, me.userId, TestKit.crypto.randomBytes(32), body) },
            Wrong("a nonce past its 120 seconds") {
                val old = n()
                clock.advance(LinkApproveSpec.NONCE_LIFE_MS)
                k.sign(mine, p, origin, me.userId, old, body)
            },
            Wrong("a nonce a refused try already spent", sends = 2) {
                val spent = n()
                SigninKit.fresh(s, deviceId = me.deviceId)
                val first = k.approveWith(c, s, link, me.token, k.sign(k.strangerKeys(), p, origin, me.userId, spent, body))
                assertEquals(403, first.status.value)
                k.sign(mine, p, origin, me.userId, spent, body)
            },
            // Not a proof at all.
            Wrong("a header that is no proof") { "AAAA.BBBB" },
        )
        for (w in wrongs) {
            val before = k.audit(s, me.userId)
            val proof = w.make()
            SigninKit.fresh(s, deviceId = me.deviceId)
            val (r, cost) = k.measured { SigninKit.answer(k.approveWith(c, s, link, me.token, proof, body = w.sent)) }
            SigninKit.assertSameRefusal(failed, r, w.name)
            assertEquals(0L, cost.argon2, "${w.name}: nothing is hashed")
            assertTrue(cost.verifies <= 1L, "${w.name}: at most one verify, as every proof (${cost.verifies})")
            assertEquals(
                mapOf(LinkApproveSeam.APPROVE_PROOF_FAIL_AUDIT to w.sends.toLong()), k.auditDelta(before, k.audit(s, me.userId)),
                "${w.name}: the one row of a refused proof, and no approval record",
            )
            assertNothingApproved(b, link, trace, w.name)
        }
        assertEquals(0L, k.audit(s, me.userId)[LinkApproveSeam.APPROVE_AUDIT] ?: 0L, "no approval was ever recorded")
        // The second device's session lives on too, and the link is still approved by the right proof.
        assertTrue(k.sessionLives(c, s, me, secondToken), "the account's other session")
        SigninKit.fresh(s, deviceId = me.deviceId)
        val ok = k.approve(c, s, me, link)
        assertEquals(200, ok.status.value, ok.bodyAsText())
        assertEquals("approved", k.linkRow(s, link.id)?.state)
        assertEquals(me.deviceId, k.linkRow(s, link.id)?.approvedBy)
    }
}

