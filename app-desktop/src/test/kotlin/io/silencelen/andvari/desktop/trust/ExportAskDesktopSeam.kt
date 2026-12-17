package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import io.silencelen.andvari.core.app.SecretUse

/**
 * THE SEAM of the export ask's desktop tests: the only lines of this set that whoever makes the change edits, and only
 * to name what the change adds. Each entry says what it must MEAN. Entries marked PLACEHOLDER compile against today's
 * code and do not do what they mean, so the cases that need them fail on an assertion; the change replaces each body
 * with a call to the product's own code of that meaning.
 */
internal object ExportAskDesktopSeam {
    /**
     * MEANING: the master password dialog as the dialog over the open vault draws it for an ask of [use] carrying the
     * engine's marks: [forExport], that it is the ask before an export, and [opensGrace], whether its yes opens the 30
     * seconds. No wrong answer, no wait.
     *
     * NOW: [AskPasswordDialog] handed both marks, as the dialog over the open vault hands them from the ask.
     */
    @Composable
    fun dialog(use: SecretUse, forExport: Boolean, opensGrace: Boolean) {
        AskPasswordDialog(use, false, null, forExport = forExport, opensGrace = opensGrace, onCancel = {}) {}
    }
}
