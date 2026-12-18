package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.server.TwoStepLockKit.Spec
import io.silencelen.andvari.server.TwoStepLockKit.answerOf
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.factorOf
import io.silencelen.andvari.server.TwoStepLockKit.legacyMember
import io.silencelen.andvari.server.TwoStepLockKit.mailCount
import io.silencelen.andvari.server.TwoStepLockKit.right
import io.silencelen.andvari.server.TwoStepLockKit.rightCodeTry
import io.silencelen.andvari.server.TwoStepLockKit.upgradeTry
import io.silencelen.andvari.server.TwoStepLockKit.wrong
import io.silencelen.andvari.server.TwoStepLockKit.wrongCodeTries
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The legacy upgrade's verify (row 95) checks a two-step code before it hands out the ticket and the keys, as a sign-in
 * does, so it counts on the SAME account count and answers to the SAME lock. A wrong or replayed code there, after the
 * right old password, is counted with the codes at the sign-in and at the device-link pickup; and a locked account's
 * upgrade verify is refused with the uniform answer, a right code too (no ticket, so no commit), with no way around the
 * lock: the old sign-in stays as it was, no device and no session are made, no session ends and no upgrade mail goes
 * out. An account still in the old sign-in form has no other way in, so an upgrade outside the lock would be a way past it.
 *
 * Before the change, a wrong code at the upgrade counted only on the in-memory address back-off.
 */
class TwoStepLockUpgradeTest {

    @Test
    fun wrongCodesAtTheUpgradeVerify_count_andTenLockIt_andALockedVerifyIsRefusedWithNoWayAround() = bed {
        val (me, a) = legacyMember(this, "old@example.com")
        // The answer to a wrong code at the verify (row 95) before any lock (the first counted one), then nine more: ten.
        val wrongCode = answerOf(upgradeTry(this, me) { wrong(a, clock) })
        assertEquals(401, wrongCode.status, wrongCode.body)
        assertEquals(null, wrongCode.retryAfter)
        for (n in 2..Spec.LOCK_AT) {
            val r = upgradeTry(this, me) { wrong(a, clock) }
            assertEquals(401, r.status.value, "wrong code $n at the upgrade verify (row 95): ${r.bodyAsText()}")
            assertEquals("invalid_credentials", r.errorCode())
        }
        // Locked. A right code at the verify (row 95):
        val before = SigninKit.snapshot(s, me.userId)
        val locked = answerOf(upgradeTry(this, me) { right(a, clock) })
        // FIX-DEMAND
        assertEquals(wrongCode.status, locked.status, "a locked account's upgrade verify must refuse a right code: ${locked.body}")
        assertEquals(wrongCode, locked, "with the wrong-code answer, byte for byte")
        // No way around the lock: nothing changed.
        assertEquals(before, SigninKit.snapshot(s, me.userId), "the old sign-in stays, no device or session is made, no session ends")
        assertEquals(0, mailCount(s, SIGN_IN_UPGRADED, me.email), "no upgrade mail")
        assertEquals(a, factorOf(s, me.userId))
    }

    @Test
    fun wrongCodesAtTheUpgradeVerify_andAtTheSignIn_addUpOnTheSameAccount() = bed {
        val (me, a) = legacyMember(this, "old@example.com")
        // Five wrong codes at the upgrade's verify (row 95) ...
        for (n in 1..5) {
            val r = upgradeTry(this, me) { wrong(a, clock) }
            assertEquals(401, r.status.value, "wrong code $n at the upgrade verify (row 95): ${r.bodyAsText()}")
            assertEquals("invalid_credentials", r.errorCode())
        }
        // ... then the owner's own upgrade with a right code, within the limit: it goes through, and from then on the
        // account signs in with its sign-in key. It hands out a session as a sign-in does, and a sign-in that gets in
        // does not reset the count.
        val up = upgradeTry(this, me) { right(a, clock) }
        assertEquals(200, up.status.value, up.bodyAsText())
        // ... and five at the sign-in: ten for the account.
        wrongCodeTries(this, me, a, 5)
        // FIX-DEMAND
        val r = rightCodeTry(this, me, a)
        assertEquals(401, r.status.value, "five wrong codes at the upgrade verify (row 95) and five at the sign-in must lock the account: ${r.bodyAsText()}")
        assertEquals("invalid_credentials", r.errorCode())
    }
}
