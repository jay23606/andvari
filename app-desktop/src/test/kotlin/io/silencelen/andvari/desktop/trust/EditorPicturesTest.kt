package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface as SkiaSurface

/**
 * Pictures of the editors of an existing login, card and note at the narrow window's 480 x 600, light and dark, from
 * the fake app interface, reached by pressing the real controls as a person does: the list's row, then Edit. Besides
 * the three editors: the login's editor with the ask its kept password's eye opens, the editor where the item's form
 * could not be opened, a login's one-time code row for a setup key that makes no code (hidden, then after Show and a
 * yes), and the login's editor scrolled down to Save. Written to
 * `app-desktop/build/desktop-screens/editors/<theme>-<name>-480x600.png`. Nothing here compares images.
 */
class EditorPicturesTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "editors")

    /** A content whose editors' forms cannot be opened, as the engine answers when it cannot hand one out. */
    private class NoKeptForms(inner: VaultContent) : VaultContent by inner {
        override fun keptLoginForm(itemId: String): LoginInput? = null
        override fun keptCardForm(itemId: String): CardInput? = null
        override fun keptNoteForm(itemId: String): NoteInput? = null
    }

    /** The fake app interface with [NoKeptForms] for its content, one per content it opens. */
    private class NoKeptFormsApi(private val inner: FakeDesktopAppApi) : DesktopAppApi by inner, AskAgainApi by inner {
        private var from: VaultContent? = null
        private var made: VaultContent? = null
        override val content: VaultContent?
            get() = inner.content?.let { now ->
                if (now !== from) {
                    from = now
                    made = NoKeptForms(now)
                }
                made
            }
    }

    /** The app's window at [WIDTH] x [HEIGHT], in [mode]: pressed at its controls, and written as a picture. */
    @OptIn(InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    private class Window(mode: ThemeMode, content: @Composable () -> Unit) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
        private var t = 0L

        /**
         * The window's own queue: what its effects start runs after the frame is drawn, as on the window's event thread,
         * so a dialog's field is laid out before the dialog asks for the focus.
         */
        private val queued = ArrayDeque<Runnable>()
        private val events = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued.addLast(block)
            }
        }
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), events,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    // The window's size, as a real window reports it: a dialog is placed within it.
                    override val windowInfo: WindowInfo = object : WindowInfo {
                        override val isWindowFocused: Boolean = true
                        override val containerSize: IntSize = IntSize(WIDTH, HEIGHT)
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
            },
            {},
        )

        /** The theme's colours as the window draws them, read once it is composed. */
        var tones: ColorScheme? = null

        init {
            scene.setContent {
                AndvariDesktopTheme(mode) {
                    tones = MaterialTheme.colorScheme
                    Surface { Column(Modifier.fillMaxSize()) { content() } }
                }
            }
        }

        /** Draws [frames] frames, 50 ms apart. */
        private fun frames(frames: Int) {
            Snapshot.sendApplyNotifications()
            repeat(frames) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
                var ran = 0
                while (queued.isNotEmpty() && ran++ < 1000) queued.removeFirst().run()
                Snapshot.sendApplyNotifications()
            }
        }

        /** Every node of every layer, laid out or not. */
        private fun allNodes(): List<SemanticsNode> {
            frames(3)
            return owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        }

        /** The nodes drawn inside the window. */
        private fun nodes(): List<SemanticsNode> = allNodes().filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }

        private fun pressAt(node: SemanticsNode?): Boolean {
            var n = node
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { frames(3) }
                n = n.parent
            }
            return false
        }

        /** Presses what draws [text], as a click on it does. */
        fun press(text: String): Boolean = pressAt(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } })

        /** Presses the control a screen reader names [name]. */
        fun pressNamed(name: String): Boolean = pressAt(nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })

        /** Scrolls the page that holds the text [text] down to its end, as the wheel does. */
        fun scrollToEndOf(text: String): Boolean {
            var n = allNodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }?.parent
            while (n != null) {
                val scroll = n.config.getOrNull(SemanticsActions.ScrollBy)
                if (scroll != null) return (scroll.action?.invoke(0f, 20_000f) ?: false).also { frames(60) }
                n = n.parent
            }
            return false
        }

        /** The texts drawn inside the window. */
        fun texts(): List<String> = nodes().flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

        /** Whether the text [text] is drawn inside the window. */
        fun shows(text: String): Boolean = nodes().any { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

        /** The node that draws [text]. */
        private fun drawing(text: String): SemanticsNode =
            assertNotNull(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }, "$text is drawn: ${texts()}")

        /** Where the text [text] is drawn in the window. */
        fun boundsOf(text: String): Rect = drawing(text).boundsInWindow

        /** The colour the text [text] is drawn in, as its layout holds it. */
        fun colourOf(text: String): Color {
            val laid = ArrayList<TextLayoutResult>()
            assertNotNull(drawing(text).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "$text is laid out").invoke(laid)
            return laid.first().layoutInput.style.color
        }

        /** One key pressed and let go, as the keyboard gives it, then three frames. */
        fun key(k: Key) {
            scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyUp))
            frames(3)
        }

        /** The control that holds the keyboard's focus in the top layer that holds one, with that layer. */
        fun focused(): Pair<SemanticsOwner, SemanticsNode>? {
            frames(3)
            for (owner in owners.toList().asReversed()) {
                owner.getAllSemanticsNodes(mergingEnabled = false).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let { return owner to it }
            }
            return null
        }

        /** The layer that draws [text]. */
        fun layerOf(text: String): SemanticsOwner? = owners.firstOrNull { o ->
            o.getAllSemanticsNodes(mergingEnabled = false).any { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
        }

        private fun below(n: SemanticsNode): List<SemanticsNode> = n.children.flatMap { listOf(it) + below(it) }

        /** What a focused control is known by: a field by its label, any other control by its words or its spoken name. */
        fun nameOf(n: SemanticsNode): String {
            fun text(m: SemanticsNode) = m.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.text
            fun said(m: SemanticsNode) = m.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().firstOrNull()
            val under = below(n)
            if (n.config.getOrNull(SemanticsActions.SetText) != null) return under.firstNotNullOfOrNull { text(it) } ?: ""
            return text(n) ?: said(n) ?: under.firstNotNullOfOrNull { said(it) } ?: under.firstNotNullOfOrNull { text(it) } ?: ""
        }

        /** Types [value] into the focused field, as typing does. */
        fun typeHere(value: String): Boolean {
            val n = focused()?.second ?: return false
            return (n.config.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString(value)) ?: false).also { frames(3) }
        }

        /** How many pixels within [RING_REACH] of [n]'s edges are drawn in [tone] (each channel within [TONE_SLACK]). */
        fun ringOf(n: SemanticsNode, tone: Color): Int {
            frames(1)
            val shot = Bitmap()
            shot.allocN32Pixels(WIDTH, HEIGHT)
            surface.readPixels(shot, 0, 0)
            val want = tone.toArgb()
            fun near(a: Int, b: Int, shift: Int) = kotlin.math.abs(((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)) <= TONE_SLACK
            val b = n.boundsInWindow
            val outer = Rect(b.left - RING_REACH, b.top - RING_REACH, b.right + RING_REACH, b.bottom + RING_REACH)
            val inner = Rect(b.left + RING_REACH, b.top + RING_REACH, b.right - RING_REACH, b.bottom - RING_REACH)
            var count = 0
            for (y in maxOf(0, outer.top.toInt()) until minOf(HEIGHT, outer.bottom.toInt())) {
                for (x in maxOf(0, outer.left.toInt()) until minOf(WIDTH, outer.right.toInt())) {
                    if (inner.contains(androidx.compose.ui.geometry.Offset(x + 0.5f, y + 0.5f))) continue
                    val p = shot.getColor(x, y)
                    if (near(p, want, 16) && near(p, want, 8) && near(p, want, 0)) count++
                }
            }
            return count
        }

        /** Writes the window as it is now to [file]. */
        fun write(file: File) {
            frames(4)
            val png = assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes
            file.parentFile.mkdirs()
            file.writeBytes(png)
        }

        fun close() = scene.close()
    }

    private val editWord = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val saveWord = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val showWord = UiText.ph(Placeholder.ITEM_REVEAL).shown()
    private val couldNotOpen = UiText.ph(Placeholder.EDITOR_COULD_NOT_OPEN).shown()

    /** The fake's open vault with a login, a card and a note in it (made-up values), and a login whose key makes no code. */
    private class World(val fake: FakeDesktopAppApi, val api: DesktopAppApi, val c: FakeVaultContent) {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }

        fun idOf(name: String): String = c.state.items.first { it.name == name }.itemId
    }

    private fun world(noForms: Boolean = false, also: ItemDoc? = null): World {
        val fake = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(fake.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        c.seed(vault, ItemDoc(type = "login", name = "GitHub", login = LoginData(username = "ada@example.com", password = "pw-k1", uris = listOf("https://github.com"))))
        c.seed(vault, ItemDoc(type = "card", name = "Everyday card", card = CardData(cardholderName = "Ada Lovelace", number = "4111111111111111", expMonth = "07", expYear = "31", securityCode = "123", postalCode = "94110")))
        c.seed(vault, ItemDoc(type = "note", name = "Wi-Fi at home", notes = "Network: hoard\nPassword: correct horse battery staple"))
        c.seed(vault, ItemDoc(type = "login", name = "Single sign-on", login = LoginData(username = "ada", uris = listOf("https://sso.example"), totp = "otpauth://totp/x?secret=")))
        also?.let { c.seed(vault, it) }
        return World(fake, if (noForms) NoKeptFormsApi(fake) else fake, c)
    }

    /**
     * Draws the picture [name] in light and dark: a fresh [world] each time, the window drawn over it, [steps] done at
     * its controls, then the window written.
     */
    private fun picture(name: String, noForms: Boolean = false, steps: World.(Window) -> Unit) {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val w = world(noForms)
            val window = Window(mode) { TrustApp(w.m, null, "log") }
            try {
                w.steps(window)
                window.write(File(outDir, "${mode.storeValue}-$name-480x600.png"))
            } finally {
                window.close()
            }
        }
    }

    /** Opens the item [item] from the list, then its editor. */
    private fun Window.editorOf(item: String) {
        assertTrue(press(item), "$item is listed")
        // A long item's Edit is below the window's fold: the page is scrolled to it first, as a person does.
        if (!shows(editWord)) assertTrue(scrollToEndOf(editWord), "$item's page scrolls")
        assertTrue(press(editWord), "$item's Edit is drawn: ${texts()}")
    }

    @Test
    fun theEditorsAreDrawn() {
        picture("editor-edit-login") { it.editorOf("GitHub") }
        picture("editor-edit-card") { it.editorOf("Everyday card") }
        picture("editor-edit-note") { it.editorOf("Wi-Fi at home") }
    }

    @Test
    fun theLoginsEditorWithItsShowAskOpen() = picture("editor-edit-login-show-ask") { window ->
        window.editorOf("GitHub")
        assertTrue(window.pressNamed(eyeButtonName(false, UiText.ph(Placeholder.ITEM_PASSWORD)).shown()), "the kept password's eye is drawn")
        val asking = assertIs<AskState.Asking>(api.snapshot.ask, "the eye opens the ask")
        assertEquals(idOf("GitHub"), asking.itemId)
        assertEquals(SecretUse.SHOW, asking.use)
        m.onSnapshot(api.snapshot)
        assertTrue(window.shows(UiText.ph(Placeholder.ASK_TITLE_SHOW).shown()), "the ask is drawn: ${window.texts()}")
    }

    @Test
    fun theEditorThatCouldNotOpen() = picture("editor-could-not-open", noForms = true) { window ->
        window.editorOf("GitHub")
        assertTrue(window.shows(couldNotOpen), "the line is drawn")
        assertEquals(assertNotNull(window.tones).error, window.colourOf(couldNotOpen), "the line in the theme's error colour")
        assertTrue(window.boundsOf(closeWord).top >= window.boundsOf(couldNotOpen).bottom, "Close under the line")
    }

    private val closeWord = UiText.ph(Placeholder.CLOSE).shown()
    private val passwordLabel = UiText.ph(Placeholder.ITEM_PASSWORD)
    private val totpLabel = UiText.ph(Placeholder.ITEM_TOTP)
    private val notesLabel = UiText.ph(Placeholder.ITEM_NOTES)
    private fun eye(label: UiText, shown: Boolean = false) = eyeButtonName(shown, label).shown()

    /** A login whose password, setup key and notes are all set (made-up values), so each is kept in its editor. */
    private val keptLogin = ItemDoc(
        type = "login", name = "Kept login", notes = "nb-k1",
        login = LoginData(username = "ada", password = "pw-k1", uris = listOf("https://k.example"), totp = "otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"),
    )

    /** Tabs through the window until the focus is on [name], at most [most] times; the names the focus reached, in order. */
    private fun Window.tabTo(name: String, most: Int = WALK_MOST): List<String> {
        val walk = ArrayList<String>()
        for (tab in 1..most) {
            if (walk.lastOrNull() == name) break
            key(Key.Tab)
            val n = focused()?.second ?: continue
            val reached = nameOf(n)
            if (walk.lastOrNull() != reached) walk.add(reached)
        }
        return walk
    }

    @Test
    fun theLoginsEditorIsWalkedByTabInReadingOrderWithEachEyeAfterItsFieldAndTheGoldRing() {
        val w = world(also = keptLogin)
        val window = Window(ThemeMode.Light) { TrustApp(w.m, null, "log") }
        try {
            window.editorOf("Kept login")
            val gold = assertNotNull(window.tones).primary
            val walk = ArrayList<String>()
            val ringed = ArrayList<String>()
            for (tab in 1..WALK_MOST) {
                if (walk.lastOrNull() == saveWord) break
                window.key(Key.Tab)
                val n = window.focused()?.second ?: continue
                val name = window.nameOf(n)
                if (walk.lastOrNull() != name) walk += name
                if (window.ringOf(n, gold) >= RING_LEAST) ringed += name
            }
            println("editor walk: $walk; gold ring on: $ringed")
            val fields = listOf(
                UiText.ph(Placeholder.ITEM_NAME).shown(), UiText.ph(Placeholder.ITEM_USERNAME).shown(),
                passwordLabel.shown(), eye(passwordLabel), UiText.ph(Placeholder.ITEM_GENERATE).shown(),
                UiText.ph(Placeholder.ITEM_ADDRESS).shown(), totpLabel.shown(), eye(totpLabel), notesLabel.shown(), eye(notesLabel),
            )
            val inOrder = listOf(UiText.ph(Placeholder.EDITOR_CANCEL).shown()) + fields + saveWord
            assertEquals(inOrder, walk.filter { it in inOrder }, "Tab goes in reading order: $walk")
            for (label in listOf(passwordLabel, totpLabel, notesLabel)) {
                assertEquals(walk.indexOf(label.shown()) + 1, walk.indexOf(eye(label)), "${label.shown()}'s eye is one stop after it: $walk")
            }
            val ringedOnes = fields - UiText.ph(Placeholder.ITEM_GENERATE).shown()
            assertEquals(ringedOnes, ringedOnes.filter { it in ringed }, "each field and eye shows the gold ring while focused: $ringed")
        } finally {
            window.close()
        }
    }

    @Test
    fun theEyeOpensTheAskWhichKeepsTabEnterConfirmsEscapeCancelsAndTheFocusComesBackToTheEye() {
        val w = world(also = keptLogin)
        val window = Window(ThemeMode.Light) { TrustApp(w.m, null, "log") }
        val title = UiText.ph(Placeholder.ASK_TITLE_SHOW).shown()
        try {
            window.editorOf("Kept login")
            val toEye = window.tabTo(eye(passwordLabel))
            assertEquals(eye(passwordLabel), toEye.lastOrNull(), "Tab reaches the password's eye: $toEye")
            // Enter on the eye opens the ask; Tab goes round inside it.
            window.key(Key.Enter)
            w.m.onSnapshot(w.api.snapshot)
            assertIs<AskState.Asking>(w.api.snapshot.ask, "the eye opens the ask")
            assertTrue(window.shows(title), "the ask is drawn: ${window.texts()}")
            val ask = assertNotNull(window.layerOf(title), "the ask's layer")
            val inAsk = ArrayList<String>()
            for (tab in 1..ASK_TABS) {
                window.key(Key.Tab)
                val (layer, n) = assertNotNull(window.focused(), "something holds the focus in the ask")
                assertSame(ask, layer, "Tab stays inside the ask: ${window.nameOf(n)}")
                inAsk += window.nameOf(n)
            }
            println("ask walk: $inAsk")
            val askField = UiText.ph(Placeholder.ASK_PASSWORD_FIELD)
            assertTrue(askField.shown() in inAsk && eye(askField) in inAsk && UiText.of(CopyKey.CANCEL).shown() in inAsk, "the ask's field, its eye and Cancel: $inAsk")
            // Escape cancels, and the focus is back on the eye.
            window.key(Key.Escape)
            w.m.onSnapshot(w.api.snapshot)
            assertNull(w.api.snapshot.ask, "Escape cancels the ask")
            assertFalse(window.shows(title), "the ask is gone")
            assertEquals(eye(passwordLabel), window.focused()?.second?.let { window.nameOf(it) }, "the focus is back on the eye after Escape")
            // Enter on the eye again; typed and Enter confirms; the focus is back on the eye, now the one that hides.
            window.key(Key.Enter)
            w.m.onSnapshot(w.api.snapshot)
            assertIs<AskState.Asking>(w.api.snapshot.ask, "the eye opens the ask again")
            assertEquals(askField.shown(), window.focused()?.second?.let { window.nameOf(it) }, "the ask's field has the focus")
            assertTrue(window.typeHere(FakeScenes.PASSWORD), "typed into the ask's field")
            window.key(Key.Enter)
            w.m.onSnapshot(w.api.snapshot)
            assertNull(w.api.snapshot.ask, "Enter confirms the ask")
            assertFalse(window.shows(title), "the ask is gone")
            assertEquals(eye(passwordLabel, shown = true), window.focused()?.second?.let { window.nameOf(it) }, "the focus is back on the eye after the yes")
        } finally {
            window.close()
        }
    }

    @Test
    fun theCodeRowOfAKeyThatMakesNoCode() {
        picture("item-code-unreadable-hidden") { window ->
            assertTrue(window.press("Single sign-on"), "the login is listed")
            assertNull(c.oneTimeCode(idOf("Single sign-on")), "the stored key makes no code")
        }
        picture("item-code-unreadable-after-yes") { window ->
            assertTrue(window.press("Single sign-on"), "the login is listed")
            assertTrue(window.press(showWord), "the code row's Show is drawn")
            assertIs<AskState.Asking>(api.snapshot.ask, "Show asks first")
            fake.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            assertNull(api.snapshot.ask, "the yes ends the ask")
            m.onSnapshot(api.snapshot)
            assertTrue(window.shows(TOTP_URI_UNREADABLE), "the line after the yes: ${window.texts()} (the ask the window reads: ${m.snapshots.value.ask})")
        }
    }

    @Test
    fun theLoginsEditorScrolledToSave() = picture("editor-edit-login-at-save") { window ->
        window.editorOf("GitHub")
        assertTrue(window.scrollToEndOf(saveWord), "the editor scrolls")
        assertTrue(window.shows(saveWord), "Save is in the window")
    }

    private companion object {
        const val WIDTH = 480
        const val HEIGHT = 600

        /** The Tabs a walk takes at most. */
        const val WALK_MOST = 60

        /** The Tabs given inside the ask: more than it has controls, so the walk goes round. */
        const val ASK_TABS = 8

        /** How far from a control's edge its ring is looked for, in pixels. */
        const val RING_REACH = 4f

        /** The fewest pixels in the gold that count as a ring. */
        const val RING_LEAST = 8

        /** How far each channel may be from the tone, for the edge's smoothing. */
        const val TONE_SLACK = 16
    }
}
