package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.CoreLog
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.items.ItemCounterSeam.DELETED
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Mark
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.WireError
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item engine seals above an item's archived versions where its own knowledge is not enough (an edit or a flag clear
 * over a flagged row, a restore through the server's trash route), keeps such a change waiting on the device while the
 * versions cannot be read, reads a mark that does not read as the version it holds, and keeps what it holds right across
 * a restart before the next pull. Each test plays a server that keeps old versions ([ItemCounterRig]) against real
 * engines, one cache each.
 */
class ItemEngineSealsAboveArchivedTest {
    /**
     * The server's transport with a versions route that can fail on its own (no answer, or a refusal with the status
     * [refusedAs] when that is set), every other route as served.
     */
    private class VersionsCanFail(private val d: ItemTransport) : ItemTransport by d {
        var failing = true
        var refusedAs: Int? = null
        var asked = 0

        override suspend fun versions(itemId: String): WireResult<List<ItemVersion>> {
            asked++
            if (!failing) return d.versions(itemId)
            return refusedAs?.let { WireResult.Refused(it, WireError("no_grant", "refused")) } ?: WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        }
    }

    /** A device of the account on [transport], past its first pull (the whole list), with a cache of its own. */
    private fun deviceOn(rig: ItemCounterRig, transport: ItemTransport): ItemEngine {
        val engine = ItemEngine(transport, rig.r.keys, rig.r.gate, DurableCache(), rig.r.userId, rig.r.crypto, { rig.r.now })
        rig.r.server.queue.add(
            rig.r.response(
                rig.r.server.rev, full = true, vaults = listOf(rig.personalRow(), rig.sharedRow()),
                grants = listOf(rig.r.personalGrant, rig.r.grantRow(rig.shared, "writer")), items = rig.r.server.itemRows.values.toList(),
            ),
        )
        runBlocking { engine.sync().ok() }
        return engine
    }

    /** The pull after the next push gets no answer, once. */
    private fun pullFailsAfterThePush(rig: ItemCounterRig) {
        val before = rig.r.server.pushes.size
        rig.r.server.hold = { route ->
            if (route == "pull" && rig.r.server.pushes.size > before) {
                rig.r.server.offline = true
                rig.r.server.hold = null
            }
        }
    }

    private fun online(rig: ItemCounterRig) {
        rig.r.server.hold = null
        rig.r.server.offline = false
    }

    @Test
    fun aFlagClearByADeviceThatNeverSawTheDisplacedVersion_goesAboveIt_andTheDeviceThatSawItTakesTheClearAndTheEdit() {
        val rig = ItemCounterRig()
        val bob = rig.a
        val alice = rig.device()
        val x = rig.itemSeenAt(1, by = listOf(bob, alice))
        // Alice edits version 1 while she is offline.
        rig.r.server.offline = true
        assertEquals(Written.QUEUED, alice.edit(x) { itemAt(2) }.ok().outcome)
        rig.r.server.offline = false
        // Bob edits up to 5.
        for (n in 2L..5L) bob.edit(x) { itemAt(n) }.ok()
        assertEquals(Mark(5, false), bob.mark(x))
        // Alice's late edit wins as the flagged row at 2, and she makes her copy; her pull after it gets no answer.
        pullFailsAfterThePush(rig)
        alice.sync()
        online(rig)
        val flagged = rig.r.server.itemRows.getValue(x)
        assertTrue(flagged.conflict, "rig: Alice's edit is the flagged row")
        assertEquals(2L, rig.counterOf(flagged))
        assertEquals(1, rig.copiesOf(x).size, "rig: Alice made her copy")

        // Dave signs in fresh, takes the flagged row and clears the flag; then he edits.
        val dave = rig.device()
        val clear = rig.putsOf(x).last()
        assertFalse(rig.r.server.itemRows.getValue(x).conflict, "Dave cleared the flag")
        assertEquals(6L, rig.counterOf(clear), "the clear goes above the archived version at 5")
        dave.edit(x) { it.copy(login = it.login?.copy(username = "dave")) }.ok()
        assertEquals(7L, rig.counterOf(rig.putsOf(x).last()))

        // Bob takes Dave's clear and edit, and is told nothing.
        bob.syncOk()
        assertEquals("dave", bob.open(x).login?.username, "Bob shows Dave's edit")
        assertEquals(passwordAt(2), bob.password(x), "Alice's edit is in it")
        assertTrue(bob.told().none { it.reason == OLDER }, "no older notice: ${bob.told()}")
        assertEquals(Mark(7, false), bob.mark(x))

        // Bob's next edit goes from the row Dave left, and keeps what is in it.
        bob.edit(x) { it.copy(notes = "bob") }.ok()
        val row = rig.r.server.itemRows.getValue(x)
        val opened = rig.openRow(row)
        assertFalse(row.conflict, "an ordinary edit, no conflict")
        assertEquals("dave", opened.login?.username)
        assertEquals(passwordAt(2), opened.login?.password)
        assertEquals("bob", opened.notes)
    }

    @Test
    fun aRestoreFromTheServersTrashByADeviceThatLastSawAnOlderVersion_goesAboveTheLastVersion_andTheOtherDevicesTakeIt() {
        val rig = ItemCounterRig()
        val alice = rig.a
        val bob = rig.device()
        val x = rig.itemSeenAt(3, by = listOf(alice, bob))
        alice.edit(x) { itemAt(4) }.ok()
        alice.edit(x) { itemAt(5) }.ok()
        alice.remove(x).ok()
        assertEquals(Mark(5, true), alice.mark(x))
        bob.syncOk()
        assertEquals(Mark(3, true), bob.mark(x), "rig: Bob last saw 3")

        val trashRow = runBlocking { bob.engine.deletedItems() }.ok().single { it.itemId == x }
        val doc = assertNotNull(runBlocking { bob.engine.deletedItemDoc(x, trashRow.vaultId, trashRow.deletedAt) }.ok())
        runBlocking { bob.engine.restoreDeleted(x, trashRow.vaultId, doc) }.ok()
        val (restoredId, upload) = rig.r.server.restored.last()
        assertEquals(x, restoredId)
        assertEquals(6L, rig.counterOf(x, rig.shared, upload), "the restore goes above Alice's 5")

        alice.syncOk()
        assertEquals(doc.login?.password, alice.password(x), "Alice takes the restore")
        assertTrue(alice.told().none { it.reason == DELETED }, "and is not told it stays deleted: ${alice.told()}")
        assertEquals(Mark(6, false), alice.mark(x))
    }

    @Test
    fun anEditOverAFlaggedRowWhoseVersionsCannotBeRead_waitsOnTheDevice_andIsSealedAboveThemOnceTheyRead() {
        val rig = ItemCounterRig()
        val x = rig.itemSeenAt(1, 2, 3, 4, 5)
        val flagged = rig.peerWrites(x, itemAt(2), 2, conflict = true)
        // Its copy is on the server already: a device that takes the flagged row only clears the flag.
        rig.peerWrites(ConflictCopy.id(rig.r.crypto, x, flagged.rev), itemAt(5, "Router (conflict)"), 1)
        val t = VersionsCanFail(rig.r.server)
        val carl = deviceOn(rig, t)
        assertTrue(t.asked > 0, "rig: the flag clear asked for the versions")
        assertTrue(rig.putsOf(x).isEmpty(), "the clear waits: nothing of x was sent")
        assertTrue(rig.r.server.itemRows.getValue(x).conflict)

        val edited = assertNotNull(carl.open(x)).doc.copy(notes = "carl's change")
        val saved = runBlocking { carl.save(x, edited, rig.shared) }.ok()
        assertEquals(Written.QUEUED, saved.outcome, "the change is kept on the device, as an offline save is")
        assertTrue(x in carl.pendingSyncItemIds(), "it waits in the queue")
        assertEquals("carl's change", carl.open(x)?.doc?.notes, "and is shown")
        assertTrue(rig.putsOf(x).isEmpty(), "nothing of x was sent")

        runBlocking { carl.sync().ok() }
        assertEquals(1, carl.queueRowsOf(x).size, "still one change of x waits, and no clear was added to it")
        assertTrue(rig.putsOf(x).isEmpty(), "still nothing of x sent")
        assertEquals("carl's change", carl.open(x)?.doc?.notes)

        t.failing = false
        runBlocking { carl.sync().ok() }
        val put = rig.putsOf(x).single()
        assertEquals(6L, rig.counterOf(put), "sealed above the archived version at 5")
        assertEquals("carl's change", rig.openPut(put).notes, "the person's change is what went")
        assertFalse(rig.r.server.itemRows.getValue(x).conflict)
        assertTrue(x !in carl.pendingSyncItemIds())
    }

    @Test
    fun anEditOverAFlaggedRowWhoseVersionsReadIsRefused_isKept_answeredWithThatRefusal_andNeverAsFailed() {
        val rig = ItemCounterRig()
        val x = rig.itemSeenAt(1, 2, 3, 4, 5)
        val flagged = rig.peerWrites(x, itemAt(2), 2, conflict = true)
        rig.peerWrites(ConflictCopy.id(rig.r.crypto, x, flagged.rev), itemAt(5, "Router (conflict)"), 1)
        val t = VersionsCanFail(rig.r.server).apply { refusedAs = 403 }
        val carl = deviceOn(rig, t)
        val edited = assertNotNull(carl.open(x)).doc.copy(notes = "carl's change")
        assertEquals(Written.KEPT_VERSIONS_REFUSED, runBlocking { carl.save(x, edited, rig.shared) }.ok().outcome, "kept, and answered with why it waits: never as offline, never as failed")
        assertTrue(x in carl.pendingSyncItemIds(), "it waits in the queue")
        assertTrue(rig.putsOf(x).isEmpty(), "nothing of x was sent")

        t.failing = false
        runBlocking { carl.sync().ok() }
        assertEquals(6L, rig.counterOf(rig.putsOf(x).single()), "sealed above the archived version at 5 once they read")
    }

    @Test
    fun aSaveTheCheckSealsAgainOnItsWay_answersWithTheEnvelopeTheServerTook() {
        val rig = ItemCounterRig()
        val x = rig.itemSeenAt(1, 2, 3, 4, 5)
        val flagged = rig.peerWrites(x, itemAt(2), 2, conflict = true)
        rig.peerWrites(ConflictCopy.id(rig.r.crypto, x, flagged.rev), itemAt(5, "Router (conflict)"), 1)
        val t = VersionsCanFail(rig.r.server)
        val carl = deviceOn(rig, t)
        t.failing = false
        val edited = assertNotNull(carl.open(x)).doc.copy(notes = "carl's change")
        val saved = runBlocking { carl.save(x, edited, rig.shared) }.ok()
        assertEquals(Written.APPLIED, saved.outcome)
        assertEquals(6L, rig.counterOf(rig.putsOf(x).single()), "rig: the check sealed it again above the archived version at 5")
        assertEquals(rig.r.server.itemRows.getValue(x).blob, saved.sealed, "the envelope the server took, never the one sealed before the check")
    }

    @Test
    fun aSaveTheCheckSealsAgainThatThenWaits_answersWithTheEnvelopeItsQueueRowCarries() {
        val rig = ItemCounterRig()
        val x = rig.itemSeenAt(1, 2, 3, 4, 5)
        val flagged = rig.peerWrites(x, itemAt(2), 2, conflict = true)
        rig.peerWrites(ConflictCopy.id(rig.r.crypto, x, flagged.rev), itemAt(5, "Router (conflict)"), 1)
        val t = VersionsCanFail(rig.r.server)
        val carl = deviceOn(rig, t)
        t.failing = false
        // The versions read; the push gets no answer.
        rig.r.server.hold = { route -> if (route == "push") rig.r.server.offline = true }
        val edited = assertNotNull(carl.open(x)).doc.copy(notes = "carl's change")
        val saved = runBlocking { carl.save(x, edited, rig.shared) }.ok()
        online(rig)
        assertEquals(Written.QUEUED, saved.outcome)
        val row = carl.queueRowsOf(x).single()
        assertEquals(6L, counterIn(rig.r.crypto, rig.keyOf(rig.shared), rig.shared, x, 1, assertNotNull(row.sealed)), "rig: the check sealed it again above the archived version at 5")
        assertEquals(row.id, saved.queued)
        assertEquals(row.sealed, saved.queuedSealed, "the envelope its queue row carries, never the one sealed before the check")
    }

    @Test
    fun aRestoreFromTheServersTrashWhoseVersionsCannotBeRead_sendsNothing_andTheItemStaysInTheTrash() {
        val rig = ItemCounterRig()
        val x = rig.itemSeenAt(3, 5)
        rig.a.remove(x).ok()
        val t = VersionsCanFail(rig.r.server)
        val carl = deviceOn(rig, t)
        val vaultId = runBlocking { carl.deletedItems() }.ok().single { it.itemId == x }.vaultId
        val noAnswer = runBlocking { carl.restoreDeleted(x, vaultId, itemAt(5)) }.failure()
        assertEquals(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT), noAnswer, "answered as a restore that got no answer is")
        t.refusedAs = 403
        val refused = runBlocking { carl.restoreDeleted(x, vaultId, itemAt(5)) }.failure()
        assertTrue(refused is ItemFailure.Refused && refused.status == 403, "answered as the refusal: $refused")
        assertTrue(rig.r.server.restored.isEmpty(), "nothing was sent")
        assertTrue(runBlocking { carl.deletedItems() }.ok().any { it.itemId == x }, "the item stays in the trash")

        t.failing = false
        runBlocking { carl.restoreDeleted(x, vaultId, itemAt(5)) }.ok()
        assertEquals(6L, rig.counterOf(x, rig.shared, rig.r.server.restored.single().second), "sealed above the archived version at 5 once they read")
    }

    @Test
    fun aRestoreFromTheServersTrash_readsTheVersionsAtTheRestore_soAVersionArchivedAfterTheTrashReadCounts() {
        val rig = ItemCounterRig()
        val alice = rig.a
        val bob = rig.device()
        val x = rig.itemSeenAt(3, 5, by = listOf(alice))
        alice.remove(x).ok()
        bob.syncOk()
        // Bob reads his trash while the newest archived version is the one at 5.
        val bobRow = runBlocking { bob.engine.deletedItems() }.ok().single { it.itemId == x }
        val doc = assertNotNull(runBlocking { bob.engine.deletedItemDoc(x, bobRow.vaultId, bobRow.deletedAt) }.ok())

        // Alice restores it, edits it and deletes it again: a version at 7 is archived after Bob's read.
        val aliceRow = runBlocking { alice.engine.deletedItems() }.ok().single { it.itemId == x }
        val aliceDoc = assertNotNull(runBlocking { alice.engine.deletedItemDoc(x, aliceRow.vaultId, aliceRow.deletedAt) }.ok())
        runBlocking { alice.engine.restoreDeleted(x, aliceRow.vaultId, aliceDoc) }.ok()
        assertEquals(6L, rig.counterOf(x, rig.shared, rig.r.server.restored.last().second), "rig: Alice's restore goes at 6")
        alice.edit(x) { it.copy(notes = "alice") }.ok()
        assertEquals(7L, rig.counterOf(rig.putsOf(x).last()), "rig: Alice's edit goes at 7")
        alice.remove(x).ok()

        runBlocking { bob.engine.restoreDeleted(x, bobRow.vaultId, doc) }.ok()
        assertEquals(8L, rig.counterOf(x, rig.shared, rig.r.server.restored.last().second), "the restore goes above the version at 7 archived after Bob's trash read")
    }

    @Test
    fun anEditTakenBeforeARestartWithNoPull_isShownWithNothingSaid_andAnOlderVersionServedAfterIsKeptOffAndSaid() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3)
        pullFailsAfterThePush(rig)
        a.edit(x) { itemAt(4) }.ok()
        online(rig)
        a.restart()
        runBlocking { a.engine.hydrate() }
        assertEquals(passwordAt(4), a.password(x))
        assertTrue(a.told().isEmpty(), "nothing is said: ${a.told()}")
        assertTrue(a.engine.setAsideItems().isEmpty(), "nothing is set aside")

        rig.replay(x, 3)
        a.syncOk()
        assertEquals(passwordAt(4), a.password(x), "the newer version is kept")
        assertEquals(listOf(Told(rig.shared, OLDER, 1, "Router")), a.told())
    }

    @Test
    fun aCopyWaitingBeforeARestartAndTakenAfterIt_isSaidOnce() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        rig.replay(x, 3, conflict = true)
        // The pull takes the flagged row; the copy's put gets no answer.
        rig.r.server.hold = { route -> if (route == "push") rig.r.server.offline = true }
        a.sync()
        online(rig)
        assertTrue(a.cache.clientStates(ItemStore.CC_JOB_PREFIX).isNotEmpty(), "rig: the copy waits as its job")
        assertTrue(a.told().none { it.reason == OLDER_WON })

        a.restart()
        runBlocking { a.engine.hydrate() }
        a.syncOk()
        assertEquals(1, a.told().count { it.reason == OLDER_WON }, "said once the copy is taken: ${a.told()}")
        assertEquals(passwordAt(5), rig.openRow(rig.copiesOf(x).single()).login?.password)
        a.syncOk()
        assertEquals(1, a.told().count { it.reason == OLDER_WON }, "said once: ${a.told()}")
    }

    @Test
    fun anOfflineEditThatWinsAsAConflict_thenAFailedPullAndARestart_saysNothing() {
        val rig = ItemCounterRig()
        val a = rig.a
        val b = rig.device()
        val x = rig.itemSeenAt(1, by = listOf(a, b))
        rig.r.server.offline = true
        assertEquals(Written.QUEUED, a.edit(x) { itemAt(2) }.ok().outcome)
        rig.r.server.offline = false
        for (n in 2L..5L) b.edit(x) { itemAt(n) }.ok()
        pullFailsAfterThePush(rig)
        a.sync()
        online(rig)
        assertTrue(rig.r.server.itemRows.getValue(x).conflict, "rig: a's edit won as the flagged row")
        assertTrue(assertNotNull(a.envelope(x)).conflict, "the row is held with the flag the server gave it")

        a.restart()
        runBlocking { a.engine.hydrate() }
        assertEquals(passwordAt(2), a.password(x), "this device's own edit is shown")
        assertTrue(a.told().isEmpty(), "nothing is said: ${a.told()}")
        assertTrue(a.engine.setAsideItems().isEmpty(), "nothing is set aside")
    }

    @Test
    fun aMarkReadsOnlyAsDigitsWithAnOptionalDeletedSuffix() {
        val cache = InMemoryVaultCache()
        for ((text, mark) in listOf("5" to ItemCounter.Mark(5, false), "5:d" to ItemCounter.Mark(5, true), "0" to ItemCounter.Mark(0, false))) {
            cache.setItemMark("x", text)
            assertEquals(mark, ItemCounter.markOf(cache, "x"), text)
            assertFalse(ItemCounter.unreadable(cache, "x"), text)
        }
        for (text in listOf("+5", " 5", "5 ", "5:x", "", ":d", "-1", "9007199254740992", "5:d:d")) {
            cache.setItemMark("x", text)
            assertNull(ItemCounter.markOf(cache, "x"), "'$text'")
            assertTrue(ItemCounter.unreadable(cache, "x"), "'$text'")
        }
        cache.setItemMark("x", null)
        assertFalse(ItemCounter.unreadable(cache, "x"), "no mark at all is not an unreadable one")
    }

    @Test
    fun anUnreadableMarkWithAVersionHeld_isReadAsItsCounter_keepsItBelowAndAppliesAbove_andIsNeverWrittenOver() {
        val rig = ItemCounterRig()
        val a = rig.a
        val x = rig.itemSeenAt(3, 5)
        a.cache.setItemMark(x, "+5")
        val logged = ArrayList<String>()
        val engine = rig.r.restarted(CoreLog { event, _ -> logged += event })
        runBlocking { engine.hydrate() }
        assertEquals(passwordAt(5), engine.open(x)?.doc?.login?.password, "the held version is shown")

        rig.replay(x, 3)
        runBlocking { engine.sync().ok() }
        assertEquals(passwordAt(5), engine.open(x)?.doc?.login?.password, "a version below the held one is kept off")
        assertEquals(listOf(Told(rig.shared, OLDER, 1, "Router")), ItemCounterSeam.told(engine))
        assertTrue(CoreLog.EVENT_ITEM_MARK_UNREADABLE in logged, "the unreadable mark is logged: $logged")
        assertEquals("+5", a.cache.itemMark(x), "the value is left as it is")

        rig.peerWrites(x, itemAt(6), 6)
        runBlocking { engine.sync().ok() }
        assertEquals(passwordAt(6), engine.open(x)?.doc?.login?.password, "a version above the held one applies")
        assertEquals("+5", a.cache.itemMark(x), "never written over while it does not read")
    }

    @Test
    fun anUnreadableMarkWithNothingHeld_setsTheRowAside_andSaysIt() {
        val rig = ItemCounterRig()
        val a = rig.a
        val y = rig.r.id()
        a.cache.setItemMark(y, "5:x")
        rig.peerWrites(y, itemAt(7), 7)
        a.syncOk()
        assertNull(a.password(y), "never taken as first seen")
        assertEquals(listOf(y), a.engine.setAsideItems().map { it.itemId }, "set aside")
        assertEquals(listOf(Told(rig.shared, OLDER, 1, null)), a.told(), "and said, as a row set aside is")
        assertEquals("5:x", a.cache.itemMark(y))
    }
}
