package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KitApi
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitDocument
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.account.WireAccountSettings
import io.silencelen.andvari.core.client.onboard.KitConfirm
import io.silencelen.andvari.core.client.onboard.RevealedKit
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.launch

/**
 * The first part of the device-state key under which a recovery kit made in Settings is kept on the device for at most
 * a day (`<prefix><origin>|<userId>`). A platform that keeps that record apart from the rest of its device state, in a
 * place backups and roaming profiles skip, tells it by this prefix.
 */
const val KEPT_KIT_KEY_PREFIX = "ovh.kit.held|"

/**
 * The recovery kit's capture gate (§10) over the engine's [RevealedKit] and `confirmKit`: reveal, "Type groups …",
 * and the server's record of the confirmation. One kit is on show at a time, in the entry journey ([inEntry]) or in
 * Settings. Its secret is readable only on the reveal step and is wiped once the kit is confirmed or left.
 */
internal class EngineKit(private val app: EngineAppApi) : KitApi {
    private class Showing(
        var reason: KitReason,
        val email: String,
        val instance: InstanceLabel,
        val origin: String,
        val inEntry: Boolean,
        val onDone: () -> Unit,
    ) {
        var kit: RevealedKit? = null
        var step: KitStep = KitStep.MAKING
        var groups: List<Int> = emptyList()
        var failed: Int = 0
        var screen: KitScreen? = null
        var madeAtMs: Long = 0L

        /** Shown with a refusal: no session holds the account, so the confirm is checked here only ([KitScreen.notKeptLine]). */
        var notKept: io.silencelen.andvari.core.app.CopyKey? = null

        /** This kit was made while a kit shown here before was never confirmed at the server ([KitScreen.earlierKitVoidLine]). */
        var replacesShown = false

        /** Published at least once while the app was on show ([EngineAppApi.away] false): it may have been seen. */
        var seen = false

        /** Three wrong entries voided the kit on show: the step is [KitStep.NOT_MADE] until a new kit is made. */
        var checkFailed = false

        /** This kit was made after three wrong entries voided the one before ([KitScreen.earlierKitVoidLine]). */
        var afterThreeWrong = false

        /** This kit came back, on its reveal or its check, after it was held ([KitScreen.resumedLine]). */
        var resumed = false

        /** Made in Settings: also after another device's newer kit voided it and it was made again here. */
        val fromSettings = reason == KitReason.MADE_IN_SETTINGS

        /**
         * A Settings kit whose check cannot be told to the server: the server took it but its id did not read here, or the
         * answer was lost after the request left. Its check is made on this device only ([confirmHere]), and it is never
         * held across a lock ([keeps]): the kept "kit confirmed" stays as the server left it, so the next unlock asks for a
         * fresh kit where the server holds none confirmed.
         */
        var checkHere = false

        /** On the reveal, before anything else: how things stand at the server for [checkHere] ([KitScreen.earlierKitVoidLine]). */
        var serverLine: io.silencelen.andvari.core.app.CopyKey? = null

        fun wipe() {
            kit?.wipe()
            kit = null
        }
    }

    private var showing: Showing? = null

    /** The kit screen on show in the entry journey, or null. */
    val entryScreen: KitScreen? get() = showing?.takeIf { it.inEntry }?.screen

    /** The origin of the account whose kit is on show in the entry journey, or null. */
    val entryOrigin: String? get() = showing?.takeIf { it.inEntry }?.origin

    /** The kit screen on show in Settings, or null. */
    fun accountKit(): KitScreen? = showing?.takeIf { !it.inEntry }?.screen

    /**
     * A kit of a committed change is on show in the journey with the keeper's refusal ([showNotKept]): the account's only
     * kit. The end, the sign-out or the removal of another account kept here leaves it on show; a lock wipes it, and the
     * screen after says so ([io.silencelen.andvari.core.app.AppSnapshot.kitWiped]).
     */
    val notKeptOnShow: Boolean get() = showing?.let { it.inEntry && it.notKept != null && it.kit != null } == true

    /** For the kit of [notKeptOnShow]: (whether it came after a recovery, its account's address); null when none is on show. */
    fun notKeptRoad(): Pair<Boolean, String>? = showing?.takeIf { it.inEntry && it.notKept != null && it.kit != null }?.let {
        (it.reason != KitReason.FIRST_KIT) to it.email
    }

    /** With [notKeptRoad]: the server of the kit's account. */
    fun notKeptOrigin(): String? = showing?.takeIf { it.inEntry && it.notKept != null && it.kit != null }?.origin

    /** The kit on show was published while the app was on show (or no kit is on show). */
    val shownSeen: Boolean get() = showing?.seen != false

    /** The app is on show again: a kit on show now is seen. */
    fun seenNow() {
        showing?.seen = true
    }

    /** Show [kit], made by a registration or a recovery commit, on its reveal step. [onDone] runs once it is confirmed. */
    fun show(kit: RevealedKit, reason: KitReason, email: String, instance: InstanceLabel, origin: String, inEntry: Boolean, onDone: () -> Unit) {
        drop()
        val s = Showing(reason, email, instance, origin, inEntry, onDone)
        s.kit = kit
        s.step = KitStep.REVEAL
        s.madeAtMs = app.engine.clock()
        showing = s
        markShown(s)
        remake(s)
    }

    /**
     * Show [kit], which a commit made at the server although this device then refused the session (the engine handed it
     * up with the refusal), on its reveal step with [line]. The server holds a piece of it and the old kit is dead, so it
     * is never dropped unshown: it is wiped only once the person typed its groups ([confirmKit], checked here, as no
     * session can tell the server), or left. [onDone] runs after that confirmation.
     */
    fun showNotKept(kit: RevealedKit, reason: KitReason, line: io.silencelen.andvari.core.app.CopyKey, email: String, instance: InstanceLabel, origin: String, onDone: () -> Unit) {
        drop()
        val s = Showing(reason, email, instance, origin, inEntry = true, onDone)
        s.kit = kit
        s.notKept = line
        s.step = KitStep.REVEAL
        s.madeAtMs = app.engine.clock()
        showing = s
        markShown(s)
        remake(s)
    }

    /**
     * A sign-in found the kit never saved (§10): make a fresh one now with [password] (taken: wiped here), then show
     * it. When that fails the screen is on [KitStep.NOT_MADE] and [retryKit] asks for the password again. The vault
     * stays shut until a kit is confirmed.
     */
    suspend fun make(password: CharArray, reason: KitReason, email: String, instance: InstanceLabel, origin: String, inEntry: Boolean, onDone: () -> Unit): KitConfirmResult {
        drop()
        val s = Showing(reason, email, instance, origin, inEntry, onDone)
        showing = s
        remake(s)
        return rotate(s, password)
    }

    /** Leave the kit: its secret and any held password are wiped, and so is a check held across a lock ([dropAtLock]). */
    fun drop() {
        showing?.wipe()
        showing = null
        dropHeld()
    }

    /**
     * A kit made in Settings is kept on the device, in the engine's device state under [heldKey], from its making until it
     * ends: first at its reveal, then, once it is taken on to its check, at the check. One record per account, rewritten
     * from the one form to the other; nothing brings the reveal back once the check began.
     *
     * At the reveal the record is `r1|<pieceId>|<madeAtMs>|<sealed>`, and the sealed part holds the time the kit was made,
     * the account ID and the kit's secret only; the groups, the QR text and the page are drawn again from the secret, in
     * memory, when it comes back. At the check it is `1|<pieceId>|<madeAtMs>|<sealed>`, and the sealed part holds only what
     * the check needs (the time made, the account ID, the groups asked, the wrong entries so far, the secret; never the
     * groups' text or the QR text). Both are sealed under the account's own vault key, the UVK, which a lock wipes and only
     * an unlock with the master password brings back. Their AD binds the server, the account, the kit's piece and the time
     * made, under a label of their own ([Ad.heldKitReveal], [Ad.heldKit]), so a record moved to another account or server,
     * a stored time moved on, or one form passed off as the other does not open, and the time inside is checked again.
     * One record at a time: every new kit removes the others.
     */
    private fun keeps(s: Showing): Boolean =
        s.fromSettings && (s.step == KitStep.REVEAL || s.step == KitStep.CONFIRM) && s.notKept == null && !s.checkHere && s.kit != null

    /** The wait before a held kit's day ends; a test hands its own. */
    internal var wait: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }

    /**
     * The ask before a kit held at its reveal is shown again inside the same unlocked session ([resumeHeldKit]): that is
     * a show of a secret, so it passes the same ask as any other secret shown ([EngineAsk.beforeHeldReveal]). This is the
     * one place that ask plugs in. True: it comes back now. False keeps the kit held and shows nothing; when the ask went
     * on show, the function it was handed runs after the yes and brings the kit back. The kit that comes back at an
     * unlock does not pass here: the unlock itself is the yes.
     */
    internal var askBeforeShowingHeldReveal: (afterTheYes: () -> Unit) -> Boolean = { true }

    private var expiry: kotlinx.coroutines.Job? = null

    /** The sealed part of the check kept on the device for the account open now, or null. */
    internal val heldSealed: ByteArray?
        get() = heldRecordNow()?.let { runCatching { io.silencelen.andvari.core.crypto.Bytes.fromB64(it.sealed) }.getOrNull() }

    /** A kit's secret is in memory in the clear (a kit is on show). */
    internal val holdsKitInTheClear: Boolean get() = showing?.kit != null

    private class Record(val atReveal: Boolean, val pieceId: String, val madeAtMs: Long, val sealed: String)

    private fun parse(text: String?): Record? {
        val p = text?.split('|') ?: return null
        if (p.size != 4 || (p[0] != CHECK_FORM && p[0] != REVEAL_FORM)) return null
        val made = p[2].toLongOrNull() ?: return null
        return Record(p[0] == REVEAL_FORM, p[1], made, p[3])
    }

    private fun state(): io.silencelen.andvari.core.client.DeviceState = app.engine.state

    /** Every record of a held check on this device. */
    private fun heldKeys(): List<String> = runCatching { state().keys()?.filter { it.startsWith(HELD_KEY) } }.getOrNull().orEmpty()

    /** The record for the kept session's account and server, or null. */
    private fun heldRecordNow(): Record? {
        val s = runCatching { app.keeper.session }.getOrNull() ?: return null
        return parse(runCatching { state().get(heldKey(s.origin, s.userId)) }.getOrNull())
    }

    /** [io.silencelen.andvari.core.app.AccountSnapshot.heldKitWaiting]: a check is kept for this account and none is on show. */
    fun heldWaiting(): Boolean = showing == null && heldRecordNow() != null

    /** [io.silencelen.andvari.core.app.AccountSnapshot.heldKitAtReveal]: the kit kept for this account is at its reveal. */
    fun heldAtReveal(): Boolean = showing == null && heldRecordNow()?.atReveal == true

    /** The check kept on the device goes: every record of one is removed, and its day's wait ends. */
    fun dropHeld() {
        expiry?.cancel()
        expiry = null
        val s = runCatching { app.keeper.session }.getOrNull()
        val keys = heldKeys() + listOfNotNull(s?.let { heldKey(it.origin, it.userId) })
        // Only where a record is: nothing is written where none is kept.
        for (k in keys.distinct()) runCatching { if (state().get(k) != null) state().set(k, null) }
    }

    /**
     * Keep [s] on the device ([keeps]), sealed under the account's key while it is here: at its making (the reveal), at the
     * check's start and after each wrong entry. False when it could not be kept (no keys, a seal or a write that failed):
     * the kit then holds in memory only, and a lock or a close wipes it.
     */
    private fun keep(s: Showing): Boolean {
        if (!keeps(s)) return false
        // Where the kit cannot be sealed now, the record written before goes too: an older form left behind would bring
        // the reveal back after the check began, or a lower count of wrong entries.
        val kit = s.kit ?: return false.also { dropHeld() }
        val est = app.keeper.established?.takeIf { it.origin == s.origin } ?: return false.also { dropHeld() }
        val atReveal = s.step == KitStep.REVEAL
        val plain = if (atReveal) revealPlaintext(s, kit) else plaintext(s, kit)
        return try {
            val ad = if (atReveal) Ad.heldKitReveal(s.origin, est.userId, kit.pieceId, s.madeAtMs)
            else Ad.heldKit(s.origin, est.userId, kit.pieceId, s.madeAtMs)
            val sealed = est.account.uvk.use { k -> io.silencelen.andvari.core.crypto.Envelope.seal(app.crypto, k, plain, ad) }
            val form = if (atReveal) REVEAL_FORM else CHECK_FORM
            val record = form + "|" + kit.pieceId + "|" + s.madeAtMs + "|" + io.silencelen.andvari.core.crypto.Bytes.toB64(sealed)
            sealed.fill(0)
            val key = heldKey(s.origin, est.userId)
            for (k in heldKeys()) if (k != key) state().set(k, null)
            state().set(key, record)
            expireAt(s.madeAtMs)
            true
        } catch (e: Exception) {
            // The keys went, the seal failed, or the device state could not be written: nothing is kept on the device.
            runCatching { state().set(heldKey(s.origin, est.userId), null) }
            false
        } finally {
            plain.fill(0)
        }
    }

    /** The sealed part's plaintext: time made (8 bytes), wrong entries, the groups asked, the account ID, then the secret. */
    private fun plaintext(s: Showing, kit: RevealedKit): ByteArray {
        val id = kit.accountId.encodeToByteArray()
        val out = ByteArray(8 + 1 + 1 + s.groups.size + 1 + id.size + kit.secret.size)
        var i = 0
        for (b in 7 downTo 0) out[i++] = (s.madeAtMs ushr (8 * b)).toByte()
        out[i++] = s.failed.toByte()
        out[i++] = s.groups.size.toByte()
        for (g in s.groups) out[i++] = g.toByte()
        out[i++] = id.size.toByte()
        id.copyInto(out, i)
        i += id.size
        kit.secret.copyInto(out, i)
        return out
    }

    /** The sealed part's plaintext at the reveal: time made (8 bytes), the account ID, then the secret; nothing else. */
    private fun revealPlaintext(s: Showing, kit: RevealedKit): ByteArray {
        val id = kit.accountId.encodeToByteArray()
        val out = ByteArray(8 + 1 + id.size + kit.secret.size)
        var i = 0
        for (b in 7 downTo 0) out[i++] = (s.madeAtMs ushr (8 * b)).toByte()
        out[i++] = id.size.toByte()
        id.copyInto(out, i)
        i += id.size
        kit.secret.copyInto(out, i)
        return out
    }

    /** The day of the check kept now ends at [madeAtMs] + [HELD_CHECK_MS]: then its record is removed, locked or not. */
    private fun expireAt(madeAtMs: Long) {
        expiry?.cancel()
        expiry = app.scope.launch {
            // The wall clock decides; the wait only wakes the check (bounded: a clock set back waits again, at most a few times).
            repeat(8) {
                val left = madeAtMs + HELD_CHECK_MS - app.engine.clock()
                if (left < 0) {
                    expiry = null
                    dropExpired()
                    return@launch
                }
                wait(left + 1)
            }
        }
    }

    /** Every record whose day is over (or whose time made is after now) is removed. */
    fun dropExpired() {
        val now = app.engine.clock()
        for (k in heldKeys()) {
            val r = parse(runCatching { state().get(k) }.getOrNull())
            if (r == null || now < r.madeAtMs || now - r.madeAtMs > HELD_CHECK_MS) runCatching { state().set(k, null) }
        }
        app.publish()
    }

    /** At the engine's start: a record past its day goes before anything else; one still within it waits for its end. */
    fun started() {
        val now = app.engine.clock()
        var soonest: Long? = null
        for (k in heldKeys()) {
            val r = parse(runCatching { state().get(k) }.getOrNull())
            if (r == null || now < r.madeAtMs || now - r.madeAtMs > HELD_CHECK_MS) runCatching { state().set(k, null) }
            else soonest = minOf(soonest ?: r.madeAtMs, r.madeAtMs)
        }
        soonest?.let { expireAt(it) }
    }

    /**
     * A lock or a close: the kit on show goes, as [drop], except that a Settings kit at its reveal or its check stays kept
     * on the device (written again now, while the account's key is here). Any other kit is wiped as before. With no kit
     * on show, a kit kept before stays.
     */
    fun dropAtLock() {
        val s = showing ?: return
        if (!keeps(s) || !keep(s)) dropHeld()
        s.wipe()
        showing = null
    }

    override fun setKitAside(screen: io.silencelen.andvari.core.app.KitScreen): io.silencelen.andvari.core.app.KitAside {
        val s = on(screen)?.takeIf { !it.inEntry && it.fromSettings && it.notKept == null && !it.checkHere && it.kit != null }
            ?: return io.silencelen.andvari.core.app.KitAside.NOT_ASIDE
        val held = when (s.step) {
            KitStep.CONFIRM -> io.silencelen.andvari.core.app.KitAside.CHECK_HELD
            KitStep.REVEAL -> io.silencelen.andvari.core.app.KitAside.REVEAL_HELD
            else -> return io.silencelen.andvari.core.app.KitAside.NOT_ASIDE
        }
        // Held exactly as a lock holds it: sealed on the device, nothing of it left in memory.
        if (!keep(s)) return io.silencelen.andvari.core.app.KitAside.NOT_ASIDE
        s.wipe()
        showing = null
        app.publish()
        return held
    }

    override fun resumeHeldKit(): KitConfirmResult {
        if (showing != null) return KitConfirmResult.STALE
        val est = app.keeper.established ?: return KitConfirmResult.STALE
        val email = app.accountEmail ?: est.emailNorm
        val label = app.labelFor(est.origin) ?: return KitConfirmResult.STALE
        // A kit held at its reveal shown again inside the session is a show of a secret: it passes the ask first, and a
        // refused ask leaves it held and shows nothing.
        val atReveal = parse(runCatching { state().get(heldKey(est.origin, est.userId)) }.getOrNull())?.atReveal == true
        if (atReveal && !askBeforeShowingHeldReveal { resumeHeldKit() }) return KitConfirmResult.STALE
        return if (resume(email, label, inEntry = false) {}) KitConfirmResult.DONE else KitConfirmResult.STALE
    }

    /**
     * At an unlock that asks for a kit before the vault: the kit held across the lock comes back on show in the journey,
     * on the step it was held at (its reveal or its check) for the same kit, when it is this account's at this server, it
     * is not older than [HELD_CHECK_MS] from its making and it opens under the account's key. The unlock is the yes: no
     * other ask comes first. [onDone] runs once it is confirmed. False (and the held kit is gone) when it does not come
     * back: the caller makes a fresh kit as before.
     */
    fun resumeHeld(email: String, instance: InstanceLabel, onDone: () -> Unit): Boolean = resume(email, instance, inEntry = true, onDone)

    private fun resume(email: String, instance: InstanceLabel, inEntry: Boolean, onDone: () -> Unit): Boolean {
        val est = app.keeper.established ?: return false.also { dropHeld() }
        val key = heldKey(est.origin, est.userId)
        val r = parse(runCatching { state().get(key) }.getOrNull())
        // Whatever follows, the record is read once: it comes back on show (and is kept again from there) or it is gone.
        dropHeld()
        if (r == null) return false
        val now = app.engine.clock()
        if (now < r.madeAtMs || now - r.madeAtMs > HELD_CHECK_MS) return false
        val sealed = runCatching { io.silencelen.andvari.core.crypto.Bytes.fromB64(r.sealed) }.getOrNull() ?: return false
        val ad = if (r.atReveal) Ad.heldKitReveal(est.origin, est.userId, r.pieceId, r.madeAtMs)
        else Ad.heldKit(est.origin, est.userId, r.pieceId, r.madeAtMs)
        val plain = try {
            est.account.uvk.use { k -> io.silencelen.andvari.core.crypto.Envelope.open(app.crypto, k, sealed, ad) }
        } catch (e: Exception) {
            null
        } finally {
            sealed.fill(0)
        } ?: return false
        try {
            // The time inside must be the one bound outside, and still within its day.
            var made = 0L
            if (plain.size < 10) return false
            for (i in 0 until 8) made = (made shl 8) or (plain[i].toLong() and 0xff)
            if (made != r.madeAtMs) return false
            val failed: Int
            val groups: List<Int>
            val idAt: Int
            if (r.atReveal) {
                // At the reveal only the account ID and the secret are kept: no groups asked, no wrong entries yet.
                failed = 0
                groups = emptyList()
                idAt = 9
            } else {
                if (plain.size < 11) return false
                failed = plain[8].toInt()
                val n = plain[9].toInt()
                if (failed !in 0..2 || n !in 1..11 || plain.size < 10 + n + 1) return false
                groups = (0 until n).map { plain[10 + it].toInt() }
                idAt = 11 + n
            }
            val idLen = plain[idAt - 1].toInt() and 0xff
            if (plain.size <= idAt + idLen) return false
            val accountId = plain.copyOfRange(idAt, idAt + idLen).decodeToString()
            val secret = plain.copyOfRange(idAt + idLen, plain.size)
            val pin = app.trust.pinFor(est.origin)
            val qr = pin?.let { io.silencelen.andvari.core.trust.RecoveryKit.composeQr(est.origin, it.card0Hash, est.emailNorm, secret) }
            if (qr == null) {
                secret.fill(0)
                return false
            }
            // The groups and the QR text are drawn again from the secret, in memory only.
            val kit = RevealedKit(io.silencelen.andvari.core.trust.RecoveryKit.groups(secret), qr, r.pieceId, accountId, secret)
            if (!r.atReveal) {
                kit.challenge = groups
                kit.failures = failed
            }
            showing?.wipe()
            val s = Showing(KitReason.MADE_IN_SETTINGS, email, instance, est.origin, inEntry, onDone)
            s.kit = kit
            s.step = if (r.atReveal) KitStep.REVEAL else KitStep.CONFIRM
            s.groups = groups
            s.failed = failed
            s.madeAtMs = r.madeAtMs
            s.resumed = true
            showing = s
            keep(s)
            remake(s)
            return true
        } finally {
            plain.fill(0)
        }
    }

    /** Three wrong entries: the kit is void and wiped; the screen asks for the master password to make a new one. */
    private fun voidAfterThreeWrong(s: Showing) {
        s.wipe()
        dropHeld()
        s.failed = 0
        s.groups = emptyList()
        s.resumed = false
        s.checkFailed = true
        s.step = KitStep.NOT_MADE
        remake(s)
    }

    private fun remake(s: Showing) {
        // Every kit carries its idle limit: the policy this device keeps for the kit's server (the account's own, in
        // Settings), five minutes where it keeps none; at most five minutes for a kit shown with a refusal.
        val policy = runCatching { app.policies.get(s.origin)?.autoLockSeconds }.getOrNull()
        val (limit, warnBefore, warning) = KitScreen.idleLimits(policy, s.notKept != null)
        val void = when {
            s.step != KitStep.REVEAL -> null
            s.serverLine != null -> s.serverLine
            s.afterThreeWrong -> io.silencelen.andvari.core.app.CopyKey.KIT_NEW_AFTER_THREE_WRONG
            s.replacesShown -> io.silencelen.andvari.core.app.CopyKey.KIT_EARLIER_NOT_CONFIRMED_VOID
            else -> null
        }
        val resumed = when {
            !s.resumed -> null
            s.step == KitStep.CONFIRM -> io.silencelen.andvari.core.app.CopyKey.KIT_CHECK_RESUMED
            s.step == KitStep.REVEAL -> io.silencelen.andvari.core.app.CopyKey.KIT_REVEAL_RESUMED
            else -> null
        }
        s.screen = KitScreen(s.reason, s.step, s.email, s.instance, if (s.step == KitStep.CONFIRM) s.groups else emptyList(), s.failed, s.notKept,
            limit, warnBefore, warning, void, resumed, s.checkFailed && s.step == KitStep.NOT_MADE)
        if (!app.away) s.seen = true
        app.publish()
    }

    /**
     * The mark at rest that a kit for [Showing.email] at [Showing.origin] is on show and not confirmed at the server: only
     * the address and the origin, never anything of the kit. It stays until a kit is confirmed there ([confirmKit]), so a
     * kit made later for the account, in this run or after a restart, says that the earlier one no longer works. A kit
     * typed back with a refusal ([confirmNotKept]) keeps it: the server holds that kit unconfirmed, and the next sign-in
     * replaces it.
     */
    private fun markShown(s: Showing) {
        runCatching { app.engine.state.set(shownKey(s), "1") }
    }

    /** A kit for this account was shown here and never confirmed at the server ([markShown]). */
    private fun shownBefore(s: Showing): Boolean = runCatching { app.engine.state.get(shownKey(s)) != null }.getOrDefault(false)

    private fun shownKey(s: Showing): String = shownKey(s.origin, s.email)

    internal companion object {
        /**
         * [markShown]'s record: `ovh.kit.shown|<origin>|<address>`. A record of that server like the others: registered at
         * the start ([io.silencelen.andvari.core.client.pin.PinStore.carryWithMoves]), so a followed move carries it and
         * "Forget this server" deletes it; the account's deletion on this device and the forgetting of an earlier account
         * under the address delete it by name ([shownKey]).
         */
        const val SHOWN_KEY = "ovh.kit.shown|"

        /**
         * How long after its making a kit's check held across a lock can come back: one day. Long enough to fetch the
         * saved kit from another device, a printer or a drawer and come back; short enough that a check given up on does
         * not sit sealed in memory for good. Past it the next unlock makes a fresh kit, which voids this one at the server.
         */
        const val HELD_CHECK_MS = 24 * 60 * 60_000L

        /**
         * The record of a Settings kit's waiting check kept on the device: `ovh.kit.held|<origin>|<userId>`. A record of
         * that server and account: registered at the start, so "Forget this server" and the forgetting of the account
         * remove it; a followed move carries it, and it then no longer opens (its AD names the server it was made for).
         */
        const val HELD_KEY = KEPT_KIT_KEY_PREFIX

        /** The first field of a [HELD_KEY] record kept at the check. */
        private const val CHECK_FORM = "1"

        /** The first field of a [HELD_KEY] record kept at the reveal. */
        private const val REVEAL_FORM = "r1"

        /** [HELD_KEY]'s record for [userId] at [origin]. */
        fun heldKey(origin: String, userId: String): String = "$HELD_KEY$origin|$userId"

        /** The mark's key for [email] at [origin]: the address as the keeper normalises it (lowercased where it is not one). */
        fun shownKey(origin: String, email: String): String =
            SHOWN_KEY + origin + "|" + (io.silencelen.andvari.core.trust.TrustGrammar.emailNorm(email) ?: email.trim().lowercase())
    }

    private fun on(screen: KitScreen): Showing? = showing?.takeIf { it.screen === screen }

    /** `PUT /recovery/self-setup`† with [password] (taken: the engine wipes it), and the fresh kit on its reveal. */
    private suspend fun rotate(s: Showing, password: CharArray): KitConfirmResult {
        val settings = settings(s.origin)
        if (settings == null) {
            password.fill('\u0000')
            return KitConfirmResult.STALE
        }
        val userId = app.keeper.established?.userId
        // The new kit as it stood just before its request went: shown in Settings when the answer is lost after that, so a
        // kit the server may hold is never thrown away. Wiped on every way out where it is not shown.
        var sent: RevealedKit? = null
        try {
            val answered = try {
                app.working {
                    settings.rotateKit(password) { k ->
                        k.secret?.let { secret ->
                            sent?.wipe()
                            sent = RevealedKit(k.groups, k.qr, "", k.accountId, secret.copyOf())
                        }
                    }
                }
            } catch (e: io.silencelen.andvari.core.crypto.KeysGoneException) {
                // A lock before the request went: nothing was sent, the old kit stands.
                return KitConfirmResult.STALE
            }
            val lost = sent
            val (result, shown) = rotated(s, answered, lost, userId)
            if (shown != null && shown === lost) sent = null
            return result
        } finally {
            sent?.wipe()
        }
    }

    /**
     * What the rotation [answered] comes to on [s]; [lost] is the kit as it stood before its request went (or null).
     * Answers the result and the kit put on show, if any.
     */
    private suspend fun rotated(s: Showing, answered: Reauthed<RevealedKit>, lost: RevealedKit?, userId: String?): Pair<KitConfirmResult, RevealedKit?> {
        // In the journey an id that does not read is answered as before: the kit is wiped, and one read settles the mark.
        val r = if (s.inEntry && answered is Reauthed.Done && answered.value.pieceId.isEmpty()) {
            answered.value.wipe()
            Reauthed.Unknown
        } else answered
        // The server replaced the kit: the old one is void and the new one is not confirmed until it is, whatever the
        // screen does next (a lock, a crash, the screen left).
        if (r is Reauthed.Done && userId != null) app.keeper.recoveryUnconfirmed(userId)
        // An answer that does not say whether the server took the kit (none came, a 5xx, a piece id that does not read,
        // a kit that cannot be composed here): the old kit may be void already. The server's own flag is read once, by
        // the read an opening makes, before the answer: it lowers the mark only when the server says the kit is not
        // confirmed, and changes nothing when that read gets no answer, so a kit that never reached the server never
        // keeps the vault shut offline. Awaited inside [EngineAppApi.working], as the password change's own read is: the
        // answer waits for it. A lock during it leaves the mark as the server said, and the kit's screen is gone after.
        if (userId != null && unsettled(r) && app.keeper.session?.endedByServer != true) {
            app.working { app.readAccountKeys(s.origin, userId) }
        }
        if (showing !== s) {
            if (r is Reauthed.Done) r.value.wipe()
            return KitConfirmResult.STALE to null
        }
        // In Settings, a kit the server may hold is shown whatever else was wrong: one it took whose id did not read here,
        // and the kit as it stood before its request went when the answer was lost after that.
        val made = (r as? Reauthed.Done)?.value
        val idUnread = made != null && made.pieceId.isEmpty()
        val shown = when {
            made != null -> made
            !s.inEntry && r == Reauthed.Unknown && lost != null -> lost
            else -> null
        }
        if (shown == null) {
            s.checkHere = false
            s.serverLine = null
            s.step = KitStep.NOT_MADE
            remake(s)
            return reauthedTrouble(r) to null
        }
        val mayHaveChanged = made == null
        s.kit = shown
        s.step = KitStep.REVEAL
        s.failed = 0
        s.madeAtMs = app.engine.clock()
        s.checkHere = idUnread || mayHaveChanged
        // Made, its id unread: this is now the account's only kit, said on its reveal. Lost: this device cannot tell which
        // kit works, so the line says to keep the old one too (never that the earlier kit no longer works, which may be
        // untrue). A kit made in full has no such line.
        s.serverLine = when {
            idUnread -> io.silencelen.andvari.core.app.CopyKey.KIT_NOT_KEPT_HERE
            mayHaveChanged -> io.silencelen.andvari.core.app.CopyKey.KIT_ANSWER_LOST_KEEP_BOTH
            else -> null
        }
        // The server replaced the account's kit: one shown here before and never confirmed is void now.
        s.replacesShown = !mayHaveChanged && shownBefore(s)
        // After three wrong entries the reveal says that this new kit voided the one before.
        s.afterThreeWrong = !mayHaveChanged && s.checkFailed
        s.checkFailed = false
        s.resumed = false
        markShown(s)
        // A Settings kit is kept on the device from its making, so a lock, a close or a lost process keeps it; one whose
        // check cannot be told to the server is not ([keeps]).
        keep(s)
        remake(s)
        return KitConfirmResult.DONE to shown
    }

    /**
     * A rotation's answer that leaves open whether the server took the kit: [Reauthed.Unknown], and the refusal made here
     * when the kit cannot be composed. Since the code is composed before the request, that refusal sends nothing; the
     * read it brings is harmless.
     */
    private fun unsettled(r: Reauthed<*>): Boolean =
        r == Reauthed.Unknown || (r is Reauthed.Refused && r.code == io.silencelen.andvari.core.client.recovery.WireKitRecovery.BAD_KIT)

    private fun reauthedTrouble(r: Reauthed<*>): KitConfirmResult = when (r) {
        is Reauthed.Refused -> {
            app.noteRetryAfter(r.retryAfterSeconds)
            when (r.code) {
                WireErrors.RATE_LIMITED -> KitConfirmResult.RATE_LIMITED
                WireErrors.UPGRADE_REQUIRED -> KitConfirmResult.UPDATE_REQUIRED
                Reauthed.PROOF_REFUSED -> app.proofRefused(KitConfirmResult.KEYS_NOT_KNOWN_HERE, KitConfirmResult.PROOF_REFUSED)
                // Nothing left this device: the server was not reached, and the old kit stands.
                Reauthed.NOT_SENT -> KitConfirmResult.UNREACHABLE
                else -> KitConfirmResult.FAILED
            }
        }
        Reauthed.Unknown -> KitConfirmResult.UNREACHABLE
        Reauthed.WrongPassword -> KitConfirmResult.WRONG_PASSWORD
        else -> KitConfirmResult.FAILED
    }

    /** The engine's kit rotation for the kept session at [origin]. */
    private fun settings(origin: String): WireAccountSettings? {
        val open = app.keeper.established?.takeIf { it.origin == origin } ?: return null
        val pin = app.trust.pinFor(origin) ?: return null
        val reauth = app.keeper.reauth() ?: return null
        return WireAccountSettings(origin, open.emailNorm, pin.card0Hash, open.account, app.clientFor(origin), app.crypto, reauth,
            app.keeper.accountKdfParams() ?: io.silencelen.andvari.core.crypto.KdfParams.DEFAULT, thisDevice = open.deviceId)
    }

    override fun kitDocument(screen: KitScreen): KitDocument? {
        val s = on(screen) ?: return null
        if (s.step != KitStep.REVEAL) return null
        val kit = s.kit ?: return null
        return KitDocument(s.email, s.instance, s.madeAtMs, kit.groups, kit.qr, kit.accountId)
    }

    override fun proceedToConfirm(screen: KitScreen) {
        val s = on(screen) ?: return
        val kit = s.kit ?: return
        if (s.step != KitStep.REVEAL) return
        s.groups = app.onboardingFor(s.origin).kitChallenge(kit).sorted()
        s.step = KitStep.CONFIRM
        // The check is a step on, not a return: its line says nothing of coming back.
        s.resumed = false
        // The kit's one record is rewritten to the check's form: from here on nothing brings the reveal back.
        keep(s)
        remake(s)
    }

    /**
     * Refused: once a kit is at its check, nothing in andvari shows it again. At the check
     * the step stays where it is and nothing of the kit reaches a screen; on every other step it does nothing, as before.
     */
    override fun showKitAgain(screen: KitScreen) {
        on(screen) ?: return
    }

    /** A confirmed kit opens the vault it was made for (its [Showing.onDone]). */
    override suspend fun confirmKit(screen: KitScreen, typedGroups: List<String>): KitConfirmResult = confirmKitNow(screen, typedGroups)

    private suspend fun confirmKitNow(screen: KitScreen, typedGroups: List<String>): KitConfirmResult {
        val s = on(screen) ?: return KitConfirmResult.STALE
        val kit = s.kit ?: return KitConfirmResult.STALE
        if (s.step != KitStep.CONFIRM || typedGroups.size != s.groups.size) return KitConfirmResult.STALE
        if (s.notKept != null) return confirmNotKept(s, kit, typedGroups)
        if (s.checkHere) return confirmHere(s, kit, typedGroups)
        val typed = s.groups.zip(typedGroups).toMap()
        val r = app.working { app.onboardingFor(s.origin).confirmKit(kit, typed) }
        if (showing !== s) return KitConfirmResult.STALE
        return when (r) {
            KitConfirm.Confirmed -> {
                app.keeper.recoveryConfirmed()
                runCatching { app.engine.state.set(shownKey(s), null) }
                // A kit made now names the server's address as it is: one asked for after a move is no longer due.
                app.newKitDone(s.origin)
                s.wipe()
                showing = null
                dropHeld()
                s.onDone()
                app.publish()
                KitConfirmResult.DONE
            }
            KitConfirm.Wrong -> {
                s.failed++
                // The count kept on the device too, so that a close never starts it again from zero.
                keep(s)
                remake(s)
                KitConfirmResult.MISMATCH
            }
            // The kit is void (its secret is wiped already) and never on show again; a new one is made with the password.
            KitConfirm.NewKitNeeded -> {
                voidAfterThreeWrong(s)
                KitConfirmResult.MISMATCH
            }
            is KitConfirm.Unrecorded -> when (r.code) {
                WireErrors.RATE_LIMITED -> KitConfirmResult.RATE_LIMITED
                WireErrors.UPGRADE_REQUIRED -> KitConfirmResult.UPDATE_REQUIRED
                // A newer kit made elsewhere: this one is void, and a fresh one needs the password (retryKit).
                "recovery_piece_stale" -> {
                    s.wipe()
                    dropHeld()
                    s.reason = KitReason.REPLACED_ELSEWHERE
                    s.step = KitStep.NOT_MADE
                    s.failed = 0
                    s.groups = emptyList()
                    remake(s)
                    KitConfirmResult.REPLACED
                }
                "unreachable" -> KitConfirmResult.UNREACHABLE
                else -> KitConfirmResult.FAILED
            }
        }
    }

    /**
     * The confirm of a kit shown with a refusal ([showNotKept]): the groups are checked on this device against the kit's
     * own secret, as the engine checks them before it tells the server; no session exists to record it there (the next
     * sign-in reads the server's own record and asks for a kit again where it holds none confirmed). Three wrong entries
     * void the kit: it is wiped as a lock wipes it, the screen after says so once ([EngineAppApi.kitVoidedNotKept]), and
     * the next sign-in makes a new one, which replaces its piece at the server. Only a match or that wipe ends it.
     */
    private fun confirmNotKept(s: Showing, kit: RevealedKit, typedGroups: List<String>): KitConfirmResult {
        if (!io.silencelen.andvari.core.trust.RecoveryKit.confirmMatches(kit.secret, s.groups, typedGroups)) {
            s.failed++
            if (s.failed >= 3) {
                app.kitVoidedNotKept()
                return KitConfirmResult.MISMATCH
            }
            remake(s)
            return KitConfirmResult.MISMATCH
        }
        s.wipe()
        showing = null
        s.onDone()
        app.publish()
        return KitConfirmResult.DONE
    }

    /**
     * The check of a Settings kit whose check cannot be told to the server ([Showing.checkHere]): the groups are checked on
     * this device against the kit's own secret. The server is not told, so the kept "kit confirmed" and the mark that a kit
     * was shown here stay as they are, and the next unlock asks for a fresh kit where the server holds none confirmed.
     * Three wrong entries void the kit as on any Settings kit ([voidAfterThreeWrong]).
     */
    private fun confirmHere(s: Showing, kit: RevealedKit, typedGroups: List<String>): KitConfirmResult {
        if (!io.silencelen.andvari.core.trust.RecoveryKit.confirmMatches(kit.secret, s.groups, typedGroups)) {
            s.failed++
            if (s.failed >= 3) voidAfterThreeWrong(s) else remake(s)
            return KitConfirmResult.MISMATCH
        }
        s.wipe()
        showing = null
        dropHeld()
        s.onDone()
        app.publish()
        return KitConfirmResult.DONE
    }

    override suspend fun retryKit(screen: KitScreen, password: String): KitConfirmResult {
        val s = on(screen) ?: return KitConfirmResult.STALE
        if (s.step != KitStep.NOT_MADE) return KitConfirmResult.STALE
        s.step = KitStep.MAKING
        remake(s)
        return rotate(s, password.toCharArray())
    }
}
