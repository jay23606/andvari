package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.Bed
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.showing
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The generate offer's words and the lock's words on the computer's drawn vault page, byte for byte, each under its
 * condition and drawn both ways. The saved-first line only after the offer's save reached the server; the site step
 * alone only after a save that waits on this computer, under the content's own waiting notice; neither after a failed
 * save, which leaves the login's editor open with the new password. At the next unlock the content's lock notice draws
 * the edit's line (the item named) and the new item's line, for one or more; nothing where no lock cut an editor.
 * The failed offer's own line stands at the editor's top, above Cancel and the title, the first line to be said and the
 * first stop of the focus walk, never taking the focus by itself; a Save pressed in the editor that fails says so right
 * above Save.
 * Drawn over the fake content with the editor rig ([EditorGenerateRig]).
 */
class GenerateOfferWordsOnTheComputerTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()

    /** The vault page drawn over a fresh bed after [before] set it up; [block] reads it, and the drawing is closed after. */
    private fun <T> drawn(offerOpen: Boolean, before: (Bed) -> Unit, block: (Bed, RestoreTestKit.Drawn) -> T): T {
        val bed = Bed(offerOpen)
        before(bed)
        val d = RestoreTestKit.Drawn { VaultItemsSection(EditorGenerateRig.model(bed.fake)) }
        try {
            return block(bed, d)
        } finally {
            d.close()
        }
    }

    /** The offer pressed on the drawn health page, after [before] set the pretend server up; the drawn lines once [until] shows. */
    private fun offerPressed(until: String, before: (Bed) -> Unit = {}): Pair<Bed, List<String>> = drawn(true, before) { bed, d ->
        assertTrue(newPassword in showing(d, newPassword), "control: the offer is on show: ${d.lines()}")
        assertTrue(d.press(newPassword), "the offer takes the press")
        bed to showing(d, until)
    }

    @Test
    fun theSavedFirstLineFollowsASaveThatReachedTheServerAndNoOther() {
        val (_, up) = offerPressed(SAVED_SITE_STEP)
        val (_, waits) = offerPressed(SITE_STEP) { it.fake.setOffline(true) }
        val (_, failed) = offerPressed(save) { it.fake.failNextWith(ItemFailure.Refused("forbidden", 403)) }
        assertTrue(SAVED_SITE_STEP in up, "a save that reached the server: the saved-first line: $up")
        assertFalse(SITE_STEP in up, "and not the waiting save's site step: $up")
        assertFalse(SAVED_SITE_STEP in waits, "a save that waits: never the saved-first line: $waits")
        assertFalse(SAVED_SITE_STEP in failed, "a failed save: never the saved-first line: $failed")
    }

    @Test
    fun theSiteStepAloneFollowsTheContentsWaitingNoticeAndNothingElse() {
        val (bed, waits) = offerPressed(SITE_STEP) { it.fake.setOffline(true) }
        val notice = assertNotNull(bed.fake.state.notice, "control: the content says the save waits")
        val at = waits.indexOf(notice)
        assertTrue(at >= 0, "the content's waiting notice is drawn: $waits")
        assertTrue(waits.indexOf(SITE_STEP) > at, "the site step under it: $waits")
        val (_, failed) = offerPressed(save) { it.fake.failNextWith(ItemFailure.Refused("forbidden", 403)) }
        assertFalse(SITE_STEP in failed, "a failed save: never the site step: $failed")
        assertTrue(save in failed, "a failed save leaves the login's editor open, holding the new password: $failed")
    }

    @Test
    fun aLockThatCutAnEditIsSaidNamingTheItemAndNothingIsSaidWithoutOne() {
        val cut = drawn(false, { it.fake.raiseLockCut(LockCutKind.EDIT, "Bank", "", 0, 1) }) { _, d -> showing(d, editCut("Bank")) }
        val none = drawn(false, {}) { _, d -> showing(d, "Bank") }
        assertTrue(editCut("Bank") in cut, "the edit's line names the item: $cut")
        assertFalse(none.any { it.startsWith("andvari locked while you were") }, "nothing cut, nothing said: $none")
    }

    @Test
    fun aLockThatCutANewItemIsSaidWithoutAName() {
        val one = drawn(false, { it.fake.raiseLockCut(LockCutKind.ADDING, "", "", 0, 1) }) { _, d -> showing(d, NEW_ITEM_CUT) }
        val two = drawn(false, { it.fake.raiseLockCut(LockCutKind.ADDING, "", "", 0, 2) }) { _, d -> showing(d, NEW_ITEMS_CUT_TWO) }
        assertTrue(NEW_ITEM_CUT in one, "one new item's line: $one")
        assertTrue(NEW_ITEMS_CUT_TWO in two, "the line for two new items: $two")
        assertFalse(NEW_ITEM_CUT in two, "never the one new item's line for two: $two")
    }

    /**
     * The vault page over [m] in a focused window, read top to bottom with each line's live region and whether it is a
     * stop of the focus walk; the focus walk itself is kept in [log]. Pressed through each node's own click.
     */
    @OptIn(InternalComposeUiApi::class)
    private class Window(m: TrustModel, val log: MutableList<String> = ArrayList()) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val focused = object : WindowInfo {
            override val isWindowFocused: Boolean = true
        }
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(900, 4000), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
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
        private val surface = SkiaSurface.makeRasterN32Premul(900, 4000)
        private var t = 0L

        init {
            scene.setContent {
                CompositionLocalProvider(LocalFocusLog provides log, LocalWindowInfo provides focused) {
                    MaterialTheme { Surface { Column { VaultItemsSection(m) } } }
                }
            }
            frames()
        }

        fun frames() {
            Settle.windowThread("GenerateOfferWordsOnTheComputerTest.Window")
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
        }

        private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
            .sortedBy { it.boundsInRoot.top }

        private fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

        private fun withText(text: String): SemanticsNode? = nodes().lastOrNull { textOf(it) == text }

        /** The texts drawn now, top to bottom. */
        fun lines(): List<String> {
            frames()
            return nodes().mapNotNull(::textOf)
        }

        /** The live region the text [text] is drawn in (on it or around it); null for none. */
        fun liveRegionOf(text: String): LiveRegionMode? {
            frames()
            var n = withText(text)
            while (n != null) {
                n.config.getOrNull(SemanticsProperties.LiveRegion)?.let { return it }
                n = n.parent
            }
            return null
        }

        /** The texts drawn in a live region, top to bottom. */
        fun liveLines(): List<String> {
            frames()
            return nodes().mapNotNull { n -> textOf(n)?.takeIf { liveAround(n) } }
        }

        private fun liveAround(node: SemanticsNode): Boolean {
            var n: SemanticsNode? = node
            while (n != null) {
                if (n.config.getOrNull(SemanticsProperties.LiveRegion) != null) return true
                n = n.parent
            }
            return false
        }

        /** Whether the text [text] is drawn in a stop of the focus walk; null when it is not drawn. */
        fun focusStop(text: String): Boolean? {
            frames()
            var at: SemanticsNode? = withText(text) ?: return null
            while (at != null) {
                if (at.config.contains(SemanticsProperties.Focused)) return true
                at = at.parent
            }
            return false
        }

        /** Whether the text [text] is drawn in what holds the focus now. */
        fun holdsFocus(text: String): Boolean {
            frames()
            var n = withText(text)
            while (n != null) {
                if (n.config.getOrNull(SemanticsProperties.Focused) == true) return true
                n = n.parent
            }
            return false
        }

        fun press(text: String): Boolean {
            frames()
            var n: SemanticsNode? = withText(text) ?: return false
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { frames() }
                n = n.parent
            }
            return false
        }

        fun close() = scene.close()
    }

    /** The sentence the [i]th login save the screen asked for answered with: it must have failed. */
    private fun failureOf(w: EditorGenerateRig.Watched, i: Int): String = when (val r = w.saves.getOrNull(i)?.result) {
        is ActionResult.Failed -> r.message
        is ActionResult.NotDone -> r.message ?: fail("control: save $i says why: $r")
        else -> fail("control: save $i failed: $r")
    }

    private val cancel = UiText.ph(Placeholder.EDITOR_CANCEL).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()

    /** The window over [bed], the content watched as the screen sees it ([w]); [block] reads it, and it is closed after. */
    private fun <T> window(bed: Bed, block: (EditorGenerateRig.Watched, Window) -> T): T {
        val w = EditorGenerateRig.Watched(bed.fake, ArrayList())
        val win = Window(EditorGenerateRig.model(w))
        try {
            return block(w, win)
        } finally {
            win.close()
        }
    }

    /** The offer pressed on the drawn health page, its save failing; [block] reads the login's editor it opens. */
    private fun <T> offerFailed(block: (Bed, EditorGenerateRig.Watched, Window) -> T): T {
        val bed = Bed(offerOpen = true)
        bed.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        return window(bed) { w, win ->
            assertTrue(win.press(newPassword), "the offer takes the press: ${win.lines()}")
            var n = 0
            while (save !in win.lines() && n++ < 20) win.frames()
            assertTrue(save in win.lines(), "control: the login's editor is open: ${win.lines()}")
            block(bed, w, win)
        }
    }

    @Test
    fun aFailedOffersLineStandsAtTheEditorsTopAboveCancelAndTheTitleAndIsSaidFirst() {
        offerFailed { bed, w, win ->
            val failure = failureOf(w, 0)
            val lines = win.lines()
            val title = itemEditorTitle(bed.bank, "login").shown()
            val at = lines.indexOf(failure)
            assertTrue(at >= 0, "the offer's failure is drawn: $lines")
            assertEquals(1, lines.count { it == failure }, "once, not also above Save: $lines")
            assertTrue(at < lines.indexOf(cancel), "above Cancel: $lines")
            assertTrue(lines.indexOf(cancel) < lines.indexOf(title), "control: Cancel, then the title: $lines")
            assertEquals(LiveRegionMode.Assertive, win.liveRegionOf(failure), "marked to be said at once, as the error bar")
            assertEquals(failure, win.liveLines().firstOrNull(), "the first line to be said: ${win.liveLines()}")
            // Reached first by the focus walk, before Cancel, and never focused by itself.
            assertEquals(true, win.focusStop(failure), "the line is a stop of the focus walk")
            assertFalse(win.holdsFocus(failure), "it does not take the focus by itself")
            assertFalse(failure in win.log, "nothing moved the focus to it: ${win.log}")
        }
    }

    @Test
    fun aSavePressedInTheEditorThatFailsSaysSoAboveSaveAndTheOffersLineStays() {
        offerFailed { bed, w, win ->
            val offer = failureOf(w, 0)
            bed.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
            assertTrue(win.press(save), "Save takes the press")
            val again = failureOf(w, 1)
            val lines = win.lines()
            assertTrue(lines.indexOf(offer) in 0 until lines.indexOf(cancel), "the offer's line stays at the top: $lines")
            assertEquals(again, lines[lines.lastIndexOf(save) - 1], "the Save's own failure stands right above Save: $lines")
        }
    }

    @Test
    fun aFailedSaveInAnEditorOpenedByEditIsSaidAboveSaveAndNothingAtTheTop() {
        val bed = Bed(offerOpen = false)
        window(bed) { w, win ->
            assertTrue(win.press("Bank"), "the login's row opens it: ${win.lines()}")
            assertTrue(win.press(edit), "Edit takes the press: ${win.lines()}")
            assertTrue(save in win.lines(), "control: the login's editor is open: ${win.lines()}")
            bed.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
            assertTrue(win.press(save), "Save takes the press")
            val failure = failureOf(w, 0)
            val lines = win.lines()
            assertEquals(lines.lastIndexOf(save) - 1, lines.indexOf(failure), "the failure stands right above Save: $lines")
            assertEquals(1, lines.count { it == failure }, "once: $lines")
            assertTrue(lines.indexOf(failure) > lines.indexOf(cancel), "never at the top: $lines")
        }
    }

    private companion object {
        const val SAVED_SITE_STEP = "The new password is saved. Now change it on the site. If the site doesn't take it, the old one is in this item's earlier versions."
        const val NEW_ITEM_CUT = "andvari locked while you were adding an item, so it wasn't saved."
        const val NEW_ITEMS_CUT_TWO = "andvari locked while you were adding 2 items, so they weren't saved."
        const val SITE_STEP = "Now change it on the site."

        fun editCut(name: String) = "andvari locked while you were editing ${Char(0x201C)}$name${Char(0x201D)}, so the changes you hadn't saved weren't kept."
    }
}
