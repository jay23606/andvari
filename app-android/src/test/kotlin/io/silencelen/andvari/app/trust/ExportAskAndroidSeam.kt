package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.SecretUse

/**
 * THE SEAM of the export ask's Android tests: the only lines of this set that whoever makes the change edits, and only
 * to name what the change adds. Each entry says what it must MEAN. Entries marked PLACEHOLDER compile against today's
 * code and do not do what they mean, so the cases that need them fail on an assertion; the change replaces each body
 * with a call to the product's own code of that meaning.
 */
internal object ExportAskAndroidSeam {
    /**
     * MEANING: the title the master password dialog over the open vault draws for an ask of [use], read with the ask's
     * own marks: [turnsOnFingerprint], and [forExport], the engine's mark that it is the ask before an export.
     *
     * NOW: [askTitleFor] with the export mark.
     */
    fun title(use: SecretUse, turnsOnFingerprint: Boolean, forExport: Boolean): String? =
        askTitleFor(use, turnsOnFingerprint, forExport)?.shown()

    /**
     * MEANING: the quiet line that dialog draws under the title for an ask of [use], read with the ask's own marks:
     * [turnsOnFingerprint], and [opensGrace], the engine's mark of whether its yes opens the 30 seconds.
     *
     * NOW: [askLineFor] with the grace mark.
     */
    fun line(use: SecretUse, turnsOnFingerprint: Boolean, opensGrace: Boolean): String? =
        askLineFor(use, turnsOnFingerprint, opensGrace)?.shown()

    /**
     * MEANING: the fingerprint prompt's words for an ask of [use], read with the ask's own marks [forExport] and
     * [opensGrace]: its title and the line under it (null: no line), as FingerprintAsk shows them.
     *
     * NOW: [askPromptWords] with both marks, as FingerprintAsk.answer hands them on.
     */
    fun promptWords(use: SecretUse, forExport: Boolean, opensGrace: Boolean): AskPromptWords = askPromptWords(use, forExport, opensGrace)
}
