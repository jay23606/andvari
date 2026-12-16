package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * When [ItemEngine] runs the copy of a marked row's displaced version (a flagged job): only from the pull's own pass,
 * after the store holds the server's rows, never from a drain of the queue. A row that lands under the copy id while the
 * job waits is then read from the store before anything is sent, and every waiting flagged job runs or ends in each
 * pull's pass, whether or not its row comes back marked.
 *
 * The scene: this device holds the item with one file; a co-writer's change (new text, a second file) lands and this
 * device never pulls it; then another device's put, made from the revision before it, wins over it, and the server holds
 * that value marked, keeping the co-writer's change in the item's history as the version it displaced. The first copy
 * put is refused, so the job waits.
 */
class ConflictCopyFlaggedOrderTest {
    private val copyKinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP, ItemNotice.CONFLICT_COPY_SAVED_OVER)

    private class Scene(val rig: ConflictFilesRig, val x: String, val displaced: ItemDoc, val copyId: String)

    private fun scene(): Scene {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        val passport = rig.peerFile(x, FILE_PASSPORT)
        rig.peerWrites(x, BASE_DOC.copy(attachments = listOf(passport)))
        runBlocking { rig.engine.sync().ok() }
        val displaced = LOSING_DOC.copy(attachments = listOf(passport, rig.peerFile(x, FILE_RECEIPT, ageMs = 0)))
        rig.peerWrites(x, displaced)
        val marked = rig.peerWrites(x, WINNING_DOC.copy(attachments = listOf(passport, rig.peerFile(x, FILE_LEASE, ageMs = 0))), conflict = true)
        return Scene(rig, x, displaced, ConflictCopy.id(rig.r.crypto, x, marked.rev))
    }

    /** The pull's pass makes the flagged job; its put under the copy id is refused, so it waits. Then the server takes puts again. */
    private fun jobWaits(s: Scene) {
        val rig = s.rig
        rig.server.refusePush = { ms -> if (ms.any { it.itemId == s.copyId }) 503 to "unavailable" else null }
        rig.settle(1)
        assertEquals(setOf(s.copyId), rig.engine.waitingConflictCopies(), "rig: the flagged job waits")
        assertTrue(rig.r.server.itemRows.getValue(s.x).conflict, "rig: the mark stays")
        assertFalse(s.copyId in rig.r.server.itemRows, "rig: nothing under the copy id yet")
        rig.server.refusePush = null
    }

    /** Another device's copy of the displaced version, with files of its own, under the copy id. */
    private fun theirCopy(s: Scene): ItemDoc = s.displaced.copy(
        name = "${s.displaced.name} (conflict 2026-12-01)",
        attachments = listOf(s.rig.peerFile(s.copyId, FILE_PASSPORT), s.rig.peerFile(s.copyId, FILE_RECEIPT)),
    )

    /** The puts this device sent under the copy id after the first [from] puts. */
    private fun putsUnderTheCopyId(s: Scene, from: Int) = s.rig.r.server.pushes.flatten().drop(from).filter { it.itemId == s.copyId }

    private fun sentSoFar(s: Scene) = s.rig.r.server.pushes.flatten().size

    /** Live rows other than the item and the copy id that hold the displaced version's text. */
    private fun copiesElsewhere(s: Scene) = s.rig.liveRows().filter { it.itemId != s.x && it.itemId != s.copyId && runCatching { carriesLosingText(s.rig.open(it)) }.getOrDefault(false) }

    private fun said(s: Scene) = s.rig.engine.notices().filter { it.kind in copyKinds }.map { it.kind }

    private fun assertEveryJobEnded(s: Scene) {
        assertTrue(s.rig.engine.waitingConflictCopies().isEmpty(), "no job is left waiting: ${s.rig.engine.waitingConflictCopies()}")
        assertFalse(s.rig.r.server.itemRows.getValue(s.x).conflict, "the mark is cleared")
    }

    /**
     * PROVES: a flagged job waiting when a save drains the queue is not run by that drain: it runs in the pull's pass,
     * after the store holds the server's rows, so another device's copy of the same version that landed meanwhile ends it
     * with nothing sent under the copy id, no second copy and nothing said.
     */
    @Test
    fun aFlaggedJobWaitingWhenASaveDrains_runsOnlyInThePullsPass() {
        val s = scene()
        val rig = s.rig
        jobWaits(s)
        rig.peerWrites(s.copyId, theirCopy(s))
        val from = sentSoFar(s)
        runBlocking { rig.engine.save(null, BASE_DOC.copy(name = "Wifi", notes = "saved while the copy waits"), rig.shared) }.ok()
        rig.settle(1)
        assertTrue(putsUnderTheCopyId(s, from).isEmpty(), "nothing sent under the copy id: ${putsUnderTheCopyId(s, from).map { it.baseItemRev }}; ${rig.server.trail}")
        assertTrue(copiesElsewhere(s).isEmpty(), "no second copy: ${copiesElsewhere(s).map { it.itemId }}")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEveryJobEnded(s)
    }

    /**
     * PROVES: another device's flagged job already waits when the push side's copy lands and the person edits that copy;
     * when the waiting device then syncs, the edit stays in view and nothing is sent over it under the copy id. (One more
     * copy of the displaced version may show: that is not counted.)
     */
    @Test
    fun aCopyEditedWhileAFlaggedJobWaits_keepsTheEditInView() {
        val s = scene()
        val rig = s.rig
        jobWaits(s)
        val edited = theirCopy(s).copy(notes = "edited after the copy landed")
        rig.peerWrites(s.copyId, edited)
        val from = sentSoFar(s)
        rig.settle(2)
        assertTrue(putsUnderTheCopyId(s, from).isEmpty(), "nothing sent over the edit: ${rig.server.trail}")
        val inView = rig.liveRows().filter { it.itemId != s.x && runCatching { rig.open(it).notes }.getOrNull() == edited.notes }
        assertTrue(inView.isNotEmpty(), "the edit stays in view: ${rig.liveRows().map { it.itemId }}")
        assertEveryJobEnded(s)
    }

    /**
     * PROVES: a waiting flagged job whose row the next pull serves unmarked (another device cleared the mark) still runs
     * in that pull's pass: the displaced version lands, and no job is left waiting after a pull with no fault.
     */
    @Test
    fun aWaitingFlaggedJobWhoseRowIsNoLongerMarked_runsInThePullsPass() {
        val s = scene()
        val rig = s.rig
        jobWaits(s)
        val live = rig.open(rig.r.server.itemRows.getValue(s.x))
        rig.peerWrites(s.x, live, conflict = false)
        rig.settle(1)
        val under = rig.r.server.itemRows[s.copyId]
        assertTrue(under != null && carriesLosingText(rig.open(under)), "the displaced version landed under the copy id: ${rig.server.trail}")
        assertEveryJobEnded(s)
    }
}
