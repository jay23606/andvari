package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.OperatorAcceptRefusal
import io.silencelen.andvari.core.app.OperatorAcceptance
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Make my acceptance" on the desktop's Settings page, for a person who follows the keyboard's focus: each answer
 * replaces the focused press, and the desktop toolkit hands no live region to the platform, so the answer's line takes
 * the focus once when it comes (the made acceptance's line, or the first line of a refusal), never again on a redraw, and
 * not for an answer that already stood when the page was drawn. When the press found a change of the server's kind, the
 * page goes back to its head, and the focus goes with it, to the question there.
 */
class AcceptanceAnswerHeardOnceTest {
    private val crashes = ArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, t -> crashes += t })

    private fun model(api: DesktopAppApi): TrustModel =
        TrustModel(api, scope, { 0L }, SignInKeeping.Never, { 0L }).also { it.onSnapshot(api.snapshot) }

    private val settings = UiText.ph(Placeholder.SETTINGS).shown()
    private val make = UiText.ph(Placeholder.OP_ACCEPT_MAKE).shown()
    private val none = UiText.ph(Placeholder.OP_ACCEPT_NONE_MADE).shown()

    /** The whole window over [model] in a focused window, its focus walk kept in [log]. */
    @OptIn(InternalComposeUiApi::class)
    private class Page(model: TrustModel, val log: MutableList<String>, val width: Int = 1000, val height: Int = 760) : AutoCloseable {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L
        private val platform = object : PlatformContext by PlatformContext.Empty {
            override val windowInfo: WindowInfo = object : WindowInfo {
                override val isWindowFocused: Boolean = true

                @androidx.compose.ui.ExperimentalComposeUiApi
                override val containerSize: IntSize = IntSize(width, height)
            }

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

        init {
            scene.setContent {
                CompositionLocalProvider(LocalFocusLog provides log) {
                    AndvariDesktopTheme(ThemeMode.Light) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } }
                }
            }
        }

        fun render(frames: Int = 6) {
            if (!java.awt.EventQueue.isDispatchThread()) java.awt.EventQueue.invokeAndWait {}
            repeat(frames) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
        }

        private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

        private fun textOf(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }

        fun lines(): List<String> {
            render()
            return nodes(merged = false).map { textOf(it) }.filter { it.isNotBlank() }
        }

        /** Whether the one unmerged drawing of [words] holds the focus. */
        fun focused(words: String): Boolean {
            render()
            val found = nodes(merged = false).filter { textOf(it) == words }
            assertEquals(1, found.size, "one drawing of \"$words\": ${lines()}")
            return found.single().config.getOrNull(SemanticsProperties.Focused) == true
        }

        fun press(words: String) {
            render()
            val p = nodes(merged = true).filter { n ->
                n.config.getOrNull(SemanticsActions.OnClick) != null &&
                    (n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).any { it == words }
            }
            assertEquals(1, p.size, "one press shows $words: ${lines()}")
            assertNotNull(p.single().config[SemanticsActions.OnClick].action).invoke()
            render()
        }

        /** [words]'s press as the keyboard makes it: the focus goes to the press, then it is pressed. */
        fun pressFromKeyboard(words: String) {
            render()
            val p = nodes(merged = true).filter { n ->
                n.config.getOrNull(SemanticsActions.OnClick) != null &&
                    (n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).any { it == words }
            }
            assertEquals(1, p.size, "one press shows $words: ${lines()}")
            assertTrue(assertNotNull(p.single().config[SemanticsActions.RequestFocus].action).invoke(), "the focus reaches $words")
            render()
            press(words)
        }

        override fun close() = scene.close()
    }

    @Test
    fun eachAnswerLineTakesTheFocusOnceWhenItComes() {
        val api = FakeScenes.desktopAt(FakeScene.CARD_MOVED)
        val m = model(api)
        val log = ArrayList<String>()
        Page(m, log).use { page ->
            page.press(settings)
            page.press(make)
            val n = assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
            assertEquals(OperatorAcceptRefusal.MOVED, n.why)
            assertEquals(1, log.count { it == none }, "the refusal's line took the focus when it came: $log")
            assertTrue(page.focused(none), "the refusal's line holds the focus")
            // A redraw does not take it again.
            m.onSnapshot(api.snapshot)
            page.render()
            assertEquals(1, log.count { it == none }, "not again on a redraw: $log")
            // The move followed, the press makes an acceptance: its line takes the focus once.
            page.press(UiText.ph(Placeholder.FOLLOW_MOVE).shown())
            m.onSnapshot(api.snapshot)
            page.press(make)
            val made = assertIs<OperatorAcceptance.Made>(m.operator.acceptance.value, "${m.operator.acceptance.value}")
            val madeLine = acceptanceMadeLine(made).shown()
            assertEquals(1, log.count { it == madeLine }, "the made acceptance's line took the focus when it came: $log")
            assertTrue(page.focused(madeLine), "the made line holds the focus")
            // A fresh acceptance is a new answer: its line is heard again, once. The person reaches the press with the
            // keyboard first (the focus leaves the line), as a keyboard user does.
            val before = log.size
            page.pressFromKeyboard(make)
            val again = assertIs<OperatorAcceptance.Made>(m.operator.acceptance.value)
            assertTrue(again !== made, "a fresh acceptance")
            val againLine = acceptanceMadeLine(again).shown()
            assertEquals(1, log.drop(before).count { it == againLine }, "the fresh acceptance's line took the focus once: $log")
            assertTrue(page.focused(againLine), "the fresh made line holds the focus")
        }
        assertTrue(crashes.isEmpty(), "$crashes")
    }

    @Test
    fun anAnswerThatStoodWhenThePageWasDrawnDoesNotTakeTheFocus() {
        val api = FakeScenes.desktopAt(FakeScene.CARD_MOVED)
        val m = model(api)
        assertNotNull(m.operator.makeAcceptance())
        assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
        val log = ArrayList<String>()
        Page(m, log).use { page ->
            page.press(settings)
            assertTrue(page.lines().contains(none), "the answer stands on the page: ${page.lines()}")
            assertEquals(0, log.count { it == none }, "an answer that stood before the page was drawn does not take the focus: $log")
            // A new press is a new answer, heard once.
            page.press(make)
            assertEquals(1, log.count { it == none }, "the new answer is heard: $log")
        }
        assertTrue(crashes.isEmpty(), "$crashes")
    }

    @Test
    fun aChangeOfKindFoundAtThePressTakesTheFocusToTheQuestionAtTheHeadOfThePage() {
        for ((w, h) in listOf(480 to 600, 1000 to 760)) {
            val api = AcceptPageScene.kindChangeFoundAtThePress()
            val m = model(api)
            val log = ArrayList<String>()
            Page(m, log, w, h).use { page ->
                page.press(settings)
                page.press(make)
                m.onSnapshot(api.snapshot)
                // The scroll is animated: enough frames for it to end.
                page.render(frames = 40)
                val n = assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
                assertEquals(OperatorAcceptRefusal.KIND_CHANGED, n.why)
                val card = assertIs<InstanceCardState.KindChanged>(api.snapshot.instance?.card)
                val question = trustGateTitle(card.gate).shown()
                assertTrue(page.focused(question), "the focus followed the page to the question at $w by $h: $log")
                assertEquals(1, log.count { it == question }, "once: $log")
                // A redraw does not move it again.
                m.onSnapshot(api.snapshot)
                page.render(frames = 10)
                assertEquals(1, log.count { it == question }, "not again on a redraw: $log")
            }
        }
        assertTrue(crashes.isEmpty(), "$crashes")
    }
}
