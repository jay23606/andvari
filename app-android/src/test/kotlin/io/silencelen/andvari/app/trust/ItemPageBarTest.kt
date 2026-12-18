package io.silencelen.andvari.app.trust

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * An open item and its editor have the page's top bar in place of the vault's: the back arrow and a title. An open
 * item's title is its name: its body has no way back of its own and draws the name once, in the bar. An editor's title
 * is the one it has always had (an item's edit title, a new item's title), drawn once, in the bar, and its body has no
 * Cancel: the bar's arrow does exactly what Cancel did, it always asks the same question, typed or not (Discard closes
 * the editor; Keep editing keeps it and what was typed). The system Back is unchanged: it asks, typed or not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class ItemPageBarTest {
    private val arrow = UiText.ph(Placeholder.BACK_TO_VAULT).shown()
    private val back = UiText.ph(Placeholder.ITEM_BACK).shown().trim()
    private val cancel = UiText.ph(Placeholder.ITEM_CANCEL).shown().trim()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown().trim()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown().trim()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()
    private val question = UiText.ph(Placeholder.ITEM_DISCARD_TITLE).shown().trim()
    private val discard = UiText.ph(Placeholder.ITEM_DISCARD).shown().trim()
    private val keepEditing = UiText.ph(Placeholder.ITEM_KEEP_EDITING).shown()
    private val zwsp: String = Char(0x200B).toString()

    /** Every activity a case drew: closed after the case, the main thread run dry, so nothing outlives it. */
    private val opened = mutableListOf<ActivityController<*>>()

    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun anOpenItemHasThePageBarWithItsNameAndItsArrowGoesBackToTheList() {
        val bed = EditorGenerateRig.Bed(offerOpen = false)
        val s = OnPhone(bed, FirstVaultView(open = bed.bank))
        assertTrue(s.onTheBar("Bank"), "the bar's title is the item's name, beside the back arrow: ${s.lines()}")
        assertFalse(back in s.lines(), "the body has no Back of its own: ${s.lines()}")
        assertEquals(1, s.count("Bank"), "the name is drawn once: ${s.lines()}")
        assertTrue(s.pressArrow(), "the bar's back arrow takes a press")
        assertFalse(edit in s.lines(), "the arrow closes the item: ${s.lines()}")
        assertTrue("Add" in s.lines(), "the list is back, with its Add button (drawn over the list only): ${s.lines()}")
        assertFalse(s.hasArrow(), "the list has the vault's own bar, with no back arrow")
    }

    @Test
    fun anItemsEditorHasItsEditTitleInThePageBarAndNoCancelInItsBody() {
        val bed = EditorGenerateRig.Bed(offerOpen = false)
        val s = OnPhone(bed, FirstVaultView(editKind = "login", editItem = bed.bank))
        val title = itemEditorTitle(bed.bank, "login").shown()
        assertTrue(save in s.lines(), "rig: the editor is open: ${s.lines()}")
        assertTrue(s.onTheBar(title), "the bar's title is the editor's edit title ($title), beside the back arrow: ${s.lines()}")
        assertEquals(1, s.count(title), "the title is drawn once: ${s.lines()}")
        assertFalse(cancel in s.lines(), "the body has no Cancel: ${s.lines()}")
    }

    @Test
    fun theArrowAsksCancelsQuestionWithNothingTypedAndDiscardClosesTheEditor() {
        val bed = EditorGenerateRig.Bed(offerOpen = false)
        val s = OnPhone(bed, FirstVaultView(editKind = "login", editItem = bed.bank))
        assertTrue(s.pressArrow(), "the bar's back arrow takes a press")
        assertTrue(question in s.lines() && discard in s.lines(), "nothing typed: the arrow asks Cancel's question all the same: ${s.lines()}")
        assertTrue(s.press(discard), "the question offers Discard")
        assertFalse(question in s.lines(), "Discard closes the question: ${s.lines()}")
        assertFalse(save in s.lines(), "Discard closes the editor: ${s.lines()}")
    }

    @Test
    fun theArrowAsksCancelsQuestionAfterATypedChangeAndKeepEditingKeepsTheWork() {
        val bed = EditorGenerateRig.Bed(offerOpen = false)
        val s = OnPhone(bed, FirstVaultView(editKind = "login", editItem = bed.bank))
        assertTrue(s.type(username, "anna"), "rig: the user name is typed into")
        assertTrue(s.pressArrow(), "the bar's back arrow takes a press")
        assertTrue(question in s.lines() && discard in s.lines(), "typed work: the question Cancel asked: ${s.lines()}")
        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(question in s.lines(), "Keep editing closes the question: ${s.lines()}")
        assertTrue(save in s.lines(), "the editor stays: ${s.lines()}")
        assertEquals("anna", s.typedIn(username), "what was typed stays")
    }

    /** A guard, green before the bar's change and after it: the system Back is unchanged, and asks, typed or not. */
    @Test
    fun theSystemBackAsksAsBeforeTypedOrNot() {
        val bed = EditorGenerateRig.Bed(offerOpen = false)
        val s = OnPhone(bed, FirstVaultView(editKind = "login", editItem = bed.bank))
        s.systemBack()
        assertTrue(question in s.lines() && discard in s.lines(), "nothing typed: Back asks the question: ${s.lines()}")
        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(question in s.lines(), "Keep editing closes the question: ${s.lines()}")
        assertTrue(save in s.lines(), "the editor stays: ${s.lines()}")
        assertTrue(s.type(username, "anna"), "rig: the user name is typed into")
        s.systemBack()
        assertTrue(question in s.lines() && discard in s.lines(), "typed work: Back asks the same question: ${s.lines()}")
        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertTrue(save in s.lines(), "the editor stays: ${s.lines()}")
        assertEquals("anna", s.typedIn(username), "what was typed stays")
    }

    @Test
    fun aNewLoginsEditorHasTheNewItemsTitleInThePageBar() {
        val bed = EditorGenerateRig.Bed(offerOpen = false)
        val s = OnPhone(bed, FirstVaultView(editKind = "login"))
        val title = itemEditorTitle(null, "login").shown()
        assertTrue(s.onTheBar(title), "the bar's title is the new item's title ($title), beside the back arrow: ${s.lines()}")
        assertEquals(1, s.count(title), "the title is drawn once: ${s.lines()}")
        assertFalse(cancel in s.lines(), "the body has no Cancel: ${s.lines()}")
    }

    /**
     * The vault's items section over [bed]'s content, drawn in a phone's activity (Robolectric) and opened on [first]:
     * read as a screen reader reads it, the windows it opens over the page included, and pressed and typed into through
     * each node's own actions. Every press, typing and Back runs the main thread's frames after it.
     */
    private inner class OnPhone(bed: EditorGenerateRig.Bed, first: FirstVaultView) {
        private val activity: WordsActivity = Robolectric.buildActivity(WordsActivity::class.java).setup().also { opened += it }.get()

        init {
            draw(EditorGenerateRig.model(bed.fake), first)
            settle()
        }

        /** Draws the section over [m], opened on [first] (a function of its own, so the drawing takes [m] as it is). */
        private fun draw(m: TrustModel, first: FirstVaultView) {
            activity.setContent {
                CompositionLocalProvider(LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity), LocalFirstVaultView provides first) {
                    AndvariTheme { Surface(Modifier.fillMaxSize()) { VaultItemsSection(m, header = {}) {} } }
                }
            }
        }

        /** Runs the main thread's frames for about two seconds. */
        fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

        private fun ofThisActivity(c: android.content.Context?): Boolean {
            var at = c
            while (at != null) {
                if (at === activity) return true
                at = (at as? android.content.ContextWrapper)?.baseContext
            }
            return false
        }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        private fun nodes(): List<SemanticsNode> {
            val windows = runCatching {
                val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
                val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
                views.filterIsInstance<View>().filter { ofThisActivity(it.context) }
            }.getOrDefault(emptyList())
            return (listOf(activity.window.decorView) + windows).distinct().flatMap { roots(it) }.distinct()
                .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
        }

        private fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(zwsp, "").trim().takeIf { it.isNotEmpty() }

        /** [text] as [lines] holds it: trimmed, with no zero-width space. */
        private fun asDrawn(text: String): String = text.replace(zwsp, "").trim()

        /** The texts drawn now (each trimmed), the windows over the page included. */
        fun lines(): List<String> = nodes().mapNotNull { textOf(it) }

        /** How many times [text] is drawn now. */
        fun count(text: String): Int = lines().count { it == asDrawn(text) }

        private fun clickable(from: SemanticsNode?): SemanticsNode? {
            var n = from
            while (n != null) {
                if (n.config.getOrNull(SemanticsActions.OnClick) != null) return n
                n = n.parent
            }
            return null
        }

        private fun click(n: SemanticsNode?): Boolean {
            val action = n?.config?.getOrNull(SemanticsActions.OnClick)?.action ?: return false
            return action().also { settle() }
        }

        /** What takes the press of the page bar's back arrow; null when no back arrow is drawn. */
        private fun arrowButton(): SemanticsNode? =
            clickable(nodes().firstOrNull { arrow in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })

        fun hasArrow(): Boolean = arrowButton() != null

        fun pressArrow(): Boolean = click(arrowButton())

        /** Presses what draws [text] (its nearest node that takes a click); false when nothing does. */
        fun press(text: String): Boolean = click(clickable(nodes().firstOrNull { textOf(it) == asDrawn(text) }))

        /** True when [text] is drawn on the back arrow's own row: the page bar's title. */
        fun onTheBar(text: String): Boolean {
            val bar = arrowButton()?.boundsInRoot ?: return false
            return nodes().any { textOf(it) == asDrawn(text) && it.boundsInRoot.center.y in bar.top..bar.bottom }
        }

        /** Types [value] into the field labelled [label], through the field's own text action; false when none is. */
        fun type(label: String, value: String): Boolean {
            var n: SemanticsNode? = nodes().firstOrNull { textOf(it) == asDrawn(label) }
            while (n != null) {
                val set = n.config.getOrNull(SemanticsActions.SetText)?.action
                if (set != null) return set(AnnotatedString(value)).also { settle() }
                n = n.parent
            }
            return false
        }

        /** What the field labelled [label] holds now; null when no field is labelled so. */
        fun typedIn(label: String): String? {
            var n: SemanticsNode? = nodes().firstOrNull { textOf(it) == asDrawn(label) }
            while (n != null) {
                n.config.getOrNull(SemanticsProperties.EditableText)?.let { return it.text }
                n = n.parent
            }
            return null
        }

        /** The system Back, as the phone's back gesture gives it. */
        fun systemBack() {
            activity.onBackPressedDispatcher.onBackPressed()
            settle()
        }
    }
}
