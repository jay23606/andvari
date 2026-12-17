package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.SecretUse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ask before an export on Android: the master password dialog and the fingerprint prompt both title it as an
 * export and draw no 30-second line, since its yes covers that export only; the fingerprint prompt for turning the ask
 * off draws no line either, as its dialog does not. Each takes the marks from the ask the engine put on show. Show, copy
 * and fill keep their titles and their line; the turn-on ask keeps its own title and no line.
 */
class ExportAskAndroidTest {
    private val seam = ExportAskAndroidSeam
    private val line = UiText.ph(Placeholder.ASK_LINE).shown()

    @Test
    fun theExportsDialogHasTheExportTitleAndNoLine() {
        assertEquals(EXPORT_TITLE, seam.title(SecretUse.SHOW, turnsOnFingerprint = false, forExport = true), "the export's own title")
        assertNull(seam.line(SecretUse.SHOW, turnsOnFingerprint = false, opensGrace = false), "no 30-second line: its yes opens no grace")
    }

    @Test
    fun theExportsFingerprintPromptHasTheExportTitleAndNoLine() {
        val words = seam.promptWords(SecretUse.SHOW, forExport = true, opensGrace = false)
        assertEquals(EXPORT_TITLE, words.title, "the export's own title")
        assertNull(words.subtitle, "no 30-second line under it")
    }

    @Test
    fun theFingerprintPromptForTurningTheAskOffHasNoLine() {
        val words = seam.promptWords(SecretUse.SETTING_OFF, forExport = false, opensGrace = true)
        assertEquals(UiText.ph(Placeholder.ASK_TITLE_SETTING_OFF).shown(), words.title, "its own title, unchanged")
        assertNull(words.subtitle, "no 30-second line, as its master password dialog has none")
        assertEquals(seam.line(SecretUse.SETTING_OFF, turnsOnFingerprint = false, opensGrace = true), words.subtitle, "the same rule as the dialog")
    }

    @Test
    fun showCopyAndFillKeepTheirTitlesAndTheirLine() {
        for (use in listOf(SecretUse.SHOW, SecretUse.CLIPBOARD_COPY, SecretUse.FILL)) {
            assertEquals(askTitle(use)?.shown(), seam.title(use, turnsOnFingerprint = false, forExport = false), "$use: its title")
            assertEquals(line, seam.line(use, turnsOnFingerprint = false, opensGrace = true), "$use: its line")
            val words = seam.promptWords(use, forExport = false, opensGrace = true)
            assertEquals(askTitle(use)?.shown(), words.title, "$use: the prompt's title")
            assertEquals(line, words.subtitle, "$use: the prompt's line")
        }
        assertEquals(UiText.ph(Placeholder.ASK_TITLE_SETTING_ON).shown(), seam.title(SecretUse.SHOW, turnsOnFingerprint = true, forExport = false), "the turn-on ask keeps its title")
        assertNull(seam.line(SecretUse.SHOW, turnsOnFingerprint = true, opensGrace = false), "and no line")
    }

    @Test
    fun theDialogAndThePromptTakeTheMarksFromTheAskOnShow() {
        val screens = FingerprintAskRig.main("AskAgainScreens.kt")
        val overVault = screens.substringAfter("internal fun AskAgainDialog(").substringBefore("\n}\n")
        assertTrue("forExport = ask.forExport" in overVault, "the dialog over the open vault hands on the export mark")
        assertTrue("opensGrace = ask.opensGrace" in overVault, "and the grace mark")
        val road = FingerprintAskRig.main("FingerprintAskRoad.kt")
        assertTrue("asking.forExport" in road, "the fingerprint prompt is handed the export mark of the ask on show")
        assertTrue("asking.opensGrace" in road, "and its grace mark")
    }

    private companion object {
        /** Entry 100-2's title, word for word. */
        const val EXPORT_TITLE = "Confirm it's you to export this"
    }
}
