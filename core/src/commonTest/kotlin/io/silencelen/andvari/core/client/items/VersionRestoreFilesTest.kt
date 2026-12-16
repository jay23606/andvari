package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A restore of an archived version over the live item (spec 02 §6, §7; spec 03 §4, §9): the server keeps every file a
 * version in the history names, for as long as that version is kept (the newest ten), and each of those files is bound
 * to the item itself. So a version restore keeps every file the version named that the server still holds; a file the
 * live item still names stays; and nothing is sent that the server must refuse (a file it no longer holds, which only a
 * version archived by a build that kept no file list can name).
 *
 * Over the real item engine and [TrashFilesServer]; the restore is the app's own steps ([TrashRestoreFilesSeam]).
 */
class VersionRestoreFilesTest {
    /** An item saved three times: first with the passport, then the receipt added, then the receipt removed and the text changed. */
    private class History(
        val rig: TrashFilesRig,
        val itemId: String,
        val passport: AttachmentRef,
        val receipt: AttachmentRef,
        val second: ItemDoc,
        val secondRev: Long,
        val thirdRev: Long,
    )

    private fun history(): History {
        val rig = TrashFilesRig()
        val first = rig.deviceCreates(TrashFiles.LOCKER, listOf(TrashFiles.PASSPORT))
        val x = first.itemId
        val passport = first.doc.attachments.single()
        val receipt = rig.refFor(TrashFiles.RECEIPT)
        val second = TrashFiles.LOCKER.copy(notes = "the second save, with the receipt", attachments = listOf(passport, receipt))
        rig.deviceSaves(x, second, listOf(receipt to TrashFiles.RECEIPT))
        val secondRev = rig.r.server.itemRows.getValue(x).rev
        val third = TrashFiles.LOCKER.copy(login = LoginData(username = "locker-admin", password = "pw-c"), notes = "the third save, receipt removed", attachments = listOf(passport))
        rig.deviceSaves(x, third)
        val thirdRev = rig.r.server.itemRows.getValue(x).rev
        assertEquals(listOf(passport.id), rig.r.server.itemRows.getValue(x).attachmentIds, "the live item names the passport only")
        return History(rig, x, passport, receipt, second, secondRev, thirdRev)
    }

    private val plain = mapOf(TrashFiles.PASSPORT.name to TrashFiles.PASSPORT.bytes, TrashFiles.RECEIPT.name to TrashFiles.RECEIPT.bytes)

    private fun restore(rig: TrashFilesRig, itemId: String, rev: Long): ItemResult<Any?> =
        runBlocking { TrashRestoreFilesSeam.restoreVersion(rig.engine, itemId, rig.shared, rev) }

    private fun assertNothingRefused(rig: TrashFilesRig, from: Int, why: String) {
        val since = rig.server.trailSince(from)
        assertTrue(since.none { it.endsWith(":${MutationStatus.REJECTED}") }, "nothing was sent that the server refused ($why): $since")
        assertTrue(since.none { it.startsWith("upload:") }, "no file was uploaded again ($why): $since")
        assertTrue(rig.engine.notices().none { it.kind == ItemNotice.WRITE_REJECTED }, "nothing was refused: ${rig.engine.notices().map { it.kind }} ($why)")
        assertTrue(rig.engine.openRefusedChanges().isEmpty(), "nothing is kept as refused ($why)")
    }

    @Test
    fun restoringAnArchivedVersion_keepsEveryFileItNamedThatTheServerHolds_andEachOpens() {
        val h = history()
        val rig = h.rig
        // Two days pass and the server's sweep runs: the receipt only the second version names is kept (spec 02 §6).
        rig.r.now += 2 * TrashFilesRig.DAY_MS
        val swept = rig.server.sweepAsTheServerDoes()
        assertTrue(h.receipt.id !in swept, "the receipt is kept while a version in the history names it")

        val from = rig.server.trail.size
        assertIs<ItemResult.Ok<*>>(restore(rig, h.itemId, h.secondRev), "the version restore is done")
        rig.settle(1)

        val row = rig.r.server.itemRows.getValue(h.itemId)
        val doc = rig.open(row)
        assertEquals(h.second.notes, doc.notes, "the item holds the restored version's text")
        assertEquals(h.second.login, doc.login, "the item holds the restored version's login")
        assertEquals(listOf(h.passport.id, h.receipt.id), row.attachmentIds, "the restored item names every file the version named")
        assertEquals(h.second.attachments, doc.attachments, "every file ref of the version, as it was")
        for (ref in doc.attachments) {
            assertEquals(h.itemId, rig.server.bound[ref.id]?.itemId, "${ref.name} is bound to the item")
            val opened = runBlocking { rig.engine.downloadAttachment(ref) }.ok()
            assertContentEquals(plain.getValue(ref.name), opened, "${ref.name} opens on this device")
        }
        assertNothingRefused(rig, from, "version restore")

        // Both stay: the live item names them now.
        rig.r.now += 2 * TrashFilesRig.DAY_MS
        val gone = rig.server.sweepAsTheServerDoes()
        for (ref in doc.attachments) {
            assertTrue(ref.id !in gone, "${ref.name} outlives the next sweep")
            assertContentEquals(plain.getValue(ref.name), rig.plainOnServer(ref), "${ref.name} still opens")
        }
    }

    /**
     * Green today, and must stay green: a file only the live item named is not lost by a version restore that does not
     * name it, since the version the restore replaced is kept and names it.
     */
    @Test
    fun guard_aFileOnlyTheLiveItemNamed_staysOnTheServer_namedByTheVersionTheRestoreReplaced() {
        val rig = TrashFilesRig()
        val first = rig.deviceCreates(TrashFiles.LOCKER, listOf(TrashFiles.PASSPORT))
        val x = first.itemId
        val firstRev = rig.r.server.itemRows.getValue(x).rev
        val passport = first.doc.attachments.single()
        val lease = rig.refFor(TrashFiles.LEASE)
        rig.deviceSaves(x, TrashFiles.LOCKER.copy(notes = "the lease added", attachments = listOf(passport, lease)), listOf(lease to TrashFiles.LEASE))

        val from = rig.server.trail.size
        assertIs<ItemResult.Ok<*>>(restore(rig, x, firstRev), "the version restore is done")
        rig.settle(1)
        val row = rig.r.server.itemRows.getValue(x)
        assertEquals(TrashFiles.LOCKER.notes, rig.open(row).notes, "the item holds the first version's text")
        assertEquals(listOf(passport.id), row.attachmentIds, "the restored item names the first version's file")
        assertNothingRefused(rig, from, "the live item's file")

        rig.r.now += 2 * TrashFilesRig.DAY_MS
        val gone = rig.server.sweepAsTheServerDoes()
        assertTrue(lease.id !in gone, "the lease is kept: the version the restore replaced names it")
        assertContentEquals(TrashFiles.LEASE.bytes, rig.plainOnServer(lease), "the lease still opens")
        assertContentEquals(TrashFiles.PASSPORT.bytes, runBlocking { rig.engine.downloadAttachment(rig.open(row).attachments.single()) }.ok(), "the passport opens")
    }

    /**
     * Green today, and must stay green: a version archived by a build that kept no file list names a file the server no
     * longer holds. Its restore never sends a put the server must refuse for it. It either lands naming every file of the
     * version the server still holds, and no other, or it does not land, says so, and leaves the item as it was.
     */
    @Test
    fun guard_aVersionNamingAFileTheServerNoLongerHolds_isNeverSentForTheServerToRefuse_andKeepsEveryFileItHolds() {
        val h = history()
        val rig = h.rig
        rig.server.forgetVersionFiles(h.itemId, h.secondRev)
        rig.r.now += 2 * TrashFilesRig.DAY_MS
        val swept = rig.server.sweepAsTheServerDoes()
        assertTrue(h.receipt.id in swept, "the receipt only that version named, with no file list, went at the sweep")

        val from = rig.server.trail.size
        val result = restore(rig, h.itemId, h.secondRev)
        rig.settle(1)
        assertNothingRefused(rig, from, "a file the server no longer holds")

        val row = rig.r.server.itemRows.getValue(h.itemId)
        if (row.rev == h.thirdRev) {
            assertIs<ItemResult.Failed>(result, "a restore that did not land says so")
        } else {
            val doc = rig.open(row)
            assertEquals(h.second.notes, doc.notes, "the item holds the restored version's text")
        }
        assertEquals(listOf(h.passport.id), row.attachmentIds, "the item names every file of the version the server holds, and none it no longer holds")
        val passport = assertNotNull(rig.open(row).attachments.singleOrNull(), "the passport is named")
        assertContentEquals(TrashFiles.PASSPORT.bytes, runBlocking { rig.engine.downloadAttachment(passport) }.ok(), "the passport opens")
    }

    // ==== controls: green today; a red control means the rig is wrong, not the product ====

    @Test
    fun control_restoringAVersionOfAnItemWithNoFiles_landsItsText() {
        val rig = TrashFilesRig()
        val first = rig.deviceCreates(TrashFiles.LOCKER, emptyList())
        val firstRev = rig.r.server.itemRows.getValue(first.itemId).rev
        rig.deviceSaves(first.itemId, TrashFiles.LOCKER.copy(notes = "changed later"))
        val from = rig.server.trail.size
        assertIs<ItemResult.Ok<*>>(restore(rig, first.itemId, firstRev))
        rig.settle(1)
        val row = rig.r.server.itemRows.getValue(first.itemId)
        assertEquals(TrashFiles.LOCKER.notes, rig.open(row).notes, "the item holds the first version's text")
        assertTrue(row.attachmentIds.isEmpty())
        assertNothingRefused(rig, from, "no files")
    }
}
