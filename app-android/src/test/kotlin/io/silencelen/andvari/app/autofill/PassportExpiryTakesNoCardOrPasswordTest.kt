package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FieldSignal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A plain text field named passport_expiry on a checkout that also asks for a card: neither card fill nor login fill
 * writes into it. Its name is not a password signal, and its expiry token does not make it the card's expiry box.
 */
class PassportExpiryTakesNoCardOrPasswordTest {
    private fun html(name: String, autocomplete: String? = null) = PassWordsRig.FieldRow(
        platform = "html", type = "text", name = name, id = null, autocomplete = autocomplete, ariaLabel = null,
        placeholder = null, idEntry = null, hint = null, autofillHints = emptyList(), inputTypeClass = 0, inputTypeVariation = 0,
    )

    private fun native(idEntry: String) = PassWordsRig.FieldRow(
        platform = "android", type = null, name = null, id = null, autocomplete = null, ariaLabel = null,
        placeholder = null, idEntry = idEntry, hint = null, autofillHints = emptyList(),
        inputTypeClass = FieldSignal.CLASS_TEXT, inputTypeVariation = 0,
    )

    private fun assertUntouched(rows: List<PassWordsRig.FieldRow>, pkg: String, passport: Int) {
        val form = PassWordsSeam.formOf(rows, pkg)
        assertTrue(form.ccFields.isNotEmpty(), "the card number is still a card field")
        assertFalse(form.ccFields.any { it.id == passport }, "card fill must not write into the passport expiry")
        assertFalse(form.ccFields.any { it.kind == FieldKind.CC_EXP && it.id == passport })
        assertFalse(passport in PassWordsSeam.fillTargets(form), "login fill must not write the password into it")
        assertEquals(emptyList(), PassWordsSeam.saveRequired(form), "its value must not trigger a password save")
    }

    @Test
    fun aCheckoutPageNeverFillsThePassportExpiry() {
        val rows = listOf(html("cardnumber", "cc-number"), html("cc_exp", "cc-exp"), html("passport_expiry"))
        assertUntouched(rows, PassWordsRig.BROWSER_PACKAGE, passport = 2)
    }

    @Test
    fun anAppsCheckoutNeverFillsThePassportExpiry() {
        val rows = listOf(native("card_number"), native("card_expiry"), native("passport_expiry"))
        assertUntouched(rows, PassWordsRig.APP_PACKAGE, passport = 2)
    }
}
