package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A backup made after a member went holds no copy of that member's key texts, anywhere in its bytes, and a server put
 * back from it (the copy put in place, then `andvari admin restored`) holds none either: the restored rows are the
 * blanked rows. The backup is made the way `andvari admin backup` makes it (SQLite's `VACUUM INTO`, which writes only
 * live rows), so a text found in its bytes is a text the database still holds.
 *
 * What no change can give: a backup made BEFORE the member went holds the texts, and so does a server put back from it,
 * together with the membership itself (spec 05 on a rolled-back server). These tests make no claim about such a backup.
 *
 * Change an assertion only with a written security review.
 */
class LeftKeysBackupTest {

    @Test fun aBackupMadeAfterTheExitsHoldsNoCopy_andTheServerPutBackFromItHoldsNone() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val o = vault(owner)
        val aliceKeys = join(o, alice)
        val bobKeys = join(o, bob)
        val carolKeys = join(o, carol)
        remove(o, alice)
        leave(o, bob)

        val file = backup()
        // Control: the search reads the file; the texts of those who stay are found in it.
        assertTrue(fileHolds(file, o.ownerWrap), "the backup holds the owner's wrap")
        assertTrue(fileHolds(file, carolKeys.grant) && fileHolds(file, carolKeys.wrap), "the backup holds carol's grant and wrap")
        val gone = mapOf("alice's grant" to aliceKeys.grant, "alice's wrap" to aliceKeys.wrap, "bob's grant" to bobKeys.grant, "bob's wrap" to bobKeys.wrap)
        assertEquals(emptyList(), gone.filterValues { fileHolds(file, it) }.keys.toList(), "the backup holds no key text of a member who went")

        val printed = restored(file)
        assertTrue(printed.isNotBlank(), "the restored run printed its lines")
        val aliceRow = assertNotNull(rowIn(file, o.vaultId, alice.userId), "the restored server keeps alice's row")
        val bobRow = assertNotNull(rowIn(file, o.vaultId, bob.userId), "the restored server keeps bob's row")
        for ((name, r) in listOf("alice" to aliceRow, "bob" to bobRow)) {
            assertEquals(LeftKeysSeam.BLANK_WRAP, r["wrappedVk"], "$name's wrap after the restored run")
            assertEquals(LeftKeysSeam.BLANK_GRANT, r["signedGrant"], "$name's grant after the restored run")
        }
        val all = rowsIn(file)
        assertFalse(all.any { r -> r.values.any { v -> v is String && v in gone.values } }, "no grant row of the restored server holds a text of a member who went")
        assertEquals(carolKeys.wrap, rowIn(file, o.vaultId, carol.userId)!!["wrappedVk"], "carol's wrap is restored as it was")
    }
}
