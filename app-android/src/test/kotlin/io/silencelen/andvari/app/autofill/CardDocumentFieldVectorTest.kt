package io.silencelen.andvari.app.autofill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Grades spec/test-vectors/next/card-document-fields.json on Android: card fill never writes the card's number,
 * expiry or card code into a field whose name, id, label, placeholder or autocomplete says passport, travel
 * document, ID card, visa, driving licence or national id, in any input type, and a save from such a field never
 * changes the stored card. A real card form still fills, also beside passport fields on one checkout.
 *
 * Html cases are graded as a browser hands them to the service (see CardDocumentSeam.signalOf); android cases as an
 * app's views. Every mismatch is listed, not only the first.
 */
class CardDocumentFieldVectorTest {
    private val savedParts = setOf("cc-number", "cc-exp", "cc-exp-month", "cc-exp-year", "cc-csc")
    private val card = CardDocumentRig.card

    @Test
    fun theVectorFileHasWhatItPromises() {
        val cases = CardDocumentRig.cases
        assertTrue(cases.size in 30..60, "cases: ${cases.size}")
        assertTrue(cases.any { it.isHtml } && cases.any { !it.isHtml }, "both platforms")
        val wrong = ArrayList<String>()
        for (c in cases) {
            if (c.fields.none { it.card == "cc-number" && it.value == card.number }) wrong += "${c.case}: no real card number"
            if (c.capture.number != card.number) wrong += "${c.case}: the capture must be the real card"
            for (f in c.fields) {
                if (f.save != (f.card in savedParts)) wrong += "${c.case}/${f.key}: save must follow the card kind"
                if (f.card == "none" && f.value in setOf(card.number, card.csc, card.expYear, "${card.expMonth}/${card.expYear.takeLast(2)}")) {
                    wrong += "${c.case}/${f.key}: a document field must not carry the card's own value"
                }
            }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
        // Every shape the problem names is here.
        for (name in listOf(
            "tel passport expiry beside a card",
            "number passport expiry beside a card",
            "passport expiry month and year lists",
            "passport expiry known only by its label",
            "text passport year, four numeric digits, before the code box",
            "app passport year, numeric, before the code box",
            "airline checkout: passenger and passport, then the card",
            "control: card form by labels only",
            "control: Passportal store names its card fields",
            "control: Visage shop names its card fields",
        )) CardDocumentRig.case(name)
    }

    @Test
    fun theFillWalkGivesEachFieldItsCardKind() {
        val wrong = ArrayList<String>()
        for (c in CardDocumentRig.cases) {
            val kinds = CardDocumentSeam.fillKinds(c.fields).map { CardDocumentSeam.cardName(it) }
            for ((i, f) in c.fields.withIndex()) {
                if (kinds[i] != f.card) wrong += "${c.case}/${f.key}: card kind wanted ${f.card}, got ${kinds[i]}"
            }
        }
        assertTrue(wrong.isEmpty(), "fill walk:\n" + wrong.joinToString("\n"))
    }

    @Test
    fun theSaveWalkReadsNoDocumentFieldAsTheCard() {
        val wrong = ArrayList<String>()
        for (c in CardDocumentRig.cases) {
            val kinds = CardDocumentSeam.saveKinds(c.fields).map { CardDocumentSeam.cardName(it) }
            for ((i, f) in c.fields.withIndex()) {
                val read = kinds[i] in savedParts
                if (read != f.save) wrong += "${c.case}/${f.key}: save may touch the card wanted ${f.save}, got $read (${kinds[i]})"
                if (f.save && kinds[i] != f.card) wrong += "${c.case}/${f.key}: save reads it as ${kinds[i]}, wanted ${f.card}"
            }
        }
        assertTrue(wrong.isEmpty(), "save walk:\n" + wrong.joinToString("\n"))
    }

    @Test
    fun aSaveCapturesOnlyTheRealCard() {
        val wrong = ArrayList<String>()
        for (c in CardDocumentRig.cases) {
            val got = CardDocumentSeam.extractCard(c.fields.map { it to it.value }, CardDocumentRig.packageOf(c))
            val parts = CardDocumentRig.Capture(got?.number, got?.expMonth, got?.expYear, got?.securityCode)
            if (parts != c.capture) wrong += "${c.case}: capture wanted ${c.capture}, got $parts"
        }
        assertTrue(wrong.isEmpty(), "capture:\n" + wrong.joinToString("\n"))
    }

    @Test
    fun cardFillWritesOnlyTheCardsOwnFields() {
        val stored = CardDocumentSeam.storedCard(card)
        val wrong = ArrayList<String>()
        for (c in CardDocumentRig.cases) {
            val focus = c.fields.indexOfFirst { it.card == "cc-number" && it.value == card.number }
            val written = CardDocumentSeam.cardWrites(CardDocumentSeam.formOf(c, focus), stored).toSet()
            for ((i, f) in c.fields.withIndex()) {
                val wanted = f.card != "none"
                if ((i in written) != wanted) wrong += "${c.case}/${f.key}: written wanted $wanted, got ${i in written}"
            }
        }
        assertTrue(wrong.isEmpty(), "card fill:\n" + wrong.joinToString("\n"))
    }

    @Test
    fun controlsStillFillAndCaptureTheWholeCard() {
        val stored = CardDocumentSeam.storedCard(card)
        val controls = CardDocumentRig.cases.filter { it.case.startsWith("control:") }
        assertTrue(controls.size >= 8, "controls: ${controls.size}")
        for (c in controls) {
            val focus = c.fields.indexOfFirst { it.card == "cc-number" }
            val written = CardDocumentSeam.cardWrites(CardDocumentSeam.formOf(c, focus), stored).toSet()
            assertEquals(c.fields.indices.toSet(), written, "${c.case}: every field of a real card form fills")
            val got = CardDocumentSeam.extractCard(c.fields.map { it to it.value }, CardDocumentRig.packageOf(c))
            assertEquals(card.number, got?.number, "${c.case}: the card is captured")
            assertEquals(card.expMonth, got?.expMonth, c.case)
            assertEquals(card.expYear, got?.expYear, c.case)
        }
    }
}
