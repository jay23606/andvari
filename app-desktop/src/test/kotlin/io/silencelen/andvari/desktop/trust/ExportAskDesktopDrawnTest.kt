package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface as SkiaSurface

/**
 * The ask before an export as the desktop draws it: its own title, which says export, and no 30-second line under it,
 * since its yes covers that export only. A show and a copy keep their titles and their line. The dialog over the open
 * vault takes both marks from the ask the engine put on show.
 */
class ExportAskDesktopDrawnTest {
    /** [content] drawn in a window of the desktop's width; every node's text readable, dialogs included. */
    @OptIn(InternalComposeUiApi::class)
    private class Scene(content: @Composable () -> Unit) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(900, 1400)
        private var t = 0L
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(900, 1400), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                            owners += semanticsOwner
                        }

                        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                            owners -= semanticsOwner
                        }

                        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                    }
                }
            },
            {},
        )

        init {
            scene.setContent { MaterialTheme { Surface { Column { content() } } } }
        }

        private fun nodes(): List<SemanticsNode> {
            Snapshot.sendApplyNotifications()
            repeat(3) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
            return owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
        }

        fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

        fun close() = scene.close()
    }

    private fun drawn(use: SecretUse, forExport: Boolean, opensGrace: Boolean): List<String> {
        val scene = Scene { ExportAskDesktopSeam.dialog(use, forExport, opensGrace) }
        return try {
            scene.texts()
        } finally {
            scene.close()
        }
    }

    private val line = UiText.ph(Placeholder.ASK_LINE).shown()

    @Test
    fun theExportsAskIsDrawnWithTheExportTitleAndNoLine() {
        val texts = drawn(SecretUse.SHOW, forExport = true, opensGrace = false)
        assertTrue(UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown() in texts, "the dialog is drawn: $texts")
        assertTrue(EXPORT_TITLE in texts, "the export's own title: $texts")
        assertFalse(UiText.ph(Placeholder.ASK_TITLE_SHOW).shown() in texts, "not a show's title: $texts")
        assertFalse(line in texts, "no 30-second line: its yes opens no grace: $texts")
    }

    @Test
    fun aShowAndACopyAreDrawnWithTheirTitlesAndTheirLine() {
        for ((use, title) in listOf(SecretUse.SHOW to Placeholder.ASK_TITLE_SHOW, SecretUse.CLIPBOARD_COPY to Placeholder.ASK_TITLE_COPY)) {
            val texts = drawn(use, forExport = false, opensGrace = true)
            assertTrue(UiText.ph(title).shown() in texts, "$use: its title: $texts")
            assertTrue(line in texts, "$use: its line: $texts")
            assertFalse(EXPORT_TITLE in texts, "$use: not the export's title: $texts")
        }
    }

    @Test
    fun theDialogOverTheVaultTakesTheMarksFromTheAskOnShow() {
        val src = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/AskAgainScreens.kt").readText()
        val overVault = src.substringAfter("internal fun AskAgainDialog(").substringBefore("\n}\n")
        assertTrue("forExport = ask.forExport" in overVault, "the export mark of the ask on show")
        assertTrue("opensGrace = ask.opensGrace" in overVault, "and its grace mark")
    }

    private companion object {
        /** Entry 100-2's title, word for word. */
        const val EXPORT_TITLE = "Confirm it's you to export this"
    }
}
