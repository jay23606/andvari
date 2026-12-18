package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.JoinMode
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The presses whose system symbol leads their words in the page's rows: the first screen's three choices, the presses of
 * Settings' cards Change master password, Two-step sign-in, Your devices and Recovery, Generate in both item editors, and
 * Add someone on a shared vault's members. Each stands in the rows in its own style and keeps its symbol under every
 * label of its id, enabled or not.
 */
class IphoneRowSymbolsTest {
    /** The fake signed in with the vault open, the model over it and its screens. */
    private class VaultBed {
        val crashes = Crashes()
        val api: FakeAppApi = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fakeContent, "the bed: the vault is open")

        /** The list built over this snapshot said busy by the engine. */
        fun busyList(): IphoneRowList {
            val s = api.snapshot
            val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { busy }, screens.actions) { it }
        }
    }

    private companion object {
        const val CREATE = "firstRun.createAccount"

        /** The first screen's choices with their symbols, in the order the screen draws them. */
        val FIRST = listOf(
            "firstRun.invite" to "qrcode.viewfinder",
            CREATE to "person.crop.circle.badge.plus",
            "firstRun.ownServer" to "server.rack",
        )

        /** The presses of Settings' cards that open them, with their symbols. */
        val SETTINGS = listOf(
            IphonePassChangeRows.OPEN to "key.horizontal",
            IphoneTwoStepRows.OPEN to "lock.shield",
            IphoneDevicesRows.OPEN to "iphone",
            IphoneRecoveryRows.OPEN to "doc.text",
        )

        const val GENERATE_SYMBOL = "wand.and.stars"
        const val ADD_SOMEONE_SYMBOL = "person.badge.plus"
    }

    private fun firstRun(b: RowsBed): EntryScreen.FirstRun = assertIs(b.api.snapshot.entry, "the bed: the first screen is on show")

    /** The world under the first screen changes, and the model is told of the snapshot that follows. */
    private fun change(b: RowsBed, what: () -> Unit) {
        what()
        b.api.fake.script.changed()
        b.m.onSnapshot(b.api.snapshot)
    }

    private fun placeholderOf(text: IphoneText, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, what).placeholder

    /** Attack: a choice without its symbol or with another one, moved out of the rows, or the sign-in's link given one. */
    @Test
    fun theFirstScreensThreeChoicesLeadWithTheirSymbols() {
        val b = RowsBed(FakeScene.FIRST_RUN)
        val l = b.screens.rows
        for ((id, symbol) in FIRST) {
            val p = b.row<IphoneRow.Press>(l, id)
            assertEquals(IphonePressStyle.CHOICE, p.style, "$id: one of the equal choices")
            assertEquals(IphonePressPlace.LIST, p.place, "$id: in the rows")
            assertTrue(p.enabled, "$id: the bed: enabled")
            assertEquals(symbol, p.symbol, "$id: its symbol")
        }
        // The sign-in stays a centred link below the choices, with no symbol.
        assertNull(b.row<IphoneRow.Press>(l, "firstRun.signIn").symbol, "the sign-in: no symbol")
        b.crashes.none()

        // While the engine is busy each choice is drawn off, with its symbol.
        val busy = RowsBed(FakeScene.FIRST_RUN)
        busy.api.fake.script.holdNext()
        busy.crashes.scope.launch { busy.api.fake.openAppLink("andvari://held") }
        assertTrue(busy.api.snapshot.busy, "the bed: the engine is busy")
        val off = busy.screens.rows
        for ((id, symbol) in FIRST) {
            val p = busy.row<IphoneRow.Press>(off, id)
            assertFalse(p.enabled, "$id: the bed: not enabled while busy")
            assertEquals(symbol, p.symbol, "$id: its symbol while not enabled")
        }
        busy.crashes.none()
    }

    /** Attack: the create-account choice losing its symbol under the words of a mode other than open. */
    @Test
    fun theCreateAccountChoiceKeepsItsSymbolUnderEveryLabel() {
        val symbol = FIRST.single { it.first == CREATE }.second
        val labels = HashSet<IphonePlaceholder?>()
        val shown = HashSet<String>()
        fun pin(b: RowsBed, what: String) {
            val p = b.row<IphoneRow.Press>(b.screens.rows, CREATE)
            assertEquals(IphonePressStyle.CHOICE, p.style, "$what: one of the equal choices")
            assertEquals(symbol, p.symbol, "$what: its symbol")
            labels += (p.label as? IphoneText.Ph)?.placeholder
            shown += p.label.shown()
            b.crashes.none()
        }
        pin(RowsBed(FakeScene.FIRST_RUN), "open")
        val unknown = RowsBed(FakeScene.FIRST_RUN_SIGNUP_NOT_KNOWN)
        assertEquals(JoinMode.NOT_KNOWN, firstRun(unknown).signup.mode, "the bed: the mode is not known")
        pin(unknown, "not known")
        val full = RowsBed(FakeScene.FIRST_RUN_SIGNUP_FULL)
        assertTrue(firstRun(full).signup.full, "the bed: sign-up is full")
        pin(full, "full")
        for (mode in listOf(JoinMode.CLOSED, JoinMode.INVITATION_ONLY)) {
            val b = RowsBed(FakeScene.FIRST_RUN)
            change(b) { b.api.fake.script.publicInstance.mode = mode }
            assertEquals(mode, firstRun(b).signup.mode, "the bed: $mode")
            pin(b, mode.name)
        }
        // Open and not known share their words; full, closed and invitation only each have their own.
        assertEquals(4, shown.size, "four labels: $shown")
        assertTrue(IphonePlaceholder.FIRST_SIGNUP_CLOSED in labels && IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY in labels, "the closed and invitation-only labels: $labels")
    }

    /** Attack: a card's opening press without its symbol, with another card's, loud, or losing it while drawn off. */
    @Test
    fun settingsCardPressesLeadWithTheirSymbols() {
        val b = VaultBed()
        b.tap(IphoneVaultRows.SETTINGS)
        assertTrue(b.m.settingsOnShow(), "the bed: Settings")
        val busy = b.busyList()
        for ((id, symbol) in SETTINGS) {
            val p = b.press(id)
            assertEquals(IphonePressStyle.QUIET, p.style, "$id: quiet")
            assertEquals(IphonePressPlace.LIST, p.place, "$id: in the rows")
            assertTrue(p.enabled, "$id: the bed: enabled")
            assertEquals(symbol, p.symbol, "$id: its symbol")
            val off = b.press(id, busy)
            assertFalse(off.enabled, "$id: the bed: not enabled while the engine is busy")
            assertEquals(symbol, off.symbol, "$id: its symbol while not enabled")
        }
        assertEquals(SETTINGS.size, SETTINGS.map { it.second }.toSet().size, "a symbol of its own for each")
        b.crashes.none()
    }

    /** Attack: Generate without its symbol in one of the two editors, or losing it while it asks to replace a typed text. */
    @Test
    fun generateLeadsWithItsSymbolInBothEditorsUnderBothLabels() {
        for (existing in listOf(true, false)) {
            val b = VaultBed()
            val id = if (existing) {
                val item = b.fakeContent().seed(
                    FakeVaultContent.PERSONAL_VAULT_ID,
                    ItemDoc(type = "login", name = "Bank", login = LoginData("user", "stored-Word", listOf("https://bank.example"))),
                )
                b.seen()
                assertIs<IphoneRow.Many>(b.all().single { it.id == IphoneVaultRows.ITEMS }).entries.single { it.id == item }.tap.press(emptyMap())
                b.seen()
                assertEquals(item, b.m.itemOnShow.value?.itemId, "the bed: the item's page")
                b.tap(IphoneItemEditRows.ROOT + "." + item)
                IphoneItemEditRows.ROOT + "." + assertNotNull(b.m.itemOnShow.value?.editor, "the bed: the editor").number
            } else {
                b.tap(IphoneVaultRows.NEW + ".login")
                IphoneItemNewRows.ROOT + "." + assertNotNull(b.m.addingItem, "the bed: the new item's editor").number
            }
            val generate = "$id.generate"
            val field = "$id.password"
            val first = b.press(generate)
            assertEquals(IphonePressStyle.QUIET, first.style, "$existing: quiet")
            assertEquals(IphonePressPlace.LIST, first.place, "$existing: in the rows")
            assertEquals(IphonePlaceholder.ITEM_GENERATE, placeholderOf(first.label, "$existing: its label"), "$existing: its label")
            assertEquals(GENERATE_SYMBOL, first.symbol, "$existing: its symbol")
            // Over a typed text it asks first: its label asks to replace that text, and its symbol stays.
            first.tap.press(mapOf(field to "typed-text"))
            b.seen()
            val asked = b.press(generate)
            assertEquals(IphonePlaceholder.ITEM_GENERATE_REPLACE, placeholderOf(asked.label, "$existing: the asking label"), "$existing: the asking label")
            assertEquals(GENERATE_SYMBOL, asked.symbol, "$existing: its symbol while it asks")
            b.crashes.none()
        }
    }

    /** Attack: Add someone without its symbol, or with another one. */
    @Test
    fun addSomeoneLeadsWithItsSymbol() {
        val b = VaultBed()
        b.screens.actions.openSharing()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: Sharing")
        val family = assertNotNull(b.api.snapshot.account, "the bed: signed in").vaults.first { it.name == "Family" }
        b.screens.actions.openMembers(family.vaultId) {}
        b.seen()
        assertNotNull(b.api.snapshot.account?.members, "the bed: the members are open")
        val add = b.press(IphoneSharingRows.MEMBERS_ADD)
        assertEquals(IphonePressStyle.QUIET, add.style, "quiet")
        assertEquals(IphonePressPlace.LIST, add.place, "in the rows")
        assertEquals(ADD_SOMEONE_SYMBOL, add.symbol, "its symbol")
        assertNull(b.press(IphoneSharingRows.MEMBERS_CLOSE).symbol, "the members' Close: no symbol")
        b.crashes.none()
    }
}
