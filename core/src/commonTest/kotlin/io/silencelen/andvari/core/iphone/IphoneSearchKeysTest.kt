package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What is typed to find something takes its own kind of input: the keyboard neither corrects it nor capitalises it, and
 * the shared code still sees every change of it and filters the vault's list by it.
 */
class IphoneSearchKeysTest {
    private class SearchKeysBed(scene: FakeScene = FakeScene.VAULTS) {
        val k = KitBed(scene)
        val screens = IphoneScreens(k.m, k.crashes.scope, { })

        fun fake(): FakeVaultContent = assertNotNull(k.fake.fakeContent, "the bed: the vault is open")
        fun state(): ContentState = assertNotNull(k.m.contentState.value, "the bed: a state is followed")
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun inputs(list: IphoneRowList = screens.rows): List<IphoneRow.Input> = all(list).filterIsInstance<IphoneRow.Input>()
        fun search(list: IphoneRowList = screens.rows): IphoneRow.Input = assertIs<IphoneRow.Input>(all(list).single { it.id == IphoneVaultRows.SEARCH }, "the search row")
    }

    @Test
    fun searchKeysTheVaultListsSearchIsOfTheSearchKindAndStillEchoed() {
        val b = SearchKeysBed()
        val search = b.search()
        assertEquals(IphoneInputKind.SEARCH, search.kind)
        assertTrue(search.echo, "the search is echoed to the shared code")
        b.k.crashes.none()
    }

    @Test
    fun searchKeysNoOtherInputOfTheVaultListChangedItsKind() {
        val others = LinkedHashMap<String, IphoneInputKind>()
        var drawn = 0
        for (scene in FakeScene.entries) {
            val b = SearchKeysBed(scene)
            val inputs = b.inputs()
            if (inputs.none { it.id == IphoneVaultRows.SEARCH }) continue
            drawn++
            for (i in inputs) if (i.id != IphoneVaultRows.SEARCH) others[i.id] = i.kind
        }
        assertTrue(drawn > 0, "the bed: some scene draws the vault's list")
        val expected = mapOf(
            "vault.above.prompts.recoveryKey.1.field" to IphoneInputKind.MASTER_PASSWORD,
            "vault.above.prompts.keepOperator.1.field" to IphoneInputKind.MASTER_PASSWORD,
        )
        assertEquals(expected, others, "the list's other inputs keep their kinds")
        val kinds = SearchKeysBed().inputs().map { it.kind }
        assertEquals(listOf(IphoneInputKind.SEARCH), kinds.filter { it == IphoneInputKind.SEARCH }, "the search alone takes the kind")
    }

    @Test
    fun searchKeysTheKindIsNotSecretAndATypedNameWithAMarkAndASpaceFindsItsEntry() {
        assertFalse(IphoneInputKind.SEARCH.secret, "not secret")
        val b = SearchKeysBed()
        val f = b.fake()
        f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k9-unseen-word", "https://bank.example")
        f.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        val wanted = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Kestrel-Hub second", "wren-q", "k9-other-word", "https://kestrel.example")
        assertEquals(3, b.state().items.size, "the bed: three items")
        b.screens.rows
        val typed = "Kestrel-Hub sec"
        b.screens.typed(IphoneVaultRows.SEARCH, typed)
        assertEquals(typed, b.screens.form.echoed(IphoneVaultRows.SEARCH), "echoed as typed")
        assertEquals(typed, b.state().query, "reached the shared code as typed")
        val l = b.screens.rows
        val many = assertIs<IphoneRow.Many>(b.all(l).single { it.id == IphoneVaultRows.ITEMS }, "the items")
        assertEquals(listOf(wanted), many.entries.map { it.id }, "the typed name finds its entry alone")
        assertEquals(IphoneInputKind.SEARCH, b.search(l).kind, "the search keeps its kind while it filters")
        b.k.crashes.none()
    }

    @Test
    fun searchKeysTheGalleryDrawsTheNewKindOnce() {
        val b = RowsBed()
        val inputsPage = 3
        val rows = b.all(b.screens.gallery(inputsPage)).filterIsInstance<IphoneRow.Input>()
        val searchRows = rows.filter { it.kind == IphoneInputKind.SEARCH }
        assertEquals(listOf("inputs.kind.search"), searchRows.map { it.id }, "one row of the kind, under its name")
        assertEquals(1, IphoneInputKind.entries.count { it == IphoneInputKind.SEARCH })
        for (kind in IphoneInputKind.entries) {
            assertEquals(1, rows.count { it.id == "inputs.kind." + kind.name.lowercase() }, "one row for $kind")
        }
        b.crashes.none()
    }
}
