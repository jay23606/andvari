package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A restore from the trash of an item whose deletion an older server made: that server dropped the item's file rows
 * with the tombstone and removed the files, so the server no longer holds them, while the deleted version still names
 * them. The restore route refuses a restore that names a file it does not hold (`400 unknown_attachment`), so the
 * restore checks each file the deleted version names first, as a version restore does (a download; `403 no_grant`: the
 * server no longer holds it, left out and counted), restores the item with the files that remain, and says how many
 * were left out with the left-out line. A restore with every file held is unchanged.
 *
 * Over the real item engine, the app's content and [TrashFilesServer].
 */
class TrashRestoreFilesGoneTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /** What a restore through the app's content did: its answer, the line it said, and the trail from before it. */
    private class Restored(val rig: TrashFilesRig, val item: Created, val answer: ActionResult, val notice: String?, val kind: ContentNoticeKind?, val from: Int)

    /**
     * This device creates "Locker" with [files] and deletes it; then the server drops the rows of the first [gone] of its
     * files, as the older server did at the delete (their files are gone with them). The item is restored from the trash
     * through the app's content.
     */
    private fun restoredWithRowsGone(files: List<TrashedFile>, gone: Int): Restored = runBlocking {
        val rig = TrashFilesRig()
        val item = rig.deviceCreates(TrashFiles.LOCKER, files)
        rig.engine.remove(item.itemId).ok()
        rig.settle(1)
        assertTrue(assertNotNull(rig.r.server.itemRows[item.itemId]).deleted, "rig: the item is in the trash")
        for (ref in item.doc.attachments.take(gone)) {
            rig.r.server.attachments.remove(ref.id)
            rig.r.server.uploadedAt.remove(ref.id)
            rig.server.bound.remove(ref.id)
        }
        val c = EngineVaultContent(rig.engine, rig.r.crypto, Host(rig.r))
        assertEquals(ActionResult.Ok, c.openTrash(), "rig: the trash opens")
        val from = rig.server.trail.size
        val answer = c.restoreFromTrash(item.itemId)
        rig.settle(1)
        Restored(rig, item, answer, c.state.notice, c.state.noticeKind, from)
    }

    /** The restore landed, naming exactly [kept] of the item's files, with the item's text as deleted; nothing refused, nothing waits. */
    private fun assertRestoredNaming(r: Restored, kept: List<String>, why: String) {
        val since = r.rig.server.trailSince(r.from)
        assertEquals(ActionResult.Ok, r.answer, "the restore is done ($why): $since")
        val restore = assertNotNull(r.rig.server.restores.lastOrNull { it.first == r.item.itemId }, "the server took a restore of the item ($why): $since")
        assertEquals(kept, restore.second, "the restore names only the files the server still holds ($why)")
        assertTrue(since.none { it.startsWith("refused-restore:") }, "nothing the server refused was sent ($why): $since")
        val row = assertNotNull(r.rig.r.server.itemRows[r.item.itemId], "the item is on the server ($why)")
        assertFalse(row.deleted, "the item is live again ($why)")
        assertEquals(kept, row.attachmentIds, "the server's row names the files that remain ($why)")
        val doc = r.rig.open(row)
        assertEquals(r.item.doc.name, doc.name, "the name is as deleted ($why)")
        assertEquals(r.item.doc.login, doc.login, "the login is as deleted ($why)")
        assertEquals(r.item.doc.notes, doc.notes, "the notes are as deleted ($why)")
        assertEquals(kept, doc.attachments.map { it.id }, "the item names the files that remain ($why)")
        assertTrue(r.rig.r.cache.pending().isEmpty(), "nothing waits ($why)")
        assertEquals(ContentNoticeKind.DONE, r.kind, "said as every restore is ($why)")
    }

    /**
     * PROVES: an item whose one file's row the older server dropped at the delete is restored without that file, and the
     * restore says so in the one-file form, naming the item. The same with both of two files gone takes the {1} form, 2.
     *
     * RED TODAY: the restore names every file of the deleted version, unchecked; the route answers `400
     * unknown_attachment` and the whole restore is refused: "the restore is done" fails.
     */
    @Test
    fun aTombstoneWhoseFileRowsAreGone_asTheOlderServerLeftThem_isRestoredWithoutThem_andSaysSo() {
        val one = restoredWithRowsGone(listOf(TrashFiles.PASSPORT), gone = 1)
        assertRestoredNaming(one, emptyList(), "its one file gone")
        assertEquals(ContentCopy.TRASH_RESTORED_WITHOUT_FILE_ONE.replace("{0}", "Locker"), one.notice, "the one-file form, naming the item")

        val both = restoredWithRowsGone(listOf(TrashFiles.PASSPORT, TrashFiles.LEASE), gone = 2)
        assertRestoredNaming(both, emptyList(), "both of its two files gone")
        assertEquals(ContentCopy.TRASH_RESTORED_WITHOUT_FILES_MANY.replace("{0}", "Locker").replace("{1}", "2"), both.notice, "the {1} form, 2")
    }

    /**
     * PROVES: one of two files gone is left out, the other comes back bound to the item and opening byte for byte, and the
     * restore takes the {1} form with 1.
     *
     * RED TODAY: as above, the whole restore is refused for the one file gone.
     */
    @Test
    fun oneOfTwoFilesGone_isLeftOut_theOtherComesBack_andTheLineTakesTheCountedFormWith1() {
        val r = restoredWithRowsGone(listOf(TrashFiles.PASSPORT, TrashFiles.LEASE), gone = 1)
        val lease = r.item.doc.attachments.single { it.name == TrashFiles.LEASE.name }
        assertRestoredNaming(r, listOf(lease.id), "one of two files gone")
        assertEquals(r.item.itemId, r.rig.server.bound[lease.id]?.itemId, "the file that remains is bound to the item")
        val held = assertNotNull(r.rig.engine.open(r.item.itemId), "this device holds the item again").doc
        assertEquals(listOf(lease.id), held.attachments.map { it.id }, "this device's item names the file that remains")
        assertContentEquals(TrashFiles.LEASE.bytes, runBlocking { r.rig.engine.downloadAttachment(held.attachments.single()) }.ok(), "and it opens, byte for byte")
        assertEquals(ContentCopy.TRASH_RESTORED_WITHOUT_FILES_MANY.replace("{0}", "Locker").replace("{1}", "1"), r.notice, "the {1} form, 1")
    }

    /**
     * Control, green today and after: with every file held, the restore names every file, binds them again, and says the
     * item was restored, as before.
     */
    @Test
    fun control_everyFileHeld_theRestoreIsUnchanged() {
        val r = restoredWithRowsGone(listOf(TrashFiles.PASSPORT, TrashFiles.LEASE), gone = 0)
        assertEquals(ActionResult.Ok, r.answer, "the restore is done")
        assertRestoredWithFiles(r.rig, r.item.itemId, r.item.doc, r.item.plain, r.from, "every file held")
        assertEquals(ContentCopy.TRASH_RESTORED, r.notice, "said as before")
    }
}
