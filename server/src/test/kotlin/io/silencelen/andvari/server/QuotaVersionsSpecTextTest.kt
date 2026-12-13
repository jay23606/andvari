package io.silencelen.andvari.server

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The quota section of spec 03 (section 14.4) says what the server does: kept versions and the trash count against the
 * owner's storage. Before the change it said the opposite ("kept versions count nothing", and a tombstone "frees its
 * bytes"), which is how the gap came to be built.
 */
class QuotaVersionsSpecTextTest {
    private val repo: File = listOf(File(".."), File(".")).map { it.canonicalFile }
        .first { it.resolve("server/src/main").isDirectory && it.resolve("spec").isDirectory }

    /** The quota section's text: from its heading to the next heading of the same or a higher level. */
    private val section: String by lazy {
        val lines = repo.resolve("spec/03-wire-protocol.md").readLines()
        val start = lines.indexOfFirst { it.startsWith("### 14.4 ") }
        assertTrue(start >= 0, "spec 03 has its quota section")
        val end = (start + 1 until lines.size).firstOrNull { lines[it].startsWith("### ") || lines[it].startsWith("## ") } ?: lines.size
        lines.subList(start, end).joinToString("\n")
    }

    private fun loose(t: String): String = t.replace(Regex("\\s+"), " ").lowercase()

    @Test
    fun theQuotaSection_noLongerSaysKeptVersionsCountNothing_orThatATombstoneFreesItsBytes() {
        val text = loose(section)
        val wrong = listOf("count nothing", "counts nothing", "frees its bytes").filter { it in text }
        assertEquals(emptyList(), wrong, "the quota section still says kept versions or the trash free their room")
    }

    @Test
    fun theQuotaSection_saysKeptVersionsAndTheTrashCount() {
        assertTrue(
            loose(QuotaVersionsSeam.specSaysVersionsCount) in loose(section),
            "the quota section says that kept versions and the trash count: '${QuotaVersionsSeam.specSaysVersionsCount}'",
        )
    }
}
