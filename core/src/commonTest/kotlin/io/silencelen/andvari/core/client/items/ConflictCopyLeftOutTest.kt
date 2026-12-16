package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A conflict copy whose source file the server no longer holds (spec 03 §5, §9). The server answers such a file `403
 * no_grant`, and only that answer leaves the file out: the copy lands with its text and every other file, its document
 * names no file that is not there, and the engine says once, after the copy landed, how many files were left out and
 * their names ([ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT]). Any other answer (a server fault) waits with the mark and the
 * kept version, sending nothing. A file whose bytes this device still holds is used, whatever the server answers.
 *
 * Every case plays [ConflictShape.WINNER_REMOVED_A_FILE]: the losing version names the passport and the lease, the
 * winner only the passport, so the lease is the file only the losing version names.
 */
class ConflictCopyLeftOutTest {
    private val passportOnly = mapOf(FILE_PASSPORT.name to FILE_PASSPORT.bytes)

    /** The losing version's ref of the file named [name], read from the server's row of [x] before this device saves. */
    private fun losingRef(rig: ConflictFilesRig, x: String, name: String): AttachmentRef =
        rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == name }

    private fun leftOutNotices(rig: ConflictFilesRig): List<ItemNotice> = rig.engine.notices().filter { it.kind == ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT }

    /** `403 no_grant`: the server's answer for a file it does not hold for this account. */
    private val gone: Pair<Int, String> = 403 to WireErrors.NO_GRANT

    /** The copy has not landed, nothing was sent for it, the mark and the losing version stay, the person is told. */
    private fun waitsSendingNothing(p: PlayedConflict, why: String) {
        val rig = p.rig
        assertTrue(rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark stays ($why)")
        assertTrue(rig.liveRows().none { it.itemId != p.itemId }, "no copy landed ($why)")
        assertTrue(rig.server.trail.none { it.startsWith("upload:") }, "no file went up for the copy ($why): ${rig.server.trail}")
        assertTrue(rig.r.server.pushes.flatten().none { it.op == MutationOp.PUT && it.itemId != p.itemId }, "no put of a copy was sent ($why)")
        assertTrue(ConflictCopyFilesSeam.versionsKept(rig).any { carriesLosingText(it) }, "the losing version is kept on this device ($why)")
        assertTrue(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "the person is told the copy waits ($why)")
        assertTrue(leftOutNotices(rig).isEmpty(), "nothing is said of left-out files before the copy landed ($why)")
    }

    /** The copy landed with the passport alone, the mark came off after it, and the lease is said once, by name. */
    private fun landedLeavingOutTheLease(p: PlayedConflict, why: String) {
        val rig = p.rig
        val copy = assertCopyLanded(p, passportOnly, expectLosing = true, why = why)
        assertWinnerKept(p, why)
        assertFalse(rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark is cleared once the copy landed ($why)")
        val t = rig.server.trail
        assertTrue(t.indexOf("put:${copy.itemId}:applied") in 0 until t.indexOf("unmarked:${p.itemId}"), "the mark came off after the copy was applied ($why): $t")
        assertFalse(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "no copy waits any more ($why)")
        assertTrue(ConflictCopyFilesSeam.fileBodiesKept(rig).isEmpty(), "the kept bodies went with the job once the copy landed ($why)")
        val said = leftOutNotices(rig)
        assertEquals(1, said.size, "one notice for the copy ($why): $said")
        assertEquals(rig.shared, said.single().vaultId, "in the copy's vault ($why)")
        assertEquals(1, said.single().count, "one file left out ($why)")
        assertEquals(listOf(FILE_LEASE.name), said.single().fileNames, "named as the kept version names it ($why)")
        assertEquals(rig.open(copy).name, said.single().itemName, "about the copy ($why)")
        rig.settle(2)
        assertEquals(1, leftOutNotices(rig).size, "said once per copy, not again at later syncs ($why)")
    }

    @Test
    fun aSourceFileTheServerNoLongerHolds_isLeftOut_andTheCopyLandsWithItsTextAndTheOtherFiles() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            val lease = losingRef(rig, x, FILE_LEASE.name)
            rig.r.server.refuseDownload = { id -> if (id == lease.id) gone else null }
        }
        p.rig.settle()
        landedLeavingOutTheLease(p, "lease answered 403 no_grant")
    }

    @Test
    fun aServerFaultOnASourceFile_waitsWithTheMarkKept_andSendsNothing_andAfterTheSweepLandsWithoutThatFile() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            val lease = losingRef(rig, x, FILE_LEASE.name)
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
        }
        val rig = p.rig
        rig.settle(3)
        waitsSendingNothing(p, "lease answered 500")
        // Two days on, the server sweeps the lease (only the losing version named it); the fault is over.
        val lease = p.losing.attachments.single { it.name == FILE_LEASE.name }
        rig.r.now += 2 * ConflictFilesRig.DAY_MS
        assertTrue(lease.id in rig.server.sweepAsTheServerDoes(), "the lease is swept on the server")
        rig.r.server.refuseDownload = null
        rig.settle(3)
        landedLeavingOutTheLease(p, "lease swept after a 500")
    }

    @Test
    fun aJobWaitingAfterAServerFault_resumesAfterARestart_andLands() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            val lease = losingRef(rig, x, FILE_LEASE.name)
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
        }
        val rig = p.rig
        rig.settle()
        waitsSendingNothing(p, "lease answered 500, before the restart")
        rig.restart()
        val lease = p.losing.attachments.single { it.name == FILE_LEASE.name }
        rig.r.now += 2 * ConflictFilesRig.DAY_MS
        assertTrue(lease.id in rig.server.sweepAsTheServerDoes(), "the lease is swept on the server")
        rig.r.server.refuseDownload = null
        rig.settle(3)
        landedLeavingOutTheLease(p, "after a restart")
    }

    @Test
    fun aFileThisDeviceHolds_isUsed_evenWhenTheServerAnswers403() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            val lease = losingRef(rig, x, FILE_LEASE.name)
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
        }
        val rig = p.rig
        rig.settle()
        val passport = p.losing.attachments.single { it.name == FILE_PASSPORT.name }
        val lease = p.losing.attachments.single { it.name == FILE_LEASE.name }
        assertTrue("download:${passport.id}" in rig.server.trail, "the passport was read once, while the lease failed")
        assertTrue(rig.liveRows().none { it.itemId != p.itemId }, "no copy landed while the lease failed")
        assertTrue(ConflictCopyFilesSeam.fileBodiesKept(rig).isNotEmpty(), "the passport's body is kept on this device")
        // Now the server answers the passport 403 no_grant, and serves the lease again.
        rig.r.server.refuseDownload = { id -> if (id == passport.id) gone else null }
        val readsBefore = rig.server.trail.count { it == "download:${passport.id}" }
        rig.settle(3)
        val copy = assertCopyLanded(p, p.losingPlain, expectLosing = true, why = "the passport from this device")
        assertWinnerKept(p, "the passport from this device")
        assertFalse(rig.r.server.itemRows.getValue(p.itemId).conflict, "the mark is cleared once the copy landed")
        assertEquals(readsBefore, rig.server.trail.count { it == "download:${passport.id}" }, "the passport was not read again: the kept body went up")
        assertTrue("download:${lease.id}" in rig.server.trail, "the lease was read")
        assertTrue(leftOutNotices(rig).isEmpty(), "no file was left out, so nothing is said of one: ${leftOutNotices(rig)}")
        for (ref in rig.open(copy).attachments) assertContentEquals(p.losingPlain.getValue(ref.name), rig.plainOnServer(ref), "${ref.name} byte for byte")
    }
}
