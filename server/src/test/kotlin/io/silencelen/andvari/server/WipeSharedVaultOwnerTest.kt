package io.silencelen.andvari.server

import io.silencelen.andvari.server.WipeOldAccountsSeam.Listed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A named account that owns a shared vault another person is a member of, and that person is not named: the command
 * refuses (non-zero, nothing changed) and its line names the vault and says why. It never takes another person's
 * access away without a word, and never leaves that person in a vault with no owner.
 */
class WipeSharedVaultOwnerTest {

    @Test
    fun anOwnedVaultWithAMemberNotNamed_isRefused_namingTheVault() {
        val w = WipeWorld.build()
        w.commandIsThere()
        val before = w.state()
        for (act in listOf(false, true)) {
            val r = w.wipe(listOf(w.name(w.oldThree)), act)
            assertNotEquals(0, r.code, "act=$act\n$r")
            assertTrue(WipeOldAccountsSeam.refusesOwnedVaultWithOthers(r.text, w.threeVault), "act=$act: the line names the vault and why\n$r")
            assertEquals(before, w.state(), "act=$act: nothing changed\n$r")
        }
        assertEquals(emptyList(), w.auditRows(WipeOldAccountsSeam.AUDIT_KIND))
    }

    /** The same account among names the command would delete: the whole list is refused, nothing is deleted. */
    @Test
    fun anOwnedVaultWithAMemberNotNamed_amongGoodNames_refusesTheWholeList() {
        val w = WipeWorld.build()
        w.commandIsThere()
        val before = w.state()
        val r = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldThree), w.name(w.oldTwo)), act = true)
        assertNotEquals(0, r.code, r.toString())
        assertTrue(WipeOldAccountsSeam.refusesOwnedVaultWithOthers(r.text, w.threeVault), r.toString())
        assertEquals(before, w.state(), r.toString())
    }

    /**
     * The owner and the only other member of a shared vault, both old form and both named: the command lists
     * the vault as going, deletes both, and the vault goes with them (purged, no grant left), never left behind with
     * nobody in it.
     */
    @Test
    fun everyMemberNamed_theVaultGoesWithThem() {
        val w = WipeWorld.build()
        val names = listOf(w.name(w.oldFour), w.name(w.oldFive))
        val listing = w.wipe(names, act = false)
        assertEquals(0, listing.code, listing.toString())
        assertTrue(WipeOldAccountsSeam.lists(listing.out, Listed.VAULT, w.fourVault), listing.toString())
        assertTrue(WipeOldAccountsSeam.lists(listing.out, Listed.FILE, w.fourFile), listing.toString())
        val r = w.wipe(names, act = true)
        assertEquals(0, r.code, r.toString())
        w.look { c ->
            assertEquals(0L, c.count("SELECT COUNT(*) FROM users WHERE userId IN (?,?)", w.oldFour.userId, w.oldFive.userId))
            assertEquals(0L, c.count("SELECT COUNT(*) FROM vaults WHERE vaultId=? AND purgedAt IS NULL", w.fourVault))
            assertEquals(0L, c.count("SELECT COUNT(*) FROM grants WHERE vaultId=? AND wrappedVk<>''", w.fourVault))
            assertEquals(0L, c.count("SELECT COUNT(*) FROM items WHERE vaultId=? AND blob IS NOT NULL", w.fourVault))
        }
    }
}
