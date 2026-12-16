package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A conflict copy of an item with files that can never be sent as it is (spec 03 §5, §9): a source file that downloads
 * and does not open is counted per separate sync and, after its 3rd failed sync, the copy lands without it; a copy whose
 * vault is now reader-only or gone for this account, whose record no longer opens, or whose kept version no longer opens
 * under the key held for its vault, is given up once, its record and bodies removed. A fault, or a key not held, waits.
 * Each copy and notice carries its road: push (a push answer) or flagged (a flagged row with no push answer).
 *
 * Every push case plays [ConflictShape.WINNER_REMOVED_A_FILE]: the losing version names the passport and the lease.
 */
class ConflictCopyGiveUpTest {
    private fun losingRef(rig: ConflictFilesRig, x: String, name: String): AttachmentRef =
        rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == name }

    private fun of(rig: ConflictFilesRig, kind: String): List<ItemNotice> = rig.engine.notices().filter { it.kind == kind }

    /** The file [ref] on the server with one byte changed: it downloads whole and does not open. */
    private fun spoil(rig: ConflictFilesRig, ref: AttachmentRef) {
        val body = rig.r.server.attachments.getValue(ref.id).copyOf()
        body[body.size - 1] = (body[body.size - 1].toInt() xor 0x5a).toByte()
        rig.r.server.attachments[ref.id] = body
    }

    private fun copies(rig: ConflictFilesRig, itemId: String) = rig.liveRows().filter { it.itemId != itemId }

    private fun jobRecords(rig: ConflictFilesRig) = rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)

    private fun leaseFaults(rig: ConflictFilesRig, x: String) {
        val lease = losingRef(rig, x, FILE_LEASE.name)
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
    }

    /** One given-up notice, with [reason] and [road], the record and bodies gone, no copy, and said once only. */
    private fun givenUpOnce(p: PlayedConflict, reason: String, road: String?, why: String) {
        val rig = p.rig
        val said = of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP)
        assertEquals(1, said.size, "one notice ($why): $said")
        assertEquals(reason, said.single().reason, "its reason ($why)")
        assertEquals(road, said.single().road, "its road ($why)")
        assertTrue(said.single().copyId != null, "it names the copy ($why)")
        assertTrue(jobRecords(rig).isEmpty(), "the job's record is removed ($why)")
        assertTrue(ConflictCopyFilesSeam.fileBodiesKept(rig).isEmpty(), "its kept bodies are removed ($why)")
        assertTrue(copies(rig, p.itemId).isEmpty(), "no copy landed ($why)")
        assertFalse(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "nothing is said to wait any more ($why)")
        rig.settle(2)
        assertEquals(1, of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).size, "said once, not again at later syncs ($why)")
        assertTrue(copies(rig, p.itemId).isEmpty(), "no copy is made again later ($why)")
    }

    @Test
    fun aSourceFileThatDoesNotOpen_landsWithoutIt_onTheThirdFailedSync_notBefore() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> spoil(rig, losingRef(rig, x, FILE_LEASE.name)) }
        val rig = p.rig
        // The save's own run is the first failed sync, the next sync the second.
        rig.settle(1)
        assertTrue(copies(rig, p.itemId).isEmpty(), "no copy after two failed syncs")
        assertTrue(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "the copy is said to wait")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT).isEmpty(), "nothing said of a left-out file yet")
        rig.settle(1)
        assertCopyLanded(p, mapOf(FILE_PASSPORT.name to FILE_PASSPORT.bytes), expectLosing = true, why = "third failed sync")
        val said = of(rig, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT)
        assertEquals(1, said.size, "one notice: $said")
        assertEquals(listOf(FILE_LEASE.name), said.single().unopenableNames, "named as not opening")
        assertEquals(emptyList(), said.single().fileNames, "none the server no longer holds")
        assertEquals(1, said.single().count)
        assertEquals(ItemNotice.ROAD_PUSH, said.single().road, "the push road")
        rig.settle(2)
        assertEquals(1, of(rig, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT).size, "said once")
    }

    @Test
    fun aRestartKeepsTheFailCount() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> spoil(rig, losingRef(rig, x, FILE_LEASE.name)) }
        val rig = p.rig
        rig.settle(1)
        assertTrue(copies(rig, p.itemId).isEmpty(), "no copy after two failed syncs")
        rig.restart()
        rig.settle(1)
        assertCopyLanded(p, mapOf(FILE_PASSPORT.name to FILE_PASSPORT.bytes), expectLosing = true, why = "third failed sync, after a restart")
        assertEquals(listOf(FILE_LEASE.name), of(rig, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT).single().unopenableNames)
    }

    @Test
    fun aGoneFileAndAnUnopenableFileInOneCopy_giveOneNoticeWithBothLists() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            spoil(rig, losingRef(rig, x, FILE_PASSPORT.name))
            val lease = losingRef(rig, x, FILE_LEASE.name)
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 403 to WireErrors.NO_GRANT else null }
        }
        val rig = p.rig
        rig.settle(2)
        val copy = copies(rig, p.itemId)
        assertEquals(1, copy.size, "the copy landed")
        assertTrue(rig.open(copy.single()).attachments.isEmpty(), "with neither file")
        assertTrue(carriesLosingText(rig.open(copy.single())), "with its text")
        val said = of(rig, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT)
        assertEquals(1, said.size, "ONE notice: $said")
        assertEquals(listOf(FILE_LEASE.name), said.single().fileNames, "gone")
        assertEquals(listOf(FILE_PASSPORT.name), said.single().unopenableNames, "unopenable")
        assertEquals(2, said.single().count)
    }

    @Test
    fun aFaultStillWaits_andIsNeverGivenUp() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        val rig = p.rig
        rig.settle(5)
        assertTrue(copies(rig, p.itemId).isEmpty(), "no copy")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "never given up")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT).isEmpty(), "nothing left out")
        assertEquals(1, jobRecords(rig).size, "the job is kept")
        val waits = of(rig, ItemNotice.CONFLICT_COPY_WAITS)
        assertEquals(listOf(ItemNotice.ROAD_PUSH), waits.map { it.road }, "said to wait, on the push road")
    }

    @Test
    fun aReaderOnlyVault_givesUpOnce_andRemovesTheRecord() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        val rig = p.rig
        assertEquals(1, jobRecords(rig).size, "the job waits")
        rig.r.keys.put(rig.shared, rig.r.sharedKey, VaultAccess.ROLE_READER)
        rig.settle(1)
        givenUpOnce(p, ItemNotice.GIVEN_UP_READER, ItemNotice.ROAD_PUSH, "reader-only")
        assertEquals(BASE_DOC.name, of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).single().itemName, "the item's name")
    }

    @Test
    fun aGoneVault_givesUpOnce_andRemovesTheRecord() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        val rig = p.rig
        rig.r.keys.depart(rig.shared, VaultDeparture.REMOVED)
        rig.settle(1)
        givenUpOnce(p, ItemNotice.GIVEN_UP_GONE, ItemNotice.ROAD_PUSH, "gone")
    }

    @Test
    fun aRecordThatNoLongerOpens_givesUpOnce_andRemovesTheRecord() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        val rig = p.rig
        val (name, _) = jobRecords(rig).single()
        rig.r.cache.setClientState(name, Bytes.toB64(ByteArray(80) { 7 }))
        rig.restart()
        rig.settle(1)
        givenUpOnce(p, ItemNotice.GIVEN_UP_UNREADABLE, null, "record unreadable")
        assertEquals(null, of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).single().itemName, "no name is known")
    }

    @Test
    fun aKeptVersionThatNoLongerOpensUnderTheHeldKey_givesUpAsUnreadable() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        val rig = p.rig
        rig.r.keys.put(rig.shared, ByteArray(32) { 42 }, VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
        rig.settle(1)
        givenUpOnce(p, ItemNotice.GIVEN_UP_UNREADABLE, ItemNotice.ROAD_PUSH, "row unreadable under the held key")
    }

    @Test
    fun aKeptVersionWhoseKeyIsNotHeld_waits() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        val rig = p.rig
        rig.r.keys.open.remove(rig.shared)
        rig.settle(3)
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "not given up")
        assertEquals(1, jobRecords(rig).size, "the job is kept")
        assertTrue(copies(rig, p.itemId).isEmpty(), "no copy")
    }

    @Test
    fun aFlaggedRowWithNoPushAnswer_isTheFlaggedRoad() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        val lease = rig.peerFile(x, FILE_LEASE)
        rig.peerWrites(x, BASE_DOC.copy(attachments = listOf(lease)))
        rig.peerWrites(x, LOSING_DOC.copy(attachments = listOf(lease)), conflict = true)
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
        rig.settle(1)
        val copyKinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP)
        assertEquals(1, jobRecords(rig).size, "a job waits for the flagged row's copy")
        assertTrue(copyKinds.all { of(rig, it).isEmpty() }, "nothing is said on any road")
        spoil(rig, lease)
        rig.r.server.refuseDownload = null
        rig.settle(3)
        assertTrue(copies(rig, x).isEmpty(), "no copy lands without the file")
        assertTrue(copyKinds.all { of(rig, it).isEmpty() }, "nothing is said")
        assertTrue(jobRecords(rig).isEmpty(), "the job record is gone")
        assertEquals(false, rig.r.server.itemRows.getValue(x).conflict, "the mark comes off")
    }
}
