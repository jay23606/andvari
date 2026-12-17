package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ask before a secret is shown or copied, and sheets: no sheet opens over an ask that stands (it is answered or
 * withdrawn first); an ask opened while a sheet stands is drawn in the sheet's list only, never in its base, and its
 * answer shows nothing in the base; a lock during it ends the ask, the sheet and the base together.
 */
class IphoneSheetAskAgainTest {
    /** What each request handed back, in order. */
    private val got = ArrayList<String?>()

    private fun panel(b: SheetBed, l: IphoneRowList = b.list()): IphoneRow.Ask? =
        b.rows(l).filterIsInstance<IphoneRow.Ask>().singleOrNull { it.id == IphoneAskAgainRows.PANEL }

    /** A request of the login's password for [use], raised on the fake as the engine raises one. */
    private fun request(b: SheetBed, use: SecretUse = SecretUse.SHOW) {
        b.fake.requestSecret(b.login, SecretField.PASSWORD, use) { got += it }
        b.seen()
        assertNotNull(panel(b), "the bed: the ask stands")
    }

    private fun cancel(b: SheetBed) {
        assertNotNull(panel(b), "the bed: the ask stands").no.tap.press(emptyMap())
        b.seen()
        assertNull(panel(b), "the bed: the ask withdrawn")
    }

    private fun answer(b: SheetBed) {
        assertNotNull(panel(b), "the bed: the ask stands").yes.tap.press(mapOf(IphoneAskAgainRows.FIELD to FakeScenes.PASSWORD))
        b.seen()
        assertNull(panel(b), "the bed: the ask answered")
    }

    /** The press [id] pressed where the list on show draws it; nothing where it draws none (a list may leave it out under an ask). */
    private fun pressWhereDrawn(b: SheetBed, id: String) {
        b.rows().filterIsInstance<IphoneRow.Press>().singleOrNull { it.id == id }?.tap?.press(emptyMap())
        b.seen()
    }

    /** No row of [base] is an ask or a row of one, at any depth. */
    private fun noAskIn(b: SheetBed, base: IphoneRowList, what: String) {
        val asks = b.rows(base).filterIsInstance<IphoneRow.Ask>().map { it.id }
        assertEquals(emptyList(), asks, "$what: no ask in the base")
        assertTrue(b.ids(base).none { it.startsWith("ask.") }, "$what: no row of the ask in the base")
    }

    /**
     * Attack: Settings, an item's editor or a new item opened, by the model's calls or by their presses, over an ask that
     * stands, so that the ask stands on a base or under a sheet; the sheet refused once the ask was answered or withdrawn.
     */
    @Test
    fun noSheetOpensOverAStandingAsk() {
        // Settings, on the list.
        val s = SheetBed()
        request(s)
        s.actions.openSettings()
        s.seen()
        assertFalse(s.m.settingsOnShow(), "Settings by the call: not over the ask")
        s.noSheet("Settings by the call over the ask")
        pressWhereDrawn(s, IphoneVaultRows.SETTINGS)
        assertFalse(s.m.settingsOnShow(), "Settings by its press: not over the ask")
        s.noSheet("Settings by its press over the ask")
        assertNotNull(panel(s), "the ask still stands")
        cancel(s)
        s.settings()
        s.inSheet(SheetKeys.SETTINGS, "Settings once the ask was withdrawn")
        s.crashes.none()

        // An item's editor, on the item's page.
        val e = SheetBed()
        e.openItem(e.login)
        request(e)
        e.actions.openItemEditor(e.login)
        e.seen()
        assertNull(e.m.itemOnShow.value?.editor, "the editor by the call: not over the ask")
        e.noSheet("the editor by the call over the ask")
        pressWhereDrawn(e, SheetKeys.EDIT_ROOT + e.login)
        assertNull(e.m.itemOnShow.value?.editor, "the editor by its press: not over the ask")
        e.noSheet("the editor by its press over the ask")
        assertNotNull(panel(e), "the ask still stands")
        answer(e)
        assertEquals(SheetKeys.PASSWORD, got.lastOrNull(), "the bed: the answer handed the value to its request")
        e.edit(e.login)
        e.inSheet(SheetKeys.EDIT, "the editor once the ask was answered")
        e.crashes.none()

        // A new item, on the list.
        val n = SheetBed()
        request(n)
        n.actions.openAddingItem("login")
        n.seen()
        assertNull(n.m.addingItem, "a new item by the call: not over the ask")
        n.noSheet("a new item by the call over the ask")
        pressWhereDrawn(n, "${IphoneVaultRows.NEW}.login")
        assertNull(n.m.addingItem, "a new item by its press: not over the ask")
        n.noSheet("a new item by its press over the ask")
        assertNotNull(panel(n), "the ask still stands")
        cancel(n)
        n.add("login")
        n.inSheet(SheetKeys.NEW, "a new item once the ask was withdrawn")
        n.crashes.none()
    }

    /**
     * Attack: an ask opened while a sheet stands drawn in the base, or the sheet's key lost for it; the answer's value
     * drawn in the base, or the base made again with a reveal.
     */
    @Test
    fun anAskOpenedInASheetStandsInItsListOnlyAndTheBaseTakesNoReveal() {
        // Settings: turning the ask off is itself asked.
        val s = SheetBed()
        s.settings()
        assertIs<IphoneRow.Pick>(s.row(IphoneAskAgainRows.SWITCH)).tap.press(emptyMap())
        s.seen()
        assertNotNull(panel(s), "the ask stands in Settings' list")
        noAskIn(s, s.inSheet(SheetKeys.SETTINGS, "an ask inside Settings"), "Settings")
        cancel(s)
        s.inSheet(SheetKeys.SETTINGS, "Settings after the ask")
        s.crashes.none()

        // An editor: a show asked and answered while it stands.
        val e = SheetBed()
        e.edit(e.login)
        request(e)
        noAskIn(e, e.inSheet(SheetKeys.EDIT, "an ask inside the editor"), "the editor")
        answer(e)
        assertEquals(SheetKeys.PASSWORD, got.lastOrNull(), "the bed: the answer handed the value to its request")
        val after = e.inSheet(SheetKeys.EDIT, "the editor after the answer")
        val shown = sheetWords(e.rows(after)).filter { SheetKeys.PASSWORD in it }
        assertEquals(emptyList(), shown, "the base shows nothing the answer gave")
        noAskIn(e, after, "the editor after the answer")
        e.crashes.none()

        // A new item: a copy asked while it stands.
        val n = SheetBed()
        n.add("login")
        request(n, SecretUse.CLIPBOARD_COPY)
        noAskIn(n, n.inSheet(SheetKeys.NEW, "an ask inside a new item"), "a new item")
        cancel(n)
        n.inSheet(SheetKeys.NEW, "the new item after the ask")
        n.crashes.none()
    }

    /** Attack: a lock during an ask inside a sheet leaves the ask, the sheet or the base on the next list. */
    @Test
    fun aLockDuringAnAskInASheetEndsTheAskTheSheetAndTheBase() {
        val opens = listOf<Pair<String, (SheetBed) -> Unit>>(
            SheetKeys.SETTINGS to { b ->
                b.settings()
                assertIs<IphoneRow.Pick>(b.row(IphoneAskAgainRows.SWITCH)).tap.press(emptyMap())
                b.seen()
            },
            SheetKeys.EDIT to { b ->
                b.edit(b.login)
                request(b)
            },
            SheetKeys.NEW to { b ->
                b.add("login")
                request(b)
            },
        )
        for ((key, open) in opens) {
            val b = SheetBed()
            open(b)
            assertNotNull(panel(b), "$key: the bed: the ask stands")
            b.inSheet(key, "$key: the bed")
            b.actions.lock()
            b.seen()
            assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "$key: the bed: locked")
            assertTrue(b.ids().none { it.startsWith("ask.") }, "$key: no ask after the lock: ${b.ids()}")
            b.noSheet("$key: after the lock")
            b.crashes.none()
        }
        assertTrue(got.none { it != null }, "no request was handed a value: $got")
    }
}
