package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A push that would pass the limit never costs the person a live item, or the newest kept version of any item (the
 * copy a restore from the trash or a "previous version" rests on). Either the push is refused and nothing is removed,
 * or (where the change makes room by removing the oldest kept versions first) only older versions of an item that keeps
 * a newer one are removed, oldest first, and only when that makes room.
 *
 * The storage, in units of a twentieth of the limit: item x live (2) with three kept versions (2 each), the oldest two
 * of which are older than another kept version of x; item y in the trash with its one kept version (2); item z live
 * (4). That is 14 units stored, 4 of them in versions that are not the newest of their item.
 */
class QuotaVersionsPruningTest {
    private class Setup(val x: String, val y: String, val z: String, val unit: Long, val limit: Long)

    private suspend fun QuotaVersionsWorld.fill(a: Me): Setup {
        val pv = a.personalVaultId
        setAccountBytes(a, 20_000)
        val limit = limitOf(a)
        val u = limit / 20
        assertTrue(u >= 20, "a unit of at least 20 characters, so that 21 units pass the limit")
        val x = uuid()
        val y = uuid()
        val z = uuid()
        var rev = save(a, pv, x, 0, text('P', 2 * u))
        for (ch in listOf('Q', 'R', 'S')) rev = save(a, pv, x, rev, text(ch, 2 * u))
        val yRev = save(a, pv, y, 0, text('T', 2 * u))
        delete(a, pv, y, yRev)
        save(a, pv, z, 0, text('U', 4 * u))
        assertEquals(3, keptVersionsOf(x).size, "x keeps three versions")
        assertEquals(1, keptVersionsOf(y).size, "y keeps its one version in the trash")
        assertCount(a, 14 * u, "fourteen units stored")
        return Setup(x, y, z, u, limit)
    }

    /**
     * A new item of 7 units: 21 units would pass the limit. Refused, with nothing removed; or (pruning) taken after
     * removing only the oldest versions of x, never its newest, never y's, never a live item, and the count then exact
     * and within the limit.
     */
    @Test
    fun aPushPastTheLimit_neverCostsALiveItemOrTheNewestKeptVersionOfAnyItem() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        val set = fill(a)
        val u = set.unit
        val before = snapshot()
        val versionsBefore = keptVersions()
        val newest = listOf(set.x, set.y).associateWith { id -> keptVersionsOf(id).last() }
        val liveX = storedRow(set.x)!!.blob
        val liveZ = storedRow(set.z)!!.blob
        val w = uuid()

        val r = put(a, pv, w, 0, text('W', 7 * u))
        if (!QuotaVersionsSeam.makesRoomByPruning) {
            assertQuotaRefused(r, "a push that would pass the limit")
            assertUnchanged(before, "after the refused push")
            assertNull(storedRow(w), "the refused item has no row")
            assertCount(a, 14 * u, "after the refused push")
        } else {
            assertEquals(MutationStatus.APPLIED, r.status, "the push is taken once room is made: ${r.reason}")
            val removed = versionsBefore - keptVersions()
            val olderOfX = versionsBefore.filter { it.itemId == set.x }.sortedBy { it.rev }.dropLast(1)
            assertTrue(removed.isNotEmpty(), "room was made by removing kept versions")
            assertTrue(olderOfX.containsAll(removed), "only versions of x older than its newest were removed: $removed")
            assertEquals(olderOfX.take(removed.size).toSet(), removed, "the oldest first")
            for ((id, v) in newest) assertTrue(v in keptVersions(), "the newest kept version of $id stays")
            assertEquals(liveX, storedRow(set.x)!!.blob, "the live item x keeps its content")
            assertEquals(liveZ, storedRow(set.z)!!.blob, "the live item z keeps its content")
            assertTrue(storedRow(set.y)!!.deleted, "y is still in the trash")
            val now = stored(a)
            assertEquals(14 * u - removed.sumOf { it.length } + 7 * u, now, "the test's own recount")
            assertTrue(now <= set.limit, "the count is within the limit after the push")
            assertCount(a, now, "after the push")
        }
    }

    /**
     * A new item of 12 units: even with every version that is not the newest of its item removed, 22 units would pass
     * the limit. The push is refused and nothing at all is removed. (Counting live bytes alone, 18 units, it would fit.)
     */
    @Test
    fun whenRemovingOlderVersionsCouldNotMakeRoom_thePushIsRefused_andNothingIsRemoved() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        val set = fill(a)
        val before = snapshot()
        val w = uuid()
        assertQuotaRefused(put(a, pv, w, 0, text('W', 12 * set.unit)), "a push that no removal of older versions makes fit")
        assertUnchanged(before, "after the refused push")
        assertNull(storedRow(w), "the refused item has no row")
        assertCount(a, 14 * set.unit, "after the refused push")
    }
}
