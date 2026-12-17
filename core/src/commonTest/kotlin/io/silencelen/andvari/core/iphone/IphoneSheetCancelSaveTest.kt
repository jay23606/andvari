package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An editor's ways out stand in the bar as their words, each alone on its edge: Cancel at the leading edge as the
 * cancellation action, asking before leaving where something was typed, and Save at the trailing edge as the
 * confirmation action. The item page's Edit in the bar opens the item's editor in its sheet, over the page with every
 * shown value hidden.
 */
class IphoneSheetCancelSaveTest {
    /** One editor: what it is, the key of its sheet, and how it opens (its root back). */
    private class Editor(val what: String, val key: String, val open: (SheetBed) -> String)

    private val editors = listOf(
        Editor("an item's editor", SheetKeys.EDIT) { it.edit(it.login) },
        Editor("a new item", SheetKeys.NEW) { it.add("login") },
    )

    /** Attack: an editor's Cancel or Save left in the rows, at the wrong edge, with other words or look, or beside another press of the bar. */
    @Test
    fun cancelAndSaveStandInTheBarAloneOnTheirEdges() {
        for (e in editors) {
            val b = SheetBed()
            val root = e.open(b)
            b.inSheet(e.key, "${e.what}: the bed")
            val cancel = assertIs<IphoneRow.Back>(b.row("$root.back"), "${e.what}: Cancel")
            assertEquals<IphoneBarRole?>(IphoneBarRole.CANCEL, cancel.barRole, "${e.what}: Cancel drawn as its words, as the cancellation action")
            assertEquals<IphonePlaceholder>(IphonePlaceholder.ITEM_CANCEL, assertIs<IphoneText.Ph>(cancel.label, "Cancel").placeholder, "${e.what}: the words Cancel")
            assertTrue(cancel.enabled, "${e.what}: Cancel enabled")
            assertEquals<Int>(1, b.rows().count { it is IphoneRow.Back }, "${e.what}: one way out")

            val save = b.press("$root.save")
            assertEquals<IphoneBarRole?>(IphoneBarRole.CONFIRM, save.barRole, "${e.what}: Save drawn as its words, as the confirmation action")
            assertEquals<IphonePressPlace>(IphonePressPlace.BAR_TRAILING, save.place, "${e.what}: Save at the trailing edge")
            assertEquals<IphonePlaceholder>(IphonePlaceholder.ITEM_SAVE, assertIs<IphoneText.Ph>(save.label, "Save").placeholder, "${e.what}: the words Save")
            assertEquals<IphonePressStyle>(IphonePressStyle.MAIN, save.style, "${e.what}: Save's look")
            assertNull(save.symbol, "${e.what}: Save has no symbol")
            assertTrue(save.menu.isEmpty(), "${e.what}: Save has no menu")
            val bar = b.rows().filter { it is IphoneRow.Press && it.place != IphonePressPlace.LIST }.map { it.id }
            assertEquals<List<String>>(listOf("$root.save"), bar, "${e.what}: Save, alone in the bar")
            b.crashes.none()
        }
    }

    /** Attack: an editor's Cancel in the bar that no longer asks before leaving, or leaves the sheet standing once left. */
    @Test
    fun cancelInTheBarStillAsksAndEndsTheSheet() {
        for (e in editors) {
            val b = SheetBed()
            val root = e.open(b)
            b.back("$root.back")
            assertTrue("$root.leave.ask" in b.ids(), "${e.what}: Cancel asks: ${b.ids()}")
            b.inSheet(e.key, "${e.what}: the sheet stands while the question does")
            assertIs<IphoneRow.Ask>(b.row("$root.leave.ask")).yes.tap.press(emptyMap())
            b.seen()
            b.noSheet("${e.what}: left")
            b.crashes.none()
        }
    }

    /** Attack: the item page's Edit in the bar opening the editor anywhere but in its sheet, or over the page with its values shown. */
    @Test
    fun theBarsEditOpensTheEditorInItsSheet() {
        val b = SheetBed()
        b.openItem(b.login)
        b.reveal(IphoneItemRows.PASSWORD_ROW)
        assertTrue(sheetWords(b.rows()).any { SheetKeys.PASSWORD in it }, "the bed: the page shows the password")
        b.noSheet("the bed: the item's page")
        val edit = b.press(SheetKeys.EDIT_ROOT + b.login)
        assertEquals<IphoneBarRole?>(IphoneBarRole.PRIMARY, edit.barRole, "the bed: the bar's Edit")
        assertEquals<IphonePressPlace>(IphonePressPlace.BAR_TRAILING, edit.place, "the bed: in the bar")

        edit.tap.press(emptyMap())
        b.seen()
        val base = b.inSheet(SheetKeys.EDIT, "the bar's Edit")
        val n = assertNotNull(b.m.itemOnShow.value?.editor, "the editor stands").number
        assertTrue("${SheetKeys.EDIT_ROOT}$n.save" in b.ids(), "the editor is the sheet's page: ${b.ids()}")
        val under = b.ids(base)
        assertTrue(IphoneItemRows.BACK in under, "the item's page is the base: $under")
        assertTrue(under.none { it.startsWith("${SheetKeys.EDIT_ROOT}$n.") }, "no row of the editor in the base: $under")
        assertFalse(sheetWords(b.rows(base)).any { SheetKeys.PASSWORD in it }, "the base shows no password")
        b.crashes.none()
    }
}
