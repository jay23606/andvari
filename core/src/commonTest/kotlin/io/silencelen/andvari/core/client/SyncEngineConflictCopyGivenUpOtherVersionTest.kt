package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.items.ConflictCopyFiles
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.model.WireItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The push road and the flagged road of [SyncEngine] (spec 03 §5, §9) against a mark, kept in the cache, that the copy of
 * a newer version this device held was given up. That mark is kept under the id the item and the flagged rev give
 * (ConflictCopy.id), which every version of the item shares at that rev, and it is bound to the version it was made for
 * (version 5 here). The rules these tests hold the engine to:
 * - On those roads, such a mark stops a copy only where it is bound to the very version the road would put.
 * - A mark made for version 5 never stops the copy of another version at the same rev: the displaced version a push
 *   answer hands back, or the flagged row. That copy is made, said to wait while a file read faults, never said given
 *   up, and lands with its text and every file, each under a fresh id bound to the copy.
 * - The same holds after a restart between the mark and the copy.
 * - Control: a mark made for the flagged row's own version still stops that row's copy.
 *
 * Over [SyncCopyRig] with its offline copy on. That rig answers no route for an item's archived versions, so the item's
 * mark is not judged here: only the copy is. The mark is written as the engine keeps it after such a give-up
 * ([VaultCache.setHeldCopyGivenUp]), before the road runs.
 */
class SyncEngineConflictCopyGivenUpOtherVersionTest {
    private fun of(rig: SyncCopyRig, kind: String): List<ItemNotice> = rig.engine.conflictCopyNotices().filter { it.kind == kind }

    private fun jobRecords(rig: SyncCopyRig) = rig.cache.clientStates("sync.ccjob.")

    /** The item's version 5, sealed by the co-writer: the version the given-up copy was of. */
    private fun versionFive(rig: SyncCopyRig, x: String): String =
        rig.coWriter.encryptItem(rig.v, x, rig.base.copy(login = LoginData(username = "admin", password = "the password at version 5"))).blob

    /** The mark that the copy of [blob]'s version of [x] was given up, kept under the id [x] and [rev] give. Answers that id. */
    private fun markGivenUp(rig: SyncCopyRig, x: String, rev: Long, blob: String?): String {
        val id = ConflictCopy.id(rig.crypto, x, rev)
        rig.cache.setHeldCopyGivenUp(id, x, ConflictCopyFiles.heldVersion(rig.crypto, blob))
        assertNotNull(rig.cache.heldCopyGivenUp(id), "rig: the given-up mark is kept under the id the item and the rev give")
        return id
    }

    /** While a file read faults: one job, said to wait on [road] in the kept form, nothing said given up, no copy yet. */
    private fun waitsOnItsRoad(rig: SyncCopyRig, x: String, road: String, why: String) {
        assertEquals(1, jobRecords(rig).size, "a job is made for the copy and kept ($why)")
        assertEquals(if (road == ItemNotice.ROAD_FLAGGED) emptyList() else listOf(road), of(rig, ItemNotice.CONFLICT_COPY_WAITS).map { it.road }, "the copy is said to wait on the push road; the flagged road says nothing while its copy waits ($why)")
        assertEquals(road != ItemNotice.ROAD_FLAGGED, SyncEngineConflictCopySeam.toldCopyWaitsKept(rig.engine, rig.v), "in the item's vault, kept on this device ($why)")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "the copy is never said given up: the mark was made for version 5 ($why)")
        assertTrue(rig.others(x).isEmpty(), "no copy yet while the file read faults ($why): ${rig.namesOf(rig.others(x))}")
    }

    /**
     * Exactly one copy landed, applied once: [text]'s version, named as a conflict copy, its row naming exactly the files
     * its document names, which are [expected] by name; each under a fresh id bound to the copy, byte for byte. Nothing
     * waits and nothing is said given up.
     */
    private fun landedAndSaid(rig: SyncCopyRig, x: String, sources: List<AttachmentRef>, expected: Map<String, ByteArray>, text: (ItemDoc) -> Boolean, why: String) {
        val others = rig.others(x)
        assertEquals(1, others.size, "exactly one copy landed ($why): ${rig.namesOf(others)}; trail ${rig.server.trail}")
        val row = others.single()
        val copy = rig.coWriter.decryptItem(row)
        assertTrue(copy.name.startsWith("Router (conflict "), "${copy.name} ($why)")
        assertTrue(text(copy), "the copy carries the text of the version the road puts ($why)")
        assertEquals(copy.attachments.map { it.id }, row.attachmentIds, "the copy's row names exactly the files its document names ($why)")
        assertEquals(expected.keys.sorted(), copy.attachments.map { it.name }.sorted(), "the copy's files ($why)")
        assertEquals(1, rig.server.trail.count { it == "put:${row.itemId}:applied" }, "the copy was applied once ($why): ${rig.server.trail}")
        for (ref in copy.attachments) {
            assertFalse(sources.any { it.id == ref.id }, "${ref.name}: a fresh id ($why)")
            assertEquals(row.itemId, rig.server.files[ref.id]?.itemId, "${ref.name}: bound to the copy itself ($why)")
            assertContentEquals(expected.getValue(ref.name), rig.plainOf(ref), "${ref.name}: byte for byte the version's file ($why)")
        }
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_WAITS).isEmpty(), "nothing is said to wait once the copy landed ($why)")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "never said given up ($why)")
    }

    /**
     * The push road: a mark made for version 5 kept under the id of the winner's rev, then this device's save from an
     * older rev wins at that rev, and the server hands back the co-writer's displaced version, which has files.
     */
    private fun pushRoad(restartBetween: Boolean) = runBlocking<Unit> {
        val why = "a given-up mark made for version 5, then a push copy of another version at the same rev" + if (restartBetween) ", after a restart" else ""
        val rig = SyncCopyRig()
        var markedRev = 0L
        val p = rig.playConflict { played ->
            markedRev = rig.server.rev + 1
            markGivenUp(rig, played.itemId, markedRev, versionFive(rig, played.itemId))
            if (restartBetween) rig.restart()
            rig.server.faulty[played.receipt.id] = 500
        }
        assertEquals(markedRev, assertNotNull(rig.server.rows[p.itemId]).rev, "rig: this device's save won at the rev the mark's id was made from")
        rig.settle()
        waitsOnItsRoad(rig, p.itemId, ItemNotice.ROAD_PUSH, why)

        rig.server.lift()
        rig.settle()
        val both = mapOf("passport-scan.pdf" to rig.passportPlain, "receipt.png" to rig.receiptPlain)
        landedAndSaid(rig, p.itemId, listOf(p.passport, p.receipt), both, rig::carriesLosingText, why)
        rig.assertWinnerKept(p, why)
    }

    /**
     * PROVES: a given-up mark made for version 5 under the id the item and a rev give never stops the push road's copy of
     * the version a push answer displaced at that rev: the copy's job is made, it is said to wait on the push road while a
     * file read faults, it is never said given up, and it lands with the losing text and every file of that version.
     *
     * RED TODAY: the push road counts a kept given-up mark of any version under the id as its own copy given up
     * (SyncEngine copyGivenUpUnder): no job is made, nothing is said, and the flagged road makes no copy either. "a job is
     * made for the copy and kept" fails at 0.
     *
     * GREEN WITH: on the push road a kept mark stops the copy only where it is bound to the version the road would put.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsThePushCopyOfAnotherVersionAtTheSameRev_itIsMadeSaidAndLands() = pushRoad(restartBetween = false)

    /**
     * PROVES: the same as above with a restart between the mark and the push: only the mark kept in the cache is left,
     * and it still stops nothing for another version.
     *
     * RED TODAY: as above (SyncEngine copyGivenUpUnder).
     *
     * GREEN WITH: as above.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsThePushCopyOfAnotherVersionAtTheSameRev_afterARestart() = pushRoad(restartBetween = true)

    /** The flagged road's scene: the item and its two files, and the flagged row the server serves. */
    private class Flagged(val x: String, val files: List<AttachmentRef>)

    /**
     * A co-writer wrote a version of an item this device has not seen, with two files (the displaced version), then a
     * co-writer's put over it won a conflict and that device never made the copy: the server serves the winner's version,
     * marked at a new rev, and serves the displaced version from the item's history (the newest below the flagged rev). A
     * mark is kept under the id of that rev, made for version 5 or for the displaced version ([markTheDisplacedVersion]),
     * the one the flagged road copies. The second file's read faults.
     */
    private suspend fun flaggedRoad(rig: SyncCopyRig, restartBetween: Boolean, markTheDisplacedVersion: Boolean): Flagged {
        rig.engine.sync()
        val x = rig.coWriter.newItemId()
        val passport = rig.file(x, "passport-scan.pdf", rig.passportPlain, rig.server.now - 2 * 86_400_000L)
        val receipt = rig.file(x, "receipt.png", rig.receiptPlain, rig.server.now)
        val doc = rig.losing.copy(attachments = listOf(passport, receipt))
        val displacedRev = ++rig.server.rev
        val displacedBlob = rig.coWriter.encryptItem(rig.v, x, doc).blob
        rig.server.archive(WireItem(x, rig.v, displacedRev, rig.server.now, rig.server.now, false, false, 1, doc.attachments.map { it.id }, displacedBlob))
        val rev = ++rig.server.rev
        val blob = rig.coWriter.encryptItem(rig.v, x, rig.winning).blob
        rig.server.rows[x] = WireItem(x, rig.v, rev, rig.server.now, rig.server.now, false, true, 1, emptyList(), blob)
        markGivenUp(rig, x, rev, if (markTheDisplacedVersion) displacedBlob else versionFive(rig, x))
        if (restartBetween) rig.restart()
        rig.server.faulty[receipt.id] = 500
        return Flagged(x, listOf(passport, receipt))
    }

    private fun flaggedRoadMakesTheCopy(restartBetween: Boolean) = runBlocking<Unit> {
        val why = "a given-up mark made for version 5, then a flagged row of another version at the same rev" + if (restartBetween) ", after a restart" else ""
        val rig = SyncCopyRig()
        val f = flaggedRoad(rig, restartBetween, markTheDisplacedVersion = false)
        rig.settle()
        waitsOnItsRoad(rig, f.x, ItemNotice.ROAD_FLAGGED, why)

        rig.server.lift()
        rig.settle()
        val both = mapOf("passport-scan.pdf" to rig.passportPlain, "receipt.png" to rig.receiptPlain)
        landedAndSaid(rig, f.x, f.files, both, rig::carriesLosingText, why)
    }

    /**
     * PROVES: a given-up mark made for version 5 under the id the item and the flagged rev give never stops the flagged
     * road's copy of the flagged row (another version) at that rev: the copy's job is made, it is said to wait on the
     * flagged road while a file read faults, it is never said given up, and it lands with the row's text and every file.
     *
     * RED TODAY: the flagged road counts a kept given-up mark of any version under the id as the copy given up (SyncEngine
     * copyGivenUpUnder): no copy is needed and none is made, with no word. "a job is made for the copy and kept" fails
     * at 0.
     *
     * GREEN WITH: on the flagged road a kept mark stops the copy only where it is bound to the version the road would put.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsTheFlaggedCopyOfAnotherVersionAtTheSameRev_itIsMadeSaidAndLands() = flaggedRoadMakesTheCopy(restartBetween = false)

    /**
     * PROVES: the same as above with a restart between the mark and the flagged row's pull.
     *
     * RED TODAY: as above (SyncEngine copyGivenUpUnder).
     *
     * GREEN WITH: as above.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsTheFlaggedCopyOfAnotherVersionAtTheSameRev_afterARestart() = flaggedRoadMakesTheCopy(restartBetween = true)

    /**
     * PROVES: a given-up mark kept for the flagged row's own version, after a restart, still stops that row's copy on the
     * flagged road: no job and no copy are made, and nothing is said to wait.
     *
     * RED TODAY: not red: green today, and it must stay green (a mark bound to the version the road would put still
     * stops it).
     */
    @Test
    fun control_aGivenUpMarkMadeForTheFlaggedRowsOwnVersion_stillStopsItsCopy_afterARestart() = runBlocking<Unit> {
        val why = "a given-up mark made for the flagged row's own version, then that row, after a restart"
        val rig = SyncCopyRig()
        val f = flaggedRoad(rig, restartBetween = true, markTheDisplacedVersion = true)
        rig.settle()
        rig.server.lift()
        rig.settle()
        assertTrue(jobRecords(rig).isEmpty(), "no job is made ($why)")
        assertTrue(of(rig, ItemNotice.CONFLICT_COPY_WAITS).isEmpty(), "nothing is said to wait ($why)")
        assertTrue(rig.others(f.x).isEmpty(), "no copy is made ($why): ${rig.namesOf(rig.others(f.x))}")
    }
}
