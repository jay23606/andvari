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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A save kept to finish (its new file's upload got no answer) made after a change of the same item that waits, refused or
 * not, is the later one: the backup file of the stopped copy holds its content, once, with its file. A kept save made
 * before a later change of its item that waits is the older one: the file holds the later change with the kept save's file.
 */
class EngineKeptSaveAfterWaitingEditTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    private fun env(): Env = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }

    private fun Env.itemId(name: String): String = assertNotNull(app.content).state.items.single { it.name == name }.itemId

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

    /** A save of [id] as [name] with a new file "note.txt", kept to finish: its file's upload gets no answer. */
    private suspend fun Env.keptSave(id: String, name: String) {
        val c = assertNotNull(app.content)
        val before = c.keptSavesWaiting() ?: 0
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("note.txt", byteArrayOf(1, 2, 3)))
        assertIs<ActionResult.Failed>(c.saveLogin(id, login(name), null))
        assertEquals(before + 1, c.keptSavesWaiting(), "kept to finish")
    }

    /** Locked (the kept save stays, its editor closes) and unlocked again: the kept save still cannot finish. */
    private suspend fun Env.lockAndUnlock() {
        app.lock()
        unlock()
    }

    /** Locked; the refused rows made again in their order, those [refusedAt] says false returned to waiting; stopped. */
    private suspend fun Env.stopWith(vararg refusedAt: Boolean) {
        app.lock()
        if (refusedAt.isNotEmpty()) {
            val cache = assertNotNull(cache())
            val rows = cache.stagedDenied()
            assertEquals(refusedAt.size, rows.size, "one row for each change")
            for (r in rows) cache.dequeue(r.mutationId)
            for (r in rows) cache.enqueue(r)
            for ((i, r) in rows.withIndex()) if (refusedAt[i]) cache.markStagedDenied(r.mutationId)
            assertEquals(refusedAt.count { !it }, cache.pending().size)
        }
        writeMark()
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    /**
     * The backup file with its files: [expect] the item names (sorted), each once, each with the content of its name; the
     * items of [withFile] name "note.txt" and the file holds one "note.txt" for each. The screen's count equals the file,
     * and the question before the end counts every change that the end drops, which is never fewer than the file holds.
     */
    private suspend fun Env.check(case: String, expect: List<String>, withFile: Set<String>) {
        val unsent = assertNotNull(app.signOutCheck()?.unsentChanges, "$case: the question counts")
        val rows = assertNotNull(cache()).queueInOrder().size
        val c = assertNotNull(app.content)
        val kept = assertNotNull(c.keptSavesWaiting())
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        c.setExportAttachments(true)
        val shown = assertNotNull(c.state.exporting).count
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "$case: the backup file is made")
        c.closeExport()
        val p = Backup.open(crypto, passphrase, file.bytes).payload
        val names = p.items.map { it.doc.name }.sorted()
        assertEquals(expect, names, "$case: the file's items")
        assertEquals(p.items.size, p.items.map { it.itemId }.distinct().size, "$case: each item once")
        for (i in p.items) {
            assertEquals("pw-${i.doc.name}", i.doc.login?.password, "$case: ${i.doc.name} has its own content")
            assertEquals(i.doc.name in withFile, i.doc.attachments.any { it.name == "note.txt" }, "$case: ${i.doc.name} names the kept file or not")
        }
        assertEquals(withFile.size, p.attachments.count { it.name == "note.txt" }, "$case: the kept files are in the file, once each")
        assertEquals(names.size, shown, "$case: the screen's count equals the file")
        assertEquals(rows + kept, unsent, "$case: the question counts every change that goes")
        assertTrue(unsent >= names.size, "$case: never fewer than the file holds")
    }

    // ---- a change that waits, then a kept save of the same item: the kept save ----

    @Test fun aWaitingEditThenAKeptSave_theKeptSave() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.waiting { assertNotNull(e.app.content).saveLogin(id, login("Bank latest"), null) }
        e.keptSave(id, "Bank kept")
        e.stopWith()
        e.check("W+K", listOf("Bank kept"), setOf("Bank kept"))
    }

    @Test fun refusedThenWaitingThenAKeptSave_theKeptSave() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank at home"), null) }
        e.waiting { assertNotNull(e.app.content).saveLogin(id, login("Bank latest"), null) }
        e.keptSave(id, "Bank kept")
        e.stopWith()
        e.check("R,W+K", listOf("Bank kept"), setOf("Bank kept"))
    }

    /** Changes "Bank 1".. in that order, all refused, then a kept save; at the stop the rows are refused or waiting as [refusedAt] says. */
    private fun order(case: String, vararg refusedAt: Boolean) = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        for (n in 1..refusedAt.size) e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank $n"), null) }
        e.keptSave(id, "Bank kept")
        e.stopWith(*refusedAt)
        e.check(case, listOf("Bank kept"), setOf("Bank kept"))
    }

    @Test fun waitingRefusedThenAKeptSave_theKeptSave() = order("W,R+K", false, true)

    @Test fun refusedWaitingRefusedThenAKeptSave_theKeptSave() = order("R,W,R+K", true, false, true)

    @Test fun waitingRefusedWaitingThenAKeptSave_theKeptSave() = order("W,R,W+K", false, true, false)

    // ---- the other order: a kept save, then a later change of the same item that waits ----

    /** As before this change: the later change's content, with the kept save's file, once. */
    @Test fun aKeptSaveThenALaterWaitingEdit_theLaterEditWithTheFile() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.keptSave(id, "Bank kept")
        e.lockAndUnlock()
        e.waiting { assertNotNull(e.app.content).saveLogin(id, login("Bank later"), null) }
        e.stopWith()
        e.check("K+W", listOf("Bank later"), setOf("Bank later"))
    }

    /** A kept save, then a later change of the same item that the server refused: that change, with the kept save's file. */
    @Test fun aKeptSaveThenALaterRefusedEdit_theLaterEditWithTheFile() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.keptSave(id, "Bank kept")
        e.lockAndUnlock()
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank later"), null) }
        e.stopWith()
        e.check("K+R", listOf("Bank later"), setOf("Bank later"))
    }

    /**
     * A kept save, then three later changes of its item that wait; at the stop the first and the third are refused: the
     * last change, with the kept save's file, over the refused one that is the item's latest.
     */
    @Test fun aKeptSaveThenRefusedWaitingRefused_theLastWithTheFile() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.keptSave(id, "Bank kept")
        e.lockAndUnlock()
        for (n in 1..3) e.waiting { assertNotNull(e.app.content).saveLogin(id, login("Bank $n"), null) }
        e.app.lock()
        val cache = assertNotNull(e.cache())
        // The rows waiting now (the queue may fold changes of one item into one row): the first and the third refused.
        val rows = cache.pending()
        assertTrue(rows.isNotEmpty(), "the changes wait")
        for ((i, r) in rows.withIndex()) if (i == 0 || i == 2) cache.markStagedDenied(r.mutationId)
        e.writeMark()
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "stopped")
        e.check("K,RWR", listOf("Bank 3"), setOf("Bank 3"))
    }

    // ---- two kept saves of one item ----

    /** A kept save, a lock, a second kept save of the same item: the backup file of the stopped copy holds the second, once. */
    @Test fun twoKeptSavesOfOneItem_theSecond() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.keptSave(id, "Bank kept 1")
        e.lockAndUnlock()
        e.keptSave(id, "Bank kept 2")
        e.stopWith()
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        e.app.answerTheAskForSetup(RestoredStopRig.STRONG)
        c.setExportAttachments(true)
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        val p = Backup.open(crypto, passphrase, file.bytes).payload
        assertEquals(listOf("Bank kept 2"), p.items.map { it.doc.name }, "the second, once")
        assertEquals("pw-Bank kept 2", p.items.single().doc.login?.password)
        assertTrue(p.items.single().doc.attachments.any { it.name == "note.txt" }, "with its file")
    }

    // ---- two items interleaved, each in its own order ----

    @Test fun twoItemsInterleaved_eachAsItsOwnOrderSays() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Shop"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val bank = e.itemId("Bank")
        val shop = e.itemId("Shop")
        // Shop: a kept save first. Bank: a change that waits, then a kept save. Shop: a later change that waits.
        e.keptSave(shop, "Shop kept")
        e.lockAndUnlock()
        e.waiting { assertNotNull(e.app.content).saveLogin(bank, login("Bank latest"), null) }
        e.keptSave(bank, "Bank kept")
        e.lockAndUnlock()
        e.waiting { assertNotNull(e.app.content).saveLogin(shop, login("Shop later"), null) }
        e.stopWith()
        e.check("2 items", listOf("Bank kept", "Shop later"), setOf("Bank kept", "Shop later"))
    }
}
