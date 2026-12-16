package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.ItemUpload
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A restore from the trash of an item with files (spec 03 §5.1, `POST /items/{id}/restore`; spec 02 §6, §7): the server
 * keeps a deleted item's files while it is in the trash (the version kept at the delete names them), so a restore that
 * names them binds them again. The restored item names the same files, the restore request names them, the server binds
 * them, and each file opens byte for byte through the engine's own download, also after the server's sweep ran while
 * the item was in the trash. The restore binds the files again; it never uploads them again.
 *
 * Over the real item engine and [TrashFilesServer], which keeps the real server's rules for the files of a trashed item
 * (the scripted server alone keeps no file list with a version, and its sweep removes a trashed item's files).
 */
class TrashRestoreFilesTest {
    private val fileSets = listOf(listOf(TrashFiles.PASSPORT), listOf(TrashFiles.PASSPORT, TrashFiles.LEASE))

    private fun why(files: List<TrashedFile>) = "${files.size} file(s)"

    @Test
    fun anItemWithFiles_deletedThenRestored_comesBackNamingTheSameFiles_boundAndOpening_andNothingElseChanges() {
        for (files in fileSets) {
            val rig = TrashFilesRig()
            rig.deviceCreates(TrashFiles.OTHER, listOf(TrashFiles.RECEIPT))
            val item = rig.deviceCreates(TrashFiles.LOCKER, files)
            assertIs<ItemResult.Ok<*>>(runBlocking { rig.engine.remove(item.itemId) })
            rig.settle(1)
            assertTrue(assertNotNull(rig.r.server.itemRows[item.itemId]).deleted, "the item is in the trash (${why(files)})")
            for (ref in item.doc.attachments) assertNotNull(rig.r.server.attachments[ref.id], "${ref.name} stays on the server while the item is in the trash (${why(files)})")

            val others = rig.othersThan(item.itemId)
            val from = rig.server.trail.size
            assertIs<ItemResult.Ok<*>>(rig.restoreFromTrash(item.itemId), "the restore is done (${why(files)})")
            rig.settle(1)

            assertRestoredWithFiles(rig, item.itemId, item.doc, item.plain, from, why(files))
            assertEquals(others, rig.othersThan(item.itemId), "nothing else in the vault changed (${why(files)})")
        }
    }

    @Test
    fun theFilesStayWhileTheItemIsInTheTrash_throughTheServersSweep_andTheRestoreAfterItBindsThemAgain() {
        for (files in fileSets) {
            val rig = TrashFilesRig()
            val item = rig.deviceCreates(TrashFiles.LOCKER, files)
            runBlocking { rig.engine.remove(item.itemId) }.ok()
            rig.settle(1)

            // Two days in the trash, and the server's sweep runs: the trashed item's files are kept (spec 02 §6, §7).
            rig.r.now += 2 * TrashFilesRig.DAY_MS
            val gone = rig.server.sweepAsTheServerDoes()
            for (ref in item.doc.attachments) assertTrue(ref.id !in gone, "${ref.name} is kept while the item is in the trash (${why(files)})")

            val from = rig.server.trail.size
            assertIs<ItemResult.Ok<*>>(rig.restoreFromTrash(item.itemId), "the restore is done (${why(files)})")
            rig.settle(1)
            assertRestoredWithFiles(rig, item.itemId, item.doc, item.plain, from, "${why(files)}, after a sweep in the trash")

            // And they stay after the restore: the live item names them.
            rig.r.now += 2 * TrashFilesRig.DAY_MS
            val goneAfter = rig.server.sweepAsTheServerDoes()
            for (ref in item.doc.attachments) {
                assertTrue(ref.id !in goneAfter, "${ref.name} is kept once the item is live again (${why(files)})")
                assertContentEquals(item.plain.getValue(ref.name), runBlocking { rig.engine.downloadAttachment(ref) }.ok(), "${ref.name} still opens (${why(files)})")
            }
        }
    }

    @Test
    fun aWriterRestoresAnItemAnotherMemberGaveAFileAndDeleted_andTheFileOpensForEveryMember() {
        val rig = TrashFilesRig()
        val x = rig.r.id()
        val ref = rig.peerFile(x, TrashFiles.RECEIPT)
        val deleted = TrashFiles.LOCKER.copy(attachments = listOf(ref))
        rig.peerWrites(x, deleted)
        rig.settle(1)
        assertNotNull(rig.engine.item(x), "this device holds the member's item")
        rig.peerDeletes(x)
        rig.settle(1)

        val from = rig.server.trail.size
        assertIs<ItemResult.Ok<*>>(rig.restoreFromTrash(x), "the writer's restore is done")
        rig.settle(1)
        assertRestoredWithFiles(rig, x, deleted, mapOf(TrashFiles.RECEIPT.name to TrashFiles.RECEIPT.bytes), from, "a member's file")

        // The other member reads the row as served and opens the file with the key its document names: what that
        // member's own device downloads and opens.
        val served = rig.open(assertNotNull(rig.r.server.itemRows[x]))
        val shown = served.attachments.single()
        assertEquals(ref.id, shown.id, "the item names the member's own file")
        assertContentEquals(TrashFiles.RECEIPT.bytes, rig.plainOnServer(shown), "the member's file opens for every member")
    }

    @Test
    fun aRestoreAfterTheAppRestarts_overTheSameCache_stillKeepsTheFiles() {
        for (files in fileSets) {
            val rig = TrashFilesRig()
            val item = rig.deviceCreates(TrashFiles.LOCKER, files)
            runBlocking { rig.engine.remove(item.itemId) }.ok()
            rig.settle(1)
            rig.restart()
            rig.settle(1)

            val from = rig.server.trail.size
            assertIs<ItemResult.Ok<*>>(rig.restoreFromTrash(item.itemId), "the restore after a restart is done (${why(files)})")
            rig.settle(1)
            assertRestoredWithFiles(rig, item.itemId, item.doc, item.plain, from, "${why(files)}, after a restart")
        }
    }

    // ==== controls: green today; a red control means the rig is wrong, not the product ====

    @Test
    fun control_anItemWithNoFiles_deletedThenRestored_comesBackWithItsText() {
        val rig = TrashFilesRig()
        val item = rig.deviceCreates(TrashFiles.LOCKER, emptyList())
        runBlocking { rig.engine.remove(item.itemId) }.ok()
        rig.settle(1)
        val others = rig.othersThan(item.itemId)
        val from = rig.server.trail.size
        assertIs<ItemResult.Ok<*>>(rig.restoreFromTrash(item.itemId))
        rig.settle(1)
        assertRestoredWithFiles(rig, item.itemId, item.doc, emptyMap(), from, "no files")
        assertEquals(others, rig.othersThan(item.itemId), "nothing else in the vault changed")
    }

    @Test
    fun control_anItemDeletedForever_isRestorableNoMore() {
        val rig = TrashFilesRig()
        val item = rig.deviceCreates(TrashFiles.LOCKER, listOf(TrashFiles.PASSPORT))
        runBlocking { rig.engine.remove(item.itemId) }.ok()
        rig.settle(1)
        val entry = rig.trashEntry(item.itemId)
        runBlocking { rig.engine.purgeDeleted(item.itemId, entry.vaultId) }.ok()

        assertTrue(runBlocking { rig.engine.deletedItems() }.ok().none { it.itemId == item.itemId }, "the trash no longer lists it")
        val again = runBlocking { rig.engine.restoreDeleted(item.itemId, rig.shared, item.doc) }
        assertIs<ItemResult.Failed>(again, "a restore of an item deleted forever is refused")
        assertNull(rig.r.server.itemRows[item.itemId], "the server holds no row of it")
        assertTrue(rig.server.restores.none { it.first == item.itemId }, "the server took no restore of it")

        // Its files were released at the purge: the sweep a day later removes them.
        rig.r.now += 2 * TrashFilesRig.DAY_MS
        val gone = rig.server.sweepAsTheServerDoes()
        for (ref in item.doc.attachments) assertTrue(ref.id in gone, "${ref.name} goes at the sweep after a purge")
    }

    /**
     * The rig's own check, so these tests cannot pass on a lax server: a restore naming a file bound to another item is
     * refused `attachment_mismatch`, and a restore of a live item `item_not_deleted`, as the real route refuses them,
     * where the scripted server alone takes both.
     */
    @Test
    fun rig_refusesARestoreNamingAFileBoundToAnotherItem_whereTheScriptedServerAloneTakesIt() {
        val rig = TrashFilesRig()
        val x = rig.r.id()
        val y = rig.r.id()
        val file = rig.peerFile(x, TrashFiles.PASSPORT)
        rig.peerWrites(x, TrashFiles.OTHER.copy(attachments = listOf(file)))
        rig.peerWrites(y, TrashFiles.LOCKER)
        rig.peerDeletes(y)
        val upload: ItemUpload = rig.r.codec.seal(rig.r.sharedKey, rig.shared, y, TrashFiles.LOCKER.copy(attachments = listOf(file)))
        assertEquals(listOf(file.id), upload.attachmentIds)

        val answer = runBlocking { rig.server.restore(y, upload) }
        val refused = assertIs<WireResult.Refused>(answer, "the rig refuses it: $answer")
        assertEquals(400, refused.status)
        assertEquals(WireErrors.ATTACHMENT_MISMATCH, refused.code)
        assertTrue(assertNotNull(rig.r.server.itemRows[y]).deleted, "the item stays in the trash")

        val live = runBlocking { rig.server.restore(x, rig.r.codec.seal(rig.r.sharedKey, rig.shared, x, TrashFiles.OTHER.copy(attachments = listOf(file)))) }
        assertEquals(WireErrors.ITEM_NOT_DELETED, assertIs<WireResult.Refused>(live, "a live item is not restored: $live").code)

        val lax = FakeItemServer()
        lax.itemRows[y] = assertNotNull(rig.r.server.itemRows[y])
        lax.itemRows[x] = assertNotNull(rig.r.server.itemRows[x])
        assertIs<WireResult.Ok<*>>(runBlocking { lax.restore(y, upload) }, "the scripted server alone takes the mismatched restore")
        assertIs<WireResult.Ok<*>>(runBlocking { lax.restore(x, upload) }, "and the restore of a live item: the rig is what makes these tests mean something")
    }

    /**
     * The rig's own check of its sweep: a trashed item's file stays (the version kept at the delete names it), and an
     * upload nothing names goes a day after it landed, where the scripted server's own sweep removes the trashed item's
     * file as well.
     */
    @Test
    fun rig_keepsATrashedItemsFileThroughTheSweep_whereTheScriptedServersOwnSweepRemovesIt() {
        val rig = TrashFilesRig()
        val x = rig.r.id()
        val kept = rig.peerFile(x, TrashFiles.PASSPORT)
        val orphan = rig.peerFile(rig.r.id(), TrashFiles.LEASE)
        rig.peerWrites(x, TrashFiles.LOCKER.copy(attachments = listOf(kept)))
        rig.peerDeletes(x)
        rig.r.now += 2 * TrashFilesRig.DAY_MS

        val lax = FakeItemServer()
        lax.clock = { rig.r.now }
        lax.itemRows[x] = assertNotNull(rig.r.server.itemRows[x])
        lax.attachments[kept.id] = assertNotNull(rig.r.server.attachments[kept.id]).copyOf()
        lax.uploadedAt[kept.id] = assertNotNull(rig.r.server.uploadedAt[kept.id])
        assertTrue(kept.id in lax.sweepOrphans(), "the scripted server's own sweep removes the trashed item's file")

        val gone = rig.server.sweepAsTheServerDoes()
        assertTrue(kept.id !in gone, "the rig keeps it, as the real server does")
        assertTrue(orphan.id in gone, "an upload nothing names goes a day after it landed")
    }
}
