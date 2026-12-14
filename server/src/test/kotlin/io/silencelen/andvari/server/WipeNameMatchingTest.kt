package io.silencelen.andvari.server

import io.silencelen.andvari.server.WipeOldAccountsSeam.Listed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A name matches an account exactly after the server's own address normalisation (surrounding spaces dropped, ASCII
 * capitals lowered) and in no other way: a case or space variant names the same account; a lookalike (another
 * script's letter, a full-width letter, an invisible character, a near spelling, a pattern character of SQL) names
 * none, and is refused with nothing changed.
 */
class WipeNameMatchingTest {

    @Test
    fun aCaseAndSpaceVariant_namesTheSameAccount() {
        val w = WipeWorld.build()
        val variant = "  OLD.One@EXAMPLE.com  "
        assertEquals(w.oldOne.email, Grammar.emailOrNull(variant), "precondition: the server normalises the variant to the address")
        val listing = w.wipe(listOf(variant), act = false)
        assertEquals(0, listing.code, listing.toString())
        assertTrue(WipeOldAccountsSeam.lists(listing.out, Listed.ACCOUNT, w.oldOne.email), listing.toString())
        val stay = listOf(w.oldTwo, w.keep, w.newOne, w.cardZero, w.operator, w.oldThree, w.oldFour, w.oldFive)
        val vaults = stay.map { it.personalVaultId } + listOf(w.keepVault, w.threeVault, w.fourVault)
        val gone = setOf(w.oldOne.userId)
        val before = w.untouched(stay, vaults, emptyList(), gone)
        val r = w.wipe(listOf(variant), act = true)
        assertEquals(0, r.code, r.toString())
        w.look { c -> assertEquals(0L, c.count("SELECT COUNT(*) FROM users WHERE userId=?", w.oldOne.userId)) }
        assertEquals(before, w.untouched(stay, vaults, emptyList(), gone))
    }

    @Test
    fun aLookalike_namesNoAccount_andIsRefusedWithNothingChanged() {
        val w = WipeWorld.build()
        w.commandIsThere()
        val lookalikes = listOf(
            "\u043eld.one@example.com", // CYRILLIC SMALL LETTER O for the first letter
            "old.\u03bfne@example.com", // GREEK SMALL LETTER OMICRON
            "old.on\u0435@example.com", // CYRILLIC SMALL LETTER IE for the last letter
            "\uff4fld.one@example.com", // FULLWIDTH LATIN SMALL LETTER O
            "old.one\u200b@example.com", // ZERO WIDTH SPACE before the at sign
            "old.one@example.com\u00a0", // NO-BREAK SPACE after the address (not an ASCII space)
            "oId.one@example.com", // capital I for small l: lowers to another address
            "old.onee@example.com", // a longer local part
            "ld.one@example.com", // a shorter local part
            "old_one@example.com", // the one-character pattern of SQL LIKE
            "%@example.com", // the any-run pattern of SQL LIKE
            "old.%@example.com",
            "*@example.com",
        )
        val before = w.state()
        for (name in lookalikes) {
            for (act in listOf(false, true)) {
                val r = w.wipe(listOf(name), act)
                assertNotEquals(0, r.code, "act=$act: a lookalike names no account\n$r")
                assertTrue(!WipeOldAccountsSeam.lists(r.out, Listed.ACCOUNT, w.oldOne.email), "act=$act: the lookalike is not read as the account\n$r")
                assertEquals(before, w.state(), "act=$act: nothing changed\n$r")
            }
        }
        // Beside the real name, a lookalike still refuses the whole list.
        val r = w.wipe(listOf(w.name(w.oldTwo), "\u043eld.one@example.com"), act = true)
        assertNotEquals(0, r.code, r.toString())
        assertEquals(before, w.state(), r.toString())
        w.look { c -> assertEquals(1L, c.count("SELECT COUNT(*) FROM users WHERE userId=?", w.oldOne.userId)) }
    }
}
