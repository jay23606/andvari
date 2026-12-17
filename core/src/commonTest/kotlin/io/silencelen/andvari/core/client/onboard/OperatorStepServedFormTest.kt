package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.client.onboard.OperatorStepClientSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two served forms at every unlock (spec 01 section 5.7.2), through the one open every unlock funnels into and the
 * command line's password open:
 *
 * 1. An account that a card this device holds names as operator, with a version-2 genesis that passes its own checks and
 *    NO step served, is the identity fault `no_identity_step` (5.7.2 step 5): the step is made only by the identity step
 *    command, and every other open needs a served step. A device that kept a step hash for the account and is served no
 *    step gets the same fault (step 5 comes before the kept hash, step 10). A broken version-2 genesis with no step is
 *    refused by the genesis check first (step 4).
 * 2. A version-3 genesis served WITH a step is the identity fault `bad_statement` (step 2), before the step is read: the
 *    account's honest step, a step signed by another key and bytes that are no frame all give `bad_statement`, with or
 *    without a card naming the account.
 *
 * Every fault leaves nothing of the account's secrets un-wiped. After each: the same version-2 genesis with its honest
 * step opens, and the same version-3 genesis with no step opens and reports no step to keep.
 *
 * Names come from `OperatorStepClientSeam` (no new entry): `no_identity_step` is the verdict of a check of the step
 * (5.7.2 step 5), so the fault names it through `stepReason`. Change an assertion only with a written security review.
 */
class OperatorStepServedFormTest {
    private val base = createCryptoProvider()
    private val rows = StepRig.seedRows()
    private val alice = StepRig.keys(base, rows[0].identitySeed)
    private val bob = StepRig.keys(base, rows[1].identitySeed)
    private val namesAlice = listOf(ChainOperator(StepRig.USER, alice.signPub))

    private val aliceV2: ByteArray = StepRig.frame(base, alice.signing, StepRig.v2Genesis(StepRig.USER, alice).render(), StepRig.GENESIS_PURPOSE)
    private val aliceV3: ByteArray = StepRig.frame(base, alice.signing, StepRig.v3Genesis(StepRig.USER, alice).render(), StepRig.GENESIS_PURPOSE)

    private fun signedStep(st: StepStatement, by: StepKeys = alice): ByteArray = StepRig.frame(base, by.signing, st.render(), StepRig.STEP_PURPOSE)

    private fun servedWith(genesis: ByteArray, step: ByteArray?): StepServed {
        val s = StepRig.served(base, alice.seed, genesis)
        return StepServed(Seam.withStep(s.keys, step?.let { Bytes.toB64(it) }), s.uvk())
    }

    /** Opens [served] through a spy, checks the identity fault [reason], and that nothing is left. */
    private fun assertFault(served: StepServed, reason: String, what: String, operators: List<ChainOperator> = namesAlice, kept: String? = null) {
        val spy = StepSpy(base)
        val uvk = served.uvk()
        val result = Seam.open(spy, StepRig.USER, uvk, served.keys, StepRig.INSTANCE, operators, kept)
        val fault = assertIs<AccountOpenResult.IdentityFault>(result, "$what: the identity fault, returned, not thrown")
        assertEquals(reason, fault.reason, what)
        assertTrue(StepRig.allZero(uvk), "$what: the UVK the open was handed is wiped")
        assertEquals(emptyList(), spy.notWiped(), "$what: every array that held a secret of the account is zero")
    }

    /**
     * PROVES: an operator-named version-2 genesis served with no step is `no_identity_step`, on the one open (with and
     * without a kept step hash) and on the password open, nothing left; a broken genesis is refused first.
     * RED TODAY: yes (seam aligned, the change not built): every version-2 genesis is `bad_statement` today.
     */
    @Test fun anOperatorsVersion2GenesisServedWithNoStepIsTheIdentityFault_noIdentityStep() {
        val noStep = Seam.stepReason("no_identity_step")
        val honest = signedStep(StepRig.step(base, StepRig.USER, alice, aliceV2))
        assertFault(servedWith(aliceV2, null), noStep, "no step served, the card names the account")
        assertFault(servedWith(aliceV2, null), noStep, "no step served to a device that kept the account's step", kept = StepRig.hashOf(base, honest))

        // The genesis check comes first: a version-2 genesis signed by another key, with no step, is that check's fault.
        val bobSigned = StepRig.frame(base, bob.signing, StepRig.v2Genesis(StepRig.USER, alice).render(), StepRig.GENESIS_PURPOSE)
        assertFault(servedWith(bobSigned, null), "signer_not_pinned_key", "a version-2 genesis signed by another key, no step")

        // The command line's password open: the same fault, nothing left.
        val password = "pw " + Bytes.toHexLower(base.randomBytes(8))
        val s = StepRig.served(base, alice.seed, aliceV2, password)
        val spy = StepSpy(base)
        val refused = Seam.openWithPassword(spy, StepRig.USER, password.toCharArray(), Seam.withStep(s.keys, null), StepRig.INSTANCE, namesAlice, null)
        assertEquals(noStep, assertIs<PasswordOpen.IdentityFault>(refused, "the password open, no step served").reason)
        assertEquals(emptyList(), spy.notWiped(), "nothing is left after the password open's fault")

        // After: the same genesis with its honest step opens (the fault was the missing step).
        val served = servedWith(aliceV2, honest)
        assertIs<AccountOpenResult.Opened>(
            Seam.open(base, StepRig.USER, served.uvk(), served.keys, StepRig.INSTANCE, namesAlice, null), "the same genesis with its step",
        ).account.wipe()
    }

    /**
     * PROVES: a version-3 genesis served with a step is `bad_statement` before the step is read (whatever the step and
     * the operators), nothing left; the same genesis with no step opens and reports no step.
     * RED TODAY: yes (seam aligned, the change not built): the step is not read, so the version-3 genesis opens.
     */
    @Test fun aVersion3GenesisServedWithAStepIsBadStatement_beforeTheStepIsRead() {
        val overV3 = StepRig.step(base, StepRig.USER, alice, aliceV3)
        val stepRows: List<Triple<String, ByteArray, List<ChainOperator>>> = listOf(
            Triple("the account's honest step over its version-3 genesis, a card naming the account", signedStep(overV3), namesAlice),
            Triple("the same step, no card naming the account", signedStep(overV3), emptyList()),
            Triple("a step signed by another account's key", signedStep(overV3, by = bob), namesAlice),
            Triple("sixteen random bytes", base.randomBytes(16), namesAlice),
        )
        for ((what, step, operators) in stepRows) assertFault(servedWith(aliceV3, step), "bad_statement", what, operators = operators)

        val served = servedWith(aliceV3, null)
        val account = assertIs<AccountOpenResult.Opened>(
            Seam.open(base, StepRig.USER, served.uvk(), served.keys, StepRig.INSTANCE, namesAlice, null), "the same genesis with no step",
        ).account
        try {
            assertNull(Seam.acceptedStepHash(account), "no step is taken for a version-3 genesis")
        } finally {
            account.wipe()
        }
    }
}
