package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ExportKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A write that fails once the picked file is opened leaves an earlier file byte for byte as it was. The made bytes are
 * all in hand before anything is written; whatever the product does (a copy of the earlier bytes put back, a sibling
 * document written first and swapped in, or another way), the earlier file is never left emptied, cut short, half
 * overwritten or removed. A fresh document the picker made is never left half written.
 */
class PickedFileKeptWriteTest {
    private class Run(val o: PickedFileRig.Opened, val docs: FakeDocuments, val uri: String, val before: ByteArray, val w: WatchedContent)

    private fun export(
        kind: ExportKind,
        picked: Picked,
        earlier: ByteArray = PickedFileRig.earlier(),
        arm: (FakeDocuments, String) -> Unit,
    ): Run {
        val o = PickedFileRig.opened(kind)
        val events = mutableListOf<String>()
        val docs = FakeDocuments(events)
        val uri = if (picked == Picked.EXISTING) docs.existing(earlier) else docs.pickedNew()
        val before = assertNotNull(docs.bytesOf(uri))
        arm(docs, uri)
        val w = WatchedContent(o.content, events)
        runBlocking { PickedFileKeptSeam.afterPick(w, kind, false, PickedFileRig.strong(), PickedFileRig.strong(), docs, uri) }
        return Run(o, docs, uri, before, w)
    }

    private fun assertEarlierKept(label: String, r: Run) {
        assertNotNull(r.w.handed, "$label: control: the content made the file, so the failure is the write's")
        assertTrue(r.docs.removalsOf(r.uri).isEmpty(), "$label: the earlier file is never removed")
        assertContentEquals(r.before, r.docs.bytesOf(r.uri), "$label: the earlier file is byte for byte as it was")
        assertTrue(r.docs.leftovers(r.uri).isEmpty(), "$label: no other document the app made is left holding bytes")
        val v = assertNotNull(r.o.view, "$label: the export screen is still open")
        assertNull(v.done, "$label: the screen does not say it was saved")
        assertNotNull(v.error, "$label: the screen says nothing was saved")
    }

    @Test
    fun anInputOutputErrorMidWriteLeavesAnEarlierFileAsItWas() {
        assertEarlierKept("error mid-write", export(ExportKind.CSV, Picked.EXISTING) { d, u -> d.failNextWriteTo(u, afterBytes = 5) })
    }

    @Test
    fun aFullDiskLeavesAnEarlierFileAsItWas() {
        // Room for the earlier file and a few bytes more: the made file, longer than that, does not fit.
        val r = export(ExportKind.CSV, Picked.EXISTING, earlier = PickedFileRig.earlier(16)) { d, _ -> d.capacity = d.used() + 8 }
        assertTrue(assertNotNull(r.w.handed).size > 24, "control: the made file is longer than the room left")
        assertEarlierKept("full disk", r)
    }

    @Test
    fun aWriteThatReadsBackDifferentLeavesAnEarlierFileAsItWas() {
        assertEarlierKept("reads back different", export(ExportKind.CSV, Picked.EXISTING) { d, u -> d.corruptNextWriteTo(u) })
    }

    /** A provider that refuses to empty the file first: a shorter file written from the start would leave the earlier tail. */
    @Test
    fun aProviderThatWillNotTruncateLeavesAnEarlierLongerFileAsItWas() {
        val r = export(ExportKind.CSV, Picked.EXISTING, earlier = PickedFileRig.earlier(4096)) { d, _ -> d.refusesTruncation = true }
        assertTrue(assertNotNull(r.w.handed).size < 4096, "control: the made file is shorter than the earlier one")
        assertEarlierKept("will not truncate", r)
    }

    @Test
    fun aBackupWhoseWriteFailsLeavesAnEarlierFileAsItWas() {
        assertEarlierKept("backup, error mid-write", export(ExportKind.BACKUP, Picked.EXISTING) { d, u -> d.failNextWriteTo(u, afterBytes = 5) })
    }

    /** The picker's fresh document: removed, or left empty, but never left holding part of the file. */
    @Test
    fun aFailedWriteLeavesNoHalfFileInAFreshDocument() {
        val r = export(ExportKind.CSV, Picked.FRESH) { d, u -> d.failNextWriteTo(u, afterBytes = 5) }
        assertNotNull(r.w.handed, "control: the content made the file")
        r.docs.removalsOf(r.uri).forEach { assertTrue(it.made, "only the document the picker made is removed") }
        val left = r.docs.bytesOf(r.uri)
        assertTrue(left == null || left.isEmpty(), "the fresh document is removed or empty, never half written")
        assertTrue(r.docs.leftovers(r.uri).isEmpty(), "no other document the app made is left holding bytes")
    }
}
