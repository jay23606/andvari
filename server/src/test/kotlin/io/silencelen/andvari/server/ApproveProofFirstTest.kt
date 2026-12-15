package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The approval's proof is checked FIRST, right after the session, as on every other † route (spec 03 §0.1: "before the
 * body's shape and before anything stored about the request's targets is looked up"; the device revoke, row 27, looks
 * its target up only after the proof). So a request with no proof, or a wrong one, learns nothing about the link it
 * names: a link id that was never made, an expired link, another account's link, a link of this account's other device,
 * a link not yet revealed or already approved, an id not in its canonical form, and the caller's own approvable link
 * all get the same `403 reauth_required` (no proof) or `403 reauth_failed` (a wrong proof), byte for byte row 28's.
 * Only a right proof reaches the link's own checks, which answer as they do today.
 */
class ApproveProofFirstTest {
    private val k = LinkApproveKit

    @Test
    fun noLinkAnswerWithoutTheRightProof_whateverTheLinkIs() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        val other = k.member(c, s, "b@example.com")
        val (_, secondToken) = SigninKit.mintSession(s, me.userId)
        val required = k.reference403Required(c, s, me)
        val failed = k.reference403Failed(c, s, me)
        SigninKit.fresh(s, deviceId = me.deviceId)

        /**
         * One subject: [link] (made by [setUp] just before, since an account holds one live link at a time), sent with no
         * proof, then with a wrong one, then with the right one, which must give [afterProof] (status, error code; null
         * code: the route's success).
         */
        suspend fun check(name: String, afterProof: Pair<Int, String?>, setUp: suspend () -> LinkApproveKit.Link) {
            val link = setUp()
            val before = k.linkRow(s, link.id)
            val none = k.measured { SigninKit.answer(k.approveWith(c, s, link, me.token, proof = null)) }
            SigninKit.assertSameRefusal(required, none.first, "$name, no proof")
            assertEquals(0L, none.second.verifies, "$name, no proof: nothing is verified")
            assertEquals(0L, LinkApproveSeam.proofLockedUntil(s, me.deviceId), "$name, no proof: nothing is counted")
            // A wrong proof over a real nonce. A purpose row 94 does not issue (an id not in its canonical form) takes a
            // nonce of a canonical link's purpose: it is a wrong proof either way.
            val purpose = if (link.id.length == 22) link.purpose else LinkApproveSpec.approvePurpose(k.id16())
            val wrong = k.wrongProof(c, s, me, purpose, link.body)
            val bad = SigninKit.answer(k.approveWith(c, s, link, me.token, wrong))
            SigninKit.assertSameRefusal(failed, bad, "$name, a wrong proof")
            SigninKit.fresh(s, deviceId = me.deviceId)
            assertEquals(before, k.linkRow(s, link.id), "$name: the refused tries changed nothing on the link")
            if (link.id.length != 22) return
            val right = k.approve(c, s, me, link)
            val text = right.bodyAsText()
            assertEquals(afterProof.first, right.status.value, "$name, the right proof: $text")
            afterProof.second?.let { assertTrue("\"$it\"" in text, "$name, the right proof: $text") }
            SigninKit.fresh(s, deviceId = me.deviceId)
        }

        check("a link id that was never made", 404 to "link_unknown") { LinkApproveKit.Link(k.id16(), k.b32(), LinkApproveSeam.approveBody("QUFBQUFB", "SU5ORVJJ", k.b32())) }
        check("an id not in its canonical form", 404 to "link_unknown") { LinkApproveKit.Link("not-a-link", k.b32(), LinkApproveSeam.approveBody("QUFBQUFB", "SU5ORVJJ", k.b32())) }
        check("another account's revealed link", 404 to "link_unknown") { k.link(c, s, clock, other.token) }
        check("this account's link, made by its other device", 404 to "link_unknown") { k.link(c, s, clock, secondToken) }
        check("a link only claimed", 409 to "link_state") { k.link(c, s, clock, me.token, reveal = false) }
        check("a link already approved", 409 to "link_state") {
            k.link(c, s, clock, me.token).also { l ->
                assertEquals(200, k.approve(c, s, me, l).status.value)
                SigninKit.fresh(s, deviceId = me.deviceId)
            }
        }
        check("an expired link", 410 to "link_expired") {
            k.link(c, s, clock, me.token).also { clock.advance(LinkApproveSpec.LINK_STATE_MS + 1_000) }
        }
        check("this account's own revealed link", 200 to null) { k.link(c, s, clock, me.token) }
    }
}
