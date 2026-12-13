@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.FillUnlockStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.ServerShare
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.app.engine.dialingTransport
import io.silencelen.andvari.core.app.engine.keptKitState
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.fileDeviceState
import io.silencelen.andvari.core.client.net.Dialer
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.pin.PublicInstanceSpec
import io.silencelen.andvari.core.client.session.IosClocks
import io.silencelen.andvari.core.client.session.PlatformKeyWrap
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.stringWithContentsOfFile
import platform.UIKit.UIApplication
import platform.UIKit.UIDevice

/**
 * Where the new path keeps its things on the iPhone. The iPhone app of 1.0.0 installs as a new app under its own app id,
 * beside the app of today, and nothing of the old app is deleted (decided on 24 November 2026): its container is its
 * own, its App Group is the one named after the new id ([IosHostChoices.APP_GROUP]), and its Keychain service is its
 * own. So the new app neither reads nor clears what the app of today stored.
 *
 * - [root]: `Application Support/andvari-ovh` in the app's own container (Android: `no_backup/ovh`), excluded from
 *   backup. The device state, the install marker, the vault cache, the kept records and `ns/`.
 * - [groupDir]: `<App Group container>/ovh`, or null where the group is not provisioned (then nothing is shared): the
 *   extensions' fill snapshot, save queue, queue of uses, waiting passkeys and the record they unlock with for filling,
 *   and nothing else.
 * - [keychainService]: the session-grade store's Keychain service ([IosHostChoices.KEYCHAIN_SERVICE]); the old app's
 *   are `io.silencelen.andvari` (and `.quickunlock`), matched exactly by the Keychain, so no delete here reaches them.
 * - [groupSuite]: the App Group's own defaults suite ([IosHostChoices.APP_GROUP]), or null with no group folder: the
 *   server the app uses ([SERVER_KEY], written by [GroupServerShare]) and whether andvari is the AutoFill provider
 *   ([PROVIDER_FLAG_KEY], written by the app's Swift), for the Safari extension's native handler.
 */
class IosAppLayout internal constructor(
    val root: String,
    val groupDir: String?,
    val keychainService: String,
    internal val groupSuite: String? = null,
) {
    internal val deviceStateDir: String get() = root
    internal val installMarker: String get() = "$root/.installed"

    /** Beside [installMarker]: the Face ID keys an earlier install left are known to be gone ([FirstStart]). */
    internal val earlierKeysMarker: String get() = "$root/.earlier-faceid-keys-gone"

    /**
     * The twin of [earlierKeysMarker] in the group folder, or null with no group: the extensions cannot see the app's own
     * container, so their Face ID key wrap reads this one alone ([IosAppSeam.extensionFaceIdKeyWrap]). The app writes it
     * with its own marker, and only once the earlier install's keys were found gone.
     */
    internal val groupEarlierKeysMarker: String? get() = groupDir?.let { "$it/.earlier-faceid-keys-gone" }
    internal val vaultCacheDir: String get() = "$root/vault-cache"
    internal val keptDir: String get() = "$root/kept"
    internal val fillSnapshotPath: String? get() = groupDir?.let { "$it/autofill-snapshot.json" }
    internal val saveQueueDir: String? get() = groupDir?.let { "$it/saves" }

    /** Beside [saveQueueDir]: the uses the AutoFill extension queued for the app to record, entries `q-<id>.json` and no key. */
    internal val useQueueDir: String? get() = groupDir?.let { "$it/uses" }

    /**
     * Beside [saveQueueDir], never inside it (its reader removes what it cannot read): the passkeys the AutoFill extension
     * made, waiting for the app to add them to a vault ([io.silencelen.andvari.core.app.PasskeyQueue]), entries `q-<id>.json`
     * and no key. Unlike the two queues beside it, this folder is part of the phone's backup: its entries are the only
     * copy of a passkey the site already holds.
     */
    internal val passkeyQueueDir: String? get() = groupDir?.let { "$it/passkeys" }

    /** The record the extensions unlock with for filling ([FileFillUnlock]): a file of its own, never the fill snapshot's. */
    internal val fillUnlockPath: String? get() = groupDir?.let { "$it/fill-unlock-record.json" }

    companion object {
        /** The new path's Keychain service. */
        const val KEYCHAIN_SERVICE: String = IosHostChoices.KEYCHAIN_SERVICE

        /** The account of the one item that holds the session-grade store. */
        internal const val SECURE_ACCOUNT: String = "secure-state"

        /** The key in [groupSuite] that holds the origin of the server the app uses. */
        internal const val SERVER_KEY: String = "appServer"

        /** The key in [groupSuite] under which the app's Swift writes whether andvari is the enabled AutoFill provider. */
        internal const val PROVIDER_FLAG_KEY: String = "autofillProviderEnabled"

        /**
         * The shipping layout. The App Group is the new app's ([IosHostChoices.APP_GROUP]); until the app is entitled to
         * it the system answers no container, and then nothing is shared: no group folder and no group suite.
         */
        fun shipping(): IosAppLayout {
            val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String
                ?: error("no Application Support directory")
            val group = NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(IosHostChoices.APP_GROUP)?.path
            return IosAppLayout("$support/andvari-ovh", group?.let { "$it/ovh" }, KEYCHAIN_SERVICE, group?.let { IosHostChoices.APP_GROUP })
        }

        /** A layout under [root], for tests (the Keychain service and the group's suite are the caller's; no suite by default). */
        internal fun under(root: String, groupDir: String?, keychainService: String, groupSuite: String? = null): IosAppLayout =
            IosAppLayout(root, groupDir, keychainService, groupSuite)
    }
}

/**
 * The origin of the server the app uses, in the App Group's own defaults suite [suite] under [IosAppLayout.SERVER_KEY],
 * where the Safari extension's native handler reads it ([IosExtensionFill.appServer]). Only the origin is written: it is
 * not a secret, and nothing else is. Null removes it, and the extension then asks the person to choose a server in the
 * app. With no [suite] (no App Group) nothing is written anywhere.
 *
 * The suite, not a file in the group folder: the system's preferences service hands every process a key's whole value,
 * so a read never meets a half-written file or a file the device's lock keeps closed, and the handler finds it without
 * asking for the group's container. The app's Swift writes the AutoFill provider flag into the same suite.
 */
internal class GroupServerShare(private val suite: String?) : ServerShare {
    override fun publish(origin: String?) {
        val name = suite ?: return
        UserDefaultsPrefs(name).putString(IosAppLayout.SERVER_KEY, origin)
    }

    companion object {
        /**
         * The server to publish for [snapshot]: the server on show ([AppSnapshot.instance]), which with a session, locked
         * or unlocked, is the session's server, and signed out is the server the screen on show belongs to once this
         * device holds a pin for it. Null where no screen names a pinned server (the first screens, a forgotten server, a
         * Trust Gate before the first pin), and while a move to the server's address is unfinished, since the app itself
         * sends nothing there until it is.
         */
        internal fun serverOf(snapshot: AppSnapshot): String? {
            val instance = snapshot.instance ?: return null
            if (instance.unfinishedMove != null) return null
            return instance.label.origin
        }

        /**
         * Publish [serverOf] the snapshots of [api] through [share], now and at every change, from [scope]; nothing while
         * the app is still starting. A write that fails is dropped: the next change writes again.
         */
        internal fun follow(api: AppApi, share: ServerShare, scope: CoroutineScope): Job = scope.launch {
            api.snapshots
                .filter { it.phase != AppPhase.STARTING }
                .map { serverOf(it) }
                .distinctUntilChanged()
                .collect { origin -> runCatching { share.publish(origin) } }
        }
    }
}

/**
 * The engine-backed app API of the new path on the iPhone, and what the first screens need beside it: the iPhone's
 * twin of Android's `TrustSeam` (`app-android/.../trust/TrustSeam.kt`), built from the iPhone code the old path
 * already runs. Built once per process, in the APP only: the AutoFill and Safari extensions never build one (they hold
 * no tokens and send nothing, design 2026-11-09 "AutoFill").
 *
 * COMPILED, NEVER RUN: everything here compiles for both iPhone targets on Linux against Apple's interfaces; nothing of
 * it has been linked or run. Each MAC DAY note says what the first run must check.
 */
class IosAppSeam internal constructor(
    /** The app API; already started ([AppApi.start]). */
    val api: AppApi,
    /** Where invite and device links point (`spec/public-instance.json`'s `joinBase`), or null when the bundle has none. */
    val joinBase: String?,
    /** What the bundled spec still holds as a placeholder (empty in a build that may ship). */
    val placeholders: List<String>,
    private val secureFile: KeychainStateFile,
    internal val crypto: CryptoProvider,
) {
    /** The saved sign-in is there but cannot be read now: the first screen says so instead of being silent. */
    val savedSignInUnreadable: Boolean get() = secureFile.unreadable

    /**
     * A new session was written and read back (Android's `newSessionWritten`). Not called `new…`: Kotlin/Native exports a
     * name that starts with `new`, `copy`, `alloc` or `init` with a `do` prefix.
     */
    fun signedInAgain() = secureFile.signedInAgain()

    internal companion object {
        /**
         * The engine's main check ([AppEngine.mainCheck]): true on the app's main thread, the one
         * `Dispatchers.Main.immediate` runs on, asked of the platform at every call.
         */
        internal val mainCheck: () -> Boolean = { platform.Foundation.NSThread.isMainThread }

        /**
         * Build and start the app API over [layout], or null when this is the first start of an install and what an
         * earlier install left in the Keychain could not be deleted yet, or when the app's own Keychain group could not
         * be learned ([ownKeychainGroup]) (Swift asks again once the protected data can be read:
         * `UIApplication.protectedDataDidBecomeAvailableNotification`, or the next foreground).
         *
         * [keyWrap] makes quick unlock's platform key, called once with the engine's own [CryptoProvider] so that the
         * wrap and the engine share one provider. The app makes the Face ID key wrap ([faceIdKeyWrap]) with the words of
         * [IosHostChoices.faceIdWords]; a maker that answers null leaves no key wrap, and core then shows quick unlock as
         * [io.silencelen.andvari.core.app.QuickUnlockState.UNAVAILABLE] and offers nothing.
         *
         * [oldStores] is the first-launch wipe's answer (§12.4): [IosHostChoices.oldStores] in the app, which finds every
         * old store gone and touches nothing, since the iPhone app installs under a new app id and starts empty (as
         * Android's `NoOldStores`); the old app's stores belong to the old app. [bakedSpec] is the text of
         * `public-instance.json` from the app bundle (null: nothing baked).
         *
         * The server the app uses is published into [IosAppLayout.groupSuite] as the snapshots change
         * ([GroupServerShare.follow]), on [shareContext] (the main thread in the app).
         *
         * [rootOutOfBackups] marks the device state's folder out of backups and answers whether the mark reads back.
         *
         * [ownKeychainGroup] answers the app's own Keychain access group, which the session-grade store names on every
         * read, update and add ([KeychainOwnGroup.learn] in the app; tests pass a fixed group, since a test process has
         * no Keychain). Null: nothing is built, and null is returned as for a first start that cannot be settled yet.
         */
        fun build(
            layout: IosAppLayout,
            keyWrap: (CryptoProvider) -> PlatformKeyWrap?,
            oldStores: PreCutoverStores,
            bakedSpec: String?,
            protectedDataAvailable: () -> Boolean = ::protectedDataReadableNow,
            deviceName: String = UIDevice.currentDevice.model,
            shareContext: CoroutineContext = Dispatchers.Main.immediate,
            rootOutOfBackups: (String) -> Boolean = { IosFiles.outOfBackups(it) },
            ownKeychainGroup: () -> String? = { KeychainOwnGroup.learn() },
        ): IosAppSeam? {
            IosFiles.dir(layout.root, FileClasses.OPEN_OR_NEW)
            // The session-grade store names the app's own Keychain group on every read, update and add; a group that
            // cannot be learned now builds nothing, as an unsettled first start does (Swift asks again later).
            val ownGroup = ownKeychainGroup() ?: return null
            val secureFile = KeychainStateFile(layout.keychainService, IosAppLayout.SECURE_ACCOUNT, ownGroup = ownGroup)
            if (!firstStartSettled(layout, secureFile, protectedDataAvailable = protectedDataAvailable)) return null
            val spec = bakedSpec?.let(PublicInstanceSpec::parse)
            // The kept kit's record is kept in this file only while its folder is proven out of backups; else it is kept
            // in memory only, and every other key still goes to the file.
            val state = keptKitState(fileDeviceState(layout.deviceStateDir), rootOutOfBackups(layout.deviceStateDir))
            // The only public way to open a client: the Dialer carries the guard that stops all traffic to a server whose
            // identity failed, over the same pin store as the engine's CardTrust (the engine's `state`).
            //
            // No socket of the iPhone's own (Android needs one: OkHttp cannot bound a message before it holds it). The
            // bell's socket goes over the Darwin engine, an NSURLSessionWebSocketTask, which Apple documents as bounding
            // what it buffers: `maximumMessageSize`, "the maximum number of bytes to buffer before the receive call fails
            // with an error. This value includes the sum of all bytes from continuation frames." ktor 3.0.3's Darwin
            // session maps `maxFrameSize` onto it (its klib names `setMaximumMessageSize` in the session's IR; read on
            // Linux, not run), so KtorBellWire's `maxFrameSize = 64 KiB` bounds a message before it is held, and its own
            // count of what it is handed stays as the second check.
            // MAC DAY: (1) that setting `maxFrameSize` on the open session does not throw (KtorBellWire records it in
            // `engineTookCap`); (2) that it applies to the receive already pending when it is set, or else that the first
            // message is bounded by the task's default; (3) a message of 64 KiB + 1 closes the socket.
            //
            // Redirects: the Dialer turns ktor's off (`followRedirects = false`). NSURLSession follows them by itself
            // unless its delegate's `willPerformHTTPRedirection` hands back nil ("NULL to refuse the redirect and return
            // the body of the redirect response", Apple); ktor's Darwin delegate implements that method (its klib names
            // it) and, as ktor's code reads, answers nil so that ktor's own plugin decides. Background sessions follow
            // redirects regardless (Apple), and this client is a default session.
            // MAC DAY: a server answering 302 to another host must come back as a 3xx answer, the other host never dialed.
            //
            // Plain http: the old path's `httpsOnly` guard is an interceptor on this client, and ktor's `config {}` (which
            // the Dialer uses to turn redirects off) builds a client from the configuration only, so the guard does not
            // carry to the Dialer's clients. What still refuses plain http there is core's origin grammar and App
            // Transport Security. Android's client has no such guard either. MAC DAY: that a dial to `http://` (not
            // loopback) through the seam's Dialer is refused.
            //
            // Timeouts: Android's client also carries an engine-level call timeout. This one is the old path's client as
            // it has run, with NSURLSession's defaults (60 s without a byte); core bounds every call itself (BoundedOps).
            // `timeoutIntervalForResource` is not set because Apple does not document what it does to a WebSocket task,
            // which would carry the bell. MAC DAY: decide with a run whether the bell survives one.
            val dialer = Dialer(PinStore(state), IosHttpClients.create(), AppPlatform.IOS.wireName)
            val crypto = createCryptoProvider()
            val wrap = keyWrap(crypto)
            val api: AppApi = EngineAppApi(
                AppEngine(
                    platform = AppPlatform.IOS,
                    deviceName = deviceName,
                    // Every client, and the event bell's socket, from the one dialer and its guard.
                    transport = dialingTransport(dialer),
                    state = state,
                    secure = JsonDeviceState(secureFile),
                    crypto = crypto,
                    clock = { IosClocks.wallMs() },
                    baked = spec?.baked,
                    // True in every build of this app, the safer reading (as Android): a build never follows a move or
                    // `kind` change of the baked instance (§4.4, T-R7). With nothing baked it changes nothing.
                    storeBuild = true,
                    stores = oldStores,
                    // Android uses Main.immediate too. MAC DAY: that kotlinx.coroutines' Darwin main dispatcher runs
                    // `immediate` work in place on the main thread (it is documented to).
                    main = Dispatchers.Main.immediate,
                    // The app's main thread is the engine's main: a change of what the screens show that starts on
                    // another thread is made again on the main thread, and the engine's diagnostics name the call.
                    mainCheck = mainCheck,
                    keyWrap = wrap,
                    // Quick unlock's freshness rule reads the monotonic clock and the boot identity; the old path's
                    // clocks, as they have run. Core offers quick unlock only with a key wrap as well.
                    clocks = IosClocks,
                    // A followed server move takes this app's per-(server, account) folders with it (design §4.4).
                    namespaceMover = IosNamespaceMover(layout.root),
                    // The vault's offline copy, as SQLite files in the app's own container, excluded from backup, created
                    // with the class that keeps an open database writable while the device locks (FileClasses.OPEN_OR_NEW:
                    // SQLite creates its journals while it writes). Core decides per session whether a file may be kept
                    // at all. The rename never replaces a file, so a followed move carries the copy to the new names.
                    // The cache opens through `openSqlBox`, whose iPhone actual (SqlBox.ios.kt) needs the sqlite3 interop:
                    // the Linux compile probe stubs it, so the SQLite side of this has been compiled only on a Mac.
                    cacheFiles = SqliteVaultCacheFiles(
                        IosFiles.dir(layout.vaultCacheDir, FileClasses.OPEN_OR_NEW),
                        IosFiles::moveWithoutReplacing,
                        IosFiles::remove,
                    ),
                    // What a lock cut short (a move, a save with files, the applied saves), over the old path's file
                    // stores in the app's own container; the save queue and the fill snapshot in the App Group, where the
                    // extensions reach them. Core keeps its records as files only while the policy allows an offline copy,
                    // and deletes the fill snapshot when it does not.
                    contentStores = ContentStores(
                        crypto,
                        IosKeptStorage(IosFiles.dir(layout.keptDir, FileClasses.AFTER_FIRST_UNLOCK)),
                        layout.saveQueueDir?.let(::FileSaveQueue) ?: SaveQueueStore.None,
                        layout.fillSnapshotPath?.let { FileFillSnapshots(it, FileClasses.OPEN_OR_NEW) } ?: FillSnapshotStore.None,
                        // The uses the AutoFill extension queued, beside the save queue and under its store's rules.
                        layout.useQueueDir?.let(::FileSaveQueue) ?: SaveQueueStore.None,
                        // The passkeys the AutoFill extension made, in a store whose listing never removes anything.
                        layout.passkeyQueueDir?.let { FileSaveQueue(it, keepsAll = true, inBackup = true) } ?: SaveQueueStore.None,
                    ),
                    // The iPhone takes what the server holds after a restore of the server (the host's choice).
                    afterRestore = IosHostChoices.afterRestore,
                    // The record the extensions unlock with for filling, in the App Group beside the fill snapshot and with
                    // its protection class; the engine writes it at a publish and deletes it when there is none to hand.
                    fillUnlock = layout.fillUnlockPath?.let { FileFillUnlock(it, FileClasses.OPEN_OR_NEW) } ?: FillUnlockStore.None,
                ),
            )
            // Started where it is built, as on Android: nothing in the API works before start(), which is idempotent.
            // GAP (as Android's): live updates after a network change. Android watches the platform's network notices
            // and calls returnedToForeground(); the iPhone app does the same from Swift (NWPathMonitor) or leaves it to
            // the bell's own ladder (at most 60 s). Nothing here watches the network.
            api.start()
            // For the lifetime of the process, as the API itself: the Safari extension's native handler reads it.
            GroupServerShare.follow(api, GroupServerShare(layout.groupSuite), CoroutineScope(SupervisorJob() + shareContext))
            return IosAppSeam(api, spec?.joinBase, spec?.placeholders.orEmpty(), secureFile, crypto)
        }

        /**
         * The first start of an install ([FirstStart]: the rule, tested on every platform) over the new path's own
         * marker ([IosAppLayout.installMarker]) and its Keychain item ([secure]): what an earlier install of the new path
         * left in the Keychain goes before anything reads it, once the protected data can be read. False: not settled,
         * so nothing may be built yet. [earlierKeysDelete] deletes the earlier install's Face ID keys (tests pass their own).
         *
         * The mark that those keys are gone has a twin in the group folder ([IosAppLayout.groupEarlierKeysMarker]) for the
         * extensions. It is written with the app's own mark, and at a settled start where the app's mark stands and the
         * twin does not (an install from before the twin, or a twin that could not be written): the app's mark is written
         * only after the delete found the keys gone, so the twin never comes before that. A twin found while the app's mark
         * is absent goes before the keys are deleted, so no extension opens a key from before this install.
         */
        internal fun firstStartSettled(
            layout: IosAppLayout,
            secure: KeychainStateFile,
            earlierKeysDelete: () -> Boolean = { FaceIdEarlierInstall.deleteKeys(IosSecureEnclave()) },
            protectedDataAvailable: () -> Boolean,
        ): Boolean {
            val settled = FirstStart.settled(
                object : FirstStartSteps {
                    override fun markerThere(): Boolean = IosFiles.exists(layout.installMarker)

                    override fun protectedDataReadable(): Boolean = protectedDataAvailable()

                    // The session-grade store's item alone decides the first start.
                    override fun deleteEarlierInstall(): Boolean = secure.delete()

                    override fun writeMarker(): Boolean = IosFiles.touch(layout.installMarker)

                    override fun earlierKeysMarkThere(): Boolean = IosFiles.exists(layout.earlierKeysMarker)

                    // The Face ID keys of the new path's tags in the new path's group; a key of any other tag is never
                    // touched (FaceIdEarlierInstall). MAC DAY: that a reinstall finds no key, and what the listing answers
                    // in an app not entitled to the group (the start must still be built). A stale twin goes first; the
                    // keys are deleted whatever its removal answered, and the answer is the delete's alone: once the keys
                    // are gone, a twin that could not be removed says the truth.
                    override fun deleteEarlierKeys(): Boolean {
                        layout.groupEarlierKeysMarker?.let(IosFiles::remove)
                        return earlierKeysDelete()
                    }

                    // True only when every mark this layout has stands: the app's, then the group's. The twin is kept
                    // out of backups as the fill unlock record is.
                    override fun writeEarlierKeysMark(): Boolean {
                        if (!IosFiles.touch(layout.earlierKeysMarker)) return false
                        val twin = layout.groupEarlierKeysMarker ?: return true
                        val written = IosFiles.touch(twin)
                        NSURL.fileURLWithPath(twin).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
                        return written
                    }
                },
            )
            val twin = layout.groupEarlierKeysMarker
            if (settled && twin != null && IosFiles.exists(layout.earlierKeysMarker) && !IosFiles.exists(twin)) {
                IosFiles.touch(twin)
                NSURL.fileURLWithPath(twin).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
            }
            return settled
        }

        /**
         * The iPhone's Face ID key wrap over [layout], with the app's [words] for each prompt. It makes and opens no key
         * until the first start has found the keys an earlier install left gone ([IosAppLayout.earlierKeysMarker]).
         * The app passes it to [build] with [IosHostChoices.faceIdWords]. Making it shows no prompt and reads no key.
         */
        internal fun faceIdKeyWrap(layout: IosAppLayout, crypto: CryptoProvider, words: (FaceIdPrompt) -> PromptWords): FaceIdKeyWrap =
            FaceIdKeyWrap(IosSecureEnclave(), crypto, { IosFiles.exists(layout.earlierKeysMarker) }, words)

        /**
         * The Face ID key wrap of an extension's process over [layout], with [words] for each prompt: as [faceIdKeyWrap],
         * but over the group folder's twin of the mark ([IosAppLayout.groupEarlierKeysMarker]) alone, since an extension
         * cannot see the app's container. With no twin, or no group folder, it makes and opens no key. [enclave] is the
         * Secure Enclave's calls (tests pass a stand-in). Making it shows no prompt and reads no key.
         */
        internal fun extensionFaceIdKeyWrap(
            layout: IosAppLayout,
            crypto: CryptoProvider,
            words: (FaceIdPrompt) -> PromptWords,
            enclave: SecureEnclaveCalls = IosSecureEnclave(),
        ): FaceIdKeyWrap = FaceIdKeyWrap(enclave, crypto, { layout.groupEarlierKeysMarker?.let(IosFiles::exists) ?: false }, words)

        /** The bundled spec's text: `public-instance.json` at the bundle's root, or null when the bundle has none. */
        fun bundledSpec(): String? =
            NSBundle.mainBundle.pathForResource("public-instance", ofType = "json")?.let { NSString.stringWithContentsOfFile(it, NSUTF8StringEncoding, null) }
    }
}

/** UIApplication's word on the protected data; false where there is no application to ask (a test process). */
internal fun protectedDataReadableNow(): Boolean = runCatching { UIApplication.sharedApplication.protectedDataAvailable }.getOrDefault(false)
