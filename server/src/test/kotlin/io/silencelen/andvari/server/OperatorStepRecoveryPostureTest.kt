package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The operator-recovery posture is refused for any account whose STORED GENESIS IS VERSION 2 (spec 03 section 3.1):
 * `400 operator_recovery_unavailable`, and no recovery copy is stored. The offline recovery tool anchors an account from
 * its genesis `kemKey`, which a version-2 genesis does not name, so no copy may ever be made for such an account.
 *
 * Registration takes only a version-3 genesis, so an account whose stored genesis is version 2 is the operator account
 * of an instance set up before version 3, or was it until a handover made it a member. Here:
 *
 * 1. A former operator after a handover (now a member; card 0 still names it) asking for the operator posture: refused.
 * 2. A member no card ever named, with a planted version-2 genesis (as a database from before version 3 could hold one):
 *    refused.
 * 3. The operator itself with a version-2 genesis: refused (the operator account never holds a copy).
 * 4. Control: a member with a version-3 genesis on the same instance takes the operator posture, and its copy is stored,
 *    so each refusal above is the stored genesis's, not the instance's.
 * 5. A sign-up with a version-2 genesis and the operator posture stores nothing: no account and no copy (the genesis is
 *    refused at registration before the posture is read, spec 03 section 14.3, steps 7 and 8).
 *
 * The instance offers operator recovery: a recovery key is configured and card 0 names it. Change an assertion only with
 * a written security review.
 */
class OperatorStepRecoveryPostureTest {

    /**
     * One test on a fresh server whose instance offers operator recovery; [body] gets the instance's own recovery
     * fingerprint (the one registration checks a copy against: over both parts of the recovery key).
     */
    private fun postureTest(body: suspend OperatorStepWorld.(fp: String) -> Unit) = testApplication {
        val recovery = TestKit.Identity()
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(TestKit.config(recoveryKey = recovery.curvePub), clock = clock)
        application { andvariModule(s) }
        OperatorStepWorld(s, clock, client).body(s.config.recoveryFingerprint)
    }

    /** `PUT /account/recovery` by [p] asking for the operator posture, with a well-formed copy for the fingerprint [fp]. */
    private suspend fun OperatorStepWorld.askOperatorRecovery(p: StepPerson, fp: String): HttpResponse {
        val e = Flow.escrow(p.me, fp)
        val body = """{"posture":"operator","escrow":{"sealed":"${e.sealed}","fingerprint":"$fp"},"currentAuthKey":"${p.me.authKey}",""" +
            """"accountState":{"sealedState":"AAAA","baseSeq":0}}"""
        return c.proved(HttpMethod.Put, "/api/v1/account/recovery", body, p.me.token, s = s)
    }

    private fun OperatorStepWorld.copies(userId: String): Long = s.db.read { it.count("SELECT COUNT(*) FROM escrow WHERE userId=?", userId) }

    private fun OperatorStepWorld.postureOf(p: StepPerson): String =
        s.db.read { db -> db.queryOne("SELECT recovery FROM users WHERE userId=?", p.me.userId) { it.getString(1) }!! }

    private fun OperatorStepWorld.roleOf(p: StepPerson): String =
        s.db.read { db -> db.queryOne("SELECT role FROM users WHERE userId=?", p.me.userId) { it.getString(1) }!! }

    private suspend fun OperatorStepWorld.assertRefusedTheOperatorPosture(p: StepPerson, fp: String, what: String) {
        val r = askOperatorRecovery(p, fp)
        assertEquals(400, r.status.value, "$what: ${r.bodyAsText()}")
        assertEquals("operator_recovery_unavailable", r.errorCode(), what)
        assertEquals(0L, copies(p.me.userId), "$what: no recovery copy is stored")
        assertEquals("private", postureOf(p), "$what: the posture stays private")
    }

    /**
     * PROVES: a former operator whose stored genesis is version 2, a member since a handover, is refused the operator
     * posture with `operator_recovery_unavailable`, and no copy is stored.
     * RED TODAY: yes. The posture rule reads only the role, so a former operator's request is taken (200, a copy stored).
     */
    @Test fun aFormerOperatorWithAVersion2GenesisIsRefusedTheOperatorPosture_afterAHandover() = postureTest { fp ->
        val op = operator()
        val bob = member("bob@example.com")
        storeGenesis(op, v2Genesis(op))
        val handover = putCard(op, 1, bob)
        assertEquals(200, handover.status.value, "card 1 hands the instance over to bob: ${handover.bodyAsText()}")
        assertEquals("member", roleOf(op), "the handover made the former operator a member")
        assertRefusedTheOperatorPosture(op, fp, "a former operator whose stored genesis is version 2")
    }

    /**
     * PROVES: a member no card ever named, with a planted version-2 genesis, is refused the operator posture, and no copy
     * is stored.
     * RED TODAY: yes. The request is taken (200, a copy stored).
     */
    @Test fun anAccountNoCardNamesWithAVersion2GenesisIsRefusedTheOperatorPosture() = postureTest { fp ->
        operator()
        val carol = member("carol@example.com")
        storeGenesis(carol, v2Genesis(carol))
        assertRefusedTheOperatorPosture(carol, fp, "a member whose stored genesis is version 2")
    }

    /**
     * PROVES: the operator with a version-2 genesis is refused the operator posture, and no copy is stored.
     * RED TODAY: no. Green at base, guard: the operator account is refused today by its role; it must stay refused.
     */
    @Test fun theOperatorWithAVersion2GenesisIsRefusedTheOperatorPosture_guard() = postureTest { fp ->
        val op = operator()
        storeGenesis(op, v2Genesis(op))
        assertRefusedTheOperatorPosture(op, fp, "the operator, version-2 genesis")
    }

    /**
     * PROVES: a member with a version-3 genesis takes the operator posture on this instance (200), and its copy is stored.
     * RED TODAY: no. Control.
     */
    @Test fun aMemberWithAVersion3GenesisTakesTheOperatorPosture_control() = postureTest { fp ->
        operator()
        val dave = member("dave@example.com")
        val r = askOperatorRecovery(dave, fp)
        assertEquals(200, r.status.value, "a member with a version-3 genesis: ${r.bodyAsText()}")
        assertEquals(1L, copies(dave.me.userId), "its copy is stored")
        assertEquals("operator", postureOf(dave))
    }

    /**
     * PROVES: a sign-up whose genesis is version 2, asking for the operator posture with a well-formed copy, is refused at
     * the genesis (`400 bad_genesis`, the check before the posture) and stores nothing: no account, no copy.
     * RED TODAY: no. Green at base, guard.
     */
    @Test fun aSignUpWithAVersion2GenesisAndTheOperatorPostureStoresNothing_guard() = postureTest { fp ->
        operator()
        val erin = StepPerson("erin@example.com")
        val body = erin.me.register(s, Flow.enrolAuth(s), posture = "operator", escrow = Flow.escrow(erin.me, fp))
        val v3 = erin.me.genesis(instanceId)
        assertTrue(body.contains(v3), "the sign-up body carries the account's version-3 genesis, which this test swaps")
        val r = c.call(HttpMethod.Post, "/api/v1/auth/register", body.replace(v3, v2Genesis(erin)))
        assertEquals(400, r.status.value, "a sign-up with a version-2 genesis: ${r.bodyAsText()}")
        assertEquals("bad_genesis", r.errorCode(), "refused at the genesis, before the posture")
        assertEquals(0L, s.db.read { it.count("SELECT COUNT(*) FROM users WHERE userId=?", erin.me.userId) }, "no account is made")
        assertEquals(0L, copies(erin.me.userId), "no recovery copy is stored")
    }
}
