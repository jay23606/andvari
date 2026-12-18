package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.*
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A stopped copy that a quick unlock opens stays stopped. The copy has quick unlock on before it stops; the app's quick
 * unlock and the quick unlock of the surface that only fills open it as they open a copy that is not stopped, the
 * content that opens is the stopped one, the server sees only the routes the stop's rule allows, a save is refused as
 * after a password unlock, and the copy at rest is left as it was. A jump that the quick unlock itself does not look for
 * is found by the first contact with the server. Over the real engine and the walk's rig; JVM only, as the walk is.
 */
class EngineStoppedCopyQuickUnlockTest {
    private val crypto = createCryptoProvider()

    /** The rule's list, read by its name from the shared code, as the walk reads it. */
    private fun ruleAllows(route: WireRoute): Boolean {
        val rule = Class.forName("io.silencelen.andvari.core.client.net.StoppedCopyRule")
        val instance = rule.getField("INSTANCE").get(null)
        return rule.getMethod("allows", WireRoute::class.java).invoke(instance, route) as Boolean
    }

    private class Bed(val e: RestoredStopRig.Env, val wrap: TestKeyWrap)

    /** A computer's copy at rest with quick unlock turned on, the vault open and not stopped. */
    private suspend fun open(): Bed {
        val wrap = TestKeyWrap()
        val instanceNow = io.silencelen.andvari.core.client.onboard.FakeInstance(crypto).now
        val e = RestoredStopRig.env(crypto, desktop = true, keyWrap = wrap, clocks = TestClocks(wall = instanceNow))
        e.copyAtRest()
        val setting = assertNotNull(e.app.snapshot.account).quickUnlock
        assertEquals(QuickEnrolResult.DONE, e.app.settings.turnOnQuickUnlock(setting), "bed: quick unlock on")
        return Bed(e, wrap)
    }

    /** Quick unlock on, then stopped through the stop's own course, then locked; the server's list cleared. */
    private suspend fun lockedStopped(): Bed = open().also {
        it.e.jumpNow()
        it.e.app.lock()
        assertEquals(AppPhase.LOCKED, it.e.app.snapshot.phase)
        it.e.server.seen.clear()
    }

    /** What the opened copy shows: the marks the walk reads after a password unlock over the stop. */
    private fun RestoredStopRig.Env.marks(): List<Any?> {
        val v = assertNotNull(app.vault)
        val c = assertNotNull(app.content)
        return listOf(
            app.snapshot.phase, v.keptAtRest, v.items.stoppedAtJump, v.items.halted, v.wipeOwed,
            c.state.serverStopped, c.state.items.map { it.name }.sorted(), c.state.removingLine,
            assertNotNull(app.snapshot.account).restoredStop.size, mark() != null,
        )
    }

    private fun RestoredStopRig.Env.assertStoppedOpen(what: String) {
        val m = marks()
        assertEquals(AppPhase.UNLOCKED, m[0], "$what: open")
        assertTrue(m[1] == true && m[2] == true && m[3] == true, "$what: the copy itself is open, stopped: $m")
        assertEquals(false, m[4], "$what: not opened for a rule's removal")
        assertEquals(true, m[5], "$what: read-only")
        assertEquals(listOf("Bank"), m[6], "$what: Bank, which the copy holds, is read")
        assertEquals(null, m[7], "$what: no line says that it is being removed")
        assertEquals(3, m[8], "$what: the stop's lines")
        assertEquals(true, m[9], "$what: the copy carries its mark")
    }

    private fun RestoredStopRig.Env.assertAsked(allowed: Boolean = true, what: String) {
        assertTrue(WireRoute.PUSH !in server.seen, "$what: nothing was sent: ${server.seen}")
        assertEquals(emptyList(), server.seen.filter { !ruleAllows(it) }, "$what: only routes the stop's rule allows: ${server.seen}")
    }

    private suspend fun RestoredStopRig.Env.saveRefused(): Pair<String, List<WireRoute>> {
        server.seen.clear()
        val r = assertNotNull(app.content).saveLogin(null, RestoredStopRig.login("Walked"), null)
        return "$r" to server.seen.toList()
    }

    /** The same stopped copy opened by the password: the answer to compare with. */
    private suspend fun byPassword(): Pair<Bed, List<Any?>> {
        val b = lockedStopped()
        b.e.unlock()
        b.e.assertStoppedOpen("password")
        b.e.assertAsked(what = "password")
        return b to b.e.marks()
    }

    private fun RestoredStopRig.Env.lockedScreen(): LockedScreen = assertNotNull(app.snapshot.locked)

    @Test fun theAppsQuickUnlockOverAStoppedCopyOpensItStopped() = runBlocking<Unit> { withTimeout(120_000) {
        val live = open().also { it.e.app.lock(); it.e.server.seen.clear() }
        val liveAnswer = live.e.app.quickUnlock(live.e.lockedScreen())

        val (pw, pwMarks) = byPassword()
        val b = lockedStopped()
        val before = b.e.run { mark() }
        val answer = b.e.app.quickUnlock(b.e.lockedScreen())
        assertEquals(liveAnswer, answer, "answers as over a copy that is not stopped")
        assertEquals(QuickUnlockResult.DONE, answer)
        b.e.assertStoppedOpen("quick unlock")
        b.e.assertAsked(what = "quick unlock")
        assertEquals(pwMarks, b.e.marks(), "the content that opens is the one a password unlock opens")
        assertEquals(before, b.e.mark(), "the mark is as it was")

        // A save is refused as after a password unlock, with the same routes.
        val after = b.e.saveRefused()
        val viaPassword = pw.e.saveRefused()
        assertEquals(viaPassword, after, "the save is refused as after a password unlock")
        assertTrue(ContentCopyStopped in after.first, "refused as stopped: ${after.first}")
        b.e.assertAsked(what = "after the save")

        // The copy at rest is unchanged: after the next lock a password unlock opens it stopped.
        b.e.app.lock()
        assertEquals(before, b.e.mark(), "locked: the mark is as it was")
        b.e.server.seen.clear()
        b.e.unlock()
        b.e.assertStoppedOpen("password after the quick unlock")
        b.e.assertAsked(what = "password after the quick unlock")
    } }

    @Test fun theFillingSurfacesQuickUnlockOverAStoppedCopyOpensItStopped() = runBlocking<Unit> { withTimeout(120_000) {
        val live = open().also { it.e.app.lock(); it.e.server.seen.clear() }
        val liveAnswer = (live.e.app as UnlockForFilling).quickUnlockForFilling(live.e.lockedScreen(), null)

        val (pw, pwMarks) = byPassword()
        val b = lockedStopped()
        val before = b.e.mark()
        val answer = (b.e.app as UnlockForFilling).quickUnlockForFilling(b.e.lockedScreen(), null)
        assertEquals(liveAnswer, answer, "answers as over a copy that is not stopped")
        assertEquals(QuickUnlockResult.DONE, answer)
        b.e.assertStoppedOpen("quick unlock for filling")
        b.e.assertAsked(what = "quick unlock for filling")
        assertEquals(pwMarks, b.e.marks(), "the content that opens is the one a password unlock opens")
        assertEquals(before, b.e.mark(), "the mark is as it was")

        val after = b.e.saveRefused()
        assertEquals(pw.e.saveRefused(), after, "the save is refused as after a password unlock")
        assertTrue(ContentCopyStopped in after.first, "refused as stopped: ${after.first}")
        b.e.assertAsked(what = "after the save")

        b.e.app.lock()
        assertEquals(before, b.e.mark(), "locked: the mark is as it was")
        b.e.server.seen.clear()
        b.e.unlock()
        b.e.assertStoppedOpen("password after the quick unlock for filling")
        b.e.assertAsked(what = "password after the quick unlock for filling")
    } }

    /** The server put back from a backup while the app is locked, as the rig puts it back: the backup held nothing of Bank's later change. */
    private fun RestoredStopRig.Env.restoredWhileLocked() {
        server.items.clear()
        server.rev += JUMP
        server.lastJumpRev = server.rev
        server.seen.clear()
    }

    @Test fun aJumpIsFoundByTheFirstContactAfterAQuickUnlock() = runBlocking<Unit> { withTimeout(120_000) {
        // By quick unlock.
        val q = open().also { it.e.app.lock(); it.e.restoredWhileLocked() }
        assertEquals(null, q.e.mark(), "not stopped while locked")
        assertEquals(QuickUnlockResult.DONE, q.e.app.quickUnlock(q.e.lockedScreen()))
        val viaQuick = q.e.server.seen.toList()
        assertTrue(assertNotNull(q.e.app.vault).items.stoppedAtJump, "the opening's own first contact found the jump: $viaQuick")
        assertNotNull(q.e.mark())
        val beforeStop = viaQuick.takeWhile { it != WireRoute.SYNC }
        val sentAfterStop = viaQuick.dropWhile { it != WireRoute.SYNC }.drop(1)
        assertEquals(emptyList(), beforeStop.filter { it != WireRoute.INSTANCE }, "before the pull that met the jump nothing else was asked: $viaQuick")
        assertEquals(emptyList(), sentAfterStop.filter { !ruleAllows(it) }, "after the stop only allowed routes: $viaQuick")
        assertTrue(WireRoute.PUSH !in viaQuick, "nothing was pushed: $viaQuick")
        assertEquals(1, viaQuick.count { it == WireRoute.SYNC }, "one pull met the jump: $viaQuick")
        q.e.server.seen.clear()
        assertNotNull(q.e.app.content).syncQuietly()
        assertEquals(emptyList(), q.e.server.seen.filter { !ruleAllows(it) }, "a later sync asks nothing the rule refuses: ${q.e.server.seen}")
        q.e.assertStoppedOpen("after the quick unlock")
        val later = q.e.saveRefused()
        assertTrue(later.second.none { !ruleAllows(it) } && WireRoute.PUSH !in later.second, "a save after it sends nothing: $later")

        // By password, the same course.
        val p = open().also { it.e.app.lock(); it.e.restoredWhileLocked() }
        p.e.unlock()
        val viaPassword = p.e.server.seen.toList()
        println("JQ1 quick=$viaQuick password=$viaPassword")
        assertTrue(assertNotNull(p.e.app.vault).items.stoppedAtJump, "by password the opening itself met the jump: $viaPassword")
        assertNotNull(p.e.mark())
        assertTrue(WireRoute.PUSH !in viaPassword, "nothing was pushed: $viaPassword")
        assertEquals(p.e.marks(), q.e.marks(), "both end on the same stopped copy")
        assertEquals(p.e.mark()?.substringAfter(' '), q.e.mark()?.substringAfter(' '), "both marks hold the number served")
    } }

    private companion object {
        const val ContentCopyStopped = "stopped on this device"
    }
}
