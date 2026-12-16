package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.SyncEngineConflictCopySeam as Seam
import io.silencelen.andvari.core.model.Mutation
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
 * The conflict road of [SyncEngine] (the engine the session binder and the autofill vault build) over an item with files,
 * when the server does not hand over a source file, or does not take the copy. Every test plays the same conflict
 * ([SyncCopyRig.playConflict]): the co-writer's version (text changed, a file "receipt.png" added beside the item's
 * "passport-scan.pdf") lands first and loses to this device's save from the older revision. The server keeps the real
 * server's rules for files and conflicts ([SyncCopyServer]).
 *
 * The rules: a source file the server answers 403 `no_grant` (it does not hold the file for this caller) is left out of
 * the copy, which lands with its text and every other file, and the person is told which, unless this device still
 * holds that file's bytes, which are then used; any other answer (a fault, no answer) waits. While a copy waits the
 * conflict mark stays, nothing stands in the copy's place, the losing version stays on this device and readable, and the
 * person is told per vault, in the form that matches where it is kept; a refusal of the copy's own put that can pass
 * waits the same way and never drops the version. A refusal of its put that the server repeats for as long as the copy
 * is sent as it is (the error code decides, not the status) gives the copy up once: nothing of it is kept or sent again,
 * and the person is told once that it could not be saved and that the change is still in the item's history. A put of a
 * copy never names a file of the version it copies.
 *
 * The happy path (a copy with files lands under fresh ids bound to it) is pinned by [SyncEngineConflictCopyFilesTest];
 * these are its refusal twins.
 */
class SyncEngineConflictCopyRefusalsTest {

    /** While the copy has not landed: the mark stays, nothing is in its place, the losing version is here, the person is told. */
    private fun heldAndTold(rig: SyncCopyRig, p: PlayedSyncConflict, why: String) {
        assertTrue(rig.marked(p.itemId), "the mark stays while the copy has not landed ($why): ${rig.server.trail}")
        assertTrue(rig.others(p.itemId).isEmpty(), "nothing landed in the copy's place ($why): ${rig.namesOf(rig.others(p.itemId))}")
        assertTrue(Seam.versionsKept(rig).any { rig.carriesLosingText(it) }, "the losing version is kept on this device, readable ($why)")
        assertTrue(rig.engine.notices().none { it.vaultId == rig.v && it.kind == "write-rejected" }, "nothing says the copy was dropped ($why): ${rig.engine.notices().map { it.kind }}")
        if (rig.durable) {
            assertTrue(Seam.toldCopyWaitsKept(rig.engine, rig.v), "the person is told the copy waits, kept on this device ($why)")
            assertFalse(Seam.toldCopyWaitsHeld(rig.engine, rig.v), "not in the memory-only form, with the offline copy on ($why)")
        } else {
            assertTrue(Seam.toldCopyWaitsHeld(rig.engine, rig.v), "the person is told the copy waits, held in memory only ($why)")
            assertFalse(Seam.toldCopyWaitsKept(rig.engine, rig.v), "not in the kept form, with the offline copy off ($why)")
        }
        rig.assertWinnerKept(p, why)
    }

    private val both: (SyncCopyRig) -> Map<String, ByteArray> = { mapOf("passport-scan.pdf" to it.passportPlain, "receipt.png" to it.receiptPlain) }

    /**
     * PROVES: a source file the server answers 403 `no_grant` is left out, and only it: the copy lands with the losing
     * text and the other file under a fresh id bound to the copy, byte for byte; the copy's document names no reference to
     * the left-out file; the mark comes off only after the copy is applied; and the person is told, once, the approved line
     * that names the item and the left-out file ([Seam.filesLeftOutLine], matched through the seam).
     *
     * RED TODAY: no copy lands at all. `materializeConflictFromServerItem` puts the losing document with its ORIGINAL file
     * refs (passport and receipt, both bound to the item), the server answers `rejected` `attachment_mismatch` and the
     * drain drops the row; the pull's fallback then copies the winner (refused the same way) and its flag-clear takes the
     * mark off. "exactly one copy landed" fails with none.
     *
     * GREEN WITH: SyncEngine's copy reads each source file, leaves out one answered 403 `no_grant`, uploads the rest under
     * fresh ids bound to the copy, puts the copy naming only those, then clears the mark; and a notice that [Seam.linesSaid] words as [Seam.filesLeftOutLine].
     */
    @Test
    fun aSourceFileTheServerNoLongerHoldsForThisCaller_isLeftOut_theCopyLandsWithItsTextAndTheOtherFile_andThePersonIsTold() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val why = "receipt answered 403 no_grant"
        val p = rig.playConflict { rig.server.withheld += it.receipt.id }
        rig.settle()

        val (copyRow, copy) = rig.assertCopyLanded(p, mapOf("passport-scan.pdf" to rig.passportPlain), why)
        assertFalse(p.receipt.id in copyRow.attachmentIds, "the copy's row does not name the left-out file ($why)")
        assertTrue(copy.attachments.none { it.id == p.receipt.id || it.name == "receipt.png" }, "the copy's document has no reference to the left-out file ($why)")
        rig.assertWinnerKept(p, why)

        val line = assertNotNull(Seam.filesLeftOutLine("Router", listOf("receipt.png")), "the approved line for one left-out file, its name known")
        assertTrue("Router" in line && "receipt.png" in line && "passport-scan.pdf" !in line, "the line names the item and the left-out file only: $line")
        val said = Seam.linesSaid(rig.engine, rig.v)
        assertEquals(1, said.count { it == line }, "the person is told once which file was left out: $said")
        assertTrue(Seam.versionsKept(rig).none { rig.carriesLosingText(it) }, "nothing waits once the copy landed ($why)")
        assertFalse(Seam.toldCopyWaitsKept(rig.engine, rig.v), "no copy is said to wait once it landed ($why)")
    }

    /**
     * PROVES: a source file answered with a fault (500), or with no answer at all, is never left out: nothing lands, the
     * mark stays, the losing version stays on this device and readable, nothing says it was dropped, and the person is told
     * per vault that the copy waits (kept form); syncs go on and that holds; once the server is healthy the copy lands with
     * EVERY file under fresh ids, and only then the mark comes off.
     *
     * RED TODAY: the mark is cleared. The base never reads the files: its copy names the source ids, is refused
     * `attachment_mismatch` and dropped (a `write-rejected` notice), and the pull's fallback clears the flag with no copy.
     * "the mark stays" fails on the first sync.
     *
     * GREEN WITH: a copy job that waits on any answer but 403 `no_grant`, keeps the losing version, says [Seam.toldCopyWaitsKept], keeps the mark,
     * and runs again on each drain.
     */
    @Test
    fun aSourceFileAnsweredWithAFaultOrNoAnswer_waits_theMarkAndTheVersionStay_andTheCopyLandsWithEveryFileOnceTheServerIsHealthy() = runBlocking<Unit> {
        for (fault in listOf("500", "no answer")) {
            val rig = SyncCopyRig()
            val why = "receipt download: $fault"
            val p = rig.playConflict { if (fault == "500") rig.server.faulty[it.receipt.id] = 500 else rig.server.unreachable += it.receipt.id }
            rig.settle()
            heldAndTold(rig, p, why)
            rig.settle(3)
            heldAndTold(rig, p, "$why, later")

            rig.server.lift()
            rig.settle()
            rig.assertCopyLanded(p, both(rig), why)
            rig.assertWinnerKept(p, why)
            assertFalse(Seam.toldCopyWaitsKept(rig.engine, rig.v), "the waiting notice goes once the copy landed ($why)")
        }
    }

    /**
     * PROVES: the waiting copy and the losing version survive a restart (a new engine over the same cache file, the server
     * still failing): after it the mark still stays, the version is still here and readable, the person is still told
     * (kept form); when the server recovers the copy lands with every file, and only then the mark comes off.
     *
     * RED TODAY: the mark is cleared on the first sync, before any restart (as in the test above): the copy naming the
     * source ids is refused and dropped, and the fallback clears the flag.
     *
     * GREEN WITH: the copy job (or whatever keeps the losing version for it) kept in the durable cache and picked up by the
     * new engine after `hydrate`.
     */
    @Test
    fun theWaitingCopySurvivesARestart_whileTheServerStillFails_andLandsOnceItRecovers() = runBlocking<Unit> {
        val rig = SyncCopyRig(durable = true)
        val why = "receipt download: 500"
        val p = rig.playConflict { rig.server.faulty[it.receipt.id] = 500 }
        rig.settle()
        heldAndTold(rig, p, why)

        rig.restart()
        rig.settle()
        heldAndTold(rig, p, "$why, after a restart")

        rig.server.lift()
        rig.settle()
        rig.assertCopyLanded(p, both(rig), "$why, after a restart")
        rig.assertWinnerKept(p, why)
    }

    /**
     * PROVES: with the offline copy off (the engine's cache in memory only) the waiting copy is told in the memory-only form
     * ([Seam.toldCopyWaitsHeld]), never the kept form; meanwhile the mark stays and the losing version is held in this
     * session, readable; once the server recovers, in the same session, the copy lands with every file. Nothing is asserted
     * across a restart: this form says a restart ends it.
     *
     * RED TODAY: the mark is cleared on the first sync (the copy naming the source ids is refused and dropped, and the
     * fallback clears the flag).
     *
     * GREEN WITH: the same waiting copy as the kept case, and a notice in the memory-only form where the cache is not
     * durable ([Seam.toldCopyWaitsHeld]).
     */
    @Test
    fun withTheOfflineCopyOff_theWaitingCopyIsToldAsHeldInMemoryOnly_andLandsOnceTheServerRecovers() = runBlocking<Unit> {
        val rig = SyncCopyRig(durable = false)
        val why = "receipt download: 500, memory only"
        val p = rig.playConflict { rig.server.faulty[it.receipt.id] = 500 }
        rig.settle()
        heldAndTold(rig, p, why)

        rig.server.lift()
        rig.settle()
        rig.assertCopyLanded(p, both(rig), why)
        assertFalse(Seam.toldCopyWaitsHeld(rig.engine, rig.v), "the waiting notice goes once the copy landed ($why)")
    }

    private enum class PutRefusal { ROW_QUOTA_EXCEEDED, ROW_ITEM_ATTACHMENT_QUOTA, PUSH_FORBIDDEN, PUSH_SERVER_FAULT }

    /** The server refuses the copy's own put (a put of a new item in the vault, not the item itself) as [refusal] says. */
    private fun arm(rig: SyncCopyRig, itemId: String, refusal: PutRefusal) {
        val isCopy = { m: Mutation -> m.op == "put" && m.itemId != itemId && m.vaultId == rig.v && m.baseItemRev == 0L }
        when (refusal) {
            PutRefusal.ROW_QUOTA_EXCEEDED -> rig.server.refuseRow = { m -> if (isCopy(m)) "quota_exceeded" else null }
            PutRefusal.ROW_ITEM_ATTACHMENT_QUOTA -> rig.server.refuseRow = { m -> if (isCopy(m)) "item_attachment_quota" else null }
            PutRefusal.PUSH_FORBIDDEN -> rig.server.refusePush = { ms -> if (ms.any(isCopy)) 403 to "no_grant" else null }
            PutRefusal.PUSH_SERVER_FAULT -> rig.server.refusePush = { ms -> if (ms.any(isCopy)) 503 to "unavailable" else null }
        }
    }

    /**
     * PROVES: a refusal of the copy's own put that can pass (its row `rejected` for the owner's room, or the whole push
     * answered 403) waits: the mark stays, nothing stands in the copy's place, the losing version and its text stay on
     * this device, nothing says it was dropped, the person is told; syncs go on and that holds; once the refusal is lifted
     * the copy lands with every file, and only then the mark comes off.
     *
     * RED TODAY (the first refusal run, the row `rejected` `quota_exceeded`): the mark is cleared. The base's copy row is
     * `rejected`, and `rejectRow` drops it (the losing version with it: it was only in the queue) with a `write-rejected`
     * notice; the pull's fallback clears the flag. For the 403 push the base keeps the queued copy and the mark, but says
     * nothing ([Seam.toldCopyWaitsKept]), and after the lift its copy names the source ids and is refused.
     *
     * GREEN WITH: a refused copy put leaves the copy job waiting, with no reject row and the losing version kept.
     */
    @Test
    fun aRefusedPutOfTheCopyItself_waits_andNeverDropsTheLosingVersionOrItsText() = runBlocking<Unit> {
        for (refusal in listOf(PutRefusal.ROW_QUOTA_EXCEEDED, PutRefusal.PUSH_FORBIDDEN)) {
            val rig = SyncCopyRig()
            val why = refusal.name
            val p = rig.playConflict { arm(rig, it.itemId, refusal) }
            rig.settle()
            heldAndTold(rig, p, why)
            rig.settle(3)
            heldAndTold(rig, p, "$why, later")

            rig.server.lift()
            rig.settle()
            rig.assertCopyLanded(p, both(rig), why)
            rig.assertWinnerKept(p, why)
        }
    }

    /** Once the copy is given up: nothing of it is kept to send again, and nothing says it waits. */
    private fun givenUp(rig: SyncCopyRig, why: String) {
        assertTrue(Seam.versionsKept(rig).none { rig.carriesLosingText(it) }, "nothing of the copy waits once it is given up ($why)")
        assertFalse(Seam.toldCopyWaitsKept(rig.engine, rig.v), "no copy is said to wait once it is given up ($why)")
        assertFalse(Seam.toldCopyWaitsHeld(rig.engine, rig.v), "nor said to wait in this session ($why)")
    }

    /** Where the server's trail records a put of the copy (a put of any item but [itemId]), in order. */
    private fun copyPuts(rig: SyncCopyRig, itemId: String): List<Int> {
        val t = rig.server.trail
        return t.indices.filter { t[it].startsWith("put:") && !t[it].startsWith("put:$itemId:") }
    }

    /** Where the server's trail records an upload bound to the item [copyId], in order. */
    private fun uploadsFor(rig: SyncCopyRig, copyId: String): List<Int> {
        val t = rig.server.trail
        return t.indices.filter { t[it].startsWith("upload:") && t[it].endsWith(":$copyId") }
    }

    /**
     * PROVES: a refusal of the copy's own put that the server repeats for as long as the copy is sent as it is (its row
     * `rejected` for the item's file room, `item_attachment_quota`: the server counts only the files a put names against
     * its per-item ceiling, so a copy of a version that already landed with the same files meets it only when that ceiling
     * was lowered) is given up once: no put of the copy names a file of the version it copies; nothing stands in the
     * copy's place; the version saved here is kept; nothing of the copy waits on this device and nothing says it waits; the
     * copy is put once and given up at that answer, and nothing of it is sent again (no put, no upload) at later syncs or
     * after the lift; and the person is told once, in the approved line that says the copy could not be saved and that the
     * change is still in the item's history ([Seam.givenUpLine], found among [Seam.linesSaid]). Whether the mark comes off
     * at a give-up is not judged here.
     *
     * RED TODAY: the copy's put names the source files: "no put of the copy names a file of the version it copies" fails.
     * Built to wait, as for a refusal that can pass: "nothing of the copy waits once it is given up" fails.
     *
     * GREEN WITH: a copy put answered `item_attachment_quota` gives the copy up at once (its job and kept bodies removed
     * together), a notice that [Seam.linesSaid] words as [Seam.givenUpLine] raised once, nothing of the copy sent again.
     */
    @Test
    fun aPutOfTheCopyRefusedForGood_isGivenUpOnce_saidOnce_andNothingOfItIsSentAgain() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val why = "copy put refused for good: row item_attachment_quota"
        val named = ArrayList<String>()
        val p = rig.playConflict { played ->
            arm(rig, played.itemId, PutRefusal.ROW_ITEM_ATTACHMENT_QUOTA)
            val armed = rig.server.refuseRow
            rig.server.refuseRow = { m -> armed?.invoke(m)?.also { named += m.item?.attachmentIds.orEmpty() } }
        }
        val t = rig.server.trail
        rig.settle()
        assertTrue(named.none { it == p.passport.id || it == p.receipt.id }, "no put of the copy names a file of the version it copies ($why): $named")
        assertTrue(copyPuts(rig, p.itemId).isNotEmpty(), "rig: the copy's put was sent and refused ($why): $t")
        assertTrue(rig.others(p.itemId).isEmpty(), "nothing landed in the copy's place ($why): ${rig.namesOf(rig.others(p.itemId))}")
        rig.assertWinnerKept(p, why)
        givenUp(rig, why)

        val puts = copyPuts(rig, p.itemId)
        val copyId = t[puts.first()].split(":")[1]
        assertEquals(1, puts.size, "refused for good, the copy is put once and given up at that answer ($why): $t")
        assertTrue(uploadsFor(rig, copyId).none { it > puts[0] }, "nothing of the copy goes up after it is given up ($why): $t")
        val upsAtGiveUp = uploadsFor(rig, copyId).size

        rig.settle(3)
        assertEquals(1, copyPuts(rig, p.itemId).size, "a copy given up is never put again ($why): $t")
        assertEquals(upsAtGiveUp, uploadsFor(rig, copyId).size, "nor are its files uploaded again ($why): $t")
        givenUp(rig, "$why, later")
        val line = assertNotNull(Seam.givenUpLine("Router"), "the given-up line exists in the approved wording ($why)")
        val said = Seam.linesSaid(rig.engine, rig.v)
        assertEquals(1, said.count { it == line }, "the person is told once that the copy could not be saved ($why): $said")

        rig.server.lift()
        rig.settle()
        assertEquals(1, copyPuts(rig, p.itemId).size, "no put of the copy after the lift: it was given up, not left waiting ($why): $t")
        assertTrue(rig.others(p.itemId).isEmpty(), "no copy lands after the lift ($why)")
        rig.assertWinnerKept(p, "$why, after the lift")
    }

    /**
     * PROVES: a file whose bytes this device still holds is used, never left out. The copy's first run reads both source
     * files and keeps their upload-ready bodies on this device, but cannot finish: the push of the copy's put is answered
     * 503, a fault, so the copy waits. Two days then pass on the server's clock and its sweep runs: it takes the receipt
     * (only the losing version named it), which the server from then on answers 403 `no_grant`, and every upload the first
     * run made for the copy. Then the fault lifts: the copy lands with BOTH files, made from the bodies this device kept,
     * byte for byte, under fresh ids bound to the copy, and no line says a file was left out.
     *
     * RED TODAY: the copy's run reads no file (its put names the source files and is pushed as it is): "the copy's run read
     * the receipt while the server still held it" fails.
     *
     * GREEN WITH: the copy's upload-ready bodies kept at rest before anything of it goes up, and on every later run each
     * file taken from its kept body, whatever the server answers for its source.
     */
    @Test
    fun aFileWhoseBytesThisDeviceStillHolds_isUsed_neverLeftOut() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val why = "receipt read and kept here, then swept and answered 403 no_grant"
        val p = rig.playConflict { arm(rig, it.itemId, PutRefusal.PUSH_SERVER_FAULT) }
        rig.settle()
        assertTrue("download:${p.receipt.id}" in rig.server.trail, "the copy's run read the receipt while the server still held it ($why): ${rig.server.trail}")
        assertTrue("push-refused:503" in rig.server.trail, "rig: the push of the copy's put was answered 503 ($why): ${rig.server.trail}")
        heldAndTold(rig, p, "$why, before the sweep")

        rig.server.lift()
        rig.server.now += 2 * 86_400_000L
        val gone = rig.server.sweep()
        assertTrue(p.receipt.id in gone, "rig: the sweep took the receipt, which the server now answers 403 no_grant ($why): $gone")
        assertTrue(rig.server.files.values.none { it.itemId != p.itemId }, "rig: and every upload the first run made for the copy ($why)")
        rig.settle()

        rig.assertCopyLanded(p, both(rig), why)
        rig.assertWinnerKept(p, why)
        val leftOut = Seam.filesLeftOutLine("Router", listOf("receipt.png"))
        val said = Seam.linesSaid(rig.engine, rig.v)
        assertTrue(said.none { it == leftOut || "receipt.png" in it }, "no line says a file was left out ($why): $said")
        assertTrue(Seam.versionsKept(rig).none { rig.carriesLosingText(it) }, "nothing waits once the copy landed ($why)")
        assertFalse(Seam.toldCopyWaitsKept(rig.engine, rig.v), "no copy is said to wait once it landed ($why)")
    }

    /**
     * PROVES: SyncEngine's put path for a conflict copy refuses a copy that names a file of the version it copies (the
     * copy-of guard), before anything of it is queued or reaches the server; the same path with a copy that names none of
     * them sends it and it lands (so the refusal is the guard, not a path that refuses everything).
     *
     * RED TODAY: SyncEngine has no such guard. Through today's put path ([Seam.putConflictCopy], the plain save) the copy naming the source
     * file is sealed and sent, and the server answers `rejected` `attachment_mismatch`: "nothing of the copy reached the
     * server" fails with `put:<copyId>:rejected` in the trail.
     *
     * GREEN WITH: [Seam.putConflictCopy] calling the put path SyncEngine's conflict copies go through, which refuses a copy naming any id in
     * its copy-of set, and [Seam.isCopyGuardRefusal] recognising that refusal.
     */
    @Test
    fun aPutOfACopyNamingAFileOfTheVersionItCopies_isRefusedBeforeAnythingIsQueuedOrSent() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val p = rig.file(x, "passport-scan.pdf", rig.passportPlain, rig.server.now)
        rig.write(x, rig.losing.copy(attachments = listOf(p)))
        rig.engine.sync()
        val source = assertNotNull(rig.engine.item(x), "this device holds the item").doc
        assertEquals(listOf(p.id), source.attachments.map { it.id })

        val copyId = rig.coWriter.newItemId()
        val before = rig.server.trail.size
        val thrown = runCatching { Seam.putConflictCopy(rig.engine, copyId, rig.v, source.copy(name = "Router (conflict 2026-01-01)"), setOf(p.id)) }.exceptionOrNull()
        val sent = rig.server.trail.drop(before)
        assertTrue(sent.none { copyId in it }, "nothing of the copy reached the server: $sent")
        assertNull(rig.server.rows[copyId], "no row for the copy")
        assertTrue(rig.cache.pending().none { it.itemId == copyId }, "nothing of the copy is queued")
        assertTrue(thrown != null && Seam.isCopyGuardRefusal(thrown), "the put is refused by the copy-of guard: $thrown")
        assertEquals(p.itemId(rig), x, "the source file is still bound to the item")

        val clean = rig.coWriter.newItemId()
        Seam.putConflictCopy(rig.engine, clean, rig.v, source.copy(name = "Router (conflict 2026-01-02)", attachments = emptyList()), setOf(p.id))
        assertNotNull(rig.server.rows[clean], "a copy naming none of the source files goes through the same path and lands")
    }

    private fun AttachmentRef.itemId(rig: SyncCopyRig): String? = rig.server.files[id]?.itemId

    // ---- controls: green today; a red control means the rig is wrong ----

    /** The rig's server answers downloads as the real server does, through the engine's own download. */
    @Test
    fun rig_theServerAnswersAWithheldGoneFaultyOrUnreachableFileAsTheRealServerDoes() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val refs = (1..4).map { rig.file(x, "f$it.bin", rig.receiptPlain, rig.server.now) }
        rig.write(x, rig.base.copy(attachments = refs))
        rig.engine.sync()
        assertContentEquals(rig.receiptPlain, rig.engine.downloadAttachment(refs[0]), "a file it holds opens")

        rig.server.withheld += refs[1].id
        val withheld = runCatching { rig.engine.downloadAttachment(refs[1]) }.exceptionOrNull()
        assertTrue(withheld is ApiException && withheld.status == 403 && withheld.code == "no_grant", "withheld: 403 no_grant, got $withheld")

        rig.server.files.remove(refs[2].id)
        val gone = runCatching { rig.engine.downloadAttachment(refs[2]) }.exceptionOrNull()
        assertTrue(gone is ApiException && gone.status == 403 && gone.code == "no_grant", "gone: 403 no_grant, never 404, got $gone")

        rig.server.faulty[refs[3].id] = 500
        val fault = runCatching { rig.engine.downloadAttachment(refs[3]) }.exceptionOrNull()
        assertTrue(fault is ApiException && fault.status == 500, "a fault: 500, got $fault")

        rig.server.unreachable += refs[0].id
        val none = runCatching { rig.engine.downloadAttachment(refs[0]) }.exceptionOrNull()
        assertTrue(none is IOException, "no answer: a transport failure, got $none")
    }

    /** The rig's server binds files to items, and a restart opens the same cache file again. */
    @Test
    fun rig_aPutNamingAFileOfAnotherItemIsRejected_andARestartKeepsTheCache() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val p = rig.file(x, "passport-scan.pdf", rig.passportPlain, rig.server.now)
        rig.write(x, rig.base.copy(attachments = listOf(p)))
        rig.engine.sync()

        val y = rig.coWriter.newItemId()
        runCatching { rig.engine.saveWithUploads(null, rig.base.copy(name = "Other", attachments = listOf(p)), emptyList(), rig.v, newItemId = y) }
        assertTrue("put:$y:rejected" in rig.server.trail, "a put naming a file bound to another item is rejected: ${rig.server.trail}")
        assertNull(rig.server.rows[y])

        rig.restart()
        assertNotNull(rig.engine.item(x), "the restarted engine holds the item from the same cache file")
        rig.settle()
        assertNotNull(rig.engine.item(x), "and still after a sync")
    }
}
