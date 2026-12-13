package io.silencelen.andvari.core.ios

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AutofillVault
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.FillAvailability
import io.silencelen.andvari.core.app.FillCard
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillLogin
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.FillUnlock
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.ScanPdf
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.ServerShare
import io.silencelen.andvari.core.app.SessionController
import io.silencelen.andvari.core.client.session.BiometricHost
import io.silencelen.andvari.core.client.session.HttpClients
import io.silencelen.andvari.core.client.session.KeyValuePrefs
import io.silencelen.andvari.core.client.session.IosClocks
import io.silencelen.andvari.core.client.session.NamespaceStorage
import io.silencelen.andvari.core.client.session.PrefsSessionPersistence
import io.silencelen.andvari.core.client.session.PublishingPrefs
import io.silencelen.andvari.core.client.session.QuickUnlockKeys
import io.silencelen.andvari.core.client.session.SecretStore
import io.silencelen.andvari.core.client.session.SessionPersistence
import io.silencelen.andvari.core.client.session.httpsOnly
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import platform.Foundation.NSData
import platform.Foundation.NSMutableData
import platform.Foundation.NSFileManager
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.UIKit.UIApplication
import platform.UIKit.UIDevice
import kotlin.coroutines.cancellation.CancellationException
import io.silencelen.andvari.core.client.session.SESSION_TOKENS_SECRET

/** The App Group the app shares with its Safari and AutoFill extensions. */
const val IOS_APP_GROUP: String = "group.com.silencelen.andvari"

/** The key in the shared suite that holds the app's server origin. SafariWebExtensionHandler.swift reads the same key. */
const val IOS_APP_SERVER_KEY: String = "appServer"

/**
 * Where the iOS app keeps its state (design 2026-11-09). The app's own state (the server it connects to, who is signed
 * in, the policy mirrors, freshness stamps and identity pins) is in its PRIVATE defaults, and only there is it read. A
 * copy is published to the App Group it shares with its extensions, so the AutoFill extension can unlock with Face ID
 * under the app's own gates; the app never reads that copy back, so an extension that writes to it cannot repoint the
 * app or re-pin it. The quick-unlock blob and its Secure Enclave key and the AutoFill snapshot are in the group too.
 * The session's tokens are never shared: they stay in the app's private Keychain group, whatever this says.
 */
class IosStorageConfig(
    /** The NSUserDefaults suite the app's own state lives in; null for the app's standard (private) defaults. */
    val defaultsSuite: String?,
    /** The Keychain service the session tokens and quick-unlock blobs are stored under. */
    val keychainService: String,
    /** The Keychain access group of the quick-unlock blob and key only; null for the app's default group. */
    val keychainAccessGroup: String?,
    /**
     * The App Group shared with the extensions; null shares nothing. The published copy of the app's state, the server
     * origin ([IOS_APP_SERVER_KEY]) for the Safari extension, the AutoFill snapshot and the save queue are there. The
     * extensions read the copy; the app only writes it.
     */
    val sharedSuite: String?,
) {
    /** The shipping layout: the app's state private, a copy and everything shareable in [IOS_APP_GROUP]. */
    constructor() : this(null, "io.silencelen.andvari", IOS_APP_GROUP, IOS_APP_GROUP)
}

/** What the iOS biometric prompt shows: [reason], or the controller's default when null. */
class IosBiometricHost(val reason: String?) : BiometricHost

/** The hosts iOS dials over plain http, as Android: loopback only, and no NSAllowsLocalNetworking. */
val IOS_CLEARTEXT_EXEMPT_HOSTS: Set<String> = setOf("127.0.0.1")

/**
 * The iOS assembly of [SessionController]: the platform seams over NSUserDefaults, the Keychain, Application
 * Support, the Darwin HTTP engine and the Secure Enclave, published on the main thread.
 */
class IosSessionController private constructor(seams: IosSeams) : SessionController(
    seams.store,
    seams.namespaces,
    seams.http,
    seams.quickKeys,
    IosClocks,
    IOS_CLEARTEXT_EXEMPT_HOSTS,
    Dispatchers.Main,
    { reason -> IosBiometricHost(reason) },
    1_000L,
    seams.serverShare,
    seams.snapshots,
    seams.saveQueue,
    seams.appliedSaves,
    seams.moveMemos,
    seams.pendingSaveLog,
    seams.pendingFiles,
) {
    constructor(config: IosStorageConfig) : this(IosSeams(config))

    constructor() : this(IosStorageConfig())

    /**
     * The app API of the onboarding and trust design (IF-3, [AppApi]) over this controller's session: what the
     * SwiftUI screens for first run, sign-in, links, contacts, shared vaults, devices and recovery are built against.
     * It is an [AppApi] and never a `DesktopAppApi`, so nothing reached from here leads to an operator view or takes
     * a server's setup link (design §9.1).
     *
     * **Always null: the old path's controller has no engine-backed app API.** That API is the new path's and shares
     * nothing with this controller: Swift gets it from [AndvariBridgeApp.app] ([IosAppSeam]); previews and UI tests use
     * [io.silencelen.andvari.core.bridge.AndvariBridge.fakeApp].
     */
    fun appApi(): AppApi? = null

    /**
     * One file of an item, decrypted, for a preview or to save to Files ([readAttachment]): in memory only, as NSData,
     * which the app writes nowhere. The core's copy of the bytes is zeroed once handed over.
     */
    @Throws(CancellationException::class)
    suspend fun openAttachment(itemId: String, attachmentId: String): AttachmentFile {
        val content = readAttachment(itemId, attachmentId)
        val bytes = content.bytes ?: return AttachmentFile(content.name, null, content.error)
        return try {
            AttachmentFile(content.name, bytes.toNSData(), null)
        } finally {
            bytes.fill(0)
        }
    }

    /** Add [data], called [name], to the open editor's item ([addAttachment]): read whole by the app, within the limits. */
    @Throws(CancellationException::class)
    suspend fun addAttachmentData(name: String, data: NSData): ActionResult = addAttachment(name, data.toByteArray())

    /** A scan's pages (each a JPEG, in order) as one PDF, made in memory ([ScanPdf]); null when a page is not a JPEG it can carry. */
    fun scannedPdf(pages: List<NSData>): NSData? = ScanPdf.build(pages.map { it.toByteArray() })?.toNSData()

    /** A CSV export the person chose, read whole by the app ([importCsv]): parsed and planned here, nothing sent yet. */
    @Throws(CancellationException::class)
    suspend fun importCsvData(data: NSData): ActionResult = importCsv(data.toByteArray())

    /**
     * The CSV for the folder the person chose ([csvFile]), as the bytes the app writes there once; core's copy is zeroed.
     * Null when nothing is to be written (the export screen says why).
     */
    fun exportCsvData(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportData? =
        csvFile(acknowledged, plaintextAcknowledged)?.let(::exportData)

    /** The backup for the folder the person chose ([backupFile]), made, opened again and checked; core's copy is zeroed. */
    @Throws(CancellationException::class)
    suspend fun exportBackupData(passphrase: String, confirm: String): ExportData? = backupFile(passphrase, confirm)?.let(::exportData)

    private fun exportData(file: ExportFile): ExportData = try {
        ExportData(file.fileName, file.bytes.toNSMutableData())
    } finally {
        file.bytes.fill(0)
    }
}

/**
 * A made export for the app to write to the folder the person chose: its file name and bytes, mutable so the app zeroes
 * them once written (a CSV is plaintext).
 */
class ExportData(val fileName: String, val data: NSMutableData)

/** One file of an item as the app shows it or saves it to Files: its bytes in memory, or why there are none (neither: locked). */
class AttachmentFile(val name: String, val data: NSData?, val error: String?)

/**
 * The platform seams one controller uses. The app never reads the App Group's copy of its state (round-7 review L6): its
 * own state is in its private defaults alone.
 *
 * The first start of an install (a fresh install, or a reinstall: the Keychain outlives an uninstall, the app's
 * container and private defaults do not) deletes what an earlier install left in the Keychain, the session's tokens and
 * the quick-unlock blobs and keys (round-8 review L), so it starts at the server screen with nothing of the earlier
 * install, and offers no Face ID that was not turned on in this one. A first start is told by an install marker in the
 * app's container, which can be seen before the first unlock after a reboot, while the private defaults cannot be read
 * then: so nothing is deleted unless the marker is absent, the protected data can be read now (not a launch iOS
 * prewarmed before the first unlock), and the private store is empty. The marker is written once every delete
 * succeeded or found nothing to delete (round-9 review 7), or when the private store held state; a failed delete leaves
 * no marker, so the next start tries again.
 */
internal class IosSeams(
    config: IosStorageConfig,
    snapshotPath: String? = config.sharedSuite?.let(::groupSnapshotPath),
    savesDir: String? = config.sharedSuite?.let(::groupSavesDir),
    /**
     * Remove what an earlier install left in the Keychain: the session's tokens, and every quick-unlock blob and key.
     * True when every delete succeeded or found nothing to delete.
     */
    dropStaleInstall: () -> Boolean = {
        val tokens = KeychainSecrets(config.keychainService, null).write(SESSION_TOKENS_SECRET, null)
        val quick = IosQuickUnlockKeys(KeychainSecrets("${config.keychainService}.quickunlock", config.keychainAccessGroup), config.keychainAccessGroup).wipeAll()
        tokens && quick
    },
    /** The install marker, in the app's own container. */
    installMarker: String = "${IosNamespaceStorage.defaultRoot()}/.installed",
    /** Whether the device's protected data can be read now (false in a launch prewarmed before the first unlock). */
    protectedDataAvailable: () -> Boolean = ::protectedDataNow,
) {
    private val own = UserDefaultsPrefs(config.defaultsSuite)

    init {
        if (!NSFileManager.defaultManager.fileExistsAtPath(installMarker) && protectedDataAvailable()) {
            val clean = !PRIVATE_STATE_KEYS.all { own.getString(it) == null } || runCatching { dropStaleInstall() }.getOrDefault(false)
            if (clean) markInstalled(installMarker)
        }
    }

    /**
     * The app's own state, read from its private defaults only; every write is also published to the App Group for the
     * extensions (except what each process keeps for itself, `PREFS_PROCESS_LOCAL_KEYS`).
     */
    private val prefs: KeyValuePrefs =
        config.sharedSuite?.takeIf { it != config.defaultsSuite }?.let { PublishingPrefs(own, UserDefaultsPrefs(it)) } ?: own

    /** Non-secret state in NSUserDefaults; only the session's tokens in the Keychain, in the app's own group. */
    val store: SessionPersistence = PrefsSessionPersistence(prefs, KeychainSecrets(config.keychainService, null))
    val namespaces: NamespaceStorage = IosNamespaceStorage()
    val http: HttpClients = IosHttpClients
    val quickKeys: QuickUnlockKeys = quickUnlockKeys(config)
    val serverShare: ServerShare = config.sharedSuite?.let(::AppGroupServerShare) ?: ServerShare {}
    val snapshots: FillSnapshotStore = snapshotPath?.let { FileFillSnapshots(it, FileClasses.OPEN_OR_NEW) } ?: FillSnapshotStore.None
    val saveQueue: SaveQueueStore = savesDir?.let(::FileSaveQueue) ?: SaveQueueStore.None

    /** The list of automatic saves, sealed to the account: in the app's own container, never the App Group. */
    val appliedSaves: FillSnapshotStore = FileFillSnapshots("${IosNamespaceStorage.defaultRoot()}/applied-saves.json", FileClasses.AFTER_FIRST_UNLOCK)

    /** Moves and copies that did not finish, sealed to the account: in the app's own container, never the App Group. */
    val moveMemos: FillSnapshotStore = FileFillSnapshots("${IosNamespaceStorage.defaultRoot()}/move-memos.json", FileClasses.AFTER_FIRST_UNLOCK)

    /** Saves with new files kept until done, sealed to the account, and their files, each encrypted: in the app's own container. */
    val pendingSaveLog: FillSnapshotStore = FileFillSnapshots("${IosNamespaceStorage.defaultRoot()}/pending-saves.json", FileClasses.AFTER_FIRST_UNLOCK)
    val pendingFiles: BlobStore = FileBlobStore("${IosNamespaceStorage.defaultRoot()}/pending-files")

    private companion object {
        /** What says the private store holds anything ([PrefsSessionPersistence]'s server, pending server and session). */
        val PRIVATE_STATE_KEYS = listOf("baseUrl", "pendingServer", "session")
    }
}

/** Write the install marker at [path] (an empty file), and its directory when the app's container has none yet. */
@OptIn(ExperimentalForeignApi::class) // createDirectoryAtPath's error out-parameter, passed as null
private fun markInstalled(path: String) {
    runCatching {
        val fm = NSFileManager.defaultManager
        fm.createDirectoryAtPath(path.substringBeforeLast('/'), withIntermediateDirectories = true, attributes = null, error = null)
        fm.createFileAtPath(path, contents = null, attributes = null)
    }
}

/** UIApplication's word on the protected data; false where there is no application to ask (a test process). */
private fun protectedDataNow(): Boolean = runCatching { UIApplication.sharedApplication.protectedDataAvailable }.getOrDefault(false)

internal fun quickUnlockKeys(config: IosStorageConfig): QuickUnlockKeys =
    IosQuickUnlockKeys(KeychainSecrets("${config.keychainService}.quickunlock", config.keychainAccessGroup), config.keychainAccessGroup)

/** The snapshot's path in [group]'s container; null where the group is not provisioned (nothing is then written). */
internal fun groupSnapshotPath(group: String): String? =
    NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(group)?.path?.let { "$it/autofill-snapshot.json" }

/** The save queue's directory in [group]'s container; null where the group is not provisioned. */
internal fun groupSavesDir(group: String): String? =
    NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(group)?.path?.let { "$it/saves" }

/** A secret store that holds nothing: the extensions' view of the session's tokens. */
internal object NoSecrets : SecretStore {
    override fun read(name: String): String? = null

    override fun write(name: String, value: String?): Boolean = false
}

/**
 * The AutoFill extension's vault (design 2026-11-09, "AutoFill"), and the Safari handler's: the shared state read
 * from the App Group, the snapshot, and the quick-unlock key behind Face ID. It has no tokens and sends nothing.
 */
class IosAutofill internal constructor(config: IosStorageConfig, snapshotPath: String?, savesDir: String?) {
    constructor() : this(IosStorageConfig(), groupSnapshotPath(IOS_APP_GROUP), groupSavesDir(IOS_APP_GROUP))

    private val saves: SaveQueueStore = savesDir?.let(::FileSaveQueue) ?: SaveQueueStore.None

    private val vault = AutofillVault(
        // The copy of the app's state the app publishes to the group (the extensions have nothing else to read).
        PrefsSessionPersistence(UserDefaultsPrefs(config.sharedSuite ?: config.defaultsSuite), NoSecrets),
        snapshotPath?.let { FileFillSnapshots(it, FileClasses.OPEN_OR_NEW) } ?: FillSnapshotStore.None,
        quickUnlockKeys(config),
        IosClocks,
        IosHttpClients,
    )

    /** Whether a fill can start, before any prompt. */
    fun availability(): FillAvailability = vault.availability()

    /** Face ID ([reason] is what the prompt says), then the snapshot opened in memory. */
    @Throws(CancellationException::class)
    suspend fun unlock(reason: String?): FillUnlock = vault.unlock(IosBiometricHost(reason))

    /** The logins, those matching one of [hosts] first; empty while locked. */
    fun logins(hosts: List<String>): List<FillLogin> = vault.logins(hosts)

    /** Whether [itemId] is a login for one of the service [identifiers]: asked before a suggestion's record is filled. */
    fun matches(itemId: String, identifiers: List<String>): Boolean = vault.matches(itemId, identifiers)

    fun credential(itemId: String): FillCredential? = vault.credential(itemId)

    /** The payment cards (names and masked lines only); empty while locked. The Safari extension lists them. */
    fun cards(): List<FillCard> = vault.cards()

    /** One stored field of one card ("number", "expMonth", "expYear", "cvv", "name", "postal"), or null. */
    fun cardField(itemId: String, field: String): String? = vault.cardField(itemId, field)

    fun oneTimeCode(itemId: String): String? = vault.oneTimeCode(itemId)

    /**
     * Queue a login the system asked this extension to save (iOS 26.2): sealed to the account's public key, for the app
     * to show and import at its next unlock. Every call is an entry of its own, under an id minted from the system's
     * CSPRNG: the save request's sessionID is no identity (it starts again at "1" in every extension process), so it
     * is not taken here. Needs no unlock and sends nothing.
     */
    fun queueSave(site: String, username: String, password: String): SaveQueued =
        runCatching { SaveQueue.enqueue(saves, createCryptoProvider(), site, username, password, IosClocks.wallMs(), "autofill") }.getOrDefault(SaveQueued.REFUSED)

    /** End the fill: the keys are zeroed. */
    fun close() = vault.close()
}

/**
 * The app's server origin in the App Group [suite], where the Safari extension's native handler reads it. The origin
 * is the Trust-Gate-confirmed one the app dials; null removes it, and the extension then asks the person to choose a
 * server in the app.
 */
internal class AppGroupServerShare(suite: String) : ServerShare {
    private val prefs = UserDefaultsPrefs(suite)

    override fun publish(origin: String?) = prefs.putString(IOS_APP_SERVER_KEY, origin)
}

/**
 * The Darwin engine, https only (loopback excepted), tagged "ios" for the server's version pins (spec 03 §1). No response
 * is kept on disk (round-10 review 8): the system's URL cache lives in Library/Caches, and the only copy of the vault
 * this app keeps is its own, sealed, where the policy allows one.
 */
internal object IosHttpClients : HttpClients {
    override fun create(): HttpClient = HttpClient(Darwin) {
        engine {
            configureSession {
                this.URLCache = null
                this.requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
            }
        }
    }.httpsOnly(IOS_CLEARTEXT_EXEMPT_HOSTS)

    override val wirePlatform: String = "ios"

    /** The model ("iPhone", "iPad"): the device's own name needs an entitlement since iOS 16. */
    override val deviceName: String get() = UIDevice.currentDevice.model
}
