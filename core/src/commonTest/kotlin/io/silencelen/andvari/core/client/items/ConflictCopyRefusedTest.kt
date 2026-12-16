package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A conflict copy the server does not take: its put refused for the owner's room or for its files, its file upload
 * refused, a server fault, or no answer at all. Spec 03 section 5: a conflicting write is never rejected and dropped. So
 * while the refusal is one that can pass, until the copy has landed the conflict mark stays on the item, the losing
 * version stays on this device (waiting to be sent, or kept), nothing lands in the copy's place (not the losing text
 * without its files, not the winning value under the copy's name), and the person is told, by the engine's own state
 * ([ConflictCopyFilesSeam.toldCopyWaits]). Once a refusal that passes is over, the copy lands with files of its own and
 * only then the mark comes off.
 *
 * The error code decides, not the status. A refusal of the copy's put that the server repeats for as long as the copy is
 * sent as it is (`item_attachment_quota`: the server counts only the files a put names against its per-item ceiling, so
 * a copy of a version that already landed with the same files meets it only when that ceiling was lowered; and
 * `unknown_attachment` once the copy's files went up once more and it is answered again) is never waited on: the copy is
 * given up once, nothing of it is kept to send again, nothing of it is sent again, and the person is told once, in the
 * approved line that says the copy could not be saved and that the change is still in the item's history. Every copy
 * here is of a change made elsewhere, which the server keeps in the item's history.
 */
class ConflictCopyRefusedTest {
    private enum class Refusal(val passes: Boolean, val forGood: Boolean = false) {
        COPY_PUT_UNKNOWN_ATTACHMENT(false, forGood = true),
        COPY_PUT_ITEM_ATTACHMENT_QUOTA(false, forGood = true),
        COPY_PUT_QUOTA_EXCEEDED(false),
        FILE_UPLOAD_QUOTA_EXCEEDED(false),
        FILE_UPLOAD_SERVER_FAULT(true),
        COPY_PUSH_SERVER_FAULT(true),
        NO_ANSWER_AFTER_THE_CONFLICT(true),
    }

    /** The server refuses the copy of item [x] as [refusal] says, and takes everything else. */
    private fun arm(rig: ConflictFilesRig, x: String, refusal: Refusal) {
        val isCopy = { m: Mutation -> rig.isNewItemPut(m, x) }
        val s = rig.server
        when (refusal) {
            Refusal.COPY_PUT_UNKNOWN_ATTACHMENT -> s.refuseRow = { m -> if (isCopy(m)) WireErrors.UNKNOWN_ATTACHMENT else null }
            Refusal.COPY_PUT_ITEM_ATTACHMENT_QUOTA -> s.refuseRow = { m -> if (isCopy(m)) WireErrors.ITEM_ATTACHMENT_QUOTA else null }
            Refusal.COPY_PUT_QUOTA_EXCEEDED -> s.refuseRow = { m -> if (isCopy(m)) WireErrors.QUOTA_EXCEEDED else null }
            Refusal.FILE_UPLOAD_QUOTA_EXCEEDED -> s.refuseUpload = { itemId -> if (itemId != x) 413 to WireErrors.QUOTA_EXCEEDED else null }
            Refusal.FILE_UPLOAD_SERVER_FAULT -> s.refuseUpload = { itemId -> if (itemId != x) 503 to "unavailable" else null }
            Refusal.COPY_PUSH_SERVER_FAULT -> s.refusePush = { ms -> if (ms.any(isCopy)) 503 to "unavailable" else null }
            Refusal.NO_ANSWER_AFTER_THE_CONFLICT -> s.offlineAfterConflict = true
        }
    }

    private fun lift(rig: ConflictFilesRig) {
        rig.server.refuseRow = null
        rig.server.refuseUpload = null
        rig.server.refusePush = null
        rig.server.offlineAfterConflict = false
        rig.server.offline = false
    }

    /** While the copy has not landed: the mark stays, nothing stands in the copy's place, the losing version is here, the person is told. */
    private fun heldAndTold(p: PlayedConflict, why: String) {
        val rig = p.rig
        assertTrue(rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark stays while the copy has not landed ($why)")
        assertTrue(rig.liveRows().none { it.itemId != p.itemId }, "nothing landed in the copy's place: ${rig.liveRows().filter { it.itemId != p.itemId }.map { runCatching { rig.open(it).name }.getOrNull() }} ($why)")
        assertTrue(ConflictCopyFilesSeam.versionsKept(rig).any { carriesLosingText(it) }, "the losing version is kept on this device ($why)")
        assertTrue(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "the person is told the copy waits ($why)")
        assertWinnerKept(p, why)
    }

    /** Once the copy is given up: nothing of it is kept to send again (no version, no file body), and nothing says it waits. */
    private fun givenUp(p: PlayedConflict, why: String) {
        val rig = p.rig
        assertTrue(ConflictCopyFilesSeam.versionsKept(rig).none { carriesLosingText(it) }, "nothing of the copy waits once it is given up ($why)")
        assertTrue(ConflictCopyFilesSeam.fileBodiesKept(rig).isEmpty(), "no file body of the copy is kept once it is given up ($why)")
        assertFalse(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "no copy is said to wait once it is given up ($why)")
    }

    /** Where the server's trail records a put of the copy (a put of any item but [itemId]), in order. */
    private fun copyPuts(rig: ConflictFilesRig, itemId: String): List<Int> {
        val t = rig.server.trail
        return t.indices.filter { t[it].startsWith("put:") && !t[it].startsWith("put:$itemId:") }
    }

    /** Where the server's trail records an upload bound to the item [copyId], in order. */
    private fun uploadsFor(rig: ConflictFilesRig, copyId: String): List<Int> {
        val t = rig.server.trail
        return t.indices.filter { t[it].startsWith("upload:") && t[it].endsWith(":$copyId") }
    }

    @Test
    fun aCopyTheServerDoesNotTake_keepsTheMarkAndTheLosingVersion_andThePersonIsTold() {
        for (refusal in Refusal.entries.filter { !it.forGood }) {
            for (shape in listOf(ConflictShape.LOSER_ADDED_A_FILE, ConflictShape.BOTH_KEPT_THE_SAME_FILE)) {
                val why = "${refusal.name}, ${shape.name}"
                val p = playConflict(shape) { rig, x -> arm(rig, x, refusal) }
                p.rig.settle()
                heldAndTold(p, why)
                // Syncs go on and the refusal holds: still nothing dropped, nothing in its place, the mark still on.
                p.rig.settle(3)
                heldAndTold(p, "$why, later")
            }
        }
    }

    /**
     * PROVES: a copy whose put the server refuses for good is given up once. Refused `item_attachment_quota`, it is put
     * once and given up at that answer; refused `unknown_attachment`, its files go up once more, it is put a second time,
     * and given up at the second such answer. Then: nothing stands in the copy's place, the version saved here is kept,
     * nothing of the copy is kept on this device to send again (no version, no file body) and nothing says it waits;
     * later syncs send nothing of it (no put, no upload); the person is told once, in the approved line that says the
     * copy could not be saved and that the change is still in the item's history ([ConflictCopyFilesSeam.givenUpLine],
     * found among [ConflictCopyFilesSeam.linesSaid]); and after the refusal is lifted no copy lands: it was given up, not
     * left waiting. Whether the mark comes off at a give-up is not judged here.
     *
     * RED TODAY: nothing gives a copy up for a refusal of its put. Built to wait, as for a refusal that can pass (the
     * version kept, said to wait, and the copy put again at every sync): "nothing of the copy waits once it is given up"
     * fails.
     *
     * GREEN WITH: the copy's put answered `item_attachment_quota`, or `unknown_attachment` after its one re-upload, gives
     * the copy up: its job, its kept version and its kept bodies removed together, a notice that
     * [ConflictCopyFilesSeam.linesSaid] words as [ConflictCopyFilesSeam.givenUpLine] raised once, nothing of it sent again.
     */
    @Test
    fun aCopyPutRefusedForGood_isGivenUpOnce_saidOnce_andNothingOfItIsSentAgain() {
        for (refusal in Refusal.entries.filter { it.forGood }) {
            for (shape in listOf(ConflictShape.LOSER_ADDED_A_FILE, ConflictShape.BOTH_KEPT_THE_SAME_FILE)) {
                val why = "${refusal.name}, ${shape.name}"
                val p = playConflict(shape) { rig, x -> arm(rig, x, refusal) }
                val rig = p.rig
                val t = rig.server.trail
                rig.settle()
                assertTrue(copyPuts(rig, p.itemId).isNotEmpty(), "rig: the copy's put was sent and refused ($why): $t")
                assertTrue(rig.liveRows().none { it.itemId != p.itemId }, "nothing landed in the copy's place ($why)")
                assertWinnerKept(p, why)
                givenUp(p, why)

                // Sent as the error code says, then given up at that answer: nothing of it goes up or is put after it.
                val puts = copyPuts(rig, p.itemId)
                val copyId = t[puts.first()].split(":")[1]
                val ups = uploadsFor(rig, copyId)
                if (refusal == Refusal.COPY_PUT_UNKNOWN_ATTACHMENT) {
                    assertEquals(2, puts.size, "refused unknown_attachment, the copy is put once more after its files go up again, then given up ($why): $t")
                    val again = ups.filter { it > puts[0] }
                    assertEquals(p.losing.attachments.size, again.size, "each of the copy's files goes up once more, and only once, after the first refusal ($why): $t")
                    assertTrue(again.all { it < puts[1] }, "the files go up again before the copy's second put ($why): $t")
                } else {
                    assertEquals(1, puts.size, "refused for good, the copy is put once and given up at that answer ($why): $t")
                    assertTrue(ups.none { it > puts[0] }, "nothing of the copy goes up after it is given up ($why): $t")
                }
                val putsAtGiveUp = puts.size
                val upsAtGiveUp = ups.size

                rig.settle(3)
                assertEquals(putsAtGiveUp, copyPuts(rig, p.itemId).size, "a copy given up is never put again ($why): $t")
                assertEquals(upsAtGiveUp, uploadsFor(rig, copyId).size, "nor are its files uploaded again ($why): $t")
                givenUp(p, "$why, later")
                val line = assertNotNull(ConflictCopyFilesSeam.givenUpLine(BASE_DOC.name), "the given-up line exists in the approved wording ($why)")
                val said = ConflictCopyFilesSeam.linesSaid(rig.engine, rig.shared)
                assertEquals(1, said.count { it == line }, "the person is told once that the copy could not be saved ($why): $said")

                lift(rig)
                rig.settle()
                assertEquals(putsAtGiveUp, copyPuts(rig, p.itemId).size, "no put of the copy after the lift: it was given up, not left waiting ($why): $t")
                assertTrue(rig.liveRows().none { it.itemId != p.itemId }, "no copy lands after the lift ($why)")
                assertWinnerKept(p, "$why, after the lift")
            }
        }
    }

    @Test
    fun onceAPassingRefusalIsOver_theCopyLandsWithFilesOfItsOwn_andOnlyThenTheMarkComesOff() {
        for (refusal in Refusal.entries.filter { it.passes }) {
            for (shape in listOf(ConflictShape.LOSER_ADDED_A_FILE, ConflictShape.BOTH_KEPT_THE_SAME_FILE, ConflictShape.WINNER_REMOVED_A_FILE)) {
                val why = "${refusal.name}, ${shape.name}"
                val p = playConflict(shape) { rig, x -> arm(rig, x, refusal) }
                p.rig.settle()
                // Whether the person is told is the test above's; here what the server holds before and after.
                assertTrue(p.rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark stays while the copy has not landed ($why)")
                assertTrue(p.rig.liveRows().none { it.itemId != p.itemId }, "nothing landed in the copy's place ($why)")
                lift(p.rig)
                p.rig.settle()
                val copy = assertCopyLanded(p, p.losingPlain, expectLosing = true, why = why)
                assertWinnerKept(p, why)
                assertFalse(p.rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark is cleared once the copy landed ($why)")
                val t = p.rig.server.trail
                assertTrue(t.indexOf("put:${copy.itemId}:applied") in 0 until t.indexOf("unmarked:${p.itemId}"), "the mark came off after the copy was applied ($why): $t")
            }
        }
    }

    /**
     * A refusal that lasts past the server's sweep. The copy is refused; two days pass on the server's clock and its sweep
     * runs, which takes every original file only the losing version named (bound to the item, which no longer names it)
     * and every upload made for the copy that never landed. The device kept the losing version's file bytes at rest,
     * sealed ([ConflictCopyFilesSeam.fileBodiesKept]: present, and no plaintext in them), and uploads the copy's files from
     * those once the refusal is over: the copy lands with every file byte for byte the losing version's, in the same
     * session and after a restart.
     */
    @Test
    fun aRefusalThatOutlastsTheSweep_losesNoFile_theCopyLandsFromTheBytesThisDeviceKept() {
        val refusals = listOf(Refusal.COPY_PUT_QUOTA_EXCEEDED, Refusal.FILE_UPLOAD_QUOTA_EXCEEDED, Refusal.COPY_PUSH_SERVER_FAULT)
        for (restart in listOf(false, true)) {
            for (refusal in refusals) {
                for (shape in listOf(ConflictShape.LOSER_ADDED_A_FILE, ConflictShape.WINNER_REMOVED_A_FILE)) {
                    val why = "${refusal.name}, ${shape.name}${if (restart) ", after a restart" else ""}"
                    val p = playConflict(shape) { rig, x -> arm(rig, x, refusal) }
                    val rig = p.rig
                    rig.settle()
                    assertTrue(rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark stays while the copy has not landed ($why)")
                    assertTrue(rig.liveRows().none { it.itemId != p.itemId }, "nothing landed in the copy's place ($why)")

                    val loserOnly = p.losing.attachments.filter { l -> p.winning.attachments.none { it.id == l.id } }
                    assertTrue(loserOnly.isNotEmpty(), "this shape has a file only the losing version names ($why)")
                    val kept = ConflictCopyFilesSeam.fileBodiesKept(rig)
                    assertTrue(kept.isNotEmpty(), "the losing version's file bytes are kept on this device while the copy waits ($why)")
                    for ((name, plain) in p.losingPlain) {
                        assertTrue(kept.none { rig.holdsPlain(it, plain) }, "$name is kept sealed, never as plaintext ($why)")
                    }

                    rig.r.now += 2 * ConflictFilesRig.DAY_MS
                    val gone = rig.server.sweepAsTheServerDoes()
                    for (ref in loserOnly) assertTrue(ref.id in gone, "${ref.name}: the server's original is swept, so nothing can be read back from it ($why)")
                    assertTrue(rig.liveRows().none { it.itemId != p.itemId }, "still nothing in the copy's place ($why)")

                    if (restart) rig.restart()
                    lift(rig)
                    rig.settle(3)
                    val copy = assertCopyLanded(p, p.losingPlain, expectLosing = true, why = why)
                    assertWinnerKept(p, why)
                    assertFalse(rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark is cleared once the copy landed ($why)")
                    val t = rig.server.trail
                    assertTrue(t.indexOf("put:${copy.itemId}:applied") in 0 until t.indexOf("unmarked:${p.itemId}"), "the mark came off after the copy was applied ($why): $t")

                    // And the copy's own files outlive the next sweep too.
                    rig.r.now += 2 * ConflictFilesRig.DAY_MS
                    rig.server.sweepAsTheServerDoes()
                    for (ref in rig.open(rig.r.server.itemRows.getValue(copy.itemId)).attachments) {
                        assertContentEquals(p.losingPlain.getValue(ref.name), rig.plainOnServer(ref), "${ref.name} of the copy is still on the server and opens ($why)")
                    }
                }
            }
        }
    }

    @Test
    fun onADeviceWhoseQueueDiesWithTheSession_aRefusedCopyIsStillHeldAndTold() {
        for (refusal in listOf(Refusal.NO_ANSWER_AFTER_THE_CONFLICT)) {
            val why = "${refusal.name}, queue in memory"
            val p = playConflict(ConflictShape.LOSER_ADDED_A_FILE, ConflictFilesRig(durable = false)) { rig, x -> arm(rig, x, refusal) }
            p.rig.settle()
            heldAndTold(p, why)
        }
    }

    /**
     * A flagged row's copy is made by a device that never held the change it keeps, from the item's history: it says
     * nothing of that copy in any state (waiting, landed or given up); the device whose save displaced the change tells
     * the person.
     */
    @Test
    fun aFlaggedRowWhoseCopyIsRefused_staysMarked_andNothingStandsInItsPlace() {
        for (refusal in listOf(Refusal.FILE_UPLOAD_QUOTA_EXCEEDED, Refusal.COPY_PUSH_SERVER_FAULT)) {
            val why = "${refusal.name}, flagged row"
            val rig = ConflictFilesRig()
            val x = rig.r.id()
            val files = listOf(rig.peerFile(x, FILE_PASSPORT))
            rig.peerWrites(x, BASE_DOC.copy(attachments = files))
            rig.settle(1)
            val kinds = { rig.engine.notices().filter { it.vaultId == rig.shared }.map { it.kind } }
            val kindsBefore = kinds()
            // A co-writer's change (with a file of its own), which this device never pulls, displaced by another device's
            // put that won and never made the copy: the row marked, the co-writer's change kept in the item's history.
            rig.peerWrites(x, LOSING_DOC.copy(attachments = files + rig.peerFile(x, FILE_RECEIPT, ageMs = 0)))
            rig.peerWrites(x, WINNING_DOC.copy(attachments = files), conflict = true)
            arm(rig, x, refusal)
            rig.settle(3)
            assertTrue(rig.r.server.itemRows.getValue(x).conflict, "the mark stays while the copy has not landed ($why)")
            assertTrue(rig.liveRows().none { it.itemId != x }, "nothing landed in the copy's place ($why)")
            assertFalse(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "nothing says the copy waits: a flagged row's copy says nothing ($why)")
            assertTrue(ConflictCopyFilesSeam.linesSaid(rig.engine, rig.shared).isEmpty(), "no line about the copy ($why): ${ConflictCopyFilesSeam.linesSaid(rig.engine, rig.shared)}")
            assertEquals(kindsBefore, kinds(), "no notice for the vault that was not there before ($why)")
            assertTrue(files.all { it.id in rig.r.server.attachments }, "the item's files are untouched ($why)")
        }
    }
}
