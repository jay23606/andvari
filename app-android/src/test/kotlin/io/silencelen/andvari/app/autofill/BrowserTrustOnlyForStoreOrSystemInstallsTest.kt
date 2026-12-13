package io.silencelen.andvari.app.autofill

import android.app.Activity
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.CHROME
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.FIREFOX
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.UNPINNED_BROWSERS
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.autofill.AppFillGate
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Trust {browser}" is offered, and an approval is accepted, only for an app under a browser's id that the Play Store
 * installed or that is a system app. A browser id with no pinned certificate is only a name: on a phone without that
 * browser, any app can be installed under it and report any web address for its fields. Approving such an app makes it
 * a verified browser, which is handed the values of every login whose site it claims, without a pick (the trust card's
 * own refill does exactly that). So an app under a browser id that came from anywhere else is never offered the trust
 * row, its trust card has no Trust button, an approval for it is refused with nothing stored, and the card's tap hands
 * nothing back.
 *
 * Which installs may be trusted is the seam's rule ([BrowserTrustSeam.installVouched]); every case here is chosen by
 * asking it, so a stricter rule changes the seam alone.
 *
 * Controls: an install the rule allows is offered the row and can be approved as today.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class BrowserTrustOnlyForStoreOrSystemInstallsTest {
    private val rig = BrowserTrustRig()
    private val ctx get() = rig.ctx

    @Before
    fun setUp() = rig.setUp()

    @After
    fun tearDown() = rig.tearDown()

    private fun takenId(pkg: String) = rig.cert("an app that took the id $pkg")

    private fun vaultWithABankLogin(): BrowserTrustRig.Vault = rig.openVault().also {
        rig.addLogin(it, "Bank", "me@example.com", "pw-bank", "https://bank.example")
        rig.addLogin(it, "Mail", "me@example.com", "pw-mail", "https://mail.example")
    }

    /** Every refusal test runs at least these: an APK opened from the downloads is never trusted, under any rule. */
    private fun assertSomeRan(ran: Int) = assertTrue(ran >= UNPINNED_BROWSERS.size, "rig: too few installs the rule refuses: $ran")

    @Test
    fun theRigsInstallSourcesAreWhatTheySay() {
        // Control of the rig, read with the product's own lookup: the flags and installers are what each source means;
        // and the seam's rule is never looser than "the Play Store installed it, or a system app".
        for (source in Source.entries) {
            rig.install(FIREFOX, source, takenId(FIREFOX))
            val id = AppIdentityLookup.lookup(ctx, FIREFOX)
            assertEquals(source.system, id.system, "$source: system flag")
            assertEquals(source.installer, id.installer, "$source: installer")
            assertEquals(source == Source.PLAY_STORE, AppFillGate.isPlayInstall(id), "$source: a Play install")
            rig.digestOf(FIREFOX)
            if (BrowserTrustSeam.installVouched(ctx, FIREFOX)) assertTrue(source.vouched, "$source: the rule trusts an install from anywhere")
            assertFalse(TrustedBrowsers.isTrusted(ctx, FIREFOX), "$source: never approved, so not trusted")
        }
    }

    @Test
    fun anAppFromAnywhereElseUnderABrowserIdIsNeverOfferedTheTrustRow() {
        val v = vaultWithABankLogin()
        assertSomeRan(rig.eachInstall(UNPINNED_BROWSERS, wanted = false, { takenId(it) }) { pkg, source ->
            val case = "$pkg installed as $source"
            for ((answer, r) in listOf(
                "direct" to BrowserTrustSeam.directResponse(ctx, v.content, rig.pageLoginForm(pkg, "bank.example")),
                "after unlock" to BrowserTrustSeam.unlockResult(ctx, v.content, rig.pageLoginForm(pkg, "bank.example")),
            )) {
                assertTrue(rig.datasets(r).none { rig.isTrustRow(it) }, "$case, $answer: the trust row is offered")
                rig.assertAppStyle("$case, $answer", r)
            }
        })
    }

    @Test
    fun theTrustCardHasNoTrustButtonForAnAppFromAnywhereElse() {
        assertSomeRan(rig.eachInstall(UNPINNED_BROWSERS, wanted = false, { takenId(it) }) { pkg, source ->
            assertFalse(BrowserTrustSeam.cardOffersTrust(ctx, pkg), "$pkg installed as $source: the card offers Trust")
        })
    }

    @Test
    fun anApprovalForAnAppFromAnywhereElseIsRefusedAndNothingIsStored() {
        assertSomeRan(rig.eachInstall(UNPINNED_BROWSERS, wanted = false, { takenId(it) }) { pkg, source ->
            val case = "$pkg installed as $source"
            assertFalse(BrowserTrustSeam.approve(ctx, pkg, rig.digestOf(pkg)), "$case: the approval was accepted")
            assertNull(ApprovedBrowsers.approvedDigest(ctx, pkg), "$case: an approval was stored")
            assertFalse(TrustedBrowsers.isTrusted(ctx, pkg), "$case: it is trusted")
        })
    }

    @Test
    fun theTrustCardsTapForAnAppFromAnywhereElseTrustsNothingAndHandsBackNothing() {
        vaultWithABankLogin()
        // The vault is open, so a refill is possible: what the card hands back is up to the card alone.
        assertIs<ContentFillSession.Access.Open>(ContentFillSession.access(ctx))
        val ran = rig.eachInstall(listOf(FIREFOX), wanted = false, { takenId(it) }) { pkg, source ->
            val case = "installed as $source"
            val out = BrowserTrustSeam.openCardAndTapTrust(ctx, pkg, rig.pageLoginForm(pkg, "bank.example"))
            assertNull(ApprovedBrowsers.approvedDigest(ctx, pkg), "$case: the tap stored an approval")
            assertNotEquals(Activity.RESULT_OK, out.resultCode, "$case: the card handed a refill back")
            assertEquals(emptyList(), rig.fillsOnPick(out.refill), "$case: the refill fills something")
            assertFalse(TrustedBrowsers.isTrusted(ctx, pkg), "$case: it is trusted after the tap")
        }
        assertTrue(ran >= 1, "rig: no install the rule refuses")
    }

    @Test
    fun anAppThatIsNotAVerifiedBrowserGetsAtMostOneRowWithNoValue() {
        // Control: what every unverified case gets today, and must still get after the change. Unapproved, from the
        // store or shipped with the phone; and Chrome's id carrying a certificate that is not Chrome's.
        val v = vaultWithABankLogin()
        val cases = listOf(
            Triple(FIREFOX, Source.PLAY_STORE, rig.cert("a store build of the browser")),
            Triple("com.sec.android.app.sbrowser", Source.PREINSTALLED, rig.cert("a browser shipped with the phone")),
            Triple(CHROME, Source.PLAY_STORE, takenId(CHROME)),
        )
        for ((pkg, source, signer) in cases) {
            rig.install(pkg, source, signer)
            for (domain in listOf("bank.example", "mail.example")) {
                rig.assertAppStyle("$pkg as $source on $domain, direct", BrowserTrustSeam.directResponse(ctx, v.content, rig.pageLoginForm(pkg, domain)))
                rig.assertAppStyle("$pkg as $source on $domain, after unlock", BrowserTrustSeam.unlockResult(ctx, v.content, rig.pageLoginForm(pkg, domain)))
            }
        }
    }

    @Test
    fun anInstallTheRuleAllowsIsStillOfferedTheRowAndCanBeApproved() {
        // Control: today's behaviour, kept, for every install the seam's rule allows (with today's rule: the Play
        // Store's and the phone's own browsers).
        val v = vaultWithABankLogin()
        rig.eachInstall(UNPINNED_BROWSERS, wanted = true, { rig.cert("the real $it") }) { pkg, source ->
            val case = "$pkg installed as $source"
            val rows = rig.datasets(BrowserTrustSeam.directResponse(ctx, v.content, rig.pageLoginForm(pkg, "bank.example")))
            assertEquals(1, rows.size, "$case: one row")
            assertTrue(rig.isTrustRow(rows.single()), "$case: the trust row")
            assertTrue(BrowserTrustSeam.cardOffersTrust(ctx, pkg), "$case: the card offers Trust")
            val d = rig.digestOf(pkg)
            assertTrue(BrowserTrustSeam.approve(ctx, pkg, d), "$case: the approval is accepted")
            assertEquals(d, ApprovedBrowsers.approvedDigest(ctx, pkg), "$case: it is stored with its signer")
            assertTrue(TrustedBrowsers.isTrusted(ctx, pkg), "$case: and trusted")
        }
    }

    @Test
    fun theTrustCardsTapApprovesExactlyWhenTheRuleAllows() {
        // Control: the card's own tap for the store's browser stores the approval for the signer it showed when the
        // rule allows that install (today it does), and nothing when it does not.
        rig.openVault()
        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("a store build of the browser"))
        val allowed = BrowserTrustSeam.installVouched(ctx, FIREFOX)
        BrowserTrustSeam.openCardAndTapTrust(ctx, FIREFOX, rig.pageLoginForm(FIREFOX, "bank.example"))
        assertEquals(if (allowed) rig.digestOf(FIREFOX) else null, ApprovedBrowsers.approvedDigest(ctx, FIREFOX))
        assertEquals(allowed, TrustedBrowsers.isTrusted(ctx, FIREFOX))
    }
}
