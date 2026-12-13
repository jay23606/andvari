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
 * Reads spec/test-vectors/next/password-fields.json into plain rows. No product code here: every product call the
 * tests make goes through [PassWordsSeam].
 */
internal object PassWordsRig {
    /** One field as the page or the app declares it. Html rows fill the html half, native rows the android half. */
    class FieldRow(
        val platform: String,
        val type: String?,
        val name: String?,
        val id: String?,
        val autocomplete: String?,
        val ariaLabel: String?,
        val placeholder: String?,
        val idEntry: String?,
        val hint: String?,
        val autofillHints: List<String>,
        val inputTypeClass: Int,
        val inputTypeVariation: Int,
    ) {
        val isHtml: Boolean get() = platform == "html"
    }

    class FieldCase(val case: String, val row: FieldRow, val fill: Boolean, val save: Boolean, val replaces: String?)

    class FormField(val key: String, val row: FieldRow, val value: String?)

    class FormCase(
        val case: String,
        val fields: List<FormField>,
        val storedUsername: String,
        val storedPassword: String,
        val fill: List<String>,
        val capture: String?,
    ) {
        val isHtml: Boolean get() = fields.all { it.row.isHtml }
        fun valueOf(key: String): String? = fields.first { it.key == key }.value
    }

    /** The page's site for html rows, and the apps the rows run in. */
    const val PAGE_DOMAIN = "airline.example"
    const val PAGE_SCHEME = "https"
    const val BROWSER_PACKAGE = "com.android.chrome"
    const val APP_PACKAGE = "com.airline.app"

    private val file: File = listOf(
        File("../spec/test-vectors/next/password-fields.json"),
        File("spec/test-vectors/next/password-fields.json"),
    ).firstOrNull { it.isFile } ?: error("password-fields.json not found from ${File(".").absolutePath}")

    private val doc: JsonObject by lazy { Json.parseToJsonElement(file.readText()).jsonObject }

    private fun JsonElement?.textOrNull(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

    private fun rowOf(o: JsonObject): FieldRow {
        val platform = o.getValue("platform").jsonPrimitive.content
        return if (platform == "html") {
            val h = o.getValue("html").jsonObject
            FieldRow(
                platform = platform,
                type = h["type"].textOrNull(),
                name = h["name"].textOrNull(),
                id = h["id"].textOrNull(),
                autocomplete = h["autocomplete"].textOrNull(),
                ariaLabel = h["ariaLabel"].textOrNull(),
                placeholder = h["placeholder"].textOrNull(),
                idEntry = null,
                hint = null,
                autofillHints = emptyList(),
                inputTypeClass = 0,
                inputTypeVariation = 0,
            )
        } else {
            require(platform == "android") { "unknown platform $platform" }
            val a = o.getValue("android").jsonObject
            FieldRow(
                platform = platform,
                type = null,
                name = null,
                id = null,
                autocomplete = null,
                ariaLabel = null,
                placeholder = null,
                idEntry = a["idEntry"].textOrNull(),
                hint = a["hint"].textOrNull(),
                autofillHints = a.getValue("autofillHints").jsonArray.map { it.jsonPrimitive.content },
                inputTypeClass = a.getValue("inputTypeClass").jsonPrimitive.int,
                inputTypeVariation = a.getValue("inputTypeVariation").jsonPrimitive.int,
            )
        }
    }

    val fields: List<FieldCase> by lazy {
        doc.getValue("fields").jsonArray.map { it.jsonObject }.map { o ->
            FieldCase(
                case = o.getValue("case").jsonPrimitive.content,
                row = rowOf(o),
                fill = o.getValue("fill").jsonPrimitive.boolean,
                save = o.getValue("save").jsonPrimitive.boolean,
                replaces = o["replaces"].textOrNull(),
            )
        }
    }

    val forms: List<FormCase> by lazy {
        doc.getValue("forms").jsonArray.map { it.jsonObject }.map { o ->
            val stored = o.getValue("stored").jsonObject
            FormCase(
                case = o.getValue("case").jsonPrimitive.content,
                fields = o.getValue("fields").jsonArray.map { it.jsonObject }.map { f ->
                    FormField(f.getValue("key").jsonPrimitive.content, rowOf(f), f["value"].textOrNull())
                },
                storedUsername = stored.getValue("username").jsonPrimitive.content,
                storedPassword = stored.getValue("password").jsonPrimitive.content,
                fill = o.getValue("fill").jsonArray.map { it.jsonPrimitive.content },
                capture = o["capture"].textOrNull(),
            )
        }
    }

    fun form(case: String): FormCase = forms.firstOrNull { it.case == case } ?: error("no form named '$case' in the vectors")
}
