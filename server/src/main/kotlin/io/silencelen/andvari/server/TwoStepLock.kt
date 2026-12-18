package io.silencelen.andvari.server

import java.sql.Connection
import java.util.concurrent.ConcurrentHashMap

/**
 * The account's two-step lock (spec 03 §2.3). A wrong or replayed code sent after a right password, at a sign-in
 * (row 10), a device-link pickup (row 66) or the legacy upgrade's verify (row 95), is counted for the ACCOUNT, whatever
 * client address or device sent it. The count is read from the audit rows those refusals write ([refused]), inside the
 * transaction that writes the row, so it survives a restart, no sign-in clears it, and parallel tries cannot pass
 * [LOCK_AT]: it is the account's rows of those kinds with meta `totp` within [WINDOW_MS] and after its last unlock event.
 * At [LOCK_AT] the account is locked (a `totp_lock` row): every code those three routes check is refused, a right one
 * too, with the same uniform answer as a wrong code, and time alone never lifts it. A missing code and a wrong password
 * count nothing, and the session routes' codes (setup, disable, delete) neither count nor are refused.
 *
 * The unlock events ([unlock], a `totp_unlock` row the count starts after): a master password change on a session
 * (row 21), a recovery commit with the kit or with the operator's help (rows 33 and 72, through [commitRecovery]), and
 * the operator's host command `andvari admin two-step-unlock <email>`. A successful sign-in, the upgrade's verify and
 * commit included, is none.
 *
 * The mails: [MAIL_WRONG_CODE] at a counted code when none was sent to the account in the last
 * [WRONG_CODE_MAIL_WINDOW_MS] (marked by a `totp_warn_mail` row), [MAIL_LOCKED] once at the lock, [MAIL_UNLOCKED] when
 * the operator's command lifts a lock. None holds a code. The `totp_lock` and `totp_unlock` rows are kept past the audit's
 * retention ([Janitor]), so the lock never lapses with them.
 */
object TwoStepLock {
    /** Counted codes that lock the account. */
    const val LOCK_AT = 10

    /** Only codes counted within this window (and after the last unlock event) add up to [LOCK_AT]. */
    const val WINDOW_MS: Long = 30 * Clock.DAY_MS

    /** At most one [MAIL_WRONG_CODE] in this window. */
    const val WRONG_CODE_MAIL_WINDOW_MS: Long = Clock.DAY_MS

    const val MAIL_WRONG_CODE = "two_step_wrong_code"
    const val MAIL_LOCKED = "two_step_locked"
    const val MAIL_UNLOCKED = "two_step_unlocked"

    /** The id of the account's last unlock event (0: none); its one argument is the account. */
    private const val LAST_UNLOCK = "COALESCE((SELECT MAX(id) FROM audit WHERE userId=? AND type='totp_unlock'),0)"

    /** Whether [userId]'s two-step sign-in is locked: a lock after its last unlock event. */
    fun locked(c: Connection, userId: String): Boolean =
        c.queryOne("SELECT 1 FROM audit WHERE userId=? AND type='totp_lock' AND id>$LAST_UNLOCK LIMIT 1", userId, userId) { true } ?: false

    /** The account's counted codes at [now]: within [WINDOW_MS] and after its last unlock event. */
    private fun counted(c: Connection, userId: String, now: Long): Long =
        c.count(
            "SELECT COUNT(*) FROM audit WHERE userId=? AND type IN ('login_fail','device_link_pickup_denied') AND meta='totp' AND at>? AND id>$LAST_UNLOCK",
            userId, now - WINDOW_MS, userId,
        )

    /**
     * Inside [c], ONE transaction: the whole decision on a code sent after a right password, at a route that checks one
     * before a session (rows 10, 66 and 95; [failAudit], the route's own refusal kind). The lock is read; on an unlocked
     * account a right [step] (null: a wrong code) is consumed and true is returned; otherwise (a wrong or replayed code, or
     * any code while locked) the refusal is written with its count, the lock and the mail decision ([refused]) and false is
     * returned. The lock's read and the refusal's count are one transaction, so tries sent in parallel from any number of
     * addresses cannot pass the read before the [LOCK_AT]th refusal lands. The caller answers after the transaction.
     */
    fun decide(s: Services, c: Connection, userId: String, step: Long?, failAudit: String, ip: String): Boolean {
        if (!locked(c, userId) && step != null && TotpCheck.consume(c, userId, step)) return true
        refused(s, c, userId, failAudit, ip)
        return false
    }

    /**
     * Inside [c]: a code refused after a right password, at a route that checks one before a session ([failAudit], the
     * route's own refusal kind). The refusal's row is written first, then counted: the [LOCK_AT]th since the last unlock
     * event, within the window, locks the account and mails [MAIL_LOCKED]; any other counted code mails [MAIL_WRONG_CODE]
     * when none went out in the last [WRONG_CODE_MAIL_WINDOW_MS]. A try on a locked account only leaves its row.
     */
    fun refused(s: Services, c: Connection, userId: String, failAudit: String, ip: String) {
        s.audit.on(c, failAudit, userId, null, ip, "totp")
        if (locked(c, userId)) return
        val now = s.clock.now()
        if (counted(c, userId, now) >= LOCK_AT) {
            s.audit.on(c, "totp_lock", userId, null, ip)
            notify(s, c, userId, MAIL_LOCKED)
            return
        }
        val mailed = c.queryOne("SELECT 1 FROM audit WHERE userId=? AND type='totp_warn_mail' AND at>? LIMIT 1", userId, now - WRONG_CODE_MAIL_WINDOW_MS) { true } != null
        if (!mailed) {
            s.audit.on(c, "totp_warn_mail", userId, null, ip)
            notify(s, c, userId, MAIL_WRONG_CODE)
        }
    }

    /**
     * Inside [c]: an unlock event of [userId] ([by]: `password_change`, `recovery` or `operator`). It lifts the lock and
     * the count starts again after it. Its `totp_unlock` row is written when there is a lock or a counted code to lift,
     * and always when [always] (the operator's command). Returns whether the account was locked.
     */
    fun unlock(s: Services, c: Connection, userId: String, deviceId: String?, ip: String?, by: String, always: Boolean = false): Boolean {
        val wasLocked = locked(c, userId)
        if (always || wasLocked || counted(c, userId, s.clock.now()) > 0) s.audit.on(c, "totp_unlock", userId, deviceId, ip, by)
        return wasLocked
    }
}

/**
 * Who may confirm an account's waiting two-step secret, and until when (spec 03 §2): only the session that started the
 * setup (its refresh chain, so a refresh in between keeps it), only within [TTL_MS] of the setup. A newer setup takes
 * its place; a confirm, a disable, a password change and a recovery clear it. In memory only: after a restart no
 * waiting secret can be confirmed (it stays in its column until the next setup replaces it or one of those clears it),
 * and the status reports none waiting.
 */
class TotpPending(private val clock: Clock) {
    private class Entry(val secret: String, val chain: String, val at: Long)

    private val byUser = ConcurrentHashMap<String, Entry>()

    /** The setup of [secret] on the session whose refresh chain is [chain], now. */
    fun started(userId: String, secret: String, chain: String) {
        byUser[userId] = Entry(secret, chain, clock.now())
    }

    /** Whether the session of [chain] may confirm [secret], the account's waiting one, now. */
    fun mayConfirm(userId: String, secret: String, chain: String): Boolean =
        byUser[userId]?.let { it.secret == secret && it.chain == chain && clock.now() - it.at <= TTL_MS } ?: false

    /** Whether [secret], the account's waiting one, can still be confirmed by the session that started it. */
    fun live(userId: String, secret: String): Boolean =
        byUser[userId]?.let { it.secret == secret && clock.now() - it.at <= TTL_MS } ?: false

    fun clear(userId: String) {
        byUser.remove(userId)
    }

    companion object {
        /** How long a waiting secret can be confirmed after its setup. */
        const val TTL_MS: Long = 10 * Clock.MINUTE_MS
    }
}
