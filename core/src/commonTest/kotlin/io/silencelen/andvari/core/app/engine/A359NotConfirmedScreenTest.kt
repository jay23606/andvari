package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.engine.A359NotConfirmedSeam.notConfirmed
import io.silencelen.andvari.core.trust.InstanceKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Who can recover the account, as core's recovery screen says it: decided by the account state's own recovery record
 * alone. With no record there, or one this build cannot read, the screen says "not confirmed", never "Only me", whatever
 * the server serves or holds (an escrow or none, a card with a recovery key or none, a public or a private card), and
 * nothing is written by itself. A readable record decides it as today.
 */
class A359NotConfirmedScreenTest {
    // ---- rule 1: the record missing ----

    private fun missingRecordIsNotConfirmed(kind: InstanceKind, withKey: Boolean) = runBlocking<Unit> {
        val r = A359Rig(kind, withKey)
        val a = r.signUp()
        r.serveRecovery(a, null)
        r.escrowHeld(true)
        val from = r.front.log.size
        val b = r.signIn()
        for (held in listOf(true, false)) {
            r.escrowHeld(held)
            val screen = r.open(b)
            val why = "$kind card, key ${if (withKey) "named" else "none"}, escrow ${if (held) "held" else "absent"}"
            assertNotEquals(WhoCanRecover.ONLY_ME, screen.whoCanRecover, "$why: never Only me with no record")
            assertEquals(notConfirmed(), screen.whoCanRecover, why)
            if (kind == InstanceKind.PUBLIC || !withKey) assertNull(screen.question, "$why: no operator answer") else assertNotNull(screen.question, "$why: the choice is offered")
        }
        assertEquals(emptyList(), r.recoveryWrites(from), "nothing written by itself at the sign-in or the openings")
    }

    @Test fun aMissingRecordOnAPrivateCardWithARecoveryKeyIsNotConfirmed() = missingRecordIsNotConfirmed(InstanceKind.PRIVATE, withKey = true)

    @Test fun aMissingRecordOnAPrivateCardWithoutARecoveryKeyIsNotConfirmed() = missingRecordIsNotConfirmed(InstanceKind.PRIVATE, withKey = false)

    @Test fun aMissingRecordOnAPublicCardIsNotConfirmed() = missingRecordIsNotConfirmed(InstanceKind.PUBLIC, withKey = true)

    /** After a lock and an unlock the screen is read again from the account state: still not confirmed, still nothing written. */
    @Test fun aMissingRecordStaysNotConfirmedAcrossALockAndAnUnlock() = runBlocking<Unit> {
        val r = A359Rig()
        val a = r.signUp()
        r.serveRecovery(a, null)
        r.escrowHeld(true)
        val b = r.signIn()
        val from = r.front.log.size
        b.lock()
        assertEquals(io.silencelen.andvari.core.app.VaultUnlockResult.DONE, b.unlock(assertNotNull(b.snapshot.locked), r.strong))
        assertEquals(notConfirmed(), r.open(b).whoCanRecover)
        assertEquals(emptyList(), r.recoveryWrites(from), "the unlock writes nothing by itself")
    }

    // ---- rule 2: a record this build cannot read ----

    @Test fun aRecordThisBuildCannotReadIsNotConfirmedAndNeverActedOn() = runBlocking<Unit> {
        for ((name, raw) in A359Rig.UNREADABLE) {
            val r = A359Rig()
            val a = r.signUp()
            r.serveRecovery(a, raw)
            r.escrowHeld(true)
            val from = r.front.log.size
            val b = r.signIn()
            val screen = r.open(b)
            assertNotEquals(WhoCanRecover.ONLY_ME, screen.whoCanRecover, "$name: never Only me")
            assertNotEquals(WhoCanRecover.ME_OR_OPERATOR, screen.whoCanRecover, "$name: never read as operator")
            assertEquals(notConfirmed(), screen.whoCanRecover, name)
            assertEquals(emptyList(), r.recoveryWrites(from), "$name: nothing sealed, written or decided from it")
        }
    }

    // ---- rule 6: a readable record decides the screen as today (green controls) ----

    /** The sign-up's own readable `private` record: Only me, even with a server that says it holds an escrow. */
    @Test fun controlAReadablePrivateRecordShowsOnlyMeWhateverTheServerHolds() = runBlocking<Unit> {
        val r = A359Rig()
        r.signUp()
        r.escrowHeld(true)
        val b = r.signIn()
        assertEquals(WhoCanRecover.ONLY_ME, r.open(b).whoCanRecover)
        r.escrowHeld(false)
        assertEquals(WhoCanRecover.ONLY_ME, r.open(b).whoCanRecover)
    }

    /** A readable `operator` record: me or the operator, and Turn off brings Only me back. */
    @Test fun controlAReadableOperatorRecordShowsMeOrTheOperator() = runBlocking<Unit> {
        val r = A359Rig()
        val a = r.signUp()
        a.recovery.openRecovery()
        a.recovery.reviewOperatorRecovery(r.screen(a))
        assertEquals(RecoveryChangeResult.DONE, a.recovery.turnOnOperatorRecovery(assertNotNull(r.screen(a).warning), true, r.strong))
        val b = r.signIn()
        assertEquals(WhoCanRecover.ME_OR_OPERATOR, r.open(b).whoCanRecover)
        assertEquals(RecoveryChangeResult.DONE, b.recovery.turnOffOperatorRecovery(r.screen(b), r.strong))
        assertEquals(WhoCanRecover.ONLY_ME, r.screen(b).whoCanRecover)
    }
}
