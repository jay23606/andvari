package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.refuse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The server's end of a session reaching the lock screen, case 3 (written before the fix; red first): the main check. Uses the fix's
 * new AppEngine parameter through [checkedDeskEngine] (FPubSeams.kt, PLACEHOLDER names), so this file compiles only
 * once that parameter exists.
 */
class FPubMainCheckTest {
    private val email = "alice@example.org"

    /**
     * CASE 3a, THE CHECK ITSELF: with the check on (the test mode), a publish called off desk-main is reported by the
     * check, fails (throws), and hands out nothing: no listener call and no new snapshot off desk-main.
     *
     * PROVES: the check is consulted at publish, and an off-main publish cannot set a snapshot in a test; a fix that
     * never consults the check cannot pass. Also: a whole sign-in calls the check on desk-main and never off it.
     *
     * RED: on today's code this file does not compile (no such parameter). With the parameter added and not yet consulted:
     * the check is never called ("never consulted", "the off-main publish was not reported", "it did not fail"), and the
     * off-main publish sets its snapshot off desk-main.
     *
     * GREEN WITH: (b), the main check in its test mode.
     */
    @Test fun anOffMainPublishIsReportedFailsAndHandsOutNothing() = deskMainWorld { desk ->
        operator()
        member("alice")
        val check = MainCheckRecord(desk)
        val flight = countAll("desk")
        val app = deskApp(desk, checkedDeskEngine(desk, "desk", check))
        toPasswordSignIn(app)
        assertEquals(SignInAnswer.DONE, app.entry.submitSignIn(app.deskAt(), email, Steps.PASSWORD))
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the vault opens")
        withContext(Dispatchers.IO) { flight.awaitNone() }
        desk.settle()
        val faults = Faults("server's end, case 3a (the main check itself)")
        faults.expect(check.onMain.get() > 0) { "the main check was never consulted on desk-main during a whole sign-in" }
        faults.expect(check.offMain().isEmpty()) { "a plain sign-in already called the check off desk-main:\n" + check.offMain().joinToString("\n") }
        val before = check.offMain().size
        coroutineScope {
            val rec = SnapshotRecord(app, desk)
            rec.start(this)
            try {
                val off = withContext(Dispatchers.IO) { Thread.currentThread().name to runCatching { app.publish() } }
                faults.expect(off.second.isFailure) { "an off-main publish (on ${off.first}) did not fail in the test mode" }
                val reported = check.offMainThreads().drop(before)
                faults.expect(reported.contains(off.first)) { "the off-main publish (on ${off.first}) was not reported by the check: $reported" }
                desk.settle()
                faults.addAll(rec.offDeskMain("case 3a"))
            } finally {
                rec.stop()
            }
        }
        faults.assertNone()
    }

    /**
     * CASE 3b, TODAY'S OFF-MAIN ROAD WITH THE CHECK ON: road B of case 1 (the quiet re-key after an unlock, its password
     * change answered 401, the refresh refused) with no hold: the end comes as it comes.
     *
     * PROVES: on the road where the server's end is learned on the work thread, nothing calls the check off desk-main
     * (no publish, no write of the phase), the check is consulted, and the lock screen that says the server's end is on
     * show; every listener call and every new snapshot ran on desk-main.
     *
     * RED: on today's code this file does not compile. With (b) and without (a) (the order the fix is to be built in,
     * see README): sessionEnded runs on the work thread and the check reports it there ("called off desk-main, on
     * DefaultDispatcher-worker-…", with the stack through sessionEnded). With the parameter only: "never consulted".
     *
     * GREEN WITH: (a) and (b).
     */
    @Test fun theServersEndDuringTheQuietReKeyCallsNothingOffDeskMain() = deskMainWorld { desk ->
        operator()
        member("alice")
        val check = MainCheckRecord(desk)
        val flight = countAll("desk")
        val app = deskApp(desk, checkedDeskEngine(desk, "desk", check))
        toPasswordSignIn(app)
        assertEquals(SignInAnswer.DONE, app.entry.submitSignIn(app.deskAt(), email, Steps.PASSWORD))
        // The sign-in's own opening reads are answered before the policy changes (a record during the later unlock answers STALE).
        withContext(Dispatchers.IO) { flight.awaitNone() }
        desk.settle()
        fpubPolicyAsks(flight, "desk", 4, 64 * MIB)
        proxy.on(WireRoute.PASSWORD_CHANGE, "desk", name = "re-key answered 401@desk", times = 1, handler = flight.counted(refuse(401, "invalid_credentials")))
        proxy.on(WireRoute.REFRESH, "desk", name = "refresh refused@desk", times = 1, handler = refuse(401, "session_revoked"))
        val faults = Faults("server's end, case 3b (main check on, road B)")
        coroutineScope {
            val rec = SnapshotRecord(app, desk)
            rec.start(this)
            try {
                val mark = proxy.mark()
                app.lock()
                val answer = runCatching { app.unlock(assertNotNull(app.snapshot.locked, "the lock screen"), Steps.PASSWORD) }
                println("server's end, case 3b: the unlock answered $answer")
                withContext(Dispatchers.IO) { flight.awaitNone() }
                desk.settle()
                assertEquals(1, proxy.requests(WireRoute.PASSWORD_CHANGE, "desk", mark).size, "the bed: the quiet re-key sent its password change")
                assertEquals(1, proxy.requests(WireRoute.REFRESH, "desk", mark).size, "the bed: its 401 asked one refresh")
                faults.expect(check.offMain().isEmpty()) { "the main check reported calls off desk-main:\n" + check.offMain().joinToString("\n") }
                faults.expect(check.onMain.get() > 0) { "the main check was never consulted on desk-main" }
                faults.serversEndOnShow(app, "settled")
                app.publish()
                desk.settle()
                faults.serversEndOnShow(app, "after a later publish on desk-main")
                faults.addAll(rec.offDeskMain("case 3b"))
                faults.addAll(rec.afterFirst("case 3b", "the server's end", { it.showsServersEnd() }, { it.keepsTheServersEnd() }))
            } finally {
                rec.stop()
            }
        }
        faults.assertNone()
    }
}
