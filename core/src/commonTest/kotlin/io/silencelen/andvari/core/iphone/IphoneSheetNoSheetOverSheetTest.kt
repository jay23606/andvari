package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One sheet at a time: while a sheet stands, no call opens another over it (Settings over an editor or a new item, an
 * editor or a new item over Settings or over each other); a page opened inside Settings, an item's page and its editor
 * too, stands inside Settings' sheet under Settings' key.
 */
class IphoneSheetNoSheetOverSheetTest {
    /** The list on show is still the sheet [key] on the page of [mark]. */
    private fun same(b: SheetBed, key: String, mark: String, what: String) {
        b.seen()
        b.inSheet(key, what)
        assertEquals(mark, b.list().pageMark, "$what: the same page")
    }

    /**
     * Attack: Settings, a new item, or another item's editor opened by the model's calls over an editor; Settings, an
     * item's page, its editor or a second new item over a new item; a new item or an editor over Settings.
     */
    @Test
    fun noCallOpensASheetOverASheet() {
        // Over an item's editor.
        val e = SheetBed()
        e.edit(e.login)
        val editor = assertNotNull(e.m.itemOnShow.value?.editor, "the bed: the editor").number
        val editMark = e.list().pageMark
        e.actions.openSettings()
        same(e, SheetKeys.EDIT, editMark, "Settings over the editor")
        assertFalse(e.m.settingsOnShow(), "Settings over the editor: not held")
        e.actions.openAddingItem("login")
        same(e, SheetKeys.EDIT, editMark, "a new item over the editor")
        assertNull(e.m.addingItem, "a new item over the editor: none")
        e.actions.openItemEditor(e.card)
        same(e, SheetKeys.EDIT, editMark, "another item's editor over the editor")
        e.actions.openItemEditor(e.login)
        same(e, SheetKeys.EDIT, editMark, "a second editor of the same item")
        assertEquals(editor, e.m.itemOnShow.value?.editor?.number, "the same editor stands")
        e.crashes.none()

        // Over a new item.
        val n = SheetBed()
        n.add("login")
        val adding = assertNotNull(n.m.addingItem, "the bed: the new item").number
        val newMark = n.list().pageMark
        n.actions.openSettings()
        same(n, SheetKeys.NEW, newMark, "Settings over a new item")
        assertFalse(n.m.settingsOnShow(), "Settings over a new item: not held")
        n.actions.openItem(n.login)
        same(n, SheetKeys.NEW, newMark, "an item's page over a new item")
        n.actions.openItemEditor(n.login)
        same(n, SheetKeys.NEW, newMark, "an editor over a new item")
        n.actions.openAddingItem("card")
        same(n, SheetKeys.NEW, newMark, "a second new item over a new item")
        assertEquals(adding, n.m.addingItem?.number, "the same new item stands")
        n.crashes.none()

        // Over Settings: the list's New menu is not drawn there, so the model's call is what would open it.
        val s = SheetBed()
        s.settings()
        val settingsMark = s.list().pageMark
        s.actions.openAddingItem("login")
        same(s, SheetKeys.SETTINGS, settingsMark, "a new item over Settings")
        assertNull(s.m.addingItem, "a new item over Settings: none")
        s.actions.openItemEditor(s.login)
        same(s, SheetKeys.SETTINGS, settingsMark, "an editor over Settings")
        assertNull(s.m.itemOnShow.value, "an editor over Settings: no page")
        s.actions.openSettings()
        same(s, SheetKeys.SETTINGS, settingsMark, "Settings over Settings")
        s.back(IphoneVaultRows.SETTINGS_BACK)
        s.noSheet("Settings left")
        assertNull(s.m.addingItem, "no new item comes after Settings")
        s.crashes.none()
    }

    /**
     * Attack: an item's page opened while Settings stands, or its editor, drawn as a sheet of its own over Settings, or
     * with a base other than the vault's list; Settings' key lost on the way back to Settings.
     */
    @Test
    fun anItemAndItsEditorOpenedInsideSettingsStayInSettingsSheet() {
        val b = SheetBed()
        b.settings()
        val settingsMark = b.list().pageMark
        b.actions.openItem(b.login)
        b.seen()
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the bed: the item's page over Settings")
        val inside = b.inSheet(SheetKeys.SETTINGS, "an item's page inside Settings")
        assertNotEquals(settingsMark, b.list().pageMark, "the item's page is another page of the sheet")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(inside), "the base stays the vault's list")
        assertTrue(b.ids(inside).none { it == IphoneItemRows.BACK }, "the item's page is not in the base")
        b.tap(SheetKeys.EDIT_ROOT + b.login)
        val root = SheetKeys.EDIT_ROOT + assertNotNull(b.m.itemOnShow.value?.editor, "the bed: the editor inside Settings").number
        val editing = b.inSheet(SheetKeys.SETTINGS, "the editor inside Settings: never a second sheet")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(editing), "the base stays the vault's list")
        assertTrue(b.ids(editing).none { it.startsWith("$root.") }, "the editor is not in the base")
        b.leave(root)
        b.inSheet(SheetKeys.SETTINGS, "the editor left inside Settings")
        b.back(IphoneItemRows.BACK)
        b.inSheet(SheetKeys.SETTINGS, "Settings again")
        assertEquals(settingsMark, b.list().pageMark, "the bed: Settings again")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        b.noSheet("Settings left")
        b.crashes.none()
    }
}
