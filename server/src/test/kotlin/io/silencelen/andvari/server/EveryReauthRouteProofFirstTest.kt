package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.Caller
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Row 65 is in the server's list of † routes (the route table's `reauth`, which the default bucket, row 94's purposes
 * and every sweep read), and every route of that list, whatever it is, answers a request with no proof and a request
 * with a wrong proof before anything else, the same bytes as row 28. The list is read from the table, not written out
 * here, so a † route added later is swept too.
 */
class EveryReauthRouteProofFirstTest {
    private val k = LinkApproveKit

    @Test
    fun theApproval_isASessionReauthRoute_andRow94IssuesItsPurpose() = testApplication {
        assertEquals(65, WireRoute.DEVICE_LINK_APPROVE.row)
        assertEquals(Caller.SESSION_REAUTH, WireRoute.DEVICE_LINK_APPROVE.caller, "the approval takes a session and a fresh password proof")
        assertTrue(WireRoute.DEVICE_LINK_APPROVE.reauth)
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        // Row 94 issues a nonce for any link id in its canonical form (it looks nothing up), and none for another form.
        k.nonce(c, s, me.token, LinkApproveSpec.approvePurpose(k.id16()))
        for (odd in listOf("not-a-link", k.id16() + "A", k.id16().uppercase() + "x")) {
            s.limiter.clear()
            val r = c.call(HttpMethod.Post, LinkApproveSpec.CHALLENGE, "{\"purpose\":\"${LinkApproveSpec.approvePurpose(odd)}\"}", me.token)
            assertEquals(400, r.status.value, "row 94 for the id '$odd': ${r.bodyAsText()}")
            assertEquals("bad_purpose", r.errorCode())
        }
    }

    @Test
    fun everyReauthRoute_refusesAMissingOrAWrongProofFirst_row65Included() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val me = k.member(c, s, "e@example.com")
        val target = k.member(c, s, "target@example.com")
        // Two-step sign-in on, so row 16 reaches its proof (it says `totp_not_enrolled` first, by the spec).
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", "JBSWY3DPEHPK3PXP", me.userId) }
        val routes = WireRoute.entries.filter { it.reauth }
        assertTrue(routes.any { it.row == 65 }, "row 65 is in the † list: ${routes.map { it.row }}")
        val required = k.reference403Required(c, s, me)
        val failed = k.reference403Failed(c, s, me)
        SigninKit.fresh(s, deviceId = me.deviceId)
        val param = Regex("\\{([A-Za-z]+)}")
        for (r in routes) {
            val who = if (r.caller == Caller.OPERATOR_REAUTH) op else me
            val path = param.replace(r.path) { m ->
                when (m.groupValues[1]) {
                    "userId" -> target.userId
                    "linkId", "requestId" -> k.id16()
                    else -> uuid()
                }
            }
            val method = HttpMethod.parse(r.method)
            val name = "row ${r.row} ${r.method} ${r.path}"
            val (none, cost) = k.measured { SigninKit.answer(k.send(c, s, method, path, "{}", who.token, null)) }
            SigninKit.assertSameRefusal(required, none, "$name with no proof")
            assertEquals(0L, cost.verifies, "$name with no proof: nothing is verified")
            val purpose = LinkApproveSpec.reauthPurpose(r.method, path)
            val wrong = k.sign(k.strangerKeys(), purpose, s.config.canonicalOrigin, who.userId, k.nonce(c, s, who.token, purpose), "{}")
            SigninKit.fresh(s, deviceId = who.deviceId)
            SigninKit.assertSameRefusal(failed, SigninKit.answer(k.send(c, s, method, path, "{}", who.token, wrong)), "$name with a wrong proof")
            SigninKit.fresh(s, deviceId = who.deviceId)
        }
    }
}
