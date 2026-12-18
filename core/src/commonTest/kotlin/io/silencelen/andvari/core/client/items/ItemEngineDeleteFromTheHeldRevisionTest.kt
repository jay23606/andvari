package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.model.wire.MutationOp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A delete that folds the item's waiting puts goes from the revision this device holds at the delete (what the person
 * sees), never from an older folded put's base, on the item engine. The device's edit waits in its queue (its push was
 * answered with no result for it) while a pull brings a newer revision of the item from elsewhere; the person then
 * deletes the item. The delete folds the waiting edit and goes from the revision held: the server takes it.
 *
 * The server is the rig's ([ItemCounterRig]): it grades a delete at a stale base as the real server does (refused with
 * the live row), and answers the pushes into the shared vault with no result while [FakeItemServer.emptyResultsVaults]
 * holds it.
 */
class ItemEngineDeleteFromTheHeldRevisionTest {
    private val g = ItemCounterRig()

    @Test
    fun aWaitingPutOlderThanTheHeldRevision_foldedIntoADelete_leavesTheDeleteTaken() {
        val x = g.r.id()
        g.peerWrites(x, itemAt(4), 4)
        g.a.syncOk()
        // The push of the device's edit gets no result for it: the edit waits in the queue.
        g.server.emptyResultsVaults += g.shared
        g.a.edit(x) { it.copy(login = it.login?.copy(password = WAITING_EDIT)) }
        // A newer revision lands elsewhere; the device's next pull brings it while the edit still waits.
        g.peerWrites(x, itemAt(5), 5)
        g.a.sync()
        val waiting = g.a.cache.pending().filter { it.itemId == x }
        val held = g.a.envelope(x) ?: throw AssertionError("rig: the device holds the item")
        assertTrue(waiting.size == 1 && waiting.single().op == MutationOp.PUT, "rig: the edit waits in the queue: ${waiting.map { it.op }}")
        assertTrue(!held.deleted && waiting.single().baseItemRev < held.rev, "rig: the waiting edit is older than the revision held: base ${waiting.single().baseItemRev}, held ${held.rev}")
        g.server.emptyResultsVaults -= g.shared
        val from = g.server.pushes.flatten().size
        g.a.remove(x)
        repeat(2) { g.a.sync() }

        val row = g.server.itemRows.getValue(x)
        assertTrue(row.deleted, "the delete is taken: the item is deleted on the server (a live row at rev ${row.rev})")
        val after = g.server.pushes.flatten().drop(from).filter { it.itemId == x }
        assertEquals(listOf(MutationOp.DELETE), after.map { it.op }, "the edit folds into the delete: only the delete is sent")
        assertEquals(held.rev, after.single().baseItemRev, "the delete goes from the revision held at the delete")
        assertFalse(g.a.engine.items().any { it.itemId == x }, "the item stays out of the device's list")
        assertEquals(emptyList(), g.a.engine.notices().map { it.kind }, "nothing is said")
    }

    private companion object {
        /** The password of the device's waiting edit. */
        const val WAITING_EDIT = "the password of the waiting edit"
    }
}
