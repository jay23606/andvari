package io.silencelen.andvari.app.update

import android.content.Context
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.client.ANDVARI_CLIENT_VERSION
import io.silencelen.andvari.core.client.UpdateChannelRules
import io.silencelen.andvari.core.client.UpdateVerify
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the direct download of the app knows about a newer version. Only [Available] offers anything; every failure is
 * quiet ([Unverified], [Unreachable]) and none of them reads as up to date.
 */
sealed interface AndroidUpdateState {
    /** Nothing was asked: no server is attached yet, or Google Play installed the app (then no direct link, ever). */
    data object NotAsked : AndroidUpdateState

    /** Only the shared code's test key is pinned: the whole check is off, and nothing is asked. */
    data object Disabled : AndroidUpdateState

    /**
     * A verified list whose android entry is strictly newer than this app. [downloadUrl] is the list's own address for
     * the phone when it passes [UpdateChannelRules.bannerAddress], else the project's releases page; [signedAt] is the
     * list's own signed date.
     */
    data class Available(val version: String, val downloadUrl: String, val signedAt: String) : AndroidUpdateState

    /** A verified list, nothing newer, signed within the freshness window. */
    data class UpToDate(val signedAt: String) : AndroidUpdateState

    /** A verified list, nothing newer, but signed longer ago than the window, or with no readable signed date. */
    data class Stale(val signedAt: String) : AndroidUpdateState

    /** An answer came but no list verified: a bad or missing signature, a list that does not parse, a replay. */
    data object Unverified : AndroidUpdateState

    /** No source answered with a list. */
    data object Unreachable : AndroidUpdateState
}

/** The app's update notice: its state, and its one action. */
interface AndroidUpdates {
    val state: StateFlow<AndroidUpdateState>

    /**
     * Opens [AndroidUpdateState.Available.downloadUrl] in the browser, and nothing else: the app never downloads or
     * installs a package itself. False in every other state, or when nothing on the phone takes the address.
     */
    fun openDownload(): Boolean
}

/** What asking for one file came to. */
sealed interface UpdateAnswer {
    /** The file, read whole within its byte cap. */
    class Body(val bytes: ByteArray) : UpdateAnswer

    /** The source answered and has no such file (or answered something other than 200). */
    data object Missing : UpdateAnswer

    /** Larger than its cap, or a redirect that may not be followed. */
    data object Refused : UpdateAnswer

    /** No answer: the network, a timeout, a name that does not resolve, a closed port. */
    data object Failed : UpdateAnswer
}

/** What the check keeps across starts, in the app's own preferences. Written only after a list verified. */
interface AndroidUpdateStore {
    /** The highest seq of a list that verified here; 0 before any. */
    val floor: Long

    fun keepFloor(seq: Long)

    /** When a list last verified here, in ms since the epoch; null before any. */
    val lastCheckMs: Long?

    fun keepLastCheck(atMs: Long)
}

/** One check's outcome: the state to show, and the seq of the list that verified (null when none did). */
class AndroidUpdateCheck(val state: AndroidUpdateState, val verifiedSeq: Long?)

// The verifier's crypto, made on first use (on the check's own thread).
private val updateCrypto by lazy { createCryptoProvider() }

/** The shared code's update verifier over the keys this build pins: the only verifier of the list. */
internal fun verifyWithPinnedKeys(raw: ByteArray, signature: ByteArray): Boolean = UpdateVerify.verify(updateCrypto, raw, signature)

/**
 * One check, pure: the lists at [manifestUrls] in order, each fetched under its cap, verified over its exact bytes
 * before anything is read from it, then held to the rollback floor (at least the shared code's MIN_SEQ) and read for
 * the android entry alone. The first source with a verified list gives the outcome; a source can withhold an update
 * this way, never forge one. When no source verified, the outcome is [AndroidUpdateState.Unverified] if any answered
 * with a list, else [AndroidUpdateState.Unreachable]. A Play install, a check that is off and a phone with no server ask
 * nothing.
 */
internal fun checkAndroidUpdate(
    manifestUrls: List<String>,
    keptFloor: Long,
    fetch: (url: String, cap: Int) -> UpdateAnswer,
    verify: (raw: ByteArray, signature: ByteArray) -> Boolean,
    enabled: Boolean,
    installedVersion: String,
    isPlayInstall: Boolean,
    now: Instant = Instant.now(),
): AndroidUpdateCheck {
    if (isPlayInstall) return AndroidUpdateCheck(AndroidUpdateState.NotAsked, null)
    if (!enabled) return AndroidUpdateCheck(AndroidUpdateState.Disabled, null)
    if (manifestUrls.isEmpty()) return AndroidUpdateCheck(AndroidUpdateState.NotAsked, null)
    val floor = maxOf(keptFloor, UpdateVerify.MIN_SEQ)
    var anyUnverified = false
    for (url in manifestUrls) {
        val one = checkOneSource(url, floor, fetch, verify, installedVersion, now)
        if (one.verifiedSeq != null) return one
        if (one.state == AndroidUpdateState.Unverified) anyUnverified = true
    }
    return AndroidUpdateCheck(if (anyUnverified) AndroidUpdateState.Unverified else AndroidUpdateState.Unreachable, null)
}

private fun checkOneSource(
    manifestUrl: String,
    floor: Long,
    fetch: (url: String, cap: Int) -> UpdateAnswer,
    verify: (raw: ByteArray, signature: ByteArray) -> Boolean,
    installedVersion: String,
    now: Instant,
): AndroidUpdateCheck {
    val unverified = AndroidUpdateCheck(AndroidUpdateState.Unverified, null)
    val unreachable = AndroidUpdateCheck(AndroidUpdateState.Unreachable, null)
    val raw = when (val f = fetch(manifestUrl, UpdateChannelRules.MANIFEST_MAX_BYTES)) {
        is UpdateAnswer.Body -> f.bytes
        UpdateAnswer.Refused -> return unverified
        UpdateAnswer.Missing, UpdateAnswer.Failed -> return unreachable
    }
    val signature = when (val f = fetch(UpdateChannelRules.signatureUrl(manifestUrl), UpdateChannelRules.SIGNATURE_MAX_BYTES)) {
        is UpdateAnswer.Body -> runCatching { Bytes.fromB64(f.bytes.decodeToString().trim()) }.getOrNull() ?: return unverified
        // A list with no signature beside it is a list that cannot be verified.
        UpdateAnswer.Missing, UpdateAnswer.Refused -> return unverified
        UpdateAnswer.Failed -> return unreachable
    }
    // The exact bytes fetched, verified before any parse.
    if (!verify(raw, signature)) return unverified
    val list = UpdateChannelRules.readList(raw) ?: return unverified
    // A genuine list below the floor is a replay. Equal passes: the list that set the floor is fetched again later.
    if (list.seq < floor) return unverified
    val entry = list.android
    val offered = entry?.version?.takeIf { it.isNotBlank() }
    val state = when {
        offered != null && UpdateChannelRules.compareVersions(offered, installedVersion) > 0 ->
            AndroidUpdateState.Available(offered, UpdateChannelRules.bannerAddress(entry.url), list.signedAt)
        UpdateChannelRules.isStale(list.signedAt, now) -> AndroidUpdateState.Stale(list.signedAt)
        else -> AndroidUpdateState.UpToDate(list.signedAt)
    }
    return AndroidUpdateCheck(state, list.seq)
}

/** What a check leaves behind: only a verified list raises the floor (never lowers it) and counts as the last check. */
internal fun keepAfterCheck(result: AndroidUpdateCheck, store: AndroidUpdateStore, nowMs: Long) {
    val seq = result.verifiedSeq ?: return
    if (seq > store.floor) store.keepFloor(seq)
    store.keepLastCheck(nowMs)
}

/**
 * One check as the app runs it: the sources for [attachedOrigin], the pure check over the kept floor, then what it
 * keeps. The verifier and the on/off default to the shared code's, over the keys this build pins.
 */
internal fun runUpdateCheck(
    attachedOrigin: String?,
    store: AndroidUpdateStore,
    fetch: (url: String, cap: Int) -> UpdateAnswer,
    verify: (raw: ByteArray, signature: ByteArray) -> Boolean = ::verifyWithPinnedKeys,
    enabled: Boolean = UpdateVerify.updatesEnabled(),
    installedVersion: String = ANDVARI_CLIENT_VERSION,
    isPlayInstall: Boolean,
    nowMs: Long = System.currentTimeMillis(),
): AndroidUpdateState {
    val result = checkAndroidUpdate(
        UpdateChannelRules.manifestUrls(attachedOrigin), store.floor, fetch, verify, enabled, installedVersion, isPlayInstall,
        Instant.ofEpochMilli(nowMs),
    )
    keepAfterCheck(result, store, nowMs)
    return result.state
}

/**
 * The server this phone holds an open vault on, the origin the check asks first; null in every other phase, so nothing
 * is asked before the vault is open on a server.
 */
fun unlockedOrigin(s: AppSnapshot?): String? =
    if (s?.phase == AppPhase.UNLOCKED) s.locked?.prompt?.instance?.origin ?: s.instance?.label?.origin else null

/**
 * The app's update notice. It checks once per run of the app, after the vault is open on a server, and not again
 * within [CHECK_EVERY_MS] of the last check whose list verified. [openDownload] hands only the offered address to
 * [opener].
 */
class AndroidUpdateNotice internal constructor(
    private val store: AndroidUpdateStore,
    private val runCheck: (attachedOrigin: String) -> AndroidUpdateState,
    private val opener: (address: String) -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : AndroidUpdates {
    private val flow = MutableStateFlow<AndroidUpdateState>(AndroidUpdateState.NotAsked)
    override val state: StateFlow<AndroidUpdateState> = flow.asStateFlow()
    private val started = AtomicBoolean(false)

    /**
     * Runs the check when it is due: a server is attached, this run of the app has not checked yet, and no list
     * verified within [CHECK_EVERY_MS]. Blocking (it asks the network): call it off the main thread. True when it ran.
     */
    fun checkIfDue(attachedOrigin: String?): Boolean {
        if (attachedOrigin == null) return false
        val last = store.lastCheckMs
        val now = nowMs()
        if (last != null && now >= last && now - last < CHECK_EVERY_MS) return false
        if (!started.compareAndSet(false, true)) return false
        // A fault of the check offers nothing and is said as "could not check".
        flow.value = try {
            runCheck(attachedOrigin)
        } catch (_: Exception) {
            AndroidUpdateState.Unreachable
        }
        return true
    }

    override fun openDownload(): Boolean {
        val offer = flow.value as? AndroidUpdateState.Available ?: return false
        return try {
            opener(offer.downloadUrl)
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        /** At most one check whose list verified per day. */
        const val CHECK_EVERY_MS: Long = 24L * 60 * 60 * 1000

        @Volatile
        private var app: AndroidUpdateNotice? = null

        /**
         * The notice of this app, one per process: its preferences, its own fetch, the installer read at each check,
         * the browser.
         */
        fun forApp(context: Context): AndroidUpdateNotice = app ?: synchronized(this) {
            app ?: run {
                val ctx = context.applicationContext
                val store = PrefsUpdateStore(ctx)
                AndroidUpdateNotice(
                    store,
                    { origin -> runUpdateCheck(origin, store, ::fetchUpdateFile, isPlayInstall = isPlayInstall(ctx)) },
                    { address -> openInBrowser(ctx, address) },
                ).also { app = it }
            }
        }
    }
}
