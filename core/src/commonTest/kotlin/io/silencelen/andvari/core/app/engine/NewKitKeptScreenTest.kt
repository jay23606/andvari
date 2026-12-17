package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.Drawn
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.Recording
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.assertZeroed
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.held
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.idAnswer
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.kitRequests
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.kitSecret
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.opened
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.real
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.sentKitWrap
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.serverTakesTheSentKit
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.userId
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.RecoveryKit
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A new recovery kit made from Settings ("Make a new recovery kit"), as the app shows it. Once the server has taken the
 * new kit, the person is shown it to save, whatever is wrong with the rest of the answer, and is never told that nothing
 * changed; an answer lost after the request left shows it too and says the kit may have changed; a refusal shows none
 * and leaves the old kit in force. Every kit is zeroed once its screen is left.
 */
class NewKitKeptScreenTest {

    /** The answers that read as "nothing changed": never given once the server took the new kit. */
    private val readsAsNoChange = setOf(RecoveryChangeResult.UNREACHABLE, RecoveryChangeResult.FAILED, RecoveryChangeResult.STALE)

    private class Bed(val e: RestoredStopRig.Env, val rec: Recording)

    private suspend fun bed(): Bed {
        val rec = Recording(real)
        return Bed(opened(rec), rec)
    }

    /** "Make a new recovery kit" with [password], the 32-byte draws watched; the test's answer is cleared after it. */
    private suspend fun Bed.makeKit(password: String = STRONG): RecoveryChangeResult {
        rec.drawn.clear()
        rec.watching = true
        try {
            return e.app.recovery.makeKit(password)
        } finally {
            rec.watching = false
            e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
            e.server.during.remove(WireRoute.RECOVERY_SELF_SETUP)
        }
    }

    private fun Bed.markKept(): Boolean = assertNotNull(e.app.keeper.session).recoveryConfirmed

    /** The Settings kit screen hands over the groups of the kit the server holds now. Answers that kit's secret. */
    private fun Bed.showsTheKitInForce(r: RecoveryChangeResult, what: String): Drawn {
        val wrap = e.held().memberRecovery.recoveryWrappedUvk
        val secret = rec.kitSecret(wrap, e.userId())
        val groups = assertNotNull(NewKitKeptSeam.shownGroups(e.app),
            "$what: the server took the new kit, so the person is shown it to save; got $r with the kit screen at ${e.app.snapshot.account?.kit?.step}")
        assertEquals(RecoveryKit.groups(secret.at), groups, "$what: the groups shown are the kit the server holds")
        return secret
    }

    // ---- once the server took the new kit ----

    @Test fun aMalformedIdAfterTheServerTookTheKitStillShowsTheNewKit() = runBlocking<Unit> {
        val b = bed()
        b.e.serverTakesTheSentKit { idAnswer("no") }
        val r = b.makeKit()
        b.showsTheKitInForce(r, "a malformed id")
        assertTrue(r in NewKitKeptSeam.MADE_RESULTS, "the kit was made: $r")
        assertFalse(r in readsAsNoChange, "never told as nothing changed: $r")
    }

    @Test fun aKitWhoseCheckCannotBeRecordedSaysItWasMadeAndMustBeSavedNow() = runBlocking<Unit> {
        val b = bed()
        b.e.serverTakesTheSentKit { idAnswer("") }
        val r = b.makeKit()
        b.showsTheKitInForce(r, "no usable id")
        assertEquals(NewKitKeptSeam.MADE_SAVE_NOW_LINE, NewKitKeptSeam.lineOn(b.e.app),
            "the screen says the kit was made, the earlier one no longer works, and it must be saved now")
    }

    // ---- an answer lost after the request left ----

    @Test fun aLostAnswerAfterTheServerTookTheKitShowsTheNewKitAndSaysItMayHaveChanged() = runBlocking<Unit> {
        val b = bed()
        b.e.serverTakesTheSentKit { WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
        val r = b.makeKit()
        b.showsTheKitInForce(r, "a lost answer")
        assertTrue(r in NewKitKeptSeam.MAY_HAVE_CHANGED_RESULTS, "the kit may have changed: $r")
        val line = assertNotNull(NewKitKeptSeam.MAY_HAVE_CHANGED_LINE, "the words that say the kit may have changed")
        assertEquals(line, NewKitKeptSeam.lineOn(b.e.app), "the screen says the kit may have changed and must be saved now")
    }

    // ---- the server did not take it (controls: today's behaviour) ----

    @Test fun aRefusalShowsNoNewKitAndLeavesTheOldOneInForce() = runBlocking<Unit> {
        val b = bed()
        val beforeId = b.e.held().pieceId
        val beforeWrap = b.e.held().memberRecovery.recoveryWrappedUvk
        b.e.server.override[WireRoute.RECOVERY_SELF_SETUP] = WireResult.Refused(429, WireError(WireErrors.RATE_LIMITED, "m"), 30L)
        val sentBefore = b.e.kitRequests()
        assertEquals(RecoveryChangeResult.RATE_LIMITED, b.makeKit())
        assertEquals(sentBefore + 1, b.e.kitRequests(), "the request reached the server (rig check)")
        assertNull(NewKitKeptSeam.shownGroups(b.e.app), "no new kit is shown")
        assertFalse(b.e.app.kitFlow.holdsKitInTheClear, "nothing of a new kit in memory in the clear")
        assertEquals(beforeId, b.e.held().pieceId, "the old kit stays in force")
        assertEquals(beforeWrap, b.e.held().memberRecovery.recoveryWrappedUvk, "the old kit stays in force")
        assertTrue(b.markKept(), "the kept mark of a confirmed kit stays")
        assertZeroed(b.rec.kitSecret(assertNotNull(b.e.sentKitWrap()), b.e.userId()), "the new secret")
    }

    @Test fun nothingLeftThisDeviceShowsNoNewKitAndLeavesTheOldOneInForce() = runBlocking<Unit> {
        val b = bed()
        val beforeId = b.e.held().pieceId
        b.e.server.override[WireRoute.RECOVERY_SELF_SETUP] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT, neverLeft = true)
        assertEquals(RecoveryChangeResult.UNREACHABLE, b.makeKit())
        assertNull(NewKitKeptSeam.shownGroups(b.e.app), "no new kit is shown")
        assertFalse(b.e.app.kitFlow.holdsKitInTheClear, "nothing of a new kit in memory in the clear")
        assertEquals(beforeId, b.e.held().pieceId, "the old kit stays in force")
        assertTrue(b.markKept(), "the kept mark of a confirmed kit stays")
        assertZeroed(b.rec.kitSecret(assertNotNull(b.e.sentKitWrap()), b.e.userId()), "the new secret")
    }

    // ---- zeroing once the screen is left ----

    @Test fun aKitTheServerAnsweredInFullIsZeroedOnceItsScreenIsLeft() = runBlocking<Unit> {
        val b = bed()
        val r = b.makeKit()
        assertEquals(RecoveryChangeResult.DONE, r)
        val secret = b.showsTheKitInForce(r, "a kit answered in full")
        b.e.app.lock()
        assertEquals(AppPhase.LOCKED, b.e.app.snapshot.phase)
        assertFalse(b.e.app.kitFlow.holdsKitInTheClear, "nothing of the kit in memory in the clear")
        assertZeroed(secret, "the secret as drawn")
    }

    @Test fun aKitShownAfterAFaultyAnswerIsZeroedOnceItsScreenIsLeft() = runBlocking<Unit> {
        val b = bed()
        b.e.serverTakesTheSentKit { idAnswer("no") }
        val r = b.makeKit()
        val secret = b.showsTheKitInForce(r, "a malformed id")
        b.e.app.lock()
        assertEquals(AppPhase.LOCKED, b.e.app.snapshot.phase)
        assertFalse(b.e.app.kitFlow.holdsKitInTheClear, "nothing of the kit in memory in the clear")
        assertZeroed(secret, "the secret as drawn")
    }
}
