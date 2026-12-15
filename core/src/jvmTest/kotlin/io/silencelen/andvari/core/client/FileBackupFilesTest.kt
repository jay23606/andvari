package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.createCryptoProvider
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The files the streaming writers read and write: [FileBackupSource] reads a backup part by part and hashes it as the
 * in-memory digest does, and [FileBackupScratch] makes a writer's own file under a random name, new, owner-only, never
 * through a link, deleted whenever asked, and swept by its exact name shape only.
 */
class FileBackupFilesTest {
    private val crypto = createCryptoProvider()
    private val dir: File = Files.createTempDirectory("backup-files-test").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun aFileSourceReadsAndHashesAsTheBytesDo() {
        val bytes = ByteArray(3 * 1024 * 1024 + 17) { (it * 31).toByte() }
        val f = File(dir, "b.andvari").also { it.writeBytes(bytes) }
        val s = FileBackupSource(f)
        assertEquals(bytes.size.toLong(), s.size)
        assertContentEquals(bytes.copyOfRange(1_000_000, 1_000_100), s.read(1_000_000, 100))
        assertContentEquals(crypto.sha256(bytes), s.sha256(crypto, s.size))
        assertContentEquals(crypto.sha256(bytes.copyOfRange(0, 2_000_001)), s.sha256(crypto, 2_000_001))
        assertFailsWith<IndexOutOfBoundsException> { s.read(s.size - 1, 2) }
        assertFailsWith<IndexOutOfBoundsException> { s.read(-1, 1) }
    }

    @Test
    fun aFileThatBecameShorterFailsTheRead_andTheOpenSaysTruncated() {
        val made = ArrayList<ByteArray>()
        Backup.build(crypto, "pass", "33333333-3333-4333-8333-333333333333", ByteArray(16), io.silencelen.andvari.core.crypto.KdfParams(ops = 1, memBytes = 8 * 1024 * 1024), BackupPayload(exportedAt = 0), parts = emptyArray()) { made.add(it.copyOf()) }
        val bytes = made.fold(ByteArray(0)) { a, b -> a + b }
        val f = File(dir, "b.andvari").also { it.writeBytes(bytes) }
        val s = FileBackupSource(f)
        f.writeBytes(bytes.copyOfRange(0, bytes.size - 10))
        assertEquals(Backup.ERR_TRUNCATED, assertFailsWith<BackupException> { Backup.open(crypto, "pass", s) }.code)
    }

    @Test
    fun aWritersFileHasARandomName_isNew_andOwnerOnly() {
        val a = FileBackupScratch.create(dir, "andvari-backup-")
        val b = FileBackupScratch.create(dir, "andvari-backup-")
        assertNotEquals(a.file.name, b.file.name)
        assertTrue(Regex("andvari-backup-[0-9a-f]{32}\\.part").matches(a.file.name), a.file.name)
        if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(a.file.toPath(), LinkOption.NOFOLLOW_LINKS)))
        }
        a.write(byteArrayOf(1, 2, 3))
        a.write(byteArrayOf(4))
        val s = a.source()
        assertContentEquals(byteArrayOf(1, 2, 3, 4), s.read(0, 4))
        a.delete()
        b.delete()
        assertFalse(a.file.exists())
        assertFalse(b.file.exists())
        a.delete() // again: never throws
    }

    @Test
    fun aWritersFileIsNeverMadeOverAFileOrALinkThatIsThere() {
        // The name is random, so the clash is made by hand through the same options: CREATE_NEW and no link followed.
        val target = File(dir, "target").also { it.writeBytes(byteArrayOf(9)) }
        val link = File(dir, "andvari-backup-" + "0".repeat(32) + ".part")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        assertFailsWith<FileAlreadyExistsException> {
            Files.newByteChannel(link.toPath(), setOf(java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))
        }
        assertContentEquals(byteArrayOf(9), target.readBytes())
    }

    @Test
    fun theSweepTakesOnlyTheWritersOwnNames_neverALinkNorTheFileBehindIt() {
        val left = FileBackupScratch.create(dir, "andvari-backup-").also { it.write(byteArrayOf(1)); it.source() }
        val leftParts = FileBackupScratch.create(dir, "andvari-backup-parts-").also { it.source() }
        val own = listOf(
            File(dir, "andvari-backup-2026-12-14.andvari"),
            File(dir, "andvari-backup-notes.part"),
            File(dir, "andvari-backup-" + "a".repeat(31) + ".part"),
            File(dir, "andvari-backup-" + "A".repeat(32) + ".part"),
            File(dir, "x-andvari-backup-" + "a".repeat(32) + ".part"),
        ).onEach { it.writeBytes(byteArrayOf(7)) }
        val target = File(dir, "kept").also { it.writeBytes(byteArrayOf(8)) }
        val link = File(dir, "andvari-backup-" + "b".repeat(32) + ".part")
        Files.createSymbolicLink(link.toPath(), target.toPath())

        assertEquals(1, FileBackupScratch.sweep(dir, "andvari-backup-"))
        assertFalse(left.file.exists())
        assertTrue(leftParts.file.exists(), "another prefix is its own sweep's")
        assertEquals(1, FileBackupScratch.sweep(dir, "andvari-backup-parts-"))
        assertFalse(leftParts.file.exists())
        for (f in own) assertTrue(f.exists(), "a person's own file stays: ${f.name}")
        assertTrue(Files.isSymbolicLink(link.toPath()), "a link is not taken")
        assertContentEquals(byteArrayOf(8), target.readBytes(), "nor the file behind it")
    }
}
