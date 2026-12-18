@file:OptIn(InternalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pictures of how the vault window looks in the light and the dark theme, drawn from the fake app interface with no
 * server: the demo vault's list with nothing selected, the Google login opened from its row, its editor, password health
 * and Settings, in a wide window (1600 x 1000) and a middle one (1100 x 800); and the list and the login alone in a
 * window just narrower than two panes need (1023 x 800). Every run writes them under
 * `app-desktop/build/desktop-screens/look/<light|dark>/`, named by the window's size in pixels, the step and the screen
 * (`1600x1000-1-vault-list.png`, `1600x1000-2-google-login.png`, `1600x1000-3-google-editor.png`,
 * `1600x1000-4-password-health.png`, `1600x1000-5-settings.png`), each with `<name>.lines.tsv` beside it listing every
 * line of text in the picture. They show each screen before and after a change; where the list, the item and the page
 * column lie is [TwoPaneLayoutTest]'s to check.
 */
class LookPicturesTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "look")

    @Test
    fun theLightThemeDrawsTheVaultScreensInAWideWindow() {
        drawScreens(ThemeMode.Light, "light", 1600, 1000, all = true)
    }

    @Test
    fun theDarkThemeDrawsTheVaultScreensInAWideWindow() {
        drawScreens(ThemeMode.Dark, "dark", 1600, 1000, all = true)
    }

    @Test
    fun theLightThemeDrawsTheVaultScreensInAMiddleWindow() {
        drawScreens(ThemeMode.Light, "light", 1100, 800, all = true)
    }

    @Test
    fun theDarkThemeDrawsTheVaultScreensInAMiddleWindow() {
        drawScreens(ThemeMode.Dark, "dark", 1100, 800, all = true)
    }

    @Test
    fun theLightThemeDrawsTheListAndTheGoogleLoginJustNarrowerThanTwoPanesNeed() {
        drawScreens(ThemeMode.Light, "light", 1023, 800, all = false)
    }

    @Test
    fun theDarkThemeDrawsTheListAndTheGoogleLoginJustNarrowerThanTwoPanesNeed() {
        drawScreens(ThemeMode.Dark, "dark", 1023, 800, all = false)
    }

    /**
     * Draws the list, opens the Google login from its row and draws that, in [mode], in a window of [width] x [height]
     * pixels; with [all], then the login's editor, password health and Settings, each opened as a click does.
     */
    private fun drawScreens(mode: ThemeMode, theme: String, width: Int, height: Int, all: Boolean) {
        val dir = File(outDir, theme)
        val size = "${width}x$height"
        val window = LookWindow(mode, width, height)
        try {
            val list = window.draw(dir, "$size-1-vault-list")
            for (name in listOf("Amazon", "Google")) assertTrue(list.any { it == name }, "the list shows $name: $list")
            window.open("Google")
            // The list's rows show the email as well: the login's page is the one with its email and its Edit button.
            val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
            window.settle("the Google login's page") { edit in it && it.any { line -> DemoVault.EMAIL in line } }
            val login = window.draw(dir, "$size-2-google-login")
            assertTrue(login.any { it == "Google" } && login.any { DemoVault.EMAIL in it }, "the Google login is open: $login")
            if (!all) return
            window.open(edit)
            val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
            window.settle("the Google login's editor") { save in it }
            val editor = window.draw(dir, "$size-3-google-editor")
            assertTrue(editor.any { it == save }, "the Google login's editor is open: $editor")
            val health = UiText.ph(Placeholder.HEALTH).shown()
            window.open(health)
            window.settle("password health") { health in it && save !in it }
            val healthPage = window.draw(dir, "$size-4-password-health")
            assertTrue(healthPage.any { it == health }, "password health is open: $healthPage")
            val settings = UiText.ph(Placeholder.SETTINGS).shown()
            window.open(settings)
            window.settle("Settings") { settings in it && health !in it }
            val settingsPage = window.draw(dir, "$size-5-settings")
            assertTrue(settingsPage.any { it == settings }, "Settings is open: $settingsPage")
        } finally {
            window.close()
        }
    }
}

/**
 * The vault window holding the demo vault, drawn off screen in [mode] in a window of [widthPx] x [heightPx] pixels. The
 * scene is the one ImageComposeScene builds, with a platform that tells which semantics owners the window has, so a test
 * can read the lines drawn and where a tagged node lies, open a row, a button or a bar icon as a click does, press a key
 * and type into the vault's search.
 */
internal class LookWindow(mode: ThemeMode, private val widthPx: Int, private val heightPx: Int) {
    private val api = FakeDesktopAppApi().also { DemoVault.build(it) }
    val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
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
        Density(1f),
        LayoutDirection.Ltr,
        IntSize(widthPx, heightPx),
        Dispatchers.Unconfined,
        object : ComposeSceneContext {
            override val platformContext: PlatformContext = platform
        },
        {},
    )
    private val surface = SkiaSurface.makeRasterN32Premul(widthPx, heightPx)
    private var t = 0L

    init {
        scene.setContent {
            AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } }
        }
    }

    /** A few frames, so what changed is laid out and drawn. */
    fun frames() = repeat(4) {
        t += 50_000_000L
        surface.canvas.clear(0)
        scene.render(surface.canvas.asComposeCanvas(), t)
    }

    fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

    /** Every line of text inside the window now, top first, with its top in pixels. */
    fun shownNow(): List<Pair<Int, String>> = nodes(merged = false)
        .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < heightPx && b.bottom > 0f } }
        .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top.toInt() to it } }
        .sortedBy { it.first }

    /** Where the node tagged [tag] lies in the window, in pixels; null while no node has that tag. */
    fun bounds(tag: String): Rect? =
        nodes(merged = false).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }?.boundsInRoot

    /** Draws the window into `<dir>/<name>.png` and its lines into `<dir>/<name>.lines.tsv`, and gives the lines. */
    fun draw(dir: File, name: String): List<String> {
        frames()
        dir.mkdirs()
        File(dir, "$name.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
        val lines = shownNow()
        File(dir, "$name.lines.tsv").writeText(lines.joinToString("") { (top, text) -> row(top, text) })
        return lines.map { it.second }
    }

    /**
     * Opens what shows [name], as a click on it does: the row or the button whose words are [name], else the icon [name]
     * describes (the bar's Settings, Sharing, Trash or Password health).
     */
    fun open(name: String) {
        val clickable = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        val target = clickable.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } }
            ?: clickable.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == name } }
        assertNotNull(assertNotNull(target, "something to click that shows $name").config[SemanticsActions.OnClick].action).invoke()
    }

    /** Presses [key]: a key down and a key up sent to the scene. What it changed is read only after [settle]. */
    fun press(key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
    }

    /** Types [text] into the vault's search field through its SetText action. What it changed is read only after [settle]. */
    fun type(text: String) {
        val search = UiText.ph(Placeholder.VAULT_SEARCH).shown()
        val fields = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.SetText) != null }
        val field = fields.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == search } } ?: fields.singleOrNull()
        assertNotNull(assertNotNull(field, "the vault's search field ($search), among ${fields.size} text fields").config[SemanticsActions.SetText].action).invoke(AnnotatedString(text))
    }

    /** A press is made outside the scene: waits until the window draws what it changed. */
    fun settle(what: String, ready: (List<String>) -> Boolean) =
        Settle.screen(what, { frames() }, { shownNow().map { it.second } }, { scene.hasInvalidations() }, ready)

    fun close() = scene.close()

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

    private fun row(top: Int, text: String): String {
        val keys = placeholderKeys(text)
        val mark = if (OPEN_MARK in text) "AWAITING ${keys.ifEmpty { listOf("(no key found)") }.joinToString(" ")}" else "final"
        return "$top\t$mark\t${text.replace('\n', ' ')}\n"
    }

    /**
     * The keys a placeholder's text stands for: the desktop's own [Placeholder] whose gloss it shows, or a [CopyKey]
     * still in draft text whose fixed parts it holds. For the report only.
     */
    private fun placeholderKeys(text: String): List<String> {
        if (OPEN_MARK !in text) return emptyList()
        val out = ArrayList<String>()
        for (p in Placeholder.entries) {
            if (p.words != null) continue
            if ("$OPEN_MARK${p.gloss}$CLOSE_MARK" in text || "$OPEN_MARK${p.gloss}: " in text) out += "Placeholder.${p.name}"
        }
        val bare = text.replace(OPEN_MARK, "").replace(CLOSE_MARK, "")
        for (k in CopyKey.entries) {
            if (!k.awaitingOwner) continue
            val parts = k.english.split(Regex("\\{\\d+\\}")).map { it.replace(OPEN_MARK, "").replace(CLOSE_MARK, "").trim() }.filter { it.length >= 4 }
            if (parts.isNotEmpty() && parts.all { it in bare }) out += "CopyKey.${k.name}"
        }
        return out
    }
}

/** The marks the app draws around a line still waiting for its words (U+27E6 and U+27E7), written by their code points. */
private val OPEN_MARK = Char(0x27E6).toString()
private val CLOSE_MARK = Char(0x27E7).toString()
