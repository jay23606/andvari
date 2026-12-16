package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.VaultUnlockResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A recovery kit made in Settings and set aside at its reveal comes back
 * in the SAME unlocked session only through the ask. No grace open: the ask goes on show first and the kit is shown
 * only after the yes. A cancel, a lock or the lock after five wrong answers shows nothing, and the kit stays held. Inside
 * the 30-second grace it comes back with no second ask, but still through the gate: once the grace is over it is asked
 * again. The kit that comes back at an UNLOCK is unchanged: the unlock is the yes.
 *
 * These cases pin required behaviour; change one only with a written security review. Names of the kit kept on
 * the device go through [AskTestSeam] only.
 */
class HeldKitAskTest {
    private val seam = AskTestSeam

    /** An open vault with a kit made in Settings, on its reveal, then set aside: (the world, the kit's groups). */
    private suspend fun keptAtReveal(platform: AppPlatform = AppPlatform.ANDROID): Pair<AskWorld, List<String>> {
        val w = AskWorld(platform)
        w.start()
        w.signUp()
        assertEquals(RecoveryChangeResult.DONE, w.app.recovery.makeKit(RestoredStopRig.STRONG), "a kit is made in Settings")
        val screen = settingsKit(w)
        assertEquals(KitStep.REVEAL, screen.step)
        val groups = assertNotNull(w.app.kit.kitDocument(screen), "the new kit is readable on its reveal").groups
        assertTrue(seam.setKitAsideAtReveal(w.app, screen), "the kit is set aside at its reveal")
        assertKitHeldNotShown(w, "after it was set aside")
        return w to groups
    }

    private fun settingsKit(w: AskWorld): KitScreen = assertNotNull(w.app.snapshot.account?.kit, "a kit on show in Settings")

    /** Nothing of the kit is on show or in memory in the clear, and it is still held on the device at its reveal. */
    private fun assertKitHeldNotShown(w: AskWorld, why: String) {
        assertNull(w.app.snapshot.account?.kit, "no kit on show $why")
        assertFalse(seam.kitInTheClear(w.app), "nothing of the kit in memory in the clear $why")
        assertTrue(seam.heldKitAtReveal(w.app), "the kit is still held at its reveal $why")
    }

    /**
     * After a yes, the kit is on show on its reveal, the same kit. Either the engine finished the waiting resume itself,
     * or the screen asks again inside the grace and it comes with no second ask: both are a show after the yes.
     */
    private fun assertKitShownAfterTheYes(w: AskWorld, groups: List<String>) {
        if (w.app.snapshot.account?.kit == null) {
            seam.resumeHeldKit(w.app)
            w.noAsk("inside the grace just opened, no second ask")
        }
        val back = settingsKit(w)
        assertEquals(KitStep.REVEAL, back.step)
        assertEquals(groups, assertNotNull(w.app.kit.kitDocument(back)).groups, "the same kit")
    }

    // ---- (1) same session, no grace: the ask comes first, the kit only after the yes ----

    @Test fun kr3_1_aKitSetAsideComesBackInTheSameSessionOnlyAfterTheAsksYes() = runBlocking<Unit> {
        for (platform in listOf(AppPlatform.ANDROID, AppPlatform.LINUX)) {
            val (w, groups) = keptAtReveal(platform)
            seam.resumeHeldKit(w.app)
            assertKitHeldNotShown(w, "before the yes ($platform): the kit came back with no ask")
            val ask = w.asking()
            assertEquals(SecretUse.SHOW, ask.use, "showing a kit again is a show of a secret")
            w.wrong()
            assertKitHeldNotShown(w, "after a wrong answer ($platform)")
            w.asking()
            w.yes()
            w.noAsk()
            assertKitShownAfterTheYes(w, groups)
        }
    }

    // ---- (2) a cancel: nothing shown, the kit stays held, and no grace was opened ----

    @Test fun kr3_2_aCancelShowsNothingKeepsTheKitHeldAndOpensNoGrace() = runBlocking<Unit> {
        val (w, groups) = keptAtReveal()
        seam.resumeHeldKit(w.app)
        w.asking()
        w.gate.cancelAsk()
        w.noAsk("the cancel takes the ask away")
        assertKitHeldNotShown(w, "after the cancel")
        // An answer after the cancel opens nothing.
        w.gate.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())
        assertKitHeldNotShown(w, "after an answer given once the ask was gone")
        // And the cancel opened no grace: the next try is asked again.
        seam.resumeHeldKit(w.app)
        assertKitHeldNotShown(w, "at the next try, before its yes")
        w.asking()
        w.yes()
        assertKitShownAfterTheYes(w, groups)
    }

    // ---- (3) five wrong answers: the vault locks, nothing is shown ----

    @Test fun kr3_3_fiveWrongAnswersLockTheVaultAndShowNothing() = runBlocking<Unit> {
        val (w, _) = keptAtReveal()
        seam.resumeHeldKit(w.app)
        repeat(AskWorld.LOCK_AFTER - 1) {
            w.wrong()
            assertKitHeldNotShown(w, "after wrong answer ${it + 1}")
            assertEquals(it + 1, w.asking().wrongTries)
        }
        w.wrong()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "the fifth wrong answer locks the vault")
        assertNull(w.app.snapshot.account?.kit, "no kit on show")
        assertFalse(seam.kitInTheClear(w.app), "nothing of the kit in memory in the clear")
        assertNull(w.app.snapshot.ask, "no ask while locked")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, w.app.snapshot.askNotice, "the lock screen says why")
        // An answer now opens nothing.
        w.gate.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase)
        assertFalse(seam.kitInTheClear(w.app))
    }

    // ---- (4) inside the grace: no second ask, but still only through the gate ----

    @Test fun kr3_4_insideTheGraceItComesBackWithNoSecondAskButItIsAskedAgainOnceTheGraceIsOver() = runBlocking<Unit> {
        val (w, groups) = keptAtReveal()
        seam.resumeHeldKit(w.app)
        w.yes()
        assertKitShownAfterTheYes(w, groups)
        // Set aside again and brought back 29 s after the yes: no ask.
        assertTrue(seam.setKitAsideAtReveal(w.app, settingsKit(w)))
        w.advanceMonotonicOnly(29_000L)
        seam.resumeHeldKit(w.app)
        w.noAsk("inside the grace the kit comes back with no ask")
        assertEquals(groups, assertNotNull(w.app.kit.kitDocument(settingsKit(w))).groups)
        // That use did not extend the grace: 30 s after the yes it is asked again.
        assertTrue(seam.setKitAsideAtReveal(w.app, settingsKit(w)))
        w.advanceMonotonicOnly(1_001L)
        seam.resumeHeldKit(w.app)
        assertKitHeldNotShown(w, "once the grace is over: the gate is still in the road")
        w.asking()
        w.yes()
        assertKitShownAfterTheYes(w, groups)
    }

    @Test fun kr3_4b_aGraceOpenedByAnotherSecretsYesAlsoLetsTheKitBackButOnlyWithinIts30Seconds() = runBlocking<Unit> {
        val (w, groups) = keptAtReveal()
        val s = w.seed()
        w.openGrace(s.loginId)
        w.advanceMonotonicOnly(30_001L)
        seam.resumeHeldKit(w.app)
        assertKitHeldNotShown(w, "a grace that ended before the try")
        w.gate.cancelAsk()
        w.openGrace(s.loginId)
        w.advanceMonotonicOnly(10_000L)
        seam.resumeHeldKit(w.app)
        w.noAsk("one grace per app: a yes to another secret counts")
        assertEquals(groups, assertNotNull(w.app.kit.kitDocument(settingsKit(w))).groups)
    }

    // ---- (5) the return at an unlock is unchanged: the unlock is the yes ----

    @Test fun kr3_5_theKitHeldAcrossALockComesBackAtTheUnlockWithNoAsk() = runBlocking<Unit> {
        val (w, groups) = keptAtReveal()
        w.app.lock()
        assertEquals(VaultUnlockResult.DONE, w.app.unlock(assertNotNull(w.app.snapshot.locked), RestoredStopRig.STRONG))
        w.noAsk("the unlock itself is the yes")
        val back = assertIs<EntryScreen.Kit>(w.app.snapshot.entry, "the kit comes back in the unlock's journey").kit
        assertEquals(KitStep.REVEAL, back.step)
        assertEquals(groups, assertNotNull(w.app.kit.kitDocument(back)).groups, "the same kit")
    }

    // ---- a lock while asking drops the show for good ----

    @Test fun i6_aLockWhileAskingDropsTheShowForGoodAndTheUnlockDoesNotResumeIt() = runBlocking<Unit> {
        val (w, groups) = keptAtReveal()
        seam.resumeHeldKit(w.app)
        w.asking()
        w.app.lock()
        assertNull(w.app.snapshot.ask, "the lock takes the ask away")
        assertFalse(seam.kitInTheClear(w.app), "nothing of the kit in memory in the clear")
        w.gate.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "an answer while locked opens nothing")
        assertEquals(VaultUnlockResult.DONE, w.app.unlock(assertNotNull(w.app.snapshot.locked), RestoredStopRig.STRONG))
        // The kit comes back only by the unlock's own road (case 5), and the dropped show is not resumed in Settings.
        w.noAsk("no ask is resumed after the unlock")
        assertNull(w.app.snapshot.account?.kit, "the show that waited on the ask is not resumed in Settings")
        val back = assertIs<EntryScreen.Kit>(w.app.snapshot.entry, "the held kit comes back by the unlock's own road").kit
        assertEquals(groups, assertNotNull(w.app.kit.kitDocument(back)).groups)
    }
}
