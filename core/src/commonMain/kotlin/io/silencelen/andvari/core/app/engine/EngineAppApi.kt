package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitApi
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.OldDataLeft
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.TrustGatePrompt
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.pin.BakedInstance
import io.silencelen.andvari.core.client.pin.CardPin
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.PinRoot
import io.silencelen.andvari.core.client.pin.OriginAccess
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.pin.TrustCardChainVerifier
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.app.KitAfterMovePrompt
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.QuickUnlockSetting
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.ServerPolicy
import io.silencelen.andvari.core.client.session.Clocks
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.KeptPolicy
import io.silencelen.andvari.core.client.session.KeptUnlock
import io.silencelen.andvari.core.client.session.PlatformKeyWrap
import io.silencelen.andvari.core.client.session.QuickEnrolOutcome
import io.silencelen.andvari.core.client.session.QuickUnlockKeeper
import io.silencelen.andvari.core.client.session.QuickUnlockOutcome
import io.silencelen.andvari.core.client.session.SessionEndReason
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.app.content.CaughtLoginsGo
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.client.session.WireTransport
import kotlinx.coroutines.launch
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Fingerprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * What the engine-backed app API is built from: the platform's stores, HTTP stack and build constants.
 *
 * - [state] is device state (pins, known devices, identity records, the format markers): it outlives sign-out.
 * - [secure] is the session-grade store (Keychain, Keystore-backed): the session's tokens and nothing else of
 *   the platform's. Assisted recovery keeps its request key there too.
 * - [baked] is the store build's public instance (§0.3), or null in a build without one.
 * - [main] runs the API's own background work (the public instance's sign-up status): the main thread in an app.
 * - [work] runs the proof of work and the key derivation of an unlock.
 * - [keyWrap] is the platform's biometric-gated key for quick unlock, and [clocks] the clocks its freshness rule needs
 *   (a monotonic clock that counts through sleep, and the boot identity). Quick unlock exists only when both are
 *   given; without them [io.silencelen.andvari.core.app.QuickUnlockState.UNAVAILABLE] is all it shows.
 * - [transport] is the platform's HTTP stack: in an app, [dialingTransport] over [state] and the app's one
 *   `HttpClient`. Every client the API opens through it goes behind the engine's guard over the pin store in [state]
 *   ([SessionKeeper.guard], design §4.4), whatever the transport is; a host that opens a WebSocket asks
 *   [EngineAppApi.mayDial] first.
 */
class AppEngine(
    val platform: AppPlatform,
    val deviceName: String,
    val transport: WireTransport,
    val state: DeviceState,
    val secure: DeviceState,
    val crypto: CryptoProvider,
    val clock: () -> Long,
    val baked: BakedInstance?,
    val storeBuild: Boolean,
    val stores: PreCutoverStores?,
    val main: CoroutineContext,
    val work: CoroutineContext = Dispatchers.Default,
    val keyWrap: PlatformKeyWrap? = null,
    val clocks: Clocks? = null,
    /**
     * Where the item engine's offline caches live ([SqliteVaultCacheFiles] in the app's private files). Null keeps
     * every cache in memory. A cache is a file only while the server's client policy allows an offline cache.
     */
    val cacheFiles: VaultCacheFiles? = null,
    /**
     * A platform that keeps its device data in a directory per (origin, user) (Android, the iPhone) moves that directory
     * when the person follows a signed move (design §4.4): `onMoved(from, to)` returns true only once the directory is
     * at `to`, and treats "already at `to`, nothing left at `from`" as success (it is called again after a crash).
     * Until it succeeds the new address stays closed: nothing is sent there and no session opens there, and the
     * instance on show carries [io.silencelen.andvari.core.app.InstanceSnapshot.unfinishedMove]. Null on a platform
     * with one namespace (desktop, the command line).
     */
    val namespaceMover: io.silencelen.andvari.core.client.pin.NamespaceMover? = null,
    /**
     * Where the vault's content keeps, across locks and restarts, what a lock cut short (an unfinished move or copy, a
     * save with new files, the saves applied from the queue) and where the extensions' save queue lies: the content's
     * own [io.silencelen.andvari.core.app.content.ContentStores] over app-private files, made ONCE per process. Its
     * files are used only while the server's client policy allows an offline cache; otherwise, and with null, the
     * records are kept in memory for the process. Emptied when the person's own act ends the account on this device
     * (sign-out, a forgotten server, a policy that forbids an offline copy); never at a lock.
     */
    val contentStores: io.silencelen.andvari.core.app.content.ContentStores? = null,
    /**
     * The platform's own consent to keep a copy at rest, read at every composition of the vault (the desktop's "keep me
     * signed in on this computer"; true where the platform asks nothing). A copy is a file only while both this and the
     * server's policy allow it. When it turns to false while a vault is open, the platform calls
     * [EngineAppApi.atRestConsentChanged] BEFORE it deletes its files, so what is queued to send is carried.
     */
    val keepsAtRest: () -> Boolean = { true },
    /**
     * Where a request for an operator's help is kept (design §9.3 step 1, N11: `rSec` and `pollSecret` must outlive the
     * 7-day hold on an install that has no account): a store protected like a session (Keychain, Keystore) that the
     * platform keeps WHATEVER "keep me signed in" says. Null uses [secure], which is right where [secure] is always kept
     * (Android, the iPhone); a platform whose [secure] lives only for the process without the opt-in (the desktop)
     * passes its always-kept protected store here.
     */
    val requestStore: DeviceState? = null,
    /**
     * What a vault's item engine does when a pull shows that the server was restored from a backup: stop and keep the
     * copy read-only ([io.silencelen.andvari.core.client.items.AfterRestore.STOP], the default), or take what the server
     * holds. Set by the host alone; nothing served or kept on the device changes it.
     */
    val afterRestore: io.silencelen.andvari.core.client.items.AfterRestore = io.silencelen.andvari.core.client.items.AfterRestore.STOP,
    /**
     * Where the record the app hands its extensions is kept ([io.silencelen.andvari.core.app.FillUnlockRecord]: the
     * iPhone's AutoFill extension and the Safari extension's native handler read it, through
     * [io.silencelen.andvari.core.app.ExtensionFill]). The engine derives it from its own records at every change and
     * only writes or deletes it, never reads it. [io.silencelen.andvari.core.app.FillUnlockStore.None], the default,
     * keeps nothing: a host with no such extension passes nothing.
     */
    val fillUnlock: io.silencelen.andvari.core.app.FillUnlockStore = io.silencelen.andvari.core.app.FillUnlockStore.None,
    /**
     * Answers whether the caller runs on the thread of [main]. The engine asks it when it is about to build and hand
     * out a snapshot (to the snapshots flow and the listeners), at every change of the app's phase, at a lock, at the
     * end of a session and when a session goes, so that what the screens show is never changed from another thread.
     * It is not asked when a snapshot is read. Null asks nothing (a [main] with no thread of its own, such as
     * `Dispatchers.Unconfined`).
     */
    val mainCheck: (() -> Boolean)? = null,
    /**
     * What a call off the main thread does when [mainCheck] says so. True (tests): it throws and changes nothing.
     * False (the apps): nothing of the change is made where it was called; the whole change (the snapshot, a write of
     * the phase, a lock, the end of a session, a session that goes) is made again on [main], the snapshot built anew
     * there; the engine's diagnostics name the call, and nothing else. A change posted to [main] that the check still
     * places off it is made there once, with no second line.
     */
    val offMainFails: Boolean = false,
)

/**
 * The app's [AppEngine.transport]: the engine's one [io.silencelen.andvari.core.client.net.Dialer] over the pin store
 * in [state] (the device state given to [AppEngine]) and the app's [http] client, so every client is guarded at the
 * place that opens connections (design §4.4). The event bell's socket comes from the same dialer.
 */
fun dialingTransport(state: DeviceState, http: io.ktor.client.HttpClient, platform: AppPlatform): WireTransport =
    dialingTransport(io.silencelen.andvari.core.client.net.Dialer(PinStore(state), http, platform.wireName))

/**
 * [AppEngine.transport] over a [dialer] the platform built over the device's pin store: every client from
 * [io.silencelen.andvari.core.client.net.Dialer.open], and the event bell's socket from
 * [io.silencelen.andvari.core.client.net.Dialer.bellSocket] (spec 03 §6), one per opening of the vault. A transport made
 * as `WireTransport(dialer::open)` has no bell.
 */
fun dialingTransport(dialer: io.silencelen.andvari.core.client.net.Dialer): WireTransport = object : WireTransport {
    override fun open(origin: String, tokens: io.silencelen.andvari.core.client.net.TokenSource?) = dialer.open(origin, tokens)
    override fun bellSocket(origin: String) = dialer.bellSocket(origin)
}

/**
 * IF-3 over the client engine: [AppApi] for the phone apps and the iOS bridge. The fake
 * ([io.silencelen.andvari.core.app.fake.FakeAppApi]) stays for previews and UI tests; the flows of both are tested
 * alike.
 *
 * It sits beside the old [io.silencelen.andvari.core.app.SessionController] and shares nothing with it: its own
 * stores' keys (`ovh.*`), its own session ([SessionKeeper]), its own routes.
 *
 * **There is no "current server" here.** Signed out, every screen that belongs to a server carries its own
 * [EngineFlow], and the instance a snapshot shows is the one of the screen on show; with a session it is the
 * session's. What the last check of a chain found is kept per origin ([cardStatuses]).
 */
open class EngineAppApi(internal val engine: AppEngine) : AppApi, io.silencelen.andvari.core.app.FastUnlock, io.silencelen.andvari.core.app.UnlockForFilling, io.silencelen.andvari.core.app.FillOnePick, io.silencelen.andvari.core.app.AskAgainApi, io.silencelen.andvari.core.app.AskKeyApi {
    internal val crypto: CryptoProvider get() = engine.crypto
    internal val takesSetupLinks: Boolean get() = this is io.silencelen.andvari.core.app.DesktopAppApi

    /** Spec 01 §5.7.2: the pinned card's (operator, operatorSignKey) at [origin], and the pair [keeper] kept with an accepted step of [userId]. */
    private fun operatorPairsOf(keeper: SessionKeeper, origin: String, userId: String): List<Pair<String, ByteArray>> {
        val pairs = ArrayList<Pair<String, ByteArray>>()
        trust.pinFor(origin)?.let { pin -> io.silencelen.andvari.core.crypto.Bytes.fromB64Exact(pin.operatorSignKey, 32)?.let { pairs += pin.operator to it } }
        keeper.keptStep(userId)?.let { pairs += userId to it.second }
        return pairs
    }

    init {
        // The end a close may ask for is made ready now, while memory is there to load it ([closeCaught]).
        readyProcessEnd()
    }

    // ---- the engine, made in start() ----

    internal lateinit var keeper: SessionKeeper
        private set
    internal lateinit var trust: CardTrust
        private set
    internal lateinit var knownDevices: KnownDevices
        private set
    internal lateinit var policies: KeptPolicies
        private set

    /** Kit recovery (§10): its session goes to the keeper, which opens it through every check of §5.2. */
    internal lateinit var kitRecovery: io.silencelen.andvari.core.client.recovery.WireKitRecovery
        private set

    /** The keeper as the recoveries' sink, counting the sessions a commit's answer opened and this device did not take. */
    internal lateinit var commitWatch: CommitWatch
        private set

    /** Assisted recovery (§9.3) over [requestStore]. */
    internal lateinit var assisted: io.silencelen.andvari.core.client.recovery.WireAssistedRecovery
        private set

    /** Where requests for an operator's help are kept ([AppEngine.requestStore]). */
    internal val requestStore: io.silencelen.andvari.core.client.DeviceState get() = engine.requestStore ?: engine.secure

    /** The address a kept request was made for, read from the kept record itself (the engine's steps do not carry it). */
    internal fun keptRequestEmail(origin: String): String? =
        io.silencelen.andvari.core.client.recovery.AssistRequests(requestStore, engine.clock, DelegatingTrust { trust }).get(origin)?.email

    /**
     * Device links (§8.2). The new device's side is bound (its session goes to the keeper, which opens it through every
     * check of §5.2); the existing device's side needs the account's [io.silencelen.andvari.core.client.link.LinkAccount]
     * and is bound with the devices slice.
     */
    internal lateinit var deviceLinks: io.silencelen.andvari.core.client.devicelink.WireDeviceLinks
        private set

    /**
     * Invites opened signed out (§6.7, §6.8 recipient side) and the registrations they authorise: a link flow with no
     * account. It is also each onboarding's [io.silencelen.andvari.core.client.onboard.LinkRegistrations].
     */
    internal lateinit var entryLinks: io.silencelen.andvari.core.client.link.WireLinkFlows
        private set

    /**
     * A connect link opened signed out whose person then made an account or signed in (§6.7): the step
     * [io.silencelen.andvari.core.client.link.LinkFlows.settle] returned. Its flow holds only the answer key (the link's
     * secret is gone) and keeps the pin the account stands on whatever ends it; the connection is answered once the
     * account is open, and dismissing it ends the flow with the pin kept.
     */
    internal var connectAfterEntry: io.silencelen.andvari.core.client.link.RecipientStep.Confirm? = null

    /** How often a device link waiting on the other device is polled. Tests set it out of reach and poll by hand. */
    internal var linkPollMs: Long = 2_000L

    /**
     * How long an entry call that waits on a server (sign-in, registration, a device link's pickup, a kit recovery's
     * commit) may take, the key derivation included, before it answers UNREACHABLE. Core sets
     * no other limit; a hostile server could otherwise answer whenever it chooses.
     */
    internal var entryCallMs: Long = 90_000L

    /** Quick unlock, when the platform gave a key and clocks ([AppEngine.keyWrap], [AppEngine.clocks]). */
    internal var quick: QuickUnlockKeeper? = null
        private set
    private val onboardings = HashMap<String, WireOnboarding>()

    internal fun clientFor(origin: String): WireClient = keeper.clientFor(origin)

    /**
     * "Finish setting up this server" (§6.7 Resume) for the established session at [origin], over this device's pins and
     * the one re-authentication path; null when no session is established there.
     */
    internal fun setupResume(origin: String): io.silencelen.andvari.core.client.onboard.SetupResume? {
        if (!this::keeper.isInitialized) return null
        val est = keeper.established?.takeIf { it.origin == origin } ?: return null
        val session = keeper.reauthSession()?.takeIf { it.origin == origin } ?: return null
        // The password gate's REAUTH rule wants a pin in force beside the session (§4.4). Until card 0 is pinned, the
        // setup root's kept offer stands for that pin, exactly as the origin guard already lets this session's credentials
        // go there (`OriginGuard.mayDial`): for this one re-authentication only, and only at the session's own
        // origin while its offer is kept and nothing is pinned or blocked there. Every other gate decision is unchanged.
        val reauth = io.silencelen.andvari.core.client.account.Reauth(session) {
            val pins = trust.gatePins()
            val setupStands = pins.none { it.origin == origin } && trust.pinState(origin) == PinState.None && keeper.mayDial(origin)
            if (setupStands) pins + io.silencelen.andvari.core.client.pin.GatePin(origin, io.silencelen.andvari.core.client.pin.PinRoot.SETUP, session.emailNorm) else pins
        }
        return io.silencelen.andvari.core.client.onboard.SetupResume(est, clientFor(origin), crypto, engine.state, trust, reauth, engine.clock)
    }

    /** The one "Finish setting up this server" prompt while it stands, kept so that a screen sees the same object. */
    private var setupPromptShown: io.silencelen.andvari.core.app.AccountPrompt.FinishServerSetup? = null

    /**
     * §6.7 Resume (R10) at every unlock of the operator account in a desktop app: its server has no card pinned here,
     * because the setup stopped between the registration and card 0. A phone shows nothing (§9.5).
     */
    private fun setupPrompt(open: io.silencelen.andvari.core.client.onboard.EstablishedSession): io.silencelen.andvari.core.app.AccountPrompt.FinishServerSetup? {
        if (!takesSetupLinks || open.role != "operator" || trust.pinState(open.origin) != PinState.None) {
            setupPromptShown = null
            return null
        }
        return setupPromptShown?.takeIf { it.origin == open.origin }
            ?: io.silencelen.andvari.core.app.AccountPrompt.FinishServerSetup(open.origin).also { setupPromptShown = it }
    }

    /**
     * True when a request to [origin] may be sent now (the engine's guard, design §4.4). A host asks this before it
     * opens a WebSocket to [origin]; false before [start].
     */
    fun mayDial(origin: String): Boolean = this::keeper.isInitialized && keeper.mayDial(origin)

    /**
     * The server refused a proof of the master password ([io.silencelen.andvari.core.client.account.Reauthed.PROOF_REFUSED];
     * a wrong password typed here is caught on this device first and never sent). It is never a wrong password:
     * while the session's mark says the account's keys on the server are not the ones this device knows, it
     * is [keys], said as such; otherwise it is [refused], the server's refusal of a proof made here.
     */
    internal fun <R> proofRefused(keys: R, refused: R): R =
        if (this::keeper.isInitialized && keeper.session?.serverKeysNotKnownHere == true) keys else refused

    /** The onboarding of [origin]; its client carries the kept session once one is established there. */
    internal fun onboardingFor(origin: String): WireOnboarding = onboardings.getOrPut(origin) {
        WireOnboarding(
            origin, clientFor(origin), trust, knownDevices, keeper, crypto, engine.state, engine.platform.wireName, engine.deviceName, engine.clock,
            links = entryLinks, knownIdentity = keeper::knownIdentity, work = engine.work,
        )
    }

    // ---- where the app is ----

    /**
     * The app's phase. Every change asks the engine's main check ([onMainOrSaid]): off the main thread the change is not
     * made there, it is made on the main thread ([onMainAgain]). A change that leaves [AppPhase.UNLOCKED] starts a new
     * lock generation, under the same lock that [publish] sets a snapshot under, so a snapshot built before it is never
     * handed out after it.
     */
    internal var phase: AppPhase = AppPhase.STARTING
        set(value) {
            if (!onMainOrSaid("phase")) return onMainAgain { phase = value }
            val leftUnlocked = kotlinx.atomicfu.locks.synchronized(stampLock) {
                val left = field == AppPhase.UNLOCKED && value != AppPhase.UNLOCKED
                if (left) lockGeneration++
                field = value
                left
            }
            // Every road out of the open vault ends the ask, as a lock does: the grace and the one-fill yes go, and an
            // action waiting on its ask is dropped for good, never resumed at the next unlock.
            if (leftUnlocked) ask.ended()
        }

    /** Guards [lockGeneration] and the snapshot set in [publish] against a change of the phase on another thread. */
    private val stampLock = kotlinx.atomicfu.locks.SynchronizedObject()

    /** Counts the times the phase left [AppPhase.UNLOCKED]; read under [stampLock]. */
    private var lockGeneration = 0L

    /**
     * True on the engine's main thread, or where the engine has no check ([AppEngine.mainCheck]). Off it, the test mode
     * ([AppEngine.offMainFails]) throws before anything changes; otherwise the diagnostics say [caller], and only that,
     * and the answer is false.
     */
    private fun onMainOrSaid(caller: String): Boolean {
        val check = engine.mainCheck ?: return true
        if (landingAgain || check()) return true
        if (engine.offMainFails) throw IllegalStateException("$caller ran off the engine's main thread")
        diagnostics.warn(OFF_MAIN_EVENT, caller)
        return false
    }

    /**
     * True while a change posted by [onMainAgain] runs although the main check still says it is off the main thread.
     * Only a broken main check reaches it (one that answers "off main" on the engine's own main thread); a working check
     * never sets it. The change is then made there once, and the calls inside it are not posted again.
     */
    private var landingAgain = false

    /**
     * Makes [change] on the engine's main thread, posted there whole. Where it lands the check is asked once more; if
     * it still says "off main" (it answers wrongly: the post ran on [AppEngine.main]), the change is made there anyway,
     * once and without a second line, so that a wrong check never posts the same change again and again.
     */
    private fun onMainAgain(change: () -> Unit) {
        scope.launch {
            if (landingAgain || engine.mainCheck?.invoke() != false) {
                change()
            } else {
                landingAgain = true
                try {
                    change()
                } finally {
                    landingAgain = false
                }
            }
        }
    }

    internal var busy: Int = 0
    private var closed = false

    /**
     * What the last check of each origin's chain found, where it found something to say (§4.4). `Unreachable` is
     * never recorded: the state before it stays. A server's entry goes when the server is forgotten or followed.
     */
    internal val cardStatuses = HashMap<String, CardStatus>()

    /** The account's email as the person typed it, for screens; the session holds its normal form. */
    internal var accountEmail: String? = null

    internal var retryAfterUntilMs: Long = 0L
    /**
     * The app interface's own scope. An exception that escapes work started here is contained by the scope itself
     * (counted in [AppSnapshot.containedFaults], nothing of it kept), so no platform depends on handing a handler in
     * through `main`; a platform that does hand one in keeps its own.
     */
    internal val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + engine.main + (engine.main[kotlinx.coroutines.CoroutineExceptionHandler] ?: kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> faultContained() }),
    )

    /** Faults [scope] contained; see [AppSnapshot.containedFaults]. */
    private var containedFaults = 0

    private fun faultContained() {
        containedFaults++
        // The publish itself must not throw out of the handler: a fault while publishing is only counted.
        try {
            publish()
        } catch (_: Throwable) {
        }
    }

    private val entryPart = EngineEntry(this)
    private val kitPart = EngineKit(this)

    /** The ask before a secret is shown, copied or (on the phones) filled ([EngineAsk]). */
    internal val ask = EngineAsk(this).also { gate -> kitPart.askBeforeShowingHeldReveal = { resume -> gate.beforeHeldReveal(resume) } }
    private val instanceFlow = EngineInstance(this)
    private val unbound = Unbound(this)
    private val twoStepPart = EngineTwoStep(this)
    private val linksPart = EngineLinks(this, unbound)
    private val contactsPart = EngineContacts(this)
    private val vaultsPart = EngineSharedVaults(this)
    private val devicesPart = EngineDevices(this)
    private val recoveryPart = EngineRecovery(this)
    internal val accountSettingsPart = EngineAccountSettings(this)

    /** The operator views (§9.2): handed out by [EngineDesktopAppApi] only; a phone's API has no way to them. */
    internal val operatorPart = EngineOperator(this)

    internal val twoStepFlow: EngineTwoStep get() = twoStepPart
    internal val devicesFlow: EngineDevices get() = devicesPart
    internal val recoveryFlow: EngineRecovery get() = recoveryPart
    internal val linksFlow: EngineLinks get() = linksPart
    internal val vaultsFlow: EngineSharedVaults get() = vaultsPart
    internal val contactsFlow: EngineContacts get() = contactsPart

    /** The name of the open invitation to [vaultId] on this device ([EngineSharedVaults.openInvitationName]). */
    internal fun openInvitationName(vaultId: String): String? = vaultsPart.openInvitationName(vaultId)

    /**
     * The session ended or moved: what the account's own flows held goes (a two-step key, a connect still to answer, whose
     * settled flow ends: its answer key goes, the pin it made stays).
     */
    private fun endAccountFlows() {
        twoStepPart.ended()
        linksPart.ended()
        contactsPart.ended()
        vaultsPart.ended()
        devicesPart.ended()
        recoveryPart.ended()
        accountSettingsPart.ended()
        operatorPart.locked()
        val held = connectAfterEntry
        connectAfterEntry = null
        if (held != null) entryLinks.dismiss(held)
    }
    internal val entryFlow: EngineEntry get() = entryPart
    internal val instancePart: EngineInstance get() = instanceFlow
    internal val kitFlow: EngineKit get() = kitPart

    override val entry: EntryApi get() = entryPart
    // Each part whose intents can send answers the stopped server's own refusal where the rule of a stopped copy refused
    // one of its requests ([stopAnswered]).
    override val kit: KitApi by lazy { StopAnsweredKit(kitPart) }
    override val instance: InstanceApi get() = instanceFlow
    override val contacts: ContactsApi by lazy { StopAnsweredContacts(contactsPart) }
    override val links: LinksApi by lazy { StopAnsweredLinks(linksPart) }
    override val vaults: SharedVaultsApi by lazy { StopAnsweredVaults(vaultsPart) }
    override val devices: DevicesApi get() = devicesPart
    override val recovery: RecoveryApi by lazy { StopAnsweredRecovery(recoveryPart) }
    override val settings: AccountSettingsApi by lazy { StopAnsweredSettings(unbound) }

    // ---- the vault's content (one composition per unlock) ----

    /** What this unlock opened over the account; null while locked or signed out. */
    internal var vault: EngineVault? = null
        private set

    /** The kept session as last published: its cache file is deleted when the session ends without the app asking. */
    private var lastKept: io.silencelen.andvari.core.client.session.KeptSession? = null

    override val content: io.silencelen.andvari.core.app.content.VaultContent?
        get() = if (phase == AppPhase.UNLOCKED) vault?.takeIf { !it.closed }?.content else null

    /** The vault opened: compose the account's engines on the open session, unless this session's are open already. */
    private fun openVault(carry: QueuedCarry? = null, haltForUpdate: Boolean = false, inMemory: Boolean = false) {
        val open = keeper.established ?: return
        val now = vault
        if (now != null && !now.closed && now.origin == open.origin && now.userId == open.userId) return
        // The opening completes whatever the old vault's close threw, and throws it on at its end; an old vault that does
        // not count as closed stays held, and nothing is composed over it.
        val fault = closeCaught(now)
        if (now != null && !now.closed && fault != null) throw fault
        afterClose({ fault }) { openVaultAfterClose(open, carry, haltForUpdate, inMemory) }
    }

    /** [openVault] once the vault before it closed. */
    private fun openVaultAfterClose(open: io.silencelen.andvari.core.client.onboard.EstablishedSession,carry: QueuedCarry?, haltForUpdate: Boolean, inMemory: Boolean) {
        // A kept policy that cannot be read is not a forbidding one: the copy stays closed, untouched, until the policy is
        // read from the server ([AppSnapshot.closedForPolicy]; the opening's read composes it then). What was kept of its
        // stop stays: no copy opens to say it.
        if (policies.unreadable(open.origin)) {
            vault = null
            return
        }
        // A composition of the account: what was kept of its copy's stop goes (the open copy says it from now on).
        forgetStopOf(open.origin, open.userId)
        // Another account opens here: what a lock kept of any other account's uses goes.
        dropOtherKeptUses(open.origin to open.userId)
        // What a lock or a followed move kept of a copy in memory only goes into this composition of the same account (and
        // only that one); it stays kept where the composition throws, and wherever the composition does not take it.
        val across = waitingAcrossLock?.takeIf { it.origin == open.origin && it.userId == open.userId }
        val mine = carry?.takeIf { it.origin == open.origin && it.userId == open.userId }
        // A composition that throws (the copy's mark cannot be read, or it says stopped and the file then cannot be opened
        // or read again) is remembered for the sign-out's check ([failedOpening]) and thrown on; a cancellation is only
        // thrown on.
        val v = try {
            EngineVault.compose(this, open, joined(across, mine), haltForUpdate, inMemory)
        } catch (c: kotlin.coroutines.cancellation.CancellationException) {
            throw c
        } catch (t: Throwable) {
            failedOpening = open.origin to open.userId
            throw t
        }
        // The copy opened: what was remembered of a failed opening goes.
        failedOpening = null
        // A composition at rest keeps its file's queue by itself: what the lock kept in memory is added to it. One in memory
        // starts with what it was given, unless it owes the policy's wipe: that one is halted for the wipe's run and
        // starts empty, so what the lock kept stays kept, for the next opening of the account, which sends it.
        if (across != null && v.keptAtRest) v.takeCarry(across)
        if (across != null && (v.keptAtRest || !v.wipeOwed)) waitingAcrossLock = null
        // What waits in a copy a followed move could not rename, read from that copy (it outlasts a restart).
        takeLeftBehind(v)
        vault = v
        // Before anything runs in it: an old vault whose move deletion is signed and waiting is closed for writing.
        vaultsPart.composed(v)
        v.follow {
            publish()
            vaultsPart.contentChanged()
            contactsPart.contentChanged()
            recoveryPart.contentChanged()
        }
        composing = true
        try {
            v.start()
        } finally {
            composing = false
        }
        // An "update required" its first sync met while it started: the vault is composed again now, not inside start.
        if (updateCheckDue) {
            updateCheckDue = false
            updateRequiredChanged()
        }
    }

    /** [openVault] is starting a vault; [updateRequiredChanged] waits until it returns ([updateCheckDue]). */
    private var composing = false
    private var updateCheckDue = false

    /** [endVault] for [why], on a road that is not a stop's own end. */
    internal fun endVault(deleteFor: io.silencelen.andvari.core.client.session.KeptSession?, why: CopyDeletion, keepUses: Boolean = false) =
        endVault(deleteFor, CopyRoad.Other(why), keepUses)

    /**
     * The vault closes. With [deleteFor] and a [road] the account is gone from this device by the person's own act
     * (design §4.4, "A session the server ends does not delete the device's copy"): the cache file and the kept records
     * of that account go too (sign-out, a forgotten server, account deletion, an operator account refused on a phone).
     * A lock, and a session the server ended, pass no road: the copy stays. A stopped copy goes only by a stop's own end
     * ([CopyRoad]).
     *
     * The end completes whatever the vault's close throws: every step here runs after it, and the close's throw is
     * thrown on once, at the end ([endVaultCaught] hands it to a caller that has steps of its own to run first).
     */
    internal fun endVault(deleteFor: io.silencelen.andvari.core.client.session.KeptSession?, road: CopyRoad? = null, keepUses: Boolean = false) {
        endVaultCaught(deleteFor, road, keepUses)?.let { throw it }
    }

    /**
     * [endVault], every step of it, answering what the vault's close threw (null: nothing) instead of throwing it: the
     * caller runs its own steps after the end, then throws it on once. A throw of the copy's deletion after a close that
     * threw is added to the close's throw; after a close that threw nothing it is thrown as before.
     */
    internal fun endVaultCaught(deleteFor: io.silencelen.andvari.core.client.session.KeptSession?, road: CopyRoad? = null, keepUses: Boolean = false): Throwable? {
        // The session ends here: the ask's grace with it, and an action waiting on its ask is dropped for good.
        ask.ended()
        val closing = vault?.takeIf { !it.closed && it.keptAtRest }?.let { StopKnown(it.origin, it.userId, it.items.stoppedAtJump) }
        val fault = closeCaught(vault, keepUses)
        // Every end of a session closes the vault here: a vault opened for filling without its kit is no longer open.
        openedWithoutKit = false
        if (deleteFor != null && road != null) {
            lastKept = null
            closingAtRest = closing
            try {
                dropHeld(deleteFor.origin, deleteFor.userId, road)
            } catch (t: Throwable) {
                if (fault == null) throw t
                fault.addSuppressed(t)
            } finally {
                closingAtRest = null
            }
        }
        return fault
    }

    /**
     * [v] closes, answering what its close threw (null: nothing) instead of throwing it. The engine lets go of the vault
     * only once [v] counts as closed: a close that threw before then leaves it held, so a later end closes it and wipes
     * its keys. Every place that closes a vault does it here.
     *
     * A throw that is not an [Exception] (out of memory, a stack overflow, any other error) ends the app at once
     * ([endProcess]), before anything else runs: such an error says the next line may fail too, so the vault could stay
     * open in memory, its keys held, while the app shows itself locked. The process takes the keys with it. Every
     * [Exception], a cancellation among them, is answered as before.
     */
    private fun closeCaught(v: EngineVault?, keepUses: Boolean = false): Throwable? {
        if (v == null) {
            vault = null
            return null
        }
        val fault = try {
            v.close(keepUses)
            null
        } catch (t: Throwable) {
            if (t !is Exception) endProcess()
            t
        }
        if (v.closed) vault = null
        return fault
    }

    /**
     * The steps after a vault's close: they run whatever the close threw ([fault] reads it; null: nothing), and that throw
     * is thrown once at their end. A throw of the steps themselves is added to it as suppressed; after a close that threw
     * nothing, the steps' own throw is thrown as before. A return out of [steps] still throws the close's throw.
     */
    internal inline fun afterClose(fault: () -> Throwable?, steps: () -> Unit) {
        var later: Throwable? = null
        try {
            steps()
        } catch (t: Throwable) {
            later = t
        } finally {
            val f = fault()
            if (f == null) {
                later?.let { throw it }
            } else {
                later?.takeIf { it !== f }?.let { f.addSuppressed(it) }
                throw f
            }
        }
    }

    /** [first] with [next] added to it as suppressed; [next] where [first] is null. */
    internal fun joinFaults(first: Throwable?, next: Throwable?): Throwable? {
        if (first == null) return next
        if (next != null && next !== first) first.addSuppressed(next)
        return first
    }

    // ---- what the content keeps across locks, and the cache files, per account ----

    /**
     * The content's kept records of every account (spec 02 §8): the platform's [AppEngine.contentStores], made once per
     * process, or the API's own in memory. At every unlock it hands the content its stores under the policy as last
     * read ([io.silencelen.andvari.core.app.content.ContentStores.keeping]): files while the policy allows an offline
     * copy, memory otherwise (and then what was on disk for the account goes).
     */
    internal val stores: io.silencelen.andvari.core.app.content.ContentStores by lazy {
        (engine.contentStores ?: io.silencelen.andvari.core.app.content.ContentStores(crypto, null)).also { it.unsavedGone = unsavedKept::gone }
    }

    /** The records of what a lock overtook that outlast their account's end here, for "Forget this server" ([dropHeldAt]). */
    private val unsavedKept: EngineUnsavedKept by lazy { EngineUnsavedKept(engine.state, crypto) }

    /**
     * The accounts, as (origin, user id), whose cache file or kept records may be on this device: written when a vault is
     * composed, so a stop between the end of a session and the deletion of its data is finished at the next start.
     */
    /**
     * The account's changes made here and not sent, for the forgetting after a deletion whose outcome is not known: as a
     * sign-out counts them ([signOutCheck]), plus its signed changes to shared vaults waiting to be sent. Null: this device
     * cannot tell (its copy held and not open, or not readable now). [byIdToo]: false where the end keeps what is kept by
     * the account's id (a sign-out, "Keep me signed in" turned off, an end after which the sweep still knows the account:
     * [knownAfterItsEnd]): its signed changes waiting are then not counted, as they stay. Every end drops the moves kept to finish (each counted as one) and the unfinished
     * "Move everything" runs (each counted as one: its record holds what was copied, not what is left to copy), so they are
     * counted whatever [byIdToo] says. A part that cannot be read now makes the whole "cannot tell", never a smaller number.
     * [heldStoreGoes]: false where the end leaves the account's held store as it is ("Keep me signed in" turned off): the
     * changes parked in it that the open vault does not show stay, so they are not counted.
     */
    internal fun unsentForForgetting(origin: String, userId: String, byIdToo: Boolean = true, heldStoreGoes: Boolean = true): Int? {
        // A copy a followed move could not rename, held at a former address and deleted with this end, may still hold
        // changes the server does not have: what it holds cannot be told apart from what the move carried.
        if (leftBehindAt(origin, userId)) return null
        val v = vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId }
        val items: Int = when {
            v != null -> {
                // A vault open in memory beside the account's own copy at rest (one an opening could not take, read or
                // delete): the end deletes that copy too, so what waits in it counts, each change once.
                val beside = if (v.keptAtRest) null else (waitingBesideMemory(origin, userId) ?: return null)
                // Kept records of the account that lie at rest unread beside it (they could not be carried into it)
                // cannot be counted without them: cannot tell.
                if (!v.keptAtRest && stores.unreadAtRest(origin, userId)) return null
                // With the changes parked in the held store that the opening's cache does not show (a vault kept in place,
                // taken away; or the whole store, still kept beside a copy at rest or in memory): an end that removes the
                // store removes them too. A store that cannot be read makes it "cannot tell".
                val queued = runCatching {
                    unsentOf(joined(v.queued(), beside)!!, if (heldStoreGoes) v.parkedOutOfSight() else emptyList())
                }.getOrNull() ?: return null
                // A conflict copy of an item with files that waits (kept with its files in the copy) is one change more.
                val copies = runCatching { v.items.conflictCopiesWaiting() }.getOrNull() ?: return null
                queued + (v.content.keptSavesWaiting() ?: return null) + (v.content.movesWaiting() ?: return null) + copies
            }
            // No copy and no kept records: only the held copies a rule's removal kept apart ([EngineHeldStore]) may hold
            // changes, each parked one counted as the holding area's are (read without the keys).
            (origin to userId) !in held() -> EngineHeldStore.counts(this, origin, userId).second
            else -> return null
        }
        val moving = EngineSharedVaults.unfinishedMovesCounted(engine.state, origin, userId) ?: return null
        val signed = if (byIdToo) signedUnsentLogRecords(userId, strict = true)?.size ?: return null else 0
        return items + moving + signed
    }

    /**
     * What waits in the account's own copy at rest while its vault is open in memory: nothing where there is no copy or
     * it holds nothing to send ([VaultCacheFiles.holdsUnsent]); null where that cannot be told or the copy cannot be read.
     */
    private fun waitingBesideMemory(origin: String, userId: String): QueuedCarry? {
        val none = QueuedCarry(origin, userId, emptyList(), emptyList(), emptyList())
        val files = engine.cacheFiles ?: return none
        val name = EngineVault.cacheName(this, origin, userId)
        val holds = runCatching { files.holdsUnsent(name, userId) }.getOrNull() ?: return null
        return if (holds) EngineVault.waitingAtRest(files, origin, userId, name, true) else none
    }

    /**
     * The records of [userId]'s signed changes to shared vaults that wait to be sent, one per vault: those the engine's
     * index names and those of the same form it does not name (a store written part-way). Where the store lists its keys,
     * only records that exist (an index entry with no record holds nothing to send). The forgetting counts exactly these
     * and removes exactly these ([dropSignedUnsentLogChanges]). [strict], for a count: null where the index or the list of
     * keys cannot be read now (the count cannot be made); otherwise what could be read.
     */
    private fun signedUnsentLogRecords(userId: String, strict: Boolean = false): Set<String>? {
        val st = engine.state
        val out = LinkedHashSet<String>()
        val index = runCatching { st.get("ovh.log|$userId|pending-index") }
        if (strict && index.isFailure) return null
        index.getOrNull()?.split(',')?.filter { it.isNotEmpty() }?.forEach {
            out += io.silencelen.andvari.core.client.log.StoredVaultLogs.recordKey(userId, it, "pending")
        }
        val keys = runCatching { st.keys() }
        if (strict && keys.isFailure) return null
        val listed = keys.getOrNull() ?: return out
        out.retainAll(listed)
        listed.filterTo(out) { it.startsWith("ovh.log|$userId|") && it.endsWith("|pending") }
        return out
    }

    /**
     * The forgetting after a deletion whose outcome is not known: [userId]'s signed changes to shared vaults that were never
     * sent (or whose sending is not known) go, with their index; nothing else the engine keeps for the account.
     */
    internal fun dropSignedUnsentLogChanges(userId: String) {
        val st = engine.state
        for (k in signedUnsentLogRecords(userId).orEmpty()) runCatching { st.set(k, null) }
        runCatching { st.set("ovh.log|$userId|pending-index", null) }
    }

    /** The user ids whose copy or kept records this device holds at [origin] ([HELD_KEY]). */
    internal fun heldAt(origin: String): List<String> = held().filter { it.first == origin }.map { it.second }

    /**
     * This device keeps something of an account at [origin] other than [userId] (whose address is [emailNorm]): a copy held,
     * a device row or an address's record of another address, or a record kept per origin under another user id (its
     * trust records among them, and the record of another account's identity key that a forgetting kept: forgetting the
     * server would take that key, and the earlier account would then be taken under another key). A store that cannot
     * list its keys counts as keeping something (the safer reading: the server stays known).
     */
    internal fun othersKnownAt(origin: String, userId: String, emailNorm: String): Boolean {
        if (heldAt(origin).any { it != userId }) return true
        val keys = runCatching { engine.state.keys() }.getOrNull() ?: return true
        val byAddress = listOf("ovh.dev|", io.silencelen.andvari.core.client.session.SessionKeeper.EMAIL_BINDING_PREFIX)
        val byAccount = PinStore.originKeyed().filter { FORGOTTEN_PER_ORIGIN[it] != false }
        val earlierKey = io.silencelen.andvari.core.client.session.SessionKeeper.EARLIER_IDENTITY_PREFIX + origin + "|"
        return keys.any { k ->
            (k.startsWith(earlierKey) && k.removePrefix(earlierKey) != userId) ||
                byAddress.any { p -> k.startsWith("$p$origin|") && k.removePrefix("$p$origin|") != emailNorm } ||
                byAccount.any { p -> k.startsWith("$p$origin|") && k.removePrefix("$p$origin|").substringBefore('|').let { it.isNotEmpty() && it != userId } }
        }
    }

    /**
     * A confirmed deletion of [userId] at [origin] while this device keeps something of another account there: exactly the deleted
     * account's records go (as at the forgetting of an earlier account: its data, every record kept under its id, its
     * per-origin records, the mark of a kit shown for its address, a kit's notice for its address), and the server stays
     * known with everything of the other accounts. [tied]: whether something at another server ties the account, as read
     * before anything of the deletion was removed ([PinStore.tiedElsewhere]).
     */
    internal fun dropDeletedAccountOnly(origin: String, emailNorm: String, userId: String, tied: Boolean) {
        // The copy went already, once, as the deletion's own ([sessionGone]): not a second time as a forgetting.
        dropForgotten(origin, emailNorm, userId, emptyList(), deletion = true, tied = tied)
        kitMarksForgotten(origin, emailNorm)
        // The device's own row at that server for the deleted account's address: the account it served is gone.
        runCatching { engine.state.set("ovh.dev|$origin|$emailNorm", null) }
        // So is the notice that this device remembers it.
        remembering.remove("$origin|$emailNorm")
    }

    /** The copies held; a line that is not `origin|userId` with an account's id is dropped, and the next rewrite clears it. */
    private fun held(): List<Pair<String, String>> = engine.state.get(HELD_KEY).orEmpty().split('\n').mapNotNull(::heldLine)

    private fun setHeld(list: List<Pair<String, String>>) {
        engine.state.set(HELD_KEY, list.distinct().joinToString("\n") { "${it.first}|${it.second}" }.ifEmpty { null })
    }

    /**
     * Per held copy (origin, user id), the mark it got when it was last newly noted as held ([noteHeld]); a copy noted
     * before this process started has none (0). A copy let go and held again gets a new mark, so a forget check given
     * for the copy held before tells it apart ([ForgetStop.copies]). Kept in memory only: the forget checks it is
     * compared for are kept in memory only too, and a new process hands out new ones.
     */
    private var heldMarks: Map<Pair<String, String>, Long> = emptyMap()
    private var heldMarkLast = 0L

    /** The mark of the copy of [userId] held at [origin] ([heldMarks]). */
    private fun heldMark(origin: String, userId: String): Long = heldMarks[origin to userId] ?: 0L

    /** The vault of [userId] at [origin] is about to keep data on this device. */
    internal fun noteHeld(origin: String, userId: String) {
        val now = held()
        if ((origin to userId) !in now) {
            setHeld(now + (origin to userId))
            heldMarkLast += 1
            heldMarks = heldMarks + ((origin to userId) to heldMarkLast)
        }
    }

    /**
     * The account [userId] is gone from this device by the person's own act: its cache file and its kept records go, at
     * [origin] and at every address it was held at before a followed move. An end at [origin] (a sign-out, a deletion it
     * confirmed) is that server's alone: a copy of the same account id held at another server this device still knows
     * (one that serves the same accounts, or one whose move was not followed) is that server's, and stays, with whatever
     * waits in it unsent ([heldAtOriginOnly]).
     */
    private fun dropHeld(origin: String, userId: String, road: CopyRoad): Boolean? {
        val all = held()
        val gone = all.filter { it.second == userId && heldAtOriginOnly(origin, it.first) }
        // The held list lets go first: a copy whose deletion is refused is held again by the deletion itself.
        setHeld(all - gone.toSet())
        val accounts = (gone + (origin to userId)).distinct()
        // The ask key goes with the account, whatever becomes of its copy.
        for ((o, u) in accounts) ask.keyGoneWith(o, u)
        val each = accounts.map { (o, u) -> dropData(o, u, road).also { if (it == true) engine.state.set(leftKey(o, u), null) } }
        // False where a copy stayed at rest (refused, or its file could not be deleted); null where one waits behind a run.
        return if (false in each) false else if (null in each) null else true
    }

    /**
     * Whether [heldAt], an address an account was held at, is [origin]'s own for an end at [origin]: [origin]
     * itself, or a former address of it (a followed move leaves no pin there). Another server this device still knows is not.
     */
    private fun heldAtOriginOnly(origin: String, heldAt: String): Boolean = heldAt == origin || trust.pinState(heldAt) == PinState.None

    /**
     * Every account held at [origin] goes: its server is forgotten (its records there go with its pin), by [road]: the
     * person's "Forget this server" ([CopyRoad.StopEnd.forgettingTheServer]), or a deletion that forgets its server too.
     */
    internal fun dropHeldAt(origin: String, road: CopyRoad = CopyRoad.Other(CopyDeletion.FORGOT_SERVER)): List<String> {
        val all = held()
        val there = all.filter { it.first == origin }
        // The held list lets go first: a copy whose deletion is refused is held again by the deletion itself.
        setHeld(all - there.toSet())
        // The ask key of every account there goes with the server, held or not.
        for ((o, u) in there) ask.keyGoneWith(o, u)
        ask.keysGoneAt(origin)
        for ((o, u) in there) if (dropData(o, u, road) == true) engine.state.set(leftKey(o, u), null)
        // What a lock overtook of an account that signed out before (it is no longer held here) goes too.
        for (name in unsavedKept.namesAt(origin)) stores.dropUnsaved(name)
        // Nothing of the server stays: the notice of a policy's wipe there neither, whoever's it was.
        policyWipe.forgetNoticesAt(origin)
        return there.map { it.second }
    }

    /**
     * An account's data goes only when its end was the person's own completed act (a
     * sign-out, "Forget this server", the account's deletion), which the keeper records durably before the session's
     * record goes ([SessionKeeper.endedByOwnAct]). What such an end left behind (a stop before its data was deleted)
     * goes here; an account that is only not kept (no such record: a store the platform lost, a call the person left)
     * keeps its data, and the person's own sign-out or "Forget this server" deletes it. Run at every start and after
     * every own act. Each end takes what its server's end takes ([dropHeld]: there and at its former addresses), with its
     * reason; an end an earlier build recorded without one is settled as a sign-out, as those builds settled every end.
     */
    private fun settleOwnEnds(atStart: Boolean = false) {
        val kept = keeper.session
        val heldNow = held()
        for (e in keeper.ownEnds()) {
            val (o, u) = e.origin to e.userId
            val why = when (e.why) {
                io.silencelen.andvari.core.client.session.SessionKeeper.OWN_END_DELETED -> CopyDeletion.ACCOUNT_DELETED
                io.silencelen.andvari.core.client.session.SessionKeeper.OWN_END_FORGOTTEN -> CopyDeletion.FORGOT_SERVER
                else -> CopyDeletion.SIGNED_OUT
            }
            // Of the logins the phone caught, the end finished here takes what the same end takes when nothing cuts it:
            // a deletion the account's own entries, a forgetting of the server those of its
            // server's accounts ("Forget this server", and the forgetting after a deletion whose outcome is not known, which
            // this record does not tell apart: the one that takes fewer of another account's), a sign-out the account's own.
            val caught = when (e.why) {
                io.silencelen.andvari.core.client.session.SessionKeeper.OWN_END_DELETED -> CaughtLoginsGo.THE_ACCOUNTS
                io.silencelen.andvari.core.client.session.SessionKeeper.OWN_END_FORGOTTEN -> CaughtLoginsGo.THE_SERVERS
                else -> CaughtLoginsGo.THE_ACCOUNTS
            }
            // The kept session spares the end's copies only where it is that account at that server (or a former address
            // of it): the same id kept at another server is that server's, and the end at [o] still takes what [o] held.
            val keptThere = kept != null && kept.userId == u && heldAtOriginOnly(o, kept.origin)
            // A record of an end is not the person's answer: a stopped copy stays ([deleteCopyAtRest]).
            // A sign-out cut part-way may have let go of the held list already: what it left is taken all the same.
            val underWay = atStart && e.why == io.silencelen.andvari.core.client.session.SessionKeeper.OWN_END_SIGNING_OUT
            if (!keptThere && (underWay || heldNow.any { it.second == u && heldAtOriginOnly(o, it.first) })) dropHeld(o, u, CopyRoad.Other(why, caught))
            // The account's own end settles "the deletion's outcome is not known yet" too (design point 4).
            accountSettingsPart.setDeletionOutcomeUnknown(o, u, false)
            keeper.ownEndSettled(o, u)
        }
    }

    /**
     * The record of [keptMark] at [origin] goes where it is [userId]'s and this device keeps no session of that account
     * there (a deletion's end, finished at a start after a stop: this process never held that mark in memory).
     */
    internal fun keptMarkGone(origin: String, userId: String) {
        if (keeper.session?.let { it.origin == origin && it.userId == userId } == true) return
        val key = KEPT_MARK_PREFIX + origin
        if (engine.state.get(key)?.startsWith("$userId|") == true) engine.state.set(key, null)
    }

    /** [settleOwnEnds], for a deletion finished at a start ([EngineAccountSettings.settleDeletions]). */
    internal fun settleOwnEndsNow() = settleOwnEnds()

    /** Every wipe of a copy takes the one lock the policy's run holds ([EnginePolicyWipe]): it waits for a run under way. */
    /** True when the copy's file is gone (or there are no cache files), false when it stays, null when the wipe waits behind a run. */
    private fun dropData(origin: String, userId: String, road: CopyRoad): Boolean? {
        val why = road.why ?: return false
        // A wipe that waits behind a run is recorded durably first: the held list lets go of the account at once, and a
        // stop before the run ends would otherwise forget it. The next start makes it ([ownWipesAtStart]).
        val waits = policyWipe.lock.held
        if (waits) policyWipe.ownWipeWaits(origin, userId, why)
        var gone: Boolean? = null
        policyWipe.lock.now {
            gone = dropDataLocked(origin, userId, road)
            policyWipe.ownWipeMade(origin, userId)
            // Made after the run's own redraw: what it took (a notice among it) leaves the screens now.
            if (waits) publish()
        }
        return gone
    }

    /**
     * Where the engine's diagnostics go ([CoreLog]): the host sets it before [start]. Silent by default. The sweep of
     * accounts this device no longer knows says here when it removed nothing or stopped.
     */
    var diagnostics: io.silencelen.andvari.core.client.CoreLog = io.silencelen.andvari.core.client.CoreLog.Silent

    /**
     * The sweep ([AccountSweep]): at every start after the settling of own ends and of forgettings, and at the end of a
     * deletion the server confirmed, of "Forget this server" and of the forgetting of an earlier account.
     */
    internal fun sweepAccounts(): AccountSweep.Outcome =
        AccountSweep.run(engine.state, engine.secure, if (keeperReady) keeper.session?.userId else null, diagnostics)

    /**
     * Whether what is kept by [userId]'s id stays at the end of that account at [origin] under the address [emailNorm] (a
     * deletion there, the forgetting of it as an earlier account there): something at another server ties it
     * ([PinStore.tiedElsewhere]), or the sweep's own rule knows it apart from what this end removes ([knownApartFrom]). Read
     * before anything of the end is removed. So the tie never removes a record that the sweep would keep.
     */
    internal fun keptElsewhere(userId: String, origin: String, emailNorm: String): Boolean =
        PinStore.tiedElsewhere(engine.state, userId, origin) || userId in knownApartFrom(origin, emailNorm)

    /**
     * The accounts the sweep's rule knows apart from what an end at [origin] removes ([AccountSweep.knownApartFrom]): for an
     * account's end, under the address [emailNorm], with the copies it held at [origin] and its former addresses; for
     * "Forget this server" ([emailNorm] null), every address record there and the copies held at [origin] itself.
     */
    internal fun knownApartFrom(origin: String, emailNorm: String?): Set<String> = AccountSweep.knownApartFrom(
        engine.state, engine.secure, if (keeperReady) keeper.session?.let { it.origin to it.userId } else null, origin, emailNorm,
    ) { heldAt -> if (emailNorm == null) heldAt == origin else heldAtOriginOnly(origin, heldAt) }

    /**
     * Whether the sweep that closes the end of [userId]'s account at [origin] ([sweepAccounts]) will still know the account,
     * so that what is kept by its id stays: read before anything of the end is removed, by the sweep's own rule
     * ([AccountSweep.knownApartFrom]) under the address [emailNorm] (null: "Forget this server", which removes every address
     * record there), with the account's copies at [origin] and at its former addresses gone, as the end of that account
     * takes them ([heldAtOriginOnly]). A tie that only [PinStore.tiedElsewhere] sees (a record at another server under the
     * account's address with no address record there) keeps nothing past the sweep. The session record the secure store
     * holds goes where the end clears it, whatever server it names: "Forget this server" ends the kept session there and
     * clears the record; the earlier account's forgetting clears it with the copy it removes, or, where this process keeps
     * no session, where the record names that account or is not JSON ([storedSessionGoes]). Every end first settles the
     * person's own unfinished ends ([settleOwnEnds]), which take a copy of the account held at such an end's server or at
     * an address with no pin ([heldAtOriginOnly]) unless that copy is stopped: a copy held there keeps the account known
     * only maybe. Null: this device cannot tell (a record that could keep the account known cannot be read now, or only
     * such a copy keeps it known). The question of such an end counts what is kept by the id exactly where this says no:
     * what it counts goes, and what it leaves out stays.
     */
    internal fun knownAfterItsEnd(userId: String, origin: String, emailNorm: String?): Boolean? {
        val kept = if (keeperReady) keeper.session else null
        val storedGoes: (String) -> Boolean = when {
            !keeperReady -> { _ -> false }
            kept != null && kept.origin == origin && (emailNorm == null || (kept.userId == userId && kept.emailNorm == emailNorm)) -> { _ -> true }
            kept == null && emailNorm != null -> { text -> storedSessionGoes(text, userId) }
            else -> { _ -> false }
        }
        return AccountSweep.knownAfter(
            engine.state, engine.secure, kept?.let { it.origin to it.userId }, origin, emailNorm, { heldAt -> heldAtOriginOnly(origin, heldAt) }, storedGoes,
            { endAt, heldAt -> heldAtOriginOnly(endAt, heldAt) },
        )?.knows(userId)
    }

    /**
     * [unsentForForgetting] for an end whose sweep still knows the account where [tied] (its signed changes waiting then
     * stay, uncounted). [tied] null, as [knownAfterItsEnd] answers where it cannot tell: the count where it is the same
     * either way (nothing kept by the id waits), and "cannot tell" (null) where the tie decides it.
     */
    private fun unsentUnderTie(origin: String, userId: String, tied: Boolean?): Int? =
        if (tied != null) unsentForForgetting(origin, userId, byIdToo = !tied)
        else unsentForForgetting(origin, userId, byIdToo = true)?.takeIf { it == unsentForForgetting(origin, userId, byIdToo = false) }

    /**
     * Whether the forgetting of the earlier account [userId], where this process keeps no session, clears the secure store's
     * session record [text] ([SessionKeeper.forgetEarlierAccount]): it names that account, or it does not read as JSON.
     */
    private fun storedSessionGoes(text: String, userId: String): Boolean {
        val json = runCatching { io.silencelen.andvari.core.model.wire.WireJson.json.parseToJsonElement(text) }.getOrNull() ?: return true
        val named = ((json as? kotlinx.serialization.json.JsonObject)?.get("userId") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        return named == userId
    }

    /** What a stop left of the person's own wipes that waited behind a policy's run is made now. */
    private fun ownWipesAtStart() {
        // A record of a wipe is not the person's answer: a stopped copy stays ([deleteCopyAtRest]), and takes nothing.
        // Of the logins the phone caught, each wipe takes the account's own entries, and no other account's (the record
        // names the one account, whichever end it was: each account of a forgotten server has its own; a sign-out takes
        // the account's own, as a sign-out does).
        for ((o, u, why) in policyWipe.ownWipesLeft()) {
            dropData(o, u, CopyRoad.Other(why, CaughtLoginsGo.THE_ACCOUNTS))
        }
    }

    /**
     * The road by which a forgetting of an earlier account that the app's own stop cut is finished ([settleForgettings], or
     * the next confirmation under the same address): the person's confirmation is of another moment, so a stopped copy
     * stays ([deleteCopyAtRest]); of the logins the phone caught, only the forgotten account's go, as when nothing cuts it.
     */
    private fun forgottenAccountRoad(): CopyRoad = CopyRoad.Other(CopyDeletion.FORGOT_SERVER, CaughtLoginsGo.THE_ACCOUNTS)

    /**
     * The one deletion of a copy at rest (its cache file, which carries the mark of a stop): by [road]. A copy whose mark
     * says it stopped at a jump of the server's change counter goes only by a stop's own
     * end ([CopyRoad.StopEnd]); on every other road nothing is deleted and null is
     * answered. A copy whose mark cannot be read may be a stopped one: on those roads it is not deleted either, the
     * policy's run that forbids a copy included, whose removal stays owed. Where the
     * copy says that it is stopped, the stop is known from then on ([stopStaysAtRest]); a mark that cannot be read leaves
     * nothing known, so the next reading decides. Otherwise true when the file is gone (or there are no cache files),
     * false when it could not be deleted. Called under the lock every wipe takes.
     */
    internal fun deleteCopyAtRest(origin: String, userId: String, road: CopyRoad): Boolean? {
        val files = engine.cacheFiles ?: return true
        if (road !is CopyRoad.StopEnd) {
            val stopped = copyStopRead(origin, userId)
            if (stopped == true) stopStaysAtRest(origin, userId)
            // A mark that cannot be read may be a stop's: every road but a stop's own end keeps the copy.
            if (stopped != false) return null
        }
        return runCatching { files.delete(EngineVault.cacheName(this, origin, userId)) }.getOrDefault(false)
    }

    /**
     * Whether the copy at rest of [userId] at [origin] says that it is stopped at a jump of the server's change counter:
     * the open vault's own reading where it is open over that copy, else the copy's mark read from its file. A file whose
     * mark cannot be read says nothing here ([copyStopRead] tells it apart). With no cache files, nothing is at rest.
     */
    internal fun copyStopped(origin: String, userId: String): Boolean = copyStopRead(origin, userId) == true

    /** A vault open over the copy at rest of [userId] at [origin] is being composed again ([recompose]) right now. */
    internal fun composingOverCopy(origin: String, userId: String): Boolean =
        closingAtRest?.let { it.origin == origin && it.userId == userId } == true

    /** [copyStopped], with null where the copy's mark cannot be read. */
    internal fun copyStopRead(origin: String, userId: String): Boolean? {
        val files = engine.cacheFiles ?: return false
        vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId && it.keptAtRest }?.let { return it.items.stoppedAtJump }
        closingAtRest?.takeIf { it.origin == origin && it.userId == userId }?.let { return it.stopped }
        return runCatching { files.stopMarked(EngineVault.cacheName(this, origin, userId), userId) }.getOrNull()
    }

    /**
     * What the vault open over a copy at rest said of its stop, while it is being closed for that copy's deletion or for
     * a composition over it in memory ([endVault], [recompose]): the copy is not read again for it.
     */
    private var closingAtRest: StopKnown? = null

    /**
     * [dropData] under the lock; true when the cache file is gone (or there are no cache files). A stopped copy that
     * [road] may not delete ([deleteCopyAtRest]) loses nothing: its file, its kept records, the save queue and its
     * records stay, and it stays held; false then.
     */
    private fun dropDataLocked(origin: String, userId: String, road: CopyRoad, memoryToo: Boolean = true, counted: CountedRecords? = null): Boolean {
        val why = road.why ?: return false
        val gone = deleteCopyAtRest(origin, userId, road)
        if (gone == null) {
            // Refused: the copy stays at rest with its mark, and the device still holds it.
            noteHeld(origin, userId)
            return false
        }
        // The person's own end takes the copy, and with it any wipe still owed for it, and the held copies a rule's removal
        // kept apart from the copy ([EngineHeldStore]): a policy's removal never takes them.
        if (why != CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY) {
            policyWipe.forget(origin, userId)
            EngineHeldStore.delete(this, origin, userId)
        }
        // What was kept of the copy's stop goes with the copy, and so does a failed opening of it.
        forgetStopOf(origin, userId)
        forgetFailedOpeningOf(origin, userId)
        // After an account's deletion, or forgetting it with its server, nothing of it stays: its notice neither. A
        // sign-out keeps it (the person reads it at the next sign-in or on the first screen).
        if (why == CopyDeletion.ACCOUNT_DELETED || why == CopyDeletion.FORGOT_SERVER) policyWipe.forgetNotice(origin, userId)
        dropKeptRecords(origin, userId, road, memoryToo, counted)
        return gone
    }

    /**
     * What waits of the account [userId] at [origin] outside its cache file, to be sent or finished, goes by [road]: what
     * a lock kept in memory, the content's kept records ([ContentStores.drop]: saves and moves kept to finish, with their
     * files), the uses a lock kept, an unfinished "Move everything" and the record of the person's own departures. The one
     * list of both ends that take it: the deletion of a copy by the person's own end ([dropDataLocked], a sign-out among
     * them) and "Keep me signed in" turned off over a stopped copy ([keepOffEnd]), which is not a sign-out: the session and
     * the quick-unlock key are not touched here. Neither are the signed changes to shared vaults, kept by the account's id.
     * Nothing where [road] names no reason. Called under the lock every wipe takes. [memoryToo] false: of the content's
     * kept records only those at rest go ([ContentStores.dropAtRest]), for the wipe of a copy counted earlier; with it
     * [counted], where given, names the moves and departures that were counted.
     */
    private fun dropKeptRecords(origin: String, userId: String, road: CopyRoad, memoryToo: Boolean = true, counted: CountedRecords? = null) {
        val why = road.why ?: return
        // What a lock kept in memory of that account goes with the person's own end (the policy's wipe is of the copy at
        // rest only: what waits in memory is not part of it, and is sent after the next unlock).
        if (why != CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY && waitingAcrossLock?.let { it.origin == origin && it.userId == userId } == true) waitingAcrossLock = null
        // The logins the phone caught wait outside the copy and its backup file: the road says which go ([CopyRoad.caught]).
        if (memoryToo) stores.drop(origin, userId, why, road.caught) else stores.dropAtRest(origin, userId)
        // The person's own end takes this device's record of the shared vaults it adopted: an accept after the next sign-in
        // waits for a read of the history (the policy's wipe is of the copy only).
        if (why != CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY) io.silencelen.andvari.core.client.log.StoredVaultLogs.dropAdoptions(engine.state, userId)
        // What a lock overtook outlasts a sign-out and a policy's removal, and the account may then leave the held list:
        // its record's name is noted, so that forgetting the server takes it too.
        if ((why == CopyDeletion.SIGNED_OUT || why == CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY) && stores.holdsUnsaved(origin, userId)) {
            unsavedKept.note(origin, io.silencelen.andvari.core.client.items.ItemCacheNames.keptPrefix(crypto, origin, userId), stores::holdsUnsavedNamed)
        }
        // Uses a lock kept for the account go with its data: behavioural records never outlive the person's own end.
        dropKeptUses(origin, userId)
        // An unfinished "Move everything" is the account's too: its record goes with the account's data. So does the record
        // of the person's own departures still waiting for an answer. Where [counted] names those that were counted, only
        // those go: an opening in memory beside the counted copy may have begun a move or a departure since.
        if (counted == null) EngineSharedVaults.dropMoves(engine.state, origin, userId) else EngineSharedVaults.dropMovesCounted(engine.state, origin, userId, counted)
        if (counted == null) EngineSharedVaults.dropOwnDepartures(engine.state, origin, userId) else EngineSharedVaults.dropOwnDeparturesCounted(engine.state, origin, userId, counted)
    }

    // ---- the policy that forbids the offline copy (EnginePolicyWipe) ----

    /** The policy's run, its marks and its notice. */
    internal val policyWipe = EnginePolicyWipe(this)

    /** The copies, as (origin, user id), that may be on this device. */
    internal fun heldCopies(): List<Pair<String, String>> = held()

    /** [keeper] is made (after [start]'s first steps). */
    internal val keeperReady: Boolean get() = this::keeper.isInitialized

    /** The kept session is [userId]'s at [origin] and the server has not ended it: a request of the run may go. */
    internal fun sessionOf(origin: String, userId: String): Boolean =
        keeper.session?.let { it.origin == origin && it.userId == userId && !it.endedByServer } == true

    /** Nothing is sent to [origin] (forked, damaged, moving, or the session there ended by its server). */
    internal fun serverStoppedFor(origin: String): Boolean = serverStopped(origin)

    /** The policy's wipe, under the lock the run holds: the copy goes; true once its cache file is gone. */
    internal fun dropCopyLocked(origin: String, userId: String): Boolean = dropDataLocked(origin, userId, CopyRoad.Other(CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY))

    /**
     * The wipe of a copy counted earlier, under the lock the run holds: the copy at rest goes (its file and its records at
     * rest) and what an opening of this process holds in memory stays, since the count did not hold it; true once the
     * cache file is gone. [counted]: the moves and departures that were there when the wipe was put aside to wait at a
     * start; only those go. Null: all of them go.
     */
    internal fun dropCountedCopyLocked(origin: String, userId: String, counted: CountedRecords? = null): Boolean {
        // The held copies go to the held store first, as at the run's own count (a count kept by an earlier build did
        // not carry them); a store that cannot be written keeps the copy and its mark, for the next start.
        val files = engine.cacheFiles
        if (files != null && copyStopRead(origin, userId) == false) {
            val copy = runCatching { files.open(EngineVault.cacheName(this, origin, userId), userId) }.getOrNull()
            if (copy != null) {
                val carried = try {
                    EngineHeldStore.carry(this, origin, userId, copy)
                } finally {
                    runCatching { copy.close() }
                }
                if (!carried) return false
            }
        }
        return dropDataLocked(origin, userId, CopyRoad.Other(CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY), memoryToo = false, counted = counted)
    }

    /** A record of saves kept to be finished is there for the account (on disk or in memory), found without opening it. */
    internal fun mayHoldKeptRecords(origin: String, userId: String): Boolean = stores.mayHoldKeptSaves(origin, userId)

    /**
     * The vault over a copy about to be wiped closes (as at a lock, nothing kept for later), answering what its close
     * threw (null: nothing): the caller runs the wipe's own steps first, then throws it on.
     */
    internal fun closeVaultForWipe(): Throwable? = closeCaught(vault)

    /**
     * After the policy's wipe, while the account is open: composed again, in memory, from the server. [besideCopy]: the
     * copy is still at rest (its deletion refused), and the composition is in memory beside it without reading it.
     */
    internal fun reopenAfterWipe(besideCopy: Boolean = false) {
        openVault(inMemory = besideCopy)
        if (phase == AppPhase.UNLOCKED && keeper.session?.endedByServer != true) {
            recoveryPart.recomposed()
            devicesPart.recomposed()
            contactsPart.recomposed()
        }
    }

    override fun dismissPolicyWipe(notice: io.silencelen.andvari.core.app.PolicyWipeNotice) {
        if (closed) return
        policyWipe.dismiss(notice)
    }

    override fun policyWipeOwed(origin: String, userId: String): Boolean = policyWipe.owed(origin, userId) || policyWipe.counted(origin, userId)

    /** The uses a lock kept for [userId] at [origin] go (and the record under its old, id-only key). */
    private fun dropKeptUses(origin: String, userId: String) {
        engine.state.set(EngineVault.keptUsesKey(origin, userId), null)
        engine.state.set(EngineVault.legacyKeptUsesKey(userId), null)
    }

    /**
     * Kept uses stay only while keeping is allowed. [except] (the account opening now) keeps
     * its own; every other account held on this device loses its record (another account is in use here now), and with
     * [except] null every account does (the platform's consent to keep anything at rest turned off).
     */
    private fun dropOtherKeptUses(except: Pair<String, String>?) {
        for ((o, u) in held()) if ((o to u) != except) {
            engine.state.set(EngineVault.keptUsesKey(o, u), null)
            if (except == null || u != except.second) engine.state.set(EngineVault.legacyKeptUsesKey(u), null)
        }
    }

    /**
     * A followed move from [from] to [to] (design §4.4): the account's copy goes with it, never deleted (it holds
     * changes not yet sent). The cache file and the kept records are carried to the new names; what cannot be carried
     * now stays under the old names (still listed as held, so the person's own end deletes it), and the new address
     * starts from the server.
     *
     * Where the cache file cannot be renamed (the new name is taken, or the platform refuses), what waits in it to be
     * sent is not left behind ([leaveBehind]): the old copy is marked as owed to [to], and every opening of the account
     * at [to] takes what it holds ([takeLeftBehind]), after a restart too.
     */
    private fun carryData(from: String, to: String, userId: String) {
        if (from == to) return
        val files = engine.cacheFiles
        // A copy left behind at an earlier move and owed to [from] is owed to [to] now.
        for ((o, u) in held()) {
            if (u != userId) continue
            val mark = engine.state.get(leftKey(o, u))?.split('\n') ?: continue
            if (mark.first() == from) engine.state.set(leftKey(o, u), (listOf(to) + mark.drop(1)).joinToString("\n"))
        }
        // Read before the policy's mark follows the copy: a copy whose wipe is owed sends what waits by its own run.
        val owed = files != null && (policyWipe.owed(from, userId) || policyWipe.counted(from, userId))
        val filesCarried = if (files != null) {
            ItemCacheNames.carry(crypto, from, to, userId) { a, b -> files.rename(a, b) }
        } else {
            true
        }
        if (files != null && !filesCarried) leaveBehind(files, from, to, userId, owed)
        val keptCarried = stores.carry(from, to, userId)
        // The uses a lock kept go with the account to its new address (the record is sealed to the account, not the address).
        engine.state.get(EngineVault.keptUsesKey(from, userId))?.let {
            engine.state.set(EngineVault.keptUsesKey(to, userId), it)
            engine.state.set(EngineVault.keptUsesKey(from, userId), null)
        }
        // A wipe the server's policy calls for follows the copy: the mark names the same account's copy at the new address
        // (and stays at the old one too while part of the copy is still there).
        policyWipe.moved(from, to, userId, partly = !(filesCarried && keptCarried))
        noteHeld(to, userId)
    }

    /**
     * The copy of [userId] at [from] stayed under its old name at a followed move to [to]. The old copy stays: no road of
     * the move deletes it. While it may still hold changes the server does not have, it is marked ([leftKey]) as owed to
     * [to]: the mark is kept on the device, so every opening of the account at [to] reads what waits in it and takes it
     * ([takeLeftBehind]), after a restart too; and a count of the account's changes before an end that deletes it says
     * it cannot tell ([leftBehindAt]), so the person is asked first. A copy whose wipe is owed ([owed]: its own run sends
     * what waits) is only marked ([LEFT_KEPT_ONLY]), so nothing of it is sent twice; one that cannot be read now, or a
     * stopped one, is read again at each opening and taken only once it can be read and is not stopped. Nothing waiting:
     * nothing is marked.
     */
    private fun leaveBehind(files: VaultCacheFiles, from: String, to: String, userId: String, owed: Boolean) {
        val q = if (owed) null else leftQueue(files, from, userId)
        if (q != null && unsentOf(q) == 0) return
        engine.state.set(leftKey(from, userId), if (owed) LEFT_KEPT_ONLY else to)
        noteHeld(from, userId)
    }

    /**
     * What waits in the cache file of [userId] at [origin], read with no vault over it, its replaced flagged rows with it
     * ([QueuedCarry.of]); null where it cannot be read, or the copy is stopped.
     */
    private fun leftQueue(files: VaultCacheFiles, origin: String, userId: String): QueuedCarry? = runCatching {
        val cache = files.open(EngineVault.cacheName(this, origin, userId), userId)
        try {
            if (cache.clientState(io.silencelen.andvari.core.client.items.ItemStore.RESTORED_STOP) != null) {
                null
            } else {
                QueuedCarry.of(origin, userId, cache)
            }
        } finally {
            cache.close()
        }
    }.getOrNull()

    /**
     * An opening of [v] for its account at its address: every copy of the same account left behind by a followed move
     * and marked as owed to this address ([leaveBehind]) gives what still waits in it, read from the copy itself, so a
     * restart loses nothing. A row is taken only while it is still in the old copy and not yet taken ([leftKey] lists the
     * rows taken already), and it leaves the old copy only once a copy at rest at this address holds it: the copy at rest
     * takes the rows, the mark records them, then they are taken out of the old copy ([emptyLeft]), which loses its mark
     * once it holds nothing to send. A copy that cannot be read, or a stopped one, stays marked as it is. Into a copy in
     * memory the rows are taken too, and the old copy (the only one at rest that holds them) stays marked as owed: every
     * later opening, after a restart too, reads it again and takes what this run does not hold yet, by mutation id; a
     * row leaves it once the server has taken it ([leftSent]). Until then the count says "cannot tell". Another
     * account's copies are not touched.
     */
    private fun takeLeftBehind(v: EngineVault) {
        val files = engine.cacheFiles ?: return
        // A stopped copy sends nothing: what waits in the old copy stays there, marked, until a copy that sends opens.
        if (v.items.stoppedAtJump) return
        val memory = !v.keptAtRest
        // A copy in memory tells which rows the server has taken, so the old copies let them go then ([leftSent]).
        if (memory) v.watchQueue({ leftAnswered(v, it) }, { rows, into -> leftFolded(v, rows, into) })
        for ((o, u) in held()) {
            if (u != v.userId || o == v.origin) continue
            val mark = engine.state.get(leftKey(o, u))?.split('\n') ?: continue
            if (mark.first() != v.origin) continue
            val taken = LinkedHashSet(mark.drop(1))
            // A copy that cannot be read now stays marked as it was, for the next opening and for the count.
            runCatching {
                val q = leftQueue(files, o, u) ?: return@runCatching
                // Into a copy in memory: what this run of the app took already and that copy still holds (the row
                // itself, or the later row it was folded into) is not taken again.
                val inQueue = if (memory) v.queued().let { (it.pending + it.staged).mapTo(HashSet()) { m -> m.mutationId } } else emptySet()
                val tookAlready: (String) -> Boolean = { id ->
                    memory && kotlinx.atomicfu.locks.synchronized(leftLock) {
                        leftInMemory[id]?.let { it.origin == o && it.userId == u && it.carrier.let { c -> c == null || c in inQueue } } == true
                    }
                }
                val heldLeft = q.held.filter { (LEFT_HELD + it.vault.vaultId).let { id -> id !in taken && !tookAlready(id) } }
                // Every replaced flagged row of the old copy comes along, so that each put taken is settled against the
                // row it was made over; a row this opening keeps already is kept again under the same key.
                val carry = QueuedCarry(
                    v.origin, u,
                    q.pending.filter { it.mutationId !in taken && !tookAlready(it.mutationId) },
                    q.staged.filter { it.mutationId !in taken && !tookAlready(it.mutationId) },
                    heldLeft,
                    q.heldDeleted.filterKeys { id -> heldLeft.any { it.vault.vaultId == id } },
                    q.replacedFlagged,
                )
                if (carry.pending.isNotEmpty() || carry.staged.isNotEmpty() || carry.held.isNotEmpty()) {
                    v.takeCarry(carry)
                    if (memory) {
                        // The old copy stays the only one at rest that holds them, and stays marked as owed: a restart
                        // reads it again. Each row leaves it once the server has taken it.
                        kotlinx.atomicfu.locks.synchronized(leftLock) {
                            for (m in carry.pending + carry.staged) leftInMemory[m.mutationId] = LeftInMemory(o, u, m.mutationId)
                            for (h in carry.held) leftInMemory[LEFT_HELD + h.vault.vaultId] = LeftInMemory(o, u, null)
                        }
                    } else {
                        taken += (carry.pending + carry.staged).map { it.mutationId }
                        taken += carry.held.map { LEFT_HELD + it.vault.vaultId }
                        engine.state.set(leftKey(o, u), (listOf(v.origin) + taken).joinToString("\n"))
                    }
                }
                emptyLeft(files, o, u, taken)
            }
        }
    }

    /**
     * A row of a copy left behind by a followed move that an opening in memory took ([takeLeftBehind]): the copy it was
     * left in, and the row of the queue that carries it now (itself, or the later row of the same item it was folded
     * into; null for a held vault). Known for this run of the app only: after a restart the old copy is read again.
     */
    private class LeftInMemory(val origin: String, val userId: String, var carrier: String?)

    private val leftLock = kotlinx.atomicfu.locks.SynchronizedObject()

    /** [LeftInMemory] by the row's mutation id, or by [LEFT_HELD] and the vault id for a held vault. Under [leftLock]. */
    private val leftInMemory = HashMap<String, LeftInMemory>()

    /** The server answered [mutationId] of [v], a copy in memory, for good: the rows left behind it carried go ([leftSent]). */
    private fun leftAnswered(v: EngineVault, mutationId: String) {
        val gone = kotlinx.atomicfu.locks.synchronized(leftLock) {
            leftInMemory.filter { (id, l) -> l.userId == v.userId && (id == mutationId || l.carrier == mutationId) }.keys.toList()
        }
        if (gone.isNotEmpty()) leftSent(gone)
    }

    /** [rows] of [v], a copy in memory, folded into [into]: the rows left behind they carried follow it, or go with their item. */
    private fun leftFolded(v: EngineVault, rows: List<String>, into: String?) {
        val dropped = kotlinx.atomicfu.locks.synchronized(leftLock) {
            val hit = leftInMemory.filter { (id, l) -> l.userId == v.userId && (id in rows || l.carrier?.let { c -> c in rows } == true) }
            if (into != null) {
                hit.values.forEach { it.carrier = into }
                emptyList()
            } else {
                hit.keys.toList()
            }
        }
        if (dropped.isNotEmpty()) leftSent(dropped)
    }

    /**
     * The rows [ids] an opening in memory took from copies left behind are with the server now (or went with their item,
     * which the person removed): each old copy's mark records them, then they go from that copy ([emptyLeft]), which loses
     * its mark once it holds nothing to send. A copy that cannot be opened now keeps them; the mark's record keeps them
     * from being taken again, and the next opening takes them out.
     */
    private fun leftSent(ids: List<String>) {
        val files = engine.cacheFiles ?: return
        val rows = kotlinx.atomicfu.locks.synchronized(leftLock) { ids.mapNotNull { id -> leftInMemory.remove(id)?.let { id to it } } }
        for ((copy, of) in rows.groupBy({ it.second.origin to it.second.userId }, { it.first })) {
            val (o, u) = copy
            val mark = engine.state.get(leftKey(o, u))?.split('\n') ?: continue
            if (mark.first() == LEFT_KEPT_ONLY) continue
            val taken = LinkedHashSet(mark.drop(1)).apply { addAll(of.filter { !it.startsWith(LEFT_HELD) }) }
            engine.state.set(leftKey(o, u), (listOf(mark.first()) + taken).joinToString("\n"))
            runCatching { emptyLeft(files, o, u, taken) }
        }
    }

    /**
     * The rows [taken] of the copy of [userId] left at [origin] are held by a copy at rest at the address it is owed to:
     * they go from the old copy, and once it holds nothing to send its mark goes. A failure leaves both as they are.
     */
    private fun emptyLeft(files: VaultCacheFiles, origin: String, userId: String, taken: Set<String>) {
        val cache = files.open(EngineVault.cacheName(this, origin, userId), userId)
        try {
            cache.atomically {
                for (id in taken) {
                    if (id.startsWith(LEFT_HELD)) {
                        val vaultId = id.removePrefix(LEFT_HELD)
                        cache.removeHeld(vaultId)
                        cache.setClientState(io.silencelen.andvari.core.client.items.ItemStore.HELD_DELETED_PREFIX + vaultId, null)
                    } else {
                        cache.dequeue(id)
                    }
                }
            }
            val rest = QueuedCarry.of(origin, userId, cache)
            if (unsentOf(rest) == 0) engine.state.set(leftKey(origin, userId), null)
        } finally {
            cache.close()
        }
    }

    /**
     * The mark of a copy left under its old name by a followed move while it may hold changes not sent ([leaveBehind]):
     * the address its changes are owed to, then the rows held elsewhere already (a copy at rest there took them, or the
     * server took them from a copy in memory there), one a line; or
     * [LEFT_KEPT_ONLY].
     */
    private fun leftKey(origin: String, userId: String) = "ovh.moveLeft|$origin|$userId"

    /**
     * A copy of [userId] held at a former address of [origin] that a followed move left marked ([leaveBehind]): an end at
     * [origin] deletes it ([dropHeld]), and what it holds cannot be told apart from what was carried.
     */
    private fun leftBehindAt(origin: String, userId: String): Boolean =
        held().any { (o, u) -> u == userId && o != origin && heldAtOriginOnly(origin, o) && engine.state.get(leftKey(o, u)) != null }

    /**
     * Before a followed move from [from]: false where the session's account holds a copy at rest there whose file cannot
     * be read now. Its waiting changes could not be carried if its rename then failed, so the follow is refused, the
     * session stays, and nothing is deleted.
     *
     * A copy whose rename to the name at [to] is expected to carry it whole ([VaultCacheFiles.renameExpected]) is not
     * read here: an opening before the rename would write its write-ahead file into the database and remove the files
     * beside it, so the copy would not go as it was left. Should its rename still be refused, the copy that stays is
     * read after the refusal ([leaveBehind]), and one that cannot be read then is marked and read at later openings.
     */
    internal fun copyReadableForMove(from: String, to: String): Boolean {
        if (!keeperReady) return true
        val s = keeper.session?.takeIf { it.origin == from } ?: return true
        val files = engine.cacheFiles ?: return true
        if ((from to s.userId) !in held()) return true
        if (vault?.takeIf { !it.closed && it.origin == from && it.userId == s.userId && !it.keptAtRest } != null) return true
        val name = EngineVault.cacheName(this, from, s.userId)
        if (to != from && runCatching { files.renameExpected(name, EngineVault.cacheName(this, to, s.userId)) }.getOrDefault(false)) return true
        return runCatching { files.stopMarked(name, s.userId) }.getOrNull() != null
    }

    /**
     * The session followed a move from [from] (design §4.4): the account's copy is carried to the new address's names,
     * and an open vault is composed again at the new one.
     */
    internal fun vaultMoved(from: String) {
        // A key being set up for two-step sign-in belongs to the address it was made at.
        endAccountFlows()
        val old = lastKept
        // What waits in an open copy held in memory goes with the move: taken before the close, as a composition again takes it.
        val taken = runCatching { waitingToCarry(from) }
        // The move completes whatever the vault's close (or the taking) threw, then throws it on.
        val fault = closeCaught(vault)
        afterClose({ firstOf(fault, taken.exceptionOrNull()) }) {
            keeper.session?.let { s -> if (old != null && old.origin == from) carryData(from, s.origin, old.userId) }
            keeper.session?.let { carryName(from, it.origin, it.userId) }
            lastKept = keeper.session
            // The taken queue is kept as a lock keeps it, and the opening at the new address takes it from there: an opening
            // that fails or does not compose leaves it for the next one, and a copy at rest opened there gets it too. What
            // waits in a copy at rest that could not be renamed is read from that copy by the opening ([takeLeftBehind]).
            carryWaiting(from, taken.getOrNull())
            if (phase == AppPhase.UNLOCKED) openVault()
        }
    }

    /**
     * What waits to be sent in the open copy of the session's account at [from] when that copy is held in memory only
     * (a copy at rest keeps its queue in its file, which the move carries). Null where nothing waits there, or where the
     * server's policy calls for the copy's wipe (as at a lock).
     */
    private fun waitingToCarry(from: String): QueuedCarry? {
        val s = keeper.session ?: return null
        val v = vault?.takeIf { !it.closed && !it.keptAtRest && !it.wipeOwed && it.origin == from && it.userId == s.userId } ?: return null
        return v.queued().takeIf { unsentOf(it) > 0 }
    }

    /**
     * A followed move from [from]: what waits of a copy held in memory goes with the session to its new address, for the
     * same account only. What a lock kept at [from] is kept under the new address for the next opening there, and so is
     * [taken] (the open copy's queue, taken before its close), as a lock keeps it: the next opening of the account at
     * the new address takes it, once. Nothing of another account or another address is touched.
     */
    private fun carryWaiting(from: String, taken: QueuedCarry?) {
        val s = keeper.session ?: return
        waitingAcrossLock?.takeIf { it.origin == from && it.userId == s.userId }?.let { waitingAcrossLock = it.at(s.origin) }
        val mine = taken?.takeIf { it.origin == from && it.userId == s.userId }?.at(s.origin) ?: return
        waitingAcrossLock = mine
    }

    /** The same waiting changes, with the same replaced flagged rows, kept for the same account at [origin]. */
    private fun QueuedCarry.at(origin: String): QueuedCarry = QueuedCarry(origin, userId, pending, staged, held, heldDeleted, replacedFlagged)

    /**
     * [first] and then [then], of the same account at the same address, as one: a change or a held vault already in
     * [first] is not added again, and a replaced flagged row of [then] is added unless [first] carries that item's row
     * at the same revision. Either one alone where the other is null.
     */
    private fun joined(first: QueuedCarry?, then: QueuedCarry?): QueuedCarry? {
        if (first == null) return then
        if (then == null) return first
        val ids = (first.pending + first.staged).mapTo(HashSet()) { it.mutationId }
        val heldIds = first.held.mapTo(HashSet()) { it.vault.vaultId }
        val held = then.held.filter { it.vault.vaultId !in heldIds }
        val rows = first.replacedFlagged.mapTo(HashSet()) { it.itemId to it.rev }
        return QueuedCarry(
            first.origin, first.userId,
            first.pending + then.pending.filter { it.mutationId !in ids },
            first.staged + then.staged.filter { it.mutationId !in ids },
            first.held + held,
            first.heldDeleted + then.heldDeleted.filterKeys { id -> held.any { it.vault.vaultId == id } },
            first.replacedFlagged + then.replacedFlagged.filter { (it.itemId to it.rev) !in rows },
        )
    }

    /** [first], with [second] kept as suppressed by it; [second] where there is no [first]. */
    private fun firstOf(first: Throwable?, second: Throwable?): Throwable? {
        if (first != null && second != null && first !== second) first.addSuppressed(second)
        return first ?: second
    }

    /**
     * A followed move from [from] whose platform data did not move (design §4.4, `OriginAccess.MOVING`); the session is
     * at the new address already ([SessionKeeper.moved]). Nothing may be read there yet: an open vault closes and its
     * keys go, as at a lock, and the account's flows go as at a finished move. The copy is carried, as at a finished
     * move. The vault opens again only after [EngineInstance.finish] succeeded.
     */
    internal fun moveHeld(from: String) {
        endAccountFlows()
        val old = lastKept
        // What waits in an open copy held in memory is taken before the close and kept, as a lock keeps it, at the new address.
        val taken = runCatching { waitingToCarry(from) }
        // The held move completes whatever the vault's close (or the taking) threw (the keeper's lock and the locked phase
        // among it), then throws it on.
        val fault = closeCaught(vault)
        afterClose({ firstOf(fault, taken.exceptionOrNull()) }) {
            keeper.session?.let { s -> if (old != null && old.origin == from) carryData(from, s.origin, old.userId) }
            keeper.session?.let { carryName(from, it.origin, it.userId) }
            lastKept = keeper.session
            carryWaiting(from, taken.getOrNull())
            if (phase == AppPhase.UNLOCKED) {
                kitPart.drop()
                keeper.lock()
                phase = AppPhase.LOCKED
            }
        }
    }

    /**
     * At a start: the moves followed before but left unfinished (the platform's data did not move, or the app stopped
     * between the two), as (new origin, old origin). A kept session still at the old address goes to the new one now,
     * so its tokens are never sent to the old address; it stays locked until the move is finished.
     */
    private fun carryUnfinishedMoves(): List<Pair<String, String>> {
        val left = trust.pins().mapNotNull { p -> trust.unfinishedMove(p.origin)?.let { p.origin to it } }
        for ((to, from) in left) {
            val s = keeper.session
            if (s != null && s.origin == from) {
                keeper.moved(from, to)
                carryData(from, to, s.userId)
                carryName(from, to, s.userId)
            }
            policies.forget(from)
        }
        return left
    }

    // ---- snapshots ----

    private val flow = MutableStateFlow(AppSnapshot(AppPhase.STARTING, null, null, null, null, null, false))
    private val listeners = ArrayList<(AppSnapshot) -> Unit>()

    override val snapshot: AppSnapshot get() = flow.value
    override val snapshots: StateFlow<AppSnapshot> get() = flow

    override fun observe(listener: (AppSnapshot) -> Unit): Subscription {
        listeners += listener
        listener(flow.value)
        return object : Subscription {
            override fun close() {
                listeners -= listener
            }
        }
    }

    /**
     * The origin on show: the session's, or, signed out, the one the screen on show belongs to. It is derived, never
     * set: nothing can leave it pointing at another server than the one the screen's intents act on.
     */
    internal fun originOnShow(): String? = when (phase) {
        AppPhase.STARTING -> null
        AppPhase.ENTRY -> entryPart.shown?.flow?.origin
        AppPhase.LOCKED, AppPhase.UNLOCKED -> keeper.session?.origin
    }

    internal fun publish() {
        if (closed) return
        // Off the main thread nothing is built or set here: the snapshot is built anew on main.
        if (!onMainOrSaid("publish")) return onMainAgain { publish() }
        // A snapshot built before a lock is never set after it: the lock generation is read before the build.
        val generation = kotlinx.atomicfu.locks.synchronized(stampLock) { lockGeneration }
        if (this::keeper.isInitialized) keeper.session?.let { lastKept = it }
        val s = AppSnapshot(
            phase = phase,
            entry = if (phase == AppPhase.ENTRY) entryPart.shown else null,
            locked = if (phase == AppPhase.LOCKED) lockedScreen() else null,
            account = if (phase == AppPhase.UNLOCKED) accountSnapshot() else null,
            instance = originOnShow()?.let(instanceFlow::snapshot),
            oldData = oldData(),
            busy = busy > 0,
            keptSignedOut = if (phase == AppPhase.ENTRY && this::keeper.isInitialized && keeper.session?.endedByServer == true) lockedScreen()?.prompt else null,
            keptSignedOutNotConfirmed = keptNotConfirmed(),
            keptSignedOutLine = if (keptNotConfirmed()) io.silencelen.andvari.core.app.CopyKey.SESSION_NOT_CONFIRMED else null,
            keptSignedOutSignOutFirstLine = if (keptNotConfirmed()) io.silencelen.andvari.core.app.CopyKey.SESSION_NOT_CONFIRMED_SIGN_OUT_FIRST else null,
            containedFaults = containedFaults,
            kitWiped = kitWiped,
            earlierAccount = if (phase == AppPhase.ENTRY) entryPart.earlierOnShow() else null,
            rememberedNewAccount = rememberedNotice(),
            policyWipe = if (this::trust.isInitialized) policyWipe.notice() else null,
            closedForPolicy = if (this::keeper.isInitialized) policyWipe.closedLine() else null,
            policyWipeOwed = this::keeper.isInitialized && keeper.session?.let { policyWipe.marked(it.origin, it.userId) } == true,
            ask = ask.onShow(),
            askAgainOn = ask.settingOn(),
            askNotice = ask.notice(),
        )
        val current = kotlinx.atomicfu.locks.synchronized(stampLock) {
            (generation == lockGeneration).also { if (it) flow.value = s }
        }
        // The lock that came since has set its own snapshot; this one is dropped whole, and marks nothing.
        if (!current) return
        // A take is marked as soon as it is published, so the mark at rest follows the copy kept.
        keptMark()
        // The extensions' record follows the app's own records at every change the screens see, the start's included.
        shareFillUnlock()
        for (l in listeners.toList()) l(s)
    }

    /** The bytes this process last wrote to [AppEngine.fillUnlock] (null: deleted); [fillUnlockKnown] false until then. */
    private var fillUnlockWritten: ByteArray? = null
    private var fillUnlockKnown = false

    /**
     * Write the record the extensions read ([io.silencelen.andvari.core.app.FillUnlockRecord]) as derived now, or delete
     * it, only when that differs from what this process last wrote: the first call of a process always writes or
     * deletes. The store is never read: anything in the shared storage can change it, and nothing of the app depends
     * on what it holds. A write the store refuses deletes what is there and is tried again at the next publish; a
     * removal the store fails (its answer is not "nothing is left") is tried again at every publish until it answers so.
     */
    private fun shareFillUnlock() {
        val store = engine.fillUnlock
        if (store === io.silencelen.andvari.core.app.FillUnlockStore.None) return
        val bytes = fillUnlockRecord()?.encode()
        if (fillUnlockKnown && bytes.contentEquals(fillUnlockWritten)) return
        if (bytes != null && runCatching { store.write(bytes) }.getOrDefault(false)) {
            fillUnlockWritten = bytes
            fillUnlockKnown = true
            return
        }
        // Known as gone only when the store says nothing is left: a removal that failed is tried again at every publish.
        val gone = runCatching { store.delete() }.getOrDefault(false)
        fillUnlockWritten = null
        fillUnlockKnown = bytes == null && gone
    }

    /**
     * The record for the kept session, while the app's own quick unlock could run for it without a prompt being refused
     * by a gate the app decides: a session that is neither ended by its server nor held as its operator's, a sealed
     * record and stamp of that account at that origin, a kept policy that allows keeping data on the device, and a pin of
     * that origin that may be read here. Null otherwise. Freshness (the stamp's and the policy's age) is not looked at:
     * the extension judges it on its own clock.
     */
    private fun fillUnlockRecord(): io.silencelen.andvari.core.app.FillUnlockRecord? {
        if (!this::keeper.isInitialized || !this::trust.isInitialized || !this::policies.isInitialized) return null
        val s = keeper.session ?: return null
        if (s.endedByServer || s.heldAsOperator) return null
        val q = quick?.sharedInputs(s.origin, s.userId) ?: return null
        val p = policies.get(s.origin)?.takeIf { it.offlineCacheAllowed } ?: return null
        if (!trust.access(s.origin).mayReadLocal || trust.pinState(s.origin) == io.silencelen.andvari.core.client.pin.PinState.None) return null
        return io.silencelen.andvari.core.app.FillUnlockRecord(
            io.silencelen.andvari.core.app.FillUnlockRecord.VERSION, io.silencelen.andvari.core.app.FillUnlockRecord.KIND,
            s.origin, s.userId, s.emailNorm, q.slot, q.sealed, q.stampWallMs, q.stampMonotonicMs, q.stampBootRefMs, q.stampBootId,
            q.highWaterWallMs, p.offlineCacheAllowed, p.fetchedAtMs,
        )
    }

    /** Run [body] with [AppSnapshot.busy] set. */
    internal suspend inline fun <R> working(body: () -> R): R {
        busy++
        publish()
        try {
            return body()
        } finally {
            busy--
            publish()
        }
    }

    /**
     * [body], for an intent (or background work) of the account open when it starts, answering [stale] when that
     * account's keys were wiped under it. A lock or an end that overtakes the work makes the account's guard (or the key
     * floor) refuse with [io.silencelen.andvari.core.crypto.KeysGoneException] before anything more is sealed, signed,
     * derived or sent. That is the intent's own "locked" outcome, never a crash: on a phone an uncaught
     * exception ends the app. The same refusal while the account it started under still holds its keys is a fault, and
     * is thrown, never swallowed.
     */
    internal suspend fun <R> unlessLocked(stale: R, body: suspend () -> R): R {
        val held = if (this::keeper.isInitialized) keeper.established?.account else null
        return try {
            body()
        } catch (e: io.silencelen.andvari.core.crypto.KeysGoneException) {
            if (held != null && !held.isWiped) throw e
            stale
        }
    }

    // ---- start, close ----

    override fun start() {
        if (phase != AppPhase.STARTING || closed) return
        // §12.4: before anything else reads a store, every old store that is not known to be gone.
        if (engine.state.get(FORMAT_KEY) != FORMAT) wipeOldStores()
        // The per-origin records this binding keeps go with a followed move and with "Forget this server"
        // (PinStore.carryWithMoves). `ovh.newkit|` is not: the move itself writes it at the new address.
        PinStore.carryWithMoves(NAME_KEY)
        PinStore.carryWithMoves(EngineRecovery.MINE_KEY)
        PinStore.carryWithMoves(EngineSharedVaults.MOVE_PREFIX)
        PinStore.carryWithMoves(EngineAccountSettings.OUTCOME_UNKNOWN_KEY)
        PinStore.carryWithMoves(io.silencelen.andvari.core.client.session.KeptPolicies.KEY_PREFIX)
        PinStore.carryWithMoves(EngineKit.SHOWN_KEY)
        PinStore.carryWithMoves(EngineKit.HELD_KEY)
        PinStore.carryWithMoves(KIT_ON_SHOW_PREFIX)
        PinStore.carryWithMoves(KIT_NAMED_KEPT_PREFIX)
        PinStore.carryWithMoves(KEPT_MARK_PREFIX)
        PinStore.carryWithMoves(EngineSharedVaults.NOTES_PREFIX)
        PinStore.carryWithMoves(REMEMBERED_PREFIX)
        val keeper = SessionKeeper(engine.transport, engine.secure, engine.state, DelegatingTrust { trust }, crypto)
        this.keeper = keeper
        // Spec 01 §5.7.2 and §5.7.3: the chain's operator pairs go to an open only where the identity step's exception may
        // apply; where the operator account never opens (a phone), it is refused before any open.
        keeper.operatorPairsFor = { origin, userId -> if (OperatorStepException.mayApply(engine.platform)) operatorPairsOf(keeper, origin, userId) else emptyList() }
        keeper.refusesOperatorFirstFor = { origin, userId, role -> !takesSetupLinks && (role == "operator" || trust.pinFor(origin)?.operator == userId) }
        // A copy stopped at a jump of its server's counter sends that server only what the rule allows by name.
        keeper.copyStop = { origin, userId -> copyStopOf(origin, userId) }
        // "Update required" is a state the instance on show carries; it changes nothing else.
        keeper.onUpdateRequiredChanged = {
            scope.launch {
                updateRequiredChanged()
                publish()
            }
        }
        trust = CardTrust(
            PinStore(engine.state), TrustCardChainVerifier(crypto), { clientFor(it) }, crypto, engine.baked, engine.storeBuild,
            // The session's own move is part of the move journal: the trust always has a mover,
            // which first takes the kept session to the new address (idempotent: nothing happens unless it is still at the
            // old one), then runs the platform's. A stop anywhere in between is finished by finishMove at the next start.
            onMoved = io.silencelen.andvari.core.client.pin.NamespaceMover { from, to ->
                keeper.moved(from, to)
                engine.namespaceMover?.onMoved(from, to) ?: true
            },
        )
        // Design §4.1 (VR-11): while an account is signed in, a card naming it as the operator under another key is
        // refused on its own device. The key is public, so it stays set while locked.
        keeper.onAccountOpened = { trust.signedIn(it) }
        keeper.onSessionEnded = { trust.signedOut() }
        // A take ends, before it writes anything, the deletions begun at its server that it would otherwise lose to.
        keeper.beforeTake = { origin, emailNorm, userId -> accountSettingsPart.takeEndsDeletions(origin, emailNorm, userId) }
        knownDevices = KnownDevices(engine.state, crypto)
        policies = KeptPolicies(engine.state)
        // Every road that records a policy owes the wipe a forbidding one calls for (EnginePolicyWipe). The re-key's read
        // records on a worker thread: the marks are written there at once, under their own lock, so a process that ends
        // after the record keeps them; only the start of the run hops to the app's main thread.
        policies.beforeRecord = { origin, forbids, lastJump, couldHoldCopy -> policyWipe.beforeRecord(origin, forbids, lastJump, couldHoldCopy) }
        policies.onRecorded = { origin, kept, couldHoldCopy -> policyWipe.recorded(origin, kept, couldHoldCopy) }
        // A rule against copies is acted on only where the server's card verifies in this run; one read while it does not
        // is read again once it does (EnginePolicyWipe.cardVerified).
        policies.cardVerified = { keeper.cardVerifiedNow(it) }
        policies.onPutOff = { policyWipe.waitForCard(it) }
        trust.onVerified = { policyWipe.cardVerified(it) }
        commitWatch = CommitWatch(keeper)
        kitRecovery = io.silencelen.andvari.core.client.recovery.WireKitRecovery(
            { clientFor(it) }, DelegatingTrust { trust }, knownDevices, commitWatch, crypto, engine.platform.wireName, engine.deviceName,
            knownIdentity = keeper::knownIdentity,
        )
        assisted = io.silencelen.andvari.core.client.recovery.WireAssistedRecovery(
            { clientFor(it) }, DelegatingTrust { trust }, knownDevices, commitWatch, crypto, requestStore, engine.platform.wireName, engine.deviceName,
            engine.clock, knownIdentity = keeper::knownIdentity,
        )
        // A recovery the person left after its new password was sent: what its answer came to is published once by the
        // engine, and the first screen says it.
        kitRecovery.onLateOutcome = { scope.launch { kitRecovery.takeLateOutcome()?.let(entryPart::lateOutcome) } }
        assisted.onLateOutcome = { scope.launch { assisted.takeLateOutcome()?.let(entryPart::lateOutcome) } }
        // A policy that forbids key material at rest takes the account's wrapped keys and the quick-unlock key off this
        // device the moment it is recorded, whichever read recorded it (as on the released line).
        policies.onKept = { keeper.policyRecorded(it) }
        entryLinks =io.silencelen.andvari.core.client.link.WireLinkFlows(
            { clientFor(it) }, DelegatingTrust { trust }, engine.state, crypto, engine.clock, { vault?.takeIf { !it.closed }?.link }, setupAllowed = takesSetupLinks,
            // The vaults attached to a link are shared through the open vault's log (design §6.10), after the codes
            // matched or by a release behind the warning.
            shares = io.silencelen.andvari.core.client.link.LinkShareRelease { contact, share, uncompared -> linksPart.releaseThroughLog(contact, share, uncompared) },
        )
        deviceLinks = io.silencelen.andvari.core.client.devicelink.WireDeviceLinks(
            { clientFor(it) }, DelegatingTrust { trust }, engine.state, crypto, engine.clock,
            // The existing device's side: the open account, while its session is the server's (§8.2).
            { vault?.takeIf { !it.closed && !it.signedOutByServer && phase == AppPhase.UNLOCKED }?.link }, knownDevices, keeper,
            { origin, token -> keeper.discard(origin, token) }, engine.deviceName, engine.platform.wireName,
            // A pickup this device refuses ends that one session by its refresh token; the logout would end every session
            // of this device at that server, a kept one's too.
            endOne = { origin, refresh -> keeper.notTaken(origin, "", refresh) },
        )
        val wrap = engine.keyWrap
        val clocks = engine.clocks
        if (wrap != null && clocks != null) quick = QuickUnlockKeeper(keeper, wrap, engine.secure, engine.state, DelegatingTrust { trust }, policies, clocks, crypto)
        // The keeper learns of a server's end on whichever thread asked the server (a refresh refused inside a read on
        // the work thread among them). The end of the app's session is posted to the main thread, once, here; the
        // keeper's thread does not wait for it.
        keeper.onEnded = { reason -> scope.launch { sessionEnded(reason) } }
        val unfinished = carryUnfinishedMoves()
        kitWipedAtStart()
        // What an end the person made left behind (a stop before its data was deleted) goes; nothing else does.
        // A wipe of the person's own act that waited behind a policy's run when the app stopped is made now.
        ownWipesAtStart()
        // A sign-out a stop cut part-way is finished: its session ends here, and the settling below takes what it left.
        keeper.signOutUnderWayAtStart()?.let { logout -> scope.launch { runCatching { logout() } } }
        settleOwnEnds(atStart = true)
        settleForgettings()
        // A deletion the server confirmed and a stop cut part-way is finished by its own steps.
        accountSettingsPart.settleDeletions()
        // A mark of a deletion of unknown outcome that names no account holds nothing of one: it goes, so that it does not
        // hold the sweep back for good.
        accountSettingsPart.dropOutcomeMarksNamingNoAccount()
        // Then what is kept by the id of an account this device no longer knows anywhere goes ([AccountSweep]).
        sweepAccounts()
        // A policy's wipe that was counted and could not be made is tried again once the server's rules, read now, still
        // forbid it; the start goes on without waiting for that answer.
        policyWipe.atStart(fromStart = true)
        val kept = keeper.session
        if (kept != null && kept.heldAsOperator) {
            // Held as its server's operator, across a restart: the first screen says so until the person removes it.
            phase = AppPhase.ENTRY
            entryPart.reset(FirstRunNotice.OPERATOR_NEEDS_COMPUTER)
        } else if (kept != null) {
            accountEmail = kept.emailNorm
            phase = AppPhase.LOCKED
        } else {
            phase = AppPhase.ENTRY
            entryPart.reset(null)
        }
        publish()
        // A Settings kit's check kept on the device past its day goes now, before any unlock; one within it waits for its end.
        kitPart.started()
        if (phase == AppPhase.ENTRY) entryPart.refreshPublicSignup()
        // Each unfinished move is tried once by itself before anything can open there; failing, its card offers it again.
        if (unfinished.isNotEmpty()) scope.launch {
            for ((to, from) in unfinished) instanceFlow.finish(to, from)
        }
    }

    override fun close() {
        closed = true
        scope.cancel()
        listeners.clear()
        // A Settings kit's check stays kept on the device, sealed, for the next start's unlock; any other kit is wiped.
        kitPart.dropAtLock()
        entryPart.drop()
        endAccountFlows()
        // The keeper locks whatever the vault's close threw; that throw is thrown on after it.
        val fault = endVaultCaught(null)
        afterClose({ fault }) { if (this::keeper.isInitialized) keeper.lock() }
    }

    override fun retryAfterSeconds(): Int {
        val now = engine.clock()
        return if (retryAfterUntilMs <= now) 0 else ((retryAfterUntilMs - now + 999) / 1000).toInt()
    }

    internal fun noteRetryAfter(seconds: Long?) {
        if (seconds != null && seconds > 0) retryAfterUntilMs = engine.clock() + seconds * 1000
    }

    /** The wait [seconds] a server named, kept with the end it stopped, on the clock of [retryAfterSeconds]; null where it named none. */
    internal fun namedWait(seconds: Long?): io.silencelen.andvari.core.app.NamedWait? =
        if (seconds != null && seconds > 0) io.silencelen.andvari.core.app.NamedWait(engine.clock() + seconds * 1000, engine.clock) else null

    override suspend fun openAppLink(url: String): InviteResult = when (phase) {
        AppPhase.ENTRY -> entryPart.openAppLink(url)
        AppPhase.UNLOCKED -> stopAnswered { linksPart.openAppLink(url) }
        else -> InviteResult.STALE
    }

    // ---- §12.4: the first-launch wipe ----

    /** The old stores a wipe has not removed yet; null when the format marker says the wipe is complete. */
    private fun storesLeft(): List<PreCutoverStore> {
        if (engine.state.get(FORMAT_KEY) == FORMAT) return emptyList()
        val left = engine.state.get(FORMAT_LEFT_KEY) ?: return emptyList()
        return PreCutoverStore.entries.filter { it.name in left.split(',') }
    }

    /**
     * One pass over the old stores: on a first launch all of them, afterwards the ones a pass left behind. The
     * format marker is set only once none is left, so a store that could not be deleted is tried again at every
     * start. New builds read none of these stores either way.
     */
    private fun wipeOldStores() {
        val first = engine.state.get(FORMAT_LEFT_KEY) == null
        val pending = if (first) PreCutoverStore.entries.toList() else storesLeft()
        val left = ArrayList<PreCutoverStore>()
        for (store in pending) {
            val gone = try {
                engine.stores?.wipe(store) ?: true
            } catch (e: Throwable) {
                false
            }
            if (!gone) left += store
        }
        if (left.isEmpty()) {
            engine.state.set(FORMAT_KEY, FORMAT)
            engine.state.set(FORMAT_LEFT_KEY, null)
            engine.state.set(FORMAT_TOLD_KEY, null)
        } else {
            engine.state.set(FORMAT_LEFT_KEY, left.joinToString(",") { it.name })
        }
    }

    private var oldDataShown: OldDataLeft? = null

    private fun oldData(): OldDataLeft? {
        val left = storesLeft()
        if (left.isEmpty()) {
            oldDataShown = null
            return null
        }
        val tell = engine.state.get(FORMAT_TOLD_KEY) == null
        val shown = oldDataShown
        if (shown != null && shown.stores == left && shown.tellNow == tell) return shown
        return OldDataLeft(left, tell).also { oldDataShown = it }
    }

    override fun retryOldDataRemoval(notice: OldDataLeft): Boolean {
        if (closed || snapshot.oldData !== notice) return false
        wipeOldStores()
        publish()
        return storesLeft().isEmpty()
    }

    override fun acknowledgeOldData(notice: OldDataLeft) {
        if (closed || snapshot.oldData !== notice) return
        engine.state.set(FORMAT_TOLD_KEY, "1")
        publish()
    }

    /** The line after a sign-in ([AccountSnapshot.signInNotice]); set by the sign-in, gone at a dismiss or a lock. */
    internal var signInNotice: io.silencelen.andvari.core.app.CopyLine? = null

    override fun dismissSignInNotice() {
        if (signInNotice == null) return
        signInNotice = null
        publish()
    }

    // ---- the session ----

    private var lockedShown: LockedScreen? = null

    /** [AppSnapshot.keptSignedOutNotConfirmed]: the kept account shown as signed out ended here because it could not be confirmed. */
    private fun keptNotConfirmed(): Boolean =
        phase == AppPhase.ENTRY && this::keeper.isInitialized && keeper.session?.let { it.endedByServer && it.endedUnconfirmed } == true

    private fun lockedScreen(): LockedScreen? {
        val kept = keeper.session ?: return null
        val email = accountEmail ?: kept.emailNorm
        val label = labelFor(kept.origin) ?: InstanceLabel("", kept.origin, ServerKind.PRIVATE_SERVER, selfNamed = true)
        val quickNow = quickUsableNow()
        val byServer = kept.endedByServer
        val shown = lockedShown
        val previous = kept.previousPasswordOpensCopy
        val deletionUnknown = accountSettingsPart.deletionOutcomeUnknown(kept.origin, kept.userId)
        val atServer = kept.keysAtServer
        // The keeper's own word for an end this device made because it could not confirm the session in time.
        val notConfirmed = byServer && kept.endedUnconfirmed
        val mark = keptMark()
        if (shown != null && shown.prompt.email == email && sameLabel(shown.prompt.instance, label) && shown.quickUnlock == quickNow &&
            shown.signedOutByServer == byServer && shown.previousPasswordOpensCopy == previous && shown.deletionOutcomeUnknown == deletionUnknown &&
            shown.sessionNotConfirmed == notConfirmed && shown.prompt.keptMark == mark &&
            (shown.keysAtServerLine != null) == atServer
        ) return shown
        val line = if (atServer) io.silencelen.andvari.core.app.CopyLine.of(io.silencelen.andvari.core.app.CopyKey.UNLOCK_KEYS_AT_SERVER) else null
        return LockedScreen(MasterPasswordPrompt(email, label, mark), quickNow, byServer, previous, deletionUnknown, notConfirmed, line).also { lockedShown = it }
    }

    /**
     * Quick unlock can be tried on the lock screen: usable for the kept session, and no kit waits to be made (that needs
     * the password), unless the server is stopped, where no kit can be made either.
     */
    private fun quickUsableNow(): Boolean {
        val q = quick ?: return false
        val kept = keeper.session ?: return false
        if (!kept.recoveryConfirmed && trust.access(kept.origin) == OriginAccess.OPEN) return false
        return q.status().usable
    }

    override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult = quickUnlockNow(screen)

    /**
     * [quickUnlock] for the surface that only fills: the same unlock, the same answers and the same refusals. That surface
     * shows none of what the opening says and reports no notice shown
     * ([io.silencelen.andvari.core.app.content.VaultContent.noticeShown]): what the content took
     * to say goes back when it closes, and the app's own next opening says it. What
     * `forFilling` changes in the password unlock (a kit left to the app) has nothing to change here: quick unlock opens
     * no account whose kit is not confirmed unless its server is stopped, where no kit is made either. As every fill
     * unlock, it is the yes for the one fill it was started for, bound to [requester] ([fillOnePick]), and opens no grace.
     */
    override suspend fun quickUnlockForFilling(screen: LockedScreen, requester: io.silencelen.andvari.core.app.FillRequester?): QuickUnlockResult =
        quickUnlockNow(screen).also { if (it == QuickUnlockResult.DONE) ask.fillUnlocked(requester) }

    private suspend fun quickUnlockNow(screen: LockedScreen): QuickUnlockResult {
        if (phase != AppPhase.LOCKED || snapshot.locked !== screen) return QuickUnlockResult.STALE
        // After the lock that five wrong answers to the ask made, only the master password opens, over a restart too.
        if (ask.masterPasswordOnly()) return QuickUnlockResult.USE_PASSWORD
        val q = quick ?: return QuickUnlockResult.USE_PASSWORD
        if (!quickUsableNow()) {
            // A damaged pin is said as such before anything else; otherwise the password is the way in now. A move whose
            // platform data has not moved reads as blocked too: the password opens nothing there either.
            val blocked = keeper.session?.origin.let { o ->
                o == null || trust.access(o).let { it == OriginAccess.BLOCKED || it == OriginAccess.MOVING } || trust.pinState(o) == PinState.None
            }
            publish()
            return if (blocked) QuickUnlockResult.SERVER_BLOCKED else QuickUnlockResult.USE_PASSWORD
        }
        val answer = working { q.unlock() }
        if (phase != AppPhase.LOCKED) return QuickUnlockResult.STALE
        return when (answer) {
            QuickUnlockOutcome.UNLOCKED -> {
                openedAtUnlock()
                QuickUnlockResult.DONE
            }
            QuickUnlockOutcome.CANCELLED -> QuickUnlockResult.CANCELLED
            QuickUnlockOutcome.USE_PASSWORD -> QuickUnlockResult.USE_PASSWORD
            QuickUnlockOutcome.TURNED_OFF -> {
                publish()
                QuickUnlockResult.TURNED_OFF
            }
            QuickUnlockOutcome.BLOCKED -> {
                publish()
                QuickUnlockResult.SERVER_BLOCKED
            }
            QuickUnlockOutcome.IDENTITY_FAULT -> {
                publish()
                QuickUnlockResult.IDENTITY_FAULT
            }
            QuickUnlockOutcome.NO_SESSION -> QuickUnlockResult.STALE
        }
    }

    // ---- quick unlock in Settings ----

    private var quickShown: QuickUnlockSetting? = null

    private fun quickSetting(): QuickUnlockSetting {
        val st = quick?.status()
        val state = when {
            st == null || !st.available -> QuickUnlockState.UNAVAILABLE
            st.enrolled -> QuickUnlockState.ON
            !st.allowed -> QuickUnlockState.NOT_ALLOWED
            else -> QuickUnlockState.OFF
        }
        val offer = st?.offerNow == true && state == QuickUnlockState.OFF && !accountStopped()
        val front = st?.askInFront == true && state == QuickUnlockState.OFF && !accountStopped()
        val shown = quickShown
        if (shown != null && shown.state == state && shown.offerNow == offer && shown.askInFront == front) return shown
        return QuickUnlockSetting(state, offer, front).also { quickShown = it }
    }

    /**
     * The session's server is stopped on this device (design §4.4): forked, or its pin went damaged while the vault was
     * open. Either way nothing is sent there, so nothing that needs the server is offered.
     */
    private fun accountStopped(): Boolean = keeper.established?.let { serverStopped(it.origin) } == true

    /**
     * Forked, damaged, or [OriginAccess.MOVING] (a move whose platform data has not moved), or the session there was
     * ended by the server (design §4.4): nothing is sent there, and the copy opens read-only.
     */
    private fun serverStopped(origin: String): Boolean =
        trust.access(origin) != OriginAccess.OPEN || keeper.session?.let { it.origin == origin && it.endedByServer } == true

    internal suspend fun turnOnQuickUnlock(setting: QuickUnlockSetting): QuickEnrolResult {
        if (phase != AppPhase.UNLOCKED || snapshot.account?.quickUnlock !== setting) return QuickEnrolResult.STALE
        val q = quick ?: return QuickEnrolResult.NOT_AVAILABLE
        if (setting.state != QuickUnlockState.OFF) return QuickEnrolResult.NOT_AVAILABLE
        val answer = unlessLocked(QuickEnrolOutcome.NOT_OPEN) { working { q.enrol() } }
        return when (answer) {
            QuickEnrolOutcome.ENROLLED -> QuickEnrolResult.DONE
            QuickEnrolOutcome.CANCELLED -> QuickEnrolResult.CANCELLED
            QuickEnrolOutcome.NOT_AVAILABLE -> QuickEnrolResult.NOT_AVAILABLE
            QuickEnrolOutcome.NOT_OPEN -> QuickEnrolResult.STALE
            QuickEnrolOutcome.FAILED -> QuickEnrolResult.FAILED
        }
    }

    internal fun turnOffQuickUnlock(setting: QuickUnlockSetting) {
        if (phase != AppPhase.UNLOCKED || snapshot.account?.quickUnlock !== setting) return
        quick?.turnOff()
        publish()
    }

    internal fun quickUnlockNotNow(setting: QuickUnlockSetting) {
        if (phase != AppPhase.UNLOCKED || snapshot.account?.quickUnlock !== setting) return
        quick?.notNow()
        publish()
    }

    internal fun quickUnlockAskedInFront(setting: QuickUnlockSetting) {
        if (phase != AppPhase.UNLOCKED || snapshot.account?.quickUnlock !== setting || !setting.askInFront) return
        quick?.askedInFront()
        publish()
    }

    internal fun quickUnlockNotNowInFront(setting: QuickUnlockSetting) {
        if (phase != AppPhase.UNLOCKED || snapshot.account?.quickUnlock !== setting || setting.state != QuickUnlockState.OFF) return
        quick?.notNowInFront()
        publish()
    }

    // ---- the client policy (G7) ----

    private var policyShown: ServerPolicy? = null

    private fun serverPolicy(origin: String): ServerPolicy {
        val p: KeptPolicy? = policies.get(origin)
        val shown = policyShown
        val known = p != null
        // Never read on this device: the defaults, not the ceilings. A policy kept
        // from an earlier session stays in use until a new one is read.
        val autoLock = p?.autoLockSeconds ?: ServerPolicy.DEFAULT_AUTO_LOCK_SECONDS
        val clipboard = p?.clipboardClearSeconds ?: ServerPolicy.DEFAULT_CLIPBOARD_CLEAR_SECONDS
        val cache = p?.offlineCacheAllowed ?: false
        val file = p?.attachmentMaxBytes ?: 0L
        val item = p?.itemAttachmentsMaxBytes ?: 0L
        // Android's autofill catches logins; under a forbidding policy they are kept sealed until answered, and Settings says so.
        val kept = known && !cache && engine.platform == AppPlatform.ANDROID
        if (shown != null && shown.known == known && shown.autoLockSeconds == autoLock && shown.clipboardClearSeconds == clipboard &&
            shown.offlineCacheAllowed == cache && shown.attachmentMaxBytes == file && shown.itemAttachmentsMaxBytes == item &&
            (shown.capturesKeptLine != null) == kept
        ) return shown
        val line = if (kept) io.silencelen.andvari.core.app.CopyLine.of(io.silencelen.andvari.core.app.CopyKey.POLICY_CAPTURES_KEPT_SEALED) else null
        return ServerPolicy(known, autoLock, clipboard, cache, file, item, line).also { policyShown = it }
    }

    /** Read the session's server's policy again (at every opening of the vault). Nothing is dialed at a stopped server. */
    private fun refreshPolicy(origin: String) {
        scope.launch {
            val p = policies.fetch(clientFor(origin), engine.clock()) ?: return@launch
            quick?.policySeen(origin, p)
            // A policy that forbids the copy owes its wipe from the moment it is recorded (EnginePolicyWipe.recorded, the
            // road every read takes): the policy's run sends what waits once, counts, and removes the copy. A copy kept
            // closed for a policy that could not be read is composed now.
            if (phase == AppPhase.UNLOCKED && vault == null && keeper.session?.origin == origin) {
                openVault()
                policyWipe.startIfOwed()
            }
            publish()
        }
    }

    /**
     * The account's keys as the server holds them, read at every opening of the vault. No answer changes nothing.
     * - A kit made on another device and not confirmed there leaves the account with no
     *   working kit: the kept "kit confirmed" goes false here, and the next unlock makes a fresh kit before the vault
     *   opens. Only ever lowers it ([SessionKeeper.recoveryUnconfirmed]).
     * - A password change whose answer never came is settled by the wrap the server holds
     *   ([SessionKeeper.settleWrap]).
     */
    private fun refreshAccountKeys(origin: String, userId: String) {
        scope.launch { readAccountKeys(origin, userId) }
    }

    /** [refreshAccountKeys]'s read, waited for (a second password change settles the first with it). */
    internal suspend fun readAccountKeys(origin: String, userId: String) {
        val r = clientFor(origin).call(io.silencelen.andvari.core.model.wire.WireRoute.ACCOUNT_KEYS) {
            io.silencelen.andvari.core.model.wire.WireJson.json.decodeFromString(io.silencelen.andvari.core.model.wire.AccountKeys.serializer(), it)
        }
        if (r !is io.silencelen.andvari.core.client.net.WireResult.Ok) return
        val kept = keeper.session ?: return
        if (kept.origin != origin || kept.userId != userId) return
        keeper.settleWrap(userId, r.value)
        if (!r.value.recoveryConfirmed) keeper.recoveryUnconfirmed(userId)
        // The server answered for this account: it was not deleted (design point 4).
        accountSettingsPart.setDeletionOutcomeUnknown(origin, userId, false)
        publish()
    }

    /**
     * The open vault [v] is composed again: under the policy and consent as they are now, read-only while
     * [haltForUpdate]. What its cache holds to send (the queue, the denied changes awaiting their fate, the held vaults)
     * is carried into the new cache when that one is in memory; a cache file keeps it by itself. A file the new
     * composition may not keep is deleted only after the carry. Where not [carries] (a stop's end by "Keep me signed in"
     * turned off), nothing is carried: it goes with the copy.
     */
    private fun recompose(v: EngineVault, haltForUpdate: Boolean, inMemory: Boolean = false, carries: Boolean = true) {
        val carry = if (carries) v.queued() else null
        val closing = if (v.keptAtRest) StopKnown(v.origin, v.userId, v.items.stoppedAtJump) else null
        // The new composition completes whatever the old vault's close threw, then throws it on; an old vault that does not
        // count as closed stays held, and nothing is composed over it.
        val fault = closeCaught(v)
        if (!v.closed && fault != null) throw fault
        afterClose({ fault }) {
            closingAtRest = closing
            try {
                openVault(carry, haltForUpdate, inMemory)
            } finally {
                closingAtRest = null
            }
            // The old vault's scope took this opening's posture read with it: when still due, it is made on the new one.
            if (phase == AppPhase.UNLOCKED && keeper.session?.endedByServer != true) recoveryPart.recomposed()
            // So did the device names' read for "made on" lines.
            if (phase == AppPhase.UNLOCKED && keeper.session?.endedByServer != true) devicesPart.recomposed()
            // And this opening's read of the account's state, when it had not answered.
            if (phase == AppPhase.UNLOCKED && keeper.session?.endedByServer != true) contactsPart.recomposed()
        }
    }

    /**
     * This opening's read of the account's state ([EngineContacts.opened]) merged something new into this device's copy:
     * the snapshot shows it (§8.5's list, a contact to confirm, a vault row's state), and the vaults this device holds no
     * key for are looked at again, since an `accepted` record of another device may have come with it (§3.6).
     */
    internal fun accountStateMerged(v: EngineVault) {
        if (v.closed || vault !== v) return
        publish()
        v.launch { vaultsPart.refresh() }
    }

    /**
     * "Update required" of the session's server changed: while it stands the open vault is
     * read-only from its copy, the same standing as a session the server ended; once it clears the vault is composed
     * again as before. Nothing closes, locks or ends. An opening of the vault (an unlock) composes as usual, and its
     * first sync says again whether it stands; so a state that cleared while nothing could ask is cleared there.
     */
    private fun updateRequiredChanged() {
        if (composing) {
            updateCheckDue = true
            return
        }
        val v = vault ?: return
        if (v.closed || v.signedOutByServer || phase != AppPhase.UNLOCKED) return
        val stands = v.origin in keeper.updateRequired.value
        if (stands != v.haltedForUpdate) recompose(v, stands)
    }

    /**
     * The platform's own consent to keep a copy at rest ([AppEngine.keepsAtRest]) changed. When it now forbids one while
     * the vault is open with its copy at rest, the vault is composed again at once on a cache in memory, carrying what
     * is queued to send; when this returns, the cache file is deleted through [AppEngine.cacheFiles] and nothing of the
     * open vault holds it, so the platform may delete its files next. Call it AFTER the consent reads as changed and
     * BEFORE deleting anything. A consent that now allows a copy changes nothing until the next opening of the vault.
     * Signed out by the server, the copy is read-only and nothing is queued: it is composed again all the same.
     */
    fun atRestConsentChanged() {
        // What was kept of a copy's stop goes: the copy at rest it spoke of may be deleted next.
        stopRemembered = null
        // Uses a lock kept go at once when nothing may be kept any more, locked or not.
        if (!engine.keepsAtRest()) dropOtherKeptUses(null)
        val v = vault ?: return
        if (v.closed || !v.keptAtRest || engine.keepsAtRest() || phase != AppPhase.UNLOCKED) return
        // A stopped copy goes only after its question was answered ([DesktopAppApi.keepOffConfirmed]): without it, the
        // vault stays open over the copy as it is (composed in memory, the copy could not go and would no longer be seen).
        if (v.items.stoppedAtJump) return
        recompose(v, v.haltedForUpdate)
        publish()
    }

    /**
     * The person answered the question before "Keep me signed in" goes off ([check], the one on show), over a copy at
     * rest stopped at a jump of the server's change counter: a stop's own end (it asks
     * about the backup file first, as the sign-out does, then ends the stop). An open vault over the copy is composed
     * again in memory first, from the server's items at 0: what waited to be sent in the copy goes with it, as at a
     * sign-out, and so do the account's kept records, by the sign-out's own list
     * ([dropKeptRecords]), before that composition, so that it opens on empty ones and sends nothing of them; then the
     * copy at rest goes ([deleteCopyAtRest]). The session and the quick-unlock key stay: the person is not signed out.
     * The platform then turns its consent off, as before ([atRestConsentChanged]). DONE once the copy is gone; FAILED
     * where its file could not be deleted: the kept records are gone then too, and the vault goes on in memory beside the
     * copy, which stays at rest with its mark and the changes waiting in it. The question is not asked again while that
     * vault stays open ([keepOffCheck] asks over the copy at rest only), nor on the lock screen after it (that vault
     * closed unstopped); after the next unlock, which opens the copy at rest again, it is asked again.
     */
    internal suspend fun keepOffEnd(check: io.silencelen.andvari.core.app.KeepOffCheck): PlainResult {
        // A run of the policy's wipe under way is waited for, as a sign-out waits for it.
        if (policyWipe.lock.held) policyWipe.lock.idle()
        val road = CopyRoad.StopEnd.afterKeepOffQuestion(check)
        val v = vault?.takeIf { !it.closed && it.origin == check.origin && it.userId == check.userId && it.keptAtRest }
        // What waits outside the copy goes first, as at a sign-out: nothing of it is read by the composition below.
        policyWipe.lock.now { dropKeptRecords(check.origin, check.userId, road) }
        if (v != null && phase == AppPhase.UNLOCKED) recompose(v, v.haltedForUpdate, inMemory = true, carries = false)
        var gone: Boolean? = null
        policyWipe.lock.now { gone = deleteCopyAtRest(check.origin, check.userId, road) }
        forgetStopOf(check.origin, check.userId)
        if (gone == true) forgetFailedOpeningOf(check.origin, check.userId)
        publish()
        return if (gone == true) PlainResult.DONE else PlainResult.FAILED
    }

    // ---- a new kit after a followed move (§4.4, R36) ----

    private var newKitShown: KitAfterMovePrompt? = null

    /** Origins whose kit-after-move prompt was put off until the next unlock. */
    private val newKitPutOff = HashSet<String>()

    // ---- the account's name (sent in its links' offers and answers, §6.7) ----

    /** The name the account [userId] at [origin] chose at its registration on this device; empty when it was made elsewhere. */
    internal fun displayName(origin: String, userId: String): String = engine.state.get("$NAME_KEY$origin|$userId").orEmpty()

    internal fun rememberName(origin: String, userId: String, name: String) {
        engine.state.set("$NAME_KEY$origin|$userId", name.takeIf { it.isNotEmpty() })
    }

    /** The session went from [from] to [to] with a followed move: the name kept for it goes with it. */
    private fun carryName(from: String, to: String, userId: String) {
        val name = displayName(from, userId)
        if (name.isEmpty() || from == to) return
        rememberName(to, userId, name)
        rememberName(from, userId, "")
    }

    /** The person followed a move to [origin]: the next account there is asked for a new kit, until one is made. */
    internal fun newKitDue(origin: String) {
        engine.state.set(NEW_KIT_KEY + origin, "1")
    }

    /** A kit was made for the account at [origin], or the server was forgotten: nothing is due there any more. */
    internal fun newKitDone(origin: String) {
        engine.state.set(NEW_KIT_KEY + origin, null)
        newKitPutOff -= origin
    }

    private fun newKitPrompt(origin: String): KitAfterMovePrompt? {
        if (engine.state.get(NEW_KIT_KEY + origin) == null || origin in newKitPutOff || accountStopped()) return null
        val label = labelFor(origin) ?: return null
        val shown = newKitShown
        if (shown != null && sameLabel(shown.instance, label)) return shown
        return KitAfterMovePrompt(label).also { newKitShown = it }
    }

    internal fun kitAfterMoveLater(prompt: KitAfterMovePrompt) {
        if (phase != AppPhase.UNLOCKED || snapshot.account?.kitAfterMove !== prompt) return
        newKitPutOff += prompt.instance.origin
        publish()
    }

    override suspend fun unlock(screen: LockedScreen, password: String): VaultUnlockResult =
        unlockWith(screen, password, putOffReKey = false)

    override suspend fun unlockPuttingOffReKey(screen: LockedScreen, password: String): VaultUnlockResult =
        unlockWith(screen, password, putOffReKey = true)

    /**
     * The surface that only fills shows none of what the opening says and reports no notice shown
     * ([io.silencelen.andvari.core.app.content.VaultContent.noticeShown]): what the content took to say goes back when it
     * closes, and the app's own next opening
     * says it. It is the yes for the one fill it was started for, bound to [requester] ([fillOnePick]), and opens no grace.
     */
    override suspend fun unlockForFilling(screen: LockedScreen, password: String, requester: io.silencelen.andvari.core.app.FillRequester?): VaultUnlockResult =
        unlockWith(screen, password, putOffReKey = true, forFilling = true).also { if (it == VaultUnlockResult.DONE) ask.fillUnlocked(requester) }

    /**
     * The vault was opened by [unlockForFilling] without the kit the account owes ([AccountSnapshot.kitDueAtOpening]);
     * every end of the session ends it ([endVault]: a lock, a sign-out, the server's end, a forgotten server, a deletion),
     * so the next opening of the account makes the kit or opens as it is.
     */
    internal var openedWithoutKit = false
        private set

    private suspend fun unlockWith(screen: LockedScreen, password: String, putOffReKey: Boolean, forFilling: Boolean = false): VaultUnlockResult {
        if (phase != AppPhase.LOCKED || snapshot.locked !== screen) return VaultUnlockResult.STALE
        val chars = password.toCharArray()
        // A kit that was never saved is made afresh once the account is open, and that needs the password again.
        val forKit = chars.copyOf()
        // An account whose keys are kept at the server: this unlock asks the server, and may learn there that the session ended.
        val atServer = keeper.session?.takeIf { it.keysAtServer }
        val answer = try {
            working { withContext(engine.work) { keeper.unlockAsking(chars) } }
        } catch (e: Throwable) {
            // A cancel or a throw wipes the copy too.
            forKit.fill('\u0000')
            chars.fill('\u0000')
            throw e
        }
        if (phase != AppPhase.LOCKED) {
            forKit.fill('\u0000')
            return VaultUnlockResult.STALE
        }
        return when (answer) {
            KeptUnlock.Unlocked -> {
                // The master password was right: the ask's wrong-answer count, its notice and master-password-only go.
                ask.clearAtPasswordUnlock()
                // §12.2 rule 7, before the kit step as before the vault: the password was right, and the snapshot is
                // now the first screen with its notice.
                if (refuseHeldOperator()) {
                    forKit.fill('\u0000')
                    return VaultUnlockResult.DONE
                }
                val kept = keeper.session
                val label = kept?.let { labelFor(it.origin) }
                // Under a fork nothing is sent, so no kit can be made either: the copy on this device opens as it is. So
                // does a copy stopped at a jump of its server's counter, or one whose stop cannot be read: it asks that
                // server for no kit unasked.
                val stopped = kept != null && (serverStopped(kept.origin) || copyStopOf(kept.origin, kept.userId) != false)
                // A surface that only fills cannot show a kit: it makes none (the server's kit stays as it is), opens the
                // vault for filling, and leaves the kit to the app's next opening.
                val kitLeft = forFilling && kept != null && label != null && !kept.recoveryConfirmed && !stopped
                if (kept == null || label == null || kept.recoveryConfirmed || stopped || kitLeft) {
                    // A kit confirmed meanwhile (here or on another device) leaves no check to come back to.
                    if (kept == null || kept.recoveryConfirmed) kitPart.dropHeld()
                    // Spec 01 §7: the quiet re-key, once the vault is open, inside this opening, with the password it verified.
                    try {
                        openedWithoutKit = kitLeft
                        openedAtUnlock()
                        withContext(engine.work) { keeper.reKeyAfterOpening(forKit, putOffReKey) { policies.fetch(it, engine.clock())?.kdfParams } }
                    } finally {
                        forKit.fill('\u0000')
                    }
                } else {
                    // The vault stays shut until a kit is saved (§10).
                    instanceFlow.unlocked(kept.origin)
                    phase = AppPhase.ENTRY
                    entryPart.leave()
                    openedWithoutKit = false
                    // A Settings kit held across the lock comes back, the same kit, on its reveal or its check; otherwise a fresh kit.
                    if (kitPart.resumeHeld(accountEmail ?: kept.emailNorm, label) { opened() }) forKit.fill('\u0000')
                    else kitPart.make(forKit, KitReason.NEVER_SAVED, accountEmail ?: kept.emailNorm, label, kept.origin, inEntry = true) { opened() }
                }
                VaultUnlockResult.DONE
            }
            KeptUnlock.WrongPassword -> {
                forKit.fill('\u0000')
                VaultUnlockResult.WRONG_PASSWORD
            }
            KeptUnlock.Blocked -> {
                forKit.fill('\u0000')
                publish()
                VaultUnlockResult.SERVER_BLOCKED
            }
            is KeptUnlock.IdentityFault -> {
                forKit.fill('\u0000')
                VaultUnlockResult.IDENTITY_FAULT
            }
            KeptUnlock.KdfRefused, KeptUnlock.NoSession -> {
                forKit.fill('\u0000')
                VaultUnlockResult.FAILED
            }
            // Held as its server's operator: nothing derived or opened; the snapshot
            // is the first screen that says so, as for the refusal above.
            KeptUnlock.HeldAsOperator -> {
                forKit.fill('\u0000')
                refuseHeldOperator()
                VaultUnlockResult.DONE
            }
            // Another unlock ran, or a lock came while this one ran: nothing opened.
            KeptUnlock.Stale -> {
                forKit.fill('\u0000')
                // Where the read of the keys at the server learned that the session ended, that end is what came of it,
                // not an older state: said as the end (the keeper answers it as Stale where its check of the state's
                // generation comes first). Nothing opened or removed.
                val now = keeper.session
                if (atServer != null && now != null && now.endedByServer && now.keysAtServer && now.userId == atServer.userId && now.origin == atServer.origin) {
                    publish()
                    VaultUnlockResult.KEYS_AT_SERVER_ENDED
                } else {
                    VaultUnlockResult.STALE
                }
            }
            // The account's keys are kept at the server only, and it did not hand them over: nothing opened or removed;
            // the lock screen says why ([LockedScreen.keysAtServerLine], and [LockedScreen.endLine] for an end).
            is KeptUnlock.KeysAtServer -> {
                forKit.fill('\u0000')
                publish()
                keysAtServerAnswer(answer.signInNeeded, refusedStatus = null, retryAfterSeconds = null)
            }
        }
    }

    /**
     * What an unlock of an account whose keys are kept at the server says where the server did not hand them over:
     * [signInNeeded] (the session ended) is [VaultUnlockResult.KEYS_AT_SERVER_ENDED]; a refusal of the read is said as what it
     * is, a wait ([VaultUnlockResult.RATE_LIMITED], with [retryAfterSeconds] noted), an update ([VaultUnlockResult.UPDATE_REQUIRED])
     * or a refusal ([VaultUnlockResult.KEYS_AT_SERVER_REFUSED]), never as silence; no answer at all (or a server error) is
     * [VaultUnlockResult.KEYS_AT_SERVER_UNREACHABLE]. The session keeper hands no refusal yet ([refusedStatus] is then null).
     */
    internal fun keysAtServerAnswer(signInNeeded: Boolean, refusedStatus: Int?, retryAfterSeconds: Long?): VaultUnlockResult = when {
        signInNeeded -> VaultUnlockResult.KEYS_AT_SERVER_ENDED
        refusedStatus == null || refusedStatus >= 500 -> VaultUnlockResult.KEYS_AT_SERVER_UNREACHABLE
        refusedStatus == 429 -> {
            noteRetryAfter(retryAfterSeconds)
            VaultUnlockResult.RATE_LIMITED
        }
        refusedStatus == 426 -> VaultUnlockResult.UPDATE_REQUIRED
        else -> VaultUnlockResult.KEYS_AT_SERVER_REFUSED
    }

    /**
     * Lock: the account's keys are wiped, the session stays. Any open flow of the account is dropped. While a kit is on
     * show (keys open in the journey) the kit is wiped too and the app goes to the lock screen;
     * the next unlock makes a fresh kit. In the journey with no keys open, a password kept at a code step goes. A kit of a
     * committed change shown with the keeper's refusal is wiped by a lock on every road too (by hand or by the kit
     * screen's idle limit, [io.silencelen.andvari.core.app.KitScreen.idleLockAfterMs]), and never unsaid: the screen the
     * person comes back to says so once ([AppSnapshot.kitWiped]); the next sign-in shows a new kit.
     *
     * **The session's tokens** (spec 03 §2, `end-session`): every lock keeps the pair, also where nothing may be kept
     * at rest (the platform's consent off, a policy without an offline copy), because the kept session is what the
     * password unlocks from. So a lock sends nothing: no `end-session`, no logout. A host that drops its pair at a lock
     * (the web tab) is the one that ends that session with `client.endSession(newestRefreshToken)`; the app never does.
     */
    override fun lock() {
        if (closed) return
        // Off the main thread the whole lock is made again on main, from its start; nothing of it is made here.
        if (!onMainOrSaid("lock")) return onMainAgain { lock() }
        // A lock ends the ask's grace, and an action waiting on its ask is dropped for good (not resumed at the unlock).
        ask.ended()
        signInNotice = null
        if (phase == AppPhase.ENTRY) {
            // A kit of a committed change shown with the keeper's refusal is a secret on the screen of a device nobody may be
            // watching: the lock wipes it on every road, and the screen the person comes back to says so once ([kitWiped]).
            val wiped = kitWipedAtLock()
            if (this::keeper.isInitialized && keeper.established != null && keeper.session != null) {
                // A Settings kit's check is held, sealed under the account's key, for the next unlock (EngineKit.dropAtLock).
                kitPart.dropAtLock()
                entryPart.drop()
                keeper.lock()
                phase = AppPhase.LOCKED
                publish()
            } else {
                entryPart.locked()
                if (wiped) {
                    entryPart.afterKitWiped()
                    publish()
                }
            }
            return
        }
        if (phase != AppPhase.UNLOCKED) return
        // A Settings kit at its reveal or its check is held, sealed under the account's key, for the next unlock.
        kitPart.dropAtLock()
        // A vault opened for filling without its kit: the next unlock is with the password and makes the kit.
        openedWithoutKit = false
        // A two-step key being set up stays for the trip to the authenticator, while it is in time.
        twoStepPart.locked()
        // The account's screens close with the keys (a connect still owed stays held for the next unlock).
        contactsPart.ended()
        linksPart.ended()
        vaultsPart.ended()
        devicesPart.locked()
        recoveryPart.locked()
        operatorPart.locked()
        accountSettingsPart.ended()
        // The content closes and its engines go with the keys; the cache file stays. The deferred vault records are
        // not written here: that needs the keys, which go now (they are written at the next unlock or sync). The uses not
        // yet flushed are sealed now, before the wipe, and kept for the next opening's sync (EngineVault.keepUsesAtLock).
        // A lock never drops changes that wait to be sent: where the copy is in memory only (nothing may be kept at rest),
        // what waits is kept, sealed as it is, for the next opening of the same account, which sends it.
        keepWaitingAtLock()
        // What the copy says of a stop at a jump of the server's counter outlives the lock, for the sign-out's question.
        rememberStopAtClose()
        // The lock completes whatever the vault's close threw: the keeper's keys go, the phase is locked and published,
        // and only then is that throw thrown on.
        val fault = endVaultCaught(null, keepUses = true)
        afterClose({ fault }) {
            keeper.lock()
            phase = AppPhase.LOCKED
            publish()
        }
    }

    // ---- The ask before a secret is shown, copied or (on the phones) filled: run by [ask] ----

    override fun requestSecret(itemId: String, field: io.silencelen.andvari.core.app.SecretField, use: io.silencelen.andvari.core.app.SecretUse, onResult: (String?) -> Unit) =
        ask.requestSecret(itemId, field, use, onResult)

    override fun requestOneTimeCode(itemId: String, use: io.silencelen.andvari.core.app.SecretUse, onResult: (io.silencelen.andvari.core.app.OneTimeCodeAnswer?) -> Unit) =
        ask.requestOneTimeCode(itemId, use, onResult)

    override fun requestHistoryPassword(itemId: String, rev: Long, use: io.silencelen.andvari.core.app.SecretUse, onResult: (String?) -> Unit) =
        ask.requestHistoryPassword(itemId, rev, use, onResult)

    override fun requestPendingSavePassword(saveId: String, use: io.silencelen.andvari.core.app.SecretUse, onResult: (String?) -> Unit) =
        ask.requestPendingSavePassword(saveId, use, onResult)

    /**
     * One pick of the login [itemId] for a fill from a fill unlock that named no requester: the FILL ask where one is due,
     * then the login's values, once ([EngineAsk.fillOnePick]). Null binds only null: the one fill of an unlock that named
     * a requester does not cover it.
     */
    internal fun fillOnePick(itemId: String, onResult: (io.silencelen.andvari.core.app.FillCredential?) -> Unit) =
        ask.fillOnePick(itemId, onResult)

    /**
     * One pick of the login [itemId] for a fill by [requester], the road a phone's fill windows take for that pick: the FILL
     * ask where one is due, then the login's values, once ([EngineAsk.fillOnePick]). A fill unlock is the yes for the one
     * fill it was started for, by the requester it named.
     */
    override fun fillOnePick(
        itemId: String,
        requester: io.silencelen.andvari.core.app.FillRequester,
        onResult: (io.silencelen.andvari.core.app.FillCredential?) -> Unit,
    ) = ask.fillOnePick(itemId, requester, onResult)

    /** [fillOnePick] for the card [itemId]: the whole card, once, on the same terms ([EngineAsk.fillOneCardPick]). */
    override fun fillOneCardPick(
        itemId: String,
        requester: io.silencelen.andvari.core.app.FillRequester,
        onResult: (io.silencelen.andvari.core.client.CardData?) -> Unit,
    ) = ask.fillOneCardPick(itemId, requester, onResult)

    override fun answerAskWithPassword(password: CharArray) = ask.answerWithPassword(password)

    override fun askChallenge(): io.silencelen.andvari.core.app.AskChallenge? = ask.challenge()

    /** Checked in one place only ([EngineAsk.answerWithBiometric]): a signature by the kept ask key over the challenge. */
    override fun answerAskWithBiometric(result: io.silencelen.andvari.core.app.BiometricAnswer) = ask.answerWithBiometric(result)

    override fun useMasterPasswordForAsk() = ask.usePassword()

    override fun keepAskPublicKey(spki: ByteArray): Boolean = ask.keepKey(spki)

    override fun askKeyGoneForGood() = ask.keyGoneForGood()

    override fun askToTurnOn(accountId: String, onAnswer: (io.silencelen.andvari.core.app.AskKeyTurnOn?) -> Unit) =
        ask.askToTurnOn(accountId, onAnswer)

    override fun keepTurnedOnKey(pass: io.silencelen.andvari.core.app.AskKeyTurnOn, spki: ByteArray): Boolean = ask.keepTurnedOnKey(pass, spki)

    override fun askPublicKeyKept(accountId: String): Boolean = ask.publicKeyKept(accountId)

    override fun cancelAsk() = ask.cancel()

    override fun setAskAgain(on: Boolean) = ask.setAskAgain(on)

    /**
     * Three wrong entries on the check of a kit shown with the keeper's refusal: no session can make a new kit, so that kit
     * is void and wiped as a lock wipes it, and the screen after says so once ([AppSnapshot.kitWiped]); the next sign-in
     * makes a new kit, which replaces its piece at the server.
     */
    internal fun kitVoidedNotKept() {
        if (kitWipedAtLock()) {
            // The notice names the three wrong entries while this run lasts; a start after a close says the general line.
            noticeMark?.let { m -> kitWiped = io.silencelen.andvari.core.app.KitWipedNotice.of(m.recovery, m.email, m.whyHere, m.unseen, m.namedKept, threeWrong = true) }
            entryPart.afterKitWiped()
        }
        kitPart.drop()
        publish()
    }

    /** Changes that wait in a copy held in memory only, kept across a lock for the next opening of the same account. */
    private var waitingAcrossLock: QueuedCarry? = null

    /**
     * What waits in an open copy held in memory is kept for the next opening of the same account: at a lock, and where
     * the server ended the session. A write on its way then is in the queue and is kept with the rest: the lock or the
     * end closes the content before its sending answers, so the person is not told at once that it failed (a write that
     * counts only once the server took it is never in the queue: it is sent first, ItemEngine.sendFirst). A save is
     * not said at all; a delete is said at the next opening as one that may still be there (the line a lock gives it);
     * an import whose later batches were never sealed is said there with how many were saved and how many were not.
     * A copy the server
     * signed out, opened read-only, holds what an earlier end kept (it sends nothing); its lock keeps that.
     */
    private fun keepWaitingAtLock() {
        val v = vault?.takeIf { !it.closed && !it.keptAtRest && !it.wipeOwed } ?: return
        val q = runCatching { v.queued() }.getOrNull() ?: return
        waitingAcrossLock = q.takeIf { unsentOf(it) > 0 }
    }

    override fun waitingInMemory(): Int? {
        if (closed) return 0
        var n = waitingAcrossLock?.let { unsentOf(it) } ?: 0
        val v = vault?.takeIf { !it.closed }
        if (v != null) {
            // The open copy: its queue when it is in memory, and the saves and moves its content keeps to be finished
            // when those are held in memory. A part that cannot be read now is "cannot be told", never 0.
            if (!v.keptAtRest) n += runCatching { unsentOf(v.queued()) }.getOrNull() ?: return null
            // With the platform's consent switched off, its own records hold them in memory too.
            if (stores.inMemory(v.origin, v.userId) || !engine.keepsAtRest()) n += (v.content.keptSavesWaiting() ?: return null) + (v.content.movesWaiting() ?: return null)
        } else {
            // Locked: what this process holds in memory of the account's kept saves and moves is sealed and cannot be
            // counted now; if there is any, the number cannot be told.
            val s = if (keeperReady) keeper.session else null
            if (s != null && (stores.holdsKeptInMemory(s.origin, s.userId) || (!engine.keepsAtRest() && mayHoldKeptRecords(s.origin, s.userId)))) return null
        }
        return n
    }

    /** Nothing of the app is on show ([wentAway] until [returnedToForeground]): a kit published meanwhile is not seen. */
    internal var away = false
        private set

    override fun wentAway() {
        away = true
    }

    override fun returnedToForeground() {
        if (away) {
            away = false
            // A kit on show now is drawn at this return: it is seen, and so is the mark at rest that a close would read.
            kitPart.seenNow()
            shownMark?.takeIf { it.unseen }?.let { markNotKeptKit(it.seen()) }
        }
        if (phase != AppPhase.UNLOCKED || closed) return
        val v = vault?.takeIf { !it.closed } ?: return
        // The bell's ladder goes to zero and a waiting bell dials now (spec 03 §6).
        v.resetBell()
        v.launch { v.content.readSaveQueue() }
    }

    override fun networkReturned() {
        if (phase != AppPhase.UNLOCKED || closed) return
        // The bell alone (spec 03 §6's ladder to zero): no save-queue read, no sync, nothing sealed.
        vault?.takeIf { !it.closed }?.resetBell()
    }

    /**
     * The event bell said the session is over (a `revoked` frame, or a `401`/`403` at its ticket after the one refresh):
     * the server ended it, as a refused refresh does. Only while the bell's session is still the kept one.
     */
    internal fun bellRevoked(origin: String, userId: String) {
        val s = keeper.session ?: return
        if (s.origin != origin || s.userId != userId) return
        keeper.endedByServer(origin)
    }

    /** Where a sign-out acts: locked, unlocked, a kit on show, or the journey after "Sign in again". */
    private fun signOutPossible(): Boolean {
        // A kit on show holds a session too: sign-out works there as well.
        val atKit = phase == AppPhase.ENTRY && this::keeper.isInitialized && keeper.established != null
        // In the journey after "Sign in again": the account its server signed out, so that another can sign in.
        val keptByServer = phase == AppPhase.ENTRY && this::keeper.isInitialized && keeper.session?.endedByServer == true
        return phase == AppPhase.LOCKED || phase == AppPhase.UNLOCKED || atKit || keptByServer
    }

    /**
     * What an opening's cache holds that the server does not have, as one count: the item changes waiting to be sent,
     * those the server refused that wait for a decision, and the changes parked with a vault kept in the holding area
     * (each change counts; a held vault with none adds nothing), with [also] beside them. A sign-out of this device loses
     * all of them.
     */
    private fun unsentOf(q: QueuedCarry, also: List<io.silencelen.andvari.core.model.Mutation> = emptyList()): Int =
        // Each change parked with a held vault counts, not the held vault: a held vault with none adds nothing.
        (q.pending + q.staged + q.held.flatMap { it.parked } + also).distinctBy { it.mutationId }.size

    /** The check last handed out: the same object while what it says holds, so a confirmation of it stays valid. */
    private var checkShown: io.silencelen.andvari.core.app.SignOutCheck? = null

    /**
     * A sign-out never deletes changes that were not sent without the person having been told.
     * Counted while this account's vault is open, as [holdAsOperator] counts them ([unsentOf]); an account of which
     * this device holds no cache and no kept records ([held]) has none; otherwise (locked) this device cannot tell.
     */
    override fun signOutCheck(): io.silencelen.andvari.core.app.SignOutCheck? {
        if (!signOutPossible()) return null
        val kept = keeper.session ?: return null
        val v = vault?.takeIf { !it.closed && it.origin == kept.origin && it.userId == kept.userId }
        // A cache that cannot be read now cannot be counted: said as "cannot tell", never as none. Saves with files kept to
        // finish (a lock cut them short, or their upload failed) are unsent too: a sign-out deletes them. The content's null
        // is "cannot tell". The one count of a sign-out, which the question before "Keep me signed in" goes off gives too.
        // A vault in memory beside the account's own copy at rest whose mark cannot be read now: that copy may be a stopped
        // one, so the sign-out asks as over a stop, and what the copy holds cannot be counted.
        val unread = unreadBesideMemory(kept.origin, kept.userId, v)
        val count: Int? = if (unread) null else unsentForForgetting(kept.origin, kept.userId, byIdToo = false)
        // The copy stopped at a jump of the server's counter: the sign-out asks about the backup file first,
        // whatever the count.
        val restored = unread || restoredStopOf(kept.origin, kept.userId, v)
        // A stopped copy sends nothing: "Try sending them first" would only fail.
        val canSend = v != null && count != null && count > 0 && phase == AppPhase.UNLOCKED &&
            !v.signedOutByServer && !v.haltedForUpdate && kept.endedByServer != true && !restored
        // The account's own copy is held here, an opening of it failed in this run and no vault is open over it, whatever
        // phase that failure left: no backup file can be made, and the sign-out says so and offers to try again.
        val unopenable = unopenableCopyOf(kept.origin, kept.userId, v)
        // Locked, no keys are held: only the unlock can try the opening again.
        val unlockTries = unopenable && keeper.established == null
        // The held copies the sign-out removes with the copy: counted too, so it asks first.
        val heldLost = heldCopiesLost(kept.origin, kept.userId, v)
        val shown = checkShown
        if (shown != null && shown.origin == kept.origin && shown.userId == kept.userId && shown.unsentChanges == count && shown.canSendFirst == canSend &&
            shown.restoredStop == restored && shown.unopenableCopy == unopenable && shown.unlockTriesAgain == unlockTries && shown.heldCopies == heldLost
        ) {
            return shown
        }
        return io.silencelen.andvari.core.app.SignOutCheck(count, canSend, kept.origin, kept.userId, restored, unopenable, unlockTries, heldLost).also { checkShown = it }
    }

    /**
     * The held copies (vaults the account no longer has, kept on this device) an own end of [userId] at [origin] removes:
     * those in the holding area of the vault [open] over the account and the vaults it keeps in place taken away, and those
     * in the account's held store ([EngineHeldStore]), each vault once. With no vault open, a copy at rest is not opened to
     * count them: null (cannot tell) where one may be there. Null where a part cannot be read.
     */
    internal fun heldCopiesLost(origin: String, userId: String, open: EngineVault?): Int? {
        val ids = HashSet<String>()
        try {
            if (open != null) {
                val c = open.copyForRun()
                c.heldVaults().mapTo(ids) { it.vault.vaultId }
                ids += EngineHeldStore.takenAway(c)
            } else if ((origin to userId) in held() && engine.cacheFiles != null) {
                return null
            }
            EngineHeldStore.using(this, origin, userId, make = false) { s -> s.heldVaults().mapTo(ids) { it.vault.vaultId } }
            // A vault live again whose held record keeps only changes of items the server deleted is not kept under
            // "Recently removed" (its changes are counted among the changes).
            open?.copyForRun()?.let { c -> ids.removeAll { id -> io.silencelen.andvari.core.client.items.ItemStore.parkedOnlyIn(c, id) } }
        } catch (e: Exception) {
            return null
        }
        return ids.size
    }

    /** What the account's deletion removes from this device, counted now: its changes not sent and its held copies. */
    internal fun endCounts(): Pair<Int?, Int?> {
        val kept = keeper.session ?: return null to null
        val v = vault?.takeIf { !it.closed && it.origin == kept.origin && it.userId == kept.userId }
        val unread = unreadBesideMemory(kept.origin, kept.userId, v)
        val unsent = if (unread) null else unsentForForgetting(kept.origin, kept.userId, byIdToo = false)
        return unsent to heldCopiesLost(kept.origin, kept.userId, v)
    }

    /** For the sign-out's check: [failedOpening] holds the kept account, its copy is held here, and no vault [open] is over it. */
    private fun unopenableCopyOf(origin: String, userId: String, open: EngineVault?): Boolean {
        val failed = failedOpening ?: return false
        // The kept session is another account's: nothing of the failed opening carries over.
        if (failed != origin to userId) {
            failedOpening = null
            return false
        }
        return open == null && (origin to userId) in held()
    }

    override suspend fun tryOpeningAgain(check: io.silencelen.andvari.core.app.SignOutCheck): PlainResult {
        kotlin.coroutines.coroutineContext.ensureActive()
        val now = signOutCheck() ?: return PlainResult.STALE
        // A try deletes nothing, so it is made over whichever check of this account the press carried, as long as the check
        // handed now says the copy cannot be opened; only the answer says whether the carried check still holds.
        if (!now.unopenableCopy || now.origin != check.origin || now.userId != check.userId) return PlainResult.STALE
        // Locked, this device holds no keys and no opening can be tried: answered as it is, nothing changed or published
        // (the check says so, [io.silencelen.andvari.core.app.SignOutCheck.unlockTriesAgain]; the unlock is the try there).
        if (keeper.established == null) return answeredOver(check)
        // The same composition as the opening's; nothing is deleted on either road.
        val opened = try {
            openVault()
            true
        } catch (c: kotlin.coroutines.cancellation.CancellationException) {
            throw c
        } catch (failure: Throwable) {
            // Answered: the copy still cannot be opened (the failure is what [failedOpening] keeps).
            false
        }
        val kept = keeper.session
        val v = kept?.let { k -> vault?.takeIf { !it.closed && it.origin == k.origin && it.userId == k.userId } }
        if (!opened || v == null) {
            // A cancellation that the composition's own reads took for a failure is thrown on, not answered.
            kotlin.coroutines.coroutineContext.ensureActive()
            if (kept == null) return answeredOver(check)
            publish()
            return answeredOver(check)
        }
        // The vault opened: what an opening does after its composition, before a cancellation meanwhile is thrown on, so
        // that an open vault is never left unpublished or without those steps.
        if (phase == AppPhase.UNLOCKED) afterOpening() else publish()
        kotlin.coroutines.coroutineContext.ensureActive()
        return PlainResult.DONE
    }

    /**
     * The answer of a try of [tryOpeningAgain] that did not open the vault, or could not be made: FAILED where the check
     * handed now is the very one the press carried, so an app that keeps it keeps this engine's own; STALE where it is
     * another, or none is handed any more, so the app shows what holds now.
     */
    private fun answeredOver(check: io.silencelen.andvari.core.app.SignOutCheck): PlainResult =
        if (signOutCheck() === check) PlainResult.FAILED else PlainResult.STALE

    /**
     * Whether the kept account's copy is stopped at a jump of the server's change counter, for the sign-out's check: with
     * its vault [open], the copy's own mark as its item engine read it.
     */
    private fun restoredStopOf(origin: String, userId: String, open: EngineVault?): Boolean {
        // Only the open copy itself: a vault composed in memory beside a stopped copy at rest is not that copy, so the
        // sign-out neither asks about a backup file (it would be of the vault in memory) nor deletes that copy, which stays
        // at rest as on every road that is not its own end.
        if (open != null) return open.items.stoppedAtJump
        // No vault open (locked, a start into the lock screen, the way back after a session the server ended): what the
        // open copy said when its vault closed, or else one read of the copy at rest.
        stopRemembered?.takeIf { it.origin == origin && it.userId == userId }?.let { return it.stopped }
        return stopAtRest(origin, userId)
    }

    /**
     * Whether the copy of [userId] at [origin], the kept account, is stopped at a jump of the server's change counter, as
     * the sign-out's check reads it ([restoredStopOf]): for the forgetting after a deletion whose outcome is not known.
     */
    internal fun keptCopyStopped(origin: String, userId: String): Boolean =
        restoredStopOf(origin, userId, vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId })

    /**
     * The vault [open] of [userId] at [origin] is composed in memory beside that account's own copy at rest, and the copy's
     * mark cannot be read now. A copy whose mark reads "stopped" stays at rest by a sign-out beside it ([restoredStopOf]);
     * one that cannot be read may be a stopped one and may be one that is not, so the sign-out asks as it does over a stop,
     * and its confirmation is that stop's own end.
     */
    private fun unreadBesideMemory(origin: String, userId: String, open: EngineVault?): Boolean =
        open != null && !open.keptAtRest && (origin to userId) in held() && copyStopRead(origin, userId) == null

    /**
     * For "Forget this server" at [origin] ([EngineInstance.forgetServerCheck]), which deletes every copy held there with
     * what waits in it: whether one of them is stopped at a jump of the server's change counter (the kept account's as the
     * sign-out's check reads it; another account's by its mark, a mark that cannot be read counting as a stop); the changes
     * made here and not sent that go with them, for every copy there, stopped or not, as the sign-out counts them (null
     * where this device cannot tell: the kept account's copy is held and its vault is not open, another account's copy is
     * held there, or another account's copy there is stopped); whether the kept account's stopped vault is open there; and
     * whether the lock is the only thing that hides the count: the kept account's own copy is the stopped one, its vault is
     * not open, and no other copy is held or stopped there, so unlocking tells it.
     */
    internal fun stopForForgetting(origin: String): ForgetStop {
        val kept = if (keeperReady) keeper.session?.takeIf { it.origin == origin } else null
        val open = kept?.let { k -> vault?.takeIf { !it.closed && it.origin == origin && it.userId == k.userId } }
        val keptStopped = kept != null && restoredStopOf(origin, kept.userId, open)
        // A vault composed in memory beside the account's own stopped copy at rest is not that copy: the forgetting deletes
        // the copy at rest too, so it counts as another copy's stop.
        val besides = open?.takeIf { !it.keptAtRest }?.userId
        val othersStopped = heldAt(origin).any { u -> (u != kept?.userId || u == besides) && (copyStopRead(origin, u) ?: true) }
        // Changes wait in a copy that is not stopped too (a save made while the server did not answer, one kept across a
        // lock or after the server ended the session), and the forgetting deletes them: they are counted for every copy.
        // The forgetting removes what is kept by the account's id, its signed changes waiting among them, where the sweep at
        // its end no longer knows the account ([knownAfterItsEnd]): they are counted there, as the earlier account's forget
        // counts them, and only there. Another account's copy held here cannot be counted ([unsentForForgetting] says
        // "cannot tell"), and a part that cannot be counted makes the whole "cannot tell", never a smaller number.
        val count: Int? = if (othersStopped) null else {
            val own = if (kept == null) 0 else unsentGoingWithForget(origin, kept.userId, knownAfterItsEnd(kept.userId, origin, null))
            val others = heldAt(origin).filter { it != kept?.userId }.map { unsentForForgetting(origin, it) }
            if (own == null || others.any { it == null }) null else own + others.sumOf { it ?: 0 }
        }
        val onlyLock = keptStopped && open == null && !othersStopped && heldAt(origin).all { it == kept?.userId }
        // Which copies the forgetting would delete, each with whether it is stopped: a yes covers these and no others.
        // Each is read as above: the kept account's by its stop, another's (or a copy at rest beside memory) by its mark.
        // Each carries the mark it got when it was last noted as held, so a copy let go and held again is not the same.
        val copies = heldAt(origin).map { u ->
            val byMark = u != kept?.userId || u == besides
            HeldCopy(u, (byMark && (copyStopRead(origin, u) ?: true)) || (u == kept?.userId && keptStopped), heldMark(origin, u))
        }.toSet()
        // The stop is another account's only: neither the kept account's copy nor its own copy at rest beside a vault in
        // memory is stopped. The kept account's open vault then still gets its backup file.
        val ownAtRestStopped = besides != null && (copyStopRead(origin, besides) ?: true)
        val onlyOthers = othersStopped && !keptStopped && !ownAtRestStopped
        return ForgetStop(keptStopped || othersStopped, count, keptStopped && open != null, onlyLock, copies, open != null, onlyOthers)
    }

    /**
     * What [stopForForgetting] found at a server, as [io.silencelen.andvari.core.app.ForgetServerCheck] carries it, and
     * [copies]: the copies held there. [keptOpen]: the kept account's vault there is open, stopped or not.
     * [onlyOthersStopped]: [stopped] comes from another account's copy only.
     */
    internal data class ForgetStop(
        val stopped: Boolean,
        val count: Int?,
        val open: Boolean,
        val onlyLockHidesCount: Boolean,
        val copies: Set<HeldCopy>,
        val keptOpen: Boolean,
        val onlyOthersStopped: Boolean = false,
    )

    /** A copy held at a server: its account's id, whether it is stopped, and the mark it got when it was last noted as held. */
    internal data class HeldCopy(val userId: String, val stopped: Boolean, val mark: Long)

    /**
     * The kept account [userId]'s changes at [origin] that "Forget this server" deletes: as the sign-out counts them
     * ([unsentUnderTie]), plus those a lock or the server's end kept in memory for a copy held in memory only
     * ([waitingAcrossLock]), which the forgetting drops too. Null where this device cannot tell, among them kept saves held
     * in memory and sealed while no vault is open.
     */
    private fun unsentGoingWithForget(origin: String, userId: String, tied: Boolean?): Int? {
        val counted = unsentUnderTie(origin, userId, tied) ?: return null
        // An open vault counts its own queue and kept records; what a lock kept is taken back into it at its opening.
        if (vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId } != null) return counted
        if (stores.holdsKeptInMemory(origin, userId)) return null
        val across = waitingAcrossLock?.takeIf { it.origin == origin && it.userId == userId }?.let { unsentOf(it) } ?: 0
        return counted + across
    }

    /** The account [userId]'s copies at [origin] and its former addresses go by [road] ([dropHeld]): a deletion finished at a start. */
    internal fun dropHeldBy(origin: String, userId: String, road: CopyRoad) = dropHeld(origin, userId, road)

    /** What this device knows, with no vault open, of whether an account's copy is stopped. */
    private class StopKnown(val origin: String, val userId: String, val stopped: Boolean)

    /**
     * The stop of the copy whose vault closed last ([lock], a session the server ended), or as read once at rest
     * ([stopAtRest]). It goes at every composition of that account, at every deletion of its copy and when the platform's
     * consent to keep a copy at rest changes: the copy it speaks of may be another then.
     */
    private var stopRemembered: StopKnown? = null

    /**
     * Locked: the kept account, as (origin, user id), where this device holds its copy and that copy is stopped at rest,
     * as the sign-out's check reads it ([restoredStopOf]); null otherwise. The question before "Keep me signed in" goes off
     * is asked there too ([EngineDesktopAppApi.keepOffCheck]).
     */
    internal fun lockedStopAtRest(): Pair<String, String>? {
        if (phase != AppPhase.LOCKED || !keeperReady) return null
        val kept = keeper.session ?: return null
        if ((kept.origin to kept.userId) !in held()) return null
        return (kept.origin to kept.userId).takeIf { restoredStopOf(kept.origin, kept.userId, null) }
    }

    /** The open vault closes and its copy stays: what the copy says of the stop is kept for the sign-out's check. */
    private fun rememberStopAtClose() {
        val v = vault?.takeIf { !it.closed } ?: return
        stopRemembered = StopKnown(v.origin, v.userId, v.items.stoppedAtJump)
    }

    /**
     * A stopped copy of [userId] at [origin] stays at rest where a road wanted it gone ([deleteCopyAtRest] refused it):
     * the stop is known from now on, so the next sign-out's check of the account asks about the backup file.
     */
    internal fun stopStaysAtRest(origin: String, userId: String) {
        stopRemembered = StopKnown(origin, userId, true)
    }

    /** What is kept of the stop of [userId]'s copy at [origin] goes (a composition of that account, a deletion of its copy). */
    private fun forgetStopOf(origin: String, userId: String) {
        if (stopRemembered?.let { it.origin == origin && it.userId == userId } == true) stopRemembered = null
    }

    /**
     * The account (origin, user id) whose own copy's opening failed in this run ([openVault]) with no vault opened since:
     * the sign-out's check then says that the copy cannot be opened ([io.silencelen.andvari.core.app.SignOutCheck.unopenableCopy]).
     * It goes when a composition succeeds, when that copy is deleted, and when the kept session is another account's.
     */
    private var failedOpening: Pair<String, String>? = null

    /** What [failedOpening] holds of [userId] at [origin] goes (a deletion of that copy). */
    private fun forgetFailedOpeningOf(origin: String, userId: String) {
        if (failedOpening == origin to userId) failedOpening = null
    }

    /**
     * The copy at rest of [userId] at [origin], read once for its mark with no vault open: only for a copy this device
     * holds, and only where a copy may be at rest (the rule of [EngineVault.compose]: a wipe owed, or a policy as last
     * read that allows a copy and the platform's consent; or a kept policy record that cannot be read, under which the
     * copy is kept closed and its own mark decides). It never takes nor waits on the lock of the policy's
     * wipe: while that lock is held, and where the read fails, the stop counts as there (the safer reading for the
     * question) and is not kept, so the next asking reads again.
     */
    private fun stopAtRest(origin: String, userId: String): Boolean = stopReadAtRest(origin, userId) ?: true

    /** [stopAtRest], with null where it cannot tell (the wipe's lock is held, or the read failed). */
    private fun stopReadAtRest(origin: String, userId: String): Boolean? {
        if ((origin to userId) !in held()) return false
        val files = engine.cacheFiles ?: return false
        // A kept policy record that cannot be read may stand over a copy at rest: the copy's own mark decides.
        val atRest = policyWipe.owed(origin, userId) || policies.unreadable(origin) || (policies.get(origin)?.offlineCacheAllowed == true && engine.keepsAtRest())
        // Where no copy would be kept at rest now, the account's own copy that says it stopped is still opened as it is
        // ([EngineVault.compose]): its mark, read without opening the copy, decides from the session's first request on.
        // A mark that cannot be read cannot tell, as on the road below, and nothing is kept of it.
        if (!atRest) return runCatching { files.stopMarked(EngineVault.cacheName(this, origin, userId), userId) }.getOrNull()
        if (policyWipe.lock.held) return null
        val stopped = runCatching {
            val cache = files.open(EngineVault.cacheName(this, origin, userId), userId)
            try {
                cache.clientState(io.silencelen.andvari.core.client.items.ItemStore.RESTORED_STOP) != null
            } finally {
                cache.close()
            }
        }.getOrNull() ?: return null
        stopRemembered = StopKnown(origin, userId, stopped)
        return stopped
    }

    /**
     * Whether the copy of [userId] at [origin] is stopped at a jump of the server's change counter, for the rule of what a
     * stopped copy sends ([io.silencelen.andvari.core.client.net.StoppedCopyRule]), read at every request of that account:
     * the open vault's own mark, else what the copy said when its vault closed, else one read of the copy at rest. Null
     * where it cannot be read, which the rule takes as a stop. The policy's run over a copy it found not stopped is not
     * held while it holds the wipe's lock; any other read under that lock cannot tell. Only the device's own mark decides:
     * nothing a server serves clears it.
     */
    internal fun copyStopOf(origin: String, userId: String): Boolean? {
        vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId }?.let { v ->
            if (v.items.stoppedAtJump) return true
            if (v.keptAtRest) return false
            return stopRemembered?.takeIf { it.origin == origin && it.userId == userId }?.stopped == true
        }
        closingAtRest?.takeIf { it.origin == origin && it.userId == userId }?.let { return it.stopped }
        stopRemembered?.takeIf { it.origin == origin && it.userId == userId }?.let { return it.stopped }
        if (policyWipe.lock.held) return if (policyWipe.runningOver(origin, userId)) false else null
        return stopReadAtRest(origin, userId)
    }

    override suspend fun signOut(): PlainResult {
        val check = signOutCheck() ?: return PlainResult.STALE
        if (check.needsConfirmation) return PlainResult.UNSENT_NOT_CONFIRMED
        return signOutNow(null)
    }

    override suspend fun signOutConfirmed(check: io.silencelen.andvari.core.app.SignOutCheck): PlainResult {
        val now = signOutCheck() ?: return PlainResult.STALE
        if (now.needsConfirmation && now !== check) return PlainResult.UNSENT_NOT_CONFIRMED
        return signOutNow(now.takeIf { it === check })
    }

    override suspend fun sendBeforeSignOut(check: io.silencelen.andvari.core.app.SignOutCheck): io.silencelen.andvari.core.app.SendFirstResult {
        val now = signOutCheck() ?: return io.silencelen.andvari.core.app.SendFirstResult.STALE
        if (now.origin != check.origin || now.userId != check.userId) return io.silencelen.andvari.core.app.SendFirstResult.STALE
        if (now.unsentChanges == 0) return io.silencelen.andvari.core.app.SendFirstResult.DONE
        if (!now.canSendFirst) return io.silencelen.andvari.core.app.SendFirstResult.STALE
        val v = vault ?: return io.silencelen.andvari.core.app.SendFirstResult.STALE
        // The content's own sync: it sends what waits, then reads; its line ("Synced.", or why not) is the content's.
        unlessLocked(null) { working { v.content.refresh() } }
        val after = signOutCheck() ?: return io.silencelen.andvari.core.app.SendFirstResult.STALE
        if (after.origin != check.origin || after.userId != check.userId) return io.silencelen.andvari.core.app.SendFirstResult.STALE
        return when (after.unsentChanges) {
            0 -> io.silencelen.andvari.core.app.SendFirstResult.DONE
            null -> io.silencelen.andvari.core.app.SendFirstResult.STALE
            else -> io.silencelen.andvari.core.app.SendFirstResult.NOT_ALL_SENT
        }
    }

    override fun forgetAfterUnknownDeletionCheck(): io.silencelen.andvari.core.app.ForgetUnknownDeletion? =
        if (closed) null else accountSettingsPart.forgetUnknownCheck()

    override suspend fun forgetAfterUnknownDeletion(check: io.silencelen.andvari.core.app.ForgetUnknownDeletion): PlainResult =
        if (closed) PlainResult.STALE else accountSettingsPart.forgetAfterUnknownDeletion(check)

    /**
     * The sign-out itself, once the rule above is met (also the switch to another server's invitation). [answered]: the
     * check the person confirmed, the one on show; only a check that asked about the backup file lets a stopped copy go
     * ([CopyRoad.StopEnd.afterSignOutQuestion]). A sign-out without that answer over a copy found stopped now does
     * nothing (UNSENT_NOT_CONFIRMED), and its next check asks.
     */
    internal suspend fun signOutNow(answered: io.silencelen.andvari.core.app.SignOutCheck?): PlainResult {
        if (!signOutPossible()) return PlainResult.STALE
        // A run of the policy's wipe under way is waited for: the sign-out never removes a copy the run is counting.
        if (policyWipe.lock.held) {
            policyWipe.lock.idle()
            if (!signOutPossible()) return PlainResult.STALE
            // What the run, or a write while it ran, changed is counted again now that the lock is free, with nothing
            // between this count and the removal below that lets another run in: a count that changed asks again.
            val now = signOutCheck() ?: return PlainResult.STALE
            if (now.needsConfirmation && now !== answered) return PlainResult.UNSENT_NOT_CONFIRMED
        }
        val kept = keeper.session ?: return PlainResult.STALE
        val road = answered?.takeIf { it === checkShown }?.let { CopyRoad.StopEnd.afterSignOutQuestion(it) } ?: CopyRoad.Other(CopyDeletion.SIGNED_OUT)
        // As the check reads it ([restoredStopOf]): with the account's vault open, only that vault's own stop; a vault in
        // memory beside a stopped copy at rest signs out, and that copy stays at rest (its road is not its own end).
        val open = vault?.takeIf { !it.closed && it.origin == kept.origin && it.userId == kept.userId }
        // A mark that cannot be read (null) counts as a stop here, as in the check: with no vault open, the copy's own mark;
        // beside a vault in memory, the copy's mark where it cannot be read ([unreadBesideMemory]).
        val read: Boolean? = when {
            open == null -> copyStopRead(kept.origin, kept.userId)
            open.items.stoppedAtJump -> true
            unreadBesideMemory(kept.origin, kept.userId, open) -> null
            else -> false
        }
        if (road !is CopyRoad.StopEnd && (kept.origin to kept.userId) in held() && read != false) {
            // The copy is stopped, or may be, and its question was not answered: nothing ends, and the next check asks. A
            // stop read is kept; a mark that cannot be read leaves no "not stopped" kept, so the next check reads it again.
            if (read == true) stopStaysAtRest(kept.origin, kept.userId)
            else if (stopRemembered?.let { it.origin == kept.origin && it.userId == kept.userId && !it.stopped } == true) stopRemembered = null
            checkShown = null
            publish()
            return PlainResult.UNSENT_NOT_CONFIRMED
        }
        checkShown = null
        // Kept durably before the first deletion: a stop part-way leaves the sign-out found, and the next start finishes it.
        keeper.signOutUnderWay()
        // The sign-out completes whatever the vault's close threw; that throw is thrown on at its end.
        var fault: Throwable? = null
        afterClose({ fault }) {
            working {
                dropKitButCommitted()
                endAccountFlows()
                // The person's own act: the device's copy goes (design §4.4).
                fault = endVaultCaught(kept, road)
                // Best effort: the session is forgotten on this device whatever the server answered.
                keeper.signOut()
                settleOwnEnds()
            }
            accountEmail = null
            phase = AppPhase.ENTRY
            entryPart.reset(null)
            publish()
            entryPart.refreshPublicSignup()
        }
        return PlainResult.DONE
    }

    /** The vault opens: the session is established and its kit is saved. */
    internal fun opened() {
        if (refuseHeldOperator()) return
        keeper.session?.let { instanceFlow.unlocked(it.origin) }
        // The notice of a kit a lock wiped is NOT taken by an opening (a quick unlock the app starts by itself could take it
        // unread): only the person's dismiss takes it, with its mark at rest ([dismissKitWiped]).
        // What was put off "until the next unlock" returns now.
        newKitPutOff.clear()
        phase = AppPhase.UNLOCKED
        entryPart.leave()
        openVault()
        // The opening can end the session at once (the bell's `revoked`): nothing more opens then.
        if (phase != AppPhase.UNLOCKED) return
        afterOpening()
    }

    /**
     * [opened] at an unlock (by password or quick unlock). Where the opening of the copy throws and leaves the phase
     * UNLOCKED with no vault open, the device ends locked inside as on its screen: the keys the unlock derived are dropped
     * as a lock drops them and the lock screen is published. Nothing else of the opening had started (the composition
     * failed before any part of the account opened), so nothing else needs ending. What was put off until the next unlock
     * stays taken: the next opening asks again. The record of the failed opening stays, so the sign-out's check still says
     * the copy cannot be opened, and the next unlock tries the opening again. The failure is thrown on as it was; a
     * cancellation meanwhile is thrown on in its place.
     */
    private suspend fun openedAtUnlock() {
        try {
            opened()
        } catch (failure: Throwable) {
            if (phase == AppPhase.UNLOCKED && vault?.takeIf { !it.closed } == null) {
                openedWithoutKit = false
                keeper.lock()
                phase = AppPhase.LOCKED
                publish()
                if (failure !is kotlin.coroutines.cancellation.CancellationException) kotlin.coroutines.coroutineContext.ensureActive()
            }
            throw failure
        }
    }

    /** What an opening does once its vault is composed ([opened], and the sign-out's [tryOpeningAgain]). */
    private fun afterOpening() {
        // Back from a trip away in the middle of a two-step setup: its screen opens again on the confirm step.
        twoStepPart.resume()
        publish()
        // A copy whose wipe the server's policy calls for: the one attempt, then the wipe (an ended session sends nothing).
        policyWipe.startIfOwed()
        // A counted copy whose wipe a start could not make for want of the server's answer: this opening reads again.
        policyWipe.atStart()
        // The account's device names, for "made on" lines, when a contact names its device.
        if (keeper.session?.endedByServer != true) devicesPart.readNamesIfNeeded()
        // The recovery posture, once per opening: §4.5's silent re-seal or its question, and §8.5's operator clause.
        if (keeper.session?.endedByServer != true) recoveryPart.opened()
        // Signed out by the server: the copy opens read-only, and nothing is sent.
        if (keeper.session?.endedByServer == true) return
        // A connect link the person came in through is answered now that the account is open (§6.7).
        linksPart.vaultOpened()
        // What the account's other devices decided: its state, read once per opening, in the background.
        contactsPart.opened()
        keeper.session?.let {
            refreshPolicy(it.origin)
            refreshAccountKeys(it.origin, it.userId)
        }
    }

    /**
     * Design §12.2 rule 7: a phone must not hold the operator account. The pinned card is the newest card this device
     * verified; when it names the kept session's account as `operator` (a handover made it the operator), or the
     * session itself has the operator role, a phone ends the session at once, wipes its keys, keeps nothing of the
     * account and says so ([FirstRunNotice.OPERATOR_NEEDS_COMPUTER]). It needs no signal from the server, so it covers
     * a quick unlock, which carries no role. The logout is sent afterwards, best effort, through the guard. True when
     * the session was refused.
     *
     * Until the engine's own query for it lands, the comparison is the pin's `operator` against the session's userId.
     */
    internal fun refuseHeldOperator(): Boolean {
        if (takesSetupLinks) return false
        val kept = keeper.session ?: return false
        // Only a card this device verified decides it (the pinned card, or a forked pin's last verified one): the
        // session's role is the server's word, so it puts nothing in this state. Once held, the account stays held until
        // the person removes it, whatever a later card says (the design does not say otherwise).
        if (!kept.heldAsOperator && trust.cardNamesOperator(kept.origin, kept.userId) != true) return false
        holdAsOperator(kept)
        return true
    }

    /**
     * A held account stops being used at once, its copy is kept locked and the person removes it,
     * replacing the silent sign-out and deletion: the open vault and every flow of the account stop now (no sync, no
     * queued save, no bell, no refresh), the keeper wipes the keys and the quick-unlock record and keeps no token
     * ([SessionKeeper.holdAsOperator]), nothing at all is sent (not even a logout), and nothing is deleted: the cache
     * file, the kept records and the wrapped key stay. The first screen says so ([EntryScreen.FirstRun.heldAsOperator])
     * until the person removes the account ([io.silencelen.andvari.core.app.EntryApi.removeHeldOperatorAccount]).
     */
    private fun holdAsOperator(kept: io.silencelen.andvari.core.client.session.KeptSession) {
        // What this device has not sent, counted while the vault is still open (afterwards it cannot be counted
        // without opening the vault); unknown when no vault was open, and unknown where a push is in flight now (the
        // server may have taken what it carries, so its changes cannot be called lost).
        val v = vault?.takeIf { !it.closed && it.origin == kept.origin && it.userId == kept.userId }
        if (v != null) {
            val q = if (v.pushInFlight) null else runCatching { v.queued() }.getOrNull()
            engine.state.set(HELD_UNSENT_KEY + kept.origin + "|" + kept.userId, q?.let { unsentOf(it).toString() })
        }
        // Whether this phone keeps no copy of the account, decided now, before the vault closes.
        engine.state.set(HELD_NO_COPY_KEY + kept.origin + "|" + kept.userId, if (keepsNoCopy(kept.origin, kept.userId, v)) "1" else null)
        endAccountFlows()
        // The vault closes as at a lock, its copy kept; uses recorded since the last flush are not kept (nothing more of
        // this account is written for later sending). The hold completes whatever that close threw, then throws it on.
        val fault = endVaultCaught(null)
        afterClose({ fault }) {
            keeper.holdAsOperator()
            quickShown = null
            dropKitButCommitted()
            accountEmail = null
            phase = AppPhase.ENTRY
            entryPart.reset(FirstRunNotice.OPERATOR_NEEDS_COMPUTER)
            publish()
        }
    }

    /**
     * This phone keeps no copy of [userId] at [origin] because the server's rules allow none on devices: the rules as last
     * read forbid one (with the platform's consent given, so the rule is the server's), and [open], the vault open over the
     * account, is held in memory only; with no vault open, nothing of the account may be at rest under that rule (no wipe
     * owed for a copy from before it, a policy record that can be read, and no stopped copy at rest, whose mark is read
     * without opening it). Any doubt answers false: the card then says that the copy stays.
     */
    private fun keepsNoCopy(origin: String, userId: String, open: EngineVault?): Boolean {
        if (policies.get(origin)?.offlineCacheAllowed != false || !engine.keepsAtRest()) return false
        // A wipe the rules owe, counted or not, is of a copy still at rest (a counted copy whose file's deletion failed
        // among them); a record of the wipes that cannot be read is a doubt too.
        val wipeMarked = runCatching { policyWipe.owed(origin, userId) || policyWipe.counted(origin, userId) }.getOrDefault(true)
        if (open != null) return !open.keptAtRest && !wipeMarked
        if (wipeMarked || policies.unreadable(origin)) return false
        val files = engine.cacheFiles ?: return true
        return runCatching { files.stopMarked(EngineVault.cacheName(this, origin, userId), userId) }.getOrNull() == false
    }

    /**
     * A session the server's own answer calls the operator's (its `role`: the server's word, not a card this device
     * verified), on a phone, at a sign-in or a recovery: it is ended here and its logout sent, but NOT as the person's
     * own act, so nothing of the account's data on this device is deleted because of it (before, the sign-out counted
     * as the person's own and the next start deleted the copy). A verified card is what holds an account as the
     * operator ([refuseHeldOperator]).
     */
    internal suspend fun endServerSaidOperator() {
        keeper.endNow(ownAct = false)?.invoke()
    }

    /** The account held as its server's operator on this device, as the first screen shows it; null when none is. */
    internal fun heldAsOperator(): io.silencelen.andvari.core.app.HeldOperatorAccount? {
        val kept = keeper.session?.takeIf { it.heldAsOperator } ?: return null
        val unsent = engine.state.get(HELD_UNSENT_KEY + kept.origin + "|" + kept.userId)?.toIntOrNull()
        val noCopy = engine.state.get(HELD_NO_COPY_KEY + kept.origin + "|" + kept.userId) == "1"
        // No card readable (a damaged pin): the address alone, marked as nobody's word but the address.
        val label = labelFor(kept.origin)
            ?: io.silencelen.andvari.core.app.InstanceLabel(kept.origin, kept.origin, io.silencelen.andvari.core.app.ServerKind.PRIVATE_SERVER, selfNamed = true)
        val shown = heldShown
        if (shown != null && shown.email == kept.emailNorm && sameLabel(shown.instance, label) && shown.unsentChanges == unsent && shown.keptNoCopy == noCopy) return shown
        return io.silencelen.andvari.core.app.HeldOperatorAccount(kept.emailNorm, label, unsent, noCopy).also { heldShown = it }
    }

    private var heldShown: io.silencelen.andvari.core.app.HeldOperatorAccount? = null

    /**
     * The kit on show goes, except a kit of a committed change shown in the journey with the keeper's refusal
     * ([EngineKit.notKeptOnShow]): that is the account's only kit, and what happens to another account kept here (its end
     * by its server, its sign-out, its removal) never takes it away unsaid. It stays on show above whatever the journey
     * shows next. True when it stayed.
     */
    private fun dropKitButCommitted(): Boolean {
        if (phase == AppPhase.ENTRY && kitPart.notKeptOnShow) {
            // What stood in the way here may be gone now (the other account signed out, the held one removed): the mark at
            // rest says what a start after a close would say.
            shownMark?.let { markNotKeptKit(it) }
            return true
        }
        kitPart.drop()
        return false
    }

    /** [AppSnapshot.kitWiped]: said in every phase until the person dismisses it ([dismissKitWiped]); nothing else takes it. */
    private var kitWiped: io.silencelen.andvari.core.app.KitWipedNotice? = null

    /** The mark of the kit of a committed change on show now ([markNotKeptKit]), or null. */
    private var shownMark: KitMark? = null

    /** The mark of the notice not dismissed yet ([kitWiped]), or null. */
    private var noticeMark: KitMark? = null

    /**
     * The lock's part for a kit of a committed change on show in the journey: it is wiped (its secret leaves memory), and
     * the notice that says so is set; its mark stays at rest, as the notice's, until the person dismisses it. True when
     * there was one.
     */
    private fun kitWipedAtLock(): Boolean {
        val road = kitPart.notKeptRoad() ?: return false
        val known = (shownMark ?: KitMark(road.first, road.second, null, false, origin = kitPart.notKeptOrigin())).now()
        // A kit made while the app was away and wiped before it came back was never seen: the notice says so as itself.
        val seenOrNot = if (kitPart.shownSeen) known.seen() else known.unseenNow()
        // The kept session its reason names now, for the way out under the notice ([KitWipedNotice.namedKept]).
        val mark = seenOrNot.naming(keptMark().ifEmpty { null })
        kitPart.drop()
        shownMark = null
        noticeMark = mark
        keepKitMark()
        kitWiped = io.silencelen.andvari.core.app.KitWipedNotice.of(mark.recovery, mark.email, mark.whyHere, mark.unseen, mark.namedKept)
        return true
    }

    /** [MasterPasswordPrompt.keptMark]'s current value and whose it is (`<origin>|<userId>|`); see [keptMark]. */
    private var keptMarkNow = ""
    private var keptMarkOwner = ""
    private var keptMarkTakes = -1L

    /**
     * The opaque mark of the session kept now ([MasterPasswordPrompt.keptMark]); empty when none is kept. A random mark
     * made at each take this process sees ([SessionKeeper.takes] moved, or another account or origin kept), kept at rest
     * with its owner, so that the copy loaded at a start keeps the mark it had. Read at every publish, so a take is marked
     * as soon as it is published.
     */
    internal fun keptMark(): String {
        if (!this::keeper.isInitialized) return ""
        val kept = keeper.session
        val takes = keeper.takes
        if (kept == null) {
            if (keptMarkNow.isNotEmpty()) runCatching { engine.state.set(KEPT_MARK_PREFIX + keptMarkOwner.substringBefore('|'), null) }
            keptMarkNow = ""
            keptMarkOwner = ""
            keptMarkTakes = takes
            return ""
        }
        val owner = kept.origin + "|" + kept.userId + "|"
        if (takes == keptMarkTakes && owner == keptMarkOwner && keptMarkNow.isNotEmpty()) return keptMarkNow
        // Kept under its server ([KEPT_MARK_PREFIX]), so that the server's forgetting takes it and a followed move carries
        // it; the value names the account only (`<userId>|<mark>`), never the server, so it reads the same after a move.
        // One in the form from before goes.
        runCatching { engine.state.get(KEPT_MARK_KEY) }.getOrNull()?.let { runCatching { engine.state.set(KEPT_MARK_KEY, null) } }
        val stored = runCatching { engine.state.get(KEPT_MARK_PREFIX + kept.origin) }.getOrNull()
        val mine = kept.userId + "|"
        // A copy loaded at the start (no take yet in this process): the mark it had before.
        val loaded = takes == 0L && stored != null && stored.startsWith(mine) && stored.length > mine.length
        keptMarkNow = if (loaded) stored!!.removePrefix(mine) else Bytes.toB64(crypto.randomBytes(12))
        if (keptMarkOwner.isNotEmpty() && keptMarkOwner.substringBefore('|') != kept.origin) {
            runCatching { engine.state.set(KEPT_MARK_PREFIX + keptMarkOwner.substringBefore('|'), null) }
        }
        keptMarkOwner = owner
        keptMarkTakes = takes
        if (!loaded) runCatching { engine.state.set(KEPT_MARK_PREFIX + kept.origin, mine + keptMarkNow) }
        return keptMarkNow
    }

    /**
     * The kept session went from [from] to [to] with a followed move: the marks in memory follow it (the records at rest
     * are carried by the move), so that a kit's notice still names the session kept and its way out stays, and the next
     * write of a mark is under [to], with nothing left under [from].
     */
    internal fun kitMarksMoved(from: String, to: String) {
        if (from == to) return
        fun moved(m: KitMark?): KitMark? =
            if (m?.origin != from) m else KitMark(m.recovery, m.email, m.whyHere, m.whileAnotherKept, m.unseen, m.namedKept, to)
        shownMark = moved(shownMark)
        noticeMark = moved(noticeMark)
        if (keptMarkOwner.startsWith("$from|")) {
            keptMarkOwner = to + keptMarkOwner.removePrefix(from)
            keptMarkTakes = if (this::keeper.isInitialized) keeper.takes else keptMarkTakes
            runCatching { engine.state.set(KEPT_MARK_PREFIX + from, null) }
            if (keptMarkNow.isNotEmpty()) runCatching { engine.state.set(KEPT_MARK_PREFIX + to, keptMarkOwner.removePrefix("$to|") + keptMarkNow) }
        }
        // Written under [to]; [kitMarkOrigin] still names [from], so whatever stands there goes.
        if ((shownMark ?: noticeMark)?.origin == to) keepKitMark()
    }

    /**
     * What is kept at rest of a kit of a committed change shown with the keeper's refusal: only that one was on show for
     * [email] ([recovery]: after a recovery; else after a registration), and [whyHere], the refusal's own line, while it
     * stands; never anything of the kit. [whileAnotherKept]: what stands in the way here is another account kept here (or
     * its server's operator account held), and goes once none is kept; any other reason (the account's identity, its keys)
     * stands on this device.
     */
    internal class KitMark(
        val recovery: Boolean, val email: String, val whyHere: io.silencelen.andvari.core.app.CopyKey?, val whileAnotherKept: Boolean,
        /** The kit was made while the app was away and has not been on show since ([away]). */
        val unseen: Boolean = false,
        /** The [keptMark] of the session kept when the mark was made ([KitWipedNotice.namedKept]); kept at rest beside it. */
        val namedKept: String? = null,
        /** The server of the kit's account: the mark is kept under it, so that the server's forgetting takes it. Null: not known (a mark from before). */
        val origin: String? = null,
    ) {
        fun text(): String = (if (unseen) UNSEEN else "") + (if (recovery) "recovery|" else "registration|") + (whyHere?.let { "${it.name}|" } ?: "") + email

        fun seen(): KitMark = if (!unseen) this else KitMark(recovery, email, whyHere, whileAnotherKept, false, namedKept, origin)

        fun unseenNow(): KitMark = if (unseen) this else KitMark(recovery, email, whyHere, whileAnotherKept, true, namedKept, origin)

        fun naming(kept: String?): KitMark = KitMark(recovery, email, whyHere, whileAnotherKept, unseen, kept, origin)

        companion object {
            /** The prefix of a mark whose kit was never seen; a mark written before it reads as seen, as it was said then. */
            private const val UNSEEN = "unseen:"

            fun parse(stored: String, namedKept: String? = null, origin: String? = null): KitMark {
                val unseen = stored.startsWith(UNSEEN)
                val text = stored.removePrefix(UNSEEN)
                val road = text.substringBefore('|')
                val rest = text.substringAfter('|')
                val why = io.silencelen.andvari.core.app.CopyKey.entries.firstOrNull { it.name == rest.substringBefore('|') }?.takeIf { '|' in rest }
                return KitMark(road == "recovery", if (why != null) rest.substringAfter('|') else rest, why, false, unseen, namedKept, origin)
            }
        }
    }

    /** [this], with [KitMark.whyHere] dropped where what stood in the way here is gone now. */
    private fun KitMark.now(): KitMark =
        if (whyHere != null && whileAnotherKept && keeper.session == null) KitMark(recovery, email, null, false, unseen, origin = origin) else this

    /**
     * The mark at rest that a kit of a committed change is on show ([mark]), or that none is any more (null: it was
     * confirmed): a start after the app was closed with it on show says that it is gone. A notice not yet dismissed keeps
     * its own mark meanwhile.
     */
    internal fun markNotKeptKit(mark: KitMark?) {
        // A kit on show that was published only while the app was away is marked unseen, so that a close says so too.
        // It names the session kept now, which a start after a close then names too.
        shownMark = mark?.now()?.let { if (!kitPart.shownSeen) it.unseenNow() else it }?.naming(keptMark().ifEmpty { null })
        keepKitMark()
    }

    /** The origin the kit marks were last written under (one mark stands at a time). */
    private var kitMarkOrigin: String? = null

    /**
     * The mark at rest, under its server ([KIT_ON_SHOW_PREFIX]): the one on show, else the notice's. A mark written under
     * another server before, or in the form from before the marks named their server, goes.
     */
    private fun keepKitMark() {
        val mark = shownMark ?: noticeMark
        val st = engine.state
        val origin = mark?.origin
        kitMarkOrigin?.takeIf { it != origin }?.let { old ->
            runCatching { st.set(KIT_ON_SHOW_PREFIX + old, null) }
            runCatching { st.set(KIT_NAMED_KEPT_PREFIX + old, null) }
        }
        runCatching { st.set(KIT_ON_SHOW_KEY, null) }
        runCatching { st.set(KIT_NAMED_KEPT_KEY, null) }
        if (mark != null && origin != null) {
            runCatching { st.set(KIT_ON_SHOW_PREFIX + origin, mark.text()) }
            runCatching { st.set(KIT_NAMED_KEPT_PREFIX + origin, mark.namedKept) }
        }
        kitMarkOrigin = origin
    }

    /**
     * At a start: a mark left by a kit of a committed change that was on show when the app was closed, or by a notice not
     * dismissed, as the notice. The mark stays until the dismiss. A mark in the form from before the marks named their
     * server is read as of no known server: any server's forgetting takes it.
     */
    private fun kitWipedAtStart() {
        val st = engine.state
        val keyed = runCatching { st.keys() }.getOrNull().orEmpty().firstOrNull { it.startsWith(KIT_ON_SHOW_PREFIX) }
        val origin = keyed?.removePrefix(KIT_ON_SHOW_PREFIX)
        val text = keyed?.let { runCatching { st.get(it) }.getOrNull() } ?: runCatching { st.get(KIT_ON_SHOW_KEY) }.getOrNull() ?: return
        val named = runCatching { st.get(if (origin != null) KIT_NAMED_KEPT_PREFIX + origin else KIT_NAMED_KEPT_KEY) }.getOrNull()
        val mark = KitMark.parse(text, named, origin)
        noticeMark = mark
        kitMarkOrigin = origin
        kitWiped = io.silencelen.andvari.core.app.KitWipedNotice.of(mark.recovery, mark.email, mark.whyHere, mark.unseen, mark.namedKept)
    }

    /**
     * [origin] is forgotten on this device ("Forget this server", a confirmed deletion there): a kit's notice or mark of an
     * account there goes with it, at rest and in memory, and so does one of no known server. The engine's wipe of the
     * origin takes the records at rest too; this takes what the layer holds in memory.
     */
    internal fun kitMarksForgotten(origin: String, emailNorm: String? = null) {
        // [emailNorm]: only the account of that address goes (a confirmed deletion while another account is held there).
        fun goes(m: KitMark) = (m.origin == null || m.origin == origin) &&
            (emailNorm == null || io.silencelen.andvari.core.trust.TrustGrammar.emailNorm(m.email) == emailNorm)
        val shown = shownMark
        if (shown != null && goes(shown)) shownMark = null
        val notice = noticeMark
        if (notice != null && goes(notice)) {
            noticeMark = null
            kitWiped = null
        }
        keepKitMark()
        if (emailNorm != null) return
        runCatching { engine.state.set(KEPT_MARK_PREFIX + origin, null) }
        if (keptMarkOwner.startsWith("$origin|")) {
            keptMarkNow = ""
            keptMarkOwner = ""
        }
    }

    // ---- "Forget the earlier account on this device" ----

    /**
     * The offer of the forgetting for [email] at [origin], on the screen [on]; null where none is made: the address is not
     * one, this device ties no account to it there (the refusal was not about an earlier account), or the account it ties
     * to it is one this device keeps open, under another address, at another origin (a followed move) or as its server's
     * operator. What the forgetting removes that was never sent is counted as [unsentForForgetting] counts it: the account's
     * signed changes to shared vaults waiting here, with or without a copy (no copy held: those alone), and a copy held here
     * and not open: this device cannot tell.
     *
     * The binding is the keeper's own answer ([SessionKeeper.addressBinding], facts only): the offer is made only where
     * the account stands as the keeper's forgetting would remove it (not kept here, or kept here locked).
     */
    internal fun earlierOffer(origin: String, email: String, on: Any, confirming: Boolean, served: String): io.silencelen.andvari.core.app.EarlierAccountKnown? {
        val norm = io.silencelen.andvari.core.trust.TrustGrammar.emailNorm(email) ?: return null
        // A session record the secure store cannot read now may be that account's: no offer, as where the kept session is.
        if (keeper.sessionRecordUnreadable()) return null
        val binding = keeper.addressBinding(origin, norm) ?: return null
        if (binding.here != io.silencelen.andvari.core.client.session.BoundAccountHere.NOT_KEPT &&
            binding.here != io.silencelen.andvari.core.client.session.BoundAccountHere.KEPT_LOCKED
        ) return null
        val bound = binding.userId.takeIf { it.isNotEmpty() } ?: return null
        // Only for ANOTHER account than the one the server served: the same account under another
        // key is the identity fault, and nothing is forgotten for it.
        if (bound == served) return null
        val kept = keeper.session
        val copy = kept != null && kept.userId == bound
        if (copy && (kept!!.origin != origin || kept.emailNorm != norm || kept.heldAsOperator || keeper.established != null)) return null
        // A copy of that account this device holds at this server (or at a former address of it) goes with the forgetting
        // ([dropForgotten]) whether or not the keeper still reads it as its session (a session record that could not be
        // read, a secure store the platform lost): the confirmation says so, and what it holds that was not sent cannot be
        // told. A copy held at another server this device knows stays, and is not named.
        val heldCopy = held().any { it.second == bound && heldAtOriginOnly(origin, it.first) }
        // The forgetting also removes that account's signed changes to shared vaults that were never sent (a sign-out keeps
        // them), kept by its id: where the sweep at its end no longer knows the account ([knownAfterItsEnd]). They are counted
        // as the forgetting after a deletion of unknown outcome counts them, by the same records; where a copy is held here
        // and not open, nothing can be told.
        val unsent: Int? = if (heldCopy) null else unsentUnderTie(origin, bound, knownAfterItsEnd(bound, origin, norm))
        val label = labelFor(origin)
            ?: io.silencelen.andvari.core.app.InstanceLabel(origin, origin, io.silencelen.andvari.core.app.ServerKind.PRIVATE_SERVER, selfNamed = true)
        // A copy it holds there stopped at a jump of the server's change counter: the forgetting is that stop's own end, and
        // the confirmation says that the copy goes with the saves the server may no longer have.
        // A mark that cannot be read may be a stop's: the confirmation says so, as it does over a stop.
        val stopped = held().any { it.second == bound && heldAtOriginOnly(origin, it.first) && (copyStopRead(it.first, bound) ?: true) }
        return io.silencelen.andvari.core.app.EarlierAccountKnown(email.trim(), label, copy || heldCopy, unsent, confirming, origin, norm, bound, on, served, stopped)
    }

    /**
     * The person's second confirmation of the forgetting for [emailNorm] at [origin]: the keeper's call, which sends nothing,
     * and after "forgotten" everything this layer holds of that account goes, whatever the keeper reported about a copy
     * ([dropForgotten]). [email] is kept for the one notice at the next take under the address. [earlierUserId]: the account
     * the confirmation named; the keeper forgets that one or none ([SessionKeeper.forgetEarlierAccount]).
     */
    internal suspend fun forgetEarlier(
        origin: String, emailNorm: String, email: String, earlierUserId: String,
        road: CopyRoad = forgottenAccountRoad(),
    ): io.silencelen.andvari.core.client.session.ForgetEarlier = working {
        // A session record the secure store holds and cannot read now may be that very account's: nothing is forgotten, and
        // no mark is written or taken (as where the kept session names the account).
        if (keeper.sessionRecordUnreadable()) return@working io.silencelen.andvari.core.client.session.ForgetEarlier.OpenForThatAccount
        // A forgetting begun before and not finished (the keeper forgot, the deletion stopped part-way): finished now, and
        // answered as what it is. Never "nothing to forget": the keeper's record of the address is already gone.
        forgettingMarks().firstOrNull { it.origin == origin && it.emailNorm == emailNorm }?.let { m ->
            if (boundUser(origin, emailNorm) != m.userId && keeper.session?.userId != m.userId) {
                val tied = m.tied ?: keptElsewhere(m.userId, origin, emailNorm)
                keeper.finishForgetting(origin, m.userId, knownElsewhere = tied)
                // The person's confirmation is of [earlierUserId]: its copy goes by that end, another's as a record's.
                dropForgotten(origin, emailNorm, m.userId, m.at, tied = tied, road = if (m.userId == earlierUserId) road else forgottenAccountRoad())
                setForgettingMarks(forgettingMarks().filterNot { it.origin == origin && it.emailNorm == emailNorm })
                if (m.userId == earlierUserId) {
                    remembering["$origin|$emailNorm"] = email
                    sweepAccounts()
                    return@working io.silencelen.andvari.core.client.session.ForgetEarlier.Forgotten(m.userId, copyRemoved = false)
                }
                // The confirmation named another account, taken under the address since the cut: the earlier forgetting is
                // finished without a word, and the account the person confirmed is forgotten below.
            }
        }
        // A lasting mark before the keeper's call, taken away only once the deletion is complete ([settleForgettings] at a
        // start, or the next tap, finishes one left standing).
        val bound = boundUser(origin, emailNorm)
        // Only what that server held, there and at its former addresses: a copy of the same account id at another server
        // this device knows is that server's ([heldAtOriginOnly]).
        val at = (held().filter { it.second == bound && heldAtOriginOnly(origin, it.first) }.map { it.first } + origin).distinct()
        // The tie is read before the keeper removes the address's record here, which a tie can run through; with it, whether
        // the sweep's own rule knows the account apart from what this forgetting removes ([keptElsewhere]).
        val tied = bound != null && keptElsewhere(bound, origin, emailNorm)
        val others = forgettingMarks().filterNot { it.origin == origin && it.emailNorm == emailNorm }
        // The mark keeps that reading: a finish after a cut reads the tie again only for a mark an earlier build wrote.
        if (bound != null) setForgettingMarks(others + ForgettingMark(origin, emailNorm, bound, at, tied))
        val r = keeper.forgetEarlierAccount(origin, emailNorm, earlierUserId, knownElsewhere = tied)
        if (r is io.silencelen.andvari.core.client.session.ForgetEarlier.Forgotten) {
            val tiedForgotten = if (r.forgottenUserId == bound) tied else keptElsewhere(r.forgottenUserId, origin, emailNorm)
            if (r.forgottenUserId != bound) setForgettingMarks(others + ForgettingMark(origin, emailNorm, r.forgottenUserId, at, tiedForgotten))
            dropForgotten(origin, emailNorm, r.forgottenUserId, at, tied = tiedForgotten, road = if (r.forgottenUserId == earlierUserId) road else forgottenAccountRoad())
            remembering["$origin|$emailNorm"] = email
        }
        // Forgotten and deleted, or nothing forgotten: the mark goes.
        setForgettingMarks(forgettingMarks().filterNot { it.origin == origin && it.emailNorm == emailNorm })
        if (r is io.silencelen.andvari.core.client.session.ForgetEarlier.Forgotten) sweepAccounts()
        r
    }

    /** The user id the keeper ties to [emailNorm] at [origin] ([earlierOffer]'s read of the keeper's record); null for none. */
    private fun boundUser(origin: String, emailNorm: String): String? =
        keeper.addressBinding(origin, emailNorm)?.userId?.takeIf { it.isNotEmpty() }

    /**
     * A forgetting begun: the address at [origin], the account [userId] the keeper ties to it, the origins it was held at,
     * and whether something at another server tied the account ([tied], read before anything was removed; null for a mark
     * an earlier build wrote without it). Written as `[origin, address, userId, "tie:yes"|"tie:no", held origins…]`: an
     * origin never starts with `tie:`.
     */
    internal class ForgettingMark(val origin: String, val emailNorm: String, val userId: String, val at: List<String>, val tied: Boolean?)

    /**
     * The forgettings begun and not finished ([FORGETTING_KEY]): the entries that read ([forgettingEntries]); a text that is
     * not the marks' form is read as none.
     */
    private fun forgettingMarks(): List<ForgettingMark> =
        engine.state.get(FORGETTING_KEY)?.let { forgettingEntries(it) }.orEmpty().filterNotNull()

    private fun setForgettingMarks(marks: List<ForgettingMark>) {
        engine.state.set(FORGETTING_KEY, marks.takeIf { it.isNotEmpty() }?.let { m ->
            kotlinx.serialization.json.JsonArray(m.map { k ->
                val tie = k.tied?.let { listOf(TIE_MARK + if (it) "yes" else "no") }.orEmpty()
                kotlinx.serialization.json.JsonArray((listOf(k.origin, k.emailNorm, k.userId) + tie + k.at).map { kotlinx.serialization.json.JsonPrimitive(it) })
            }).toString()
        })
    }

    /**
     * At a start, before anything is shown: a forgetting the app stopped in (between the keeper's call and the end of the
     * deletion, or a store that failed part-way) is finished. Where the keeper still ties the address to that account, or
     * keeps it, the keeper did not forget it: nothing is deleted, and the mark goes.
     */
    private fun settleForgettings() {
        // A record whose text is not the marks' form, or that holds an entry that is not one, names no forgetting this
        // device can finish, and would hold the sweep back for good: it is written again from the entries that read.
        val text = engine.state.get(FORGETTING_KEY)
        if (text != null && forgettingEntries(text)?.none { it == null } != true) setForgettingMarks(forgettingMarks())
        // While the secure store holds a session record it cannot read now, that record may be the account of a mark:
        // nothing is finished, and the marks stay (the sweep reads them as in flight).
        if (keeper.sessionRecordUnreadable()) return
        val marks = forgettingMarks()
        if (marks.isEmpty()) return
        for (m in marks) {
            if (boundUser(m.origin, m.emailNorm) != m.userId && keeper.session?.userId != m.userId) {
                // A cut after the address's record went can leave the keeper's identity record of that account: it goes now.
                val tied = m.tied ?: keptElsewhere(m.userId, m.origin, m.emailNorm)
                keeper.finishForgetting(m.origin, m.userId, knownElsewhere = tied)
                dropForgotten(m.origin, m.emailNorm, m.userId, m.at, tied = tied)
            }
            setForgettingMarks(forgettingMarks().filterNot { it.origin == m.origin && it.emailNorm == m.emailNorm })
        }
    }

    /**
     * After a forgetting, nothing of [userId] is left on this device for a server that later serves the same user id to find:
     * its cache files and the content's kept records at every address it was held at (as at a sign-out), and the records kept
     * by user id that the keeper leaves to this layer (the account's state copy and marks, its vault logs, its recovery mirror
     * and escrow mark, the item engine's records), the name it went by, the count kept for an operator's account, the
     * deletion's unknown outcome; all without condition. The identity record and the address's record are the keeper's.
     * Also every record kept per origin under the account's user id (`<prefix><origin>|<userId>` or `…|<userId>|…`) at
     * each of those origins, for every registered per-origin prefix ([PinStore.originKeyed]) that [FORGOTTEN_PER_ORIGIN]
     * does not name as keyed by the origin alone or by an address: the contacts it confirmed and its one-tap mark, its
     * link and code records, a link bundle's vault checkpoints, its quick-unlock offer, its recovery requests. [at0]: the
     * origins it was held at when the forgetting began (a deletion finished later no longer finds them in the held list).
     * Run again over what is left, it deletes the rest: a deletion stopped part-way is finished by running it again.
     *
     * Both a forgetting of an earlier account and a deletion that [origin] confirmed ([deletion], [dropDeletedAccountOnly])
     * are that server's word alone, and read one tie. What is kept for the account at another server this device still
     * knows stays (its copy with whatever waits in it unsent, its held entry, its name, its per-server records:
     * [heldAtOriginOnly]), and what is kept by the account's id alone goes only where nothing at another server ties the
     * account ([tied], as read before anything of the account was removed: [PinStore.tiedElsewhere]; a store that cannot
     * list its keys counts as a tie). Where nothing ties it elsewhere, nothing of it is left. A deletion's copies went
     * already, each once with its own reason.
     */
    private fun dropForgotten(
        origin: String, emailNorm: String, userId: String, at0: List<String>, deletion: Boolean = false, tied: Boolean,
        road: CopyRoad = forgottenAccountRoad(),
    ) {
        val at = ((at0 + held().filter { it.second == userId }.map { it.first }).filter { heldAtOriginOnly(origin, it) } + origin).distinct()
        val byIdToo = !tied
        if (lastKept?.userId == userId) lastKept = null
        checkShown = null
        // The held list lets go first: a copy whose deletion is refused (a stopped copy, on a road that is not one of its
        // stop's own ends: [road], the person's confirmed forgetting, is one) is held again by the deletion itself
        // ([dropDataLocked]). A deletion's copies went already, each by the deletion's own end.
        setHeld(held().filter { it.second != userId || it.first !in at })
        if (!deletion) for (o in at) dropData(o, userId, road)
        val st = engine.state
        // The mark that a kit for the address was shown here and never confirmed: that kit was the earlier account's.
        st.set(EngineKit.shownKey(origin, emailNorm), null)
        for (o in at) {
            st.set(HELD_UNSENT_KEY + o + "|" + userId, null)
            // A Settings kit's waiting check of the account, where one is kept (no write where there is none).
            if (st.get(EngineKit.heldKey(o, userId)) != null) st.set(EngineKit.heldKey(o, userId), null)
            st.set(HELD_NO_COPY_KEY + o + "|" + userId, null)
            st.set("$NAME_KEY$o|$userId", null)
            accountSettingsPart.setDeletionOutcomeUnknown(o, userId, false)
        }
        // The vault-log engine's own records of the account, by its own call (held changes, memories, findings, verified
        // states). False: a store that cannot list its keys kept some; they go with "Forget this server".
        if (byIdToo) io.silencelen.andvari.core.client.log.StoredVaultLogs.forgetAccount(st, userId)
        // A prefix a host registered that this list does not name is treated as the account's: a record under it whose
        // second part is this user id is the account's own.
        val perOrigin = PinStore.originKeyed().filter { FORGOTTEN_PER_ORIGIN[it] != false }
        val listed = runCatching { st.keys() }.getOrNull()
        if (listed != null) {
            for (k in listed) {
                val byId = byIdToo && FORGOTTEN_KEYED.any { p -> k == p + userId || k.startsWith("$p$userId|") }
                if (byId || perOrigin.any { p -> at.any { o -> k == "$p$o|$userId" || k.startsWith("$p$o|$userId|") } }) st.set(k, null)
            }
        } else {
            // A store that cannot list its keys: the records whose names are known in full.
            if (byIdToo) for (k in listOf("ovh.acct|$userId|sealed", "ovh.acct|$userId|hw", "ovh.acct|$userId|cas", "ovh.acct|$userId|seen",
                    "ovh.acct|$userId|checkpoint", "ovh.rmirror|$userId", "ovh.escrowfp|$userId", "ovh.items|$userId|lost")) st.set(k, null)
            for (p in perOrigin) for (o in at) st.set("$p$o|$userId", null)
        }
        // A copy the keeper removed was noted as the person's own end: settled now.
        settleOwnEnds()
    }

    /** After a forgetting, by "origin|address": the address as typed, for the one notice at the next take there. */
    private val remembering = RememberedMarks()

    /**
     * The marks of [remembering], kept at rest ([REMEMBERED_PREFIX]`<origin>|<address>`, the address as typed) with the
     * server's records: they go with the server's forgetting and with a deletion of the account under that address, and
     * are carried when the server's address moves. A mark stays until the person dismisses its notice.
     */
    private inner class RememberedMarks {
        operator fun set(originAndAddress: String, email: String) {
            runCatching { engine.state.set(REMEMBERED_PREFIX + originAndAddress, email) }
        }

        operator fun get(originAndAddress: String): String? = runCatching { engine.state.get(REMEMBERED_PREFIX + originAndAddress) }.getOrNull()

        fun remove(originAndAddress: String) {
            runCatching { engine.state.set(REMEMBERED_PREFIX + originAndAddress, null) }
        }
    }

    private var rememberedShown: io.silencelen.andvari.core.app.NewAccountRememberedNotice? = null

    /** The mark [rememberedShown] was raised from (`<origin>|<address>`). */
    private var rememberedFrom: String? = null

    /**
     * [io.silencelen.andvari.core.app.AppSnapshot.rememberedNewAccount]: raised once the keeper keeps a session under a
     * forgotten address, and raised again from its mark at rest (after a restart) while that session is kept, until the
     * person dismisses it.
     */
    private fun rememberedNotice(): io.silencelen.andvari.core.app.NewAccountRememberedNotice? {
        if (this::keeper.isInitialized) {
            val s = keeper.session
            val at = s?.let { "${it.origin}|${it.emailNorm}" }
            val email = at?.let { remembering[it] }
            if (at != null && email != null && (rememberedFrom != at || rememberedShown?.email != email)) {
                rememberedShown = io.silencelen.andvari.core.app.NewAccountRememberedNotice(email)
                rememberedFrom = at
            }
        }
        // A notice whose mark went (its server forgotten, its account deleted) goes with it.
        if (rememberedFrom?.let { remembering[it] } == null) {
            rememberedShown = null
            rememberedFrom = null
        }
        return rememberedShown
    }

    override fun dismissNewAccountRemembered(notice: io.silencelen.andvari.core.app.NewAccountRememberedNotice) {
        if (rememberedShown !== notice) return
        rememberedFrom?.let { remembering.remove(it) }
        rememberedShown = null
        rememberedFrom = null
        publish()
    }

    override fun dismissKitWiped(notice: io.silencelen.andvari.core.app.KitWipedNotice) {
        if (kitWiped !== notice) return
        kitWiped = null
        noticeMark = null
        keepKitMark()
        publish()
    }

    /**
     * The person removes the account held as the operator ([holdAsOperator]), after the app's confirmation that showed
     * [io.silencelen.andvari.core.app.HeldOperatorAccount.removeLine]: this device's copy of it goes (the cache file, the
     * kept records, the wrapped key), as at a sign-out, and nothing is sent. STALE for an [account] no longer on show.
     * A copy stopped at a jump of the server's change counter (or whose mark cannot be read, so may be stopped) goes too,
     * by a stop's own end ([CopyRoad.StopEnd.removingTheHeldAccount]): the confirmation said that the copy is deleted.
     * Where the copy stays at rest (its file could not be deleted), FAILED: the account stays held, its card on show
     * unchanged, the copy held with what is known of its stop, and the removal can be tried again; what goes outside the
     * file at a deletion (the kept records) has gone, as at a sign-out whose file could not be deleted. A deletion that
     * waits behind the policy's run is made when the run lets go, and the removal answers DONE.
     */
    internal fun removeHeldOperatorAccount(account: io.silencelen.andvari.core.app.HeldOperatorAccount): PlainResult {
        val kept = keeper.session?.takeIf { it.heldAsOperator } ?: return PlainResult.STALE
        if (heldAsOperator() !== account) return PlainResult.STALE
        val (o, u) = kept.origin to kept.userId
        val stopped = copyStopRead(o, u)
        val road = if (stopped != false) CopyRoad.StopEnd.removingTheHeldAccount(account) else CopyRoad.Other(CopyDeletion.SIGNED_OUT)
        // The copy goes first, while the account is still held: a copy that stays leaves the account as it was.
        if (dropHeld(o, u, road) == false) {
            noteHeld(o, u)
            if (stopped == true) stopStaysAtRest(o, u)
            publish()
            return PlainResult.FAILED
        }
        if (!keeper.removeHeldOperator()) return PlainResult.STALE
        engine.state.set(HELD_UNSENT_KEY + kept.origin + "|" + kept.userId, null)
        engine.state.set(HELD_NO_COPY_KEY + kept.origin + "|" + kept.userId, null)
        settleOwnEnds()
        heldShown = null
        phase = AppPhase.ENTRY
        entryPart.reset(null)
        publish()
        entryPart.refreshPublicSignup()
        return PlainResult.DONE
    }

    /**
     * The server ended the session (a refused refresh, a revoked session, the bell's `revoked`; design §4.4, "A session
     * the server ends does not delete the device's copy"): the account stays on this device as signed out by the server
     * ([LockedScreen.signedOutByServer]). Its keys are wiped and the vault closes as at a lock; the copy stays, opens
     * read-only with the master password, and is adopted again when the person signs in to the same account here.
     * Where the copy is in memory only (nothing may be kept at rest), what waits in it to be sent is kept as a lock keeps
     * it ([waitingAcrossLock]), for the same account only. That includes a save, a delete or an import on its way when the
     * end comes: the end closes the content first, so its answer is "not done" with no line, and nobody is told it was
     * not saved; it is kept, as a copy at rest keeps it, and its own mutation id makes a second sending of it a replay.
     * A write that counts only once the server took it (a passkey that must reach the server) is the exception: it is
     * never in the queue, at rest or in memory (ItemEngine.sendFirst).
     * A read-only opening of the copy holds what was kept and its lock keeps it again, the sign-in of that account takes
     * it into its opening, whose first sync sends it, and a sign-out of that account, the forgetting of its server or of
     * the account, or the app's close drops it. Another account cannot sign in here meanwhile.
     */
    private fun sessionEnded(reason: SessionEndReason) {
        // Off the main thread the whole end is made again on main, from its start.
        if (!onMainOrSaid("sessionEnded")) return onMainAgain { sessionEnded(reason) }
        val keepKit = dropKitButCommitted()
        endAccountFlows()
        val kept = keeper.session
        if (kept != null && kept.endedByServer) {
            // The copy stays: what it says of a stop outlives its vault, for the sign-out's question.
            rememberStopAtClose()
            keepWaitingAtLock()
            // The end completes whatever the vault's close threw, then throws it on.
            val fault = endVaultCaught(null)
            afterClose({ fault }) {
                if (keepKit) {
                    // The kit of a committed change stays on show; after it, the first screen offers the account its
                    // server signed out ([AppSnapshot.keptSignedOut]).
                    publish()
                } else {
                    entryPart.drop()
                    phase = AppPhase.LOCKED
                    publish()
                }
            }
            return
        }
        val fault = endVaultCaught(lastKept.takeIf { keeper.session == null }, CopyDeletion.forSessionEnd(reason)?.let { CopyRoad.Other(it) })
        afterClose({ fault }) {
            accountEmail = null
            phase = AppPhase.ENTRY
            entryPart.reset(if (reason == SessionEndReason.REFRESH_REFUSED) FirstRunNotice.SIGNED_OUT_BY_SERVER else null)
            publish()
        }
    }

    /**
     * Signed out by the server, on its lock screen: the person signs in again. The journey opens at the first screen with
     * its notice; a sign-in to the same account at this server takes the copy back and sends what waited. Another
     * account is refused until this one is signed out (its copy is only deleted by the person: [signOut]).
     */
    override fun signInAgain(screen: LockedScreen) {
        val kept = keeper.session
        if (phase != AppPhase.LOCKED || snapshot.locked !== screen || kept?.endedByServer != true) return
        phase = AppPhase.ENTRY
        // A deletion whose outcome is unknown is said on the first screen too (l2b-20 item 1 b): the server's end of the
        // session is the likely sign that it landed, and only the next answer for the account settles it.
        val unknown = if (!accountSettingsPart.deletionOutcomeUnknown(kept.origin, kept.userId)) null else labelFor(kept.origin)?.let {
            io.silencelen.andvari.core.app.DeletionOutcomeUnknownNotice(accountEmail ?: kept.emailNorm, it)
        }
        // An end this device made because it could not confirm the session is said as itself, never as the server's.
        if (kept.endedUnconfirmed) entryPart.reset(null, unknown = unknown, notConfirmed = true)
        else entryPart.reset(FirstRunNotice.SIGNED_OUT_BY_SERVER, unknown = unknown)
        publish()
        entryPart.refreshPublicSignup()
    }

    /**
     * The session's server was forgotten, or its account deleted: the session goes, and the journey starts again. [road]:
     * the stop's own end the person confirmed ([CopyRoad.StopEnd.afterForgetQuestion], [CopyRoad.StopEnd.afterConfirmedDeletion]);
     * on any other road a stopped copy stays ([deleteCopyAtRest]).
     */
    internal fun sessionGone(
        why: CopyDeletion = CopyDeletion.FORGOT_SERVER, deleted: io.silencelen.andvari.core.app.AccountDeletedNotice? = null,
        road: CopyRoad = CopyRoad.Other(why),
    ) {
        sessionGoneCaught(why, deleted, road)?.let { throw it }
    }

    /** [sessionGone], every step of it, answering what the vault's close threw (null: nothing) instead of throwing it. */
    internal fun sessionGoneCaught(
        why: CopyDeletion = CopyDeletion.FORGOT_SERVER, deleted: io.silencelen.andvari.core.app.AccountDeletedNotice? = null,
        road: CopyRoad = CopyRoad.Other(why),
    ): Throwable? {
        // Off the main thread the whole end is made again on main, from its start; what its close throws there is
        // contained by the engine's scope, as a fault of work started there.
        if (!onMainOrSaid("sessionGone")) {
            onMainAgain { sessionGoneCaught(why, deleted, road)?.let { throw it } }
            return null
        }
        dropKitButCommitted()
        endAccountFlows()
        // The end completes whatever the vault's close threw; the caller throws it on.
        val fault = endVaultCaught(lastKept.takeIf { keeper.session == null }, road)
        try {
            settleOwnEnds()
            accountEmail = null
            phase = AppPhase.ENTRY
            entryPart.reset(null, deleted)
            publish()
        } catch (t: Throwable) {
            if (fault == null) throw t
            joinFaults(fault, t)
        }
        return fault
    }

    // ---- the instance ----

    /** The pinned card as [InstanceLabel]: its name and origin; self-named when only the server vouches for the name. */
    internal fun label(pin: CardPin): InstanceLabel = InstanceLabel(
        pin.name, pin.origin, kindOf(pin.kind), selfNamed = pin.root == PinRoot.TRUST_GATE || pin.root == PinRoot.ENROL,
    )

    internal fun labelFor(origin: String): InstanceLabel? = when (val s = trust.pinState(origin)) {
        is PinState.Pinned -> label(s.pin)
        is PinState.Forked -> label(s.pin)
        PinState.Damaged -> InstanceLabel("", origin, ServerKind.PRIVATE_SERVER, selfNamed = true)
        PinState.None -> null
    }

    internal fun sameLabel(a: InstanceLabel?, b: InstanceLabel): Boolean =
        a != null && a.name == b.name && a.origin == b.origin && a.kind == b.kind && a.selfNamed == b.selfNamed

    internal fun kindOf(kind: String): ServerKind = if (kind == "public") ServerKind.PUBLIC_SERVER else ServerKind.PRIVATE_SERVER

    /**
     * The operator key's short form, as the Trust Gate and the browser extension show it: the engine's own
     * ([CardTrust.operatorShortFp], over the key's X25519 image, design §4.1). Empty when the key has none.
     */
    internal fun operatorKeyShort(signKeyB64: String): String = trust.operatorShortFp(signKeyB64).orEmpty()

    /**
     * What a Trust Gate shows. "Switch to a different server?" when this device already uses another one: it holds a
     * session or a pin for another origin (§12.3 "when one is set"), which is a fact of its stores, not of where the
     * journey happens to be.
     */
    internal fun gatePrompt(gate: FirstPin.NeedsTrustGate, kitChanged: Boolean, typedKit: Boolean): TrustGatePrompt = TrustGatePrompt(
        wording = gate.wording,
        origin = gate.origin,
        name = gate.name,
        operatorKeyShort = gate.operatorShortFp,
        switching = keeper.session?.let { it.origin != gate.origin } == true || trust.gatePins().any { it.origin != gate.origin },
        punycodeCaution = gate.origin.contains("xn--"),
        httpCaution = gate.origin.startsWith("http://"),
        kitIdentityChanged = kitChanged,
        typedKit = typedKit,
        claimedKind = null,
    )

    // ---- the account ----

    /** [AccountSnapshot.sessionNotConfirmed]: the copy [open] is open after its session ended here, unconfirmed in time. */
    private fun copyNotConfirmed(open: io.silencelen.andvari.core.client.onboard.EstablishedSession): Boolean =
        keeper.session?.let { it.origin == open.origin && it.userId == open.userId && it.endedByServer && it.endedUnconfirmed } == true

    private fun accountSnapshot(): AccountSnapshot? {
        val open = keeper.established ?: return null
        val vaultRows = vaultsPart.rows()
        return AccountSnapshot(
            unfinishedMoves = vaultsPart.unfinishedMoves(vaultRows),
            movesStoredOutside = vaultsPart.movesStoredOutside(),
            moveNotes = vaultsPart.moveNotes(),
            waitingNotices = vaultsPart.waitingNotices(vaultRows),
            signInNotice = signInNotice,
            kitDueAtOpening = openedWithoutKit && keeper.session?.let { it.userId == open.userId && !it.recoveryConfirmed } == true,
            email = accountEmail ?: open.emailNorm,
            accountId = open.account.accountId(crypto),
            operatorAccount = open.role == "operator",
            serverStopped = serverStopped(open.origin),
            signedOutByServer = keeper.session?.let { it.origin == open.origin && it.userId == open.userId && it.endedByServer } == true,
            sessionNotConfirmed = copyNotConfirmed(open),
            endLine = if (copyNotConfirmed(open)) io.silencelen.andvari.core.app.CopyKey.SESSION_NOT_CONFIRMED_COPY_OPEN else null,
            prompts = listOfNotNull<io.silencelen.andvari.core.app.AccountPrompt>(linksPart.notMade, setupPrompt(open)) + recoveryPart.prompts() + vaultsPart.prompts() +
                contactsPart.prompts() + linksPart.keyChangePrompts(),
            vaults = vaultRows,
            contacts = contactsPart.screen(),
            comparing = contactsPart.compare(),
            links = linksPart.screen(),
            opened = linksPart.openedInvite(),
            members = vaultsPart.members(),
            shareWarning = vaultsPart.shareWarning(),
            moving = vaultsPart.moving(),
            devices = devicesPart.screen(),
            deviceLink = devicesPart.hostScreen(),
            recovery = recoveryPart.screen(),
            kit = kitPart.accountKit(),
            deletion = accountSettingsPart.deletionScreen(),
            quickUnlock = quickSetting(),
            policy = serverPolicy(open.origin),
            twoStep = twoStepPart.screen(),
            kitAfterMove = newKitPrompt(open.origin),
            contentRevision = vault?.takeIf { !it.closed }?.content?.state?.revision ?: 0L,
            inviteNotUsed = linksPart.inviteNotUsed(),
            liveUpdates = vault?.liveUpdates() ?: io.silencelen.andvari.core.app.LiveUpdates.NOT_RUNNING,
            restoredStop = if (openCopyStopped(open.origin, open.userId)) restoredStopLines else emptyList(),
            heldKitWaiting = kitPart.heldWaiting(),
            heldKitAtReveal = kitPart.heldAtReveal(),
        )
    }

    /** [AccountSnapshot.restoredStop]'s lines: one list for the life of this API, so it is the same while the stop holds. */
    private val restoredStopLines: List<io.silencelen.andvari.core.app.CopyLine> = listOf(
        io.silencelen.andvari.core.app.CopyLine.of(io.silencelen.andvari.core.app.CopyKey.RESTORED_STOPPED),
        io.silencelen.andvari.core.app.CopyLine.of(io.silencelen.andvari.core.app.CopyKey.RESTORED_KEEP_SAVES),
        io.silencelen.andvari.core.app.CopyLine.of(io.silencelen.andvari.core.app.CopyKey.RESTORED_ASK_OPERATOR),
    )

    /**
     * The vault open now is [userId]'s at [origin] and its copy stopped at a jump of the server's change counter: the
     * copy's own mark, as its item engine read it ([io.silencelen.andvari.core.client.items.ItemEngine.stoppedAtJump]).
     */
    private fun openCopyStopped(origin: String, userId: String): Boolean =
        vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId }?.items?.stoppedAtJump == true

    internal companion object {
        const val FORMAT_KEY = "ovh.format"

        /** The diagnostics' event for a call off the engine's main thread; its detail is the call's name alone. */
        const val OFF_MAIN_EVENT = "engine.off-main"

        /** The old stores a wipe left behind, by name; absent before the first pass and once none is left. */
        const val FORMAT_LEFT_KEY = "ovh.format.left"

        /** Set once the person was told about the stores that are left. */
        const val FORMAT_TOLD_KEY = "ovh.format.told"

        /** The local format of the overhaul's builds (§12.4): a build that finds another marker wipes the old stores. */
        const val FORMAT = "2"

        /** Set per origin when the person followed a move there, until a kit is made there (§4.4, R36). */
        const val NEW_KIT_KEY = "ovh.newkit|"

        /** The account's chosen name, per origin and user id, kept from its registration on this device. */
        const val NAME_KEY = "ovh.name|"

        /** How many changes this device had not sent when its account was held as the operator, per `origin|userId`. */
        const val HELD_UNSENT_KEY = "ovh.heldop.unsent|"

        /** Beside [HELD_UNSENT_KEY]: "1" where the phone kept no copy of the account it holds as the operator's. */
        const val HELD_NO_COPY_KEY = "ovh.heldop.nocopy|"

        /**
         * The engine's records kept by user id (`<prefix><userId>` or `<prefix><userId>|…`) that a forgetting leaves to this
         * layer: the account's state copy and marks, its recovery mirror, its escrow mark, the item engine's. Its vault logs
         * go by the vault-log engine's own call (`StoredVaultLogs.forgetAccount`).
         */
        val FORGOTTEN_KEYED = listOf("ovh.acct|", "ovh.rmirror|", "ovh.escrowfp|", "ovh.items|")

        /**
         * How a forgetting treats each per-origin prefix the engine and this layer register ([PinStore.originKeyed]): true,
         * kept `<prefix><origin>|<userId>` or `<prefix><origin>|<userId>|…`, the account's own (deleted with it); false, kept
         * by the origin alone or by an address (`ovh.dev|<origin>|<address>`: the device's own row), which stays. Every
         * registered prefix is named here (`EngineForgetEarlierFixTest` fails for one that is not), so a kind added later
         * is decided, not left behind.
         */
        internal val FORGOTTEN_PER_ORIGIN: Map<String, Boolean> = mapOf(
            "ovh.links|" to true, "ovh.links.dropped|" to true, "ovh.codes|" to true, "ovh.current|" to true, "ovh.onetap|" to true,
            "ovh.bundlevaults|" to true, "ovh.notused|" to true, "ovh.quick.offer|" to true,
            "ovh.setup|" to false, "ovh.assist|" to false, "ovh.dev|" to false,
            NAME_KEY to true, EngineRecovery.MINE_KEY to true, EngineSharedVaults.MOVE_PREFIX to true, EngineAccountSettings.OUTCOME_UNKNOWN_KEY to true,
            KeptPolicies.KEY_PREFIX to false,
            // Kept by address (`<origin>|<address>`): the forgetting deletes the one of its own address by name.
            EngineKit.SHOWN_KEY to false,
            // A Settings kit's waiting check (`<origin>|<userId>`): the account's own.
            EngineKit.HELD_KEY to true,
            // The record of the earlier account's key that the forgetting itself keeps (the keeper's; it goes with the server).
            SessionKeeper.EARLIER_IDENTITY_PREFIX to false,
            // Kept by the origin alone: a server's forgetting takes them.
            KIT_ON_SHOW_PREFIX to false, KIT_NAMED_KEPT_PREFIX to false, KEPT_MARK_PREFIX to false,
            // The account's move notes not yet dismissed (`<origin>|<userId>`).
            EngineSharedVaults.NOTES_PREFIX to true,
            // Kept by address (`<origin>|<address>`), for the account taken after a forgetting: a forgetting leaves it.
            REMEMBERED_PREFIX to false,
        )

        /** `<prefix><origin>|<address>`: the notice that this device now remembers the account taken after a forgetting. */
        const val REMEMBERED_PREFIX = "ovh.app.remembered|"

        /**
         * The forgettings begun and not yet finished: a JSON list of `[origin, address, userId, tie, held origins…]`, the tie
         * ([TIE_MARK]) missing in a mark an earlier build wrote.
         */
        const val FORGETTING_KEY = "ovh.app.forgetting"

        /** The start of a forgetting mark's tie: `tie:yes` or `tie:no`, as read before anything was removed. */
        private const val TIE_MARK = "tie:"

        /**
         * Written before the marks named their server: read once at a start (as a mark of no known server, which any
         * server's forgetting takes) and never written again.
         */
        const val KIT_ON_SHOW_KEY = "ovh.kit.notkept.onshow"

        /** With [KIT_ON_SHOW_KEY], as written before the marks named their server. */
        const val KIT_NAMED_KEPT_KEY = "ovh.kit.notkept.namedkept"

        /** As written before the mark named its server; cleared at the start. */
        const val KEPT_MARK_KEY = "ovh.app.keptmark"

        /**
         * `<prefix><origin>`: that a kit of a committed change at that server is on show, or its notice not dismissed
         * (`recovery|address` or `registration|address`); nothing of the kit. A record of its server: "Forget this server"
         * and a confirmed deletion there take it.
         */
        const val KIT_ON_SHOW_PREFIX = "ovh.kit.notkept.onshow|"

        /** `<prefix><origin>`, with [KIT_ON_SHOW_PREFIX]: the mark of the kept session its reason named ([KitWipedNotice.namedKept]). */
        const val KIT_NAMED_KEPT_PREFIX = "ovh.kit.notkept.namedkept|"

        /**
         * `<prefix><origin>`: the kept session's [MasterPasswordPrompt.keptMark], as `<origin>|<userId>|<mark>`, an opaque
         * random mark per take. A record of its server, as [KIT_ON_SHOW_PREFIX].
         */
        const val KEPT_MARK_PREFIX = "ovh.app.keptmark|"

        /** The accounts whose cache file or kept records may be on this device, one `origin|userId` per line. */
        const val HELD_KEY = "ovh.content.held"

        /**
         * A copy left behind by a followed move whose wipe is owed, so its own run sends what waits: it is only marked,
         * never read again to be sent ([leaveBehind]).
         */
        const val LEFT_KEPT_ONLY = "1"

        /** A held vault a copy at rest took out of a copy left behind, as its mark lists it, before the vault's id. */
        const val LEFT_HELD = "held:"

        /**
         * A line of [HELD_KEY] as (origin, user id); null for a line that is not `origin|userId` with an account's id. The
         * engine reads only the lines this reads, and the sweep reads none while one does not ([AccountSweep]).
         */
        internal fun heldLine(line: String): Pair<String, String>? {
            val i = line.lastIndexOf('|')
            if (i <= 0) return null
            val id = line.substring(i + 1)
            return if (io.silencelen.andvari.core.trust.TrustGrammar.isUuid(id)) line.substring(0, i) to id else null
        }

        /**
         * The entries of [FORGETTING_KEY]'s [text]: null where the text is not a JSON list; an entry null where it is not a
         * list of strings, at least three, whose third is an account's id. The forgettings read only the entries that read
         * (and the settling at a start rewrites the record without the others); the sweep reads none while one does not.
         */
        internal fun forgettingEntries(text: String): List<ForgettingMark?>? {
            val all = runCatching { io.silencelen.andvari.core.model.wire.WireJson.json.parseToJsonElement(text) }.getOrNull() as? kotlinx.serialization.json.JsonArray
                ?: return null
            return all.map entry@{ e ->
                val f = (e as? kotlinx.serialization.json.JsonArray)?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return@entry null }
                if (f == null || f.size < 3 || !io.silencelen.andvari.core.trust.TrustGrammar.isUuid(f[2])) null else {
                    val tie = f.getOrNull(3)?.takeIf { it.startsWith(TIE_MARK) }
                    ForgettingMark(f[0], f[1], f[2], f.drop(if (tie != null) 4 else 3),
                        when (tie) { TIE_MARK + "yes" -> true; TIE_MARK + "no" -> false; null -> null; else -> true })
                }
            }
        }
    }
}

/** [DesktopAppApi] over the engine. The operator views are bound in a later slice. */
class EngineDesktopAppApi(engine: AppEngine) : EngineAppApi(engine), io.silencelen.andvari.core.app.DesktopAppApi {
    override val operatorApi: io.silencelen.andvari.core.app.OperatorApi by lazy { StopAnsweredOperator(operatorPart) }

    /** The question last handed out: the same object while it holds, so a confirmation of it stays the one shown. */
    private var keepOffShown: io.silencelen.andvari.core.app.KeepOffCheck? = null

    /**
     * Asked while the vault is open with its copy at rest and that copy is stopped at a jump of the server's counter:
     * turning "Keep me signed in" off deletes the copy now, with the stop. Asked while
     * locked too, for the kept account whose copy at rest is stopped, as the sign-out's check reads it. Null otherwise.
     */
    override fun keepOffCheck(): io.silencelen.andvari.core.app.KeepOffCheck? {
        val (origin, userId) = when (phase) {
            AppPhase.UNLOCKED -> vault?.takeIf { !it.closed && it.keptAtRest && it.items.stoppedAtJump }?.let { it.origin to it.userId }
            AppPhase.LOCKED -> lockedStopAtRest()
            else -> null
        } ?: return null
        // Whether it is asked locked, and what goes with the copy as the sign-out counts it.
        val locked = phase == AppPhase.LOCKED
        val count = unsentForForgetting(origin, userId, byIdToo = false, heldStoreGoes = false)
        keepOffShown?.takeIf { it.origin == origin && it.userId == userId && it.locked == locked && it.unsentChanges == count }?.let { return it }
        return io.silencelen.andvari.core.app.KeepOffCheck(origin, userId, locked, count).also { keepOffShown = it }
    }

    override suspend fun keepOffConfirmed(check: io.silencelen.andvari.core.app.KeepOffCheck): PlainResult {
        if (keepOffCheck() !== check) return PlainResult.STALE
        keepOffShown = null
        return keepOffEnd(check)
    }

    override val restores: io.silencelen.andvari.core.app.BackupRestoreApi = object : io.silencelen.andvari.core.app.BackupRestoreApi {
        override suspend fun open(passphrase: CharArray, bytes: ByteArray): io.silencelen.andvari.core.client.restore.RestoreOpening =
            try {
                val text = passphrase.concatToString()
                kotlinx.coroutines.withContext(engine.work) { io.silencelen.andvari.core.client.restore.BackupRestore.open(engine.crypto, text, bytes) }
            } finally {
                passphrase.fill('\u0000')
            }

        override suspend fun openFile(passphrase: CharArray, source: io.silencelen.andvari.core.client.BackupSource): io.silencelen.andvari.core.client.restore.RestoreOpening =
            try {
                val text = passphrase.concatToString()
                kotlinx.coroutines.withContext(engine.work) { io.silencelen.andvari.core.client.restore.BackupRestore.open(engine.crypto, text, source) }
            } finally {
                passphrase.fill('\u0000')
            }

        override suspend fun preview(file: io.silencelen.andvari.core.client.restore.RestoreFile) =
            restoreHost()?.let { io.silencelen.andvari.core.client.restore.BackupRestore(it).preview(file) }

        override suspend fun restore(
            file: io.silencelen.andvari.core.client.restore.RestoreFile,
            choice: io.silencelen.andvari.core.client.restore.RestoreChoice,
            events: (io.silencelen.andvari.core.client.restore.RestoreEvent) -> Unit,
        ) = restoreHost()?.let { io.silencelen.andvari.core.client.restore.BackupRestore(it).restore(file, choice, events) }

        override suspend fun restoreAgain(
            file: io.silencelen.andvari.core.client.restore.RestoreFile,
            vaults: Set<String>,
            events: (io.silencelen.andvari.core.client.restore.RestoreEvent) -> Unit,
        ) = restoreHost()?.let { io.silencelen.andvari.core.client.restore.BackupRestore(it).restore(file, vaults, events) }

        // As the record's place is chosen at each write (ContentStores.restoreRecords): a file only while the policy as last
        // read allows an offline copy and the platform keeps data at rest. Asked anew at each call.
        override fun recordInMemoryOnly(): Boolean? {
            val v = vault?.takeIf { !it.closed && phase == AppPhase.UNLOCKED && !it.items.halted && !it.wipeOwed } ?: return null
            return !stores.restoreRecordsAtRest(policies.get(v.origin)?.offlineCacheAllowed == true) || !engine.keepsAtRest()
        }

        // The account a sign-out would end (its check), and its restore records as this device holds them.
        override fun unfinishedRestore(): Boolean {
            val c = signOutCheck() ?: return false
            val texts = stores.restoreRecordTexts(c.origin, c.userId) ?: return true
            return texts.any(io.silencelen.andvari.core.client.restore.BackupRestore.Companion::unfinished)
        }
    }

    /**
     * The shared restore's host over the vault open now: its item and log engines, the session's account, and the
     * account's restore records among its kept records ([io.silencelen.andvari.core.app.content.ContentStores.restoreRecords]).
     * Null while no vault is open, and over a copy that is read-only (signed out by the server, an update required, a
     * policy's wipe owed): a restore writes.
     */
    private fun restoreHost(): io.silencelen.andvari.core.client.restore.RestoreHost? {
        val v = vault?.takeIf { !it.closed && phase == AppPhase.UNLOCKED && !it.items.halted && !it.wipeOwed } ?: return null
        val open = keeper.established?.takeIf { it.origin == v.origin && it.userId == v.userId } ?: return null
        // The policy as last read, asked at every write of the run: one that forbids a copy and arrives meanwhile sends the
        // record's next write to memory.
        val records = stores.restoreRecords(v.origin, v.userId) { policies.get(v.origin)?.offlineCacheAllowed == true }
        return object : io.silencelen.andvari.core.client.restore.RestoreHost {
            override val crypto get() = engine.crypto
            override val origin get() = v.origin
            override val userId get() = v.userId
            override val account get() = open.account
            override val items get() = v.items
            override val logs get() = v.logs
            override val records = records

            override suspend fun sync() {
                v.content.syncQuietly()
            }

            override fun now(): Long = engine.clock()
        }
    }
}

/** An [io.silencelen.andvari.core.client.pin.InstanceTrust] made after the keeper that needs it. */
/**
 * The device's trust, read when asked (the keeper is built before the trust it reads). It forwards EVERY member of
 * [io.silencelen.andvari.core.client.pin.InstanceTrust], the defaulted ones too: a default here would answer for the
 * device (`isBakedOrigin` false at the baked origin). `DelegatingTrustTest` fails when a member is not forwarded.
 */
internal class DelegatingTrust(private val get: () -> io.silencelen.andvari.core.client.pin.InstanceTrust) : io.silencelen.andvari.core.client.pin.InstanceTrust {
    override fun pinState(origin: String) = get().pinState(origin)
    override fun access(origin: String) = get().access(origin)
    override fun isBakedOrigin(origin: String) = get().isBakedOrigin(origin)
    override suspend fun setupVerdictAtBaked(origin: String) = get().setupVerdictAtBaked(origin)
    override fun pinFor(origin: String) = get().pinFor(origin)
    override fun checkedHere(origin: String) = get().checkedHere(origin)
    override fun cardReadRefused(origin: String) = get().cardReadRefused(origin)
    override fun cardServedUnverified(origin: String) = get().cardServedUnverified(origin)
    override fun cardVerifiedThisStart(origin: String) = get().cardVerifiedThisStart(origin)
    override fun lendToNextRead(origin: String, status: CardStatus) = get().lendToNextRead(origin, status)
    override fun pins() = get().pins()
    override fun gatePins() = get().gatePins()
    override suspend fun pinBaked(origin: String) = get().pinBaked(origin)
    override suspend fun pinFromKit(origin: String, card0Hash: String, kitEmailNorm: String) = get().pinFromKit(origin, card0Hash, kitEmailNorm)
    override suspend fun pinFromLinkOffer(origin: String, instanceId: String, cardHash: String) = get().pinFromLinkOffer(origin, instanceId, cardHash)
    override suspend fun beginTrustGate(origin: String, wording: TrustGateWording) = get().beginTrustGate(origin, wording)
    override suspend fun confirmTrustGate(ticket: io.silencelen.andvari.core.client.pin.TrustGateTicket) = get().confirmTrustGate(ticket)
    override suspend fun pinFromOwnCard0(origin: String, card0Frame: String, operatorUserId: String, operatorEmailNorm: String, ownSignPub: ByteArray) =
        get().pinFromOwnCard0(origin, card0Frame, operatorUserId, operatorEmailNorm, ownSignPub)
    override suspend fun refresh(origin: String) = get().refresh(origin)
    override suspend fun refreshUnlent(origin: String) = get().refreshUnlent(origin)
    override suspend fun followMove(status: CardStatus.Moved) = get().followMove(status)
    override suspend fun acceptKindChange(status: CardStatus.KindChanged) = get().acceptKindChange(status)
    override fun forget(origin: String) = get().forget(origin)
    override fun dropPinMade(handle: io.silencelen.andvari.core.client.pin.PinHandle) = get().dropPinMade(handle)
}

/** The first enum value of [R] whose trouble is [t]: every intent result has one per [Trouble]. */
internal inline fun <reified R> troubleOf(t: Trouble): R where R : Enum<R>, R : IntentResult =
    enumValues<R>().first { it.trouble == t }
