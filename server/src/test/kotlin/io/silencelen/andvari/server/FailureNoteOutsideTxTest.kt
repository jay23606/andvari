package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Counting a failure never writes to the database on the request that failed ([FailureRows.note]): it only counts in
 * memory, and when the counting is full or a count is older than the period it asks the background work to write.
 * Before, a note in either case wrote at once, inside the route's own transaction (the sign-up code check counts its
 * failure there), which committed the route's half-done work and left the route's own commit to fail: an honest caller
 * who mistyped a code got a 500. Callers past the bound are kept in one count per kind, so after a flush every failure
 * is on record.
 */
class FailureNoteOutsideTxTest {
    private val post = HttpMethod.Post
    private val email = "mistyped@example.com"
    private val callerIp = "198.51.100.7"

    private fun counted(s: Services, kind: String): Long =
        s.db.read { c -> c.queryAll("SELECT meta FROM audit WHERE type=?", kind) { it.getString(1) } }.sumOf { FailureRows.countOf(it) }

    private fun attempts(s: Services): Long? =
        s.db.read { c -> c.queryOne("SELECT attempts FROM signup_codes WHERE emailHash=?", s.config.addressHash(email)) { it.getLong(1) } }

    /** A live sign-up code for [email], so a wrong code counts an attempt on its row (the route's own write). */
    private fun liveCode(s: Services, clock: MutableClock) = s.db.tx { c ->
        c.exec(
            "INSERT INTO signup_codes(emailHash,codeMac,expiresAt,attempts) VALUES(?,?,?,0)",
            s.config.addressHash(email), Signup.codeMac(s.config.signupSecret!!, email, "123456"), clock.ms + Signup.CODE_TTL_MS,
        )
    }

    @Test
    fun aWrongCode_whenTheCountingIsFull_getsTheNormalAnswer() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        liveCode(s, clock)
        val full = FailureRows.MAX_KEYS
        for (i in 0 until full) s.failureRows.note("signup_verify_fail", "10.${(i shr 16) and 255}.${(i shr 8) and 255}.${i and 255}")
        assertEquals(0L, counted(s, "signup_verify_fail"), "nothing written while counting")

        val r = c.call(post, "/api/v1/signup/verify", """{"email":"$email","code":"000000"}""", ip = callerIp)
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_code", r.errorCode())
        assertEquals(1L, attempts(s), "the wrong code counted on the code's row")
        assertEquals(0L, counted(s, "signup_verify_fail"), "nothing written on the request")
        assertEquals(true, s.failureRows.size() <= FailureRows.MAX_KEYS, "the counting stays under its bound")

        s.failureRows.flush()
        assertEquals(full + 1L, counted(s, "signup_verify_fail"), "every failure on record, the one past the bound included")
        assertEquals(0, s.failureRows.size())
    }

    @Test
    fun aWrongCode_whenTheCallersCountIsStale_getsTheNormalAnswer() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        s.failureRows.note("signup_verify_fail", callerIp)
        clock.advance(FailureRows.PERIOD_MS + 1)
        liveCode(s, clock)

        val r = c.call(post, "/api/v1/signup/verify", """{"email":"$email","code":"000000"}""", ip = callerIp)
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_code", r.errorCode())
        assertEquals(1L, attempts(s), "the wrong code counted on the code's row")
        assertEquals(0L, counted(s, "signup_verify_fail"), "nothing written on the request")

        s.failureRows.flush()
        assertEquals(2L, counted(s, "signup_verify_fail"), "both failures on record")
    }
}
