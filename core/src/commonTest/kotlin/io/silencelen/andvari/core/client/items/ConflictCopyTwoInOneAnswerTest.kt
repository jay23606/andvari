package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.AttachmentMeta
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushResponse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two items, A and B, each edited on this device while another device saved over them, and ONE push answer that says
 * conflict for both. The answer leaves the displaced values out, so they come from each item's history. The send of A's
 * conflict copy gets no answer: the transport drops it before the server sees it. Each copy must still carry the value
 * its own item's put displaced (the other device's save of that item), never the value that won (this device's edit) and
 * never the other item's value, also where the account locks between A's send and B's.
 */
class ConflictCopyTwoInOneAnswerTest {
    /** One of the two items: its value before, the other device's save (displaced by this device's put) and this device's edit. */
    private class Side(val itemId: String, letter: String) {
        val base = ItemDoc(type = "login", name = "Item $letter", login = LoginData("$letter-user", "$letter-pw0"))
        val displaced = base.copy(login = LoginData("$letter-peer", "$letter-pw1"), notes = "$letter changed on the other device")
        val mine = base.copy(login = LoginData("$letter-user", "$letter-pw2"), notes = "$letter changed here")

        /** The item's revision once this device's put landed over the other device's save, marked. */
        var markedRev = -1L
    }

    /**
     * The transport the engine talks to: the rig's server, with one push dropped (no answer, never passed on) when
     * [dropIf] picks it. Records every push and upload that reached it, dropped ones included.
     */
    private class DropsOneSend(val inner: BoundFilesServer) : ItemTransport by inner {
        var dropIf: ((List<Mutation>) -> Boolean)? = null

        /** Runs right after the dropped send, before the engine sees that it got no answer. */
        var afterDrop: (() -> Unit)? = null

        /** Runs on each answered push, with the rows it carried. */
        var onAnswer: ((List<Mutation>, WireResult<PushResponse>) -> Unit)? = null

        var dropped = 0
        val pushes = ArrayList<List<Mutation>>()
        var uploads = 0

        val sends: Int get() = pushes.size + uploads

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            pushes += mutations
            val drop = dropIf
            if (drop != null && drop(mutations)) {
                dropIf = null
                dropped++
                afterDrop?.invoke()
                return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
            val answer = inner.push(mutations)
            onAnswer?.invoke(mutations, answer)
            return answer
        }

        override suspend fun uploadAttachment(attachmentId: String, itemId: String, vaultId: String, body: ByteArray): WireResult<AttachmentMeta> {
            uploads++
            return inner.uploadAttachment(attachmentId, itemId, vaultId, body)
        }
    }

    private class Scene(val rig: ConflictFilesRig, val net: DropsOneSend, val engine: ItemEngine, val a: Side, val b: Side) {
        var bothConflictInOneAnswer = 0

        fun copyId(side: Side): String = ConflictCopy.id(rig.r.crypto, side.itemId, side.markedRev)

        fun putsOf(itemId: String): Int = net.pushes.count { batch -> batch.any { it.op == MutationOp.PUT && it.itemId == itemId } }
    }

    /**
     * This device holds A and B, edits both while offline (both puts wait), the other device saves over both, and the
     * server answers the next push with conflict for both rows at once, the displaced values left out of the answer.
     */
    private fun scene(): Scene {
        val rig = ConflictFilesRig()
        val net = DropsOneSend(rig.server)
        val engine = ItemEngine(net, rig.r.keys, rig.r.gate, rig.r.cache, rig.r.userId, rig.r.crypto, { rig.r.now })
        val s = Scene(rig, net, engine, Side(rig.r.id(), "A"), Side(rig.r.id(), "B"))
        rig.peerWrites(s.a.itemId, s.a.base)
        rig.peerWrites(s.b.itemId, s.b.base)
        runBlocking { engine.sync().ok() }
        assertNotNull(engine.item(s.a.itemId), "rig: this device holds A before the edits")
        assertNotNull(engine.item(s.b.itemId), "rig: this device holds B before the edits")

        rig.server.offline = true
        runBlocking { engine.save(s.a.itemId, s.a.mine, rig.shared) }
        runBlocking { engine.save(s.b.itemId, s.b.mine, rig.shared) }
        assertEquals(setOf(s.a.itemId, s.b.itemId), engine.pendingSyncItemIds(), "rig: both edits wait to be sent")
        rig.peerWrites(s.a.itemId, s.a.displaced)
        rig.peerWrites(s.b.itemId, s.b.displaced)

        rig.r.server.omitServerItems = true
        net.onAnswer = { rows, answer ->
            val ownPuts = rows.filter { it.op == MutationOp.PUT && (it.itemId == s.a.itemId || it.itemId == s.b.itemId) }
            val results = (answer as? WireResult.Ok)?.value?.results.orEmpty().associateBy { it.mutationId }
            if (ownPuts.size == 2 && ownPuts.all { results[it.mutationId]?.status == MutationStatus.CONFLICT }) {
                s.bothConflictInOneAnswer++
                s.a.markedRev = rig.r.server.itemRows.getValue(s.a.itemId).rev
                s.b.markedRev = rig.r.server.itemRows.getValue(s.b.itemId).rev
            }
        }
        // The first send of A's conflict copy gets no answer.
        net.dropIf = { rows -> s.a.markedRev > 0 && rows.any { it.op == MutationOp.PUT && it.itemId == s.copyId(s.a) } }
        rig.server.offline = false
        return s
    }

    private fun settle(s: Scene, times: Int) = repeat(times) { runBlocking { s.engine.sync() } }

    /**
     * The sync that sends both edits: one answer says conflict for both, and A's copy send is dropped. Where a lock lands
     * in it, the sync ends with the lock (the vault closed), which is not what is judged here.
     */
    private fun firstSync(s: Scene, lockLands: Boolean = false) {
        if (lockLands) runCatching { runBlocking { s.engine.sync() } } else settle(s, 1)
        assertEquals(1, s.bothConflictInOneAnswer, "rig: one push answer says conflict for both A and B")
        assertEquals(1, s.net.dropped, "rig: the send of A's conflict copy got no answer")
        assertFalse(s.copyId(s.a) in s.rig.r.server.itemRows, "rig: the dropped send of A's copy never reached the server")
    }

    /** [side]'s one conflict copy holds [side]'s own displaced value: not the winner's, not [other]'s. */
    private fun assertOwnDisplaced(s: Scene, side: Side, other: Side, label: String, otherLabel: String, why: String) {
        val row = assertNotNull(s.rig.r.server.itemRows[s.copyId(side)], "$label's conflict copy is on the server under the id derived from $label and its marked revision ($why)")
        assertFalse(row.deleted, "$label's conflict copy is live ($why)")
        val copy = s.rig.open(row)
        assertTrue(copy.name.startsWith("${side.base.name} (conflict "), "$label's copy is named as $label's conflict copy: ${copy.name} ($why)")
        assertEquals(side.displaced.login, copy.login, "$label's copy carries the login $label's put displaced, the other device's save of $label ($why)")
        assertEquals(side.displaced.notes, copy.notes, "$label's copy carries the notes $label's put displaced ($why)")
        assertNotEquals(side.mine.login, copy.login, "$label's copy is not the winner's value, this device's edit of $label ($why)")
        assertNotEquals(other.displaced.login, copy.login, "$label's copy is not $otherLabel's displaced value ($why)")
        assertNotEquals(other.mine.login, copy.login, "$label's copy is not $otherLabel's winning value ($why)")
    }

    /** Each item keeps this device's edit, and the vault holds exactly the two copies besides the two items. */
    private fun assertEndState(s: Scene, why: String) {
        assertEquals(s.a.mine.login, s.rig.open(s.rig.r.server.itemRows.getValue(s.a.itemId)).login, "A keeps this device's edit, the value that won ($why)")
        assertEquals(s.b.mine.login, s.rig.open(s.rig.r.server.itemRows.getValue(s.b.itemId)).login, "B keeps this device's edit, the value that won ($why)")
        val others = s.rig.liveRows().map { it.itemId }.filter { it != s.a.itemId && it != s.b.itemId }.toSet()
        assertEquals(setOf(s.copyId(s.a), s.copyId(s.b)), others, "exactly one copy of A and one of B, nothing else ($why)")
    }

    /**
     * PROVES: one push answer says conflict for A and B; the send of A's copy gets no answer. After the next pull, B's
     * copy carries B's own displaced value; A's copy, once sent again, carries A's own displaced value.
     */
    @Test
    fun aDroppedSendOfOneCopy_leavesEachCopyWithItsOwnDisplacedValue() {
        val s = scene()
        firstSync(s)
        settle(s, 1)
        assertOwnDisplaced(s, s.b, s.a, "B", "A", "after the next pull")
        settle(s, 2)
        assertTrue(s.putsOf(s.copyId(s.a)) >= 2, "A's copy was sent again after its first send got no answer: ${s.putsOf(s.copyId(s.a))} sends")
        assertOwnDisplaced(s, s.a, s.b, "A", "B", "A's copy sent again")
        assertEndState(s, "a dropped send of A's copy")
    }

    /**
     * PROVES: as above, with the account locking in the copy loop right after A's send and before B's: nothing is sent
     * while locked, and after unlock and the next pull both copies carry their own displaced values.
     */
    @Test
    fun aLockBetweenTheTwoCopySends_sendsNothingWhileLocked_andEachCopyKeepsItsOwnDisplacedValue() {
        val s = scene()
        var sendsAtLock = -1
        var bSentBeforeLock = true
        s.net.afterDrop = {
            bSentBeforeLock = s.putsOf(s.copyId(s.b)) > 0
            s.rig.r.keys.locked = true
            sendsAtLock = s.net.sends
        }
        firstSync(s, lockLands = true)
        assertFalse(bSentBeforeLock, "rig: the lock lands after A's copy send and before any send of B's copy")
        assertTrue(s.rig.r.keys.locked, "rig: the account is locked")
        assertEquals(sendsAtLock, s.net.sends, "nothing was sent while locked, in the sync the lock landed in")
        // Syncs while locked: their results are not judged, only that they send nothing.
        repeat(2) { runCatching { runBlocking { s.engine.sync() } } }
        assertEquals(sendsAtLock, s.net.sends, "nothing was sent while locked, over two more syncs")

        s.rig.r.keys.locked = false
        settle(s, 1)
        assertOwnDisplaced(s, s.b, s.a, "B", "A", "after unlock and the next pull")
        settle(s, 2)
        assertOwnDisplaced(s, s.a, s.b, "A", "B", "after unlock, A's copy sent again")
        assertEndState(s, "a lock between A's copy send and B's")
    }
}
