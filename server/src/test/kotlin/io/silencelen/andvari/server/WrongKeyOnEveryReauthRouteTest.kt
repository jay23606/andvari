package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every † route of spec 03 on accounts whose verifier is in the SIGNING form: a proof made with a wrong key, over the
 * right purpose, subject, nonce and body, is refused `403 reauth_failed` and changes nothing; the same request signed
 * with the account's own key then passes the proof gate. So the signature itself is what refuses, not the form of the
 * stored verifier. One account is born in the signing form at register, the others are moved to it first.
 */
class WrongKeyOnEveryReauthRouteTest {
    @Test
    fun everyReauthRoute_refusesAWrongKeysSignature_onASigningFormAccount() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        // The operator registers through the setup link, so its verifier is born in the signing form.
        val born = Flow.finishSetup(c, s)
        assertEquals(ProofKit.verifierOf(born.authKey), SigninKit.verifierOf(s, born.userId))
        val meAcct = SigninKit.seedSigning(s, "member@example.org")
        val target = SigninKit.seedSigning(s, "target@example.org").userId
        val op = ReauthRoutes.who(s, born.userId)
        val me = ReauthRoutes.who(s, meAcct.userId)
        val meOther = ReauthRoutes.who(s, meAcct.userId).device
        val targetDevice = ReauthRoutes.who(s, target).device
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", "JBSWY3DPEHPK3PXP", meAcct.userId) }
        SigninKit.fresh(s, deviceId = op.device)
        val policy = c.call(HttpMethod.Get, "/api/v1/admin/policy", null, op.token).bodyAsText()
        assertTrue(policy.startsWith("{"), policy)
        val rightKey = mapOf(op.userId to ProofKit.keysOf(born.authKey).privateKey, me.userId to meAcct.keys!!.secret)
        val ids = listOf(born.userId, meAcct.userId, target)
        val steps = ReauthRoutes.steps(op, me, meAcct.email, meOther, target, targetDevice, policy)
        assertEquals(17, steps.size)
        ReauthRoutes.assertTheWholeReauthSet(steps.map { it.method.value to it.path })
        for (step in steps) {
            assertTrue(SigninKit.verifierOf(s, step.who.userId).startsWith(SigninSpec.VERIFIER_PREFIX), "${step.name}: a signing-form account")
            val before = ReauthRoutes.state(s, ids)
            val wrong = ReauthRoutes.signed(c, s, step, SigninKit.newKeys().secret)
            val text = wrong.bodyAsText()
            assertEquals(403, wrong.status.value, "${step.name} signed by a wrong key: $text")
            assertEquals("reauth_failed", wrong.errorCode(), "${step.name} signed by a wrong key: $text")
            assertEquals(before, ReauthRoutes.state(s, ids), "${step.name}: a wrong key changes nothing")
            val right = ReauthRoutes.signed(c, s, step, rightKey.getValue(step.who.userId))
            val rightText = right.bodyAsText()
            val gateRefused = right.status.value == 401 || right.status.value == 429 ||
                listOf("\"reauth_failed\"", "\"reauth_required\"").any { it in rightText }
            assertTrue(!gateRefused, "${step.name} signed by the account's own key passes the proof: ${right.status.value} $rightText")
        }
    }
}
