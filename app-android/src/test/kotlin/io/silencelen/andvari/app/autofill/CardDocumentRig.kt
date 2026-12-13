package io.silencelen.andvari.app.autofill

import java.io.File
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
 * Reads spec/test-vectors/next/card-document-fields.json into plain rows. No product code here: every product call
 * the tests make goes through [CardDocumentSeam].
 */
internal object CardDocumentRig {
    /** One html control as the page declares it (null = attribute absent). [options]: a list's choices. */
    class Html(
        val tag: String,
        val type: String?,
        val name: String?,
        val id: String?,
        val label: String?,
        val ariaLabel: String?,
        val placeholder: String?,
        val autocomplete: String?,
        val maxlength: Int?,
        val inputmode: String?,
        val options: List<String>,
    ) {
        val isList: Boolean get() = tag == "select"
    }

    /** One view of an app as it declares itself. */
    class Native(
        val idEntry: String?,
        val hint: String?,
        val autofillHints: List<String>,
        val inputTypeClass: Int,
        val inputTypeVariation: Int,
        val maxTextLength: Int,
    )

    /**
     * One field of a form. [card]: the card kind it must have after the form-level refinement ("none", "cc-number",
     * "cc-exp", "cc-exp-month", "cc-exp-year", "cc-csc", "cc-name", "cc-type"). [save]: a save from it may touch the
     * stored card's number, expiry or card code.
     */
    class Field(val key: String, val html: Html?, val native: Native?, val value: String, val card: String, val save: Boolean) {
        val isHtml: Boolean get() = html != null
    }

    /** What a save of the whole form must read as the card (null: nothing for that part). */
    data class Capture(val number: String?, val expMonth: String?, val expYear: String?, val csc: String?)

    class Case(val case: String, val platform: String, val fields: List<Field>, val capture: Capture) {
        val isHtml: Boolean get() = platform == "html"
        fun index(key: String): Int = fields.indexOfFirst { it.key == key }.also { require(it >= 0) { "no field $key in $case" } }
    }

    /** The one real card every form types: the only number, expiry and code a capture may return. */
    class Card(val number: String, val expMonth: String, val expYear: String, val csc: String, val name: String)

    /** The page's site for html cases, and the apps the cases run in. */
    const val PAGE_DOMAIN = "airline.example"
    const val PAGE_SCHEME = "https"
    const val BROWSER_PACKAGE = "com.android.chrome"
    const val APP_PACKAGE = "com.airline.app"

    private val file: File = listOf(
        File("../spec/test-vectors/next/card-document-fields.json"),
        File("spec/test-vectors/next/card-document-fields.json"),
    ).firstOrNull { it.isFile } ?: error("card-document-fields.json not found from ${File(".").absolutePath}")

    private val doc: JsonObject by lazy { Json.parseToJsonElement(file.readText()).jsonObject }

    private fun JsonElement?.textOrNull(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

    private fun JsonElement?.intOrNull(): Int? = if (this == null || this is JsonNull) null else jsonPrimitive.int

    private fun JsonElement?.texts(): List<String> = if (this == null || this is JsonNull) emptyList() else jsonArray.map { it.jsonPrimitive.content }

    private fun fieldOf(o: JsonObject): Field {
        val html = o["html"]?.takeIf { it !is JsonNull }?.jsonObject?.let { h ->
            Html(
                tag = h.getValue("tag").jsonPrimitive.content,
                type = h["type"].textOrNull(),
                name = h["name"].textOrNull(),
                id = h["id"].textOrNull(),
                label = h["label"].textOrNull(),
                ariaLabel = h["ariaLabel"].textOrNull(),
                placeholder = h["placeholder"].textOrNull(),
                autocomplete = h["autocomplete"].textOrNull(),
                maxlength = h["maxlength"].intOrNull(),
                inputmode = h["inputmode"].textOrNull(),
                options = h["options"].texts(),
            )
        }
        val native = o["android"]?.takeIf { it !is JsonNull }?.jsonObject?.let { a ->
            Native(
                idEntry = a["idEntry"].textOrNull(),
                hint = a["hint"].textOrNull(),
                autofillHints = a["autofillHints"].texts(),
                inputTypeClass = a.getValue("inputTypeClass").jsonPrimitive.int,
                inputTypeVariation = a.getValue("inputTypeVariation").jsonPrimitive.int,
                maxTextLength = a.getValue("maxTextLength").jsonPrimitive.int,
            )
        }
        require((html == null) != (native == null)) { "a field is html or android, not both" }
        return Field(
            key = o.getValue("key").jsonPrimitive.content,
            html = html,
            native = native,
            value = o.getValue("value").jsonPrimitive.content,
            card = o.getValue("card").jsonPrimitive.content,
            save = o.getValue("save").jsonPrimitive.boolean,
        )
    }

    val card: Card by lazy {
        val c = doc.getValue("card").jsonObject
        Card(
            number = c.getValue("number").jsonPrimitive.content,
            expMonth = c.getValue("expMonth").jsonPrimitive.content,
            expYear = c.getValue("expYear").jsonPrimitive.content,
            csc = c.getValue("csc").jsonPrimitive.content,
            name = c.getValue("name").jsonPrimitive.content,
        )
    }

    val cases: List<Case> by lazy {
        doc.getValue("cases").jsonArray.map { it.jsonObject }.map { o ->
            val cap = o.getValue("capture").jsonObject
            Case(
                case = o.getValue("case").jsonPrimitive.content,
                platform = o.getValue("platform").jsonPrimitive.content,
                fields = o.getValue("fields").jsonArray.map { fieldOf(it.jsonObject) },
                capture = Capture(cap["number"].textOrNull(), cap["expMonth"].textOrNull(), cap["expYear"].textOrNull(), cap["csc"].textOrNull()),
            )
        }
    }

    fun case(name: String): Case = cases.firstOrNull { it.case == name } ?: error("no case named '$name' in the vectors")

    fun packageOf(c: Case): String = if (c.isHtml) BROWSER_PACKAGE else APP_PACKAGE
}
