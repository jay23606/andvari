package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The export dialog's lines that stop or end an export are said once when they appear, politely: the refusal before the
 * picker opens (the dialog's own check), the line for how an export stopped, and the line for how it ended. Each comes
 * after a press with no change of screen, so TalkBack would otherwise say nothing. A polite live region, so a redraw does
 * not say it again.
 *
 * The dialog is Material's AlertDialog, which the unit tests cannot draw (its own strings are not in their resources), so
 * this reads the dialog's body as the other export tests do: the refusal before the picker is handed to the body as its
 * stop line, and the body draws that line, the content's error and the done line.
 */
class ExportStopLinesSaidPolitelyTest {
    private val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultTransferScreens.kt").readText()
    private val panel = screens.substringAfter("internal fun ExportPanel(").substringBefore("\n}\n")
    private val body = screens.substringAfter("private fun ExportBody(").substringBefore("\n}\n")
    private val polite = "Modifier.semantics { liveRegion = LiveRegionMode.Polite }"

    /** The one line of the body that draws [start]'s line. */
    private fun line(start: String): String {
        val lines = body.lines().filter { it.trimStart().startsWith(start) }
        assertEquals(1, lines.size, "one line draws $start: $lines")
        return lines.single()
    }

    @Test
    fun theRefusalBeforeThePickerIsAPoliteLiveRegion() {
        // The refusal is the dialog's stop line, handed to the body, which says it on the stop line's own row.
        assertTrue("val stop = refusedBeforePick?.let { UiText.Plain(it) }" in panel, "the refusal is the stop line")
        assertTrue("passphrase, { passphrase = it }, confirm, { confirm = it }, writing, stop)" in panel, "the stop line goes to the body")
        assertTrue(polite in line("(stop ?: v.error"), "the refusal is said once, politely")
    }

    @Test
    fun theLineForHowAnExportStoppedIsAPoliteLiveRegion() {
        assertTrue(polite in line("(stop ?: v.error"), "the stop line is said once, politely")
    }

    @Test
    fun theLineForHowAnExportEndedIsAPoliteLiveRegion() {
        assertTrue(polite in line("v.done?.let"), "the outcome line is said once, politely")
    }
}
