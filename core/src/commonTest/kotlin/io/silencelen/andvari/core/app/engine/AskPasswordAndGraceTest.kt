package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The password handed to the ask, the count of wrong answers, and the grace, on the real engine:
 *  - The password hand-over: [io.silencelen.andvari.core.app.AskAgainApi.answerAskWithPassword] judges the characters the caller's
 *    array held WHEN IT CALLED. The caller zeroes (or reuses) its array as soon as the call returns; the engine has
 *    finished its check, or copied the array, by then, and never reads the caller's array later. Pinned with the
 *    engine's `work` context held around the call, so a check the engine leaves for later runs only after the caller
 *    changed its array.
 *  - The wrong-answer count: wrong answers are counted per account on the device and survive a restart; the fifth locks the vault with
 *    its notice, also over a restart; a yes and a cancel do not reset the count, only a master-password unlock does;
 *    a wrong answer never opens the grace.
 *  - The grace: it is 30 s from the yes on the MONOTONIC clock; uses inside it do not extend it; it is held in
 *    memory only (a restart ends it); a lock ends it; turning the setting on ends it.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class AskPasswordAndGraceTest {
    private suspend fun open(platform: AppPlatform = AppPlatform.ANDROID): Pair<AskWorld, AskWorld.Seeded> {
        val w = AskWorld(platform)
        w.start()
        w.signUp()
        return w to w.seed()
    }

    // ---- the password hand-over: the caller's array ----

    @Test fun c1_aRightPasswordZeroedByTheCallerAsSoonAsTheCallReturnsIsStillAYes() = runBlocking<Unit> {
        for (p in listOf(AppPlatform.ANDROID, AppPlatform.LINUX)) {
            val (w, s) = open(p)
            val got = w.request(s.loginId)
            w.asking()
            w.waitOutTheAsk()
            val typed = RestoredStopRig.STRONG.toCharArray()
            w.work.holding = true
            w.gate.answerAskWithPassword(typed)
            typed.fill(Char(0)) // the screen zeroes its array the moment the call returns
            w.work.release()
            assertEquals(listOf<String?>(AskCanary.PASSWORD), got.values, "on $p: the right password, zeroed after the call, was judged a yes")
            w.noAsk()
        }
    }

    @Test fun c1_aWrongPasswordWhoseArrayTheCallerThenFillsWithTheRightOneIsStillWrong() = runBlocking<Unit> {
        for (p in listOf(AppPlatform.ANDROID, AppPlatform.LINUX)) {
            val (w, s) = open(p)
            val got = w.request(s.loginId)
            w.asking()
            w.waitOutTheAsk()
            // Same length as the right password, so only the characters tell them apart.
            val typed = CharArray(RestoredStopRig.STRONG.length) { 'x' }
            w.work.holding = true
            w.gate.answerAskWithPassword(typed)
            // The caller reuses its buffer at once: had the engine kept a reference, it would now read the right password.
            RestoredStopRig.STRONG.toCharArray().copyInto(typed)
            w.work.release()
            assertTrue(got.values.isEmpty(), "on $p: an array changed after the call was read again by the engine")
            assertEquals(1, w.asking().wrongTries, "on $p: judged on what it held at the call: one wrong answer")
        }
    }

    // ---- the count of wrong answers ----

    @Test fun i3_theCountSurvivesARestart_whenTheNextUnlockIsAQuickUnlock() = runBlocking<Unit> {
        val w = AskWorld(AppPlatform.ANDROID, quick = true)
        w.start()
        w.signUp()
        val s = w.seed()
        w.turnOnQuickUnlock()
        w.request(s.loginId)
        repeat(AskWorld.LOCK_AFTER - 1) { w.wrong() }
        assertEquals(AskWorld.LOCK_AFTER - 1, w.asking().wrongTries)
        w.restart()
        // A quick unlock is not a master-password unlock: it does not reset the count.
        assertEquals(QuickUnlockResult.DONE, w.quickUnlock(), "the rig: quick unlock opens the vault after a restart")
        w.request(s.loginId)
        assertEquals(AskWorld.LOCK_AFTER - 1, w.asking().wrongTries, "the device kept the count over the restart")
        w.wrong()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "the fifth wrong answer, counted with the four before the restart, locks")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, w.app.snapshot.askNotice)
    }

    @Test fun i3_afterTheAskLockTheNextUnlockIsByMasterPasswordOnly_overARestartToo() = runBlocking<Unit> {
        val w = AskWorld(AppPlatform.ANDROID, quick = true)
        w.start()
        w.signUp()
        val s = w.seed()
        w.turnOnQuickUnlock()
        w.request(s.loginId)
        repeat(AskWorld.LOCK_AFTER) { w.wrong() }
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "the fifth wrong answer locks the vault")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, w.app.snapshot.askNotice)
        assertTrue(w.quickUnlock() != QuickUnlockResult.DONE, "no quick unlock after the ask lock")
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase)
        w.restart()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase)
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, w.app.snapshot.askNotice, "the notice survives a restart")
        assertTrue(w.quickUnlock() != QuickUnlockResult.DONE, "no quick unlock after the ask lock, over a restart too")
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase)
        // Only the master password opens it, and that clears the count and the notice; quick unlock works again after.
        w.unlock()
        w.request(s.loginId)
        assertEquals(0, w.asking().wrongTries, "a master-password unlock sets the count back to 0")
        w.gate.cancelAsk()
        w.app.lock()
        assertNull(w.app.snapshot.askNotice, "a master-password unlock takes the notice away")
        assertEquals(QuickUnlockResult.DONE, w.quickUnlock(), "quick unlock is offered again after the master-password unlock")
    }

    @Test fun i3_aMasterPasswordUnlockSetsTheCountBackTo0() = runBlocking<Unit> {
        val (w, s) = open()
        w.request(s.loginId)
        repeat(3) { w.wrong() }
        w.app.lock()
        w.unlock()
        w.request(s.loginId)
        assertEquals(0, w.asking().wrongTries)
    }

    @Test fun i3_aYesAndACancelDoNotResetTheCount_andAWrongAnswerNeverOpensTheGrace() = runBlocking<Unit> {
        val (w, s) = open()
        w.request(s.loginId)
        repeat(2) { w.wrong() }
        w.gate.cancelAsk()
        // A wrong answer opened no grace: the next show is asked.
        val next = w.request(s.loginId)
        assertTrue(next.values.isEmpty(), "a wrong answer opened a grace")
        assertEquals(2, w.asking().wrongTries, "a cancel does not reset the count")
        w.wrong()
        w.yes()
        assertEquals(listOf<String?>(AskCanary.PASSWORD), next.values)
        w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
        w.request(s.loginId)
        assertEquals(3, w.asking().wrongTries, "a yes does not reset the count: only a master-password unlock does")
        w.wrong()
        w.wrong()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "the fifth wrong answer since the last unlock locks, a yes between them or not")
    }

    // ---- the grace ----

    @Test fun i2_theGraceIs30SecondsFromTheYesAndUsesInsideItDoNotExtendIt() = runBlocking<Unit> {
        for (p in listOf(AppPlatform.ANDROID, AppPlatform.LINUX)) {
            val (w, s) = open(p)
            w.openGrace(s.loginId)
            for (at in listOf(10_000L, 19_000L)) { // +10 s, then +29 s from the yes
                w.advanceMonotonicOnly(at)
                val got = w.request(s.loginId, use = SecretUse.CLIPBOARD_COPY)
                assertEquals(listOf<String?>(AskCanary.PASSWORD), got.values, "on $p: inside the grace the copy comes at once")
                w.noAsk()
            }
            w.advanceMonotonicOnly(1_001L) // 30.001 s after the yes, 1 s after the last use
            val late = w.request(s.loginId)
            assertTrue(late.values.isEmpty(), "on $p: a use inside the grace extended it")
            w.asking()
        }
    }

    @Test fun i2_theGraceRunsOnTheMonotonicClock_notTheWallClockThePersonCanSet() = runBlocking<Unit> {
        val (w, s) = open()
        w.openGrace(s.loginId)
        // The wall clock set an hour forward, one real second later: still inside.
        w.advanceWallOnly(3_600_000L)
        w.advanceMonotonicOnly(1_000L)
        val inside = w.request(s.loginId)
        assertEquals(listOf<String?>(AskCanary.PASSWORD), inside.values, "the grace was measured on the wall clock")
        // 30 s of real time with the wall clock standing still (as if set back): over.
        w.advanceMonotonicOnly(AskWorld.GRACE_MS)
        val outside = w.request(s.loginId)
        assertTrue(outside.values.isEmpty(), "the grace was measured on the wall clock, which stood still")
        w.asking()
    }

    @Test fun i2_theGraceIsHeldInMemoryOnly_aRestartEndsIt() = runBlocking<Unit> {
        val (w, s) = open()
        w.openGrace(s.loginId)
        w.restart()
        w.unlock()
        val got = w.request(s.loginId)
        assertTrue(got.values.isEmpty(), "a grace survived a restart")
        w.asking()
    }

    @Test fun i2_aLockEndsTheGrace() = runBlocking<Unit> {
        val (w, s) = open()
        w.openGrace(s.loginId)
        w.app.lock()
        w.unlock()
        val got = w.request(s.loginId)
        assertTrue(got.values.isEmpty(), "a grace survived a lock")
        w.asking()
    }

    @Test fun i2_a5_turningTheSettingOffIsAskedAndTurningItOnEndsTheGrace() = runBlocking<Unit> {
        val (w, s) = open()
        w.gate.setAskAgain(false)
        val ask = w.asking()
        assertEquals(SecretUse.SETTING_OFF, ask.use, "turning the setting off is asked")
        assertNull(ask.itemId)
        assertTrue(w.app.snapshot.askAgainOn, "not off before the yes")
        w.gate.cancelAsk()
        assertTrue(w.app.snapshot.askAgainOn, "a cancel leaves it on")
        // Inside a grace, turning it off is still asked: the grace covers shows and copies, not the setting.
        w.openGrace(s.loginId)
        w.gate.setAskAgain(false)
        assertEquals(SecretUse.SETTING_OFF, w.asking().use, "turning the setting off is asked even inside the grace")
        assertTrue(w.app.snapshot.askAgainOn)
        w.yes()
        assertFalse(w.app.snapshot.askAgainOn, "off after the yes")
        // Turning it on takes effect at once and ends the grace, well within its 30 s.
        w.gate.setAskAgain(true)
        assertTrue(w.app.snapshot.askAgainOn)
        val got = w.request(s.loginId)
        assertTrue(got.values.isEmpty(), "turning the setting on did not end the grace")
        w.asking()
    }
}
