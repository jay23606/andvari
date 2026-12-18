package io.silencelen.andvari.app.autofill

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FormKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rig of the browser trust and lock tests (no placeholder; the seam is [BrowserTrustSeam]).
 *
 * - Apps are installed on Robolectric's PackageManager with a made-up certificate (a byte string: the product only
 *   ever hashes it), an install source and a system flag, so every product check reads them through the same
 *   PackageManager calls it makes on a phone. The Play Store package and the system's package installer are installed
 *   as system apps, as on a phone with Play.
 * - The vault is the app's one session: a fake engine's session unlocked and set as [TrustSeam]'s model (as the other
 *   autofill tests do), so every activity that reads the vault reads this one.
 * - A response is read through the hidden getters the other autofill tests use (getDatasets, getFieldValues,
 *   getAuthentication).
 *
 * Passwords are short, made-up words; addresses are under example domains.
 */
internal class BrowserTrustRig {
    val ctx: Context get() = RuntimeEnvironment.getApplication()

    private val builtField = TrustSeam::class.java.getDeclaredField("built").also { it.isAccessible = true }

    fun setUp() {
        builtField.set(TrustSeam, null)
        // The manifest's own grant (the trust card hides other apps' overlays), which the unit tests do not merge.
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        putApp(SYSTEM_INSTALLER, system = true, installer = null, signer = cert("the system's package installer"))
        putApp(AppFillGate.PLAY_INSTALLER, system = true, installer = null, signer = cert("the store's own certificate"))
    }

    fun tearDown() {
        builtField.set(TrustSeam, null)
        runCatching { ApprovedBrowsers.clearAll(ctx) }
    }

    // ---- Apps on the phone ----

    /** How an app came to be on the phone. [vouched]: the Play Store installed it, or it is a system app. */
    enum class Source(val system: Boolean, val installer: String?, val vouched: Boolean) {
        /** Installed by the Play Store (a system app on this phone). */
        PLAY_STORE(false, AppFillGate.PLAY_INSTALLER, true),

        /** Shipped with the phone: a system app, no installer recorded. */
        PREINSTALLED(true, null, true),

        /** An APK opened from the downloads: the system's own package installer (itself a system app) installed it. */
        PACKAGE_INSTALLER(false, BrowserTrustRig.SYSTEM_INSTALLER, false),

        /** Installed over a debugging bridge or by a tool that records no installer. */
        NO_INSTALLER(false, null, false),

        /** Installed by another store, an ordinary app. */
        ANOTHER_STORE(false, "com.example.otherstore", false),

        /** A phone with no real Play: an ordinary app took the Play Store's package name and installed this one. */
        LOOK_ALIKE_PLAY(false, AppFillGate.PLAY_INSTALLER, false),
    }

    /** A made-up certificate: [text]'s bytes. */
    fun cert(text: String): Signature = Signature(text.toByteArray())

    /** Installs (or replaces) [pkg] as [source] says, signed by [signer]. */
    fun install(pkg: String, source: Source, signer: Signature) {
        // The Play package is a system app except on the look-alike's phone.
        putApp(AppFillGate.PLAY_INSTALLER, system = source != Source.LOOK_ALIKE_PLAY, installer = null, signer = cert("the store's own certificate"))
        putApp(pkg, source.system, source.installer, signer)
    }

    private fun putApp(pkg: String, system: Boolean, installer: String?, signer: Signature) {
        val signing = SigningInfo().also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(signer)) }
        val info = PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg
                flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0
            }
            signingInfo = signing
        }
        val pm = shadowOf(ctx.packageManager)
        pm.installPackage(info)
        pm.setInstallSourceInfo(pkg, installer, installer)
    }

    /**
     * Installs each of [pkgs] as each [Source] in turn (signed by [signer]) and runs [body] for the installs that the
     * seam's [BrowserTrustSeam.installVouched] answers [wanted] for, clearing every approval after each. Returns how
     * many ran. The tests choose their cases through the seam's rule, never through [Source.vouched], so the rule can
     * be swapped in the seam alone.
     */
    fun eachInstall(pkgs: List<String>, wanted: Boolean, signer: (String) -> Signature, body: (String, Source) -> Unit): Int {
        var ran = 0
        for (pkg in pkgs) for (source in Source.entries) {
            install(pkg, source, signer(pkg))
            if (BrowserTrustSeam.installVouched(ctx, pkg) != wanted) continue
            body(pkg, source)
            ran++
            ApprovedBrowsers.clearAll(ctx)
        }
        return ran
    }

    /** The digest the trust card shows and an approval stores, for what is installed under [pkg] now. */
    fun digestOf(pkg: String): String = assertNotNull(TrustedBrowsers.observedCertDigest(ctx, pkg), "the rig installed $pkg with a readable signer")

    // ---- The vault ----

    class Vault(val api: FakeAppApi, val model: TrustModel, val content: VaultContent)

    /** An account unlocked on this phone, set as the app's one session. */
    fun openVault(): Vault {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        builtField.set(TrustSeam, m)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return Vault(api, m, assertNotNull(api.content))
    }
    /**
     * [v]'s vault locked and opened again by a fill unlock bound to [form]'s requester, as the autofill unlock does: its
     * one fill covers [form]'s next pick, and only that one. Returns the vault as now open (the new opening's content).
     */
    fun fillUnlock(v: Vault, form: ParsedForm): Vault {
        v.api.lock()
        runBlocking { v.api.unlockForFilling(assertNotNull(v.api.snapshot.locked), FakeScenes.PASSWORD, fillRequester(form)) }
        v.model.onSnapshot(v.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, v.api.snapshot.phase, "rig: the fill unlock opened the vault")
        return Vault(v.api, v.model, assertNotNull(v.api.content))
    }

    /** No account on this phone (signed out, or after a wipe that ended the session), set as the app's one session. */
    fun signedOutSession() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.FIRST_RUN)
        builtField.set(TrustSeam, TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }))
    }

    private fun VaultContent.personal(): String = assertNotNull(vaultsForNewItems().firstOrNull { it.personal }).vaultId

    fun addLogin(v: Vault, name: String, user: String, password: String, address: String) {
        val c = v.content
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, user, password, listOf(address), "", "", false), c.personal()) })
    }

    fun addCard(v: Vault, name: String, number: String) {
        val c = v.content
        assertEquals(ActionResult.Ok, runBlocking { c.saveCard(null, CardInput(name, "Holder", number, "07", "2031", "987", "90210", "", false), c.personal()) })
    }

    // ---- Forms ----

    private var nextId = 9300

    private fun id(): AutofillId = AutofillId::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(nextId++)

    /** A native sign-in screen of [pkg]. */
    fun appLoginForm(pkg: String): ParsedForm {
        val user = FieldOf(id(), FieldKind.USERNAME, null, autofillType = TEXT)
        return ParsedForm(listOf(user, FieldOf(id(), FieldKind.PASSWORD, null, autofillType = TEXT)), pkg, focusedId = user.id)
    }

    /** A sign-in page that [pkg] (a browser, or something under a browser's id) says is at [domain]. */
    fun pageLoginForm(pkg: String, domain: String): ParsedForm {
        val user = FieldOf(id(), FieldKind.USERNAME, domain, autofillType = TEXT, webScheme = "https", isHtml = true)
        val pass = FieldOf(id(), FieldKind.PASSWORD, domain, autofillType = TEXT, webScheme = "https", isHtml = true)
        return ParsedForm(listOf(user, pass), pkg, focusedId = user.id)
    }

    /** A checkout page at [domain] in [pkg], the focus on the card number. */
    fun pageCardForm(pkg: String, domain: String): ParsedForm {
        fun f(kind: FieldKind) = FieldOf(id(), kind, domain, autofillType = TEXT, webScheme = "https", isHtml = true)
        val pan = f(FieldKind.CC_NUMBER)
        return ParsedForm(emptyList(), pkg, ccFields = listOf(pan, f(FieldKind.CC_CSC), f(FieldKind.CC_EXP)), formKind = FormKind.CARD, focusedId = pan.id)
    }

    // ---- Reading a response ----

    @Suppress("UNCHECKED_CAST")
    fun datasets(r: FillResponse?): List<Dataset> =
        if (r == null) emptyList() else (FillResponse::class.java.getMethod("getDatasets").invoke(r) as List<Dataset>?).orEmpty()

    @Suppress("UNCHECKED_CAST")
    fun values(d: Dataset): List<AutofillValue?> = (Dataset::class.java.getMethod("getFieldValues").invoke(d) as List<AutofillValue?>?).orEmpty()

    /** Every text value [d] holds itself. */
    fun texts(d: Dataset): List<String> = values(d).filterNotNull().filter { it.isText }.map { it.textValue.toString() }

    fun carriesValues(d: Dataset): Boolean = values(d).any { it != null }

    /** What [d]'s tap opens, when it has an authentication. */
    fun launchOf(d: Dataset): String? {
        val sender = Dataset::class.java.getMethod("getAuthentication").invoke(d) ?: return null
        return shadowOf((sender as org.robolectric.fakes.RoboIntentSender).pendingIntent).savedIntent?.component?.className
    }

    fun isTrustRow(d: Dataset): Boolean = launchOf(d) == TrustBrowserActivity::class.java.name

    /**
     * The text values one pick of [d] would fill while the vault is open: the values the row holds itself, or, for a
     * row guarded by andvari's value gate, what the gate hands back now. The same answer before and after the change,
     * so a control written with it holds on both.
     */
    fun fillsOnPick(d: Dataset): List<String> {
        if (carriesValues(d)) return texts(d)
        val gate = BrowserTrustSeam.valueGateOf(d) ?: return emptyList()
        return BrowserTrustSeam.runGate(gate).dataset?.let { texts(it) }.orEmpty()
    }

    /** Every text value any row of [r] would fill on a pick. */
    fun fillsOnPick(r: FillResponse?): List<String> = datasets(r).flatMap { fillsOnPick(it) }

    /**
     * The result an app that is not a verified browser gets: at most one row, and that row carries no value and is
     * not a value row in disguise (no value gate behind it). Never a row that fills the domain the app claims.
     */
    fun assertAppStyle(case: String, r: FillResponse?) {
        val rows = datasets(r)
        assertTrue(rows.size <= 1, "$case: at most one row, got ${rows.size}")
        for (d in rows) {
            assertTrue(values(d).all { it == null }, "$case: a row carries values: ${texts(d)}")
            assertNull(BrowserTrustSeam.valueGateOf(d), "$case: a row opens a way to values")
        }
        assertEquals(emptyList(), fillsOnPick(r), "$case: a pick fills something")
    }

    companion object {
        const val TEXT = 1 // View.AUTOFILL_TYPE_TEXT

        /** The system's own package installer (the installer of an APK opened from the downloads). */
        const val SYSTEM_INSTALLER = "com.google.android.packageinstaller"

        /** Browser ids with no pinned certificate, which today's code lets the person approve. */
        val UNPINNED_BROWSERS = listOf("org.mozilla.firefox", "com.brave.browser", "com.sec.android.app.sbrowser")

        const val FIREFOX = "org.mozilla.firefox"
        const val CHROME = "com.android.chrome"
    }
}
