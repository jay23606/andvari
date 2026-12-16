package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.items.ItemNotice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two rules of [SyncEngine]'s conflict copies.
 *
 * A copy's own put answered conflict is settled by comparing what it went over with the copy as put: it never makes a copy
 * of the copy. Here the copy has no file, so its put goes through the queue; another device put its own copy of the same
 * displaced version under the copy's id first.
 *
 * A save waits for the copies run inside it, its reconcile pull included, only for its one bound: a copy run the pull
 * starts that is still going past the bound leaves the save answered, and goes on by itself.
 */
class SyncEngineConflictCopyOwnPutAndReconcileTest {
    private class Scene(val rig: SyncCopyRig, val x: String, val copyId: String, val copyPutRev: Long)

    /**
     * An item without files that this device holds, then a co-writer's version of it, not pulled here, and [theirs]: another
     * device's value already under the copy's id. This device saves from the older revision: its put displaces the
     * co-writer's version, and its copy's put goes over [theirs].
     */
    private suspend fun scene(theirs: (SyncCopyRig) -> ItemDoc): Scene {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        rig.write(x, rig.base)
        rig.engine.sync()
        assertNotNull(rig.engine.item(x), "rig: this device holds the item before the conflict")
        rig.write(x, rig.losing)
        // This device's put of the item takes the revision after the other device's copy.
        val putRev = rig.server.rev + 2
        val copyId = rig.copyIdOf(x, putRev)
        rig.write(copyId, theirs(rig))
        runCatching { rig.engine.saveWithUploads(x, rig.winning, emptyList(), rig.v) }
        assertTrue("put:$copyId:conflict" in rig.server.trail, "rig: this device's copy put went over the other value: ${rig.server.trail}")
        // The revision the server stored this device's copy put at.
        val copyPutRev = rig.server.conflicts.first { it.first == copyId }.second
        return Scene(rig, x, copyId, copyPutRev)
    }

    private fun losingRows(s: Scene) = s.rig.server.rows.values.filter { it.vaultId == s.rig.v && !it.deleted && s.rig.carriesLosingText(s.rig.coWriter.decryptItem(it)) }

    private fun said(s: Scene) = s.rig.engine.conflictCopyNotices().map { it.kind }

    private fun twoMarks(name: String?) = name != null && Regex(""" \(conflict [^)]*\) \(conflict [^)]*\)$""").containsMatchIn(name)

    /** PROVES: a copy put that goes over another device's copy of the same version makes no copy of it, and the version is listed once. */
    @Test
    fun aCopyPutOverAnotherCopyOfTheSameVersion_makesNoCopyOfTheCopy() = runBlocking<Unit> {
        val s = scene { rig -> rig.losing.copy(name = "${rig.losing.name} (conflict 2026-12-01)") }
        val rig = s.rig
        assertNull(rig.server.rows[rig.copyIdOf(s.copyId, s.copyPutRev)], "no copy of the copy is put")
        assertEquals(1, losingRows(s).size, "the version is listed once: ${rig.namesOf(losingRows(s))}")
        rig.settle()
        assertEquals(1, losingRows(s).size, "later syncs list the version once")
        assertTrue(rig.namesOf(rig.others(s.x)).none { twoMarks(it) }, "no name carries two marks: ${rig.namesOf(rig.others(s.x))}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "no copy job waits")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
    }

    /** PROVES: a copy put that goes over the person's edit of the other device's copy keeps the edit once, as it is, never a copy of it. */
    @Test
    fun aCopyPutOverThePersonsEditOfACopy_keepsTheEditOnce_asItIs() = runBlocking<Unit> {
        val editedName = "Router (conflict 2026-12-01)"
        val s = scene { rig -> rig.losing.copy(name = editedName, notes = "the person wrote this") }
        val rig = s.rig
        rig.settle()
        val kept = rig.others(s.x).filter { it.itemId != s.copyId }
        assertEquals(1, kept.size, "the edit is kept once: ${rig.namesOf(kept)}")
        assertEquals(rig.copyIdOf(s.copyId, s.copyPutRev), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        val keptDoc = rig.coWriter.decryptItem(kept.single())
        assertEquals(editedName, keptDoc.name, "the kept value keeps its name, with no second mark")
        assertEquals("the person wrote this", keptDoc.notes, "the kept value holds the edit")
        assertTrue(rig.carriesLosingText(rig.coWriter.decryptItem(rig.server.rows.getValue(s.copyId))), "the copy holds this device's copy of the displaced version")
        assertTrue(rig.namesOf(rig.others(s.x)).none { twoMarks(it) }, "no name carries two marks: ${rig.namesOf(rig.others(s.x))}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
    }

    /**
     * PROVES: a queued copy without files, the app restarted before its put is answered, and the answer a conflict over a
     * value that differs from the copy: the displaced value is kept (after a restart the item the copy came from is not
     * known, so one extra copy is allowed), and nothing is lost.
     */
    @Test
    fun aQueuedCopyAnsweredConflictAfterARestart_keepsTheDifferingDisplacedValue_andLosesNothing() = runBlocking<Unit> {
        val editedName = "Router (conflict 2026-12-01)"
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        rig.write(x, rig.base)
        rig.engine.sync()
        assertNotNull(rig.engine.item(x), "rig: this device holds the item before the conflict")
        rig.write(x, rig.losing)
        val putRev = rig.server.rev + 2
        val copyId = rig.copyIdOf(x, putRev)
        rig.write(copyId, rig.losing.copy(name = editedName, notes = "the person wrote this"))
        // The item's put is answered, then the device answers nothing more: the copy's put stays in the queue.
        rig.server.loseAnswerOf = { device, ms ->
            if (ms.any { it.itemId == x }) rig.server.offline += device
            false
        }
        runCatching { rig.engine.saveWithUploads(x, rig.winning, emptyList(), rig.v) }
        assertTrue(rig.server.trail.none { it.startsWith("put:$copyId:") }, "rig: the copy put was not sent before the restart: ${rig.server.trail}")
        assertEquals(1, rig.cache.pending().count { it.itemId == copyId }, "rig: the copy waits in the queue")

        rig.server.loseAnswerOf = null
        rig.restart()
        rig.server.offline.clear()
        rig.settle()

        assertTrue("put:$copyId:conflict" in rig.server.trail, "the copy put went over the other value: ${rig.server.trail}")
        val copyPutRev = rig.server.conflicts.first { it.first == copyId }.second
        val kept = rig.others(x).filter { it.itemId != copyId }
        assertEquals(1, kept.size, "the displaced value is kept once: ${rig.namesOf(kept)}")
        assertEquals(rig.copyIdOf(copyId, copyPutRev), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        assertEquals("the person wrote this", rig.coWriter.decryptItem(kept.single()).notes, "the kept value holds the edit")
        assertTrue(rig.carriesLosingText(rig.coWriter.decryptItem(rig.server.rows.getValue(copyId))), "the copy holds the displaced version of the item")
        assertFalse(rig.carriesLosingText(rig.coWriter.decryptItem(rig.server.rows.getValue(x))), "the item holds this device's save")
        assertTrue(rig.namesOf(rig.others(x)).none { twoMarks(it) }, "no name carries two marks: ${rig.namesOf(rig.others(x))}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
        assertEquals(0, rig.cache.pending().count { it.itemId == copyId }, "nothing waits for the copy")
    }

    /** PROVES: a save whose reconcile pull starts a copy run answers within its one bound, and that run goes on and lands the copy. */
    @Test
    fun aSavesReconcilePullMeetingACopyJob_answersWithinTheBound_andTheJobRunsOn() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        var at = rig.server.now
        val engine = SyncEngine(rig.server.api(), rig.member, rig.cache, clock = { at })
        val x = rig.coWriter.newItemId()
        val y = rig.coWriter.newItemId()
        rig.write(x, rig.base)
        val receipt = rig.file(y, "receipt.png", rig.receiptPlain, rig.server.now)
        rig.write(y, rig.losing.copy(attachments = listOf(receipt)))
        engine.sync()
        // Another device's put over the other item displaced its version with the file, and the server marked that item.
        rig.write(y, rig.winning)
        rig.server.rows[y] = rig.server.rows.getValue(y).copy(conflict = true)
        fun copies() = rig.others(x).filter { it.itemId != y }
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.server.onCall = { _, entry ->
            if (entry.startsWith("upload:") && !release.isCompleted) {
                atUpload.complete(Unit)
                release.await()
            }
        }
        try {
            val save = async { engine.saveWithUploads(x, rig.winning, emptyList(), rig.v) }
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "the reconcile pull's copy run reached its first upload")
            // The engine's clock passes the save's bound while the copy's file is still going up.
            at += 6_000L
            val saved = withTimeoutOrNull(TEST_BOUND_MS) { save.await() }
            assertNotNull(saved, "the save is answered while the copy run its reconcile pull started is still going")
            assertEquals(SaveOutcome.APPLIED, saved, "the save is answered as saved")
            assertTrue(copies().isEmpty(), "the copy had not landed when the save was answered")
        } finally {
            release.complete(Unit)
        }
        val landed = withTimeoutOrNull(TEST_BOUND_MS) {
            while (copies().isEmpty()) delay(LOOK_AGAIN_MS)
            true
        }
        assertNotNull(landed, "the run went on and the copy landed")
        assertEquals(1, copies().size, "the copy landed once")
        assertTrue(rig.carriesLosingText(rig.coWriter.decryptItem(copies().single())), "the copy holds the displaced version")
        repeat(2) { runCatching { engine.sync() } }
        assertEquals(1, copies().size, "later syncs make no second copy")
        assertFalse(rig.marked(y), "a later sync takes the mark off")
        assertTrue(engine.conflictCopyNotices().none { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP }, "the copy is not given up")
    }

    private companion object {
        /** How long a test waits for what the engine does at once (a guard against a hang, never a wait the test needs). */
        const val TEST_BOUND_MS = 2_000L

        /** How often a wait of this test looks again. */
        const val LOOK_AGAIN_MS = 5L
    }
}
