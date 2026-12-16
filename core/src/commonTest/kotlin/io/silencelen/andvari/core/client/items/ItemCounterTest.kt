package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.items.ItemCounterSeam.CEILING
import io.silencelen.andvari.core.client.items.ItemCounterSeam.DELETED
import io.silencelen.andvari.core.client.items.ItemCounterSeam.K
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Mark
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The per-item counter on the item engine (spec 02 §2, §3, §7; spec 03 §4, §5). An item's seal binds its vault, its id
 * and its format version, not its rev, and the server keeps old versions of every item and the last version of a deleted
 * one: it can write any of them back as the live row under a new rev, which passes every check on the rev. So the
 * sealed document carries a counter: every push seal writes one above the highest this device knows for the item, each
 * device keeps a high-water mark per item, and a version below the mark is kept off the screen. The newer version this
 * device holds stays the item (under the delivered rev), a deleted item stays deleted, and the person is told. A row below
 * the mark that comes with the conflict flag is the item, and the newer version this device held is kept as a copy.
 *
 * Over the real item engine and a scripted server that keeps old versions ([ItemCounterRig]). The rows a co-writer
 * writes are sealed in the test with the counter each test chooses.
 */
class ItemCounterTest {
    // ==== what a seal writes ====

    @Test
    fun aNewItem_isSealedAtOne_inEitherVault() {
        val g = ItemCounterRig()
        for (vaultId in listOf(g.personal, g.shared)) {
            val saved = g.a.save(null, itemAt(1), vaultId).ok()
            val put = g.putsOf(saved.itemId).single()
            assertEquals(1L, g.counterOf(put), "a new item's first seal carries the counter 1 ($vaultId)")
            assertFalse(K in g.a.open(saved.itemId).extras, "the document handed to callers does not carry the counter ($vaultId)")
        }
    }

    @Test
    fun eachEdit_isSealedOneAboveTheCounterItWasMadeOver() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3)
        g.a.edit(x) { it.copy(name = "Router (first edit)") }.ok()
        g.a.edit(x) { it.copy(name = "Router (second edit)") }.ok()
        assertEquals(listOf<Long?>(4, 5), g.putsOf(x).map { g.counterOf(it) }, "each edit is sealed one above the last")
    }

    @Test
    fun anItemWithNoCounter_readsAsZero_isMarkedAtZero_andItsFirstEditIsSealedAtOne() {
        val g = ItemCounterRig()
        val x = g.r.id()
        g.peerWrites(x, itemAt(1), null)
        g.a.syncOk()
        assertEquals(passwordAt(1), g.a.password(x), "an item written before the counter existed opens as before")
        assertEquals(Mark(0, false), g.a.mark(x), "its first sight records a mark of 0")
        g.a.edit(x) { it.copy(name = "Router (edited)") }.ok()
        assertEquals(1L, g.counterOf(g.putsOf(x).single()), "its first edit is sealed at 1")
        assertFalse(K in g.a.open(x).extras, "the document handed to callers does not carry the counter")
    }

    // ==== an older version served again ====

    @Test
    fun anOlderVersionServedUnderANewRev_keepsTheNewerOneUnderTheNewRev_andSaysSo() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        val replayed = g.replay(x, 3)
        g.a.syncOk()
        assertEquals(passwordAt(5), g.a.password(x), "the newer version stays the item, and is what a fill offers")
        assertFalse(K in g.a.open(x).extras, "the document handed to callers does not carry the counter")
        val held = assertNotNull(g.a.envelope(x))
        assertEquals(replayed.rev, held.rev, "the delivered rev applies")
        assertEquals(5L, g.counterOf(held), "the envelope this device holds is the newer one")
        assertEquals(replayed.rev, g.a.cache.cursor(), "the cursor moves past the row")
        assertEquals(listOf(Told(g.shared, OLDER, 1, "Router")), g.a.told(), "one notice: the vault, the reason, one item, its name")
        assertEquals(Mark(5, false), g.a.mark(x), "the mark stays where it was")
    }

    @Test
    fun twoOlderVersionsInOneVaultAtOnePull_areOneNoticeThatCountsTwo() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5, name = "Router")
        val y = g.itemSeenAt(3, 5, name = "Printer")
        g.replay(x, 3)
        g.replay(y, 3)
        g.a.syncOk()
        assertEquals(passwordAt(5), g.a.password(x))
        assertEquals(passwordAt(5), g.a.password(y))
        assertEquals(listOf(Told(g.shared, OLDER, 2, null)), g.a.told(), "one notice for the vault, counting both, naming neither")
    }

    @Test
    fun anEditAfterAReplay_goesFromTheDeliveredRev_isSealedOneAboveTheMark_andLandsWithNoConflictCopy() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        val replayed = g.replay(x, 3)
        g.a.syncOk()
        g.a.edit(x) { it.copy(name = "Router (after the replay)") }.ok()
        val put = g.putsOf(x).single()
        assertEquals(replayed.rev, put.baseItemRev, "the edit goes from the rev the server holds")
        assertEquals(6L, g.counterOf(put), "one above the mark")
        val row = g.server.itemRows.getValue(x)
        assertFalse(row.conflict, "the server took it as it is, with no conflict")
        assertEquals(passwordAt(5), g.openRow(row).login?.password, "the edit is built on the newer version, never on the replay")
        assertEquals("Router (after the replay)", g.openRow(row).name)
        assertEquals(listOf(x), g.liveRows().map { it.itemId }, "no conflict copy of the replay")
    }

    @Test
    fun afterARestart_theNewerVersionAndTheMarkAreStillThere_andNothingIsSaidAgain() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        g.replay(x, 3)
        g.a.syncOk()
        g.a.restart()
        g.a.syncOk()
        assertEquals(passwordAt(5), g.a.password(x), "the app after a restart still shows the newer version")
        assertEquals(Mark(5, false), g.a.mark(x), "the mark outlives the restart")
        assertTrue(g.a.told().isEmpty(), "the replay already said is not said again")
    }

    @Test
    fun anOlderVersionInTheWholeListAfterAResync_keepsTheNewerOne() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        val cursor = g.a.cache.cursor()
        val replayed = g.replay(x, 3)
        g.armResync()
        g.a.syncOk()
        assertEquals(listOf(cursor, 0L), g.server.pullsSince.takeLast(2), "rig: the server answered 410, then the device pulled the whole list")
        assertEquals(passwordAt(5), g.a.password(x), "a resync does not switch the guard off: the server can answer 410 whenever it likes")
        val held = assertNotNull(g.a.envelope(x))
        assertEquals(replayed.rev, held.rev, "the delivered rev applies")
        assertEquals(5L, g.counterOf(held), "the envelope this device holds is the newer one")
        assertEquals(listOf(Told(g.shared, OLDER, 1, "Router")), g.a.told())
        assertEquals(Mark(5, false), g.a.mark(x), "the mark outlives the resync")
    }

    @Test
    fun control_aDeviceThatNeverSawTheItem_takesWhatItIsServed() {
        // The stated limit: a device with no mark (a new device, or one whose cache was lost) trusts its first sight.
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        g.replay(x, 3)
        val b = g.device()
        assertEquals(passwordAt(3), b.password(x), "first sight takes what is served")
        assertTrue(b.told().isEmpty(), "and has nothing to say")
    }

    // ==== a deleted item served again ====

    @Test
    fun aDeletedItemServedLiveAgainAtItsMark_staysDeleted_keepsItsTrashEntry_andSaysSo() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        g.peerDeletes(x)
        g.a.syncOk()
        assertNull(g.a.engine.item(x), "rig: the deletion applied")
        assertTrue(ItemCounterSeam.trashKept(g.a.cache, x), "rig: the device keeps the deleted item for its trash")
        val revived = g.replay(x, 5)
        g.a.syncOk()
        assertNull(g.a.engine.item(x), "the item stays deleted")
        assertTrue(g.a.engine.items().none { it.itemId == x }, "it is not listed")
        assertNull(g.a.engine.open(x), "it is not opened, so it is not filled")
        assertTrue(ItemCounterSeam.trashKept(g.a.cache, x), "its trash entry stays")
        assertEquals(revived.rev, g.a.cache.cursor(), "the cursor still moves")
        assertEquals(listOf(Told(g.shared, DELETED, 1, "Router")), g.a.told())
        assertEquals(Mark(5, true), g.a.mark(x), "the mark keeps the item's highest counter, deleted")
    }

    @Test
    fun control_aDeletedItemRestoredElsewhere_comesBack() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        g.peerDeletes(x)
        g.a.syncOk()
        g.peerWrites(x, itemAt(6), 6)
        g.a.syncOk()
        assertEquals(passwordAt(6), g.a.password(x), "a version above the mark brings the item back")
        assertTrue(g.a.told().isEmpty())
    }

    @Test
    fun aDeletedItemServedLiveAgainWithTheConflictFlag_staysDeleted_andNothingIsCopiedOrSent() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        g.peerDeletes(x)
        g.a.syncOk()
        val sent = g.server.pushes.size
        g.replay(x, 5, conflict = true)
        g.a.syncOk()
        assertNull(g.a.engine.item(x), "the conflict flag does not bring a deleted item back")
        assertEquals(listOf(Told(g.shared, DELETED, 1, "Router")), g.a.told())
        assertEquals(sent, g.server.pushes.size, "nothing is copied or sent for a revival kept deleted")
        assertEquals(listOf(x), g.liveRows().map { it.itemId }, "no copy of it was made")
    }

    // ==== restores: an ordinary seal, never the old number ====

    @Test
    fun restoringAnOlderVersionFromHistory_isSealedOneAboveTheMark_withThatVersionsText() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3)
        for (k in 4L..7L) g.peerWrites(x, itemAt(k), k)
        g.a.syncOk()
        assertEquals(passwordAt(7), g.a.password(x))
        val versions = runBlocking { g.a.engine.itemVersions(x, g.shared) }.ok()
        val third = versions.mapNotNull { g.a.engine.openItemVersion(x, g.shared, it.rev) }.single { it.login?.password == passwordAt(3) }
        g.a.save(x, runBlocking { g.a.engine.versionDocForRestore(x, third) }, g.shared).ok()
        val put = g.putsOf(x).single()
        assertEquals(8L, g.counterOf(put), "a restore is an ordinary seal: one above the mark, never the old number")
        assertEquals(passwordAt(3), g.openPut(put).login?.password, "with the restored version's text")
    }

    @Test
    fun restoringADeletedItemFromTheTrash_isSealedOneAboveItsMark_andAnotherDeviceTakesIt() {
        val g = ItemCounterRig()
        val b = g.device()
        val x = g.itemSeenAt(3, 4, by = listOf(g.a, b))
        g.a.remove(x).ok()
        b.syncOk()
        assertNull(b.engine.item(x), "rig: the other device applied the deletion")
        val trashed = runBlocking { g.a.engine.deletedItems() }.ok().single { it.itemId == x }
        runBlocking { g.a.engine.restoreDeleted(x, g.shared, assertNotNull(trashed.doc)) }.ok()
        val (restoredId, upload) = g.server.restored.single()
        assertEquals(x, restoredId)
        assertEquals(5L, g.counterOf(x, g.shared, upload), "the restore is sealed one above the deleted item's mark")
        b.syncOk()
        assertEquals(passwordAt(4), b.password(x), "the other device takes it: it is above its mark")
        assertTrue(b.told().isEmpty())
        assertTrue(g.a.told().isEmpty())
    }

    // ==== two devices, one item: a conflict is not a replay ====

    @Test
    fun twoDevicesEditingTheSameVersion_bothSealTheSameNumber_andTheEqualCounterIsTakenWithNoNotice() {
        val g = ItemCounterRig()
        val c = g.playConcurrentEdits()
        assertEquals(5L, g.counterOf(c.firstPut), "the first device sealed one above 4")
        assertEquals(5L, g.counterOf(c.secondPut), "the second device sealed one above 4 as well")
        g.a.syncOk()
        c.b.syncOk()
        assertEquals(SECOND_DEVICE_PASSWORD, g.a.password(c.itemId), "an equal counter is taken: the server's row is the item")
        assertTrue(g.a.told().isEmpty(), "an equal counter is not a regression")
        assertTrue(c.b.told().isEmpty())
        val copies = g.copiesOf(c.itemId)
        assertEquals(1, copies.size, "one conflict copy")
        assertEquals(ConflictCopy.id(g.r.crypto, c.itemId, c.flaggedRev), copies.single().itemId)
        assertEquals(FIRST_DEVICE_PASSWORD, g.openRow(copies.single()).login?.password, "the copy holds the displaced version")
        assertFalse(g.server.itemRows.getValue(c.itemId).conflict, "the flag was cleared")
    }

    @Test
    fun aConflictCopy_isSealedAtOne_underItsOwnId() {
        val g = ItemCounterRig()
        val c = g.playConcurrentEdits()
        val copy = g.copiesOf(c.itemId).single()
        assertEquals(1L, g.counterOf(copy), "the counter belongs to the copy's own id: it starts at 1, never at the source's number")
    }

    @Test
    fun anOfflineEditPushedLate_wins_theDeviceThatMadeItKeepsTheNewerVersionAsTheOneCopy_andIsNotTold() {
        val g = ItemCounterRig()
        val b = g.device()
        val x = g.itemSeenAt(1, by = listOf(g.a, b))
        g.server.offline = true
        b.edit(x) { it.copy(login = it.login?.copy(password = SECOND_DEVICE_PASSWORD)) } // kept in its queue
        g.server.offline = false
        assertEquals(2L, g.counterOf(b.cache.pending().single { it.itemId == x }), "the offline edit is sealed one above the version it was made over")
        for (k in 2L..5L) g.a.edit(x) { it.copy(login = it.login?.copy(password = passwordAt(k))) }.ok()
        b.syncOk()
        assertTrue(b.told().isEmpty(), "the device whose older-based change won is told of no replay")
        val copy = g.copiesOf(x).single()
        assertEquals(passwordAt(5), g.openRow(copy).login?.password, "its one copy holds the newer version it was handed back")
        assertEquals(1L, g.counterOf(copy))
        val row = g.server.itemRows.getValue(x)
        assertFalse(row.conflict, "it cleared the flag")
        assertEquals(SECOND_DEVICE_PASSWORD, g.openRow(row).login?.password)
        assertEquals(6L, g.counterOf(row), "the flag is cleared by a seal one above the highest counter it saw")
        g.a.syncOk()
        assertTrue(g.a.told().isEmpty(), "nothing is lost, so the other device is told nothing either")
        assertEquals(SECOND_DEVICE_PASSWORD, g.a.password(x))
        assertEquals(1, g.copiesOf(x).size, "still one copy")
    }

    @Test
    fun aFlaggedRowBelowTheMarkWithNoCopyYet_isTheItem_andTheNewerVersionHeldHereIsKeptAsTheCopy_andSaid() {
        val g = ItemCounterRig()
        val b = g.device()
        val x = g.itemSeenAt(1, by = listOf(g.a, b))
        g.server.offline = true
        b.edit(x) { it.copy(login = it.login?.copy(password = SECOND_DEVICE_PASSWORD)) } // kept in its queue
        g.server.offline = false
        for (k in 2L..5L) g.a.edit(x) { it.copy(login = it.login?.copy(password = passwordAt(k))) }.ok()
        // The late push is answered with its displaced version left out, and then nothing answers: that device makes no copy.
        g.server.omitServerItems = true
        g.server.offlineAfterNextPush = true
        b.sync()
        g.server.offline = false
        g.server.omitServerItems = false
        val flagged = g.server.itemRows.getValue(x)
        assertTrue(flagged.conflict, "rig: the late edit is the flagged row")
        assertTrue(g.copiesOf(x).isEmpty(), "rig: no copy was made yet")

        g.a.syncOk()
        assertEquals(SECOND_DEVICE_PASSWORD, g.a.password(x), "the server's row is the item")
        val copy = g.copiesOf(x).single()
        assertEquals(ConflictCopy.id(g.r.crypto, x, flagged.rev), copy.itemId, "under the id the other device's copy would take")
        assertEquals(passwordAt(5), g.openRow(copy).login?.password, "the copy holds the newer version this device held, not the row's own text")
        assertEquals(1L, g.counterOf(copy))
        assertEquals(listOf(Told(g.shared, OLDER_WON, 1, "Router")), g.a.told())
        val row = g.server.itemRows.getValue(x)
        assertFalse(row.conflict, "the flag was cleared")
        assertEquals(6L, g.counterOf(row), "by a seal one above the mark")

        b.syncOk()
        assertTrue(b.told().isEmpty(), "the device whose change won is told of no replay")
        assertEquals(1, g.copiesOf(x).size, "and makes no second copy")
    }

    @Test
    fun anOlderVersionServedAgainWithTheConflictFlag_isTheItem_andTheNewerVersionIsKeptAsACopy_andSaid() {
        // What a server that marks its own replay as a conflict gets: both versions visible, the newer as a copy.
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        val replayed = g.replay(x, 3, conflict = true)
        g.a.syncOk()
        assertEquals(passwordAt(3), g.a.password(x), "the row with the conflict flag is the item")
        val copy = g.copiesOf(x).single()
        assertEquals(ConflictCopy.id(g.r.crypto, x, replayed.rev), copy.itemId)
        assertEquals(passwordAt(5), g.openRow(copy).login?.password, "nothing is lost: the newer version is the copy")
        assertEquals(1L, g.counterOf(copy))
        assertEquals(listOf(Told(g.shared, OLDER_WON, 1, "Router")), g.a.told())
        val row = g.server.itemRows.getValue(x)
        assertFalse(row.conflict)
        assertEquals(6L, g.counterOf(row))
    }

    // ==== when the mark rises ====

    @Test
    fun aSealTheServerRefused_raisesNoMark_soItsHonestNextVersionIsTakenWithNoNotice() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3)
        g.server.rejectItems[x] = "refused_in_this_test"
        g.a.edit(x) { it.copy(name = "Router (refused once)") }
        g.a.edit(x) { it.copy(name = "Router (refused twice)") }
        assertEquals(listOf<Long?>(4, 4), g.putsOf(x).map { g.counterOf(it) }, "a refused seal raises nothing: the next seal is the same number")
        assertEquals(Mark(3, false), g.a.mark(x), "the mark rises only from what the server took")
        g.server.rejectItems.clear()
        g.peerWrites(x, itemAt(4), 4)
        g.a.syncOk()
        assertEquals(passwordAt(4), g.a.password(x), "the server's honest version at 4 is taken")
        assertTrue(g.a.told().isEmpty())
        g.a.edit(x) { it.copy(name = "Router (taken)") }.ok()
        assertEquals(5L, g.counterOf(g.putsOf(x).last()))
    }

    @Test
    fun twoPutsOfOneItemWaitingOffline_neverShareANumber() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3)
        val base = assertNotNull(g.a.envelope(x)).rev
        g.server.offline = true
        g.a.save(x, g.a.open(x).copy(name = "Router (first offline edit)"), g.shared, baseItemRev = base)
        g.a.save(x, g.a.open(x).copy(name = "Router (second offline edit)"), g.shared, baseItemRev = base)
        val queued = g.a.cache.pending().filter { it.itemId == x && it.op == MutationOp.PUT }
        assertEquals(listOf<Long?>(4, 5), queued.map { g.counterOf(it) }, "the second waits above the first")
    }

    // ==== a new id starts its own counter ====

    @Test
    fun aCopyAndAMoveIntoAnotherVault_landAtOne_andTheMovedItemsMarkStandsDeleted() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(9, name = "Router")
        val y = g.itemSeenAt(9, name = "Printer")
        val copyPlan = g.a.engine.planMove(x, g.personal, deleteSource = false).ok()
        runBlocking { g.a.engine.runMove(copyPlan) }.ok()
        val movePlan = g.a.engine.planMove(y, g.personal, deleteSource = true).ok()
        runBlocking { g.a.engine.runMove(movePlan) }.ok()
        g.a.syncOk()
        for (plan in listOf(copyPlan, movePlan)) {
            assertEquals(1L, g.counterOf(g.putsOf(plan.targetItemId).single()), "a new id lands at 1, never at its source's number")
        }
        assertEquals(Mark(9, true), g.a.mark(y), "the moved item's tombstone keeps its mark")
        assertEquals(Mark(9, false), g.a.mark(x), "the copied item keeps its own")
    }

    // ==== nothing held, the ceiling, values that are not counters ====

    @Test
    fun anOlderVersionOfAnItemThisDeviceNoLongerHolds_isSetAside_neverShown_andSaid() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        g.armResync(items = g.server.itemRows.values.filter { it.itemId != x })
        g.a.syncOk()
        assertNull(g.a.engine.item(x), "rig: a resync that leaves the item out leaves no version of it here")
        val replayed = g.replay(x, 3)
        g.a.syncOk()
        assertNull(g.a.engine.item(x), "a row below the mark with nothing held is not shown")
        assertTrue(g.a.engine.items().none { it.itemId == x }, "nor listed")
        assertNull(g.a.engine.open(x), "nor opened, so never filled")
        assertTrue(ItemCounterSeam.setAside(g.a.engine).any { it.itemId == x && it.rev == replayed.rev }, "it is kept aside as served")
        assertEquals(listOf(Told(g.shared, OLDER, 1, null)), g.a.told().map { it.copy(itemName = null) })
    }

    @Test
    fun atTheCeiling_anEditWritesTheCeilingAgain_andOtherDevicesTakeIt() {
        val g = ItemCounterRig()
        val b = g.device()
        val x = g.itemSeenAt(CEILING - 1, by = listOf(g.a, b))
        g.a.edit(x) { it.copy(name = "Router (at the ceiling)") }.ok()
        g.a.edit(x) { it.copy(name = "Router (past the ceiling)") }.ok()
        assertEquals(listOf<Long?>(CEILING, CEILING), g.putsOf(x).map { g.counterOf(it) }, "the ceiling is written again, never past it")
        b.syncOk()
        assertEquals("Router (past the ceiling)", b.open(x).name, "an equal counter is taken")
        assertTrue(b.told().isEmpty())
        assertTrue(g.a.told().isEmpty())
        assertFalse(K in g.a.open(x).extras, "the document handed to callers does not carry the counter")
    }

    @Test
    fun aCounterThatIsNotAWholeNumber_opens_readsAsZero_andTheNextEditIsSealedAtOne() {
        val g = ItemCounterRig()
        for (token in listOf("\"9\"", "-1", "1.5")) {
            val x = g.r.id()
            g.peerWritesRaw(x, itemAt(1), token)
            g.a.syncOk()
            assertEquals(passwordAt(1), g.a.password(x), "it opens: a counter that is not one is never a shape problem ($token)")
            assertTrue(g.a.engine.quarantinedItems().none { it.itemId == x }, "nothing is set aside for it ($token)")
            assertEquals(Mark(0, false), g.a.mark(x), "it reads as 0 ($token)")
            g.a.edit(x) { it.copy(name = "Router (edited)") }.ok()
            assertEquals(1L, g.counterOf(g.putsOf(x).single()), "the next edit is sealed one above 0 ($token)")
        }
    }

    // ==== controls: green before the change and after it ====

    @Test
    fun control_anHonestChainOfEditsAcrossTwoDevices_isShownInOrder_withNoNotice() {
        val g = ItemCounterRig()
        val b = g.device()
        val x = g.a.save(null, itemAt(1), g.shared).ok().itemId
        b.syncOk()
        for (n in 2L..6L) {
            val (writer, reader) = if (n % 2 == 0L) b to g.a else g.a to b
            writer.edit(x) { it.copy(login = it.login?.copy(password = passwordAt(n))) }.ok()
            reader.syncOk()
            assertEquals(passwordAt(n), reader.password(x), "each version is shown on the other device in order")
        }
        assertTrue(g.a.told().isEmpty())
        assertTrue(b.told().isEmpty())
        assertEquals(listOf(x), g.liveRows().map { it.itemId }, "no conflict copy")
    }

    @Test
    fun control_aBlobSealedForAnotherItem_opensNowhere() {
        val g = ItemCounterRig()
        val y = g.r.id()
        val z = g.r.id()
        g.serveRaw(z, sealWithCounter(g.r.crypto, g.r.sharedKey, g.shared, y, itemAt(5), "5"))
        g.a.syncOk()
        assertNull(g.a.engine.open(z), "the seal binds the item's id")
        assertTrue(g.a.engine.items().none { it.itemId == z })
    }

    @Test
    fun control_aPageBelowTheCursor_isStillARollback_andNothingIsApplied() {
        val g = ItemCounterRig()
        val x = g.r.id()
        val cursor = g.a.cache.cursor()
        g.server.queue.add(g.r.response(cursor - 1, items = listOf(g.r.itemRow(x, g.shared, g.r.sharedKey, itemAt(1), rev = cursor + 1))))
        assertEquals(ItemFailure.Rollback(unsolicitedFull = false), g.a.sync().failure())
        assertNull(g.a.engine.item(x))
        assertEquals(cursor, g.a.cache.cursor())
    }

    @Test
    fun rig_aReplayReachesTheDevice_underItsNewRev() {
        val g = ItemCounterRig()
        val x = g.itemSeenAt(3, 5)
        val replayed = g.replay(x, 3)
        assertEquals(3L, g.counterOf(replayed), "the replayed row carries the archived blob")
        g.a.syncOk()
        assertEquals(replayed.rev, g.a.envelope(x)?.rev, "the device holds the row at its new rev, whatever it shows")
    }
}
