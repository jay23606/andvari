package io.silencelen.andvari.app.autofill

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.view.autofill.AutofillId
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.client.autofill.FieldKind
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.fakes.RoboIntentSender
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The "Trust {browser}" row of an earlier fill request stays live after a later request in the same browser: each row
 * carries its own PendingIntent, so tapping the earlier row still opens the trust card for the form it was built for.
 * The trust card's own checks are unchanged: it starts only from andvari, and an intent without a readable browser
 * finishes at once with nothing trusted and no fill.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class TrustRowStaysLiveTest {
    private val browser = "org.mozilla.firefox"
    private var nextId = 2000

    private fun id(): AutofillId =
        AutofillId::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(nextId++)

    private fun loginForm(): ParsedForm =
        ParsedForm(listOf(FieldOf(id(), FieldKind.USERNAME, webDomain = null), FieldOf(id(), FieldKind.PASSWORD, webDomain = null)), browser)

    /**
     * The browser as the Play Store installed it (the Play package a system app): the trust row is offered only to an
     * install the Play Store made or the phone shipped with.
     */
    @Before
    fun installTheStoresBrowser() {
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        fun put(pkg: String, system: Boolean, installer: String?, cert: String) {
            val signing = SigningInfo().also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature(cert.toByteArray()))) }
            pm.installPackage(
                PackageInfo().apply {
                    packageName = pkg
                    applicationInfo = ApplicationInfo().apply {
                        packageName = pkg
                        flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0
                    }
                    signingInfo = signing
                },
            )
            pm.setInstallSourceInfo(pkg, installer, installer)
        }
        put(AppFillGate.PLAY_INSTALLER, system = true, installer = null, cert = "the store's own certificate")
        put(browser, system = false, installer = AppFillGate.PLAY_INSTALLER, cert = "a store build of the browser")
    }

    /** One fill request in an untrusted known browser, as the service answers it: the trust row and nothing else. */
    private fun trustRow(form: ParsedForm): PendingIntent {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(TrustedBrowsers.installVouched(context, browser), "rig: the store's browser is installed")
        val response = assertNotNull(
            DatasetBuilder.buildUnlockedResponse(context, emptyList(), form, trusted = false, inlineRequest = null, throughApp = false) { null },
        )
        @Suppress("UNCHECKED_CAST")
        val datasets = FillResponse::class.java.getMethod("getDatasets").invoke(response) as List<Dataset>
        assertEquals(1, datasets.size, "the trust row alone")
        val sender = Dataset::class.java.getMethod("getAuthentication").invoke(datasets.single())
        return (sender as RoboIntentSender).pendingIntent
    }

    @Test
    fun twoRequestsInARowLeaveBothRowsLiveAndTheFirstStillStartsTheTrustCardForItsOwnForm() {
        val first = loginForm()
        val second = loginForm()
        val one = trustRow(first)
        val two = trustRow(second)

        assertNotEquals(one, two, "each row has its own PendingIntent")
        assertNotEquals(shadowOf(one).requestCode, shadowOf(two).requestCode)
        assertFalse(shadowOf(one).isCanceled, "the later request does not cancel the earlier row")
        assertFalse(shadowOf(two).isCanceled)
        for (pi in listOf(one, two)) {
            assertTrue(shadowOf(pi).flags and PendingIntent.FLAG_MUTABLE != 0, "the system adds the request to the launch")
            assertEquals(0, shadowOf(pi).flags and PendingIntent.FLAG_ONE_SHOT, "never one-shot")
        }

        // Tapping the earlier row starts the trust card, bound to the earlier form and not to the later one.
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.clearNextStartedActivities()
        one.send()
        val started = assertNotNull(app.nextStartedActivity, "the earlier row still starts something")
        assertEquals(TrustBrowserActivity::class.java.name, started.component?.className)
        assertEquals(browser, started.getStringExtra(TrustBrowserActivity.EXTRA_PKG))
        val bound = assertNotNull(FillBinding.resolve(started), "its baked form reads back")
        assertEquals(first.fields.map { it.id }, bound.fields.map { it.id })
    }

    @Test
    fun manyRowsInOneProcessNeverShareARequestCode() {
        val codes = (1..20).map { shadowOf(trustRow(loginForm())).requestCode }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun theTrustCardStillRefusesAnIntentWithNoBrowserOrABrowserItCannotRead() {
        val context = RuntimeEnvironment.getApplication()
        // The manifest's own grant (the card hides other apps' overlays), which the unit tests do not merge.
        shadowOf(context).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        val noBrowser = Robolectric.buildActivity(TrustBrowserActivity::class.java, Intent(context, TrustBrowserActivity::class.java)).create().get()
        assertTrue(noBrowser.isFinishing, "no browser named: nothing is shown")
        assertEquals(Activity.RESULT_CANCELED, shadowOf(noBrowser).resultCode, "and nothing is filled")

        val unread = Intent(context, TrustBrowserActivity::class.java).putExtra(TrustBrowserActivity.EXTRA_PKG, "org.mozilla.fenix")
        val unknown = Robolectric.buildActivity(TrustBrowserActivity::class.java, unread).create().get()
        assertTrue(unknown.isFinishing, "a browser whose signer cannot be read is never offered")
        assertEquals(Activity.RESULT_CANCELED, shadowOf(unknown).resultCode)
    }

    private fun code(path: String): String = File("src/main/$path").readText()
        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .lines().joinToString("\n") { it.substringBefore("//") }

    @Test
    fun theTrustCardsIdentityChecksAreUnchanged() {
        // Only andvari can start it; the refill takes the baked form only, and only for the browser baked beside it.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val entry = manifest.substringAfter("android:name=\"io.silencelen.andvari.app.autofill.TrustBrowserActivity\"").substringBefore("/>")
        assertTrue(entry.contains("android:exported=\"false\""))
        val activity = code("kotlin/io/silencelen/andvari/app/autofill/TrustBrowserActivity.kt")
        assertTrue(activity.contains("val form = FillBinding.resolve(intent)?.takeIf { it.appPackage == pkg }"))
        assertTrue(activity.contains("TrustedBrowsers.observedCertDigest(applicationContext, pkg) != digest || !ApprovedBrowsers.approve(applicationContext, pkg, digest)"))
        // The row's request code is no longer the browser's package hash.
        val db = code("kotlin/io/silencelen/andvari/app/autofill/DatasetBuilder.kt")
        val trust = db.substring(db.indexOf("private fun trustBrowserDataset("), db.indexOf("fun lockedPresentation("))
        assertFalse(trust.contains("appPackage.hashCode()"))
    }
}
