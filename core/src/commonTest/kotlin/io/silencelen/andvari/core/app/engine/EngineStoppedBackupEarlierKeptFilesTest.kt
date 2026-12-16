package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two or more saves of one item kept to finish (each new file's upload got no answer) beside a copy stopped at a jump of
 * the server's change counter: the backup file holds the item once, as the later save, with the new files of the earlier
 * saves that it did not take off, as the finish on a copy that is not stopped gives them to it, and the bytes of each.
 * Each case is made twice in the same order: on a copy that then stops and makes its backup file, and on a copy that is
 * not stopped and finishes the saves (its backup file, made after the finish, is what the finish gave).
 */
class EngineStoppedBackupEarlierKeptFilesTest {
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

    /** [save] gets no answer from the server and waits to be sent. */
    private suspend fun Env.waiting(save: suspend () -> Unit) {
        server.down = true
        save()
        server.down = false
    }

    /** [save] is sent and refused by the server, and set aside; the sync after it gets no answer. */
    private suspend fun Env.refused(save: suspend () -> Unit) {
        server.denyPushes = true
        server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        save()
        server.denyPushes = false
        server.override.remove(WireRoute.SYNC)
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
        server.filesAnswer = true
        // Kept saves are finished once after each unlock, after its first pull.
        repeat(3) {
            if ((assertNotNull(app.content).keptSavesWaiting() ?: 0) > 0 || assertNotNull(cache()).pending().isNotEmpty()) {
                lockAndUnlock()
                assertNotNull(app.content).syncQuietly()
            }
        }
        val c = assertNotNull(app.content)
        assertEquals(0, c.keptSavesWaiting(), "finished")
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
        println("RET6|$case|stopped=${inFile.items}|${inFile.sectionNames()}|live=${finished.items}|${finished.sectionNames()}")
        return inFile to finished
    }

    /** Each file section holds the bytes of its name, and every file an item names is a section. */
    private fun Made.sectionsOpen() {
        for ((name, bytes) in sections) assertContentEquals(bytesOf(name), bytes, "$name opens")
        assertEquals(items.flatMap { it.files }.sorted(), sectionNames(), "every file named is a section, once")
        assertEquals(emptyList(), fetchFailed, "nothing named as not fetched")
    }

    // ---- attack 1: two kept saves of one item ----

    @Test fun twoKeptSaves_theLaterWithBothFilesAndTheirBytes() = bounded {
        val (inFile, finished) = twice("two") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            keptSave(id, "Bank kept 2", "two.txt")
        }
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("one.txt", "two.txt")), inFile.one(), "the later, once, with both files")
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    // ---- attack 2: the later save took the earlier save's file off ----

    /** The earlier save's files went up and its change waits in the queue, so its file is on the item the later editor opens. */
    @Test fun theLaterTookTheEarliersFileOff_theFileDoesNotNameIt() = bounded {
        val (inFile, finished) = twice("off") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            server.filesAnswer = true
            server.override[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            lockAndUnlock()
            assertNotNull(app.content).syncQuietly()
            server.filesAnswer = false
            println("RET6|off|queued=${assertNotNull(cache()).pending().size}|kept=${assertNotNull(app.content).keptSavesWaiting()}|files=${fileIds(id).keys}")
            val one = assertNotNull(fileIds(id)["one.txt"], "the earlier save's file is on the item")
            keptSave(id, "Bank kept 2", "two.txt", off = listOf(one))
        }
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("two.txt")), inFile.one(), "the file taken off is not named")
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    // ---- attack 3: against what a finish gives on a copy that is not stopped ----

    @Test fun threeKeptSaves_theLastWithAllThree() = bounded {
        val (inFile, finished) = twice("three") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            keptSave(id, "Bank kept 2", "two.txt")
            lockAndUnlock()
            keptSave(id, "Bank kept 3", "three.txt")
        }
        assertEquals(Held("Bank kept 3", "pw-Bank kept 3", listOf("one.txt", "three.txt", "two.txt")), inFile.one())
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    /** A kept save, an edit of the person that waits to be sent, a second kept save (the edit's row is before it). */
    @Test fun aWaitingEditBetweenTwoKeptSaves_theLaterWithBothFiles() = bounded {
        val (inFile, finished) = twice("waiting") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            waiting { assertEquals(ActionResult.Ok, assertNotNull(app.content).saveLogin(id, login("Bank edit"), null)) }
            waiting { keptSave(id, "Bank kept 2", "two.txt") }
        }
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("one.txt", "two.txt")), inFile.one())
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    /** Another device's change between two kept saves makes the earlier one the older; the second is kept after the pull. */
    @Test fun theEarlierMadeOlderByAnotherDevice_theLaterWithBothFiles() = bounded {
        val (inFile, finished) = twice("other-between") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            anotherDeviceChanged(id)
            keptSave(id, "Bank kept 2", "two.txt")
        }
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("one.txt", "two.txt")), inFile.one())
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    /**
     * Another device's change after both kept saves makes both the older ones: the later goes into the file as before this
     * rule (the item as this device holds it, with the later save's file). What the finish gives is printed beside it.
     */
    @Test fun bothMadeOlderByAnotherDevice_theLaterOlderOneAsBefore() = bounded {
        val (inFile, _) = twice("other-after") { id ->
            keptSave(id, "Bank kept 1", "one.txt")
            lockAndUnlock()
            keptSave(id, "Bank kept 2", "two.txt")
            lockAndUnlock()
            anotherDeviceChanged(id)
        }
        val held = inFile.one()
        assertEquals("Bank", held.name, "the older save's content is not applied")
        assertTrue("two.txt" in held.files, "with the later save's file")
        inFile.sectionsOpen()
    }

    // ---- attack 4: a refused change set aside for the item ----

    /** One kept save, then a change of its item the server refused: the refused change with the kept save's file, as before. */
    @Test fun aKeptSaveThenARefusedChange_theRefusedWithTheFile() = bounded {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.keptSave(id, "Bank kept 1", "one.txt")
        e.lockAndUnlock()
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank refused"), null) }
        e.stop()
        val inFile = e.backup()
        assertEquals(Held("Bank refused", "pw-Bank refused", listOf("one.txt")), inFile.one())
        inFile.sectionsOpen()
    }

    /** A kept save, a refused change, a second kept save after it: the second, with both files. */
    @Test fun aRefusedChangeBetweenTwoKeptSaves_theLaterWithBothFiles() = bounded {
        val e = env()
        e.copyAtRest()
        val id = e.itemId("Bank")
        e.keptSave(id, "Bank kept 1", "one.txt")
        e.lockAndUnlock()
        e.refused { assertNotNull(e.app.content).saveLogin(id, login("Bank refused"), null) }
        e.keptSave(id, "Bank kept 2", "two.txt")
        e.stop()
        val inFile = e.backup()
        println("RET6|refused-between|stopped=${inFile.items}|${inFile.sectionNames()}")
        assertEquals(Held("Bank kept 2", "pw-Bank kept 2", listOf("one.txt", "two.txt")), inFile.one())
        inFile.sectionsOpen()
    }

    // ---- attack 2 of the rule: nothing else changes ----

    @Test fun oneKeptSave_asBefore() = bounded {
        val (inFile, finished) = twice("one") { id -> keptSave(id, "Bank kept", "one.txt") }
        assertEquals(Held("Bank kept", "pw-Bank kept", listOf("one.txt")), inFile.one())
        inFile.sectionsOpen()
        assertEquals(finished.items, inFile.items, "as the finish gives it")
    }

    @Test fun keptSavesOfTwoItems_eachWithItsOwnFileOnly() = bounded {
        val e = env()
        e.copyAtRest()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        e.keptSave(e.itemId("Bank"), "Bank kept", "one.txt")
        e.lockAndUnlock()
        e.keptSave(e.itemId("Shop"), "Shop kept", "two.txt")
        e.stop()
        val inFile = e.backup()
        assertEquals(listOf(Held("Bank kept", "pw-Bank kept", listOf("one.txt")), Held("Shop kept", "pw-Shop kept", listOf("two.txt"))), inFile.items)
        inFile.sectionsOpen()
    }

    // ---- attack 5: a record of the kept saves that cannot be read ----

    /** The kept saves' record, whose reads fail while [failing]; everything else as the rig keeps it. */
    private class FlakyKept(val inner: RestoredStopRig.Records = RestoredStopRig.Records()) : KeptStorage {
        var failing = false
        val asked = ArrayList<String>()
        override fun record(name: String): FillSnapshotStore {
            asked += name
            val r = inner.record(name)
            if (!name.endsWith("-kept-saves")) return r
            return object : FillSnapshotStore {
                override fun write(bytes: ByteArray): Boolean = r.write(bytes)
                override fun read(): ByteArray? = if (failing) throw IllegalStateException("I/O error") else r.read()
                override fun delete() = r.delete()
            }
        }
        override fun blobs(name: String): BlobStore = inner.blobs(name)
    }

    /**
     * A process of the rig with the kept saves' record of [kept]: a first one, or one over [from]'s server, files and
     * stores (a restart: an account opened after its policy was read keeps its records in [kept], not in memory).
     */
    private fun envOver(kept: FlakyKept, from: Env? = null): Env {
        val instance = from?.instance ?: FakeInstance(crypto)
        val server = from?.server ?: RestoredStopRig.Server(instance).also { it.fileMaxBytes = 1_000_000 }
        val files = from?.files ?: RestoredStopRig.Files()
        val state = from?.state ?: MemoryDeviceState()
        val secure = from?.secure ?: MemoryDeviceState()
        val queue = from?.queue ?: InMemorySaveQueue()
        val consent = from?.consent ?: RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, kept, queue))
        val app = EngineAppApi(engine).also { it.start() }
        return Env(instance, server, files, state, secure, kept.inner, queue, consent, app, stop)
    }

    @Test fun twoKeptSavesWhoseRecordCannotBeRead_noneOfThemInTheFile() = bounded {
        val kept = FlakyKept()
        val first = envOver(kept)
        first.copyAtRest()
        first.app.lock()
        val e = envOver(kept, from = first)
        e.unlock()
        val id = e.itemId("Bank")
        e.keptSave(id, "Bank kept 1", "one.txt")
        e.lockAndUnlock()
        e.keptSave(id, "Bank kept 2", "two.txt")
        e.stop()
        kept.failing = true
        assertTrue(kept.asked.any { it.endsWith("-kept-saves") }, "the kept saves are in the record that fails")
        println("RET6|unreadable|waiting=${assertNotNull(e.app.content).keptSavesWaiting()}")
        val inFile = e.backup()
        assertEquals(listOf(Held("Bank", "pw-Bank", emptyList())), inFile.items, "nothing of the kept saves")
        assertEquals(emptyList(), inFile.sections.map { it.first }, "none of their files")
    }
}
