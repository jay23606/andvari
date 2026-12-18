package io.silencelen.andvari.app.autofill

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The autofill page's trust offer for the browser of the last fill request is shown only where a trust can succeed: an
 * id with no pinned certificate, installed from Google Play or by the phone itself. A pinned id that does not carry its
 * pin gets the trust row's "This is not {0}" warning with no press; an install that is not vouched gets its own line with
 * no press; an approval made for another signer gets the changed-signer warning before the press, never the first-time
 * line. The case is judged against the signer installed now, never the one the request logged. The page approves
 * nothing itself: its press opens the trust screen, the one way a browser is trusted, which reads the signer again at
 * the tap.
 */
class StatusTrustOfferOnlyWhereItCanTrustTest {
    private val screen = File("src/main/kotlin/io/silencelen/andvari/app/AutofillStatusScreen.kt").readText()

    private fun body(head: String): String = screen.substringAfter(head, "").substringBefore("\n}\n")

    @Test
    fun theOfferIsDecidedByThePinTheInstallAndTheSignerInstalledNow() {
        val rule = body("internal fun browserTrustShown(")
        assertTrue("ApprovedBrowsers.offer(" in rule, "the trust row's own rule decides pinned and changed-signer: $rule")
        assertTrue("vouched" in rule, "an install that is not vouched is told apart: $rule")
        val now = body("internal fun browserTrustNow(")
        assertTrue("TrustedBrowsers.observedCertDigest(context, pkg)" in now, "judged against the signer installed now: $now")
        assertTrue("TrustedBrowsers.installVouched(context, pkg)" in now && "ApprovedBrowsers.approvedDigest(context, pkg)" in now, "the page asks the install and the approval: $now")
        assertFalse("observedDigest" in now, "never the signer the request logged: $now")
        val calls = screen.lines().filter { "browserTrustShown(" in it && "internal fun" !in it }
        assertEquals(1, calls.size, "the page judges in one place: $calls")
        assertTrue("browserTrustShown(pkg, installed," in calls.single(), "with the installed signer: $calls")
    }

    @Test
    fun thePageHoldsNoApprovalOfItsOwnItsPressOpensTheTrustScreen() {
        assertFalse("ApprovedBrowsers.approve(" in screen, "the page approves nothing itself")
        val open = body("internal fun openTrustScreen(")
        assertTrue("TrustBrowserActivity::class.java" in open && "TrustBrowserActivity.EXTRA_PKG, pkg" in open, "the press opens the trust screen for that browser: $open")
        val part = body("internal fun LastRequestTrust(")
        assertTrue("BrowserTrustLines(" in part && "openTrustScreen(ctx, pkg)" in part, "the trust part's press is that: $part")
        val page = body("fun AutofillStatusScreen(")
        assertTrue("LastRequestTrust(" in page && "BrowserTrustLines(" !in page, "the page draws the trust part only through it: $page")
    }
}
