package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The item engine's copy of the newer version it held, when the server serves an older version of the item with the
 * conflict flag and nothing is under the copy's id then: the job is made for that id, and its put goes at base 0. A row
 * of another document comes under that id after the job was made, before its put reaches the server (another device's
 * write, a person's edit of a copy). The put goes over that row and is answered conflict. That answer is settled as any
 * copy put's conflict answer is: the row the put displaced is compared with the copy as put, and a row that differs is
 * kept once as an item of its own, under the id the copy and the put's revision give, never copied again.
 *
 * The scene plays a server that keeps old versions ([ItemCounterRig]), with the device's way to it ([Wire]) writing the
 * other row under the copy's id just before the first push that carries the copy's put. Every assertion reads the
 * server's rows, the server's log of pushes, the device's notices or what the device shows.
 */
class ItemHeldCopyPutOverAnotherRowTest {
    /** The version the device holds when the server lies: a co-writer's document at counter 5. */
    private val held = itemAt(5)

    /** The row that comes under the copy's id after the job was made: another document. */
    private val other = ItemDoc(type = "login", name = "Router (edited elsewhere)", login = LoginData(username = "admin", password = "a person's edit under the copy's id"))

    /** Whether [doc] is the held version's document, its name (a copy is renamed) and the stamps a seal adds aside. */
    private fun isHeld(doc: ItemDoc?): Boolean = doc != null && doc.copy(name = held.name, extras = held.extras) == held

    /** Whether [doc] is the other row's document, the stamps a seal adds aside. */
    private fun isOther(doc: ItemDoc?): Boolean = doc != null && doc.copy(extras = other.extras) == other

    /** The device's way to the rig's server: [beforePush] sees every push before the server does. */
    private class Wire(private val server: FakeItemServer) : ItemTransport by server {
        var beforePush: ((List<Mutation>) -> Unit)? = null

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            beforePush?.invoke(mutations)
            return server.push(mutations)
        }
    }

    private inner class Scene {
        val g = ItemCounterRig()
        val wire = Wire(g.server)
        val engine = ItemEngine(wire, g.r.keys, g.r.gate, g.a.cache, g.r.userId, g.r.crypto, { g.r.now })
        val x: String = g.r.id()

        fun sync() = runBlocking { engine.sync() }

        fun opened(row: SyncItem?): ItemDoc? = row?.takeIf { !it.deleted }?.let { runCatching { g.openRow(it) }.getOrNull() }

        fun rowsLine(): String = g.liveRows().joinToString { r ->
            (if (r.itemId == x) "the item" else "row ${r.itemId.take(8)}") + " = " + (opened(r)?.login?.password ?: "does not open")
        }

        fun putsAfter(before: Int): List<Mutation> = g.server.pushes.flatten().drop(before).filter { it.op == MutationOp.PUT }
    }

    /**
     * PROVES: the held version's copy, its job made with nothing under its id, whose put at base 0 goes over a row of
     * another document that came under that id after the job was made: the put's conflict answer keeps that row once, as
     * an item of its own under the id the copy and the put's revision give, on the server and on this device. Version 5
     * is the copy, on one row only; the older version's win is said once; the item's flag is cleared; every job ends, and
     * once quiet a further sync tries to send no put.
     *
     * RED BEFORE: a held-newer copy's conflict answer counted as its landing, with nothing compared: the other row is gone
     * from every live row, kept only in the copy's history. "The row the copy's put displaced is kept once" fails.
     *
     * GREEN WITH: the held-newer copy's conflict answer settled as every copy put's conflict answer is.
     */
    @Test
    fun aRowOfAnotherDocumentUnderTheCopysIdAfterTheJobWasMade_isKeptOnce_andVersion5IsTheCopy() {
        val s = Scene()
        s.g.peerWrites(s.x, itemAt(2), 2)
        s.sync().ok()
        s.g.peerWrites(s.x, held, 5)
        s.sync().ok()
        assertEquals(passwordAt(5), s.engine.open(s.x)?.doc?.login?.password, "rig: the device holds the item at counter 5")
        val flagged = s.g.replay(s.x, 2, conflict = true)
        val copyId = ConflictCopy.id(s.g.r.crypto, s.x, flagged.rev)
        assertTrue(copyId !in s.g.server.itemRows, "rig: nothing is under the copy's id when the job is made")
        var planted: SyncItem? = null
        s.wire.beforePush = { ms ->
            if (planted == null && ms.any { it.op == MutationOp.PUT && it.itemId == copyId }) planted = s.g.peerWrites(copyId, other, null)
        }
        val before = s.g.server.pushes.flatten().size
        repeat(SYNCS) {
            s.g.r.now += MINUTES_APART
            s.sync()
        }

        val row = assertNotNull(planted, "rig: a row of another document came under the copy's id after the job was made, before its put")
        assertTrue(
            s.putsAfter(before).any { it.itemId == copyId && it.baseItemRev == 0L },
            "rig: the copy's put went under the copy's id at base 0, over that row",
        )
        val copyRow = s.g.server.itemRows[copyId]
        val putRev = (s.g.server.versions[copyId].orEmpty().map { it.rev } + listOfNotNull(copyRow?.rev)).filter { it > row.rev }.minOrNull()
        assertTrue(isHeld(s.opened(copyRow)), "the copy's id holds version 5: ${s.rowsLine()}")
        val kept = s.g.liveRows().filter { isOther(s.opened(it)) }
        assertEquals(1, kept.size, "the row the copy's put displaced is kept once, as an item of its own: ${s.rowsLine()}")
        val keepId = ConflictCopy.id(s.g.r.crypto, copyId, assertNotNull(putRev, "rig: the copy's put is stored under its id"))
        assertEquals(keepId, kept.single().itemId, "kept under the id the copy and the revision of its put give")
        assertEquals(other.login?.password, s.engine.open(keepId)?.doc?.login?.password, "this device shows the kept row")
        assertEquals(1, s.g.liveRows().count { isHeld(s.opened(it)) }, "exactly one live row carries version 5: ${s.rowsLine()}")
        assertEquals(1, ItemCounterSeam.told(s.engine).count { it.reason == OLDER_WON }, "the older version's win is said once")
        assertTrue(s.g.server.itemRows.getValue(s.x).conflict.not(), "the item's flag is cleared")
        assertTrue(s.g.r.cache.clientStates(ItemStore.CC_JOB_PREFIX).isEmpty(), "every copy job ended")
        val quiet = s.g.server.pushes.flatten().size
        s.g.r.now += MINUTES_APART
        s.sync()
        assertEquals(0, s.putsAfter(quiet).size, "once quiet, one further sync tries to send no put: ${s.putsAfter(quiet).map { it.itemId.take(8) }}")
    }

    private companion object {
        /** The syncs after the lie: enough for the copy, the keep, the flag clear and the pull of each, with room. */
        const val SYNCS = 5

        /** The time between two of those syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L
    }
}
