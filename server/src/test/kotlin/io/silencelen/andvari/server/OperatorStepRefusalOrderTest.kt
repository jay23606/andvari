package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The order of the step route's refusals (spec 01 section 5.7.4, spec 03 section 3): a web session first
 * (`403 operator_web_refused`); then an account no card of the chain names as operator (`403 not_operator`, before the
 * body is read); then a stored step or a version-3 genesis (`409 step_taken`, before the step is parsed); then a bad step
 * (`400 bad_step`). So:
 *
 * 1. An account no card names as operator that sends a malformed step is refused `403 not_operator`, never `bad_step`:
 *    it learns nothing of a check it is not entitled to. Whether its stored genesis is version 3 or version 2.
 * 2. The operator whose step is stored and that sends a malformed second step is refused `409 step_taken`, never
 *    `bad_step`.
 * 3. A web session is refused `403 operator_web_refused` before any of them: a member's web session with a malformed
 *    step (not `not_operator`), the operator's web session with a malformed step before its step (not `bad_step`) and
 *    after it (not `step_taken`).
 *
 * After every refusal nothing is stored. The web session is minted as `OperatorStepWebSessionTest` mints one; the route
 * comes from `OperatorStepSeam` (no new seam entry). Change an assertion only with a written security review.
 */
class OperatorStepRefusalOrderTest {

    private suspend fun assertRefused(r: HttpResponse, status: Int, code: String, what: String) {
        assertEquals(status, r.status.value, "$what: ${r.bodyAsText()}")
        assertEquals(code, r.errorCode(), what)
    }

    private suspend fun OperatorStepWorld.assertNothingStored(p: StepPerson, genesis: String, what: String) {
        assertEquals(genesis, storedColumn(p), "$what: the genesis column holds the genesis alone, byte for byte")
        assertNull(stepIn(keys(p)), "$what: no step is served")
    }

    /** Frames that are no good step of [p] over [genesis] at all; [other] is another account. */
    private fun OperatorStepWorld.malformed(p: StepPerson, genesis: String, other: StepPerson): List<Pair<String, String>> {
        val good = stepFields(p, genesis)
        return listOf(
            "not a frame" to b16(),
            "the genesis frame itself" to genesis,
            "a version-2 statement" to frame(good.with("v", "2"), p.identity),
            "signed by another account's key" to frame(good, other.identity),
            "a signature that does not verify" to flipSignature(frame(good, p.identity)),
        )
    }

    /** A session of [p] minted for a web client (`X-Andvari-Client` platform `web`), as the server mints one at a sign-in. */
    private fun OperatorStepWorld.webSessionOf(p: StepPerson): String = s.db.tx { db ->
        val dev = s.sessions.createDevice(db, p.me.userId, "web", "browser", "password", null, "1.0.0")
        s.sessions.issue(db, p.me.userId, dev, "web", passwordLogin = true).accessToken
    }

    /** [p] as a client that holds only [p]'s web session: same account, same keys, the web session's token. */
    private fun OperatorStepWorld.onTheWeb(p: StepPerson): Me = Me(
        p.me.email, p.me.userId, p.me.identity, p.me.personalVaultId, p.me.authKey, p.me.deviceSecret, p.me.recoveryAuthKey,
    ).also {
        it.server = s
        it.session = p.me.session!!.copy(accessToken = webSessionOf(p))
    }

    /**
     * PROVES: a member (no card names it) sending a malformed step gets `403 not_operator`, with a version-3 and with a
     * planted version-2 genesis; nothing stored.
     * RED TODAY: yes, at the first post (no route: 404).
     */
    @Test fun aMalformedStepFromAnAccountNoCardNamesIsNotOperator_beforeTheBodyIsRead() = operatorStepTest {
        operator()
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val bobV3 = storedColumn(bob)
        for ((what, step) in malformed(bob, bobV3, carol)) {
            assertRefused(post(bob, step), OperatorStepSeam.NOT_OPERATOR_STATUS, OperatorStepSeam.NOT_OPERATOR, "a member with a version-3 genesis, $what")
        }
        assertNothingStored(bob, bobV3, "a member with a version-3 genesis")

        val carolV2 = v2Genesis(carol)
        storeGenesis(carol, carolV2)
        for ((what, step) in malformed(carol, carolV2, bob)) {
            assertRefused(post(carol, step), OperatorStepSeam.NOT_OPERATOR_STATUS, OperatorStepSeam.NOT_OPERATOR, "a member with a version-2 genesis, $what")
        }
        assertNothingStored(carol, carolV2, "a member with a version-2 genesis")
    }

    /**
     * PROVES: once the operator's step is stored, a malformed second step gets `409 step_taken`; the stored step stays.
     * RED TODAY: yes, at the first step's post (no route: 404).
     */
    @Test fun aMalformedSecondStepIsStepTaken_beforeTheStepIsParsed() = operatorStepTest {
        val op = operator()
        val other = member("other@example.com")
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        val first = honestStep(op, v2)
        assertEquals(OperatorStepSeam.STORED, post(op, first).status.value, "the operator's first step")
        for ((what, step) in malformed(op, v2, other)) {
            assertRefused(post(op, step), OperatorStepSeam.STEP_TAKEN_STATUS, OperatorStepSeam.STEP_TAKEN, "a second step, $what")
        }
        assertEquals(first, stepIn(keys(op)), "the first step is still the one served")
        assertEquals(v2, genesisIn(keys(op)), "the genesis is served as it was stored")
    }

    /**
     * PROVES: a web session is refused `403 operator_web_refused` before every other refusal of the route: a member's
     * web session (before `not_operator`), the operator's web session before its step (before `bad_step`) and after its
     * step (before `step_taken`); nothing the web sessions sent is stored.
     * RED TODAY: yes, at the first post (no route: 404).
     */
    @Test fun aWebSessionIsRefusedFirst_beforeNotOperatorStepTakenAndBadStep() = operatorStepTest {
        val op = operator()
        val bob = member("bob@example.com")
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        val bobV3 = storedColumn(bob)
        val bobWeb = onTheWeb(bob)
        for ((what, step) in malformed(bob, bobV3, op)) {
            assertRefused(OperatorStepSeam.send(c, bobWeb, step), 403, "operator_web_refused", "a member's web session, $what")
        }
        assertNothingStored(bob, bobV3, "a member's web session")

        val opWeb = onTheWeb(op)
        for ((what, step) in malformed(op, v2, bob)) {
            assertRefused(OperatorStepSeam.send(c, opWeb, step), 403, "operator_web_refused", "the operator's web session before its step, $what")
        }
        assertNothingStored(op, v2, "the operator's web session before its step")

        val first = honestStep(op, v2)
        assertEquals(OperatorStepSeam.STORED, post(op, first).status.value, "the operator's own device stores its step")
        for ((what, step) in malformed(op, v2, bob)) {
            assertRefused(OperatorStepSeam.send(c, opWeb, step), 403, "operator_web_refused", "the operator's web session after its step, $what")
        }
        assertEquals(first, stepIn(keys(op)), "the stored step is still the one served")
        assertEquals(v2, storedColumn(op), "the genesis column still holds the genesis alone")
    }
}
