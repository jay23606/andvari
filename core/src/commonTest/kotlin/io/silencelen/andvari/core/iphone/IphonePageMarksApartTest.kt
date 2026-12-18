package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The page marks of the pages of an open vault, each reached from the list by the presses a person makes: every page's
 * mark differs from the list's, going back gives the list's mark again, one page drawn twice gives one mark, and two
 * different pages never share a mark. No expected mark is typed here: the marks are only compared with each other.
 */
class IphonePageMarksApartTest {
    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val m = model(fake, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        fun seen() = m.onSnapshot(fake.snapshot)
        fun mark(): String = screens.rows.pageMark
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }

        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun back(id: String) {
            assertIs<IphoneRow.Back>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        init {
            seen()
        }
    }

    /** A page: its name for messages, a row that stands only on it, the road to it from the list and the road back to the list. */
    private class Page(val name: String, val witness: String, val open: Bed.() -> Unit, val close: Bed.() -> Unit)

    private companion object {
        fun settingsThen(name: String, witness: String, open: Bed.() -> Unit, close: Bed.() -> Unit) = Page(
            name, witness,
            { tap(IphoneVaultRows.SETTINGS); open() },
            { close(); back(IphoneVaultRows.SETTINGS_BACK) },
        )

        fun sharingThen(name: String, witness: String, open: Bed.() -> Unit, close: Bed.() -> Unit) = settingsThen(
            name, witness,
            { tap(IphoneVaultRows.SETTINGS_PAGES_SHARING); open() },
            { close(); back(IphoneSharingRows.BACK) },
        )

        fun pages(): List<Page> = listOf(
            Page(
                "settings", IphoneVaultRows.SETTINGS_TITLE,
                { tap(IphoneVaultRows.SETTINGS) },
                { back(IphoneVaultRows.SETTINGS_BACK) },
            ),
            settingsThen(
                "trash", IphoneVaultRows.TRASH_TITLE,
                { tap(IphoneVaultRows.SETTINGS_PAGES_TRASH) },
                { back(IphoneVaultRows.TRASH_BACK) },
            ),
            settingsThen(
                "health", "vault.health.",
                { tap(IphoneVaultRows.SETTINGS_PAGES_HEALTH) },
                { back(IphoneHealthRows.BACK) },
            ),
            settingsThen(
                "sharing", IphoneSharingRows.TITLE,
                { tap(IphoneVaultRows.SETTINGS_PAGES_SHARING) },
                { back(IphoneSharingRows.BACK) },
            ),
            settingsThen(
                "import source", IphoneImportRows.SOURCE_BACK,
                { tap(IphoneVaultRows.SETTINGS_PAGES_IMPORT) },
                { back(IphoneImportRows.SOURCE_BACK) },
            ),
            settingsThen(
                "export", IphoneExportRows.TITLE,
                { tap(IphoneVaultRows.SETTINGS_BACKUP_CSV) },
                { tap(IphoneExportRows.CANCEL) },
            ),
            sharingThen(
                "people", IphonePeopleRows.TITLE,
                { tap(IphoneSharingRows.PEOPLE_OPEN) },
                { tap(IphonePeopleRows.CLOSE) },
            ),
            sharingThen(
                "links", IphoneLinksRows.TITLE,
                { tap(IphoneSharingRows.LINKS) },
                { tap(IphoneLinksRows.CLOSE) },
            ),
            settingsThen(
                "kit", IphoneKitRows.VAULT,
                {
                    m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
                    seen()
                },
                {
                    val kit = assertNotNull(fake.snapshot.account?.kit, "the kit stands")
                    val groups = assertNotNull(fake.kit.kitDocument(kit), "the kit's document").groups
                    screens.actions.proceedKitToConfirm(kit)
                    seen()
                    val confirming = assertNotNull(fake.snapshot.account?.kit, "the kit's confirming")
                    screens.actions.confirmKit(confirming, confirming.groupsToType.map { groups[it - 1] })
                    seen()
                },
            ),
        )
    }

    /** Opens [p] from the list and says it stands; the list's mark was read just before. */
    private fun reach(b: Bed, p: Page): String {
        p.open(b)
        assertTrue(b.ids().any { it.startsWith(p.witness) }, "${p.name}: the page stands: ${b.ids()}")
        assertTrue(IphoneVaultRows.SEARCH !in b.ids(), "${p.name}: the list is not on show")
        return b.mark()
    }

    @Test
    fun everyPageHasAMarkOtherThanTheListsAndBackGivesTheListsMarkAgain() {
        val all = pages()
        assertTrue(all.size < 50, "bounded")
        for (p in all) {
            val b = Bed()
            val list = b.mark()
            assertTrue(list.isNotEmpty(), "${p.name}: a mark")
            val page = reach(b, p)
            assertNotEquals(list, page, "${p.name}: another page than the list")
            p.close(b)
            assertTrue(IphoneVaultRows.SEARCH in b.ids(), "${p.name}: back on the list: ${b.ids()}")
            assertEquals(list, b.mark(), "${p.name}: back, the list's mark again")
            b.crashes.none()
        }
    }

    @Test
    fun aPageDrawnTwiceWithNothingPressedGivesOneMark() {
        for (p in pages()) {
            val b = Bed()
            val list = b.mark()
            assertEquals(list, b.mark(), "the list drawn twice")
            val first = reach(b, p)
            assertEquals(first, b.mark(), "${p.name}: drawn again")
            b.seen()
            assertEquals(first, b.mark(), "${p.name}: drawn again after a new snapshot")
            b.crashes.none()
        }
    }

    @Test
    fun marksOfDifferentPagesNeverMatch() {
        val b = Bed()
        val byName = LinkedHashMap<String, String>()
        byName["list"] = b.mark()
        val all = pages()
        assertTrue(all.size < 50, "bounded")
        for (p in all) {
            byName[p.name] = reach(b, p)
            p.close(b)
            assertEquals(byName.getValue("list"), b.mark(), "${p.name}: back on the list")
        }
        assertTrue(byName.size >= 2, "the bed: more than the list")
        assertEquals(byName.size, byName.values.toSet().size, "each page its own mark: $byName")
        b.crashes.none()
    }
}
