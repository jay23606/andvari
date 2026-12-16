package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The backup file of a copy stopped at a jump of the server's change counter holds, for each item, the latest change this
 * device holds of it: the queue's rows, refused and waiting together, in the order they were made, over the server's items,
 * and the saves kept to finish above both. A refused change older than a later change of the same item is not what the
 * person made last, so it is not in the file. The screen's count before the file is made equals what the file holds.
 */
class EngineStoppedBackupLatestChangeTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    private fun env(): Env = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }

    /** The file's item names (sorted) and the count the export screen showed before it was made. */
    private suspend fun Env.backup(): Pair<List<String>, Int> {
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        val shown = assertNotNull(c.state.exporting).count
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        return Backup.open(crypto, passphrase, file.bytes).payload.items.map { it.doc.name }.sorted() to shown
    }

    /** [save] is sent and refused by the server, and set aside; the sync after it gets no answer. */
    private suspend fun Env.refused(save: suspend () -> Unit) {
        server.denyPushes = true
        server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        save()
        server.denyPushes = false
        server.override.remove(WireRoute.SYNC)
    }

    /** [save] gets no answer from the server and waits to be sent. */
    private suspend fun Env.waiting(save: suspend () -> Unit) {
        server.down = true
        save()
        server.down = false
    }

    private fun Env.itemId(name: String): String = assertNotNull(app.content).state.items.single { it.name == name }.itemId

    /** A second item, synced, so that a file whose "Bank" goes still holds something. */
    private suspend fun Env.shopSynced() {
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Shop"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
    }

    /** Locked, the copy stopped by its mark, unlocked again. */
    private suspend fun Env.stop() {
        app.lock()
        writeMark()
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    /**
     * Locked, the queue's rows, all set aside by refusals in the order they were made, are made again in that order, the
     * ones [refusedAt] says false returned to waiting: a queue of waiting and refused rows in an order no single answer of
     * the server makes. Then stopped and unlocked.
     */
    private suspend fun Env.stopWithQueue(vararg refusedAt: Boolean) {
        app.lock()
        val cache = assertNotNull(cache())
        assertTrue(cache.pending().isEmpty(), "every row was set aside by a refusal")
        val rows = cache.stagedDenied()
        assertEquals(refusedAt.size, rows.size, "one row for each change")
        for (r in rows) cache.dequeue(r.mutationId)
        for (r in rows) cache.enqueue(r)
        for ((i, r) in rows.withIndex()) if (refusedAt[i]) cache.markStagedDenied(r.mutationId)
        assertEquals(refusedAt.count { it }, cache.stagedDenied().size)
        assertEquals(refusedAt.count { !it }, cache.pending().size)
        writeMark()
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    // ---- 1. a refused change, then a later change of the same item that waits ----

    @Test fun aRefusedChangeThenALaterWaitingOne_theFileHoldsTheLaterOnce() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank at home"), null) }
        e.waiting { assertNotNull(e.app.content).saveLogin(id, login("Bank latest"), null) }
        e.app.lock()
        val cache = assertNotNull(e.cache())
        assertEquals(1, cache.stagedDenied().size, "the refused change is set aside")
        assertEquals(1, cache.pending().size, "the later change waits")
        e.writeMark()
        e.unlock()
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank latest"), names, "the person's later change, once")
        assertEquals(names.size, shown)
    }

    // ---- 2. a waiting change, then a refused one ----

    @Test fun aWaitingChangeThenALaterRefusedOne_theFileHoldsTheRefusedOnce() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank waiting"), null) }
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank refused"), null) }
        e.stopWithQueue(false, true)
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank refused"), names, "the later change, the refused one, once")
        assertEquals(names.size, shown)
    }

    // ---- 3. three in a row ----

    @Test fun refusedWaitingRefused_theFileHoldsTheLast() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        for (n in listOf("Bank one", "Bank two", "Bank three")) e.refused { assertNotNull(e.app.content).saveLogin(id, login(n), null) }
        e.stopWithQueue(true, false, true)
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank three"), names)
        assertEquals(names.size, shown)
    }

    @Test fun waitingRefusedWaiting_theFileHoldsTheLast() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        for (n in listOf("Bank one", "Bank two", "Bank three")) e.refused { assertNotNull(e.app.content).saveLogin(id, login(n), null) }
        e.stopWithQueue(false, true, false)
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank three"), names)
        assertEquals(names.size, shown)
    }

    // ---- 4. deletions ----

    /** A refused deletion, then a later change of the item that waits: the later change. */
    @Test fun aRefusedDeletionThenALaterWaitingChange_theFileHoldsTheChange() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).deleteItem(id) }
        e.waiting { assertNotNull(e.app.content).saveLogin(id, login("Bank later"), null) }
        e.stop()
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank later"), names)
        assertEquals(names.size, shown)
    }

    /**
     * A refused change, then a deletion of the item that waits: the person deleted it last, so the item is not in the file,
     * as this device no longer shows it (as with any deletion that waits).
     */
    @Test fun aRefusedChangeThenALaterWaitingDeletion_theItemIsNotInTheFile() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.shopSynced()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank at home"), null) }
        e.waiting { assertNotNull(e.app.content).deleteItem(id) }
        e.app.lock()
        val cache = assertNotNull(e.cache())
        assertEquals(1, cache.stagedDenied().size)
        assertEquals(1, cache.pending().size, "the deletion waits")
        e.writeMark()
        e.unlock()
        val (names, shown) = e.backup()
        assertEquals(listOf("Shop"), names, "the deleted item is not in the file")
        assertEquals(names.size, shown)
    }

    /**
     * A waiting change, then a refused deletion: a refused deletion carries no version of its item and changes nothing in
     * the file, so the item is there as the waiting change has it (as this device shows it).
     */
    @Test fun aWaitingChangeThenALaterRefusedDeletion_theFileHoldsTheChange() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank changed"), null) }
        e.refused { assertNotNull(e.app.content).deleteItem(id) }
        e.stopWithQueue(false, true)
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank changed"), names)
        assertEquals(names.size, shown)
    }

    /** A refused change, then a refused deletion: the deletion changes nothing, so the refused change is in the file. */
    @Test fun aRefusedChangeThenALaterRefusedDeletion_theFileHoldsTheChange() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank changed"), null) }
        e.refused { assertNotNull(e.app.content).deleteItem(id) }
        e.stop()
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank changed"), names)
        assertEquals(names.size, shown)
    }

    // ---- 5. what held before ----

    @Test fun oneRefusedChange_once() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank at home"), null) }
        e.stop()
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank at home"), names)
        assertEquals(1, shown)
    }

    @Test fun aRefusedNewItem_isInTheFile() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.refused { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) }
        e.stop()
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank", "Shop"), names)
        assertEquals(2, shown)
    }

    @Test fun aRefusedDeletion_theServersVersionOnce() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).deleteItem(id) }
        e.stop()
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank"), names)
        assertEquals(1, shown)
    }

    @Test fun twoRefusedChangesOfOneItem_theLaterOnce() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank one"), null) }
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank two"), null) }
        e.stop()
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank two"), names)
        assertEquals(1, shown)
    }

    /** A refused change, then a later save of the item kept to finish (its file's upload got no answer): the kept save. */
    @Test fun aRefusedChangeThenAKeptSave_theKeptSave() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank at home"), null) }
        val c = assertNotNull(e.app.content)
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("note.txt", byteArrayOf(1, 2, 3)))
        assertIs<ActionResult.Failed>(c.saveLogin(id, login("Bank kept"), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
        e.stop()
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank kept"), names)
        assertEquals(1, shown)
    }

    // ---- 6. a copy that is not stopped ----

    /** Not stopped (offline only): the file takes no refused change, and holds the waiting ones as before. */
    @Test fun aCopyThatIsNotStopped_takesNoRefusedChange() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank at home"), null) }
        e.waiting { assertNotNull(e.app.content).saveLogin(null, login("Waiting"), null) }
        e.server.down = true
        e.app.lock()
        e.unlock()
        assertFalse(assertNotNull(e.app.vault).items.stoppedAtJump, "not stopped")
        assertEquals(1, assertNotNull(e.cache()).stagedDenied().size, "the refused change is still set aside")
        val (names, shown) = e.backup()
        assertEquals(listOf("Bank", "Waiting"), names)
        assertEquals(2, shown)
    }
}
