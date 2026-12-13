package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.app.autofill.AppSaveGateRig.Companion.BANK
import io.silencelen.andvari.app.autofill.AppSaveGateRig.Companion.NEW
import io.silencelen.andvari.app.autofill.AppSaveGateRig.Companion.OLD
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent.Companion.PERSONAL_VAULT_ID
import io.silencelen.andvari.core.client.autofill.AppFillGate
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * On the phone, end to end from the system's save sheet to the vault: a login typed in an app the fill gate would not
 * fill without asking never replaces the saved password of that app's login by itself. The gate asks about an app
 * signed by another certificate than the one this phone allowed before, an app installed from anywhere but the Play
 * Store and not shipped with the phone, and a package nothing is installed under (known only by its name). Anything can
 * be installed under a real app's package on a phone where the real app is not, and type that app's user name.
 *
 * So the save sheet's tap writes nothing to the login: no new password, no history entry, no change queued. The capture
 * waits in the list of logins to check as the update step, naming the app (its label and package) and the login.
 *
 * Every case is chosen by asking the gate ([AppSaveGateSeam.gateVerdict]), the same function the fill asks.
 *
 * Controls: an app the gate fills without asking (from the Play Store, shipped with the phone, or allowed before with
 * the same signer) still replaces by itself, as today; a new login from any app is saved by itself (it replaces
 * nothing); a browser's page login for a site it is not verified for is still never queued.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class UnverifiedAppSaveWaitsForThePersonTest {
    private val rig = AppSaveGateRig()
    private val ctx get() = rig.ctx

    @Before
    fun setUp() = rig.setUp()

    @After
    fun tearDown() = rig.tearDown()

    @Test
    fun theRigsCasesAreWhatTheGateSays() {
        // Control of the rig, read with the product's own gate: which cases it fills without asking.
        val asked = HashMap<String, AppFillGate.Verdict?>()
        for (case in rig.cases()) {
            case.arrange()
            asked[case.name] = AppSaveGateSeam.gateVerdict(ctx, BANK)
            val id = AppIdentityLookup.lookup(ctx, BANK)
            assertEquals(case.label == null, id.lookupFailed, "rig: ${case.name}: whether anything is installed under the package")
            if (case.label != null) assertEquals(case.label, id.label, "rig: ${case.name}: the label the phone reads")
            AppSignerBindings.clearAll(ctx)
            rig.uninstall(BANK)
        }
        val silent = asked.filterValues { it == AppFillGate.Verdict.SILENT }.keys
        val notSilent = asked.filterValues { it != AppFillGate.Verdict.SILENT }.keys
        assertTrue(asked.values.none { it == null }, "rig: the gate judges the bank's package in every case: $asked")
        assertTrue(silent.size >= 3, "rig: the Play Store, the phone's own and the same signer allowed before: $asked")
        assertTrue(notSilent.size >= 6, "rig: too few cases the gate asks about: $asked")
        assertTrue(asked.values.any { it == AppFillGate.Verdict.CONFIRM_SIGNER_CHANGED }, "rig: one case is another signer than the one allowed before: $asked")
        assertTrue(notSilent.any { it.startsWith("not installed") }, "rig: a package nothing is installed under is asked about: $asked")
    }

    // ---- 1: the save sheet alone replaces nothing for an app the gate asks about ----

    @Test
    fun aSaveFromAnAppTheGateAsksAboutNeverReplacesThePasswordOnTheSheetAlone() {
        val ran = rig.eachCase(silent = false) { case ->
            for (offline in listOf(false, true)) {
                val name = "${case.name}, offline $offline"
                val v = rig.vault(offline = offline)
                assertEquals(AutofillSave.Outcome.QUEUED, rig.saveOnTheSheet(v), "$name: the capture is kept for the person")
                rig.appReads(v)

                assertEquals(OLD, rig.password(v), "$name: the saved password was replaced by itself")
                assertEquals(emptyList(), v.c.passwordHistory(v.login!!), "$name: a history entry was added")
                assertEquals(emptySet(), v.c.waitingChanges(PERSONAL_VAULT_ID), "$name: a change was queued")
                assertEquals(emptyList(), v.c.state.appliedSaves, "$name: listed as saved by itself")

                val listed = v.c.state.pendingSaves
                assertEquals(1, listed.size, "$name: the capture waits as one step: $listed")
                val step = assertNotNull(AppSaveGateSeam.stepOf(listed.single()), "$name: the listed capture is not the update step")
                assertEquals(BANK, step.appPackage, "$name: the step names the app's package")
                assertEquals(case.label, step.appLabel, "$name: the step names the app by the label the phone read")
                assertEquals("Bank", step.login, "$name: the step names the saved login")
            }
        }
        assertTrue(ran >= 6, "rig: too few cases the gate asks about: $ran")
    }

    // ---- 4: control, the gate's fill without asking ----

    @Test
    fun aSaveFromAnAppTheGateFillsWithoutAskingStillReplacesInOneTap() {
        val ran = rig.eachCase(silent = true) { case ->
            val v = rig.vault()
            assertEquals(AutofillSave.Outcome.QUEUED, rig.saveOnTheSheet(v), "${case.name}: queued")
            rig.appReads(v)
            assertEquals(NEW, rig.password(v), "${case.name}: replaced by itself, as today")
            assertEquals(OLD, v.c.previousPassword(v.login!!, 0), "${case.name}: the old password is in the history")
            assertEquals(setOf(v.login), v.c.waitingChanges(PERSONAL_VAULT_ID), "${case.name}: one change queued")
            assertEquals("Bank", v.c.state.appliedSaves.single().replaced, "${case.name}: listed as saved by itself, with its undo")
            assertEquals(emptyList(), v.c.state.pendingSaves, "${case.name}: nothing waits")
        }
        assertTrue(ran >= 3, "rig: too few cases the gate fills without asking: $ran")
    }

    // ---- 5: a new login replaces nothing ----

    @Test
    fun aNewLoginFromAnAppTheGateAsksAboutIsSavedInOneTapAndTouchesNoOtherLogin() {
        val ran = rig.eachCase(silent = false) { case ->
            val v = rig.vault(offline = false)
            assertEquals(AutofillSave.Outcome.QUEUED, rig.saveOnTheSheet(v, user = "other@example.com"), "${case.name}: queued")
            rig.appReads(v)
            assertEquals(OLD, rig.password(v), "${case.name}: the existing login keeps its password")
            assertEquals(emptyList(), v.c.passwordHistory(v.login!!), "${case.name}: the existing login gets no history entry")
            val row = v.c.state.appliedSaves.single()
            assertNull(row.replaced, "${case.name}: saved as a new login, listed with its undo")
            assertEquals(emptyList(), v.c.state.pendingSaves, "${case.name}: nothing waits")
            val added = v.c.state.items.single { it.itemId != v.login }
            assertEquals(NEW, v.c.revealSecret(added.itemId, SecretField.PASSWORD), "${case.name}: the new login holds what was typed")
        }
        assertTrue(ran >= 6, "rig: too few cases the gate asks about: $ran")
    }

    // ---- 1, the browser case: control, a page login for a site the browser is not verified for is never queued ----

    @Test
    fun aBrowsersPageLoginForASiteItIsNotVerifiedForIsNeverQueuedAndChangesNothing() {
        for (browser in listOf("org.mozilla.firefox", "com.example.browser")) {
            for (source in AppSaveGateRig.Source.entries) {
                rig.install(browser, source, rig.cert("a browser under $browser"), label = "Browser")
                assertTrue(!TrustedBrowsers.isTrusted(ctx, browser), "rig: $browser is not a verified browser")
                val v = rig.vault(address = "https://bank.example")
                val page = SavedCredentials(
                    username = AppSaveGateRig.USER, password = NEW, webDomain = "bank.example", appPackage = browser, webScheme = "https", webPage = true,
                )
                val outcome = AppSaveGateSeam.saveFromSheet(ctx, v.queue, rig.crypto, page, rig.signedIn, v.c.nowMs)
                assertNotEquals(AutofillSave.Outcome.QUEUED, outcome, "$browser, $source: queued")
                assertTrue(v.queue.entries().isEmpty(), "$browser, $source: something was queued")
                rig.appReads(v)
                assertEquals(OLD, rig.password(v), "$browser, $source: the site's password changed")
                assertEquals(emptyList(), v.c.state.pendingSaves, "$browser, $source: something is listed")
                rig.uninstall(browser)
            }
        }
    }
}
