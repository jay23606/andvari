package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The mark "Delete forever" leaves is kept as long as its vault: the janitor never removes it with the other item
 * tombstones, and only the vault's own purge drops it. No device misses it: a device's next pull carries it, and a device
 * whose cursor is older than the retention is answered `410 resync_required` (the existing fence) and starts again from a
 * full pull, which carries the mark too, with no content.
 *
 * The retention of the plain tombstone counts from the move into the trash; the mark does not expire: an item can sit in
 * the trash for 29 days before it is deleted forever, and its mark must still reach a device that synced in between, and
 * a device that comes back long after.
 */
class PurgeMarkerRetentionTest {
    private val day = Clock.DAY_MS
    private val hour = Clock.HOUR_MS

    @Test
    fun theMarkIsKeptAsLongAsItsVault_andAnOldCursorIsAnswered410_andAFullPullCarriesIt() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val start = clock.now()
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val beforeDelete = pull(bob, 0).rev
        delete(alice, v.vaultId, x, created)

        // The item sits in the trash. Half a day before it is deleted forever, another save; one of bob's devices syncs
        // then: it saw the delete and that save.
        liveUntil(start + 28 * day + 12 * hour)
        save(alice, v.vaultId, uuid(), base = 0)
        val afterDelete = pull(bob, beforeDelete).also { assertTrue(it.rowOf(x)?.deleted == true) }.rev
        liveUntil(start + 29 * day)
        assertFalse(PurgeMarkerSeam.markerStored(s, x), "a plain tombstone is not the mark of a deletion forever")

        val purgeRev = deleteForever(alice, x)
        assertNotNull(pull(bob, afterDelete).rowOf(x), "the deletion forever is served to a device that synced before it")
        assertTrue(PurgeMarkerSeam.markerStored(s, x), "the server keeps the mark")

        // Two days later the move into the trash is past the 30 days, the deletion forever is not.
        liveUntil(start + 31 * day)
        assertTrue(PurgeMarkerSeam.markerStored(s, x), "31 days after the delete, 2 after the deletion forever: the mark is kept")
        val next = pullAnswer(bob, afterDelete)
        if (next.status.value != 410) {
            assertEquals(200, next.status.value, next.bodyAsText().take(300))
            val mark = assertNotNull(pull(bob, afterDelete).rowOf(x), "a device whose cursor the fence still allows must get the mark, not an empty answer")
            assertNoContent(mark, "the mark two days after the deletion forever")
            assertEquals(purgeRev, mark.rev)
        }
        assertEquals(410, pullAnswer(bob, beforeDelete).status.value, "a cursor from before the delete, 31 days old: the fence")

        // 30 days after the deletion forever, with saves going on: the janitor has run, the mark is still kept, and the
        // fence passes the old cursors.
        liveUntil(start + 59 * day + 12 * hour)
        save(alice, v.vaultId, uuid(), base = 0)
        liveUntil(start + 60 * day)
        assertTrue(PurgeMarkerSeam.markerStored(s, x), "31 days after the deletion forever the mark is still kept")
        val gone = pullAnswer(bob, afterDelete)
        assertEquals(410, gone.status.value, "the device that synced before the deletion forever, its cursor now older than the retention: ${gone.bodyAsText().take(300)}")
        assertEquals("resync_required", gone.errorCode())
        assertEquals(410, pullAnswer(bob, beforeDelete).status.value, "and the device from before the delete")
        for ((who, name) in listOf(alice to "alice", bob to "bob")) {
            val full = assertNotNull(pull(who, 0).rowOf(x), "$name's full pull carries the mark, so a device starting again learns the deletion forever")
            assertNoContent(full, "the mark in $name's full pull")
            assertEquals(purgeRev, full.rev)
        }
        assertNull(storedRow(x), "no item row is left")
    }
}
