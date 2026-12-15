package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * With the right proof the approval is exactly today's (spec 03 §16.6): `200 ok`; the link `approved` with the body's
 * `outer`, `inner` and `approveMac`, the time and the approving device; one approval record; the new device's poll
 * sees the approval and its pickup with the password gets in. Only the device that created the link approves it, a
 * right proof or not. And as on every † route, a verified proof's nonce is spent whatever the route answers after it:
 * a right proof answered `409 link_state` cannot be sent again once the link is revealed.
 */
class ApproveRightProofUnchangedTest {
    private val k = LinkApproveKit

    @Test
    fun theRightProof_approvesExactlyAsBefore() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        val link = k.link(c, s, clock, me.token)
        val audit = k.audit(s, me.userId)
        val trace = k.trace(s, me.userId)
        val (r, cost) = k.measured { k.approve(c, s, me, link) }
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, text)
        assertEquals("ok", text)
        assertTrue(r.headers["Content-Type"]?.startsWith("text/plain") == true, "the plain-text ok: ${r.headers["Content-Type"]}")
        assertNull(r.headers["Retry-After"])
        assertEquals(1L, cost.verifies, "one verify"); assertEquals(0L, cost.argon2, "no hashing")
        val row = k.linkRow(s, link.id)!!
        assertEquals("approved", row.state)
        assertEquals("QUFBQUFB", row.outer); assertEquals("SU5ORVJJ", row.inner)
        assertEquals(Regex("\"approveMac\":\"([^\"]+)\"").find(link.body)!!.groupValues[1], row.approveMac)
        assertEquals(clock.now(), row.approvedAt)
        assertEquals(me.deviceId, row.approvedBy)
        assertEquals(mapOf(LinkApproveSeam.APPROVE_AUDIT to 1L), k.auditDelta(audit, k.audit(s, me.userId)), "one approval record and nothing else")
        assertEquals(trace, k.trace(s, me.userId), "the approval itself makes no device, session or mail")
        assertEquals(0L, LinkApproveSeam.proofLockedUntil(s, me.deviceId))
        assertTrue(k.sessionLives(c, s, me))
        s.limiter.clear()
        val poll = c.call(HttpMethod.Post, "${LinkApproveSpec.linkPath(link.id)}/poll", "{\"proof\":\"${link.linkProof}\"}").bodyAsText()
        assertTrue("\"state\":\"approved\"" in poll && "\"outer\":\"QUFBQUFB\"" in poll && "\"approveMac\":\"${row.approveMac}\"" in poll, poll)
        val pk = k.pickUp(c, s, me, link)
        assertEquals(200, pk.status.value, pk.bodyAsText())
        assertTrue("\"inner\":\"SU5ORVJJ\"" in pk.bodyAsText())
    }

    @Test
    fun aRightProofAnsweredForTheLinksState_isSpent_andCannotApproveLater() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        // A link only claimed: the right proof reaches the route, which answers for the state.
        val link = k.link(c, s, clock, me.token, reveal = false)
        val n = k.nonce(c, s, me.token, link.purpose)
        val proof = k.sign(k.keysOf(me), link.purpose, s.config.canonicalOrigin, me.userId, n, link.body)
        val early = k.approveWith(c, s, link, me.token, proof)
        assertEquals(409, early.status.value, early.bodyAsText()); assertEquals("link_state", early.errorCode())
        // The new device reveals; the same request, sent again, is a used proof.
        s.limiter.clear()
        assertEquals(200, c.call(HttpMethod.Post, "${LinkApproveSpec.linkPath(link.id)}/reveal", "{\"nonceN\":\"${k.b32()}\",\"proof\":\"${link.linkProof}\"}").status.value)
        SigninKit.fresh(s, deviceId = me.deviceId)
        val replay = k.approveWith(c, s, link, me.token, proof)
        assertEquals(403, replay.status.value, replay.bodyAsText()); assertEquals("reauth_failed", replay.errorCode())
        assertEquals("revealed", k.linkRow(s, link.id)?.state, "a replayed proof approves nothing")
        // A fresh right proof does.
        SigninKit.fresh(s, deviceId = me.deviceId)
        assertEquals(200, k.approve(c, s, me, link).status.value)
        assertEquals("approved", k.linkRow(s, link.id)?.state)
        // And that one, sent again, is a used proof too.
        SigninKit.fresh(s, deviceId = me.deviceId)
        assertEquals("reauth_failed", k.approveWith(c, s, link, me.token, k.sign(k.keysOf(me), link.purpose, s.config.canonicalOrigin, me.userId, n, link.body)).errorCode())
    }

    @Test
    fun aRightProofOfAnotherDeviceOrAccount_stillSeesNoSuchLink() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        val other = k.member(c, s, "b@example.com")
        val (_, secondToken) = SigninKit.mintSession(s, me.userId)
        val link = k.link(c, s, clock, me.token)
        // This account's other device, with its own right proof (its own nonce, the account's key).
        val mine = k.sign(k.keysOf(me), link.purpose, s.config.canonicalOrigin, me.userId, k.nonce(c, s, secondToken, link.purpose), link.body)
        val second = k.approveWith(c, s, link, secondToken, mine)
        assertEquals(404, second.status.value, second.bodyAsText()); assertEquals("link_unknown", second.errorCode())
        // Another account, with its own right proof.
        val theirs = k.sign(k.keysOf(other), link.purpose, s.config.canonicalOrigin, other.userId, k.nonce(c, s, other.token, link.purpose), link.body)
        val foreign = k.approveWith(c, s, link, other.token, theirs)
        assertEquals(404, foreign.status.value, foreign.bodyAsText()); assertEquals("link_unknown", foreign.errorCode())
        assertEquals("revealed", k.linkRow(s, link.id)?.state, "neither approved it")
        assertEquals(0L, k.audit(s, me.userId)[LinkApproveSeam.APPROVE_AUDIT] ?: 0L)
        // The creating device still approves it.
        assertEquals(200, k.approve(c, s, me, link).status.value)
        assertEquals(me.deviceId, k.linkRow(s, link.id)?.approvedBy)
    }
}
