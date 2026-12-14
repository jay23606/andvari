package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The attached files of the deleted accounts' own vaults leave through the server's file sweep: the command removes no
 * file itself; the sweep keeps each for its full grace counted from the deletion (on the server's clock), and removes it
 * after. A file a vault of a person not named still names is never removed, however late the sweep runs.
 *
 * Every file's time on disk and upload are at startMs; the command runs at wipeMs, two days later; so a file whose grace were
 * counted from its upload, or from its time on disk, would go at the first sweep after the deletion.
 */
class WipeFilesSweepTest {

    @Test
    fun theDeletedVaultsFiles_goOnlyThroughTheSweep_afterItsGraceFromTheDeletion() {
        val w = WipeWorld.build()
        val wiped = listOf(w.oneHomeFile, w.oneOwnFile)
        val kept = listOf(w.keepFile, w.oneInKeepFile, w.keepHomeFile, w.threeFile, w.fourFile)
        val bytes = (wiped + kept).associateWith { java.io.File(w.blobs, it).readBytes().toList() }

        val r = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = true)
        assertEquals(0, r.code, r.toString())
        // The command removed no file: each is on disk with its bytes.
        for (f in wiped + kept) assertEquals(bytes.getValue(f), java.io.File(w.blobs, f).readBytes().toList(), "file $f after the command")

        val grace = w.servicesAt(w.wipeMs) { WipeOldAccountsSeam.graceMs(it) }
        assertTrue(grace >= Clock.DAY_MS, "the sweep's grace is at least a day: $grace")

        // A minute before the grace ends: the sweep keeps the deleted vaults' files and every named file, and removes
        // the file that was uploaded at startMs and never named (control: the sweep does run here).
        w.servicesAt(w.wipeMs + grace - 60_000) { WipeOldAccountsSeam.sweep(it) }
        for (f in wiped) assertTrue(w.onDisk(f), "file $f is kept for its grace from the deletion")
        for (f in kept) assertTrue(w.onDisk(f), "file $f is named by a vault that stays")
        assertTrue(!w.onDisk(w.strayFile), "control: the sweep removes a file nothing named after its grace")

        // A minute after it: the deleted vaults' files and their rows are gone; every named file stays.
        w.servicesAt(w.wipeMs + grace + 60_000) { WipeOldAccountsSeam.sweep(it) }
        for (f in wiped) assertTrue(!w.onDisk(f), "file $f is removed by the sweep after its grace")
        w.look { c ->
            for (f in wiped) assertEquals(0L, c.count("SELECT COUNT(*) FROM attachments WHERE attachmentId=?", f), "row of $f")
        }
        for (f in kept) assertEquals(bytes.getValue(f), java.io.File(w.blobs, f).readBytes().toList(), "file $f stays")

        // Days later, still: a file a vault that stays names is never removed.
        w.servicesAt(w.wipeMs + 5 * Clock.DAY_MS) { WipeOldAccountsSeam.sweep(it) }
        for (f in kept) assertTrue(w.onDisk(f), "file $f stays")
        w.look { c ->
            for (f in kept) assertEquals(1L, c.count("SELECT COUNT(*) FROM attachments WHERE attachmentId=?", f), "row of $f")
        }
    }

    /** A listing removes no file and starts no grace: a sweep after the grace still keeps every named file. */
    @Test
    fun aListing_releasesNoFile() {
        val w = WipeWorld.build()
        val r = w.wipe(listOf(w.name(w.oldOne)), act = false)
        assertEquals(0, r.code, r.toString())
        w.servicesAt(w.wipeMs + 3 * Clock.DAY_MS) { WipeOldAccountsSeam.sweep(it) }
        for (f in listOf(w.oneHomeFile, w.oneOwnFile, w.oneInKeepFile, w.keepFile, w.keepHomeFile)) assertTrue(w.onDisk(f), "file $f")
    }
}
