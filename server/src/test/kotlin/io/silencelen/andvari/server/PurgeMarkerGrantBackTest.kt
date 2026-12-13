package io.silencelen.andvari.server

import io.silencelen.andvari.core.trust.LogEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The mark "Delete forever" leaves (spec 03 section 5.1) as a pull serves it when the member's grant came back, and when
 * the item's row is live again on the server. A grant renewed after the device's cursor serves the vault's whole held
 * state, the marks of deletions forever made before that cursor included, so a device that still holds the item drops
 * it. A mark whose item has a row in the server's items is not served: the row is what the item is.
 */
class PurgeMarkerGrantBackTest {

    @Test
    fun aDeviceWhoseGrantWasRevokedAndRenewed_getsTheMarkOfADeleteForeverMadeBeforeItsCursor() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val held = pull(bob, 0).also { assertTrue(it.rowOf(x)?.deleted == false, "bob's device holds the item, live") }.rev
        delete(alice, v.vaultId, x, created)
        val purgeRev = deleteForever(alice, x)
        val deleteId = b16()
        v.ok(alice, LogEntry.Delete(v.vaultId, v.next, v.head, alice.userId, v.at, deleteId))
        val revoked = pull(bob, held)
        assertTrue(v.vaultId in revoked.removedGrants, "bob's pull after the vault's delete names the vault as removed")
        assertNull(revoked.rowOf(x), "no mark is served while the grant is revoked")
        assertTrue(revoked.rev > purgeRev, "the device's cursor is now past the mark")
        v.ok(alice, LogEntry.Restore(v.vaultId, v.next, v.head, alice.userId, v.at, deleteId))

        val back = pull(bob, revoked.rev)

        val mark = assertNotNull(back.rowOf(x), "the pull after the restore carries the mark of the deletion forever")
        assertNoContent(mark, "the mark after the restore")
        assertEquals(v.vaultId, mark.vaultId, "the mark names the item's vault")
        assertEquals(purgeRev, mark.rev, "the mark keeps the rev the deletion forever answered")
        assertNoContent(assertNotNull(pull(bob, 0).rowOf(x), "a full pull after the restore carries the mark too"), "the mark in a full pull")
    }

    @Test
    fun aMarkWhoseItemHasALiveRowAgain_isNotServed_andTheLiveRowIs() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val held = pull(bob, 0).also { assertTrue(it.rowOf(x)?.deleted == false, "bob's device holds the item, live") }.rev
        delete(alice, v.vaultId, x, created)
        val purgeRev = deleteForever(alice, x)
        // A server of the version before has no mark check in its put: it inserts the item as its put route does.
        val liveRev = s.db.tx { db ->
            val now = clock.now()
            val rev = nextRev(db, "item", x, v.vaultId, now)
            db.exec(
                "INSERT INTO items(itemId,vaultId,rev,createdAt,updatedAt,deleted,conflict,formatVersion,attachmentIds,blob,blobSize) VALUES(?,?,?,?,?,0,0,?,?,?,?)",
                x, v.vaultId, rev, now, now, 2, encodeIds(emptyList()), "QUJD", 4L,
            )
            rev
        }
        assertTrue(liveRev > purgeRev, "the live row is newer than the mark")

        val rows = pull(bob, held).items.filter { it.itemId == x }

        assertEquals(listOf(liveRev to false), rows.map { it.rev to it.deleted }, "only the live row is served, no mark beside it")
        assertEquals("QUJD", rows.single().blob, "the live row carries its content")
    }
}
