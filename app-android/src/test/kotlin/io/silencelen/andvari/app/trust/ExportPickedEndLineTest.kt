package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ExportKind
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How an export into the picked document ended, and the dialog's line for it: a document that already holds something
 * is refused and kept; a write that did not finish in a new document says whether the document was removed, is known
 * to be left empty, may not have been removed, or could not be emptied at all (the CSV's line naming what it may hold);
 * where nothing was written the content's own line stays.
 */
class ExportPickedEndLineTest {
    /**
     * The picked document over the fake store. [removalRefused]: the provider will not remove it, and it is known to be
     * still there. [removalUntold]: the provider does not say it removed it, and whether it is still there cannot be
     * told. [emptyingRefused]: after the first open for writing, opening it to empty it fails.
     */
    private class Doc(
        val docs: FakeDocuments,
        val uri: String,
        val removalRefused: Boolean = false,
        val removalUntold: Boolean = false,
        val emptyingRefused: Boolean = false,
    ) : PickedDocument {
        private var writeOpens = 0

        override fun holdsBytes(): Boolean? = docs.size(uri)?.let { it > 0 }
        override fun openForWriting(mode: String): OutputStream? {
            writeOpens++
            if (emptyingRefused && writeOpens > 1) throw IOException("refused")
            return docs.openOutputStream(uri, mode)
        }
        override fun openForReading(): InputStream? = docs.openInputStream(uri)
        override fun name(): String? = null
        override fun removeIfStillEmpty(): Boolean =
            !removalRefused && !removalUntold && docs.size(uri) == 0L && docs.deleteDocument(uri)
        override fun stillThere(): Boolean? = if (removalUntold) null else super.stillThere()
    }

    private fun exportTo(kind: ExportKind, doc: (FakeDocuments) -> Doc, arm: (FakeDocuments, String) -> Unit = { _, _ -> }): Triple<ExportEnd, Doc, PickedFileRig.Opened> {
        val o = PickedFileRig.opened(kind)
        val d = doc(FakeDocuments(mutableListOf()))
        arm(d.docs, d.uri)
        val end = runBlocking { exportToPicked(o.content, kind, false, true, PickedFileRig.strong(), PickedFileRig.strong(), d) }
        return Triple(end, d, o)
    }

    private val failMidWrite: (FakeDocuments, String) -> Unit = { docs, uri -> docs.failNextWriteTo(uri, afterBytes = 5) }

    @Test
    fun aPickedFileThatHoldsSomethingIsRefusedWithItsOwnLineAndKept() {
        for (kind in ExportKind.values()) {
            val earlier = PickedFileRig.earlier()
            val (end, d, o) = exportTo(kind, { Doc(it, it.existing(earlier)) })
            assertEquals(ExportEnd.PICKED_NOT_EMPTY, end, "$kind")
            assertEquals(Placeholder.EXPORT_PICKED_NOT_EMPTY, exportEndLine(end, kind))
            assertContentEquals(earlier, d.docs.bytesOf(d.uri), "$kind: kept as it was")
            assertTrue(d.docs.writeOpensOf(d.uri).isEmpty(), "$kind: never opened for writing")
            assertNotNull(o.view?.error, "$kind: the screen says nothing was saved")
            assertNull(o.view?.done)
        }
    }

    @Test
    fun aWriteThatDidNotFinishInANewFileSaysItWasRemoved() {
        val (end, d, _) = exportTo(ExportKind.CSV, { Doc(it, it.pickedNew()) }, failMidWrite)
        assertEquals(ExportEnd.FAILED_REMOVED, end)
        assertNull(d.docs.bytesOf(d.uri), "removed")
        assertTrue(d.docs.removalsOf(d.uri).single().wasEmpty, "emptied before it was removed")
        assertEquals(Placeholder.EXPORT_NEW_FILE_FAILED_REMOVED, exportEndLine(end, ExportKind.CSV))
    }

    @Test
    fun aNewFileThatReadsBackDifferentAndIsKnownStillThereIsLeftEmptyAndSaysSo() {
        val (end, d, _) = exportTo(ExportKind.CSV, { Doc(it, it.pickedNew(), removalRefused = true) }) { docs, uri -> docs.corruptNextWriteTo(uri) }
        assertEquals(ExportEnd.FAILED_LEFT_EMPTY, end)
        assertEquals(0, assertNotNull(d.docs.bytesOf(d.uri), "kept").size, "left empty")
        assertEquals(Placeholder.EXPORT_NEW_FILE_FAILED_LEFT_EMPTY, exportEndLine(end, ExportKind.CSV))
    }

    @Test
    fun anEmptiedNewFileWhoseRemovalCannotBeToldSaysSoAndNotLeftEmpty() {
        for (kind in ExportKind.values()) {
            val (end, d, o) = exportTo(kind, { Doc(it, it.pickedNew(), removalUntold = true) }, failMidWrite)
            assertEquals(ExportEnd.FAILED_REMOVAL_UNKNOWN, end, "$kind")
            assertEquals(0, assertNotNull(d.docs.bytesOf(d.uri), "$kind: still in the store").size, "$kind: emptied")
            assertEquals(Placeholder.EXPORT_NEW_FILE_FAILED_REMOVAL_UNKNOWN, exportEndLine(end, kind), "$kind")
            assertNotNull(o.view?.error, "$kind: the screen says nothing was saved")
            assertNull(o.view?.done, "$kind")
        }
    }

    @Test
    fun aNewBackupFileThatCouldNotBeEmptiedSaysItMayHoldPartOfTheBackup() {
        val (end, d, o) = exportTo(ExportKind.BACKUP, { Doc(it, it.pickedNew(), emptyingRefused = true) }, failMidWrite)
        assertEquals(ExportEnd.FAILED_NOT_CLEARED, end)
        assertEquals(5, assertNotNull(d.docs.bytesOf(d.uri), "not removed").size, "still holds the part written")
        assertTrue(d.docs.removalsOf(d.uri).isEmpty(), "a document holding bytes is never removed")
        assertEquals(Placeholder.EXPORT_NEW_FILE_FAILED_NOT_CLEARED, exportEndLine(end, ExportKind.BACKUP))
        assertNotNull(o.view?.error)
        assertNull(o.view?.done)
    }

    @Test
    fun aNewCsvFileThatCouldNotBeEmptiedSaysItMayHoldPasswordsInPlainText() {
        val (end, d, o) = exportTo(ExportKind.CSV, { Doc(it, it.pickedNew(), emptyingRefused = true) }, failMidWrite)
        assertEquals(ExportEnd.FAILED_NOT_CLEARED, end)
        assertEquals(5, assertNotNull(d.docs.bytesOf(d.uri), "not removed").size, "still holds the part written")
        assertTrue(d.docs.removalsOf(d.uri).isEmpty(), "a document holding bytes is never removed")
        assertEquals(Placeholder.EXPORT_NEW_FILE_FAILED_NOT_CLEARED_CSV, exportEndLine(end, ExportKind.CSV))
        assertNotNull(o.view?.error)
        assertNull(o.view?.done)
    }

    @Test
    fun whereNothingWasWrittenTheContentsOwnLineStays() {
        for (kind in ExportKind.values()) {
            assertNull(exportEndLine(ExportEnd.NOT_OPENED, kind), "a place that would not open keeps the content's line")
            assertNull(exportEndLine(ExportEnd.NOT_MADE, kind), "a refusal keeps the content's line")
            assertNull(exportEndLine(ExportEnd.SAVED, kind))
        }
    }

    @Test
    fun theSuggestedNameCarriesTheDay() {
        val day = LocalDate.of(2026, 5, 5)
        assertEquals("andvari-backup-2026-05-05.andvari", exportSuggestedName(ExportKind.BACKUP, day))
        assertEquals("andvari-export-2026-05-05.csv", exportSuggestedName(ExportKind.CSV, day))
    }
}
