package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.SyncCopyServer.Companion.THIS_DEVICE
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.ItemNotice
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * What [SyncEngine] does with a marked row whose copy id already holds a row (revisions repeat after a restore from a
 * backup, so the id can name an older copy of another version). The copy of the version the mark displaced ends on that
 * row only where the row opens to that version, compared as a kept value is compared: apart from the mark where both
 * names end in one, files by name and content. A row there that does not open, or opens to another version, stands,
 * and the copy goes up once under a fresh random id, kept with its job before anything of it leaves, so a restart sends
 * it under the same id. Nothing is said on this road.
 *
 * The scene: this device holds the item with one file; a co-writer's change (new text, a second file) lands and this
 * device never pulls it; then another put, made from the revision before it, wins over it, and the server holds that
 * value marked, keeping the co-writer's change in the item's history as the version it displaced.
 */
class SyncEngineConflictCopyFlaggedRowUnderIdTest {
    private val keyNotHeld = ByteArray(32) { 42 }

    private val copyKinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP, ItemNotice.CONFLICT_COPY_SAVED_OVER)

    private class Scene(val rig: SyncCopyRig, val x: String, val copyId: String)

    private suspend fun scene(): Scene {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val passport = rig.file(x, "passport-scan.pdf", rig.passportPlain, rig.server.now - 2 * 86_400_000L)
        rig.write(x, rig.base.copy(attachments = listOf(passport)))
        rig.engine.sync()
        val receipt = rig.file(x, "receipt.png", rig.receiptPlain, rig.server.now)
        rig.write(x, rig.losing.copy(attachments = listOf(passport, receipt)))
        val lease = rig.file(x, "lease.pdf", ByteArray(900) { (it * 13 + 1).toByte() }, rig.server.now)
        rig.write(x, rig.winning.copy(attachments = listOf(passport, lease)))
        val marked = rig.server.rows.getValue(x).copy(conflict = true)
        rig.server.rows[x] = marked
        return Scene(rig, x, rig.copyIdOf(x, marked.rev))
    }

    /** An older copy of another version under the copy id: the base text, a file of its own. */
    private fun anotherVersionUnderTheId(s: Scene): ItemDoc {
        val rig = s.rig
        val doc = rig.base.copy(name = "${rig.base.name} (conflict 2026-01-01)", attachments = listOf(rig.file(s.copyId, "lease.pdf", ByteArray(900) { 7 }, rig.server.now)))
        rig.write(s.copyId, doc)
        return doc
    }

    private fun others(s: Scene) = s.rig.others(s.x).filter { it.itemId != s.copyId }

    private fun said(s: Scene) = s.rig.engine.conflictCopyNotices().filter { it.kind in copyKinds }.map { it.kind }

    /** The displaced version copied once, under an id that is not the copy id, with both of its files. */
    private fun assertCopiedOnceUnderAFreshId(s: Scene) {
        val rig = s.rig
        val rows = others(s)
        assertEquals(1, rows.size, "one copy of the displaced version: ${rows.map { it.itemId }}; the copy id ${s.copyId}; ${rig.server.trail}")
        val copy = rows.single()
        assertNotEquals(s.copyId, copy.itemId, "the copy goes up under an id of its own")
        val doc = rig.coWriter.decryptItem(copy)
        assertTrue(rig.carriesLosingText(doc), "the copy holds the version the mark displaced")
        assertEquals(setOf("passport-scan.pdf", "receipt.png"), doc.attachments.map { it.name }.toSet(), "with its files")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "the job ended")
        assertFalse(rig.server.rows.getValue(s.x).conflict, "the mark is cleared once the copy landed")
    }

    /** PROVES: a row under the copy id that opens to another version stands, and the displaced version is copied once under a fresh id. */
    @Test
    fun aRowUnderTheCopyIdOfAnotherVersion_standsAndTheVersionIsCopiedUnderAFreshId() = runBlocking<Unit> {
        val s = scene()
        val other = anotherVersionUnderTheId(s)
        val before = s.rig.server.rows.getValue(s.copyId).rev
        s.rig.settle()
        assertCopiedOnceUnderAFreshId(s)
        val under = s.rig.server.rows.getValue(s.copyId)
        assertEquals(before, under.rev, "the row under the copy id stands")
        assertEquals(other.name, s.rig.coWriter.decryptItem(under).name)
    }

    /** PROVES: a row under the copy id that does not open here stands, and the displaced version is copied once under a fresh id. */
    @Test
    fun aRowUnderTheCopyIdThatDoesNotOpen_standsAndTheVersionIsCopiedUnderAFreshId() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val other = anotherVersionUnderTheId(s)
        val row = rig.server.rows.getValue(s.copyId)
        rig.server.rows[s.copyId] = row.copy(blob = ItemCodec(rig.crypto).seal(keyNotHeld, rig.v, s.copyId, other).blob)
        rig.settle()
        assertCopiedOnceUnderAFreshId(s)
        assertEquals(row.rev, rig.server.rows.getValue(s.copyId).rev, "the row under the copy id stands")
    }

    /** PROVES: another device's copy of the displaced version under the copy id ends the job: no second copy, nothing said. */
    @Test
    fun aRowUnderTheCopyIdOfTheSameVersion_endsTheJobWithNoSecondCopy() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val now = rig.server.now
        val theirs = rig.losing.copy(
            name = "${rig.losing.name} (conflict 2026-12-01)",
            attachments = listOf(rig.file(s.copyId, "passport-scan.pdf", rig.passportPlain, now), rig.file(s.copyId, "receipt.png", rig.receiptPlain, now)),
        )
        rig.write(s.copyId, theirs)
        val before = rig.server.rows.getValue(s.copyId).rev
        rig.settle()
        assertTrue(others(s).isEmpty(), "no second copy: ${rig.namesOf(others(s))}")
        assertEquals(before, rig.server.rows.getValue(s.copyId).rev, "the other device's copy stands")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "the job ended")
        assertFalse(rig.server.rows.getValue(s.x).conflict, "the mark is cleared")
    }

    /**
     * PROVES: a restart after the fresh id is kept and before its put is answered (the put applied, its answer lost)
     * sends the copy under that same id, and one copy lands.
     */
    @Test
    fun aRestartBeforeTheFreshIdsPutIsAnswered_sendsUnderTheSameId() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        anotherVersionUnderTheId(s)
        val tried = ArrayList<String>()
        rig.server.loseAnswerOf = { device, ms ->
            val fresh = ms.filter { it.op == "put" && it.itemId != s.x && it.itemId != s.copyId }.map { it.itemId }
            tried += fresh
            device == THIS_DEVICE && fresh.isNotEmpty()
        }
        rig.settle(1)
        assertEquals(1, tried.distinct().size, "the copy was tried under one fresh id: $tried")
        rig.server.loseAnswerOf = null
        rig.restart()
        rig.settle(3)
        assertCopiedOnceUnderAFreshId(s)
        assertEquals(tried.first(), others(s).single().itemId, "sent again under the id kept before the restart")
    }
}
