package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.model.wire.ItemVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The road of [ItemEngine] for a row the server marked as a conflict and that this device holds no push answer for
 * (spec 03 section 5), where the version the mark displaced, read from the item's history, does not open on this device.
 * That version stays on the server for every device of the vault, and another device may open it. So the road makes
 * nothing, says nothing and keeps no record for it, and the mark stays for a later pull, as when the history read gets no
 * answer.
 *
 * The scene ([ConflictFilesRig]): a co-writer saved [BASE_DOC] and then [LOSING_DOC] over the item; another device's put
 * of [WINNING_DOC] won over that change, so the server marked the row and keeps [LOSING_DOC] as the newest version below
 * the mark, with [BASE_DOC] below it. The newest version is served sealed under a key this device does not hold.
 */
class ConflictCopyVersionThatDoesNotOpenWaitsTest {
    /** A key this device does not hold for the shared vault. */
    private val keyNotHeld = ByteArray(32) { 42 }

    private val copyKinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP)

    private class Scene(val rig: ConflictFilesRig, val itemId: String, val displaced: ItemVersion)

    /** The scene above, up to the mark, with the newest version below the mark sealed under [keyNotHeld]. */
    private fun scene(): Scene {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        rig.peerWrites(x, LOSING_DOC)
        val marked = rig.peerWrites(x, WINNING_DOC, conflict = true)
        val kept = rig.r.server.versions.getValue(x)
        assertEquals(2, kept.size, "rig: the history keeps the co-writer's change and the version before it")
        val displaced = kept[0]
        assertTrue(displaced.rev < marked.rev && displaced.rev > kept[1].rev, "rig: the co-writer's change is the newest version below the mark")
        kept[0] = displaced.copy(blob = ItemCodec(rig.r.crypto).seal(keyNotHeld, rig.shared, x, LOSING_DOC).blob)
        return Scene(rig, x, displaced)
    }

    private fun copies(s: Scene) = s.rig.liveRows().filter { it.itemId != s.itemId }

    /**
     * PROVES: after three syncs, the marked row whose displaced version does not open here has no copy, nothing is said
     * of it, no job or kept body is recorded for it, and the server's row is still marked.
     */
    @Test
    fun aDisplacedVersionThatDoesNotOpenHere_makesNoCopy_saysNothing_keepsNoRecord_andTheRowStaysMarked() {
        val s = scene()
        val rig = s.rig
        rig.settle(3)
        assertTrue(s.itemId in rig.r.server.versionsRead, "this device read the item's history")
        assertTrue(rig.r.server.itemRows.getValue(s.itemId).conflict, "the row stays marked after three syncs, for a later pull")
        assertTrue(copies(s).isEmpty(), "no copy")
        assertTrue(copyKinds.all { k -> rig.engine.notices().none { it.kind == k } }, "nothing is said: ${rig.engine.notices().map { it.kind }}")
        assertTrue(rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX).isEmpty(), "no job is recorded")
        assertTrue(rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX).isEmpty(), "no body is kept")
    }

    /**
     * PROVES: the same row, once the history serves the displaced version so that it opens, gets one copy of that version
     * at the next pull, and the mark comes off. The same engine runs throughout, so a copy recorded as given up in its
     * memory would never be made here.
     */
    @Test
    fun aDisplacedVersionThatDoesNotOpenHere_isCopiedOnceTheHistoryServesOneThatOpens_andTheMarkComesOff() {
        val s = scene()
        val rig = s.rig
        rig.settle(3)
        rig.r.server.versions.getValue(s.itemId)[0] = s.displaced
        rig.settle(2)
        val copies = copies(s)
        assertEquals(1, copies.size, "one copy lands once the history serves a version that opens")
        val copy = rig.open(copies.single())
        assertTrue(copy.name.startsWith("${LOSING_DOC.name} (conflict "), "named as a conflict copy: ${copy.name}")
        assertEquals(LOSING_DOC.login, copy.login, "the copy carries the displaced version's login")
        assertEquals(LOSING_DOC.notes, copy.notes, "the copy carries the displaced version's notes")
        assertEquals(WINNING_DOC.login, rig.open(rig.r.server.itemRows.getValue(s.itemId)).login, "the item keeps the marked value")
        assertEquals(false, rig.r.server.itemRows.getValue(s.itemId).conflict, "the mark comes off")
    }
}
