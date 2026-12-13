package io.silencelen.andvari.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * An addition held in the older grant form and let go unsent is told in the tool's own words, as approved: one line where
 * it was known not made, another where an earlier send of it may have reached the server. Both name the vault in every
 * place that names it.
 */
class OldFormFoundWordsTest {
    private val notMade =
        "Your addition to {0} wasn't sent: you made it in an early test version of andvari, in a form this version no longer sends. Nothing in {0} changed, and the person wasn't added. Add them again now to share it with them."
    private val mayBeMade =
        "Your addition to {0} wasn't sent: you made it in an early test version of andvari, in a form this version no longer sends. An earlier try may have reached the server, so the person may already be added, but in that older form, which they can't open. If they were added, they'll show in {0}'s members: remove them, then add them again. Its items haven't changed."

    @Test fun theOldFormLinesAreTheApprovedWordsByteForByte() {
        assertEquals(notMade, FOUND_OLD_FORM_NOT_MADE)
        assertEquals(mayBeMade, FOUND_OLD_FORM)
        assertEquals(notMade.encodeToByteArray().toList(), FOUND_OLD_FORM_NOT_MADE.encodeToByteArray().toList())
        assertEquals(mayBeMade.encodeToByteArray().toList(), FOUND_OLD_FORM.encodeToByteArray().toList())
    }

    @Test fun eachOldFormLineNamesTheVaultEverywhere() {
        val v = "0f1e2d3c-4b5a-4968-8778-695a4b3c2d1e"
        val a = fill(FOUND_OLD_FORM_NOT_MADE, v)
        val b = fill(FOUND_OLD_FORM, v)
        assertEquals(notMade.replace("{0}", v), a)
        assertEquals(mayBeMade.replace("{0}", v), b)
        assertEquals(2, a.split(v).size - 1, a)
        assertEquals(2, b.split(v).size - 1, b)
        assertFalse(a.contains("{") || b.contains("{"), "no slot left unfilled")
    }

    /** The control: the two lines differ, so a held addition known not made never reads as one that may be made. */
    @Test fun theTwoOldFormLinesAreNotTheSame() {
        assertFalse(FOUND_OLD_FORM_NOT_MADE == FOUND_OLD_FORM)
        assertFalse(FOUND_OLD_FORM_NOT_MADE == FOUND_CONTACT_CHANGED_NOT_MADE)
        assertFalse(FOUND_OLD_FORM == FOUND_CONTACT_CHANGED)
    }
}
