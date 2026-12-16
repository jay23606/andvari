package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A flagged job of [SyncEngine] whose first try sent its files bound to the copy id, and which then finds a row under
 * the copy id that opens to another version: the copy goes up under a fresh item id, and its files under fresh file ids
 * and fresh file keys, all kept with the job before anything of it leaves. The server binds a file id to one item, so
 * the first ids can never be sent again for the fresh id.
 *
 * The scene: this device holds the item with one file; a co-writer's change (new text, a second file) lands and this
 * device never pulls it; then another put, made from the revision before it, wins over it, and the server holds that
 * value marked, keeping the co-writer's change in the item's history as the version it displaced. The first copy put is
 * refused after its files went up, so the job waits.
 */
class SyncEngineConflictCopyFlaggedFreshFilesTest {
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

    /** The pull's pass makes the flagged job; its files go up bound to the copy id, its put is refused, so it waits. */
    private suspend fun jobWaits(s: Scene): List<String> {
        val rig = s.rig
        rig.server.refusePush = { ms -> if (ms.any { it.itemId == s.copyId }) 503 to "unavailable" else null }
        rig.settle(1)
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "rig: the flagged job waits")
        assertFalse(s.copyId in rig.server.rows, "rig: nothing under the copy id yet")
        rig.server.refusePush = null
        val first = uploadsFor(s, s.copyId)
        assertEquals(2, first.size, "rig: the first try sent both files bound to the copy id: ${rig.server.trail}")
        return first
    }

    /** Another version under the copy id, with files of its own: it stands, and the copy goes up under a fresh id. */
    private fun anotherVersion(s: Scene): ItemDoc {
        val rig = s.rig
        val now = rig.server.now
        return rig.losing.copy(
            name = "${rig.losing.name} (conflict 2026-12-01)",
            notes = "another version under the copy id",
            attachments = listOf(rig.file(s.copyId, "passport-scan.pdf", rig.passportPlain, now), rig.file(s.copyId, "receipt.png", rig.receiptPlain, now)),
        )
    }

    /** The file ids this device sent bound to [itemId], in order. */
    private fun uploadsFor(s: Scene, itemId: String) =
        s.rig.server.trail.filter { it.startsWith("upload:") && it.endsWith(":$itemId") }.map { it.removePrefix("upload:").substringBefore(':') }.distinct()

    /** The item ids, other than the item and the copy id, this device sent files for. */
    private fun freshIds(s: Scene) =
        s.rig.server.trail.filter { it.startsWith("upload:") }.map { it.substringAfterLast(':') }.filter { it != s.x && it != s.copyId }.distinct()

    /** Live rows other than the item and the copy id that hold the displaced version's text. */
    private fun copiesElsewhere(s: Scene) = s.rig.others(s.x).filter { it.itemId != s.copyId && runCatching { s.rig.carriesLosingText(s.rig.coWriter.decryptItem(it)) }.getOrDefault(false) }

    private fun said(s: Scene) = s.rig.engine.conflictCopyNotices().filter { it.kind in copyKinds }.map { it.kind }

    private fun assertEveryJobEnded(s: Scene) {
        assertEquals(0, s.rig.engine.conflictCopiesWaiting(), "no job is left waiting: ${said(s)}; ${s.rig.server.trail}")
        assertFalse(s.rig.marked(s.x), "the mark is cleared")
    }

    /** The copy under [freshId] holds both displaced files whole, each under an id and a key of its own, none of the first. */
    private fun assertLandedWhole(s: Scene, freshId: String, first: List<String>) {
        val rig = s.rig
        assertTrue(rig.server.trail.none { it.endsWith(":attachment_id_taken") }, "no file id is refused as taken: ${rig.server.trail}")
        val row = assertNotNull(rig.server.rows[freshId], "a row under the fresh id: ${rig.server.trail}")
        val copy = rig.coWriter.decryptItem(row)
        assertTrue(rig.carriesLosingText(copy), "the fresh id holds the displaced version")
        assertEquals(setOf("passport-scan.pdf", "receipt.png"), copy.attachments.map { it.name }.toSet(), "every file is there")
        for (ref in copy.attachments) {
            val want = if (ref.name == "passport-scan.pdf") rig.passportPlain else rig.receiptPlain
            assertContentEquals(want, rig.plainOf(ref), "${ref.name} opens to the displaced body")
            assertFalse(ref.id in first, "${ref.name} goes up under a fresh file id")
            assertEquals(freshId, rig.server.files[ref.id]?.itemId, "${ref.name} is bound to the fresh id")
            for (old in first) {
                val body = assertNotNull(rig.server.files[old], "rig: the first body $old is held").body
                val opens = runCatching {
                    Attachments.decrypt(rig.crypto, Bytes.fromB64(ref.fileKey), body.copyOfRange(0, Attachments.HEADER_BYTES), body.copyOfRange(Attachments.HEADER_BYTES, body.size))
                }.isSuccess
                assertFalse(opens, "${ref.name} takes a fresh file key: it does not open the body first sent as $old")
            }
        }
        val under = rig.coWriter.decryptItem(rig.server.rows.getValue(s.copyId))
        assertEquals("another version under the copy id", under.notes, "the row under the copy id stands")
    }

    /**
     * PROVES: a flagged job whose files went up bound to the copy id, meeting a row there that opens to another version,
     * lands the displaced version whole under a fresh id, every file under a fresh file id and key and opening to the
     * displaced body, with no file id refused as taken; the job ends and nothing is said.
     */
    @Test
    fun aFreshIdCopyWithFiles_landsWholeUnderFreshFileIds() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val first = jobWaits(s)
        rig.write(s.copyId, anotherVersion(s))
        rig.settle(2)
        val fresh = freshIds(s)
        assertEquals(1, fresh.size, "one fresh id took the files: $fresh; said ${said(s)}; ${rig.server.trail}")
        assertLandedWhole(s, fresh.single(), first)
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEveryJobEnded(s)
    }

    /**
     * PROVES: a flagged job meeting another version under its copy id, with one file's kept body damaged at rest so that
     * it no longer opens under its first key, leaves that one file out and lands the rest under a fresh id: the displaced
     * text and the other file, whole, under a fresh file id; the job ends and nothing is said.
     */
    @Test
    fun aFreshIdCopyWithOneDamagedKeptBody_landsTheTextAndTheOtherFile() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val first = jobWaits(s)
        val (key, text) = rig.cache.clientStates("sync.ccbody.").single { first[0] in it.first }
        val plain = assertNotNull(rig.member.openLocalRecord("sync-conflict-copy", Bytes.fromB64(text)), "rig: the kept body opens at rest")
        plain[plain.size - 1] = (plain[plain.size - 1].toInt() xor 1).toByte()
        rig.cache.setClientState(key, Bytes.toB64(rig.member.sealLocalRecord("sync-conflict-copy", plain)))
        rig.write(s.copyId, anotherVersion(s))
        rig.settle(2)
        val fresh = freshIds(s)
        assertEquals(1, fresh.size, "one fresh id took the files: $fresh; said ${said(s)}; ${rig.server.trail}")
        val row = assertNotNull(rig.server.rows[fresh.single()], "a row under the fresh id: ${rig.server.trail}")
        val copy = rig.coWriter.decryptItem(row)
        assertTrue(rig.carriesLosingText(copy), "the copy holds the displaced text")
        assertEquals(1, copy.attachments.size, "the damaged file is left out, the other is there: ${copy.attachments.map { it.name }}")
        val ref = copy.attachments.single()
        val want = if (ref.name == "passport-scan.pdf") rig.passportPlain else rig.receiptPlain
        assertContentEquals(want, rig.plainOf(ref), "${ref.name} opens to the displaced body")
        assertFalse(ref.id in first, "${ref.name} goes up under a fresh file id")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEveryJobEnded(s)
    }

    /**
     * PROVES: a restart after the fresh ids are kept and their files sent, before the put is taken, sends the copy again
     * under the same fresh item id and the same fresh file ids; one copy lands, whole, and nothing is said.
     */
    @Test
    fun aRestartAfterTheFreshIdsAreKept_sendsUnderTheSameIds() = runBlocking<Unit> {
        val s = scene()
        val rig = s.rig
        val first = jobWaits(s)
        rig.write(s.copyId, anotherVersion(s))
        rig.server.refusePush = { ms -> if (ms.any { it.itemId != s.x && it.itemId != s.copyId }) 503 to "unavailable" else null }
        rig.settle(1)
        val fresh = freshIds(s)
        assertEquals(1, fresh.size, "the fresh id was kept and its files sent before the put: $fresh; said ${said(s)}; ${rig.server.trail}")
        val sentBefore = uploadsFor(s, fresh.single()).toSet()
        assertEquals(2, sentBefore.size, "both files went up under the fresh id: ${rig.server.trail}")
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "rig: the job waits on the refused put")
        rig.restart()
        rig.server.refusePush = null
        rig.settle(2)
        assertEquals(fresh, freshIds(s), "after the restart the copy is sent under the same item id: ${rig.server.trail}")
        assertEquals(sentBefore, uploadsFor(s, fresh.single()).toSet(), "after the restart the files are sent under the same ids")
        val row = assertNotNull(rig.server.rows[fresh.single()], "the copy landed under the kept id: ${rig.server.trail}")
        assertEquals(sentBefore, rig.coWriter.decryptItem(row).attachments.map { it.id }.toSet(), "the copy names the kept file ids")
        assertLandedWhole(s, fresh.single(), first)
        assertEquals(listOf(fresh.single()), copiesElsewhere(s).map { it.itemId }, "one copy lands")
        assertTrue(said(s).isEmpty(), "nothing said: ${said(s)}")
        assertEveryJobEnded(s)
    }
}
