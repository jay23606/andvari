package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The vault list's search, drawn in the page's top bar as the system's search field, over the engine's fake. */
class VaultSearchInBarTest {
    private class Bed {
        val k = KitBed(FakeScene.VAULTS)
        val screens = IphoneScreens(k.m, k.crashes.scope, {})
        val actions = screens.actions

        fun seen() = k.seen()
        fun state(): ContentState = assertNotNull(k.m.contentState.value, "the bed: a state is followed")
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun inputs(list: IphoneRowList = screens.rows): List<IphoneRow.Input> = all(list).filterIsInstance<IphoneRow.Input>()
        fun search(list: IphoneRowList = screens.rows): IphoneRow.Input = assertIs<IphoneRow.Input>(all(list).single { it.id == IphoneVaultRows.SEARCH }, "the search")

        /** Three items: a login, a card, a note; answers the login's id. */
        fun seedThree(): String {
            val f = assertNotNull(k.fake.fakeContent, "the bed: the vault is open")
            val login = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k9-unseen-word", "https://bank.example")
            f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Travel", "4111111111114242", "12", "2031")
            f.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
            seen()
            return login
        }

        /** The rows Swift draws among the list's rows: every row but an input it draws in the bar. */
        fun amongRows(list: IphoneRowList = screens.rows): List<IphoneRow> = all(list).filter { it !is IphoneRow.Input || !VaultPullSeam.inBar(it) }
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()

    /** Attack: the search left among the rows, drawn in the bar with other words, or no longer an echoed search. */
    @Test
    fun theVaultsSearchStandsInTheBarWithTheInputsOwnWords() {
        val b = Bed()
        val l = b.screens.rows
        val search = b.search(l)
        assertTrue(VaultPullSeam.inBar(search), "the search stands in the bar")
        assertEquals(IphoneInputKind.SEARCH, search.kind, "a search")
        assertTrue(search.echo, "echoed, as before")
        assertFalse(search.eye || search.strength || search.lines || search.kitText, "a plain one-line field")
        assertEquals(words(IphonePlaceholder.VAULT_SEARCH), search.label.shown(), "its placeholder: the input's own words")
        assertEquals(1, b.all(l).count { it.id == IphoneVaultRows.SEARCH }, "once")
        b.k.crashes.none()
    }

    /** Attack: a boxed search field still drawn among the list's rows, or another input of the list moved into the bar. */
    @Test
    fun theListDrawsNoSearchAmongItsRowsAndNothingElseInTheBar() {
        val b = Bed()
        b.seedThree()
        for (typed in listOf("", "Ban", "zzzz-none")) {
            b.screens.typed(IphoneVaultRows.SEARCH, typed)
            val l = b.screens.rows
            assertTrue(VaultPullSeam.inBar(b.search(l)), "'$typed': the search stands in the bar")
            assertTrue(b.amongRows(l).none { it is IphoneRow.Input && it.kind == IphoneInputKind.SEARCH }, "'$typed': no search among the rows")
            assertEquals(listOf(IphoneVaultRows.SEARCH), b.inputs(l).filter { VaultPullSeam.inBar(it) }.map { it.id }, "'$typed': the search alone in the bar")
        }
        b.k.crashes.none()
    }

    /** Attack: text typed into the bar filtered otherwise, reaching the engine twice or not at all, or the field lost on the way. */
    @Test
    fun whatIsTypedInTheBarSearchesAsBefore() {
        val b = Bed()
        b.seedThree()
        assertTrue(VaultPullSeam.inBar(b.search()), "the bed: the search stands in the bar")
        val r0 = b.state().revision
        b.screens.typed(IphoneVaultRows.SEARCH, "Ban")
        assertEquals("Ban", b.state().query, "reached at the change")
        assertEquals(r0 + 1, b.state().revision, "once")
        val l = b.screens.rows
        assertEquals(r0 + 1, b.state().revision, "a read asks nothing more")
        val many = assertIs<IphoneRow.Many>(b.all(l).single { it.id == IphoneVaultRows.ITEMS })
        assertEquals(listOf("Bank"), many.entries.map { it.title.shown() }, "the results, as before")
        assertEquals("Ban", b.screens.form.echoed(IphoneVaultRows.SEARCH), "the typed text kept, as before")
        assertTrue(VaultPullSeam.inBar(b.search(l)), "still in the bar while searching")
        b.screens.typed(IphoneVaultRows.SEARCH, "zzzz-none")
        val none = b.screens.rows
        assertEquals(words(IphonePlaceholder.VAULT_NO_MATCH), assertIs<IphoneRow.Line>(b.all(none).single { it.id == IphoneVaultRows.EMPTY }).text.shown())
        assertTrue(VaultPullSeam.inBar(b.search(none)), "in the bar with no result")
        b.screens.typed(IphoneVaultRows.SEARCH, "")
        assertEquals("", b.state().query)
        assertEquals(3, assertIs<IphoneRow.Many>(b.all().single { it.id == IphoneVaultRows.ITEMS }).entries.size, "emptied: all again")
        b.k.crashes.none()
    }

    /** Attack: the search back from an item's page outside the bar, or without the query it held. */
    @Test
    fun theSearchComesBackInTheBarWithItsQueryAfterAnItemsPage() {
        val b = Bed()
        b.seedThree()
        assertTrue(VaultPullSeam.inBar(b.search()), "the bed: the search stands in the bar")
        b.screens.typed(IphoneVaultRows.SEARCH, "Ban")
        val many = assertIs<IphoneRow.Many>(b.all().single { it.id == IphoneVaultRows.ITEMS })
        many.entries.single().tap.press(emptyMap())
        b.seen()
        assertTrue(b.all().none { it.id == IphoneVaultRows.SEARCH }, "the bed: the item's page stands in place of the list")
        b.actions.closeItem()
        b.seen()
        val back = b.search()
        assertTrue(VaultPullSeam.inBar(back), "back in the bar")
        assertEquals("Ban", b.screens.form.echoed(IphoneVaultRows.SEARCH), "with the query it held")
        assertEquals("Ban", b.state().query)
        b.k.crashes.none()
    }

    /** Attack: an input of another page, a secret above all, drawn in the bar. */
    @Test
    fun onlyTheListsSearchStandsInTheBar() {
        val roads: List<Pair<String, (Bed, String) -> Unit>> = listOf(
            "an item's page" to { b, id -> b.actions.openItem(id) },
            "an item's editor" to { b, id ->
                b.actions.openItem(id)
                b.seen()
                b.actions.openItemEditor(id)
            },
            "a new login" to { b, _ ->
                b.actions.openAddingItem("login")
            },
            "Settings" to { b, _ -> b.actions.openSettings() },
            "the lock screen" to { b, _ -> b.actions.lock() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            val login = b.seedThree()
            assertTrue(VaultPullSeam.inBar(b.search()), "$name: the bed: the list's search stands in the bar")
            road(b, login)
            b.seen()
            val l = b.screens.rows
            assertTrue(b.all(l).none { it.id == IphoneVaultRows.SEARCH }, "$name: the bed: another page: ${b.all(l).map { it.id }}")
            assertEquals(emptyList(), b.inputs(l).filter { VaultPullSeam.inBar(it) }.map { it.id }, "$name: no input in the bar")
            if (name == "the lock screen") assertEquals(AppPhase.LOCKED, b.k.api.snapshot.phase, "the bed: locked")
            b.k.crashes.none()
        }
    }

    /** Attack: the bar granted to an input that is no search: a secret, an address, a name. */
    @Test
    fun onlyASearchMayStandInTheBar() {
        val b = Bed()
        val form = IphoneForm(b.k.m, null, {}, {})
        for (kind in IphoneInputKind.entries) {
            val input = VaultPullSeam.barInput(form, "k9.bar.${kind.name}", kind)
            assertEquals(kind == IphoneInputKind.SEARCH, VaultPullSeam.inBar(input), "$kind: in the bar only as a search")
        }
        b.k.crashes.none()
    }
}
