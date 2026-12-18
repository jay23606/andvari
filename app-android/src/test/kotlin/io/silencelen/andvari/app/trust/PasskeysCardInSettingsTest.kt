package io.silencelen.andvari.app.trust

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import io.silencelen.andvari.app.ExternalExcursion
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings' passkeys card: none at all while the build's passkey switch is off (it is on in every build); with it on,
 * on Android 14 and later the title, the line and the press that opens Android's own setting (a line under it when the
 * phone can't open it), and on Android 10 to 13 the title and the line for those versions, with no press. The words of
 * the item row and the card are the approved ones, byte for byte.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PasskeysCardInSettingsTest {
    private fun ph(t: UiText?): Placeholder = assertIs<UiText.Ph>(t).placeholder

    @Test
    fun noCardAtAllWhileTheSwitchIsOff() {
        for (sdk in listOf(29, 33, 34, 35)) assertNull(passkeysCard(sdk, switchOn = false, openFailed = false), "sdk $sdk")
        // The unit tests run without the app's resources, so the switch is read where the build sets it.
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("\nval PASSKEYS_ENABLED = true\n"), "the build's passkey switch is on in every build")
        assertEquals(1, gradle.split("val PASSKEYS_ENABLED").size - 1, "one line sets the switch")
        assertTrue(gradle.contains("resValue(\"bool\", \"passkeys_switch\", PASSKEYS_ENABLED.toString())"))
        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
        assertTrue(screens.substringAfter("internal fun passkeysSwitchOn(").substringBefore("\n\n").contains("getBoolean(com.silencelen.andvari.R.bool.passkeys_switch)"))
        assertTrue(screens.substringAfter("internal fun PasskeysCard(").substringBefore("\n}\n").contains("passkeysCard(android.os.Build.VERSION.SDK_INT, passkeysSwitchOn(context), failed) ?: return"))
    }

    /**
     * The retired testing property stops the build whatever its value (true, false or none), from the command line or
     * any other place Gradle reads properties from, so a call that asks for passkeys off never gets an ON build unawares.
     * It is named once, in the refusal, which stands before the switch.
     */
    @Test
    fun theRetiredTestingPropertyStopsTheBuild_whateverItsValue() {
        val gradle = File("build.gradle.kts").readText()
        assertEquals(1, gradle.split("\"andvari.passkeysForTesting\"").size - 1, "the retired name is named once")
        val refusal = "\nval retiredPasskeysProperty = \"andvari.passkeysForTesting\"\n" +
            "if (gradle.startParameter.projectProperties.containsKey(retiredPasskeysProperty) || project.hasProperty(retiredPasskeysProperty)) {\n" +
            "    throw GradleException("
        assertEquals(1, gradle.split(refusal).size - 1, "one refusal, for any value and any source")
        assertEquals(4, gradle.split("retiredPasskeysProperty").size - 1, "declared once, then read only by the refusal and its message")
        assertTrue(gradle.indexOf(refusal) < gradle.indexOf("\nval PASSKEYS_ENABLED = true\n"), "the refusal stands before the switch")
    }

    @Test
    fun withTheSwitchOn_android14AndLaterShowTheTitleTheLineAndThePress() {
        for (sdk in listOf(34, 35, 36)) {
            val card = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = false), "sdk $sdk")
            assertEquals(Placeholder.PASSKEYS_TITLE, ph(card.title))
            assertEquals(Placeholder.PASSKEYS_LINE, ph(card.line))
            assertEquals(Placeholder.PASSKEYS_OPEN, ph(card.press))
            assertNull(card.noSetting)
            val failed = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = true))
            assertEquals(Placeholder.PASSKEYS_LINE, ph(failed.line), "the line stays")
            assertEquals(Placeholder.PASSKEYS_NO_SETTING, ph(failed.noSetting))
        }
    }

    @Test
    fun withTheSwitchOn_android10To13ShowTheTitleAndTheirLine_andNoPress() {
        for (sdk in listOf(29, 30, 33)) {
            val card = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = false), "sdk $sdk")
            assertEquals(Placeholder.PASSKEYS_TITLE, ph(card.title))
            assertEquals(Placeholder.PASSKEYS_BELOW_14, ph(card.line))
            assertNull(card.press)
            assertNull(card.noSetting)
        }
    }

    /**
     * Passkeys are on in every build, so the card has no line saying they are on for testing: the card's view has no
     * such field, the card draws its title and then its line, and the settings screens name no testing line at all.
     */
    @Test
    fun theCardHasNoTestingLine_theTitleThenTheLine() {
        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
        assertFalse("PASSKEYS_TESTING" in screens, "no testing line is drawn")
        assertTrue(
            screens.contains("internal class PasskeysCardView(val title: UiText, val line: UiText, val press: UiText?, val noSetting: UiText?)"),
            "the card's view: its title, its line, the press and the line under it, nothing else",
        )
        val card = screens.substringAfter("internal fun PasskeysCard(").substringBefore("\n}\n")
        assertFalse("testing" in card, "the card draws no testing line")
        val at = listOf("Say(card.title, style = sectionTitleStyle())", "Say(card.line, ").map { card.indexOf(it) }
        assertTrue(at.all { it >= 0 }, "$at")
        assertEquals(at.sorted(), at)
    }

    @Test
    fun thePressOpensAndroidsPasskeySetting_withTheWayBackArmed() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        ExternalExcursion.clear()
        assertTrue(openPasskeySetting(activity))
        val sent = assertNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals("android.settings.CREDENTIAL_PROVIDER", sent.action)
        assertEquals("package:" + activity.packageName, sent.dataString)
        assertTrue(ExternalExcursion.consume(), "leaving for the setting does not lock the vault")
    }

    @Test
    fun aPhoneThatCantOpenTheSetting_saysSo_andDropsTheArm() {
        val refusing = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startActivity(intent: Intent?) = throw ActivityNotFoundException("no such screen")
        }
        ExternalExcursion.clear()
        assertFalse(openPasskeySetting(refusing))
        assertFalse(ExternalExcursion.consume(), "no arm is left for a later backgrounding")
    }

    @Test
    fun theCardSitsAfterTheAutofillCardAndBeforeQuickUnlock() {
        val settings = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
            .substringAfter("internal fun SettingsSections(").substringBefore("\n}\n")
        val at = listOf("SettingsCard { AutofillTrustSection() }", "PasskeysCard()", "SettingsCard { QuickUnlockSection(").map { settings.indexOf(it) }
        assertTrue(at.all { it >= 0 }, "$at")
        assertEquals(at.sorted(), at)
    }

    @Test
    fun theWordsAreTheApprovedOnesByteForByte() {
        val approved = listOf(
            Placeholder.ITEM_PASSKEY to "Passkey",
            Placeholder.ITEM_PASSKEY_CREATED to "Created {0}",
            Placeholder.ITEM_PASSKEY_REMOVE to "Remove passkey",
            Placeholder.ITEM_PASSKEY_REMOVE_CONFIRM to "Remove this passkey?",
            Placeholder.PASSKEYS_TITLE to "Passkeys",
            Placeholder.PASSKEYS_LINE to "andvari can save passkeys in your personal vault and sign you in with them. If you haven't yet, choose andvari for passkeys in Android's settings.",
            Placeholder.PASSKEYS_OPEN to "Use andvari for passkeys",
            Placeholder.PASSKEYS_NO_SETTING to "Couldn't open the setting. Open Android's settings and choose andvari for passkeys.",
            Placeholder.PASSKEYS_BELOW_14 to "Passkeys you saved on other devices show on their logins here, and you can remove them. To sign in with a passkey from andvari, this phone needs Android 14 or later.",
            Placeholder.ITEM_PASSKEY_NOT_USABLE to "You can't sign in with this passkey.",
            Placeholder.PASSKEYS_TESTING to "Passkeys: on for testing",
        )
        for ((p, words) in approved) assertEquals(words, p.words, p.name)
    }
}
