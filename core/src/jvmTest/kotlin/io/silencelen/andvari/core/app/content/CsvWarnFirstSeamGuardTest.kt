package io.silencelen.andvari.core.app.content

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared code's side of the CSV warn-first seams, read from the sources (JVM only): the seams carry no stand-in
 * left from before the change, and every road into the CSV maker takes the same acknowledgements, the debug-only
 * iPhone road included, so no road is left that makes a CSV on the formula tick alone.
 */
class CsvWarnFirstSeamGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile
    private val seams = listOf(
        "core/src/commonTest/kotlin/io/silencelen/andvari/core/app/content/CsvWarnFirstSeam.kt",
        "core/src/commonTest/kotlin/io/silencelen/andvari/core/iphone/CsvWarnFirstPhoneSeam.kt",
    ).map { repo.resolve(it) }

    /**
     * The parameter list of every declaration `fun <name>(...)` in the shared code's main sources, by file: names and
     * types only (an interface's default value is left out, as its overrides carry none).
     */
    private fun declared(name: String): List<Pair<String, String>> {
        val roots = listOf("core/src/commonMain/kotlin", "core/src/iosMain/kotlin", "core/src/jvmMain/kotlin").map { repo.resolve(it) }.filter { it.isDirectory }
        val pattern = Regex("""\bfun\s+$name\s*\(([^)]*)\)""")
        fun shape(params: String): String = params.split(",").map { it.substringBefore("=").replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }.joinToString(", ")
        return roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList() }
            .flatMap { f -> pattern.findAll(f.readText()).map { f.name to shape(it.groupValues[1]) }.toList() }
    }

    @Test
    fun theSeamsHoldNoStandInFromBeforeTheChange() {
        for (f in seams) {
            assertTrue(f.isFile, "the seam is in place: $f")
            val text = f.readText()
            assertFalse(text.contains("// TODAY MIRROR"), "${f.name}: a body still mirrors today's code")
            assertFalse(Regex("""val (WARNING|TICK)_WORDS: String\? = null""").containsMatchIn(text), "${f.name}: a placeholder is still unset")
        }
    }

    @Test
    fun everyCsvMakerInTheSharedCodeTakesTheSameAcknowledgements() {
        val makers = declared("csvFile")
        assertTrue(makers.size >= 3, "the bed: the content's interface, its controller and the ports are found: $makers")
        val shapes = makers.map { it.second }.toSet()
        assertEquals(1, shapes.size, "every csvFile takes the same parameters: $makers")
        assertFalse(shapes.single() == "acknowledged: Boolean", "the formula tick alone no longer makes a CSV: $makers")
        val ios = declared("exportCsvData")
        for ((file, params) in ios) {
            assertFalse(params == "acknowledged: Boolean", "$file: the iPhone's CSV data takes the plain-text tick too")
        }
    }
}
