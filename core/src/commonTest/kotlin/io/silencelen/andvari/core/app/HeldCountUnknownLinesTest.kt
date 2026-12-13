package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Where this device cannot tell how many vaults are kept under Recently removed (the held count is null), the sign-out's
 * question and the account deletion's question still say that such vaults may be there and go with the end. The keys are
 * named as text, so that the check reads the same before and after the lines exist.
 */
class HeldCountUnknownLinesTest {
    private fun check(unsent: Int?, held: Int?, unopenable: Boolean = false) =
        SignOutCheck(unsent, false, "https://h.example", "u1", false, unopenable, false, held)

    private fun screen(unsent: Int?, held: Int?) = DeletionScreen("a@h.example", null, false, false, unsent, held)

    private fun keys(lines: List<CopyLine>): List<String> = lines.map { it.key.name }

    @Test fun theSignOutWithNothingUnsentSaysThatKeptVaultsMayGo() {
        val c = check(0, null)
        assertTrue(c.needsConfirmation, "a held count that cannot be told asks first")
        assertNull(c.line, "no change waits")
        assertEquals("SIGN_OUT_HELD_UNKNOWN", c.heldLine?.key?.name)
        assertEquals(emptyList(), c.heldLine?.values)
    }

    @Test fun theLockedSignOutSaysBothThatItCannotTell() {
        val c = check(null, null)
        assertEquals("SIGN_OUT_UNSENT_UNKNOWN", c.line?.key?.name)
        assertEquals("SIGN_OUT_HELD_UNKNOWN", c.heldLine?.key?.name)
    }

    @Test fun twin_aCopyThatCannotBeOpenedKeepsItsOwnLineAndAKnownCountKeepsItsCount() {
        assertNull(check(0, null, unopenable = true).heldLine, "the copy that cannot be opened says it in its own line")
        assertEquals("SIGN_OUT_HELD_LOST", check(0, 2).heldLine?.key?.name)
        assertEquals(listOf("2"), check(0, 2).heldLine?.values)
        assertNull(check(0, 0).heldLine)
    }

    @Test fun theDeletionWithNothingUnsentSaysThatKeptVaultsMayGoThenItsClosingLine() {
        assertEquals(listOf("DELETION_HELD_UNKNOWN", "DELETION_COUNTS_CLOSE"), keys(screen(0, null).countLines))
        assertEquals(listOf("DELETION_HELD_UNKNOWN", "DELETION_COUNTS_CLOSE"), keys(screen(null, null).countLines))
    }

    @Test fun theDeletionWithChangesUnsentCountsThemThenTheUnknownLineThenTheClosingLine() {
        assertEquals(listOf("DELETION_UNSENT", "DELETION_HELD_UNKNOWN", "DELETION_COUNTS_CLOSE"), keys(screen(2, null).countLines))
        assertEquals(listOf("DELETION_UNSENT_ONE", "DELETION_HELD_UNKNOWN", "DELETION_COUNTS_CLOSE"), keys(screen(1, null).countLines))
    }

    @Test fun twin_aKnownHeldCountKeepsItsLines() {
        assertEquals(listOf("DELETION_HELD", "DELETION_COUNTS_CLOSE"), keys(screen(0, 3).countLines))
        assertEquals(emptyList(), keys(screen(0, 0).countLines))
    }
}
