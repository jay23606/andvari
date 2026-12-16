package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.SyncCopyServer.Companion.OTHER_DEVICE
import io.silencelen.andvari.core.client.SyncCopyServer.Companion.THIS_DEVICE
import io.silencelen.andvari.core.client.SyncEngineConflictCopySeam as Seam
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.model.WireItem
import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A conflict copy of an item with files, raced by a second device of the same account (spec 03 §5, §9).
 *
 * This device's save wins a conflict: the co-writer's version (its text changed, a file "receipt.png" added beside the
 * item's "passport-scan.pdf") lands first and loses. So this device holds the displaced version and makes its copy under
 * the copy id the item and its marked revision give: a copy that reads, seals again and uploads each file before its
 * put, which takes a while. Another device of the same account, with the vault open, pulls the marked row meanwhile and
 * takes the road for a marked row it holds no push answer for.
 *
 * The rules:
 * - That other device builds its copy from the displaced version, read from the item's history (the newest archived
 *   version below the marked revision): each of its files read, sealed again and uploaded under an id of its own (never
 *   an id this device's copy uses), as a durable copy job with the same rules for giving up. Only where the history
 *   answer (a 200 whose list lacks that version) shows it is not kept does it copy the marked value, its text only. A
 *   history read with no answer, or answered with a fault, a 404 or a 403, makes no copy and leaves the mark for a later
 *   pull.
 * - This device never ends its copy on finding the copy id taken. It ends it only on the answer to its own put of the
 *   copy, sent, or sent again, under the copy job's one mutation id; the server's journal answers a put sent again with
 *   the first answer and applies nothing. A put of it that never landed is applied over a copy another device made: the
 *   server marks it, and the road that never copies a marked conflict copy takes that mark off.
 * - The other device says nothing of its copy in any state: every line about the copy is this device's.
 * - The other device giving up leaves nothing under the copy id, and this device's copy still lands with its files.
 *
 * The end of every race: one copy under the copy id, holding the displaced version's fields and each of its files (each
 * opened and compared byte for byte), nothing of either device applied twice, and the item's mark cleared once a copy
 * landed.
 *
 * The server keeps the real server's rules ([SyncCopyServer]), its journal of answered mutations included; its
 * [SyncCopyServer.onCall] runs the other device while one of this device's calls is on its way back, so the two devices
 * take turns exactly where a test says.
 */
class SyncEngineConflictCopyRaceTest {

    /** A race set up by [race]: this device (the rig's engine), the other device, the conflict, and the notices before it. */
    private class Race(
        val rig: SyncCopyRig,
        val other: SyncCopyDevice,
        val played: PlayedSyncConflict,
        val thisNoticesBefore: List<String>,
        val otherNoticesBefore: List<String>,
    ) {
        val itemId: String get() = played.itemId

        /** The copy id the conflict gives the item: from the revision the server stored it at, marked. */
        val copyId: String get() = rig.copyIdOf(itemId, assertNotNull(rig.server.markedRevOf(itemId), "rig: the server marked the item"))
    }

    private fun noticeKinds(engine: SyncEngine, vaultId: String): List<String> = engine.notices().filter { it.vaultId == vaultId }.map { it.kind }

    /** The row under the copy id of [played]'s item, once the server has marked it; read inside a step, so it asserts nothing. */
    private fun SyncCopyRig.copyRowOf(played: PlayedSyncConflict): WireItem? = server.markedRevOf(played.itemId)?.let { server.rows[copyIdOf(played.itemId, it)] }

    /**
     * The conflict of [SyncCopyRig.playConflict], with a second device of the account that holds the vault and the item
     * before it (it synced once): the co-writer's version lands, [arm] sets the server's switches and steps, and this
     * device saves from the older revision and wins; its copy starts in that save. The save's own answer is not judged.
     */
    private suspend fun race(arm: SyncCopyRig.(PlayedSyncConflict, SyncCopyDevice) -> Unit = { _, _ -> }): Race {
        val rig = SyncCopyRig()
        val other = rig.secondDevice()
        val x = rig.coWriter.newItemId()
        val passport = rig.file(x, "passport-scan.pdf", rig.passportPlain, rig.server.now - 2 * 86_400_000L)
        rig.write(x, rig.base.copy(attachments = listOf(passport)))
        rig.engine.sync()
        other.engine.sync()
        assertNotNull(rig.engine.item(x), "rig: this device holds the item before the conflict")
        assertNotNull(other.engine.item(x), "rig: the other device holds the vault and the item before the conflict")
        val thisBefore = noticeKinds(rig.engine, rig.v)
        val otherBefore = noticeKinds(other.engine, rig.v)
        val receipt = rig.file(x, "receipt.png", rig.receiptPlain, rig.server.now)
        rig.write(x, rig.losing.copy(attachments = listOf(passport, receipt)))
        val played = PlayedSyncConflict(x, passport, receipt)
        rig.arm(played, other)
        runCatching { rig.engine.saveWithUploads(x, rig.winning.copy(attachments = listOf(passport)), emptyList(), rig.v) }
        return Race(rig, other, played, thisBefore, otherBefore)
    }

    /** Both devices sync in turn, until each has seen what the other did. */
    private suspend fun Race.settleBoth() {
        rig.settle(1)
        other.settle(1)
        rig.settle(1)
        other.settle(1)
        rig.settle(1)
    }

    /** The puts of the copy as a new item that [device] sent and the server applied: `applied`, or `conflict` over a copy there. */
    private fun Race.copyPutsTaken(device: String): List<SyncCopyServer.PushedRow> = rig.server.newItemPutsTaken(device, copyId)

    /** Whether [device] sent anything at all under the copy id. */
    private fun Race.sentUnderTheCopyId(device: String): Boolean = rig.server.pushed.any { it.device == device && it.m.itemId == copyId }

    /** The ids [device] uploaded bound to the copy, in order. */
    private fun Race.uploadsForTheCopy(device: String): List<String> =
        rig.server.trailOf(device).filter { it.startsWith("upload:") && it.endsWith(":$copyId") }.map { it.split(":")[1] }

    /** [row] holds the displaced version: its fields, and each of its files under an id of the copy's own, bound to the copy, opening to the same bytes. */
    private fun Race.assertHoldsTheDisplacedVersion(row: WireItem?, why: String) {
        val r = assertNotNull(row, "a copy is on the server under the copy id ($why): ${rig.server.trail}")
        val copy = rig.coWriter.decryptItem(r)
        assertTrue(copy.name.startsWith("Router (conflict "), "the copy is named as a conflict copy: ${copy.name} ($why)")
        assertTrue(
            rig.carriesLosingText(copy) && copy.login?.username == "peer-admin",
            "the copy holds the displaced version's fields, not the marked value's ($why): ${copy.login?.username}, ${copy.login?.password}, ${copy.notes}",
        )
        assertEquals(listOf("passport-scan.pdf", "receipt.png"), copy.attachments.map { it.name }.sorted(), "the copy holds each file of the displaced version, and no other ($why)")
        assertEquals(copy.attachments.map { it.id }, r.attachmentIds, "the copy's row names exactly the files its document names ($why)")
        for (ref in copy.attachments) {
            assertFalse(ref.id == played.passport.id || ref.id == played.receipt.id, "${ref.name}: an id of the copy's own, never the source's ($why)")
            assertEquals(r.itemId, rig.server.files[ref.id]?.itemId, "${ref.name}: bound to the copy ($why)")
            val plain = if (ref.name == "receipt.png") rig.receiptPlain else rig.passportPlain
            assertContentEquals(plain, rig.plainOf(ref), "${ref.name}: opens to the displaced version's bytes ($why)")
        }
    }

    /**
     * The end of a race: the vault holds the item and exactly one copy, under the copy id, holding the displaced version
     * and each of its files; the winner is kept; nothing is left marked; and, unless [markOffAfterACopy] is false (a give-up
     * of the other device, whose mark is not judged), the item's mark came off only after a copy landed.
     */
    private fun Race.assertOneCopyOfTheDisplacedVersion(why: String, markOffAfterACopy: Boolean = true) {
        val s = rig.server
        val live = s.rows.values.filter { it.vaultId == rig.v && !it.deleted }
        assertEquals(setOf(itemId, copyId), live.map { it.itemId }.toSet(), "the vault holds the item and one copy, under the copy id ($why): ${rig.namesOf(live)}; trail ${s.trail}")
        assertHoldsTheDisplacedVersion(s.rows[copyId], why)
        rig.assertWinnerKept(played, why)
        assertFalse(s.rows.getValue(copyId).conflict, "the copy is not left marked ($why): ${s.trail}")
        assertFalse(rig.marked(itemId), "the item's mark is cleared ($why): ${s.trail}")
        if (markOffAfterACopy) {
            val landed = s.trail.indexOf("put:$copyId:applied")
            assertTrue(landed >= 0 && s.trail.indexOf("unmarked:$itemId") > landed, "the item's mark came off only after a copy landed ($why): ${s.trail}")
        }
    }

    /** The other device says nothing of the copy: no line about a copy, no copy said to wait, no notice it did not hold before the race. */
    private fun Race.assertOtherSaysNothing(why: String) {
        val lines = Seam.linesSaid(other.engine, rig.v)
        assertTrue(lines.isEmpty(), "the other device says nothing of the copy ($why): $lines")
        assertFalse(Seam.toldCopyWaitsKept(other.engine, rig.v), "the other device does not say a copy waits ($why)")
        assertFalse(Seam.toldCopyWaitsHeld(other.engine, rig.v), "nor in the memory-only form ($why)")
        assertEquals(otherNoticesBefore, noticeKinds(other.engine, rig.v), "the other device raised no notice for the vault ($why)")
    }

    /**
     * This device says nothing false of a copy that landed with every file: no line says a file of it was left out or that
     * it was given up, nothing says it still waits, and no notice for the vault came that it did not hold before the race.
     */
    private fun Race.assertThisDeviceSaysNothingFalse(why: String) {
        val lines = Seam.linesSaid(rig.engine, rig.v)
        assertTrue(lines.none { "passport-scan.pdf" in it || "receipt.png" in it }, "no line says a file of the copy was left out: it holds each ($why): $lines")
        val givenUp = Seam.givenUpLine("Router")
        assertTrue(givenUp == null || givenUp !in lines, "no line says the copy was given up: it landed ($why): $lines")
        assertFalse(Seam.toldCopyWaitsKept(rig.engine, rig.v), "nothing says the copy still waits once it landed ($why)")
        assertFalse(Seam.toldCopyWaitsHeld(rig.engine, rig.v), "nor in the memory-only form ($why)")
        assertEquals(thisNoticesBefore, noticeKinds(rig.engine, rig.v), "this device raised no notice for the vault ($why)")
    }

    /** Run once, as this device's copy reads the receipt (before any of its uploads): the other device syncs; [after] then runs. */
    private fun SyncCopyRig.otherSyncsWhileThisCopyReads(played: PlayedSyncConflict, other: SyncCopyDevice, after: () -> Unit = {}) {
        var ran = false
        server.onCall = { device, entry ->
            if (!ran && device == THIS_DEVICE && entry == "download:${played.receipt.id}") {
                ran = true
                other.settle(1)
                after()
            }
        }
    }

    /**
     * PROVES: the other device's copy lands first, while this device's copy is still reading its files, and it is built
     * from the displaced version in the item's history, with each of its files; this device's copy then completes; and
     * the end is one copy under the copy id holding the displaced version and each of its files, the item's mark cleared
     * after a copy landed. The other device says nothing at any time, and this device says nothing false.
     *
     * RED TODAY: the other device copies the marked value under the copy id, its file uploaded under the id this device's
     * copy derives for that file; this device's upload of it is then refused as taken, its copy waits, and its next run
     * finds the copy id taken and ends quietly: "the copy holds the displaced version's fields" fails on the marked value.
     *
     * GREEN WITH: the road for a marked row reading the item's history and making a full copy job of the displaced version
     * under file ids of its own; this device's put of its copy, which never landed, applied over the copy it finds.
     */
    @Test
    fun theOtherDevicesCopyLandsFirstWhileThisDevicesCopyRuns_andTheEndIsOneCopyOfTheDisplacedVersionWithItsFiles() = runBlocking<Unit> {
        var first: WireItem? = null
        var ran = false
        val r = race { played, other -> otherSyncsWhileThisCopyReads(played, other) { ran = true; first = copyRowOf(played) } }
        val why = "the other device's copy lands while this device's copy reads its files"
        assertTrue(ran, "rig: the other device synced while this device's copy was reading its files: ${r.rig.server.trail}")
        r.assertOtherSaysNothing("$why, as its copy landed")
        r.settleBoth()

        r.assertOneCopyOfTheDisplacedVersion(why)
        r.assertHoldsTheDisplacedVersion(first, "$why: the other device's copy, as it landed first")
        val theirs = r.rig.server.trailOf(OTHER_DEVICE)
        assertTrue(theirs.indexOf("versions:${r.itemId}") in 0 until theirs.indexOf("put:${r.copyId}:applied"), "the other device read the item's history, then put its copy ($why): $theirs")
        r.assertOtherSaysNothing(why)
        r.assertThisDeviceSaysNothingFalse(why)
    }

    /**
     * PROVES: a device never ends its copy on finding the copy id taken: this device's copy waits (its read of the receipt
     * answered 503, on this device only), the other device's copy lands, this device pulls it (it holds the copy found
     * under the copy id) before any put of its copy went out, and then its copy runs: its put, which never landed, is
     * applied over the copy it found, and the end is one copy of the displaced version with each of its files.
     *
     * RED TODAY: the other device's copy holds the marked value; this device's next run finds the copy id taken and ends
     * quietly, putting nothing: "the copy holds the displaced version's fields" fails on the marked value.
     *
     * GREEN WITH: a copy job that ends only on the answer to its own put, sent under the job's one mutation id, never on
     * finding its id taken; the road for a marked row copying from the history.
     */
    @Test
    fun thisDeviceFindsTheOtherDevicesCopyBeforeAnyPutOfItsCopyWentOut_andItsPutIsAppliedOverIt() = runBlocking<Unit> {
        val r = race { played, _ -> server.faultyOn["$THIS_DEVICE|${played.receipt.id}"] = 503 }
        val why = "this device's copy waits, the other device's copy lands and this device pulls it, then this device's copy runs"
        val s = r.rig.server
        assertTrue(r.rig.marked(r.itemId) && r.rig.others(r.itemId).isEmpty(), "rig: this device's copy waits, the item marked, nothing landed yet: ${s.trail}")
        r.other.settle(1)
        val first = s.rows[r.copyId]
        r.assertOtherSaysNothing("$why, as its copy landed")
        r.rig.settle(1)
        assertNotNull(r.rig.engine.item(r.copyId), "rig: this device holds the copy found under the copy id: ${s.trailOf(THIS_DEVICE)}")
        assertFalse(r.sentUnderTheCopyId(THIS_DEVICE), "rig: this device's own put of the copy has not gone out: ${s.trailOf(THIS_DEVICE)}")

        s.faultyOn.clear()
        r.settleBoth()
        r.assertOneCopyOfTheDisplacedVersion(why)
        assertTrue(r.copyPutsTaken(THIS_DEVICE).any { it.status == "conflict" }, "this device put its version over the copy it found ($why): ${s.trailOf(THIS_DEVICE)}")
        r.assertHoldsTheDisplacedVersion(first, "$why: the other device's copy, as it landed first")
        r.assertOtherSaysNothing(why)
        r.assertThisDeviceSaysNothingFalse(why)
    }

    /**
     * PROVES: where this device's copy lands first, the other device, pulling while the item is still marked and the copy
     * is there, makes nothing new: no upload, no put under the copy id. The end is this device's one copy.
     *
     * TODAY: green (a copy already present is not made again); it must stay green.
     */
    @Test
    fun thisDevicesCopyLandsFirst_andTheOtherDevicePullingAfterwardsMakesNothingNew() = runBlocking<Unit> {
        var ran = false
        var markedWhenItPulled = false
        val r = race { played, other ->
            server.onCall = { device, entry ->
                val marked = server.markedRevOf(played.itemId)
                if (!ran && device == THIS_DEVICE && marked != null && entry == "put:${copyIdOf(played.itemId, marked)}:applied") {
                    ran = true
                    markedWhenItPulled = server.rows[played.itemId]?.conflict == true
                    other.settle(1)
                }
            }
        }
        val why = "this device's copy lands, and the other device pulls while the item is still marked"
        assertTrue(ran && markedWhenItPulled, "rig: the other device pulled right after this device's copy landed, the item still marked: ${r.rig.server.trail}")
        r.settleBoth()
        val theirs = r.rig.server.trailOf(OTHER_DEVICE)
        assertTrue(theirs.none { it.startsWith("upload:") }, "the other device uploads nothing for a copy that is there ($why): $theirs")
        assertFalse(r.sentUnderTheCopyId(OTHER_DEVICE), "nor sends anything under the copy id ($why): $theirs")
        r.assertOneCopyOfTheDisplacedVersion(why)
        assertEquals(listOf("applied"), r.copyPutsTaken(THIS_DEVICE).map { it.status }, "the copy is this device's, put once ($why)")
        r.assertOtherSaysNothing(why)
        r.assertThisDeviceSaysNothingFalse(why)
    }

    /**
     * PROVES: where the server's answer shows the item's history no longer keeps the displaced version, the other device
     * copies the marked value, its text only (no file), under the copy id; this device's put of its copy, which never
     * landed, is applied over it; and the end is one copy of the displaced version with each of its files.
     *
     * RED TODAY: the other device copies the marked value with its file, under the id this device's copy derives for that
     * file; this device's upload of it is refused as taken, and its next run ends quietly on the copy id taken: "the copy
     * holds the displaced version's fields" fails on the marked value.
     *
     * GREEN WITH: the road for a marked row copying the marked value's text only where the history answer has no version
     * below the marked revision; this device's copy ending only on the answer to its own put, applied over the copy found.
     */
    @Test
    fun whereTheHistoryNoLongerKeepsTheVersion_theOtherDeviceCopiesTheMarkedValueTextOnly_andThisDevicePutsItsVersionOverIt() = runBlocking<Unit> {
        var first: WireItem? = null
        var ran = false
        val r = race { played, other ->
            server.historyNotKept += played.itemId
            otherSyncsWhileThisCopyReads(played, other) { ran = true; first = copyRowOf(played) }
        }
        val why = "the history answers that it keeps no version below the marked revision"
        assertTrue(ran, "rig: the other device synced while this device's copy was reading its files: ${r.rig.server.trail}")
        r.settleBoth()

        r.assertOneCopyOfTheDisplacedVersion(why)
        val textOnly = assertNotNull(first, "the other device wrote a copy under the copy id ($why): ${r.rig.server.trail}")
        val doc = r.rig.coWriter.decryptItem(textOnly)
        assertTrue(doc.login?.password == "mine-pw" && doc.login?.username == "admin", "the other device's copy held the marked value ($why): ${doc.login}")
        assertTrue(doc.attachments.isEmpty() && textOnly.attachmentIds.isEmpty(), "its text only: it named no file ($why): ${doc.attachments.map { it.name }}")
        assertTrue(r.rig.server.trailOf(OTHER_DEVICE).none { it.startsWith("upload:") }, "the other device uploaded no file for it ($why): ${r.rig.server.trailOf(OTHER_DEVICE)}")
        assertTrue(r.copyPutsTaken(THIS_DEVICE).any { it.status == "conflict" }, "this device put its version over it ($why): ${r.rig.server.trailOf(THIS_DEVICE)}")
        r.assertOtherSaysNothing(why)
        r.assertThisDeviceSaysNothingFalse(why)
    }

    /**
     * A history read of the other device answered with [fault] ("503", "404" or "no answer") while this device's copy
     * waits (its read of the receipt answered 503, on this device only): no copy from the other device, the mark stays,
     * nothing said, over later pulls too. Then the history is served: the other device's next pull builds the copy from
     * it, with each file. Then this device's copy runs, and the end is one copy of the displaced version with each of its
     * files.
     */
    private suspend fun historyReadFails(fault: String) {
        val r = race { played, _ ->
            server.faultyOn["$THIS_DEVICE|${played.receipt.id}"] = 503
            if (fault == "no answer") server.historyUnreachable = true else server.historyFault = fault.toInt()
        }
        val why = "the other device's history read: $fault"
        val s = r.rig.server
        r.other.settle(1)
        assertTrue(r.rig.others(r.itemId).isEmpty(), "no copy from the other device while its history read fails ($why): ${r.rig.namesOf(r.rig.others(r.itemId))}; ${s.trailOf(OTHER_DEVICE)}")
        assertTrue(r.rig.marked(r.itemId), "the mark stays for a later pull ($why): ${s.trail}")
        assertTrue(s.trailOf(OTHER_DEVICE).any { it.startsWith("refused-versions:${r.itemId}:") }, "the other device asked for the item's history ($why): ${s.trailOf(OTHER_DEVICE)}")
        r.assertOtherSaysNothing("$why, while its read fails")
        r.other.settle(2)
        assertTrue(r.rig.others(r.itemId).isEmpty() && r.rig.marked(r.itemId), "still no copy and still marked at later pulls ($why): ${s.trail}")
        r.assertOtherSaysNothing("$why, at later pulls")

        s.historyFault = null
        s.historyUnreachable = false
        r.other.settle(1)
        r.assertHoldsTheDisplacedVersion(s.rows[r.copyId], "$why, then served: a later pull builds the copy from the history")
        val theirs = s.trailOf(OTHER_DEVICE)
        // A served history read after the last refused one, and before the copy's put: a later read (one before a flag
        // clear) may follow the put, so the served read is found between the refusals and the put, not as the last one.
        val put = theirs.indexOf("put:${r.copyId}:applied")
        val lastRefused = theirs.indexOfLast { it.startsWith("refused-versions:${r.itemId}:") }
        assertTrue(put > lastRefused && (lastRefused + 1 until put).any { theirs[it] == "versions:${r.itemId}" }, "read from the history after its refusals, then put ($why): $theirs")
        r.assertOtherSaysNothing("$why, once its copy landed")

        s.faultyOn.clear()
        r.settleBoth()
        r.assertOneCopyOfTheDisplacedVersion(why)
        r.assertOtherSaysNothing(why)
        r.assertThisDeviceSaysNothingFalse(why)
    }

    /**
     * PROVES: a history read answered 503 makes no copy and leaves the mark for a later pull, saying nothing; a later pull
     * with the history served builds the copy from it, with each file; the end is one copy of the displaced version.
     *
     * RED TODAY: the road for a marked row reads no history: it copies the marked value at once: "no copy from the other
     * device while its history read fails" fails.
     *
     * GREEN WITH: the road for a marked row reading the history first, and making no copy and leaving the mark when that
     * read gets a fault.
     */
    @Test
    fun aHistoryReadAnsweredWithAFault_makesNoCopyAndLeavesTheMark_andALaterPullBuildsTheCopyFromTheHistory() = runBlocking<Unit> {
        historyReadFails("503")
    }

    /**
     * PROVES: the same as the test above for a history read that gets no answer at all.
     *
     * RED TODAY: as above: "no copy from the other device while its history read fails" fails.
     *
     * GREEN WITH: as above, for no answer.
     */
    @Test
    fun aHistoryReadWithNoAnswer_makesNoCopyAndLeavesTheMark_andALaterPullBuildsTheCopyFromTheHistory() = runBlocking<Unit> {
        historyReadFails("no answer")
    }

    /**
     * PROVES: the same as the tests above for a history read answered 404 `not_found`. The server answers this read 200,
     * or 403 where the caller may not read the item, never 404: a 404, like no answer, a 5xx or a 403, is a read that
     * failed. Only a 200 whose list lacks the displaced version says the version is no longer kept.
     *
     * RED TODAY: as above: "no copy from the other device while its history read fails" fails.
     *
     * GREEN WITH: as above, for a 404.
     */
    @Test
    fun aHistoryReadAnswered404_makesNoCopyAndLeavesTheMark_andALaterPullBuildsTheCopyFromTheHistory() = runBlocking<Unit> {
        historyReadFails("404")
    }

    /**
     * The other device gives up its copy [way] while this device's copy waits (its read of the receipt answered 503, on
     * this device only): over four of the other device's syncs it says nothing and leaves nothing under the copy id. Then
     * this device's fault is over (what made the other device give up stays), and this device's copy lands with its files.
     */
    private suspend fun otherDeviceGivesUp(way: String) {
        val r = race { played, _ ->
            server.faultyOn["$THIS_DEVICE|${played.receipt.id}"] = 503
            if (way == REFUSED_FOR_GOOD) {
                server.refuseRowOn = { device, m -> if (device == OTHER_DEVICE && m.op == "put" && m.itemId != played.itemId && m.baseItemRev == 0L) "item_attachment_quota" else null }
            } else {
                server.garbledOn += "$OTHER_DEVICE|${played.passport.id}"
            }
        }
        val why = "the other device gives up: $way"
        val s = r.rig.server
        for (n in 1..OTHER_SYNCS) {
            r.other.settle(1)
            r.assertOtherSaysNothing("$why, at its sync $n")
        }
        assertNull(s.rows[r.copyId], "the other device leaves nothing under the copy id ($why): ${s.trailOf(OTHER_DEVICE)}")
        assertTrue(r.copyPutsTaken(OTHER_DEVICE).isEmpty(), "no put of the other device under the copy id was taken ($why): ${s.trailOf(OTHER_DEVICE)}")

        s.faultyOn.remove("$THIS_DEVICE|${r.played.receipt.id}")
        r.settleBoth()
        r.assertOneCopyOfTheDisplacedVersion(why, markOffAfterACopy = false)
        assertEquals(listOf("applied"), r.copyPutsTaken(THIS_DEVICE).map { it.status }, "the copy is this device's, put once ($why): ${s.trailOf(THIS_DEVICE)}")
        r.assertOtherSaysNothing(why)
        r.assertThisDeviceSaysNothingFalse(why)
    }

    /**
     * PROVES: the other device's copy put refused for good (its row `rejected` `item_attachment_quota`, the code every
     * engine gives a copy up for, on that device only) gives its copy up saying nothing and leaving nothing under the copy
     * id, and this device's copy still lands with its files.
     *
     * RED TODAY: the other device's copy of the marked value waits on the refusal and says so (a line about the copy on the
     * other device): "the other device says nothing of the copy" fails at its first sync. (Its upload of the file the two
     * copies share also took the id this device's copy derives for it, so this device's copy would wait for good as well.)
     *
     * GREEN WITH: a copy job of the road for a marked row that gives up on a refusal for good and raises no notice in any
     * state.
     */
    @Test
    fun theOtherDeviceGivesUpACopyPutRefusedForGood_leavesNothingUnderTheCopyIdAndSaysNothing_andThisDevicesCopyLands() = runBlocking<Unit> {
        otherDeviceGivesUp(REFUSED_FOR_GOOD)
    }

    /**
     * PROVES: a file of the displaced version that does not open on the other device (the passport served to it with one
     * byte changed) gives the other device's copy up, saying nothing, leaving nothing under the copy id, and this device's
     * copy still lands with its files.
     *
     * RED TODAY: the other device's copy of the marked value waits on the file that does not open and says the copy
     * waits: "the other device says nothing of the copy" fails at its first sync.
     *
     * GREEN WITH: a copy job of the road for a marked row that gives up on a file that does not open there, leaving nothing
     * and raising no notice.
     */
    @Test
    fun theOtherDeviceGivesUpOnAFileThatDoesNotOpenThere_leavesNothingUnderTheCopyIdAndSaysNothing_andThisDevicesCopyLands() = runBlocking<Unit> {
        otherDeviceGivesUp(DOES_NOT_OPEN_THERE)
    }

    /**
     * Arms the server so that this device's first put of its copy is applied and its answer lost; with [offlineAfter],
     * this device then gets no answer to anything until the test clears [SyncCopyServer.offline]. [lost] is set once.
     */
    private fun SyncCopyRig.loseTheAnswerToThisDevicesCopyPut(played: PlayedSyncConflict, offlineAfter: Boolean, lost: () -> Unit) {
        var done = false
        server.loseAnswerOf = { device, ms ->
            if (!done && device == THIS_DEVICE && ms.any { it.op == "put" && it.itemId != played.itemId && it.baseItemRev == 0L }) {
                done = true
                if (offlineAfter) server.offline += THIS_DEVICE
                lost()
                true
            } else {
                false
            }
        }
    }

    /**
     * This device's put of its copy lands and its answer is lost; with [restart], its next pull gets no answer either and
     * the app restarts before it syncs again. Then both devices sync: nothing of this device's is applied twice, the copy
     * holds the first put's version, and the end is one copy of the displaced version with each of its files.
     */
    private suspend fun lostAnswer(restart: Boolean) {
        var lost = false
        val r = race { played, _ -> loseTheAnswerToThisDevicesCopyPut(played, offlineAfter = restart) { lost = true } }
        val why = if (restart) "the answer to this device's put of its copy lost, then a restart before any pull" else "the answer to this device's put of its copy lost"
        val s = r.rig.server
        assertTrue(lost, "rig: the answer to this device's put of the copy was lost: ${s.trail}")
        val firstPut = assertNotNull(s.rows[r.copyId], "rig: this device's put of the copy landed: ${s.trail}")
        if (restart) {
            r.rig.restart()
            s.offline.clear()
        }
        r.settleBoth()
        assertEquals(
            1, r.copyPutsTaken(THIS_DEVICE).size,
            "nothing of this device's copy applied twice: a put of it sent again under the job's one mutation id is answered from the server's journal ($why): ${s.trailOf(THIS_DEVICE)}",
        )
        assertEquals(firstPut.blob, s.rows[r.copyId]?.blob, "the copy holds the first put's version ($why)")
        r.assertOneCopyOfTheDisplacedVersion(why)
        r.assertThisDeviceSaysNothingFalse(why)
        r.assertOtherSaysNothing(why)
    }

    /**
     * PROVES: the answer to this device's put of its copy lost (the put landed): nothing is applied twice. Its next run
     * ends on the answer to its own put, sent again under the copy job's one mutation id and answered from the server's
     * journal (or, today, on the pull that brings the copy); the copy holds the first put's version, the end is one copy of
     * the displaced version with each of its files.
     *
     * TODAY: green (the pull after the lost answer brings the copy, and the run that then finds it ends); it must stay
     * green once a copy ends only on the answer to its own put.
     */
    @Test
    fun aLostAnswerToThisDevicesPutOfTheCopy_nothingIsAppliedTwice() = runBlocking<Unit> {
        lostAnswer(restart = false)
    }

    /**
     * PROVES: the copy job's one mutation id outlives a restart: the answer to its put of the copy lost, its next pull
     * failing too, and the app restarted before it syncs again, its first run after the restart (before any pull) applies
     * nothing a second time: a put sent again under that id is answered from the server's journal; the copy holds the first
     * put's version, the end is one copy of the displaced version with each of its files.
     *
     * RED TODAY: the run after the restart sends the copy's put again under a new mutation id, and the server applies it a
     * second time, over the copy: "nothing of this device's copy applied twice" fails with two.
     *
     * GREEN WITH: the copy job's put sent, and sent again, under its one mutation id, kept with the job in its sealed
     * record.
     */
    @Test
    fun aLostAnswerToThisDevicesPutOfTheCopy_thenARestartBeforeAnyPull_nothingIsAppliedTwice() = runBlocking<Unit> {
        lostAnswer(restart = true)
    }

    /**
     * PROVES: an applied put of this device's copy whose answer was lost, then an ordinary edit of the copy on the other
     * device: this device's next run leaves the edit standing. This device's put lands, its answer is lost, and its next
     * pull gets no answer either; the other device pulls the copy and saves an edit of it (its notes); then this device
     * syncs again: the copy still holds the edit as saved, nothing of this device's copy is applied a second time, and the
     * vault holds the item and that one copy, nothing marked.
     *
     * RED TODAY: the run after the lost answer, before any pull, sends the copy's put again under a new mutation id, and
     * the server applies it over the edited copy: "the edit on the other device stands" fails.
     *
     * GREEN WITH: the copy job's put sent again only under its one mutation id, answered from the server's journal.
     */
    @Test
    fun aLostAnswerToThisDevicesPutOfTheCopy_thenAnEditOfTheCopyOnTheOtherDevice_thisDevicesNextRunLeavesTheEditStanding() = runBlocking<Unit> {
        var lost = false
        val r = race { played, _ -> loseTheAnswerToThisDevicesCopyPut(played, offlineAfter = true) { lost = true } }
        val why = "the answer to this device's put of its copy lost, then an edit of the copy on the other device"
        val s = r.rig.server
        assertTrue(lost && s.rows[r.copyId] != null, "rig: this device's put of the copy landed and its answer was lost: ${s.trail}")
        r.other.settle(1)
        val held = assertNotNull(r.other.engine.open(r.copyId), "rig: the other device holds the copy: ${s.trailOf(OTHER_DEVICE)}")
        runCatching { r.other.engine.saveWithUploads(r.copyId, held.doc.copy(notes = EDITED), emptyList(), r.rig.v) }
        val editedRow = s.rows.getValue(r.copyId)
        assertEquals(EDITED, r.rig.coWriter.decryptItem(editedRow).notes, "rig: the edit landed: ${s.trailOf(OTHER_DEVICE)}")

        s.offline.clear()
        r.settleBoth()
        val now = s.rows.getValue(r.copyId)
        assertEquals(EDITED, r.rig.coWriter.decryptItem(now).notes, "the edit on the other device stands ($why): ${s.trail}")
        assertEquals(editedRow.blob, now.blob, "the copy holds the edit as it was saved, nothing put over it ($why)")
        assertEquals(1, r.copyPutsTaken(THIS_DEVICE).size, "nothing of this device's copy applied twice ($why): ${s.trailOf(THIS_DEVICE)}")
        val live = s.rows.values.filter { it.vaultId == r.rig.v && !it.deleted }
        assertEquals(setOf(r.itemId, r.copyId), live.map { it.itemId }.toSet(), "the vault holds the item and the one copy ($why): ${r.rig.namesOf(live)}")
        assertFalse(now.conflict, "the copy is not marked ($why): ${s.trail}")
        assertFalse(r.rig.marked(r.itemId), "the item's mark is cleared ($why): ${s.trail}")
        r.rig.assertWinnerKept(r.played, why)
        r.assertOtherSaysNothing(why)
    }

    /**
     * PROVES: the other device's uploads for its copy never make this device's uploads fail: with the other device's copy
     * landing while this device's copy reads its files, no upload of this device's is refused (as taken, or otherwise),
     * each of its files goes up, and the two devices upload under ids of their own, none shared.
     *
     * RED TODAY: the other device uploads the file the two versions share under the id this device's copy derives for it,
     * with other bytes: this device's upload of it is refused `attachment_id_taken`: "no upload of this device's is refused"
     * fails.
     *
     * GREEN WITH: the road for a marked row uploading under fresh ids, never this device's derived ones.
     */
    @Test
    fun theOtherDevicesUploadsForItsCopyNeverMakeThisDevicesUploadsFail() = runBlocking<Unit> {
        var ran = false
        val r = race { played, other -> otherSyncsWhileThisCopyReads(played, other) { ran = true } }
        val why = "the other device's copy lands while this device's copy reads its files"
        assertTrue(ran, "rig: the other device synced while this device's copy was reading its files: ${r.rig.server.trail}")
        r.settleBoth()
        val mine = r.rig.server.trailOf(THIS_DEVICE)
        assertTrue(mine.none { it.startsWith("refused-upload:") }, "no upload of this device's is refused, as taken or otherwise ($why): $mine")
        val ours = r.uploadsForTheCopy(THIS_DEVICE).toSet()
        val theirs = r.uploadsForTheCopy(OTHER_DEVICE).toSet()
        assertEquals(2, ours.size, "each file of this device's copy went up ($why): $mine")
        assertTrue(ours.intersect(theirs).isEmpty(), "the two devices upload under ids of their own ($why): $ours, $theirs")
    }

    // ---- controls: green today; a red control means the rig is wrong ----

    /** The rig's server keeps each item's history as the real server does, and answers its read as set, through the engine's own read. */
    @Test
    fun rig_theServerKeepsEachItemsHistory_andAnswersItsReadAsSet() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val p = rig.playConflict()
        val marked = assertNotNull(rig.server.markedRevOf(p.itemId), "the winning save was a conflict, stored marked")
        val reads = rig.server.trail.size
        val versions = rig.engine.itemVersions(p.itemId, rig.v)
        assertEquals(versions.map { it.rev }.sortedDescending(), versions.map { it.rev }, "newest first")
        val displaced = assertNotNull(versions.filter { it.rev < marked }.maxByOrNull { it.rev }, "a version below the marked revision: ${versions.map { it.rev }}")
        assertTrue(rig.carriesLosingText(displaced.doc), "the newest version below the marked revision is the displaced one")
        assertEquals(listOf(p.passport.id, p.receipt.id), displaced.doc.attachments.map { it.id }, "and it names its files")

        rig.server.historyNotKept += p.itemId
        assertTrue(rig.engine.itemVersions(p.itemId, rig.v).isEmpty(), "a history no longer kept answers no versions")
        rig.server.historyNotKept.clear()
        rig.server.historyFault = 503
        val fault = runCatching { rig.engine.itemVersions(p.itemId, rig.v) }.exceptionOrNull()
        assertTrue(fault is ApiException && fault.status == 503, "a fault: 503, got $fault")
        rig.server.historyFault = null
        rig.server.historyUnreachable = true
        val none = runCatching { rig.engine.itemVersions(p.itemId, rig.v) }.exceptionOrNull()
        assertTrue(none is IOException, "no answer: a transport failure, got $none")
        val x = p.itemId
        assertEquals(listOf("versions:$x", "versions:$x", "refused-versions:$x:503", "refused-versions:$x:offline"), rig.server.trail.drop(reads), "each read recorded as answered")
    }

    /**
     * A second device of the member holds the vault and its item, and the server tells the two devices apart: a fault, a
     * body that does not open, a refused row and a lost answer each touch only the device they are set for.
     */
    @Test
    fun rig_aSecondDeviceOfTheMemberHoldsTheVault_andTheServerTellsTheTwoDevicesApart() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val other = rig.secondDevice()
        val s = rig.server
        val x = rig.coWriter.newItemId()
        val p = rig.file(x, "passport-scan.pdf", rig.passportPlain, s.now)
        rig.write(x, rig.base.copy(attachments = listOf(p)))
        rig.engine.sync()
        other.engine.sync()
        assertEquals("Router", other.engine.item(x)?.doc?.name, "the second device holds the item of the shared vault")
        assertContentEquals(rig.passportPlain, other.engine.downloadAttachment(p), "and its file opens there")

        s.faultyOn["$OTHER_DEVICE|${p.id}"] = 503
        val fault = runCatching { other.engine.downloadAttachment(p) }.exceptionOrNull()
        assertTrue(fault is ApiException && fault.status == 503, "a fault set for the other device: 503 there, got $fault")
        assertContentEquals(rig.passportPlain, rig.engine.downloadAttachment(p), "and nothing here")
        s.faultyOn.clear()

        s.garbledOn += "$OTHER_DEVICE|${p.id}"
        val garbled = runCatching { other.engine.downloadAttachment(p) }.exceptionOrNull()
        assertTrue(garbled is CryptoException, "a body garbled for the other device does not open there, got $garbled")
        assertContentEquals(rig.passportPlain, rig.engine.downloadAttachment(p), "and still opens here")
        s.garbledOn.clear()

        s.refuseRowOn = { device, _ -> if (device == OTHER_DEVICE) "item_too_large" else null }
        runCatching { other.engine.saveWithUploads(x, rig.base.copy(notes = "from there", attachments = listOf(p)), emptyList(), rig.v) }
        assertTrue("put:$x:rejected" in s.trailOf(OTHER_DEVICE), "a row refused for the other device is refused there: ${s.trailOf(OTHER_DEVICE)}")
        runCatching { rig.engine.saveWithUploads(x, rig.base.copy(notes = "from here", attachments = listOf(p)), emptyList(), rig.v) }
        assertTrue("put:$x:applied" in s.trailOf(THIS_DEVICE), "and taken from this device: ${s.trailOf(THIS_DEVICE)}")
        s.refuseRowOn = null

        var lost = false
        s.loseAnswerOf = { device, _ -> if (!lost && device == THIS_DEVICE) true.also { lost = true } else false }
        runCatching { rig.engine.saveWithUploads(x, rig.base.copy(notes = "its answer lost", attachments = listOf(p)), emptyList(), rig.v) }
        assertTrue(lost && "answer-lost" in s.trailOf(THIS_DEVICE), "the push was answered with nothing: ${s.trailOf(THIS_DEVICE)}")
        assertEquals("its answer lost", rig.coWriter.decryptItem(s.rows.getValue(x)).notes, "and still applied")
        s.loseAnswerOf = null

        s.offline += OTHER_DEVICE
        assertTrue(runCatching { other.engine.downloadAttachment(p) }.exceptionOrNull() is IOException, "a device set offline gets no answer")
        s.offline.clear()
        assertTrue("download:${p.id}" in s.trailOf(OTHER_DEVICE) && "download:${p.id}" in s.trailOf(THIS_DEVICE), "each device's calls are recorded under its own name")
    }

    /** The rig's server takes an upload under an id it holds only as the same bytes for the same item, as the real server does. */
    @Test
    fun rig_aSecondUploadUnderAnIdTheServerHolds_isTakenOnlyAsTheSameBytesForTheSameItem() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val api = rig.server.api()
        val x = rig.coWriter.newItemId()
        val y = rig.coWriter.newItemId()
        val id = Bytes.uuidV4FromBytes(rig.crypto.randomBytes(16))
        val body = ByteArray(100) { it.toByte() }
        api.uploadAttachment(id, x, rig.v, body)
        api.uploadAttachment(id, x, rig.v, body.copyOf())
        val otherBytes = runCatching { api.uploadAttachment(id, x, rig.v, body.copyOf().also { it[0] = 9 }) }.exceptionOrNull()
        assertTrue(otherBytes is ApiException && otherBytes.status == 400 && otherBytes.code == "attachment_id_taken", "other bytes under a held id: refused as taken, got $otherBytes")
        val otherItem = runCatching { api.uploadAttachment(id, y, rig.v, body.copyOf()) }.exceptionOrNull()
        assertTrue(otherItem is ApiException && otherItem.status == 400 && otherItem.code == "attachment_id_taken", "the same bytes for another item: refused as taken, got $otherItem")
        assertEquals(listOf("upload:$id:$x", "upload:$id:$x", "refused-upload:$id:$x:attachment_id_taken", "refused-upload:$id:$y:attachment_id_taken"), rig.server.trail)
        assertContentEquals(body, rig.server.files.getValue(id).body, "the first bytes stay")
    }

    private companion object {
        const val REFUSED_FOR_GOOD = "its copy put refused for good"
        const val DOES_NOT_OPEN_THERE = "a file that does not open there"

        /** The notes of the other device's edit of the copy. */
        const val EDITED = "edited on the other device"

        /** Syncs of the other device while this device's copy waits: more than the three a file that does not open is counted on. */
        const val OTHER_SYNCS = 4
    }
}
