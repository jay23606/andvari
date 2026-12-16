package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.server.TwoStepLockKit.Spec
import io.silencelen.andvari.server.TwoStepLockKit.assistedBed
import io.silencelen.andvari.server.TwoStepLockKit.assistedRecovery
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.enrol
import io.silencelen.andvari.server.TwoStepLockKit.factorOf
import io.silencelen.andvari.server.TwoStepLockKit.liveSession
import io.silencelen.andvari.server.TwoStepLockKit.mailCount
import io.silencelen.andvari.server.TwoStepLockKit.restart
import io.silencelen.andvari.server.TwoStepLockKit.right
import io.silencelen.andvari.server.TwoStepLockKit.rightCodeTry
import io.silencelen.andvari.server.TwoStepLockKit.serve
import io.silencelen.andvari.server.TwoStepLockKit.sessionOf
import io.silencelen.andvari.server.TwoStepLockKit.signInWith
import io.silencelen.andvari.server.TwoStepLockKit.waitOutAddress
import io.silencelen.andvari.server.TwoStepLockKit.wrong
import io.silencelen.andvari.server.TwoStepLockKit.wrongCodeTries
import io.silencelen.andvari.server.TwoStepLockKit.wrongCodeTry
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Someone who has the password must not be able to keep guessing two-step codes. Every wrong or replayed code sent
 * after a right password, at a sign-in or at a device-link pickup, is counted for the ACCOUNT: stored, so a restart
 * keeps it; whatever client address or device it came from; not cleared by the owner's own sign-ins. When the account
 * has [Spec.LOCK_AT] of them within [Spec.WINDOW_MS] (and since its last unlock event), its two-step sign-in is locked:
 * every code is refused, a right one too, with the uniform answer. Time alone never lifts the lock; a master password
 * change from a still signed-in device, a recovery with the kit or with the operator's help, or the operator's command
 * does, and the count then starts again after that event.
 *
 * Before the change, wrong codes counted only on the in-memory address back-off: a restart or the owner's next
 * sign-in cleared them, and a patient guesser had about 96 tries a day without end.
 */
class TwoStepLockCountTest {

    @Test
    fun wrongAndReplayedCodes_countPerAccount_overAddressesDevicesAndTheOwnersSignIns_andTenLockEvenARightCode() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        // Three rounds. The owner signs in on the known device with a right code; then three codes follow, each from
        // its own client address: the owner's code replayed, a wrong code naming the owner's device row with a made-up
        // device secret, and a wrong code from a new device.
        for (round in 1..3) {
            var ownerCode = ""
            val owner = signInWith(this, me, deviceId = me.deviceId) { right(a, clock).also { ownerCode = it } }
            assertEquals(200, owner.status.value, "the owner's sign-in in round $round: ${owner.bodyAsText()}")
            val replay = signInWith(this, me) { ownerCode }
            assertEquals(401, replay.status.value, "a replayed code in round $round")
            assertEquals("invalid_credentials", replay.errorCode())
            val borrowed = signInWith(this, me, deviceId = me.deviceId, secret = b32()) { wrong(a, clock) }
            assertEquals("invalid_credentials", borrowed.errorCode(), "a wrong code on the owner's row in round $round")
            wrongCodeTry(this, me, a, label = "from a new device in round $round")
        }
        // Nine counted: within the limit, the owner still signs in.
        val ninth = rightCodeTry(this, me, a, deviceId = me.deviceId)
        assertEquals(200, ninth.status.value, ninth.bodyAsText())
        // The tenth.
        wrongCodeTry(this, me, a, label = "the tenth")
        // FIX-DEMAND: the account's two-step sign-in is locked. A right code is refused with the uniform answer, on a
        // new device and on the known one, from a client address never used before.
        val fresh = rightCodeTry(this, me, a)
        assertEquals(401, fresh.status.value, "a right code after ${Spec.LOCK_AT} counted codes must be refused: ${fresh.bodyAsText()}")
        assertEquals("invalid_credentials", fresh.errorCode())
        val known = rightCodeTry(this, me, a, deviceId = me.deviceId)
        assertEquals(401, known.status.value, "on the known device too: ${known.bodyAsText()}")
        assertEquals("invalid_credentials", known.errorCode())
        // The lock leaves the factor as it is.
        assertEquals(a, factorOf(s, me.userId))
    }

    @Test
    fun wrongCodesAtADeviceLinkPickup_countOnTheSameAccount_andThePickupIsLockedToo() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        val link = TwoStepLockSeam.approvedLink(c, s, me, me.token)
        // Five wrong codes at the pickup, with the right password and the link's proof ...
        for (n in 1..5) {
            waitOutAddress(this, me.email)
            val r = TwoStepLockSeam.pickUp(c, link, wrong(a, clock), me.authKey)
            assertEquals(401, r.status.value, "pickup $n: ${r.bodyAsText()}")
            assertEquals("invalid_credentials", r.errorCode())
        }
        // ... and five at the sign-in: ten for the account.
        wrongCodeTries(this, me, a, 5)
        // FIX-DEMAND: the sign-in refuses a right code ...
        val signIn = rightCodeTry(this, me, a)
        assertEquals(401, signIn.status.value, "ten codes over the pickup and the sign-in must lock the account: ${signIn.bodyAsText()}")
        assertEquals("invalid_credentials", signIn.errorCode())
        // ... and so does the pickup.
        waitOutAddress(this, me.email)
        val pick = TwoStepLockSeam.pickUp(c, link, right(a, clock), me.authKey)
        assertEquals(401, pick.status.value, pick.bodyAsText())
        assertEquals("invalid_credentials", pick.errorCode())
    }

    @Test
    fun theCountAndTheLock_surviveARestart() {
        val clock = MutableClock(TwoStepLockKit.START)
        val first = TestKit.services(clock = clock)
        lateinit var me: Me
        lateinit var a: String
        serve(first, clock) {
            Flow.finishSetup(c, s)
            me = Flow.member(c, s, "me@example.com")
            a = enrol(this, me)
            wrongCodeTries(this, me, a, 6)
        }
        // The server starts again: nothing in memory survives.
        val second = restart(first, clock)
        serve(second, clock) {
            wrongCodeTries(this, me, a, 4)
            // FIX-DEMAND: six before the restart and four after are ten for the account.
            val r = rightCodeTry(this, me, a)
            assertEquals(401, r.status.value, "the count must be stored, not kept in memory: ${r.bodyAsText()}")
            assertEquals("invalid_credentials", r.errorCode())
        }
        // Once more: the lock itself is stored.
        val third = restart(second, clock)
        serve(third, clock) {
            val r = rightCodeTry(this, me, a)
            assertEquals(401, r.status.value, "the lock must survive a restart: ${r.bodyAsText()}")
            assertEquals(a, factorOf(s, me.userId))
        }
        third.close()
    }

    @Test
    fun codesWithinThirtyDays_addUp_andTheSweepKeepsThem() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        clock.advance(Spec.WINDOW_MS - Clock.DAY_MS)
        // The server's own daily sweep runs in between and must keep what the count reads.
        s.janitor.sweep()
        wrongCodeTry(this, me, a, label = "a day before the first one leaves the window")
        // FIX-DEMAND
        val r = rightCodeTry(this, me, a)
        assertEquals(401, r.status.value, "ten codes within thirty days must lock: ${r.bodyAsText()}")
    }

    @Test
    fun theLockIsNeverLiftedByTime_andAPasswordChangeFromASignedInDeviceLiftsIt() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT)
        // FIX-DEMAND
        val locked = rightCodeTry(this, me, a)
        assertEquals(401, locked.status.value, "locked: ${locked.bodyAsText()}")
        // A day, a week, past the window (every counted code has left it), and sixty days: still locked.
        var waited = 0L
        for (days in listOf(1L, 7L, 31L, 60L)) {
            clock.advance(days * Clock.DAY_MS - waited)
            waited = days * Clock.DAY_MS
            val r = rightCodeTry(this, me, a)
            assertEquals(401, r.status.value, "time alone must never lift the lock: still locked after $days days: ${r.bodyAsText()}")
            assertEquals("invalid_credentials", r.errorCode())
        }
        // The owner changes the master password from a device still signed in: the lock is lifted.
        val newKey = b32()
        val pw = TwoStepLockSeam.changePassword(c, me, liveSession(s, me), newKey)
        assertEquals(200, pw.status.value, pw.bodyAsText())
        val after = rightCodeTry(this, me, a, authKey = newKey)
        assertEquals(200, after.status.value, "a password change must lift the lock: ${after.bodyAsText()}")
    }

    @Test
    fun aPasswordChange_liftsTheLock_andTheCountStartsAgainAfterIt() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT)
        // FIX-DEMAND
        val locked = rightCodeTry(this, me, a)
        assertEquals(401, locked.status.value, "locked: ${locked.bodyAsText()}")
        val newKey = b32()
        val pw = TwoStepLockSeam.changePassword(c, me, liveSession(s, me), newKey)
        assertEquals(200, pw.status.value, pw.bodyAsText())
        // The ten before the change are within the window, but not since the unlock event: nine more are within the limit.
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1, authKey = newKey)
        val ninth = rightCodeTry(this, me, a, authKey = newKey)
        assertEquals(200, ninth.status.value, "the count must start again after the unlock: ${ninth.bodyAsText()}")
        // And it is counting: the tenth since the change locks again.
        wrongCodeTry(this, me, a, authKey = newKey, label = "the tenth since the change")
        val again = rightCodeTry(this, me, a, authKey = newKey)
        assertEquals(401, again.status.value, again.bodyAsText())
    }

    @Test
    fun theOperatorsCommand_liftsTheLock_mailsTheOwner_andTheCountStartsAgainAfterIt() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT)
        // FIX-DEMAND
        val locked = rightCodeTry(this, me, a)
        assertEquals(401, locked.status.value, "locked: ${locked.bodyAsText()}")
        TwoStepLockSeam.operatorUnlock(s, me.email)
        // The same password and a right code sign in again, and the owner hears of it by mail, once.
        val after = rightCodeTry(this, me, a)
        assertEquals(200, after.status.value, "the operator's command must lift the lock: ${after.bodyAsText()}")
        assertEquals(1, mailCount(s, TwoStepLockSeam.MAIL_UNLOCKED, me.email))
        wrongCodeTries(this, me, a, Spec.LOCK_AT - 1)
        val ninth = rightCodeTry(this, me, a)
        assertEquals(200, ninth.status.value, "the count must start again after the unlock: ${ninth.bodyAsText()}")
    }

    @Test
    fun aKitRecovery_liftsTheLock_andTheCountStartsAgainAfterIt() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT)
        // FIX-DEMAND
        val locked = rightCodeTry(this, me, a)
        assertEquals(401, locked.status.value, "locked: ${locked.bodyAsText()}")
        // The recovery turns two-step sign-in off (as it does today) and is an unlock event.
        val newKey = b32()
        val rec = TwoStepLockSeam.kitRecover(c, me, newKey)
        assertEquals(200, rec.status.value, rec.bodyAsText())
        val recovered = sessionOf(rec.bodyAsText())
        assertEquals(null, factorOf(s, me.userId))
        val plain = signInWith(this, me, authKey = newKey) { null }
        assertEquals(200, plain.status.value, plain.bodyAsText())
        // Two-step sign-in on again: the ten codes before the recovery do not count against the new factor.
        val b = enrol(this, me, recovered.accessToken, authKey = newKey)
        wrongCodeTries(this, me, b, Spec.LOCK_AT - 1, authKey = newKey)
        val ninth = rightCodeTry(this, me, b, authKey = newKey)
        assertEquals(200, ninth.status.value, "the count must start again after the recovery: ${ninth.bodyAsText()}")
    }

    @Test
    fun anAssistedRecovery_liftsTheLock_andTheCountStartsAgainAfterIt() = assistedBed("me@example.com") { op, me ->
        val a = enrol(this, me)
        wrongCodeTries(this, me, a, Spec.LOCK_AT)
        // FIX-DEMAND
        val locked = rightCodeTry(this, me, a)
        assertEquals(401, locked.status.value, "locked: ${locked.bodyAsText()}")
        // The owner recovers with the operator's help (the request, its hold, the operator's answer, the commit). Its
        // commit is the same credential reset as the kit's: it turns two-step sign-in off and is an unlock event.
        val newKey = b32()
        val rec = assistedRecovery(this, op, me, newKey)
        assertEquals(200, rec.status.value, rec.bodyAsText())
        val recovered = sessionOf(rec.bodyAsText())
        assertEquals(null, factorOf(s, me.userId))
        val plain = signInWith(this, me, authKey = newKey) { null }
        assertEquals(200, plain.status.value, plain.bodyAsText())
        // Two-step sign-in on again: the ten codes before the recovery do not count against the new factor.
        val b = enrol(this, me, recovered.accessToken, authKey = newKey)
        wrongCodeTries(this, me, b, Spec.LOCK_AT - 1, authKey = newKey)
        val ninth = rightCodeTry(this, me, b, authKey = newKey)
        assertEquals(200, ninth.status.value, "the count must start again after the recovery with the operator's help: ${ninth.bodyAsText()}")
    }
}
