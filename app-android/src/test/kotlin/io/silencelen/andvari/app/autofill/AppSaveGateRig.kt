package io.silencelen.andvari.app.autofill

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import io.silencelen.andvari.app.trust.AndroidSaveQueue
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.FakeVaultContent.Companion.PERSONAL_VAULT_ID
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals

/**
 * The rig of the save gate tests (no placeholder; the seam is [AppSaveGateSeam]).
 *
 * - Apps are installed on Robolectric's PackageManager with a made-up certificate (a byte string: the product only
 *   ever hashes it), a label, an install source and a system flag, so the gate reads them through the same
 *   PackageManager calls it makes on a phone. The Play Store and the system's package installer are system apps, as on
 *   a phone with Play.
 * - The vault is the fake content over a save queue on disk (the phone's own queue class), the same controller and
 *   queue rules as the engine's. Its key is published by a first read, as the app does at unlock.
 * - The cases are chosen by asking the gate ([AppSaveGateSeam.gateVerdict]), never by the rig's own labels.
 *
 * Passwords are short made-up words; addresses are under example domains.
 */
internal class AppSaveGateRig {
    val ctx: Context get() = RuntimeEnvironment.getApplication()
    val crypto = createCryptoProvider()
    private val base: File = Files.createTempDirectory("andvari-app-save-gate").toFile()
    private var queues = 0

    /** A session that takes saves. */
    val signedIn = AutofillSave.SaveSession(null, AutofillSave.Outcome.REFUSED)

    fun setUp() {
        putApp(SYSTEM_INSTALLER, system = true, installer = null, signer = cert("the system's package installer"), label = null)
        putApp(AppFillGate.PLAY_INSTALLER, system = true, installer = null, signer = cert("the store's own certificate"), label = null)
    }

    fun tearDown() {
        runCatching { AppSignerBindings.clearAll(ctx) }
        base.deleteRecursively()
    }

    // ---- Apps on the phone ----

    /** How an app came to be on the phone. */
    enum class Source(val system: Boolean, val installer: String?) {
        /** Installed by the Play Store (a system app on this phone). */
        PLAY_STORE(false, AppFillGate.PLAY_INSTALLER),

        /** Shipped with the phone: a system app, no installer recorded. */
        PREINSTALLED(true, null),

        /** An APK opened from the downloads: the system's own package installer installed it. */
        PACKAGE_INSTALLER(false, SYSTEM_INSTALLER),

        /** Installed over a debugging bridge or by a tool that records no installer. */
        NO_INSTALLER(false, null),

        /** Installed by another store, an ordinary app. */
        ANOTHER_STORE(false, "com.example.otherstore"),

        /** A phone with no real Play: an ordinary app took the Play Store's package name and installed this one. */
        LOOK_ALIKE_PLAY(false, AppFillGate.PLAY_INSTALLER),
    }

    fun cert(text: String): Signature = Signature(text.toByteArray())

    /** The bank's own signer, and the signer of an app that took the bank's package on this phone. */
    val realSigner: Signature get() = cert("the bank's own certificate")
    val takenSigner: Signature get() = cert("an app that took the bank's package")

    /** The digest a remembered fill stores for [signer] (the product's own digest of the certificate). */
    fun digestOf(signer: Signature): String = AppIdentityLookup.signerDigest(listOf(signer.toByteArray()))

    fun install(pkg: String, source: Source, signer: Signature, label: String? = BANK_LABEL) {
        putApp(AppFillGate.PLAY_INSTALLER, system = source != Source.LOOK_ALIKE_PLAY, installer = null, signer = cert("the store's own certificate"), label = null)
        putApp(pkg, source.system, source.installer, signer, label)
    }

    fun uninstall(pkg: String) {
        runCatching { shadowOf(ctx.packageManager).removePackage(pkg) }
    }

    private fun putApp(pkg: String, system: Boolean, installer: String?, signer: Signature, label: String?) {
        val signing = SigningInfo().also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(signer)) }
        val info = PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg
                flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0
                nonLocalizedLabel = label
            }
            signingInfo = signing
        }
        val pm = shadowOf(ctx.packageManager)
        pm.installPackage(info)
        pm.setInstallSourceInfo(pkg, installer, installer)
    }

    /** One way the bank's package can stand on this phone, and the label the gate will read for it (null: none). */
    class Case(val name: String, val label: String?, val arrange: () -> Unit)

    /** Every way the bank's package can stand on this phone that these tests try. */
    fun cases(): List<Case> =
        Source.entries.map { s -> Case("$s, signed by another, never filled before", BANK_LABEL) { install(BANK, s, takenSigner) } } +
            Case("from the downloads, a fill allowed before for the bank's signer, now another", BANK_LABEL) {
                install(BANK, Source.PACKAGE_INSTALLER, takenSigner)
                AppSignerBindings.remember(ctx, BANK, digestOf(realSigner))
            } +
            Case("from the downloads, a fill allowed before for this same signer", BANK_LABEL) {
                install(BANK, Source.PACKAGE_INSTALLER, realSigner)
                AppSignerBindings.remember(ctx, BANK, digestOf(realSigner))
            } +
            Case("not installed: known only by its package", null) { uninstall(BANK) }

    /**
     * Arranges each of [cases] in turn and runs [body] for those whose gate verdict is the fill without asking exactly
     * when [silent]; clears what each arranged. Returns how many ran.
     */
    fun eachCase(silent: Boolean, body: (Case) -> Unit): Int {
        var ran = 0
        for (case in cases()) {
            case.arrange()
            val verdict = AppSaveGateSeam.gateVerdict(ctx, BANK)
            if ((verdict == AppFillGate.Verdict.SILENT) == silent) {
                body(case)
                ran++
            }
            AppSignerBindings.clearAll(ctx)
            uninstall(BANK)
        }
        return ran
    }

    // ---- The vault and the queue ----

    class Vault(val c: FakeVaultContent, val queue: AndroidSaveQueue, val login: String?)

    /**
     * A vault over a fresh queue on disk, holding [address]'s login "Bank" (none with [seed] false), its key published,
     * its clock a minute past the login's last change; offline when [offline], so a write it makes waits in its change
     * queue where it can be read.
     */
    fun vault(address: String = "androidapp://$BANK", seed: Boolean = true, offline: Boolean = true): Vault {
        val queue = AndroidSaveQueue(File(base, "queue-${queues++}"))
        val c = FakeVaultContent(crypto, queue)
        val login = if (seed) c.seedLogin(PERSONAL_VAULT_ID, "Bank", USER, OLD, address) else null
        assertEquals(ActionResult.Ok, runBlocking { c.readSaveQueue() }, "rig: the key the service seals to is published")
        c.nowMs += 60_000
        c.setOffline(offline)
        return Vault(c, queue, login)
    }

    /** The person typed [user] and [password] in [pkg]'s sign-in screen and tapped save on the system's sheet. */
    fun saveOnTheSheet(v: Vault, pkg: String = BANK, user: String = USER, password: String = NEW): AutofillSave.Outcome? =
        AppSaveGateSeam.saveFromSheet(ctx, v.queue, crypto, SavedCredentials(username = user, password = password, webDomain = null, appPackage = pkg), signedIn, v.c.nowMs)

    /** The app reads the queue (at unlock, or when it comes back to the front). */
    fun appReads(v: Vault) = assertEquals(ActionResult.Ok, runBlocking { v.c.readSaveQueue() }, "the queue is read")

    fun password(v: Vault): String? = v.c.revealSecret(v.login!!, SecretField.PASSWORD)

    companion object {
        const val SYSTEM_INSTALLER = "com.google.android.packageinstaller"
        const val BANK = "com.example.bank"
        const val BANK_LABEL = "Example Bank"
        const val USER = "me@example.com"
        const val OLD = "oldpw1"
        const val NEW = "newpw2"
    }
}
