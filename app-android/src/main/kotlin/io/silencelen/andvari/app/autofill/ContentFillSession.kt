package io.silencelen.andvari.app.autofill

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import io.silencelen.andvari.app.InProcessOverlays
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where autofill finds the vault on the new code: the app's own session ([TrustSeam]'s one process-wide app API).
 * Autofill fills only while that session is unlocked, or after its unlock activity unlocked it; it never opens a
 * session of its own and holds no token.
 */
internal object ContentFillSession {
    sealed interface Access {
        /** No account on this device (or only the journey before one): no row at all, never a dead-end unlock. */
        data object SignedOut : Access

        /** An account whose vault is locked (or still starting): the unlock row. */
        data object Locked : Access

        class Open(val content: VaultContent) : Access
    }

    /** What [s] allows, as a pure rule (tested): only UNLOCKED with a content instance is open. */
    internal fun accessOf(s: AppSnapshot, content: VaultContent?): Access = when (s.phase) {
        AppPhase.UNLOCKED -> if (content != null) Access.Open(content) else Access.Locked
        // Still reading this device's state (a cold start for a fill): the unlock activity waits for it.
        AppPhase.STARTING -> Access.Locked
        AppPhase.LOCKED -> if (s.locked != null) Access.Locked else Access.SignedOut
        AppPhase.ENTRY -> Access.SignedOut
    }

    /**
     * The access now, after the idle lock had its say: an unlocked vault idle past the policy's window is locked here
     * ([TrustModel.tick]), so a fill never reads a vault the app itself would have locked.
     */
    fun access(context: Context): Access {
        val model = TrustSeam.model(context)
        model.tick()
        // The content through the model, every call contained: a fault in one vault's fill read
        // answers "nothing" and never ends the process the other app's fill runs in.
        return accessOf(model.api.snapshot, model.contentNow())
    }

    /**
     * Waits (bounded) for the content's first sync after an unlock, so a fill right after it offers the vault and not
     * an empty list. An offline vault answers with this device's copy; the bound keeps a slow server from holding the
     * other app's fill.
     */
    suspend fun ready(content: VaultContent, timeoutMs: Long = READY_WAIT_MS) {
        withTimeoutOrNull(timeoutMs) { content.states.first { it.sync != VaultSyncState.NOT_YET } }
    }

    private const val READY_WAIT_MS = 8_000L

    /**
     * The app's own session unlocked from autofill stays open only for the policy's idle window, as the main app's
     * own ticker would keep it: nothing else ticks while the app is in the background, so this re-checks then. The same
     * clock holds for a recovery kit in the journey (its keys are open too): behind the system's print screen, after the
     * person left from there, and the kit an unlock from the autofill window leaves in memory, each locked at the kit's
     * own limit where it has one and at the app's window otherwise ([TrustModel.idleLockDueInMs]).
     *
     * A vault an autofill or passkey window opened does not wait for the window when the phone's screen goes off: while
     * one is under the clock, a receiver for the screen going off is registered, and it locks the vault at once
     * ([TrustModel.screenWentOff]), so andvari's own window opened after the phone is unlocked again shows the unlock.
     * A screen found already off just after the receiver is registered locks the vault at once too.
     * The receiver is unregistered as soon as it has acted, a check finds nothing left under the clock, or the vault is
     * no longer one an autofill window opened. A vault opened in andvari's own window keeps the lock on leaving as before.
     */
    object HardLock {
        private const val SLACK_MS = 5_000L
        private val handler = Handler(Looper.getMainLooper())
        private var model: TrustModel? = null

        private val check = object : Runnable {
            override fun run() {
                runCatching {
                    val m = model ?: return@runCatching
                    m.tick()
                    val next = nextCheckInMs(m)
                    next?.let { handler.postDelayed(this, it) }
                    if (next == null) stopWatchingScreen()
                }
            }
        }

        /** (Re)arm after an autofill unlock or serve, or an excursion; one pending check at a time. */
        fun arm(context: Context) {
            runCatching {
                val m = TrustSeam.model(context)
                model = m
                handler.removeCallbacks(check)
                val next = nextCheckInMs(m)
                next?.let { handler.postDelayed(check, it) }
                if (next != null && InProcessOverlays.vaultOpenedByFillWindow()) watchScreen(context.applicationContext) else stopWatchingScreen()
            }
        }

        internal fun nextCheckInMs(m: TrustModel): Long? = hardLockWaitMs(m, SLACK_MS)

        /** The application context the screen-off receiver is registered with; null while none is registered. */
        private var screenWatchedOn: Context? = null

        private val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != Intent.ACTION_SCREEN_OFF) return
                runCatching { if (InProcessOverlays.vaultOpenedByFillWindow()) model?.screenWentOff() }
                stopWatchingScreen()
            }
        }

        /**
         * One receiver at a time, on the application context; system broadcasts reach a receiver that is not exported.
         * The receiver is registered first and only then is the screen read: a screen that is already off (the power key
         * pressed while the unlock was still working) sends no further screen-off until it is on again, so the vault
         * locks at once and the receiver is unregistered. A screen going off between the two is then never missed: the
         * receiver hears it, the read sees it, or both, and the second lock call finds the vault locked already.
         */
        private fun watchScreen(app: Context) {
            if (screenWatchedOn !== app) {
                stopWatchingScreen()
                val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    app.registerReceiver(screenOff, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    app.registerReceiver(screenOff, filter)
                }
                screenWatchedOn = app
            }
            if ((app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == false) {
                runCatching { model?.screenWentOff() }
                stopWatchingScreen()
            }
        }

        private fun stopWatchingScreen() {
            val on = screenWatchedOn ?: return
            screenWatchedOn = null
            runCatching { on.unregisterReceiver(screenOff) }
        }
    }

    /**
     * When the hard lock's next check is due: [slackMs] after the idle lock is, or null where nothing is under the lock
     * clock; never later than [HARD_LOCK_MAX_WAIT_MS]. The handler's wait stands still while the phone sleeps, but the
     * model's clock counts sleeping time (elapsed realtime), so a lock that fell due during sleep is made at most that
     * long after the phone wakes. Outside [HardLock], whose handler cannot be made on the JVM, so the tests reach it.
     */
    internal fun hardLockWaitMs(m: TrustModel, slackMs: Long): Long? = m.idleLockDueInMs()?.let { minOf(it + slackMs, HARD_LOCK_MAX_WAIT_MS) }

    /** The longest wait between two of the hard lock's checks, in the phone's awake time. */
    internal const val HARD_LOCK_MAX_WAIT_MS = 10_000L
}
