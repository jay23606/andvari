package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ContentVault
import io.silencelen.andvari.core.app.content.ContentVaultState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The open vault's filter by vault, chosen from the bar's Sort and filter menu after the kinds and held by the model for one opening. */
class IphoneVaultFilterByVaultTest {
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
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The ids of the entries on the list, in their order; none where the list draws none. */
        fun shown(): List<String> = all().filterIsInstance<IphoneRow.Many>().singleOrNull { it.id == IphoneVaultRows.ITEMS }?.entries?.map { it.id }.orEmpty()

        /** The content lists [vaults] and, where [items] is set, those items searched by the content's query. */
        fun list(vaults: List<ContentVault>, items: List<ItemSummary>? = SIX) {
            assertNotNull(api.handed, "the bed: a content is handed").change = { s ->
                val searched = items?.filter { s.query.isEmpty() || it.name.contains(s.query) } ?: s.items
                s.withList(vaults, searched)
            }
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
        const val SORT_FILTER = "vault.sortFilter"
        const val KIND = "vault.sortFilter.kind"
        const val SORT = "vault.sortFilter.sort"
        const val IN = "vault.sortFilter.vault"
        const val CLOSED_LINE = "vault.in.closedLine"

        fun ContentState.withList(v: List<ContentVault>, list: List<ItemSummary>): ContentState = ContentState(
            revision = revision, items = list, query = query, vaults = v, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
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
        val V2 = vault("v2", "k9-vault-two")

        /** A closed vault with the same name as [V2]. */
        val V3 = vault("v3", "k9-vault-two", "k9-closed-three")
        val THREE = listOf(V1, V2, V3)

        fun item(id: String, type: String, vaultId: String, at: Long) =
            ItemSummary(id, "k9-name-$id", type, null, null, false, false, false, vaultId = vaultId, updatedAt = at)

        /** Six items in name order across the three vaults. */
        val SIX = listOf(
            item("a", "login", "v1", 5), item("b", "note", "v2", 9), item("c", "login", "v2", 7),
            item("d", "card", "v1", 1), item("e", "login", "v2", 8), item("f", "note", "v3", 2),
        )
    }

    private fun pick(b: Bed, id: String, list: IphoneRowList = b.screens.rows): IphoneRow.Pick = assertIs<IphoneRow.Pick>(b.all(list).single { it.id == id }, id)

    private fun assertAllVaults(pick: IphoneRow.Pick, what: String) {
        val ph = assertIs<IphoneText.Ph>(pick.label, what)
        assertEquals(IphonePlaceholder.LIST_ALL_VAULTS, ph.placeholder, what)
        assertEquals(emptyList(), ph.args, what)
        assertFalse(pick.onOff, what)
    }

    private fun assertNamed(pick: IphoneRow.Pick, name: String, what: String) {
        assertEquals(name, assertIs<IphoneText.Plain>(pick.label, what).text, what)
        assertFalse(pick.onOff, what)
    }

    private fun emptyWords(b: Bed): IphonePlaceholder = assertIs<IphoneText.Ph>(b.line(IphoneVaultRows.EMPTY).text).placeholder

    /** A choice of the bar's Sort and filter menu, tapped. */
    private fun tapChoice(b: Bed, id: String) {
        pick(b, id).tap.press(emptyMap())
        b.seen()
    }

    /** The vault [id] chosen from the bar's Sort and filter menu. */
    private fun choose(b: Bed, id: String) = tapChoice(b, "$IN.$id")

    /** The one chosen choice of the vault group; null where the menu has no vault group. */
    private fun chosenVault(b: Bed): String? = b.all().filterIsInstance<IphoneRow.Pick>().filter { it.id.startsWith("$IN.") && it.chosen }.map { it.id }.singleOrNull()

    /** Attack: the vault group with one vault, out of place, with other words, on an item's page or in the new item's editor. */
    @Test
    fun theVaultGroupStandsAfterTheKindsWhereMoreThanOneVaultIsListed() {
        val b = Bed()
        b.list(listOf(V1))
        assertTrue(b.ids().none { it.startsWith("$IN.") || it == "$SORT_FILTER.gap.vault" }, "one vault: ${b.ids()}")
        assertEquals(SIX.map { it.itemId }, b.shown(), "one vault: nothing cut")
        b.screens.actions.chooseListVault("v1")
        assertEquals(IphoneVaultRows.VAULT_ALL, b.m.listVault, "one vault: no choice taken")

        b.list(THREE)
        val menu = b.press(SORT_FILTER).menu.map { it.id }
        val at = menu.indexOf("$KIND.card")
        assertEquals(listOf("$SORT_FILTER.gap.vault", "$IN.all", "$IN.v1", "$IN.v2", "$IN.v3"), menu.subList(at + 1, menu.size), "$menu")
        assertAllVaults(pick(b, "$IN.all"), "every vault")
        assertTrue(pick(b, "$IN.all").chosen, "every vault in force")
        assertNamed(pick(b, "$IN.v1"), V1.name, "v1")
        assertNamed(pick(b, "$IN.v2"), V2.name, "v2")
        assertNamed(pick(b, "$IN.v3"), V3.name, "v3")
        for (id in listOf("all", "v1", "v2", "v3")) assertTrue(pick(b, "$IN.$id").enabled, "free: $id")

        val c = Bed()
        c.list(THREE, null)
        c.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        c.seen()
        assertTrue("$IN.all" in c.ids(), "the bed: the group")
        c.screens.actions.openItem(c.fakeContent().state.items.single().itemId)
        assertNotNull(c.m.itemOnShow.value, "the bed: the page")
        assertTrue(c.ids().none { it.startsWith(IN) }, "the page: ${c.ids()}")
        c.screens.actions.chooseListVault("v2")
        assertEquals(IphoneVaultRows.VAULT_ALL, c.m.listVault, "the page: no choice taken")
        c.screens.actions.closeItem()
        c.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(c.m.addingOnShow(), "the bed: the editor")
        assertTrue(c.ids().none { it.startsWith(IN) }, "the editor: ${c.ids()}")

        // Busy: the choices are not enabled.
        val d = Bed()
        d.list(THREE)
        val s = d.snapshot()
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val l = IphoneVaultRows.open(IphoneForm(d.m, null, {}, {}), d.m, "case", { busy }, d.screens.actions) { it }
        for (id in listOf("all", "v1", "v2", "v3")) assertFalse(pick(d, "$IN.$id", l).enabled, "busy: $id")
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
    }

    /** Attack: an entry tapped, the page closed: the vault unsaid, or its check mark moved. */
    @Test
    fun anOpenedItemLeavesTheVaultInForce() {
        val b = Bed()
        val own = vault(FakeVaultContent.PERSONAL_VAULT_ID, "k9-vault-own")
        b.list(listOf(own, V2), null)
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        choose(b, FakeVaultContent.PERSONAL_VAULT_ID)
        val before = b.shown()
        assertEquals(1, before.size, "the bed: cut to the vault")
        val entry = b.all().filterIsInstance<IphoneRow.Many>().single { it.id == IphoneVaultRows.ITEMS }.entries.single()
        entry.tap.press(emptyMap())
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the bed: the page stands")
        b.screens.actions.closeItem()
        b.seen()
        assertNull(b.m.itemOnShow.value, "the bed: the page closed")
        assertEquals(own.vaultId, b.m.listVault, "the vault stays in force")
        assertEquals("$IN.${own.vaultId}", chosenVault(b), "its check mark")
        assertEquals(before, b.shown(), "the list is cut as before")
        b.crashes.none()
    }

    /** Attack: a choice not applied, its check mark left on another, or a vault the content does not list taken. */
    @Test
    fun theVaultIsChosenFromItsChoices() {
        val b = Bed()
        b.list(THREE)
        choose(b, "v2")
        assertEquals("v2", b.m.listVault)
        assertEquals(listOf("b", "c", "e"), b.shown())
        assertEquals("$IN.v2", chosenVault(b), "chosen")

        // A vault the content does not list.
        b.screens.actions.chooseListVault("k9-none")
        assertEquals("v2", b.m.listVault, "not listed: refused")

        choose(b, "all")
        assertEquals("all", b.m.listVault)
        assertEquals(SIX.map { it.itemId }, b.shown(), "everything again")
        assertEquals("$IN.all", chosenVault(b), "all chosen")
        b.crashes.none()
    }

    /** Attack: the vault cut alone, a kind or a search lost beside it, or the sort no longer ordering what is left. */
    @Test
    fun theVaultTheKindAndTheSearchCutTogether() {
        val b = Bed()
        b.list(THREE)
        choose(b, "v2")
        tapChoice(b, "$KIND.login")
        assertEquals(listOf("c", "e"), b.shown(), "the vault and the kind")
        tapChoice(b, "$SORT.recent")
        assertEquals(listOf("e", "c"), b.shown(), "the sort orders what is left")
        b.screens.typed(IphoneVaultRows.SEARCH, "name-e")
        b.seen()
        assertEquals("name-e", b.fakeContent().state.query, "the bed: searched")
        assertEquals(listOf("e"), b.shown(), "the search too")
        b.screens.typed(IphoneVaultRows.SEARCH, "name-a")
        b.seen()
        assertEquals(emptyList(), b.shown(), "a search of another vault's item")
        assertEquals(IphonePlaceholder.VAULT_NO_MATCH, emptyWords(b))

        // The empty line follows the vault alone as it follows the kind.
        b.screens.typed(IphoneVaultRows.SEARCH, "")
        b.seen()
        tapChoice(b, "$KIND.all")
        choose(b, "all")
        assertEquals(SIX.map { it.itemId }.sortedByDescending { id -> SIX.single { it.itemId == id }.updatedAt }, b.shown(), "the sort alone")
        b.list(THREE, SIX.filter { it.vaultId != "v3" })
        choose(b, "v3")
        assertEquals(emptyList(), b.shown(), "an empty vault")
        assertEquals(IphonePlaceholder.VAULT_NO_MATCH, emptyWords(b), "a filter that leaves nothing")
        b.list(THREE, emptyList())
        assertEquals(IphonePlaceholder.VAULT_EMPTY, emptyWords(b), "nothing in any vault")
        b.crashes.none()
    }

    /** Attack: a vault no longer listed cuts the list to nothing, or its choice keeps the check mark. */
    @Test
    fun aVaultNoLongerListedCountsAsEveryVault() {
        val b = Bed()
        b.list(THREE)
        choose(b, "v3")
        assertEquals(listOf("f"), b.shown(), "the bed: cut")
        b.list(listOf(V1, V2))
        assertEquals(SIX.map { it.itemId }, b.shown(), "every vault's items")
        assertEquals("$IN.all", chosenVault(b), "every vault checked")
        assertTrue(CLOSED_LINE !in b.ids(), "no closed line: ${b.ids()}")

        b.list(listOf(V1))
        assertTrue(b.ids().none { it.startsWith(IN) }, "one vault: the group is gone")
        assertEquals(SIX.map { it.itemId }, b.shown(), "one vault: nothing cut")
        b.crashes.none()
    }

    /** Attack: a closed vault's line missing, misplaced, of another look, or said for an open vault. */
    @Test
    fun aClosedVaultSaysItsClosedLine() {
        val b = Bed()
        b.list(THREE)
        assertTrue(CLOSED_LINE !in b.ids(), "every vault: no line")
        val choice = assertNotNull(pick(b, "$IN.v3").detail, "the closed line as the choice's second line")
        assertEquals("k9-closed-three", assertIs<IphoneText.Plain>(choice).text)
        assertNull(pick(b, "$IN.v1").detail, "an open vault: no line")
        assertNull(pick(b, "$IN.v2").detail, "an open vault: no line")

        choose(b, "v3")
        val now = b.ids()
        assertEquals(listOf(IphoneVaultRows.SEARCH, CLOSED_LINE), now.subList(now.indexOf(IphoneVaultRows.SEARCH), now.indexOf(IphoneVaultRows.SEARCH) + 2), "$now")
        val under = b.line(CLOSED_LINE)
        assertEquals("k9-closed-three", assertIs<IphoneText.Plain>(under.text).text)
        assertEquals(IphoneLineLook.QUIET, under.look)

        choose(b, "v2")
        assertTrue(b.ids().none { it == CLOSED_LINE }, "an open vault: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a new item added while a shared vault is in force going to that vault without the editor's choice. */
    @Test
    fun aNewItemAddedUnderAVaultInForceGoesToThePersonalVault() {
        val b = Bed()
        b.fakeContent().addSharedVault("k9-shared", "k9-shared-name", "owner", VaultStanding.VERIFIED)
        b.fakeContent().seedNote("k9-shared", "Shared one", "k9-body")
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Own one", "k9-body")
        b.seen()
        assertEquals(2, b.m.content.value!!.state.vaults.size, "the bed: two vaults")
        choose(b, "k9-shared")
        assertEquals("k9-shared", b.m.listVault)
        b.tap("${IphoneVaultRows.NEW}.note")
        val adding = assertNotNull(b.m.addingOnShow(), "the editor")
        assertNull(adding.vaultId, "no vault chosen in the editor")
        b.m.saveAddingItemAnswering(adding.opening, adding.number, "k9-new", emptyMap()) {}
        b.seen()
        val saved = b.fakeContent().state.items.singleOrNull { it.name == "k9-new" }
        assertEquals(FakeVaultContent.PERSONAL_VAULT_ID, assertNotNull(saved, "saved").vaultId)
        b.crashes.none()
    }

    /** Attack: a vault chosen while the new item's editor stands. */
    @Test
    fun noVaultIsChosenUnderTheNewItemEditor() {
        val b = Bed()
        b.list(listOf(V1, V2))
        b.tap("${IphoneVaultRows.NEW}.note")
        assertNotNull(b.m.addingOnShow(), "the bed: the editor stands")
        b.screens.actions.chooseListVault("v2")
        assertEquals(IphoneVaultRows.VAULT_ALL, b.m.listVault)
        b.crashes.none()
    }

    /** Attack: a choice kept from before an item opened, pressed under the item's page. */
    @Test
    fun aChoiceKeptFromBeforeAnItemOpenedChangesNothingUnderThePage() {
        val b = Bed()
        b.list(listOf(V1, V2), null)
        val id = b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        val staleChoice = pick(b, "$IN.v2")
        b.screens.actions.openItem(id)
        b.seen()
        assertNotNull(b.m.itemOnShow.value)
        staleChoice.tap.press(emptyMap())
        b.seen()
        assertEquals(IphoneVaultRows.VAULT_ALL, b.m.listVault, "under the page")
        b.screens.actions.closeItem()
        b.seen()
        staleChoice.tap.press(emptyMap())
        b.seen()
        assertEquals(IphoneVaultRows.VAULT_ALL, b.m.listVault, "after the page")
        b.crashes.none()
    }

    /** Attack: a choice taken while the content lists one vault, by a kept choice or by the call. */
    @Test
    fun aDropToOneVaultTakesNoChoice() {
        val b = Bed()
        b.list(listOf(V1, V2))
        val kept = pick(b, "$IN.v2")
        b.list(listOf(V1))
        b.screens.actions.chooseListVault("v1")
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(IphoneVaultRows.VAULT_ALL, b.m.listVault, "no choice taken with one vault")
        b.list(listOf(V1, V2))
        assertEquals("$IN.all", chosenVault(b), "every vault still")
        b.crashes.none()
    }

    /** Attack: the closed line of a closed vault in force missing where it alone is listed. */
    @Test
    fun aClosedVaultAloneInForceSaysItsClosedLine() {
        val b = Bed()
        b.list(listOf(V1, V3))
        choose(b, "v3")
        assertEquals("v3", b.m.listVault)
        b.list(listOf(V3))
        assertTrue(b.ids().none { it.startsWith(IN) }, "one vault: no group")
        assertEquals("k9-closed-three", assertIs<IphoneText.Plain>(b.line(CLOSED_LINE).text).text)
        b.list(listOf(V1))
        assertTrue(CLOSED_LINE !in b.ids(), "the held vault no longer listed: every vault, no line")
        b.crashes.none()
    }

    /** Attack: the vault kept over a lock. */
    @Test
    fun freshAtEachUnlock() {
        val b = Bed()
        b.list(THREE)
        choose(b, "v2")
        assertEquals("v2", b.m.listVault, "the bed")
        b.press(IphoneVaultRows.LOCK).tap.press(emptyMap())
        b.seen()
        assertTrue(b.snapshot().phase != AppPhase.UNLOCKED, "the bed: locked")
        assertEquals("all", b.m.listVault, "locked: let go")
        b.unlock()
        b.list(THREE)
        assertEquals("all", b.m.listVault)
        assertEquals("$IN.all", chosenVault(b), "fresh")
        assertEquals(SIX.map { it.itemId }, b.shown(), "fresh")
        b.crashes.none()
    }

    /** Attack: an id twice (two vaults of one name), a scene that no longer builds, a call missing from the fault table. */
    @Test
    fun noIdTwiceEverySceneBuildsAndTheFaultTableHoldsTheCalls() {
        val b = Bed()
        b.list(THREE)
        val lists = ArrayList<List<String>>()
        lists += b.ids()
        choose(b, "v3")
        lists += b.ids()
        choose(b, "v2")
        lists += b.ids()
        for (ids in lists) assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        assertEquals(listOf("b", "c", "e"), b.shown(), "v2 apart from v3 of the same name")

        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            val l = c.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertTrue(c.ids(l).none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(c.ids(l).size, c.ids(l).toSet().size, "$scene: no id twice")
        }

        val names = faultRows.map { it.name }.toSet()
        assertTrue("actions.chooseListVault" in names, "chooseListVault")
        b.crashes.none()
    }
}
