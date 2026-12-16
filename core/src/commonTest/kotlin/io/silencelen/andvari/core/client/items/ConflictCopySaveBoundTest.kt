package io.silencelen.andvari.core.client.items

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A save waits for the conflict copy its push made only so long: a copy run that stops without settling, or that is still
 * going when the save's bound passes on the engine's clock, leaves the save answered as saved with the copy said to wait,
 * and a run past the bound goes on and lands the copy by itself.
 */
class ConflictCopySaveBoundTest {
    /**
     * An item this device holds, then a co-writer's version of it with a file of its own, not pulled here: this device's
     * save from the older revision meets it, and its push makes a conflict copy that carries that file.
     */
    private fun conflictReady(rig: ConflictFilesRig): String {
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        assertNotNull(rig.engine.item(x), "this device holds the item before the conflict")
        rig.peerWrites(x, LOSING_DOC.copy(attachments = listOf(rig.peerFile(x, FILE_RECEIPT, ageMs = 0))))
        return x
    }

    private fun copiesOn(rig: ConflictFilesRig, x: String) = rig.liveRows().filter { it.itemId != x }

    private fun said(rig: ConflictFilesRig, kind: String) = rig.engine.notices().filter { it.kind == kind }

    @Test
    fun aCopyRunThatHaltsAfterTheSavesPutLanded_answersSaved_andTheCopyWaits() {
        val rig = ConflictFilesRig()
        val x = conflictReady(rig)
        // The engine halts while the copy's file goes up: the save's own put was answered before.
        rig.r.server.hold = { route -> if (route == "upload") rig.engine.halt() }

        val saved = runBlocking { rig.engine.save(x, WINNING_DOC, rig.shared) }

        val ok = assertIs<ItemResult.Ok<SavedItem>>(saved, "a save whose put landed is not failed by its copy's stopped run")
        assertEquals(Written.APPLIED, ok.value.outcome, "the save is answered as saved")
        assertTrue(carriesWinningText(rig.open(rig.r.server.itemRows.getValue(x))), "the save's own version is on the server")
        assertEquals(listOf(1), said(rig, ItemNotice.CONFLICT_COPY_WAITS).map { it.count }, "the copy is said to wait, once")
        assertTrue(said(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "the copy is not given up")
        assertTrue(copiesOn(rig, x).isEmpty(), "no copy was put after the halt")
    }

    @Test
    fun aCopyRunStillGoingPastTheBound_answersSaved_andTheCopyWaits_thenLandsByItself() {
        val rig = ConflictFilesRig()
        val x = conflictReady(rig)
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
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "the copy's run reached its first upload")
            // The engine's clock passes the save's bound while the copy's file is still going up.
            rig.r.now += 6_000L
            val saved = withTimeoutOrNull(TEST_BOUND_MS) { save.await() }
            assertNotNull(saved, "the save is answered while its copy's run is still going")
            val ok = assertIs<ItemResult.Ok<SavedItem>>(saved)
            assertEquals(Written.APPLIED, ok.value.outcome, "the save is answered as saved")
            assertTrue(carriesWinningText(rig.open(rig.r.server.itemRows.getValue(x))), "the save's own version is on the server")
            assertEquals(listOf(1), said(rig, ItemNotice.CONFLICT_COPY_WAITS).map { it.count }, "the save's answer says the copy waits")
            assertTrue(copiesOn(rig, x).isEmpty(), "the copy had not landed when the save was answered")

            // No sync and no save after this: the run that was still going lands the copy by itself.
            release.complete(Unit)
            var turns = 0
            while (turns < 10_000 && (copiesOn(rig, x).isEmpty() || said(rig, ItemNotice.CONFLICT_COPY_WAITS).isNotEmpty())) {
                turns++
                yield()
            }
            assertEquals(1, copiesOn(rig, x).size, "the run went on and the copy landed, once")
            assertTrue(carriesLosingText(rig.open(copiesOn(rig, x).single())), "the copy holds the co-writer's version")
            assertTrue(said(rig, ItemNotice.CONFLICT_COPY_WAITS).isEmpty(), "once it landed the copy is no longer said to wait")
        }
        rig.settle()
        assertEquals(1, copiesOn(rig, x).size, "later syncs make no second copy")
        assertTrue(said(rig, ItemNotice.CONFLICT_COPY_WAITS).isEmpty(), "nothing more is said of the copy")
        assertTrue(said(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "the copy is not given up")
    }

    private companion object {
        /** How long a test waits for what the engine does at once (a guard against a hang, never a wait the test needs). */
        const val TEST_BOUND_MS = 2_000L
    }
}
