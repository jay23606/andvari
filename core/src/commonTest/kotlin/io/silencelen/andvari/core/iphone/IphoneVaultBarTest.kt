package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ContentVault
import io.silencelen.andvari.core.app.content.ContentVaultState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The open vault list's bar: the large title "Vault" as its first row; Settings at the leading edge; at the trailing edge
 * Sort and filter, Lock and New, in that order; New's menu of the three kinds and Sort and filter's menu of today's sort,
 * kind and vault choices, the chosen one of each group checked. The in-place Add, kind and vault presses are gone.
 */
class IphoneVaultBarTest {
    /** The content as handed, its state changed by [change] where one is set. */
    private class Changed(val inner: VaultContent) : VaultContent by inner {
        var change: ((ContentState) -> ContentState)? = null
        override val state: ContentState get() = inner.state.let { s -> change?.invoke(s) ?: s }
    }

    /** The fake, handing its open content through [Changed], the same object for the same content. */
    private class Hands(val fake: FakeAppApi) : AppApi by fake {
        var handed: Changed? = null

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Changed(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val api = Hands(fake)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

        /** The list's own rows, the frame's left out, as Swift reads them: a menu's items stay inside their press. */
        fun own(list: IphoneRowList = screens.rows): List<IphoneRow> = list.rows.filter { !it.id.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun pick(id: String, list: IphoneRowList = screens.rows): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all(list).single { it.id == id }, id)
        fun tap(id: String) {
            when (val r = all().single { it.id == id }) {
                is IphoneRow.Press -> r.tap.press(emptyMap())
                is IphoneRow.Pick -> r.tap.press(emptyMap())
                else -> throw AssertionError("$id is no press")
            }
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(fake.fakeContent, "the bed: the vault is open")

        /** The ids of the entries on the list, in their order; none where the list draws none. */
        fun shown(): List<String> = all().filterIsInstance<IphoneRow.Many>().singleOrNull { it.id == IphoneVaultRows.ITEMS }?.entries?.map { it.id }.orEmpty()

        /** The content's state changed by [change] from now on. */
        fun state(change: (ContentState) -> ContentState) {
            assertNotNull(api.handed, "the bed: a content is handed").change = change
            seen()
        }

        /** The list built over this snapshot said busy by the engine. */
        fun busyList(): IphoneRowList {
            val s = api.snapshot
            val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { busy }, screens.actions) { it }
        }
    }

    private companion object {
        const val TITLE = "vault.title"
        const val SETTINGS = "vault.settings"
        const val LOCK = "vault.lock"
        const val NEW = "vault.new"
        const val SORT_FILTER = "vault.sortFilter"
        const val SEARCH = "vault.search"

        val SORT_IDS = listOf("$SORT_FILTER.sort.name", "$SORT_FILTER.sort.recent")
        val KIND_IDS = listOf("all", "login", "note", "card").map { "$SORT_FILTER.kind.$it" }

        fun ContentState.with(v: List<ContentVault> = vaults, list: List<ItemSummary> = items, stopped: Boolean = serverStopped): ContentState = ContentState(
            revision = revision, items = list, query = query, vaults = v, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = stopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun vault(id: String, name: String, closed: String? = null) = ContentVault(
            vaultId = id, name = name, personal = id == "v1", role = "owner",
            access = if (closed != null) ContentVaultState.CLOSED_FOR_WRITING else ContentVaultState.WRITABLE, closedLine = closed,
        )

        val V1 = vault("v1", "k9-vault-one")
        val V2 = vault("v2", "k9-vault-two", "k9-closed-two")

        fun item(id: String, type: String, vaultId: String, at: Long) =
            ItemSummary(id, "k9-name-$id", type, null, null, false, false, false, vaultId = vaultId, updatedAt = at)

        /** Four items in name order across two vaults. */
        val FOUR = listOf(item("a", "login", "v1", 5), item("b", "note", "v2", 9), item("c", "card", "v1", 7), item("d", "login", "v2", 1))
    }

    private fun words(text: IphoneText): String = text.shown()

    private fun ph(text: IphoneText, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, what).placeholder

    /** Attack: the large title gone, not first, small, or in other words than the approved words "Vault". */
    @Test
    fun theListsFirstRowIsItsLargeTitleVault() {
        val b = Bed()
        val title = assertIs<IphoneRow.Title>(b.own().first(), "the list's first own row: ${b.ids()}")
        assertEquals(TITLE, title.id)
        assertFalse(title.small, "a large title, which the bar draws")
        assertEquals(IphonePlaceholder.VAULT_TITLE, ph(title.text, "the title"))
        assertEquals("Vault", words(title.text))
        assertTrue("Vault".encodeToByteArray().contentEquals(words(title.text).encodeToByteArray()), "the title's bytes")
        assertEquals(1, b.all().count { it is IphoneRow.Title && !it.small }, "one large title")
        b.crashes.none()
    }

    /** Attack: a bar press out of its order or edge, with a wrong symbol or words, or a fifth trailing press. */
    @Test
    fun theBarHoldsSettingsThenSortAndFilterLockAndNew() {
        val b = Bed()
        val bar = b.own().filterIsInstance<IphoneRow.Press>().filter { it.place != IphonePressPlace.LIST }
        assertEquals(listOf(SETTINGS), bar.filter { it.place == IphonePressPlace.BAR_LEADING }.map { it.id }, "leading")
        // Sync now stands first at rest; the sync mark takes its place while a sync runs.
        assertEquals(listOf(IphoneVaultRows.SYNC_NOW, SORT_FILTER, LOCK, NEW), bar.filter { it.place == IphonePressPlace.BAR_TRAILING }.map { it.id }, "trailing, in order")
        val sort = b.press(SORT_FILTER)
        assertEquals("line.3.horizontal.decrease.circle", sort.symbol)
        assertEquals(IphonePlaceholder.VAULT_SORT_FILTER, ph(sort.label, "Sort and filter"))
        assertEquals("Sort and filter", words(sort.label))
        val new = b.press(NEW)
        assertEquals("plus", new.symbol)
        assertEquals(IphonePlaceholder.NEW_ITEM, ph(new.label, "New"))
        assertEquals("New item", words(new.label))
        for (p in bar) {
            assertNull(p.barRole, "${p.id}: a symbol press")
            assertNull(p.under, p.id)
            assertTrue(p.style != IphonePressStyle.DANGER, p.id)
        }
        assertTrue(sort.enabled && new.enabled, "free: enabled")
        b.crashes.none()
    }

    /** Attack: the boxed Add, the sort, kind and vault presses, or any of their expanded choices still in the rows. */
    @Test
    fun theInPlaceAddKindAndVaultPressesAreGone() {
        val b = Bed()
        b.state { it.with(v = listOf(V1, V2), list = FOUR) }
        val rows = b.own().map { it.id }
        val gone = listOf(IphoneVaultRows.ADD, IphoneVaultRows.ADD_CANCEL, IphoneVaultRows.SORT, IphoneVaultRows.KIND, IphoneVaultRows.KIND_CANCEL, IphoneVaultRows.VAULT_IN)
        for (id in gone) {
            assertTrue(b.ids().none { it == id || it.startsWith("$id.") && it != IphoneVaultRows.VAULT_IN_CLOSED_LINE }, "$id gone: ${b.ids()}")
        }
        val listPresses = b.own().filterIsInstance<IphoneRow.Press>().filter { it.place == IphonePressPlace.LIST }
        val shownWords = listPresses.mapNotNull { (it.label as? IphoneText.Ph)?.placeholder }
        for (p in listOf(IphonePlaceholder.ITEM_ADD, IphonePlaceholder.LIST_SORT_NAME, IphonePlaceholder.LIST_SORT_RECENT, IphonePlaceholder.LIST_ALL_TYPES, IphonePlaceholder.LIST_ALL_VAULTS)) {
            assertFalse(p in shownWords, "no press of the rows says ${p.name}")
        }
        assertTrue(rows.indexOf(SEARCH) >= 0, "the bed: the list")
        assertTrue(b.own().none { it is IphoneRow.Pick }, "no choice stands in the rows")
        b.crashes.none()
    }

    /** Attack: a New item out of order, with other words or symbols, or one that opens the editor of another kind. */
    @Test
    fun theNewMenuOpensTheEditorOfItsKindUnderTheSameWords() {
        val want = listOf(Triple("login", IphonePlaceholder.NEW_LOGIN, "key"), Triple("card", IphonePlaceholder.NEW_CARD, "creditcard"), Triple("note", IphonePlaceholder.NEW_NOTE, "note.text"))
        val text = mapOf("login" to "New login", "card" to "New card", "note" to "New note")
        for ((kind, placeholder, symbol) in want) {
            val b = Bed()
            val menu = b.press(NEW).menu
            assertEquals(want.map { "$NEW.${it.first}" }, menu.map { it.id }, "the three kinds in order")
            val item = assertIs<IphoneRow.Press>(menu.single { it.id == "$NEW.$kind" })
            assertEquals(placeholder, ph(item.label, kind))
            assertEquals(text.getValue(kind), words(item.label))
            assertEquals(symbol, item.symbol)
            assertEquals(IphonePressPlace.LIST, item.place, "$kind: in its menu")
            b.tap(item.id)
            val adding = assertNotNull(b.m.addingOnShow(), "$kind: the editor stands")
            assertEquals(kind, adding.kind)
            val title = assertIs<IphoneRow.Title>(b.all().single { it.id == "${IphoneItemNewRows.ROOT}.${adding.number}.title" })
            assertEquals(placeholder, ph(title.text, "$kind: the editor's title"))
            assertEquals(text.getValue(kind), words(title.text), "$kind: the title says what the menu said")
            assertFalse(words(title.text).contains("Secure"), "never New Secure note")
            assertTrue(b.ids().none { it == NEW || it == SORT_FILTER }, "$kind: the editor draws neither menu: ${b.ids()}")
            b.crashes.none()
        }
    }

    /** Attack: New offered where nothing can be saved, or its menu enabled while the engine is busy. */
    @Test
    fun newStandsOnlyWhereSomethingCanBeSavedAndRestsWhileBusy() {
        val b = Bed()
        val busy = b.busyList()
        assertFalse(b.press(NEW, busy).enabled, "busy: New off")
        assertFalse(b.press(SORT_FILTER, busy).enabled, "busy: Sort and filter off")
        for (r in b.press(NEW, busy).menu) assertFalse(assertIs<IphoneRow.Press>(r).enabled, "busy: ${r.id}")
        for (r in b.press(SORT_FILTER, busy).menu.filterIsInstance<IphoneRow.Pick>()) assertFalse(r.enabled, "busy: ${r.id}")

        b.state { it.with(stopped = true) }
        assertTrue(b.ids().none { it == NEW || it.startsWith("$NEW.") }, "server stopped: no New: ${b.ids()}")
        assertTrue(SORT_FILTER in b.ids(), "server stopped: Sort and filter stays")
        b.crashes.none()
    }

    /** Attack: a group out of order, a gap missing, the wrong choice checked, or a choice that does not hold what it names. */
    @Test
    fun theSortAndFilterMenuHoldsTodaysChoicesTheChosenOneChecked() {
        val b = Bed()
        b.state { it.with(v = listOf(V1), list = FOUR) }
        val one = b.press(SORT_FILTER).menu
        assertEquals(SORT_IDS + "$SORT_FILTER.gap.kind" + KIND_IDS, one.map { it.id }, "one vault: no vault group")
        assertIs<IphoneRow.Gap>(one[2])
        val sortWords = one.take(2).map { ph(assertIs<IphoneRow.Pick>(it).label, it.id) }
        assertEquals(listOf(IphonePlaceholder.LIST_SORT_NAME, IphonePlaceholder.LIST_SORT_RECENT), sortWords)
        val kindWords = one.drop(3).map { ph(assertIs<IphoneRow.Pick>(it).label, it.id) }
        assertEquals(listOf(IphonePlaceholder.LIST_ALL_TYPES, IphonePlaceholder.LIST_LOGINS, IphonePlaceholder.LIST_NOTES, IphonePlaceholder.LIST_CARDS), kindWords)
        for (r in one.filterIsInstance<IphoneRow.Pick>()) assertFalse(r.onOff, "${r.id}: one of several")
        assertEquals(listOf(SORT_IDS[0], KIND_IDS[0]), one.filterIsInstance<IphoneRow.Pick>().filter { it.chosen }.map { it.id }, "by name, every kind")

        // The sort: its choice holds, its chosen one taps to nothing.
        b.tap(SORT_IDS[1])
        assertTrue(b.m.listByRecent, "by the last change")
        assertEquals(listOf("b", "c", "a", "d"), b.shown(), "newest first")
        assertTrue(b.pick(SORT_IDS[1]).chosen && !b.pick(SORT_IDS[0]).chosen, "the check follows")
        b.tap(SORT_IDS[1])
        assertTrue(b.m.listByRecent, "the chosen one again changes nothing")
        b.tap(SORT_IDS[0])
        assertFalse(b.m.listByRecent, "by name again")

        // The kind.
        b.tap("$SORT_FILTER.kind.login")
        assertEquals("login", b.m.listKind)
        assertEquals(listOf("a", "d"), b.shown(), "logins only")
        assertTrue(b.pick("$SORT_FILTER.kind.login").chosen && !b.pick(KIND_IDS[0]).chosen, "the check follows")
        b.tap(KIND_IDS[0])
        assertEquals(IphoneVaultRows.KIND_ALL, b.m.listKind)
        assertEquals(FOUR.map { it.itemId }, b.shown())
        b.crashes.none()
    }

    /** Attack: the vault group with one vault, a vault out of the content's order, its closed line lost, or a choice not held. */
    @Test
    fun theVaultGroupStandsWithTwoVaultsAndCarriesTheClosedLine() {
        val b = Bed()
        b.state { it.with(v = listOf(V1, V2), list = FOUR) }
        val menu = b.press(SORT_FILTER).menu
        val vaults = listOf("$SORT_FILTER.vault.all", "$SORT_FILTER.vault.v1", "$SORT_FILTER.vault.v2")
        assertEquals(SORT_IDS + "$SORT_FILTER.gap.kind" + KIND_IDS + "$SORT_FILTER.gap.vault" + vaults, menu.map { it.id })
        val all = b.pick(vaults[0])
        assertEquals(IphonePlaceholder.LIST_ALL_VAULTS, ph(all.label, "every vault"))
        assertTrue(all.chosen, "every vault in force")
        assertEquals(V1.name, assertIs<IphoneText.Plain>(b.pick(vaults[1]).label).text)
        assertNull(b.pick(vaults[1]).detail, "an open vault: no second line")
        assertEquals("k9-closed-two", assertIs<IphoneText.Plain>(assertNotNull(b.pick(vaults[2]).detail)).text, "the closed line as the second line")

        b.tap(vaults[2])
        assertEquals("v2", b.m.listVault)
        assertEquals(listOf("b", "d"), b.shown(), "cut to the vault")
        assertTrue(b.pick(vaults[2]).chosen && !b.pick(vaults[0]).chosen, "the check follows")
        val closed = assertIs<IphoneRow.Line>(b.all().single { it.id == IphoneVaultRows.VAULT_IN_CLOSED_LINE })
        assertEquals("k9-closed-two", assertIs<IphoneText.Plain>(closed.text).text, "the closed line of the vault in force above the items")
        val ids = b.ids()
        assertTrue(ids.indexOf(SEARCH) < ids.indexOf(IphoneVaultRows.VAULT_IN_CLOSED_LINE) && ids.indexOf(IphoneVaultRows.VAULT_IN_CLOSED_LINE) < ids.indexOf(IphoneVaultRows.ITEMS), "$ids")
        b.tap(vaults[0])
        assertEquals(IphoneVaultRows.VAULT_ALL, b.m.listVault)
        assertTrue(b.ids().none { it == IphoneVaultRows.VAULT_IN_CLOSED_LINE }, "every vault: no closed line")
        b.crashes.none()
    }

    /** Attack: a choice of the menu that still acts while an item's page stands in place of the list. */
    @Test
    fun aChoiceKeptFromTheListActsNotOnAnItemsPage() {
        val b = Bed()
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        val kept = b.pick("$SORT_FILTER.kind.note")
        val keptNew = assertIs<IphoneRow.Press>(b.press(NEW).menu.first())
        b.screens.actions.openItem(b.fakeContent().state.items.single().itemId)
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the bed: the page")
        kept.tap.press(emptyMap())
        keptNew.tap.press(emptyMap())
        b.seen()
        assertEquals(IphoneVaultRows.KIND_ALL, b.m.listKind, "the kind kept as it was")
        assertNull(b.m.addingOnShow(), "no editor opened")
        b.crashes.none()
    }
}
