package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.BackupSource
import io.silencelen.andvari.core.client.FileBackupScratch
import io.silencelen.andvari.core.client.FileBackupSource
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.ok
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.client.restore.RestoreOpening
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The streaming backup writer ([VaultContent.backupInto]) over the real item engine and the scripted server, writing into
 * files on disk ([FileBackupScratch]): every attached file goes in whatever their total (no 64 MiB total), the file it
 * hands over opens for a restore read part by part, and a lock or a check that fails deletes every file it made and
 * hands over nothing.
 */
class BackupIntoTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = KdfParams(ops = 1, memBytes = 8 * 1024 * 1024)
    }

    private val dir: File = Files.createTempDirectory("backup-into-test").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    /** The places of the test: files in [dir], each one made kept in [made]; [onWrite] runs before each write. */
    private inner class Places(val onWrite: (BackupScratch, Int) -> Unit = { _, _ -> }, val container: (FileBackupScratch) -> BackupScratch = { it }) : BackupPlaces {
        val made = ArrayList<FileBackupScratch>()
        private var writes = 0

        private fun watched(f: FileBackupScratch): BackupScratch = object : BackupScratch by f {
            override fun write(bytes: ByteArray) {
                onWrite(f, ++writes)
                f.write(bytes)
            }
        }

        override fun parts(): BackupScratch = FileBackupScratch.create(dir, "parts-").also { made.add(it) }.let(::watched)
        override fun container(): BackupScratch = FileBackupScratch.create(dir, "backup-").also { made.add(it) }.let { container(it) }
    }

    /** [bytes] sealed under a key of their own and held by the server under a fresh id: the reference a document holds. */
    private fun stored(r: ItemRig, name: String, bytes: ByteArray): AttachmentRef {
        val key = r.crypto.randomBytes(32)
        val enc = Attachments.encrypt(r.crypto, key, bytes)
        val id = r.id()
        r.server.attachments[id] = enc.header + enc.ciphertext
        return AttachmentRef(id, name, bytes.size.toLong(), Bytes.toB64(key))
    }

    private fun fileOf(seed: Int, size: Int) = ByteArray(size) { ((it * 13) xor seed).toByte() }

    /** A personal vault with one item holding files of [sizes] bytes; the content, and each file's SHA-256 by name. */
    private fun world(vararg sizes: Int): Triple<ItemRig, EngineVaultContent, Map<String, ByteArray>> {
        val r = ItemRig()
        val digests = LinkedHashMap<String, ByteArray>()
        val refs = sizes.mapIndexed { i, size ->
            val bytes = fileOf(i + 1, size)
            digests["file-$i.bin"] = r.crypto.sha256(bytes)
            stored(r, "file-$i.bin", bytes)
        }
        r.serve(r.itemRow(r.id(), r.personal, r.personalKey, r.doc.copy(name = "Scans", attachments = refs), rev = 20))
        runBlocking { r.engine.sync().ok() }
        return Triple(r, EngineVaultContent(r.engine, r.crypto, Host(r)), digests)
    }

    private suspend fun start(c: EngineVaultContent) {
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        c.setExportAttachments(true)
    }

    private fun shaOf(crypto: CryptoProvider, plain: ByteArray): ByteArray = crypto.sha256(plain).also { plain.fill(0) }

    /** Red on the base (no streaming writer; its in-memory writer left out what passed 64 MiB): 66 MiB of files, all in. */
    @Test
    fun filesOver64MiBInAll_areEveryOneInTheBackup_andItOpensForARestoreReadPartByPart() = runBlocking<Unit> {
        val mib = 1024 * 1024
        val (r, c, digests) = world(22 * mib, 22 * mib, 22 * mib, 5)
        start(c)
        val places = Places()
        val made = assertNotNull(c.backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), places), "made: ${c.state.exporting?.error}")
        val file = (made as FileBackupScratch).file
        assertEquals(listOf(file), dir.listFiles()!!.toList(), "only the container is left; the parts file is gone")
        assertTrue(file.length() > 66L * mib)

        val opened = Backup.open(r.crypto, PHRASE, FileBackupSource(file))
        assertEquals(digests.keys.toList(), opened.payload.attachments.map { it.name })
        assertEquals(emptyList(), opened.payload.skipped.attachmentsOverCap, "nothing is left out over a total")
        for (e in opened.payload.attachments) assertContentEquals(digests[e.name], shaOf(r.crypto, opened.readAttachment(e)), e.name)
        assertIs<RestoreOpening.Opened>(BackupRestore.open(r.crypto, PHRASE, FileBackupSource(file)))

        // The done line names no file: every one is in.
        c.exportSaved(file.name, "Documents")
        val done = assertNotNull(c.state.exporting?.done)
        assertTrue(digests.keys.none { it in done }, done)
        made.delete()
    }

    /** A lock (the content closed) after the first file is written: nothing is handed over and every file made is gone. */
    @Test
    fun aLockDuringTheBackup_deletesEveryFileItMade_andHandsNothingOver() = runBlocking<Unit> {
        val (_, c, _) = world(70_000, 70_000, 70_000)
        start(c)
        val places = Places(onWrite = { _, n -> if (n == 1) c.close() })
        assertNull(c.backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), places))
        assertTrue(places.made.isNotEmpty())
        for (f in places.made) assertTrue(!f.file.exists(), "deleted: ${f.file.name}")
        assertEquals(emptyList(), dir.listFiles()!!.toList())
    }

    /** A written file whose check fails (one byte of the last part changed as read back): said so, and every file is gone. */
    @Test
    fun aWrittenFileThatDoesNotCheck_isDeleted_andTheScreenSaysSo() = runBlocking<Unit> {
        val (_, c, _) = world(70_000, 70_000)
        start(c)
        val places = Places(container = { f ->
            object : BackupScratch by f {
                override fun source(): BackupSource {
                    val real = f.source()
                    return object : BackupSource by real {
                        override fun read(offset: Long, length: Int): ByteArray {
                            val b = real.read(offset, length)
                            if (offset + length == real.size) b[length - 1] = (b[length - 1].toInt() xor 1).toByte()
                            return b
                        }
                    }
                }
            }
        })
        assertNull(c.backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), places))
        assertEquals(ExportCopy.VERIFY_FAILED, c.state.exporting?.error)
        assertEquals(2, places.made.size)
        assertEquals(emptyList(), dir.listFiles()!!.toList())
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
    }
}
