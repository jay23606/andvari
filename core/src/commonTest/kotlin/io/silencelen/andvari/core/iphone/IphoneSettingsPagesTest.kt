package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A page Settings' first section opens: [press] is the section's press, [words] the placeholder of its page's words,
 * [symbol] the system symbol the section's press carries, [root] the first part of the page's own row ids, [back] the
 * page's way back, [open] the model's own call that opens it and [stands] whether it stands now.
 */
internal class SettingsPage(
    val what: String,
    val press: String,
    val words: IphonePlaceholder,
    val symbol: String,
    val root: String,
    val back: String,
    val open: (IphoneActions) -> Unit,
    val stands: (IphoneTrustModel) -> Boolean,
)

/** The four pages of Settings' first section, in the section's order, and the gap that closes it. */
internal object SettingsPages {
    const val GAP = "vault.settings.pages.gap"
    const val SHARING = "vault.settings.pages.sharing"

    val ALL = listOf(
        SettingsPage(
            "Sharing", SHARING, IphonePlaceholder.SHARING, "person.2", "vault.sharing.", IphoneSharingRows.BACK,
            { it.openSharing() }, { it.sharingOnShow() },
        ),
        SettingsPage(
            "Password health", "vault.settings.pages.health", IphonePlaceholder.HEALTH, "checkmark.shield", "vault.health.", IphoneHealthRows.BACK,
            { it.openHealth() }, { it.healthOnShow() },
        ),
        SettingsPage(
            "the Trash", "vault.settings.pages.trash", IphonePlaceholder.TRASH, "trash", "vault.trash.", IphoneVaultRows.TRASH_BACK,
            { it.openTrash {} }, { it.content.value?.state?.trash != null },
        ),
        SettingsPage(
            "the import's first page", "vault.settings.pages.import", IphonePlaceholder.IMPORT_CSV, "square.and.arrow.down", "vault.import.source.",
            IphoneImportRows.SOURCE_BACK, { it.openImportSource() }, { it.importSourceOnShow() },
        ),
    )
}

/**
 * Settings' first section: right after Settings' title and before the account's email, a quiet press for each of the
 * Sharing page, Password health, the Trash and, where something can be saved, the import's first page, each with its
 * system symbol and under its page's words, then a gap. Each press opens its page inside Settings' sheet: Settings stays
 * held under it, the page has a mark of its own over the vault's list, and its own way back brings Settings again under
 * Settings' mark. Settings itself opens over none of those pages.
 */
class IphoneSettingsPagesTest {
    /** Attack: the section's presses missing, out of place, not quiet, without their symbol, or under other words than their page's. */
    @Test
    fun theFirstSectionStandsAfterTheTitleBeforeTheEmailClosedByAGap() {
        val b = SheetBed()
        b.settings()
        val ids = b.ids()
        val title = ids.indexOf(IphoneVaultRows.SETTINGS_TITLE)
        assertTrue(title >= 0, "the bed: Settings' title: $ids")
        val expected = SettingsPages.ALL.map { it.press } + SettingsPages.GAP + IphoneVaultRows.SETTINGS_EMAIL
        assertEquals(expected, ids.drop(title + 1).take(expected.size), "after the title: $ids")
        assertIs<IphoneRow.Gap>(b.row(SettingsPages.GAP), "the section's gap")
        for (page in SettingsPages.ALL) {
            val p = b.press(page.press)
            assertEquals(IphonePressStyle.QUIET, p.style, "${page.what}: quiet")
            assertEquals(page.symbol, p.symbol, "${page.what}: its symbol")
            assertEquals(page.words, assertIs<IphoneText.Ph>(p.label, page.what).placeholder, "${page.what}: its page's words")
            assertEquals(IphoneSentences.placeholder(page.words).shown(), p.label.shown(), "${page.what}: the words as drawn")
            assertNull(p.under, "${page.what}: no line under it")
            assertEquals(IphonePressPlace.LIST, p.place, "${page.what}: in the page's rows")
            assertNull(p.barRole, "${page.what}: no part of the bar")
            assertTrue(p.menu.isEmpty(), "${page.what}: no menu")
            assertTrue(p.enabled && !p.busy, "${page.what}: enabled")
        }
        assertEquals(1, ids.count { it == SettingsPages.GAP }, "one gap: $ids")
        b.crashes.none()
    }

    /** Attack: the import's press drawn in the section where nothing can be saved. */
    @Test
    fun whereNothingCanBeSavedTheSectionDrawsNoImport() {
        val b = SheetBed()
        b.content().stopServer()
        b.seen()
        assertTrue(assertNotNull(b.m.content.value, "the bed: the vault is open").state.serverStopped, "the bed: the server stopped")
        b.settings()
        val ids = b.ids()
        val title = ids.indexOf(IphoneVaultRows.SETTINGS_TITLE)
        val expected = SettingsPages.ALL.filter { it.press != IphoneVaultRows.SETTINGS_PAGES_IMPORT }.map { it.press } + SettingsPages.GAP + IphoneVaultRows.SETTINGS_EMAIL
        assertEquals(expected, ids.drop(title + 1).take(expected.size), "after the title: $ids")
        assertFalse("vault.settings.pages.import" in ids, "no import press: $ids")
        b.crashes.none()
    }

    /** [page] opened by its press in Settings' first section, then left by its own way back, then Settings left. */
    private fun insideSettings(page: SettingsPage) {
        val what = page.what
        val b = SheetBed()
        b.settings()
        b.inSheet(SheetKeys.SETTINGS, "the bed: Settings")
        val settingsMark = b.list().pageMark
        b.tap(page.press)
        assertTrue(page.stands(b.m), "$what stands")
        assertTrue(b.m.settingsOnShow(), "Settings is still held under $what")
        val ids = b.ids()
        assertTrue(page.back in ids, "$what is the page drawn: $ids")
        assertTrue(ids.none { it.startsWith("vault.settings.") }, "no row of Settings beside $what: $ids")

        val base = b.inSheet(SheetKeys.SETTINGS, what)
        val mark = b.list().pageMark
        assertNotEquals(settingsMark, mark, "$what: a mark of its own")
        val baseIds = b.ids(base)
        assertTrue(IphoneVaultRows.SEARCH in baseIds && IphoneVaultRows.ITEMS in baseIds, "$what: the base is the vault's list: $baseIds")
        assertTrue(baseIds.none { it.startsWith("vault.settings.") || it.startsWith(page.root) }, "$what: no row of Settings or of the page in the base: $baseIds")
        assertNull(sheetOf(base), "$what: the base is drawn in no sheet of its own")
        val back = assertIs<IphoneRow.Back>(b.row(page.back), "$what: its way back")
        assertNull(back.barRole, "$what: its way back is drawn as a way back, not as Settings' Done")

        b.back(page.back)
        assertFalse(page.stands(b.m), "$what left")
        assertTrue(b.m.settingsOnShow(), "$what left: Settings still held")
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids(), "$what left: Settings is drawn again: ${b.ids()}")
        b.inSheet(SheetKeys.SETTINGS, "$what left: Settings")
        assertEquals(settingsMark, b.list().pageMark, "$what left: Settings' own mark")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        assertFalse(b.m.settingsOnShow(), "Settings left")
        b.noSheet("$what left: Settings left")
        b.crashes.none()
    }

    /** Attack: Sharing opened from Settings drawn outside Settings' sheet, under Settings' mark, or with no way back to Settings. */
    @Test
    fun sharingOpensInsideSettingsSheetWithItsWayBack() = insideSettings(SettingsPages.ALL[0])

    /** Attack: Password health opened from Settings drawn outside Settings' sheet, under Settings' mark, or with no way back to Settings. */
    @Test
    fun passwordHealthOpensInsideSettingsSheetWithItsWayBack() = insideSettings(SettingsPages.ALL[1])

    /** Attack: the Trash opened from Settings drawn outside Settings' sheet, under Settings' mark, or with no way back to Settings. */
    @Test
    fun theTrashOpensInsideSettingsSheetWithItsWayBack() = insideSettings(SettingsPages.ALL[2])

    /** Attack: the import's first page opened from Settings drawn outside Settings' sheet, under Settings' mark, or with no way back. */
    @Test
    fun theImportsFirstPageOpensInsideSettingsSheetWithItsWayBack() = insideSettings(SettingsPages.ALL[3])

    /** Attack: Settings opened over a page its first section opens, which it would hide while that page stays held under it. */
    @Test
    fun settingsDoesNotOpenOverAPageItsFirstSectionOpens() {
        for (page in SettingsPages.ALL) {
            val b = SheetBed()
            page.open(b.actions)
            b.seen()
            assertTrue(page.stands(b.m), "the bed: ${page.what} by the model's own call, in place of the list")
            val mark = b.list().pageMark
            b.actions.openSettings()
            b.seen()
            assertFalse(b.m.settingsOnShow(), "${page.what}: Settings refused")
            assertFalse(b.m.settingsHeld, "${page.what}: no Settings held")
            assertTrue(page.stands(b.m), "${page.what}: still stands")
            assertEquals(mark, b.list().pageMark, "${page.what}: still the page drawn")
            b.noSheet("${page.what}: no sheet")
            b.crashes.none()
        }
    }
}
