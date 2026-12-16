package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AttachmentContent
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Asking before showing or copying, second set: an item's FILES are gated (decided: opening or saving an item's file is a SHOW
 * and is asked, as notes are). [io.silencelen.andvari.core.app.content.VaultContent.readAttachment] is the one road by
 * which an app opens a file or saves it out (the save writes the bytes this road hands over), on a phone and on a
 * computer:
 *  - outside the grace it hands out no bytes: none at once, or it waits on an ask (SHOW) that a cancel, a lock or the
 *    fifth wrong answer ends with none; it opens no grace; the unlock after a lock resumes nothing;
 *  - inside the grace (30 s from a yes) it hands the file out with no ask; after the grace it is asked again;
 *  - (the control) inside the grace, and on today's code with no gate, it hands the file out, so the tests are not empty.
 *
 * NOTE FOR THE LIST: the first set's written list (PlaintextRoads.kt) has `VaultContent.readAttachment` on GATED,
 * with a probe in `gatedRoads` (moved there from OUTSIDE_THE_ASK with a written security review), to land in
 * the same change that makes this test green.
 *
 * Uses the first set's rig ([AskWorld]) unchanged. These cases pin required behaviour;
 * change one only with a written security review.
 */
class FilesAskedTest {
    private val platforms = listOf(AppPlatform.ANDROID, AppPlatform.LINUX)

    /** The file's text: unique, so finding it means the file was handed out. */
    private val fileCanary = "file-canary-Z4q8Mw1T kept in a file"

    private class Filed(val w: AskWorld, val s: AskWorld.Seeded, val attachmentId: String)

    /** A world whose server keeps files, with the rig's vault and one file on the login. */
    private suspend fun world(platform: AppPlatform): Filed {
        val w = AskWorld(platform)
        w.server.filesAnswer = true
        w.server.fileMaxBytes = 1_000_000L
        w.start()
        w.signUp()
        val s = w.seed()
        val c = w.content
        c.openAttachmentDraft(s.loginId)
        assertEquals(ActionResult.Ok, c.addAttachment("plan.txt", fileCanary.encodeToByteArray()), "the rig: the file is added")
        val full = LoginInput("Bank", "me", AskCanary.PASSWORD, listOf("https://bank.test"), AskCanary.NOTES, AskCanary.TOTP, false)
        assertEquals(ActionResult.Ok, c.saveLogin(s.loginId, full, null), "the rig: the login is saved with its file")
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val id = assertNotNull(c.itemDetail(s.loginId)).attachments.singleOrNull()?.id ?: fail("the rig: the login lists its one file")
        return Filed(w, s, id)
    }

    private sealed interface Outcome {
        class Done(val value: AttachmentContent) : Outcome
        class Waiting(val pending: Deferred<AttachmentContent>) : Outcome
    }

    private suspend fun Filed.read(): Outcome {
        val d = CoroutineScope(Dispatchers.Unconfined).async { w.content.readAttachment(s.loginId, attachmentId) }
        return if (d.isCompleted) Outcome.Done(d.await()) else Outcome.Waiting(d)
    }

    private fun handedOut(a: AttachmentContent?): Boolean = a?.bytes?.decodeToString()?.contains("file-canary-Z4q8Mw1T") == true

    /** Outside the grace: no bytes; a waiting read is on a SHOW ask and ends with no bytes at [end]. True when it waited. */
    private suspend fun Filed.assertNoBytes(what: String, end: suspend () -> Unit): Boolean {
        when (val o = read()) {
            is Outcome.Done -> {
                if (handedOut(o.value)) fail("$what: the file was handed out outside the grace, with no ask before it")
                if (w.app.snapshot.ask != null) w.gate.cancelAsk()
                return false
            }
            is Outcome.Waiting -> {
                assertEquals(SecretUse.SHOW, w.asking().use, "$what: opening or saving a file is asked as a SHOW")
                end()
                assertTrue(o.pending.isCompleted, "$what: the read still waits after its ask ended")
                if (handedOut(o.pending.await())) fail("$what: the file was handed out after its ask ended without a yes")
                return true
            }
        }
    }

    @Test fun control_insideTheGraceTheFileIsHandedOut() = runBlocking<Unit> {
        for (p in platforms) {
            val f = world(p)
            if (f.w.app is io.silencelen.andvari.core.app.AskAgainApi) f.w.openGrace(f.s.loginId)
            val o = f.read()
            assertTrue(o is Outcome.Done, "on $p: inside the grace the read waits")
            val bytes = assertNotNull((o as Outcome.Done).value.bytes, "on $p: inside the grace the file is not handed out (the rig is wrong)")
            assertContentEquals(fileCanary.encodeToByteArray(), bytes, "on $p: the file's own bytes")
        }
    }

    @Test fun outsideTheGraceAFileIsNotHandedOut_aCancelEndsTheAskWithNothing_andNoGraceIsOpened() = runBlocking<Unit> {
        for (p in platforms) {
            val f = world(p)
            f.assertNoBytes("on $p") { f.w.gate.cancelAsk() }
            f.w.noAsk("on $p: the cancel took the ask away")
            val got = f.w.request(f.s.loginId)
            assertTrue(got.values.isEmpty(), "on $p: reading a file opened a grace")
            f.w.asking()
            f.w.gate.cancelAsk()
        }
    }

    @Test fun i6_aLockEndsAWaitingReadWithNothing_andTheUnlockDoesNotResumeIt() = runBlocking<Unit> {
        for (p in platforms) {
            val f = world(p)
            val waited = f.assertNoBytes("on $p") { f.w.app.lock() }
            if (waited) {
                f.w.unlock()
                f.w.noAsk("on $p: no ask is resumed after the unlock")
            }
        }
    }

    @Test fun theFifthWrongAnswerEndsAWaitingReadWithNothing_andLocks() = runBlocking<Unit> {
        for (p in platforms) {
            val f = world(p)
            val waited = f.assertNoBytes("on $p") { repeat(AskWorld.LOCK_AFTER) { f.w.wrong() } }
            if (waited) {
                assertEquals(AppPhase.LOCKED, f.w.app.snapshot.phase, "on $p: the fifth wrong answer locks")
                assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, f.w.app.snapshot.askNotice)
            }
        }
    }

    @Test fun aYesHandsTheFileOver_insideTheGraceThereIsNoAsk_andAfterItTheFileIsAskedAgain() = runBlocking<Unit> {
        for (p in platforms) {
            val f = world(p)
            val first = f.read()
            assertTrue(first is Outcome.Waiting, "on $p: a file outside the grace is asked first")
            f.w.yes()
            val opened = (first as Outcome.Waiting).pending
            assertTrue(opened.isCompleted, "on $p: the yes did not complete the read")
            assertTrue(handedOut(opened.await()), "on $p: the yes hands the file over")
            f.w.advanceMonotonicOnly(29_000L)
            val inside = f.read()
            assertTrue(inside is Outcome.Done && handedOut(inside.value), "on $p: inside the grace the file comes with no ask")
            f.w.noAsk()
            f.w.advanceMonotonicOnly(1_001L)
            f.assertNoBytes("on $p, 30.001 s after the yes") { f.w.gate.cancelAsk() }
        }
    }

    @Test fun aLockInsideTheGraceEndsIt_forFilesToo() = runBlocking<Unit> {
        val f = world(AppPlatform.ANDROID)
        f.w.openGrace(f.s.loginId)
        f.w.app.lock()
        f.w.unlock()
        f.assertNoBytes("after a lock inside the grace") { f.w.gate.cancelAsk() }
        assertNull(f.w.app.snapshot.askNotice)
    }
}
