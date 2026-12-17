package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform

/*
 * THE SEAM OF THE PLATFORM TESTS OF THE IDENTITY STEP: the one file of `OperatorStepPhoneTest` that names an API before it
 * exists. The identity step change lets the operator account's version-2 genesis open (with its step, or before its step
 * on the account's own device) only where the operator account opens at all: the desktop app and the command line.
 * The phone apps never open the operator account (the onboarding and trust design, 2026-11-15, section 9.1 "On a
 * phone" and section 12.2 rule 7).
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of
 * a placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must
 * MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here lists platforms, compares names or catches an error: the answer is the product's, as it gives it.
 */
internal object OperatorStepPlatformSeam {

    /**
     * PLACEHOLDER. The product's own answer to whether code running as [platform] may apply the identity step's
     * exception: hand the chain's operators to the shared open, so that the version-2 genesis of an account a card of the
     * pinned chain names as operator can open there (with its step, or before its step on the account's own device).
     * It is the answer the product's open consults, never a copy of it kept for the tests.
     *
     * MEANS: true for the desktop app's platforms (Windows, macOS, Linux) and the command line; false for every other
     * platform: Android, iOS, the web vault, the browser extension, and a platform this build does not know.
     *
     * TODAY: no such answer exists (no platform may open a version-2 genesis), so the placeholder answers false for every
     * platform: the desktop and command-line control is red by assertion until this entry names the product's answer.
     */
    fun exceptionMayApply(@Suppress("UNUSED_PARAMETER") platform: AppPlatform): Boolean = OperatorStepException.mayApply(platform)
}
