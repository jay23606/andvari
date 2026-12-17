package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.AccountKeys

/*
 * THE SEAM OF THE IDENTITY STEP TESTS AT UNLOCK: the one file of these tests that names an API before it exists (spec 01
 * section 5.7: a client accepts a version-2 genesis only together with a step that passes the checks, and only for an
 * account some card of the pinned chain names as operator; the device keeps the hash of the first step it accepted).
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must MEAN;
 * a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here copies, re-derives, trims or re-checks a key or a frame before it reaches the product or the test.
 */
internal object OperatorStepClientSeam {

    /**
     * PLACEHOLDER. [keys] as a server serves them with [stepB64] as `AccountKeys.identityStep` (the field spec 01 section
     * 5.7 names; null serves none). Today AccountKeys has no such field.
     */
    fun withStep(keys: AccountKeys, stepB64: String?): AccountKeys = keys.copy(identityStep = stepB64)

    /**
     * PLACEHOLDER. The one open every unlock funnels into (today `AccountOpen.open`), handed what the step's checks need
     * beside what it takes today: [operators], every card of the pinned chain that names an account as `operator`, each
     * with that card's `operatorSignKey`; and [keptStepHash], the hash of the first step this device accepted for the
     * account, kept with its identity record, or null when it keeps none.
     */
    fun open(
        crypto: CryptoProvider, userId: String, uvk: ByteArray, keys: AccountKeys, pinnedInstanceId: String,
        operators: List<ChainOperator>, keptStepHash: String?,
    ): AccountOpenResult = AccountOpen.open(
        crypto, userId, uvk, keys, pinnedInstanceId,
        chainOperators = operators.map { it.userId to it.signKey }, keptStepHash = keptStepHash,
    )

    /** PLACEHOLDER. The command line's password open (today `AccountOpen.openWithPassword`), handed the same two inputs as [open]. */
    fun openWithPassword(
        crypto: CryptoProvider, userId: String, password: CharArray, keys: AccountKeys, pinnedInstanceId: String,
        operators: List<ChainOperator>, keptStepHash: String?,
    ): PasswordOpen = AccountOpen.openWithPassword(
        crypto, userId, password, keys, pinnedInstanceId,
        chainOperators = operators.map { it.userId to it.signKey }, keptStepHash = keptStepHash,
    )

    /**
     * PLACEHOLDER. The hash of the step the open accepted for [account] (lowercase hex SHA-256 of the whole step frame),
     * which the device keeps with the account's identity record; null when the account's genesis is version 3 and no step
     * was taken.
     */
    fun acceptedStepHash(account: OpenedAccount): String? = account.identityStepHash

    /**
     * PLACEHOLDER. How the identity fault names a failed check of the STEP, given that check's verdict name from spec 01
     * section 5.7 (`signer_not_pinned_key`, `bad_signature`, `identity_mismatch`, a parse verdict). Today a genesis fault
     * is named by the bare verdict; if the change names the step's faults apart (for example with a prefix), this is
     * where that shows, and only here.
     */
    fun stepReason(verdict: String): String = verdict
}
