package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Filling the trash is no way around the storage limit. A member who fills its storage, moves everything to the trash
 * and writes again must meet the limit, because what it moved to the trash is still stored. The refusal is the one the
 * quota already has (`quota_exceeded`), and a refused write leaves nothing behind.
 */
class QuotaVersionsRefusalTest {
    /**
     * Fill to the limit with six items, delete all six, write two more: the second lands exactly on the limit and is
     * taken; one more character is refused with `quota_exceeded`, and that push writes nothing (no item row, no kept
     * version, no file, no journal row, no rev).
     */
    @Test
    fun deleteAndWriteAgain_isRefusedAtTheLimit_andTheRefusedPushWritesNothing() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        setAccountBytes(a, 8_000)
        val limit = limitOf(a)
        val n = limit / 8
        assertTrue(n >= 10, "the limit leaves room for eight items of ten characters or more")

        val first = (1..6).map { uuid() }
        val revs = first.associateWith { id -> save(a, pv, id, 0, text('A', n)) }
        assertCount(a, 6 * n, "six items")

        val deletes = push(a, *first.map { id -> deleteJson(pv, id, revs.getValue(id)) }.toTypedArray())
        assertEquals(List(6) { MutationStatus.APPLIED }, deletes.map { it.status }, "every delete is taken")
        assertCount(a, 6 * n, "all six in the trash: a delete gives no bytes back")

        save(a, pv, uuid(), 0, text('B', n))
        save(a, pv, uuid(), 0, text('B', n))
        assertCount(a, 8 * n, "two more items")

        val over = limit - 8 * n + 1
        val before = snapshot()
        val journal = journalRows()
        val refusedId = uuid()
        assertQuotaRefused(put(a, pv, refusedId, 0, text('C', over)), "one character past the limit")
        assertUnchanged(before, "after the refused push")
        assertNull(storedRow(refusedId), "the refused item has no row")
        assertEquals(journal, journalRows(), "a refused put is not journaled")
        assertTrue("\"$refusedId\"" !in syncText(a), "a pull does not carry the refused item")
        assertCount(a, 8 * n, "after the refused push")
    }

    /**
     * At the limit, with half of it in the trash: a restore from the trash and a file upload, the two single-request
     * writes that add bytes, are refused with `413 quota_exceeded` and leave nothing behind.
     */
    @Test
    fun atTheLimitWithItemsInTheTrash_aRestoreAndAnUploadAreRefused_andLeaveNothing() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        setAccountBytes(a, 4_000)
        val limit = limitOf(a)
        val half = limit / 2
        val x = uuid()
        val y = uuid()
        val xRev = save(a, pv, x, 0, text('A', half))
        save(a, pv, y, 0, text('B', limit - half))
        assertCount(a, limit, "two items, exactly at the limit")

        delete(a, pv, x, xRev)
        assertCount(a, limit, "one of them in the trash")

        val before = snapshot()
        assertQuotaRefused(restore(a, x, text('A', 1)), "a restore of one character")
        assertUnchanged(before, "after the refused restore")
        assertTrue(storedRow(x)!!.deleted, "the item is still in the trash")

        val (up, fileId) = send(a, pv, uuid(), 64)
        assertQuotaRefused(up, "an upload of 64 bytes")
        assertUnchanged(before, "after the refused upload")
        assertTrue(s.db.read { db -> s.attachments.rowById(db, fileId) } == null, "the refused upload has no row")
        assertCount(a, limit, "after both refusals")
    }

    /**
     * A writer in someone else's shared vault deletes and writes again: the history it leaves counts against the vault's
     * owner, so the owner's limit refuses it, while the writer's own storage is untouched and still takes its own writes.
     */
    @Test
    fun aWriterWhoDeletesAndWritesAgainInAnOwnersVault_meetsTheOwnersLimit() = quotaVersionsTest {
        val owner = member("owner@example.com")
        val writer = member("writer@example.com")
        val v = sharedVault(owner, writer)
        setAccountBytes(owner, 6_000)
        val limit = limitOf(owner)
        val n = limit / 4

        val ids = (1..4).map { uuid() }
        val revs = ids.associateWith { id -> save(writer, v, id, 0, text('W', n)) }
        for (id in ids) delete(writer, v, id, revs.getValue(id))
        assertCount(owner, 4 * n, "the writer's items, all in the trash, still count on the owner")
        assertCount(writer, 0, "and nothing on the writer")

        val before = snapshot()
        assertQuotaRefused(put(writer, v, uuid(), 0, text('W', limit - 4 * n + 1)), "the writer's next item past the owner's limit")
        assertUnchanged(before, "after the refused push")
        save(writer, writer.personalVaultId, uuid(), 0, text('M', n))
        assertCount(writer, n, "the writer's own vault takes its own write")
        assertCount(owner, 4 * n, "the owner's count did not move")
    }
}
