package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Edit of an item's page as a press of the top bar: the page draws one Edit, its words at the trailing edge, whose
 * tap opens the item's editor as before; an Edit kept from before the page was closed and opened again opens nothing.
 */
class IphoneItemEditBarTest {
    /** The open vault with a login, a card and a note. */
    private class Bed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val login: String
        val card: String
        val note: String

        init {
            val content = assertNotNull(api.fakeContent, "the bed: the vault is open")
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            login = content.seedLogin(v, "Bank", "k4-user", "k4-held-word", "https://bank.example")
            card = content.seedCard(v, "Visa", "4111111111111111", "12", "2031")
            note = content.seedNote(v, "Plans", "k4-note-text")
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }

        /** Every press drawn with the Edit word, wherever it stands. */
        fun edits(): List<IphoneRow.Press> =
            all().filterIsInstance<IphoneRow.Press>().filter { (it.label as? IphoneText.Ph)?.placeholder == IphonePlaceholder.ITEM_EDIT_BUTTON }

        /** The one press the bar draws as its words: the page's Edit. */
        fun barEdit(): IphoneRow.Press = all().filterIsInstance<IphoneRow.Press>().single { it.place != IphonePressPlace.LIST && it.barRole != null }

        fun editor(): IphoneTrustModel.ItemEditor? = m.itemOnShow.value?.editor

        fun open(item: String) {
            screens.actions.openItem(item)
            seen()
            assertEquals<String?>(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
        }

        fun close() {
            screens.actions.closeItem()
            seen()
            assertNull(m.itemOnShow.value, "the bed: the page closed")
        }
    }

    private companion object {
        const val EDIT = "vault.item.edit."
    }

    /** Attack: a second Edit left in the page's rows, or the bar's Edit at another edge, role, style or word. */
    @Test
    fun thePageDrawsOneEditAsTheBarsWords() {
        val b = Bed()
        for (item in listOf(b.login, b.card, b.note)) {
            b.open(item)
            val edit = b.edits().single()
            assertEquals<String>("$EDIT$item", edit.id, "$item: the id")
            assertEquals<List<String>>(listOf("$EDIT$item"), b.ids().filter { it.startsWith(EDIT.dropLast(1)) }, "$item: one Edit id on the page")
            assertEquals<IphonePressPlace>(IphonePressPlace.BAR_TRAILING, edit.place, "$item: the trailing edge of the bar")
            assertEquals<IphoneBarRole?>(IphoneBarRole.PRIMARY, edit.barRole, "$item: drawn as its words")
            assertEquals<IphonePressStyle>(IphonePressStyle.SECOND, edit.style, "$item: the regular weight")
            assertNull(edit.symbol, "$item: no symbol")
            assertTrue(edit.menu.isEmpty(), "$item: no menu")
            assertTrue(edit.enabled, "$item: enabled")
            assertEquals<String>(edit.id, b.barEdit().id, "$item: the bar's only words press")
            assertNull(b.editor(), "$item: no editor yet")
            b.close()
        }
        b.crashes.none()
    }

    /** Attack: the bar's Edit opening nothing, or still standing beside the editor it opened. */
    @Test
    fun theBarsEditOpensTheEditor() {
        val b = Bed()
        b.open(b.login)
        b.barEdit().tap.press(emptyMap())
        b.seen()
        val n = assertNotNull(b.editor(), "the editor stands").number
        assertTrue("$EDIT$n.save" in b.ids(), "the editor is drawn")
        assertTrue("$EDIT${b.login}" !in b.ids(), "the page's Edit goes with the page")
        b.screens.actions.askLeaveItemEditor(b.login, n)
        b.screens.actions.leaveItemEditor(b.login, n)
        b.seen()
        assertNull(b.editor(), "the bed: the editor left")
        assertEquals<String>("$EDIT${b.login}", b.barEdit().id, "the page's Edit again")
        b.crashes.none()
    }

    /** Attack: the bar's Edit kept from before the page was closed and opened again, or before an editor came and went, opening one. */
    @Test
    fun aKeptEditFromBeforeAPageTurnDoesNothing() {
        val b = Bed()
        b.open(b.login)
        val kept = b.barEdit().tap
        b.close()
        b.open(b.login)
        kept.press(emptyMap())
        b.seen()
        assertNull(b.editor(), "an Edit kept from before the page closed opens none")

        val fresh = b.barEdit().tap
        fresh.press(emptyMap())
        b.seen()
        val n = assertNotNull(b.editor(), "the bed: the fresh Edit opens the editor").number
        b.screens.actions.askLeaveItemEditor(b.login, n)
        b.screens.actions.leaveItemEditor(b.login, n)
        b.seen()
        assertNull(b.editor(), "the bed: the editor left")
        fresh.press(emptyMap())
        b.seen()
        assertNull(b.editor(), "an Edit kept from before the editor opened opens none")
        b.crashes.none()
    }
}
