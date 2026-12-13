package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.trust.MemberRole
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Guards, green before and after the change. Counting history adds nothing where there is no history, and harmless
 * wrong writes (refused, denied, stale or aimed at nothing) change no count and store nothing.
 */
class QuotaVersionsControlTest {
    /** Items that were never changed or deleted, and one file: the count is their blob lengths and the file's size, as before. */
    @Test
    fun withNoKeptVersions_theCountIsTheLiveItemsAndTheFiles_asBefore() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        save(a, pv, uuid(), 0, text('A', 120))
        save(a, pv, uuid(), 0, text('B', 80))
        val (up, _) = send(a, pv, uuid(), 64)
        assertEquals(200, up.status.value, "the upload is taken")
        assertEquals(emptySet(), keptVersions(), "no version is kept")
        assertCount(a, 120L + 80 + 64, "two items and a file")
    }

    /**
     * With history stored: a reader's put and delete (denied), a delete of an item that never existed, a put larger than
     * an item may be, a restore and a "Delete forever" of a live item (both refused as not in the trash), and a delete from
     * a device that had not seen the last change (a conflict). None of them stores anything or moves any count.
     */
    @Test
    fun harmlessWrongWrites_storeNothingAndMoveNoCount() = quotaVersionsTest(TestKit.config(itemMaxBytes = 5_000)) {
        val owner = member("owner@example.com")
        val reader = member("reader@example.com")
        val v = sharedVault(owner, reader, role = MemberRole.READER)
        val x = uuid()
        val first = save(owner, v, x, 0, text('A', 300))
        val live = save(owner, v, x, first, text('B', 200))
        val y = uuid()
        delete(owner, v, y, save(owner, v, y, 0, text('C', 100)))
        val ownerBefore = counted(owner)
        val readerBefore = counted(reader)
        val before = snapshot()

        assertEquals(MutationStatus.DENIED, put(reader, v, uuid(), 0, text('R', 10)).status, "a reader's put")
        assertEquals(MutationStatus.DENIED, push(reader, deleteJson(v, x, live)).single().status, "a reader's delete")
        assertEquals(MutationStatus.APPLIED, push(owner, deleteJson(v, uuid(), 0)).single().status, "a delete of an item that never existed")
        val big = put(owner, v, uuid(), 0, text('D', 5_001))
        assertEquals(MutationStatus.REJECTED, big.status, "a put larger than an item may be")
        assertEquals("item_too_large", big.reason)
        assertEquals(400, restore(owner, x, text('E', 10)).status.value, "a restore of a live item")
        assertEquals(400, deleteForever(owner, x).status.value, "delete forever of a live item")
        val stale = push(owner, deleteJson(v, x, first)).single()
        assertEquals(MutationStatus.CONFLICT, stale.status, "a delete from a device that had not seen the last change")

        assertUnchanged(before, "after the harmless wrong writes")
        assertEquals(ownerBefore, counted(owner), "the owner's count did not move")
        assertEquals(readerBefore, counted(reader), "the reader's count did not move")
    }
}
