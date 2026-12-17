package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Taps of the open vault's bar menus kept from a list read before an item's page, an editor or another page of the open
 * vault stood in its place, pressed once that has closed and the list is drawn again: a sort choice, a kind choice, a
 * vault choice and a kind of the New menu each change nothing.
 */
class IphoneVaultMenuKeptTapsTest {
    /** The open vault with one login; with [twoVaults], a shared vault beside the personal one too. */
    private class Bed(twoVaults: Boolean = false) {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val item: String

        init {
            val content = assertNotNull(api.fakeContent, "the bed: the vault is open")
            if (twoVaults) content.addSharedVault(SHARED, "k9-shared-name", "owner", VaultStanding.VERIFIED)
            item = content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "k9-user", "k9-held-word", "https://bank.example")
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all().single { it.id == id }, id)

        /** The three taps kept from the list read now: by the last change, logins only, and a new card. */
        fun kept(): List<IphoneTap> = listOf(pick("$SORT.recent").tap, pick("$KIND.login").tap, press("${IphoneVaultRows.NEW}.card").tap)

        /** The list is drawn, with both menus in its bar. */
        fun listDrawn(what: String) {
            val now = ids()
            assertTrue(IphoneVaultRows.SORT_FILTER in now && IphoneVaultRows.NEW in now, "$what: ${now.filter { !it.startsWith("frame.") }}")
        }

        /** The sort, the kind, the vault and the new item's editor the model holds. */
        fun held(): List<Any?> = listOf(m.listByRecent, m.listKind, m.listVault, m.addingItem?.kind)
    }

    private companion object {
        const val SORT = "vault.sortFilter.sort"
        const val KIND = "vault.sortFilter.kind"
        const val VAULT = "vault.sortFilter.vault"
        const val EDIT = "vault.item.edit."
        const val SHARED = "k9-shared"

        /** By name, every kind, every vault, no new item's editor. */
        val AS_BEFORE = listOf(false, IphoneVaultRows.KIND_ALL, IphoneVaultRows.VAULT_ALL, null)
    }

    private fun pressAll(taps: List<IphoneTap>) {
        for (t in taps) t.press(emptyMap())
    }

    /** Attack: a menu choice kept from the list before an item's page acting on the list drawn after the page closed. */
    @Test
    fun keptMenuTapsChangeNothingAfterAnItemsPageClosed() {
        val b = Bed()
        b.listDrawn("the bed")
        val kept = b.kept()
        b.screens.actions.openItem(b.item)
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the bed: the page")
        assertTrue(b.ids().none { it == IphoneVaultRows.SORT_FILTER }, "the bed: the page is drawn")
        b.screens.actions.closeItem()
        b.seen()
        assertNull(b.m.itemOnShow.value, "the bed: the page closed")
        b.listDrawn("the list again")
        pressAll(kept)
        b.seen()
        assertEquals(AS_BEFORE, b.held(), "after the page")
        b.listDrawn("the list after the taps")
        b.crashes.none()
    }

    /** Attack: a menu choice kept from the list before the new item's editor acting once the editor is left. */
    @Test
    fun keptMenuTapsChangeNothingAfterTheNewItemsEditorClosed() {
        val b = Bed()
        b.listDrawn("the bed")
        val kept = b.kept()
        b.press("${IphoneVaultRows.NEW}.note").tap.press(emptyMap())
        b.seen()
        val adding = assertNotNull(b.m.addingItem, "the bed: the editor")
        assertTrue(b.ids().none { it == IphoneVaultRows.NEW }, "the bed: the editor is drawn")
        b.screens.actions.askLeaveAddingItem(adding.number)
        b.screens.actions.leaveAddingItem(adding.number)
        b.seen()
        assertNull(b.m.addingItem, "the bed: the editor left")
        b.listDrawn("the list again")
        pressAll(kept)
        b.seen()
        assertEquals(AS_BEFORE, b.held(), "after the editor")
        b.crashes.none()
    }

    /**
     * Attack: the Edit press kept from the item's page before its editor opened acting once the editor is left, or a
     * menu choice kept from the list before both acting after the page closed.
     */
    @Test
    fun keptTapsChangeNothingAfterTheItemsEditorClosed() {
        val b = Bed()
        b.listDrawn("the bed")
        val kept = b.kept()
        b.screens.actions.openItem(b.item)
        b.seen()
        val edit = b.press("$EDIT${b.item}").tap
        edit.press(emptyMap())
        b.seen()
        val n = assertNotNull(b.m.itemOnShow.value?.editor, "the bed: the editor").number
        assertTrue("$EDIT$n.save" in b.ids(), "the bed: the editor is drawn")
        b.screens.actions.askLeaveItemEditor(b.item, n)
        b.screens.actions.leaveItemEditor(b.item, n)
        b.seen()
        assertNull(b.m.itemOnShow.value?.editor, "the bed: the editor left")
        assertTrue("$EDIT${b.item}" in b.ids(), "the bed: the page again")
        edit.press(emptyMap())
        b.seen()
        assertNull(b.m.itemOnShow.value?.editor, "an Edit kept from before the editor opens none")
        b.screens.actions.closeItem()
        b.seen()
        b.listDrawn("the list again")
        pressAll(kept)
        b.seen()
        assertEquals(AS_BEFORE, b.held(), "after the editor and the page")
        b.crashes.none()
    }

    /**
     * Attack: a sort, kind, vault or New menu tap kept from the list acting once the Trash, Settings, Password health or
     * Sharing has stood in its place and gone, and the list is drawn again.
     */
    @Test
    fun keptMenuTapsChangeNothingAfterAnotherPageOfTheVaultClosed() {
        val covers = listOf<Triple<String, (IphoneActions) -> Unit, (IphoneActions) -> Unit>>(
            Triple("trash", { it.openTrash {} }, { it.closeTrash() }),
            Triple("settings", { it.openSettings() }, { it.closeSettings() }),
            Triple("health", { it.openHealth() }, { it.closeHealth() }),
            Triple("sharing", { it.openSharing() }, { it.closeSharing() }),
        )
        val got = LinkedHashMap<String, List<Any?>>()
        for ((name, open, close) in covers) {
            val b = Bed(twoVaults = true)
            b.listDrawn("the bed: $name")
            // The vault's choice before the New menu's kind: an editor that stands refuses a choice of the list.
            val kept = b.kept().let { (sort, kind, new) -> listOf(sort, kind, b.pick("$VAULT.$SHARED").tap, new) }
            open(b.screens.actions)
            b.seen()
            assertTrue(b.ids().none { it == IphoneVaultRows.SORT_FILTER }, "the bed: $name stands")
            close(b.screens.actions)
            b.seen()
            b.listDrawn("the list again after $name")
            pressAll(kept)
            b.seen()
            got[name] = b.held()
            b.crashes.none()
        }
        assertEquals<Map<String, List<Any?>>>(covers.associate { it.first to AS_BEFORE }, got)
    }
}
