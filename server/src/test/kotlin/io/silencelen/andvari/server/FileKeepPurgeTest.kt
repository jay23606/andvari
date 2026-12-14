package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Keeping files is never unbounded. "Delete forever" and the janitor's tombstone cleanup release an item's files: they
 * stay one more day from that moment and the first sweep after the day removes their rows and their files. A vault
 * purge and an account deletion remove every file of the vaults they purge, the files only a kept version or a
 * tombstone named included. Kept files count against the owner's storage while they are kept, and the room comes back
 * once the sweep after the day has removed them.
 */
class FileKeepPurgeTest {
    private val hour = Clock.HOUR_MS
    private val day = Clock.DAY_MS

    @Test
    fun deleteForever_releasesTheFiles_andTheSweepAfterADayRemovesThem() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 20)
        val namedRev = put(me, pv, x, listOf(f), base = 0).newItemRev!!
        later(2 * day)
        delete(me, pv, x, namedRev)
        deleteForever(me, x)
        assertNull(item(x), "delete forever leaves no item row")
        assertEquals(0L, s.db.read { db -> db.count("SELECT COUNT(*) FROM item_versions WHERE itemId=?", x) }, "and no version")

        later(hour); sweep()
        assertKept(f, "an hour after delete forever released it")
        later(grace - 2 * hour); sweep()
        assertKept(f, "23 hours after delete forever released it")
        later(2 * hour); sweep()
        assertGone(f, "25 hours after delete forever released it")
        assertEveryRowHasItsFile("after the sweep")
    }

    @Test
    fun theTombstoneCleanup_releasesTheFiles_andTheSweepAfterADayRemovesThem() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 21)
        val namedRev = put(me, pv, x, listOf(f), base = 0).newItemRev!!
        later(2 * day)
        delete(me, pv, x, namedRev)
        later(hour); sweep()
        assertKept(f, "an hour after the delete, the tombstone names it")

        later(FileKeepSeam.tombstoneRetentionMs + day)
        FileKeepSeam.cleanTombstones(s, clock.now())
        assertNull(item(x), "the janitor's cleanup removed the tombstone")
        later(hour); sweep()
        assertKept(f, "an hour after the tombstone cleanup released it")
        later(grace - 2 * hour); sweep()
        assertKept(f, "23 hours after the tombstone cleanup released it")
        later(2 * hour); sweep()
        assertGone(f, "25 hours after the tombstone cleanup released it")
        assertEveryRowHasItsFile("after the sweep")
    }

    /**
     * A vault purged after its grace takes every file of the vault with it: one a live item named, one only a kept
     * version named and one only a tombstone named. None is left after the first sweep a day past the purge.
     */
    @Test
    fun aVaultPurge_removesEveryFileOfTheVault_theKeptOnesIncluded() = fileKeepTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val live = uuid(); val edited = uuid(); val deleted = uuid()
        val fileA = send(alice, v.vaultId, live, 22)
        put(alice, v.vaultId, live, listOf(fileA), base = 0)
        val fileB = send(bob, v.vaultId, edited, 23)
        val editRev = put(bob, v.vaultId, edited, listOf(fileB), base = 0).newItemRev!!
        put(bob, v.vaultId, edited, emptyList(), base = editRev)
        val fileC = send(alice, v.vaultId, deleted, 24)
        val deadRev = put(alice, v.vaultId, deleted, listOf(fileC), base = 0).newItemRev!!
        delete(alice, v.vaultId, deleted, deadRev)

        deleteVault(v)
        later(hour); sweep()
        assertKept(fileA, "in the vault's grace, a live item names it")

        later(s.config.vaultGraceMs + day)
        assertEquals(1L, FileKeepSeam.purgeDueVaults(s, clock.now()), "the grace ended: the vault is purged")
        later(grace + hour); sweep()
        assertGone(fileA, "a day after the vault purge, named by a live item before")
        assertGone(fileB, "a day after the vault purge, named only by a kept version before")
        assertGone(fileC, "a day after the vault purge, named only by a tombstone before")
        assertNoRowsIn(v.vaultId, "a day after the vault purge")
        assertEveryRowHasItsFile("after the vault purge")
    }

    /** An account deletion purges the account's own vault: every file in it goes, the kept ones included. */
    @Test
    fun anAccountDeletion_removesEveryFileOfItsVaults_theKeptOnesIncluded() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val live = uuid(); val edited = uuid(); val deleted = uuid()
        val fileA = send(me, pv, live, 25)
        put(me, pv, live, listOf(fileA), base = 0)
        val fileB = send(me, pv, edited, 26)
        val editRev = put(me, pv, edited, listOf(fileB), base = 0).newItemRev!!
        put(me, pv, edited, emptyList(), base = editRev)
        val fileC = send(me, pv, deleted, 27)
        val deadRev = put(me, pv, deleted, listOf(fileC), base = 0).newItemRev!!
        delete(me, pv, deleted, deadRev)
        later(hour)

        val r = c.proved(
            HttpMethod.Post, "/api/v1/account/delete",
            """{"confirmEmail":"${me.email}","currentAuthKey":"${me.authKey}","leaves":[]}""", me.token,
        )
        assertEquals(200, r.status.value, r.bodyAsText())
        forget(me)
        later(grace + hour); sweep()
        assertGone(fileA, "a day after the account deletion, named by a live item before")
        assertGone(fileB, "a day after the account deletion, named only by a kept version before")
        assertGone(fileC, "a day after the account deletion, named only by a tombstone before")
        assertNoRowsIn(pv, "a day after the account deletion")
        assertEveryRowHasItsFile("after the account deletion")
    }

    /**
     * Kept files count against the owner's storage, and the person is shown the same number the refusal checks. After
     * "Delete forever" the file still counts until the sweep a day later removes it: an upload that needs its room is
     * refused until then (and leaves nothing behind), and taken after it.
     */
    @Test
    fun keptFilesCount_andDeleteForeverGivesTheRoomBackAfterTheSweep() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val size = 400
        val base = shownUsedBytes(me)
        val x = uuid()
        val f = send(me, pv, x, 28, cipher = size)
        val namedRev = put(me, pv, x, listOf(f), base = 0).newItemRev!!
        later(2 * day)
        delete(me, pv, x, namedRev)
        deleteForever(me, x)

        // Room for one more file only once the released one is gone.
        s.db.tx { db -> db.exec("UPDATE users SET quotaAccountBytes=? WHERE userId=?", base + 2L * size - 1, me.userId) }
        assertEquals(base + size, shownUsedBytes(me), "the released file still counts, and the person is shown it")
        val early = uuid()
        val refused = c.upload(me.token, early, pv, uuid(), attachmentBytes(size, 29))
        assertEquals(413, refused.status.value, "while the released file is kept, the room is used: ${refused.bodyAsText()}")
        assertEquals("quota_exceeded", refused.errorCode())
        assertTrue(!fileRowStored(s, SentFile(early, ByteArray(0))), "a refused upload leaves no row")

        later(grace + hour); sweep()
        assertGone(f, "a day after delete forever")
        assertEquals(base, shownUsedBytes(me), "the room is back once the file is gone")
        val g = send(me, pv, uuid(), 30, cipher = size)
        assertKept(g, "the upload that needed the room is taken")
        assertEveryRowHasItsFile("after the sweep")
    }
}
