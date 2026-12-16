package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the backup file of a copy stopped at a jump of the server's change counter holds of the saves this device keeps
 * to finish (a save with new files whose upload got no answer, or whose change waits in the queue): the save is one more
 * item, and its new files, set aside on this device, are sections of the file without a download. The answered sign-out
 * still deletes them afterwards. Also that such a file holds a change the server denied and that waits, set aside, for a
 * later pull to judge it.
 */
class EngineRestoredStopKeptSavesTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    /** The rig, under a policy that takes files of a few bytes. */
    private fun env(): Env = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }

    /** What a backup file holds: the items' names, the files with their bytes, and the files named as not fetched. */
    private class Made(val names: List<String>, val files: List<Pair<String, ByteArray>>, val fetchFailed: List<String>)

    /** A backup file made on the open copy, with the files tick as [withFiles], then opened again and read. */
    private suspend fun Env.backup(withFiles: Boolean = true): Made {
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        c.setExportAttachments(withFiles)
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        val opened = Backup.open(crypto, passphrase, file.bytes)
        val p = opened.payload
        return Made(p.items.map { it.doc.name }.sorted(), p.attachments.map { it.name to opened.readAttachment(it) }, p.skipped.attachmentFetchFailed)
    }

    /** A new login [name] with the file [file] of [bytes], saved: the file's upload gets no answer, and the save is kept to finish. */
    private suspend fun Env.saveKept(name: String, file: String, bytes: ByteArray) {
        val c = assertNotNull(app.content)
        c.openAttachmentDraft(null)
        // A copy: the content wipes the bytes it is handed.
        assertEquals(ActionResult.Ok, c.addAttachment(file, bytes.copyOf()))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login(name), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
    }

    /** The open vault's items by name, as the item engine holds them. */
    private fun Env.names(): List<String> = assertNotNull(app.vault).items.items().map { it.doc.name }.sorted()

    /**
     * A save with a new file whose upload got no answer, kept to finish beside the copy, which then stops: the backup file
     * holds the save as an item and its file as a section, read from this device. The twin, in the same bed first: before
     * the save, the file holds "Bank" alone and no file.
     */
    @Test fun aStoppedCopysBackupHoldsItsKeptSaveAndItsFile() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val before = e.backup()
        assertEquals(listOf("Bank"), before.names, "twin: before the save, Bank alone")
        assertEquals(emptyList(), before.files.map { it.first }, "twin: no file")

        val bytes = ByteArray(16) { (it * 3).toByte() }
        e.saveKept("Doc", "a.bin", bytes)
        e.jumpNow()
        assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "still kept: a stopped sync finishes nothing")
        val after = e.backup()
        assertEquals(listOf("Bank", "Doc"), after.names, "the kept save is an item of the file")
        assertEquals(listOf("a.bin"), after.files.map { it.first }, "its file is a section of the file")
        assertContentEquals(bytes, after.files.single().second)
        assertEquals(emptyList(), after.fetchFailed, "nothing named as not fetched")
    }

    /**
     * A save whose file went up and whose change waits in the queue (its push got no answer), beside a copy then stopped:
     * its file is in the backup file, read from this device, and not named as not fetched. The twin, in the same bed: the
     * file of a save that landed is the server's alone, and a stopped copy fetches nothing, so it is named as not fetched.
     */
    @Test fun aQueuedKeptSavesFileComesFromTheDevice() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.server.filesAnswer = true
        val c = assertNotNull(e.app.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("landed.bin", ByteArray(8) { 1 }))
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Landed"), null))
        assertEquals(0, c.keptSavesWaiting(), "landed: nothing kept")

        e.server.override[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        val bytes = ByteArray(12) { (40 + it).toByte() }
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("queued.bin", bytes.copyOf()))
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Queued"), null))
        assertEquals(1, assertNotNull(e.cache()).pending().size, "its change waits in the queue")

        e.app.lock()
        e.writeMark()
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "stopped")
        val made = e.backup()
        assertEquals(listOf("Bank", "Landed", "Queued"), made.names)
        assertEquals(listOf("landed.bin"), made.fetchFailed, "twin: the landed save's file is the server's, not fetched")
        assertEquals(listOf("queued.bin"), made.files.map { it.first }, "the queued save's file is in the file")
        assertContentEquals(bytes, made.files.single().second)
    }

    /**
     * The kept save is in the backup file, and the answered sign-out still deletes it with the copy: the next sign-in of the
     * same account does not have it. The twin, in the same bed first: a sign-out not answered ends nothing, and it stays.
     */
    @Test fun theAnsweredSignOutStillDeletesTheKeptSaveAfterItsBackup() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.saveKept("Doc", "a.bin", ByteArray(4) { 9 })
        e.jumpNow()
        assertEquals(listOf("Bank", "Doc"), e.backup().names, "the content is in the file")
        val name = e.cacheName()

        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "twin: a sign-out not answered")
        assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "twin: the kept save stays")

        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertTrue(name in e.files.deleted, "the copy is deleted")
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(listOf("Bank"), e.names(), "the next sign-in does not have it")
        assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "nor is it kept to finish")
    }

    /**
     * A change the server denied, set aside for a later pull to judge (a stopped copy makes no pull), is laid over the
     * items of the backup file of a stopped copy, as a change that waits to be sent is. The
     * sign-out counts both.
     */
    @Test fun aDeniedChangeSetAsideIsInTheBackupOfAStoppedCopy() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val c = assertNotNull(e.app.content)
        e.server.denyPushes = true
        e.server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        c.saveLogin(null, login("Denied"), null)
        e.server.denyPushes = false
        e.server.override.remove(WireRoute.SYNC)
        e.server.down = true
        c.saveLogin(null, login("Waiting"), null)
        e.server.down = false
        e.app.lock()
        val cache = assertNotNull(e.cache())
        assertEquals(1, cache.stagedDenied().size, "the denied change is set aside")
        assertEquals(1, cache.pending().size, "the other waits to be sent")
        e.writeMark()
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "stopped")
        assertEquals(listOf("Bank", "Denied", "Waiting"), e.backup().names, "the waiting change and the denied one are laid over")
        assertEquals(2, assertNotNull(e.app.signOutCheck()).unsentChanges, "the sign-out counts both")
    }
}
