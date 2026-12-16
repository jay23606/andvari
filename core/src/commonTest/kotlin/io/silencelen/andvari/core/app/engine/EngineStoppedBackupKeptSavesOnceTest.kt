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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Several saves of one item kept to finish beside a copy stopped at a jump of the server's change counter: the backup
 * file holds the item once, as a finish of all of them on a copy that is not stopped gives it, whatever the order of the
 * kept-saves record (a save kept again moves to its end): the later save is the one made later. Where every kept save is
 * the older one, the item as this device holds it with the new file of each. Each case is made twice with the same
 * steps: on a copy that then stops and makes its backup file, and on a copy that is not stopped and finishes the saves.
 * A save whose change the server denied is given up where the finish's pull judges the denial; a stopped copy makes no
 * such pull, so that save still waits there and its files stay in the file.
 */
class EngineStoppedBackupKeptSavesOnceTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    private fun env(): Env = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }

    /** A case that can wait for ever is bounded. */
    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    private fun Env.itemId(name: String): String = assertNotNull(app.content).state.items.single { it.name == name }.itemId

    private fun bytesOf(file: String): ByteArray = "bytes of $file".encodeToByteArray()

    /** A save of [id] as [name] with the new file [file] (taking off [off], ids of files the item has), kept to finish. */
    private suspend fun Env.keptSave(id: String, name: String, file: String, off: List<String> = emptyList()) {
        val c = assertNotNull(app.content)
        val before = c.keptSavesWaiting() ?: 0
        c.openAttachmentDraft(id)
        for (f in off) c.removeAttachment(f)
        assertEquals(ActionResult.Ok, c.addAttachment(file, bytesOf(file)))
        assertIs<ActionResult.Failed>(c.saveLogin(id, login(name), null))
        assertEquals(before + 1, c.keptSavesWaiting(), "kept to finish")
    }

    private suspend fun Env.lockAndUnlock() {
        app.lock()
        unlock()
    }

    /** Another device changed [id] on the server (its revision moved), and this device pulled the change. */
    private suspend fun Env.anotherDeviceChanged(id: String) {
        val at = server.items.indexOfFirst { it.itemId == id }
        assertTrue(at >= 0, "the server holds the item")
        server.rev++
        server.items[at] = server.items[at].copy(rev = server.rev, updatedAt = instance.now)
        assertNotNull(app.content).syncQuietly()
        assertEquals(server.rev, assertNotNull(app.vault).items.items().single { it.itemId == id }.rev, "the change is held")
    }

    /** The ids of the files the item [id] has as this device holds it, by name. */
    private fun Env.fileIds(id: String): Map<String, String> =
        assertNotNull(app.vault).items.items().single { it.itemId == id }.doc.attachments.associate { it.name to it.id }

    /**
     * An unlock finishes the first kept save of the record: its files go up, then the push that hands its change to the
     * queue gets no answer and turns the files off, so the other kept saves' files get no answer and they stay. The save
     * handed to the queue is kept again, at the end of the record, its row waiting.
     */
    private suspend fun Env.firstToTheQueue() {
        server.filesAnswer = true
        server.override[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        server.during[WireRoute.PUSH] = { server.filesAnswer = false }
        lockAndUnlock()
        assertNotNull(app.content).syncQuietly()
        server.filesAnswer = false
        server.during.clear()
        server.override.remove(WireRoute.PUSH)
    }

    /** The waiting rows are pushed and denied while the pull gets no answer: set aside, nothing of them waits. */
    private suspend fun Env.rowsDenied() {
        server.denyPushes = true
        server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        assertNotNull(app.content).syncQuietly()
        server.denyPushes = false
        server.override.remove(WireRoute.SYNC)
    }

    /** Locked, the copy stopped by its mark, unlocked again. */
    private suspend fun Env.stop() {
        app.lock()
        writeMark()
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    /** The copy is not stopped: the server answers again, and the kept saves finish. */
    private suspend fun Env.finish() {
        server.down = false
        server.override.clear()
        server.during.clear()
        server.denyPushes = false
        server.filesAnswer = true
        // Kept saves are finished once after each unlock, after its first pull.
        repeat(3) {
            if ((assertNotNull(app.content).keptSavesWaiting() ?: 0) > 0 || assertNotNull(cache()).pending().isNotEmpty()) {
                lockAndUnlock()
                assertNotNull(app.content).syncQuietly()
            }
        }
        assertEquals(0, assertNotNull(app.content).keptSavesWaiting(), "finished")
        assertEquals(0, assertNotNull(cache()).pending().size, "nothing waits")
    }

    /** An item of a backup file: its name, password and files' names (sorted). */
    private data class Held(val name: String, val password: String?, val files: List<String>)

    /** What a backup file holds: its items by name, and each file section's name with its bytes (sorted by name). */
    private class Made(val items: List<Held>, val sections: List<Pair<String, ByteArray>>, val fetchFailed: List<String>) {
        fun one(): Held = items.single()
        fun sectionNames() = sections.map { it.first }
    }

    /** A backup file made on the open copy with its files, then read back by the product's own reader. */
    private suspend fun Env.backup(): Made {
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        c.setExportAttachments(true)
        val shown = assertNotNull(c.state.exporting).count
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        val opened = Backup.open(crypto, passphrase, file.bytes)
        val p = opened.payload
        assertEquals(p.items.size, p.items.map { it.itemId }.distinct().size, "each item once")
        assertEquals(p.items.size, shown, "the screen's count equals the file")
        val items = p.items.map { Held(it.doc.name, it.doc.login?.password, it.doc.attachments.map { a -> a.name }.sorted()) }.sortedBy { it.name }
        return Made(items, p.attachments.map { it.name to opened.readAttachment(it) }.sortedBy { it.first }, p.skipped.attachmentFetchFailed)
    }

    /** [steps] on a copy that then stops, and on one that then finishes: the two backup files, stopped first. */
    private suspend fun twice(case: String, steps: suspend Env.(String) -> Unit): Pair<Made, Made> {
        val stopped = env()
        stopped.copyAtRest()
        stopped.steps(stopped.itemId("Bank"))
        stopped.stop()
        val inFile = stopped.backup()
        val live = env()
        live.copyAtRest()
        live.steps(live.itemId("Bank"))
        live.finish()
        val finished = live.backup()
        println("RET7|$case|stopped=${inFile.items}|${inFile.sectionNames()}|live=${finished.items}|${finished.sectionNames()}")
        return inFile to finished
    }

    /** Each file section holds the bytes of its name, and every file an item names is a section. */
    private fun Made.sectionsOpen() {
        for ((name, bytes) in sections) assertContentEquals(bytesOf(name), bytes, "$name opens")
        assertEquals(items.flatMap { it.files }.sorted(), sectionNames(), "every file named is a section, once")
        assertEquals(emptyList(), fetchFailed, "nothing named as not fetched")
    }

    /**
     * The stopped copy's item against the finished one, where the finish judged a denied row and gave its save up: the
     * same content, and the same files with [givenUp] besides (the files of the saves given up, which on a stopped copy
     * still wait and so stay in its file).
     */
    private fun assertAsFinishedWith(finished: Made, inFile: Made, givenUp: List<String>) {
        val f = finished.one()
        val s = inFile.one()
        assertEquals(f.name to f.password, s.name to s.password, "the content the finish gives")
        assertEquals((f.files + givenUp).sorted(), s.files, "the finish's files and those of the saves it gave up")
    }

    // ---- attack 1: the earlier save kept again after the later one ----

    /** S1, a lock, S2; S1 to the queue (record [S2, S1]), its row then denied while the pull gets no answer. */
    @Test fun earlierKeptAgainAfterTheLater_theLaterWithBothFiles() = bounded {
        val (inFile, finished) = twice("again") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            keptSave(id, "Bank kept 2", "two.txt")
            firstToTheQueue()
            assertEquals(1, assertNotNull(app.content).keptSavesWaiting(), "S2 kept, S1's row waits")
            assertEquals(1, server.files.size, "only S1's file went up")
            rowsDenied()
        }
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("one.txt", "two.txt")), inFile.one(), "the later, with both files")
        inFile.sectionsOpen()
        assertAsFinishedWith(finished, inFile, listOf("one.txt"))
    }

    // ---- attack 2: both saves the older ones ----

    @Test fun bothTheOlderOnes_theCurrentItemWithBothFiles() = bounded {
        val (inFile, finished) = twice("both-older") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            keptSave(id, "Bank kept 2", "two.txt")
            lockAndUnlock()
            anotherDeviceChanged(id)
        }
        val held = inFile.one()
        assertEquals("Bank", held.name, "the item as this device holds it")
        assertEquals(listOf("one.txt", "two.txt"), held.files, "with the new file of each")
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    // ---- attack 3: three kept saves, the record in another order, one of them the older one ----

    /** S1 (made the older by another device's change), S2, S3; S1 to the queue last (record [S2, S3, S1]), its row denied. */
    @Test fun threeKeptSaves_theFirstKeptAgainLast_theLastWithAll() = bounded {
        val (inFile, finished) = twice("three-first") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            anotherDeviceChanged(id)
            keptSave(id, "Bank kept 2", "two.txt")
            lockAndUnlock()
            keptSave(id, "Bank kept 3", "three.txt")
            firstToTheQueue()
            assertEquals(2, assertNotNull(app.content).keptSavesWaiting(), "S2 and S3 kept, S1's row waits")
            rowsDenied()
        }
        assertEquals(Held("Bank kept 3", "pw-Bank kept 3", listOf("one.txt", "three.txt", "two.txt")), inFile.one())
        inFile.sectionsOpen()
        assertAsFinishedWith(finished, inFile, listOf("one.txt"))
    }

    /**
     * S1 (made the older by another device's change), S2: S1 to the queue and denied, and given up when an unlock's pull
     * judges the denial; S3 kept, then S2 to the queue and denied (record [S3, S2]): the middle one is kept again last.
     */
    @Test fun threeKeptSaves_theMiddleKeptAgainLast_theLastWithAll() = bounded {
        val (inFile, finished) = twice("three-middle") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            anotherDeviceChanged(id)
            keptSave(id, "Bank kept 2", "two.txt")
            firstToTheQueue()
            rowsDenied()
            lockAndUnlock()
            keptSave(id, "Bank kept 3", "three.txt")
            firstToTheQueue()
            rowsDenied()
            assertEquals(2, server.files.size, "S1's and S2's files went up")
            assertEquals(0, assertNotNull(cache()).pending().size, "nothing waits")
            assertEquals(2, assertNotNull(app.content).keptSavesWaiting(), "S2 and S3 kept, S1 given up")
        }
        assertEquals(Held("Bank kept 3", "pw-Bank kept 3", listOf("three.txt", "two.txt")), inFile.one())
        inFile.sectionsOpen()
        assertAsFinishedWith(finished, inFile, listOf("two.txt"))
    }

    // ---- attack 4: the later save took the earlier save's file off ----

    /** S1 to the queue (its file on the item), S2 takes one.txt off (record [S1, S2]), S1's row denied. */
    @Test fun theLaterTookTheEarliersFileOff_recordInTheOrderMade() = bounded {
        val (inFile, finished) = twice("off-made") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            firstToTheQueue()
            val one = assertNotNull(fileIds(id)["one.txt"], "the earlier save's file is on the item")
            keptSave(id, "Bank kept 2", "two.txt", off = listOf(one))
            rowsDenied()
        }
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("two.txt")), inFile.one(), "the file taken off is not named")
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    /** S1 to the queue, S2 takes one.txt off; an unlock hands S1's files up again (S1 kept again after S2), its row denied. */
    @Test fun theLaterTookTheEarliersFileOff_theEarlierKeptAgainAfter() = bounded {
        val (inFile, finished) = twice("off-again") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            firstToTheQueue()
            val one = assertNotNull(fileIds(id)["one.txt"], "the earlier save's file is on the item")
            keptSave(id, "Bank kept 2", "two.txt", off = listOf(one))
            firstToTheQueue()
            rowsDenied()
        }
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("two.txt")), inFile.one(), "the file taken off is not named")
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    // ---- attack 5: the earlier save's row waits, the later is not finished ----

    @Test fun theEarliersRowWaits_theLaterWithBothFiles() = bounded {
        val (inFile, finished) = twice("row-waits") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            keptSave(id, "Bank kept 2", "two.txt")
            firstToTheQueue()
            assertEquals(1, assertNotNull(cache()).pending().size, "S1's row waits")
        }
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("one.txt", "two.txt")), inFile.one())
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }
}
