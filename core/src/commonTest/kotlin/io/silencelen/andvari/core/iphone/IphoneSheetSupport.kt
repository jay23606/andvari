package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The keys of the three sheets, and the values the sheet tests seed and look for. */
internal object SheetKeys {
    const val SETTINGS = "settings"
    const val EDIT = "item.edit"
    const val NEW = "item.new"

    /** A login's password: of a length no mask of the page has. */
    const val PASSWORD = "k11-Sheet-Walk-pw"

    /** A card's number. */
    const val CARD_NUMBER = "4000056655665556"

    /** A login's one-time code's key. */
    const val TOTP = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP"

    /** The root of the editor of an item, before its number, and of the Edit press of an item's page, before its id. */
    const val EDIT_ROOT = "vault.item.edit."

    /** The root of a new item's editor, before its number. */
    const val NEW_ROOT = "vault.item.new."
}

/**
 * The iPhone's model and screens over the fake with the vault open, a login with a password and a one-time code, and a
 * card with a number. [wrap] hands the model another face of the fake, where a case counts or changes what the engine is
 * asked; without it the model talks to the fake itself, which asks before a secret is shown.
 */
internal class SheetBed(wrap: ((FakeAppApi) -> AppApi)? = null) {
    val crashes = Crashes()
    val clock = HandClock(1_000L)
    val fake: FakeAppApi = fake(FakeScene.VAULTS)
    val api: AppApi = wrap?.invoke(fake) ?: fake
    val m: IphoneTrustModel = model(api, crashes, clock.read)
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions
    val login: String
    val card: String

    init {
        val f = content()
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        login = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("k11-user", SheetKeys.PASSWORD, listOf("https://k11.example"), SheetKeys.TOTP)))
        card = f.seed(
            v,
            ItemDoc(type = "card", name = "Visa", card = CardData(cardholderName = "Rowan K11", number = SheetKeys.CARD_NUMBER, expMonth = "07", expYear = "2031", securityCode = "9173")),
        )
        seen()
    }

    fun content(): FakeVaultContent = assertNotNull(fake.fakeContent, "the bed: the vault is open")
    fun seen() = m.onSnapshot(api.snapshot)
    fun list(): IphoneRowList = screens.rows

    /** Every row of [l], the rows inside a row too, as a sweep sees them. */
    fun rows(l: IphoneRowList = list()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }
    fun ids(l: IphoneRowList = list()): List<String> = rows(l).map { it.id }
    fun row(id: String): IphoneRow = rows().single { it.id == id }
    fun press(id: String): IphoneRow.Press = assertIs(row(id), id)

    fun tap(id: String) {
        press(id).tap.press(emptyMap())
        seen()
    }

    fun back(id: String) {
        assertIs<IphoneRow.Back>(row(id), id).tap.press(emptyMap())
        seen()
    }

    /** The list on show draws no sheet and carries no base. */
    fun noSheet(what: String) {
        val l = list()
        assertNull(sheetOf(l), "$what: no sheet")
        assertNull(sheetBaseOf(l), "$what: no base")
    }

    /** The list on show is drawn in the sheet [key] and carries its base, which is answered. */
    fun inSheet(key: String, what: String): IphoneRowList {
        val l = list()
        assertEquals(key, sheetOf(l), "$what: the sheet's key")
        return assertNotNull(sheetBaseOf(l), "$what: the sheet's list carries its base")
    }

    /** The page of [itemId], opened by its entry on the list. */
    fun openItem(itemId: String) {
        if (m.itemOnShow.value != null) {
            actions.closeItem()
            seen()
        }
        assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS)).entries.single { it.id == itemId }.tap.press(emptyMap())
        seen()
        assertEquals(itemId, m.itemOnShow.value?.itemId, "the bed: the page of $itemId")
    }

    /**
     * The ask on show, where a press raised one, answered with the account's master password as a person answers it;
     * after that no ask stands. Inside the grace of an earlier yes a press asks nothing and there is nothing to answer.
     */
    fun answerTheAsk() {
        if (fake.snapshot.ask is AskState.Asking) {
            m.answerAsk(FakeScenes.PASSWORD)
            seen()
        }
        assertNull(fake.snapshot.ask as? AskState.Asking, "the bed: no ask stands once answered")
    }

    /** The press [id], and the ask it raises answered. */
    fun tapThroughTheAsk(id: String) {
        tap(id)
        answerTheAsk()
    }

    /** The secret field [root] of the page on show, shown by its eye through the ask. */
    fun reveal(root: String) {
        val itemId = assertNotNull(m.itemOnShow.value, "the bed: a page stands").itemId
        tapThroughTheAsk("$root.show.$itemId")
    }

    /** The one-time code of the page on show, shown by its Show press through the ask. */
    fun showCode() {
        val itemId = assertNotNull(m.itemOnShow.value, "the bed: a page stands").itemId
        tapThroughTheAsk("${IphoneItemRows.CODE}.show.$itemId")
    }

    /** The editor of [itemId], opened by Edit on its page (the page opened first where it does not stand): the editor's root. */
    fun edit(itemId: String): String {
        if (m.itemOnShow.value?.itemId != itemId) openItem(itemId)
        tap(SheetKeys.EDIT_ROOT + itemId)
        return SheetKeys.EDIT_ROOT + assertNotNull(m.itemOnShow.value?.editor, "the bed: the editor stands").number
    }

    /** A new item of [kind], opened by the kind's press of the list's New menu: the editor's root. */
    fun add(kind: String = "login"): String {
        tap("${IphoneVaultRows.NEW}.$kind")
        return SheetKeys.NEW_ROOT + assertNotNull(m.addingItem, "the bed: the new item's editor stands").number
    }

    /** Settings, opened by the list's press. */
    fun settings() {
        tap(IphoneVaultRows.SETTINGS)
        assertTrue(m.settingsOnShow(), "the bed: Settings stands")
    }

    /** The editor [root] left: its way back, then its question's yes. */
    fun leave(root: String) {
        back("$root.back")
        assertIs<IphoneRow.Ask>(row("$root.leave.ask"), "the bed: the question for leaving").yes.tap.press(emptyMap())
        seen()
    }

    /** The editor [root] saved under [name], every field that may be left empty handed as empty. */
    fun save(root: String, name: String) {
        val p = press("$root.save")
        p.tap.press(p.mayBeEmpty.associateWith { "" } + ("$root.name" to name))
        seen()
    }

    fun lock() {
        actions.lock()
        seen()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
    }

    fun unlock() {
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        seen()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
    }

    /** Signed out through the model, confirmed where the engine asks for it. */
    fun signOutNow() {
        m.run({
            val check = signOutCheck()
            if (check != null && check.needsConfirmation) signOutConfirmed(check) else signOut()
        })
        seen()
        assertTrue(api.snapshot.phase != AppPhase.UNLOCKED, "the bed: signed out")
    }
}

/** Every word [rows] show a person or a screen reader: titles, lines, field values and what is said for them, codes, labels. */
internal fun sheetWords(rows: List<IphoneRow>): List<String> = rows.flatMap { r ->
    when (r) {
        is IphoneRow.Title -> listOf(r.text.shown())
        is IphoneRow.Line -> listOf(r.text.shown())
        is IphoneRow.Notice -> listOf(r.text.shown())
        is IphoneRow.Field -> listOfNotNull(r.label.shown(), r.value.shown(), r.spoken?.shown())
        is IphoneRow.Code -> listOf(r.label.shown(), r.groups.joinToString(""), r.groups.joinToString(" "))
        is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
        is IphoneRow.Input -> listOf(r.label.shown())
        is IphoneRow.Pick -> listOfNotNull(r.label.shown(), r.detail?.shown())
        is IphoneRow.Many -> r.entries.flatMap { e -> listOfNotNull(e.title.shown(), e.detail?.shown(), e.spoken?.shown(), e.mark?.shown()) }
        is IphoneRow.Ask -> listOf(r.question.shown())
        else -> emptyList()
    }
}
