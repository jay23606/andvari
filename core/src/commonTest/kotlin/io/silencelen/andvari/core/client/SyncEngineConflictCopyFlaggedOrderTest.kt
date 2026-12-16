package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.SyncCopyServer.Companion.THIS_DEVICE
import io.silencelen.andvari.core.client.items.ItemNotice
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * When [SyncEngine] runs the copy of a marked row's displaced version (a flagged job): only from the pull's own pass,
 * after the store holds the server's rows, never from a drain of the queue. A row that lands under the copy id while the
 * job waits is then read from the store before anything is sent, and every waiting flagged job runs or ends in each
 * pull's pass, whether or not its row comes back marked.
 *
 * The scene: this device holds the item with one file; a co-writer's change (new text, a second file) lands and this
 * device never pulls it; then another put, made from the revision before it, wins over it, and the server holds that
 * value marked, keeping the co-writer's change in the item's history as the version it displaced. The first copy put is
 * refused, so the job waits.
 */
class SyncEngineConflictCopyFlaggedOrderTest {
    private val copyKinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP, ItemNotice.CONFLICT_COPY_SAVED_OVER)

    private class Scene(val rig: SyncCopyRig, val x: String, val copyId: String)

    private suspend fun scene(): Scene {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val passport = rig.file(x, "passport-scan.pdf", rig.passportPlain, rig.server.now - 2 * 86_400_000L)
        rig.write(x, rig.base.copy(attachments = listOf(passport)))
        rig.engine.sync()
        val receipt = rig.file(x, "receipt.png", rig.receiptPlain, rig.server.now)
        rig.write(x, rig.losing.copy(attachments = listOf(passport, receipt)))
        val lease = rig.file(x, "lease.pdf", ByteArray(900) { (it * 13 + 1).toByte() }, rig.server.now)
        rig.write(x, rig.winning.copy(attachments = listOf(passport, lease)))
        val marked = rig.server.rows.getValue(x).copy(conflict = true)
        rig.server.rows[x] = marked
        return Scene(rig, x, rig.copyIdOf(x, marked.rev))
    }

    /** The pull's pass makes the flagged job; its put under the copy id is refused, so it waits. Then the server takes puts again. */
    private suspend fun jobWaits(s: Scene) {
        val rig = s.rig
        rig.server.refusePush = { ms -> if (ms.any { it.itemId == s.copyId }) 503 to "unavailable" else null }
        rig.settle(1)
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "rig: the flagged job waits")
        assertTrue(rig.marked(s.x), "rig: the mark stays")
        assertFalse(s.copyId in rig.server.rows, "rig: nothing under the copy id yet")
        rig.server.refusePush = null
    }

    /** Another device's copy of the displaced version, with files of its own, under the copy id. */
    private fun theirCopy(s: Scene): ItemDoc {
        val rig = s.rig
        val now = rig.server.now
        return rig.losing.copy(
            name = "${rig.losing.name} (conflict 2026-12-01)",
            attachments = listOf(rig.file(s.copyId, "passport-scan.pdf", rig.passportPlain, now), rig.file(s.copyId, "receipt.png", rig.receiptPlain, now)),
        )
    }

    /** The puts this device sent under the copy id after the first [from] rows. */
    private fun putsUnderTheCopyId(s: Scene, from: Int) = s.rig.server.pushed.drop(from).filter { it.device == THIS_DEVICE && it.m.itemId == s.copyId }

    /** Live rows other than the item and the copy id that hold the displaced version's text. */
    private fun copiesElsewhere(s: Scene) = s.rig.others(s.x).filter { it.itemId != s.copyId && runCatching { s.rig.carriesLosingText(s.rig.coWriter.decryptItem(it)) }.getOrDefault(false) }

    private fun said(s: Scene) = s.rig.engine.conflictCopyNotices().filter { it.kind in copyKinds }.map { it.kind }

    private fun assertEveryJobEnded(s: Scene) {
        assertEquals(0, s.rig.engine.conflictCopiesWaiting(), "no job is left waiting: ${said(s)}; ${s.rig.server.trail}")
        assertFalse(s.rig.marked(s.x), "the mark is cleared")
    }

    /**
     * PROVES: a flagged job waiting when a save drains the queue is not run by that drain: it runs in the pull's pass,
     * after the store holds the server's rows, so another device's copy of the same version that landed meanwhile ends it
     * with nothing sent under the copy id, no second copy and nothing said.
     */
    @Test
    fun aFlaggedJobWaitingWhenASaveDrains_runsOnlyInThePullsPass() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        jobWaits(s)
        rig.write(s.copyId, theirCopy(s))
        val from = rig.server.pushed.size
        rig.engine.save(null, rig.base.copy(name = "Wifi", notes = "saved while the copy waits"), rig.v)
        rig.settle(1)
        assertTrue(putsUnderTheCopyId(s, from).isEmpty(), "nothing sent under the copy id: ${rig.server.trail}")
        assertTrue(copiesElsewhere(s).isEmpty(), "no second copy: ${rig.namesOf(copiesElsewhere(s))}")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEveryJobEnded(s)
    }

    /**
     * PROVES: another device's flagged job already waits when the push side's copy lands and the person edits that copy;
     * when the waiting device then syncs, the edit stays in view and nothing is sent over it under the copy id. (One more
     * copy of the displaced version may show: that is not counted.)
     */
    @Test
    fun aCopyEditedWhileAFlaggedJobWaits_keepsTheEditInView() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        jobWaits(s)
        val edited = theirCopy(s).copy(notes = "edited after the copy landed")
        rig.write(s.copyId, edited)
        val from = rig.server.pushed.size
        rig.settle(2)
        assertTrue(putsUnderTheCopyId(s, from).isEmpty(), "nothing sent over the edit: ${rig.server.trail}")
        val inView = rig.others(s.x).filter { runCatching { rig.coWriter.decryptItem(it).notes }.getOrNull() == edited.notes }
        assertTrue(inView.isNotEmpty(), "the edit stays in view: ${rig.namesOf(rig.others(s.x))}")
        assertEveryJobEnded(s)
    }

    /**
     * PROVES: a waiting flagged job whose row the next pull serves unmarked (another device cleared the mark) still runs
     * in that pull's pass: the displaced version lands, and no job is left waiting after a pull with no fault.
     */
    @Test
    fun aWaitingFlaggedJobWhoseRowIsNoLongerMarked_runsInThePullsPass() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        jobWaits(s)
        rig.write(s.x, rig.coWriter.decryptItem(rig.server.rows.getValue(s.x)))
        assertFalse(rig.marked(s.x), "rig: another device cleared the mark")
        rig.settle(1)
        val under = rig.server.rows[s.copyId]
        assertTrue(under != null && rig.carriesLosingText(rig.coWriter.decryptItem(under)), "the displaced version landed under the copy id: ${rig.server.trail}")
        assertEveryJobEnded(s)
    }
}
