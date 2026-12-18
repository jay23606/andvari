package io.silencelen.andvari.desktop.trust

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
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
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The lock screen's line for a wrong master password is the password field's own description for as long as the line
 * stands, word for word as drawn: the desktop toolkit has no polite announcement, so a screen reader reads the line
 * whenever the focus is on the field. The line itself takes the focus once when it comes; back in the field, the focus
 * stays there for the next try and the line does not take it again. Typing does not take the description away; it goes
 * when the line goes.
 */
class WrongPasswordLineDescribesTheFieldTest {
    private class WindowFocus : WindowInfo {
        override val isWindowFocused: Boolean get() = true
    }

    /** The lock screen in a focused window that reads what it shows and keeps the focus walk in [log]. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(m: TrustModel, val log: MutableList<String> = ArrayList()) {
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

        fun frames() = repeat(4) {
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

        fun type(text: String) {
            assertTrue(assertNotNull(field().config[SemanticsActions.SetText].action)(AnnotatedString(text)))
            frames()
        }

        /** The person moves into the password field. */
        fun focusField() {
            assertTrue(assertNotNull(field().config[SemanticsActions.RequestFocus].action)())
            frames()
        }

        fun fieldFocused(): Boolean = field().config.getOrNull(SemanticsProperties.Focused) == true

        fun press(words: String) {
            val named = drawing(words)
            assertEquals(1, named.size, "one control named \"$words\"")
            val control = assertNotNull(generateSequence(named.single()) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }, "\"$words\" can be pressed")
            assertTrue(assertNotNull(control.config[SemanticsActions.OnClick].action)())
            frames()
        }

        fun close() = scene.close()
    }

    @Test
    fun theWrongPasswordLineIsTheFieldsDescriptionWhileItStands() {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        val named = lockNaming(assertNotNull(api.snapshot.locked)).described
        val w = Window(m)
        try {
            assertEquals(listOf(named), w.field().config.getOrNull(SemanticsProperties.ContentDescription), "before any answer, the two lines alone")
            w.focusField()
            assertTrue(w.fieldFocused(), "the person is in the password field")
            w.type("pw-bad")
            w.press(UiText.ph(Placeholder.UNLOCK_BUTTON).shown())
            m.onSnapshot(api.snapshot)
            w.frames()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
            // The line on show, and the field described by exactly its words.
            val line = assertNotNull(saidDrawn(m, api.snapshot), "the wrong password's line stands").text.shown()
            assertEquals(UiText.ph(Placeholder.UNLOCK_WRONG_PASSWORD).shown(), line)
            assertEquals(1, w.drawing(line).size, "the line is drawn")
            assertEquals(listOf(line, named), w.field().config.getOrNull(SemanticsProperties.ContentDescription), "the field's description is the line, then the two lines")
            assertEquals(1, w.log.count { it == line }, "the line took the focus once when it came: ${w.log}")
            // Back in the field, a key typed there keeps the line, the description and the focus in the field.
            w.focusField()
            w.type("p")
            assertEquals(1, w.drawing(line).size, "the line still stands after a key")
            assertEquals(listOf(line, named), w.field().config.getOrNull(SemanticsProperties.ContentDescription), "still described after a key")
            assertTrue(w.fieldFocused(), "the focus stays in the field after a key")
            assertEquals(1, w.log.count { it == line }, "the line did not take the focus again: ${w.log}")
            // The line goes, and the description with it.
            w.press(UiText.ph(Placeholder.DISMISS).shown())
            assertEquals(0, w.drawing(line).size, "the line is gone")
            assertEquals(listOf(named), w.field().config.getOrNull(SemanticsProperties.ContentDescription), "the line's part of the description goes with the line")
        } finally {
            w.close()
        }
    }
}
