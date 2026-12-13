package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.CliDiskRig.listing
import io.silencelen.andvari.cli.CliDiskRig.perms
import io.silencelen.andvari.cli.CliDiskRig.runAt
import io.silencelen.andvari.cli.CliDiskRig.setPerms
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The tool's home is the person's own, or the tool stops before it writes anything there.
 *
 * Before, the tool made the home with `mkdirs()` and then tried to make it owner-only, and a failure of that was
 * dropped. Nothing checked who owns the home, whether others can write it, or whether it is a link. A home in a shared
 * place that another user made first (`--home /tmp/andvari-cli`, mode 0777) was used as it was: its owner could plant a
 * server's pin, delete the saved tokens, swap a file between its write and its rename, or hold the lock.
 *
 * Now a home that belongs to another user, that others can write, or that is a link to such a folder is refused before
 * anything is written in it; a failed change of the home's permissions stops the command with a message that names
 * the home; and every folder the tool makes on the way to the home is owner-only.
 *
 * A test cannot make a folder that another user owns: [CliDiskSeam.withHomeOwner] shows the tool one. Every run here
 * uses `whoami`, which reads only the home and dials no server ([CliDiskRig.NO_SERVER]).
 */
class HomeOwnerOnlyTest {
    private val tmp: File = Files.createTempDirectory("andvari-cli-home").toFile()

    /** A folder of the person's own under [tmp], with [mode]. */
    private fun folder(name: String, mode: String): File = File(tmp, name).also { f ->
        Files.createDirectory(f.toPath())
        setPerms(f, mode)
    }

    /** The owner lookup that answers someone else for each of [theirs] and the real owner for every other path. */
    private fun someoneElseOwns(vararg theirs: File): (Path) -> String = { p ->
        if (CliDiskRig.samePlace(p, *theirs)) SOMEONE_ELSE else CliDiskRig.ownerName(p)
    }

    /**
     * The run stopped on [home] before it wrote anything: not done, nothing on standard output, a message that names the
     * home ([named] is the path the person gave, or the folder it leads to), and the folder [watched] exactly as it was.
     */
    private fun assertRefused(run: CliRun, named: List<File>, watched: File, before: Set<String>, why: String) {
        assertNotEquals(0, run.code, "$why: the tool went on with this home. Standard error: ${run.err}")
        assertEquals("", run.out, "$why: a refused home prints nothing on standard output")
        assertTrue(named.any { run.err.contains(it.path) }, "$why: the message names the home (${named.map { it.path }}): ${run.err}")
        assertEquals(before, listing(watched), "$why: nothing is written in the home before it is refused")
    }

    // ---- controls: green today ----

    /** A home that does not exist yet is made owner-only, and the command goes on. */
    @Test fun control_aNewHomeIsMadeOwnerOnly() {
        val home = File(tmp, "fresh")
        runAt(home, "whoami").exits(0)
        assertEquals("rwx------", perms(home))
    }

    /** An existing owner-only home of the person's own is used as it is. */
    @Test fun control_anOwnerOnlyHomeOfThePersonIsUsed() {
        val home = folder("mine", "rwx------")
        runAt(home, "whoami").exits(0)
        assertEquals("rwx------", perms(home))
    }

    /** A home of the person's own that others can read but not write is made owner-only, and the command goes on. */
    @Test fun control_aReadableHomeOfThePersonIsMadeOwnerOnly() {
        val home = folder("readable", "rwxr-xr-x")
        runAt(home, "whoami").exits(0)
        assertEquals("rwx------", perms(home))
    }

    /** The owner seam passing the real owner through changes nothing: the person's own home is used. */
    @Test fun control_theRealOwnerThroughTheSeamIsAccepted() {
        val home = folder("mine-through-seam", "rwx------")
        CliDiskSeam.withHomeOwner(CliDiskRig::ownerName) { runAt(home, "whoami") }.exits(0)
    }

    // ---- what the fix must do: red today ----

    /** A home another user owns is refused before anything is written, even when it is owner-only. */
    @Test fun aHomeOfAnotherUserIsRefusedBeforeAnythingIsWritten() {
        val home = folder("theirs", "rwx------")
        val before = listing(home)
        val run = CliDiskSeam.withHomeOwner(someoneElseOwns(home)) { runAt(home, "whoami") }
        assertRefused(run, listOf(home), home, before, "a home owned by another user")
    }

    /** A home others can write (the group, everyone, or both) is refused before anything is written. */
    @Test fun aHomeOthersCanWriteIsRefusedBeforeAnythingIsWritten() {
        for (mode in listOf("rwxrwxrwx", "rwxrwx---", "rwx---rwx", "rwx-w----", "rwx----w-")) {
            val home = folder("writable-${mode.replace('-', 'n')}", mode)
            val before = listing(home)
            val run = runAt(home, "whoami")
            assertRefused(run, listOf(home), home, before, "a home with mode $mode")
        }
    }

    /** A home given as a link to a folder everyone can write is refused before anything is written in that folder. */
    @Test fun aLinkToAFolderOthersCanWriteIsRefused() {
        val target = folder("open-target", "rwxrwxrwx")
        val link = File(tmp, "home-link").toPath().let { Files.createSymbolicLink(it, target.toPath()).toFile() }
        val before = listing(target)
        val run = runAt(link, "whoami")
        assertRefused(run, listOf(link, target), target, before, "a link to a folder everyone can write")
        assertTrue(Files.isSymbolicLink(link.toPath()), "the link is left as it was")
    }

    /** A home given as a link to a folder another user owns is refused before anything is written in that folder. */
    @Test fun aLinkToAFolderOfAnotherUserIsRefused() {
        val target = folder("their-target", "rwx------")
        val link = File(tmp, "their-link").toPath().let { Files.createSymbolicLink(it, target.toPath()).toFile() }
        val before = listing(target)
        val run = CliDiskSeam.withHomeOwner(someoneElseOwns(target)) { runAt(link, "whoami") }
        assertRefused(run, listOf(link, target), target, before, "a link to a folder owned by another user")
    }

    /**
     * A home that must be made owner-only (here: the person's own, readable by the group), where that change fails,
     * stops the command with a message that names the home, and nothing is written in it. Before, the failure was dropped
     * and the command went on in a home others could read.
     */
    @Test fun aFailedChangeOfTheHomesPermissionsStopsTheCommand() {
        val home = folder("cannot-tighten", "rwxr-x---")
        val before = listing(home)
        val run = CliDiskSeam.withHomePermissionsRefused { runAt(home, "whoami") }
        assertRefused(run, listOf(home), home, before, "a home whose permissions could not be changed")
    }

    /** Every folder the tool makes on the way to a new home is owner-only, not only the home itself. */
    @Test fun foldersMadeOnTheWayToTheHomeAreOwnerOnly() {
        val first = File(tmp, "made-first")
        val second = File(first, "made-second")
        val home = File(second, "home")
        runAt(home, "whoami").exits(0)
        for (f in listOf(first, second, home)) assertEquals("rwx------", perms(f), "a folder the tool made: ${f.path}")
    }

    companion object {
        /** The user name the owner seam answers for a folder that is not the person's own. */
        const val SOMEONE_ELSE = "someone-else"
    }
}
