package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An export refused after the person picked where it goes leaves the picked file as it was: byte for byte, never
 * removed, never opened for writing. Each refusal is run twice: over an earlier file the person chose to overwrite, and
 * over the fresh empty document the picker made for a new name. The fresh one may be removed, and only while it is
 * still empty: the app made it, it holds nothing of the person's, and a refused export should not leave an empty file
 * behind.
 */
class PickedFileKeptRefusalTest {
    private class Refusal(
        val label: String,
        val kind: ExportKind,
        val fill: (FakeVaultContent) -> Unit = PickedFileRig::oneLogin,
        val ack: Boolean = false,
        val passphrase: () -> CharArray = PickedFileRig::strong,
        val confirm: () -> CharArray = PickedFileRig::strong,
        val turn: WatchedContent.Turn = WatchedContent.Turn.AS_IS,
        /** What happens between the pick and the flow. */
        val meanwhile: (PickedFileRig.Opened) -> Unit = {},
    )

    private fun leavesThePickedFile(r: Refusal) {
        for (picked in Picked.values()) {
            val o = PickedFileRig.opened(r.kind, r.fill)
            val events = mutableListOf<String>()
            val docs = FakeDocuments(events)
            val uri = picked.make(docs)
            val before = assertNotNull(docs.bytesOf(uri))
            val w = WatchedContent(o.content, events).apply { turn = r.turn }
            r.meanwhile(o)
            runBlocking { PickedFileKeptSeam.afterPick(w, r.kind, r.ack, r.passphrase(), r.confirm(), docs, uri) }
            assertLeftAlone(r.label, picked, docs, uri, before, w)
        }
    }

    private fun assertLeftAlone(label: String, picked: Picked, docs: FakeDocuments, uri: String, before: ByteArray, w: WatchedContent) {
        val at = "$label, ${picked.name.lowercase()} file"
        assertNull(w.handed, "$at: control: no file was handed over")
        assertTrue(docs.writeOpensOf(uri).isEmpty(), "$at: the picked file is never opened for writing")
        when (picked) {
            Picked.EXISTING -> {
                assertTrue(docs.removalsOf(uri).isEmpty(), "$at: the picked file is never removed")
                assertContentEquals(before, docs.bytesOf(uri), "$at: the picked file is byte for byte as it was")
            }
            Picked.FRESH -> {
                docs.removalsOf(uri).forEach {
                    assertTrue(it.wasEmpty && it.made, "$at: only an empty document the picker made is removed")
                }
                docs.bytesOf(uri)?.let { assertEquals(0, it.size, "$at: a fresh document kept stays empty") }
            }
        }
        assertTrue(docs.leftovers(uri).isEmpty(), "$at: no other document the app made is left holding bytes")
    }

    @Test
    fun passphrasesThatDifferLeaveThePickedFileAsItWas() =
        leavesThePickedFile(Refusal("passphrases differ", ExportKind.BACKUP, confirm = PickedFileRig::other))

    @Test
    fun aPassphraseTooWeakLeavesThePickedFileAsItWas() =
        leavesThePickedFile(Refusal("too weak", ExportKind.BACKUP, passphrase = PickedFileRig::weak, confirm = PickedFileRig::weak))

    @Test
    fun anEmptyPassphraseLeavesThePickedFileAsItWas() =
        leavesThePickedFile(Refusal("no passphrase", ExportKind.BACKUP, passphrase = PickedFileRig::empty, confirm = PickedFileRig::empty))

    @Test
    fun formulaCellsNotTickedLeaveThePickedFileAsItWas() =
        leavesThePickedFile(Refusal("formula cells not ticked", ExportKind.CSV, fill = PickedFileRig::formulaLogin, ack = false))

    @Test
    fun aVaultThatChangedDuringTheSealLeavesThePickedFileAsItWas() {
        leavesThePickedFile(Refusal("backup, vault changed", ExportKind.BACKUP, turn = WatchedContent.Turn.CHANGED_DURING_SEAL))
        leavesThePickedFile(Refusal("CSV, vault changed", ExportKind.CSV, turn = WatchedContent.Turn.CHANGED_DURING_SEAL))
    }

    @Test
    fun nothingLeftToExportLeavesThePickedFileAsItWas() {
        leavesThePickedFile(Refusal("backup, no vault", ExportKind.BACKUP, fill = PickedFileRig::noVault))
        leavesThePickedFile(Refusal("CSV, no login", ExportKind.CSV, fill = PickedFileRig::noteOnly))
    }

    @Test
    fun aSealOrItsCheckThatFailsLeavesThePickedFileAsItWas() {
        leavesThePickedFile(Refusal("backup, seal fails", ExportKind.BACKUP, turn = WatchedContent.Turn.SEAL_FAILS))
        leavesThePickedFile(Refusal("CSV, made file fails", ExportKind.CSV, turn = WatchedContent.Turn.SEAL_FAILS))
    }

    @Test
    fun theScreenClosedAfterThePickLeavesThePickedFileAsItWas() {
        leavesThePickedFile(Refusal("backup, screen closed", ExportKind.BACKUP, meanwhile = { it.content.closeExport() }))
        leavesThePickedFile(Refusal("CSV, screen closed", ExportKind.CSV, meanwhile = { it.content.closeExport() }))
    }

    /** The person leaves while the backup is being made: the flow is cancelled there, and nothing is written. */
    @Test
    fun aCancelWhileTheBackupIsMadeLeavesThePickedFileAsItWas() {
        for (picked in Picked.values()) {
            val o = PickedFileRig.opened(ExportKind.BACKUP)
            val events = mutableListOf<String>()
            val docs = FakeDocuments(events)
            val uri = picked.make(docs)
            val before = assertNotNull(docs.bytesOf(uri))
            val gate = CompletableDeferred<Unit>()
            val w = WatchedContent(o.content, events).apply { this.gate = gate }
            runBlocking {
                val job = launch(Dispatchers.Default) {
                    PickedFileKeptSeam.afterPick(w, ExportKind.BACKUP, false, PickedFileRig.strong(), PickedFileRig.strong(), docs, uri)
                }
                withTimeout(30_000) { w.asked.await() }
                job.cancel()
                gate.complete(Unit)
                withTimeout(60_000) { job.join() }
            }
            assertLeftAlone("cancelled while made", picked, docs, uri, before, w)
        }
    }
}
