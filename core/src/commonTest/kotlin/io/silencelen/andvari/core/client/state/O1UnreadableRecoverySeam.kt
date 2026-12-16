package io.silencelen.andvari.core.client.state

/**
 * The two names the unreadable-recovery tests need that the code does not have yet. Today both roads write the same
 * inline change, `doc.copy(recovery = AccountMerge.supersedingRecovery(record, doc.recovery))`:
 * - the sign-up's record write, `WireOnboarding.writeRecoveryRecord`;
 * - the person's explicit choice in Settings, `WireRecoverySettings.putProved` (and its other callers: `setPosture`,
 *   `answerEscrowPrompt`, the re-seal in `posture`).
 *
 * The rules ask different things of them over a recovery record this build cannot read: the sign-up write is a fill of
 * a missing record and must leave such a record as it is (rule 3); the Settings choice is the one road that may replace
 * it (rule 4).
 *
 * BUILDER: replace each right-hand side with a CALL to the one function the product road itself calls (factor the inline
 * lambda out of `WireOnboarding` and `WireRecoverySettings` into named functions, and point these at them). A copy of
 * the product's code here proves nothing: the product must call the function this seam names. The bodies below are
 * today's inline change, copied, so the tests compile and run at the current tree.
 */
internal object O1UnreadableRecoverySeam {
    /** The change the sign-up's record write applies to the merged document (today: `WireOnboarding.writeRecoveryRecord`). */
    fun signUpRecordChange(record: RecoveryRecord): (AccountDocument) -> AccountDocument =
        AccountMerge.signUpRecordChange(record)

    /** The change a Save of a choice in Settings applies to the merged document (today: `WireRecoverySettings.putProved`). */
    fun settingsChoiceChange(record: RecoveryRecord): (AccountDocument) -> AccountDocument =
        AccountMerge.settingsChoiceChange(record)
}
