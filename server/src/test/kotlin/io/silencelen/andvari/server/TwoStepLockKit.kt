package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.TotpSetupResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals

/**
 * Shared beds and readers of the two-step lock tests. No new API: every request goes through [TwoStepLockSeam] or the
 * existing test client, every mail is read from the existing test outbox ([Flow.sink]), every time is the
 * [MutableClock] the server was built with. Nothing here is used by production code.
 */
object TwoStepLockKit {

    /** The rule's own numbers. They change only with a written review. */
    object Spec {
        /** Wrong or replayed codes after a right password that lock the account's two-step sign-in. */
        const val LOCK_AT = 10

        /** Only codes counted within this window (and since the last unlock event) add up to [LOCK_AT]. */
        const val WINDOW_MS: Long = 30 * Clock.DAY_MS
    }

    const val START = 1_800_000_000_000L
    const val STEP_MS = 30_000L

    private val post = HttpMethod.Post

    /** One server for one test, with the operator set up. */
    class Bed(val c: HttpClient, val s: Services, val clock: MutableClock)

    /** A fresh server with the operator set up, served for [block]. */
    fun bed(block: suspend Bed.() -> Unit) {
        val clock = MutableClock(START)
        val s = TestKit.services(clock = clock)
        serve(s, clock) {
            Flow.finishSetup(c, s)
            this.block()
        }
    }

    /** Serves [s] for [block] (one server process's life). */
    fun serve(s: Services, clock: MutableClock, block: suspend Bed.() -> Unit) = testApplication {
        application { andvariModule(s) }
        Bed(client, s, clock).block()
    }

    /**
     * A fresh server whose instance has a recovery key, so that recovery with the operator's help is open, with its
     * operator set up and [email]'s account made in the operator posture with its recovery copy, as the server's own
     * assisted-recovery tests make them; served for [block], which gets the operator and that account.
     */
    fun assistedBed(email: String, block: suspend Bed.(op: Me, me: Me) -> Unit) {
        val clock = MutableClock(START)
        val recoveryKey = TestKit.Identity().curvePub
        val s = TestKit.services(TestKit.config(recoveryKey = recoveryKey), clock = clock)
        serve(s, clock) {
            val op = Flow.finishSetup(c, s)
            val me = Me(email)
            Flow.register(c, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, TestKit.recoveryFp(recoveryKey)))
            this.block(op, me)
        }
    }

    /**
     * A server that started again: [before] is closed and a fresh [Services] opens the same database with the same
     * clock. Nothing kept in memory survives (the address back-off, the rate buckets, any cache); only what is stored.
     */
    fun restart(before: Services, clock: MutableClock): Services {
        before.close()
        return TestKit.services(before.config, clock = clock)
    }

    // ---- Codes ------------------------------------------------------------------------------------------------------

    /** A six-digit code that matches none of the three steps the server accepts at [clock]'s time. Never a right code. */
    fun wrong(secret: String, clock: Clock): String {
        val near = (-1..1).map { Flow.totp(secret, clock.now() + it * STEP_MS) }.toSet()
        return (0..9).map { "$it".repeat(6) }.first { it !in near }
    }

    /** A right code at a step no earlier sign-in or confirm used: the clock first moves one step on. */
    fun right(secret: String, clock: MutableClock): String {
        clock.advance(STEP_MS)
        return Flow.totp(secret, clock.now())
    }

    // ---- Two-step set-up ----------------------------------------------------------------------------------------------

    /** Starts a setup on [token] with the password [authKey] and returns the waiting secret the server handed out. */
    suspend fun setupSecret(b: Bed, me: Me, token: String, code: String? = null, authKey: String = me.authKey): String {
        b.s.limiter.clear()
        val r = TwoStepLockSeam.startSetup(b.c, me, token, code, authKey)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(TotpSetupResponse.serializer(), r.bodyAsText()).secretBase32
    }

    suspend fun confirm(b: Bed, token: String, code: String): HttpResponse {
        b.s.limiter.clear()
        return b.c.call(post, "/api/v1/account/totp/confirm", """{"code":"$code"}""", token)
    }

    /** Two-step sign-in on for [me] from the session [token]; returns the secret, a step later. */
    suspend fun enrol(b: Bed, me: Me, token: String = me.token, authKey: String = me.authKey): String {
        val secret = setupSecret(b, me, token, authKey = authKey)
        val r = confirm(b, token, Flow.totp(secret, b.clock.now()))
        assertEquals(200, r.status.value, r.bodyAsText())
        b.clock.advance(STEP_MS)
        return secret
    }

    /** The account's stored two-step factor (null: two-step sign-in is off). */
    fun factorOf(s: Services, userId: String): String? =
        s.db.read { c -> c.queryOne("SELECT totpSecret FROM users WHERE userId=?", userId) { it.getString(1) } }

    // ---- Sign-ins ---------------------------------------------------------------------------------------------------

    /** Waits out the ADDRESS back-off by moving the clock (never by clearing it), and empties the per-minute buckets. */
    fun waitOutAddress(b: Bed, email: String) {
        val until = TwoStepLockSeam.addressLockedUntil(b.s, email)
        if (until > b.clock.now()) b.clock.advance(until - b.clock.now())
        b.s.limiter.clear()
    }

    /**
     * One sign-in of [me]'s account from a fresh client address, after waiting out the address back-off. The code is
     * made by [code] only once the wait is over, so that the clock's move cannot turn a right code wrong.
     */
    suspend fun signInWith(
        b: Bed, me: Me, authKey: String = me.authKey, deviceId: String? = null, secret: String = me.deviceSecret,
        code: () -> String?,
    ): HttpResponse {
        waitOutAddress(b, me.email)
        return TwoStepLockSeam.signIn(b.c, b.s, me, code(), authKey = authKey, deviceId = deviceId, secret = secret)
    }

    /**
     * One counted code: the right password [authKey] and a wrong code. The answer is the uniform
     * `401 invalid_credentials`, today and after the change, locked or not. Returns the code sent.
     */
    suspend fun wrongCodeTry(b: Bed, me: Me, secret: String, authKey: String = me.authKey, label: String = ""): String {
        var sent = ""
        val r = signInWith(b, me, authKey = authKey) { wrong(secret, b.clock).also { sent = it } }
        assertEquals(401, r.status.value, "wrong code $label: ${r.bodyAsText()}")
        assertEquals("invalid_credentials", r.errorCode(), "wrong code $label")
        return sent
    }

    suspend fun wrongCodeTries(b: Bed, me: Me, secret: String, n: Int, authKey: String = me.authKey): List<String> =
        (1..n).map { wrongCodeTry(b, me, secret, authKey, "$it of $n") }

    /** The right password [authKey] and a right code at a fresh step; a new device unless [deviceId] names a known row. */
    suspend fun rightCodeTry(b: Bed, me: Me, secret: String, authKey: String = me.authKey, deviceId: String? = null): HttpResponse =
        signInWith(b, me, authKey = authKey, deviceId = deviceId) { right(secret, b.clock) }

    fun sessionOf(body: String): SessionResponse = WireJson.json.decodeFromString(SessionResponse.serializer(), body)

    /** A second session of [me]'s account, by a real sign-in on a new device (with a right code of [secret] when on). */
    suspend fun otherDevice(b: Bed, me: Me, secret: String? = null): SessionResponse {
        val r = signInWith(b, me) { secret?.let { right(it, b.clock) } }
        assertEquals(200, r.status.value, r.bodyAsText())
        return sessionOf(r.bodyAsText())
    }

    /**
     * Another session of [me]'s account on [me]'s own device row (on a browser's row: another tab), by a real sign-in that
     * names that row with its secret (with a right code of [secret] when two-step sign-in is on).
     */
    suspend fun sameRowSession(b: Bed, me: Me, secret: String? = null): SessionResponse {
        val r = signInWith(b, me, deviceId = me.deviceId) { secret?.let { right(it, b.clock) } }
        assertEquals(200, r.status.value, r.bodyAsText())
        return sessionOf(r.bodyAsText())
    }

    /** A session of a still signed-in device of [me] (its registration row), as one held across the clock's moves. */
    fun liveSession(s: Services, me: Me): String =
        s.db.tx { c -> s.sessions.issue(c, me.userId, me.deviceId, "linux", passwordLogin = true).accessToken }

    // ---- Recoveries and the legacy upgrade ----------------------------------------------------------------------------

    /**
     * A recovery of [me]'s account with the operator [op]'s help, to the new password [newAuthKey]: the request opened
     * and verified, its hold waited out on the test clock, the operator's answer from a still signed-in session of the
     * operator, then the commit. Returns the commit's answer.
     */
    suspend fun assistedRecovery(b: Bed, op: Me, me: Me, newAuthKey: String): HttpResponse {
        b.s.limiter.clear()
        val request = TwoStepLockSeam.openAssistedRequest(b.c, b.s, me)
        b.clock.advance(Assisted.HOLD_MS)
        b.s.limiter.clear()
        val commit = TwoStepLockSeam.operatorAnswers(b.c, op, liveSession(b.s, op), me, request)
        b.s.limiter.clear()
        return TwoStepLockSeam.assistedCommit(b.c, request, commit, newAuthKey)
    }

    /**
     * An account whose sign-in is still in the old form, as every account's was before the signed sign-in, with two-step
     * sign-in on and a computer still signed in: the [Me] the requests take, and its two-step secret. The account and its
     * factor are written straight to the database, as the server's own upgrade tests make one: no route makes the old
     * form any more. Nothing may sign this account in through [signInWith] before its upgrade: the test client would move
     * it to the signing form itself.
     */
    fun legacyMember(b: Bed, email: String): Pair<Me, String> {
        val acct = SigninKit.seedLegacy(b.s, email)
        SigninKit.mintSession(b.s, acct.userId)
        val secret = TotpCheck.newSecret()
        b.s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", secret, acct.userId) }
        val me = Me(acct.email, userId = acct.userId, identity = acct.identity, personalVaultId = acct.base.personalVaultId, authKey = acct.authKey)
        return me to secret
    }

    /**
     * One try of the legacy upgrade for [me]'s account from a new device, after waiting out the address back-off: row 95
     * with the old password, whose ticket must be handed out (the password step is answered as before any lock), then
     * row 96 with the code [code] makes, made only now so that the clock's move cannot turn a right code wrong. Returns
     * row 96's answer.
     */
    suspend fun upgradeTry(b: Bed, me: Me, code: () -> String?): HttpResponse {
        waitOutAddress(b, me.email)
        val t = TwoStepLockSeam.upgradeTicket(b.c, me)
        val text = t.bodyAsText()
        assertEquals(200, t.status.value, "row 95 with the old password: $text")
        val ticket = WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
        b.s.limiter.clear()
        return TwoStepLockSeam.upgradeCommit(b.c, b.s, me, ticket, code())
    }

    /** Whether [token] still authenticates (an ended session is `401`). */
    suspend fun authenticates(b: Bed, token: String): Int {
        b.s.limiter.clear()
        return b.c.call(HttpMethod.Get, "/api/v1/account/totp", token = token).status.value
    }

    /** The answer to a refresh with [refreshToken]. */
    suspend fun refreshStatus(b: Bed, refreshToken: String): Int {
        b.s.limiter.clear()
        return b.c.call(post, "/api/v1/auth/refresh", """{"refreshToken":"$refreshToken"}""").status.value
    }

    // ---- Answers ----------------------------------------------------------------------------------------------------

    /** Everything a caller can read of a refused sign-in. */
    data class Answer(val status: Int, val body: String, val keys: Set<String>, val contentType: String?, val retryAfter: String?)

    suspend fun answerOf(r: HttpResponse): Answer {
        val body = r.bodyAsText()
        val keys = runCatching { WireJson.json.parseToJsonElement(body).jsonObject.keys }.getOrDefault(emptySet())
        return Answer(r.status.value, body, keys, r.headers[HttpHeaders.ContentType], r.headers[HttpHeaders.RetryAfter])
    }

    // ---- Mails ------------------------------------------------------------------------------------------------------

    /** The mails of [template] sent to [email] so far, as (template, to, text). */
    fun mails(s: Services, template: String, email: String): List<Triple<String, String, String>> =
        Flow.sink(s).filter { it.first == template && it.second == email }

    fun mailCount(s: Services, template: String, email: String): Int = mails(s, template, email).size

    /** Whether [code] stands in [text] on its own (not inside a longer run of hex digits, such as an account id). */
    fun holdsCode(text: String, code: String): Boolean = Regex("(?<![0-9A-Fa-f])$code(?![0-9A-Fa-f])").containsMatchIn(text)
}
