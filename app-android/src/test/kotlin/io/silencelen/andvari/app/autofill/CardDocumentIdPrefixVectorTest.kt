package io.silencelen.andvari.app.autofill

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Grades spec/test-vectors/next/card-document-id-prefix.json on Android, as a browser hands the page to the service
 * (CardDocumentSeam.signalOf). A Django checkout gives each field the id id_ followed by its name: its card fields
 * (card_number, card_expiry, card_cvc) still fill and save as the card, while a real ID card field gets nothing,
 * whether its name or only its label says so. A masked field named like a card code that also names a document never
 * becomes the card code. Every mismatch is listed, not only the first.
 */
class CardDocumentIdPrefixVectorTest {
    private val savedParts = setOf("cc-number", "cc-exp", "cc-exp-month", "cc-exp-year", "cc-csc")

    private val doc: JsonObject = Json.parseToJsonElement(
        listOf(
            File("../spec/test-vectors/next/card-document-id-prefix.json"),
            File("spec/test-vectors/next/card-document-id-prefix.json"),
        ).firstOrNull { it.isFile }?.readText() ?: error("card-document-id-prefix.json not found"),
    ).jsonObject

    private fun JsonElement?.textOrNull(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

    private fun fieldOf(o: JsonObject): CardDocumentRig.Field {
        val h = o.getValue("html").jsonObject
        val html = CardDocumentRig.Html(
            tag = h.getValue("tag").jsonPrimitive.content,
            type = h["type"].textOrNull(),
            name = h["name"].textOrNull(),
            id = h["id"].textOrNull(),
            label = h["label"].textOrNull(),
            ariaLabel = h["ariaLabel"].textOrNull(),
            placeholder = h["placeholder"].textOrNull(),
            autocomplete = h["autocomplete"].textOrNull(),
            maxlength = h["maxlength"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int,
            inputmode = h["inputmode"].textOrNull(),
            options = h["options"]?.takeIf { it !is JsonNull }?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
        )
        return CardDocumentRig.Field(
            key = o.getValue("key").jsonPrimitive.content,
            html = html,
            native = null,
            value = o.getValue("value").jsonPrimitive.content,
            card = o.getValue("card").jsonPrimitive.content,
            save = o.getValue("save").jsonPrimitive.boolean,
        )
    }

    private val card: CardDocumentRig.Card = doc.getValue("card").jsonObject.let { c ->
        CardDocumentRig.Card(
            number = c.getValue("number").jsonPrimitive.content,
            expMonth = c.getValue("expMonth").jsonPrimitive.content,
            expYear = c.getValue("expYear").jsonPrimitive.content,
            csc = c.getValue("csc").jsonPrimitive.content,
            name = c.getValue("name").jsonPrimitive.content,
        )
    }

    private val cases: List<CardDocumentRig.Case> = doc.getValue("cases").jsonArray.map { it.jsonObject }.map { o ->
        val cap = o.getValue("capture").jsonObject
        CardDocumentRig.Case(
            case = o.getValue("case").jsonPrimitive.content,
            platform = o.getValue("platform").jsonPrimitive.content,
            fields = o.getValue("fields").jsonArray.map { fieldOf(it.jsonObject) },
            capture = CardDocumentRig.Capture(cap["number"].textOrNull(), cap["expMonth"].textOrNull(), cap["expYear"].textOrNull(), cap["csc"].textOrNull()),
        )
    }

    @Test
    fun theVectorFileHoldsTheDjangoCardFieldsAndTheIdCardFields() {
        assertTrue(cases.size in 5..20 && cases.all { it.isHtml }, "cases: ${cases.size}")
        val html = cases.flatMap { c -> c.fields.map { it.html!! } }
        for (id in listOf("id_card_number", "id_card_expiry", "id_card_cvc", "id_id_card")) assertTrue(html.any { it.id == id }, id)
        assertTrue(html.any { it.name == "idcard" })
        assertTrue(html.any { it.label == "ID card number" && it.name == "doc_no" })
        assertTrue(html.any { it.type == "password" && it.name == "passport_cvc" })
        assertTrue(html.any { it.name == "number" && it.id == "id_card_number" && it.label == null })
        assertTrue(html.any { it.name == "card-number" && it.id == "id-card-number" && it.label == null })
    }

    @Test
    fun theFillAndSaveWalksGiveEachFieldItsCardKind() {
        val wrong = ArrayList<String>()
        for (c in cases) {
            val fill = CardDocumentSeam.fillKinds(c.fields).map { CardDocumentSeam.cardName(it) }
            val save = CardDocumentSeam.saveKinds(c.fields).map { CardDocumentSeam.cardName(it) }
            for ((i, f) in c.fields.withIndex()) {
                if (fill[i] != f.card) wrong += "${c.case}/${f.key}: fill kind wanted ${f.card}, got ${fill[i]}"
                if ((save[i] in savedParts) != f.save) wrong += "${c.case}/${f.key}: save may touch the card wanted ${f.save}, got ${save[i]}"
            }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    @Test
    fun aSaveCapturesOnlyTheRealCard() {
        val wrong = ArrayList<String>()
        for (c in cases) {
            val got = CardDocumentSeam.extractCard(c.fields.map { it to it.value }, CardDocumentRig.packageOf(c))
            val parts = CardDocumentRig.Capture(got?.number, got?.expMonth, got?.expYear, got?.securityCode)
            if (parts != c.capture) wrong += "${c.case}: capture wanted ${c.capture}, got $parts"
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    @Test
    fun cardFillWritesOnlyTheCardsOwnFields() {
        val stored = CardDocumentSeam.storedCard(card)
        val wrong = ArrayList<String>()
        for (c in cases) {
            val focus = c.fields.indexOfFirst { it.card == "cc-number" }
            val written = CardDocumentSeam.cardWrites(CardDocumentSeam.formOf(c, focus), stored).toSet()
            for ((i, f) in c.fields.withIndex()) {
                val wanted = f.card != "none"
                if ((i in written) != wanted) wrong += "${c.case}/${f.key}: written wanted $wanted, got ${i in written}"
            }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }
}
