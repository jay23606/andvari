package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.items.ItemNotice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sync engine's save waits for the conflict copy its push made only so long: a copy run still going when the save's
 * bound passes on the engine's clock leaves the save answered as saved, with the copy said to wait, and the run goes on
 * by itself. It lands the copy; or, cut off, it leaves the copy waiting, and a later sync lands it.
 */
class SyncEngineConflictCopySaveBoundTest {
    /** The rig's server, account and cache, with an engine of this test's own that reads the clock the test moves ([at]). */
    private class Timed {
        val rig = SyncCopyRig()
        var at = rig.server.now
        val engine = SyncEngine(rig.server.api(), rig.member, rig.cache, clock = { at })

        suspend fun settle() = repeat(2) { runCatching { engine.sync() } }
    }

    /** The item with its file as this device first pulls it; then the co-writer's version lands, with a new file and new text. */
    private suspend fun conflictReady(t: Timed): PlayedSyncConflict {
        val rig = t.rig
        val x = rig.coWriter.newItemId()
        val p = rig.file(x, "passport-scan.pdf", rig.passportPlain, rig.server.now - 2 * 86_400_000L)
        rig.write(x, rig.base.copy(attachments = listOf(p)))
        t.engine.sync()
        assertNotNull(t.engine.item(x), "this device holds the item before the conflict")
        val r = rig.file(x, "receipt.png", rig.receiptPlain, rig.server.now)
        rig.write(x, rig.losing.copy(attachments = listOf(p, r)))
        return PlayedSyncConflict(x, p, r)
    }

    /** This device's save from the older revision: its push meets the co-writer's version and makes the conflict copy. */
    private suspend fun saveFromTheOlderRevision(t: Timed, p: PlayedSyncConflict): SaveOutcome =
        t.engine.saveWithUploads(p.itemId, t.rig.winning.copy(attachments = listOf(p.passport)), emptyList(), t.rig.v)

    private fun said(t: Timed, kind: String) = t.engine.conflictCopyNotices().filter { it.kind == kind }

    /** Whether [done] came true before the test's guard ran out, looked at again every few milliseconds. */
    private suspend fun cameTrue(done: () -> Boolean): Boolean =
        withTimeoutOrNull(TEST_BOUND_MS) {
            while (!done()) delay(LOOK_AGAIN_MS)
            true
        } ?: false

    @Test
    fun aCopyRunStillGoingPastTheBound_answersSaved_andTheCopyWaits_thenLandsByItself() = runBlocking<Unit> {
        val t = Timed()
        val rig = t.rig
        val p = conflictReady(t)
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.server.onCall = { _, entry ->
            if (entry.startsWith("upload:") && !release.isCompleted) {
                atUpload.complete(Unit)
                release.await()
            }
        }
        try {
            val save = async { saveFromTheOlderRevision(t, p) }
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "the copy's run reached its first upload")
            // The engine's clock passes the save's bound while the copy's file is still going up.
            t.at += 6_000L
            val saved = withTimeoutOrNull(TEST_BOUND_MS) { save.await() }
            assertNotNull(saved, "the save is answered while its copy's run is still going")
            assertEquals(SaveOutcome.APPLIED, saved, "the save is answered as saved")
            rig.assertWinnerKept(p, "when the save is answered")
            assertEquals(listOf(1), said(t, ItemNotice.CONFLICT_COPY_WAITS).map { it.count }, "the save's answer says the copy waits")
            assertTrue(rig.others(p.itemId).isEmpty(), "the copy had not landed when the save was answered")
        } finally {
            release.complete(Unit)
        }

        // No sync and no save after this: the run that was still going lands the copy by itself.
        assertTrue(cameTrue { said(t, ItemNotice.CONFLICT_COPY_WAITS).isEmpty() }, "the run went on to its end")
        assertEquals(1, rig.others(p.itemId).size, "the run landed the copy, once")
        assertTrue(rig.carriesLosingText(rig.coWriter.decryptItem(rig.others(p.itemId).single())), "the copy holds the co-writer's version")
        t.settle()
        assertEquals(1, rig.others(p.itemId).size, "later syncs make no second copy")
        assertTrue(said(t, ItemNotice.CONFLICT_COPY_WAITS).isEmpty(), "nothing more is said of the copy")
        assertTrue(said(t, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "the copy is not given up")
    }

    @Test
    fun aCopyRunCutOffPastTheBound_answersSaved_andTheCopyWaits_thenALaterSyncLandsIt() = runBlocking<Unit> {
        val t = Timed()
        val rig = t.rig
        val p = conflictReady(t)
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cutOff = CompletableDeferred<Unit>()
        rig.server.onCall = { _, entry ->
            if (entry.startsWith("upload:") && !release.isCompleted) {
                atUpload.complete(Unit)
                release.await()
            }
            if (entry.startsWith("offline:")) cutOff.complete(Unit)
        }
        try {
            val save = async { saveFromTheOlderRevision(t, p) }
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "the copy's run reached its first upload")
            t.at += 6_000L
            val saved = withTimeoutOrNull(TEST_BOUND_MS) { save.await() }
            assertNotNull(saved, "the save is answered while its copy's run is still going")
            assertEquals(SaveOutcome.APPLIED, saved, "the save is answered as saved")
            // The device loses its connection while the copy's file is going up: the run's next call gets no answer.
            rig.server.offline += SyncCopyServer.THIS_DEVICE
        } finally {
            release.complete(Unit)
        }

        assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { cutOff.await() }, "the run's next call got no answer")
        rig.assertWinnerKept(p, "after the run was cut off")
        assertEquals(listOf(1), said(t, ItemNotice.CONFLICT_COPY_WAITS).map { it.count }, "the copy is said to wait, once")
        assertTrue(said(t, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "the cut does not give the copy up")
        assertTrue(rig.others(p.itemId).isEmpty(), "no copy was put after the cut")

        // Back online: a later sync runs the job the cut run kept, and lands the copy once.
        rig.server.offline.clear()
        var syncs = 0
        while (syncs < MAX_SYNCS && rig.others(p.itemId).isEmpty()) {
            syncs++
            delay(LOOK_AGAIN_MS)
            runCatching { t.engine.sync() }
        }
        assertEquals(1, rig.others(p.itemId).size, "a later sync landed the copy, once")
        assertTrue(rig.carriesLosingText(rig.coWriter.decryptItem(rig.others(p.itemId).single())), "the copy holds the co-writer's version")
        assertTrue(said(t, ItemNotice.CONFLICT_COPY_WAITS).isEmpty(), "once it landed the copy is no longer said to wait")
        assertTrue(said(t, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "the copy is not given up")
    }

    private companion object {
        /** How long a test waits for what the engine does at once (a guard against a hang, never a wait the test needs). */
        const val TEST_BOUND_MS = 2_000L

        /** How often a wait of this test looks again. */
        const val LOOK_AGAIN_MS = 5L

        /** The most syncs a test runs while it waits for a kept copy to land. */
        const val MAX_SYNCS = 20
    }
}
