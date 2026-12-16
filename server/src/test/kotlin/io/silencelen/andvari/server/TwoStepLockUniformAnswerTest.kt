package io.silencelen.andvari.server

import io.silencelen.andvari.server.TwoStepLockKit.Spec
import io.silencelen.andvari.server.TwoStepLockKit.answerOf
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.enrol
import io.silencelen.andvari.server.TwoStepLockKit.mailCount
import io.silencelen.andvari.server.TwoStepLockKit.right
import io.silencelen.andvari.server.TwoStepLockKit.rightCodeTry
import io.silencelen.andvari.server.TwoStepLockKit.signInWith
import io.silencelen.andvari.server.TwoStepLockKit.waitOutAddress
import io.silencelen.andvari.server.TwoStepLockKit.wrong
import io.silencelen.andvari.server.TwoStepLockKit.wrongCodeTries
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The lock is no oracle. A locked account's sign-in is answered exactly as an ordinary wrong code is (status, body
 * bytes and keys, content type, no `Retry-After`), whatever code is sent, so that someone holding the password cannot
 * tell a lock from a wrong guess, and cannot use a lock to learn that a code was right. Every other answer of the
 * sign-in (a missing code, a wrong password) stays what it was before the lock. The person learns of the lock by mail.
 */
class TwoStepLockUniformAnswerTest {

    @Test
    fun aLockedAccountsSignIn_isAnsweredAsAWrongCode_andEveryOtherAnswerIsUnchanged() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        // The answers before any lock: a wrong code (the first counted one), a missing code, a wrong password.
        val wrongCode = answerOf(signInWith(this, me) { wrong(a, clock) })
        val missingCode = answerOf(signInWith(this, me) { null })
        val wrongPassword = answerOf(signInWith(this, me, authKey = b32()) { right(a, clock) })
        assertEquals(401, wrongCode.status)
        assertEquals(null, wrongCode.retryAfter)
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        // Locked. A right code on a new device:
        val locked = answerOf(rightCodeTry(this, me, a))
        // FIX-DEMAND
        assertEquals(wrongCode.status, locked.status, "a locked account's right code must get the wrong-code status: ${locked.body}")
        assertEquals(wrongCode.keys, locked.keys, "the same body keys")
        assertEquals(wrongCode.body, locked.body, "the same body, byte for byte")
        assertEquals(wrongCode.contentType, locked.contentType)
        assertEquals(wrongCode.retryAfter, locked.retryAfter, "no wait named")
        // On the known device, and with a wrong code: the same answer.
        assertEquals(wrongCode, answerOf(rightCodeTry(this, me, a, deviceId = me.deviceId)), "a right code on the known device")
        assertEquals(wrongCode, answerOf(signInWith(this, me) { wrong(a, clock) }), "a wrong code while locked")
        // A missing code and a wrong password are answered as before the lock: the lock shows through no other answer.
        assertEquals(missingCode, answerOf(signInWith(this, me) { null }), "a missing code while locked")
        assertEquals(wrongPassword, answerOf(signInWith(this, me, authKey = b32()) { right(a, clock) }), "a wrong password while locked")
        // The person learns of it by mail.
        assertEquals(1, mailCount(s, TwoStepLockSeam.MAIL_LOCKED, me.email))
    }

    @Test
    fun aLockedAccountsPickup_isAnsweredAsAWrongCodeAtThePickup() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        val link = TwoStepLockSeam.approvedLink(c, s, me, me.token)
        waitOutAddress(this, me.email)
        val wrongCode = answerOf(TwoStepLockSeam.pickUp(c, link, wrong(a, clock), me.authKey))
        assertEquals(401, wrongCode.status)
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        waitOutAddress(this, me.email)
        val locked = answerOf(TwoStepLockSeam.pickUp(c, link, right(a, clock), me.authKey))
        // FIX-DEMAND
        assertEquals(wrongCode.status, locked.status, "a locked account's right code at the pickup must get the wrong-code status: ${locked.body}")
        assertEquals(wrongCode, locked)
    }
}
