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
 * Several saves of one item kept to finish beside a copy stopped at a jump of the server's change counter, where saves of
 * that item were kept and given up before them: each kept save's note of the saves kept before it still names those given
 * up, so the length of that note is not the order in which the saves were made. The backup file lays the earlier saves'
 * files in the order they were made among the saves that still wait, so a file a later save took off stays off, however
 * many saves were given up before. Each case is made twice in the same order: on a copy that then stops and makes its
 * backup file, and on a copy that is not stopped and finishes the saves (its backup file is what the finish gave).
 */
class EngineStoppedBackupEarlierSavesOrderTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    private fun env(): Env = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }

    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(120_000) { body() } }

    private fun Env.itemId(name: String): String = assertNotNull(app.content).state.items.single { it.name == name }.itemId

    private fun bytesOf(file: String): ByteArray = "bytes of $file".encodeToByteArray()

    /** A save of [id] with the new file [file] (and [off] taken off) whose upload gets no answer: it is kept to finish. */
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

    /** A lock and an unlock whose first pull gets no answer: nothing is judged or finished. */
    private suspend fun Env.quietLockAndUnlock() {
        server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        app.lock()
        unlock()
        server.override.remove(WireRoute.SYNC)
    }

    private fun Env.fileIds(id: String): Map<String, String> =
        assertNotNull(app.vault).items.items().single { it.itemId == id }.doc.attachments.associate { it.name to it.id }

    /** The first kept save's files go up and its change goes to the queue, whose push then gets no answer. */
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

    /** The rows that wait are denied by the server, and the pull after gets no answer. */
    private suspend fun Env.rowsDenied() {
        server.denyPushes = true
        server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        assertNotNull(app.content).syncQuietly()
        server.denyPushes = false
        server.override.remove(WireRoute.SYNC)
    }

    private suspend fun Env.stop() {
        app.lock()
        writeMark()
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    private suspend fun Env.finish() {
        server.down = false
        server.override.clear()
        server.during.clear()
        server.denyPushes = false
        server.filesAnswer = true
        repeat(3) {
            if ((assertNotNull(app.content).keptSavesWaiting() ?: 0) > 0 || assertNotNull(cache()).pending().isNotEmpty()) {
                lockAndUnlock()
                assertNotNull(app.content).syncQuietly()
            }
        }
        assertEquals(0, assertNotNull(app.content).keptSavesWaiting(), "finished")
        assertEquals(0, assertNotNull(cache()).pending().size, "nothing waits")
    }

    private data class Held(val name: String, val password: String?, val files: List<String>)

    private class Made(val items: List<Held>, val sections: List<Pair<String, ByteArray>>) {
        fun one(): Held = items.single()
        fun sectionNames() = sections.map { it.first }
    }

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
        return Made(items, p.attachments.map { it.name to opened.readAttachment(it) }.sortedBy { it.first })
    }

    private suspend fun twice(steps: suspend Env.(String) -> Unit): Pair<Made, Made> {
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
        return inFile to finished
    }

    /** Every section opens with its bytes, and every file the item names is a section. */
    private fun Made.sectionsOpen() {
        for ((name, bytes) in sections) assertContentEquals(bytesOf(name), bytes, "$name opens")
        assertTrue(sectionNames().containsAll(items.flatMap { it.files }), "every kept file named is a section")
    }

    /**
     * [givenUpFirst] saves of the item are kept and then given up (each to the queue, denied, judged), so the next save A
     * keeps their ids in its note of the saves before it. A goes to the queue (its file on the item); B takes A's file off
     * and adds its own; A's row is denied and not judged; C is kept, with B's file and its own.
     */
    private suspend fun Env.givenUpBefore(id: String, givenUpFirst: Int) {
        for (i in 1..givenUpFirst) {
            keptSave(id, "Bank kept x$i", "x$i.txt")
            lockAndUnlock()
        }
        keptSave(id, "Bank kept 1", "one.txt")
        for (i in 1..givenUpFirst) {
            firstToTheQueue()
            rowsDenied()
            lockAndUnlock()
        }
        assertEquals(1, assertNotNull(app.content).keptSavesWaiting(), "A alone kept, the others given up")
        firstToTheQueue()
        val one = assertNotNull(fileIds(id)["one.txt"], "A's file is on the item")
        keptSave(id, "Bank kept 2", "two.txt", off = listOf(one))
        rowsDenied()
        quietLockAndUnlock()
        keptSave(id, "Bank kept 3", "three.txt")
    }

    @Test fun twoGivenUpBefore_theFileALaterSaveTookOffStaysOff() = bounded {
        val (inFile, finished) = twice { id -> givenUpBefore(id, 2) }
        assertEquals(Held("Bank kept 3", "pw-Bank kept 3", listOf("three.txt", "two.txt")), finished.one(), "the finish")
        assertEquals("Bank kept 3", inFile.one().name)
        assertTrue("one.txt" !in inFile.one().files, "the file the later save took off is not named")
        assertEquals(finished.items, inFile.items, "as the finish gives it")
        inFile.sectionsOpen()
    }

    @Test fun oneGivenUpBefore_asTheFinishGivesIt() = bounded {
        val (inFile, finished) = twice { id -> givenUpBefore(id, 1) }
        assertEquals("Bank kept 3", inFile.one().name)
        assertTrue("one.txt" !in inFile.one().files, "the file the later save took off is not named")
        assertEquals(finished.items, inFile.items, "as the finish gives it")
        inFile.sectionsOpen()
    }
}
