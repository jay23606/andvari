package io.silencelen.andvari.app.trust

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.CsvImport
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * When an import leaves out a row that may hold something, the done step's closing line (check those rows before
 * deleting the file) is said once when it appears, politely: TalkBack would otherwise say only that the import is done,
 * and a person may delete a file that still holds rows never imported. A polite live region, so a redraw does not say
 * it again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImportClosingLineSaidPolitelyTest {
    private fun doneView(skipped: List<CsvImport.SkippedRow>, advisesDelete: Boolean) = CsvImportView(
        source = "Chrome or another Chromium browser", vaultId = "v1", vaultName = "Personal", vaultChoices = emptyList(),
        toImport = 2, counts = emptyList(), buckets = emptyList(), errors = emptyList(), note = null, progress = null,
        busy = false, error = null, retryable = true, done = "Imported 2 items into Personal.", kept = false,
        skipped = skipped, advisesDelete = advisesDelete,
    )

    @Test
    fun theClosingLineIsAPoliteLiveRegion() {
        val c = FakeVaultContent()
        val view = doneView(listOf(CsvImport.SkippedRow(3, "unreadable")), advisesDelete = false)
        val drawn = DrawnForReading(1f) { ImportView(c, c.state, view) }
        val line = drawn.node(CsvImportView.NOT_IMPORTED_CLOSING)
        assertEquals(LiveRegionMode.Polite, line.config.getOrNull(SemanticsProperties.LiveRegion), "the closing line is said once, politely")
    }

    @Test
    fun aDoneStepWithNothingLeftOutHasNoClosingLine() {
        val c = FakeVaultContent()
        val view = doneView(listOf(CsvImport.SkippedRow(4, "empty")), advisesDelete = true)
        val drawn = DrawnForReading(1f) { ImportView(c, c.state, view) }
        assertTrue(drawn.nodes(merged = false).none { DrawnForReading.textOf(it) == CsvImportView.NOT_IMPORTED_CLOSING }, "no closing line")
    }
}
