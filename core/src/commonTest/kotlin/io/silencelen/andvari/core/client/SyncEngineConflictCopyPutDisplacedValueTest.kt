package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.SyncCopyServer.Companion.THIS_DEVICE
import io.silencelen.andvari.core.client.items.ConflictCopyFiles
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.ItemNotice
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What [SyncEngine] does when the put of its own conflict copy (a job of the push side) is answered conflict: the put went
 * over a value another device had already put under the copy's id, and that value may be a person's edit of a copy. The
 * displaced value (the answer's served item) is compared with the copy as put, apart from the conflict mark where both
 * names end in one, and apart from the ids and keys of the files; files of the same name and size are compared by
 * content. An equal value, one that does not open here, or the live value of the item the copy was made from ends the job
 * with nothing kept and nothing said. Any other value is kept once, as an item of its own under an id derived from the
 * copy and the revision of its put, its files sealed again under ids and keys of its own. A newer app's value is put back
 * as it is, and the copy's own value is kept instead. A kept value or a moved copy is never kept or moved again.
 *
 * The scene ([SyncCopyRig.playConflict]): this device saved over the co-writer's change and lost the network as the save
 * was answered, so its copy job waits. Meanwhile another device put its own copy of the same displaced version under the
 * copy's id, and cleared the item's mark. Then this device comes back.
 */
class SyncEngineConflictCopyPutDisplacedValueTest {
    private val keyNotHeld = ByteArray(32) { 42 }

    private val copyKinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP)

    private val savedOver = ItemNotice.CONFLICT_COPY_SAVED_OVER

    /** The same size as the rig's passport scan, with other content: a file the person replaced. */
    private fun replaced(rig: SyncCopyRig) = ByteArray(rig.passportPlain.size) { (it * 11 + 5).toByte() }

    private class Scene(val rig: SyncCopyRig, val p: PlayedSyncConflict, val copyId: String)

    private suspend fun scene(): Scene {
        val rig = SyncCopyRig()
        val p = rig.playConflict { played ->
            rig.server.onCall = { device, entry ->
                if (device == THIS_DEVICE && entry == "put:${played.itemId}:conflict") rig.server.offline += THIS_DEVICE
            }
        }
        rig.server.onCall = null
        val copyId = rig.copyIdOf(p.itemId, assertNotNull(rig.server.markedRevOf(p.itemId), "rig: the save won over the co-writer's change"))
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "rig: this device's copy job waits")
        assertTrue(copyId !in rig.server.rows, "rig: this device's copy has not gone up")
        return Scene(rig, p, copyId)
    }

    /** Another device's copy of the displaced version lands under the copy's id, its files sealed again under ids and keys of its own. */
    private fun otherDeviceCopies(s: Scene): ItemDoc {
        val rig = s.rig
        val now = rig.server.now
        val files = listOf(rig.file(s.copyId, s.p.passport.name, rig.passportPlain, now), rig.file(s.copyId, s.p.receipt.name, rig.receiptPlain, now))
        val doc = rig.losing.copy(name = "${rig.losing.name} (conflict 2026-12-01)", attachments = files)
        rig.write(s.copyId, doc)
        rig.server.rows[s.p.itemId] = rig.server.rows.getValue(s.p.itemId).copy(conflict = false)
        return doc
    }

    private suspend fun comesBack(s: Scene, syncs: Int = 3) {
        s.rig.server.offline.clear()
        s.rig.settle(syncs)
    }

    private fun kept(s: Scene) = s.rig.others(s.p.itemId).filter { it.itemId != s.copyId }

    /** The id a value kept from the copy's put takes: derived from the copy and the revision the server stored that put at. */
    private fun keepIdOf(s: Scene): String =
        ConflictCopy.id(s.rig.crypto, s.copyId, assertNotNull(s.rig.server.markedRevOf(s.copyId), "rig: this device's copy put went over a value"))

    private fun said(s: Scene) = s.rig.engine.conflictCopyNotices().filter { it.kind in copyKinds }.map { it.kind }

    private fun assertPutOverTheOtherCopy(s: Scene) =
        assertTrue("put:${s.copyId}:conflict" in s.rig.server.trail, "rig: this device's copy put went over the other device's copy: ${s.rig.server.trail}")

    /**
     * PROVES: a copy put that never landed, applied over the other device's copy that the person edited (a file replaced by
     * one of the same name and size), keeps the edit once as an item of its own, and the copy holds this device's copy.
     */
    @Test
    fun aPutOverACopyThePersonEdited_keepsTheEditOnce() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val other = otherDeviceCopies(s)
        val edited = other.copy(attachments = listOf(rig.file(s.copyId, s.p.passport.name, replaced(rig), rig.server.now), other.attachments[1]))
        rig.write(s.copyId, edited)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        val kept = kept(s)
        assertEquals(1, kept.size, "the edit is kept once: ${rig.namesOf(kept)}")
        assertEquals(keepIdOf(s), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        val keptDoc = rig.coWriter.decryptItem(kept.single())
        assertEquals(edited.name, keptDoc.name, "the kept value keeps its name")
        val file = keptDoc.attachments.single { it.name == s.p.passport.name }
        assertContentEquals(replaced(rig), rig.plainOf(file), "the kept file holds the replaced content")
        assertNotEquals(edited.attachments[0].id, file.id, "the kept file goes up under an id of its own")
        assertTrue(rig.carriesLosingText(rig.coWriter.decryptItem(rig.server.rows.getValue(s.copyId))), "the copy holds this device's copy of the displaced version")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
    }

    /** PROVES: a served value equal to the copy apart from the mark and the ids and keys of its files keeps nothing and says nothing. */
    @Test
    fun anotherDevicesCopyOfTheSameVersion_keepsNothingAndSaysNothing() = runBlocking<Unit> {
        val s = scene()
        otherDeviceCopies(s)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept: ${s.rig.namesOf(kept(s))}")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEquals(0, s.rig.engine.conflictCopiesWaiting(), "the job ended")
    }

    /** PROVES: a served value that does not open here keeps nothing and says nothing, the job ends, and the copy stays. */
    @Test
    fun aServedValueThatDoesNotOpenHere_keepsNothingAndSaysNothing() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val doc = otherDeviceCopies(s)
        val row = rig.server.rows.getValue(s.copyId)
        rig.server.rows[s.copyId] = row.copy(blob = ItemCodec(rig.crypto).seal(keyNotHeld, rig.v, s.copyId, doc).blob)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept: ${rig.namesOf(kept(s))}")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "the job ended")
        assertTrue(rig.carriesLosingText(rig.coWriter.decryptItem(rig.server.rows.getValue(s.copyId))), "the copy stays where its put landed")
    }

    /** PROVES: a copy the person renamed with the mark taken off differs, and is kept once. */
    @Test
    fun aCopyRenamedWithTheMarkTakenOff_isKept() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val renamed = otherDeviceCopies(s).copy(name = rig.losing.name)
        rig.write(s.copyId, renamed)
        comesBack(s)
        val kept = kept(s)
        assertEquals(1, kept.size, "the renamed value is kept: ${rig.namesOf(kept)}")
        assertEquals(keepIdOf(s), kept.single().itemId)
        assertEquals(rig.losing.name, rig.coWriter.decryptItem(kept.single()).name)
    }

    /**
     * PROVES: a conflict answer that leaves the displaced value out, and a history of the copy that keeps no version below
     * the put, end the job as landed: nothing kept, nothing said, and the copy is not put again.
     */
    @Test
    fun anAnswerAndAHistoryWithoutTheDisplacedValue_endTheJobSilently() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        rig.write(s.copyId, otherDeviceCopies(s).copy(notes = "edited on the other device"))
        rig.server.omitServerItems = true
        rig.server.historyNotKept += s.copyId
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept: ${rig.namesOf(kept(s))}")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "the job ended")
        assertEquals(1, s.rig.server.pushed.count { it.device == THIS_DEVICE && it.m.op == "put" && it.m.itemId == s.copyId && it.m.baseItemRev == 0L }, "the copy is put once and not again: ${putIds(s)}")
    }

    /**
     * PROVES: an answer that leaves the displaced value out, while the history read gets no answer, leaves the job waiting;
     * once the history answers, the edit it displaced is kept once.
     */
    @Test
    fun aFaultOnTheHistoryReadWaits_thenTheEditIsKept() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val edited = otherDeviceCopies(s).copy(notes = "edited on the other device")
        rig.write(s.copyId, edited)
        rig.server.omitServerItems = true
        rig.server.historyUnreachable = true
        comesBack(s, syncs = 1)
        assertPutOverTheOtherCopy(s)
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "the job waits while the history read gets no answer")
        assertTrue(kept(s).isEmpty(), "nothing kept yet: ${rig.namesOf(kept(s))}")
        rig.server.historyUnreachable = false
        rig.settle(3)
        val kept = kept(s)
        assertEquals(1, kept.size, "the edit is kept once: ${rig.namesOf(kept)}")
        assertEquals(keepIdOf(s), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        assertEquals(edited.notes, rig.coWriter.decryptItem(kept.single()).notes)
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
    }

    /**
     * PROVES: a displaced file of the same name and size that does not open here is a difference: the value is kept, the
     * keep leaves that file out, and the existing left-out notice names it.
     */
    @Test
    fun aDisplacedFileThatDoesNotOpen_isKeptWithoutIt_andSaid() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val theirs = otherDeviceCopies(s).attachments.single { it.name == s.p.passport.name }
        rig.server.garbledOn += "$THIS_DEVICE|${theirs.id}"
        comesBack(s, syncs = 2 + ConflictCopyFiles.OPEN_FAIL_SYNCS)
        val kept = kept(s)
        assertEquals(1, kept.size, "the value is kept: ${rig.namesOf(kept)}")
        assertEquals(keepIdOf(s), kept.single().itemId)
        assertEquals(listOf(s.p.receipt.name), rig.coWriter.decryptItem(kept.single()).attachments.map { it.name }, "the file that does not open is left out")
        val leftOut = rig.engine.conflictCopyNotices().filter { it.kind == ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT }
        assertEquals(1, leftOut.size, "said once: $leftOut")
        assertEquals(listOf(s.p.passport.name), leftOut.single().unopenableNames.orEmpty())
    }

    /** The other device's copy under the copy's id at a format newer than this build reads: a newer app's value. */
    private fun newerAppsValue(s: Scene) = run {
        otherDeviceCopies(s)
        s.rig.server.rows.getValue(s.copyId).copy(formatVersion = ItemCodec.ITEM_FORMAT_VERSION + 1).also { s.rig.server.rows[s.copyId] = it }
    }

    /**
     * PROVES: a served value at a format newer than this build reads (a newer app's value) is put back as it is under the
     * copy's id, and the copy's own value is kept as an item of its own under the id derived from the copy and the
     * revision of its put, its files under ids of their own; nothing is said.
     */
    @Test
    fun aServedValueAboveTheReadCeiling_isPutBack_andTheCopyIsKept() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val newer = newerAppsValue(s)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        val back = rig.server.rows.getValue(s.copyId)
        assertEquals(newer.formatVersion, back.formatVersion, "the newer value is put back under the copy's id")
        assertEquals(newer.blob, back.blob, "put back as it is")
        val kept = kept(s)
        assertEquals(1, kept.size, "the copy's own value is kept once: ${kept.map { it.itemId }}")
        assertEquals(keepIdOf(s), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        val keptDoc = rig.coWriter.decryptItem(kept.single())
        assertTrue(rig.carriesLosingText(keptDoc), "the kept value is this device's copy")
        val file = keptDoc.attachments.single { it.name == s.p.passport.name }
        assertContentEquals(rig.passportPlain, rig.plainOf(file), "its file holds the copy's content")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
    }

    /**
     * PROVES: a served value that is the live value of the item the copy was made from, apart from the mark and with its
     * files left out (another device's copy of the version the person still has), keeps nothing and says nothing.
     */
    @Test
    fun aServedValueThatIsTheLiveItemApartFromTheMark_keepsNothing() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val live = assertNotNull(rig.engine.item(s.p.itemId)?.doc, "rig: the item is held here")
        rig.write(s.copyId, live.copy(name = "${live.name} (conflict 2026-12-01)", attachments = emptyList()))
        rig.server.rows[s.p.itemId] = rig.server.rows.getValue(s.p.itemId).copy(conflict = false)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept: ${rig.namesOf(kept(s))}")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertTrue(rig.engine.conflictCopyNotices().none { it.kind == savedOver }, "nothing said")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "the job ended")
    }

    /**
     * PROVES: a copy run in the same drain as the save the server took over the co-writer's change, whose put goes over a
     * value equal to that save apart from the mark (another device's copy of what this device has just saved), keeps
     * nothing and says nothing, although the store here still holds the value from before the save until the pull.
     */
    @Test
    fun aCopyRunInTheDrainOfTheTakenSave_overAValueEqualToThatSave_keepsNothing() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        var wrote: String? = null
        val p = rig.playConflict { played ->
            rig.server.onCall = { device, entry ->
                if (wrote == null && device == THIS_DEVICE && entry == "download:${played.receipt.id}") {
                    val copyId = rig.copyIdOf(played.itemId, assertNotNull(rig.server.markedRevOf(played.itemId), "rig: the save won over the co-writer's change"))
                    rig.write(copyId, rig.winning.copy(name = "${rig.winning.name} (conflict 2026-12-01)", attachments = listOf(played.passport)))
                    wrote = copyId
                }
            }
        }
        val copyId = assertNotNull(wrote, "rig: the copy ran in the save's own drain and read its files: ${rig.server.trail}")
        rig.server.onCall = null
        val s = Scene(rig, p, copyId)
        rig.settle(2)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept: ${rig.namesOf(kept(s))}")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertTrue(rig.engine.conflictCopyNotices().none { it.kind == savedOver }, "nothing said")
        assertTrue(rig.carriesLosingText(rig.coWriter.decryptItem(rig.server.rows.getValue(copyId))), "the copy holds this device's copy of the displaced version")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "the job ended")
    }

    /** A server that answers conflict to every put: a put of an id it holds no row for finds one planted there first. */
    private fun conflictEveryPut(s: Scene) {
        val rig = s.rig
        val planted = rig.losing.copy(name = "written elsewhere", notes = "planted", attachments = emptyList())
        rig.server.refusePush = { ms ->
            for (m in ms) if (m.op == "put" && m.itemId !in rig.server.rows) rig.write(m.itemId, planted)
            null
        }
    }

    /** Two more syncs send nothing: the sends have ended. */
    private suspend fun assertSendsEnd(s: Scene) {
        val sent = s.rig.server.pushed.size
        s.rig.settle(2)
        assertEquals(sent, s.rig.server.pushed.size, "the sends have ended")
    }

    /** The ids this device put after it came back, in order, the item's own puts left out. */
    private fun putIds(s: Scene) = s.rig.server.pushed.filter { it.device == THIS_DEVICE && it.m.op == "put" && it.m.itemId != s.p.itemId }.map { it.m.itemId }

    /**
     * PROVES: where the server answers conflict to every put, the sends end after one keep: the kept value's own put,
     * answered conflict over a value that differs and opens, ends as landed, nothing is kept from it, and one notice
     * names the kept value as saved.
     */
    @Test
    fun aServerThatAnswersConflictToEveryPut_endsTheSendsAfterOneKeep() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val edited = otherDeviceCopies(s).copy(notes = "edited on the other device")
        rig.write(s.copyId, edited)
        conflictEveryPut(s)
        comesBack(s, syncs = 4)
        val keepId = keepIdOf(s)
        val puts = putIds(s)
        assertEquals(listOf(s.copyId, keepId), puts.distinct(), "one keep, of the copy only: $puts")
        assertEquals(1, s.rig.server.pushed.count { it.device == THIS_DEVICE && it.m.op == "put" && it.m.itemId == keepId && it.m.baseItemRev == 0L }, "the kept value is put once: $puts")
        assertSendsEnd(s)
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
        val notes = rig.engine.conflictCopyNotices().filter { it.kind == savedOver }
        assertEquals(1, notes.size, "said once: $notes")
        assertEquals(edited.name, notes.single().itemName, "the kept value's name as saved")
    }

    /**
     * PROVES: where the server answers conflict to every put, a copy moved off its id for a newer app's value is moved
     * once: its own put, answered conflict, ends as landed, and the sends end.
     */
    @Test
    fun aServerThatAnswersConflictToEveryPut_movesACopyOnce() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        newerAppsValue(s)
        conflictEveryPut(s)
        comesBack(s, syncs = 4)
        val keepId = keepIdOf(s)
        val puts = putIds(s)
        assertEquals(listOf(s.copyId, keepId), puts.distinct(), "one move, of the copy only: $puts")
        assertEquals(2, puts.count { it == s.copyId }, "the copy's put, then the newer value put back: $puts")
        assertEquals(1, s.rig.server.pushed.count { it.device == THIS_DEVICE && it.m.op == "put" && it.m.itemId == keepId && it.m.baseItemRev == 0L }, "the moved copy is put once: $puts")
        assertSendsEnd(s)
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "every job ended")
        assertEquals(1, rig.engine.conflictCopyNotices().count { it.kind == savedOver }, "said once")
    }
}
