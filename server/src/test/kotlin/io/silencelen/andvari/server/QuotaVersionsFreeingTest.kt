package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A person at or over the limit can always free space. Moving to the trash, "Delete forever" and the 30-day cleanup of
 * the trash are never refused because of the quota, and each lowers the count by exactly the bytes it removes: no
 * more, no less.
 */
class QuotaVersionsFreeingTest {
    /**
     * With the limit lowered far below what is stored: a delete is taken (alone, and in the same push as a refused new
     * item), "Delete forever" is taken, and the count falls by exactly the blob lengths each removes, down to nothing.
     */
    @Test
    fun overTheLimit_deletesAndDeleteForeverAreTaken_andEachLowersTheCountByExactlyWhatItRemoves() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        val x = uuid()
        val y = uuid()
        val xFirst = save(a, pv, x, 0, text('A', 1_000))
        val xRev = save(a, pv, x, xFirst, text('B', 1_500))
        val yRev = save(a, pv, y, 0, text('C', 700))
        assertCount(a, 1_000L + 1_500 + 700, "an item with one kept version, and another item")

        setAccountBytes(a, 1)
        assertTrue(limitOf(a) < 3_200, "the limit is now below what is stored")

        delete(a, pv, x, xRev)
        assertCount(a, 3_200, "over the limit, a delete is taken and gives no bytes back")

        val mixed = push(a, putJson(pv, uuid(), 0, text('D', 10)), deleteJson(pv, y, yRev))
        assertQuotaRefused(mixed[0], "the new item in the mixed push")
        assertEquals(MutationStatus.APPLIED, mixed[1].status, "the delete in the same push is taken: ${mixed[1].reason}")
        assertCount(a, 3_200, "both items in the trash")

        val gone = deleteForever(a, x)
        assertEquals(200, gone.status.value, "over the limit, delete forever is taken")
        assertNull(storedRow(x), "the item deleted forever has no row")
        assertEquals(emptyList(), keptVersionsOf(x), "and no kept version")
        assertCount(a, 3_200L - 2_500, "delete forever lowers the count by exactly the two versions it removed")

        assertEquals(200, deleteForever(a, y).status.value, "emptying the rest of the trash is taken")
        assertCount(a, 0, "an empty trash and no item: nothing is counted, and never below nothing")
    }

    /**
     * The daily janitor removes an item 30 days after it went to the trash, with every version it kept. The count falls
     * by exactly those bytes, also for an owner over its limit; an item that stays live keeps its versions and their
     * count.
     */
    @Test
    fun theThirtyDayCleanup_lowersTheCountByExactlyTheTrashedItemsVersions_overTheLimitToo() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        val x = uuid()
        val y = uuid()
        val xFirst = save(a, pv, x, 0, text('A', 1_000))
        val xRev = save(a, pv, x, xFirst, text('B', 600))
        delete(a, pv, x, xRev)
        val yFirst = save(a, pv, y, 0, text('C', 400))
        save(a, pv, y, yFirst, text('D', 300))
        val deletedAt = clock.now()
        assertCount(a, 1_000L + 600 + 400 + 300, "an item in the trash with two versions, and a live item with one")

        setAccountBytes(a, 1)
        liveUntil(deletedAt + 29 * Clock.DAY_MS)
        assertTrue(storedRow(x)!!.deleted, "after 29 days the item is still in the trash")
        assertCount(a, 2_300, "after 29 days nothing has been removed")

        liveUntil(deletedAt + 31 * Clock.DAY_MS + Clock.HOUR_MS)
        assertNull(storedRow(x), "after 31 days the janitor has removed the item")
        assertEquals(emptyList(), keptVersionsOf(x), "with its kept versions")
        assertEquals(1, keptVersionsOf(y).size, "the live item keeps its version")
        assertCount(a, 400L + 300, "the cleanup lowered the count by exactly the trashed item's versions")
    }
}
