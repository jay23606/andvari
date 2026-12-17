package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.SecretUse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fingerprint ask's words, byte for byte, and where each is said. */
class FingerprintAskWordsTest {
    private fun words(p: Placeholder): String = UiText.ph(p).shown()

    @Test
    fun theWordsAreTheApprovedOnes() {
        assertEquals("Confirm it's you to turn this on", words(Placeholder.ASK_TITLE_SETTING_ON))
        assertEquals("Confirm with fingerprint or face", words(Placeholder.ASK_FINGERPRINT_ROW))
        assertEquals(
            "When andvari asks you to confirm it's you before it shows, copies or fills something, you can use your fingerprint or face instead of your master password.",
            words(Placeholder.ASK_FINGERPRINT_LINE),
        )
        assertEquals("Confirm it's you with your fingerprint or face next time?", words(Placeholder.ASK_FINGERPRINT_OFFER))
        assertEquals("andvari can't use your fingerprint or face for this anymore, so it asks for your master password.", words(Placeholder.ASK_KEY_GONE))
        assertEquals("Turn on", words(Placeholder.TURN_ON))
        assertEquals("Not now", words(Placeholder.NOT_NOW))
        assertEquals("You can change this any time in Settings.", words(Placeholder.QUICK_UNLOCK_OFFER_CHANGE_LATER))
        for (p in listOf(Placeholder.ASK_TITLE_SETTING_ON, Placeholder.ASK_FINGERPRINT_ROW, Placeholder.ASK_FINGERPRINT_LINE, Placeholder.ASK_FINGERPRINT_OFFER)) {
            assertTrue(words(p).all { it.code in 0x20..0x7e }, "$p: plain ASCII")
            assertTrue(!UiText.ph(p).isPlaceholder, "$p: words, not a placeholder")
        }
    }

    @Test
    fun theAskToTurnItOnHasItsOwnTitleAndNoLine_whateverItsUse() {
        for (use in SecretUse.entries) {
            assertEquals(words(Placeholder.ASK_TITLE_SETTING_ON), askTitleFor(use, turnsOnFingerprint = true)?.shown(), "$use")
            assertNull(askLineFor(use, turnsOnFingerprint = true), "$use: no 30-second line")
            assertEquals(askTitle(use)?.shown(), askTitleFor(use, turnsOnFingerprint = false)?.shown(), "$use: every other ask keeps its title")
            assertEquals(askLine(use)?.shown(), askLineFor(use, turnsOnFingerprint = false)?.shown(), "$use: and its line")
        }
        val dialog = FingerprintAskRig.main("AskAgainScreens.kt").substringAfter("internal fun AskPasswordDialog(").substringBefore("\n}\n")
        assertTrue("val title = askTitleFor(use, turnsOnFingerprint, forExport)" in dialog, "the dialog takes the title by the rule")
        assertTrue("askLineFor(use, turnsOnFingerprint, opensGrace)?.let {" in dialog, "and the line")
        val overVault = FingerprintAskRig.main("AskAgainScreens.kt").substringAfter("internal fun AskAgainDialog(").substringBefore("\n}\n")
        assertTrue("turnsOnFingerprint = ask.turnsOnFingerprint" in overVault, "the dialog over the open vault hands on whether the ask turns it on")
    }

    @Test
    fun theSwitchRowSaysItsLabelAndItsLine() {
        val row = FingerprintAskRig.main("FingerprintAskScreens.kt").substringAfter("internal fun FingerprintAskSetting(").substringBefore("\n}\n")
        assertTrue("Say(UiText.ph(Placeholder.ASK_FINGERPRINT_ROW), Modifier.weight(1f))" in row, "the label beside the switch")
        assertTrue("Quiet(UiText.ph(Placeholder.ASK_FINGERPRINT_LINE))" in row, "the line under it")
        assertTrue(row.indexOf("ASK_FINGERPRINT_ROW") < row.indexOf("ASK_FINGERPRINT_LINE"))
    }
}
