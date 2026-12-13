package io.silencelen.andvari.backup

import io.silencelen.andvari.core.client.Backup
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `extract` writes decrypted files that only the person can read, from the moment each one exists.
 *
 * Before, `extract` made its output folder with `mkdirs()` and each file with the default permissions: on a usual Linux
 * setup a folder of mode 0755 and files of mode 0644, which every other account on the machine could read (a scanned
 * passport, a key file) until the person deleted them.
 *
 * Now a folder `extract` makes is owner-only (rwx------) and every file is owner-only (rw-------) from the call that
 * creates it, before a byte is written ([ExtractDiskSeam.watchCreations] shows each creation as it happens). An existing
 * folder that others can read or enter is refused before anything is written in it, or made owner-only before the first
 * file is created. An output folder given as a link is refused, and nothing is written through it.
 *
 * The permissions are read as POSIX permissions (the tests run on Linux); a read that fails is a failure, never a skip.
 */
class ExtractOwnerOnlyTest {
    private val crypto = TestBackups.crypto

    private fun perms(p: Path): String? = runCatching {
        PosixFilePermissions.toString(Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS))
    }.getOrNull()

    private fun opened(): Backup.OpenedBackup {
        val sample = TestBackups.buildSample(javaClass.simpleName)
        return Backup.open(crypto, sample.passphrase, sample.file)
    }

    /** One creation as [ExtractDiskSeam.watchCreations] reported it: the path, its permissions and size then, and the folder's permissions then. */
    private class Created(val path: Path, val perms: String?, val size: Long?, val folderPerms: String?)

    private fun watcher(folder: Path, into: MutableList<Created>): (Path) -> Unit = { p ->
        val size = if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) Files.size(p) else null
        into += Created(p.toAbsolutePath().normalize(), perms(p), size, perms(folder))
    }

    /** Every file [written] was reported at its creation: owner-only, empty, in an owner-only folder. */
    private fun assertEachFileOwnerOnlyFromItsCreation(written: List<BackupInspect.ExtractedFile>, created: List<Created>, folder: Path) {
        val byPath = created.associateBy { it.path }
        for (w in written) {
            val at = w.file.toPath().toAbsolutePath().normalize()
            val c = assertNotNull(byPath[at], "the creation of $at was reported (reported: ${created.map { it.path }})")
            assertEquals("rw-------", c.perms, "a file is owner-only from the call that creates it: $at")
            assertEquals(0L, c.size, "the creation is reported before any byte is written: $at")
            assertEquals("rwx------", c.folderPerms, "the folder is owner-only before a file is created in it: $folder")
        }
    }

    // ---- control: green today ----

    /** An owner-only folder of the person's own (as `createTempDirectory` makes it): the round trip works as before. */
    @Test fun control_anOwnerOnlyFolderRoundTrips() {
        val out = createTempDirectory("backup-cli-owner-only").toFile()
        try {
            assertEquals("rwx------", perms(out.toPath()), "rig: a temporary folder is owner-only")
            val written = BackupInspect.extract(opened(), out)
            assertEquals(2, written.size)
            assertContentEquals(TestBackups.attachmentA, written[0].file.readBytes())
            assertContentEquals(TestBackups.attachmentB, written[1].file.readBytes())
        } finally {
            out.deleteRecursively()
        }
    }

    // ---- what the fix must do: red today ----

    /** A folder `extract` makes is owner-only, and so is every file it writes there. */
    @Test fun aNewFolderAndEveryFileAreOwnerOnly() {
        val root = createTempDirectory("backup-cli-new-folder").toFile()
        try {
            val out = File(root, "out")
            val written = BackupInspect.extract(opened(), out)
            assertEquals(2, written.size)
            assertEquals("rwx------", perms(out.toPath()), "the folder extract made")
            for (w in written) assertEquals("rw-------", perms(w.file.toPath()), "a file extract wrote: ${w.file}")
            assertContentEquals(TestBackups.attachmentA, written[0].file.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    /** The folder and every file are owner-only from the call that creates them: there is no moment when others can open one. */
    @Test fun nothingIsReadableByOthersAtAnyMoment() {
        val root = createTempDirectory("backup-cli-no-window").toFile()
        try {
            val out = File(root, "out").toPath().toAbsolutePath().normalize()
            val created = ArrayList<Created>()
            val written = ExtractDiskSeam.watchCreations(watcher(out, created)) { BackupInspect.extract(opened(), out.toFile()) }
            val folder = assertNotNull(created.firstOrNull { it.path == out }, "the creation of the output folder was reported (reported: ${created.map { it.path }})")
            assertEquals("rwx------", folder.perms, "the folder is owner-only from the call that creates it")
            assertEachFileOwnerOnlyFromItsCreation(written, created, out)
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * An output folder given as a link is refused: no file is written through it, even to an owner-only folder of the
     * person's own (a link can be changed by whoever owns the folder it sits in, and the decrypted files would land
     * wherever it points then).
     */
    @Test fun aLinkAsTheOutputFolderIsRefused() {
        val root = createTempDirectory("backup-cli-link").toFile()
        try {
            val target = File(root, "target").toPath()
            Files.createDirectory(target)
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwx------"))
            val link = Files.createSymbolicLink(File(root, "out-link").toPath(), target)
            val result = runCatching { BackupInspect.extract(opened(), link.toFile()) }
            assertEquals(emptyList(), target.toFile().list()!!.toList(), "no file is written through the link")
            assertTrue(result.isFailure, "a link as the output folder is refused")
            assertTrue(Files.isSymbolicLink(link), "the link is left as it was")
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * An existing folder that others can read, enter or write is refused before anything is written in it, or made
     * owner-only before the first file is created there; either way no file is ever readable by others.
     */
    @Test fun anExistingFolderOthersCanOpenIsRefusedOrMadeOwnerOnlyFirst() {
        for (mode in listOf("rwxr-xr-x", "rwxrwxrwx", "rwxr-x---", "rwx-----x")) {
            val root = createTempDirectory("backup-cli-existing").toFile()
            try {
                val out = File(root, "out").toPath().toAbsolutePath().normalize()
                Files.createDirectory(out)
                Files.setPosixFilePermissions(out, PosixFilePermissions.fromString(mode))
                val created = ArrayList<Created>()
                val result = runCatching { ExtractDiskSeam.watchCreations(watcher(out, created)) { BackupInspect.extract(opened(), out.toFile()) } }
                val refused = result.exceptionOrNull()
                if (refused != null) {
                    assertEquals(emptyList(), out.toFile().list()!!.toList(), "mode $mode: a refusal writes nothing")
                    assertTrue((refused.message ?: "").contains(out.toString()), "mode $mode: the refusal names the folder: ${refused.message}")
                } else {
                    val written = result.getOrThrow()
                    assertEquals(2, written.size, "mode $mode")
                    assertEachFileOwnerOnlyFromItsCreation(written, created, out)
                    assertEquals("rwx------", perms(out), "mode $mode: the folder is owner-only")
                    for (w in written) assertEquals("rw-------", perms(w.file.toPath()), "mode $mode: ${w.file}")
                }
            } finally {
                root.deleteRecursively()
            }
        }
    }
}
