package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.iphone.ModelLine
import io.silencelen.andvari.core.iphone.SignOutStep
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.World
import io.silencelen.andvari.hostile.proxy.Gate
import io.silencelen.andvari.hostile.proxy.hold
import io.silencelen.andvari.hostile.world
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The server ends the iPhone's session while a save waits for its answer, over the REAL engine and the real server in
 * its test mode: the operator revokes the iPhone's device with the command-line tool.
 */
class IphoneServerEndWalkTest {
    private fun keptId(api: EngineAppApi): String = assertNotNull(api.keeper.session, "a session is kept").deviceId

    /**
     * The iPhone signed in (with its copy at rest from the second opening on when [atRest]), a save called as a screen
     * calls it and its push held at the server's door; the operator revokes the iPhone's device; the push goes on: the
     * server refuses it and the refresh, and the session ends. No content is handed after the end; nothing the model
     * says of it is the person's own end (only the server's end, if anything); nothing escapes. The first screen keeps
     * the account, and the engine's sign-out check cannot tell how many changes wait (its copy is not open), so a
     * sign-out from there asks twice. Answers what the save answered.
     */
    private suspend fun World.endOvertakesASave(p: IphoneWalk, atRest: Boolean): Result<ActionResult> {
        val op = operator()
        member("bob")
        p.signIn("bob@example.org")
        if (atRest) {
            p.lock()
            p.unlock()
            assertTrue(p.copyAtRest.copies().isNotEmpty(), "the bed: the copy is at rest")
        } else {
            assertTrue(p.copyAtRest.copies().isEmpty(), "the bed: the first opening after a password sign-in keeps its copy in memory")
        }
        val gate = Gate()
        proxy.on(WireRoute.PUSH, "iphone", times = 1, handler = hold(gate))
        val before = p.content()
        val save = p.scope.screenCall { before.saveLogin(null, login("Bank"), null) }
        withContext(Dispatchers.IO) { gate.awaitArrival() }
        val device = p.onMain { keptId(p.engineApi) }
        // The mark comes before the revoke: whichever request first meets the revoked session asks the refresh, and in
        // this harness that may be the event bell's own ticket (re-minted while its socket never opens), not the push.
        val mark = proxy.mark()
        assertIs<Reauthed.Done<*>>(op.operator(op.session(origin)!!).revokeDevice(device, Steps.PASSWORD.toCharArray()), "the operator revokes the iPhone")
        gate.release()
        val answer = runCatching { withTimeout(30_000) { save.await() } }
        p.draw()
        val refreshes = proxy.since(mark).filter { it.req.tag == "iphone" && it.req.route == WireRoute.REFRESH }
        assertTrue(refreshes.any { it.upstream?.status == 401 }, "the refresh was asked and refused: ${proxy.tail()}")
        val ended = p.snapshot()
        assertTrue(ended.phase != AppPhase.UNLOCKED, "the session ended: ${ended.phase}")
        assertNull(p.contentFlow(), "no content is handed after the end")
        assertNull(p.contentNow(), "none reaches the app")
        assertEquals(emptyList(), p.names(before), "the content handed before lists nothing")
        val said = p.onMain { p.m.saidOn(p.api.snapshot)?.words?.own }
        assertTrue(said == null || said == ModelLine.SESSION_ENDED_OVERTOOK, "said as the server's end, never the person's: $said")
        assertNull(p.m.wentWrong.value, "nothing went wrong")
        p.crashes.none()

        p.toFirstScreenAfterTheEnd()
        assertNotNull(p.snapshot().keptSignedOut, "the first screen keeps the account")
        val check = assertNotNull(p.onMain { p.api.signOutCheck() }, "a sign-out of the kept account is checked")
        assertNull(check.unsentChanges, "the first screen cannot tell how many changes wait")
        assertTrue(check.needsConfirmation, "so a sign-out asks twice")
        println("the save the end overtook answered $answer; the model said $said; the iPhone was at ${ended.phase}; " +
            "the copy at rest holds ${p.copyAtRest.copies().map { it.pending().size }} change(s) not sent")
        return answer
    }

    /** The person signs in again by password: the change that waited is sent, and the server lists the item once. */
    private suspend fun World.signedInAgainTheChangeIsSentOnce(p: IphoneWalk) {
        val again = proxy.mark()
        p.signIn("bob@example.org")
        assertEquals(ActionResult.Ok, p.sync())
        val pushes = proxy.since(again).filter { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH }
        println("after the next sign-in the iPhone sent ${pushes.size} push(es): ${pushes.map { it.upstream?.status }}")
        assertTrue(pushes.isNotEmpty() && pushes.all { it.upstream?.ok == true }, "the change that waited is sent: ${pushes.map { it.upstream?.status }}")
        IphoneWalk(this, "second").use { q ->
            q.signIn("bob@example.org")
            assertEquals(ActionResult.Ok, q.sync())
            assertEquals(listOf("Bank"), q.names(), "the server lists it once")
        }
        assertEquals(listOf("Bank"), p.names(), "and the iPhone lists it once")
        p.crashes.none()
    }

    /**
     * With the copy at rest: the server's end overtakes the save (the course above), the first screen's account keeps
     * the one change in its copy, and the next sign-in by password sends it: the server lists the item once.
     */
    @Test fun aSaveTheServersEndOvertookIsKeptAndSentOnceAfterTheNextSignIn() = world {
        IphoneWalk(this, "iphone").use { p ->
            endOvertakesASave(p, atRest = true)
            assertEquals(1, p.copyAtRest.copies().sumOf { it.pending().size }, "one change not sent waits in the copy")
            signedInAgainTheChangeIsSentOnce(p)
        }
    }

    /**
     * With the copy at rest and one change waiting after the server's end: the sign-out's ask opened through the model
     * on the first screen has a check that cannot count (no number, the line that says so), offers no sending first,
     * asks twice, and backing out from the second step deletes nothing.
     */
    @Test fun theFirstScreensAskAfterTheServersEndCannotCountAndAsksTwice() = world {
        IphoneWalk(this, "iphone").use { p ->
            endOvertakesASave(p, atRest = true)
            assertEquals(1, p.copyAtRest.copies().sumOf { it.pending().size }, "one change not sent waits in the copy")
            val ask = p.onMain { p.m.signOutAsk().also { it.open() } }
            assertEquals(SignOutStep.FIRST, ask.state.value.step, "the ask opens on the first screen")
            val check = assertNotNull(ask.state.value.check, "the ask holds a check")
            assertNull(check.unsentChanges, "no count is shown")
            assertEquals(CopyKey.SIGN_OUT_UNSENT_UNKNOWN, assertNotNull(check.line, "the check has a line").key, "the line says it cannot tell")
            assertFalse(check.canSendFirst, "no sending first is offered")
            assertNull(ask.state.value.sendAnswer, "nothing was sent")
            assertTrue(ask.asksTwice, "it asks twice")
            p.onMain { ask.confirm() }
            assertEquals(SignOutStep.SECOND, ask.state.value.step, "the second step")
            assertNull(ask.state.value.check?.unsentChanges, "the second step shows no count either")
            p.onMain { ask.close() }
            assertEquals(SignOutStep.CLOSED, ask.state.value.step, "backing out closes the ask")
            assertNotNull(p.snapshot().keptSignedOut, "the account is still kept")
            assertEquals(1, p.copyAtRest.copies().sumOf { it.pending().size }, "backing out deleted nothing")
            assertNull(p.m.wentWrong.value, "nothing went wrong")
            p.crashes.none()
        }
    }

    /**
     * The same, in the first opening after a password sign-in, whose copy the engine keeps in memory only: the change
     * that waited must still reach the server after the next sign-in, as the person was never told it was lost.
     */
    @Ignore("FINDING IP3: in the first opening after a password sign-in the engine keeps the iPhone's copy in memory only; when the server ends that session the save waiting for its answer is dropped (it answers not done, with no line), nothing waits on the first screen and the next sign-in sends nothing, so a change made on the iPhone is lost without the person being told (EngineAppApi: the server's end of a copy held in memory)")
    @Test fun aSaveTheServersEndOvertookInTheFirstOpeningIsSentAfterTheNextSignIn() = world {
        IphoneWalk(this, "iphone").use { p ->
            endOvertakesASave(p, atRest = false)
            signedInAgainTheChangeIsSentOnce(p)
        }
    }
}
