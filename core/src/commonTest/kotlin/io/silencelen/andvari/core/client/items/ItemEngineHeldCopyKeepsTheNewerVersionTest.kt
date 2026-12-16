package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item engine's copy of the newer version it held, when the server serves an older version of the item with the
 * conflict flag: made as a conflict-copy job of its own road (held-newer), with its files or without. Taken only when the
 * copy landed; then said once, its source dropped and the flag cleared above the item's archived versions. A refusal,
 * a fault or a file that does not come waits for the next drain; only a vault that can no longer save it, or a held
 * version that does not open, gives it up, and then nothing makes it again. Each test plays a server that keeps old
 * versions ([ItemCounterRig]) against a real engine.
 */
class ItemEngineHeldCopyKeepsTheNewerVersionTest {
    private class Played(val x: String, val flagged: SyncItem, val copyId: String)

    private fun fileOnServer(rig: ItemCounterRig, name: String, size: Int = 1_500): AttachmentRef {
        val plain = ByteArray(size) { (it * 7 + name.length).toByte() }
        val key = rig.r.crypto.randomBytes(32)
        val id = rig.r.id()
        val enc = Attachments.encrypt(rig.r.crypto, key, plain.copyOf())
        rig.server.attachments[id] = enc.header + enc.ciphertext
        return AttachmentRef(id, name, plain.size.toLong(), Bytes.toB64(key))
    }

    /**
     * An item [d] saw at counter 3 and then at 5, the newer version naming [files]; then the server writes version 3 back
     * as the live row with the conflict flag. [arm] runs before [d] pulls that row; the sync's own answer is not judged.
     */
    private fun play(rig: ItemCounterRig, d: CounterDevice = rig.a, files: List<AttachmentRef> = emptyList(), arm: (String) -> Unit = {}): Played {
        val x = rig.r.id()
        rig.peerWrites(x, itemAt(3), 3)
        d.syncOk()
        rig.peerWrites(x, itemAt(5).copy(attachments = files), 5)
        d.syncOk()
        val flagged = rig.replay(x, 3, conflict = true)
        arm(x)
        d.sync()
        return Played(x, flagged, ConflictCopy.id(rig.r.crypto, x, flagged.rev))
    }

    private fun copyPuts(rig: ItemCounterRig, p: Played) = rig.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.itemId == p.copyId }

    private fun newer(rig: ItemCounterRig, p: Played): List<SyncItem> = rig.copiesOf(p.x).filter { rig.openRow(it).login?.password == passwordAt(5) }

    private fun noticesOf(d: CounterDevice, kind: String) = d.engine.notices().filter { it.kind == kind }

    private fun waiting(d: CounterDevice) = noticesOf(d, ItemNotice.CONFLICT_COPY_WAITS)

    /** The rig's clock a minute on: a held-newer copy's next run may start ([ConflictCopyFiles.HeldRuns.SPACING_MS]). */
    private fun aMinuteOn(rig: ItemCounterRig) {
        rig.r.now += ConflictCopyFiles.HeldRuns.SPACING_MS
    }

    private fun filled(key: CopyKey, vararg values: String): String {
        var t = key.english
        values.forEachIndexed { i, v -> t = t.replace("{$i}", v) }
        return t
    }

    private fun assertFlagClearedAboveTheArchivedVersions(rig: ItemCounterRig, p: Played) {
        val row = rig.server.itemRows.getValue(p.x)
        assertFalse(row.conflict, "the flag is cleared")
        assertEquals(6L, rig.counterOf(row), "by a seal above every archived version (the highest is 5)")
        val puts = rig.server.pushes.flatten().filter { it.op == MutationOp.PUT }.map { it.itemId }
        assertTrue(puts.indexOf(p.copyId) in 0 until puts.indexOf(p.x), "the copy landed before the flag was cleared: $puts")
    }

    // ==== 1: a held copy without files ====

    @Test
    fun aHeldCopyWithoutFiles_landsThroughTheJob_isSaidOnce_itsSourceDropped_andTheFlagClearedAboveTheArchivedVersions() {
        val rig = ItemCounterRig()
        val a = rig.a
        val p = play(rig)
        val copy = rig.copiesOf(p.x).single()
        assertEquals(p.copyId, copy.itemId, "under the copy's own id")
        assertEquals(passwordAt(5), rig.openRow(copy).login?.password, "the copy holds the newer version this device held")
        assertEquals(0L, copyPuts(rig, p).single().baseItemRev, "put directly, as a new item")
        assertEquals(listOf(Told(rig.shared, OLDER_WON, 1, "Router")), a.told())
        assertNull(a.cache.itemCopySource(p.x), "the source is dropped once the copy landed")
        assertFlagClearedAboveTheArchivedVersions(rig, p)
        assertTrue(waiting(a).isEmpty(), "nothing waits")

        a.syncOk()
        assertEquals(listOf(Told(rig.shared, OLDER_WON, 1, "Router")), a.told(), "said once")
        assertEquals(1, copyPuts(rig, p).size, "and made once")
    }

    // ==== 2: a file the server no longer holds ====

    @Test
    fun aHeldCopyWithAFileTheServerNoLongerHolds_landsWithoutIt_withTheHeldNewerLeftOutLine_andNoOlderWon() {
        val rig = ItemCounterRig()
        val a = rig.a
        val lease = fileOnServer(rig, "lease.pdf")
        val p = play(rig, files = listOf(lease)) { rig.server.attachments.remove(lease.id) }
        val copy = rig.copiesOf(p.x).single()
        assertEquals(passwordAt(5), rig.openRow(copy).login?.password)
        assertTrue(rig.openRow(copy).attachments.isEmpty(), "the copy names no file the server no longer holds")
        val leftOut = noticesOf(a, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT).single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, leftOut.road)
        assertEquals(p.copyId, leftOut.copyId)
        assertEquals(listOf("lease.pdf"), leftOut.fileNames)
        val tail = CopyKey.NOTICE_CONFLICT_COPY_GONE_ONE.english
            .replace(CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX.english, CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER.english)
        assertEquals(tail.replace("{0}", "Router").replace("{1}", "lease.pdf"), ContentCopy.notice(leftOut).first)
        assertTrue(a.told().none { it.reason == OLDER_WON }, "a copy without some of its files is told by its own line, not older-won")
        assertNull(a.cache.itemCopySource(p.x))
        assertFlagClearedAboveTheArchivedVersions(rig, p)
    }

    // ==== 3: a file that fails for now ====

    @Test
    fun aFileTheServerFailsOn_keepsTheCopyWaiting_theMarkAndTheSourceStay_onlyTheWaitingLineIsSaid_andTheNextDrainLandsIt() {
        val rig = ItemCounterRig()
        val a = rig.a
        val lease = fileOnServer(rig, "lease.pdf")
        var before = emptySet<ItemNotice>()
        val p = play(rig, files = listOf(lease)) {
            rig.server.refuseDownload = { id -> if (id == lease.id) 500 to "server_error" else null }
            before = a.engine.notices().toSet()
        }
        assertTrue(rig.copiesOf(p.x).isEmpty(), "no copy yet")
        assertTrue(rig.server.itemRows.getValue(p.x).conflict, "the mark stays")
        assertTrue(rig.putsOf(p.x).isEmpty(), "no flag clear while the copy waits")
        assertNotNull(a.cache.itemCopySource(p.x), "the source stays")
        assertTrue(a.told().isEmpty(), "older-won is not said before the copy lands")
        val said = a.engine.notices().filter { it !in before }
        assertEquals(listOf(ItemNotice.CONFLICT_COPY_WAITS), said.map { it.kind }, "nothing but the waiting line")
        val w = said.single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, w.road)
        assertFalse(w.memoryOnly, "a durable cache keeps it")
        assertEquals(
            filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, "Router", "Family") + " " + CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_ONE.english,
            ContentCopy.notice(w).first,
        )

        rig.server.refuseDownload = null
        aMinuteOn(rig)
        a.syncOk()
        val copy = rig.copiesOf(p.x).single()
        val file = rig.openRow(copy).attachments.single()
        assertEquals("lease.pdf", file.name)
        assertFalse(file.id == lease.id, "the copy's file is its own")
        assertTrue(rig.server.attachments.containsKey(file.id), "and is on the server")
        assertEquals(listOf(Told(rig.shared, OLDER_WON, 1, "Router")), a.told(), "said once it landed")
        assertNull(a.cache.itemCopySource(p.x))
        assertTrue(waiting(a).isEmpty(), "the waiting line goes")
        assertFlagClearedAboveTheArchivedVersions(rig, p)
    }

    // ==== 4: a refused put ====

    @Test
    fun aRefusedCopyPut_evenOneThatCanNeverPass_waits_isTriedAgainAtTheNextDrain_andOlderWonIsNotSaid() {
        val rig = ItemCounterRig()
        val a = rig.a
        val p = play(rig) { x -> rig.server.rejectIf = { m -> if (m.op == MutationOp.PUT && m.itemId != x) "item_too_large" else null } }
        assertEquals(1, copyPuts(rig, p).size, "tried")
        assertTrue(rig.copiesOf(p.x).isEmpty())
        assertNotNull(a.cache.itemCopySource(p.x), "the source stays: the held copy may be the only copy of that version")
        assertTrue(rig.server.itemRows.getValue(p.x).conflict, "the mark stays")
        assertEquals(ItemNotice.ROAD_HELD_NEWER, waiting(a).single().road, "it waits, and says so")

        aMinuteOn(rig)
        a.sync()
        assertEquals(2, copyPuts(rig, p).size, "tried again at the next drain")
        rig.server.rejectIf = null
        rig.server.denyIf = { m -> m.itemId == p.copyId }
        // The real server keeps no answer but an applied or a conflicting one for a change id; this fake keeps every one.
        rig.server.journal = false
        aMinuteOn(rig)
        a.sync()
        assertEquals(3, copyPuts(rig, p).size, "a denied put waits too")
        assertTrue(rig.copiesOf(p.x).isEmpty())
        assertTrue(a.told().none { it.reason == OLDER_WON }, "never said while it is not on the server")
        assertTrue(noticesOf(a, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "never given up for a refusal")

        rig.server.denyIf = null
        rig.server.journal = true
        aMinuteOn(rig)
        a.syncOk()
        assertEquals(passwordAt(5), rig.openRow(rig.copiesOf(p.x).single()).login?.password)
        assertEquals(listOf(Told(rig.shared, OLDER_WON, 1, "Router")), a.told())
        assertFlagClearedAboveTheArchivedVersions(rig, p)
    }

    // ==== 5: the vault turns reader-only, or goes ====

    @Test
    fun aVaultTurnedReaderOnly_givesTheCopyUp_dropsItsSource_raisesTheGivenUpLine_andNoLaterSyncMakesIt() {
        val rig = ItemCounterRig()
        val a = rig.a
        val p = play(rig) { x -> rig.server.rejectIf = { m -> if (m.op == MutationOp.PUT && m.itemId != x) "item_too_large" else null } }
        assertEquals(1, waiting(a).size, "rig: the copy waits")

        rig.r.keys.open.getValue(rig.shared).role = "reader"
        a.sync()
        assertNull(a.cache.itemCopySource(p.x), "the source is dropped with the job")
        assertTrue(a.cache.clientStates(ItemStore.CC_JOB_PREFIX).isEmpty(), "no record of the job is left")
        val n = noticesOf(a, ItemNotice.CONFLICT_COPY_GIVEN_UP).single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, n.road)
        assertEquals(ItemNotice.GIVEN_UP_READER, n.reason)
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER, "Router"), ContentCopy.notice(n).first)
        assertTrue(waiting(a).isEmpty(), "nothing waits any more")

        rig.r.keys.open.getValue(rig.shared).role = "writer"
        rig.server.rejectIf = null
        a.sync()
        a.sync()
        assertTrue(newer(rig, p).isEmpty(), "no later sync makes the copy")
        assertEquals(1, noticesOf(a, ItemNotice.CONFLICT_COPY_GIVEN_UP).size, "said once")
        assertTrue(a.told().none { it.reason == OLDER_WON })
    }

    @Test
    fun aVaultThatWent_givesTheCopyUp_inTheGoneForm_itsSourceDropped() {
        val rig = ItemCounterRig()
        val a = rig.a
        val lease = fileOnServer(rig, "lease.pdf")
        val p = play(rig, files = listOf(lease)) { rig.server.refuseDownload = { id -> if (id == lease.id) 500 to "server_error" else null } }
        assertEquals(1, waiting(a).size, "rig: the copy waits")

        rig.r.keys.depart(rig.shared, VaultDeparture.REMOVED)
        a.sync()
        assertNull(a.cache.itemCopySource(p.x), "the source is dropped with the job")
        assertTrue(a.cache.clientStates(ItemStore.CC_JOB_PREFIX).isEmpty(), "no record of the job is left")
        val n = noticesOf(a, ItemNotice.CONFLICT_COPY_GIVEN_UP).single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, n.road)
        assertEquals(ItemNotice.GIVEN_UP_GONE, n.reason)
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE, "Router"), ContentCopy.notice(n).first)

        rig.server.refuseDownload = null
        a.sync()
        assertTrue(newer(rig, p).isEmpty(), "nothing makes the copy again")
        assertEquals(1, noticesOf(a, ItemNotice.CONFLICT_COPY_GIVEN_UP).size)
    }

    // ==== 6: the held version, or its record, does not open ====

    @Test
    fun aHeldVersionThatDoesNotOpen_givesTheCopyUp_itsSourceDropped_andNothingMakesItAgain() {
        val rig = ItemCounterRig()
        val a = rig.a
        val lease = fileOnServer(rig, "lease.pdf")
        val p = play(rig, files = listOf(lease)) { rig.server.refuseDownload = { id -> if (id == lease.id) 500 to "server_error" else null } }
        val source = assertNotNull(a.cache.itemCopySource(p.x), "rig: the copy waits on its source")
        // No record of the job is kept at rest (as when it could not be sealed), and the held version kept in the cache no
        // longer opens: sealed for another item.
        for ((key, _) in a.cache.clientStates(ItemStore.CC_JOB_PREFIX)) a.cache.setClientState(key, null)
        a.cache.setItemCopySource(p.x, source.copy(blob = sealWithCounter(rig.r.crypto, rig.keyOf(rig.shared), rig.shared, rig.r.id(), itemAt(5), "5")))
        a.restart()
        runBlocking { a.engine.hydrate() }
        rig.server.refuseDownload = null
        a.sync()
        assertNull(a.cache.itemCopySource(p.x), "the source is dropped")
        val n = noticesOf(a, ItemNotice.CONFLICT_COPY_GIVEN_UP).single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, n.road)
        assertEquals(ItemNotice.GIVEN_UP_UNREADABLE, n.reason)
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER, "Router"), ContentCopy.notice(n).first)
        a.sync()
        assertEquals(1, newer(rig, p).size, "the flagged road's copy of the displaced version is made once, and older-won is not said")
        assertTrue(a.told().none { it.reason == OLDER_WON })
    }

    @Test
    fun aHeldCopysRecordThatDoesNotOpen_isGivenUpByTheRoadKeptBesideIt_inTheUnreadableForm_itsItemNotKnown() {
        val rig = ItemCounterRig()
        val a = rig.a
        val lease = fileOnServer(rig, "lease.pdf")
        val p = play(rig, files = listOf(lease)) { rig.server.refuseDownload = { id -> if (id == lease.id) 500 to "server_error" else null } }
        val owner = rig.r.keys.localUserId
        val recordKey = ItemStore.CC_JOB_PREFIX + p.copyId + "@" + owner
        val roadKey = ItemStore.CC_ROAD_PREFIX + p.copyId + "@" + owner
        assertNotNull(a.cache.clientState(recordKey), "rig: the job is kept at rest")
        assertEquals(ItemNotice.ROAD_HELD_NEWER, a.cache.clientState(roadKey), "only whether it is a held-newer copy's, in the clear beside it")
        a.cache.setClientState(recordKey, Bytes.toB64(ByteArray(80) { 1 }))
        a.restart()
        runBlocking { a.engine.hydrate() }
        val n = noticesOf(a, ItemNotice.CONFLICT_COPY_GIVEN_UP).single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, n.road)
        assertEquals(ItemNotice.GIVEN_UP_UNREADABLE, n.reason)
        assertNull(n.itemName, "nothing about the item is known")
        assertEquals(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_UNKNOWN.english, ContentCopy.notice(n).first)
        assertNull(a.cache.itemCopySource(p.x), "its held version goes with it")
        assertNull(a.cache.clientState(recordKey))
        assertNull(a.cache.clientState(roadKey), "and what was kept beside it")

        rig.server.refuseDownload = null
        a.sync()
        a.sync()
        assertTrue(newer(rig, p).isEmpty(), "nothing makes the copy again")
    }

    // ==== 7: a restart while the copy waits ====

    @Test
    fun aRestartWhileTheCopyWaits_resumesTheJob_inTheKeptForm_andItLands() {
        val rig = ItemCounterRig()
        val a = rig.a
        val lease = fileOnServer(rig, "lease.pdf")
        val p = play(rig, files = listOf(lease)) { rig.server.refuseDownload = { id -> if (id == lease.id) 500 to "server_error" else null } }
        a.restart()
        runBlocking { a.engine.hydrate() }
        val w = waiting(a).single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, w.road)
        assertFalse(w.memoryOnly)
        assertEquals(
            filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, "Router", "Family") + " " + CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_ONE.english,
            ContentCopy.notice(w).first,
        )
        rig.server.refuseDownload = null
        a.syncOk()
        assertEquals("lease.pdf", rig.openRow(rig.copiesOf(p.x).single()).attachments.single().name)
        assertEquals(listOf(Told(rig.shared, OLDER_WON, 1, "Router")), a.told())
        assertFlagClearedAboveTheArchivedVersions(rig, p)
    }

    @Test
    fun aRestartWhereTheJobsRecordWasNotKept_makesTheCopyAgainFromItsSource_stillInTheKeptForm() {
        val rig = ItemCounterRig()
        val a = rig.a
        val lease = fileOnServer(rig, "lease.pdf")
        val p = play(rig, files = listOf(lease)) { rig.server.refuseDownload = { id -> if (id == lease.id) 500 to "server_error" else null } }
        for ((key, _) in a.cache.clientStates(ItemStore.CC_JOB_PREFIX)) a.cache.setClientState(key, null)
        a.restart()
        runBlocking { a.engine.hydrate() }
        a.sync()
        val w = waiting(a).single()
        assertFalse(w.memoryOnly, "the held version waits in a durable cache")
        assertEquals(
            filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, "Router", "Family") + " " + CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_ONE.english,
            ContentCopy.notice(w).first,
        )
        rig.server.refuseDownload = null
        aMinuteOn(rig)
        a.syncOk()
        assertEquals(passwordAt(5), rig.openRow(rig.copiesOf(p.x).single()).login?.password)
        assertEquals(listOf(Told(rig.shared, OLDER_WON, 1, "Router")), a.told())
    }

    @Test
    fun aCopyWaitingOverACacheInMemory_saysTheMemoryOnlyForm() {
        val rig = ItemCounterRig()
        val d = CounterDevice(rig, InMemoryVaultCache())
        rig.server.queue.add(
            rig.r.response(
                rig.server.rev, full = true, vaults = listOf(rig.personalRow(), rig.sharedRow()),
                grants = listOf(rig.r.personalGrant, rig.r.grantRow(rig.shared, "writer")), items = rig.server.itemRows.values.toList(),
            ),
        )
        d.syncOk()
        val lease = fileOnServer(rig, "lease.pdf")
        val p = play(rig, d, listOf(lease)) { rig.server.refuseDownload = { id -> if (id == lease.id) 500 to "server_error" else null } }
        val w = waiting(d).single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, w.road)
        assertTrue(w.memoryOnly, "a cache in memory does not outlive the app")
        assertEquals(
            filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, "Router", "Family") + " " + CopyKey.NOTICE_CONFLICT_COPY_WAITS_MEMORY_ONE.english,
            ContentCopy.notice(w).first,
        )
        rig.server.refuseDownload = null
        aMinuteOn(rig)
        d.syncOk()
        assertEquals(passwordAt(5), rig.openRow(rig.copiesOf(p.x).single()).login?.password)
    }

    // ==== 13: a kept body misfiled at every try ====

    /** The copy's two kept bodies, each put under the other's name: both are misfiled. */
    private fun misfileTheBodies(d: CounterDevice) {
        val kept = d.cache.clientStates(ItemStore.CC_BODY_PREFIX)
        assertEquals(2, kept.size, "rig: a body is kept for each of the copy's two files")
        d.cache.setClientState(kept[0].first, kept[1].second)
        d.cache.setClientState(kept[1].first, kept[0].second)
    }

    @Test
    fun aBodyMisfiledAtEveryTry_isMadeAgainOnlyAtTheSpacedRuns_andAfterFiveFailedRunsInARow_onlyAtTheResyncOrAnUnlock() {
        val rig = ItemCounterRig()
        val a = rig.a
        val lease = fileOnServer(rig, "lease.pdf")
        val keys = fileOnServer(rig, "keys.txt", 900)
        val fetched = ArrayList<String>()
        // The copy's put is refused at every try, and every file read from its source is counted.
        val p = play(rig, files = listOf(lease, keys)) { x ->
            rig.server.rejectIf = { m -> if (m.op == MutationOp.PUT && m.itemId != x) "item_too_large" else null }
            rig.server.refuseDownload = { id ->
                fetched += id
                null
            }
        }
        assertEquals(setOf(lease.id, keys.id), fetched.toSet(), "rig: the first run read both files")
        misfileTheBodies(a)
        var runs = 1
        fun next(after: Long, runsThen: Boolean, why: String) {
            rig.r.now += after
            a.sync()
            if (runsThen) {
                runs++
                misfileTheBodies(a)
            }
            assertEquals(runs, copyPuts(rig, p).size, why)
            assertEquals(2 * runs, fetched.size, "$why: each run makes both misfiled bodies again from their sources, and only a run")
        }
        next(30_000L, false, "no run half a minute after the last")
        next(30_000L, true, "a run a minute after the last")
        for (n in 3..5) next(ConflictCopyFiles.HeldRuns.SPACING_MS, true, "run $n, a minute after the last")
        repeat(4) { next(ConflictCopyFiles.HeldRuns.SPACING_MS, false, "after five failed runs in a row, none a minute later") }
        next(ConflictCopyFiles.HeldRuns.SPACING_MS, true, "the resync, five minutes after the last run, runs it")
        next(ConflictCopyFiles.HeldRuns.SPACING_MS, false, "and the wait for the next resync starts again")

        a.restart()
        runBlocking { a.engine.hydrate() }
        a.sync()
        assertEquals(runs + 1, copyPuts(rig, p).size, "an unlock runs it at once")
        assertEquals(2 * (runs + 1), fetched.size)
        assertTrue(noticesOf(a, ItemNotice.CONFLICT_COPY_GIVEN_UP).isEmpty(), "never given up")
        assertEquals(ItemNotice.ROAD_HELD_NEWER, waiting(a).single().road, "it still waits")
        assertTrue(rig.copiesOf(p.x).isEmpty(), "and never landed")
        assertNotNull(a.cache.itemCopySource(p.x), "the newer version is still held")
    }

    // ==== 9: a restore of an item kept deleted, with files ====

    private class KeptDeleted(val rig: ItemCounterRig, val x: String, val onBoth: AttachmentRef, val onlyKept: AttachmentRef)

    /**
     * An item seen at 3 naming one file, then at 5 naming a second file too, deleted elsewhere, and then its version at 3
     * served live again: this device keeps it deleted. Its trash row is the version it held when it was deleted.
     */
    private fun keptDeletedWithFiles(): KeptDeleted {
        val rig = ItemCounterRig()
        val a = rig.a
        val onBoth = fileOnServer(rig, "lease.pdf")
        val onlyKept = fileOnServer(rig, "keys.txt", 900)
        val x = rig.r.id()
        rig.peerWrites(x, itemAt(3).copy(attachments = listOf(onBoth)), 3)
        a.syncOk()
        rig.peerWrites(x, itemAt(5).copy(attachments = listOf(onBoth, onlyKept)), 5)
        a.syncOk()
        rig.peerDeletes(x)
        a.syncOk()
        rig.replay(x, 3)
        a.syncOk()
        assertNull(a.password(x), "rig: the older version served live again stays deleted")
        return KeptDeleted(rig, x, onBoth, onlyKept)
    }

    private fun restoreFromTheTrash(k: KeptDeleted) = runBlocking {
        val view = k.rig.a.engine.deletedItems().ok().single { it.itemId == k.x }
        k.rig.a.engine.restoreDeleted(k.x, k.rig.shared, assertNotNull(view.doc))
    }

    @Test
    fun aRestoreOfAnItemKeptDeleted_keepsTheLiveRowsFileUnasked_andAFileOnlyTheKeptVersionNames_whenTheServerServesIt() {
        val k = keptDeletedWithFiles()
        // The live row's file is never asked for: a download of it would fail.
        k.rig.server.refuseDownload = { id -> if (id == k.onBoth.id) 500 to "server_error" else null }
        restoreFromTheTrash(k).ok()
        val put = k.rig.putsOf(k.x).single()
        assertEquals(listOf(k.onBoth.id, k.onlyKept.id), k.rig.openPut(put).attachments.map { it.id })
        assertEquals(0, k.rig.a.engine.keptDeletedFilesLeftOut)
    }

    @Test
    fun aRestoreOfAnItemKeptDeleted_leavesOutAndCountsAFileTheServerNoLongerHolds() {
        val k = keptDeletedWithFiles()
        k.rig.server.attachments.remove(k.onlyKept.id)
        restoreFromTheTrash(k).ok()
        val put = k.rig.putsOf(k.x).single()
        assertEquals(listOf(k.onBoth.id), k.rig.openPut(put).attachments.map { it.id }, "the file the server no longer holds is left out")
        assertEquals(1, k.rig.a.engine.keptDeletedFilesLeftOut, "and counted")
    }

    @Test
    fun aRestoreOfAnItemKeptDeleted_stopsOnAnyOtherAnswerForAFile_andSendsNothing() {
        val k = keptDeletedWithFiles()
        k.rig.server.refuseDownload = { id -> if (id == k.onlyKept.id) 500 to "server_error" else null }
        val answer = restoreFromTheTrash(k)
        assertFalse(answer is ItemResult.Ok, "the restore stops: $answer")
        assertTrue(k.rig.putsOf(k.x).isEmpty(), "nothing is sent")
    }

    // ==== 16: what a restore from the trash says, by the files it left out ====

    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /**
     * An item kept deleted whose kept version names two files its live row does not, [gone] of them no longer held by the
     * server, restored from the trash through the app's content: what the restore says.
     */
    private fun restoredFromTheTrash(gone: Int): String? = runBlocking {
        val rig = ItemCounterRig()
        val a = rig.a
        val files = listOf(fileOnServer(rig, "lease.pdf"), fileOnServer(rig, "keys.txt", 900))
        val x = rig.r.id()
        rig.peerWrites(x, itemAt(3), 3)
        a.syncOk()
        rig.peerWrites(x, itemAt(5).copy(attachments = files), 5)
        a.syncOk()
        rig.peerDeletes(x)
        a.syncOk()
        rig.replay(x, 3)
        a.syncOk()
        assertNull(a.password(x), "rig: the older version served live again stays deleted")
        for (f in files.take(gone)) rig.server.attachments.remove(f.id)
        val c = EngineVaultContent(a.engine, rig.r.crypto, Host(rig.r))
        assertEquals(ActionResult.Ok, c.openTrash())
        assertEquals(ActionResult.Ok, c.restoreFromTrash(x))
        assertEquals(gone, a.engine.keptDeletedFilesLeftOut, "rig: the files left out")
        assertEquals(ContentNoticeKind.DONE, c.state.noticeKind, "said as every restore is")
        c.state.notice
    }

    @Test
    fun aRestoreFromTheTrash_thatLeftFilesOut_saysHowMany_oneOrMany_andOneThatLeftNoneOut_saysItWasRestored() {
        assertEquals(ContentCopy.TRASH_RESTORED, restoredFromTheTrash(gone = 0))
        assertEquals(ContentCopy.TRASH_RESTORED_FILES_LEFT_OUT_ONE, restoredFromTheTrash(gone = 1))
        assertEquals(ContentCopy.TRASH_RESTORED_FILES_LEFT_OUT_MANY.replace("{0}", "2"), restoredFromTheTrash(gone = 2))
    }

    // ==== the twins name the item alike in the replay notice ====

    /**
     * One item in each of keep-held (an older version served without the flag), keep-deleted (an older version of an
     * item deleted here served live) and older-won (an older version served with the flag, the newer one held here saved
     * as a copy): the notice names the item. The sync engine's twin is SyncEngineHeldCopyKeepsTheNewerVersionTest's.
     */
    @Test
    fun theReplayNotice_namesTheOneItem_forKeepHeld_keepDeleted_andOlderWon() {
        run {
            val rig = ItemCounterRig()
            val a = rig.a
            val x = rig.r.id()
            rig.peerWrites(x, itemAt(3), 3)
            a.syncOk()
            rig.peerWrites(x, itemAt(5), 5)
            a.syncOk()
            rig.replay(x, 3)
            a.sync()
            assertEquals(listOf(Told(rig.shared, ItemCounterSeam.OLDER, 1, "Router")), a.told(), "keep-held names the item")
        }
        run {
            val rig = ItemCounterRig()
            val a = rig.a
            val x = rig.r.id()
            rig.peerWrites(x, itemAt(3), 3)
            a.syncOk()
            rig.peerWrites(x, itemAt(5), 5)
            a.syncOk()
            rig.peerDeletes(x)
            a.syncOk()
            rig.replay(x, 3)
            a.sync()
            assertEquals(listOf(Told(rig.shared, ItemCounterSeam.DELETED, 1, "Router")), a.told(), "keep-deleted names the item")
        }
        run {
            val rig = ItemCounterRig()
            play(rig)
            assertEquals(listOf(Told(rig.shared, OLDER_WON, 1, "Router")), rig.a.told(), "older-won names the item")
        }
    }

    // ==== a held run that ends in a throw counts as a failed run ====

    /**
     * Every run of a held copy ends in a throw at its put (nothing the run catches): each counts as a failed run, so after
     * five in a row the next waits for the five-minute spacing, as after five runs that did not land.
     */
    @Test
    fun aHeldRunThatEndsInAThrow_countsAsFailed_soFiveInARowReachTheFiveMinuteSpacing() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.r.id()
        rig.peerWrites(x, itemAt(3), 3)
        a.syncOk()
        rig.peerWrites(x, itemAt(5), 5)
        a.syncOk()
        rig.replay(x, 3, conflict = true)
        var runs = 0
        rig.server.hold = { route ->
            if (route == "push") {
                runs++
                throw IllegalStateException("the copy's put ends in a throw")
            }
        }
        runCatching { a.sync() }
        assertEquals(1, runs, "rig: the pull made the copy's job and ran it at once")
        assertNotNull(a.cache.itemCopySource(x), "rig: the copy waits on its source")
        fun next(why: String, expected: Int) {
            aMinuteOn(rig)
            runCatching { a.sync() }
            assertEquals(expected, runs, why)
        }
        for (n in 2..5) next("run $n, a minute after the last", n)
        for (m in 1..4) next("after five runs in a row that ended in a throw, none $m minute(s) after the last", 5)
        next("five minutes after the fifth run, the next", 6)
    }
}
