package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountPrompt

/**
 * What the Android incoming-vault test needs that the code does not have yet. Today each answers "none", so the test that
 * needs them is red by assertion and the controls compile and run.
 *
 * BUILDER: replace the right-hand sides only, and keep what each comment says the entry MEANS.
 * - [promptSaysUncompared]: the same read as core's seam: whether the prompt object says its sender's comparison codes
 *   were not compared (a field or flag it carries, or a key of its own for its line). It reads the prompt only.
 * - [drawnMark]: the line the incoming-vault prompt on the account screen draws for that state, as the pure function the
 *   screen calls makes it from [p]; null where it draws none. CALL that function here: a copy of product code proves
 *   nothing.
 * - [MARK_CALL]: that call exactly as it is written inside the `is AccountPrompt.IncomingVault -> {` branch of
 *   `PeopleScreens.kt`, above the Accept button. The test reads the source for it.
 */
internal object IncomingUncomparedAndroidSeam {
    @Suppress("UNUSED_PARAMETER")
    fun promptSaysUncompared(p: AccountPrompt.IncomingVault): Boolean = !p.compared

    @Suppress("UNUSED_PARAMETER")
    fun drawnMark(p: AccountPrompt.IncomingVault): UiText? = incomingUncomparedLine(p)

    const val MARK_CALL: String = "incomingUncomparedLine(p)"
}
