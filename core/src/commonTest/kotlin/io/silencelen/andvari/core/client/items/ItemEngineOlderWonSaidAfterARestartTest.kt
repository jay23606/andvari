package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.PushResponse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The older-won line of a held copy whose landed source goes before any pass says the line, across a restart, on the
 * item engine (the sync engine's twin is SyncEngineOlderWonSaidAfterARestartTest).
 *
 * The device holds version 5 and pulls the older version flagged; the copy's put is applied and its answer lost, so the
 * copy is still owed. From then until the restart no pull is answered, so no pass runs: the copy's job runs again at
 * the drain, before the pull, and the copy lands whole with its line still owed; the person then deletes the item, a
 * write that leaves no flag, and the landed source goes with it. A new process opens over the same stores at rest (a
 * new engine over the same cache; nothing in the last engine's memory carries over), and its next pass says the
 * older-won line once, with nothing else.
 *
 * Each test plays the rig's scripted server ([FakeItemServer]) against a real engine on a wire of the test's own
 * ([Wire]).
 *
 * Change an assertion only with a written security review.
 */
class ItemEngineOlderWonSaidAfterARestartTest {
    private val g = ItemCounterRig()
    private val x: String = g.r.id()

    /** The rig's first device, on a wire of its own. */
    private val a = Dev(g.a.cache)

    /**
     * A device's way to the rig's server: every call goes through to it, except that a push carrying a change
     * [loseAnswerTo] picks is applied and its answer lost, once, and that while [pullsDown] a pull gets no answer.
     */
    private class Wire(private val server: FakeItemServer) : ItemTransport by server {
        var loseAnswerTo: ((Mutation) -> Boolean)? = null
        var lost = false

        /** While true, a pull gets no answer: no pass runs. */
        var pullsDown = false

        override suspend fun pull(since: Long) = server.pull(since).let { answer ->
            var out = answer
            if (pullsDown) out = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            out
        }

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            val answer = server.push(mutations)
            if (answer !is WireResult.Ok) return answer
            val lose = loseAnswerTo
            if (lose != null && mutations.any(lose)) {
                loseAnswerTo = null
                lost = true
                return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
            return answer
        }
    }

    /** One device of the account: a real item engine over [cache], on a wire of its own. [restart] keeps the cache. */
    private inner class Dev(val cache: VaultCache) {
        val wire = Wire(g.server)
        var engine: ItemEngine = start()
            private set

        private fun start() = ItemEngine(wire, g.r.keys, g.r.gate, cache, g.r.userId, g.r.crypto, { g.r.now })

        /** A new process over the same stores at rest: a new engine over this device's cache. */
        fun restart() {
            engine = start()
        }

        /** One sync, minutes after the last; its answer is not judged. */
        fun sync() {
            g.r.now += MINUTES_APART
            runBlocking { engine.sync() }
        }

        fun syncs(n: Int) = repeat(n) { sync() }

        /** The person deletes [itemId]; the answer is not judged. */
        fun remove(itemId: String) {
            runBlocking { engine.remove(itemId) }
        }

        fun said(): List<String> = DeleteDuringSyncSeam.said(engine)
    }

    private fun passwordOfPut(m: Mutation): String? = runCatching { g.openPut(m).login?.password }.getOrNull()

    /** Whether [m] is a put of the copy of version 5: another id than the item, in its vault, opening to version 5. */
    private fun isCopyPut(m: Mutation): Boolean = m.op == MutationOp.PUT && m.itemId != x && m.vaultId == g.shared && passwordOfPut(m) == passwordAt(5)

    /** Whether a landing of the item's copy is kept here as landed whole, its older-won line not yet said. */
    private fun landedWhole(): Boolean = a.cache.heldCopyLandings().any { it.itemId == x && it.state == VaultCache.COPY_LANDED }

    /**
     * PROVES: the line owed by a landed copy whose source a write took before any pass said it survives a restart. The
     * device holds version 5 and pulls the older version flagged; the copy's put is applied and its answer lost. With no
     * pull answered, a sync lands the copy at its drain, and the person's delete takes the landed source. A new process
     * over the same stores at rest syncs: the older-won line is said once, and nothing else is said.
     *
     * RED TODAY: the pass's end sweep drops the item's landing unsaid, so after the restart nothing is said.
     */
    @Test
    fun aLandedSourceTakenBeforeAnyPassSaidItsLine_thenANewProcess_saysTheOlderWonLineOnce() {
        g.peerWrites(x, itemAt(2), 2)
        a.sync()
        g.peerWrites(x, itemAt(5), 5)
        a.sync()
        assertEquals(passwordAt(5), a.engine.open(x)?.doc?.login?.password, "rig: the device holds the item at counter 5")
        g.replay(x, 2, conflict = true)
        a.wire.loseAnswerTo = { isCopyPut(it) }
        repeat(SETTLE) { if (!a.wire.lost) a.sync() }
        assertTrue(a.wire.lost, "rig: the copy's put was applied and its answer lost")

        a.wire.pullsDown = true
        a.syncs(SETTLE)
        assertTrue(landedWhole(), "rig: the copy landed whole at a drain, and no pass said its line")
        a.remove(x)
        a.syncs(SETTLE)
        assertTrue(a.cache.itemCopySourcesOf(x).isEmpty() && landedWhole(), "rig: the delete took the landed source; the landing is kept, its line unsaid")

        a.restart()
        a.wire.pullsDown = false
        a.syncs(QUIET)

        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once after a restart, and nothing else is said")
    }

    private companion object {
        /** The older-won line as the seam names it: the notice kind and its reason. */
        const val OLDER_WON_LINE = ItemCounterSeam.KIND + "/" + ItemCounterSeam.OLDER_WON

        /** Syncs enough for a step to settle. */
        const val SETTLE = 3

        /** Syncs after the last step, in which nothing more may be said. */
        const val QUIET = 4

        const val MINUTES_APART = 6 * 60_000L
    }
}
