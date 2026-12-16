package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.server.TwoStepLockKit.Spec
import io.silencelen.andvari.server.TwoStepLockKit.authenticates
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.enrol
import io.silencelen.andvari.server.TwoStepLockKit.mailCount
import io.silencelen.andvari.server.TwoStepLockKit.right
import io.silencelen.andvari.server.TwoStepLockKit.rightCodeTry
import io.silencelen.andvari.server.TwoStepLockKit.sessionOf
import io.silencelen.andvari.server.TwoStepLockKit.signInWith
import io.silencelen.andvari.server.TwoStepLockKit.wrong
import io.silencelen.andvari.server.TwoStepLockKit.wrongCodeTries
import io.silencelen.andvari.server.TwoStepLockSeam.MAIL_LOCKED
import io.silencelen.andvari.server.TwoStepLockSeam.MAIL_WRONG_CODE
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * CONTROLS, green today and green after the change: the lock refuses nobody it should not. Within the limit a right
 * code signs in; only a wrong or replayed code after a RIGHT password counts (a missing code is every normal
 * sign-in's first step, and a wrong password is the address back-off's business); codes older than the window drop
 * out; one account's count never touches another's.
 */
class TwoStepLockControlsTest {

    @Test
    fun nineWrongCodes_thenARightCode_signsIn() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        val r = rightCodeTry(this, me, a)
        assertEquals(200, r.status.value, r.bodyAsText())
        assertEquals(200, authenticates(this, sessionOf(r.bodyAsText()).accessToken))
        assertEquals(0, mailCount(s, MAIL_LOCKED, me.email))
    }

    @Test
    fun missingCodes_countNothing_andMailNothing() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        repeat(3 * Spec.LOCK_AT) { n ->
            val r = signInWith(this, me) { null }
            assertEquals(401, r.status.value, "missing code ${n + 1}")
            assertEquals("totp_required", r.errorCode())
        }
        assertEquals(0, mailCount(s, MAIL_WRONG_CODE, me.email), "a missing code sends no mail")
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        val r = rightCodeTry(this, me, a)
        assertEquals(200, r.status.value, "missing codes must not count: ${r.bodyAsText()}")
    }

    @Test
    fun wrongPasswords_countNothing_andMailNothing_whateverTheCode() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        repeat(Spec.LOCK_AT) { n ->
            val r = signInWith(this, me, authKey = b32()) { wrong(a, clock) }
            assertEquals("invalid_credentials", r.errorCode(), "wrong password ${n + 1}, wrong code")
        }
        repeat(Spec.LOCK_AT) { n ->
            val r = signInWith(this, me, authKey = b32()) { right(a, clock) }
            assertEquals("invalid_credentials", r.errorCode(), "wrong password ${n + 1}, right code")
        }
        repeat(Spec.LOCK_AT) { n ->
            val r = signInWith(this, me, authKey = b32()) { null }
            assertEquals("invalid_credentials", r.errorCode(), "wrong password ${n + 1}, no code")
        }
        assertEquals(0, mailCount(s, MAIL_WRONG_CODE, me.email), "a wrong password sends no wrong-code mail")
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        val r = rightCodeTry(this, me, a)
        assertEquals(200, r.status.value, "wrong passwords must not count: ${r.bodyAsText()}")
    }

    @Test
    fun codesOlderThanTheWindow_dropOut() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        clock.advance(Spec.WINDOW_MS + Clock.DAY_MS)
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        val r = rightCodeTry(this, me, a)
        assertEquals(200, r.status.value, "nine within the window must not lock: ${r.bodyAsText()}")
    }

    @Test
    fun oneAccountsCodes_neverTouchAnothers() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val you = Flow.member(c, s, "you@example.com")
        val a = enrol(this, me)
        val y = enrol(this, you)
        wrongCodeTries(this, me, a, Spec.LOCK_AT)
        val r = rightCodeTry(this, you, y)
        assertEquals(200, r.status.value, "another account's codes must not lock this one: ${r.bodyAsText()}")
        wrongCodeTries(this, you, y, Spec.LOCK_AT - 1)
        val again = rightCodeTry(this, you, y)
        assertEquals(200, again.status.value, again.bodyAsText())
        assertEquals(0, mailCount(s, MAIL_LOCKED, you.email), "no lock mail to the other account")
    }
}
