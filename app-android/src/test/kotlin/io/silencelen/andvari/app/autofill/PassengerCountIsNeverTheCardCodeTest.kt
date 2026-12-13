package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FieldSignal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A short numeric field that is a password only by its name (an app's passenger count, named with "pass") is no
 * field at all, also on a card screen: it never becomes the card's code, so card fill writes nothing into it and a
 * save never reads its value as the code. A numeric code box masked by its input type is still the card's code.
 */
class PassengerCountIsNeverTheCardCodeTest {
    private val cardNumber = StructureParser.signalFrom(
        autofillHints = listOf("creditCardNumber"),
        inputType = FieldSignal.CLASS_TEXT,
        htmlTag = null,
        attr = { null },
        idEntry = "card_number",
        maxTextLength = 19,
        hint = null,
        frameDomain = null,
    )

    private val passengers = StructureParser.signalFrom(
        autofillHints = emptyList(),
        inputType = FieldSignal.CLASS_NUMBER,
        htmlTag = null,
        attr = { null },
        idEntry = "passenger_count",
        maxTextLength = 2,
        hint = null,
        frameDomain = null,
    )

    private val maskedCode = StructureParser.signalFrom(
        autofillHints = emptyList(),
        inputType = FieldSignal.CLASS_NUMBER or FieldSignal.NUMBER_VARIATION_PASSWORD,
        htmlTag = null,
        attr = { null },
        idEntry = "card_code",
        maxTextLength = 4,
        hint = null,
        frameDomain = null,
    )

    @Test
    fun thePassengerCountIsNoCardFieldAndTheMaskedCodeIs() {
        val kinds = StructureParser.refine(listOf(cardNumber, passengers, maskedCode)).kinds
        assertEquals(listOf(FieldKind.CC_NUMBER, FieldKind.NONE, FieldKind.CC_CSC), kinds)
    }

    @Test
    fun aSaveReadsTheCodeBoxNeverThePassengerCount() {
        val fields = listOf(
            SaveField(cardNumber, "4111111111111111", null, null, false),
            SaveField(passengers, "2", null, null, false),
            SaveField(maskedCode, "737", null, null, false),
        )
        val card = assertNotNull(SaveExtractor.extract(fields, "com.airline.example").card)
        assertEquals("737", card.securityCode)
    }
}
