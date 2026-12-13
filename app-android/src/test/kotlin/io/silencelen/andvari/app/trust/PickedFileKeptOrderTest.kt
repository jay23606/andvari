package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ExportKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Nothing opens the picked file for writing until every check has passed and the whole file is made: the first open for
 * writing comes after the content handed the file over. The refusal tests hold the other half (a refused export never
 * opens the picked file for writing at all). And the positive control: an honest export writes the made bytes there,
 * through one open for writing, and the screen says it was saved.
 */
class PickedFileKeptOrderTest {
    private fun honest(kind: ExportKind, picked: Picked) {
        val o = PickedFileRig.opened(kind)
        val events = mutableListOf<String>()
        val docs = FakeDocuments(events)
        val uri = picked.make(docs)
        val w = WatchedContent(o.content, events)
        runBlocking { PickedFileKeptSeam.afterPick(w, kind, false, PickedFileRig.strong(), PickedFileRig.strong(), docs, uri) }
        val at = "$kind, ${picked.name.lowercase()} file"
        val made = assertNotNull(w.handed, "$at: control: the content made the file")
        assertTrue(made.isNotEmpty(), "$at: control: the file holds bytes")
        assertContentEquals(made, docs.bytesOf(uri), "$at: the picked file holds the made bytes")
        assertEquals(1, docs.writeOpensOf(uri).size, "$at: written once")
        assertTrue(docs.removalsOf(uri).isEmpty(), "$at: never removed")
        assertTrue(docs.leftovers(uri).isEmpty(), "$at: no other document the app made is left holding bytes")
        assertNotNull(o.view?.done, "$at: the screen says it was saved")
        assertWrittenOnlyOnceMade(at, events)
    }

    private fun assertWrittenOnlyOnceMade(at: String, events: List<String>) {
        val made = events.indexOf("content made")
        val firstWrite = events.indexOfFirst { it.startsWith("open for writing") }
        assertTrue(made >= 0, "$at: control: the content handed a file over")
        assertTrue(firstWrite > made, "$at: nothing was opened for writing before the file was made: $events")
        assertEquals(1, events.count { it == "content made" }, "$at: the file is made once")
    }

    /**
     * A picked file that already holds bytes is never written into: the export asks for another name instead. The earlier
     * file stays byte-identical, is never opened for writing or removed, and the screen does not say it was saved.
     */
    private fun earlierKept(kind: ExportKind) {
        val o = PickedFileRig.opened(kind)
        val events = mutableListOf<String>()
        val docs = FakeDocuments(events)
        val uri = Picked.EXISTING.make(docs)
        val w = WatchedContent(o.content, events)
        runBlocking { PickedFileKeptSeam.afterPick(w, kind, false, PickedFileRig.strong(), PickedFileRig.strong(), docs, uri) }
        val at = "$kind, existing file"
        assertContentEquals(PickedFileRig.earlier(), docs.bytesOf(uri), "$at: the earlier file is byte-identical")
        assertTrue(docs.writeOpensOf(uri).isEmpty(), "$at: never opened for writing")
        assertTrue(docs.removalsOf(uri).isEmpty(), "$at: never removed")
        assertTrue(docs.leftovers(uri).isEmpty(), "$at: no other document the app made is left holding bytes")
        assertEquals(null, o.view?.done, "$at: the screen does not say it was saved")
    }

    @Test
    fun anHonestCsvIsWrittenOnceWithTheMadeBytes() {
        honest(ExportKind.CSV, Picked.FRESH)
        earlierKept(ExportKind.CSV)
    }

    @Test
    fun anHonestBackupIsWrittenOnceWithTheMadeBytes_andAnEarlierFileIsKept() {
        honest(ExportKind.BACKUP, Picked.FRESH)
        earlierKept(ExportKind.BACKUP)
    }

    @Test
    fun aWriteThatFailsWasStillOpenedOnlyOnceTheFileWasMade() {
        val o = PickedFileRig.opened(ExportKind.CSV)
        val events = mutableListOf<String>()
        val docs = FakeDocuments(events)
        val uri = Picked.FRESH.make(docs)
        docs.failNextWriteTo(uri, afterBytes = 5)
        val w = WatchedContent(o.content, events)
        runBlocking { PickedFileKeptSeam.afterPick(w, ExportKind.CSV, false, PickedFileRig.strong(), PickedFileRig.strong(), docs, uri) }
        assertWrittenOnlyOnceMade("failed write", events)
    }
}
