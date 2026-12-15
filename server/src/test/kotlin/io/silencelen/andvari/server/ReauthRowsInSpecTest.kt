package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.WireRoute
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The written record agrees with the route table: spec 03's route index marks row 65 `session†, V`, the rows it marks
 * † are exactly the table's † routes, and the count the spec states for them ("the N † rows", §2.1's purposes) is
 * their number. A † route that the spec does not mark, or a mark the server does not enforce, fails here.
 */
class ReauthRowsInSpecTest {
    private fun spec(): String {
        val file = listOfNotNull(
            File("../spec/03-wire-protocol.md"), File("spec/03-wire-protocol.md"),
            System.getenv("ANDVARI_VECTORS_DIR")?.let { File(File(it).absoluteFile.parentFile, "03-wire-protocol.md") },
        ).firstOrNull { it.isFile }
        return assertNotNull(file, "spec/03-wire-protocol.md is not found from ${File(".").absolutePath}").readText()
    }

    /** The route index's rows: the row number to its "who may call" cell, as written. */
    private fun callers(text: String): Map<Int, String> =
        Regex("""^\|\s*(\d+)\s*\|\s*`[A-Z]+ [^`]*`[^|]*\|\s*([^|]*?)\s*\|""", RegexOption.MULTILINE).findAll(text)
            .associate { it.groupValues[1].toInt() to it.groupValues[2] }

    @Test
    fun row65_isMarkedAsAReauthRoute() {
        val rows = callers(spec())
        assertTrue(rows.size > 80, "the route index was read: ${rows.size} rows")
        assertEquals("session†, V", rows[65], "spec 03, row 65's caller")
    }

    @Test
    fun theSpecsDaggerRows_areExactlyTheRouteTablesReauthRoutes() {
        val marked = callers(spec()).filterValues { "†" in it }.keys.toSortedSet()
        val table = WireRoute.entries.filter { it.reauth }.map { it.row }.toSortedSet()
        assertEquals(table, marked, "the † rows of spec 03's index and the route table's † routes")
        assertTrue(65 in marked, "row 65 among them")
    }

    @Test
    fun theCountTheSpecStates_isTheNumberOfDaggerRows() {
        val text = spec()
        val marked = callers(text).filterValues { "†" in it }.size
        val stated = Regex("""the (\d+) † rows""").findAll(text).map { it.groupValues[1].toInt() }.toList()
        assertTrue(stated.isNotEmpty(), "spec 03 states how many † rows there are (§2.1, the purposes)")
        assertEquals(stated.map { marked }, stated, "each count of † rows the spec states")
    }
}
