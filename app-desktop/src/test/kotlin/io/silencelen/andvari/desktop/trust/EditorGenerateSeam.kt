package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.content.VaultContent

/**
 * THE SEAM OF THE DESKTOP TESTS of this set: the only desktop test file that whoever makes the change may edit, and only
 * to align a name (a function, a parameter, a class, a field, a key) with the code the change adds. The tests were
 * written ahead of the change, from a written review; no assertion, fixture value or rig step outside this file changes
 * without that review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. A body
 * holds no rule of its own (no `if` on the save's outcome, no filter, no reading of a notice): the rule is the
 * product's. An entry that cannot keep its meaning with the real code is a question for the written review, not an edit.
 */
internal object EditorGenerateSeam {

    // ---- vault health's offer of a new password ----

    /** A step the screen shows once the offer of a new password was taken, as the screen's own answer names it. */
    enum class Next {
        /** The login's editor, open with the new password in its password field, not saved (the offer as it stands today). */
        EDITOR_UNSAVED,

        /**
         * The step that says the new password is saved, then asks the person to change it on the site (the saved-first
         * line). Only for a save that reached the server.
         */
        SAVED_THEN_SITE,

        /** The save's waiting outcome, said as any save that waits says it; no step about the site. */
        WAITING,

        /**
         * The save's waiting outcome, said as any save that waits says it, then the step that asks the person to change
         * the password on the site, never with the saved-first line. Allowed on the native apps: a save that waits is
         * kept on this computer at rest.
         */
        WAITING_THEN_SITE,

        /** The save's own failure, said as any save's failure is said; never a step about the site. */
        FAILED,
    }

    /**
     * PLACEHOLDER. MEANING: vault health's offer of a new password for the login [itemId] (one whose password the person
     * marked as refused by its site), taken, and run by the screen to its end on [c]. A new password is generated through
     * [VaultContent.generatePassword] and SAVED at once through [VaultContent.saveLogin], as an edit of that login in the
     * vault it is in, every other field kept as the login has it (the editor's own Save of an edit). Only after that save
     * has answered does the screen show its next step, chosen from the save's outcome. Each step the screen shows is
     * passed to [shown] at the moment it is shown, mapped one to one to [Next]. The call returns once the offer has run to
     * its end (its save answered and its step shown).
     *
     * TODAY: the offer as the screens run it: the offer answered ([VaultContent.answerBadOffer] with true), vault health
     * closed, a password generated for the editor's field (as the editor's draft does when it opens for the offer), and
     * the editor shown over the login with it, unsaved; nothing is saved.
     * MUST BECOME: the screen's own function for the offer, taken out of the composable lambdas of HealthPanel's press and
     * VaultItemsSection's answer to it so that the press and this entry both run it, called with [c] and [itemId]; each
     * step it shows mapped to [Next] and passed to [shown].
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun takeGenerateOffer(c: VaultContent, itemId: String, shown: (Next) -> Unit) {
        takeNewPasswordOffer(c, itemId) { shown(Next.valueOf(it.step.name)) }
    }

    // ---- the editor's report of its unsaved work ----

    /**
     * PLACEHOLDER. MEANING: [c] as the screen sees it, with every call the app makes of the content's report of an open
     * editor's unsaved work (`VaultContent.editorUnsaved(unsaved)`: no name and no value, the one Boolean only) added to
     * [reports] as given, in order, and passed on to [c]. Every other call goes to [c] unchanged.
     *
     * TODAY: [c] itself: the report does not exist yet, so nothing is recorded.
     * MUST BECOME: `object : VaultContent by c { override fun editorUnsaved(unsaved: Boolean) { reports += unsaved; c.editorUnsaved(unsaved) } }`
     * (with the parameter named as the content's call names it).
     */
    @Suppress("UNUSED_PARAMETER")
    fun reporting(c: VaultContent, reports: MutableList<Boolean>): VaultContent = object : VaultContent by c { override fun editorUnsaved(unsaved: Boolean) { reports += unsaved; c.editorUnsaved(unsaved) } }
}
