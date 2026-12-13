package io.silencelen.andvari.app

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * The third lock-on-background exemption the 0.26.0 design ratified and the code never grew
 * (design 2026-08-23 §7: "Exempted, explicitly: … `AutofillUnlockActivity` / `SaveConfirmActivity`";
 * later found missing in the code).
 *
 * The autofill overlays — the unlock prompt, the "Save to andvari?" confirm and the "Trust
 * {browser}" confirm — are Activities of THIS process, so their start/stop drives
 * `ProcessLifecycleOwner` exactly like MainActivity's does. Whenever MainActivity's composition is
 * alive in the background (the user opened andvari earlier, then switched to a browser), an
 * overlay's own `finish()` is the last activity stop in the process: 700 ms later the process
 * reaches ON_STOP and `lockFromBackground()` seals the session the overlay just opened. The
 * dataset picker still fills (the values ride the FillResponse parcel), but the very next fill on
 * the same page — a two-step email→password login, a 2FA field, the save overlay after submit —
 * finds no session and demands the master password again. When MainActivity's composition is NOT
 * alive (cold process started by the autofill service), no observer exists and the same gesture
 * leaves the session governed by the idle window and `AutofillHardLock` — the posture the design
 * intended for an overlay-originated session. Two security postures for one gesture, decided by
 * process history rather than by any rule.
 *
 * The rule, then: an overlay closing is not "leaving the app". It tracks, via
 * [Application.ActivityLifecycleCallbacks], whether the most recent activity lifecycle event in
 * the process was one of the autofill overlays stopping; `lockFromBackground` ignores a process
 * ON_STOP that arrives in that state. MainActivity stopping resets it, so a session unlocked in
 * the main app still locks on leaving — the load-bearing pin of 0.26.0 stands.
 *
 * Known residual (accepted, documented): if MainActivity stops and an overlay starts within
 * ProcessLifecycleOwner's 700 ms ON_STOP debounce, the overlay's later stop is what the process
 * observes, and that ON_STOP is skipped — the main-app session then lives until the idle window
 * (or `AutofillHardLock`) ends it. A sub-second race, bounded by the same controls that bound
 * every overlay-originated session.
 *
 * The state machine is pure ([noteStarted] / [noteStopped]) so `InProcessOverlaysTest` can pin it
 * without an Activity; [install] is the one Android seam.
 */
object InProcessOverlays {
    /**
     * Fully-qualified names, kept as literals so the manifest pin can compare them verbatim: every window of this
     * process that is not andvari's own window. The one list both readers use, the lock on leaving and the screen-off
     * watch of a vault a fill or passkey window opened.
     */
    val OVERLAY_ACTIVITIES: Set<String> = setOf(
        "io.silencelen.andvari.app.autofill.AutofillUnlockActivity",
        "io.silencelen.andvari.app.autofill.SaveConfirmActivity",
        // The value gate behind a row that fills on a pick: it shows nothing, but it is a window of this process.
        "io.silencelen.andvari.app.autofill.FillValueGateActivity",
        "io.silencelen.andvari.app.autofill.TrustBrowserActivity",
        // The one-tap confirm before a package-only app fill: another in-process overlay.
        "io.silencelen.andvari.app.autofill.AppFillConfirmActivity",
        // The card confirm.
        "io.silencelen.andvari.app.autofill.CardFillConfirmActivity",
        // Andvari's own chooser behind the generic row.
        "io.silencelen.andvari.app.autofill.FillChooserActivity",
        // The passkey windows the system's passkey sheet opens: the unlock, the sign-in and the creation. Their start
        // never makes an open vault the person's, so a vault a fill or passkey window opened keeps its screen-off watch.
        "io.silencelen.andvari.app.passkey.PasskeyUnlockActivity",
        "io.silencelen.andvari.app.passkey.PasskeyGetActivity",
        "io.silencelen.andvari.app.passkey.PasskeyCreateActivity",
    )

    @Volatile
    private var lastEventWasOverlayStop = false

    /** The start side. A process ON_START caused by an overlay coming forward is not "the
     *  user is back in the app" either: a deferred background lock must survive it. */
    @Volatile
    private var lastStartWasOverlay = false

    fun isOverlay(activity: Activity): Boolean = activity.javaClass.name in OVERLAY_ACTIVITIES

    /** Any activity started: whatever stops next decides the next process ON_STOP, and
     *  [isOverlay] says whether the start itself was an overlay's. Application callbacks
     *  run inside Activity.onStart, ahead of ProcessLifecycleOwner's ReportFragment / post-start
     *  dispatch, so the verdict is in place before the process ON_START observer reads it. */
    fun noteStarted(isOverlay: Boolean) {
        lastEventWasOverlayStop = false
        lastStartWasOverlay = isOverlay
        // The person is in andvari's own window again; whatever is open now is theirs, and
        // leaving it locks.
        if (!isOverlay) fillWindowOpenedVault = false
    }

    /** An activity stopped; [isOverlay] says whether it was one of the autofill overlays. */
    fun noteStopped(isOverlay: Boolean) { lastEventWasOverlayStop = isOverlay }

    /**
     * The vault open now was opened by an autofill window (the fill unlock, by password or quick
     * unlock) in this run, and the person has not been in andvari's own window since.
     */
    @Volatile
    private var fillWindowOpenedVault = false

    /** The fill unlock opened the vault (never its fast path, which found it open). */
    fun noteVaultOpenedByFillWindow() { fillWindowOpenedVault = true }

    /** Whether the vault open now was opened by an autofill window, with the person not in andvari's own window since. */
    fun vaultOpenedByFillWindow(): Boolean = fillWindowOpenedVault

    /**
     * True when the process ON_STOP being handled was caused by an autofill window closing AND the vault was opened by
     * an autofill window in this run. An app holding one of the autofill senders can raise a
     * window of andvari's within the stop's debounce after the person left the unlocked main app; that window's close
     * must not keep the vault the person opened in andvari open: leaving andvari locks it as before.
     */
    fun lastStopWasOverlay(): Boolean = lastEventWasOverlayStop && fillWindowOpenedVault

    /** True when the process ON_START being handled was caused by an overlay coming forward. */
    fun lastStartWasOverlay(): Boolean = lastStartWasOverlay

    /** Register once from [AndvariApplication.onCreate] — before any Activity exists. */
    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = noteStarted(isOverlay(activity))
            override fun onActivityStopped(activity: Activity) = noteStopped(isOverlay(activity))
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
