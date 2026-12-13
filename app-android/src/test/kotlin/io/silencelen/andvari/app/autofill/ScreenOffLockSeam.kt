package io.silencelen.andvari.app.autofill

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.os.Looper
import io.silencelen.andvari.app.InProcessOverlays
import io.silencelen.andvari.app.trust.ProcessStop
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.app.trust.processStop
import org.robolectric.Shadows.shadowOf

/**
 * The one file of these tests whose bodies may change to meet the product's names. Each entry keeps what its comment
 * says it MEANS; the assertions, the rig and the meanings do not change. An entry marked TODAY MIRROR copies what the
 * product does today and is replaced by a call into the product where the product grows a place of its own for it.
 */
internal object ScreenOffLockSeam {
    /**
     * MEANS: everything the product does once the autofill window's unlock opened the vault and the window then closed:
     * the window's own notes, the arming of what watches the vault after it (the hard lock, and the screen-off hook where
     * there is one), and the process stop that follows the close. [app] is the application.
     *
     * TODAY MIRROR of the unlock window's `unlocked` (the note that it opened the vault, then the hard lock armed with
     * the application) and of the app root's process stop for a fill window (the hard lock armed again); the start and
     * stop notes are what the overlay callbacks note for the window.
     */
    fun fillWindowOpenedTheVault(app: Application) {
        InProcessOverlays.noteStarted(isOverlay = true)
        InProcessOverlays.noteVaultOpenedByFillWindow()
        ContentFillSession.HardLock.arm(app)
        InProcessOverlays.noteStopped(isOverlay = true)
        if (processStop(excursionConsumed = false, lastStopWasFillWindow = InProcessOverlays.lastStopWasOverlay()) == ProcessStop.HOLD_UNTIL_IDLE) {
            ContentFillSession.HardLock.arm(app)
        }
    }

    /**
     * MEANS: the phone's screen goes off and its keyguard locks, as the system tells apps: the keyguard's state, and the
     * broadcast every receiver registered for it hears; then what is due on the main thread now runs, and no time
     * passes. Not product code: the system's side.
     */
    fun screenGoesOff(app: Application) {
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(true)
        keyguard.setIsDeviceLocked(true)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * MEANS: how many screen-off hooks the product holds registered with the system now.
     *
     * TODAY: the receivers registered with the application whose filter takes ACTION_SCREEN_OFF (none exist).
     */
    fun screenOffHooksRegistered(app: Application): Int =
        shadowOf(app).registeredReceivers.count { it.intentFilter.hasAction(Intent.ACTION_SCREEN_OFF) }

    /**
     * MEANS: the process's one model is [m] (what the product's process-wide seam answers to any part of the app), and
     * nothing an earlier test left in the process's own objects stands; with null, the process holds no model and those
     * objects are cleared.
     *
     * TODAY: the process-wide seam's built model, the hard lock's model, and the overlay notes.
     */
    fun processModel(m: TrustModel?) {
        setStatic(TrustSeam::class.java, "built", m)
        setStatic(ContentFillSession.HardLock::class.java, "model", null)
        InProcessOverlays.noteStarted(isOverlay = false)
        InProcessOverlays.noteStopped(isOverlay = false)
    }

    /** MEANS: the model's own lock, the one the idle lock and every other lock of the app go through. */
    const val MODEL_LOCK = "lockNow"

    /** MEANS: the model's functions whose lock waits for the idle window: a chain through them is not a lock at once. */
    val CONDITIONAL_LOCKS: Set<String> = setOf("tick", "tickNow", "returnedToForeground", "idleLockDueInMs")

    private fun setStatic(owner: Class<*>, field: String, value: Any?) {
        val f = owner.getDeclaredField(field)
        f.isAccessible = true
        f.set(null, value)
    }
}
