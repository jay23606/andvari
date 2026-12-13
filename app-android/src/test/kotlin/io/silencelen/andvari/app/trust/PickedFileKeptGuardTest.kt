package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A guard over the app's own source: no code removes a document except the functions named in
 * [PickedFileKeptSeam.MAY_REMOVE_DOCUMENT], each of which removes only an empty document the app made. The scan is
 * checked on a planted source first. And two wiring checks: the export panel goes through the seam's two product calls,
 * and the seam itself holds no transcript of the panel any more.
 */
class PickedFileKeptGuardTest {
    @Test
    fun theScanFindsEveryPlantedRemovalAndNothingElse() {
        val planted = """
            package planted

            import android.provider.DocumentsContract.deleteDocument as drop

            /** deleteDocument in a doc comment is only words. */
            internal fun Panel(uri: Uri) {
                // deleteDocument(resolver, uri) in a line comment
                /* deleteDocument(resolver, uri) in a /* nested */ block comment */
                val words = "deleteDocument(resolver, uri) in a string"
                val quote = '"'
                val go = { DocumentsContract
                    .deleteDocument(resolver, uri) }
                fun removeEmptyMade(u: Uri) { DocumentsContract.deleteDocument(resolver, u) }
            }

            internal fun removeEmptyMade(uri: Uri): Boolean {
                if (size(uri) != 0L) return false
                return DocumentsContract.deleteDocument(resolver, uri)
            }

            internal fun dropAll(uri: Uri) = runCatching {
                context.contentResolver.delete(uri, null, null)
            }

            internal fun take(uri: Uri) = listOf(uri).forEach(DocumentsContract::deleteDocument)

            internal fun gone(uri: Uri) = DocumentsContract.removeDocument(resolver, uri, parent)
        """.trimIndent()
        assertEquals(
            listOf("top level", "Panel", "removeEmptyMade", "removeEmptyMade", "dropAll", "take", "gone"),
            RemovalScan.hits(planted, emptySet()),
            "with no function allowed, every removal is found, and no mention in a comment or a string",
        )
        assertEquals(
            listOf("top level", "Panel", "dropAll", "take", "gone"),
            RemovalScan.hits(planted, setOf("removeEmptyMade")),
            "an allowed function's removals pass (the innermost function counts); the lambda in Panel does not",
        )
        assertEquals("Panel", RemovalScan.enclosing(planted, planted.indexOf("val go")), "the enclosing function of a line")
    }

    private fun mainSources(): List<File> =
        File("src/main/kotlin").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.sortedBy { it.path }.toList()

    @Test
    fun noAppCodeRemovesADocumentOutsideTheNamedRemovers() {
        val sources = mainSources()
        assertTrue(sources.size > 50, "control: the app's sources are read (${sources.size})")
        assertTrue(sources.any { it.name == "VaultTransferScreens.kt" }, "control: the export screens are among them")
        val hits = sources.flatMap { f -> RemovalScan.hits(f.readText(), PickedFileKeptSeam.MAY_REMOVE_DOCUMENT).map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), hits, "a document is removed only by a named remover of empty documents the app made")
    }

    @Test
    fun everyNamedRemoverIsInTheApp() {
        val code = mainSources().joinToString("\n") { RemovalScan.code(it.readText()) }
        for (name in PickedFileKeptSeam.MAY_REMOVE_DOCUMENT) {
            assertTrue(Regex("\\bfun\\s+(?:[A-Za-z_][\\w<>,?* ]*\\.)?" + name + "\\s*\\(").containsMatchIn(code), "no function $name in the app")
        }
    }

    @Test
    fun theExportPanelGoesThroughTheGateAndTheFlow() {
        val src = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultTransferScreens.kt").readText()
        val panel = assertNotNull(RemovalScan.bodyOf(src, "ExportPanel"), "control: the export panel is found")
        assertTrue(PickedFileKeptSeam.GATE_CALL in panel, "the main action goes through the gate: ${PickedFileKeptSeam.GATE_CALL}")
        assertTrue(PickedFileKeptSeam.AFTER_PICK_CALL in panel, "the picker's answer goes through the flow: ${PickedFileKeptSeam.AFTER_PICK_CALL}")
    }

    @Test
    fun theSeamHoldsNoTranscriptOfThePanel() {
        val seam = File("src/test/kotlin/io/silencelen/andvari/app/trust/PickedFileKeptSeam.kt").readText()
        assertTrue("TODAY MIRROR" !in seam, "every seam entry calls product code: no TODAY MIRROR body is left")
    }
}

/**
 * Finds the calls that remove a document (DocumentsContract's deleteDocument or removeDocument, by any form of the
 * name, and a content resolver's delete) in Kotlin source, outside comments and string contents, and names the
 * innermost function each one is in.
 */
internal object RemovalScan {
    private val removal = Regex("\\bdeleteDocument\\b|\\bremoveDocument\\b|[Rr]esolver\\s*[?]?[.]\\s*delete\\s*\\(")
    private val funDecl = Regex("\\bfun\\s+(?:<[^>]*>\\s*)?(?:[A-Za-z_][\\w<>,?* ]*\\.)?([A-Za-z_]\\w*)\\s*\\(")

    /** [src] with comments and the contents of strings and characters turned to spaces; offsets and lines stay. */
    fun code(src: String): String {
        val out = src.toCharArray()
        val n = src.length
        fun blank(from: Int, to: Int) {
            for (k in from until minOf(to, n)) if (out[k] != '\n') out[k] = ' '
        }
        var i = 0
        while (i < n) {
            when {
                src.startsWith("//", i) -> {
                    val e = src.indexOf('\n', i).let { if (it < 0) n else it }
                    blank(i, e)
                    i = e
                }
                src.startsWith("/*", i) -> {
                    var depth = 0
                    var k = i
                    while (k < n) {
                        if (src.startsWith("/*", k)) {
                            depth++
                            k += 2
                        } else if (src.startsWith("*/", k)) {
                            depth--
                            k += 2
                            if (depth == 0) break
                        } else {
                            k++
                        }
                    }
                    blank(i, k)
                    i = k
                }
                src.startsWith("\"\"\"", i) -> {
                    val e = src.indexOf("\"\"\"", i + 3).let { if (it < 0) n else it }
                    blank(i + 3, e)
                    i = e + 3
                }
                src[i] == '"' -> {
                    var k = i + 1
                    while (k < n && src[k] != '"' && src[k] != '\n') k += if (src[k] == '\\') 2 else 1
                    blank(i + 1, k)
                    i = k + 1
                }
                src[i] == '\'' -> {
                    var k = i + 1
                    if (k < n && src[k] == '\\') k += 2
                    while (k < n && src[k] != '\'' && src[k] != '\n') k++
                    blank(i + 1, k)
                    i = k + 1
                }
                else -> i++
            }
        }
        return out.concatToString()
    }

    /** The body of each function in [code]: its name and the span of its block or expression; none for an abstract one. */
    private fun bodies(code: String): List<Triple<String, Int, Int>> = funDecl.findAll(code).mapNotNull { m ->
        val open = m.range.last
        val close = matching(code, open, '(', ')') ?: return@mapNotNull null
        var k = close + 1
        var depth = 0
        while (k < code.length) {
            val ch = code[k]
            when {
                ch == '(' || ch == '<' -> depth++
                ch == ')' || ch == '>' -> if (code[k - 1] != '-') depth--
                depth == 0 && ch == '{' -> {
                    val end = matching(code, k, '{', '}') ?: return@mapNotNull null
                    return@mapNotNull Triple(m.groupValues[1], k, end)
                }
                depth == 0 && ch == '=' -> return@mapNotNull Triple(m.groupValues[1], k, expressionEnd(code, k + 1))
                depth == 0 && (ch == '}' || ch == ';') -> return@mapNotNull null
                depth == 0 && code.startsWith("fun ", k) -> return@mapNotNull null
            }
            k++
        }
        null
    }.toList()

    private fun matching(code: String, at: Int, open: Char, close: Char): Int? {
        var depth = 0
        for (k in at until code.length) {
            if (code[k] == open) depth++
            if (code[k] == close) {
                depth--
                if (depth == 0) return k
            }
        }
        return null
    }

    /** An expression body ends at a line break outside brackets, unless the next line goes on with a call. */
    private fun expressionEnd(code: String, from: Int): Int {
        var depth = 0
        var k = from
        while (k < code.length) {
            when (code[k]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> {
                    depth--
                    if (depth < 0) return k
                }
                '\n' -> if (depth == 0) {
                    val next = code.substring(k + 1).trimStart()
                    if (!next.startsWith(".") && !next.startsWith("?.")) return k
                }
            }
            k++
        }
        return code.length
    }

    /** The innermost function [at] is in, or "top level". */
    fun enclosing(src: String, at: Int): String {
        val inner = bodies(code(src)).filter { at in it.second..it.third }.maxByOrNull { it.second }
        return inner?.first ?: "top level"
    }

    /** The text of the function [name]'s body, comments and strings blanked; null when there is none. */
    fun bodyOf(src: String, name: String): String? {
        val code = code(src)
        return bodies(code).firstOrNull { it.first == name }?.let { code.substring(it.second, it.third + 1) }
    }

    /** Each removal not inside a function named in [allowed]: the name of its innermost function, in source order. */
    fun hits(src: String, allowed: Set<String>): List<String> {
        val code = code(src)
        val bodies = bodies(code)
        return removal.findAll(code).mapNotNull { h ->
            val inner = bodies.filter { h.range.first in it.second..it.third }.maxByOrNull { it.second }
            val name = inner?.first ?: "top level"
            name.takeUnless { inner != null && it in allowed }
        }.toList()
    }
}
