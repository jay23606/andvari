package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.SecretUse
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The phone asks before a fill too, outside the 30 seconds: the ask's title when it is for a fill, and the Settings row
 * and the line under it, which name filling beside showing and copying. A fill's ask carries the same 30-second line as
 * showing and copying. The words are the approved ones, byte for byte.
 */
class AskFillWordsTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun theFillAskHasItsOwnTitle() {
        assertEquals("Confirm it's you to fill this", askTitle(SecretUse.FILL)?.shown())
        assertEquals(UiText.ph(Placeholder.valueOf("ASK_TITLE_FILL")).shown(), askTitle(SecretUse.FILL)?.shown())
        assertEquals("Confirm it's you to show this", askTitle(SecretUse.SHOW)?.shown(), "showing keeps its title")
        assertEquals("Confirm it's you to copy this", askTitle(SecretUse.CLIPBOARD_COPY)?.shown(), "copying keeps its title")
        assertEquals("Confirm it's you to turn this off", askTitle(SecretUse.SETTING_OFF)?.shown(), "turning it off keeps its title")
    }

    @Test
    fun theFillAskCarriesTheThirtySecondsLine() {
        assertEquals("You won't be asked again for 30 seconds.", askLine(SecretUse.FILL)?.shown(), "a fill's yes opens the 30 seconds too")
        assertEquals(UiText.ph(Placeholder.ASK_LINE).shown(), askLine(SecretUse.FILL)?.shown())
        assertEquals(askLine(SecretUse.SHOW)?.shown(), askLine(SecretUse.FILL)?.shown(), "the same line as showing and copying")
        assertEquals(null, askLine(SecretUse.SETTING_OFF), "turning the ask off still promises no 30 seconds")
    }

    @Test
    fun thePasswordDialogDrawsAFillAskWithItsTitleWhileTheVaultsDialogLeavesItToTheFillWindow() {
        val file = src("AskAgainScreens.kt")
        val dialog = file.substringAfter("internal fun AskPasswordDialog(").substringBefore("\n}\n")
        assertFalse(dialog.contains("askDrawnHere("), "the password dialog draws whatever ask it is handed, a fill among them")
        assertTrue(dialog.contains("val title = askTitleFor(use, turnsOnFingerprint, forExport)"), "with the title by its use")
        val overVault = file.substringAfter("internal fun AskAgainDialog(").substringBefore("\n}\n")
        assertTrue(overVault.contains("if (!askDrawnHere(ask.use)) return"), "over the open vault a fill is still not drawn")
        assertFalse(askDrawnHere(SecretUse.FILL))
    }

    @Test
    fun theSettingsRowNamesFilling() {
        assertEquals("Ask before showing, copying or filling", UiText.ph(Placeholder.ASK_SETTING_ROW).shown())
        val setting = src("AskAgainScreens.kt").substringAfter("internal fun AskAgainSetting(").substringBefore("\n}\n")
        assertTrue(setting.contains("Say(UiText.ph(Placeholder.ASK_SETTING_ROW), Modifier.weight(1f))"), "the row says it")
    }

    @Test
    fun theLineUnderTheRowNamesFilling() {
        assertEquals(
            "andvari asks you to confirm it's you before it shows, copies or fills a password or other secret. After you do, it won't ask again for 30 seconds.",
            askSettingExplanation().shown(),
        )
        assertEquals(UiText.ph(Placeholder.ASK_SETTING_LINE_MASTER).shown(), askSettingExplanation().shown())
        val setting = src("AskAgainScreens.kt").substringAfter("internal fun AskAgainSetting(").substringBefore("\n}\n")
        assertTrue(setting.contains("Quiet(askSettingExplanation())"), "the line stands under the row")
    }
}
