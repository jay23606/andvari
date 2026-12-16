package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.ItemUpload
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A conflict over an item with files (spec 03 §5, §9; spec 02 §6, §7): the conflict copy is a new item, and the server
 * takes a put only when every file it names is bound to that same item. So the copy carries each file of the version it
 * keeps under a fresh id, uploaded bound to the copy, as a copy into another vault does: read from the original, sealed
 * under a fresh key, uploaded, and only then the copy is put; the conflict mark comes off only after the copy landed
 * (spec 03 §5: a write is never rejected and dropped). The winning item keeps its own files.
 *
 * Over the real item engine and [BoundFilesServer], which keeps the real server's file rules (a file named by a put must
 * be bound to that put's item; the hourly sweep removes an upload its item no longer names after a day).
 */
class ConflictCopyFilesTest {
    private val all = ConflictShape.entries

    // ==== the copy from the displaced value (the device whose save won) ====

    @Test
    fun aConflictOverAnItemWithFiles_landsTheLosingVersionAsACopyWithFilesOfItsOwn_andTheWinnerKeepsItsFiles() {
        for (shape in all) {
            val p = playConflict(shape)
            p.rig.settle()
            val why = shape.name
            assertCopyLanded(p, p.losingPlain, expectLosing = true, why = why)
            assertWinnerKept(p, why)
            assertFalse(p.rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark is cleared once the copy landed ($why)")
            assertTrue(p.rig.engine.notices().none { it.kind == ItemNotice.WRITE_REJECTED }, "nothing was refused: ${p.rig.engine.notices().map { it.kind }} ($why)")
            assertTrue(p.rig.engine.openRefusedChanges().isEmpty(), "nothing is kept as refused ($why)")
            assertTrue(p.rig.r.cache.pending().isEmpty(), "nothing waits ($why)")
        }
    }

    @Test
    fun theCopysFilesAreReadAndUploadedBeforeItsPut_andTheMarkComesOffOnlyAfterIt() {
        for (shape in all) {
            val p = playConflict(shape)
            p.rig.settle()
            val why = shape.name
            val copy = assertCopyLanded(p, p.losingPlain, expectLosing = true, why = why)
            assertCopyOrder(p, copy, p.losing, why)
            // A file of the original that only the losing version named is still on the server when the copy is put, and
            // after it: this device takes nothing away (the server's sweep is the only thing that removes it, later).
            for (ref in p.losing.attachments) assertNotNull(p.rig.r.server.attachments[ref.id], "${ref.name}: the original is not removed by this device ($why)")
        }
    }

    @Test
    fun theFileOnlyTheLosingVersionNamed_staysOnTheServerUntilItsSweep_andItsCopyOutlivesIt() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE)
        p.rig.settle()
        val copy = assertCopyLanded(p, p.losingPlain, expectLosing = true, why = "winner removed a file")
        val only = p.losing.attachments.single { l -> p.winning.attachments.none { it.id == l.id } }
        assertEquals(FILE_LEASE.name, only.name)
        assertNotNull(p.rig.r.server.attachments[only.id], "the original that only the losing version named is not removed by this device")
        val t = p.rig.server.trail
        val ownCopy = p.rig.open(copy).attachments.single { it.name == FILE_LEASE.name }
        assertTrue(t.indexOf("download:${only.id}") in 0 until t.indexOf("upload:${ownCopy.id}:${copy.itemId}"), "read before its copy went up: $t")

        p.rig.r.now += FakeItemServer.ORPHAN_TTL_MS + ConflictFilesRig.HOUR_MS
        val gone = p.rig.server.sweepAsTheServerDoes()
        assertTrue(only.id in gone, "the original no live item names goes at the sweep, as the server's rule says")
        assertContentEquals(FILE_LEASE.bytes, p.rig.plainOnServer(ownCopy), "the copy's own file stays and opens")
        assertTrue(p.rig.open(p.rig.r.server.itemRows.getValue(copy.itemId)).attachments.all { it.id !in gone }, "nothing the copy names was swept")
    }

    @Test
    fun aDayAfterTheCopyLanded_theServersSweepLeavesEveryFileOfBothVersions_andEachOpens() {
        for (shape in all) {
            val p = playConflict(shape)
            p.rig.settle()
            val why = shape.name
            val copy = assertCopyLanded(p, p.losingPlain, expectLosing = true, why = why)
            p.rig.r.now += FakeItemServer.ORPHAN_TTL_MS + ConflictFilesRig.HOUR_MS
            p.rig.server.sweepAsTheServerDoes()

            val copyDoc = p.rig.open(p.rig.r.server.itemRows.getValue(copy.itemId))
            val winnerDoc = p.rig.open(p.rig.r.server.itemRows.getValue(p.itemId))
            assertEquals(p.losingPlain.keys.sorted(), copyDoc.attachments.map { it.name }.sorted(), why)
            assertEquals(p.winningPlain.keys.sorted(), winnerDoc.attachments.map { it.name }.sorted(), why)
            for ((doc, plain) in listOf(copyDoc to p.losingPlain, winnerDoc to p.winningPlain)) {
                for (ref in doc.attachments) {
                    assertContentEquals(plain.getValue(ref.name), p.rig.plainOnServer(ref), "${ref.name} is still on the server and opens ($why)")
                    val opened = runBlocking { p.rig.engine.downloadAttachment(ref) }.ok()
                    assertContentEquals(plain.getValue(ref.name), opened, "${ref.name} opens on this device ($why)")
                }
            }
        }
    }

    @Test
    fun aConflictWhoseAnswerLeftOutTheDisplacedValue_readsItFromTheHistory_andTheCopyStillCarriesItsFiles() {
        for (shape in listOf(ConflictShape.LOSER_ADDED_A_FILE, ConflictShape.BOTH_KEPT_THE_SAME_FILE)) {
            val why = "${shape.name}, from history"
            // The server leaves the displaced row out of its answer (spec 03 §5, past the answer's limits): it is read
            // from the item's history, whose versions carry no file ids; the document still names its files.
            val p = playConflict(shape) { rig, _ -> rig.r.server.omitServerItems = true }
            p.rig.settle()
            val copy = assertCopyLanded(p, p.losingPlain, expectLosing = true, why = why)
            assertWinnerKept(p, why)
            assertFalse(p.rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark is cleared once the copy landed ($why)")
            assertCopyOrder(p, copy, p.losing, why)
        }
    }

    // ==== the copy from the flagged row (a device that never held the losing value) ====

    @Test
    fun aFlaggedRowWithFiles_getsACopyWithFilesOfItsOwn_andIsUnmarkedOnlyAfterIt() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        val passport = rig.peerFile(x, FILE_PASSPORT)
        rig.peerWrites(x, BASE_DOC.copy(attachments = listOf(passport)))
        runBlocking { rig.engine.sync().ok() }
        // A co-writer's change (its text, the passport kept, a receipt added) lands, and this device never pulls it.
        val receipt = rig.peerFile(x, FILE_RECEIPT, ageMs = 0)
        val displaced = LOSING_DOC.copy(attachments = listOf(passport, receipt))
        rig.peerWrites(x, displaced)
        // Another device's put, made from the revision before it, won the conflict over it, and that device never made the
        // copy: the server holds its value, marked, and keeps the co-writer's change in the item's history as the version
        // it displaced, as the real server does.
        val files = listOf(passport, rig.peerFile(x, FILE_LEASE, ageMs = 0))
        val flagged = WINNING_DOC.copy(attachments = files)
        rig.peerWrites(x, flagged, conflict = true)
        val displacedPlain = mapOf(FILE_PASSPORT.name to FILE_PASSPORT.bytes, FILE_RECEIPT.name to FILE_RECEIPT.bytes)
        val flaggedPlain = mapOf(FILE_PASSPORT.name to FILE_PASSPORT.bytes, FILE_LEASE.name to FILE_LEASE.bytes)
        val stored = files.associate { it.id to rig.r.server.attachments.getValue(it.id).copyOf() }
        rig.settle()

        val p = PlayedConflict(rig, x, displaced, flagged, displacedPlain, flaggedPlain, (files + receipt).mapTo(HashSet()) { it.id }, stored)
        // The copy holds the version the conflict displaced, read from the item's history, never the marked value.
        val copy = assertCopyLanded(p, displacedPlain, expectLosing = true, why = "flagged row")
        for (ref in rig.open(copy).attachments) {
            for (src in displaced.attachments) {
                assertFalse(
                    ref.id == Bytes.uuidV4FromBytes(rig.r.crypto.sha256("conflict-file|${copy.itemId}|${src.id}".encodeToByteArray())),
                    "${ref.name}: an id of this copy's own, never the one the device that pushed the change derives for its copy (flagged row)",
                )
            }
        }
        assertWinnerKept(p, "flagged row")
        assertFalse(rig.r.server.itemRows.getValue(x).conflict, "the mark is cleared once the copy landed")
        assertCopyOrder(p, copy, displaced, "flagged row")
        assertTrue(rig.engine.notices().none { it.kind == ItemNotice.WRITE_REJECTED }, "nothing was refused: ${rig.engine.notices().map { it.kind }}")
    }

    /**
     * A flagged row that names no file gets its copy as a row with files does: from the version the mark displaced, the
     * newest version the item's history keeps below the marked revision (here a co-writer's change that this device never
     * pulled). The copy carries that version's text: never the flagged value, which the item keeps, and never the base this
     * device held before the mark. The mark comes off only after the copy landed.
     */
    @Test
    fun aFlaggedRowWithNoFiles_getsACopyOfTheVersionItsMarkDisplaced_andIsUnmarkedOnlyAfterIt() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        // A co-writer's change (its text, no file) lands, and this device never pulls it.
        rig.peerWrites(x, LOSING_DOC)
        // Another device's put, made from the revision this device pulled, won the conflict over that change, and that
        // device never made the copy: the server holds its value, marked, and keeps the change in the item's history as the
        // version it displaced, as the real server does.
        rig.peerWrites(x, WINNING_DOC, conflict = true)
        rig.settle()

        val others = rig.liveRows().filter { it.itemId != x }
        assertEquals(1, others.size, "one copy")
        val copy = rig.open(others.single())
        assertTrue(copy.name.startsWith("${BASE_DOC.name} (conflict "), "the copy is named as a conflict copy: ${copy.name}")
        assertTrue(carriesLosingText(copy), "the copy carries the text of the version the mark displaced: ${copy.login}, notes ${copy.notes}")
        assertEquals(LOSING_DOC.login, copy.login, "the copy carries the login of the version the mark displaced")
        assertEquals(LOSING_DOC.notes, copy.notes, "the copy carries the notes of the version the mark displaced")
        assertFalse(carriesWinningText(copy), "the copy never carries the flagged value")
        assertNotEquals(BASE_DOC.notes, copy.notes, "the copy never carries the notes of the base this device held before the mark")
        assertTrue(copy.attachments.isEmpty() && others.single().attachmentIds.isEmpty(), "the copy names no file")
        assertTrue(carriesWinningText(rig.open(rig.r.server.itemRows.getValue(x))), "the item keeps the flagged value")
        assertFalse(rig.r.server.itemRows.getValue(x).conflict, "the mark is cleared")
        val t = rig.server.trail
        assertTrue(t.indexOf("put:${others.single().itemId}:${MutationStatus.APPLIED}") in 0 until t.indexOf("unmarked:$x"), "the mark came off only after the copy was applied: $t")
    }

    /**
     * Only where the server answers the history read and keeps no version below the mark does a flagged row's copy carry
     * the flagged value, its text only. The same row as the test above, with the item's history emptied before this device
     * pulls it.
     */
    @Test
    fun aFlaggedRowWithNoFiles_whoseHistoryKeepsNoVersionBelowTheMark_getsACopyOfTheFlaggedText_andIsUnmarkedOnlyAfterIt() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        rig.peerWrites(x, WINNING_DOC, conflict = true)
        // The item's history keeps no version below the mark: the server answers its read with an empty list.
        rig.r.server.versions.remove(x)
        rig.settle()

        val others = rig.liveRows().filter { it.itemId != x }
        assertEquals(1, others.size, "one copy")
        val copy = rig.open(others.single())
        assertTrue(copy.name.startsWith("${BASE_DOC.name} (conflict "), "the copy is named as a conflict copy: ${copy.name}")
        assertEquals(WINNING_DOC.login, copy.login, "the copy carries the flagged value's login")
        assertEquals(WINNING_DOC.notes, copy.notes, "the copy carries the flagged value's notes")
        assertTrue(copy.attachments.isEmpty() && others.single().attachmentIds.isEmpty(), "text only: the copy names no file")
        assertTrue(carriesWinningText(rig.open(rig.r.server.itemRows.getValue(x))), "the item keeps the flagged value")
        assertFalse(rig.r.server.itemRows.getValue(x).conflict, "the mark is cleared")
        val t = rig.server.trail
        assertTrue(t.indexOf("put:${others.single().itemId}:${MutationStatus.APPLIED}") in 0 until t.indexOf("unmarked:$x"), "the mark came off only after the copy was applied: $t")
    }

    /**
     * A flagged row that names no file, whose history read fails (no answer, or answered 503, 404 or 403), gets no copy:
     * nothing stands beside the item, no put of a copy is sent, and the mark stays for a later pull. Once the history is
     * served, a later pull makes one copy carrying the text of the version the mark displaced, and only then is the mark
     * cleared. Each kind of failure in a fresh rig.
     */
    @Test
    fun aFlaggedRowWithNoFiles_whoseHistoryReadFails_getsNoCopyAndStaysMarked_andALaterPullMakesTheCopy() {
        for (fault in listOf("no answer", "503", "404", "403")) {
            val why = "history read: $fault"
            val rig = ConflictFilesRig()
            val x = rig.r.id()
            rig.peerWrites(x, BASE_DOC)
            runBlocking { rig.engine.sync().ok() }
            // A co-writer's change this device never pulls, displaced by another device's put that never made the copy.
            rig.peerWrites(x, LOSING_DOC)
            rig.peerWrites(x, WINNING_DOC, conflict = true)
            when (fault) {
                "no answer" -> rig.server.historyUnreachable = true
                "503" -> rig.server.historyFault = 503 to "unavailable"
                "404" -> rig.server.historyFault = 404 to WireErrors.NOT_FOUND
                else -> rig.server.historyFault = 403 to WireErrors.NO_GRANT
            }
            rig.settle()
            assertTrue(rig.liveRows().none { it.itemId != x }, "no copy while the history read fails ($why): ${rig.server.trail}")
            assertTrue(rig.r.server.itemRows.getValue(x).conflict, "the mark stays for a later pull ($why)")
            assertTrue(rig.server.trail.none { it.startsWith("put:") && !it.startsWith("put:$x:") }, "no put of a copy was sent ($why): ${rig.server.trail}")
            assertTrue(rig.server.trail.any { it.startsWith("refused-versions:$x:") }, "this device asked for the item's history ($why): ${rig.server.trail}")

            rig.server.historyUnreachable = false
            rig.server.historyFault = null
            rig.settle()
            val others = rig.liveRows().filter { it.itemId != x }
            assertEquals(1, others.size, "one copy once the history is served ($why)")
            val copy = rig.open(others.single())
            assertTrue(carriesLosingText(copy), "the copy carries the text of the version the mark displaced ($why): ${copy.login}, notes ${copy.notes}")
            assertTrue(copy.attachments.isEmpty() && others.single().attachmentIds.isEmpty(), "the copy names no file ($why)")
            assertFalse(rig.r.server.itemRows.getValue(x).conflict, "the mark is cleared once the copy landed ($why)")
            val t = rig.server.trail
            assertTrue(t.indexOf("put:${others.single().itemId}:${MutationStatus.APPLIED}") in 0 until t.indexOf("unmarked:$x"), "the mark came off only after the copy was applied ($why): $t")
        }
    }

    // ==== controls: green today; a red control means the rig is wrong, not the product ====

    @Test
    fun control_aConflictOverAnItemWithNoFiles_stillMakesItsCopy_andClearsTheMark() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        rig.peerWrites(x, LOSING_DOC)
        runBlocking { rig.engine.save(x, WINNING_DOC, rig.shared) }
        rig.settle()

        val others = rig.liveRows().filter { it.itemId != x }
        assertEquals(1, others.size, "one copy")
        val copy = rig.open(others.single())
        assertTrue(copy.name.startsWith("${BASE_DOC.name} (conflict "), copy.name)
        assertTrue(carriesLosingText(copy), "the copy keeps the losing version")
        assertTrue(copy.attachments.isEmpty())
        assertTrue(carriesWinningText(rig.open(rig.r.server.itemRows.getValue(x))))
        assertFalse(rig.r.server.itemRows.getValue(x).conflict, "the mark is cleared")
        val t = rig.server.trail
        assertTrue(t.indexOf("put:${others.single().itemId}:${MutationStatus.APPLIED}") in 0 until t.indexOf("unmarked:$x"), t.toString())
        assertTrue(rig.engine.notices().none { it.kind == ItemNotice.WRITE_REJECTED })
    }

    @Test
    fun control_aSaveThatConflictsWithNothing_sendsItsFilesBoundToItsOwnItem_andMakesNoCopy() {
        val rig = ConflictFilesRig()
        val ref = AttachmentRef(rig.r.id(), FILE_RECEIPT.name, FILE_RECEIPT.bytes.size.toLong(), Bytes.toB64(rig.r.crypto.randomBytes(32)))
        val saved = runBlocking { rig.engine.save(null, WINNING_DOC.copy(attachments = listOf(ref)), rig.shared, uploads = listOf(NewAttachment(ref, FILE_RECEIPT.bytes.copyOf()))) }.ok()
        rig.settle()
        val row = rig.r.server.itemRows.getValue(saved.itemId)
        assertEquals(listOf(ref.id), row.attachmentIds)
        assertEquals(saved.itemId, rig.server.bound[ref.id]?.itemId, "bound to its own item")
        assertContentEquals(FILE_RECEIPT.bytes, rig.plainOnServer(ref))

        // An edit from the revision the server holds, adding a second file: applied, no copy, nothing read back.
        val more = AttachmentRef(rig.r.id(), FILE_LEASE.name, FILE_LEASE.bytes.size.toLong(), Bytes.toB64(rig.r.crypto.randomBytes(32)))
        runBlocking { rig.engine.save(saved.itemId, WINNING_DOC.copy(attachments = listOf(ref, more)), rig.shared, uploads = listOf(NewAttachment(more, FILE_LEASE.bytes.copyOf()))) }.ok()
        rig.settle()
        assertEquals(listOf(saved.itemId), rig.liveRows().map { it.itemId }, "no copy of anything")
        assertEquals(listOf(ref.id, more.id), rig.r.server.itemRows.getValue(saved.itemId).attachmentIds)
        assertEquals(saved.itemId, rig.server.bound[more.id]?.itemId, "bound to its own item")
        assertTrue(rig.server.trail.none { it.startsWith("download:") }, "nothing was read back: ${rig.server.trail}")
    }

    /**
     * The rig's own check, so these tests cannot pass on a lax server: a put naming a file bound to another item is refused
     * `attachment_mismatch`, as the real server refuses it, where the scripted server alone takes it.
     */
    @Test
    fun rig_refusesAPutNamingAFileBoundToAnotherItem_whereTheScriptedServerAloneTakesIt() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        val y = rig.r.id()
        val file = rig.peerFile(x, FILE_PASSPORT)
        rig.peerWrites(x, BASE_DOC.copy(attachments = listOf(file)))
        rig.peerWrites(y, BASE_DOC.copy(name = "Other"))
        val upload: ItemUpload = rig.r.codec.seal(rig.r.sharedKey, rig.shared, y, BASE_DOC.copy(name = "Other", attachments = listOf(file)))
        assertEquals(listOf(file.id), upload.attachmentIds)
        val put = Mutation(rig.r.id(), MutationOp.PUT, y, rig.shared, rig.r.server.itemRows.getValue(y).rev, upload)

        val answer = runBlocking { rig.server.push(listOf(put)) }
        val result = assertNotNull((answer as? WireResult.Ok)?.value, "answered: $answer").results.single()
        assertEquals(MutationStatus.REJECTED, result.status)
        assertEquals(WireErrors.ATTACHMENT_MISMATCH, result.reason)

        val lax = FakeItemServer()
        lax.checkAttachmentRefs = true
        lax.attachments[file.id] = rig.r.server.attachments.getValue(file.id).copyOf()
        val laxAnswer = runBlocking { lax.push(listOf(put.copy(baseItemRev = 0))) }
        val laxResult = assertNotNull((laxAnswer as? WireResult.Ok)?.value, "answered: $laxAnswer").results.single()
        assertEquals(MutationStatus.APPLIED, laxResult.status, "the scripted server alone takes it: the rig is what makes these tests mean something")
    }
}
