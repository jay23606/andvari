package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lines that waited for words and now carry the proposed words, byte for byte as the fixture holds them (one line
 * per placeholder: its name, a tab, its words; written by the wording tool from the wording page, never retyped).
 */
class ProposedWordsInPlaceTest {
    private val rows: List<Pair<String, String>> =
        File("src/test/resources/proposed-words-1.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    @Test
    fun everyLineCarriesTheProposedWordsByteForByte() {
        assertEquals(50, rows.size, "one fixture row per line put in")
        for ((name, words) in rows) {
            val p = Placeholder.valueOf(name)
            assertEquals(words, p.words, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(p.words!!.toByteArray(Charsets.UTF_8)), name)
        }
    }

    @Test
    fun aLineWithWordsIsNoLongerShownAsAPlaceholder() {
        for ((name, _) in rows) {
            val shown = UiText.ph(Placeholder.valueOf(name), "a", "b", "c")
            assertFalse(shown.isPlaceholder, name)
            assertFalse('⟦' in shown.shown(), name)
        }
    }

    /** The second set: the Android lines that waited after the first, and the keys made for lines drawn without one. */
    private val more: List<Pair<String, String>> =
        File("src/test/resources/proposed-words-4.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    private fun entry(name: String): Placeholder? = Placeholder.entries.firstOrNull { it.name == name }

    @Test
    fun everyLineOfTheSecondSetCarriesTheProposedWordsByteForByte() {
        assertEquals(21, more.size, "one fixture row per line put in")
        for ((name, words) in more) {
            val p = entry(name)
            assertNotNull(p, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(p.words?.toByteArray(Charsets.UTF_8)), name)
            val shown = UiText.ph(p, "a", "b")
            assertFalse(shown.isPlaceholder, name)
            assertFalse('⟦' in shown.shown(), name)
        }
    }

    @Test
    fun everySignInButtonSaysTheSharedCodesSignIn() {
        assertNull(entry("SIGN_IN_BUTTON"), "no line of the app's own for the button")
        for ((file, uses) in listOf("AccountEntryScreens.kt" to 4, "LinkAndRecoveryScreens.kt" to 2)) {
            val screen = File("src/main/kotlin/io/silencelen/andvari/app/trust/$file").readText()
            assertFalse("SIGN_IN_BUTTON" in screen, file)
            assertEquals(uses, Regex("""UiText\.of\(CopyKey\.SERVER_SIGN_IN\)""").findAll(screen).count(), file)
        }
    }

    @Test
    fun eachVerdictOfTheCheckRunIsAButtonWithItsOwnWords() {
        assertNull(entry("HEALTH_VERDICT"), "no one line that takes the verdict's code word")
        val screen = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultHealthScreens.kt").readText()
        assertFalse("Placeholder.HEALTH_VERDICT," in screen, "the code word is not filled into a line")
        val buttons = CHECK_VERDICTS.map { v -> assertNotNull(entry("HEALTH_VERDICT_" + v.uppercase()), v) }
        for (b in buttons) {
            val words = assertNotNull(b.words, b.name)
            assertFalse('{' in words, b.name)
            assertEquals(words, more.single { it.first == b.name }.second)
        }
        assertEquals(4, buttons.map { it.words }.toSet().size, "four different buttons")
    }

    @Test
    fun theNewMasterPasswordsStrengthLinesAreKeysThatCarryTheirWords() {
        val hints = File("src/main/kotlin/io/silencelen/andvari/app/MainActivity.kt").readText()
            .substringAfter("fun MasterPasswordStrengthHints(").substringBefore("\n}\n")
        for (name in listOf("STRENGTH_TOO_WEAK", "STRENGTH_WEAKER_THAN_IT_LOOKS", "STRENGTH_LABEL", "STRENGTH_NON_ASCII")) {
            val p = assertNotNull(entry(name), name)
            assertEquals(more.single { it.first == name }.second, p.words, name)
            assertTrue("Placeholder.$name" in hints, "$name is drawn from its key")
        }
        assertFalse(Regex("""Text\("[^"]""").containsMatchIn(hints), "no line is written into the drawing")
        val tooWeak = assertNotNull(entry("STRENGTH_TOO_WEAK")?.words)
        assertEquals(tooWeak.replace("{0}", "fair"), UiText.ph(Placeholder.valueOf("STRENGTH_TOO_WEAK"), "fair").shown())
    }

    /** The third set: the filling messages and the line above the approval of a new device. */
    private val third: List<Pair<String, String>> =
        File("src/test/resources/proposed-words-5.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    @Test
    fun everyLineOfTheThirdSetCarriesTheProposedWordsByteForByte() {
        assertEquals(8, third.size, "one fixture row per line put in")
        for ((name, words) in third) {
            val p = assertNotNull(entry(name), name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(p.words?.toByteArray(Charsets.UTF_8)), name)
            assertFalse(UiText.ph(p, "Pixel", "android").isPlaceholder, name)
        }
    }

    @Test
    fun theApprovalNamesTheDeviceAndThePressesOnShow() {
        assertNotNull(entry("DEVICE_LINK_APPROVE")?.words)
        val shown = UiText.ph(Placeholder.valueOf("DEVICE_LINK_APPROVE"), "Pixel", "android").shown()
        assertTrue("Pixel (android)" in shown && '{' !in shown, shown)
        assertNull(entry("DEVICE_LINK_APPROVE_OR_BIOMETRIC"), "the line that named a fingerprint-or-face press is gone with the press")
        val screen = File("src/main/kotlin/io/silencelen/andvari/app/trust/DevicesScreens.kt").readText()
        assertTrue(
            "Say(UiText.ph(Placeholder.DEVICE_LINK_APPROVE, host.deviceName, host.platform.wireName))" in screen,
            "the one approval line, whatever quick unlock says",
        )
    }

    @Test
    fun linesThePageSaysShouldNotExistAreGone() {
        for (name in listOf(
            "RESERVED_COPY", "TROUBLE", "PUNYCODE_CAUTION", "HTTP_CAUTION", "RECOVERY_CHOICE_SELECTED",
            "TAKEOVER_BODY_SHOWN", "ACCOUNT_ID", "PASSWORD_CHANGED_QUICK_UNLOCK",
        )) assertNull(entry(name), name)
        val settings = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
        val changed = settings.substringAfter("fun passwordChangedLines(").substringBefore("\n)\n")
        assertTrue("quickUnlockStateLine(account.quickUnlock)" in changed, "quick unlock's own state line still says it")
    }

    @Test
    fun thePreparingLineGetsTheBarePercentSoThePercentSignIsSaidOnce() {
        val words = rows.single { it.first == "PROVING_WORK" }.second
        assertTrue(words.endsWith("{0}%"), words)
        assertEquals(words.replace("{0}", "40"), UiText.ph(Placeholder.PROVING_WORK, "40").shown())
        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/AccountEntryScreens.kt").readText()
        assertFalse("workPercent}%\"" in screens, "the screen passes the number alone")
    }
}
