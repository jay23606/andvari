package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Who may not take a step, and which steps are not taken (spec 01 section 5.7: "Every other request is refused"):
 *
 * 1. An account no card of the chain names as operator: `403 not_operator`, whether its stored genesis is version 3
 *    (every member) or version 2 (planted, as a database from before version 3 could hold it), and with a step that is a
 *    good step of its own.
 * 2. A second step, once one is stored, whatever it names (a later `issuedAt`, another `kemKey`): `409 step_taken`, and
 *    the stored step is unchanged. At most one step per account chain.
 * 3. An operator whose stored genesis is version 3 takes no step: `409 step_taken` (its genesis already binds the
 *    ML-KEM key, as a stored step does), before the step is parsed, so bytes that are no frame get it too; nothing stored.
 * 4. A step that is not a good step of this account: `400 bad_step`, nothing stored. Then the honest step is taken, so
 *    each refusal was the input's (a harmless wrong input, never a changed product).
 *
 * After every refusal: nothing stored (the genesis column holds the genesis alone, byte for byte, and no step is served).
 *
 * Change an assertion only with a written security review.
 */
class OperatorStepRefusedTest {

    private suspend fun assertRefused(r: HttpResponse, status: Int, code: String, what: String) {
        assertEquals(status, r.status.value, "$what: ${r.bodyAsText()}")
        assertEquals(code, r.errorCode(), what)
    }

    private suspend fun OperatorStepWorld.assertNothingStored(p: StepPerson, genesis: String, what: String) {
        assertEquals(genesis, storedColumn(p), "$what: the genesis column holds the genesis alone, byte for byte")
        assertNull(stepIn(keys(p)), "$what: no step is served")
    }

    @Test fun anAccountNoCardNamesAsOperatorIsRefused_withAVersion3OrAPlantedVersion2Genesis() = operatorStepTest {
        operator()
        val bob = member("bob@example.com")
        val bobV3 = storedColumn(bob)
        assertRefused(post(bob, honestStep(bob, bobV3)), OperatorStepSeam.NOT_OPERATOR_STATUS, OperatorStepSeam.NOT_OPERATOR, "a member with a version-3 genesis")
        assertNothingStored(bob, bobV3, "a member with a version-3 genesis")

        val carol = member("carol@example.com")
        val carolV2 = v2Genesis(carol)
        storeGenesis(carol, carolV2)
        assertRefused(post(carol, honestStep(carol, carolV2)), OperatorStepSeam.NOT_OPERATOR_STATUS, OperatorStepSeam.NOT_OPERATOR, "a member with a version-2 genesis")
        assertNothingStored(carol, carolV2, "a member with a version-2 genesis")
    }

    @Test fun aSecondStepIsRefused_whateverItNames_andTheStoredStepStays() = operatorStepTest {
        val op = operator()
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        val first = honestStep(op, v2)
        assertEquals(OperatorStepSeam.STORED, post(op, first).status.value)
        val column = storedColumn(op)

        val later = honestStep(op, v2, issuedAt = OperatorStepWorld.ISSUED + 1)
        assertRefused(post(op, later), OperatorStepSeam.STEP_TAKEN_STATUS, OperatorStepSeam.STEP_TAKEN, "a second step with a later issuedAt")
        val otherKem = frame(stepFields(op, v2).with("kemKey", OperatorStepWorld.q(member("dave@example.com").kemKey)), op.identity)
        assertRefused(post(op, otherKem), OperatorStepSeam.STEP_TAKEN_STATUS, OperatorStepSeam.STEP_TAKEN, "a second step naming another ML-KEM key")

        assertEquals(first, stepIn(keys(op)), "the first step is still the one served")
        assertEquals(column, storedColumn(op), "the column is as the first step left it")
        assertEquals(v2, genesisIn(keys(op)), "the genesis is served as it was stored")
    }

    @Test fun anOperatorWithAVersion3GenesisTakesNoStep() = operatorStepTest {
        val op = operator()
        val v3 = storedColumn(op)
        assertRefused(
            post(op, honestStep(op, v3)), OperatorStepSeam.STEP_TAKEN_STATUS, OperatorStepSeam.STEP_TAKEN,
            "the operator's honest step over its version-3 genesis",
        )
        assertRefused(post(op, b16()), OperatorStepSeam.STEP_TAKEN_STATUS, OperatorStepSeam.STEP_TAKEN, "bytes that are no frame: refused before the step is parsed")
        assertNothingStored(op, v3, "an operator with a version-3 genesis")
    }

    @Test fun aStepThatIsNotAGoodStepOfThisAccountIsRefused_andTheHonestStepIsTakenAfter() = operatorStepTest {
        val op = operator()
        val other = member("other@example.com")
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        val good = stepFields(op, v2)
        val rows = listOf(
            "not a frame" to b16(),
            "the genesis frame itself" to v2,
            "the step's fields under the genesis purpose" to frame(good, op.identity, purpose = OperatorStepWorld.GENESIS_PURPOSE),
            "a version-2 statement" to frame(good.with("v", "2"), op.identity),
            "a filled post-quantum place" to frame(good.with("pqSig", OperatorStepWorld.q("ed25519")), op.identity),
            "fields out of order" to frame(good.moved("kemKey", after = "pqSig"), op.identity),
            "no genesisHash" to frame(good.without("genesisHash"), op.identity),
            "kemKey in upper case" to frame(good.with("kemKey", OperatorStepWorld.q(op.kemKey.uppercase())), op.identity),
            "signed by another account's key" to frame(good, other.identity),
            "a signature that does not verify" to flipSignature(frame(good, op.identity)),
            "a genesisHash that is not the stored genesis's" to frame(good.with("genesisHash", OperatorStepWorld.q("0".repeat(64))), op.identity),
            "a genesisHash of the account's version-3 twin" to frame(good.with("genesisHash", OperatorStepWorld.q(hashOf(op.me.genesis(instanceId)))), op.identity),
            "another account's userId" to frame(good.with("userId", OperatorStepWorld.q(other.me.userId)), op.identity),
            "another account's identityKey" to frame(good.with("identityKey", OperatorStepWorld.q(other.identity.identityPubB64)), op.identity),
        )
        for ((what, step) in rows) {
            assertRefused(post(op, step), OperatorStepSeam.BAD_STEP_STATUS, OperatorStepSeam.BAD_STEP, what)
            assertNothingStored(op, v2, what)
        }
        // Control: every refusal above was the input's; the honest step is taken.
        val honest = honestStep(op, v2)
        assertEquals(OperatorStepSeam.STORED, post(op, honest).status.value, "the honest step after the refused ones")
        assertEquals(honest, stepIn(keys(op)))
    }
}
