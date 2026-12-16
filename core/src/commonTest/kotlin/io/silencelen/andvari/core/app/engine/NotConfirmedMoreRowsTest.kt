package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.InstanceKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * More rows on the recovery screen's writes. A `409 stale_state` is never sent again for any recovery posture write:
 * Turn off from "me or the operator" and the operator answer each go once, the account state is read again after the
 * answer and the screen shows the record now in force. A public card whose readable record says operator draws the
 * screen with Only me as its one answer.
 */
class NotConfirmedMoreRowsTest {
    private val stale = WireResult.Refused(409, WireError(WireErrors.STALE_STATE, "m"))

    /** A record another device wrote meanwhile, stamped past anything this device holds. */
    private val privateLater = "{\"posture\":\"private\",\"fp\":\"none\",\"at\":4000000000000}"

    private fun A359Rig.sentOnceThenReadAgain(from: Int, why: String) {
        val sent = routes(from)
        assertEquals(listOf(WireRoute.ACCOUNT_RECOVERY_PUT), recoveryWrites(from), "$why: sent once, never again by itself: $sent")
        assertTrue(WireRoute.ACCOUNT_STATE_GET in sent.subList(sent.lastIndexOf(WireRoute.ACCOUNT_RECOVERY_PUT) + 1, sent.size),
            "$why: the account state is read again after the answer: $sent")
    }

    @Test fun turnOffFromMeOrTheOperatorIsNotSentAgainAfterAStaleAnswer() = runBlocking<Unit> {
        val r = A359Rig()
        val a = r.signUp()
        a.recovery.openRecovery()
        a.recovery.reviewOperatorRecovery(r.screen(a))
        assertEquals(RecoveryChangeResult.DONE, a.recovery.turnOnOperatorRecovery(assertNotNull(r.screen(a).warning), true, r.strong))
        val b = r.signIn()
        assertEquals(WhoCanRecover.ME_OR_OPERATOR, r.open(b).whoCanRecover)
        // Another device recorded Only me meanwhile: this write meets a 409.
        var written = false
        r.front.answer = {
            if (it == WireRoute.ACCOUNT_RECOVERY_PUT) {
                if (!written) r.serveRecovery(a, privateLater)
                written = true
                stale
            } else null
        }
        val from = r.front.log.size
        assertNotEquals(RecoveryChangeResult.DONE, b.recovery.turnOffOperatorRecovery(r.screen(b), r.strong))
        r.front.answer = { null }
        r.sentOnceThenReadAgain(from, "Turn off")
        assertEquals(WhoCanRecover.ONLY_ME, r.screen(b).whoCanRecover, "the record now in force")
    }

    @Test fun theOperatorAnswerIsNotSentAgainAfterAStaleAnswer() = runBlocking<Unit> {
        val r = A359Rig()
        val a = r.signUp()
        r.serveRecovery(a, null)
        r.escrowHeld(true)
        val b = r.signIn()
        r.open(b)
        b.recovery.reviewOperatorRecovery(r.screen(b))
        val warning = assertNotNull(r.screen(b).warning, "the operator answer, behind its warning")
        // Another device recorded Only me meanwhile: this write meets a 409.
        var written = false
        r.front.answer = {
            if (it == WireRoute.ACCOUNT_RECOVERY_PUT) {
                if (!written) r.serveRecovery(a, privateLater, had = 0)
                written = true
                stale
            } else null
        }
        val from = r.front.log.size
        assertNotEquals(RecoveryChangeResult.DONE, b.recovery.turnOnOperatorRecovery(warning, true, r.strong))
        r.front.answer = { null }
        r.sentOnceThenReadAgain(from, "the operator answer")
        assertEquals(WhoCanRecover.ONLY_ME, r.screen(b).whoCanRecover, "the record now in force")
    }

    @Test fun aPublicCardWithAReadableOperatorRecordOffersOnlyMeAsItsOneAnswer() = runBlocking<Unit> {
        val r = A359Rig(InstanceKind.PUBLIC)
        val a = r.signUp()
        r.serveRecovery(a, "{\"posture\":\"operator\",\"fp\":\"${r.fp}\",\"at\":4000000000000}")
        r.escrowHeld(true)
        val b = r.signIn()
        val screen = r.open(b)
        assertEquals(WhoCanRecover.ME_OR_OPERATOR, screen.whoCanRecover, "a readable record decides as today")
        assertNull(screen.question, "no operator answer on a public card")
        b.recovery.reviewOperatorRecovery(screen)
        assertNull(r.screen(b).warning, "no operator warning on a public card")
        val from = r.front.log.size
        assertEquals(RecoveryChangeResult.DONE, A359NotConfirmedSeam.chooseOnlyMe(b.recovery, r.screen(b), r.strong), "Only me, the one answer")
        val put = r.recoveryPuts(from).single()
        assertEquals("private", put.posture)
        assertNull(put.escrow, "no escrow goes with Only me")
        assertEquals(listOf(WireRoute.ACCOUNT_RECOVERY_PUT), r.recoveryWrites(from), "nothing else that touches recovery")
        assertEquals(WhoCanRecover.ONLY_ME, r.screen(b).whoCanRecover)
    }
}
