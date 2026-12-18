package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The push road and the flagged road of the item engine (spec 03 §5, §9) against a mark, kept in the cache, that the copy
 * of a newer version this device held was given up. That mark is kept under the id the item and the flagged rev give
 * (ConflictCopy.id), which every version of the item shares at that rev, and it is bound to the version it was made for
 * (version 5 here). The rules these tests hold the engine to:
 * - On those roads, such a mark stops a copy only where it is bound to the very version the road would put.
 * - A mark made for version 5 never stops the copy of another version at the same rev: the displaced version a push
 *   answer hands back, or the flagged row. That copy is made, said to wait while a file read faults, never said given
 *   up, and lands with its text and every file; the item's mark comes off only after it.
 * - The same holds after a restart between the mark and the copy.
 * - Control: a mark made for the flagged row's own version still stops that row's copy.
 *
 * Over the real item engine and [BoundFilesServer]. The mark is written as the engine keeps it after such a give-up
 * ([io.silencelen.andvari.core.client.VaultCache.setHeldCopyGivenUp]), before the road runs.
 */
class ConflictCopyGivenUpOtherVersionTest {
    private fun of(rig: ConflictFilesRig, kind: String): List<ItemNotice> = rig.engine.notices().filter { it.kind == kind }

    private fun jobRecords(rig: ConflictFilesRig) = rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)

    /** The item's version 5, sealed as a row of the shared vault: the version the given-up copy was of. */
    private fun versionFive(rig: ConflictFilesRig, x: String, rev: Long) =
        rig.r.itemRow(x, rig.shared, rig.r.sharedKey, BASE_DOC.copy(login = LoginData(username = "admin", password = "the password at version 5")), rev = rev)

    /** The mark that the copy of [blob]'s version of [x] was given up, kept under the id [x] and [rev] give. Answers that id. */
    private fun markGivenUp(rig: ConflictFilesRig, x: String, rev: Long, blob: String?): String {
        val id = ConflictCopy.id(rig.r.crypto, x, rev)
        rig.r.cache.setHeldCopyGivenUp(id, x, ConflictCopyFiles.heldVersion(rig.r.crypto, blob))
        assertNotNull(rig.r.cache.heldCopyGivenUp(id), "rig: the given-up mark is kept under the id the item and the rev give")
        return id
    }

    /** The app after a restart, its working set rebuilt from the cache: only what the cache keeps is left. */
    private fun restart(rig: ConflictFilesRig) {
        rig.restart()
        runBlocking { rig.engine.hydrate() }
    }

    /** While a file read faults: one job, said to wait on [road] in the item's vault, nothing said given up, no copy yet. */
    private fun waitsOnItsRoad(rig: ConflictFilesRig, x: String, road: String, why: String) {
        assertEquals(1, jobRecords(rig).size, "a job is made for the copy and kept ($why)")
        assertEquals(if (road == ItemNotice.ROAD_FLAGGED) emptyList() else listOf(road), of(rig, ItemNotice.CONFLICT_COPY_WAITS).map { it.road }, "the copy is said to wait on the push road; the flagged road says nothing while its copy waits ($why)")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_WAITS).all { it.vaultId == rig.shared }, "in the item's vault ($why)")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "the copy is never said given up: the mark was made for version 5 ($why)")
        assertTrue(rig.liveRows().none { it.itemId != x }, "no copy yet while the file read faults ($why)")
        assertTrue(rig.r.server.itemRows.getValue(x).conflict, "the item's mark stays while its copy waits ($why)")
    }

    /** Once landed: nothing waits or is said given up, and the item's mark is off. */
    private fun landedAndSaid(rig: ConflictFilesRig, x: String, why: String) {
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_WAITS).isEmpty(), "nothing is said to wait once the copy landed ($why)")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "never said given up ($why)")
        assertTrue(jobRecords(rig).isEmpty(), "the job's record goes once the copy landed ($why)")
        assertFalse(rig.r.server.itemRows.getValue(x).conflict, "the item's mark comes off once its copy landed ($why)")
    }

    /**
     * The push road: a mark made for version 5 kept under the id of the winner's rev, then this device's save from an
     * older rev wins at that rev, and the server hands back the co-writer's displaced version, which has files.
     */
    private fun pushRoad(restartBetween: Boolean) {
        val why = "a given-up mark made for version 5, then a push copy of another version at the same rev" + if (restartBetween) ", after a restart" else ""
        var markedRev = 0L
        var displacedBlob: String? = null
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            markedRev = rig.r.server.rev + 1
            displacedBlob = rig.r.server.itemRows.getValue(x).blob
            markGivenUp(rig, x, markedRev, versionFive(rig, x, markedRev).blob)
            if (restartBetween) restart(rig)
            val lease = rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
        }
        val rig = p.rig
        // The server archives the version a put displaces at the rev that put won at: the push answer's winner rev.
        assertEquals(
            listOf(markedRev), rig.r.server.versions[p.itemId].orEmpty().filter { it.blob == displacedBlob }.map { it.archivedAt },
            "rig: this device's save won at the rev the mark's id was made from, displacing the co-writer's version",
        )
        rig.settle(1)
        waitsOnItsRoad(rig, p.itemId, ItemNotice.ROAD_PUSH, why)

        rig.r.server.refuseDownload = null
        rig.settle(2)
        val copy = assertCopyLanded(p, p.losingPlain, expectLosing = true, why = why)
        assertCopyOrder(p, copy, p.losing, why)
        assertWinnerKept(p, why)
        landedAndSaid(rig, p.itemId, why)
    }

    /**
     * PROVES: a given-up mark made for version 5 under the id the item and a rev give never stops the push road's copy of
     * the version a push answer displaced at that rev: the copy's job is made, it is said to wait on the push road while a
     * file read faults, it is never said given up, and it lands with the losing text and every file of that version,
     * before the item's mark comes off.
     *
     * RED TODAY: the push road counts a kept given-up mark of any version under the id as its own copy given up
     * (ItemEngine givenUpUnder): no job is made, nothing is said, and the flagged road then clears the mark with no copy.
     * "a job is made for the copy and kept" fails at 0.
     *
     * GREEN WITH: on the push road a kept mark stops the copy only where it is bound to the version the road would put.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsThePushCopyOfAnotherVersionAtTheSameRev_itIsMadeSaidAndLands() = pushRoad(restartBetween = false)

    /**
     * PROVES: the same as above with a restart between the mark and the push: only the mark kept in the cache is left,
     * and it still stops nothing for another version.
     *
     * RED TODAY: as above, the kept mark of version 5 stops the push copy after the restart (ItemEngine givenUpUnder).
     *
     * GREEN WITH: as above.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsThePushCopyOfAnotherVersionAtTheSameRev_afterARestart() = pushRoad(restartBetween = true)

    /**
     * The flagged road: the device holds the item; a co-writer wrote a version with files (the displaced version: the
     * history's newest below the flagged rev), then a co-writer's put over it won a conflict and that device never made
     * the copy, so the server serves its version, with the same files, marked at a new rev; a mark is kept under the id
     * of that rev, made for version 5, or for the displaced version ([markTheDisplacedVersion]), the one the flagged
     * road copies.
     */
    private class Flagged(val rig: ConflictFilesRig, val p: PlayedConflict)

    private fun flaggedRoad(restartBetween: Boolean, markTheDisplacedVersion: Boolean): Flagged {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        val files = listOf(rig.peerFile(x, FILE_PASSPORT), rig.peerFile(x, FILE_LEASE))
        val doc = WINNING_DOC.copy(attachments = files)
        val displaced = rig.peerWrites(x, doc)
        val flagged = rig.peerWrites(x, doc.copy(notes = "the winning co-writer's note"), conflict = true)
        markGivenUp(rig, x, flagged.rev, if (markTheDisplacedVersion) displaced.blob else versionFive(rig, x, flagged.rev).blob)
        if (restartBetween) restart(rig)
        val lease = files.single { it.name == FILE_LEASE.name }
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
        val plain = mapOf(FILE_PASSPORT.name to FILE_PASSPORT.bytes, FILE_LEASE.name to FILE_LEASE.bytes)
        val stored = files.associate { it.id to rig.r.server.attachments.getValue(it.id).copyOf() }
        return Flagged(rig, PlayedConflict(rig, x, doc, doc, plain, plain, files.mapTo(HashSet()) { it.id }, stored))
    }

    private fun flaggedRoadMakesTheCopy(restartBetween: Boolean) {
        val why = "a given-up mark made for version 5, then a flagged row of another version at the same rev" + if (restartBetween) ", after a restart" else ""
        val f = flaggedRoad(restartBetween, markTheDisplacedVersion = false)
        val rig = f.rig
        rig.settle(1)
        waitsOnItsRoad(rig, f.p.itemId, ItemNotice.ROAD_FLAGGED, why)

        rig.r.server.refuseDownload = null
        rig.settle(2)
        val copy = assertCopyLanded(f.p, f.p.winningPlain, expectLosing = false, why = why)
        assertCopyOrder(f.p, copy, f.p.winning, why)
        assertWinnerKept(f.p, why)
        landedAndSaid(rig, f.p.itemId, why)
    }

    /**
     * PROVES: a given-up mark made for version 5 under the id the item and the flagged rev give never stops the flagged
     * road's copy of the displaced version (another version) at that rev: the copy's job is made, it is said to wait on
     * the flagged road while a file read faults, it is never said given up, and it lands with the displaced version's
     * text and every file before the item's mark comes off.
     *
     * RED TODAY: the flagged road counts a kept given-up mark of any version under the id as the copy given up (ItemEngine
     * givenUpUnder): no copy is needed, and the mark is cleared with no copy and no word. "a job is made for the copy and
     * kept" fails at 0.
     *
     * GREEN WITH: on the flagged road a kept mark stops the copy only where it is bound to the version the road would put.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsTheFlaggedCopyOfAnotherVersionAtTheSameRev_itIsMadeSaidAndLands() = flaggedRoadMakesTheCopy(restartBetween = false)

    /**
     * PROVES: the same as above with a restart between the mark and the flagged row's pull.
     *
     * RED TODAY: as above (ItemEngine givenUpUnder).
     *
     * GREEN WITH: as above.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsTheFlaggedCopyOfAnotherVersionAtTheSameRev_afterARestart() = flaggedRoadMakesTheCopy(restartBetween = true)

    /**
     * PROVES: a given-up mark kept for the flagged row's own version, after a restart, still stops that row's copy on the
     * flagged road: no job and no copy are made, nothing is said to wait, and the item's mark is only cleared.
     *
     * RED TODAY: not red: green today, and it must stay green (a mark bound to the version the road would put still
     * stops it).
     */
    @Test
    fun control_aGivenUpMarkMadeForTheFlaggedRowsOwnVersion_stillStopsItsCopy_afterARestart() {
        val why = "a given-up mark made for the flagged row's own version, then that row, after a restart"
        val f = flaggedRoad(restartBetween = true, markTheDisplacedVersion = true)
        val rig = f.rig
        rig.settle(2)
        assertTrue(jobRecords(rig).isEmpty(), "no job is made ($why)")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_WAITS).isEmpty(), "nothing is said to wait ($why)")
        assertTrue(rig.liveRows().none { it.itemId != f.p.itemId }, "no copy is made ($why)")
        assertFalse(rig.r.server.itemRows.getValue(f.p.itemId).conflict, "the item's mark is only cleared ($why)")
    }
}
