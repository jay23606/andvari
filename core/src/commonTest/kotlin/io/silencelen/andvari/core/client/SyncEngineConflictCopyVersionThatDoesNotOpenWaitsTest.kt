package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.SyncCopyServer.Companion.OTHER_DEVICE
import io.silencelen.andvari.core.client.SyncCopyServer.Companion.THIS_DEVICE
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.ItemVersion
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.PushRequest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The road of [SyncEngine] for a row the server marked as a conflict and that this device holds no push answer for
 * (spec 03 section 5), where the version the mark displaced, read from the item's history, does not open on this device.
 * That version stays on the server for every device of the vault, and another device may open it. So the road makes
 * nothing, says nothing and keeps no record for it, and the mark stays for a later pull, as when the history read gets no
 * answer.
 *
 * The scene ([SyncCopyRig]): this device pulls the item; the co-writer's change lands, and this device never pulls it;
 * another device's put, made from the revision this device pulled, wins over that change. The server marks the row and
 * keeps the change as the newest version below the mark, with the version this device pulled below it. The newest
 * version is served sealed under a key this device does not hold.
 */
class SyncEngineConflictCopyVersionThatDoesNotOpenWaitsTest {
    /** A key this device does not hold for the shared vault. */
    private val keyNotHeld = ByteArray(32) { 42 }

    private class Scene(val itemId: String, val copyId: String, val displaced: ItemVersion)

    /**
     * The scene above, up to the mark, with the newest version below the mark sealed under [keyNotHeld]. The other
     * device's put goes straight to the server under that device's name, so no engine here holds its answer.
     */
    private suspend fun SyncCopyRig.markedOverAVersionThatDoesNotOpenHere(): Scene {
        val x = coWriter.newItemId()
        write(x, base)
        engine.sync()
        assertNotNull(engine.item(x), "rig: this device holds the item before the conflict")
        val pulled = server.rows.getValue(x).rev
        write(x, losing)
        val put = Mutation(Bytes.uuidV4FromBytes(crypto.randomBytes(16)), "put", x, v, pulled, coWriter.encryptItem(v, x, winning))
        assertEquals("conflict", server.push(PushRequest(listOf(put)), OTHER_DEVICE).results.single().status, "rig: the other device's put won the conflict")
        val markedRev = assertNotNull(server.markedRevOf(x), "rig: the server marked the row")
        assertTrue(marked(x), "rig: the server's row is marked")
        val kept = server.versions.getValue(x)
        assertTrue(kept.size >= 2 && kept[0].rev < markedRev && kept[1].rev < kept[0].rev, "rig: the co-writer's change is the newest version below the mark")
        val displaced = kept[0]
        kept[0] = displaced.copy(blob = ItemCodec(crypto).seal(keyNotHeld, v, x, losing).blob)
        return Scene(x, copyIdOf(x, markedRev), displaced)
    }

    /**
     * PROVES: after three syncs, the marked row whose displaced version does not open here has no copy, this device sent
     * no put, nothing is said of it, no copy waits and nothing is recorded under the copy id, and the server's row is
     * still marked.
     */
    @Test
    fun aDisplacedVersionThatDoesNotOpenHere_makesNoCopy_saysNothing_keepsNoRecord_andTheRowStaysMarked() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val s = rig.markedOverAVersionThatDoesNotOpenHere()
        rig.settle(3)
        val trail = rig.server.trailOf(THIS_DEVICE)
        assertTrue("versions:${s.itemId}" in trail, "this device read the item's history: $trail")
        assertTrue(rig.marked(s.itemId), "the row stays marked after three syncs, for a later pull: $trail")
        assertTrue(rig.others(s.itemId).isEmpty(), "no copy: ${rig.namesOf(rig.others(s.itemId))}")
        assertTrue(rig.server.pushed.none { it.device == THIS_DEVICE }, "this device sent no put, of a copy or of the marked row: $trail")
        assertTrue(rig.engine.conflictCopyNotices().isEmpty(), "nothing is said: ${rig.engine.conflictCopyNotices().map { it.kind }}")
        assertTrue(rig.engine.waitingConflictCopyDocs().isEmpty(), "no copy waits")
        // The sync engine keeps every record of a copy (its job and its file bodies) in the family "sync.".
        assertTrue(rig.cache.clientStates("sync.").none { s.copyId in it.first }, "nothing is recorded under the copy id")
    }

    /**
     * PROVES: the same row, once the history serves the displaced version so that it opens, gets one copy of that version
     * under the copy id at the next pull, and the mark comes off. The same engine runs throughout, so a copy recorded as
     * given up in its memory would never be made here.
     */
    @Test
    fun aDisplacedVersionThatDoesNotOpenHere_isCopiedOnceTheHistoryServesOneThatOpens_andTheMarkComesOff() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val s = rig.markedOverAVersionThatDoesNotOpenHere()
        rig.settle(3)
        rig.server.versions.getValue(s.itemId)[0] = s.displaced
        rig.settle()
        val others = rig.others(s.itemId)
        assertEquals(1, others.size, "one copy lands once the history serves a version that opens: ${rig.namesOf(others)}; ${rig.server.trail}")
        assertEquals(s.copyId, others.single().itemId, "the copy lands under the copy id")
        val copy = rig.coWriter.decryptItem(others.single())
        assertTrue(copy.name.startsWith("Router (conflict "), "named as a conflict copy: ${copy.name}")
        assertTrue(rig.carriesLosingText(copy), "the copy carries the displaced version's text")
        assertEquals(rig.winning.login, rig.coWriter.decryptItem(rig.server.rows.getValue(s.itemId)).login, "the item keeps the marked value")
        assertFalse(rig.marked(s.itemId), "the mark comes off: ${rig.server.trail}")
    }
}
