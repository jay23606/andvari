package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.CardData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A passport expiry year typed on a checkout is never saved as the card's code or its expiry. The save
 * reads the first card code and the first expiry year it finds; a four-digit numeric passport year above the
 * real code box (or on a page with no code box at all) used to be read as the code, and a tel passport year as the
 * expiry year. Each test compares what the save captures with the stored card the person filled from: a save from
 * the passport field must change nothing of it. Control: a code really typed differently is still captured, so the
 * comparison can tell.
 */
class PassportYearNeverBecomesCardCodeTest {
    private val card = CardDocumentRig.card
    private val stored: CardData = CardDocumentSeam.storedCard(card)

    /** The parts of the stored card a save of [saved] would change: a captured part that differs from the stored one. */
    private fun changes(saved: SavedCard): Set<String> = buildSet {
        if (saved.number != stored.number) add("number")
        if (saved.expMonth != null && saved.expMonth != stored.expMonth) add("expMonth")
        if (saved.expYear != null && saved.expYear != stored.expYear) add("expYear")
        if (saved.securityCode != null && saved.securityCode != stored.securityCode) add("securityCode")
    }

    private fun save(case: String, override: Map<String, String> = emptyMap()): SavedCard {
        val c = CardDocumentRig.case(case)
        val typed = c.fields.map { it to (override[it.key] ?: it.value) }
        return assertNotNull(CardDocumentSeam.extractCard(typed, CardDocumentRig.packageOf(c)), "$case: the card itself is captured")
    }

    @Test
    fun aPageWithThePassportYearAboveTheCodeBoxKeepsTheStoredCode() {
        val saved = save("text passport year, four numeric digits, before the code box")
        assertEquals(card.csc, saved.securityCode, "the code is the one typed in the code box, never the passport year")
        assertEquals(emptySet(), changes(saved), "a save from this checkout must change nothing of the stored card")
    }

    @Test
    fun aPageWithThePassportYearAndNoCodeBoxCapturesNoCode() {
        val saved = save("text passport year, four numeric digits, no code box")
        assertEquals(null, saved.securityCode, "no code box, no code: the stored code stays as it is")
        assertEquals(emptySet(), changes(saved))
    }

    @Test
    fun anAppWithThePassportYearAboveTheCodeKeepsTheStoredCode() {
        val saved = save("app passport year, numeric, before the code box")
        assertEquals(card.csc, saved.securityCode)
        assertEquals(emptySet(), changes(saved))
    }

    @Test
    fun aTelPassportYearIsNeverSavedAsTheExpiryYear() {
        val saved = save("tel passport expiry year of four digits")
        assertEquals(card.expYear, saved.expYear)
        assertEquals(emptySet(), changes(saved))
    }

    @Test
    fun anAppCheckoutWithPassportYearAndExpiryChangesNothing() {
        val saved = save("app checkout: passport year and expiry, then the card")
        assertEquals(emptySet(), changes(saved))
    }

    @Test
    fun controlACodeReallyTypedDifferentlyIsCaptured() {
        val changed = save("control: card form by names only", override = mapOf("cvc" to "246"))
        assertEquals("246", changed.securityCode)
        assertEquals(setOf("securityCode"), changes(changed), "the comparison sees a real change")
        val same = save("control: app card screen with a masked numeric code")
        assertEquals(card.csc, same.securityCode)
        assertEquals(emptySet(), changes(same))
    }
}
