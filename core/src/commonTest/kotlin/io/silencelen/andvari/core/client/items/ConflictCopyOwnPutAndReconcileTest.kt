package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two rules of [ItemEngine]'s conflict copies.
 *
 * A copy's own put answered conflict is settled by comparing what it went over with the copy as put: it never makes a copy
 * of the copy. Here the copy has no file, so its put goes through the queue; another device put its own copy of the same
 * displaced version under the copy's id first.
 *
 * A save waits for the copies run inside it, its reconcile pull included, only for its one bound: a copy run the pull
 * starts that is still going past the bound leaves the save answered, and goes on by itself.
 */
class ConflictCopyOwnPutAndReconcileTest {
    private val copyKinds = listOf(
        ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP, ItemNotice.CONFLICT_COPY_SAVED_OVER,
    )

    private class Scene(val rig: ConflictFilesRig, val x: String, val copyId: String, val copyPutRev: Long)

    /**
     * An item without files that this device holds, then a co-writer's version of it, not pulled here, and [theirs]: another
     * device's value already under the copy's id. This device saves from the older revision: its put displaces the
     * co-writer's version, and its copy's put goes over [theirs].
     */
    private fun scene(theirs: ItemDoc): Scene {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        assertNotNull(rig.engine.item(x), "rig: this device holds the item before the conflict")
        rig.peerWrites(x, LOSING_DOC)
        // This device's put of the item takes the revision after the other device's copy.
        val putRev = rig.r.server.rev + 2
        val copyId = ConflictCopy.id(rig.r.crypto, x, putRev)
        val theirsRev = rig.peerWrites(copyId, theirs).rev
        runBlocking { rig.engine.save(x, WINNING_DOC, rig.shared) }
        assertTrue("put:$copyId:conflict" in rig.server.trail, "rig: this device's copy put went over the other value: ${rig.server.trail}")
        // The revision the server stored this device's copy put at: the first write under the copy's id after the other value.
        val server = rig.r.server
        val copyPutRev = (server.versions[copyId].orEmpty().map { it.rev } + server.itemRows.getValue(copyId).rev).filter { it > theirsRev }.min()
        return Scene(rig, x, copyId, copyPutRev)
    }

    private fun losingRows(s: Scene) = s.rig.liveRows().filter { carriesLosingText(s.rig.open(it)) }

    private fun said(s: Scene) = s.rig.engine.notices().filter { it.kind in copyKinds }.map { it.kind }

    private fun jobsLeft(s: Scene) = s.rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)

    private fun twoMarks(name: String) = Regex(""" \(conflict [^)]*\) \(conflict [^)]*\)$""").containsMatchIn(name)

    /** PROVES: a copy put that goes over another device's copy of the same version makes no copy of it, and the version is listed once. */
    @Test
    fun aCopyPutOverAnotherCopyOfTheSameVersion_makesNoCopyOfTheCopy() {
        val s = scene(LOSING_DOC.copy(name = "${LOSING_DOC.name} (conflict 2026-12-01)"))
        val rig = s.rig
        assertNull(rig.r.server.itemRows[ConflictCopy.id(rig.r.crypto, s.copyId, s.copyPutRev)], "no copy of the copy is put")
        assertEquals(1, losingRows(s).size, "the version is listed once: ${losingRows(s).map { rig.open(it).name }}")
        rig.settle()
        assertEquals(1, losingRows(s).size, "later syncs list the version once")
        assertTrue(rig.liveRows().none { twoMarks(rig.open(it).name) }, "no name carries two marks")
        assertTrue(jobsLeft(s).isEmpty(), "no copy job waits")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
    }

    /** PROVES: a copy put that goes over the person's edit of the other device's copy keeps the edit once, as it is, never a copy of it. */
    @Test
    fun aCopyPutOverThePersonsEditOfACopy_keepsTheEditOnce_asItIs() {
        val edited = LOSING_DOC.copy(name = "${LOSING_DOC.name} (conflict 2026-12-01)", notes = "the person wrote this")
        val s = scene(edited)
        val rig = s.rig
        rig.settle()
        val kept = rig.liveRows().filter { it.itemId != s.x && it.itemId != s.copyId }
        assertEquals(1, kept.size, "the edit is kept once: ${kept.map { rig.open(it).name }}")
        assertEquals(ConflictCopy.id(rig.r.crypto, s.copyId, s.copyPutRev), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        val keptDoc = rig.open(kept.single())
        assertEquals(edited.name, keptDoc.name, "the kept value keeps its name, with no second mark")
        assertEquals(edited.notes, keptDoc.notes, "the kept value holds the edit")
        assertTrue(carriesLosingText(rig.open(rig.r.server.itemRows.getValue(s.copyId))), "the copy holds this device's copy of the displaced version")
        assertTrue(rig.liveRows().none { twoMarks(rig.open(it).name) }, "no name carries two marks")
        assertTrue(jobsLeft(s).isEmpty(), "every job ended")
    }

    /**
     * PROVES: a queued copy without files, the app restarted before its put is answered, and the answer a conflict over a
     * value that differs from the copy: the displaced value is kept (after a restart the item the copy came from is not
     * known, so one extra copy is allowed), and nothing is lost.
     */
    @Test
    fun aQueuedCopyAnsweredConflictAfterARestart_keepsTheDifferingDisplacedValue_andLosesNothing() {
        val edited = LOSING_DOC.copy(name = "${LOSING_DOC.name} (conflict 2026-12-01)", notes = "the person wrote this")
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        rig.peerWrites(x, LOSING_DOC)
        val putRev = rig.r.server.rev + 2
        val copyId = ConflictCopy.id(rig.r.crypto, x, putRev)
        val theirsRev = rig.peerWrites(copyId, edited).rev
        // The item's put is answered conflict, then the device answers nothing more: the copy's put stays in the queue.
        rig.server.offlineAfterConflict = true
        runBlocking { rig.engine.save(x, WINNING_DOC, rig.shared) }
        assertTrue(rig.server.trail.none { it.startsWith("put:$copyId:") }, "rig: the copy put was not sent before the restart: ${rig.server.trail}")
        assertEquals(1, jobsOrQueued(rig, copyId), "rig: the copy waits in the queue")

        rig.restart()
        rig.server.offline = false
        rig.settle()

        assertTrue("put:$copyId:conflict" in rig.server.trail, "the copy put went over the other value: ${rig.server.trail}")
        val server = rig.r.server
        val copyPutRev = (server.versions[copyId].orEmpty().map { it.rev } + server.itemRows.getValue(copyId).rev).filter { it > theirsRev }.min()
        val kept = rig.liveRows().filter { it.itemId != x && it.itemId != copyId }
        assertEquals(1, kept.size, "the displaced value is kept once: ${kept.map { rig.open(it).name }}")
        assertEquals(ConflictCopy.id(rig.r.crypto, copyId, copyPutRev), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        assertEquals(edited.notes, rig.open(kept.single()).notes, "the kept value holds the edit")
        assertTrue(carriesLosingText(rig.open(server.itemRows.getValue(copyId))), "the copy holds the displaced version of the item")
        assertFalse(carriesLosingText(rig.open(server.itemRows.getValue(x))), "the item holds this device's save")
        assertTrue(rig.liveRows().none { twoMarks(rig.open(it).name) }, "no name carries two marks")
        assertTrue(rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX).isEmpty(), "every job ended")
        assertEquals(0, jobsOrQueued(rig, copyId), "nothing waits for the copy")
    }

    /** Queued puts of [copyId] still waiting in the device's queue. */
    private fun jobsOrQueued(rig: ConflictFilesRig, copyId: String): Int = rig.r.cache.pending().count { it.itemId == copyId }

    /** PROVES: a save whose reconcile pull starts a copy run answers within its one bound, and that run goes on and lands the copy. */
    @Test
    fun aSavesReconcilePullMeetingACopyJob_answersWithinTheBound_andTheJobRunsOn() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        val y = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        rig.peerWrites(y, LOSING_DOC.copy(attachments = listOf(rig.peerFile(y, FILE_RECEIPT))))
        runBlocking { rig.engine.sync().ok() }
        // Another device's put over the other item displaced its version with the file, and the server marked that item.
        rig.peerWrites(y, WINNING_DOC, conflict = true)
        fun copies() = rig.liveRows().filter { it.itemId != x && it.itemId != y }
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.r.server.hold = { route ->
            if (route == "upload" && !release.isCompleted) {
                atUpload.complete(Unit)
                release.await()
            }
        }

        runBlocking {
            val save = async { rig.engine.save(x, WINNING_DOC, rig.shared) }
            try {
                assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "the reconcile pull's copy run reached its first upload")
                // The engine's clock passes the save's bound while the copy's file is still going up.
                rig.r.now += 6_000L
                val saved = withTimeoutOrNull(TEST_BOUND_MS) { save.await() }
                assertNotNull(saved, "the save is answered while the copy run its reconcile pull started is still going")
                assertEquals(Written.APPLIED, assertIs<ItemResult.Ok<SavedItem>>(saved).value.outcome, "the save is answered as saved")
                assertTrue(copies().isEmpty(), "the copy had not landed when the save was answered")
            } finally {
                release.complete(Unit)
            }
            var turns = 0
            while (turns < 10_000 && copies().isEmpty()) {
                turns++
                yield()
            }
            assertEquals(1, copies().size, "the run went on and the copy landed, once")
            assertTrue(carriesLosingText(rig.open(copies().single())), "the copy holds the displaced version")
        }
        rig.settle()
        assertEquals(1, copies().size, "later syncs make no second copy")
        assertFalse(rig.r.server.itemRows.getValue(y).conflict, "a later sync takes the mark off")
        assertTrue(rig.engine.notices().none { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP }, "the copy is not given up")
    }

    private companion object {
        /** How long a test waits for what the engine does at once (a guard against a hang, never a wait the test needs). */
        const val TEST_BOUND_MS = 2_000L
    }
}
