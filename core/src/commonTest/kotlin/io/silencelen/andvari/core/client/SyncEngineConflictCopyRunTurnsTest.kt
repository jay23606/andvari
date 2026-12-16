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
 * How [SyncEngine]'s conflict-copy runs take turns, and the push side's copy over a row already under the copy id.
 *
 * A save answered while its copy run still goes leaves that run going by itself. A second save meanwhile says at once
 * that its own copy waits.
 */
class SyncEngineConflictCopyRunTurnsTest {
    private fun copiesOf(rig: SyncCopyRig, vararg sources: String) =
        rig.server.rows.values.filter { it.vaultId == rig.v && !it.deleted && it.itemId !in sources && rig.carriesLosingText(rig.coWriter.decryptItem(it)) }

    private fun waitsCount(engine: SyncEngine, v: String) =
        engine.conflictCopyNotices().filter { it.kind == ItemNotice.CONFLICT_COPY_WAITS && it.vaultId == v }.sumOf { it.count ?: 0 }

    /** PROVES: a second save while the first save's copy run still goes past the bound says at once that its copy waits too. */
    @Test
    fun aSecondSaveWhileACopyRunStillGoes_saysAtOnceThatItsCopyWaits() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        var at = rig.server.now
        val engine = SyncEngine(rig.server.api(), rig.member, rig.cache, clock = { at })
        val x = rig.coWriter.newItemId()
        val z = rig.coWriter.newItemId()
        rig.write(x, rig.base)
        rig.write(z, rig.base)
        engine.sync()
        rig.write(x, rig.losing.copy(attachments = listOf(rig.file(x, "receipt.png", rig.receiptPlain, rig.server.now))))
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.server.onCall = { _, entry ->
            if (entry == "put:$z:conflict") rig.server.offline.add(SyncCopyServer.THIS_DEVICE)
            if (entry.startsWith("upload:") && !release.isCompleted) {
                atUpload.complete(Unit)
                release.await()
            }
        }
        try {
            val first = async { engine.saveWithUploads(x, rig.winning, emptyList(), rig.v) }
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "rig: the first save's copy run reached its first upload")
            at += 6_000L
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { first.await() }, "rig: the first save is answered while its copy run still goes")
            assertEquals(1, waitsCount(engine, rig.v), "rig: the first copy is said to wait")
            rig.write(z, rig.losing.copy(attachments = listOf(rig.file(z, "passport-scan.pdf", rig.passportPlain, rig.server.now))))
            val second = withTimeoutOrNull(TEST_BOUND_MS) { runCatching { engine.saveWithUploads(z, rig.winning, emptyList(), rig.v) } }
            assertNotNull(second, "the second save is answered")
            assertEquals(2, waitsCount(engine, rig.v), "the second save says at once that its copy waits too: ${engine.conflictCopyNotices()}")
        } finally {
            rig.server.offline.clear()
            release.complete(Unit)
        }
        val landed = withTimeoutOrNull(TEST_BOUND_MS) {
            while (copiesOf(rig, x, z).isEmpty()) delay(LOOK_AGAIN_MS)
            true
        }
        assertNotNull(landed, "the first run went on and landed its copy")
        repeat(2) { runCatching { engine.sync() } }
        assertEquals(2, copiesOf(rig, x, z).size, "both copies landed, once each")
    }

    /**
     * A row under the copy id that this device already holds, then the co-writer's version of the item: this device's
     * save displaces that version, and its copy id names the row already held. With [servedMarked] false, the item loses
     * its conflict mark as soon as this device's put is answered (as after another device cleared it), so no pull copies it.
     */
    private suspend fun overARowHeld(servedMarked: Boolean = true, under: (SyncCopyRig) -> ItemDoc): Pair<SyncCopyRig, String> {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        rig.write(x, rig.base)
        // The row under the copy id, then the co-writer's version: this device's put takes the revision after both.
        val putRev = rig.server.rev + 3
        rig.write(rig.copyIdOf(x, putRev), under(rig))
        rig.engine.sync()
        rig.write(x, rig.losing)
        if (!servedMarked) {
            val server = rig.server
            server.onCall = { _, entry -> if (entry == "put:$x:conflict") server.rows[x]?.let { server.rows[x] = it.copy(conflict = false) } }
        }
        runCatching { rig.engine.saveWithUploads(x, rig.winning, emptyList(), rig.v) }
        rig.settle()
        return rig to x
    }

    /** PROVES: the push side makes its copy over a row already held under the copy id; a value there that differs is kept, and the displaced version is not lost. */
    @Test
    fun aCopyIdAlreadyHeld_withAnotherValue_theDisplacedVersionIsStillCopied_andThatValueKept() = runBlocking<Unit> {
        val (rig, x) = overARowHeld { it.base.copy(name = "Router (conflict 2026-12-01)", notes = "another value") }
        assertEquals(1, copiesOf(rig, x).size, "the displaced version is copied once: ${rig.namesOf(rig.others(x))}")
        assertEquals(1, rig.others(x).count { rig.coWriter.decryptItem(it).notes == "another value" }, "the value that stood under the copy id is kept once")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
    }

    /** PROVES: with the item served unmarked, so that no pull copies it, the push side alone copies the displaced version over the row held, and that row's value is kept. */
    @Test
    fun aCopyIdAlreadyHeld_andTheItemServedUnmarked_thePushSideAloneCopiesTheDisplacedVersion() = runBlocking<Unit> {
        val (rig, x) = overARowHeld(servedMarked = false) { it.base.copy(name = "Router (conflict 2026-12-01)", notes = "another value") }
        assertEquals(false, rig.server.rows[x]?.conflict, "rig: the item is served unmarked")
        assertEquals(1, copiesOf(rig, x).size, "the displaced version is copied once: ${rig.namesOf(rig.others(x))}")
        assertEquals(1, rig.others(x).count { rig.coWriter.decryptItem(it).notes == "another value" }, "the value that stood under the copy id is kept once")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
    }

    /** PROVES: the push side's copy over a row already held that equals it lands with nothing said, the version listed once. */
    @Test
    fun aCopyIdAlreadyHeld_withTheSameValue_landsWithNothingSaid() = runBlocking<Unit> {
        val (rig, x) = overARowHeld { it.losing.copy(name = "Router (conflict 2026-12-01)") }
        assertEquals(1, copiesOf(rig, x).size, "the version is listed once")
        assertTrue(rig.engine.conflictCopyNotices().isEmpty(), "nothing said: ${rig.engine.conflictCopyNotices()}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
    }

    private companion object {
        /** How long a test waits for what the engine does at once (a guard against a hang, never a wait the test needs). */
        const val TEST_BOUND_MS = 2_000L

        /** How often a test looks again. */
        const val LOOK_AGAIN_MS = 5L
    }
}
