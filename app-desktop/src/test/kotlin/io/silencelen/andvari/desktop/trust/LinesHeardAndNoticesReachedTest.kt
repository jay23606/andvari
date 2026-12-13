package io.silencelen.andvari.desktop.trust

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two things a person who cannot see the whole window needs. The lock screen's line after five wrong answers is heard
 * once when it appears: Compose for desktop hands no live region to the platform, so the line takes the keyboard's focus
 * when it comes (which the toolkit reports to assistive technology), once, never again on a redraw, and Tab goes on from
 * it. And the notices stacked above the app take at most half the window and scroll inside, so no notice's Dismiss can be
 * pushed off a short window.
 */
class LinesHeardAndNoticesReachedTest {
    private class WindowFocus(override val isWindowFocused: Boolean) : WindowInfo

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun theFiveWrongAnswersLineTakesTheFocusOnceWhenItAppears() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        api.useSecret("item-1", SecretUse.SHOW) {}
        repeat(5) {
            m.answerAsk("pw-bad".toCharArray())
            m.onSnapshot(api.snapshot)
        }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, api.snapshot.askNotice)
        val words = assertNotNull(askNoticeLine(api.snapshot.askNotice)).shown()
        val log = ArrayList<String>()
        val scene = ImageComposeScene(600, 1600, Density(1f)) {
            CompositionLocalProvider(LocalFocusLog provides log, LocalWindowInfo provides WindowFocus(true)) { MaterialTheme { TrustApp(m, null, "log") } }
        }
        var t = 0L
        fun frames() = repeat(6) {
            t += 50_000_000L
            scene.render(t)
        }
        try {
            frames()
            assertEquals(1, log.count { it == words }, "the line took the focus when it came: $log")
            // A redraw does not say it again.
            m.onSnapshot(api.snapshot)
            frames()
            assertEquals(1, log.count { it == words }, "not again on a redraw: $log")
            // Tab goes on from it, and the line does not take the focus back.
            scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyUp))
            frames()
            assertEquals(1, log.count { it == words }, "once: $log")
        } finally {
            scene.close()
        }
        // Both places that draw the line (the plain lock screen, and under the session's end) take the focus so.
        val lock = src("AccountScreens.kt")
        assertEquals(2, Regex("""askNoticeLine\(s\.askNotice\)\?\.let \{\s*Say\(it, Modifier\.fillMaxWidth\(\)\.heardOnce\(it\)""").findAll(lock).count(), "both lines")
    }

    /** A window of [width] x [height] pixels at density 1 that reads what it shows and can scroll it. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(val width: Int, val height: Int, m: TrustModel) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val platform = object : PlatformContext by PlatformContext.Empty {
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
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L

        init {
            scene.setContent { MaterialTheme { TrustApp(m, null, "log") } }
            frames()
        }

        fun frames() = repeat(4) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        private fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { all(it) }

        fun nodes(): List<SemanticsNode> = owners.toList().flatMap { all(it.unmergedRootSemanticsNode) }

        fun node(words: String): SemanticsNode {
            val found = nodes().filter { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == words }
            assertEquals(1, found.size, "one node draws \"$words\"")
            return found.single()
        }

        fun close() = scene.close()
    }

    private fun wholeOnScreen(n: SemanticsNode, height: Int): Boolean {
        val b = n.boundsInRoot
        return b.top >= 0f && b.bottom <= height.toFloat() && b.height >= n.size.height - 0.5f && n.size.height > 0
    }

    private fun scrollerOf(n: SemanticsNode): SemanticsNode? =
        generateSequence(n.parent) { it.parent }.firstOrNull {
            it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null && it.config.getOrNull(SemanticsActions.ScrollBy) != null
        }

    @Test
    fun theNoticesAboveTheAppTakeAtMostHalfTheWindowAndScrollToTheirDismiss() {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        api.script.policyCopyRemoved(notSent = 2, unsure = 1, unfinishedMoves = 1)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val notice = assertNotNull(api.snapshot.policyWipe, "the policy's notice is on show")
        val dismiss = UiText.ph(Placeholder.DISMISS).shown()
        val w = Window(480, 240, m)
        try {
            val scroller = assertNotNull(scrollerOf(w.node(dismiss)), "the notices scroll, so Dismiss can be reached")
            assertTrue(scroller.boundsInRoot.height <= w.height / 2f + 0.5f, "the notices take at most half the window: ${scroller.boundsInRoot}")
            for (line in policyWipeLines(notice)) assertEquals(scroller.id, scrollerOf(w.node(line.shown()))?.id, "\"${line.shown()}\" scrolls with the notices")
            val range = scroller.config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(assertNotNull(scroller.config[SemanticsActions.ScrollBy].action)(0f, range.maxValue() - range.value()))
            w.frames()
            assertTrue(wholeOnScreen(w.node(dismiss), w.height), "scrolled to the end, Dismiss is wholly on screen: ${w.node(dismiss).boundsInRoot}")
        } finally {
            w.close()
        }
    }
}
