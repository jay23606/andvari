package io.silencelen.andvari.app.trust

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.EditorGenerateRig.Bed
import io.silencelen.andvari.app.trust.EditorGenerateRig.OnScreen
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.client.items.ItemFailure
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The generate offer's words and the lock's words on the phone's drawn vault screens, byte for byte, each under its
 * condition and drawn both ways. The saved-first line only after the offer's save reached the server; the site step
 * alone only after a save that waits on this device, under the content's own waiting notice; neither after a failed
 * save, which leaves the login's editor open with the new password. At the next unlock the content's lock notice draws
 * the edit's line (the item named) and the new item's line, for one or more; nothing where no lock cut an editor.
 * The failed offer's own line stands at the editor's top, above Cancel and the title, and is the first thing said; a
 * Save pressed in the editor that fails says so right above Save.
 * Drawn over the fake content with the editor rig ([EditorGenerateRig]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class GenerateOfferWordsOnThePhoneTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()

    /** The offer pressed on the drawn health page, after [before] set the pretend server up; the drawn lines after it. */
    private fun offerPressed(before: (Bed) -> Unit = {}): Pair<Bed, List<String>> {
        val bed = Bed(offerOpen = true)
        before(bed)
        val screen = OnScreen(EditorGenerateRig.model(bed.fake), null)
        assertTrue(screen.press(newPassword), "the offer takes the press")
        return bed to screen.lines()
    }

    /** The vault drawn over a fresh bed after [cut] raised what a lock cut short (nothing raised: the bed as it is). */
    private fun drawnAfter(cut: (Bed) -> Unit): List<String> {
        val bed = Bed(offerOpen = false)
        cut(bed)
        return OnScreen(EditorGenerateRig.model(bed.fake), null).lines()
    }

    @Test
    fun theSavedFirstLineFollowsASaveThatReachedTheServerAndNoOther() {
        val (_, up) = offerPressed()
        val (_, waits) = offerPressed { it.fake.setOffline(true) }
        val (_, failed) = offerPressed { it.fake.failNextWith(ItemFailure.Refused("forbidden", 403)) }
        assertTrue(SAVED_SITE_STEP in up, "a save that reached the server: the saved-first line: $up")
        assertFalse(SITE_STEP in up, "and not the waiting save's site step: $up")
        assertFalse(SAVED_SITE_STEP in waits, "a save that waits: never the saved-first line: $waits")
        assertFalse(SAVED_SITE_STEP in failed, "a failed save: never the saved-first line: $failed")
    }

    @Test
    fun theSiteStepAloneFollowsTheContentsWaitingNoticeAndNothingElse() {
        val (bed, waits) = offerPressed { it.fake.setOffline(true) }
        val notice = assertNotNull(bed.fake.state.notice, "control: the content says the save waits")
        val at = waits.indexOf(notice)
        assertTrue(at >= 0, "the content's waiting notice is drawn: $waits")
        assertTrue(waits.indexOf(SITE_STEP) > at, "the site step under it: $waits")
        val (_, failed) = offerPressed { it.fake.failNextWith(ItemFailure.Refused("forbidden", 403)) }
        assertFalse(SITE_STEP in failed, "a failed save: never the site step: $failed")
        assertTrue(save in failed, "a failed save leaves the login's editor open, holding the new password: $failed")
    }

    @Test
    fun aLockThatCutAnEditIsSaidNamingTheItemAndNothingIsSaidWithoutOne() {
        val cut = drawnAfter { it.fake.raiseLockCut(LockCutKind.EDIT, "Bank", "", 0, 1) }
        val none = drawnAfter {}
        assertTrue(editCut("Bank") in cut, "the edit's line names the item: $cut")
        assertFalse(none.any { it.startsWith("andvari locked while you were") }, "nothing cut, nothing said: $none")
    }

    @Test
    fun aLockThatCutANewItemIsSaidWithoutAName() {
        val one = drawnAfter { it.fake.raiseLockCut(LockCutKind.ADDING, "", "", 0, 1) }
        val two = drawnAfter { it.fake.raiseLockCut(LockCutKind.ADDING, "", "", 0, 2) }
        assertTrue(NEW_ITEM_CUT in one, "one new item's line: $one")
        assertTrue(NEW_ITEMS_CUT_TWO in two, "the line for two new items: $two")
        assertFalse(NEW_ITEM_CUT in two, "never the one new item's line for two: $two")
    }

    /**
     * The vault section over [m], drawn in a phone's activity, opened on [first] (null: as the vault opens), read top to
     * bottom with each line's live region: what a screen reader says of itself as it appears. Pressed through each node's
     * own click.
     */
    private class Phone(m: TrustModel, first: FirstVaultView? = null) {
        private val activity: ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        init {
            activity.setContent {
                CompositionLocalProvider(LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity), LocalFirstVaultView provides first) {
                    AndvariTheme { Surface(Modifier.fillMaxSize()) { VaultItemsSection(m, header = {}) {} } }
                }
            }
            settle()
        }

        /** Lets the frames run, then lays the drawing out, as the phone does before it draws: a screen that came in meanwhile is placed. */
        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
        fun settle() {
            repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            roots(activity.window.decorView).forEach { it.measureAndLayoutForTest() }
            repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            roots(activity.window.decorView).forEach { it.measureAndLayoutForTest() }
        }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        /** The nodes laid out now, top to bottom. */
        private fun nodes(): List<SemanticsNode> = roots(activity.window.decorView).flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
            .sortedBy { it.boundsInRoot.top }

        private fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(ZWSP, "").trim().takeIf { it.isNotEmpty() }

        private fun textsUnder(n: SemanticsNode): List<String> = listOfNotNull(textOf(n)) + n.children.flatMap { textsUnder(it) }

        /** The texts drawn now, top to bottom. */
        fun lines(): List<String> = nodes().mapNotNull(::textOf)

        /** Each live region drawn now, top to bottom: its kind and the words in it. */
        fun live(): List<Pair<LiveRegionMode, String>> = nodes().mapNotNull { n ->
            n.config.getOrNull(SemanticsProperties.LiveRegion)?.let { it to textsUnder(n).joinToString(" ") }
        }

        fun press(text: String): Boolean {
            var n: SemanticsNode? = nodes().lastOrNull { textOf(it) == text.trim() } ?: return false
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { settle() }
                n = n.parent
            }
            return false
        }
    }

    /** The sentence the [i]th login save the screen asked for answered with: it must have failed. */
    private fun failureOf(w: EditorGenerateRig.Watched, i: Int): String = when (val r = w.saves.getOrNull(i)?.result) {
        is ActionResult.Failed -> r.message
        is ActionResult.NotDone -> r.message ?: fail("control: save $i says why: $r")
        else -> fail("control: save $i failed: $r")
    }

    private val cancel = UiText.ph(Placeholder.ITEM_CANCEL).shown()

    /** The drawn vault over [bed], the content watched as the screen sees it ([w]). */
    private class Open(val bed: Bed, val w: EditorGenerateRig.Watched, val phone: Phone)

    /** The offer pressed on the drawn health page, its save failing: the login's editor open. */
    private fun offerFailed(): Open {
        val bed = Bed(offerOpen = true)
        val w = EditorGenerateRig.Watched(bed.fake, ArrayList())
        bed.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        val phone = Phone(EditorGenerateRig.model(w))
        assertTrue(phone.press(newPassword), "the offer takes the press")
        assertTrue(save in phone.lines(), "control: the login's editor is open: ${phone.lines()}")
        return Open(bed, w, phone)
    }

    @Test
    fun aFailedOffersLineStandsAtTheEditorsTopUnderTheBarsTitleAndIsSaidFirst() {
        val o = offerFailed()
        val failure = failureOf(o.w, 0)
        val lines = o.phone.lines()
        val title = itemEditorTitle(o.bed.bank, "login").shown()
        val at = lines.indexOf(failure)
        assertTrue(at >= 0, "the offer's failure is drawn: $lines")
        assertEquals(1, lines.count { it == failure }, "once, not also above Save: $lines")
        assertTrue(at > 0 && lines[at - 1] == title, "at the editor's top: right under the page bar's title, the body's first line: $lines")
        assertTrue(cancel !in lines && lines.count { it == title } == 1, "control: no Cancel in the body, and the title drawn once, in the page bar: $lines")
        val live = o.phone.live()
        assertEquals(LiveRegionMode.Assertive to failure, live.firstOrNull(), "the first thing said as the editor opens, at once: $live")
    }

    @Test
    fun aSavePressedInTheEditorThatFailsSaysSoAboveSaveAndTheOffersLineStays() {
        val o = offerFailed()
        val offer = failureOf(o.w, 0)
        o.bed.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(o.phone.press(save), "Save takes the press")
        val again = failureOf(o.w, 1)
        val lines = o.phone.lines()
        assertEquals(lines.indexOf(itemEditorTitle(o.bed.bank, "login").shown()) + 1, lines.indexOf(offer), "the offer's line stays at the top, right under the page bar's title: $lines")
        assertEquals(again, lines[lines.lastIndexOf(save) - 1], "the Save's own failure stands right above Save: $lines")
    }

    @Test
    fun aFailedSaveInAnEditorOpenedByEditIsSaidAboveSaveAndNothingAtTheTop() {
        val bed = Bed(offerOpen = false)
        val w = EditorGenerateRig.Watched(bed.fake, ArrayList())
        val phone = Phone(EditorGenerateRig.model(w), FirstVaultView(editKind = "login", editItem = bed.bank))
        assertTrue(save in phone.lines(), "control: the login's editor is open: ${phone.lines()}")
        bed.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(phone.press(save), "Save takes the press")
        val failure = failureOf(w, 0)
        val lines = phone.lines()
        assertEquals(lines.lastIndexOf(save) - 1, lines.indexOf(failure), "the failure stands right above Save: $lines")
        assertEquals(1, lines.count { it == failure }, "once: $lines")
        assertTrue(lines.indexOf(failure) > lines.indexOf(itemEditorTitle(bed.bank, "login").shown()) + 1, "never at the top: $lines")
    }

    private companion object {
        val ZWSP: String = Char(0x200B).toString()

        const val SAVED_SITE_STEP = "The new password is saved. Now change it on the site. If the site doesn't take it, the old one is in this item's earlier versions."
        const val NEW_ITEM_CUT = "andvari locked while you were adding an item, so it wasn't saved."
        const val NEW_ITEMS_CUT_TWO = "andvari locked while you were adding 2 items, so they weren't saved."
        const val SITE_STEP = "Now change it on the site."

        fun editCut(name: String) = "andvari locked while you were editing ${Char(0x201C)}$name${Char(0x201D)}, so the changes you hadn't saved weren't kept."
    }
}
