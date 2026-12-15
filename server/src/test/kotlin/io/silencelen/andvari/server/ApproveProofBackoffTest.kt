package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A refused approval proof counts exactly as a refused proof on any other † route: on the proofs' back-off of the
 * session's device (spec 03 §0.1, §8), with the sign-in's curve, shared by every † route of that device, refused while
 * it holds with `429 rate_limited` and its real wait, cleared by a right proof. Not more (no counter of its own, no
 * other account's or the address's counter), not less (no free tries for the approval). A request with no proof is
 * counted nowhere. The sign-in's back-off on the address, which guards the link's pickup, is never touched.
 */
class ApproveProofBackoffTest {
    private val k = LinkApproveKit

    private enum class Kind { NONE, WRONG, RIGHT }

    /** One request of [kind] on [route] for [me]; [link] null: row 28. Only the rate buckets are emptied first. */
    private suspend fun step(c: HttpClient, s: Services, me: Me, link: LinkApproveKit.Link?, kind: Kind): SigninKit.Answer {
        val purpose = link?.purpose ?: LinkApproveSpec.REQUIRE_LINK_PURPOSE
        val path = link?.path ?: LinkApproveSpec.REQUIRE_LINK
        val method = if (link == null) HttpMethod.Put else HttpMethod.Post
        val body = link?.body ?: LinkApproveSpec.REQUIRE_LINK_BODY
        val proof = when (kind) {
            Kind.NONE -> null
            Kind.WRONG -> k.wrongProof(c, s, me, purpose, body)
            Kind.RIGHT -> k.sign(k.keysOf(me), purpose, s.config.canonicalOrigin, me.userId, k.nonce(c, s, me.token, purpose), body)
        }
        return SigninKit.answer(k.send(c, s, method, path, body, me.token, proof))
    }

    private fun code(a: SigninKit.Answer): String? = Regex("\"error\":\"([a-z_]+)\"").find(a.body)?.groupValues?.get(1)

    @Test
    fun theApprovalsWalk_isRow28sWalk_stepForStep() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val a = k.member(c, s, "a@example.com")
        val b = k.member(c, s, "b@example.com")
        val link = k.link(c, s, clock, a.token)
        // The clock stands still, so each lock's wait is exact; at the end it moves past the first lock.
        val walk = listOf(Kind.NONE, Kind.WRONG, Kind.WRONG, Kind.NONE, Kind.WRONG, Kind.WRONG, Kind.WRONG, Kind.WRONG, Kind.NONE, Kind.RIGHT, Kind.WRONG)
        val seen = ArrayList<String>()
        fun audits(me: Me, failType: String): Triple<Long, Long, Long> {
            val m = k.audit(s, me.userId)
            return Triple(m[failType] ?: 0L, m[LinkApproveSeam.PROOF_WAIT_AUDIT] ?: 0L, m.values.sum())
        }
        suspend fun both(i: String, kind: Kind) {
            val a0 = audits(a, LinkApproveSeam.APPROVE_PROOF_FAIL_AUDIT)
            val (ra, ca) = k.measured { step(c, s, a, link, kind) }
            val a1 = audits(a, LinkApproveSeam.APPROVE_PROOF_FAIL_AUDIT)
            val b0 = audits(b, "reauth_fail")
            val (rb, cb) = k.measured { step(c, s, b, null, kind) }
            val b1 = audits(b, "reauth_fail")
            val what = "step $i ($kind): approval ${ra.status} ${ra.body}, row 28 ${rb.status} ${rb.body}"
            seen += what
            assertEquals(rb.status, ra.status, what)
            assertEquals(code(rb), code(ra), what)
            assertEquals(rb.retryAfter, ra.retryAfter, "$what: the wait named")
            assertEquals(cb, ca, "$what: the cost")
            assertEquals(b1.first - b0.first, a1.first - a0.first, "$what: refused-proof rows")
            assertEquals(b1.second - b0.second, a1.second - a0.second, "$what: wait rows")
            assertEquals(b1.third - b0.third, a1.third - a0.third, "$what: all rows")
            assertEquals(
                LinkApproveSeam.proofLockedUntil(s, b.deviceId), LinkApproveSeam.proofLockedUntil(s, a.deviceId),
                "$what: the device's lock",
            )
        }
        walk.forEachIndexed { i, kind ->
            both("$i", kind)
            if (kind != Kind.RIGHT) assertEquals("revealed", k.linkRow(s, link.id)?.state, "step $i: nothing approved")
        }
        // The walk did lock: the right proof at step 9 was refused for the wait, not let through.
        assertTrue(seen[9].contains(" 429 "), seen.joinToString("\n"))
        clock.advance(LinkApproveSpec.NONCE_LIFE_MS / 60)
        both("after the wait", Kind.RIGHT)
        assertEquals("approved", k.linkRow(s, link.id)?.state, seen.joinToString("\n"))
    }

    @Test
    fun oneCounterPerDevice_sharedWithEveryReauthRoute() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        val link = k.link(c, s, clock, me.token)
        // Three wrong proofs on row 28 and two on the approval: the device's five.
        repeat(3) { assertEquals(403, step(c, s, me, null, Kind.WRONG).status) }
        repeat(2) { assertEquals(403, step(c, s, me, link, Kind.WRONG).status, "approval wrong proof ${it + 1}") }
        assertTrue(LinkApproveSeam.proofLockedUntil(s, me.deviceId) > clock.now(), "five wrong proofs on the device lock its proofs")
        // Locked for both routes, the right proof included.
        val approval = step(c, s, me, link, Kind.RIGHT)
        assertEquals(429, approval.status, approval.body); assertEquals("1", approval.retryAfter)
        assertEquals(429, step(c, s, me, null, Kind.RIGHT).status)
        assertEquals("revealed", k.linkRow(s, link.id)?.state)
        // Past the wait: four wrong approval proofs, then the right one clears the counter as on any † route.
        clock.advance(1_001)
        SigninKit.fresh(s, deviceId = me.deviceId)
        repeat(4) { assertEquals(403, step(c, s, me, link, Kind.WRONG).status) }
        val ok = step(c, s, me, link, Kind.RIGHT)
        assertEquals(200, ok.status, ok.body)
        assertEquals(0L, LinkApproveSeam.proofLockedUntil(s, me.deviceId), "a right approval proof clears the device's counter")
        repeat(LinkApproveSpec.FREE_WRONG_PROOFS) { assertEquals(403, step(c, s, me, null, Kind.WRONG).status, "row 28 wrong proof ${it + 1} after the clear") }
        assertEquals(429, step(c, s, me, null, Kind.WRONG).status)
    }

    @Test
    fun aMissingProof_isCountedNowhere() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        val link = k.link(c, s, clock, me.token)
        val audit = k.audit(s, me.userId)
        repeat(30) {
            val (r, cost) = k.measured { step(c, s, me, link, Kind.NONE) }
            assertEquals(403, r.status, r.body); assertEquals("reauth_required", code(r))
            assertEquals(0L, cost.verifies)
        }
        assertEquals(0L, LinkApproveSeam.proofLockedUntil(s, me.deviceId), "thirty requests with no proof lock nothing")
        assertEquals(emptyMap(), k.auditDelta(audit, k.audit(s, me.userId)), "and write no row")
        // The device still has all its tries: exactly five wrong proofs are checked before the lock.
        repeat(LinkApproveSpec.FREE_WRONG_PROOFS) { assertEquals(403, step(c, s, me, link, Kind.WRONG).status, "wrong proof ${it + 1}") }
        assertEquals(429, step(c, s, me, link, Kind.WRONG).status)
    }

    @Test
    fun refusedApprovals_neverTouchTheAddressOrTheCodes_andThePickupGoesThrough() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        val link = k.link(c, s, clock, me.token)
        repeat(10) { step(c, s, me, link, Kind.NONE) }
        repeat(LinkApproveSpec.FREE_WRONG_PROOFS) { step(c, s, me, link, Kind.WRONG) }
        repeat(5) { assertEquals(429, step(c, s, me, link, Kind.WRONG).status) }
        assertEquals(0L, LinkApproveSeam.addressLockedUntil(s, me.email), "the sign-in's back-off on the address is not armed")
        assertEquals(0L, LinkApproveSeam.codeLockedUntil(s, me.deviceId), "nor the codes' back-off")
        // Past the proofs' wait the right proof approves, and the new device picks up at once with the password.
        clock.advance(1_001)
        val ok = step(c, s, me, link, Kind.RIGHT)
        assertEquals(200, ok.status, ok.body)
        val pk = k.pickUp(c, s, me, link)
        assertEquals(200, pk.status.value, pk.bodyAsText())
        assertTrue("\"inner\":\"SU5ORVJJ\"" in pk.bodyAsText())
    }
}
