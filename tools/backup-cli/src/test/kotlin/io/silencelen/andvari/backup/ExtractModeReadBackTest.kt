package io.silencelen.andvari.backup

import io.silencelen.andvari.core.client.Backup
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `extract` on a file system that accepts a change of permissions and keeps the old mode (vfat or exfat mounted with a lax
 * umask): the change of its output folder to owner-only is read back, and when it did not take the extract is refused
 * before any file is written, with the line that says the folder could not be made private. The file system is stood in
 * for by a change that does nothing ([BackupInspect.makeFolderOwnerOnly]), never a real mount.
 */
class ExtractModeReadBackTest {
    private fun opened(): Backup.OpenedBackup {
        val sample = TestBackups.buildSample(javaClass.simpleName)
        return Backup.open(TestBackups.crypto, sample.passphrase, sample.file)
    }

    private fun perms(p: Path): String = PosixFilePermissions.toString(Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS))

    /** Runs [block] while the change of the output folder to owner-only reports success and changes nothing. */
    private fun <T> withFolderModeChangeIgnored(block: () -> T): T {
        val was = BackupInspect.makeFolderOwnerOnly
        BackupInspect.makeFolderOwnerOnly = {}
        try { return block() } finally { BackupInspect.makeFolderOwnerOnly = was }
    }

    private fun line(out: File, mode: String) = BackupInspect.FOLDER_NOT_MADE_OWNER_ONLY.replace("{0}", out.path).replace("{1}", mode)

    /** An existing folder at 0755 whose change to owner-only does not take: refused, and nothing is written in it. */
    @Test fun anExistingFolderWhoseChangeToOwnerOnlyDidNotTakeIsRefused() {
        val root = createTempDirectory("backup-cli-mode-kept").toFile()
        try {
            val out = File(root, "out").apply { mkdirs() }
            Files.setPosixFilePermissions(out.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
            val refused = assertFailsWith<IllegalStateException> { withFolderModeChangeIgnored { BackupInspect.extract(opened(), out) } }
            assertEquals(line(out, "rwxr-xr-x"), refused.message)
            assertEquals(emptyList(), out.list()!!.toList(), "nothing is written in it")
            assertEquals("rwxr-xr-x", perms(out.toPath()))
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * A folder `extract` makes, which the file system keeps at 0755 although it was asked for owner-only (the mode is set to
     * 0755 at once after its creation, as such a mount's mask would), and whose change to owner-only does not take: refused,
     * and nothing is written in it.
     */
    @Test fun aNewFolderWhoseChangeToOwnerOnlyDidNotTakeIsRefused() {
        val root = createTempDirectory("backup-cli-mode-kept-new").toFile()
        val wasOnCreate = BackupInspect.onCreate
        try {
            val out = File(root, "out")
            val dir = out.toPath().toAbsolutePath()
            BackupInspect.onCreate = { p -> if (p == dir) Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x")) }
            val refused = assertFailsWith<IllegalStateException> { withFolderModeChangeIgnored { BackupInspect.extract(opened(), out) } }
            assertEquals(line(out, "rwxr-xr-x"), refused.message)
            assertEquals(emptyList(), out.list()!!.toList(), "nothing is written in it")
        } finally {
            BackupInspect.onCreate = wasOnCreate
            root.deleteRecursively()
        }
    }
}
