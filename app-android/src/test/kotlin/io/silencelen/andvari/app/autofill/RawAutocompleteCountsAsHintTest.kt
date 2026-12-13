package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FieldSignal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A browser may hand over an html field's autocomplete attribute without mapping it into autofillHints. The
 * service reads the attribute itself, so a shown password the page marks current-password or new-password is
 * still a password field, and a plain text field with no such mark is not one, whatever its name.
 */
class RawAutocompleteCountsAsHintTest {
    private fun htmlText(name: String, autocomplete: String?): FieldSignal {
        val attrs = mapOf("type" to "text", "name" to name, "autocomplete" to autocomplete)
        return StructureParser.signalFrom(
            autofillHints = emptyList(),
            inputType = FieldSignal.CLASS_TEXT,
            htmlTag = "input",
            attr = { attrs[it] },
            idEntry = null,
            maxTextLength = 0,
            hint = null,
            frameDomain = "airline.example",
        )
    }

    @Test
    fun aShownPasswordMarkedByTheAttributeAloneIsAPasswordField() {
        for (mark in listOf("current-password", "new-password", "section-login Current-Password")) {
            val s = htmlText("pw_shown", mark)
            assertTrue(StructureParser.isPasswordField(s), mark)
            assertEquals(listOf(FieldKind.PASSWORD), StructureParser.refine(listOf(s)).kinds, mark)
        }
    }

    @Test
    fun aPlainFieldNamedPasswordWithNoMarkIsNoField() {
        for (mark in listOf(null, "off", "username", "one-time-code")) {
            val s = htmlText("password", mark)
            assertFalse(StructureParser.isPasswordField(s), "$mark")
            assertFalse(FieldKind.PASSWORD in StructureParser.refine(listOf(s)).kinds, "$mark")
        }
    }
}
