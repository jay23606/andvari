package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.SyncCopyServer.Companion.OTHER_DEVICE
import io.silencelen.andvari.core.client.SyncCopyServer.Companion.THIS_DEVICE
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.WireItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The road of [SyncEngine] for a row the server marked as a conflict and that this device holds no push answer for
 * (spec 03 section 5), where the marked row names no file. The item is "Router" in the shared vault "Family"
 * ([SyncCopyRig]): this device pulls it; the co-writer's change (its text, no file) lands, and this device never pulls
 * it; another device's put, made from the revision this device pulled, wins the conflict over that change and never
 * makes the copy. The server marks the row and keeps the change in the item's history ([SyncCopyServer.versions]), as
 * the real server does.
 *
 * The rule is the same as for a marked row with files: the copy is built from the version the mark displaced, the newest
 * version the item's history keeps below the marked revision, and a version with no file gives a copy of its text. Only
 * where the server answers the history read and keeps no such version is the marked value copied, its text only. Any
 * other answer (none, a 5xx, a 404 or a 403) makes no copy, and the mark stays for a later pull. The mark comes off only
 * after the copy was applied.
 */
class SyncEngineConflictCopyNoFilesTest {

    /**
     * The scene above, up to the mark; answers the item. The other device's put goes straight to the server under that
     * device's name, so no engine here holds its answer or the version it displaced.
     */
    private suspend fun SyncCopyRig.markedOverAChangeThisDeviceNeverPulled(): String {
        val x = coWriter.newItemId()
        write(x, base)
        engine.sync()
        assertNotNull(engine.item(x), "rig: this device holds the item before the conflict")
        val pulled = server.rows.getValue(x).rev
        write(x, losing)
        val put = Mutation(Bytes.uuidV4FromBytes(crypto.randomBytes(16)), "put", x, v, pulled, coWriter.encryptItem(v, x, winning))
        val answer = server.push(PushRequest(listOf(put)), OTHER_DEVICE)
        assertEquals("conflict", answer.results.single().status, "rig: the other device's put won the conflict")
        assertTrue(marked(x), "rig: the server marked the row")
        assertTrue(server.pushed.none { it.device == THIS_DEVICE }, "rig: this device has sent nothing, so it holds no push answer")
        return x
    }

    /** The one copy on the server, opened: named as a conflict copy, naming no file in its document or its row. */
    private fun SyncCopyRig.theOneCopy(itemId: String, why: String): Pair<WireItem, ItemDoc> {
        val others = others(itemId)
        assertEquals(1, others.size, "exactly one copy ($why): ${namesOf(others)}; trail ${server.trail}")
        val row = others.single()
        val copy = coWriter.decryptItem(row)
        assertTrue(copy.name.startsWith("Router (conflict "), "the copy is named as a conflict copy: ${copy.name} ($why)")
        assertTrue(copy.attachments.isEmpty() && row.attachmentIds.isEmpty(), "the copy names no file ($why)")
        return row to copy
    }

    /** The item keeps the marked value, and its mark is cleared, only after the copy was applied. */
    private fun SyncCopyRig.assertUnmarkedOnlyAfter(itemId: String, copyRow: WireItem, why: String) {
        assertEquals(winning.login, coWriter.decryptItem(server.rows.getValue(itemId)).login, "the item keeps the marked value ($why)")
        assertFalse(marked(itemId), "the mark is cleared ($why): ${server.trail}")
        val t = server.trail
        val put = t.indexOf("put:${copyRow.itemId}:applied")
        assertTrue(put >= 0 && t.indexOf("unmarked:$itemId") > put, "the mark came off only after the copy was applied ($why): $t")
    }

    /**
     * PROVES: a marked row that names no file, whose item's history keeps the version the mark displaced (the co-writer's
     * change, which this device never pulled), gets one copy carrying that version's text, never the marked value, which
     * the item keeps; the mark comes off only after the copy was applied.
     *
     * RED TODAY: a marked row that names no file is copied from its own value, and its history is not read: "the copy
     * carries the login of the version the mark displaced" fails on the marked value.
     *
     * GREEN WITH: the road for a marked row reading the item's history for every marked row, whether it names files or
     * not, and copying the newest version kept below the mark.
     */
    @Test
    fun aMarkedRowWithNoFiles_getsACopyOfTheVersionItsMarkDisplaced_andIsUnmarkedOnlyAfterIt() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val x = rig.markedOverAChangeThisDeviceNeverPulled()
        rig.settle()

        val why = "a marked row with no files, its history keeping the displaced version"
        val (row, copy) = rig.theOneCopy(x, why)
        assertEquals(rig.losing.login, copy.login, "the copy carries the login of the version the mark displaced ($why)")
        assertEquals(rig.losing.notes, copy.notes, "the copy carries the notes of the version the mark displaced ($why)")
        assertFalse(copy.login == rig.winning.login, "the copy never carries the marked value ($why)")
        rig.assertUnmarkedOnlyAfter(x, row, why)
    }

    /**
     * PROVES: the same row, where the server answers the history read and keeps no version below the mark (an empty
     * list), gets one copy carrying the marked value, its text only; the mark comes off only after the copy was applied.
     *
     * TODAY: green (a marked row that names no file is copied from its own value, which is also this case's outcome); it
     * must stay green.
     */
    @Test
    fun aMarkedRowWithNoFiles_whoseHistoryKeepsNoVersionBelowTheMark_getsACopyOfTheMarkedText_andIsUnmarkedOnlyAfterIt() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val x = rig.markedOverAChangeThisDeviceNeverPulled()
        // The item's history keeps no version below the mark: the server answers its read with an empty list.
        rig.server.historyNotKept += x
        rig.settle()

        val why = "a marked row with no files, its history keeping no version below the mark"
        val (row, copy) = rig.theOneCopy(x, why)
        assertEquals(rig.winning.login, copy.login, "the copy carries the marked value's login ($why)")
        assertEquals(rig.winning.notes, copy.notes, "the copy carries the marked value's notes ($why)")
        rig.assertUnmarkedOnlyAfter(x, row, why)
    }

    /**
     * PROVES: the same row, whose history read fails (no answer, or answered 503, 404 or 403), gets no copy: nothing under
     * the copy id, no put of a copy sent, and the mark stays for a later pull. Once the history is served, a later pull
     * makes one copy carrying the displaced version's text, and only then is the mark cleared. Each kind of failure in a
     * fresh rig.
     *
     * RED TODAY: a marked row that names no file is copied from its own value at once, its history never read: "no copy
     * while the history read fails" fails at the first kind, no answer.
     *
     * GREEN WITH: the road for a marked row making no copy and leaving the mark for any history answer but a 200, for every
     * marked row, whether it names files or not.
     */
    @Test
    fun aMarkedRowWithNoFiles_whoseHistoryReadFails_getsNoCopyAndStaysMarked_andALaterPullMakesTheCopy() = runBlocking<Unit> {
        for (fault in listOf("no answer", "503", "404", "403")) {
            val why = "a marked row with no files, its history read: $fault"
            val rig = SyncCopyRig()
            val x = rig.markedOverAChangeThisDeviceNeverPulled()
            val copyId = rig.copyIdOf(x, assertNotNull(rig.server.markedRevOf(x), "rig: the server marked the row"))
            if (fault == "no answer") rig.server.historyUnreachable = true else rig.server.historyFault = fault.toInt()
            rig.settle()
            assertTrue(rig.others(x).isEmpty(), "no copy while the history read fails ($why): ${rig.namesOf(rig.others(x))}; ${rig.server.trail}")
            assertNull(rig.server.rows[copyId], "nothing under the copy id ($why)")
            assertTrue(rig.marked(x), "the mark stays for a later pull ($why): ${rig.server.trail}")
            assertTrue(rig.server.pushed.none { it.device == THIS_DEVICE && it.m.op == "put" && it.m.itemId != x }, "no put of a copy was sent ($why): ${rig.server.trailOf(THIS_DEVICE)}")
            assertTrue(rig.server.trailOf(THIS_DEVICE).any { it.startsWith("refused-versions:$x:") }, "this device asked for the item's history ($why): ${rig.server.trailOf(THIS_DEVICE)}")

            rig.server.lift()
            rig.settle()
            val served = "$why, then served"
            val (row, copy) = rig.theOneCopy(x, served)
            assertEquals(rig.losing.login, copy.login, "the copy carries the login of the version the mark displaced ($served)")
            assertEquals(rig.losing.notes, copy.notes, "the copy carries the notes of the version the mark displaced ($served)")
            rig.assertUnmarkedOnlyAfter(x, row, served)
        }
    }
}
