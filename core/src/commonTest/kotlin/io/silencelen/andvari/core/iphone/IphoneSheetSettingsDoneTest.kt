package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings' way out is Done, drawn as its words at the trailing edge of the bar as the confirmation action, alone there;
 * a page opened inside Settings keeps its own way back to Settings. A way out drawn as its words keeps the bar's rule for
 * words: one on its edge, and alone there.
 */
class IphoneSheetSettingsDoneTest {
    /** Attack: Settings' way out drawn as a way back, with other words, at the leading edge, beside a press of its edge, or acting otherwise. */
    @Test
    fun settingsWayOutIsDoneAloneAtTheTrailingEdge() {
        val b = SheetBed()
        b.settings()
        b.inSheet(SheetKeys.SETTINGS, "the bed: Settings")
        val done = assertIs<IphoneRow.Back>(b.row(IphoneVaultRows.SETTINGS_BACK), "Settings' way out")
        assertEquals<IphoneBarRole?>(IphoneBarRole.CONFIRM, done.barRole, "drawn as its words, as the confirmation action")
        assertEquals<IphonePlaceholder>(IphonePlaceholder.DONE, assertIs<IphoneText.Ph>(done.label, "its words").placeholder, "the words Done")
        assertTrue(done.enabled, "enabled")
        assertEquals<Int>(1, b.rows().count { it is IphoneRow.Back }, "one way out: ${b.ids()}")
        val trailing = b.rows().filter { it is IphoneRow.Press && it.place == IphonePressPlace.BAR_TRAILING }.map { it.id }
        assertEquals<List<String>>(emptyList(), trailing, "Done alone at the trailing edge")

        b.back(IphoneVaultRows.SETTINGS_BACK)
        assertFalse(b.m.settingsOnShow(), "Done closes Settings")
        b.noSheet("Settings closed by Done")
        b.crashes.none()
    }

    /** Attack: an item's page opened inside Settings drawing Done, or Cancel, in place of its own way back to Settings. */
    @Test
    fun anItemsPageOpenedInsideSettingsKeepsItsWayBack() {
        val b = SheetBed()
        b.settings()
        b.actions.openItem(b.login)
        b.seen()
        b.inSheet(SheetKeys.SETTINGS, "the item's page inside Settings")
        val back = assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK), "the page's way back")
        assertNull(back.barRole, "drawn as a way back")
        assertFalse(IphoneVaultRows.SETTINGS_BACK in b.ids(), "Settings' Done goes with Settings' page: ${b.ids()}")

        b.back(IphoneItemRows.BACK)
        assertTrue(b.m.settingsOnShow(), "back to Settings")
        val done = assertIs<IphoneRow.Back>(b.row(IphoneVaultRows.SETTINGS_BACK), "Settings' way out again")
        assertEquals<IphoneBarRole?>(IphoneBarRole.CONFIRM, done.barRole, "Settings' Done again")
        b.crashes.none()
    }

    /**
     * Attack: a way out drawn as its words beside a words press or a symbol press of its edge, drawn all the same; a way out
     * drawn as Save or Edit.
     */
    @Test
    fun aWayOutDrawnAsItsWordsKeepsTheBarsRule() {
        val b = RowsBed()
        fun out(word: IphoneBarWord) = b.form.backWords("case.out.${word.name}", word, true) {}
        fun words(word: IphoneBarWord) = b.form.barWords("case.${word.name}", word, true, false, emptyList(), emptyList()) { _, run -> run.done() }
        fun symbol(place: IphonePressPlace) = b.form.barPress("case.sym.${place.name}", IphoneText.Plain("Case"), IphonePressStyle.QUIET, true, place, "star") { _, run -> run.done() }

        val cancel = out(IphoneBarWord.CANCEL)
        assertEquals<IphoneBarRole?>(IphoneBarRole.CANCEL, cancel.barRole, "Cancel: the cancellation action")
        assertEquals<IphonePlaceholder>(IphonePlaceholder.ITEM_CANCEL, assertIs<IphoneText.Ph>(cancel.label, "Cancel").placeholder, "Cancel's words")
        val done = out(IphoneBarWord.DONE)
        assertEquals<IphoneBarRole?>(IphoneBarRole.CONFIRM, done.barRole, "Done: the confirmation action")
        assertEquals<IphonePlaceholder>(IphonePlaceholder.DONE, assertIs<IphoneText.Ph>(done.label, "Done").placeholder, "Done's words")

        // Cancel at one edge and Save at the other, and Done at the trailing edge with a symbol at the leading one: drawn.
        assertEquals<Int>(2, b.form.list("out:apart", false, false, false) { listOf(out(IphoneBarWord.CANCEL), words(IphoneBarWord.SAVE)) }.rows.size)
        assertEquals<Int>(2, b.form.list("out:symbol", false, false, false) { listOf(symbol(IphonePressPlace.BAR_LEADING), out(IphoneBarWord.DONE)) }.rows.size)

        fun refused(what: String, message: String, make: () -> List<IphoneRow>) {
            val e = assertFailsWith<IllegalStateException>(what) { b.form.list("out:$what", false, false, false, make) }
            assertEquals(message, e.message, what)
        }
        refused("doneAndSave", "one press drawn as words on each edge of the bar") { listOf(out(IphoneBarWord.DONE), words(IphoneBarWord.SAVE)) }
        refused("cancelAndCancel", "one press drawn as words on each edge of the bar") { listOf(out(IphoneBarWord.CANCEL), words(IphoneBarWord.CANCEL)) }
        refused("doneBesideSymbol", "a press drawn as words stands alone on its edge of the bar") { listOf(out(IphoneBarWord.DONE), symbol(IphonePressPlace.BAR_TRAILING)) }
        refused("cancelBesideSymbol", "a press drawn as words stands alone on its edge of the bar") { listOf(symbol(IphonePressPlace.BAR_LEADING), out(IphoneBarWord.CANCEL)) }
        for (word in listOf(IphoneBarWord.SAVE, IphoneBarWord.EDIT)) {
            val e = assertFailsWith<IllegalArgumentException>(word.name) { out(word) }
            assertEquals("a way out is Cancel or Done", e.message, word.name)
        }
        b.crashes.none()
    }
}
