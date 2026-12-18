package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.AskKeyTurnOn
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.BiometricAnswer
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillRequester
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentGate
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256PublicKey
import io.silencelen.andvari.core.crypto.P256Spki
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The ask before a secret is shown or copied (and, on the phones, filled): the engine's side of
 * [io.silencelen.andvari.core.app.AskAgainApi], one per engine instance.
 *
 * Outside the grace a use puts [AskState.Asking] on show and waits; the yes (the master password, checked on this
 * device only) opens the grace and completes the action that waits. The grace is [GRACE_MS] from the yes on the
 * engine's monotonic clock, held in this instance's memory only and never extended by a use inside it; a lock, a
 * sign-out, an account switch, a close and turning the setting on end it. A lock while asking drops the waiting action
 * for good.
 *
 * Wrong answers are counted per account in the device's state, over restarts; the [LOCK_AFTER]th locks the vault, sets
 * [AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS] for the lock screen and allows the master password only (no quick
 * unlock), over restarts too. Only a correct master-password unlock clears the three ([clearAtPasswordUnlock]); a
 * quick unlock, a sign-in, a yes and a cancel never do. No rising delay: [AskState.Asking.waitUntilMs] stays null.
 *
 * The setting is kept per account in the device's state: off only while it holds [OFF]; missing or unreadable reads
 * on. It is never sent or synced.
 *
 * The ask is by fingerprint ([AskMethod.BIOMETRIC]) only on Android with quick unlock on, an ask key kept for the
 * account ([keepKey], in the device's secure state) and no master-password-only; by master password everywhere else,
 * and after "Use master password". A fingerprint ask hands out a challenge from the crypto provider ([challenge]), good
 * for one answer; the yes is a signature by the kept key over it, checked in [answerWithBiometric] and nowhere else.
 * No biometric answer is ever counted.
 *
 * The content's roads that hand out a secret go through it as their [ContentGate]: each answers only while the use
 * passes (inside the grace), an export's files only under the yes its opening asked for (that yes opens no grace), and a
 * fill unlock is the yes for the one fill it was started for ([fillOnePick]), opening no grace either.
 */
internal class EngineAsk(private val app: EngineAppApi) : ContentGate {
    private val born = kotlin.time.TimeSource.Monotonic.markNow()

    /**
     * An ask on show and what waits on it: [onYes] after the yes, [onDrop] when it goes without one. [opensGrace]: whether
     * its yes opens the grace (an export's does not). [turnsOn]: the ask before the fingerprint ask is turned on.
     * [forExport]: the ask before an export, marked so on show ([AskState.Asking.forExport]).
     */
    private class Waiting(
        val itemId: String?,
        val use: SecretUse,
        val onYes: () -> Unit,
        val onDrop: () -> Unit,
        val opensGrace: Boolean = true,
        val turnsOn: Boolean = false,
        val forExport: Boolean = false,
    ) {
        /** "Use master password" was chosen on this ask. */
        var byPassword = false
    }

    private var waiting: Waiting? = null

    /** The challenge handed out last and the ask it is for: good for one answer, void once another is made or that ask goes. */
    private class Issued(val ask: Waiting, val bytes: ByteArray)

    private var issued: Issued? = null

    /** The ask key last read, by its stored text: a stored key is read and checked once, not at every snapshot. */
    private var keyRead: Pair<String, P256PublicKey?>? = null

    /** When the last yes came, on the monotonic clock; null when no grace is open. Memory only. */
    private var yesAt: Long? = null

    /** The ask whose answer is being checked: another answer meanwhile is wiped unread. */
    private var checking: Waiting? = null

    /**
     * When a fill unlock opened the vault, on the monotonic clock: the yes for the one fill it was started for, taken by
     * that fill's pick within [GRACE_MS]; null once taken, lapsed or ended. Memory only.
     */
    private var oneFillAt: Long? = null

    /** The session the ask is in: one more at every [ended], so a pass from before a lock, a sign-out, a switch or a close is void. */
    private var session = 0L

    override fun monotonicMs(): Long = app.engine.clocks?.monotonicMs() ?: born.elapsedNow().inWholeMilliseconds

    // ---- what is kept on the device, per account ----

    /** The account the ask is for: the kept session's server and user, open or locked; null with none. */
    private fun account(): String? {
        if (!app.keeperReady) return null
        val s = app.keeper.session ?: return null
        return s.origin + " " + s.userId
    }

    private fun read(key: String): String? = try {
        app.engine.state.get(key)
    } catch (e: Exception) {
        UNREADABLE
    }

    private fun write(key: String, value: String?) {
        try {
            app.engine.state.set(key, value)
        } catch (e: Exception) {
            // A store that cannot be written keeps what it held: a setting still reads on. The wrong answers and the
            // ask lock are kept in memory too ([triesHeld], [lockedHeld]), so a failed write never sets the count back.
        }
    }

    /** The wrong answers counted per account in this process, whatever the store kept. Memory only. */
    private val triesHeld = HashMap<String, Int>()

    /** The accounts the ask locked in this process, whatever the store kept. Memory only. */
    private val lockedHeld = HashSet<String>()

    /**
     * The wrong answers counted for [account]: the larger of the stored count and the count held in memory; a stored
     * value that does not parse counts as one short of the lock.
     */
    private fun wrongTries(account: String): Int {
        val raw = read(WRONG_KEY + account)
        val stored = if (raw == null) 0 else raw.toIntOrNull()?.takeIf { it >= 0 } ?: (LOCK_AFTER - 1)
        return maxOf(stored, triesHeld[account] ?: 0)
    }

    private fun lockedByAsk(account: String): Boolean = account in lockedHeld || read(LOCKED_KEY + account) != null

    /** The setting of the account kept now: off only while this device keeps it off for it. */
    fun settingOn(): Boolean {
        val a = account() ?: return true
        return read(SETTING_KEY + a) != OFF
    }

    /** After the ask lock, until a correct master-password unlock: no quick unlock. */
    fun masterPasswordOnly(): Boolean = account()?.let(::lockedByAsk) == true

    /** A correct master-password unlock of the account kept now: the count, the notice and the master-password-only go. */
    fun clearAtPasswordUnlock() {
        val a = account() ?: return
        triesHeld.remove(a)
        lockedHeld.remove(a)
        write(WRONG_KEY + a, null)
        write(LOCKED_KEY + a, null)
    }

    // ---- the ask key: the public half of the phone's fingerprint key, per account in the device's secure state ----

    /**
     * The accounts whose ask key went for good in this process ([keyGoneForGood]), whatever the store kept. Memory only.
     * A store that cannot be written keeps the key it held; without this mark, a key turned off would still answer the
     * next ask by fingerprint, and if the phone's own key could not be deleted either, a signature would still open.
     * Only a new key kept ([keepKey], after its store write succeeded) takes the mark away.
     */
    private val goneHeld = HashSet<String>()

    /**
     * The ask key kept for the account kept now; null with none, with one that went for good in this process
     * ([goneHeld]), or with one that does not read back as a key.
     */
    private fun keptKey(): P256PublicKey? {
        val a = account() ?: return null
        if (a in goneHeld) return null
        val text = try {
            app.engine.secure.get(PUBLIC_KEY_KEY + a)
        } catch (e: Exception) {
            null
        } ?: return null
        keyRead?.let { (t, k) -> if (t == text) return k }
        return Bytes.fromB64Canonical(text)?.let(P256Spki::read).also { keyRead = text to it }
    }

    /** Quick unlock is on for the account kept now, as Settings shows it: available and turned on. */
    private fun quickOn(): Boolean = try {
        app.quick?.status()?.let { it.available && it.enrolled } == true
    } catch (e: Exception) {
        false
    }

    /**
     * The kept ask key when [w] is answered by fingerprint: only on Android, with quick unlock on, a key kept and no
     * master-password-only, and not after "Use master password". Null: [w] is answered by master password.
     */
    private fun fingerprintKey(w: Waiting): P256PublicKey? {
        if (w.byPassword || app.engine.platform != AppPlatform.ANDROID) return null
        val key = keptKey() ?: return null
        return if (!masterPasswordOnly() && quickOn()) key else null
    }

    private fun method(w: Waiting): AskMethod = if (fingerprintKey(w) != null) AskMethod.BIOMETRIC else AskMethod.PASSWORD

    /**
     * [io.silencelen.andvari.core.app.AskKeyApi.keepAskPublicKey]: the key [spki] holds, kept for the account kept now in
     * place of any earlier one, while its vault is open. False, and nothing kept, for anything but the strict SPKI of an
     * uncompressed P-256 point on the curve ([P256Spki.read]).
     */
    fun keepKey(spki: ByteArray): Boolean {
        val a = account() ?: return false
        if (!vaultOpen()) return false
        val key = P256Spki.read(spki) ?: return false
        try {
            app.engine.secure.set(PUBLIC_KEY_KEY + a, Bytes.toB64(P256Spki.write(key)))
        } catch (e: Exception) {
            return false
        }
        goneHeld.remove(a)
        keyChanged()
        return true
    }

    /**
     * [io.silencelen.andvari.core.app.AskKeyApi.askKeyGoneForGood]: the key of the account kept now goes. It is marked
     * gone in memory first ([goneHeld]), so it reads as gone even when the store cannot forget it.
     */
    fun keyGoneForGood() {
        val a = account() ?: return
        goneHeld.add(a)
        forget(PUBLIC_KEY_KEY + a)
        keyChanged()
    }

    /** The id of the account kept now ([io.silencelen.andvari.core.app.AccountSnapshot.accountId]); null with none open. */
    private fun keptAccountId(): String? {
        if (!app.keeperReady) return null
        val s = app.keeper.session ?: return null
        val open = app.keeper.established ?: return null
        if (open.origin != s.origin || open.userId != s.userId) return null
        return try {
            open.account.accountId(app.crypto)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * [io.silencelen.andvari.core.app.AskKeyApi.askToTurnOn]: null at once unless this is Android, the vault is open and
     * [accountId] is the account kept now. Otherwise the ask always goes on show, whatever the grace and the setting:
     * by master password from the start (so no challenge is handed out and no biometric answer is taken), its yes opening
     * no grace. The yes hands a new pass while the vault is still open for the same account in the same session.
     */
    fun askToTurnOn(accountId: String, onAnswer: (AskKeyTurnOn?) -> Unit) {
        val once = Once(onAnswer)
        val a = account()
        if (app.engine.platform != AppPlatform.ANDROID || a == null || !vaultOpen() || keptAccountId() != accountId) {
            return once.hand(null)
        }
        val at = session
        val w = Waiting(null, SecretUse.SHOW, onYes = {
            val still = vaultOpen() && session == at && account() == a && keptAccountId() == accountId
            once.hand(if (still) AskKeyTurnOn(a, at, monotonicMs(), this) else null)
        }, onDrop = { once.hand(null) }, opensGrace = false, turnsOn = true)
        w.byPassword = true
        putOnShow(w)
    }

    /**
     * [io.silencelen.andvari.core.app.AskKeyApi.keepTurnedOnKey]: [pass] is spent first, whatever follows; then the key is
     * kept as [keepKey] keeps it, only when [pass] was made here, in this session, for the account kept now, less than
     * [TURN_ON_PASS_MS] ago, and the vault is open.
     */
    fun keepTurnedOnKey(pass: AskKeyTurnOn, spki: ByteArray): Boolean {
        if (pass.spent) return false
        pass.spent = true
        if (pass.issuer !== this || pass.session != session) return false
        val now = monotonicMs()
        if (now < pass.madeAtMs || now - pass.madeAtMs >= TURN_ON_PASS_MS) return false
        if (account() != pass.account) return false
        if (!vaultOpen()) return false
        return keepKey(spki)
    }

    /** [io.silencelen.andvari.core.app.AskKeyApi.askPublicKeyKept]: [accountId] is the account kept now and its key is kept. */
    fun publicKeyKept(accountId: String): Boolean = keptAccountId() == accountId && keptKey() != null

    /** The account [userId] at [origin] is gone from this device (its sign-out, its removal, its server forgotten): its key goes. */
    fun keyGoneWith(origin: String, userId: String) = forget("$PUBLIC_KEY_KEY$origin $userId")

    /** [origin] is forgotten: the key of every account there goes, as far as the store can list them. */
    fun keysGoneAt(origin: String) {
        val names = try {
            app.engine.secure.keys()
        } catch (e: Exception) {
            null
        } ?: return
        for (n in names) if (n.startsWith("$PUBLIC_KEY_KEY$origin ")) forget(n)
    }

    private fun forget(name: String) {
        issued = null
        try {
            app.engine.secure.set(name, null)
        } catch (e: Exception) {
            // A store that cannot be written keeps the key; a yes by fingerprint still needs its signature.
        }
    }

    /** A key kept or gone: the challenge out is void, and the ask on show shows its method now. */
    private fun keyChanged() {
        issued = null
        if (waiting != null) app.publish()
    }

    // ---- the snapshot ----

    fun onShow(): AskState? {
        val w = waiting ?: return null
        if (app.phase != AppPhase.UNLOCKED) return null
        return AskState.Asking(w.itemId, w.use, method(w), account()?.let(::wrongTries) ?: 0, null, w.turnsOn, w.forExport, w.opensGrace)
    }

    fun notice(): AskNotice? =
        if (app.phase == AppPhase.LOCKED && masterPasswordOnly()) AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS else null

    // ---- the gate ----

    private fun vaultOpen(): Boolean = app.phase == AppPhase.UNLOCKED && app.vault?.closed == false

    private fun graceOpen(): Boolean {
        val at = yesAt ?: return false
        val now = monotonicMs()
        return now >= at && now - at < GRACE_MS
    }

    private fun asksFills(): Boolean = app.engine.platform == AppPlatform.ANDROID || app.engine.platform == AppPlatform.IOS

    private fun passesNow(use: SecretUse): Boolean = !settingOn() || (use == SecretUse.FILL && !asksFills()) || graceOpen()

    private fun reader(): ContentController.Asked? = (app.content as? EngineVaultContent)?.asked

    private class Once<T>(private val onResult: (T?) -> Unit) {
        private var done = false

        fun hand(value: T?) {
            if (done) return
            done = true
            onResult(value)
        }
    }

    /**
     * [value] for [use] of the secret of [itemId], handed to [onResult] once: at once inside the grace (or with the setting
     * off, or for a fill this platform does not ask), otherwise after the yes; null on a cancel, a lock, a sign-out, a
     * switch, a later ask in its place, or a vault that is not open. [value] runs only then, never before the yes.
     */
    private fun <T> gated(itemId: String?, use: SecretUse, value: () -> T?, onResult: (T?) -> Unit) {
        val once = Once(onResult)
        val safely: () -> T? = {
            if (!vaultOpen()) {
                null
            } else {
                try {
                    value()
                } catch (e: Exception) {
                    null
                }
            }
        }
        if (use == SecretUse.SETTING_OFF || !vaultOpen()) return once.hand(null)
        if (passesNow(use)) return once.hand(safely())
        putOnShow(Waiting(itemId, use, onYes = { once.hand(safely()) }, onDrop = { once.hand(null) }))
    }

    private fun putOnShow(w: Waiting) {
        val earlier = waiting
        waiting = w
        issued = null
        app.publish()
        earlier?.onDrop?.invoke()
    }

    fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) =
        gated(itemId, use, { reader()?.secret(itemId, field) }, onResult)

    fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) =
        gated(itemId, use, { reader()?.oneTimeCode(itemId) }, onResult)

    fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) =
        gated(itemId, use, { reader()?.historyPassword(itemId, rev) }, onResult)

    fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) =
        gated(null, use, { reader()?.pendingSavePassword(saveId) }, onResult)

    // ---- the content's roads ([ContentGate]) ----

    override fun passes(use: SecretUse): Boolean = use != SecretUse.SETTING_OFF && vaultOpen() && passesNow(use)

    override fun askForExport(onAnswer: (Boolean) -> Unit) {
        if (!vaultOpen()) return onAnswer(false)
        if (!settingOn()) return onAnswer(true)
        putOnShow(Waiting(null, SecretUse.SHOW, onYes = { onAnswer(vaultOpen()) }, onDrop = { onAnswer(false) }, opensGrace = false, forExport = true))
    }

    override fun askToShow(itemId: String, onAnswer: (Boolean) -> Unit) {
        if (!vaultOpen()) return onAnswer(false)
        if (passesNow(SecretUse.SHOW)) return onAnswer(true)
        putOnShow(Waiting(itemId, SecretUse.SHOW, onYes = { onAnswer(vaultOpen()) }, onDrop = { onAnswer(false) }))
    }

    // ---- the phone's fill: one pick ----

    /**
     * A fill unlock opened the vault: it is the yes for the one fill it was started for (asked only where fills are),
     * bound to [requester]: only a pick by the same requester takes it. An unlock that names none binds null, which only
     * the two-argument [fillOnePick] takes.
     */
    fun fillUnlocked(requester: FillRequester?) {
        // A requester whose package is blank (a structure that named no app) binds nothing: no pick takes its one fill.
        val binds = requester == null || requester.appPackage.isNotBlank()
        oneFillAt = if (asksFills() && binds) monotonicMs() else null
        oneFillFor = if (binds) requester else null
    }

    /** Who the one fill of [oneFillAt] is for: the requester its fill unlock named, or null. Memory only. */
    private var oneFillFor: FillRequester? = null

    /**
     * The one fill a fill unlock was started for, taken now by a pick for [requester]: true once, within [GRACE_MS] of that
     * unlock, and only for the requester it is bound to. A pick for another requester neither takes nor voids it.
     */
    private fun takeOneFill(requester: FillRequester?): Boolean {
        val at = oneFillAt ?: return false
        if (requester != oneFillFor) return false
        if (requester != null && requester.appPackage.isBlank()) return false
        oneFillAt = null
        oneFillFor = null
        val now = monotonicMs()
        return now >= at && now - at < GRACE_MS
    }

    /**
     * One pick for a fill by [requester]: [onResult] hears [read] once, at once when the one fill bound to that requester
     * covers it, otherwise as [gated] hands it for the FILL ask. [read] runs only then.
     */
    private fun <T> onePick(itemId: String, requester: FillRequester?, read: () -> T?, onResult: (T?) -> Unit) {
        if (vaultOpen() && takeOneFill(requester)) {
            return onResult(
                try {
                    read()
                } catch (e: Exception) {
                    null
                },
            )
        }
        gated(itemId, SecretUse.FILL, read, onResult)
    }

    /**
     * One pick of the login [itemId] for a fill by [requester], as the phone's value gate makes it: [onResult] hears its
     * values once, at once for the one fill a fill unlock bound to that requester, inside the grace, or where fills are
     * not asked; otherwise after the FILL ask's yes; null when the ask ends with no yes or the login is gone. The values
     * are read only then. A pick for another requester asks, and leaves the one fill in place.
     */
    fun fillOnePick(itemId: String, requester: FillRequester?, onResult: (FillCredential?) -> Unit) =
        onePick(itemId, requester, { reader()?.fillCredential(itemId, recorded = true) }, onResult)

    /**
     * [fillOnePick] for the card [itemId]: the whole card, once, on the same terms. The one fill is taken by the first
     * pick by its requester, a login's or a card's.
     */
    fun fillOneCardPick(itemId: String, requester: FillRequester?, onResult: (io.silencelen.andvari.core.client.CardData?) -> Unit) =
        onePick(itemId, requester, { reader()?.fillCard(itemId, recorded = true) }, onResult)

    /**
     * The pick of a fill unlock that named no requester: [fillOnePick] with requester null. Null binds only null, so the
     * one fill of an unlock that named a requester does not cover it.
     */
    fun fillOnePick(itemId: String, onResult: (FillCredential?) -> Unit) = fillOnePick(itemId, null, onResult)

    /**
     * A kit held at its reveal shown again in the same session ([EngineKit.askBeforeShowingHeldReveal]): true when it may
     * come back now; otherwise the ask goes on show (a show, no item), the kit stays held, and [resume] runs after the yes.
     */
    fun beforeHeldReveal(resume: () -> Unit): Boolean {
        if (!vaultOpen()) return false
        if (passesNow(SecretUse.SHOW)) return true
        putOnShow(Waiting(null, SecretUse.SHOW, onYes = { if (vaultOpen()) resume() }, onDrop = {}))
        return false
    }

    // ---- the answers ----

    fun answerWithPassword(password: CharArray) {
        // A copy of its own before this returns: the caller may zero its array at once, and it is never read again.
        val copy = password.copyOf()
        password.fill('\u0000')
        val w = waiting
        val account = account()
        if (w == null || checking != null || account == null || !vaultOpen()) {
            copy.fill('\u0000')
            return
        }
        checking = w
        app.scope.launch {
            val right = try {
                withContext(app.engine.work) { app.keeper.passwordOpensHeldWrap(copy) }
            } catch (e: Exception) {
                null
            } finally {
                copy.fill('\u0000')
                if (checking === w) checking = null
            }
            answered(w, account, right)
        }
    }

    /**
     * [io.silencelen.andvari.core.app.AskAgainApi.askChallenge]: a new challenge from the crypto provider for the ask on
     * show while it is by fingerprint, in place of the one handed out before (now void); null otherwise.
     */
    fun challenge(): AskChallenge? {
        val w = waiting
        if (w == null || app.phase != AppPhase.UNLOCKED || fingerprintKey(w) == null) {
            issued = null
            return null
        }
        val crypto = app.crypto
        val made = AskChallenge(crypto.randomBytes(32))
        issued = Issued(w, made.bytes())
        return made
    }

    /**
     * [io.silencelen.andvari.core.app.AskAgainApi.answerAskWithBiometric], the one place a biometric answer is checked.
     * [result] must answer the challenge handed out last, for the ask on show while it is by fingerprint; that challenge
     * is spent by this answer, whatever comes of it. The key's use on the challenge must give a signature that verifies
     * with the ask key kept for the account: then it is the yes, as a right master password is. Anything else (another
     * challenge, a key that cannot be used, a signature that does not verify) opens nothing, leaves the ask on show and
     * counts nothing.
     */
    fun answerWithBiometric(result: BiometricAnswer) {
        val out = issued ?: return
        val named = try {
            result.challenge.bytes()
        } catch (e: Exception) {
            return
        }
        val current = out.bytes
        if (!Bytes.ctEquals(named, current)) return
        // A challenge answers once: spent before the key is used, whatever follows.
        issued = null
        val w = out.ask
        val key = fingerprintKey(w)
        if (key == null || waiting !== w || checking != null || !vaultOpen()) return
        val verified = try {
            val signature = result.useKey(current.copyOf())
            key.verify(current, signature)
        } catch (e: Throwable) {
            false
        }
        if (verified) yesTo(w)
    }

    /** "Use master password" on a fingerprint ask: the ask stays, answered by master password; its challenge is void. */
    fun usePassword() {
        val w = waiting ?: return
        issued = null
        if (w.byPassword) return
        w.byPassword = true
        app.publish()
    }

    /** The yes to [w], by master password or by fingerprint: the grace opens and the action that waits completes. */
    private fun yesTo(w: Waiting) {
        if (waiting !== w || !vaultOpen()) return
        waiting = null
        issued = null
        if (w.opensGrace) yesAt = monotonicMs()
        app.publish()
        w.onYes()
    }

    private fun answered(w: Waiting, account: String, right: Boolean?) {
        when (right) {
            // Nothing could be judged here: no yes, nothing counted, the ask stays.
            null -> app.publish()
            true -> yesTo(w)
            false -> {
                val tries = wrongTries(account) + 1
                triesHeld[account] = tries
                write(WRONG_KEY + account, tries.toString())
                if (tries < LOCK_AFTER) return app.publish()
                lockedHeld += account
                write(LOCKED_KEY + account, LOCKED)
                if (app.phase == AppPhase.UNLOCKED && account() == account) {
                    // Every waiting action ends with nothing first, then the vault locks. The lock is posted behind
                    // that end, so an action resumed by its nothing still finds the vault open for its own last steps.
                    // One that asks again in between meets a new ask with no grace open and master password only, and
                    // the lock ends that ask with nothing.
                    ended()
                    app.scope.launch { if (app.phase == AppPhase.UNLOCKED && account() == account) app.lock() }
                } else {
                    ended()
                    app.publish()
                }
            }
        }
    }

    fun cancel() {
        val w = waiting ?: return
        waiting = null
        issued = null
        app.publish()
        w.onDrop()
    }

    /**
     * The setting: off is asked first (even inside a grace), and kept only after the yes; on at once, ending the grace,
     * and taking away only a waiting ask to turn it off.
     */
    fun setAskAgain(on: Boolean) {
        val a = account() ?: return
        if (on) {
            write(SETTING_KEY + a, null)
            yesAt = null
            val w = waiting?.takeIf { it.use == SecretUse.SETTING_OFF }
            if (w != null) waiting = null
            app.publish()
            w?.onDrop?.invoke()
            return
        }
        if (!settingOn() || !vaultOpen()) return
        putOnShow(Waiting(null, SecretUse.SETTING_OFF, onYes = {
            if (account() == a) write(SETTING_KEY + a, OFF)
            app.publish()
        }, onDrop = {}))
    }

    /** The session ends (a lock, a sign-out, a switch, a close): the grace ends and the waiting action is dropped for good. */
    fun ended() {
        session++
        yesAt = null
        oneFillAt = null
        oneFillFor = null
        checking = null
        issued = null
        val w = waiting ?: return
        waiting = null
        w.onDrop()
    }

    companion object {
        const val GRACE_MS = 30_000L
        const val LOCK_AFTER = 5

        /** How long a pass to turn the fingerprint ask on stays good after its yes, on the same clock as the grace. */
        const val TURN_ON_PASS_MS = 120_000L

        /** Device-state keys, each followed by the account (server and user). */
        internal const val SETTING_KEY = "askAgain.setting."
        private const val WRONG_KEY = "askAgain.wrong."
        private const val LOCKED_KEY = "askAgain.locked."

        /** Secure-state key, followed by the account: the ask key as the base64url of its SPKI. */
        private const val PUBLIC_KEY_KEY = "askAgain.publicKey."

        private const val OFF = "off"
        private const val LOCKED = "locked"

        /** What a store that throws on a read reads as: never [OFF], never a count. */
        private const val UNREADABLE = "\u0000"
    }
}
