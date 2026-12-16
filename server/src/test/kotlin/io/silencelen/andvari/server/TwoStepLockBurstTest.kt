package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.server.TwoStepLockKit.Spec
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.enrol
import io.silencelen.andvari.server.TwoStepLockKit.mailCount
import io.silencelen.andvari.server.TwoStepLockKit.rightCodeTry
import io.silencelen.andvari.server.TwoStepLockKit.wrong
import io.silencelen.andvari.server.TwoStepLockKit.wrongCodeTries
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The two-step lock's check and its refusal's count are one decision (spec 03 §2.3): the lock is read, a right code
 * consumed or the refusal written with its count, the lock and the mail decision, all in one transaction. A burst of
 * parallel tries from many client addresses, each with the right password, then gets no more code guesses than
 * [Spec.LOCK_AT] for the account: no try can pass the lock's check before the refusal that locks it lands.
 */
class TwoStepLockBurstTest {

    private fun counted(s: Services, userId: String): Long = s.db.read { c ->
        c.count("SELECT COUNT(*) FROM audit WHERE userId=? AND type IN ('login_fail','device_link_pickup_denied') AND meta='totp'", userId)
    }

    private fun locks(s: Services, userId: String): Long = s.db.read { c ->
        c.count("SELECT COUNT(*) FROM audit WHERE userId=? AND type='totp_lock'", userId)
    }

    private fun lastStep(s: Services, userId: String): Long = s.db.read { c ->
        c.queryOne("SELECT totpLastStep FROM users WHERE userId=?", userId) { it.getLong(1) }!!
    }

    @Test
    fun atNineCounted_aParallelBurstOfWrongCodesFromManyAddresses_locksOnce_mailsOnce_andNoCodeIsAcceptedAfterTheTenth() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        // A link a signed-in device approved, so that the burst also takes the pickup's road (row 66).
        val link = TwoStepLockSeam.approvedLink(c, s, me, me.token)
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        // The owner signs in on a new device: that clears the address back-off (never the account's count), so the
        // burst's sign-ins reach the code check, as tries from many addresses do once the back-off has lapsed.
        val owner = rightCodeTry(this, me, a)
        assertEquals(200, owner.status.value, owner.bodyAsText())
        assertEquals((Spec.LOCK_AT - 1).toLong(), counted(s, me.userId))
        assertEquals(0L, locks(s, me.userId))
        val stepBefore = lastStep(s, me.userId)
        s.limiter.clear()

        // The burst: wrong codes, each from its own client address with the right password, at the sign-in and at the
        // pickup, all in flight together.
        val code = wrong(a, clock)
        val answers = coroutineScope {
            val signIns = List(BURST) { async { TwoStepLockSeam.signIn(c, s, me, code) } }
            val pickups = List(BURST) { async { TwoStepLockSeam.pickUp(c, link, code, me.authKey) } }
            (signIns + pickups).awaitAll()
        }
        // Each try was refused with the uniform 401 (at the code check, or at the proof when a device's back-off took its
        // reservation there) or held by a back-off before it (429). Every try that reached the code check is counted.
        val statuses = answers.map { it.status.value }
        assertTrue(statuses.all { it == 401 || it == 429 }, "$statuses")
        val reached = counted(s, me.userId) - (Spec.LOCK_AT - 1)
        assertTrue(reached >= 1, "no try of the burst reached the code check: $statuses")
        assertTrue(reached <= statuses.count { it == 401 }, "counted $reached, answered 401: $statuses")
        // The count reached the lock exactly once, and the lock mail went out once.
        assertEquals(1L, locks(s, me.userId), "one lock, whatever the burst's width")
        assertEquals(1, mailCount(s, TwoStepLockSeam.MAIL_LOCKED, me.email))

        // Then a right code, from yet another address: refused with the uniform answer, and never consumed.
        val right = rightCodeTry(this, me, a)
        assertEquals(401, right.status.value, "a right code after the tenth refusal: ${right.bodyAsText()}")
        assertEquals("invalid_credentials", right.errorCode())
        assertEquals(stepBefore, lastStep(s, me.userId), "no code is accepted after the tenth refusal")
        assertEquals(1L, locks(s, me.userId))
        assertEquals(1, mailCount(s, TwoStepLockSeam.MAIL_LOCKED, me.email))
    }

    /**
     * The decision itself, on one connection: at nine counted, the tenth wrong code and then a right one decided inside
     * ONE transaction. The right one meets the lock the tenth wrote in that same transaction: refused, counted, never
     * consumed. The route answers only after the transaction, so the lock's read and the refusal can never be split.
     */
    @Test
    fun theLocksRead_theConsume_andTheCountedRefusal_areOneDecisionInOneTransaction() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        val stepBefore = lastStep(s, me.userId)
        clock.advance(TwoStepLockKit.STEP_MS)
        val step = TotpCheck.verify(a, Flow.totp(a, clock.now()), stepBefore, clock.now())
        assertTrue(step != null, "a right code at a fresh step")
        val (tenth, rightOne) = s.db.tx { c ->
            TwoStepLock.decide(s, c, me.userId, null, "login_fail", randomIp()) to
                TwoStepLock.decide(s, c, me.userId, step, "login_fail", randomIp())
        }
        assertEquals(false, tenth)
        assertEquals(false, rightOne, "a right code after the tenth refusal, in the same transaction")
        assertEquals(stepBefore, lastStep(s, me.userId))
        assertEquals((Spec.LOCK_AT + 1).toLong(), counted(s, me.userId))
        assertEquals(1L, locks(s, me.userId))
        assertEquals(1, mailCount(s, TwoStepLockSeam.MAIL_LOCKED, me.email))
    }

    private companion object {
        /** Tries per road in the burst: more than either back-off lets through at once. */
        const val BURST = 8
    }
}
