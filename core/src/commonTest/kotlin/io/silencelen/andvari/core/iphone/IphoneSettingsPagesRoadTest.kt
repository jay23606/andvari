package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings' first section is the one road to the Sharing page, Password health, the Trash and the import's first page:
 * the vault's list draws no press of its own for any of them, in no state and not as the base under Settings' sheet,
 * and each page is still reached from that section, inside Settings' sheet, its own way back bringing Settings again.
 * The line said where the Trash did not open stands after the section's press only, never on the list.
 */
class IphoneSettingsPagesRoadTest {
    /** The fake, whose open of the Trash answers [refusal] while one is set, and otherwise opens it as the fake does. */
    private class Refusing(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var refusal: ActionResult? = null
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override suspend fun openTrash(): ActionResult = refusal ?: inner.openTrash()
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private companion object {
        /** The ids the vault list's own presses for the four pages had, and the Trash's line under the list's press. */
        val GONE = listOf("vault.health", "vault.import", "vault.sharing", "vault.trash")
        const val GONE_SAID = "vault.trash.said"
    }

    /** [ids] hold none of the list's own presses for the four pages, nor the Trash's line under such a press. */
    private fun noneOfTheFour(ids: List<String>, what: String) {
        for (id in GONE + GONE_SAID) assertFalse(id in ids, "$what: no $id: $ids")
    }

    /** Attack: one of the four presses drawn on the list, under Settings' sheet as its base, or back on the list after a page. */
    @Test
    fun theListDrawsNoneOfTheFourPressesInAnyOfItsStates() {
        val b = SheetBed()
        val ids = b.ids()
        assertTrue(IphoneVaultRows.SEARCH in ids && IphoneVaultRows.ITEMS in ids, "the bed: the list: $ids")
        noneOfTheFour(ids, "the list")

        b.settings()
        val base = b.inSheet(SheetKeys.SETTINGS, "the bed: Settings")
        val under = b.ids(base)
        assertTrue(IphoneVaultRows.SEARCH in under, "the bed: the base is the list: $under")
        noneOfTheFour(under, "the list under Settings' sheet")
        for (page in SettingsPages.ALL) assertTrue(page.press in b.ids(), "Settings draws ${page.what}'s press: ${b.ids()}")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        noneOfTheFour(b.ids(), "the list after Settings")

        b.lock()
        b.unlock()
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the bed: the list after a lock and an unlock: ${b.ids()}")
        noneOfTheFour(b.ids(), "the list after a lock and an unlock")

        b.content().stopServer()
        b.seen()
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the bed: the list of a stopped server: ${b.ids()}")
        noneOfTheFour(b.ids(), "the list of a stopped server")
        b.crashes.none()

        val scenes = FakeScene.entries
        assertTrue(scenes.size < 200, "the bed: a bounded walk")
        for (scene in scenes) {
            val crashes = Crashes()
            val api = fake(scene)
            val m = model(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            m.onSnapshot(api.snapshot)
            val drawn = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }.map { it.id }
            noneOfTheFour(drawn, scene.name)
            crashes.none()
        }
    }

    /** [page] reached from Settings' first section inside Settings' sheet, left by its own way back, then Settings left. */
    private fun reached(page: SettingsPage) {
        val what = page.what
        val b = SheetBed()
        noneOfTheFour(b.ids(), "$what: the bed")
        b.settings()
        b.tap(page.press)
        assertTrue(page.stands(b.m), "$what stands")
        assertTrue(b.m.settingsOnShow(), "$what: Settings is held under it")
        val base = b.inSheet(SheetKeys.SETTINGS, what)
        assertTrue(page.back in b.ids(), "$what is the page drawn: ${b.ids()}")
        noneOfTheFour(b.ids(base), "$what: the base")
        b.back(page.back)
        assertFalse(page.stands(b.m), "$what left")
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids(), "$what left: Settings again: ${b.ids()}")
        b.inSheet(SheetKeys.SETTINGS, "$what left: Settings")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        b.noSheet("$what: Settings left")
        val ids = b.ids()
        assertTrue(IphoneVaultRows.SEARCH in ids, "$what: the list again: $ids")
        noneOfTheFour(ids, "$what: the list again")
        b.crashes.none()
    }

    /** Attack: Sharing no longer reached from Settings' first section, or its press back on the list. */
    @Test
    fun sharingIsReachedFromSettingsFirstSectionAlone() = reached(SettingsPages.ALL[0])

    /** Attack: Password health no longer reached from Settings' first section, or its press back on the list. */
    @Test
    fun passwordHealthIsReachedFromSettingsFirstSectionAlone() = reached(SettingsPages.ALL[1])

    /** Attack: the Trash no longer reached from Settings' first section, or its press back on the list. */
    @Test
    fun theTrashIsReachedFromSettingsFirstSectionAlone() = reached(SettingsPages.ALL[2])

    /** Attack: the import's first page no longer reached from Settings' first section, or its press back on the list. */
    @Test
    fun theImportsFirstPageIsReachedFromSettingsFirstSectionAlone() = reached(SettingsPages.ALL[3])

    /** Attack: the Trash's line of an open that did not open it drawn on the list, or outliving the next opening of Settings. */
    @Test
    fun theTrashsLineStandsInSettingsFirstSectionAndNeverOnTheList() {
        var api: Refusing? = null
        val b = SheetBed(wrap = { f -> Refusing(f).also { api = it } })
        val refusing = assertIs<Refusing>(api, "the bed: the engine")
        refusing.refusal = ActionResult.Failed("k9-refused")
        b.settings()
        b.tap(IphoneVaultRows.SETTINGS_PAGES_TRASH)
        assertNull(b.m.content.value?.state?.trash, "the bed: the Trash did not open")
        val ids = b.ids()
        assertEquals(ids.indexOf(IphoneVaultRows.SETTINGS_PAGES_TRASH) + 1, ids.indexOf(IphoneVaultRows.SETTINGS_PAGES_TRASH_SAID), "directly after the section's press: $ids")
        val said = assertIs<IphoneRow.Line>(b.row(IphoneVaultRows.SETTINGS_PAGES_TRASH_SAID))
        assertEquals("k9-refused", assertIs<IphoneText.Plain>(said.text).text)
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertFalse(GONE_SAID in ids, "no line of the list's own: $ids")

        b.back(IphoneVaultRows.SETTINGS_BACK)
        val list = b.ids()
        assertTrue(IphoneVaultRows.SEARCH in list, "the bed: the list: $list")
        assertFalse(IphoneVaultRows.SETTINGS_PAGES_TRASH_SAID in list, "the section's line stays in Settings: $list")
        noneOfTheFour(list, "the list after the refusal")

        b.settings()
        assertFalse(IphoneVaultRows.SETTINGS_PAGES_TRASH_SAID in b.ids(), "the next opening of Settings: ${b.ids()}")
        b.crashes.none()
    }
}
