package io.silencelen.andvari.app.autofill

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.BrowserTrustLines
import io.silencelen.andvari.app.BrowserTrustShown
import io.silencelen.andvari.app.browserTrustShown
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.AutofillPageDrawn
import io.silencelen.andvari.app.trust.DrawnForReading
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.core.client.autofill.BrowserCertPins
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The autofill page's trust part for the browser of the last fill request, one case each: the offer and its press only
 * where ApprovedBrowsers.approve can succeed (no pin for the id, and the install vouched); a pinned id that does not carry
 * its pin gets "This is not {0}" and the line that says why, with no press; an install that is not vouched gets its own
 * line with no press; an approval made for another signer gets the changed-signer warning and the line that says what it
 * may mean, then a quiet outlined press, never the first-time line. Only the first-time offer has the filled main press.
 * On the whole page, the case is judged against the signer installed now, never the one the last request logged, and the
 * press approves nothing there: it opens the trust screen for that browser.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusTrustOfferCasesTest {
    private val unpinned = BrowserCertPins.TABLE.entries.first { it.value.isEmpty() }.key
    private val pinned = BrowserCertPins.TABLE.entries.first { it.value.isNotEmpty() }.key
    private val seen = "aa".repeat(32)
    private val other = "bb".repeat(32)
    private val firstTime = "andvari doesn't recognize Firefox's app signature, so it won't fill web logins there. If this is your own browser, trust it on this device:"
    private val signerChangedLine = "An update usually keeps a browser's signer, so this may be a different app using Firefox's name. Trust it again only if the update came from Firefox's maker, such as through your phone's app store, not from a file or a link."
    private val notThisBrowserLine = "An app using Firefox's name isn't signed by Firefox's maker. andvari won't fill here, and it can't be trusted on this device."

    private val screen = File("src/main/kotlin/io/silencelen/andvari/app/AutofillStatusScreen.kt").readText()

    /** The source of [shown]'s own branch in the trust part, up to the next case; empty when it has no branch of its own. */
    private fun branch(shown: BrowserTrustShown): String =
        screen.substringAfter("internal fun BrowserTrustLines(").substringBefore("\n}\n")
            .substringAfter("BrowserTrustShown.${shown.name} ->", "").substringBefore("BrowserTrustShown.")

    private val filledPress = Regex("""(?<!Outlined)Button\(onClick = onTrust\)""")

    private fun drawn(shown: BrowserTrustShown, onTrust: () -> Unit = {}) = DrawnForReading(1f) { BrowserTrustLines(shown, "Firefox", onTrust) }

    private fun presses(d: DrawnForReading): List<String> =
        d.nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.mapNotNull { DrawnForReading.textOf(it) }

    private fun lines(d: DrawnForReading): List<String> = d.nodes(merged = false).mapNotNull { DrawnForReading.textOf(it) }

    @Test
    fun anUnpinnedVouchedBrowserNeverApprovedIsOfferedTrustWithItsPress() {
        assertTrue(BrowserCertPins.TABLE.getValue(unpinned).isEmpty())
        assertEquals(BrowserTrustShown.OFFER, browserTrustShown(unpinned, seen, null, vouched = true))
        var trusted = 0
        val d = drawn(BrowserTrustShown.OFFER) { trusted++ }
        d.node(firstTime)
        assertEquals(listOf("Trust Firefox on this device"), presses(d))
        val press = d.nodes(merged = true).single { it.config.getOrNull(SemanticsActions.OnClick) != null }
        press.config[SemanticsActions.OnClick].action!!.invoke()
        assertEquals(1, trusted)
    }

    @Test
    fun aPinnedIdIsNotThisBrowserWithNoPressVouchedOrNot() {
        for (vouched in listOf(true, false)) {
            assertEquals(BrowserTrustShown.NOT_THIS_BROWSER, browserTrustShown(pinned, seen, null, vouched), "vouched=$vouched")
        }
        val d = drawn(BrowserTrustShown.NOT_THIS_BROWSER)
        d.node("This is not Firefox")
        assertEquals(emptyList(), presses(d), "no press: a pinned id is never trusted by a press")
        val all = lines(d)
        assertEquals(listOf("This is not Firefox", notThisBrowserLine), all, "the line that says why, right under the label")
        assertFalse(all.contains(firstTime))
    }

    @Test
    fun anInstallThatIsNotVouchedGetsItsLineAndNoPress() {
        assertEquals(BrowserTrustShown.NOT_VOUCHED, browserTrustShown(unpinned, seen, null, vouched = false))
        assertEquals(BrowserTrustShown.NOT_VOUCHED, browserTrustShown(unpinned, seen, other, vouched = false), "nor after an approval for another signer")
        val d = drawn(BrowserTrustShown.NOT_VOUCHED)
        d.node("andvari trusts only browsers installed from Google Play or that came with your phone, so it won't fill web logins in Firefox.")
        assertEquals(emptyList(), presses(d))
        assertFalse(lines(d).contains(firstTime))
    }

    @Test
    fun anApprovalForAnotherSignerWarnsBeforeThePressNeverTheFirstTimeLine() {
        assertEquals(BrowserTrustShown.SIGNER_CHANGED, browserTrustShown(unpinned, seen, other, vouched = true))
        val d = drawn(BrowserTrustShown.SIGNER_CHANGED)
        val all = lines(d)
        assertTrue(all.indexOf("Firefox's signer changed") in 0 until all.indexOf("Trust Firefox on this device"), "the warning before the press: $all")
        assertEquals(listOf("Firefox's signer changed", signerChangedLine, "Trust Firefox on this device"), all, "the label, the line under it, then the press")
        assertFalse(all.contains(firstTime), "never the first-time line")
        assertEquals(listOf("Trust Firefox on this device"), presses(d))
    }

    @Test
    fun onlyTheFirstTimeOfferHasTheFilledMainPress() {
        val signer = branch(BrowserTrustShown.SIGNER_CHANGED)
        assertTrue("OutlinedButton(onClick = onTrust)" in signer && !filledPress.containsMatchIn(signer), "a changed signer gets the quiet outlined press: $signer")
        val offer = branch(BrowserTrustShown.OFFER)
        assertTrue(filledPress.containsMatchIn(offer) && "OutlinedButton" !in offer, "an unknown signature keeps the filled press: $offer")
    }

    @Test
    fun theLinesUnderTheLabelsAreInQuietInkTheLabelsInWarningInk() {
        val signer = branch(BrowserTrustShown.SIGNER_CHANGED).lines()
        assertTrue(signer.single { "AUTOFILL_DIAG_SIGNER_CHANGED," in it }.contains("color = warning"), "the changed-signer label stays in warning ink")
        assertTrue(signer.single { "AUTOFILL_DIAG_SIGNER_CHANGED_LINE" in it }.contains("color = quiet"), "its line is in quiet ink, not red")
        val notThis = branch(BrowserTrustShown.NOT_THIS_BROWSER).lines()
        assertTrue(notThis.single { "AUTOFILL_DIAG_NOT_THIS_BROWSER," in it }.contains("color = warning"), "the label stays in warning ink")
        assertTrue(notThis.single { "AUTOFILL_DIAG_NOT_THIS_BROWSER_LINE" in it }.contains("color = quiet"), "its line is in quiet ink, not red")
    }

    @Test
    fun theSignerChangedScreensNoLongerSayAnUpdateAlwaysKeepsItsSigner() {
        fun said(file: String) = File("src/main/kotlin/io/silencelen/andvari/app/autofill/$file").readText().replace(Regex("\"\\s*\\+\\s*\""), "")
        val trust = said("TrustBrowserActivity.kt")
        val fill = said("AppFillConfirmActivity.kt")
        for (text in listOf(trust, fill)) assertFalse("A real update keeps its signer" in text, "no screen says an update always keeps its signer")
        assertTrue(
            "This browser's signer changed since you trusted it. An update usually keeps the signer, so this may be a different app using the same name. Trust it again only if the update came from the browser's maker, such as through your phone's app store, not from a file or a link." in trust,
            "the trust screen's changed-signer line",
        )
        assertTrue(
            "This app's signer changed since you last allowed it. An update usually keeps the signer, so this may be a different app using the same name. Fill only if the update came from the app's maker, such as through your phone's app store, not from a file or a link." in fill,
            "the fill confirm screen's changed-signer line",
        )
    }

    // ---- the whole page: what it judges by, and where its press goes ----

    private val trustPress = "Trust Firefox on this device"
    private val trustedLine = "You trust Firefox on this device. Open your sign-in form again and try autofill."

    /**
     * A look-alike under Firefox's id asked to fill and its signer was logged; it was then removed and the store's own
     * build of Firefox installed. Returns the logged signer and the installed one, which differ.
     */
    private fun lookAlikeLoggedThenStoreBuildInstalled(rig: BrowserTrustRig): Pair<String, String> {
        val firefox = BrowserTrustRig.FIREFOX
        rig.install(firefox, BrowserTrustRig.Source.PACKAGE_INSTALLER, rig.cert("a look-alike's own certificate"))
        val logged = rig.digestOf(firefox)
        AutofillDebugLog.record(
            rig.ctx,
            AutofillDebugLog.FillEvent(ts = 1_000L, origin = "service", reason = "NO_URI_MATCH", pkg = firefox, trust = "NO_PIN_DIGEST", observedDigest = logged),
        )
        AutofillDebugLog.awaitWrites()
        rig.install(firefox, BrowserTrustRig.Source.PLAY_STORE, rig.cert("the store's own build of the browser"))
        val installed = rig.digestOf(firefox)
        assertNotEquals(logged, installed, "rig: the logged signer is not the installed one")
        return logged to installed
    }

    private fun onThePage(body: (BrowserTrustRig, String, String) -> Unit) {
        val rig = BrowserTrustRig()
        rig.setUp()
        try {
            rig.openVault()
            val (logged, installed) = lookAlikeLoggedThenStoreBuildInstalled(rig)
            shadowOf(RuntimeEnvironment.getApplication()).clearNextStartedActivities()
            body(rig, logged, installed)
        } finally {
            AutofillDebugLog.forget(rig.ctx)
            AutofillDebugLog.awaitWrites()
            rig.tearDown()
        }
    }

    @Test
    fun aLoggedSignerThatIsNotTheInstalledOneIsNeverApprovedThePressOpensTheTrustScreen() = onThePage { rig, _, installed ->
        val page = AutofillPageDrawn()
        try {
            assertTrue(firstTime in page.texts(), "never approved: the first-time offer: ${page.texts()}")
            assertTrue(page.press(trustPress), "the press is drawn: ${page.texts()}")
            assertNull(ApprovedBrowsers.approvedDigest(rig.ctx, BrowserTrustRig.FIREFOX), "the page approves nothing itself")
            val started = assertNotNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity, "the press opens a window")
            assertEquals(TrustBrowserActivity::class.java.name, started.component?.className, "the trust screen")
            assertEquals(BrowserTrustRig.FIREFOX, started.getStringExtra(TrustBrowserActivity.EXTRA_PKG), "for that browser")
            // The trust screen approved the signer installed at its tap, and closed: the page says so when it is back.
            assertTrue(ApprovedBrowsers.approve(rig.ctx, BrowserTrustRig.FIREFOX, installed))
            page.backFromAnotherWindow()
            assertTrue(trustedLine in page.texts(), "read again when the page is back: ${page.texts()}")
            assertFalse(trustPress in page.texts(), "no press once trusted")
        } finally {
            page.close()
        }
    }

    @Test
    fun whatThePageShowsIsJudgedAgainstTheSignerInstalledNow() = onThePage { rig, logged, installed ->
        val firefox = BrowserTrustRig.FIREFOX
        // Trusted with the installed signer: trusted, whatever the log says.
        assertTrue(ApprovedBrowsers.approve(rig.ctx, firefox, installed))
        AutofillPageDrawn().run {
            try {
                assertTrue(trustedLine in texts() && trustPress !in texts(), "trusted with the installed signer, no press: ${texts()}")
                assertFalse("Firefox's signer changed" in texts(), "the logged signer is not what is judged")
            } finally { close() }
        }
        // Trusted with the logged signer only: the installed one is a changed signer, and its press still trusts nothing here.
        assertTrue(ApprovedBrowsers.approve(rig.ctx, firefox, logged))
        AutofillPageDrawn().run {
            try {
                assertTrue("Firefox's signer changed" in texts(), "the installed signer is not the one trusted: ${texts()}")
                assertFalse(trustedLine in texts())
                assertTrue(press(trustPress))
                assertEquals(logged, ApprovedBrowsers.approvedDigest(rig.ctx, firefox), "the page changed no approval")
                assertEquals(TrustBrowserActivity::class.java.name, shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity?.component?.className)
            } finally { close() }
        }
        // Nothing installed under the id now: nothing to judge, so no trust part and no press.
        shadowOf(rig.ctx.packageManager).removePackage(firefox)
        assertNull(TrustedBrowsers.observedCertDigest(rig.ctx, firefox), "rig: nothing is installed under the id")
        AutofillPageDrawn().run {
            try {
                val lines = texts()
                assertFalse(trustPress in lines || trustedLine in lines || firstTime in lines || "Firefox's signer changed" in lines, "no trust part: $lines")
            } finally { close() }
        }
    }

    @Test
    fun aBrowserTrustedWithTheSignerSeenSaysSoWithNoPress() {
        assertEquals(BrowserTrustShown.TRUSTED, browserTrustShown(unpinned, seen, seen, vouched = true))
        val d = drawn(BrowserTrustShown.TRUSTED)
        d.node("You trust Firefox on this device. Open your sign-in form again and try autofill.")
        assertEquals(emptyList(), presses(d))
    }

    @Test
    fun theWordsAreTheApprovedOnesByteForByte() {
        val expected = mapOf(
            Placeholder.AUTOFILL_DIAG_NOT_VOUCHED to "andvari trusts only browsers installed from Google Play or that came with your phone, so it won't fill web logins in {0}.",
            Placeholder.AUTOFILL_DIAG_NOT_THIS_BROWSER to "This is not {0}",
            Placeholder.AUTOFILL_DIAG_SIGNER_CHANGED to "{0}'s signer changed",
            Placeholder.AUTOFILL_DIAG_SIGNER_CHANGED_LINE to "An update usually keeps a browser's signer, so this may be a different app using {0}'s name. Trust it again only if the update came from {0}'s maker, such as through your phone's app store, not from a file or a link.",
            Placeholder.AUTOFILL_DIAG_NOT_THIS_BROWSER_LINE to "An app using {0}'s name isn't signed by {0}'s maker. andvari won't fill here, and it can't be trusted on this device.",
        )
        for ((p, words) in expected) assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(p.words!!.toByteArray(Charsets.UTF_8)), p.name)
    }
}
