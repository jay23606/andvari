package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The count stays exact through every write that keeps a version: an update (the version before it is kept), the
 * restore of an earlier version (a put of the old content, which keeps the one it replaces), a put from a device that
 * had not seen the last change, a move to the trash, a restore from the trash, and the eviction of the oldest version
 * past the ten kept per item. Each copy the server stores counts once, nothing counts twice, nothing is ever negative,
 * and the count read after a restart of the server is the count read before it.
 */
class QuotaVersionsExactTest {
    @Test
    fun updatesVersionRestoresAndRestoresFromTheTrash_keepTheCountExact() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        val x = uuid()
        val first = save(a, pv, x, 0, text('A', 100))
        assertCount(a, 100, "one item")

        val second = save(a, pv, x, first, text('B', 150))
        assertCount(a, 100L + 150, "an update keeps the version before it")

        val oldContent = keptVersionsOf(x).single().let { v -> s.db.read { db -> db.queryOne("SELECT blob FROM item_versions WHERE itemId=? AND rev=?", x, v.rev) { it.getString(1) } } }!!
        save(a, pv, x, second, oldContent)
        assertCount(a, 100L + 150 + 100, "restoring the earlier version keeps the one it replaces")

        val stale = put(a, pv, x, first, text('C', 50))
        assertEquals(MutationStatus.CONFLICT, stale.status, "a put from a device that had not seen the last change: ${stale.reason}")
        assertCount(a, 100L + 150 + 100 + 50, "the stale put keeps the version it displaced")

        delete(a, pv, x, stale.newItemRev!!)
        assertCount(a, 100L + 150 + 100 + 50, "a move to the trash keeps the item's last content as a version")

        val back = restore(a, x, text('D', 70))
        assertEquals(200, back.status.value, "the restore from the trash is taken")
        assertCount(a, 100L + 150 + 100 + 50 + 70, "a restore adds its blob; the versions stay")

        // Past the ten versions kept per item, each update evicts the oldest: the count follows exactly.
        val y = uuid()
        var rev = save(a, pv, y, 0, text('E', 10))
        repeat(12) { i -> rev = save(a, pv, y, rev, text('F' + i % 3, 10)) }
        assertEquals(Items.VERSIONS_KEPT, keptVersionsOf(y).size, "y keeps ten versions")
        assertCount(a, 470 + 10 + 10L * Items.VERSIONS_KEPT, "y counts its live content and its ten kept versions, not the evicted ones")

        // Everything deleted forever: the count is exactly nothing, never below.
        delete(a, pv, y, rev)
        assertEquals(200, deleteForever(a, y).status.value)
        val xNow = storedRow(x)!!
        delete(a, pv, x, xNow.rev)
        assertEquals(200, deleteForever(a, x).status.value)
        assertCount(a, 0, "nothing left")
    }

    /**
     * A server is stopped and another started on the same files: the count the second reads, the meter the account is
     * told and the operator's row equal those before the restart, and the test's own recount.
     */
    @Test
    fun theCountReadAfterARestart_equalsTheCountBefore() {
        val dir = TestKit.tempDir()
        val clock = MutableClock(QuotaVersionsWorld.START)
        lateinit var op: Me
        lateinit var a: Me
        var expected = 0L
        quotaVersionsRun(dir, clock, null) {
            op = this.op
            a = member("a@example.com")
            val pv = a.personalVaultId
            val x = uuid()
            val y = uuid()
            val xFirst = save(a, pv, x, 0, text('A', 300))
            save(a, pv, x, xFirst, text('B', 200))
            val yRev = save(a, pv, y, 0, text('C', 500))
            delete(a, pv, y, yRev)
            val (up, _) = send(a, pv, x, 64)
            assertEquals(200, up.status.value, "the upload is taken")
            expected = 300L + 200 + 500 + 64
            assertCount(a, expected, "before the restart")
            assertEquals(told(a), operatorTold(a), "the operator's row before the restart")
        }
        quotaVersionsRun(dir, clock, op) {
            adopt(a)
            assertCount(a, expected, "after the restart")
            assertEquals(told(a), operatorTold(a), "the operator's row after the restart")
        }
    }
}
