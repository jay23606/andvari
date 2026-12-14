package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every failure of a caller who proved nothing used to write one audit row, each in a transaction of its own under the
 * database's one lock, kept a year: one /48 could write about 1.3 million rows an hour through the sign-up code check
 * alone. Such failures are now counted: at most a couple of records per kind, per caller (its widest key: the /48 of an
 * IPv6 caller, the address of an IPv4 one) and per period ([WideLimitsSeam.FAILURE_PERIOD_MS]), whose counts add up to
 * every failure. Events of a caller who proved something (a session, the password) are still each recorded. The answers
 * do not change.
 */
class FailureRowRateTest {
    private val post = HttpMethod.Post

    /** Records per kind, per caller and per period: the first may be written at once, a second carries the rest. */
    private val perKeyPeriod = 2L

    @Test
    fun thePeriod_isAtMostAnHour() {
        val p = WideLimitsSeam.FAILURE_PERIOD_MS
        assertTrue(p in Clock.MINUTE_MS..WideKit.FAILURE_PERIOD_MAX_MS, "a period of $p ms")
    }

    /** Twenty wrong sign-up codes from one IPv4 address, each for another address: a couple of records, a count of 20. */
    @Test
    fun wrongSignUpCodesFromOneCaller_areCounted_notWrittenOneByOne() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val before = WideKit.failuresOnRecord(s, "signup_verify_fail")
        val rowsBefore = WideKit.rows(s, "signup_verify_fail")
        val answers = (0 until 20).map { i ->
            c.call(post, "/api/v1/signup/verify", """{"email":"v$i@example.com","code":"000000"}""", ip = "203.0.113.20")
        }
        for (r in answers) assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals(1, answers.map { WideKit.shape(it) }.toSet().size, "every failure answered alike")
        assertTrue(WideKit.rows(s, "signup_verify_fail") - rowsBefore <= perKeyPeriod, "records before the flush")
        WideLimitsSeam.flushFailureRows(s)
        assertTrue(WideKit.rows(s, "signup_verify_fail") - rowsBefore <= perKeyPeriod, "records after the flush")
        assertEquals(20L, WideKit.failuresOnRecord(s, "signup_verify_fail") - before, "every failure is counted")
    }

    /**
     * A caller moving between the /64s of its /48 is one caller here: one request from each fresh /64 until the /48
     * budget refuses, all wrong codes, still a couple of records.
     */
    @Test
    fun aCallerMovingBetweenSlash64s_isCountedAsItsSlash48() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val f = WideKit.family("signup_verify")
        val (admitted, _) = WideKit.admittedUntilRefused(c, f, WideKit.familyBudget(s, f) + 1) { k -> WideKit.spread64(0x0600, k) }
        assertTrue(admitted > 2 * perKeyPeriod, "the /48 budget let $admitted failures through")
        WideLimitsSeam.flushFailureRows(s)
        assertTrue(WideKit.rows(s, "signup_verify_fail") <= perKeyPeriod, "records for one /48: ${WideKit.rows(s, "signup_verify_fail")}")
        assertEquals(admitted.toLong(), WideKit.failuresOnRecord(s, "signup_verify_fail"))
    }

    /** Sign-ins without a proof and kit checks without a proof are counted the same way, each kind on its own. */
    @Test
    fun signInAndKitFailures_areCountedToo() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "member@example.com")
        val ip = "203.0.113.30"
        val loginBefore = WideKit.failuresOnRecord(s, "login_fail")
        val kitBefore = WideKit.failuresOnRecord(s, "recovery_self_verify_fail")
        val loginRows = WideKit.rows(s, "login_fail")
        val kitRows = WideKit.rows(s, "recovery_self_verify_fail")
        // Five of each (the per-caller budget of both is five a minute), for a member's address and unknown ones.
        val logins = (0 until 5).map { i -> c.call(post, "/api/v1/auth/login", WideKit.loginNoProof(if (i == 0) me.email else "u$i@example.com"), ip = ip) }
        val kits = (0 until 5).map { i -> c.call(post, "/api/v1/recovery/self/verify", """{"email":"${if (i == 0) me.email else "k$i@example.com"}"}""", ip = ip) }
        for (r in logins + kits) assertEquals(401, r.status.value, r.bodyAsText())
        assertEquals(1, logins.map { WideKit.shape(it) }.toSet().size, "sign-in failures answered alike")
        assertEquals(1, kits.map { WideKit.shape(it) }.toSet().size, "kit failures answered alike")
        WideLimitsSeam.flushFailureRows(s)
        assertTrue(WideKit.rows(s, "login_fail") - loginRows <= perKeyPeriod)
        assertTrue(WideKit.rows(s, "recovery_self_verify_fail") - kitRows <= perKeyPeriod)
        assertEquals(5L, WideKit.failuresOnRecord(s, "login_fail") - loginBefore)
        assertEquals(5L, WideKit.failuresOnRecord(s, "recovery_self_verify_fail") - kitBefore)
    }

    /** Each period is on record by itself: failures in two periods leave records of both, and the counts add up. */
    @Test
    fun eachPeriod_isOnRecordByItself() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val ip = "203.0.113.40"
        suspend fun fail(n: Int, tag: String) = repeat(n) { i ->
            assertEquals(400, c.call(post, "/api/v1/signup/verify", """{"email":"$tag$i@example.com","code":"000000"}""", ip = ip).status.value)
        }
        fail(7, "a")
        WideLimitsSeam.flushFailureRows(s)
        val afterFirst = WideKit.rows(s, "signup_verify_fail")
        // The next period (and a fresh hour for the per-caller budget).
        clock.advance(maxOf(WideLimitsSeam.FAILURE_PERIOD_MS, Clock.HOUR_MS))
        fail(9, "b")
        WideLimitsSeam.flushFailureRows(s)
        val total = WideKit.rows(s, "signup_verify_fail")
        assertTrue(afterFirst in 1..perKeyPeriod, "records of the first period: $afterFirst")
        assertTrue(total - afterFirst in 1..perKeyPeriod, "records of the second period: ${total - afterFirst}")
        assertEquals(16L, WideKit.failuresOnRecord(s, "signup_verify_fail"))
    }

    /**
     * What a caller who proved something does is recorded event by event: sign-ins, a right proof with a wrong two-step
     * code, and wrong password proofs on a live session, three each from one address in one period.
     */
    @Test
    fun eventsOfACallerWhoProvedSomething_areEachRecorded() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "member@example.com")
        val ip = "203.0.113.50"
        val logins = WideKit.rowsOf(s, "login", me.userId)
        repeat(3) { assertEquals(200, c.signIn(me.loginBody(secret = b32()), s, ip = ip).status.value) }
        assertEquals(logins + 3, WideKit.rowsOf(s, "login", me.userId), "each sign-in recorded")
        // Three wrong password proofs on the member's session.
        val reauth = WideKit.rowsOf(s, "reauth_fail", me.userId)
        repeat(3) {
            val r = c.proved(HttpMethod.Put, "/api/v1/account/require-link", """{"enabled":false,"currentAuthKey":"${b32()}"}""", me.token, ip = ip)
            assertEquals("reauth_failed", r.errorCode(), r.bodyAsText())
        }
        assertEquals(reauth + 3, WideKit.rowsOf(s, "reauth_fail", me.userId), "each wrong proof on a session recorded")
        // Two-step sign-in on: the right password with a wrong code, three times (a minute on, so the address's sign-in
        // budget of five a minute is not what answers).
        clock.advance(Clock.MINUTE_MS)
        val totp = "JBSWY3DPEHPK3PXP"
        s.db.tx { it.exec("UPDATE users SET totpSecret=?, totpEnrolledAt=1, totpLastStep=0 WHERE userId=?", totp, me.userId) }
        val near = (-2..2).map { Flow.totp(totp, clock.now() + it * 30_000L) }.toSet()
        val wrongCode = (0..9).map { "$it".repeat(6) }.first { it !in near }
        val fails = WideKit.rowsOf(s, "login_fail", me.userId)
        repeat(3) {
            val r = c.signIn(me.loginBody(secret = b32(), totp = wrongCode), s, ip = ip)
            assertEquals(401, r.status.value, r.bodyAsText())
        }
        WideLimitsSeam.flushFailureRows(s)
        assertEquals(fails + 3, WideKit.rowsOf(s, "login_fail", me.userId), "each wrong code after the right password recorded")
    }

    /**
     * The kinds written only for a caller who proved nothing are never written straight, one per request: no
     * `audit.on` or `audit.denied` call in the server's sources names one of them.
     */
    @Test
    fun noRouteWritesAnUnauthenticatedFailureStraight() {
        val strays = WideKit.mainSources().flatMap { f ->
            WideKit.stripComments(f.readText()).withIndex().filter { (_, line) ->
                (line.contains("audit.on(") || line.contains("audit.denied(")) && WideKit.ONLY_UNAUTH_FAILURE_KINDS.any { k -> line.contains("\"$k\"") }
            }.map { "${f.name}:${it.index + 1}: ${it.value.trim()}" }
        }
        assertTrue(strays.isEmpty(), "failures written one per request:\n" + strays.joinToString("\n"))
    }
}
