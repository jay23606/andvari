package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Controls, green today, that the mark must leave as they are.
 *
 * - An ordinary move into the trash followed by an edit from a device that had not seen it: the edit wins (spec 03
 *   section 5), the item is live again for everyone, and the answer names the deletion it displaced. A plain tombstone is
 *   not the mark of a deletion forever.
 * - After "Delete forever": the trash lists nothing, a restore from the trash is refused and brings nothing back, and no
 *   earlier version is served.
 */
class PurgeMarkerControlTest {

    @Test
    fun anOrdinaryDelete_thenAnEditFromADeviceThatHadNotSeenIt_theEditWins_asToday() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val beforeDelete = pull(bob, 0).rev
        val deletedRev = delete(alice, v.vaultId, x, created)
        assertFalse(PurgeMarkerSeam.markerStored(s, x), "a move into the trash leaves a plain tombstone, not the mark")

        val edit = put(bob, v.vaultId, x, base = created, blob = "RWRpdA")
        assertEquals(MutationStatus.CONFLICT, edit.status, "the edit over the delete is stored, answered as a conflict")
        val displaced = assertNotNull(edit.serverItem, "the answer names the deletion it displaced")
        assertTrue(displaced.deleted)
        assertEquals(deletedRev, displaced.rev)
        val row = assertNotNull(storedRow(x))
        assertFalse(row.deleted, "the item is live again")
        assertEquals("RWRpdA", row.blob)
        assertFalse(row.conflict, "a deletion leaves no version to copy: the row is not marked")
        assertEquals("RWRpdA", pull(alice, beforeDelete).rowOf(x)?.blob, "the owner's device gets the edit")
        assertFalse(PurgeMarkerSeam.markerStored(s, x))
    }

    @Test
    fun afterDeleteForever_theTrashListsNothing_aRestoreIsRefused_andNoVersionIsServed() = purgeMarkerTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val created = save(alice, v.vaultId, x, base = 0)
        val edited = save(bob, v.vaultId, x, base = created, blob = "RWRpdA")
        delete(bob, v.vaultId, x, edited)
        assertEquals(listOf(x), trash(alice), "in the trash")
        val purgeRev = deleteForever(alice, x)

        assertFalse(x in trash(alice), "the owner's trash no longer lists it")
        assertFalse(x in trash(bob), "nor the co-member's")
        val restore = c.call(HttpMethod.Post, "/api/v1/items/$x/restore", """{"formatVersion":2,"attachmentIds":[],"blob":"UmVz"}""", bob.token)
        assertTrue(restore.status.value in 400..499, "a restore of an item deleted forever is refused: ${restore.status.value} ${restore.bodyAsText()}")
        assertNotLiveForAnyone(x, purgeRev, "after the refused restore")
        val versions = c.call(HttpMethod.Get, "/api/v1/items/$x/versions", token = bob.token)
        if (versions.status.value == 200) {
            assertTrue(versions.bodyAsText().contains("\"versions\":[]"), "no version is served: ${versions.bodyAsText()}")
        } else {
            assertEquals("no_grant", versions.errorCode(), versions.bodyAsText())
        }
        assertEquals(0L, versionsKept(x))
    }
}
