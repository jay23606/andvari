package io.silencelen.andvari.app.trust

import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.app.launchOvertakable
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskKeyApi
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * The Settings calls of the fingerprint ask: whether the account's ask key is kept (on this phone and by the app
 * interface both), turning it on behind a master password ask of its own that is always shown, and turning it off.
 */
internal interface FingerprintSwitch {
    /** True only while the app interface keeps the account's ask key and this phone holds it. */
    fun kept(keys: AskKeyApi, accountId: String): Boolean

    /** Asks for the master password, always, and makes the key only on its yes; true only when both halves are kept. */
    suspend fun askThenTurnOn(keys: AskKeyApi, accountId: String): Boolean

    /** The app interface forgets the key, and this phone deletes it. */
    fun turnOff(keys: AskKeyApi, accountId: String)
}

/**
 * One master-password yes to an ask that was on show, after its fingerprint key had gone: good for one new key, for
 * [accountId], while it is the one on offer ([FingerprintAskRoad.turnOnWith]).
 */
internal class AskKeyYes internal constructor(val accountId: String)

/**
 * The fingerprint ask on the open vault's screens.
 *
 * An ask that the app interface puts on show to be answered by fingerprint gets the system prompt over the account's
 * ask key ([FingerprintAsk.answer]). While the prompt is up the master password dialog waits; when the prompt sends the
 * ask to the master password, the dialog is drawn.
 *
 * When the key is gone for good, the master password ask that takes its place says so ([askKeyGoneLine]). That same
 * ask ending with the right master password, answered here, is the one yes that offers to turn the fingerprint ask on
 * again, also after wrong answers to it that were counted. A new key is made only on "Turn on" under that offer,
 * straight after that yes: a cancel, an ask that ends without a yes (the last wrong answer locks the vault), a lock, a
 * sign-out, an account switch or another ask in its place ends the offer's chance, and "Not now" makes nothing.
 *
 * The Settings switch turns the ask on through [FingerprintSwitch.askThenTurnOn], which shows its own master password
 * ask every time; off goes at once, with no ask, since every ask is then by master password.
 */
internal class FingerprintAskRoad(private val api: AppApi, private val scope: CoroutineScope) {
    /** What the screens draw of it. */
    data class Shown(
        /** The system prompt is up: the master password dialog waits. */
        val promptUp: Boolean = false,
        /** The ask on show is the one whose key went: its line stands with the master password ask. */
        val keyGone: Boolean = false,
        /** The offer to turn the fingerprint ask on again, after that ask's yes. */
        val offer: Boolean = false,
        /** Counts every change of the switch's state made here, so the row reads it again. */
        val switchReads: Int = 0,
    )

    private val shown = MutableStateFlow(Shown())
    val state: StateFlow<Shown> = shown

    /** The phone's fingerprint ask, while an activity that can show its prompt is on screen. */
    @Volatile var fingerprint: FingerprintAsk? = null
        private set

    /** The switch's calls; null where there are none, and then Settings draws no switch. */
    @Volatile var switch: FingerprintSwitch? = null
        private set

    /** What [attach] was called for: the activity the prompt is shown over. */
    @Volatile private var owner: Any? = null

    /** [owner] is on screen: [ask] shows its prompt over it, and [switch] serves Settings. */
    fun attach(owner: Any, ask: FingerprintAsk, switch: FingerprintSwitch?) {
        this.owner = owner
        fingerprint = ask
        this.switch = switch
    }

    /** [owner] is gone: nothing is shown over it any more (a later owner's own attach stands). */
    fun detach(owner: Any) {
        if (this.owner !== owner) return
        this.owner = null
        fingerprint = null
        switch = null
    }

    private val keys: AskKeyApi? get() = api as? AskKeyApi
    private val gate: AskAgainApi? get() = api as? AskAgainApi

    /** The ask the prompt was shown for, by its use and item; null when no ask is on show. */
    private var prompted: Pair<SecretUse, String?>? = null

    /**
     * The ask whose key went: the account, the ask by its use and item, and its count of wrong answers as last seen.
     * [answered]: the master password was handed to it from here, and no wrong answer was counted since.
     */
    private class Gone(val accountId: String, val use: SecretUse, val itemId: String?, var wrongTries: Int) {
        var answered = false
    }

    private var gone: Gone? = null

    /** The ask the key-gone line is said with, by its use and item, while it is on show. */
    private var lineFor: Pair<SecretUse, String?>? = null

    /** The yes on offer now; null when there is no offer. */
    private var offered: AskKeyYes? = null

    /** Call on every snapshot. */
    fun onSnapshot(s: AppSnapshot) {
        val accountId = s.account?.takeIf { s.phase == AppPhase.UNLOCKED }?.accountId
        val asking = s.ask as? AskState.Asking
        val which = asking?.let { it.use to it.itemId }
        if (offered != null && offered?.accountId != accountId) offered = null
        if (turning != null && turning?.accountId != accountId) turning = null
        if (which != lineFor || accountId == null) lineFor = null
        gone?.let { g ->
            when {
                g.accountId != accountId -> gone = null
                asking == null -> {
                    gone = null
                    if (g.answered) offerAfterYes(s, g.accountId)
                }
                which != (g.use to g.itemId) -> gone = null
                // A wrong master password was counted: the ask stays, and only a right answer to it can still offer.
                asking.wrongTries != g.wrongTries -> {
                    g.wrongTries = asking.wrongTries
                    g.answered = false
                }
            }
        }
        if (asking == null) prompted = null
        shown.update { it.copy(keyGone = lineFor != null, offer = offered != null) }
        promptIfByFingerprint(accountId, asking)
    }

    private fun promptIfByFingerprint(accountId: String?, asking: AskState.Asking?) {
        val ask = fingerprint ?: return
        val gate = gate ?: return
        if (accountId == null || asking == null || asking.method != AskMethod.BIOMETRIC || !askDrawnHere(asking.use)) return
        val which = asking.use to asking.itemId
        if (prompted == which || shown.value.promptUp) return
        prompted = which
        shown.update { it.copy(promptUp = true) }
        scope.launchOvertakable {
            val result = try {
                ask.answer(gate, asking.use, accountId, asking.forExport, asking.opensGrace)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The prompt could not be shown or ended in a fault: this ask goes to the master password.
                gate.useMasterPasswordForAsk()
                FingerprintAskResult.BY_PASSWORD
            } finally {
                shown.update { it.copy(promptUp = false) }
            }
            if (result == FingerprintAskResult.KEY_GONE) keyWentFor(accountId, asking)
        }
    }

    private fun keyWentFor(accountId: String, asking: AskState.Asking) {
        val now = api.snapshot
        val on = now.ask as? AskState.Asking
        if (now.phase != AppPhase.UNLOCKED || now.account?.accountId != accountId || on == null) return
        if (on.use != asking.use || on.itemId != asking.itemId) return
        gone = Gone(accountId, on.use, on.itemId, on.wrongTries)
        lineFor = on.use to on.itemId
        shown.update { it.copy(keyGone = true) }
    }

    /** The master password is handed to the ask on show [s] from here. */
    fun passwordGiven(s: AppSnapshot) {
        val g = gone ?: return
        val asking = s.ask as? AskState.Asking
        if (asking == null || asking.use != g.use || asking.itemId != g.itemId) {
            gone = null
            return
        }
        g.wrongTries = asking.wrongTries
        g.answered = true
    }

    /** The ask was cancelled from here: no offer follows it. */
    fun cancelled() {
        gone = null
        lineFor = null
        shown.update { it.copy(keyGone = false) }
    }

    /**
     * The yes to the ask whose key went: the offer, where a yes would make fingerprint asks again (quick unlock on,
     * which needs a strong fingerprint or face, the app interface's ask key calls, the prompt at hand, and no key kept).
     */
    private fun offerAfterYes(s: AppSnapshot, accountId: String) {
        val account = s.account ?: return
        if (s.phase != AppPhase.UNLOCKED || account.accountId != accountId) return
        if (account.quickUnlock.state != QuickUnlockState.ON || fingerprint == null) return
        val keys = keys ?: return
        if (switch?.kept(keys, accountId) == true) return
        offered = AskKeyYes(accountId)
    }

    /** The yes on offer now, for the screens' "Turn on". */
    internal fun offeredYes(): AskKeyYes? = offered

    /** "Turn on" on the offer. */
    fun offerTurnOn() {
        offered?.let(::turnOnWith)
    }

    /** "Not now" on the offer, or the offer put away: nothing is made. */
    fun offerNotNow() {
        offered = null
        shown.update { it.copy(offer = false) }
    }

    /**
     * Makes the new ask key with [yes], once: only while [yes] is the yes on offer now, for the account that is open.
     * Any other (one from an earlier ask, one already used, one whose vault locked or account changed) makes nothing and
     * answers false. The key is made off the main thread and kept back on it, and only if no lock, sign-out or account
     * change came in between; else it is deleted. True when the making began.
     */
    internal fun turnOnWith(yes: AskKeyYes): Boolean {
        if (yes !== offered) return false
        offered = null
        shown.update { it.copy(offer = false) }
        val s = api.snapshot
        if (s.phase != AppPhase.UNLOCKED || s.account?.accountId != yes.accountId) return false
        val ask = fingerprint ?: return false
        val keys = keys ?: return false
        turning = yes
        scope.launchOvertakable {
            try {
                // The Keystore key is made off the main thread (StrongBox can take a second), then handed back here.
                val made = ask.makeKeyOffMain(yes.accountId)
                if (stillTurning(yes)) {
                    ask.turnOn(keys, yes.accountId, made)
                } else {
                    // A lock, a sign-out or an account change came while it was made: it is not kept.
                    ask.dropMade(yes.accountId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The key could not be made: nothing is kept, and the one yes is spent.
            } finally {
                if (turning === yes) turning = null
                reread()
            }
        }
        return true
    }

    /** The yes whose key is being made off the main thread now; a lock, a sign-out or an account change clears it. */
    private var turning: AskKeyYes? = null

    /** [yes] still stands, on the main thread after its key was made: nothing came in between, and its vault is open. */
    private fun stillTurning(yes: AskKeyYes): Boolean {
        val s = api.snapshot
        return turning === yes && s.phase == AppPhase.UNLOCKED && s.account?.accountId == yes.accountId
    }

    // ---- the Settings switch ----

    /** The switch for [s]'s open account: on or off as read now, or null where Settings draws no switch. */
    fun switchState(s: AppSnapshot): Boolean? {
        if (fingerprint == null) return null
        val sw = switch ?: return null
        val keys = keys ?: return null
        val account = s.account?.takeIf { s.phase == AppPhase.UNLOCKED } ?: return null
        if (account.quickUnlock.state != QuickUnlockState.ON) return null
        return try {
            sw.kept(keys, account.accountId)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * The switch turned on: its own master password ask comes first, always, and the key is made only on its yes. On
     * anything else (a cancel, a wrong answer, a lock, the ask's time running out) nothing is kept and the switch reads
     * off again.
     */
    fun turnOnFromSettings(s: AppSnapshot) {
        val sw = switch ?: return
        val keys = keys ?: return
        val accountId = s.account?.takeIf { s.phase == AppPhase.UNLOCKED }?.accountId ?: return
        scope.launchOvertakable {
            try {
                sw.askThenTurnOn(keys, accountId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            } finally {
                reread()
            }
        }
    }

    /** The switch turned off: at once, with no ask. The app interface forgets the key even if this phone's delete fails. */
    fun turnOffFromSettings(s: AppSnapshot) {
        val sw = switch ?: return
        val keys = keys ?: return
        val accountId = s.account?.takeIf { s.phase == AppPhase.UNLOCKED }?.accountId ?: return
        offSafely(sw::turnOff, keys, accountId)
        reread()
    }

    private fun offSafely(off: (AskKeyApi, String) -> Unit, keys: AskKeyApi, accountId: String) {
        try {
            off(keys, accountId)
        } catch (e: Exception) {
            keys.askKeyGoneForGood()
        }
    }

    private fun reread() = shown.update { it.copy(switchReads = it.switchReads + 1) }
}

/** The Settings switch's calls, made by the phone's fingerprint ask [ask]. */
internal class FingerprintAskSwitch(private val ask: FingerprintAsk) : FingerprintSwitch {
    override fun kept(keys: AskKeyApi, accountId: String): Boolean = ask.kept(keys, accountId)

    override suspend fun askThenTurnOn(keys: AskKeyApi, accountId: String): Boolean = ask.askThenTurnOn(keys, accountId)

    override fun turnOff(keys: AskKeyApi, accountId: String) = ask.turnOff(keys, accountId)
}

/**
 * [activity] is on screen: [model]'s fingerprint ask shows its prompt over it, and Settings draws its switch. The switch
 * reads whether the key is kept only while the vault is open, since the app interface answers false while it is locked.
 */
internal fun attachFingerprintAsk(model: TrustModel, activity: FragmentActivity) {
    val ask = FingerprintAsk(KeystoreAskSigner(activity.applicationContext), SystemAskPrompt(activity)::show)
    model.fingerprint.attach(activity, ask, FingerprintAskSwitch(ask))
}

/** [activity] is gone: no prompt is shown over it. */
internal fun detachFingerprintAsk(model: TrustModel, activity: FragmentActivity) = model.fingerprint.detach(activity)
