package io.silencelen.andvari.app.autofill

import android.app.Activity
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.CHROME
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.FIREFOX
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.autofill.BrowserCertPins
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Controls: what the change must leave as it is. Green on today's code.
 *
 * - A browser verified by its pinned certificate fills as today.
 * - A browser the Play Store installed, or shipped with the phone, once approved, fills as today: in the service's
 *   answer and in the "Unlock andvari" result.
 * - A signer change after an approval still refuses: no fill, the trust row asks again, and the card's tap refuses
 *   when the signer changes under it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class VerifiedBrowsersStillFillTest {
    private val rig = BrowserTrustRig()
    private val ctx get() = rig.ctx

    @Before
    fun setUp() = rig.setUp()

    @After
    fun tearDown() = rig.tearDown()

    private fun vault(): BrowserTrustRig.Vault = rig.openVault().also {
        rig.addLogin(it, "Bank", "me@example.com", "pw-bank", "https://bank.example")
        rig.addLogin(it, "Mail", "you@example.com", "pw-mail", "https://mail.example")
    }

    private fun assertFillsTheBankOnly(case: String, filled: List<String>) {
        assertTrue("pw-bank" in filled && "me@example.com" in filled, "$case: the site's login fills: $filled")
        assertFalse("pw-mail" in filled || "you@example.com" in filled, "$case: another site's login fills: $filled")
    }

    @Test
    fun aBrowserVerifiedByItsPinnedCertificateFillsAsToday() {
        // A test cannot install an app carrying Chrome's real certificate (only its digest is known), so this control
        // runs the pin rule on the pinned digest itself and hands its verdict to DatasetBuilder for both answers, as
        // the service and the unlock do with the live verdict. A row the value gate guards is not run here: a gate that
        // reads the browser's trust again would find no Chrome installed.
        val pin = BrowserCertPins.TABLE.getValue(CHROME).first()
        val trusted = TrustedBrowsers.decide(CHROME, listOf(pin), null)
        assertTrue(trusted, "the pinned signer is trusted with no approval")
        val v = vault()
        val form = rig.pageLoginForm(CHROME, "bank.example")
        for (throughApp in listOf(false, true)) {
            val case = if (throughApp) "Chrome, result" else "Chrome, direct"
            val r = DatasetBuilder.buildUnlockedResponse(
                ctx, ContentFill.offersFor(v.content, form, trusted), form, trusted, inlineRequest = null, throughApp = throughApp,
            ) { id -> ContentFill.release(v.content, id) }
            val rows = rig.datasets(r)
            assertEquals(1, rows.size, "$case: one row, the site's login")
            val row = rows.single()
            if (rig.carriesValues(row)) {
                assertFillsTheBankOnly(case, rig.texts(row))
            } else {
                assertNotNull(BrowserTrustSeam.valueGateOf(row), "$case: the row has no value and no value gate: it fills nothing")
            }
        }
    }

    @Test
    fun anApprovedBrowserFromTheStoreOrShippedWithThePhoneFillsAsToday() {
        var v = vault()
        for ((pkg, source) in listOf(FIREFOX to Source.PLAY_STORE, "com.sec.android.app.sbrowser" to Source.PREINSTALLED)) {
            rig.install(pkg, source, rig.cert("the real $pkg"))
            // Today's rule allows both installs. Should the seam's rule not allow one, it is held to the refusal.
            val allowed = BrowserTrustSeam.installVouched(ctx, pkg)
            assertEquals(allowed, BrowserTrustSeam.approve(ctx, pkg, rig.digestOf(pkg)), "$pkg as $source: approved exactly when the rule allows")
            assertEquals(allowed, TrustedBrowsers.isTrusted(ctx, pkg))
            val direct = BrowserTrustSeam.directResponse(ctx, v.content, rig.pageLoginForm(pkg, "bank.example"))
            val afterUnlock = BrowserTrustSeam.unlockResult(ctx, v.content, rig.pageLoginForm(pkg, "bank.example"))
            if (allowed) {
                // Each pick is covered by a fill unlock for this page, as after the autofill unlock: its one fill.
                val page = rig.pageLoginForm(pkg, "bank.example")
                v = rig.fillUnlock(v, page)
                assertFillsTheBankOnly("$pkg as $source, direct", rig.fillsOnPick(direct))
                v = rig.fillUnlock(v, page)
                assertFillsTheBankOnly("$pkg as $source, after unlock", rig.fillsOnPick(afterUnlock))
            } else {
                rig.assertAppStyle("$pkg as $source, direct", direct)
                rig.assertAppStyle("$pkg as $source, after unlock", afterUnlock)
            }
            ApprovedBrowsers.clearAll(ctx)
        }
    }

    @Test
    fun aSignerChangeAfterTheApprovalStillRefuses() {
        val v = vault()
        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("the browser's first signer"))
        val approved = rig.digestOf(FIREFOX)
        val allowed = BrowserTrustSeam.installVouched(ctx, FIREFOX)
        assertEquals(allowed, BrowserTrustSeam.approve(ctx, FIREFOX, approved), "approved exactly when the rule allows")
        // Today's rule allows the store's browser. A rule that allows no approval at all leaves no approval whose
        // signer could change: the refusal is then the approval's own (above).
        if (!allowed) return
        // An update signed by another key (or another app installed under the id).
        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("a later signer"))
        assertFalse(TrustedBrowsers.isTrusted(ctx, FIREFOX), "another signer is not trusted")
        assertEquals(ApprovedBrowsers.Offer.SIGNER_CHANGED, ApprovedBrowsers.offer(FIREFOX, rig.digestOf(FIREFOX), approved))
        val direct = BrowserTrustSeam.directResponse(ctx, v.content, rig.pageLoginForm(FIREFOX, "bank.example"))
        rig.assertAppStyle("signer changed, direct", direct)
        assertTrue(rig.isTrustRow(rig.datasets(direct).single()), "the trust row asks again")
        rig.assertAppStyle("signer changed, after unlock", BrowserTrustSeam.unlockResult(ctx, v.content, rig.pageLoginForm(FIREFOX, "bank.example")))

        // The card read the later signer; the signer changes again before the tap: nothing is approved, nothing filled.
        val out = BrowserTrustSeam.openCardAndTapTrust(ctx, FIREFOX, rig.pageLoginForm(FIREFOX, "bank.example")) {
            rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("a third signer"))
        }
        assertFalse(out.finishedAtOnce, "the card is shown")
        assertEquals(approved, ApprovedBrowsers.approvedDigest(ctx, FIREFOX), "the stored approval is the first one, unchanged")
        assertNotEquals(Activity.RESULT_OK, out.resultCode)
        assertFalse(TrustedBrowsers.isTrusted(ctx, FIREFOX))
    }
}
