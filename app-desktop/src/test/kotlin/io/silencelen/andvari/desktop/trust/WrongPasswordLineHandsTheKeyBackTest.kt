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
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.event.KeyEvent as AwtKeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * After a wrong master password the lock screen empties its field and its line takes the focus once, to be heard. A
 * person who types on at once must not lose the retry there: the first printable key typed while the line holds the
 * focus, with no Ctrl, Alt or Meta, moves the focus back to the same emptied password field, and the field types it,
 * hidden as every key typed there. Enter and Space on the line still do nothing, shortcuts are not handed on, Tab and
 * Shift+Tab move as before, the line does not take the focus again, and no other field ever receives the key. Once the
 * screen has changed, a key lands nowhere.
 *
 * The keys are sent as the window sends them: pressed, typed (the event a field types from) and let go.
 */
class WrongPasswordLineHandsTheKeyBackTest {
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
        private val source = javax.swing.JPanel()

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

        /** The fields that hide what is typed. */
        fun secretFields(): List<SemanticsNode> =
            nodes().filter { it.config.getOrNull(SemanticsProperties.Password) != null && it.config.getOrNull(SemanticsActions.SetText) != null }

        /** The master password field: the one field on the lock screen that hides what is typed. */
        fun field(): SemanticsNode {
            val found = secretFields()
            assertEquals(1, found.size, "one password field on the lock screen")
            return found.single()
        }

        /** What the password field shows: its text as drawn, after its mask. */
        fun fieldShows(): String = field().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

        /** What every field of the screen shows, as one string per field. */
        fun fieldsHold(): List<String> =
            nodes().filter { it.config.getOrNull(SemanticsActions.SetText) != null }.map { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }

        fun fieldFocused(): Boolean = field().config.getOrNull(SemanticsProperties.Focused) == true

        fun lineFocused(words: String): Boolean = drawing(words).single().config.getOrNull(SemanticsProperties.Focused) == true

        /** Whether any drawn text or field shows [typed] as it was typed. */
        fun echoes(typed: String): Boolean = nodes().any { n ->
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == typed } ||
                n.config.getOrNull(SemanticsProperties.EditableText)?.text?.contains(typed) == true
        }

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

        /**
         * One key as the window hands it to the scene, with the AWT event beside each part: pressed, then typed where the
         * key gives a character ([char]), then let go.
         */
        @OptIn(InternalComposeUiApi::class)
        fun key(k: Key, vk: Int, char: Char?, ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false, shift: Boolean = false) {
            val mods = (if (ctrl) AwtKeyEvent.CTRL_DOWN_MASK else 0) or (if (alt) AwtKeyEvent.ALT_DOWN_MASK else 0) or
                (if (meta) AwtKeyEvent.META_DOWN_MASK else 0) or (if (shift) AwtKeyEvent.SHIFT_DOWN_MASK else 0)
            val c = char ?: AwtKeyEvent.CHAR_UNDEFINED
            fun send(id: Int, type: KeyEventType, code: Int) {
                val awt = AwtKeyEvent(source, id, System.currentTimeMillis(), mods, code, c)
                scene.sendKeyEvent(
                    KeyEvent(
                        key = k, type = type, codePoint = if (c == AwtKeyEvent.CHAR_UNDEFINED) 0 else c.code,
                        isCtrlPressed = ctrl, isMetaPressed = meta, isAltPressed = alt, isShiftPressed = shift, nativeEvent = awt,
                    ),
                )
            }
            send(AwtKeyEvent.KEY_PRESSED, KeyEventType.KeyDown, vk)
            if (char != null) send(AwtKeyEvent.KEY_TYPED, KeyEventType.Unknown, AwtKeyEvent.VK_UNDEFINED)
            send(AwtKeyEvent.KEY_RELEASED, KeyEventType.KeyUp, vk)
            frames()
        }

        /** A printable character's key, unmodified (an upper-case letter with Shift). */
        fun char(c: Char) {
            val vk = AwtKeyEvent.getExtendedKeyCodeForChar(c.code)
            key(Key(vk), vk, c, shift = c.isUpperCase())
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
            assertTrue(w.lineFocused(line), "the line holds the focus")
            assertEquals("", w.fieldShows(), "the field is emptied, as before")
        }

        /** A printable key on the line lands in the field: the field holds the focus and shows one hidden character. */
        fun assertHandedBack(typed: Char) {
            assertTrue(w.fieldFocused(), "the password field holds the focus after the key")
            assertFalse(w.lineFocused(line), "the line gave the focus up")
            assertEquals(MASK_CHAR.toString(), w.fieldShows(), "the field holds the one key, hidden")
            assertFalse(w.echoes(typed.toString()), "the key is shown nowhere as typed")
        }
    }

    @Test
    fun aPrintableKeyOnTheLineLandsHiddenInTheSameFieldWhichThenHoldsTheFocus() {
        val s = Wrong()
        try {
            s.answerWrong()
            s.w.char('q')
            s.assertHandedBack('q')
            assertTrue(s.w.field().config.getOrNull(SemanticsProperties.Password) != null, "the field is still a password field")
            assertEquals(listOf(MASK_CHAR.toString()), s.w.fieldsHold(), "no other field received the key")
            assertEquals(1, s.w.drawing(s.line).size, "the line still stands")
            assertEquals(listOf(s.line, lockNaming(assertNotNull(s.api.snapshot.locked)).described), s.w.field().config.getOrNull(SemanticsProperties.ContentDescription), "the line is still first in the field's description")
        } finally {
            s.w.close()
        }
    }

    @Test
    fun theWholeRetryTypedOnFromTheLineGoesInOrderAndUnlocks() {
        val s = Wrong()
        try {
            s.answerWrong()
            // The person types the right password at once: its first key lands on the line, the rest in the field.
            for (c in FakeScenes.PASSWORD) s.w.char(c)
            assertTrue(s.w.fieldFocused(), "the field holds the focus")
            assertEquals(MASK_CHAR.toString().repeat(FakeScenes.PASSWORD.length), s.w.fieldShows(), "every key in the field, hidden")
            s.w.key(Key.Enter, AwtKeyEvent.VK_ENTER, '\n')
            s.m.onSnapshot(s.api.snapshot)
            s.w.frames()
            assertEquals(AppPhase.UNLOCKED, s.api.snapshot.phase, "the retry, first key included and in order, unlocked")
        } finally {
            s.w.close()
        }
    }

    @Test
    fun enterOnTheLineSubmitsNothingAndAKeyAfterItStillGoesToTheField() {
        val s = Wrong()
        try {
            s.answerWrong()
            s.w.key(Key.Enter, AwtKeyEvent.VK_ENTER, '\n')
            s.w.key(Key.NumPadEnter, AwtKeyEvent.VK_ENTER, '\n')
            assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "nothing was sent")
            assertFalse(s.api.snapshot.busy, "no unlock runs")
            assertTrue(s.w.lineFocused(s.line), "the focus stays on the line")
            assertEquals("", s.w.fieldShows(), "Enter put nothing in the field")
            s.w.char('q')
            s.assertHandedBack('q')
        } finally {
            s.w.close()
        }
    }

    @Test
    fun spaceOnTheLineDoesNothing() {
        val s = Wrong()
        try {
            s.answerWrong()
            s.w.key(Key.Spacebar, AwtKeyEvent.VK_SPACE, ' ')
            assertTrue(s.w.lineFocused(s.line), "the focus stays on the line")
            assertEquals("", s.w.fieldShows(), "Space put nothing in the field")
            assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "nothing was sent")
            s.w.char('q')
            s.assertHandedBack('q')
        } finally {
            s.w.close()
        }
    }

    @Test
    fun keysWithCtrlAltOrMetaAreNotHandedOn() {
        val s = Wrong()
        try {
            s.answerWrong()
            // Each with a printable character beside it, the hardest case: the modifier alone keeps it on the line.
            s.w.key(Key.V, AwtKeyEvent.VK_V, 'v', ctrl = true)
            s.w.key(Key.L, AwtKeyEvent.VK_L, 'l', ctrl = true)
            s.w.key(Key.Q, AwtKeyEvent.VK_Q, 'q', alt = true)
            s.w.key(Key.Q, AwtKeyEvent.VK_Q, 'q', meta = true)
            s.w.key(Key.Q, AwtKeyEvent.VK_Q, 'q', ctrl = true, alt = true)
            assertTrue(s.w.lineFocused(s.line), "the focus stays on the line")
            assertEquals("", s.w.fieldShows(), "no shortcut put anything in the field")
            assertTrue(s.w.fieldsHold().all { it.isEmpty() }, "no field took a shortcut: ${s.w.fieldsHold()}")
            assertEquals(AppPhase.LOCKED, s.api.snapshot.phase)
            s.w.char('z')
            s.assertHandedBack('z')
        } finally {
            s.w.close()
        }
    }

    @Test
    fun tabAndShiftTabStillMoveFromTheLine() {
        val s = Wrong()
        try {
            s.answerWrong()
            val dismiss = UiText.ph(Placeholder.DISMISS).shown()
            s.w.key(Key.Tab, AwtKeyEvent.VK_TAB, '\t')
            assertFalse(s.w.lineFocused(s.line), "Tab moved the focus off the line")
            assertFalse(s.w.fieldFocused(), "Tab went on, not back to the field")
            assertEquals(dismiss, s.log.lastOrNull(), "Tab went on to the bar's Dismiss: ${s.log}")
            assertEquals("", s.w.fieldShows())
            s.w.key(Key.Tab, AwtKeyEvent.VK_TAB, '\t', shift = true)
            assertTrue(s.w.lineFocused(s.line), "Shift+Tab came back to the line")
            assertEquals("", s.w.fieldShows())
            // Back on the line by the person's own Shift+Tab, a printable key goes to the field as well.
            s.w.char('q')
            s.assertHandedBack('q')
        } finally {
            s.w.close()
        }
    }

    @Test
    fun afterTheKeyIsHandedBackTheLineDoesNotTakeTheFocusAgain() {
        val s = Wrong()
        try {
            s.answerWrong()
            assertEquals(1, s.log.count { it == s.line }, "${s.log}")
            s.w.char('q')
            s.assertHandedBack('q')
            s.w.char('r')
            s.m.onSnapshot(s.api.snapshot)
            s.w.frames()
            assertTrue(s.w.fieldFocused(), "the field keeps the focus through a redraw")
            assertFalse(s.w.lineFocused(s.line), "the line did not take the focus again")
            assertEquals(1, s.log.count { it == s.line }, "the line took the focus once only: ${s.log}")
            assertEquals(MASK_CHAR.toString().repeat(2), s.w.fieldShows(), "both keys in the field, hidden")
        } finally {
            s.w.close()
        }
    }

    @Test
    fun aKeyAfterTheScreenChangedLandsNowhere() {
        val s = Wrong()
        try {
            s.answerWrong()
            // The screen changes while the line holds the focus: the account is signed out here.
            assertEquals(PlainResult.DONE, runBlocking { s.api.signOut() })
            s.m.onSnapshot(s.api.snapshot)
            s.w.frames()
            assertNotEquals(AppPhase.LOCKED, s.api.snapshot.phase, "the lock screen is gone")
            assertEquals(0, s.w.drawing(s.line).size, "the line is gone with it")
            s.w.char('q')
            s.w.char('7')
            assertTrue(s.w.fieldsHold().all { it.isEmpty() }, "no field took the keys: ${s.w.fieldsHold()}")
            assertFalse(s.w.echoes("q") || s.w.echoes("7"), "nothing shows the keys")
        } finally {
            s.w.close()
        }
    }

    private companion object {
        /** The character a password field draws for each one typed. */
        val MASK_CHAR = Char(0x2022)
    }
}
