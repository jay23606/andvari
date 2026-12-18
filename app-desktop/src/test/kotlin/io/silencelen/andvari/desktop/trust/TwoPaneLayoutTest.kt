package io.silencelen.andvari.desktop.trust

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.desktop.ThemeMode
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The vault page in a window 1024 dp wide or more shows two panes side by side: the list, 400 dp wide, and the item, in a
 * frame of at most 1280 dp, centred, with 24 dp margins. The item pane shows the selected item with no Back link; with
 * nothing selected, one line asking for an item, and only while the list shows an item; the editor and an item's
 * earlier versions open in it. Down and Up move the selection, Enter opens the selected item's editor and Esc leaves it.
 * Settings, Sharing, password health and the trash take one centred column of at most 840 dp. Below 1024 dp an opened
 * item still stands in place of the list. Drawn from the demo vault in a [LookWindow], one dp to a pixel.
 */
class TwoPaneLayoutTest {
    private val back = UiText.ph(Placeholder.BACK).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val history = UiText.ph(Placeholder.HISTORY).shown()

    @Test
    fun atAWideWindowOpeningGoogleFromItsRowShowsItsPageAndKeepsTheListBesideIt() {
        window(1600, 1000) { w ->
            w.open("Google")
            w.settle("the Google login's page") { googlePage(it) }
            val lines = lines(w, 1000)
            assertTrue(lines.any { it.second == "Amazon" }, "the list stays beside the opened login, Amazon still drawn: ${texts(lines)}")
            val list = listPane(w)
            val item = itemPane(w)
            val inItem = lines.filter { it.first.center in item }
            assertTrue(inItem.any { it.second == "Google" } && inItem.any { it.second == edit }, "the login's page is drawn in the item pane: ${texts(inItem)}")
            val over = inItem.filter { it.first.left < list.right - 1f }.map { "${it.second} at x ${it.first.left}" }
            assertTrue(over.isEmpty(), "every line of the item lies right of the list pane, whose right edge is at x ${list.right}: $over")
        }
    }

    @Test
    fun atAWideWindowTheListPaneIs400WideAndTheFrameIsCentredWithItsMargins() {
        for ((width, height, listLeft, itemRight) in listOf(PaneFrame(1600, 1000, 160f, 1440f), PaneFrame(1100, 800, 24f, 1076f))) {
            window(width, height) { w ->
                val list = listPane(w)
                val item = itemPane(w)
                assertTrue(abs(list.width - 400f) <= 1f, "at ${width}x$height the list pane is 400 wide: ${list.width}")
                assertTrue(abs(list.left - listLeft) <= 1f, "at ${width}x$height the list pane starts at x $listLeft: ${list.left}")
                assertTrue(abs(item.right - itemRight) <= 1f, "at ${width}x$height the item pane ends at x $itemRight: ${item.right}")
            }
        }
    }

    @Test
    fun atAWideWindowAnOpenItemHasNoBackLink() {
        window(1600, 1000) { w ->
            w.open("Google")
            w.settle("the Google login's page") { googlePage(it) }
            val lines = texts(lines(w, 1000))
            assertTrue(back !in lines, "the item pane has no Back link ($back) while an item is open: $lines")
        }
    }

    @Test
    fun atAWideWindowWithNothingSelectedTheItemPaneAsksForAnItemAndWithAnEmptyListDrawsNoLine() {
        window(1600, 1000) { w ->
            val entry = assertNotNull(
                Placeholder.entries.firstOrNull { it.name == "ITEM_PANE_EMPTY" },
                "the item pane has its line for nothing selected (Placeholder.ITEM_PANE_EMPTY)",
            )
            val words = UiText.ph(entry).shown()
            val pane = itemPane(w)
            val chosen = lines(w, 1000).filter { it.first.center in pane }
            assertTrue(chosen.any { it.second == words }, "with nothing selected the item pane says \"$words\": ${texts(chosen)}")
            w.type("zzqqxx")
            w.settle("the list after a search with no match") { "Amazon" !in it && "Google" !in it }
            val empty = lines(w, 1000).filter { it.first.center in pane }
            assertTrue(empty.isEmpty(), "while the list shows nothing the item pane draws no line: ${texts(empty)}")
        }
    }

    @Test
    fun atAWideWindowDownAndUpMoveTheSelectionEnterOpensTheEditorAndEscLeavesIt() {
        window(1600, 1000) { w ->
            val rows = rowNames(w)
            assertTrue(rows.size >= 2, "the list shows two rows at least: $rows")
            val (first, second) = rows
            // The frame takes no focus by itself: a person gives it the focus with Tab before the keys.
            tabToTheFrame(w)
            w.press(Key.DirectionDown)
            w.settle("Down selecting the first row, $first, and showing its page") { shownTwice(it, first) && edit in it }
            assertTrue(selected(w, first) && !selected(w, second), "the first row, $first, reports itself selected")
            w.press(Key.DirectionDown)
            w.settle("Down again selecting the second row, $second, and showing its page") { shownTwice(it, second) && !shownTwice(it, first) }
            assertTrue(selected(w, second) && !selected(w, first), "the second row, $second, reports itself selected and the first no longer")
            w.press(Key.DirectionUp)
            w.settle("Up selecting the first row, $first, again") { shownTwice(it, first) && !shownTwice(it, second) }
            assertTrue(selected(w, first) && !selected(w, second), "the first row, $first, reports itself selected again")
            w.press(Key.Enter)
            w.settle("Enter opening the editor of $first") { save in it }
            val editing = lines(w, 1000)
            val list = listPane(w)
            assertTrue(editing.any { it.second == second }, "the list stays drawn beside the editor: ${texts(editing)}")
            val saves = editing.filter { it.second == save }
            assertTrue(saves.all { it.first.left >= list.right - 1f }, "the editor opens in the item pane, right of the list pane at x ${list.right}: ${saves.map { it.first }}")
            w.press(Key.Escape)
            // Esc does what the editor's Cancel does: it asks before leaving, and the question's yes leaves.
            val leave = UiText.ph(Placeholder.EDITOR_DISCARD).shown()
            w.settle("Esc asking before it leaves the editor") { leave in it }
            w.open(leave)
            w.settle("Esc leaving the editor") { save !in it }
            assertTrue(second in texts(lines(w, 1000)), "the list stays drawn after the editor is left")
        }
    }

    @Test
    fun justNarrowerThanTwoPanesNeedOpeningGoogleStillReplacesTheListAndOffersBack() {
        window(1023, 800) { w ->
            w.open("Google")
            w.settle("the Google login's page") { googlePage(it) }
            val lines = texts(lines(w, 800))
            assertTrue("Amazon" !in lines, "at 1023 wide the opened login stands in place of the list: $lines")
            assertTrue(back in lines, "at 1023 wide the opened login offers Back ($back): $lines")
        }
    }

    @Test
    fun atAWideWindowSettingsAndSharingDrawTheirPageInOneCentredColumnOfAtMost840() {
        for (page in listOf(Placeholder.SETTINGS, Placeholder.SHARING)) {
            val words = UiText.ph(page).shown()
            window(1600, 1000) { w ->
                w.open(words)
                w.settle("the $words page") { words in it && "Amazon" !in it }
                assertCentredColumn(w, 1600, words)
            }
        }
    }

    @Test
    fun atAWideWindowPasswordHealthTakesTheSameCentredColumn() {
        val health = UiText.ph(Placeholder.HEALTH).shown()
        window(1600, 1000) { w ->
            w.open(health)
            w.settle("password health") { health in it }
            assertCentredColumn(w, 1600, health)
        }
    }

    @Test
    fun atAWideWindowGooglesEarlierVersionsOpenInTheItemPaneBesideTheList() {
        window(1600, 1000) { w ->
            w.open("Google")
            w.settle("the Google login's page") { googlePage(it) }
            w.open(history)
            w.settle("Google's earlier versions") { history in it && edit !in it }
            val lines = lines(w, 1000)
            assertTrue(lines.any { it.second == "Amazon" }, "the list stays drawn beside Google's earlier versions: ${texts(lines)}")
            val list = listPane(w)
            val title = lines.filter { it.second == history }
            assertTrue(
                title.isNotEmpty() && title.all { it.first.left >= list.right - 1f },
                "Google's earlier versions are drawn in the item pane, right of the list pane at x ${list.right}: ${title.map { it.first }}",
            )
        }
    }

    @Test
    fun atAWideWindowTheTrashTakesTheCentredColumnAndImportAndExportGoTheSameWay() {
        // Import needs a file chosen in the system's dialog and an export is started from the backup card, so those two
        // are held to the trash's way by the source: the vault page draws all three from one block.
        val source = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultItemsScreens.kt").readText()
        val calls = listOf("-> TrashView(", "-> ImportView(", "-> ExportPanel(")
        assertTrue(sameBlock(source, calls), "the vault page draws the trash, Import and Export from one block, so they share its column: $calls")
        val trash = UiText.ph(Placeholder.TRASH).shown()
        window(1600, 1000) { w ->
            w.open(trash)
            w.settle("the trash") { trash in it && "Amazon" !in it }
            assertCentredColumn(w, 1600, trash)
        }
    }

    /** A demo vault window of [width] x [height] pixels with its list drawn, handed to [body], then closed. */
    private fun window(width: Int, height: Int, body: (LookWindow) -> Unit) {
        val w = LookWindow(ThemeMode.Light, width, height)
        try {
            w.settle("the vault list") { "Amazon" in it && "Google" in it }
            body(w)
        } finally {
            w.close()
        }
    }

    /** Google's page is drawn: its name, its email and the page's Edit button (the list's rows show the email too). */
    private fun googlePage(lines: List<String>) = "Google" in lines && edit in lines && lines.any { DemoVault.EMAIL in it }

    /** [page] is drawn in the page column: at most 840 wide and centred in a window [width] wide, within 1 dp. */
    private fun assertCentredColumn(w: LookWindow, width: Int, page: String) {
        val column = assertNotNull(w.bounds(PAGE_COLUMN), "$page is drawn in the page column (the node tagged $PAGE_COLUMN)")
        assertTrue(column.width <= 841f, "$page: the column is at most 840 wide: ${column.width}")
        assertTrue(abs(column.center.x - width / 2f) <= 1f, "$page: the column is centred: from x ${column.left} to x ${column.right}")
    }
}

/** A window's size and where its list pane starts and its item pane ends, in pixels. */
private data class PaneFrame(val width: Int, val height: Int, val listLeft: Float, val itemRight: Float)

private const val LIST_PANE = "vault-list-pane"
private const val ITEM_PANE = "vault-item-pane"
private const val PAGE_COLUMN = "signed-in-page"

/** The demo vault's items the list shows first, by name. */
private val ROW_NAMES = listOf("Alarm code", "Amazon", "Disney+", "Everyday Visa", "GitHub", "Google", "Home Wi-Fi", "Netflix", "PayPal", "Spotify")

private fun listPane(w: LookWindow): Rect = assertNotNull(w.bounds(LIST_PANE), "the list pane is drawn (the node tagged $LIST_PANE)")

private fun itemPane(w: LookWindow): Rect = assertNotNull(w.bounds(ITEM_PANE), "the item pane is drawn (the node tagged $ITEM_PANE)")

/** Every line of text drawn inside a window [height] pixels high, with where it lies. */
private fun lines(w: LookWindow, height: Int): List<Pair<Rect, String>> = w.nodes(merged = false)
    .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < height && b.bottom > 0f } }
    .mapNotNull { n ->
        val text = (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }
        if (text.isBlank()) null else n.boundsInRoot to text
    }

private fun texts(lines: List<Pair<Rect, String>>): List<String> = lines.map { it.second }

private fun shownTwice(lines: List<String>, name: String) = lines.count { it == name } >= 2

/** The names of the list's rows, top first. */
private fun rowNames(w: LookWindow): List<String> = w.nodes(merged = true)
    .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
    .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.firstOrNull { it in ROW_NAMES }?.let { n.boundsInRoot.top to it } }
    .sortedBy { it.first }
    .map { it.second }

/** The list's row that shows [name] reports itself selected. */
private fun selected(w: LookWindow, name: String): Boolean = w.nodes(merged = true).any { n ->
    n.config.getOrNull(SemanticsActions.OnClick) != null &&
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } &&
        n.config.getOrNull(SemanticsProperties.Selected) == true
}

/**
 * Gives the vault page's two-pane frame the focus as a person does from the keyboard, with Tab: it is the stop in the Tab
 * order where no line reports the focus (the frame has no line of its own), reached after the toolbar's.
 */
private fun tabToTheFrame(w: LookWindow) {
    repeat(60) {
        w.press(Key.Tab)
        w.frames()
        if (w.nodes(merged = false).none { it.config.getOrNull(SemanticsProperties.Focused) == true }) return
    }
    kotlin.test.fail("Tab never gave the two-pane frame the focus in 60 presses")
}

/**
 * Each of [calls] is in [source], and the first place of each lies in one block: the braces between them balance and
 * never close the block the first one is in.
 */
private fun sameBlock(source: String, calls: List<String>): Boolean {
    val at = calls.map { source.indexOf(it) }
    if (at.any { it < 0 }) return false
    var depth = 0
    for (i in at.minOf { it } until at.maxOf { it }) {
        when (source[i]) {
            '{' -> depth++
            '}' -> depth--
        }
        if (depth < 0 || (i + 1 in at && depth != 0)) return false
    }
    return true
}
