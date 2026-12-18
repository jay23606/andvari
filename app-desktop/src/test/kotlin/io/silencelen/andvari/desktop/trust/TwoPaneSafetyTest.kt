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
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * What the vault window must never leave on screen when the list and an item stand side by side (1600 x 1000): after a
 * lock or a sign-out no line of any item is drawn; a value shown on an item's page is hidden again once another item is
 * picked or the item's editor is left (these cases open three logins saved into a signed-in account's personal vault);
 * with the server stopped nothing that saves (Add, Import, Edit) is offered in either pane (the demo vault). And at
 * 1100 x 800, Down keeps the selected row drawn inside the list pane as it moves past the rows first in view.
 */
class TwoPaneSafetyTest {
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val unlock = UiText.ph(Placeholder.UNLOCK_BUTTON).shown()
    private val leave = UiText.ph(Placeholder.EDITOR_DISCARD).shown()

    // Looked up by name, so this file also builds against versions of the app made before these keys were added.
    private val save = words("ITEM_SAVE")
    private val cancel = words("EDITOR_CANCEL")

    @Test
    fun afterALockNeitherPaneShowsAnyLineOfAnItem() {
        noItemLineLeft("the lock", { it.model.lockNow() }) { unlock in it }
    }

    @Test
    fun afterASignOutNeitherPaneShowsAnyLineOfAnItem() {
        noItemLineLeft("the sign-out", { it.model.signOut() }) { FIRST !in it && SECOND !in it }
    }

    @Test
    fun aShownPasswordIsHiddenAgainWhenAnotherItemIsPicked() {
        window(1600, 1000, SEEDED) { w ->
            openFirstAndShowItsPassword(w)
            w.open(SECOND)
            w.settle("$SECOND's page beside the list") { l -> l.count { it == SECOND } >= 2 && l.count { it == FIRST } < 2 }
            val lines = w.shown()
            assertTrue(lines.none { FIRST_PASSWORD in it }, "$FIRST's password is no longer drawn once $SECOND is picked: $lines")
            assertTrue(lines.none { SECOND_PASSWORD in it }, "$SECOND's password is not drawn before its Show is pressed: $lines")
            val eyes = w.eyes()
            assertTrue(eyes.isNotEmpty() && eyes.all { it.startsWith(SHOW) }, "every value on $SECOND's page offers Show, none Hide: $eyes")
        }
    }

    @Test
    fun aShownPasswordIsHiddenAgainAfterItsEditorIsLeft() {
        window(1600, 1000, SEEDED) { w ->
            openFirstAndShowItsPassword(w)
            // The frame takes no focus by itself: a person gives it the focus with Tab before Enter.
            w.tabToTheFrame()
            w.press(Key.Enter)
            w.settle("Enter opening $FIRST's editor") { save in it }
            w.open(cancel)
            // An editor with nothing changed may close at once; when Cancel asks before it leaves, the answer is yes.
            w.settle("Cancel leaving the editor or asking first") { leave in it || (save !in it && edit in it) }
            if (leave in w.shown()) w.open(leave)
            w.settle("the editor left and $FIRST's page drawn again") { save !in it && edit in it }
            val lines = w.shown()
            assertTrue(lines.none { FIRST_PASSWORD in it }, "$FIRST's password is hidden again once its editor is left: $lines")
            val eyes = w.eyes()
            assertTrue(eyes.isNotEmpty() && eyes.all { it.startsWith(SHOW) }, "$FIRST's page offers Show on its password again, not Hide: $eyes")
        }
    }

    @Test
    fun withTheServerStoppedNeitherPaneOffersAddImportOrEdit() {
        val adds = listOf(Placeholder.ITEM_ADD, Placeholder.ITEM_ADD_NOTE, Placeholder.ITEM_ADD_CARD).map { UiText.ph(it).shown() }
        val importWords = UiText.ph(Placeholder.IMPORT_PASSWORDS).shown()
        window(1600, 1000) { w ->
            // First what the stop must take away is offered, so its absence later is not a blind check.
            assertTrue(adds.any { w.offered(it) }, "before the stop the list offers Add: ${w.offeredNames()}")
            assertTrue(w.offered(importWords), "before the stop Import ($importWords) is offered: ${w.offeredNames()}")
            w.open("Google")
            w.settle("Google's page") { googlePage(it) }
            assertTrue(w.offered(edit), "before the stop Google's page offers Edit: ${w.offeredNames()}")
            assertNotNull(w.api.fakeContent, "the vault is open").stopServer()
            w.settle("the window after the server stopped") { true }
            val offered = w.offeredNames()
            val left = offered.filter { it in adds || it == importWords || it == edit || it.startsWith(NEW) }
            assertTrue(left.isEmpty(), "with the server stopped nothing that saves is offered in either pane: $left; offered: $offered")
        }
    }

    @Test
    fun downKeepsTheSelectedRowInsideTheListPaneAsItMovesPastTheRowsInView() {
        window(1100, 800) { w ->
            val before = w.selectedRows().map { it.name }.toSet()
            val pane = w.bounds(LIST_PANE)
            if (pane == null) {
                w.press(Key.DirectionDown)
                w.settle("one Down with no list pane") { true }
                fail("at 1100 x 800 no list pane is drawn (no node tagged $LIST_PANE); after one Down the selected row is ${w.selectedRows().firstOrNull { it.name !in before }?.name}; drawn: ${w.shown()}")
            }
            val inView = w.rows().filter { it.wholeInside(pane) }.map { it.name }.toSet()
            // The frame takes no focus by itself: a person gives it the focus with Tab before the keys.
            w.tabToTheFrame()
            var last: String? = null
            var presses = 0
            while (true) {
                assertTrue(presses < 40, "Down never moved the selection past the rows first in view ($inView)")
                w.press(Key.DirectionDown)
                presses++
                w.settle("Down number $presses moving the selection on from $last") {
                    w.selectedRows().firstOrNull { r -> r.name !in before }?.name.let { it != null && it != last }
                }
                val row = assertNotNull(w.selectedRows().firstOrNull { it.name !in before })
                val now = assertNotNull(w.bounds(LIST_PANE), "the list pane is still drawn")
                assertTrue(row.wholeInside(now), "after Down number $presses the selected row, ${row.name}, is drawn whole inside the list pane $now: ${row.bounds}, ${row.fullHeight} high")
                last = row.name
                if (row.name !in inView) break
            }
            assertTrue(presses >= 2, "the selection passed the rows in view ($inView) only after more than one Down: $presses")
        }
    }

    /**
     * Reaches the screen [end] leads to after the first saved login's password was shown, and checks it draws no line of
     * any saved login: no name, user name, web address or password.
     */
    private fun noItemLineLeft(what: String, end: (TwoPaneSafetyWindow) -> Unit, ended: (List<String>) -> Boolean) {
        window(1600, 1000, SEEDED) { w ->
            openFirstAndShowItsPassword(w)
            end(w)
            w.settle("$what after $FIRST's password was shown", ended)
            val lines = w.shown()
            val left = lines.filter { line -> ITEM_WORDS.any { it in line } }
            assertTrue(left.isEmpty(), "after $what no line of an item is drawn: $left; drawn: $lines")
        }
    }

    private fun openFirstAndShowItsPassword(w: TwoPaneSafetyWindow) {
        w.open(FIRST)
        w.settle("$FIRST's page") { l -> FIRST in l && edit in l && l.any { FIRST_USER in it } }
        val eye = assertNotNull(w.eyes().firstOrNull { it.startsWith(SHOW) }, "$FIRST's page offers Show on its password: ${w.eyes()}")
        w.open(eye)
        // A Show asks for the master password first (outside the grace a yes opens): the ask is answered yes at once,
        // before the window draws it, as the item pictures answer theirs.
        val asked = w.api.snapshot.ask is AskState.Asking
        if (asked) {
            w.api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            w.model.onSnapshot(w.api.snapshot)
        }
        w.settle("$FIRST's password shown (asked first: $asked; the ask after the answer: ${w.api.snapshot.ask})") { l -> l.any { FIRST_PASSWORD in it } }
    }

    private fun googlePage(lines: List<String>) = "Google" in lines && edit in lines && lines.any { EMAIL in it }

    /**
     * A window of [width] x [height] pixels with its list drawn, handed to [body], then closed. It holds the [seeded]
     * logins in a signed-in account's personal vault, or the demo vault when none are given.
     */
    private fun <T> window(width: Int, height: Int, seeded: List<LoginInput>? = null, body: (TwoPaneSafetyWindow) -> T): T {
        val w = TwoPaneSafetyWindow(width, height, seeded)
        val names = if (seeded == null) listOf("Amazon", "Google") else listOf(FIRST, SECOND, THIRD)
        try {
            w.settle("the vault list") { l -> names.all { it in l } }
            return body(w)
        } finally {
            w.close()
        }
    }

    private fun words(name: String): String = UiText.ph(assertNotNull(Placeholder.entries.firstOrNull { it.name == name }, "the key $name")).shown()

    private companion object {
        /** The user name on the demo vault's Google login, which the server-stop case opens. */
        const val EMAIL = "jordan@example.com"

        /** The three logins the lock, sign-out and hide cases save: names, user names and passwords, each found nowhere else. */
        const val FIRST = "Book club"
        const val FIRST_USER = "reader-book-17"
        const val FIRST_PASSWORD = "Seed-Book-Lantern-Quartz-58"
        const val SECOND = "Water and power"
        const val SECOND_USER = "payer-water-24"
        const val SECOND_PASSWORD = "Seed-Water-Pinecone-Harbor-24"
        const val THIRD = "Garden shop"
        const val THIRD_USER = "grower-garden-31"
        const val THIRD_PASSWORD = "Seed-Garden-Meadow-Ember-31"
        val SEEDED = listOf(
            LoginInput(FIRST, FIRST_USER, FIRST_PASSWORD, listOf("https://club.example"), "", "", false),
            LoginInput(SECOND, SECOND_USER, SECOND_PASSWORD, listOf("https://water.example"), "", "", false),
            LoginInput(THIRD, THIRD_USER, THIRD_PASSWORD, listOf("https://garden.example"), "", "", false),
        )
        val ITEM_WORDS = listOf(
            FIRST, SECOND, THIRD, FIRST_USER, SECOND_USER, THIRD_USER, FIRST_PASSWORD, SECOND_PASSWORD, THIRD_PASSWORD,
            "club.example", "water.example", "garden.example",
        )

        const val LIST_PANE = "vault-list-pane"

        /** The start of an eye button's name while its value is hidden ("Show Password"). */
        val SHOW = UiText.ph(Placeholder.SHOW_FIELD_NAMED, "").shown().trim() + " "

        /** The start of a new item's name ("New login"). */
        val NEW = UiText.ph(Placeholder.ITEM_NEW, "").shown().trim() + " "
    }
}

/**
 * A signed-in account whose personal vault holds [logins], saved and synced before any window opens, as the item
 * pictures build theirs: its ask takes [FakeScenes.PASSWORD].
 */
private fun signedInWith(logins: List<LoginInput>): FakeDesktopAppApi {
    val api = FakeScenes.desktopAt(FakeScene.VAULTS)
    val content = assertNotNull(api.fakeContent, "the vault is open")
    runBlocking {
        for (login in logins) content.saveLogin(null, login, FakeVaultContent.PERSONAL_VAULT_ID)
        content.syncQuietly()
    }
    return api
}

/**
 * The vault window, drawn off screen in the light theme at [widthPx] x [heightPx] pixels, built as the look pictures
 * build theirs, with its fake app interface at hand so a case can stop the server or answer a question. It holds the
 * [seeded] logins in a signed-in account (see [signedInWith]), or the demo vault when none are given.
 */
private class TwoPaneSafetyWindow(private val widthPx: Int, private val heightPx: Int, seeded: List<LoginInput>?) {
    val api: FakeDesktopAppApi = if (seeded == null) FakeDesktopAppApi().also { DemoVault.build(it) } else signedInWith(seeded)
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
            AndvariDesktopTheme(ThemeMode.Light) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } }
        }
    }

    /** A clickable line of the window: its first words, where it is drawn (clipped to what shows) and its whole height. */
    class Row(val name: String, val bounds: Rect, val fullHeight: Int) {
        /** Drawn whole, not cut by the list's edge, within [pane] (1 pixel of slack). */
        fun wholeInside(pane: Rect): Boolean =
            bounds.height > 0f && bounds.height >= fullHeight - 1f &&
                bounds.top >= pane.top - 1f && bounds.bottom <= pane.bottom + 1f &&
                bounds.left >= pane.left - 1f && bounds.right <= pane.right + 1f
    }

    fun frames() = repeat(4) {
        t += 50_000_000L
        surface.canvas.clear(0)
        scene.render(surface.canvas.asComposeCanvas(), t)
    }

    private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

    /** Every line of text inside the window now, top first. */
    fun shown(): List<String> = nodes(merged = false)
        .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < heightPx && b.bottom > 0f } }
        .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top to it } }
        .sortedBy { it.first }
        .map { it.second }

    /** Where the node tagged [tag] lies in the window; null while no node has that tag. */
    fun bounds(tag: String): Rect? =
        nodes(merged = false).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }?.boundsInRoot

    /** The words and names of everything a click would act on now: clickable and not disabled. */
    fun offeredNames(): List<String> = nodes(merged = true)
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.config.getOrNull(SemanticsProperties.Disabled) == null }
        .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    fun offered(name: String): Boolean = name in offeredNames()

    /** The names of the eye buttons now drawn ("Show Password" while hidden, "Hide Password" while shown). */
    fun eyes(): List<String> {
        val hide = UiText.ph(Placeholder.HIDE_FIELD_NAMED, "").shown().trim() + " "
        val show = UiText.ph(Placeholder.SHOW_FIELD_NAMED, "").shown().trim() + " "
        return nodes(merged = true)
            .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .filter { it.startsWith(show) || it.startsWith(hide) }
    }

    /** Every clickable line with words, top first. */
    fun rows(): List<Row> = nodes(merged = true)
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.let { Row(it.text, n.boundsInRoot, n.size.height) } }
        .sortedBy { it.bounds.top }

    /** The clickable lines that report themselves selected. */
    fun selectedRows(): List<Row> = nodes(merged = true)
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.config.getOrNull(SemanticsProperties.Selected) == true }
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.let { Row(it.text, n.boundsInRoot, n.size.height) } }

    /** Opens what shows [name], as a click on it does: the row or button whose words are [name], else the icon it names. */
    fun open(name: String) {
        val clickable = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        val target = clickable.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } }
            ?: clickable.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == name } }
        assertNotNull(assertNotNull(target, "something to click that shows $name").config[SemanticsActions.OnClick].action).invoke()
    }

    /** Types [text] into the field labelled [label] through its SetText action (the last field drawn when none is). */
    fun enter(label: String, text: String) {
        val fields = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.SetText) != null }
        val field = fields.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { label in it.text } } ?: fields.lastOrNull()
        assertNotNull(assertNotNull(field, "a field for $label, among ${fields.size} text fields").config[SemanticsActions.SetText].action).invoke(AnnotatedString(text))
    }

    /** Presses [key]: a key down and a key up sent to the scene. What it changed is read only after [settle]. */
    fun press(key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
    }

    /**
     * Gives the vault page's two-pane frame the focus as a person does from the keyboard, with Tab: it is the stop in the
     * Tab order where no line reports the focus (the frame has no line of its own), reached after the toolbar's.
     */
    fun tabToTheFrame() {
        repeat(60) {
            press(Key.Tab)
            frames()
            if (nodes(merged = false).none { it.config.getOrNull(SemanticsProperties.Focused) == true }) return
        }
        fail("Tab never gave the two-pane frame the focus in 60 presses")
    }

    /** Waits until the window draws what a change made. */
    fun settle(what: String, ready: (List<String>) -> Boolean) =
        Settle.screen(what, { frames() }, { shown() }, { scene.hasInvalidations() }, ready)

    fun close() = scene.close()

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
}
