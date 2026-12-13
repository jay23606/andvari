package io.silencelen.andvari.app.autofill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Grades spec/test-vectors/next/password-fields.json on Android: a stored password is filled into, and captured from,
 * only a field that is a password by its type, input type or autofill hint. A plain text field named passport,
 * passenger, compass, bypass or passage, or even password, is not one.
 *
 * Html rows are graded as a browser hands them to the service (see PassWordsSeam.signalOf); native rows as an app's
 * views. Every mismatch is listed, not only the first.
 */
class PasswordFieldVectorTest {
    private val typed = "typed"

    @Test
    fun theVectorFileHasEveryGroupItPromises() {
        val rows = PassWordsRig.fields
        assertTrue(rows.size >= 80, "rows: ${rows.size}")
        assertTrue(rows.any { it.row.isHtml } && rows.any { !it.row.isHtml }, "both platforms")
        assertTrue(rows.any { it.fill } && rows.any { !it.fill }, "both answers")
        // Every row that stands in for an old classify row that said password now says no, for fill and for save.
        val flipped = rows.filter { it.replaces != null }
        assertTrue(flipped.size >= 6, "flipped rows: ${flipped.size}")
        for (r in flipped) {
            assertFalse(r.fill, r.case)
            assertFalse(r.save, r.case)
        }
        assertTrue(flipped.any { it.row.name == "passport_expiry" })
        assertTrue(PassWordsRig.forms.size >= 8)
    }

    @Test
    fun fillPutsTheStoredPasswordOnlyIntoPasswordFields() {
        val wrong = ArrayList<String>()
        for (c in PassWordsRig.fields) {
            val pkg = if (c.row.isHtml) PassWordsRig.BROWSER_PACKAGE else PassWordsRig.APP_PACKAGE
            val form = PassWordsSeam.formOf(listOf(c.row), pkg)
            val fills = PassWordsSeam.fillTargets(form) == listOf(0)
            if (fills != c.fill) wrong += "${c.case}: fill wanted ${c.fill}, got $fills"
        }
        assertTrue(wrong.isEmpty(), "fill:\n" + wrong.joinToString("\n"))
    }

    @Test
    fun saveCountsOnlyAPasswordFieldsValueAsThePassword() {
        val wrong = ArrayList<String>()
        for (c in PassWordsRig.fields) {
            val pkg = if (c.row.isHtml) PassWordsRig.BROWSER_PACKAGE else PassWordsRig.APP_PACKAGE
            val captured = PassWordsSeam.extract(listOf(c.row to typed), pkg).password == typed
            val offered = PassWordsSeam.saveRequired(PassWordsSeam.formOf(listOf(c.row), pkg)) == listOf(0)
            if (captured != c.save) wrong += "${c.case}: capture wanted ${c.save}, got $captured"
            if (offered != c.save) wrong += "${c.case}: save trigger wanted ${c.save}, got $offered"
        }
        assertTrue(wrong.isEmpty(), "save:\n" + wrong.joinToString("\n"))
    }

    @Test
    fun wholeFormsFillAndCaptureTheRightField() {
        val wrong = ArrayList<String>()
        for (f in PassWordsRig.forms) {
            val pkg = if (f.isHtml) PassWordsRig.BROWSER_PACKAGE else PassWordsRig.APP_PACKAGE
            val rows = f.fields.map { it.row }
            val form = PassWordsSeam.formOf(rows, pkg)
            val fills = PassWordsSeam.fillTargets(form).map { f.fields[it].key }
            if (fills != f.fill) wrong += "${f.case}: fill wanted ${f.fill}, got $fills"
            val creds = PassWordsSeam.extract(f.fields.map { it.row to it.value }, pkg)
            val want = f.capture?.let { f.valueOf(it) }
            if (creds.password != want) wrong += "${f.case}: capture wanted ${f.capture} ($want), got ${creds.password}"
            val offered = PassWordsSeam.saveRequired(form).isNotEmpty()
            if (offered != (f.capture != null)) wrong += "${f.case}: save offered wanted ${f.capture != null}, got $offered"
        }
        assertTrue(wrong.isEmpty(), "forms:\n" + wrong.joinToString("\n"))
    }

    /** Control on the rig itself: the plain sign-in form is right today and must stay right. */
    @Test
    fun aPlainSignInStillFillsAndCapturesItsPassword() {
        val f = PassWordsRig.form("plain sign-in")
        val form = PassWordsSeam.formOf(f.fields.map { it.row }, PassWordsRig.BROWSER_PACKAGE)
        assertEquals(listOf("password"), PassWordsSeam.fillTargets(form).map { f.fields[it].key })
        assertEquals("new-pw", PassWordsSeam.extract(f.fields.map { it.row to it.value }, PassWordsRig.BROWSER_PACKAGE).password)
    }
}
