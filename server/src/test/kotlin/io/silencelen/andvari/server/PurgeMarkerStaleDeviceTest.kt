package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.websocket.close
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Delete forever" (`POST /items/{id}/purge`, spec 03 section 5.1) must reach every device of every member, also one
 * that last synced before it, and before the delete itself. It leaves a mark that a pull serves as a deletion with a
 * fresh rev (no content of the item at all), and it rings the bell for the vault's members. A put from a device that
 * still holds an older copy is then never stored as a live item: the item stays deleted for everyone.
 */
class PurgeMarkerStaleDeviceTest {

    @Test
    fun aDeviceThatLastSyncedBeforeTheDeleteForever_getsTheMarkInItsNextPull_withAFreshRev_andTheBellRings() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val beforeDelete = pull(bob, 0).also { assertTrue(it.rowOf(x)?.deleted == false, "bob's device holds the item, live") }.rev
        val deletedRev = delete(alice, v.vaultId, x, created)
        val afterDelete = pull(bob, beforeDelete).also { assertTrue(it.rowOf(x)?.deleted == true, "a device that synced now sees the delete") }.rev
        val bell = socket(bob)

        val purgeRev = deleteForever(alice, x)

        for ((what, since) in listOf("bob's device that last synced before the delete" to beforeDelete, "bob's device that last synced after the delete" to afterDelete)) {
            val mark = assertNotNull(pull(bob, since).rowOf(x), "$what: its next pull carries the mark of the deletion forever")
            assertNoContent(mark, what)
            assertEquals(v.vaultId, mark.vaultId, "$what: the mark names the item's vault")
            assertTrue(mark.rev > deletedRev && mark.rev > afterDelete, "$what: the mark has a fresh rev, above the delete's and the device's cursor")
            assertEquals(purgeRev, mark.rev, "$what: the rev the deletion forever answered")
        }
        bell.expectBell(purgeRev, "the deletion forever rings the bell for the vault's members")
        assertNull(pull(bob, purgeRev).rowOf(x), "a device that synced after the deletion forever gets nothing more")
        bell.close()
    }

    @Test
    fun theMark_carriesNoContent_noFileIds_noBlob_andNoVersions() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val file = send(alice, v.vaultId, x)
        val created = save(alice, v.vaultId, x, base = 0, blob = "Rmlyc3Q", files = listOf(file))
        val edited = save(alice, v.vaultId, x, base = created, blob = "U2Vj", files = listOf(file))
        val beforeDelete = pull(bob, 0).also { assertEquals(listOf(file), it.rowOf(x)?.attachmentIds, "bob's device holds the item and its file id") }.rev
        delete(alice, v.vaultId, x, edited)
        deleteForever(alice, x)

        val mark = assertNotNull(pull(bob, beforeDelete).rowOf(x), "bob's next pull carries the mark")
        assertNoContent(mark, "the mark in a pull")
        storedRow(x)?.let { assertNoContent(it, "whatever the server keeps in the item row") }
        assertEquals(0L, versionsKept(x), "no earlier version of the item is kept")
        val versions = c.call(HttpMethod.Get, "/api/v1/items/$x/versions", token = bob.token)
        if (versions.status.value == 200) {
            assertTrue(versions.bodyAsText().contains("\"versions\":[]"), "no version is served: ${versions.bodyAsText()}")
        } else {
            assertEquals(403, versions.status.value, versions.bodyAsText())
            assertEquals("no_grant", versions.errorCode())
        }
    }

    @Test
    fun aPutFromADeviceThatSawTheItemBeforeTheDeleteForever_isNotStoredAsLive_forAnyone() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val beforeDelete = pull(bob, 0).rev
        val deletedRev = delete(alice, v.vaultId, x, created)
        val purgeRev = deleteForever(alice, x)
        assertTrue(beforeDelete < purgeRev)

        // Bob's device that last synced before the delete still shows the item and saves an edit of it.
        val mutation = uuid()
        val edit = put(bob, v.vaultId, x, base = created, blob = "RWRpdA", mutationId = mutation)
        assertEquals(PurgeMarkerSeam.stalePutStatus, edit.status, "a put over an item deleted forever is not stored as live: ${edit.reason}")
        assertEquals(PurgeMarkerSeam.stalePutReason, edit.reason)
        edit.serverItem?.let { assertNoContent(it, "the item the answer carries") }
        assertNotLiveForAnyone(x, purgeRev, "after the stale edit")

        // Its answer was lost; the device sends the same mutation again.
        val again = put(bob, v.vaultId, x, base = created, blob = "RWRpdA", mutationId = mutation)
        assertEquals(edit.status, again.status, "the same mutation again: the same answer")
        assertEquals(edit.reason, again.reason)
        assertNotLiveForAnyone(x, purgeRev, "after the same edit sent again")

        // Bob's device that saw the delete puts the item back from its own trash copy.
        val back = put(bob, v.vaultId, x, base = deletedRev, blob = "QmFjaw")
        assertEquals(PurgeMarkerSeam.stalePutStatus, back.status, "a put from a copy of the trashed item does not bring it back")
        assertEquals(PurgeMarkerSeam.stalePutReason, back.reason)
        assertNotLiveForAnyone(x, purgeRev, "after the put from the trash copy")

        // The owner's own device that last synced before the delete.
        val own = put(alice, v.vaultId, x, base = created, blob = "T3du")
        assertEquals(PurgeMarkerSeam.stalePutStatus, own.status, "the owner's stale device neither")
        assertNotLiveForAnyone(x, purgeRev, "after the owner's stale edit")
    }
}
