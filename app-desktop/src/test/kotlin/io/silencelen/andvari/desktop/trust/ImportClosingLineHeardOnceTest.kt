package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CsvImport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * When an import leaves out a row that may hold something, the done step's closing line (check those rows before
 * deleting the file) is heard once: the desktop toolkit hands no live region to the platform, and the focused Import
 * press goes at the done step, so the line takes the keyboard's focus when it appears, once, and not again on a redraw.
 * A done step with nothing left out has no closing line, and nothing takes the focus for it.
 */
class ImportClosingLineHeardOnceTest {
    private class WindowFocus : WindowInfo {
        override val isWindowFocused: Boolean get() = true
    }

    private fun view(done: String?, skipped: List<CsvImport.SkippedRow>, advisesDelete: Boolean) = CsvImportView(
        source = "Chrome or another Chromium browser", vaultId = "v1", vaultName = "Personal", vaultChoices = emptyList(),
        toImport = 2, counts = emptyList(), buckets = emptyList(), errors = emptyList(), note = null, progress = null,
        busy = false, error = null, retryable = true, done = done, kept = false, skipped = skipped, advisesDelete = advisesDelete,
    )

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun theClosingLineTakesTheFocusOnceWhenTheDoneStepComes() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val c = assertNotNull(m.content.value, "the vault's content is open")
        val plan = view(done = null, skipped = listOf(CsvImport.SkippedRow(3, "unreadable")), advisesDelete = false)
        val done = plan.copy(done = "Imported 2 items into Personal.")
        val closing = CsvImportView.NOT_IMPORTED_CLOSING
        var shown by mutableStateOf(plan)
        val log = ArrayList<String>()
        val scene = ImageComposeScene(600, 1600, Density(1f)) {
            CompositionLocalProvider(LocalFocusLog provides log, LocalWindowInfo provides WindowFocus()) {
                MaterialTheme { Column { ImportView(c, c.state, shown) } }
            }
        }
        var t = 0L
        fun frames() = repeat(6) {
            t += 50_000_000L
            scene.render(t)
        }
        try {
            frames()
            assertEquals(0, log.count { it == closing }, "no closing line before the done step: $log")
            shown = done
            frames()
            assertEquals(1, log.count { it == closing }, "the closing line took the focus when it came: $log")
            // A redraw of the same done step does not take it again.
            shown = done.copy()
            frames()
            assertEquals(1, log.count { it == closing }, "not again on a redraw: $log")
        } finally {
            scene.close()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun aDoneStepWithNothingLeftOutTakesNoFocusForAClosingLine() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val c = assertNotNull(m.content.value, "the vault's content is open")
        val done = view(done = "Imported 2 items into Personal. Delete the file now.", skipped = listOf(CsvImport.SkippedRow(4, "empty")), advisesDelete = true)
        val log = ArrayList<String>()
        val scene = ImageComposeScene(600, 1600, Density(1f)) {
            CompositionLocalProvider(LocalFocusLog provides log, LocalWindowInfo provides WindowFocus()) {
                MaterialTheme { Column { ImportView(c, c.state, done) } }
            }
        }
        try {
            repeat(6) { scene.render(50_000_000L * (it + 1)) }
            assertEquals(null, importClosingLine(done), "no closing line")
            assertEquals(0, log.count { it == CsvImportView.NOT_IMPORTED_CLOSING }, "$log")
        } finally {
            scene.close()
        }
    }
}
