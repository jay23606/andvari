package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.crypto.KeysGoneException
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
 * How [ItemEngine]'s conflict-copy runs take turns, and the push side's copy over a row already under the copy id.
 *
 * A save answered while its copy run still goes leaves that run going by itself. A sync meanwhile skips the copy run
 * instead of waiting for it, and a fault of that run is settled inside it (its job kept) and never surfaces in a later
 * save or sync.
 */
class ConflictCopyRunTurnsTest {
    private fun jobsLeft(rig: ConflictFilesRig) = rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)

    private fun copies(rig: ConflictFilesRig, x: String) = rig.liveRows().filter { it.itemId != x && carriesLosingText(rig.open(it)) }

    /**
     * An item this device holds, then a co-writer's version of it with a file, not pulled here. This device saves from the
     * older revision while the copy's first upload is held: the engine's clock passes the save's bound, so the save is
     * answered with the run still going. [whenReleased] runs in the held upload once the test lets it go.
     */
    private class Held(val rig: ConflictFilesRig, val x: String, val release: CompletableDeferred<Unit>)

    private fun heldPastTheBound(whenReleased: suspend () -> Unit = {}): Held {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        rig.peerWrites(x, LOSING_DOC.copy(attachments = listOf(rig.peerFile(x, FILE_RECEIPT))))
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var once = true
        rig.r.server.hold = { route ->
            if (route == "upload" && once) {
                once = false
                atUpload.complete(Unit)
                release.await()
                whenReleased()
            }
        }
        runBlocking {
            val save = async { rig.engine.save(x, WINNING_DOC, rig.shared) }
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "rig: the save's copy run reached its first upload")
            rig.r.now += 6_000L
            val saved = withTimeoutOrNull(TEST_BOUND_MS) { save.await() }
            assertNotNull(saved, "rig: the save is answered while its copy run still goes")
            assertTrue(copies(rig, x).isEmpty(), "rig: the copy had not landed when the save was answered")
        }
        return Held(rig, x, release)
    }

    private fun landedOnce(rig: ConflictFilesRig, x: String) = runBlocking {
        var turns = 0
        while (turns < 10_000 && copies(rig, x).isEmpty()) {
            turns++
            yield()
        }
        rig.settle()
        assertEquals(1, copies(rig, x).size, "the copy landed, once")
    }

    /** PROVES: a sync while a save's copy run still goes past the bound answers at once, skipping the copy run, and that run goes on. */
    @Test
    fun aSyncWhileASavesCopyRunStillGoes_answersWithoutWaitingForIt() {
        val h = heldPastTheBound()
        try {
            val synced = runBlocking { withTimeoutOrNull(TEST_BOUND_MS) { h.rig.engine.sync() } }
            assertNotNull(synced, "the sync is answered while the copy run still goes")
        } finally {
            h.release.complete(Unit)
        }
        landedOnce(h.rig, h.x)
    }

    /** PROVES: a fault of a run left going past the bound is settled in that run, its job kept; a later save is answered as saved, and the copy lands. */
    @Test
    fun aFaultOfARunLeftGoing_isNeverThrownIntoALaterSave_andItsJobIsKept() {
        val h = heldPastTheBound { throw KeysGoneException() }
        h.release.complete(Unit)
        val later = runBlocking { runCatching { h.rig.engine.save(h.x, WINNING_DOC.copy(notes = "saved again"), h.rig.shared) } }
        assertTrue(later.isSuccess, "the later save does not throw the earlier run's fault: ${later.exceptionOrNull()}")
        assertEquals(Written.APPLIED, assertIs<ItemResult.Ok<SavedItem>>(later.getOrThrow()).value.outcome, "the later save is answered as saved")
        landedOnce(h.rig, h.x)
        assertTrue(jobsLeft(h.rig).isEmpty(), "the kept job ended once its copy landed")
    }

    /**
     * A row under the copy id that this device already holds, then the co-writer's version of the item: this device's
     * save displaces that version, and its copy id names the row already held. With [servedMarked] false, every pull from
     * the save on serves the item without its conflict mark (as after another device cleared it), so no pull copies it.
     */
    private fun overARowHeld(under: ItemDoc, servedMarked: Boolean = true): Pair<ConflictFilesRig, String> {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        // The row under the copy id, then the co-writer's version: this device's put takes the revision after both.
        val putRev = rig.r.server.rev + 3
        rig.peerWrites(ConflictCopy.id(rig.r.crypto, x, putRev), under)
        runBlocking { rig.engine.sync().ok() }
        rig.peerWrites(x, LOSING_DOC)
        if (!servedMarked) {
            val server = rig.r.server
            server.hold = { route -> if (route == "pull") server.itemRows[x]?.let { server.itemRows[x] = it.copy(conflict = false) } }
        }
        runBlocking { rig.engine.save(x, WINNING_DOC, rig.shared) }
        rig.settle()
        return rig to x
    }

    /** PROVES: the push side makes its copy over a row already held under the copy id; a value there that differs is kept, and the displaced version is not lost. */
    @Test
    fun aCopyIdAlreadyHeld_withAnotherValue_theDisplacedVersionIsStillCopied_andThatValueKept() {
        val other = BASE_DOC.copy(name = "${BASE_DOC.name} (conflict 2026-12-01)", notes = "another value")
        val (rig, x) = overARowHeld(other)
        assertEquals(1, copies(rig, x).size, "the displaced version is copied once: ${rig.liveRows().map { rig.open(it).name }}")
        assertEquals(1, rig.liveRows().count { rig.open(it).notes == other.notes }, "the value that stood under the copy id is kept once")
        assertTrue(jobsLeft(rig).isEmpty(), "every job ended")
    }

    /** PROVES: with the item served unmarked, so that no pull copies it, the push side alone copies the displaced version over the row held, and that row's value is kept. */
    @Test
    fun aCopyIdAlreadyHeld_andTheItemServedUnmarked_thePushSideAloneCopiesTheDisplacedVersion() {
        val other = BASE_DOC.copy(name = "${BASE_DOC.name} (conflict 2026-12-01)", notes = "another value")
        val (rig, x) = overARowHeld(other, servedMarked = false)
        assertEquals(false, rig.r.server.itemRows[x]?.conflict, "rig: the item is served unmarked")
        assertEquals(1, copies(rig, x).size, "the displaced version is copied once: ${rig.liveRows().map { rig.open(it).name }}")
        assertEquals(1, rig.liveRows().count { rig.open(it).notes == other.notes }, "the value that stood under the copy id is kept once")
        assertTrue(jobsLeft(rig).isEmpty(), "every job ended")
    }

    /** PROVES: the push side's copy over a row already held that equals it lands with nothing said, the version listed once. */
    @Test
    fun aCopyIdAlreadyHeld_withTheSameValue_landsWithNothingSaid() {
        val same = LOSING_DOC.copy(name = "${LOSING_DOC.name} (conflict 2026-12-01)")
        val (rig, x) = overARowHeld(same)
        assertEquals(1, copies(rig, x).size, "the version is listed once")
        val said = rig.engine.notices().filter { it.kind.startsWith("conflict-copy") }
        assertTrue(said.isEmpty(), "nothing said: $said")
        assertTrue(jobsLeft(rig).isEmpty(), "every job ended")
    }

    private companion object {
        /** How long a test waits for what the engine does at once (a guard against a hang, never a wait the test needs). */
        const val TEST_BOUND_MS = 2_000L
    }
}
