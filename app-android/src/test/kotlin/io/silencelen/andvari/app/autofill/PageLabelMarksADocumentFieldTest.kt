package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FieldSignal
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Chrome hands a page field's label text to the autofill service as the `label` attribute of the field's html
 * information, apart from the view's hint (the placeholder). A field whose name reads as an expiry date but whose
 * label says it is the passport's expiry is a passport field: card fill never writes into it and a save never reads
 * it as the card. A field whose label says it is the card's expiry keeps its card kind.
 */
class PageLabelMarksADocumentFieldTest {
    private fun field(name: String, autocomplete: String? = null, label: String? = null, placeholder: String? = null): FieldSignal {
        val attrs = mapOf("type" to "text", "name" to name, "autocomplete" to autocomplete, "label" to label)
        return StructureParser.signalFrom(
            autofillHints = listOfNotNull(autocomplete),
            inputType = FieldSignal.CLASS_TEXT,
            htmlTag = "input",
            attr = { attrs[it] },
            idEntry = null,
            maxTextLength = 0,
            hint = placeholder,
            frameDomain = "airline.example",
        )
    }

    @Test
    fun aFieldLabelledPassportExpiryIsNoCardField() {
        val kinds = StructureParser.refine(
            listOf(
                field("cardnumber", autocomplete = "cc-number"),
                field("exp_date", label = "Passport expiry", placeholder = "MM/YY"),
                field("cc_exp", autocomplete = "cc-exp"),
            ),
        ).kinds
        assertEquals(listOf(FieldKind.CC_NUMBER, FieldKind.NONE, FieldKind.CC_EXP), kinds)
    }

    @Test
    fun controlAFieldLabelledCardExpiryKeepsItsCardKind() {
        val kinds = StructureParser.refine(
            listOf(
                field("cardnumber", autocomplete = "cc-number"),
                field("exp_date", label = "Card expiry", placeholder = "MM/YY"),
            ),
        ).kinds
        assertEquals(listOf(FieldKind.CC_NUMBER, FieldKind.CC_EXP), kinds)
    }
}
