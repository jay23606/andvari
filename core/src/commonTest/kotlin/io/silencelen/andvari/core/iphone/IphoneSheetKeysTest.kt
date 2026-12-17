package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The pages drawn in a sheet: Settings, an item's editor and a new item's editor, each under a key of its own that holds
 * nothing of a person's data; the sheet's list carrying its base (the vault's list under Settings and a new item, the
 * item's own page under its editor) and every other list carrying neither; and a page opened inside Settings keeping
 * Settings' key with a mark of its own.
 */
class IphoneSheetKeysTest {
    /** [base] is the vault's list: its search stands there, and no row of Settings, an editor or the export does. */
    private fun isTheList(b: SheetBed, base: IphoneRowList, what: String) {
        val ids = b.ids(base)
        assertTrue(IphoneVaultRows.SEARCH in ids, "$what: the base is the vault's list: $ids")
        assertTrue(ids.none { it.startsWith("vault.settings.") }, "$what: no row of Settings in the base: $ids")
        assertTrue(ids.none { it.startsWith(SheetKeys.EDIT_ROOT) || it.startsWith(SheetKeys.NEW_ROOT) }, "$what: no row of an editor in the base: $ids")
        assertTrue(ids.none { it.startsWith("vault.export.") }, "$what: no row of the export in the base: $ids")
    }

    /**
     * Attack: a sheet drawn under another sheet's key, a press's id or an item's id; a sheet's list without its base; the
     * base of Settings or of a new item not the vault's list, the base of an editor not its item's page; a row of the sheet
     * drawn in its base; a sheet that outlives its way out.
     */
    @Test
    fun eachSheetHasItsOwnKeyAndCarriesItsBase() {
        val b = SheetBed()
        b.noSheet("the list")
        val listMark = b.list().pageMark

        // Settings, by the list's press.
        b.settings()
        isTheList(b, b.inSheet(SheetKeys.SETTINGS, "Settings"), "Settings")
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids(), "Settings is the sheet's own list")
        assertTrue(b.ids().none { it == SheetKeys.SETTINGS }, "the key is no row's id")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        b.noSheet("Settings' way back")
        assertEquals(listMark, b.list().pageMark, "the bed: the list again")

        // An item's editor, by Edit on the item's page.
        b.openItem(b.login)
        b.noSheet("an item's page")
        val itemMark = b.list().pageMark
        val root = b.edit(b.login)
        val editBase = b.inSheet(SheetKeys.EDIT, "the editor")
        val editIds = b.ids(editBase)
        assertTrue(IphoneItemRows.BACK in editIds && IphoneItemRows.NAME in editIds, "the editor's base is its item's page: $editIds")
        assertTrue(editIds.none { it.startsWith("$root.") }, "no row of the editor in its base: $editIds")
        assertTrue(b.ids().any { it.startsWith("$root.") }, "the editor is the sheet's own list")
        assertTrue(b.ids().none { it == SheetKeys.EDIT }, "the key is no row's id")
        assertNotEquals(itemMark, b.list().pageMark, "the bed: the editor is another page")
        b.leave(root)
        b.noSheet("the editor left")
        assertEquals(itemMark, b.list().pageMark, "the bed: the item's page again")
        b.back(IphoneItemRows.BACK)
        b.noSheet("the list again")

        // A new item, by the kind's press of the list's New menu.
        b.tap("${IphoneVaultRows.NEW}.login")
        val newRoot = SheetKeys.NEW_ROOT + assertNotNull(b.m.addingItem, "the bed: a new item").number
        isTheList(b, b.inSheet(SheetKeys.NEW, "a new item"), "a new item")
        assertTrue(b.ids().any { it.startsWith("$newRoot.") }, "the new item is the sheet's own list")
        assertTrue(b.ids().none { it == SheetKeys.NEW }, "the key is no row's id")
        b.leave(newRoot)
        b.noSheet("the new item left")

        for (key in listOf(SheetKeys.SETTINGS, SheetKeys.EDIT, SheetKeys.NEW)) {
            assertFalse(b.login in key || b.card in key, "$key: no item's id in a key")
        }
        b.crashes.none()
    }

    /**
     * Attack: a page the model opens from inside Settings (the export) drawn as a new sheet, or as no sheet, or under
     * Settings' own mark; its base other than the vault's list; Settings' key kept once Settings is left.
     */
    @Test
    fun aPageOpenedInsideSettingsKeepsSettingsKeyWithAMarkOfItsOwn() {
        val b = SheetBed()
        b.settings()
        val settingsMark = b.list().pageMark
        b.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(b.m.contentState.value?.exporting, "the bed: the export opened over Settings")
        isTheList(b, b.inSheet(SheetKeys.SETTINGS, "the export inside Settings"), "the export inside Settings")
        assertNotEquals(settingsMark, b.list().pageMark, "the export is another page of the sheet")
        b.actions.closeExport()
        b.seen()
        b.inSheet(SheetKeys.SETTINGS, "back on Settings from the export")
        assertEquals(settingsMark, b.list().pageMark, "the bed: Settings again")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        b.noSheet("Settings left")
        b.crashes.none()
    }

    /** Attack: the Settings an unlock lands on inside a two-step set-up drawn as a plain page, with no sheet and no base. */
    @Test
    fun theSettingsAnUnlockLandsOnIsASheetToo() {
        val b = SheetBed()
        b.settings()
        b.tap("vault.settings.twoStep.open")
        val screen = assertNotNull(b.api.snapshot.account?.twoStep, "the bed: the card is open")
        b.m.run({ b.fake.settings.startTwoStep(screen, FakeScenes.PASSWORD) })
        b.seen()
        assertNotNull(b.api.snapshot.account?.twoStep?.enrolment, "the bed: a set-up")
        b.lock()
        b.noSheet("locked inside the set-up")
        b.unlock()
        assertTrue(b.m.settingsOnShow(), "the bed: the unlock landed on Settings")
        isTheList(b, b.inSheet(SheetKeys.SETTINGS, "the landing"), "the landing")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        b.noSheet("the landing left")
        b.crashes.none()
    }
}
