package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A delete the person makes while a sync writes on its own, and two writers clearing one conflict flag at the same time,
 * on the item engine (the engine of the desktop and Android apps and the command line). The rules these tests hold the
 * engine to:
 * 1. No write the sync makes on its own (a flag clear, or any other) goes over an item this device holds as deleted, or
 *    has a delete queued or taken for since that write was planned: the flag is dropped, the delete stands, and a copy
 *    of a newer version still owed goes by its own job, made once and said once. Where a clear sent before this device
 *    knew of a deletion is answered with that deletion, the delete stands again, and nothing is said.
 * 2. A delete the server refuses because the item changed elsewhere first is said to the person, once, and the item
 *    shows as it stands on the server. A delete beaten only by a clean-up (the same content written again) is sent again
 *    from the current revision and stands, silently.
 * 3. The same order on every road: a delete waiting here goes before any clear of the same item, and no clear goes after
 *    it.
 * 4. A second clear of the same flag makes no further copy of the older text. The writer whose clear was answered with a
 *    conflict compares the version it displaced with what its own clear carried, apart from the seal, the item counter
 *    and a shared vault's log head: equal, it clears again at once, makes no copy and says nothing. Another writer that
 *    meets a flagged row whose document equals the version it displaced makes no copy, says nothing, and clears it only
 *    on its second sync that sees the same flagged revision.
 *
 * Each test plays a scripted server that grades as the real one does ([FakeItemServer]: one server-wide revision count;
 * a put at a stale base is kept and flagged, the displaced row handed back; a put over a deletion is answered with the
 * deletion and brings the item back unflagged; a delete at a stale base is refused with the live row), against real
 * engines on wires of the test's own ([Wire]). Every assertion reads the server's rows, the changes the server was sent,
 * or the device's notices.
 *
 * Change an assertion only with a written security review.
 */
class DeleteDuringSyncItemEngineTest {
    private val g = ItemCounterRig()
    private val x: String = g.r.id()

    /** The rig's first device, on a wire of its own. */
    private val a = Dev(g.a.cache)

    /**
     * A device's way to the rig's server: every call goes through to it. Each change the device hands it is kept, in
     * order ([tried]); each change of a push whose answer reached the device is kept with that answer ([handed]).
     */
    private class Wire(private val server: FakeItemServer) : ItemTransport by server {
        val tried = ArrayList<Mutation>()
        val handed = ArrayList<Pair<Mutation, MutationResult>>()

        /** While true, the item versions route gives this device no answer. */
        var versionsDown = false

        /** Runs once, at this device's next read of [holdItem]'s versions, before the server answers it. */
        var hold: (suspend () -> Unit)? = null
        var holdItem: String? = null

        /** After the read [hold] ran at is answered, the versions route gives no answer ([versionsDown]). */
        var downAfterHold = false

        /** A push carrying a change this picks is applied by the server and its answer is lost on the way back, once. */
        var loseAnswerTo: ((Mutation) -> Boolean)? = null
        var lost = false

        /** Runs after the server answered a push, before the answer leaves for the device. */
        var afterPush: ((List<Mutation>, List<MutationResult>) -> Unit)? = null

        override suspend fun versions(itemId: String): WireResult<List<ItemVersion>> {
            val h = hold
            var held = false
            if (h != null && itemId == holdItem) {
                hold = null
                held = true
                h()
            }
            if (versionsDown) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val answer = server.versions(itemId)
            if (held && downAfterHold) versionsDown = true
            return answer
        }

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            tried += mutations
            val answer = server.push(mutations)
            if (answer !is WireResult.Ok) return answer
            afterPush?.invoke(mutations, answer.value.results)
            val lose = loseAnswerTo
            if (lose != null && mutations.any(lose)) {
                loseAnswerTo = null
                lost = true
                return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
            for (r in answer.value.results) mutations.firstOrNull { it.mutationId == r.mutationId }?.let { handed += it to r }
            return answer
        }
    }

    /** One device of the account: a real item engine over [cache], on a wire of its own. [restart] keeps the cache. */
    private inner class Dev(val cache: VaultCache) {
        val wire = Wire(g.server)
        var engine: ItemEngine = start()
            private set

        private fun start() = ItemEngine(wire, g.r.keys, g.r.gate, cache, g.r.userId, g.r.crypto, { g.r.now })

        fun restart() {
            engine = start()
        }

        /** One sync, minutes after the last; its answer is not judged. */
        fun sync() {
            g.r.now += MINUTES_APART
            runBlocking { engine.sync() }
        }

        fun syncs(n: Int) = repeat(n) { sync() }

        /** The person deletes [itemId]; the answer is not judged. */
        fun remove(itemId: String) {
            runBlocking { engine.remove(itemId) }
        }

        /** The person saves [doc] as [itemId] in the shared vault; the answer is not judged. */
        fun save(itemId: String, doc: ItemDoc) {
            runBlocking { engine.save(itemId, doc, g.shared) }
        }

        fun shown(itemId: String): ItemDoc? = engine.open(itemId)?.doc

        fun password(itemId: String): String? = shown(itemId)?.login?.password

        fun lists(itemId: String): Boolean = engine.items().any { it.itemId == itemId }

        fun said(): List<String> = DeleteDuringSyncSeam.said(engine)

        /** The puts of [itemId] this device handed the server from index [from] of [Wire.tried] on. */
        fun putsOf(itemId: String, from: Int = 0): List<Mutation> = wire.tried.drop(from).filter { it.itemId == itemId && it.op == MutationOp.PUT }

        /** The puts of the item this device handed the server that were answered with a conflict. */
        fun clearsAnsweredConflict(): List<Mutation> = wire.handed.filter { (m, r) -> m.itemId == x && m.op == MutationOp.PUT && r.status == "conflict" }.map { it.first }
    }

    /** A second device of the account (an empty cache of its own, past its first pull of the whole list), on a wire of its own. */
    private fun second(): Dev = Dev(g.device().cache)

    // ==== the scene ====

    /** The item written by a co-writer at counter 2, then 5; [d] syncs after each, and holds version 5. */
    private fun heldAt5After2(d: Dev) {
        g.peerWrites(x, itemAt(2), 2)
        d.sync()
        g.peerWrites(x, itemAt(5), 5)
        d.sync()
        assertEquals(passwordAt(5), d.password(x), "rig: the device holds the item at counter 5")
    }

    /** The server writes its archived version 2 of the item back as the live row, with the conflict flag. */
    private fun olderVersionFlagged(): SyncItem = g.replay(x, 2, conflict = true)

    /** The server writes the item's live row back as the live row with the conflict flag, at a new rev, the live row archived first. */
    private fun reflag() {
        val live = g.server.itemRows.getValue(x)
        val blob = live.blob ?: throw AssertionError("rig: the item is live")
        val rev = ++g.server.rev
        g.server.versions.getOrPut(x) { ArrayList() }.add(0, ItemVersion(live.rev, blob, live.formatVersion, rev))
        g.server.itemRows[x] = live.copy(rev = rev, updatedAt = rev, conflict = true)
    }

    /**
     * [d] holds version 5 and pulls the older version flagged while the item's versions cannot be read: the copy of
     * version 5 lands, and the sync's own clear of the flag waits in [d]'s queue.
     */
    private fun clearWaits(d: Dev) {
        heldAt5After2(d)
        olderVersionFlagged()
        d.wire.versionsDown = true
        d.syncs(SETTLE)
        assertEquals(1, copies().count { it == passwordAt(5) }, "rig: the copy of version 5 is on the server: ${rowsLine()}")
        assertTrue(g.server.itemRows.getValue(x).conflict, "rig: the item is still flagged on the server: its clear waits")
        assertTrue(d.cache.pending().any { it.itemId == x && it.op == MutationOp.PUT }, "rig: the sync's own clear waits in the device's queue")
    }

    /** A co-writer wrote the item at counter 4 and [d] pulled it; then a co-writer's real edit (version 5) lands, not pulled. */
    private fun editedElsewhereAfter4(d: Dev) {
        g.peerWrites(x, itemAt(4), 4)
        d.sync()
        g.peerWrites(x, itemAt(5), 5)
    }

    /** [d]'s own edit of the item as it shows it. */
    private fun ownEdit(d: Dev): ItemDoc {
        val doc = d.shown(x) ?: throw AssertionError("rig: the device shows the item")
        return doc.copy(login = doc.login?.copy(password = OWN_EDIT))
    }

    // ==== what is read ====

    private fun passwordOfRow(row: SyncItem): String? = runCatching { g.openRow(row).login?.password }.getOrNull()

    private fun passwordOfPut(m: Mutation): String? = runCatching { g.openPut(m).login?.password }.getOrNull()

    /** The live rows of the vault other than the item, each as the password it opens to: its conflict copies. */
    private fun copies(): List<String?> = g.copiesOf(x).map { passwordOfRow(it) }

    private fun rowLine(row: SyncItem? = g.server.itemRows[x]): String = when {
        row == null -> "no row"
        row.deleted -> "a deletion at rev ${row.rev}"
        else -> "a live row at rev ${row.rev}${if (row.conflict) ", flagged" else ""}, ${passwordOfRow(row)}"
    }

    private fun rowsLine(): String = "the item: ${rowLine()}; copies: ${copies()}"

    /** Whether [m] is a put of the copy of version 5: another id than the item, in its vault, opening to version 5. */
    private fun isCopyPut(m: Mutation): Boolean = m.op == MutationOp.PUT && m.itemId != x && m.vaultId == g.shared && passwordOfPut(m) == passwordAt(5)

    private fun assertDeleted(d: Dev, why: String) {
        val row = g.server.itemRows[x]
        assertTrue(row != null && row.deleted, "the item stays deleted on the server ($why); the server holds ${rowLine(row)}")
        assertFalse(d.lists(x), "the item stays out of the device's list ($why)")
    }

    /** No put of the item reached the server from index [from] of every change it was sent on. */
    private fun assertNoPutOfTheItemSince(from: Int, why: String) {
        val late = g.server.pushes.flatten().drop(from).filter { it.itemId == x && it.op == MutationOp.PUT }
        assertTrue(late.isEmpty(), "no write of the sync lands on the item after the delete ($why); puts of the item the server was sent after it: ${late.size}, ${late.map { passwordOfPut(it) }}")
    }

    private fun assertNewerCopiedOnce(why: String) {
        assertEquals(1, copies().count { it == passwordAt(5) }, "exactly one copy holds the newer version ($why): ${rowsLine()}")
    }

    private fun sentSoFar(): Int = g.server.pushes.flatten().size

    // ==== rule 1 and 3: a delete while the sync writes on its own, on each road ====

    /**
     * PROVES: the pull road, a delete queued here. The device pulls the older version flagged while the item's versions
     * cannot be read: the copy of version 5 lands and the sync's own clear waits in the queue. The person deletes the item
     * offline (queued, not sent); the device comes back and syncs. The item stays deleted on the server and out of the
     * list, no put of the item reaches the server after the delete, exactly one copy holds version 5, and the only line
     * said is the older-won line, once.
     *
     * TODAY: green on this engine; it must stay green. The delete folds the waiting clear into itself (it takes the
     * clear's base, the flagged revision), so the clear never goes.
     */
    @Test
    fun pullRoad_aDeleteQueuedHere_whileTheSyncsOwnClearWaits_staysDeleted_andNoClearFollowsIt() {
        clearWaits(a)
        val from = sentSoFar()
        g.server.offline = true
        a.remove(x)
        g.server.offline = false
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "a delete queued here while the sync's own clear waited"
        assertDeleted(a, why)
        assertNoPutOfTheItemSince(from, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    /**
     * PROVES: the pull road, a delete taken here. As above, the person deletes the item online while the sync's own clear
     * waits (the versions still cannot be read); the delete is sent at once. The same end: deleted on the server and out
     * of the list, no put of the item after the delete, one copy of version 5, the older-won line once and nothing else.
     *
     * TODAY: green on this engine; it must stay green (the delete folds the waiting clear).
     */
    @Test
    fun pullRoad_aDeleteTakenHere_whileTheSyncsOwnClearWaits_staysDeleted_andNoClearFollowsIt() {
        clearWaits(a)
        val from = sentSoFar()
        a.remove(x)
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "a delete taken here while the sync's own clear waited"
        assertDeleted(a, why)
        assertNoPutOfTheItemSince(from, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    /**
     * PROVES: the pull road, a deletion made on another device and served here as a tombstone while the sync's own clear
     * waits in the queue. Once the device holds the item as deleted, the waiting clear never goes: the server's row stays
     * the deletion it was (no write lands on the item after it), the item stays out of the list, one copy of version 5,
     * and the only line is the older-won line, once.
     *
     * RED TODAY: the clear waiting in the queue is sent once the versions can be read again, over the deletion (the
     * flagged row it was planned over is gone here, so nothing holds it back). The server brings the item back with the
     * older version 2, and the device says it brought an item back. "No write of the sync lands on the item after the
     * delete" fails.
     */
    @Test
    fun pullRoad_aDeletionServedAsATombstone_whileTheSyncsOwnClearWaits_theClearNeverGoes() {
        clearWaits(a)
        val tomb = g.peerDeletes(x)
        a.sync()
        assertTrue(a.engine.envelopes().none { it.itemId == x && !it.deleted }, "rig: the device pulled the tombstone: it holds no live row of the item")
        val from = sentSoFar()
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "a tombstone pulled while the sync's own clear waited"
        assertNoPutOfTheItemSince(from, why)
        assertEquals(tomb.rev, g.server.itemRows[x]?.rev, "the server's row stays the deletion it was ($why): ${rowLine()}")
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    /**
     * PROVES: the pull road, a deletion made on another device in the window between the sync planning its clear and
     * sending it (held at the clear's read of the item's versions). The clear goes, and the server answers it with the
     * deletion (it brings the item back); the delete stands again: after the syncs the item is deleted on the server and
     * out of the list, one copy of version 5, the older-won line once, and nothing else is said.
     *
     * RED TODAY: the clear brings the item back live with the older version 2, and the device keeps it and says it
     * brought an item back. "The item stays deleted on the server" fails.
     */
    @Test
    fun pullRoad_aDeletionMadeElsewhere_betweenTheClearsPlanAndItsSend_theDeleteStands_silently() {
        heldAt5After2(a)
        olderVersionFlagged()
        var tomb: SyncItem? = null
        a.wire.holdItem = x
        a.wire.hold = { tomb = g.peerDeletes(x) }
        a.syncs(QUIET)

        val why = "a deletion made elsewhere while the sync sealed its clear"
        assertNotNull(tomb, "rig: the item was deleted elsewhere while the device sealed its clear")
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    /**
     * PROVES: the push-answer road. The device's own edit of version 4 reaches the server after a co-writer's version 5:
     * the server keeps the edit flagged and hands back version 5, which the device copies. A deletion is made on another
     * device in the window between the device planning the flag's clear and sending it. After the syncs the item stays
     * deleted, version 5 is copied once, and nothing is said.
     *
     * RED TODAY: the clear brings the item back live with the device's edit, and the device says it brought an item
     * back. "The item stays deleted on the server" fails.
     */
    @Test
    fun pushRoad_aDeletionMadeElsewhere_betweenTheClearsPlanAndItsSend_theDeleteStands_silently() {
        editedElsewhereAfter4(a)
        var tomb: SyncItem? = null
        a.wire.holdItem = x
        a.wire.hold = { tomb = g.peerDeletes(x) }
        a.save(x, ownEdit(a))
        a.syncs(QUIET)

        val why = "the push answer's flag, a deletion made elsewhere while the sync sealed its clear"
        assertNotNull(tomb, "rig: the item was deleted elsewhere while the device sealed its clear")
        assertDeleted(a, why)
        assertNewerCopiedOnce(why)
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    /**
     * PROVES: the push-answer road, a delete taken here while the flag's clear waits (the item's versions cannot be read).
     * The item stays deleted, no put of the item reaches the server after the delete, version 5 is copied once, and
     * nothing is said.
     *
     * TODAY: green on this engine; it must stay green (the delete folds the waiting clear).
     */
    @Test
    fun pushRoad_aDeleteTakenHere_whileTheClearWaits_staysDeleted_andNoClearFollowsIt() {
        editedElsewhereAfter4(a)
        // The clear is planned on an answered read of the item's history; every read of the versions after it (the
        // floor's) gets no answer, so the clear waits in the queue.
        a.wire.holdItem = x
        a.wire.hold = {}
        a.wire.downAfterHold = true
        a.save(x, ownEdit(a))
        a.syncs(SETTLE)
        assertTrue(a.cache.pending().any { it.itemId == x && it.op == MutationOp.PUT }, "rig: the flag's clear waits in the device's queue")
        val from = sentSoFar()
        a.remove(x)
        a.wire.versionsDown = false
        a.syncs(QUIET)

        val why = "a delete taken here while the push answer's clear waited"
        assertDeleted(a, why)
        assertNoPutOfTheItemSince(from, why)
        assertNewerCopiedOnce(why)
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    /**
     * PROVES: the held copy's road. The device holds version 5 and pulls the older version flagged; the copy's put is
     * applied and its answer lost, so the copy is still owed here. The person deletes the item. After the syncs the item
     * stays deleted, no put of the item reaches the server after the delete, the copy of version 5 is on the server once
     * (its job ends on its own answer), and the older-won line is said once, with nothing else.
     *
     * TODAY: green at this base: the copy's job ends on its own answer, and the lost answer is answered again from the
     * server's journal, so the line is said once. It must stay green.
     */
    @Test
    fun heldCopyRoad_aDeleteTakenHere_whileTheCopyIsStillOwed_staysDeleted_theCopyGoesOnce() {
        heldAt5After2(a)
        olderVersionFlagged()
        a.wire.loseAnswerTo = { isCopyPut(it) }
        repeat(SETTLE) { if (!a.wire.lost) a.sync() }
        assertTrue(a.wire.lost, "rig: the copy's put was applied and its answer lost")
        val from = sentSoFar()
        a.remove(x)
        a.syncs(QUIET)

        val why = "a delete taken here while the held copy was still owed"
        assertDeleted(a, why)
        assertNoPutOfTheItemSince(from, why)
        assertNewerCopiedOnce(why)
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else is said ($why)")
    }

    // ==== rule 2: a delete the server refuses ====

    /**
     * PROVES: a delete the server refuses because a real edit landed elsewhere first. The device holds version 4; a
     * co-writer's version 5 lands; offline, the device edits another item and deletes this one; it comes back and syncs.
     * The server answers the delete with a conflict and keeps the item. The device says so once, in the item's vault (a
     * notice of the kind the seam names), the item shows as it stands on the server (version 5), the other item's edit
     * still lands, and nothing else is said.
     *
     * RED TODAY: the refused delete is dropped without a word. "A delete the server refused is said once" fails: no
     * notice of that kind.
     */
    @Test
    fun aDeleteTheServerRefuses_becauseARealEditLandedFirst_isSaidOnce_andTheItemShowsTheEdit() {
        val y = g.r.id()
        g.peerWrites(x, itemAt(4), 4)
        g.peerWrites(y, itemAt(1, name = "Another login"), 1)
        a.sync()
        g.peerWrites(x, itemAt(5), 5)
        assertEquals(passwordAt(4), a.password(x), "rig: the device still holds version 4")
        g.server.offline = true
        val other = a.shown(y) ?: throw AssertionError("rig: the device shows the other item")
        a.save(y, other.copy(login = other.login?.copy(password = OTHER_EDIT)))
        a.remove(x)
        g.server.offline = false
        a.syncs(QUIET)

        val why = "a delete refused because a real edit landed first"
        assertFalse(g.server.itemRows.getValue(x).deleted, "rig: the server kept the item")
        val refused = DeleteDuringSyncSeam.refused(a.engine)
        assertEquals(1, refused.size, "a delete the server refused is said once ($why); the device said ${a.said()}")
        assertEquals(g.shared, refused.single().vaultId, "in the item's vault ($why)")
        assertTrue(refused.single().count == null || refused.single().count == 1, "about one delete ($why)")
        assertEquals(passwordAt(5), a.password(x), "the item shows as it stands on the server ($why)")
        assertEquals(OTHER_EDIT, passwordOfRow(g.server.itemRows.getValue(y)), "nothing else is dropped: the other item's edit lands ($why)")
        assertEquals(listOf(DeleteDuringSyncSeam.REFUSED_DELETE_KIND), a.said(), "nothing else is said ($why)")
    }

    /**
     * PROVES: a delete answered with a conflict where what beat it is only a clean-up: between the device's view of the
     * item (version 4) and its delete, another writer wrote the same document again, sealed at a new counter (as a flag's
     * clear writes it). The content equals what the device held, apart from the seal and the counter, so the delete is
     * sent again from the current revision and stands: the item ends deleted on the server and out of the list, with no
     * copy and nothing said.
     *
     * RED TODAY: the delete answered with a conflict is dropped, and the item comes back live at the next pull, with
     * nothing said. "The item stays deleted on the server" fails.
     */
    @Test
    fun aDeleteBeatenOnlyByACleanUp_isSentAgain_andStands_silently() {
        g.peerWrites(x, itemAt(4), 4)
        a.sync()
        g.peerWrites(x, itemAt(4), 5)
        a.remove(x)
        a.syncs(QUIET)

        val why = "a delete beaten only by the same document written again"
        assertDeleted(a, why)
        assertEquals(emptyList(), copies(), "no copy ($why)")
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    /**
     * PROVES: a delete never loses to this device's own earlier unsent edit of the same item. Offline, the device edits
     * the item and then deletes it; another item's change lands on the server meanwhile (one revision count for the whole
     * server); the device comes back and syncs. The item is deleted on the server, nothing is said, and nothing comes
     * back.
     *
     * TODAY: green on this engine; it must stay green (the delete folds the unsent edit and goes from its base).
     */
    @Test
    fun anOfflineEditThenADeleteOfTheSameItem_theDeleteStands_nothingSaid_nothingComesBack() {
        g.peerWrites(x, itemAt(4), 4)
        a.sync()
        g.server.offline = true
        a.save(x, ownEdit(a))
        a.remove(x)
        g.server.offline = false
        g.peerWrites(g.r.id(), itemAt(1, name = "Another login"), 1)
        a.syncs(QUIET)

        val why = "an offline edit, then a delete of the same item"
        assertDeleted(a, why)
        assertEquals(emptyList(), copies().filter { it != passwordAt(1) }, "nothing of the item comes back as a copy ($why)")
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    // ==== rule 4: two clears of one flag ====

    /**
     * Devices [a] (which holds version 5) and a second device that holds only version 2 both meet the older version
     * flagged. Device [a]'s pull makes the copy of version 5; while it seals its clear, the second device syncs whole: it
     * pulls the flag and the copy, and its own clear lands first. Then [a]'s clear goes from the same flagged revision and
     * is answered with a conflict, its displaced version being the other clear. [during] runs instead of the second
     * device's sync where given. Answers the second device.
     */
    private fun twoClears(during: (suspend (Dev) -> Unit)? = null, before: () -> Unit = {}): Dev {
        g.peerWrites(x, itemAt(2), 2)
        a.sync()
        val b = second()
        g.peerWrites(x, itemAt(5), 5)
        a.sync()
        assertEquals(passwordAt(5), a.password(x), "rig: the first device holds version 5")
        assertEquals(passwordAt(2), b.password(x), "rig: the second device holds version 2")
        olderVersionFlagged()
        a.wire.holdItem = x
        a.wire.hold = { if (during != null) during(b) else b.engine.sync() }
        before()
        // The clear is sealed once the copy's put has its answer: a sync or two, minutes apart.
        repeat(SETTLE) { if (a.wire.hold != null) a.sync() }
        assertTrue(a.wire.hold == null, "rig: the first device sealed its clear")
        return b
    }

    private fun bothSync(b: Dev, rounds: Int) = repeat(rounds) {
        a.sync()
        b.sync()
    }

    /**
     * PROVES: two clears of one flag, the other device's first. The first device's clear is answered with a conflict;
     * the version it displaced is the other clear, the same document apart from the seal and the counter. So no copy of
     * the older text is made anywhere: after both devices sync, the vault's copies are exactly [version 5], the item ends
     * unflagged, the first device clears at most once more, it says the older-won line once and nothing else, and the
     * other device says nothing.
     *
     * RED TODAY: the conflict answer to the second clear makes a copy of the displaced version, which is the older text
     * the other device's clear carried. "The vault's copies are exactly [version 5]" fails: [version 5, version 2].
     */
    @Test
    fun twoClears_theOtherLandsFirst_noCopyOfTheOlderText_theNewerCopiedOnce_andItEnds() {
        val b = twoClears()
        assertTrue(b.wire.handed.any { (m, r) -> m.itemId == x && m.op == MutationOp.PUT && r.status == "applied" }, "rig: the other device's clear landed first")
        val conflicted = a.clearsAnsweredConflict()
        assertEquals(1, conflicted.size, "rig: the first device's clear was answered with a conflict")
        val afterConflict = a.wire.tried.indexOf(conflicted.single()) + 1
        bothSync(b, QUIET)

        val why = "two clears of one flag, the other device's first"
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies are exactly [the newer version] ($why): ${rowsLine()}")
        assertFalse(g.server.itemRows.getValue(x).conflict, "the item ends unflagged ($why)")
        assertTrue(a.putsOf(x, afterConflict).size <= 1, "the device whose clear lost clears at most once more ($why): ${a.putsOf(x, afterConflict).size}")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the first device says the older-won line once, and nothing else ($why)")
        assertEquals(emptyList(), b.said(), "the other device says nothing ($why)")
    }

    /**
     * PROVES, the control: in the same window a third writer puts a real edit (version 7) instead of a clear. The first
     * device's clear displaces that edit, a real newer content: it is kept once, as a copy, beside the copy of version 5,
     * with no copy of the older text; the item ends unflagged; the older-won line is said once and nothing else.
     *
     * TODAY: green; it must stay green (an ordinary conflict, its copy owed).
     */
    @Test
    fun twoClears_control_aRealEditDisplacedInstead_isCopiedOnce() {
        heldAt5After2(a)
        olderVersionFlagged()
        a.wire.holdItem = x
        a.wire.hold = { g.peerWrites(x, itemAt(7), 7) }
        a.syncs(QUIET)

        val why = "a real edit displaced by the device's clear"
        assertEquals(1, copies().count { it == passwordAt(7) }, "the displaced edit is kept once, as a copy ($why): ${rowsLine()}")
        assertNewerCopiedOnce(why)
        assertEquals(0, copies().count { it == passwordAt(2) }, "no copy of the older text ($why): ${rowsLine()}")
        assertFalse(g.server.itemRows.getValue(x).conflict, "the item ends unflagged ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else ($why)")
    }

    /**
     * PROVES: the loser never returns. As in the race above, but the first device's clear is applied and its answer lost,
     * and that device never syncs again: the item stays flagged, its document the other device's own clear (the newest
     * version in its history), apart from the seal and the counter. The other device alone ends the mark: on its first
     * sync after it, it sends nothing (no copy, no clear); on its second it clears the flag; no copy is made, and it says
     * nothing. The vault's copies stay exactly [version 5].
     *
     * RED TODAY: on its first sync the other device makes a copy of the flagged older text and clears at once. "On its
     * first sync that meets the flag, the other device sends nothing" fails.
     */
    @Test
    fun twoClears_theLoserNeverReturns_theOtherEndsTheMarkOnItsSecondSync_noCopy_noLine() {
        val b = twoClears(before = { a.wire.loseAnswerTo = { it.itemId == x && it.op == MutationOp.PUT } })
        assertTrue(a.wire.lost, "rig: the first device's clear was applied and its answer lost")
        assertTrue(g.server.itemRows.getValue(x).conflict, "rig: the second clear left the item flagged")
        val t = b.wire.tried.size
        b.sync()
        val first = b.wire.tried.drop(t)

        val why = "the device whose clear lost never returns"
        assertEquals(emptyList(), first.map { if (it.itemId == x) "a clear" else "a copy, ${passwordOfPut(it)}" }, "on its first sync that meets the flag, the other device sends nothing ($why)")
        b.sync()
        assertFalse(g.server.itemRows.getValue(x).conflict, "the other device ends the mark on its second sync ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies stay exactly [the newer version] ($why): ${rowsLine()}")
        assertEquals(emptyList(), b.said(), "the other device says nothing ($why)")
    }

    /**
     * PROVES: two clears collide again. The race above plays twice: while the first device seals its clear again after
     * the conflict, the other device syncs twice (so it meets the flagged revision a second time and clears it first).
     * The first device's second clear is answered with a conflict too, displacing that other clear: it clears once more
     * and it ends. Each device sends at most one clear of the item per sync, no copy of the older text is made, the item
     * ends unflagged, the first device says the older-won line once, and the other device says nothing.
     *
     * RED TODAY: each conflict answer makes a copy of the older text. "The vault's copies are exactly [version 5]" fails.
     */
    @Test
    fun twoClears_collideAgain_theOneAnsweredConflictClearsOnceMore_andItEnds() {
        var otherAfterRace = 0
        val b = twoClears(during = { other ->
            other.engine.sync()
            otherAfterRace = other.wire.tried.size
            // The first device's next seal of its clear: the other device syncs twice meanwhile, meeting the flag again.
            a.wire.holdItem = x
            a.wire.hold = {
                g.r.now += MINUTES_APART
                other.engine.sync()
                g.r.now += MINUTES_APART
                other.engine.sync()
            }
        })
        val first = assertNotNull(a.clearsAnsweredConflict().firstOrNull(), "rig: the first device's clear was answered with a conflict")
        bothSync(b, QUIET)

        val why = "two clears that collide again"
        val conflicts = a.clearsAnsweredConflict().size
        val clearsAfter = a.putsOf(x, a.wire.tried.indexOf(first) + 1).size
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies are exactly [the newer version] ($why): ${rowsLine()}")
        assertFalse(g.server.itemRows.getValue(x).conflict, "the item ends unflagged ($why)")
        assertTrue(clearsAfter <= conflicts, "the device whose clear lost clears once more after each conflict, and no more ($why): $clearsAfter clears after $conflicts conflicts")
        assertTrue(b.putsOf(x, otherAfterRace).size <= 1, "the other device sends at most one more clear ($why): ${b.putsOf(x, otherAfterRace).size}")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the first device says the older-won line once, and nothing else ($why)")
        assertEquals(emptyList(), b.said(), "the other device says nothing ($why)")
    }

    /**
     * PROVES: the bound. A server flags the item again after every put of it that lands (it writes the put back as the
     * live row with the flag, so the flagged document is always the newest version in its history). Over six syncs the
     * device sends at most one clear of the item per sync, never makes a copy, and says nothing.
     *
     * RED TODAY: every new flagged revision gets a copy of its own text before its clear. "Never a copy" fails.
     */
    @Test
    fun aServerThatFlagsTheItemAgainAtEveryRound_costsAtMostOneClearPerSync_neverACopyOrALine() {
        g.peerWrites(x, itemAt(4), 4)
        a.sync()
        reflag()
        a.wire.afterPush = { ms, rs ->
            for (m in ms) {
                val landed = rs.any { it.mutationId == m.mutationId && (it.status == "applied" || it.status == "conflict") }
                if (landed && m.itemId == x && m.op == MutationOp.PUT) reflag()
            }
        }
        val perSync = ArrayList<Int>()
        repeat(ROUNDS) {
            val t = a.wire.tried.size
            a.sync()
            perSync += a.putsOf(x, t).size
        }

        val why = "a server that flags the item again at every round"
        assertTrue(perSync.all { it <= 1 }, "at most one clear of the item per sync ($why): $perSync")
        assertEquals(emptyList(), copies(), "never a copy ($why): ${rowsLine()}")
        assertEquals(emptyList(), a.said(), "never a line ($why)")
    }

    /**
     * PROVES: the record survives a restart, and nothing of the clear's content is kept at rest. In the race above the
     * first device's clear is answered with a conflict that leaves the displaced version out, and the item's history
     * cannot be read then; the device restarts over its durable cache before it can compare. After the restart it still
     * clears again with no copy and no line: the copies are exactly [version 5] and the item ends unflagged. Its stores at
     * rest (client records, queue, envelopes) hold neither the clear's plaintext nor its password, nor a SHA-256 of that
     * plaintext (hex or base64).
     *
     * TODAY: green on this engine; it must stay green. (After the restart the device still holds the copy's source, so it
     * only clears; nothing of the clear is kept in plaintext or hashed.)
     */
    @Test
    fun twoClears_theLoserRestartsBeforeItCompares_stillClearsAgain_noCopy_andKeepsNoPlaintextOrHashOfTheClear() {
        val b = twoClears(
            during = { other ->
                other.engine.sync()
                g.server.omitServerItems = true
            },
            before = { a.wire.downAfterHold = true },
        )
        g.server.omitServerItems = false
        val clear = assertNotNull(a.clearsAnsweredConflict().singleOrNull(), "rig: the first device's clear was answered with a conflict")
        // What the device said before the restart: an engine's notices live in its memory.
        val saidBefore = a.said()
        a.restart()
        a.wire.versionsDown = false
        bothSync(b, QUIET)

        val why = "the device whose clear lost restarted before it compared"
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies are exactly [the newer version] ($why): ${rowsLine()}")
        assertFalse(g.server.itemRows.getValue(x).conflict, "the item ends unflagged ($why)")
        assertEquals(listOf(OLDER_WON_LINE), saidBefore + a.said(), "over both runs, the first device says the older-won line once, and nothing else ($why)")

        val up = clear.item ?: throw AssertionError("rig: a clear carries a document")
        val plain = Envelope.openB64(g.r.crypto, g.r.sharedKey, up.blob, Ad.item(g.shared, x, up.formatVersion))
        val digest = g.r.crypto.sha256(plain)
        val forbidden = listOf(
            "the clear's plaintext" to plain.decodeToString(),
            "the clear's password" to passwordAt(2),
            "a SHA-256 of the clear's plaintext, hex" to Bytes.toHexLower(digest),
            "a SHA-256 of the clear's plaintext, base64" to Bytes.toB64(digest).trimEnd('='),
            "a SHA-256 of the clear's plaintext, base64url" to Bytes.toB64(digest).trimEnd('=').replace('+', '-').replace('/', '_'),
        )
        val atRest = a.cache.clientStates("").flatMap { listOf(it.first, it.second) } +
            a.cache.pending().mapNotNull { it.item?.blob } + a.cache.envelopes().mapNotNull { it.blob }
        for ((what, s) in forbidden) {
            assertTrue(atRest.none { it.contains(s, ignoreCase = true) }, "$what is not kept at rest ($why)")
        }
    }

    // ==== controls ====

    /**
     * PROVES, a control: a delete with no race is taken, the item is deleted on the server and out of the list, and
     * nothing is said.
     *
     * TODAY: green; it must stay green.
     */
    @Test
    fun control_aDeleteWithNoRace_isDeleted_andNothingIsSaid() {
        g.peerWrites(x, itemAt(4), 4)
        a.sync()
        a.remove(x)
        a.syncs(2)
        assertDeleted(a, "a delete with no race")
        assertEquals(emptyList(), a.said(), "nothing is said (a delete with no race)")
    }

    /**
     * PROVES, a control: one device meets the older version flagged and clears the flag alone, as today: the copy of
     * version 5 lands once, the device sends one clear of the item, the item ends unflagged, and the older-won line is
     * said once, with nothing else.
     *
     * TODAY: green; it must stay green.
     */
    @Test
    fun control_aFlagClearedAlone_goesOnce_theNewerCopiedOnce_andTheLineSaidOnce() {
        heldAt5After2(a)
        olderVersionFlagged()
        val t = a.wire.tried.size
        a.syncs(QUIET)

        val why = "one device clearing the flag alone"
        assertEquals(1, a.putsOf(x, t).size, "one clear of the item ($why)")
        assertFalse(g.server.itemRows.getValue(x).conflict, "the item ends unflagged ($why)")
        assertEquals(listOf(passwordAt(5)), copies(), "the vault's copies are exactly [the newer version] ($why)")
        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once, and nothing else ($why)")
    }

    /**
     * PROVES, a control: an ordinary conflict copy still goes as today. The device's own edit of version 4 reaches the
     * server after a co-writer's version 5: the item holds the edit, unflagged at the end, version 5 is kept once as a
     * copy, and nothing is said.
     *
     * TODAY: green; it must stay green.
     */
    @Test
    fun control_anOrdinaryConflictCopy_ofThisDevicesEditAtAStaleBase_goesAsToday() {
        editedElsewhereAfter4(a)
        a.save(x, ownEdit(a))
        a.syncs(QUIET)

        val why = "an ordinary conflict"
        assertEquals(listOf(passwordAt(5)), copies(), "the displaced version is kept once, as a copy ($why)")
        val row = g.server.itemRows.getValue(x)
        assertFalse(row.conflict, "the item ends unflagged ($why)")
        assertEquals(OWN_EDIT, passwordOfRow(row), "the item holds the device's edit ($why)")
        assertEquals(emptyList(), a.said(), "nothing is said ($why)")
    }

    private companion object {
        /** The line that the older version won, as [DeleteDuringSyncSeam.said] writes it. */
        const val OLDER_WON_LINE = ItemCounterSeam.KIND + "/" + ItemCounterSeam.OLDER_WON

        /** The password of the device's own edit. */
        const val OWN_EDIT = "the password this device wrote"

        /** The password of the device's edit of another item. */
        const val OTHER_EDIT = "the other item's new password"

        /** Syncs that set a scene up: enough for a copy and its pull, with room. */
        const val SETTLE = 3

        /** Syncs after the event: enough for a copy, a put sent again, a clear and the pull of each, with room. */
        const val QUIET = 4

        /** Syncs of the bound's server. */
        const val ROUNDS = 6

        /** The time between two syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L
    }
}
