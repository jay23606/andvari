package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A new recovery kit sent from Settings whose answer does not say whether the server took it. The server voids the old
 * kit the moment it takes the new one, so the device reads the server's flag once before it answers: the kept "kit
 * confirmed" falls only when the server says the kit is not confirmed, and stays as it was when nothing answers, so a
 * person who never reached the server still opens their vault offline.
 */
class EngineKitLostAnswerTest {
    private val crypto = createCryptoProvider()

    private val noAnswer = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

    private val wrongWord = "correct horse Battery 9 stable"

    private suspend fun opened(e: RestoredStopRig.Env = RestoredStopRig.env(crypto)): RestoredStopRig.Env {
        e.signUp()
        assertEquals(PlainResult.DONE, e.app.recovery.openRecovery())
        assertTrue(e.app.keeper.session!!.recoveryConfirmed)
        return e
    }

    private fun RestoredStopRig.Env.account() = instance.accounts.values.last()

    /** The server takes the next rotation as its own route does: a new piece, held not confirmed. */
    private fun RestoredStopRig.Env.serverTakesRotation() {
        server.during[WireRoute.RECOVERY_SELF_SETUP] = {
            val a = account()
            a.pieceId = "piece-held-at-the-server"
            a.recoveryConfirmed = false
        }
    }

    private fun RestoredStopRig.Env.sent(route: WireRoute, from: Int): Int =
        server.seen.subList(from, server.seen.size).count { it == route }

    private fun RestoredStopRig.Env.markKept(): Boolean = app.keeper.session!!.recoveryConfirmed

    /** Lock, then the password: the phase after it and whether a fresh kit is on show. */
    private suspend fun RestoredStopRig.Env.lockAndUnlock(): Pair<AppPhase, Boolean> {
        app.lock()
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), STRONG))
        val kit = app.snapshot.entry as? EntryScreen.Kit
        if (kit != null) assertEquals(KitReason.NEVER_SAVED, kit.kit.reason)
        return app.snapshot.phase to (kit != null)
    }

    @Test fun theServerTookTheKitAndTheAnswerWasLostTheReadLowersTheMarkAtOnce() = runBlocking<Unit> {
        val e = opened()
        e.serverTakesRotation()
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        val from = e.server.seen.size
        assertEquals(RecoveryChangeResult.DONE, e.app.recovery.makeKit(STRONG))
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertEquals(1, e.sent(WireRoute.RECOVERY_SELF_SETUP, from))
        assertEquals(1, e.sent(WireRoute.ACCOUNT_KEYS, from), "one read of the server's flag")
        assertFalse(e.markKept(), "lowered before the answer")
        assertEquals(KitStep.REVEAL, e.app.snapshot.account?.kit?.step)
        assertEquals(AppPhase.ENTRY to true, e.lockAndUnlock(), "the very next unlock keeps the vault shut for a fresh kit")
    }

    @Test fun aQuickUnlockIsRefusedOnceTheReadLoweredTheMark() = runBlocking<Unit> {
        val clocks = TestClocks()
        val bed = RestoredStopRig.env(crypto, keyWrap = TestKeyWrap(), clocks = clocks)
        clocks.wall = bed.instance.now
        val e = opened(bed)
        val setting = assertNotNull(e.app.snapshot.account).quickUnlock
        assertEquals(QuickEnrolResult.DONE, e.app.settings.turnOnQuickUnlock(setting))
        e.app.lock()
        assertEquals(QuickUnlockResult.DONE, e.app.quickUnlock(assertNotNull(e.app.snapshot.locked)), "usable before the rotation")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertEquals(PlainResult.DONE, e.app.recovery.openRecovery())

        e.serverTakesRotation()
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        assertEquals(RecoveryChangeResult.DONE, e.app.recovery.makeKit(STRONG))
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertFalse(e.markKept())
        e.app.lock()
        assertEquals(QuickUnlockResult.USE_PASSWORD, e.app.quickUnlock(assertNotNull(e.app.snapshot.locked)))
    }

    @Test fun nothingReachedTheServerTheMarkStaysAndTheVaultOpensOffline() = runBlocking<Unit> {
        val e = opened()
        val piece = e.account().pieceId
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        e.server.override[WireRoute.ACCOUNT_KEYS] = noAnswer
        val from = e.server.seen.size
        assertEquals(RecoveryChangeResult.DONE, e.app.recovery.makeKit(STRONG))
        assertEquals(1, e.sent(WireRoute.ACCOUNT_KEYS, from))
        assertTrue(e.markKept())
        e.server.down = true
        assertEquals(AppPhase.UNLOCKED to false, e.lockAndUnlock(), "offline, the vault opens")
        assertTrue(e.markKept())
        assertTrue(e.account().recoveryConfirmed, "the server still holds the old kit")
        assertEquals(piece, e.account().pieceId)
    }

    @Test fun nothingReachedTheServerAndTheReadSaysConfirmedTheMarkStays() = runBlocking<Unit> {
        val e = opened()
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        val from = e.server.seen.size
        assertEquals(RecoveryChangeResult.DONE, e.app.recovery.makeKit(STRONG))
        assertEquals(1, e.sent(WireRoute.ACCOUNT_KEYS, from))
        assertTrue(e.markKept())
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertEquals(AppPhase.UNLOCKED to false, e.lockAndUnlock())
    }

    @Test fun theServerTookTheKitAndTheReadGotNoAnswerTheNextOpeningLowersIt() = runBlocking<Unit> {
        val e = opened()
        e.serverTakesRotation()
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        e.server.override[WireRoute.ACCOUNT_KEYS] = noAnswer
        assertEquals(RecoveryChangeResult.DONE, e.app.recovery.makeKit(STRONG))
        assertTrue(e.markKept(), "no answer: nothing is guessed")
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        e.server.override.remove(WireRoute.ACCOUNT_KEYS)
        assertEquals(AppPhase.UNLOCKED to false, e.lockAndUnlock(), "the opening's own read")
        assertFalse(e.markKept())
        assertEquals(AppPhase.ENTRY to true, e.lockAndUnlock())
    }

    @Test fun anAnswerWhosePieceCannotBeUsedHereIsSettledByOneRead() = runBlocking<Unit> {
        val e = opened()
        e.serverTakesRotation()
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = WireResult.Ok("{\"pieceId\":\"not-a-piece\"}", 200)
        val from = e.server.seen.size
        assertEquals(RecoveryChangeResult.DONE, e.app.recovery.makeKit(STRONG))
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertEquals(0, e.sent(WireRoute.ACCOUNT_KEYS, from), "a success answer lowers the mark itself")
        assertFalse(e.markKept())
        assertEquals(AppPhase.ENTRY to true, e.lockAndUnlock())
    }

    @Test fun aKitTheServerAnsweredForLowersTheMarkWithNoRead() = runBlocking<Unit> {
        val e = opened()
        val from = e.server.seen.size
        assertEquals(RecoveryChangeResult.DONE, e.app.recovery.makeKit(STRONG))
        assertEquals(0, e.sent(WireRoute.ACCOUNT_KEYS, from))
        assertFalse(e.markKept())
    }

    @Test fun aWrongPasswordARateLimitAndAnUpdateRequiredSendNoRead() = runBlocking<Unit> {
        val e = opened()
        var from = e.server.seen.size
        assertEquals(RecoveryChangeResult.WRONG_PASSWORD, e.app.recovery.makeKit(wrongWord))
        assertEquals(0, e.sent(WireRoute.RECOVERY_SELF_SETUP, from))
        assertEquals(0, e.sent(WireRoute.ACCOUNT_KEYS, from))
        assertTrue(e.markKept())

        val refusals = listOf(
            WireResult.Refused(429, WireError(WireErrors.RATE_LIMITED, ""), 30L) to RecoveryChangeResult.RATE_LIMITED,
            WireResult.Refused(426, WireError(WireErrors.UPGRADE_REQUIRED, "")) to RecoveryChangeResult.UPDATE_REQUIRED,
        )
        for ((refusal, expected) in refusals) {
            assertEquals(PlainResult.DONE, e.app.recovery.openRecovery())
            e.server.override[WireRoute.RECOVERY_SELF_SETUP] = refusal
            from = e.server.seen.size
            assertEquals(expected, e.app.recovery.makeKit(STRONG))
            assertEquals(1, e.sent(WireRoute.RECOVERY_SELF_SETUP, from), "$expected")
            assertEquals(0, e.sent(WireRoute.ACCOUNT_KEYS, from), "$expected")
            assertTrue(e.markKept(), "$expected")
        }
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
    }

    @Test fun aLockDuringTheReadLeavesTheMarkAsTheServerSaidAndAnswersStale() = runBlocking<Unit> {
        val e = opened()
        e.serverTakesRotation()
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        e.server.during[WireRoute.ACCOUNT_KEYS] = { e.app.lock() }
        val from = e.server.seen.size
        assertEquals(RecoveryChangeResult.STALE, e.app.recovery.makeKit(STRONG))
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertEquals(1, e.sent(WireRoute.ACCOUNT_KEYS, from))
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertFalse(e.markKept(), "as the server said")
        assertEquals(VaultUnlockResult.DONE, e.app.unlock(assertNotNull(e.app.snapshot.locked), STRONG))
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertIs<EntryScreen.Kit>(e.app.snapshot.entry)
    }

    @Test fun aLockWhileTheRequestIsOutStillSendsTheReadAndLowersTheMarkAsTheServerSaid() = runBlocking<Unit> {
        val e = opened()
        e.server.during[WireRoute.RECOVERY_SELF_SETUP] = {
            val a = e.account()
            a.pieceId = "piece-held-at-the-server"
            a.recoveryConfirmed = false
            e.app.lock()
        }
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        val from = e.server.seen.size
        assertEquals(RecoveryChangeResult.STALE, e.app.recovery.makeKit(STRONG))
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertEquals(1, e.sent(WireRoute.RECOVERY_SELF_SETUP, from))
        assertEquals(1, e.sent(WireRoute.ACCOUNT_KEYS, from), "the read runs although the kit's screen is gone")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertFalse(e.markKept(), "as the server said")
        assertEquals(VaultUnlockResult.DONE, e.app.unlock(assertNotNull(e.app.snapshot.locked), STRONG))
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertIs<EntryScreen.Kit>(e.app.snapshot.entry)
    }

    @Test fun aSignOutDuringTheReadAnswersStaleThrowsNothingAndLeavesTheAppNotBusy() = runBlocking<Unit> {
        val e = opened()
        e.serverTakesRotation()
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        e.server.during[WireRoute.ACCOUNT_KEYS] = { e.app.signOutNow(null) }
        val from = e.server.seen.size
        assertEquals(RecoveryChangeResult.STALE, e.app.recovery.makeKit(STRONG))
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertEquals(1, e.sent(WireRoute.ACCOUNT_KEYS, from))
        assertEquals(null, e.app.keeper.session, "the session is gone")
        assertFalse(e.app.snapshot.busy)
    }

    @Test fun aLockDuringAReadThatSaysConfirmedNeverRaisesOrLowersTheMark() = runBlocking<Unit> {
        val e = opened()
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = noAnswer
        e.server.during[WireRoute.ACCOUNT_KEYS] = { e.app.lock() }
        assertEquals(RecoveryChangeResult.STALE, e.app.recovery.makeKit(STRONG))
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertTrue(e.markKept())
        assertEquals(AppPhase.UNLOCKED to false, e.lockAndUnlock())
    }
}
