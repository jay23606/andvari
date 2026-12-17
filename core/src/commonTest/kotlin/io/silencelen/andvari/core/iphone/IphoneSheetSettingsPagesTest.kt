package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The pages other row builders draw over the open vault while Settings stands under them: the recovery kit made on
 * Settings' card Recovery, a device link started on its card Your devices or brought by the engine, a comparison of codes
 * and a move opened from the prompts above Settings, a link the system hands over while Settings stands, and the links and
 * the contacts the engine opens over it. Each is drawn inside Settings' sheet: Settings' key, a mark of its own, and the
 * same base as Settings, the vault's list with every shown value hidden, whose taps act on nothing; once the page goes,
 * Settings stands again under the same key. The same pages drawn over the list, with no Settings under them, carry no
 * sheet.
 */
class IphoneSheetSettingsPagesTest {
    /** A way to a page of the account: what it is, the root of its rows' ids, the steps that open it and the end of it. */
    private class Road(val what: String, val root: String, val open: (SheetBed) -> Unit, val end: (SheetBed) -> Unit)

    private fun session(b: SheetBed) = assertNotNull(b.fake.session, "the bed: a session")

    /** The one press drawn now whose id starts with [root] and ends with [part]. */
    private fun pressAt(b: SheetBed, root: String, part: String): IphoneRow.Press =
        b.rows().filterIsInstance<IphoneRow.Press>().single { it.id.startsWith("$root.") && it.id.endsWith(".$part") }

    /** The kit made on Settings' card Recovery, with the master password typed there; the engine closes it. */
    private val kit = Road("the kit", IphoneKitRows.VAULT, { b ->
        if (IphoneRecoveryRows.OPEN in b.ids()) b.tap(IphoneRecoveryRows.OPEN)
        b.press(IphoneRecoveryRows.MAKE_KIT).tap.press(mapOf(IphoneRecoveryRows.FIELD to FakeScenes.PASSWORD))
        b.seen()
        assertNotNull(b.api.snapshot.account?.kit, "the bed: a kit made")
    }) { b ->
        session(b).kit = null
        b.fake.publish()
        b.seen()
    }

    /** A device link started by the press of Settings' card Your devices; the engine ends it. */
    private val deviceLink = Road("a device link", IphoneDeviceLinkRows.ROOT + ".", { b ->
        if (b.api.snapshot.account?.devices == null) b.tap(IphoneDevicesRows.OPEN)
        b.tap(IphoneDevicesRows.ADD)
        assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: a link stands")
    }) { b ->
        session(b).hostLink = null
        b.fake.publish()
        b.seen()
    }

    /** A device link the engine brings over the page on show; the engine ends it. */
    private val deviceLinkComes = Road("a device link the engine brings", IphoneDeviceLinkRows.ROOT + ".", { b ->
        session(b).hostLink = FakeHostLink("sheet-link", Long.MAX_VALUE / 4, "246810")
        b.fake.publish()
        b.seen()
        assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: a link stands")
    }) { b ->
        session(b).hostLink = null
        b.fake.publish()
        b.seen()
    }

    /** A comparison of codes opened by Compare codes on the prompt of a contact's changed key; the engine closes it. */
    private val comparison = Road("a comparison", IphoneCompareRows.ROOT + ".", { b ->
        session(b).account.addContact("Kim", compared = false).keyChangeWaiting = true
        b.fake.publish()
        b.seen()
        pressAt(b, IphoneVaultRows.KEY_CHANGED, "compare").tap.press(emptyMap())
        b.seen()
        assertNotNull(b.api.snapshot.account?.comparing, "the bed: the comparison opened")
    }) { b ->
        b.fake.contacts.closeCompare()
        b.seen()
    }

    /** The page of a move opened by Finish on the offer to finish a vault's move; the engine closes it. */
    private val move = Road("a move", IphoneMoveRows.ROOT + ".", { b ->
        session(b).account.vaults.first { it.name == "Family" }.moveUnfinishedInto = "Family 2"
        b.fake.publish()
        b.seen()
        pressAt(b, IphoneVaultRows.UNFINISHED_MOVE, "finish").tap.press(emptyMap())
        b.seen()
        assertNotNull(b.api.snapshot.account?.moving, "the bed: the move's page opened")
    }) { b ->
        b.fake.vaults.closeMoveEverything()
        b.seen()
    }

    /** A link the system hands over to the app ([IphoneTrustModel.openLink]); the engine puts it away. */
    private val opened = Road("an opened link", IphoneOpenedRows.ROOT + ".", { b ->
        b.m.openLink(b.fake.script.connectInvite(b.fake.script.publicInstance, "Kim"))
        b.seen()
        assertNotNull(b.api.snapshot.account?.opened, "the bed: the link opened")
    }) { b ->
        b.fake.links.dismissOpened()
        b.seen()
    }

    /** The links, opened by the engine over the page on show; the engine closes them. */
    private val linksPage = Road("the links", "vault.links.", { b ->
        b.m.run({ links.openLinks() })
        b.seen()
        assertNotNull(b.api.snapshot.account?.links, "the bed: the links open")
    }) { b ->
        b.fake.links.closeLinks()
        b.seen()
    }

    /** The contacts, opened by the engine with no Sharing page under them, which the iPhone does not draw yet. */
    private val contactsPage = Road("the contacts", "notDrawn.", { b ->
        b.m.run({ contacts.openContacts() })
        b.seen()
        assertNotNull(b.api.snapshot.account?.contacts, "the bed: the contacts open")
    }) { b ->
        b.fake.contacts.closeContacts()
        b.seen()
    }

    /**
     * [road] taken from Settings: the page stands over Settings, which stays held, inside Settings' sheet with a mark of its
     * own, over the vault's list with no row of Settings, of the page or of an ask, whose Lock locks nothing; once the page
     * goes, Settings stands again under the same key and mark, and its way back ends the sheet.
     */
    private fun insideSettings(road: Road) {
        val what = road.what
        val b = SheetBed()
        b.settings()
        b.inSheet(SheetKeys.SETTINGS, "the bed: Settings")
        val settingsMark = b.list().pageMark
        road.open(b)
        assertTrue(b.m.settingsOnShow(), "the bed: Settings is still held under $what")
        val ids = b.ids()
        assertTrue(ids.any { it.startsWith(road.root) }, "the bed: $what is the page drawn: $ids")
        assertTrue(ids.none { it.startsWith("vault.settings.") }, "the bed: no row of Settings beside $what: $ids")

        val base = b.inSheet(SheetKeys.SETTINGS, what)
        val mark = b.list().pageMark
        assertNotEquals(settingsMark, mark, "$what: a mark of its own")
        val baseIds = b.ids(base)
        assertTrue(IphoneVaultRows.SEARCH in baseIds && IphoneVaultRows.ITEMS in baseIds, "$what: the base is the vault's list: $baseIds")
        assertTrue(baseIds.none { it.startsWith("vault.settings.") || it.startsWith(road.root) }, "$what: no row of Settings or of the page in the base: $baseIds")
        assertEquals(emptyList(), b.rows(base).filterIsInstance<IphoneRow.Ask>().map { it.id }, "$what: no ask in the base")
        assertTrue(baseIds.none { it.startsWith("ask.") }, "$what: no row of the ask in the base")
        assertNull(sheetOf(base), "$what: the base is drawn in no sheet of its own")
        assertNull(sheetBaseOf(base), "$what: the base carries no base")
        val ways = b.rows().filterIsInstance<IphoneRow.Back>()
        assertTrue(ways.all { it.barRole == null }, "$what: its way back is drawn as a way back, not as Settings' Done: ${ways.map { it.id }}")

        // A press kept from the base acts on nothing: its Lock locks nothing, and the page stays in the sheet.
        b.rows(base).filterIsInstance<IphoneRow.Press>().single { it.id == IphoneVaultRows.LOCK }.tap.press(emptyMap())
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "$what: the base's Lock locks nothing")
        assertEquals(mark, b.list().pageMark, "$what: the page still stands")
        b.inSheet(SheetKeys.SETTINGS, "$what after the base's Lock")

        road.end(b)
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids(), "$what gone: Settings is drawn again: ${b.ids()}")
        b.inSheet(SheetKeys.SETTINGS, "$what gone: Settings")
        assertEquals(settingsMark, b.list().pageMark, "$what gone: Settings' own mark")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        b.noSheet("$what gone: Settings left")
        b.crashes.none()
    }

    /** Attack: the kit made on Settings' card Recovery drawn as a plain page that ends Settings' sheet, or under Settings' mark. */
    @Test
    fun theKitMadeOnSettingsCardIsDrawnInsideSettingsSheet() = insideSettings(kit)

    /** Attack: a device link started on Settings' card Your devices drawn as a plain page that ends Settings' sheet. */
    @Test
    fun aDeviceLinkStartedOnSettingsCardIsDrawnInsideSettingsSheet() = insideSettings(deviceLink)

    /** Attack: a device link the engine brings while Settings stands drawn as a plain page that ends Settings' sheet. */
    @Test
    fun aDeviceLinkTheEngineBringsOverSettingsIsDrawnInsideSettingsSheet() = insideSettings(deviceLinkComes)

    /** Attack: a comparison opened from the prompt above Settings drawn as a plain page that ends Settings' sheet. */
    @Test
    fun aComparisonOpenedAboveSettingsIsDrawnInsideSettingsSheet() = insideSettings(comparison)

    /** Attack: a move opened from the offer above Settings drawn as a plain page that ends Settings' sheet. */
    @Test
    fun aMoveOpenedAboveSettingsIsDrawnInsideSettingsSheet() = insideSettings(move)

    /** Attack: a link the system hands over while Settings stands drawn as a plain page that ends Settings' sheet. */
    @Test
    fun aLinkHandedOverWhileSettingsStandsIsDrawnInsideSettingsSheet() = insideSettings(opened)

    /** Attack: the links the engine opens while Settings stands drawn as a plain page that ends Settings' sheet. */
    @Test
    fun theLinksTheEngineOpensOverSettingsAreDrawnInsideSettingsSheet() = insideSettings(linksPage)

    /** Attack: the contacts the engine opens while Settings stands drawn as a plain page that ends Settings' sheet. */
    @Test
    fun theContactsTheEngineOpensOverSettingsAreDrawnInsideSettingsSheet() = insideSettings(contactsPage)

    /** Attack: a page of the account drawn over the list, with no Settings under it, drawn in a sheet or carrying a base. */
    @Test
    fun thePagesOverTheListWithNoSettingsUnderThemCarryNoSheet() {
        for (road in listOf(deviceLinkComes, comparison, move, opened, linksPage, contactsPage)) {
            val b = SheetBed()
            road.open(b)
            assertFalse(b.m.settingsOnShow(), "the bed: no Settings under ${road.what}")
            assertTrue(b.ids().any { it.startsWith(road.root) }, "the bed: ${road.what} is the page drawn: ${b.ids()}")
            b.noSheet("${road.what} over the list")
            road.end(b)
            b.noSheet("${road.what} gone: the list")
            b.crashes.none()
        }
    }
}
