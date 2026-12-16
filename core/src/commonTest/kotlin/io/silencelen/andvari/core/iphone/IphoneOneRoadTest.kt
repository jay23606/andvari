package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's one road to a secret: no screen opens a secret but through the ask. The item editor starts with the
 * secrets KEPT (nothing read; the field drawn as a stand-in with the kept hint) and a save writes a kept field back as
 * stored; a typed one replaces it. The page's Show asks first and shows only after the yes; with no ask at all it shows
 * nothing.
 */
class IphoneOneRoadTest {
    /** The fake as an app with the ask, counting every secret its content is asked to open directly and every save. */
    private class Counting(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val opened = ArrayList<SecretField>()
        val logins = ArrayList<LoginInput>()
        val cards = ArrayList<CardInput>()
        val notes = ArrayList<NoteInput>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? {
                opened += field
                return inner.revealSecret(itemId, field)
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                logins += input
                return inner.saveLogin(itemId, input, vaultId)
            }

            override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult {
                cards += input
                return inner.saveCard(itemId, input, vaultId)
            }

            override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult {
                notes += input
                return inner.saveNote(itemId, input, vaultId)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    /** The same, as an app with NO ask: every secret road must fail closed. */
    private class NoAsk(val fake: FakeAppApi) : AppApi by fake

    private class Bed(withAsk: Boolean = true) {
        val crashes = Crashes()
        val fakeApi = fake(FakeScene.VAULTS)
        val counting = Counting(fakeApi)
        val api: AppApi = if (withAsk) counting else NoAsk(fakeApi)
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        val login: String
        val card: String
        val note: String

        init {
            val f = fake()
            // A login holding all three of its secrets: a password, a one-time key and notes.
            login = f.seed(v, ItemDoc(type = "login", name = "Bank", notes = LOGIN_NOTES, login = LoginData(username = "rowan-k", password = PASSWORD, uris = listOf("https://bank.example"), totp = TOTP)))
            card = f.seed(v, ItemDoc(type = "card", name = "Visa", notes = NOTES, card = CardData(cardholderName = "R K", number = NUMBER, expMonth = "07", expYear = "2031", securityCode = CODE)))
            note = f.seedNote(v, "Plans", NOTE_TEXT)
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(fakeApi.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun row(id: String): IphoneRow = rows().single { it.id == id }

        fun open(id: String) {
            if (m.itemOnShow.value != null) actions.closeItem()
            assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS)).entries.single { it.id == id }.tap.press(emptyMap())
            seen()
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
        }

        fun edit(item: String): Long {
            assertIs<IphoneRow.Press>(row("$EDIT$item")).tap.press(emptyMap())
            seen()
            return assertNotNull(m.itemOnShow.value?.editor, "the bed: an editor stands").number
        }

        fun input(n: Long, field: String): IphoneRow.Input = assertIs(row("$EDIT$n.$field"))
        fun start(n: Long, field: String): String? = assertNotNull(input(n, field).start, "the bed: $field has a start").start()

        /** The save press of the editor [n] tapped with [typed]; every input it lets be empty gets the empty text unless typed. */
        fun save(n: Long, name: String, typed: Map<String, String> = emptyMap()) {
            val p = assertIs<IphoneRow.Press>(row("$EDIT$n.save"))
            val empty = p.mayBeEmpty.associateWith { "" }
            p.tap.press(mapOf("$EDIT$n.name" to name) + empty + typed.mapKeys { "$EDIT$n.${it.key}" })
            seen()
        }

        fun stored(item: String, field: SecretField): String? = fake().revealSecret(item, field)
        fun shownNow(): Set<SecretField> = m.itemOnShow.value?.shown?.keys.orEmpty()
    }

    private companion object {
        const val EDIT = "vault.item.edit."
        const val PASSWORD = "road-held-Word"
        const val TOTP = "JBSWY3DPEHPK3PXP"
        const val LOGIN_NOTES = "road-login-notes"
        const val NUMBER = "4111111111111111"
        const val CODE = "737"
        const val NOTES = "road-card-notes"
        const val NOTE_TEXT = "road-note-text"
    }

    // ---- the editor starts KEPT: nothing read ----

    @Test
    fun aLoginsEditorReadsNoSecretAndStartsEachSecretKept() {
        val b = Bed()
        b.open(b.login)
        val n = b.edit(b.login)
        for (f in listOf("password", "totp", "notes")) {
            assertEquals("", b.start(n, f), "$f starts empty: it is kept, not read")
            assertNotNull(b.input(n, f).kept, "$f is drawn as kept (stand-in and hint)")
        }
        assertEquals("rowan-k", b.start(n, "username"), "a plain field starts with its value")
        assertNull(b.input(n, "username").kept, "a plain field is never kept")
        assertEquals(emptyList(), b.counting.opened, "no secret opened by the editor")
        b.crashes.none()
    }

    @Test
    fun aCardsEditorReadsNoSecret() {
        val b = Bed()
        b.open(b.card)
        val n = b.edit(b.card)
        for (f in listOf("cardNumber", "cardCode", "notes")) {
            assertEquals("", b.start(n, f), "$f starts empty: kept")
            assertNotNull(b.input(n, f).kept, "$f is drawn as kept")
        }
        assertEquals(emptyList(), b.counting.opened, "no secret opened by the editor")
        b.crashes.none()
    }

    // ---- a save keeps what was kept and replaces what was typed ----

    @Test
    fun aSaveWithNothingTypedKeepsEverySecretAndReadsNone() {
        val b = Bed()
        b.open(b.login)
        val n = b.edit(b.login)
        b.save(n, "Bank two")
        val input = assertNotNull(b.counting.logins.singleOrNull(), "one save")
        assertEquals(setOf(SecretField.PASSWORD, SecretField.TOTP_SECRET, SecretField.NOTES), input.keptFields, "every secret kept")
        assertEquals(PASSWORD, b.stored(b.login, SecretField.PASSWORD), "the password stays as stored")
        assertEquals(TOTP, b.stored(b.login, SecretField.TOTP_SECRET), "the one-time key stays as stored")
        assertEquals(LOGIN_NOTES, b.stored(b.login, SecretField.NOTES), "the notes stay as stored")
        assertEquals("Bank two", b.fake().itemDetail(b.login)?.name, "the name is saved")
        assertEquals(emptyList(), b.counting.opened, "the save opened no secret")
        b.crashes.none()
    }

    @Test
    fun aTypedPasswordReplacesAndTheRestStayKept() {
        val b = Bed()
        b.open(b.login)
        val n = b.edit(b.login)
        b.save(n, "Bank", mapOf("password" to "road-New-Word"))
        val input = assertNotNull(b.counting.logins.singleOrNull(), "one save")
        assertFalse(SecretField.PASSWORD in input.keptFields, "the typed password is not kept")
        assertTrue(SecretField.NOTES in input.keptFields, "the untouched notes stay kept")
        assertEquals("road-New-Word", b.stored(b.login, SecretField.PASSWORD))
        assertEquals(emptyList(), b.counting.opened, "the save opened no secret")
        b.crashes.none()
    }

    @Test
    fun aCardSaveKeepsItsNumberAndCode() {
        val b = Bed()
        b.open(b.card)
        val n = b.edit(b.card)
        b.save(n, "Visa two")
        val input = assertNotNull(b.counting.cards.singleOrNull(), "one save")
        assertTrue(SecretField.CARD_NUMBER in input.keptFields && SecretField.CARD_CODE in input.keptFields, "number and code kept")
        assertEquals(NUMBER, b.stored(b.card, SecretField.CARD_NUMBER))
        assertEquals(CODE, b.stored(b.card, SecretField.CARD_CODE))
        assertEquals(emptyList(), b.counting.opened, "the save opened no secret")
        b.crashes.none()
    }

    @Test
    fun aNoteSaveKeepsItsText() {
        val b = Bed()
        b.open(b.note)
        val n = b.edit(b.note)
        b.save(n, "Plans two")
        val input = assertNotNull(b.counting.notes.singleOrNull(), "one save")
        assertTrue(SecretField.NOTES in input.keptFields, "the text kept")
        assertEquals(NOTE_TEXT, b.stored(b.note, SecretField.NOTES))
        assertEquals(emptyList(), b.counting.opened, "the save opened no secret")
        b.crashes.none()
    }

    // ---- the page's Show asks first ----

    @Test
    fun showAsksFirstAndShowsOnlyAfterTheYes() {
        val b = Bed()
        b.open(b.login)
        b.actions.showSecret(b.login, SecretField.PASSWORD)
        b.seen()
        assertIs<AskState.Asking>(b.api.snapshot.ask, "the ask is on show")
        assertFalse(SecretField.PASSWORD in b.shownNow(), "nothing shown before the yes")
        b.m.answerAsk(io.silencelen.andvari.core.app.fake.FakeScenes.PASSWORD)
        b.seen()
        assertTrue(SecretField.PASSWORD in b.shownNow(), "shown after the yes")
        assertEquals(emptyList(), b.counting.opened, "opened only through the ask, never directly")
        b.crashes.none()
    }

    @Test
    fun showCancelledShowsNothing() {
        val b = Bed()
        b.open(b.login)
        b.actions.showSecret(b.login, SecretField.PASSWORD)
        b.seen()
        b.m.cancelAsk()
        b.seen()
        assertFalse(SecretField.PASSWORD in b.shownNow(), "a cancelled ask shows nothing")
        b.crashes.none()
    }

    @Test
    fun withNoAskAtAllNothingIsShown() {
        val b = Bed(withAsk = false)
        b.open(b.login)
        b.actions.showSecret(b.login, SecretField.PASSWORD)
        b.seen()
        assertFalse(SecretField.PASSWORD in b.shownNow(), "no ask: fail closed")
        b.crashes.none()
    }
}
