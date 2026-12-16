package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Consumes spec/test-vectors/itemcounter.json, the same file the web and the extension grade: the per-item counter's
 * parse rule, the value a push seal writes, and what a device does with a delivered row, through the one helper both
 * core engines and both seals use. One rule on every engine, or one device keeps what another shows.
 */
class ItemCounterVectorsTest {
    private val v: JsonObject = Json.parseToJsonElement(readVector("itemcounter.json")).jsonObject

    private fun JsonObject.name(): String = getValue("name").jsonPrimitive.content

    private fun JsonObject.longOrNull(key: String): Long? = (get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.long

    private fun JsonObject.mark(): ItemCounterSeam.Mark? =
        (get("mark") as? JsonObject)?.let { ItemCounterSeam.Mark(it.getValue("v").jsonPrimitive.long, it.getValue("deleted").jsonPrimitive.boolean) }

    private fun part(name: String): List<JsonObject> = v.getValue(name).jsonArray.map { it.jsonObject }

    @Test
    fun theFilesCeiling_isTheTests() {
        assertEquals(ItemCounterSeam.CEILING, v.getValue("ceiling").jsonPrimitive.long)
    }

    @Test
    fun parse() {
        for (c in part("parse")) {
            assertEquals(c.getValue("expected").jsonPrimitive.long, ItemCounterSeam.parse(c.getValue("docJson").jsonPrimitive.content), c.name())
        }
    }

    @Test
    fun next() {
        for (c in part("next")) {
            assertEquals(c.getValue("expected").jsonPrimitive.long, ItemCounterSeam.next(c.mark(), c.longOrNull("held"), c.longOrNull("queued")), c.name())
        }
    }

    @Test
    fun verdict() {
        for (c in part("verdict")) {
            val got = ItemCounterSeam.verdict(c.mark(), c.longOrNull("held"), c.getValue("delivered").jsonPrimitive.long, c.getValue("conflict").jsonPrimitive.boolean)
            assertEquals(c.getValue("expected").jsonPrimitive.content, got, c.name())
        }
    }

    @Test
    fun everyVerdictInTheFile_isOneOfTheFive() {
        val five = setOf("apply", "keep-held", "keep-deleted", "set-aside", "conflict-copy-held")
        for (c in part("verdict")) assertTrue(c.getValue("expected").jsonPrimitive.content in five, c.name())
    }
}
