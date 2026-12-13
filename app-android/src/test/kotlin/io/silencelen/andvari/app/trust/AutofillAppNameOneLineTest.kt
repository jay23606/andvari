package io.silencelen.andvari.app.trust

import android.view.autofill.AutofillId
import io.silencelen.andvari.app.autofill.AppFillBinding
import io.silencelen.andvari.app.autofill.ApprovedBrowsers
import io.silencelen.andvari.app.autofill.CardConfirmCard
import io.silencelen.andvari.app.autofill.CardLine
import io.silencelen.andvari.app.autofill.ChooserKind
import io.silencelen.andvari.app.autofill.ChooserList
import io.silencelen.andvari.app.autofill.ConfirmCard
import io.silencelen.andvari.app.autofill.FillRow
import io.silencelen.andvari.app.autofill.LoginLine
import io.silencelen.andvari.app.autofill.TrustCard
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.autofill.AppFillGate
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * On the autofill sheets the app's own label and its installer's label are chosen by whoever made that app, so they stay
 * on one line, cut with an ellipsis, at every text size: a label that wrapped could draw a made-up package name on its
 * second line, right above the real one. Only the vault's own names (a login's or a card's name, the chooser's rows) wrap
 * from the large sizes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutofillAppNameOneLineTest {
    private val identity = AppFillGate.Identity("com.example.notes", APP_LABEL, false, "com.example.store", "ab".repeat(32), installerSystem = false)
    private val bake = AppFillBinding.Bake(identity, AppFillGate.Verdict.CONFIRM, INSTALLER_LABEL, "item-1")
    private val appShown = assertNotNull(AppFillGate.oneLine(APP_LABEL))
    private val installerShown = assertNotNull(AppFillGate.installerLabelLine(identity.installer, INSTALLER_LABEL))

    private fun lines(drawn: DrawnForReading, words: String) = drawn.layout(words).lineCount

    /** The app's label and, where the sheet has one, its installer's label: one line each at [scale]. */
    private fun appLabelsOneLine(drawn: DrawnForReading, sheet: String, scale: Float, installer: Boolean = true) {
        assertEquals(1, lines(drawn, appShown), "$sheet at $scale: the app's label is one line")
        if (installer) assertEquals(1, lines(drawn, installerShown), "$sheet at $scale: the installer's label is one line")
    }

    private fun vaultNameWraps(drawn: DrawnForReading, sheet: String, scale: Float) {
        val laid = drawn.layout(LONG_NAME)
        assertTrue(laid.lineCount > 1, "$sheet at $scale: the vault's own name wraps (${laid.lineCount} line(s))")
    }

    @Test
    fun theLoginConfirmKeepsTheAppsLabelsOnOneLineAndWrapsTheLoginsName() {
        for (scale in SCALES) {
            val drawn = DrawnForReading(scale) { ConfirmCard(bake, LoginLine(LONG_NAME, "jordan"), true, {}, {}) }
            appLabelsOneLine(drawn, "login confirm", scale)
            vaultNameWraps(drawn, "login confirm", scale)
        }
    }

    @Test
    fun theCardConfirmKeepsTheAppsLabelsOnOneLineAndWrapsTheCardsName() {
        for (scale in SCALES) {
            val drawn = DrawnForReading(scale) { CardConfirmCard(bake, CardLine(LONG_NAME, "**** 1111"), true, {}, {}) }
            appLabelsOneLine(drawn, "card confirm", scale)
            vaultNameWraps(drawn, "card confirm", scale)
        }
    }

    @Test
    fun theBrowserTrustCardKeepsTheAppsLabelsOnOneLine() {
        for (scale in SCALES) {
            val drawn = DrawnForReading(scale) {
                TrustCard(identity.pkg, identity, INSTALLER_LABEL, ApprovedBrowsers.Offer.FIRST_TIME, true, {}, {})
            }
            appLabelsOneLine(drawn, "browser trust", scale)
        }
    }

    @Test
    fun theChooserKeepsTheAppsLabelOnOneLineAndWrapsItsRows() {
        val gate = AppFillBinding.AppGate(identity, AppFillGate.Verdict.CONFIRM, INSTALLER_LABEL)
        val rows = listOf(FillRow.Login<AutofillId>("item-1", LONG_NAME, "jordan", emptyList()))
        for (scale in SCALES) {
            val drawn = DrawnForReading(scale) { ChooserList(ChooserKind.LOGINS, gate, rows, emptyMap(), emptyMap(), {}, {}) }
            appLabelsOneLine(drawn, "chooser", scale, installer = false)
            vaultNameWraps(drawn, "chooser", scale)
        }
    }

    private companion object {
        val SCALES = listOf(1.5f, 2f)

        /** A label a sideloaded app could give itself: long enough to wrap at the large sizes, under the escape's cap. */
        const val APP_LABEL = "Example Browser com.example.browser for the family tablet"
        const val INSTALLER_LABEL = "Example Store com.example.store and its official helper"
        const val LONG_NAME = "The family streaming service account for the living room"
    }
}
