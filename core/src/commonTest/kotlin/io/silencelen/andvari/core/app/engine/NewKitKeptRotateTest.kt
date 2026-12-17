package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.engine.NewKitKeptBed.Recording
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.assertZeroed
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.held
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.idAnswer
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.isZero
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.kitRequests
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.kitSecret
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.malformedIds
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.opened
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.opensWrap
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.real
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.rotation
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.sentKitWrap
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.serverTakesTheSentKit
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.userId
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.account.WireAccountSettings
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.KitBeforeSend
import io.silencelen.andvari.core.client.onboard.RevealedKit
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.RecoveryKit
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A new recovery kit, at the rotation itself: once the server has taken the new kit, its secret is handed over before
 * anything wipes it, whatever is wrong with the rest of the answer; an answer lost after the request left keeps it too;
 * a definite refusal wipes it and changes nothing. The server here is the fake one; it takes the kit the request carries
 * and then answers as each test says, so "the server took it" is checked by the server's own record.
 */
class NewKitKeptRotateTest {

    private class Bed(val e: RestoredStopRig.Env, val rec: Recording, val rotation: WireAccountSettings) {
        /** What the last rotation handed to its hand-over hook just before its request was sent, or null when nothing. */
        var before: KitBeforeSend? = null
    }

    private suspend fun bed(card0Hash: (String) -> String = { it }): Bed {
        val e = opened()
        val rec = Recording(real)
        return Bed(e, rec, e.rotation(rec, card0Hash))
    }

    /**
     * One rotation with [password], the 32-byte draws watched and what it hands to its hand-over hook kept in [Bed.before];
     * the test's answer and fault are cleared after it.
     */
    private suspend fun Bed.rotate(password: String = STRONG): Reauthed<RevealedKit> {
        rec.drawn.clear()
        before = null
        rec.watching = true
        try {
            return rotation.rotateKit(password.toCharArray(), beforeSend = { before = it })
        } finally {
            rec.watching = false
            rec.hashFails = false
            e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
            e.server.during.remove(WireRoute.RECOVERY_SELF_SETUP)
        }
    }

    /**
     * The rotation that answered [r] handed over the secret of the kit the server holds now, intact: its groups, and its
     * bytes where [r] holds them. Answers that secret.
     */
    private fun Bed.handedTheKitInForce(r: Reauthed<RevealedKit>, what: String): NewKitKeptBed.Drawn {
        val wrap = e.held().memberRecovery.recoveryWrappedUvk
        val secret = rec.kitSecret(wrap, e.userId())
        assertTrue(opensWrap(secret.at, wrap, e.userId()), "$what: the server holds the new kit (rig check)")
        val groups = assertNotNull(NewKitKeptSeam.handedGroups(r, before), "$what: the server took the new kit, so its secret must be handed over; got $r")
        assertEquals(RecoveryKit.groups(secret.at), groups, "$what: the groups handed over are the kit the server holds")
        NewKitKeptSeam.handedSecret(r)?.let { assertContentEquals(secret.at, it, "$what: the secret is not wiped before the person has it") }
        return secret
    }

    // ---- once the server took the new kit ----

    @Test fun anAcceptedAnswerWithAMalformedIdStillHandsOverTheNewKit() = runBlocking<Unit> {
        val b = bed()
        for (id in malformedIds) {
            val what = "an id of ${id.length} characters"
            b.e.serverTakesTheSentKit { idAnswer(id) }
            val r = b.rotate()
            b.handedTheKitInForce(r, what)
            assertTrue(NewKitKeptSeam.saysMade(r), "$what: the server took the kit, and the result says so; got $r")
            NewKitKeptSeam.doneWith(r)
        }
    }

    /**
     * A control: the rotation composes the kit's code before its request (the code needs nothing of the answer), so a kit
     * whose code cannot be composed is never sent. Nothing is handed over, nothing says the kit was made, the old kit stays
     * in force and every array drawn for the new kit is zeroed.
     */
    @Test fun aKitWhoseCodeCannotBeComposedSendsNothingAndLeavesTheOldKitInForce() = runBlocking<Unit> {
        // A card hash with white space in it is refused by the code's composer (rig check), and nothing else reads it.
        val b = bed { "$it " }
        val open = assertNotNull(b.e.app.keeper.established)
        assertNull(RecoveryKit.composeQr(open.origin, assertNotNull(b.e.app.trust.pinFor(open.origin)).card0Hash + " ", open.emailNorm, ByteArray(32) { 1 }))
        val beforeId = b.e.held().pieceId
        val beforeWrap = b.e.held().memberRecovery.recoveryWrappedUvk
        val sentBefore = b.e.kitRequests()
        // No answer is set: the code is composed before the request, so the request is never sent.
        val r = b.rotate()
        assertEquals(sentBefore, b.e.kitRequests(), "a kit whose code cannot be composed is never sent; got $r")
        assertNull(NewKitKeptSeam.handedGroups(r, b.before), "nothing was sent, so no new kit is handed over; got $r")
        assertFalse(NewKitKeptSeam.saysMade(r), "nothing was sent, so the result never says the kit was made; got $r")
        assertIs<Reauthed.Refused>(r, "the kit is refused before its request: $r")
        assertEquals(beforeId, b.e.held().pieceId, "the old kit stays in force")
        assertEquals(beforeWrap, b.e.held().memberRecovery.recoveryWrappedUvk, "the old kit stays in force")
        assertTrue(b.rec.drawn.isNotEmpty(), "the new secret was drawn before its code was composed (rig check)")
        for (d in b.rec.drawn) assertZeroed(d, "every array drawn for the kit")
    }

    @Test fun aFaultWhileTheAnswerIsDrawnUpStillHandsOverTheNewKit() = runBlocking<Unit> {
        val b = bed()
        b.e.serverTakesTheSentKit { id ->
            b.rec.hashFails = true
            idAnswer(id)
        }
        val out = runCatching { b.rotate() }
        val r = assertNotNull(out.getOrNull(), "a fault after the server took the kit must not throw the new secret away: ${out.exceptionOrNull()}")
        b.handedTheKitInForce(r, "a fault while drawing up the answer")
        assertTrue(NewKitKeptSeam.saysMade(r), "the server took the kit, and the result says so; got $r")
        NewKitKeptSeam.doneWith(r)
    }

    // ---- an answer lost after the request left ----

    @Test fun aLostAnswerAfterTheServerTookTheKitKeepsTheNewSecretAndSaysItMayHaveChanged() = runBlocking<Unit> {
        val b = bed()
        // UNDECODABLE is how a success answer with no id at all reaches the rotation.
        for (kind in listOf(NoAnswerKind.TRANSPORT, NoAnswerKind.TIMEOUT, NoAnswerKind.UNDECODABLE)) {
            b.e.serverTakesTheSentKit { WireResult.NoAnswer(kind) }
            val r = b.rotate()
            b.handedTheKitInForce(r, "$kind")
            assertTrue(NewKitKeptSeam.saysMayHaveChanged(r), "$kind: the result says the kit may have changed; got $r")
            assertFalse(r is Reauthed.Refused, "$kind: never a refusal; got $r")
            NewKitKeptSeam.doneWith(r)
        }
    }

    @Test fun aLostAnswerTheServerNeverActedOnStillKeepsTheNewSecret() = runBlocking<Unit> {
        // The device cannot tell this from the test above: the request left and nothing usable came back.
        val b = bed()
        val beforeId = b.e.held().pieceId
        val beforeWrap = b.e.held().memberRecovery.recoveryWrappedUvk
        b.e.server.override[WireRoute.RECOVERY_SELF_SETUP] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        val r = b.rotate()
        assertEquals(beforeId, b.e.held().pieceId, "the server kept the old kit (rig check)")
        assertEquals(beforeWrap, b.e.held().memberRecovery.recoveryWrappedUvk, "the server kept the old kit (rig check)")
        val secret = b.rec.kitSecret(assertNotNull(b.e.sentKitWrap()), b.e.userId())
        val groups = assertNotNull(NewKitKeptSeam.handedGroups(r, b.before), "the request left, so the new secret may be the one in force: it is kept; got $r")
        assertEquals(RecoveryKit.groups(secret.at), groups)
        assertTrue(NewKitKeptSeam.saysMayHaveChanged(r), "the result says the kit may have changed; got $r")
        NewKitKeptSeam.doneWith(r)
    }

    // ---- the server did not take it (controls: today's behaviour) ----

    @Test fun aRefusalLeavesTheOldKitInForceAndZeroesTheNewSecret() = runBlocking<Unit> {
        val b = bed()
        // "Update required" last: a device may hold back its later requests after it.
        val refusals = listOf(
            WireResult.Refused(429, WireError(WireErrors.RATE_LIMITED, "m"), 30L),
            WireResult.Refused(403, WireError(Reauthed.PROOF_REFUSED, "m")),
            WireResult.Refused(426, WireError(WireErrors.UPGRADE_REQUIRED, "m")),
        )
        for (refusal in refusals) {
            val what = refusal.code
            val beforeId = b.e.held().pieceId
            val beforeWrap = b.e.held().memberRecovery.recoveryWrappedUvk
            b.e.server.override[WireRoute.RECOVERY_SELF_SETUP] = refusal
            val sentBefore = b.e.kitRequests()
            val r = b.rotate()
            assertEquals(sentBefore + 1, b.e.kitRequests(), "$what: the request reached the server (rig check)")
            assertEquals(refusal.code, assertIs<Reauthed.Refused>(r, "$what: $r").code, "$what: the refusal is told as such")
            // The hand-over hook had the kit before the send, as every send does; the refusal is what says it is not in force.
            assertNull(NewKitKeptSeam.handedGroups(r, null), "$what: the result hands no new kit over")
            assertNull(NewKitKeptSeam.handedSecret(r), "$what: no new secret is held")
            assertFalse(NewKitKeptSeam.saysMade(r), "$what")
            assertEquals(beforeId, b.e.held().pieceId, "$what: the old kit stays in force")
            assertEquals(beforeWrap, b.e.held().memberRecovery.recoveryWrappedUvk, "$what: the old kit stays in force")
            assertZeroed(b.rec.kitSecret(assertNotNull(b.e.sentKitWrap()), b.e.userId()), "$what: the new secret")
        }
    }

    @Test fun nothingLeftThisDeviceLeavesTheOldKitInForceAndZeroesTheNewSecret() = runBlocking<Unit> {
        val b = bed()
        val beforeId = b.e.held().pieceId
        b.e.server.override[WireRoute.RECOVERY_SELF_SETUP] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT, neverLeft = true)
        val r = b.rotate()
        assertNull(NewKitKeptSeam.handedGroups(r, null), "nothing left this device: the result hands no new kit over; got $r")
        assertNull(NewKitKeptSeam.handedSecret(r), "no new secret is held")
        assertFalse(NewKitKeptSeam.saysMade(r), "$r")
        assertEquals(beforeId, b.e.held().pieceId, "the old kit stays in force")
        assertZeroed(b.rec.kitSecret(assertNotNull(b.e.sentKitWrap()), b.e.userId()), "the new secret")
    }

    @Test fun aWrongPasswordSendsNothingAndZeroesTheNewSecret() = runBlocking<Unit> {
        val b = bed()
        val sentBefore = b.e.kitRequests()
        val r = b.rotate(STRONG.reversed())
        assertEquals(Reauthed.WrongPassword, r)
        assertEquals(sentBefore, b.e.kitRequests(), "nothing was sent")
        assertNull(NewKitKeptSeam.handedGroups(r, b.before))
        assertTrue(b.rec.drawn.isNotEmpty(), "the new secret was drawn before the password was proved (rig check)")
        for (d in b.rec.drawn) assertZeroed(d, "every array drawn for the kit")
    }

    // ---- zeroing once handed over ----

    @Test fun aKitTheServerAnsweredInFullIsZeroedWhenTheHandOverIsDone() = runBlocking<Unit> {
        val b = bed()
        val r = b.rotate()
        assertIs<Reauthed.Done<RevealedKit>>(r)
        val secret = b.handedTheKitInForce(r, "a kit answered in full")
        val bytes = NewKitKeptSeam.handedSecret(r)
        NewKitKeptSeam.doneWith(r)
        if (bytes != null) assertTrue(bytes.isZero(), "the secret held for the hand-over is zeroed once done")
        assertZeroed(secret, "the secret as drawn")
    }

    @Test fun aKitHandedOverAfterAFaultyAnswerIsZeroedWhenTheHandOverIsDone() = runBlocking<Unit> {
        val b = bed()
        b.e.serverTakesTheSentKit { idAnswer("no") }
        val r = b.rotate()
        val secret = b.handedTheKitInForce(r, "a kit answered with a malformed id")
        val bytes = NewKitKeptSeam.handedSecret(r)
        NewKitKeptSeam.doneWith(r)
        if (bytes != null) assertTrue(bytes.isZero(), "the secret held for the hand-over is zeroed once done")
        assertZeroed(secret, "the secret as drawn")
    }
}
