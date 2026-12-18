package io.silencelen.andvari.desktop.trust

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The lock screen's line for a wrong master password is heard once each time it is given: the desktop toolkit hands no
 * live region to the platform, so the line takes the keyboard's focus when it appears, as the line after five wrong
 * answers does, and a redraw does not take it again. The line is no control: nothing can be pressed on it, Enter and
 * Space there do nothing, and a key typed while it holds the focus is never shown: a printable one goes back, hidden,
 * to the same password field, and any other goes nowhere. What the field holds after the wrong answer is as before (it
 * is emptied), and the line stays the field's description while it stands.
 */
class WrongPasswordLineHeardOnceTest {
    private class WindowFocus : WindowInfo {
        override val isWindowFocused: Boolean get() = true
    }

    /** The lock screen in a focused window that reads what it shows and keeps the focus walk in [log]. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(m: TrustModel, val log: MutableList<String>) {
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
            Density(1f), LayoutDirection.Ltr, IntSize(600, 1400), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(600, 1400)
        private var t = 0L

        init {
            scene.setContent {
                CompositionLocalProvider(LocalFocusLog provides log, LocalWindowInfo provides WindowFocus()) { MaterialTheme { TrustApp(m, null, "log") } }
            }
            frames()
        }

        fun frames() = repeat(6) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        private fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { all(it) }

        fun nodes(): List<SemanticsNode> = owners.toList().flatMap { all(it.unmergedRootSemanticsNode) }

        fun drawing(words: String): List<SemanticsNode> =
            nodes().filter { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == words }

        /** The master password field: the one field on the lock screen that hides what is typed. */
        fun field(): SemanticsNode {
            val found = nodes().filter { it.config.getOrNull(SemanticsProperties.Password) != null && it.config.getOrNull(SemanticsActions.SetText) != null }
            assertEquals(1, found.size, "one password field on the lock screen")
            return found.single()
        }

        /** What every field of the screen holds, as one string per field. */
        fun fieldsHold(): List<String> =
            nodes().filter { it.config.getOrNull(SemanticsActions.SetText) != null }.map { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }

        fun fieldFocused(): Boolean = field().config.getOrNull(SemanticsProperties.Focused) == true

        fun lineFocused(words: String): Boolean = drawing(words).single().config.getOrNull(SemanticsProperties.Focused) == true

        fun focusField() {
            assertTrue(assertNotNull(field().config[SemanticsActions.RequestFocus].action)())
            frames()
        }

        fun type(text: String) {
            assertTrue(assertNotNull(field().config[SemanticsActions.SetText].action)(AnnotatedString(text)))
            frames()
        }

        fun press(words: String) {
            val named = drawing(words)
            assertEquals(1, named.size, "one control named \"$words\"")
            val control = assertNotNull(generateSequence(named.single()) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }, "\"$words\" can be pressed")
            assertTrue(assertNotNull(control.config[SemanticsActions.OnClick].action)())
            frames()
        }

        /** A key pressed and let go, as the keyboard sends it to whatever holds the focus. */
        fun key(k: Key, codePoint: Int = 0) {
            scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyDown, codePoint))
            scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyUp, codePoint))
            frames()
        }

        private val source = javax.swing.JPanel()

        /**
         * A key with a character as the window hands it to the scene, the AWT event beside each part: pressed, typed (the
         * event a field types from) and let go.
         */
        @OptIn(InternalComposeUiApi::class)
        fun typed(k: Key, vk: Int, c: Char, ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false) {
            val mods = (if (ctrl) java.awt.event.KeyEvent.CTRL_DOWN_MASK else 0) or (if (alt) java.awt.event.KeyEvent.ALT_DOWN_MASK else 0) or
                (if (meta) java.awt.event.KeyEvent.META_DOWN_MASK else 0)
            fun send(id: Int, type: KeyEventType, code: Int) {
                val awt = java.awt.event.KeyEvent(source, id, System.currentTimeMillis(), mods, code, c)
                scene.sendKeyEvent(KeyEvent(key = k, type = type, codePoint = c.code, isCtrlPressed = ctrl, isMetaPressed = meta, isAltPressed = alt, nativeEvent = awt))
            }
            send(java.awt.event.KeyEvent.KEY_PRESSED, KeyEventType.KeyDown, vk)
            send(java.awt.event.KeyEvent.KEY_TYPED, KeyEventType.Unknown, java.awt.event.KeyEvent.VK_UNDEFINED)
            send(java.awt.event.KeyEvent.KEY_RELEASED, KeyEventType.KeyUp, vk)
            frames()
        }

        fun close() = scene.close()
    }

    /** The lock screen after one wrong master password, typed and sent with Unlock from the field. */
    private class Wrong {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val log = ArrayList<String>()
        val w = Window(m, log)
        val line = UiText.ph(Placeholder.UNLOCK_WRONG_PASSWORD).shown()

        fun answerWrong() {
            w.focusField()
            assertTrue(w.fieldFocused(), "the person is in the password field")
            w.type("pw-bad")
            w.press(UiText.ph(Placeholder.UNLOCK_BUTTON).shown())
            m.onSnapshot(api.snapshot)
            w.frames()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
            assertEquals(1, w.drawing(line).size, "the wrong password's line stands")
        }
    }

    @Test
    fun theLineTakesTheFocusOnceWhenItAppearsAndNotAgainOnARedraw() {
        val s = Wrong()
        try {
            assertEquals(0, s.log.count { it == s.line }, "no line before an answer: ${s.log}")
            s.answerWrong()
            assertEquals(1, s.log.count { it == s.line }, "the line took the focus when it came: ${s.log}")
            assertTrue(s.w.lineFocused(s.line), "the line holds the focus")
            // What the field holds after the wrong answer is as before: it is emptied for the next try.
            assertEquals("", s.w.field().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty(), "the field is emptied, as before")
            // The line is still the field's description, word for word.
            assertEquals(listOf(s.line, lockNaming(assertNotNull(s.api.snapshot.locked)).described), s.w.field().config.getOrNull(SemanticsProperties.ContentDescription))
            // A redraw does not take the focus again.
            s.m.onSnapshot(s.api.snapshot)
            s.w.frames()
            assertEquals(1, s.log.count { it == s.line }, "not again on a redraw: ${s.log}")
        } finally {
            s.w.close()
        }
    }

    @Test
    fun theLineIsNoControlEnterAndSpaceThereDoNothing() {
        val s = Wrong()
        try {
            s.answerWrong()
            assertTrue(s.w.lineFocused(s.line), "the line holds the focus")
            val drawn = s.w.drawing(s.line).single()
            assertNull(drawn.config.getOrNull(SemanticsActions.OnClick), "nothing can be pressed on the line")
            assertNull(drawn.config.getOrNull(SemanticsProperties.Role), "the line has no control's role")
            s.w.key(Key.Enter)
            s.w.key(Key.Spacebar)
            assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "nothing was sent")
            assertFalse(s.api.snapshot.busy, "no unlock runs")
            assertEquals(1, s.w.drawing(s.line).size, "the line still stands")
            assertTrue(s.w.lineFocused(s.line), "the focus stays on the line")
            assertEquals(1, s.log.count { it == s.line }, "${s.log}")
        } finally {
            s.w.close()
        }
    }

    @Test
    fun aKeyTypedWhileTheLineHoldsTheFocusIsNeverShownAndOnlyAPrintableOneGoesBackToTheField() {
        val s = Wrong()
        try {
            s.answerWrong()
            assertTrue(s.w.lineFocused(s.line), "the line holds the focus")
            // Enter, Space and keys with Ctrl, Alt or Meta go nowhere: no field takes them and the focus stays on the line.
            s.w.typed(Key.Enter, java.awt.event.KeyEvent.VK_ENTER, '\n')
            s.w.typed(Key.Spacebar, java.awt.event.KeyEvent.VK_SPACE, ' ')
            s.w.typed(Key.V, java.awt.event.KeyEvent.VK_V, 'v', ctrl = true)
            s.w.typed(Key.X, java.awt.event.KeyEvent.VK_X, 'x', alt = true)
            s.w.typed(Key.X, java.awt.event.KeyEvent.VK_X, 'x', meta = true)
            assertTrue(s.w.fieldsHold().all { it.isEmpty() }, "no field took those keys: ${s.w.fieldsHold()}")
            assertTrue(s.w.lineFocused(s.line), "the focus stays on the line")
            assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "nothing was sent")
            // A printable key goes back to the same password field, which then holds the focus and types on, hidden.
            s.w.typed(Key.X, java.awt.event.KeyEvent.VK_X, 'x')
            s.w.typed(Key.Seven, java.awt.event.KeyEvent.VK_7, '7')
            assertTrue(s.w.fieldFocused(), "the password field holds the focus")
            assertFalse(s.w.lineFocused(s.line), "the line gave the focus up")
            assertEquals(listOf(Char(0x2022).toString().repeat(2)), s.w.fieldsHold(), "only the password field took the keys, hidden")
            assertTrue(s.w.nodes().none { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { "x7" in it.text || it.text == "x" } }, "nothing echoed the keys")
        } finally {
            s.w.close()
        }
    }

    @Test
    fun backInTheFieldTypingKeepsTheFocusThereAndTheNextWrongAnswerIsHeardAgain() {
        val s = Wrong()
        try {
            s.answerWrong()
            assertEquals(1, s.log.count { it == s.line }, "${s.log}")
            // The person goes back to the field and types: the focus stays there, and the line does not take it again.
            s.w.focusField()
            s.w.type("p")
            assertTrue(s.w.fieldFocused(), "the focus stays in the field after a key")
            assertEquals(1, s.w.drawing(s.line).size, "the line still stands after a key")
            assertEquals(1, s.log.count { it == s.line }, "the line did not take the focus again: ${s.log}")
            // A second wrong answer is a new answer: its line is heard again, once.
            s.w.type("pw-bad-2")
            s.w.press(UiText.ph(Placeholder.UNLOCK_BUTTON).shown())
            s.m.onSnapshot(s.api.snapshot)
            s.w.frames()
            assertEquals(2, s.log.count { it == s.line }, "the next wrong answer is heard once more: ${s.log}")
            assertTrue(s.w.lineFocused(s.line), "the line holds the focus")
        } finally {
            s.w.close()
        }
    }
}
