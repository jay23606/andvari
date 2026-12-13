package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Two lines a screen reader needs: the passkeys notice's failure line, which comes after a press, is said once when it
 * appears, politely, and not again on a redraw (a polite live region); and the autofill status screen's back press is
 * named by the app's own Back, wired by its key, not by a word typed into the screen.
 */
class SaidAndNamedByKeyTest {
    private fun src(path: String) = File("src/main/kotlin/io/silencelen/andvari/app/$path").readText()

    @Test
    fun thePasskeysNoticesFailureLineIsSaidPolitelyWhenItAppears() {
        val notice = src("trust/SettingsScreens.kt").substringAfter("internal fun PasskeysDroppedNotice(").substringBefore("\n}\n")
        val failed = notice.lines().single { "Placeholder.PASSKEYS_NO_SETTING" in it }
        assertTrue("if (failed)" in failed, failed)
        assertTrue("semantics { liveRegion = LiveRegionMode.Polite }" in failed, "the failure line is a polite live region: $failed")
    }

    @Test
    fun theAutofillStatusScreensBackPressIsNamedByTheAppsBack() {
        val bar = src("AutofillStatusScreen.kt").substringAfter("navigationIcon = {").substringBefore("\n")
        assertTrue("UiText.ph(Placeholder.BACK).shown()" in bar, "named by the app's Back, by its key: $bar")
        assertFalse("\"back\"" in bar, "no word typed into the screen")
    }

    // The screen needs the app's own view model, which no unit test builds, so the press's name is read from its line.
    @Test
    fun theAutofillStatusScreensRefreshPressIsNamedByCheckAgain() {
        val actions = src("AutofillStatusScreen.kt").substringAfter("actions = {").substringBefore("\n")
        val named = actions.substringAfter("Icon(Icons.Default.Refresh, ").substringBeforeLast(") }")
        assertEquals("UiText.ph(Placeholder.HEALTH_REFRESH).shown()", named, "the refresh press is named by the check-again text, by its key: $actions")
        assertFalse("\"refresh\"" in actions, "no word typed into the screen")
    }
}
