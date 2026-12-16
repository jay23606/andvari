package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.items.ItemCounterSeam.DELETED
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Mark
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item engine keeps the newer version of an item a device holds until a copy of it is taken, never shows a row it
 * could not judge against its mark, and keeps its trash entries for items it keeps deleted. Each test plays a server
 * that keeps old versions ([ItemCounterRig]) against a real engine over a cache of its own.
 */
class ItemEngineKeepsTheNewerVersionTest {
    private fun counterOfSource(rig: ItemCounterRig, src: WireItem): Long? =
        counterIn(rig.r.crypto, rig.keyOf(src.vaultId), src.vaultId, src.itemId, src.formatVersion, src.blob ?: return null)

    private fun copyPuts(rig: ItemCounterRig, itemId: String) =
        rig.r.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.itemId != itemId }

    @Test
    fun aRefusedCopyPut_keepsTheNewerVersionOnTheDevice_saysNoOlderWon_andMakesNoCopyOfTheOlderContent() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        // The server refuses every put of another item than x: the copy this device would make.
        rig.r.server.rejectIf = { m -> if (m.itemId != x && m.op == MutationOp.PUT) "item_attachment_quota" else null }
        rig.replay(x, 3, conflict = true)
        a.sync()

        assertTrue(a.told().none { it.reason == OLDER_WON }, "a copy the server refused is not said as made")
        assertTrue(rig.copiesOf(x).isEmpty(), "no copy is on the server")
        assertTrue(copyPuts(rig, x).none { rig.openPut(it).login?.password == passwordAt(3) }, "no copy of the older content was sent")
        val source = assertNotNull(a.cache.itemCopySource(x), "the newer version is still held on the device")
        assertEquals(5L, counterOfSource(rig, source))
        assertTrue(rig.putsOf(x).isEmpty(), "the flag is not cleared while the copy is owed")
        assertTrue(rig.r.server.itemRows.getValue(x).conflict)

        val copiesSent = copyPuts(rig, x).size
        rig.r.now += ConflictCopyFiles.HeldRuns.SPACING_MS
        a.sync()
        assertEquals(copiesSent + 1, copyPuts(rig, x).size, "the refused copy waits and is put again at the next drain")
        assertTrue(rig.copiesOf(x).isEmpty(), "still no copy of the older content")
        assertNotNull(a.cache.itemCopySource(x), "the newer version is still held")
        assertTrue(a.told().none { it.reason == OLDER_WON })
    }

    @Test
    fun anUnflaggedReplayWhileTheCopyWaits_keepsTheFlagAndTheSource_andTheCopyHoldsTheNewerVersionOnceItIsMade() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(2, 3, 5)
        // The server refuses the copy's put for now: the copy waits.
        rig.r.server.rejectIf = { m -> if (m.itemId != x && m.op == MutationOp.PUT) "item_too_large" else null }
        rig.replay(x, 2, conflict = true)
        a.syncOk()
        assertEquals(passwordAt(2), a.password(x), "rig: the flagged row is the item")
        assertNotNull(a.cache.itemCopySource(x), "rig: the copy waits")

        val replayed = rig.replay(x, 3)
        a.syncOk()
        val held = assertNotNull(a.envelope(x))
        assertTrue(held.conflict, "keep-held keeps the held row's own flag")
        assertEquals(replayed.rev, held.rev, "under the delivered rev")
        assertEquals(passwordAt(2), a.password(x))
        val source = assertNotNull(a.cache.itemCopySource(x), "the source is not dropped because the replay carried no flag")
        assertEquals(5L, counterOfSource(rig, source))
        assertTrue(a.told().none { it.reason == OLDER_WON }, "nothing is said as copied yet")
        assertTrue(rig.copiesOf(x).isEmpty(), "no copy of the older content")

        rig.r.server.rejectIf = null
        rig.r.now += ConflictCopyFiles.HeldRuns.SPACING_MS
        a.syncOk()
        val copy = rig.copiesOf(x).single()
        assertEquals(passwordAt(5), rig.openRow(copy).login?.password, "the copy holds the newer version")
        assertTrue(a.told().any { it.reason == OLDER_WON }, "said once the copy is taken")
        assertNull(a.cache.itemCopySource(x), "the source goes once the copy is taken and the flag cleared")
        assertFalse(rig.r.server.itemRows.getValue(x).conflict, "the flag is cleared")
        assertTrue(copyPuts(rig, x).none { rig.openPut(it).login?.password in setOf(passwordAt(2), passwordAt(3)) }, "no copy of the older content")
    }

    @Test
    fun aRowServedWhileTheVaultIsUnreadable_isParked_andJudgedWhenTheVaultReads_theNewerVersionStaysAndIsTold() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        val entry = rig.r.keys.open.getValue(rig.shared)
        rig.r.keys.open.remove(rig.shared)
        val replayed = rig.replay(x, 3)
        a.syncOk()
        assertNotNull(a.cache.itemUnjudged(x), "the row that cannot be judged is parked")
        assertEquals(5L, rig.counterOf(assertNotNull(a.envelope(x))), "the held newer envelope is not replaced")

        rig.r.keys.open[rig.shared] = entry
        a.syncOk()
        assertEquals(passwordAt(5), a.password(x), "the newer version stays the item")
        assertEquals(replayed.rev, a.envelope(x)?.rev, "under the delivered rev")
        assertNull(a.cache.itemUnjudged(x))
        assertEquals(listOf(Told(rig.shared, OLDER, 1, "Router")), a.told(), "the older row is kept off and said")
        assertEquals(Mark(5, false), a.mark(x))
    }

    @Test
    fun aParkedRow_isJudgedAtTheNextStart() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        val entry = rig.r.keys.open.getValue(rig.shared)
        rig.r.keys.open.remove(rig.shared)
        rig.replay(x, 3)
        a.syncOk()
        rig.r.keys.open[rig.shared] = entry
        a.restart()
        runBlocking { a.engine.hydrate() }
        assertEquals(passwordAt(5), a.password(x), "the newer version is shown")
        assertNull(a.cache.itemUnjudged(x))
        assertEquals(listOf(Told(rig.shared, OLDER, 1, "Router")), a.told())
    }

    @Test
    fun aRowStoredWithoutJudgment_isJudgedBeforeItIsShown_andSetAsideBelowTheMark() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        // A cache an earlier build wrote: the older row stored as the item while it could not be judged.
        val r3 = rig.replay(x, 3)
        a.cache.upsertItem(WireItem(r3.itemId, r3.vaultId, r3.rev, r3.createdAt, r3.updatedAt, false, false, r3.formatVersion, emptyList(), r3.blob), null)
        a.restart()
        runBlocking { a.engine.hydrate() }
        assertNull(a.password(x), "a row below the mark is never shown")
        assertEquals(listOf(x), ItemCounterSeam.setAside(a.engine).map { it.itemId }, "it is set aside")
        assertEquals(listOf(Told(rig.shared, OLDER, 1, null)), a.told(), "and said")
        a.syncOk()
        assertNull(a.password(x))
        assertEquals(1, a.told().size, "the same row served again is not said again")
    }

    @Test
    fun anOlderListAfterAResync_neverMovesTheHeldRowToALowerRev_andIsTold() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.r.id()
        val r3 = rig.peerWrites(x, itemAt(3), 3)
        a.syncOk()
        val r5 = rig.peerWrites(x, itemAt(5), 5)
        a.syncOk()
        rig.armResync(listOf(r3))
        a.sync()
        val held = assertNotNull(a.envelope(x))
        assertEquals(r5.rev, held.rev, "the held row keeps the higher rev")
        assertEquals(passwordAt(5), a.password(x))
        assertEquals(listOf(Told(rig.shared, OLDER, 1, "Router")), a.told(), "a row at a lower rev is said too")
    }

    @Test
    fun deleteForeverOfAnItemKeptDeleted_dropsTheLocalEntry_andCallsNoServerPurge() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        rig.peerDeletes(x)
        a.syncOk()
        rig.replay(x, 5)
        a.syncOk()
        assertNotNull(a.cache.itemKeptDeleted(x), "rig: kept deleted")
        assertTrue(runBlocking { a.engine.deletedItems() }.ok().any { it.itemId == x }, "rig: in this device's trash")

        runBlocking { a.engine.purgeDeleted(x, rig.shared) }.ok()
        assertTrue(rig.r.server.purged.isEmpty(), "no server purge is called")
        assertNull(a.cache.itemKeptDeleted(x), "the kept live row goes")
        assertFalse(ItemCounterSeam.trashKept(a.cache, x), "the kept envelope goes")
        assertTrue(runBlocking { a.engine.deletedItems() }.ok().none { it.itemId == x }, "the entry is gone from the trash")
        assertEquals(Mark(5, true), a.mark(x), "the item still stands deleted")
    }

    @Test
    fun theTrashCap_neverPrunesTheEnvelopeOfAnItemKeptDeleted() {
        val cache = InMemoryVaultCache()
        val store = ItemStore(cache)
        val vault = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        fun row(id: String) = SyncItem(id, vault, 2, 1, 2, false, false, 1, emptyList(), "blob-$id")
        store.keepTrashed(listOf(row("kept")))
        cache.setItemKeptDeleted("kept", WireItem("kept", vault, 3, 1, 3, false, false, 1, emptyList(), "live"))
        store.keepTrashed(listOf(row("first")))
        store.keepTrashed((2..ItemStore.TRASH_KEEP_MAX).map { row("other-$it") })
        assertNotNull(store.trashed("kept"), "kept deleted: not counted, not pruned")
        assertNotNull(store.trashed("first"), "the others fill the cap without it")
        store.keepTrashed(listOf(row("last")))
        assertNotNull(store.trashed("kept"), "still kept")
        assertNull(store.trashed("first"), "the oldest other one goes first")
        assertEquals(ItemStore.TRASH_KEEP_MAX + 1, store.trashedIds().size)
    }

    @Test
    fun anItemDeletedBeforeMarksWereKept_getsADeletedMarkFromItsTrashEnvelope_andStaysDeletedOnAReplay() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        rig.peerDeletes(x)
        a.syncOk()
        assertTrue(ItemCounterSeam.trashKept(a.cache, x), "rig: the trash kept its envelope")
        a.cache.setItemMark(x, null) // as a device that upgraded after the deletion holds it
        a.restart()
        runBlocking { a.engine.hydrate() }
        assertEquals(Mark(5, true), a.mark(x), "the deleted mark is seeded from the kept envelope")

        rig.replay(x, 5)
        a.syncOk()
        assertNull(a.password(x), "the older version served live again stays deleted")
        assertEquals(listOf(Told(rig.shared, DELETED, 1, "Router")), a.told())
    }

    @Test
    fun aRestoreOfAnItemKeptDeleted_isSealedUnderTheSyncLock_neverAtTheCounterARevivalMeanwhileCarries() = runBlocking<Unit> {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        rig.peerDeletes(x)
        a.syncOk()
        rig.replay(x, 5)
        a.syncOk()
        val view = a.engine.deletedItems().ok().single { it.itemId == x }
        // Another device restores the item at 6 meanwhile; this device's pull of it is held while the restore starts.
        rig.peerWrites(x, itemAt(6), 6)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.r.server.pullEntered = entered
        rig.r.server.pullRelease = release
        val sync = async(start = CoroutineStart.UNDISPATCHED) { a.engine.sync() }
        entered.await()
        val restore = async(start = CoroutineStart.UNDISPATCHED) { a.engine.restoreDeleted(x, rig.shared, assertNotNull(view.doc)) }
        release.complete(Unit)
        sync.await()
        restore.await()
        assertTrue(rig.putsOf(x).none { rig.counterOf(it) == 6L }, "no restore carries the counter the revival carries")
        assertEquals(passwordAt(6), a.password(x), "the revival is the item")
    }
}
