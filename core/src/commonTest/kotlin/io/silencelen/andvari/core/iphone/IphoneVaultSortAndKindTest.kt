package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The open vault's sort and its filter by kind, chosen from the bar's Sort and filter menu and held by the model for one opening. */
class IphoneVaultSortAndKindTest {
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

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val fake = fake(scene)
        val api = Hands(fake)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun snapshot(): AppSnapshot = api.snapshot
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun pick(id: String, list: IphoneRowList = screens.rows): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all(list).single { it.id == id }, id)

        /** A choice of the bar's Sort and filter menu, tapped. */
        fun choose(id: String) {
            pick(id).tap.press(emptyMap())
            seen()
        }

        /** The ids of the entries on the list, in their order; none where the list draws none. */
        fun shown(): List<String> = all().filterIsInstance<IphoneRow.Many>().singleOrNull { it.id == IphoneVaultRows.ITEMS }?.entries?.map { it.id }.orEmpty()

        fun items(list: List<ItemSummary>) {
            assertNotNull(api.handed, "the bed: a content is handed").change = { it.withItems(list) }
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(fake.fakeContent, "the bed: the vault is open")

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, snapshot().phase, "the bed: opened")
        }
    }

    private companion object {
        const val SORT = "vault.sortFilter.sort"
        const val KIND = "vault.sortFilter.kind"
        val CHOICES = listOf("all", "login", "note", "card")
        val WORDS = mapOf(
            "all" to IphonePlaceholder.LIST_ALL_TYPES,
            "login" to IphonePlaceholder.LIST_LOGINS,
            "note" to IphonePlaceholder.LIST_NOTES,
            "card" to IphonePlaceholder.LIST_CARDS,
        )

        fun ContentState.withItems(list: List<ItemSummary>): ContentState = ContentState(
            revision = revision, items = list, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun item(id: String, type: String, at: Long) = ItemSummary(id, "k9-name-$id", type, null, null, false, false, false, updatedAt = at)

        /** Four items in name order; two of them changed at the same time. */
        val FOUR = listOf(item("a", "login", 5), item("b", "note", 9), item("c", "card", 5), item("d", "login", 1))
    }

    private fun assertLabel(pick: IphoneRow.Pick, p: IphonePlaceholder, what: String) {
        val ph = assertIs<IphoneText.Ph>(pick.label, what)
        assertEquals(p, ph.placeholder, what)
        assertEquals(emptyList(), ph.args, what)
        assertFalse(pick.onOff, "$what: one of several")
    }

    /** The one chosen choice of the group whose ids start with [group]. */
    private fun chosen(b: Bed, group: String): String = b.all().filterIsInstance<IphoneRow.Pick>().filter { it.id.startsWith("$group.") && it.chosen }.single().id

    private fun emptyWords(b: Bed): IphonePlaceholder =
        assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(b.all().single { it.id == IphoneVaultRows.EMPTY }).text).placeholder

    /** Attack: the choices out of the bar's menu, with other words, on an item's page or in the new item's editor. */
    @Test
    fun theSortAndTheKindStandInTheBarsMenuOnTheListOnly() {
        val b = Bed()
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        val menu = b.press(IphoneVaultRows.SORT_FILTER).menu.map { it.id }
        assertEquals(listOf("$SORT.name", "$SORT.recent", "${IphoneVaultRows.SORT_FILTER}.gap.kind") + CHOICES.map { "$KIND.$it" }, menu)
        assertLabel(b.pick("$SORT.name"), IphonePlaceholder.LIST_SORT_NAME, "the sort by name")
        assertLabel(b.pick("$SORT.recent"), IphonePlaceholder.LIST_SORT_RECENT, "the sort by the last change")
        for (k in CHOICES) assertLabel(b.pick("$KIND.$k"), WORDS.getValue(k), k)
        assertEquals("$SORT.name", chosen(b, SORT), "by name")
        assertEquals("$KIND.all", chosen(b, KIND), "every kind")
        assertTrue(b.all().filterIsInstance<IphoneRow.Pick>().filter { it.id.startsWith("vault.sortFilter.") }.all { it.enabled }, "free: enabled")

        b.screens.actions.openItem(assertNotNull(b.m.contentState.value).items.single().itemId)
        assertNotNull(b.m.itemOnShow.value, "the bed: the page")
        assertTrue(b.ids().none { it.startsWith(IphoneVaultRows.SORT_FILTER) }, "the page: ${b.ids()}")
        b.screens.actions.closeItem()
        b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(b.m.addingOnShow(), "the bed: the editor")
        assertTrue(b.ids().none { it.startsWith(IphoneVaultRows.SORT_FILTER) }, "the editor: ${b.ids()}")

        // Busy: no choice is enabled.
        val c = Bed()
        val s = c.snapshot()
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val l = IphoneVaultRows.open(IphoneForm(c.m, null, {}, {}), c.m, "case", { busy }, c.screens.actions) { it }
        assertFalse(c.press(IphoneVaultRows.SORT_FILTER, l).enabled, "busy: the menu")
        for (id in listOf("$SORT.name", "$SORT.recent") + CHOICES.map { "$KIND.$it" }) assertFalse(c.pick(id, l).enabled, "busy: $id")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: the sort does not change, orders the other way, loses the name order of a tie, or keeps its check mark. */
    @Test
    fun theSortTurnsToTheLastChangeAndBack() {
        val b = Bed()
        b.items(FOUR)
        assertEquals(listOf("a", "b", "c", "d"), b.shown(), "the bed: name order")
        b.choose("$SORT.recent")
        assertTrue(b.m.listByRecent)
        assertEquals("$SORT.recent", chosen(b, SORT), "chosen")
        assertEquals(listOf("b", "a", "c", "d"), b.shown(), "newest first, a tie in name order")
        b.choose("$SORT.recent")
        assertTrue(b.m.listByRecent, "the chosen one again changes nothing")
        b.choose("$SORT.name")
        assertFalse(b.m.listByRecent)
        assertEquals("$SORT.name", chosen(b, SORT), "chosen again")
        assertEquals(listOf("a", "b", "c", "d"), b.shown(), "name order again")
        b.crashes.none()
    }

    /** Attack: a choice not applied, its check mark left on another, or a kind not one of the four taken. */
    @Test
    fun theKindIsChosenFromItsChoices() {
        val b = Bed()
        b.items(FOUR)
        b.choose("$KIND.login")
        assertEquals(listOf("a", "d"), b.shown(), "only logins")
        assertEquals("$KIND.login", chosen(b, KIND), "login chosen")

        b.choose("$SORT.recent")
        b.choose("$KIND.card")
        assertEquals(listOf("c"), b.shown(), "only cards")
        b.choose("$KIND.all")
        assertEquals(listOf("b", "a", "c", "d"), b.shown(), "everything again, by the last change")
        assertEquals("$KIND.all", chosen(b, KIND), "all chosen")

        // A choice that is not one of the four changes nothing.
        b.screens.actions.chooseListKind("k9-kind")
        assertEquals("all", b.m.listKind, "not a kind")
        b.crashes.none()
    }

    /** Attack: the kind and the search not cut together, or an empty list said as the other one. */
    @Test
    fun theKindAndTheSearchCutTogetherAndTheEmptyLineSaysWhich() {
        val b = Bed()
        assertEquals(IphonePlaceholder.VAULT_EMPTY, emptyWords(b), "the bed: empty")
        b.choose("$KIND.note")
        assertEquals(IphonePlaceholder.VAULT_EMPTY, emptyWords(b), "an empty vault, a kind chosen")

        val f = b.fakeContent()
        f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Train", "k9-user", "k9-unseen-word", "https://train.example")
        f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Travel", "4111111111114242", "12", "2031")
        f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "k9-user-two", "k9-unseen-word", "https://bank.example")
        b.seen()
        assertEquals(IphonePlaceholder.VAULT_NO_MATCH, emptyWords(b), "a kind that leaves nothing")
        assertFalse(IphoneVaultRows.ITEMS in b.ids())

        b.choose("$KIND.login")
        b.screens.typed(IphoneVaultRows.SEARCH, "Tra")
        val names = assertNotNull(b.m.contentState.value).items.associate { it.itemId to it.name }
        assertEquals(listOf("Train"), b.shown().map { names[it] }, "a login matching the search")
        b.choose("$KIND.note")
        assertEquals(IphonePlaceholder.VAULT_NO_MATCH, emptyWords(b), "searched and cut to nothing")
        b.crashes.none()
    }

    /** Attack: a sort or a kind of one opening still in force in the next. */
    @Test
    fun anUnlockStartsByNameWithAllKinds() {
        val b = Bed()
        b.items(FOUR)
        b.choose("$SORT.recent")
        b.choose("$KIND.card")
        assertTrue(b.m.listByRecent && b.m.listKind == "card", "the bed: both changed")
        b.press(IphoneVaultRows.LOCK).tap.press(emptyMap())
        b.seen()
        assertTrue(b.snapshot().phase != AppPhase.UNLOCKED, "the bed: locked")
        assertFalse(b.m.listByRecent, "locked: let go")
        assertEquals("all", b.m.listKind, "locked: let go")
        b.unlock()
        assertFalse(b.m.listByRecent, "by name")
        assertEquals("all", b.m.listKind, "all kinds")
        assertEquals("$SORT.name", chosen(b, SORT), "after the unlock")
        assertEquals("$KIND.all", chosen(b, KIND), "after the unlock")

        val c = Bed()
        c.items(FOUR)
        c.choose("$SORT.recent")
        c.choose("$KIND.card")
        assertTrue(c.m.listKind == "card", "the bed: a kind in force")
        c.m.close()
        assertFalse(c.m.listByRecent, "closed: let go")
        assertEquals("all", c.m.listKind, "closed: the kind let go")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: an entry tapped and the page closed: the kind unsaid, or a choice of the menu acting on the page. */
    @Test
    fun anOpenedItemLeavesTheKindInForce() {
        val b = Bed()
        b.fakeContent().seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "k9-user", "k9-word", "https://bank.example")
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        b.choose("$KIND.login")
        val kept = b.pick("$KIND.note")
        val before = b.shown()
        assertEquals(1, before.size, "the bed: cut to logins")
        val entry = b.all().filterIsInstance<IphoneRow.Many>().single { it.id == IphoneVaultRows.ITEMS }.entries.single()
        entry.tap.press(emptyMap())
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the bed: the page stands")
        kept.tap.press(emptyMap())
        b.screens.actions.chooseListKind("note")
        assertEquals("login", b.m.listKind, "no choice acts on the page")
        b.screens.actions.closeItem()
        b.seen()
        assertNull(b.m.itemOnShow.value, "the bed: the page closed")
        assertEquals("login", b.m.listKind, "the kind stays in force")
        assertEquals("$KIND.login", chosen(b, KIND), "its check mark")
        assertEquals(before, b.shown(), "the list is cut as before")
        b.crashes.none()
    }

    /** Attack: an id twice on a list, a scene that builds no list, or a call missing from the fault table. */
    @Test
    fun noIdTwiceEverySceneBuildsAndTheFaultTableHoldsTheCalls() {
        val b = Bed()
        b.items(FOUR)
        val lists = ArrayList<List<String>>()
        lists += b.ids()
        b.choose("$KIND.note")
        lists += b.ids()
        b.choose("$SORT.recent")
        lists += b.ids()
        for (ids in lists) assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")

        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            val l = c.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertTrue(c.ids(l).none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(c.ids(l).size, c.ids(l).toSet().size, "$scene: no id twice")
        }

        val names = faultRows.map { it.name }.toSet()
        for (call in listOf("toggleListSort", "chooseListKind")) {
            assertTrue("actions.$call" in names, call)
        }
        b.crashes.none()
    }
}
