package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.model.wire.Caller
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The operator account's web session stays refused once the identity step exists, for every genesis form the operator
 * account can have: version 2 with no step, version 2 with its step stored, version 3.
 *
 * The operator account never signs in on the web: spec 05, the operator signing key row, names that as a control, and
 * the onboarding and trust design (2026-11-15) says operator views are desktop and command line only. On the server
 * that is the caller rule of every operator route (spec 03 section 0.1 and section 7): a session minted for a web client
 * gets `403 operator_web_refused`. The identity step's own route is the operator's own device posting its step: a web
 * session is not that device, and it is refused the same way, before anything is read or stored.
 *
 * Names: the step's route and how it is sent come from `OperatorStepSeam` (no new seam entry); the web session is
 * minted as `CrossAccountMatrixTest` mints one. Change an assertion only with a written security review.
 */
class OperatorStepWebSessionTest {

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

    /** A path template filled with ids of the right grammar (none of them names anything). */
    private fun fill(path: String) = path
        .replace("{userId}", uuid()).replace("{deviceId}", uuid()).replace("{itemId}", uuid()).replace("{attachmentId}", uuid())
        .replace("{vaultId}", uuid()).replace("{linkId}", b16()).replace("{requestId}", b16()).replace("{prefix}", "ABCDE")

    /** Every operator route as the index lists it today, and any operator route the change adds to the index. */
    private fun operatorRoutes(): List<WireRoute> = WireRoute.entries.filter { it.caller == Caller.OPERATOR || it.caller == Caller.OPERATOR_REAUTH }

    /**
     * Every operator route answers [p]'s web session `403 operator_web_refused`; a write route is sent with a fresh proof
     * of the operator's own key, so the refusal is the session's, not a missing proof. Control: [p]'s own (native)
     * session gets past the caller rule on every operator read route (neither `operator_web_refused` nor `not_operator`).
     */
    private suspend fun OperatorStepWorld.everyOperatorRouteRefusesTheWebSessionOf(p: StepPerson, form: String) {
        val web = webSessionOf(p)
        val routes = operatorRoutes()
        assertTrue(routes.isNotEmpty(), "the index lists operator routes")
        c.expectAll(routes.map { r ->
            val body = if (r.method == "GET") null else """{"currentAuthKey":"${p.me.authKey}"}"""
            Expect("$form: ${r.row} on the operator's web session", HttpMethod.parse(r.method), fill(r.path), web, 403, "operator_web_refused", body)
        })
        for (r in routes.filter { it.method == "GET" && !it.path.contains('{') }) {
            val a = c.call(HttpMethod.Get, r.path, token = p.me.token)
            val code = a.errorCode()
            assertNotEquals("operator_web_refused", code, "$form: control, ${r.row} on the operator's own device: ${a.bodyAsText()}")
            assertNotEquals("not_operator", code, "$form: control, ${r.row} on the operator's own device: ${a.bodyAsText()}")
        }
    }

    /**
     * PROVES: the operator account with a version-3 genesis (as every account registered since version 3 has): every
     * operator route refuses its web session with `403 operator_web_refused`, and the column it is stored in is unchanged.
     * RED TODAY: no. Green at base, guard: the caller rule refuses a web session on every operator route today.
     * GREEN WITH: the change, which must keep it.
     */
    @Test fun everyOperatorRouteRefusesTheOperatorsWebSession_version3Genesis() = operatorStepTest {
        val op = operator()
        val v3 = storedColumn(op)
        everyOperatorRouteRefusesTheWebSessionOf(op, "version 3")
        assertEquals(v3, storedColumn(op), "nothing the web session sent changed the stored genesis")
        assertNull(stepIn(keys(op)), "no step is served")
    }

    /**
     * PROVES: the operator account whose stored genesis is version 2 and that has taken no step: every operator route
     * refuses its web session with `403 operator_web_refused`, and nothing is stored.
     * RED TODAY: no. Green at base, guard: as above; the stored genesis plays no part in the caller rule.
     * GREEN WITH: the change, which must keep it.
     */
    @Test fun everyOperatorRouteRefusesTheOperatorsWebSession_version2GenesisWithoutAStep() = operatorStepTest {
        val op = operator()
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        everyOperatorRouteRefusesTheWebSessionOf(op, "version 2, no step")
        assertEquals(v2, storedColumn(op), "the genesis column still holds the genesis alone")
        assertNull(stepIn(keys(op)), "no step is served")
    }

    /**
     * PROVES: the operator account whose stored genesis is version 2 and whose honest step is stored (taken on its own
     * device): every operator route still refuses its web session with `403 operator_web_refused`, and the stored step and
     * column are unchanged by anything the web session sent.
     * RED TODAY: yes, at the step's post on the operator's own device (no route: 404, not `STORED`).
     * GREEN WITH: the change (the route stores the step) and the caller rule kept as it is.
     */
    @Test fun everyOperatorRouteRefusesTheOperatorsWebSession_version2GenesisWithItsStepStored() = operatorStepTest {
        val op = operator()
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        val step = honestStep(op, v2)
        val stored = post(op, step)
        assertEquals(OperatorStepSeam.STORED, stored.status.value, "the operator's own device stores its step: ${stored.bodyAsText()}")
        val column = storedColumn(op)
        everyOperatorRouteRefusesTheWebSessionOf(op, "version 2 with its step")
        assertEquals(column, storedColumn(op), "the column is as the step left it")
        assertEquals(step, stepIn(keys(op)), "the stored step is still the one served")
        assertEquals(v2, genesisIn(keys(op)), "the genesis is served as it was stored")
    }

    /**
     * PROVES: the identity step's own route refuses the operator's web session with `403 operator_web_refused` and
     * stores nothing (the genesis column holds the genesis alone; no step is served), even for the operator's honest
     * step; the same step is then taken on the operator's own device (control: the refusal was the session's).
     * RED TODAY: yes, at the first assertion (no route: 404, not 403).
     * GREEN WITH: the change, with the step's route refusing a web session as every operator route does. As the
     * existing tests send it, the route takes the account's session and must let an account an earlier card named
     * take its step, so it cannot simply be an operator route: the web refusal has to be its own check.
     */
    @Test fun theStepsRouteRefusesTheOperatorsWebSession_andStoresNothing_thenTakesTheStepOnTheOperatorsOwnDevice() = operatorStepTest {
        val op = operator()
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        val step = honestStep(op, v2)

        val onWeb = OperatorStepSeam.send(c, onTheWeb(op), step)
        assertEquals(403, onWeb.status.value, "the operator's web session posting its step: ${onWeb.bodyAsText()}")
        assertEquals("operator_web_refused", onWeb.errorCode(), "refused as every operator route refuses a web session")
        assertEquals(v2, storedColumn(op), "nothing stored: the genesis column holds the genesis alone, byte for byte")
        assertNull(stepIn(keys(op)), "nothing stored: no step is served")

        // Control: the same honest step, on the operator's own device.
        val own = post(op, step)
        assertEquals(OperatorStepSeam.STORED, own.status.value, "the operator's own device: ${own.bodyAsText()}")
        assertEquals(step, stepIn(keys(op)))
    }
}
