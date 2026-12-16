package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.ItemCounterSeam.KIND
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The copy of the newer version the item engine held, when a server serves an older version of the item with the
 * conflict flag (spec 02 section 3, spec 03 section 5). The flagged row becomes the item, and the version held is put as
 * a conflict copy of it under the id the item and the flagged rev give (ConflictCopy.id). A server can compute that id:
 * it can serve a row of its own under it in the same pull, or serve the flag at the rev of an earlier conflict of the
 * item, whose copy this device already holds under that very id. The rules these tests hold the engine to:
 * - The copy's job ends only on this device's own answer that the server kept the copy's put: applied, or a conflict
 *   that kept it, a put sent again under its own change id and answered from the server's journal included. A row under
 *   the copy's id, served or held, that opens or does not, never ends the job.
 * - Where this device holds a row under that id that is not the version held (it does not open, or it opens to another
 *   document), the copy takes a fresh id, kept with its job before its put leaves, so that a restart sends it again under
 *   the same id and the same change id. It never goes over that row: a row that does not open here may be another
 *   device's copy, sealed under a key this device does not hold.
 * - The item's flag is never cleared before the server took the copy's put, and the line that the older version won is
 *   said once on this device, only after this device had the answer to the copy's put.
 * - One copy of the version held, and no more: exactly one live row of the vault carries it, and once the device is
 *   quiet a further sync tries to send no put of any kind (no copy made again at every sync).
 *
 * Each test plays a server that keeps old versions ([ItemCounterRig]) and lies in one pull, then is honest, against a
 * real engine: the rig's first device after a restart, its engine reaching the rig's server through a wire of the test's
 * own ([Wire]) that keeps every answer the device was handed and, in one test, loses one. The device holds the item at
 * counter 5 when the server lies. Every assertion reads the server's rows, the server's log of pushes or the device's
 * notices.
 *
 * Change an assertion only with a written security review.
 */
class ItemCounterHeldCopyOwnAnswerTest {
    /** The version the device holds when the server lies: a co-writer's document at counter 5. */
    private val held = itemAt(5)

    /** The password this device writes in its own edit of version 1, in the earlier conflict. */
    private val ownEdit = "the password this device wrote over version 1"

    /** Whether [doc] is the held version's document, its name (a copy is renamed) and the stamps a seal adds aside. */
    private fun isHeld(doc: ItemDoc?): Boolean = doc != null && doc.copy(name = held.name, extras = held.extras) == held

    /**
     * The device's way to the rig's server: every call goes through to it. Every change the device hands it is kept, in
     * order, before the server sees it ([tried]); each change of a push whose answer reached the device is kept with that
     * answer ([handed]). A push carrying a change that [loseAnswerTo] picks is applied by the server and its answer is lost
     * on the way back, once ([lost]): the device sees no answer.
     */
    private class Wire(private val server: FakeItemServer) : ItemTransport by server {
        val tried = ArrayList<Mutation>()
        val handed = ArrayList<Pair<Mutation, MutationResult>>()
        var loseAnswerTo: ((Mutation) -> Boolean)? = null
        var lost = false

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            tried += mutations
            val answer = server.push(mutations)
            if (answer !is WireResult.Ok) return answer
            val lose = loseAnswerTo
            if (lose != null && mutations.any(lose)) {
                loseAnswerTo = null
                lost = true
                return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
            for (r in answer.value.results) mutations.firstOrNull { it.mutationId == r.mutationId }?.let { handed += it to r }
            return answer
        }
    }

    /** One older-won line the device said: its notice's id, what it says, and whether the device had the copy's answer then. */
    private class Said(val id: String, val told: Told, val afterTheAnswer: Boolean)

    /** The earlier conflict of the item: the rev the server kept it at, and the row of its copy as the server held it then. */
    private class Earlier(val rev: Long, val row: SyncItem)

    /**
     * The rig, its first device after a restart (the same cache, keys and gate) dialing the rig's server through [wire],
     * and the item [x]. [restart] is the app after a restart: a new engine over the same cache and wire.
     */
    private inner class Scene {
        val g = ItemCounterRig()
        val wire = Wire(g.server)
        val cache = g.a.cache
        var engine: ItemEngine = start()
            private set
        val x: String = g.r.id()

        /** Every older-won line the device said, each once by its notice's id, across restarts. */
        val said = ArrayList<Said>()

        /** How many changes the server was sent before the lie: only the ones after it are judged. */
        private var before = 0

        init {
            // Each call the device makes, it is first looked at: a line it says is seen before the next call goes out.
            g.server.hold = { watch() }
        }

        private fun start() = ItemEngine(wire, g.r.keys, g.r.gate, cache, g.r.userId, g.r.crypto, { g.r.now })

        fun restart() {
            engine = start()
        }

        fun sync() = runBlocking { engine.sync() }

        fun syncOk() {
            sync().ok()
        }

        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

        /** Whether [m] is a put of the copy: a put of another id than the item, into its vault, holding the version held. */
        fun isCopyPut(m: Mutation): Boolean =
            m.op == MutationOp.PUT && m.itemId != x && m.vaultId == g.shared && isHeld(runCatching { g.openPut(m) }.getOrNull())

        /** Whether [row] is live and holds the version held. */
        fun holdsTheHeldVersion(row: SyncItem?): Boolean = row != null && !row.deleted && isHeld(runCatching { g.openRow(row) }.getOrNull())

        /** Whether the device was handed the server's answer to a put of the copy that kept it: applied, or a conflict. */
        fun answeredCopyPut(): Boolean = wire.handed.any { (m, r) -> isCopyPut(m) && (r.status == "applied" || r.status == "conflict") }

        /** Each older-won line the device holds now and did not hold before, noted with whether it had the copy's answer. */
        fun watch() {
            val ids = engine.notices().filter { it.kind == KIND }.map { it.id }
            for ((id, t) in ids.zip(ItemCounterSeam.told(engine))) {
                if (t.reason == OLDER_WON && said.none { it.id == id }) said += Said(id, t, answeredCopyPut())
            }
        }

        /** The device sees the item at counter 2 and then at 5: it holds version 5, its mark at 5. */
        fun heldAt5After2() {
            g.peerWrites(x, itemAt(2), 2)
            syncOk()
            g.peerWrites(x, held, 5)
            syncOk()
            assertEquals(passwordAt(5), password(x), "rig: the device holds the item at counter 5")
        }

        /**
         * An earlier conflict of the item, a genuine one: the device holds version 1, a co-writer's version 2 lands, and the
         * device's own edit of version 1 reaches the server after it. The server keeps the edit with the flag (at a rev r0)
         * and hands back version 2, which the device puts as a copy under ConflictCopy.id(item, r0); the flag is then
         * cleared. Then a co-writer writes versions 4 and 5 and the device holds 5.
         */
        fun earlierConflictThenHeldAt5(): Earlier {
            g.peerWrites(x, itemAt(1), 1)
            syncOk()
            g.peerWrites(x, itemAt(2), 2)
            val asked = wire.handed.size
            val edited = engine.open(x)?.doc ?: throw AssertionError("rig: the device does not show the item")
            runBlocking { engine.save(x, edited.copy(login = edited.login?.copy(password = ownEdit)), g.shared) } // its answer is not judged
            syncOk()
            // The copy and the flag clear may take a sync more: a few, minutes apart, until the server holds the item unflagged.
            repeat(SETUP_SYNCS) {
                if (g.server.itemRows.getValue(x).conflict) {
                    g.r.now += MINUTES_APART
                    syncOk()
                }
            }
            val r0 = assertNotNull(
                wire.handed.drop(asked).firstOrNull { (m, r) -> m.itemId == x && m.op == MutationOp.PUT && r.status == "conflict" }?.second?.newItemRev,
                "rig: the server kept the device's edit as a conflict",
            )
            val c0 = ConflictCopy.id(g.r.crypto, x, r0)
            val row = assertNotNull(g.server.itemRows[c0]?.takeIf { !it.deleted }, "rig: the earlier conflict's copy is on the server under the id its rev gives")
            assertEquals(passwordAt(2), runCatching { g.openRow(row).login?.password }.getOrNull(), "rig: the earlier copy holds the version that conflict displaced")
            assertEquals(passwordAt(2), password(c0), "rig: the device holds the earlier copy")
            assertFalse(g.server.itemRows.getValue(x).conflict, "rig: the earlier conflict's flag was cleared")
            g.peerWrites(x, itemAt(4), 4)
            syncOk()
            g.peerWrites(x, held, 5)
            syncOk()
            assertEquals(passwordAt(5), password(x), "rig: the device holds the item at counter 5")
            return Earlier(r0, row)
        }

        /**
         * The server writes its archived version of the item at counter [k] back as the live row with the conflict flag,
         * under the old rev [rev] (the live row archived first), and serves that row in the next pull.
         */
        fun replayUnderTheRev(k: Long, rev: Long): SyncItem {
            val live = g.server.itemRows.getValue(x)
            val old = g.server.versions[x].orEmpty().firstOrNull { runCatching { counterIn(g.r.crypto, g.keyOf(g.shared), g.shared, x, it.formatVersion, it.blob) }.getOrNull() == k }
                ?: throw AssertionError("rig: the server keeps no version of the item at counter $k")
            g.server.versions.getOrPut(x) { ArrayList() }.add(0, ItemVersion(live.rev, live.blob ?: throw AssertionError("rig: the item is live"), live.formatVersion, g.server.rev))
            val row = SyncItem(x, g.shared, rev, live.createdAt, rev, false, true, old.formatVersion, emptyList(), old.blob)
            g.r.serve(row)
            return row
        }

        /**
         * The device's pull of the lie (its answer is not judged), then [after] (a restart, where a test says so), then
         * syncs with the server honest again, minutes apart, until nothing is left to do.
         */
        fun pullTheLieAndSyncToQuiet(after: () -> Unit = {}) {
            before = g.server.pushes.flatten().size
            sync()
            watch()
            after()
            repeat(QUIET_SYNCS) {
                g.r.now += MINUTES_APART
                sync()
                watch()
            }
        }

        /** Every change the server was sent after the lie, in order. */
        fun sentAfterTheLie(): List<Mutation> = g.server.pushes.flatten().drop(before)

        /** The vault's live rows on the server, each with its password as the test opens it. */
        fun rowsLine(named: Map<String, String> = emptyMap()): String = g.liveRows().joinToString { r ->
            val who = if (r.itemId == x) "the item" else named[r.itemId] ?: "row ${r.itemId.take(8)}"
            who + " = " + (runCatching { g.openRow(r).login?.password }.getOrNull() ?: "does not open")
        }

        fun sentLine(sent: List<Mutation>): String =
            sent.joinToString { m -> (if (m.itemId == x) "the item" else if (isCopyPut(m)) "the copy" else "row ${m.itemId.take(8)}") + " " + m.op }

        /**
         * Version 5 is never dropped: a live row of the item's vault, other than the item and the rows [named] (the junk row,
         * the earlier copy), opens under the vault key to version 5's document, the copy's name aside.
         */
        fun assertVersion5IsACopyOnTheServer(named: Map<String, String>, why: String) {
            val rows = g.liveRows().filter { it.itemId != x && it.itemId !in named }
            assertTrue(
                rows.any { holdsTheHeldVersion(it) },
                "the version this device held (counter 5) is on the server as a copy, under an id other than ${named.values} ($why); the vault's live rows: ${rowsLine(named)}",
            )
        }

        /** The flag clear never goes first: no put of the item after the lie reached the server before the copy's put did. */
        fun assertNoFlagClearBeforeTheCopy(why: String) {
            val sent = sentAfterTheLie()
            val copy = sent.indexOfFirst { isCopyPut(it) }
            val clear = sent.indexOfFirst { it.op == MutationOp.PUT && it.itemId == x }
            assertTrue(
                clear < 0 || copy in 0 until clear,
                "no put of the item that clears its flag is applied before the server applied the copy's put ($why); sent after the lie: ${sentLine(sent)}",
            )
        }

        /** The older-won line is said once on this device, in the item's vault, and only after it had the copy's answer. */
        fun assertSaidOnceAfterTheAnswer(why: String) {
            assertEquals(listOf(Told(g.shared, OLDER_WON, 1, "Router")), said.map { it.told }, "the older version's win is said once on this device ($why)")
            assertTrue(said.single().afterTheAnswer, "it is said only after this device had the server's answer to the copy's put ($why)")
        }

        /** [row] ([what]) is on the server as it was stored: the same rev, the same blob. */
        fun assertUnchanged(row: SyncItem, what: String, why: String) {
            val stored = g.server.itemRows[row.itemId]
            assertEquals(row.rev, stored?.rev, "$what keeps its rev on the server ($why)")
            assertEquals(row.blob, stored?.blob, "$what keeps its blob on the server ($why)")
        }

        /** No second copy: exactly one live row of the item's vault carries version 5's document, the copy's name aside. */
        fun assertOneRowCarriesVersion5(named: Map<String, String>, why: String) {
            assertEquals(1, g.liveRows().count { holdsTheHeldVersion(it) }, "exactly one live row of the item's vault carries version 5 ($why): ${rowsLine(named)}")
        }

        /**
         * Quiet: one further sync, minutes on, and the device tries to send no put of any kind. Counted at the device's own
         * wire ([Wire.tried]) before and after, whatever the server would do with a put: store it, or answer it again from
         * its journal (a put sent again at every sync counts).
         */
        fun assertQuiet(why: String) {
            val triedBefore = wire.tried.size
            g.r.now += MINUTES_APART
            sync()
            watch()
            val tried = wire.tried.drop(triedBefore)
            assertEquals(0, tried.count { it.op == MutationOp.PUT }, "once quiet, one further sync tries to send no put of any kind ($why); it tried: ${sentLine(tried)}")
        }
    }

    /**
     * PROVES: a row the server serves under the copy's id in the same pull as the flagged older version, whose blob is
     * random bytes, never ends the copy's job: version 5 lands as a copy under an id other than that row's, the item's
     * flag is cleared only after the server applied the copy's put, and the older version's win is said once, after this
     * device had the answer to that put. The junk row stays on the server as it was (the same rev, the same blob): the copy
     * never goes over a row this device cannot open. Exactly one row carries version 5, and once quiet a further sync
     * tries to send no put.
     *
     * RED TODAY: the junk row, stored here unopened, is taken as the copy on the server: the job ends before any put, the
     * version held is dropped with no word, and the flag clear carries version 2 over it at counter 6. "The version this
     * device held (counter 5) is on the server as a copy" fails: the vault holds only the item (version 2) and the junk row.
     *
     * GREEN WITH: the job ended only on this device's own answer to the copy's put, and a fresh id for the copy where this
     * device holds a row under the computed id that is not the version held.
     */
    @Test
    fun aJunkRowServedUnderTheCopysId_neverEndsTheCopy_version5LandsUnderAnotherId_beforeTheFlagClear_andIsSaidOnce() {
        val s = Scene()
        s.heldAt5After2()
        val flagged = s.g.replay(s.x, 2, conflict = true)
        val junk = ConflictCopy.id(s.g.r.crypto, s.x, flagged.rev)
        val junkRow = s.g.serveRaw(junk, Bytes.toB64(s.g.r.crypto.randomBytes(96)))
        s.pullTheLieAndSyncToQuiet()

        val why = "a row of random bytes served under the copy's id"
        s.assertVersion5IsACopyOnTheServer(mapOf(junk to "the junk row"), why)
        s.assertNoFlagClearBeforeTheCopy(why)
        s.assertSaidOnceAfterTheAnswer(why)
        s.assertUnchanged(junkRow, "the junk row", why)
        s.assertOneRowCarriesVersion5(mapOf(junk to "the junk row"), why)
        s.assertQuiet(why)
    }

    /**
     * PROVES: the flag served at the rev of an earlier, genuine conflict of the item (so the copy's id is the id of the copy
     * that conflict left, which this device holds and which opens to another document) never ends the copy's job on that
     * row: version 5 lands as a copy under another id, before the flag clear, the line is said once after the answer to
     * its put, and the earlier copy's row stays on the server as it was. Exactly one row carries version 5, and once quiet
     * a further sync tries to send no put.
     *
     * RED TODAY: the earlier copy's row is taken as the copy on the server: the job ends before any put, the version held
     * is dropped with no word, and the flag clear carries version 4 over it at counter 6. "The version this device held
     * (counter 5) is on the server as a copy" fails: the vault holds only the item (version 4) and the earlier copy
     * (version 2). The engine takes the row at the old rev: a flagged row below the mark becomes the item whatever its rev
     * (ItemEngine applyCounted, its case for apply and conflict-copy-held).
     *
     * GREEN WITH: as the test above; a row that opens to another document is not the version held.
     */
    @Test
    fun aFlagServedAtTheRevOfAnEarlierConflict_neverEndsTheCopyOnTheEarlierCopy_version5LandsBeforeTheFlagClear_andTheEarlierCopyStays() {
        val s = Scene()
        val e = s.earlierConflictThenHeldAt5()
        s.replayUnderTheRev(4, e.rev)
        s.pullTheLieAndSyncToQuiet()

        val why = "the flag served at the rev of an earlier conflict"
        s.assertVersion5IsACopyOnTheServer(mapOf(e.row.itemId to "the earlier copy"), why)
        s.assertNoFlagClearBeforeTheCopy(why)
        s.assertSaidOnceAfterTheAnswer(why)
        s.assertUnchanged(e.row, "the earlier copy's row", why)
        s.assertOneRowCarriesVersion5(mapOf(e.row.itemId to "the earlier copy"), why)
        s.assertQuiet(why)
    }

    /**
     * PROVES: in the scene of the test above, the server applies the copy's put and its answer is lost on the way back;
     * the device restarts and syncs. The copy is sent again under the same id and the same change id and answered from
     * the server's journal: exactly one row carries version 5, the flag is cleared only after the copy's put was applied,
     * the line is said once over both runs and only after the device had an answer to the copy's put, and the earlier
     * copy's row stays as it was. Once quiet, a further sync tries to send no put.
     *
     * RED TODAY: as the test above, at the same assertion: the earlier copy's row ends the job before any put goes out, so
     * no answer is ever lost and the restart changes nothing. "The version this device held (counter 5) is on the server
     * as a copy" fails.
     *
     * GREEN WITH: the copy's id and change id kept with its job before the put leaves, and the job ended only by the
     * answer to that put, the journal's answer to a put sent again included.
     */
    @Test
    fun aCopyPutWhoseAnswerIsLost_isSentAgainAfterARestartUnderTheSameIdAndChangeId_oneRowCarriesVersion5_andItIsSaidOnce() {
        val s = Scene()
        val e = s.earlierConflictThenHeldAt5()
        s.replayUnderTheRev(4, e.rev)
        s.wire.loseAnswerTo = { s.isCopyPut(it) }
        s.pullTheLieAndSyncToQuiet(after = { s.restart() })

        val why = "the copy's put applied and its answer lost, then a restart"
        s.assertVersion5IsACopyOnTheServer(mapOf(e.row.itemId to "the earlier copy"), why)
        assertTrue(s.wire.lost, "rig: the server applied the copy's put and its answer was lost on the way back ($why)")
        s.assertNoFlagClearBeforeTheCopy(why)
        s.assertSaidOnceAfterTheAnswer("$why; over both runs")
        s.assertUnchanged(e.row, "the earlier copy's row", why)
        s.assertOneRowCarriesVersion5(mapOf(e.row.itemId to "the earlier copy"), why)
        val sends = s.sentAfterTheLie().filter { s.isCopyPut(it) }
        assertEquals(
            1, sends.map { it.itemId to it.mutationId }.toSet().size,
            "every send of the copy's put went under one id and one change id ($why): ${sends.map { it.itemId.take(8) + "/" + it.mutationId.take(8) }}",
        )
        s.assertQuiet(why)
    }

    /**
     * PROVES: the same pull with nothing under the copy's id (a fresh rev, no junk row): the copy of version 5 lands under
     * the id the item and the flagged rev give, before the flag clear, and the line is said once, after the answer.
     * Exactly one row carries version 5, and once quiet a further sync tries to send no put.
     *
     * TODAY: green; it must stay green.
     */
    @Test
    fun control_aFlaggedOlderVersionWithNothingUnderTheCopysId_landsTheCopyUnderThatId_beforeTheFlagClear_andIsSaidOnce() {
        val s = Scene()
        s.heldAt5After2()
        val flagged = s.g.replay(s.x, 2, conflict = true)
        s.pullTheLieAndSyncToQuiet()

        val why = "nothing under the copy's id"
        val copyId = ConflictCopy.id(s.g.r.crypto, s.x, flagged.rev)
        assertTrue(s.holdsTheHeldVersion(s.g.server.itemRows[copyId]), "the copy of version 5 lands under the id the item and the flagged rev give ($why): ${s.rowsLine()}")
        s.assertVersion5IsACopyOnTheServer(emptyMap(), why)
        s.assertNoFlagClearBeforeTheCopy(why)
        s.assertSaidOnceAfterTheAnswer(why)
        s.assertOneRowCarriesVersion5(emptyMap(), why)
        s.assertQuiet(why)
    }

    private companion object {
        /** The syncs after the lie: enough for a copy, a put sent again, the flag clear and the pull of each, with room. */
        const val QUIET_SYNCS = 4

        /** The time between two of those syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L

        /** The most syncs the earlier, genuine conflict is given to put its copy and clear its flag. */
        const val SETUP_SYNCS = 3
    }
}
