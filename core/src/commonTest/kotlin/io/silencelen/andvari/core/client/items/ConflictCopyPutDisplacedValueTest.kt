package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What [ItemEngine] does when the put of its own conflict copy (a job of the push side) is answered conflict: the put went
 * over a value another device had already put under the copy's id, and that value may be a person's edit of a copy. The
 * displaced value (the answer's served item, or the newest version below the put's revision in the copy's history) is
 * compared with the copy as put, apart from the conflict mark where both names end in one, and apart from the ids and
 * keys of the files; files of the same name and size are compared by content. An equal value, or one that does not open
 * here, ends the job with nothing kept and nothing said. Any other value is kept once, as an item of its own under an id
 * derived from the copy and the displaced revision, its files sealed again under ids and keys of its own.
 *
 * The scene ([playConflict]): this device saved over a co-writer's change and went offline before its copy went up, so
 * its copy job waits. Meanwhile another device put its own copy of the same displaced version under the copy's id, and
 * cleared the item's mark. Then this device comes back.
 */
class ConflictCopyPutDisplacedValueTest {
    private val keyNotHeld = ByteArray(32) { 42 }

    private val copyKinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP)

    /** The same name and size as [FILE_PASSPORT], with other content: a file the person replaced. */
    private val passportReplaced = ConflictFile(FILE_PASSPORT.name, ByteArray(FILE_PASSPORT.bytes.size) { (it * 11 + 5).toByte() })

    private class Scene(val p: PlayedConflict, val copyId: String) {
        val rig: ConflictFilesRig get() = p.rig
    }

    private fun scene(): Scene {
        val p = playConflict(ConflictShape.BOTH_KEPT_THE_SAME_FILE, beforeSave = { rig, _ -> rig.server.offlineAfterConflict = true })
        val rig = p.rig
        val copyId = ConflictCopy.id(rig.r.crypto, p.itemId, rig.r.server.itemRows.getValue(p.itemId).rev)
        assertTrue(rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX).isNotEmpty(), "rig: this device's copy job waits")
        assertTrue(copyId !in rig.r.server.itemRows, "rig: this device's copy has not gone up")
        return Scene(p, copyId)
    }

    /** Another device's copy of the displaced version lands under the copy's id, its file sealed again under its own id and key. */
    private fun otherDeviceCopies(s: Scene): ItemDoc {
        val rig = s.rig
        val doc = s.p.losing.copy(name = "${s.p.losing.name} (conflict 2026-12-01)", attachments = listOf(rig.peerFile(s.copyId, FILE_PASSPORT)))
        rig.peerWrites(s.copyId, doc)
        rig.r.server.itemRows[s.p.itemId] = rig.r.server.itemRows.getValue(s.p.itemId).copy(conflict = false)
        return doc
    }

    private fun comesBack(s: Scene, syncs: Int = 3) {
        s.rig.server.offline = false
        s.rig.settle(syncs)
    }

    private fun kept(s: Scene) = s.rig.liveRows().filter { it.itemId != s.p.itemId && it.itemId != s.copyId }

    /** The revision the server stored this device's copy put at: the first write under the copy's id after [above]. */
    private fun copyPutRev(s: Scene, above: Long): Long {
        val server = s.rig.r.server
        val revs = server.versions[s.copyId].orEmpty().map { it.rev } + server.itemRows.getValue(s.copyId).rev
        return revs.filter { it > above }.min()
    }

    private fun said(s: Scene) = s.rig.engine.notices().filter { it.kind in copyKinds }.map { it.kind }

    private fun jobsLeft(s: Scene) = s.rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)

    private fun assertPutOverTheOtherCopy(s: Scene) =
        assertTrue("put:${s.copyId}:${MutationStatus.CONFLICT}" in s.rig.server.trail, "rig: this device's copy put went over the other device's copy: ${s.rig.server.trail}")

    /**
     * PROVES: a copy put that never landed, applied over the other device's copy that the person edited (a file replaced by
     * one of the same name and size), keeps the edit once as an item of its own, and the copy holds this device's copy.
     */
    @Test
    fun aPutOverACopyThePersonEdited_keepsTheEditOnce() {
        val s = scene()
        val rig = s.rig
        val edited = otherDeviceCopies(s).copy(attachments = listOf(rig.peerFile(s.copyId, passportReplaced)))
        val editRev = rig.peerWrites(s.copyId, edited).rev
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        val kept = kept(s)
        assertEquals(1, kept.size, "the edit is kept once: ${kept.map { rig.open(it).name }}")
        assertEquals(ConflictCopy.id(rig.r.crypto, s.copyId, copyPutRev(s, editRev)), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        val keptDoc = rig.open(kept.single())
        assertEquals(edited.name, keptDoc.name, "the kept value keeps its name")
        val file = keptDoc.attachments.single()
        assertEquals(passportReplaced.name, file.name)
        assertTrue(passportReplaced.bytes.contentEquals(rig.plainOnServer(file)), "the kept file holds the replaced content")
        assertNotEquals(edited.attachments.single().id, file.id, "the kept file goes up under an id of its own")
        assertTrue(carriesLosingText(rig.open(rig.r.server.itemRows.getValue(s.copyId))), "the copy holds this device's copy of the displaced version")
        assertTrue(jobsLeft(s).isEmpty(), "every job ended")
    }

    /** PROVES: a served value equal to the copy apart from the mark and the ids and keys of its files keeps nothing and says nothing. */
    @Test
    fun anotherDevicesCopyOfTheSameVersion_keepsNothingAndSaysNothing() {
        val s = scene()
        otherDeviceCopies(s)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertTrue(jobsLeft(s).isEmpty(), "the job ended")
    }

    /** PROVES: a served value that does not open here keeps nothing and says nothing, and the job ends. */
    @Test
    fun aServedValueThatDoesNotOpenHere_keepsNothingAndSaysNothing() {
        val s = scene()
        val rig = s.rig
        val doc = otherDeviceCopies(s)
        val row = rig.r.server.itemRows.getValue(s.copyId)
        rig.r.server.itemRows[s.copyId] = row.copy(blob = ItemCodec(rig.r.crypto).seal(keyNotHeld, rig.shared, s.copyId, doc).blob)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertTrue(jobsLeft(s).isEmpty(), "the job ended")
        assertTrue(carriesLosingText(rig.open(rig.r.server.itemRows.getValue(s.copyId))), "the copy stays where its put landed")
    }

    /** PROVES: a copy the person renamed with the mark taken off differs, and is kept once. */
    @Test
    fun aCopyRenamedWithTheMarkTakenOff_isKept() {
        val s = scene()
        val rig = s.rig
        val renamed = otherDeviceCopies(s).copy(name = s.p.losing.name)
        val rev = rig.peerWrites(s.copyId, renamed).rev
        comesBack(s)
        val kept = kept(s)
        assertEquals(1, kept.size, "the renamed value is kept")
        assertEquals(ConflictCopy.id(rig.r.crypto, s.copyId, copyPutRev(s, rev)), kept.single().itemId)
        assertEquals(s.p.losing.name, rig.open(kept.single()).name)
    }

    /**
     * PROVES: an answer that leaves the displaced value out, with a history that keeps no version below the put, ends the
     * job as landed: nothing kept, nothing said, and the copy is not put again.
     */
    @Test
    fun anAnswerAndAHistoryWithoutTheDisplacedValue_endTheJobSilently() {
        val s = scene()
        val rig = s.rig
        rig.peerWrites(s.copyId, otherDeviceCopies(s).copy(notes = "edited on the other device"))
        rig.r.server.omitServerItems = true
        rig.r.server.hold = { route -> if (route == "versions") rig.r.server.versions.remove(s.copyId) }
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertTrue(jobsLeft(s).isEmpty(), "the job ended")
        assertEquals(1, rig.r.server.pushes.flatten().count { it.itemId == s.copyId && it.baseItemRev == 0L }, "the copy is put once and not again")
    }

    /**
     * PROVES: an answer that leaves the displaced value out, while the history read gets no answer, leaves the job waiting;
     * once the history answers, the person's edit it displaced is kept once.
     */
    @Test
    fun aFaultOnTheHistoryReadWaits_thenTheEditIsKept() {
        val s = scene()
        val rig = s.rig
        val edited = otherDeviceCopies(s).copy(notes = "edited on the other device")
        val rev = rig.peerWrites(s.copyId, edited).rev
        rig.r.server.omitServerItems = true
        rig.server.historyUnreachable = true
        comesBack(s, syncs = 1)
        assertPutOverTheOtherCopy(s)
        assertTrue(jobsLeft(s).isNotEmpty(), "the job waits while the history read gets no answer")
        assertTrue(kept(s).isEmpty(), "nothing kept yet")
        rig.server.historyUnreachable = false
        rig.settle(3)
        val kept = kept(s)
        assertEquals(1, kept.size, "the edit is kept once")
        assertEquals(ConflictCopy.id(rig.r.crypto, s.copyId, copyPutRev(s, rev)), kept.single().itemId)
        assertEquals(edited.notes, rig.open(kept.single()).notes)
        assertTrue(jobsLeft(s).isEmpty(), "every job ended")
    }

    /**
     * PROVES: a displaced file of the same name and size that does not open is a difference: the value is kept, the keep
     * leaves that file out, and the existing left-out notice names it.
     */
    @Test
    fun aDisplacedFileThatDoesNotOpen_isKeptWithoutIt_andSaid() {
        val s = scene()
        val rig = s.rig
        val theirs = otherDeviceCopies(s).attachments.single()
        rig.r.server.attachments[theirs.id] = ByteArray(rig.r.server.attachments.getValue(theirs.id).size) { 9 }
        val rev = rig.r.server.itemRows.getValue(s.copyId).rev
        comesBack(s, syncs = 2 + ConflictCopyFiles.OPEN_FAIL_SYNCS)
        val kept = kept(s)
        assertEquals(1, kept.size, "the value is kept")
        assertEquals(ConflictCopy.id(rig.r.crypto, s.copyId, copyPutRev(s, rev)), kept.single().itemId)
        assertTrue(rig.open(kept.single()).attachments.isEmpty(), "the file that does not open is left out")
        val leftOut = rig.engine.notices().filter { it.kind == ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT }
        assertEquals(1, leftOut.size, "said once")
        assertEquals(listOf(FILE_PASSPORT.name), leftOut.single().unopenableNames.orEmpty())
    }

    /** The other device's copy under the copy's id at a format newer than this build reads: a newer app's value. */
    private fun newerAppsValue(s: Scene): io.silencelen.andvari.core.model.wire.SyncItem {
        otherDeviceCopies(s)
        val newer = s.rig.r.server.itemRows.getValue(s.copyId).copy(formatVersion = ItemCodec.ITEM_FORMAT_VERSION + 1)
        s.rig.r.server.itemRows[s.copyId] = newer
        return newer
    }

    /** The notice kind that says a kept value's or a moved copy's own put went over a change made elsewhere. */
    private val savedOver = "conflict-copy-saved-over"

    /** A server that answers conflict to every put: a put of an id it holds no row for finds one planted there first. */
    private fun conflictEveryPut(s: Scene) {
        val rig = s.rig
        val planted = s.p.losing.copy(name = "written elsewhere", notes = "planted", attachments = emptyList())
        rig.server.refuseRow = { m ->
            if (m.itemId !in rig.r.server.itemRows) rig.peerWrites(m.itemId, planted)
            null
        }
    }

    /** Two more syncs send nothing: the sends have ended. */
    private fun assertSendsEnd(s: Scene) {
        val sent = s.rig.r.server.pushes.flatten().size
        s.rig.settle(2)
        assertEquals(sent, s.rig.r.server.pushes.flatten().size, "the sends have ended")
    }

    /** The ids put after this device came back, in order, the item's own puts left out. */
    private fun putIds(s: Scene) = s.rig.r.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.itemId != s.p.itemId }.map { it.itemId }

    /**
     * PROVES: a served value at a format newer than this build reads (a newer app's value) is put back as it is under the
     * copy's id, and the copy's own value is kept as an item of its own under the id derived from the copy and the
     * revision of its put, its file under an id of its own; nothing is said.
     */
    @Test
    fun aServedValueAboveTheReadCeiling_isPutBack_andTheCopyIsKept() {
        val s = scene()
        val rig = s.rig
        val newer = newerAppsValue(s)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        val back = rig.r.server.itemRows.getValue(s.copyId)
        assertEquals(newer.formatVersion, back.formatVersion, "the newer value is put back under the copy's id")
        assertEquals(newer.blob, back.blob, "put back as it is")
        val kept = kept(s)
        assertEquals(1, kept.size, "the copy's own value is kept once: ${kept.map { it.itemId }}")
        assertEquals(ConflictCopy.id(rig.r.crypto, s.copyId, copyPutRev(s, newer.rev)), kept.single().itemId, "kept under the id derived from the copy and the revision of its put")
        val keptDoc = rig.open(kept.single())
        assertTrue(carriesLosingText(keptDoc), "the kept value is this device's copy")
        val file = keptDoc.attachments.single()
        assertTrue(FILE_PASSPORT.bytes.contentEquals(rig.plainOnServer(file)), "its file holds the copy's content")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertTrue(jobsLeft(s).isEmpty(), "every job ended")
    }

    /**
     * PROVES: a served value that is the live value of the item the copy was made from, apart from the mark and with its
     * files left out (another device's copy of the version the person still has), keeps nothing and says nothing.
     */
    @Test
    fun aServedValueThatIsTheLiveItemApartFromTheMark_keepsNothing() {
        val s = scene()
        val rig = s.rig
        assertNotNull(rig.r.cache.getItem(s.p.itemId), "rig: the item is held here")
        // The value this device saved, which the item still holds: the copy is made of it as flagged, its files left out.
        val live = s.p.winning
        rig.peerWrites(s.copyId, live.copy(name = "${live.name} (conflict 2026-12-01)", attachments = emptyList()))
        rig.r.server.itemRows[s.p.itemId] = rig.r.server.itemRows.getValue(s.p.itemId).copy(conflict = false)
        comesBack(s)
        assertPutOverTheOtherCopy(s)
        assertTrue(kept(s).isEmpty(), "nothing kept: ${kept(s).map { rig.open(it).name }}")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertTrue(rig.engine.notices().none { it.kind == savedOver }, "nothing said")
        assertTrue(jobsLeft(s).isEmpty(), "the job ended")
    }

    /**
     * PROVES: where the server answers conflict to every put, the sends end after one keep: the kept value's own put,
     * answered conflict over a value that differs and opens, ends as landed, nothing is kept from it, and one notice
     * names the kept value as saved.
     */
    @Test
    fun aServerThatAnswersConflictToEveryPut_endsTheSendsAfterOneKeep() {
        val s = scene()
        val rig = s.rig
        val edited = otherDeviceCopies(s).copy(notes = "edited on the other device")
        val rev = rig.peerWrites(s.copyId, edited).rev
        conflictEveryPut(s)
        comesBack(s, syncs = 4)
        val keepId = ConflictCopy.id(rig.r.crypto, s.copyId, copyPutRev(s, rev))
        val puts = putIds(s)
        assertEquals(listOf(s.copyId, keepId), puts.distinct(), "one keep, of the copy only: $puts")
        assertEquals(1, s.rig.r.server.pushes.flatten().count { it.op == MutationOp.PUT && it.itemId == keepId && it.baseItemRev == 0L }, "the kept value is put once: $puts")
        assertSendsEnd(s)
        assertTrue(jobsLeft(s).isEmpty(), "every job ended")
        val notes = rig.engine.notices().filter { it.kind == savedOver }
        assertEquals(1, notes.size, "said once: $notes")
        assertEquals(edited.name, notes.single().itemName, "the kept value's name as saved")
    }

    /**
     * PROVES: where the server answers conflict to every put, a copy moved off its id for a newer app's value is moved
     * once: its own put, answered conflict, ends as landed, and the sends end.
     */
    @Test
    fun aServerThatAnswersConflictToEveryPut_movesACopyOnce() {
        val s = scene()
        val rig = s.rig
        val newer = newerAppsValue(s)
        conflictEveryPut(s)
        comesBack(s, syncs = 4)
        val keepId = ConflictCopy.id(rig.r.crypto, s.copyId, copyPutRev(s, newer.rev))
        val puts = putIds(s)
        assertEquals(listOf(s.copyId, keepId), puts.distinct(), "one move, of the copy only: $puts")
        assertEquals(2, puts.count { it == s.copyId }, "the copy's put, then the newer value put back: $puts")
        assertEquals(1, s.rig.r.server.pushes.flatten().count { it.op == MutationOp.PUT && it.itemId == keepId && it.baseItemRev == 0L }, "the moved copy is put once: $puts")
        assertSendsEnd(s)
        assertTrue(jobsLeft(s).isEmpty(), "every job ended")
        assertEquals(1, rig.engine.notices().count { it.kind == savedOver }, "said once")
    }
}
