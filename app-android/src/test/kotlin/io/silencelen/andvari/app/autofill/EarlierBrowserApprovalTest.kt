package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.FIREFOX
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.autofillTrustRows
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An approval given before the change, to an app under a browser id that the trust rule does not allow (today's rule:
 * neither installed by the Play Store nor a system app), does not survive the update. At the next fill that app is
 * treated as a browser that is not verified: no row that fills, in the service's answer or in an unlock's result. Its
 * stored approval is removed from the store, so the Settings list of trusted browsers no longer shows it, and its trust
 * card does not offer Trust.
 *
 * Control: the same earlier approval for an install the rule allows keeps filling as today.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class EarlierBrowserApprovalTest {
    private val rig = BrowserTrustRig()
    private val ctx get() = rig.ctx

    @Before
    fun setUp() = rig.setUp()

    @After
    fun tearDown() = rig.tearDown()

    private val approvedEarlierCert = { _: String -> rig.cert("an app under the browser's id, approved earlier") }

    private fun vault(): BrowserTrustRig.Vault = rig.openVault().also {
        rig.addLogin(it, "Bank", "me@example.com", "pw-bank", "https://bank.example")
    }

    /** Runs [body] for each install of [FIREFOX] the rule refuses, with the approval an earlier version stored for it. */
    private fun eachRefusedWithAnEarlierApproval(body: (Source) -> Unit) {
        val ran = rig.eachInstall(listOf(FIREFOX), wanted = false, approvedEarlierCert) { pkg, source ->
            BrowserTrustSeam.plantOldApproval(ctx, pkg, rig.digestOf(pkg))
            body(source)
        }
        assertTrue(ran >= 1, "rig: no install the rule refuses")
    }

    @Test
    fun theServicesAnswerToItHasNoRowThatFills() {
        val v = vault()
        eachRefusedWithAnEarlierApproval { source ->
            val r = BrowserTrustSeam.directResponse(ctx, v.content, rig.pageLoginForm(FIREFOX, "bank.example"))
            assertEquals(emptyList(), rig.fillsOnPick(r), "installed as $source: a pick fills the claimed site's login")
            rig.assertAppStyle("installed as $source, direct", r)
            assertFalse(TrustedBrowsers.isTrusted(ctx, FIREFOX), "installed as $source: still a verified browser")
        }
    }

    @Test
    fun theUnlocksResultForItHasNoRowThatFills() {
        val v = vault()
        eachRefusedWithAnEarlierApproval { source ->
            val r = BrowserTrustSeam.unlockResult(ctx, v.content, rig.pageLoginForm(FIREFOX, "bank.example"))
            assertEquals(emptyList(), rig.fillsOnPick(r), "installed as $source: the unlock hands the claimed site's login to the app")
            rig.assertAppStyle("installed as $source, after unlock", r)
        }
    }

    @Test
    fun itsStoredApprovalIsRemovedAndSettingsNoLongerListsIt() {
        val v = vault()
        eachRefusedWithAnEarlierApproval { source ->
            // The next fill, as the service makes it.
            BrowserTrustSeam.directResponse(ctx, v.content, rig.pageLoginForm(FIREFOX, "bank.example"))
            assertNull(ApprovedBrowsers.approvedDigest(ctx, FIREFOX), "installed as $source: the earlier approval is still stored")
            val listed = autofillTrustRows(ApprovedBrowsers.all(ctx), emptyMap()).map { it.pkg }
            assertFalse(FIREFOX in listed, "installed as $source: Settings still lists it as a trusted browser")
            assertFalse(TrustedBrowsers.isTrusted(ctx, FIREFOX), "installed as $source: still trusted")
            assertFalse(BrowserTrustSeam.cardOffersTrust(ctx, FIREFOX), "installed as $source: its card offers Trust again")
        }
    }

    @Test
    fun anEarlierApprovalOfAnInstallTheRuleAllowsKeepsFilling() {
        // Control: today's behaviour, kept, on both answers, for the store's browser while the rule allows it (today it
        // does). Should the rule not allow it, it is held to the refusal instead.
        val v = vault()
        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("a store build of the browser"))
        BrowserTrustSeam.plantOldApproval(ctx, FIREFOX, rig.digestOf(FIREFOX))
        val allowed = BrowserTrustSeam.installVouched(ctx, FIREFOX)
        for ((answer, r) in listOf(
            "direct" to BrowserTrustSeam.directResponse(ctx, v.content, rig.pageLoginForm(FIREFOX, "bank.example")),
            "after unlock" to BrowserTrustSeam.unlockResult(ctx, v.content, rig.pageLoginForm(FIREFOX, "bank.example")),
        )) {
            if (allowed) {
                // The pick is covered by a fill unlock for this page, as after the autofill unlock: its one fill.
                rig.fillUnlock(v, rig.pageLoginForm(FIREFOX, "bank.example"))
                val filled = rig.fillsOnPick(r)
                assertTrue("pw-bank" in filled && "me@example.com" in filled, "$answer: the store's approved browser fills its site's login: $filled")
            } else {
                rig.assertAppStyle("$answer, not allowed by the rule", r)
            }
        }
        assertEquals(allowed, TrustedBrowsers.isTrusted(ctx, FIREFOX))
    }
}
