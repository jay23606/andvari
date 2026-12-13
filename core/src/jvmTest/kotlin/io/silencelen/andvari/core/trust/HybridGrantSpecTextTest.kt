package io.silencelen.andvari.core.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The specification says what the grants now do, with their refusals named, so that a reader of the spec and a
 * reader of the code meet the same rules:
 *
 * - spec 01 section 6.3 names `old_seal` for a 0x01 grant and the grant vector file as its vectors, not the file of
 *   the 0x01 form;
 * - spec 01 section 6.8 no longer says that no engine writes or opens 0x02;
 * - spec 02 names `old_seal` as a reason a share is not adopted (section 10.4), and no longer calls a member's grant
 *   "the sealed 0x01 grant";
 * - the vector README lists the grant vector file.
 *
 * A net for the commonest slips in the text, read with plain searches, not a proof that every sentence is true.
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridGrantSpecTextTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private fun read(rel: String): String = repo.resolve(rel).also { assertTrue(it.isFile, "$rel is where the test looks for it") }.readText()

    /** The text of the section whose heading starts with [heading], up to the next heading of the same level or above. */
    private fun section(text: String, heading: String): String {
        val start = text.lines().indexOfFirst { it.startsWith(heading) }
        assertTrue(start >= 0, "the section '$heading' exists")
        val lines = text.lines().drop(start)
        val level = heading.takeWhile { it == '#' }.length
        val end = lines.drop(1).indexOfFirst { l -> l.startsWith("#") && l.takeWhile { it == '#' }.length <= level }
        return (if (end < 0) lines else lines.take(end + 1)).joinToString("\n")
    }

    private val grantFile get() = HybridGrantTestSeam.GRANT_VECTOR_FILE

    @Test
    fun specOneSaysTheGrantIsOpenedOnlyAs02_andNamesItsVectors() {
        val s63 = section(read("spec/01-key-hierarchy.md"), "### 6.3 ")
        assertTrue("old_seal" in s63, "spec 01 section 6.3 names old_seal for a 0x01 grant")
        assertTrue(grantFile in s63, "spec 01 section 6.3 names $grantFile as its vectors")
        assertTrue(!Regex("""Vectors:\s*`spec/test-vectors/sharedgrant-v2\.json`""").containsMatchIn(s63), "spec 01 section 6.3 no longer points at the 0x01 form's file")
        val s68 = section(read("spec/01-key-hierarchy.md"), "### 6.8 ")
        assertTrue(!s68.contains("No engine writes or opens `0x02` yet"), "spec 01 section 6.8 no longer says no engine writes or opens 0x02")
    }

    @Test
    fun specTwoNamesOldSealAsAReasonAShareIsNotAdopted() {
        val text = read("spec/02-vault-format.md")
        assertTrue("old_seal" in section(text, "### 10.4 "), "spec 02 section 10.4 names old_seal")
        assertTrue(!text.contains("the sealed 0x01 grant"), "spec 02 no longer calls a member's grant the sealed 0x01 grant")
        assertTrue(!text.contains("sealed 0x01 grant, opaque"), "spec 02's grants table no longer says 0x01")
    }

    @Test
    fun theVectorReadmeListsTheGrantVectorFile() {
        assertTrue(grantFile in read("spec/test-vectors/README.md"), "spec/test-vectors/README.md lists $grantFile")
    }
}
