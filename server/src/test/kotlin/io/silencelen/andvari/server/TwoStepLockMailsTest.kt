package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.server.TwoStepLockKit.Spec
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.enrol
import io.silencelen.andvari.server.TwoStepLockKit.holdsCode
import io.silencelen.andvari.server.TwoStepLockKit.mailCount
import io.silencelen.andvari.server.TwoStepLockKit.mails
import io.silencelen.andvari.server.TwoStepLockKit.restart
import io.silencelen.andvari.server.TwoStepLockKit.rightCodeTry
import io.silencelen.andvari.server.TwoStepLockKit.serve
import io.silencelen.andvari.server.TwoStepLockKit.signInWith
import io.silencelen.andvari.server.TwoStepLockKit.wrong
import io.silencelen.andvari.server.TwoStepLockKit.wrongCodeTry
import io.silencelen.andvari.server.TwoStepLockSeam.MAIL_LOCKED
import io.silencelen.andvari.server.TwoStepLockSeam.MAIL_WRONG_CODE
import io.silencelen.andvari.server.TwoStepLockSeam.WRONG_CODE_MAIL_WINDOW_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The owner hears of a guesser by mail, not once per guess. The first wrong or replayed code after a right password
 * sends one mail ("someone used your password but not your code"), and no more within [WRONG_CODE_MAIL_WINDOW_MS];
 * the lock sends one mail of its own. The sign-in itself never tells (the uniform answer), so the mail is how the
 * person learns of it. Neither mail holds a code. The mails come from the server's existing outbox.
 *
 * Before the change, no mail went out at all: the owner saw nothing but audit rows.
 */
class TwoStepLockMailsTest {

    @Test
    fun theFirstWrongCode_mailsOnce_theNextEightNone_andTheTenthMailsTheLockOnce() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        val sent = ArrayList<String>()
        sent += wrongCodeTry(this, me, a, label = "the first")
        // FIX-DEMAND
        assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email), "the first wrong code after a right password must mail the owner")
        for (n in 2..Spec.LOCK_AT - 1) {
            sent += wrongCodeTry(this, me, a, label = "number $n")
            assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email), "no second wrong-code mail at code $n")
            assertEquals(0, mailCount(s, MAIL_LOCKED, me.email), "no lock mail before the lock, at code $n")
        }
        sent += wrongCodeTry(this, me, a, label = "the tenth")
        assertEquals(1, mailCount(s, MAIL_LOCKED, me.email), "the lock must mail the owner once")
        assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email))
        // Tries on the locked account (wrong, right, missing code) send nothing more.
        sent += wrongCodeTry(this, me, a, label = "while locked")
        val r = rightCodeTry(this, me, a)
        assertEquals(401, r.status.value, r.bodyAsText())
        val missing = signInWith(this, me) { null }
        assertEquals(401, missing.status.value, missing.bodyAsText())
        assertEquals(1, mailCount(s, MAIL_LOCKED, me.email), "one lock mail, not one per try")
        assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email))
        // Both went to the account's address and hold none of the codes sent.
        for ((template, _, text) in mails(s, MAIL_WRONG_CODE, me.email) + mails(s, MAIL_LOCKED, me.email)) {
            for (code in sent) assertFalse(holdsCode(text, code), "$template holds a code that was sent: $code")
        }
    }

    @Test
    fun theWrongCodeMail_isAtMostOnePerWindow_notOnePerCode() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTry(this, me, a, label = "the first")
        // FIX-DEMAND
        assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email), "the first wrong code must mail the owner")
        clock.advance(WRONG_CODE_MAIL_WINDOW_MS - Clock.MINUTE_MS)
        wrongCodeTry(this, me, a, label = "a minute before the window ends")
        assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email), "none within the window")
        clock.advance(2 * Clock.MINUTE_MS)
        wrongCodeTry(this, me, a, label = "a minute after the window ends")
        assertEquals(2, mailCount(s, MAIL_WRONG_CODE, me.email), "the first wrong code of a new window mails again")
        assertEquals(0, mailCount(s, MAIL_LOCKED, me.email), "three codes do not lock")
    }

    @Test
    fun theMailWindow_survivesARestart() {
        val clock = MutableClock(TwoStepLockKit.START)
        val first = TestKit.services(clock = clock)
        lateinit var me: Me
        lateinit var a: String
        serve(first, clock) {
            Flow.finishSetup(c, s)
            me = Flow.member(c, s, "me@example.com")
            a = enrol(this, me)
            wrongCodeTry(this, me, a, label = "before the restart")
            // FIX-DEMAND
            assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email), "the first wrong code must mail the owner")
        }
        val second = restart(first, clock)
        serve(second, clock) {
            clock.advance(Clock.HOUR_MS)
            wrongCodeTry(this, me, a, label = "after the restart")
            assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email), "a restart must not open a new mail window")
        }
        second.close()
    }

    @Test
    fun aMissingCode_orAWrongPassword_mailsNothing() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        // FIX-DEMAND (the ordering guard): the first mail-worthy code is mailed ...
        wrongCodeTry(this, me, a, label = "the first")
        assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email), "the first wrong code must mail the owner")
        // ... and a new window opens, in which sign-ins without a code, and wrong passwords with any code, send nothing.
        clock.advance(WRONG_CODE_MAIL_WINDOW_MS + Clock.MINUTE_MS)
        repeat(5) {
            val r = signInWith(this, me) { null }
            assertEquals("totp_required", r.errorCode())
        }
        repeat(5) {
            val r = signInWith(this, me, authKey = b32()) { wrong(a, clock) }
            assertEquals("invalid_credentials", r.errorCode())
        }
        assertEquals(1, mailCount(s, MAIL_WRONG_CODE, me.email), "a missing code or a wrong password is not a wrong code after a right password")
        assertEquals(0, mailCount(s, MAIL_LOCKED, me.email))
    }
}
