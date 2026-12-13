package io.silencelen.andvari.app.autofill

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The save asks the same gate the fill asks, at save time: one function reads the app's identity and decides, the fill
 * calls it before it releases an app login, and the save sheet's path calls it before the capture is queued. A copy of
 * the gate's rule for the save (a second call of the decision, a second read of the remembered signer) would drift.
 *
 * Read from the source under app-android/src/main/kotlin. The names are the seam's ([AppSaveGateSeam.GATE_FUNCTION],
 * [AppSaveGateSeam.SAVE_PATH]).
 */
class SaveAsksTheFillGateTest {
    private val main = File("src/main/kotlin")

    private fun sources(): Map<String, String> =
        main.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.relativeTo(main).path to it.readText() }

    private fun offsets(text: String, needle: String): List<Int> {
        val out = ArrayList<Int>()
        var i = text.indexOf(needle)
        while (i >= 0) {
            out += i
            i = text.indexOf(needle, i + needle.length)
        }
        return out
    }

    /** The name of the function a declaration line starting at [signature] declares. */
    private fun nameIn(signature: String): String {
        val head = signature.substringAfter("fun ").substringBefore('(').trim()
        return (if (head.startsWith("<")) head.substringAfter('>') else head).substringAfterLast('.').trim()
    }

    /** The name of the function whose body holds offset [at]: the nearest declaration before it. */
    private fun enclosingFunction(text: String, at: Int): String {
        val f = text.lastIndexOf("fun ", at)
        assertTrue(f >= 0, "no function encloses offset $at")
        return nameIn(text.substring(f, text.indexOf('(', f) + 1))
    }

    /**
     * The function declared at [signature] in [text], from its line to its end: every later line indented deeper, a
     * line at its own indent that closes its parameters, and its closing brace.
     */
    private fun bodyOf(text: String, signature: String, where: String): String {
        val start = text.indexOf(signature)
        assertTrue(start >= 0, "$where: no function starting with $signature")
        val lineStart = text.lastIndexOf('\n', start) + 1
        val lines = text.substring(lineStart).lines()
        val indent = lines[0].length - lines[0].trimStart().length
        val out = StringBuilder(lines[0]).append('\n')
        for (l in lines.drop(1)) {
            if (l.isBlank()) {
                out.append('\n')
                continue
            }
            val t = l.trimStart()
            if (l.length - t.length <= indent) {
                if (t.startsWith(")")) {
                    out.append(l).append('\n')
                    continue
                }
                if (t.startsWith("}")) out.append(l)
                break
            }
            out.append(l).append('\n')
        }
        return out.toString()
    }

    @Test
    fun oneFunctionDecidesForTheAppAndReadsTheRememberedSigner() {
        val gate = AppSaveGateSeam.GATE_FUNCTION
        for (call in listOf("AppFillGate.decide(", "AppSignerBindings.rememberedDigest(")) {
            val sites = sources().flatMap { (path, text) -> offsets(text, call).map { Triple(path, text, it) } }
            assertEquals(1, sites.size, "$call is made in one place only: ${sites.map { it.first }}")
            val (path, text, at) = sites.single()
            assertEquals(gate, enclosingFunction(text, at), "$call is made in the gate function, not in $path's other code")
        }
    }

    @Test
    fun theFillAsksTheGateFunction() {
        val gate = AppSaveGateSeam.GATE_FUNCTION
        val calls = sources().values.sumOf { offsets(it, "$gate(").size - offsets(it, "fun $gate(").size }
        assertTrue(calls >= 1, "the fill calls $gate")
    }

    @Test
    fun theSaveSheetsPathAsksTheGateFunctionAtSaveTime() {
        val gate = AppSaveGateSeam.GATE_FUNCTION
        val path = AppSaveGateSeam.SAVE_PATH
        assertTrue(path.isNotEmpty() && path.first().second.contains("onSaveRequest("), "the save path starts at onSaveRequest")
        val bodies = ArrayList<String>()
        for ((file, signature) in path) {
            val text = File(main, file).readText()
            if (bodies.isNotEmpty()) {
                val name = nameIn(signature)
                assertTrue(bodies.any { it.contains("$name(") }, "$name is part of the save path only if the save path calls it")
            }
            bodies += bodyOf(text, signature, file)
        }
        assertTrue(bodies.any { it.contains("$gate(") }, "the save sheet's path never asks the gate ($gate) before it queues the capture")
    }
}
