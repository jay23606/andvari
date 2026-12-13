package io.silencelen.andvari.desktop.trust

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lock screen's line after five wrong answers takes the keyboard's focus at most once for each time it appears: not
 * again when the server's end moves it from the lock screen's own column onto the end's card while it stands, and the
 * focus stays where the person put it. Where the line itself held the focus, the moved line holds it, so it is not lost,
 * also when the window was in the background as the line moved.
 * And it never takes the focus from the password field while the field holds it with something typed.
 */
class FiveWrongLineHeardOnceTest {
    /** The window's own focus, as the platform reports it: the person may switch to another window and back. */
    private class WindowFocus : WindowInfo {
        var focused by mutableStateOf(true)
        override val isWindowFocused: Boolean get() = focused
    }

    /** A window, focused at first, that reads what it shows and keeps the focus walk in [log]. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(val log: MutableList<String>, content: @Composable () -> Unit) {
        private val windowFocus = WindowFocus()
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
            Density(1f), LayoutDirection.Ltr, IntSize(600, 1600), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(600, 1600)
        private var t = 0L

        init {
            scene.setContent {
                CompositionLocalProvider(LocalFocusLog provides log, LocalWindowInfo provides windowFocus) { MaterialTheme { content() } }
            }
            frames()
        }

        /** The person switches to another window ([focused] false) or comes back to this one (true). */
        fun windowFocused(focused: Boolean) {
            windowFocus.focused = focused
            frames()
        }

        fun frames() = repeat(6) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        private fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { all(it) }

        private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { all(it.unmergedRootSemanticsNode) }

        fun drawing(words: String): List<SemanticsNode> =
            nodes().filter { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == words }

        /** The master password field: the one field on the lock screen that hides what is typed. */
        fun field(): SemanticsNode {
            val found = nodes().filter { it.config.getOrNull(SemanticsProperties.Password) != null && it.config.getOrNull(SemanticsActions.SetText) != null }
            assertEquals(1, found.size, "one password field on the lock screen")
            return found.single()
        }

        fun fieldFocused(): Boolean = field().config.getOrNull(SemanticsProperties.Focused) == true

        /** Whether the one drawing of the line with [words] holds the focus. */
        fun lineFocused(words: String): Boolean = drawing(words).single().config.getOrNull(SemanticsProperties.Focused) == true

        /** The person moves into the password field and types nothing. */
        fun focusField() {
            assertTrue(assertNotNull(field().config[SemanticsActions.RequestFocus].action)())
            frames()
            assertTrue(fieldFocused(), "the password field holds the focus")
        }

        /** The person moves into the password field and types [text] there. */
        fun typeInField(text: String) {
            focusField()
            assertTrue(assertNotNull(field().config[SemanticsActions.SetText].action)(AnnotatedString(text)))
            frames()
        }

        fun close() = scene.close()
    }

    @Test
    fun theLineTakesTheFocusOnceAndNotAgainWhenTheServersEndMovesIt() {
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
        val w = Window(log) { TrustApp(m, null, "log") }
        try {
            assertEquals(1, log.count { it == words }, "the line took the focus when it came: $log")
            // The person goes to the password field and starts typing.
            w.typeInField("p")
            // Under a policy that keeps the keys at the server, the server ends the session: the line moves onto the end's card.
            api.script.sessionEndedByServer()
            m.onSnapshot(api.snapshot)
            w.frames()
            assertTrue(assertNotNull(api.snapshot.locked).signedOutByServer, "the server's end stands")
            assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, api.snapshot.askNotice, "the line still stands")
            assertEquals(1, w.drawing(words).size, "the line is drawn, once, on the end's card")
            assertEquals(1, log.count { it == words }, "the moved line did not take the focus again: $log")
            assertTrue(w.fieldFocused(), "the focus stays in the password field")
        } finally {
            w.close()
        }
    }

    /** The vault locked by five wrong answers to the ask, its line standing on the lock screen. */
    private class FiveWrong {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        val words: String

        init {
            m.onSnapshot(api.snapshot)
            api.useSecret("item-1", SecretUse.SHOW) {}
            repeat(5) {
                m.answerAsk("pw-bad".toCharArray())
                m.onSnapshot(api.snapshot)
            }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
            assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, api.snapshot.askNotice)
            words = assertNotNull(askNoticeLine(api.snapshot.askNotice)).shown()
        }

        /** Under a policy that keeps the keys at the server, the server ends the session: the line moves onto the end's card. */
        fun serverEnds(w: Window) {
            api.script.sessionEndedByServer()
            m.onSnapshot(api.snapshot)
            w.frames()
            assertTrue(assertNotNull(api.snapshot.locked).signedOutByServer, "the server's end stands")
            assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, api.snapshot.askNotice, "the line still stands")
            assertEquals(1, w.drawing(words).size, "the line is drawn, once, on the end's card")
        }
    }

    @Test
    fun theMovedLineLeavesTheFocusInAnEmptyField() {
        val s = FiveWrong()
        val log = ArrayList<String>()
        val w = Window(log) { TrustApp(s.m, null, "log") }
        try {
            assertEquals(1, log.count { it == s.words }, "the line took the focus when it came: $log")
            // The person goes to the password field and types nothing there.
            w.focusField()
            assertFalse(w.lineFocused(s.words), "the line no longer holds the focus")
            s.serverEnds(w)
            assertEquals(1, log.count { it == s.words }, "the moved line did not take the focus: $log")
            assertTrue(w.fieldFocused(), "the focus stays in the empty password field")
        } finally {
            w.close()
        }
    }

    @Test
    fun theMovedLineKeepsTheFocusTheLineHeld() {
        val s = FiveWrong()
        val log = ArrayList<String>()
        val w = Window(log) { TrustApp(s.m, null, "log") }
        try {
            assertEquals(1, log.count { it == s.words }, "the line took the focus when it came: $log")
            assertTrue(w.lineFocused(s.words), "the line holds the focus")
            // Nobody moves; the server's end moves the line while it holds the focus.
            s.serverEnds(w)
            assertTrue(w.lineFocused(s.words), "the moved line holds the focus: $log")
            assertFalse(w.fieldFocused(), "the password field does not hold the focus")
        } finally {
            w.close()
        }
    }

    @Test
    fun theMovedLineKeepsTheFocusTheLineHeldWhileTheWindowWasInTheBackground() {
        val s = FiveWrong()
        val log = ArrayList<String>()
        val w = Window(log) { TrustApp(s.m, null, "log") }
        try {
            assertEquals(1, log.count { it == s.words }, "the line took the focus when it came: $log")
            assertTrue(w.lineFocused(s.words), "the line holds the focus")
            // The person switches to another window without touching anything; the line keeps the focus inside this one.
            w.windowFocused(false)
            assertTrue(w.lineFocused(s.words), "the line still holds the focus with the window in the background")
            // The server's end moves the line while the window is in the background.
            s.serverEnds(w)
            // The person comes back to the window.
            w.windowFocused(true)
            assertTrue(w.lineFocused(s.words), "the moved line holds the focus when the window comes back: $log")
            assertFalse(w.fieldFocused(), "the password field does not hold the focus")
        } finally {
            w.close()
        }
    }

    @Test
    fun theLineNeverTakesTheFocusFromAPasswordBeingTyped() {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val plain: AppSnapshot = api.snapshot
        assertEquals(null, plain.askNotice, "no line at first")
        val asked: AppSnapshot = rebuilt(plain, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        val words = assertNotNull(askNoticeLine(asked.askNotice)).shown()
        var shown by mutableStateOf(plain)
        val log = ArrayList<String>()
        val w = Window(log) { LockScreen(m, shown, assertNotNull(shown.locked)) }
        try {
            w.typeInField("p")
            // The line appears while the field holds the focus with a key typed.
            shown = asked
            w.frames()
            assertEquals(1, w.drawing(words).size, "the line is drawn")
            assertEquals(0, log.count { it == words }, "the line did not take the focus from the field: $log")
            assertTrue(w.fieldFocused(), "the focus stays in the password field")
        } finally {
            w.close()
        }
    }
}
