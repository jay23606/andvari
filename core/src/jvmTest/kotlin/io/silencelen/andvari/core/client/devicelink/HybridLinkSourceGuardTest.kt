package io.silencelen.andvari.core.client.devicelink

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source guards for the device link's hybrid seal, over the product files that make and read a device link:
 *
 * 1. Neither the device-link verifier (`trust/DeviceLink.kt`) nor its engine (`client/devicelink/WireDeviceLinks.kt`) calls
 *    the form before the hybrid seal: no `Sealed.seal`, `Sealed.open`, `Sealed.isKnown`, `sealTo` or `sealOpen`.
 * 2. The verifier seals and opens `outer` with the hybrid seal under purpose `device-link-outer` and names no other purpose;
 *    it never turns a text into a purpose (`fromAscii`), so no served value can choose one.
 * 3. The server opens no outer and seals nothing (it holds no key of the link); the command-line tool calls no seal of its
 *    own, so its device link is core's.
 * 4. The server's old outer cap is gone from its device-link file: no `1_400`.
 * 5. The vector README names the hybrid device-link vector file, so the file is listed where every client looks.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner is first run on planted texts,
 * so a scanner that finds nothing because it is broken goes red.
 *
 * The lists and patterns pin required boundaries; change one only with a written security review.
 */
class HybridLinkSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core"
    private val verifierFile = "$core/trust/DeviceLink.kt"
    private val engineFile = "$core/client/devicelink/WireDeviceLinks.kt"
    private val serverLinkFile = "server/src/main/kotlin/io/silencelen/andvari/server/DeviceLinks.kt"
    private val vectorReadme = "spec/test-vectors/README.md"

    private fun read(rel: String): String = repo.resolve(rel).also { assertTrue(it.isFile, "$rel exists") }.readText()

    private fun kotlinUnder(rel: String): Map<String, String> {
        val root = repo.resolve(rel)
        assertTrue(root.isDirectory, "$rel exists")
        val out = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.relativeTo(repo).invariantSeparatorsPath to it.readText() }
        assertTrue(out.size > 5, "the walk found the sources under $rel (${out.size} files)")
        return out
    }

    /** [text] without comments: a name in a comment is not a use. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    // ------------------------------------------------------------------ 1. no call of the old form

    private val oldForm = Regex("""\bSealed\s*\.\s*(seal|open|isKnown)\s*\(|\bsealTo\s*\(|\bsealOpen\s*\(""")

    private fun oldFormHits(files: Map<String, String>): List<String> = files.filter { (_, t) -> oldForm.containsMatchIn(code(t)) }.keys.toList()

    @Test
    fun theOldFormScannerFindsPlantedCalls() {
        val planted = mapOf(
            "a.kt" to "val b = Sealed.seal(crypto, nPub, plain)\n",
            "b.kt" to "if (!Sealed.isKnown(x)) return\n",
            "c.kt" to "val p = crypto.sealOpen(pub, sec, box)\n",
            "d.kt" to "val q = crypto.sealTo (pub, plain)\n",
            "e.kt" to "// Sealed.seal( is the old form\nval x = 1\n",
            "f.kt" to "/* crypto.sealTo(pub, plain) */\nval x = 1\n",
            "g.kt" to "val x = HybridSeal.seal(crypto, purpose, pkX, ek, anchor, plain)\n",
        )
        assertEquals(listOf("a.kt", "b.kt", "c.kt", "d.kt"), oldFormHits(planted))
    }

    @Test
    fun neitherTheVerifierNorTheEngineCallsTheOldForm() {
        assertEquals(emptyList(), oldFormHits(mapOf(verifierFile to read(verifierFile), engineFile to read(engineFile))))
    }

    // ------------------------------------------------------------------ 2. the hybrid seal under its one purpose

    private val purposeUse = Regex("""\bHybridPurpose\s*\.\s*([A-Z_]+)\b""")

    private fun purposeProblems(text: String): List<String> {
        val c = code(text)
        val out = ArrayList<String>()
        if (!Regex("""\bHybridSeal\s*\.\s*seal\s*\(""").containsMatchIn(c)) out += "no HybridSeal.seal("
        if (!Regex("""\bHybridSeal\s*\.\s*open\s*\(""").containsMatchIn(c)) out += "no HybridSeal.open("
        val named = purposeUse.findAll(c).map { it.groupValues[1] }.toSet()
        if ("DEVICE_LINK_OUTER" !in named) out += "no HybridPurpose.DEVICE_LINK_OUTER"
        (named - "DEVICE_LINK_OUTER").forEach { out += "names HybridPurpose.$it" }
        if (Regex("""\bfromAscii\s*\(""").containsMatchIn(c)) out += "turns a text into a purpose"
        return out
    }

    @Test
    fun thePurposeScannerFindsPlantedSlips() {
        val good = "val b = HybridSeal.seal(c, HybridPurpose.DEVICE_LINK_OUTER, p, e, a, x)\nval o = HybridSeal.open(c, HybridPurpose.DEVICE_LINK_OUTER, s, p, d, e, b)\n"
        assertEquals(emptyList(), purposeProblems(good))
        assertEquals(listOf("names HybridPurpose.GRANT"), purposeProblems(good + "val g = HybridPurpose.GRANT\n"))
        assertEquals(listOf("turns a text into a purpose"), purposeProblems(good + "val p = HybridPurpose.fromAscii(served)\n"))
        assertEquals(listOf("no HybridSeal.open("), purposeProblems("val b = HybridSeal.seal(c, HybridPurpose.DEVICE_LINK_OUTER, p, e, a, x)\n"))
        assertEquals(listOf("no HybridSeal.seal(", "no HybridSeal.open(", "no HybridPurpose.DEVICE_LINK_OUTER"), purposeProblems("// HybridSeal.seal(HybridPurpose.DEVICE_LINK_OUTER)\n"))
    }

    @Test
    fun theVerifierSealsAndOpensOuterWithTheHybridSealUnderItsOnePurpose() {
        assertEquals(emptyList(), purposeProblems(read(verifierFile)))
    }

    // ------------------------------------------------------------------ 3. the server and the command-line tool

    private val anySeal = Regex("""\bHybridSeal\s*\.|\bSealed\s*\.\s*(seal|open)\s*\(|\bsealTo\s*\(|\bsealOpen\s*\(""")

    private fun sealHits(files: Map<String, String>): List<String> = files.filter { (_, t) -> anySeal.containsMatchIn(code(t)) }.keys.toList()

    @Test
    fun theSealScannerFindsPlantedCalls() {
        val planted = mapOf(
            "a.kt" to "val o = HybridSeal.open(c, p, s, k, d, e, b)\n",
            "b.kt" to "val o = Sealed.open(c, p, s, b)\n",
            "c.kt" to "val x = 1 // HybridSeal.open(\n",
        )
        assertEquals(listOf("a.kt", "b.kt"), sealHits(planted))
    }

    @Test
    fun theServerOpensNoOuter_andTheCommandLineToolSealsNothingOfItsOwn() {
        assertEquals(emptyList(), sealHits(kotlinUnder("server/src/main")), "the server")
        assertEquals(emptyList(), sealHits(kotlinUnder("tools/andvari-cli/src/main")), "the command-line tool")
    }

    // ------------------------------------------------------------------ 4. the old cap

    private fun oldCap(text: String): Boolean = Regex("""\b1_400\b|\b1400\b""").containsMatchIn(code(text))

    @Test
    fun theOldCapScannerFindsAPlantedCap() {
        assertTrue(oldCap("const val OUTER_MAX = 1_400\n"))
        assertTrue(oldCap("const val OUTER_MAX = 1400\n"))
        assertTrue(!oldCap("const val OUTER_MAX = 2_851\n// was 1_400\n"))
    }

    @Test
    fun theServersOldOuterCapIsGone() {
        assertTrue(!oldCap(read(serverLinkFile)), "$serverLinkFile still holds the old outer cap")
    }

    // ------------------------------------------------------------------ 5. the vector README

    @Test
    fun theVectorReadmeNamesTheHybridDeviceLinkFile() {
        val name = HybridLinkTestSeam.VECTOR_FILE.substringAfterLast('/')
        assertTrue(name.endsWith(".json") && name.length > 5)
        assertTrue(read(vectorReadme).contains("`$name`") || read(vectorReadme).contains("`${HybridLinkTestSeam.VECTOR_FILE}`"), "the README names $name")
        assertTrue(repo.resolve("spec/test-vectors/${HybridLinkTestSeam.VECTOR_FILE}").isFile, "the file is there")
    }
}
