package io.silencelen.andvari.server

import io.silencelen.andvari.core.trust.LogEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The mark "Delete forever" leaves (spec 03 section 5.1) is kept for as long as its vault, not only until the changes
 * fence passes it. Each case runs the server past the age at which the fence covers the mark, with saves going on, and
 * then reaches the item along a road the fence does not guard: a grant that comes back, a push sent before the pull, and
 * a full pull. On none of them does the item come back live.
 */
class PurgeMarkerKeptTest {
    private val day = Clock.DAY_MS
    private val hour = Clock.HOUR_MS

    /** Live past the old prune age of a mark taken at [purgeAt], with a save near the end so the fence moves past it. */
    private suspend fun PurgeMarkerWorld.pastTheFence(owner: Me, vaultId: String, purgeAt: Long, purgeRev: Long) {
        liveUntil(purgeAt + 30 * day + 12 * hour)
        save(owner, vaultId, uuid(), base = 0)
        liveUntil(purgeAt + 31 * day)
        assertEquals(410, pullAnswer(owner, purgeRev - 1).status.value, "a cursor just below the mark meets the fence: the server is past the old prune age")
    }

    @Test
    fun aGrantThatComesBackResendsAHeldBackEditOfAnItemDeletedForever_pastTheFence_theItemIsNotStoredLive() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val held = pull(bob, 0).also { assertTrue(it.rowOf(x)?.deleted == false, "bob's device holds the item, live") }.rev
        // Bob's edit of the item is held back on his device: his access is taken away before it is sent.
        v.remove(bob)
        delete(alice, v.vaultId, x, created)
        val purgeAt = clock.now()
        val purgeRev = deleteForever(alice, x)
        // Bob's device keeps syncing, so its cursor never falls behind the fence.
        var cursor = pull(bob, held).also { assertTrue(v.vaultId in it.removedGrants, "bob's pull names the vault as removed") }.rev
        liveUntil(purgeAt + 15 * day)
        cursor = pull(bob, cursor).rev
        liveUntil(purgeAt + 30 * day + 12 * hour)
        save(alice, v.vaultId, uuid(), base = 0)
        cursor = pull(bob, cursor).rev
        liveUntil(purgeAt + 31 * day)
        assertEquals(410, pullAnswer(alice, purgeRev - 1).status.value, "a cursor just below the mark meets the fence: the server is past the old prune age")

        v.add(bob)
        val back = pull(bob, cursor)
        val since = globalRev()
        val r = put(bob, v.vaultId, x, base = created, blob = "QUJE")

        assertEquals(PurgeMarkerSeam.stalePutStatus, r.status, "the held-back edit of an item deleted forever is not stored: ${r.reason}")
        assertEquals(PurgeMarkerSeam.stalePutReason, r.reason)
        assertNotLiveForAnyone(x, since, "after the grant came back")
        val mark = assertNotNull(back.rowOf(x), "the pull after the grant came back carries the mark")
        assertNoContent(mark, "the mark after the grant came back")
        assertEquals(purgeRev, mark.rev, "the mark keeps the rev the deletion forever answered")
    }

    @Test
    fun aDeviceFarBehindPushesItsQueuedEditBeforeItPulls_pastTheFence_theItemIsNotStoredLive() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val held = pull(bob, 0).also { assertTrue(it.rowOf(x)?.deleted == false, "bob's device holds the item, live") }.rev
        // Bob's device is offline with an edit of the item in its queue while alice deletes the item forever.
        delete(alice, v.vaultId, x, created)
        val purgeAt = clock.now()
        val purgeRev = deleteForever(alice, x)
        pastTheFence(alice, v.vaultId, purgeAt, purgeRev)

        // Back online, the device sends its queue before it pulls.
        val since = globalRev()
        val r = put(bob, v.vaultId, x, base = created, blob = "QUJE")

        assertEquals(PurgeMarkerSeam.stalePutStatus, r.status, "the queued edit of an item deleted forever is not stored: ${r.reason}")
        assertEquals(PurgeMarkerSeam.stalePutReason, r.reason)
        assertEquals(410, pullAnswer(bob, held).status.value, "only then does the device's pull meet the fence")
        assertNotLiveForAnyone(x, since, "after the push from behind the fence")
    }

    @Test
    fun aFullPullAfterTheDeleteForever_pastTheFence_carriesTheMark() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val held = pull(bob, 0).also { assertTrue(it.rowOf(x)?.deleted == false, "bob's device holds the item, live") }.rev
        delete(alice, v.vaultId, x, created)
        val purgeAt = clock.now()
        val purgeRev = deleteForever(alice, x)
        pastTheFence(alice, v.vaultId, purgeAt, purgeRev)
        assertEquals(410, pullAnswer(bob, held).status.value, "bob's device is behind the fence: it starts again from a full pull")

        val full = pull(bob, 0)

        val mark = assertNotNull(full.rowOf(x), "the full pull carries the mark of the deletion forever")
        assertNoContent(mark, "the mark in a full pull")
        assertEquals(purgeRev, mark.rev, "the mark keeps the rev the deletion forever answered")
        assertEquals(v.vaultId, mark.vaultId, "the mark names the item's vault")
        val carol = member("carol@example.com")
        assertNull(pull(carol, 0).rowOf(x), "a full pull of someone outside the vault carries no mark")
    }

    /**
     * The mark goes with its vault's purge: the owner deletes a shared vault that holds a mark, and once the janitor has
     * run past the vault's grace, no mark of that vault is kept. A mark in another vault stays.
     */
    @Test
    fun aSharedVaultsPurgeAfterItsGrace_dropsItsMarks_andOnlyItsOwn() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val other = sharedVault(alice)
        val x = uuid()
        delete(alice, v.vaultId, x, save(alice, v.vaultId, x, base = 0))
        deleteForever(alice, x)
        val y = uuid()
        delete(alice, other.vaultId, y, save(alice, other.vaultId, y, base = 0))
        deleteForever(alice, y)
        assertTrue(PurgeMarkerSeam.markerStored(s, x), "the vault holds the mark before it is deleted")

        v.ok(v.owner, LogEntry.Delete(v.vaultId, v.next, v.head, v.owner.userId, v.at, b16()))
        liveUntil(clock.now() + s.config.vaultGraceMs + day)

        assertNotNull(s.db.read { c -> c.queryOne("SELECT purgedAt FROM vaults WHERE vaultId=?", v.vaultId) { it.longOrNull("purgedAt") } }, "the janitor purged the vault")
        assertFalse(PurgeMarkerSeam.markerStored(s, x), "the vault's purge dropped its mark")
        assertEquals(0L, s.db.read { c -> c.count("SELECT COUNT(*) FROM item_purges WHERE vaultId=?", v.vaultId) }, "no mark of the purged vault is kept")
        assertTrue(PurgeMarkerSeam.markerStored(s, y), "a mark in another vault stays")
    }
}
