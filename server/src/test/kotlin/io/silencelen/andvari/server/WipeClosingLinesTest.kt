package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The wipe's closing lines say how many accounts were deleted, and name the hourly file sweep only when files went
 * with them: an account whose vaults held files gets the sweep's line, one whose vaults held none does not.
 */
class WipeClosingLinesTest {
    private val sweepLine = "their attached files are removed by the running server's hourly file sweep, once "

    @Test
    fun anAccountWithFiles_getsTheCountAndTheSweepLine() {
        val w = WipeWorld.build()
        val r = w.wipe(listOf(w.name(w.oldOne)), act = true)
        assertEquals(0, r.code, r.toString())
        val lines = r.out.lines()
        assertTrue("deleted 1 account(s)" in lines, r.toString())
        val hours = w.servicesAt(w.wipeMs) { s -> s.attachments.orphanTtlMs / 3_600_000 }
        assertEquals(listOf("$sweepLine$hours hours have passed"), lines.filter { it.startsWith(sweepLine) }, r.toString())
    }

    @Test
    fun anAccountWithNoFiles_getsTheCountAlone() {
        val w = WipeWorld.build()
        val r = w.wipe(listOf(w.name(w.oldTwo)), act = true)
        assertEquals(0, r.code, r.toString())
        val lines = r.out.lines()
        assertTrue("deleted 1 account(s)" in lines, r.toString())
        assertEquals(emptyList(), lines.filter { it.startsWith(sweepLine) }, r.toString())
    }
}
