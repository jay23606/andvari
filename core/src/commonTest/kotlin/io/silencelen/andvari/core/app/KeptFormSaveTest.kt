package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An editor opened without reading a secret ([io.silencelen.andvari.core.app.content.VaultContent.keptLoginForm],
 * [io.silencelen.andvari.core.app.content.VaultContent.keptCardForm]), on the fake: each secret field set in the item
 * comes empty and held kept, the save writes the stored value back for it, and a save that could put a value the
 * person did not see, or another item's value, fails and writes nothing.
 */
class KeptFormSaveTest {
    private val stored = "pw-a1"
    private val other = "pw-m2"
    private val note = "note-a"
    private val key = "otpauth://totp/Bank?secret=JBSWY3DPEHPK3PXP"
    private val digits = "4111111111111111"

    private class Vault(val c: FakeVaultContent, val bank: String, val mail: String, val visa: String)

    private fun open(): Vault {
        val app = FakeScenes.desktopAt(FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the scene opened the vault")
        val c = assertNotNull(app.fakeContent)
        val bank = c.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Bank", notes = note, favorite = true, login = LoginData(username = "me", password = stored, uris = listOf("https://bank.example"), totp = key)),
        )
        val mail = c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Mail", "me", other, "https://mail.example")
        val visa = c.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(
                type = "card", name = "Visa", notes = note,
                card = CardData(cardholderName = "Ana Ex", number = digits, expMonth = "07", expYear = "2031", securityCode = "123", postalCode = "94110"),
            ),
        )
        return Vault(c, bank, mail, visa)
    }

    private fun Vault.login(id: String): LoginData = assertNotNull(c.serverDoc(id)?.login)

    private fun Vault.card(id: String): CardData = assertNotNull(c.serverDoc(id)?.card)

    private val changedElsewhere = ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE)

    @Test
    fun theLoginFormHoldsNoSecretAndMarksEachSetOneKept() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank))
        assertEquals("Bank", form.name)
        assertEquals("me", form.username)
        assertEquals(listOf("https://bank.example"), form.uris)
        assertTrue(form.favorite)
        assertEquals("", form.password)
        assertEquals("", form.notes)
        assertEquals("", form.totp)
        assertEquals(setOf(SecretField.PASSWORD, SecretField.NOTES, SecretField.TOTP_SECRET), form.keptFields)
        assertEquals(setOf(SecretField.PASSWORD), assertNotNull(v.c.keptLoginForm(v.mail)).keptFields, "only the fields set in the item")
        assertNull(v.c.keptLoginForm(v.visa), "a card is not a login")
        assertNull(v.c.keptLoginForm("00000000-0000-4000-8000-00000000ffff"), "no such item")
    }

    @Test
    fun theCardFormHoldsItsStoredFieldsAndNoSecret() {
        val v = open()
        val form = assertNotNull(v.c.keptCardForm(v.visa))
        assertEquals("Visa", form.name)
        assertEquals("Ana Ex", form.cardholder)
        assertEquals("07", form.expMonth)
        assertEquals("2031", form.expYear)
        assertEquals("94110", form.postalCode)
        assertEquals("", form.number)
        assertEquals("", form.securityCode)
        assertEquals("", form.notes)
        assertEquals(setOf(SecretField.CARD_NUMBER, SecretField.CARD_CODE, SecretField.NOTES), form.keptFields)
        assertNull(v.c.keptCardForm(v.bank), "a login is not a card")
    }

    @Test
    fun aKeptLoginSaveKeepsEveryStoredValue() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank)).edited(name = "Bank two")
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(v.bank, form, null) })
        assertEquals("Bank two", v.c.serverDoc(v.bank)?.name)
        assertEquals(stored, v.login(v.bank).password)
        assertEquals(key, v.login(v.bank).totp)
        assertEquals(note, v.c.serverDoc(v.bank)?.notes)
    }

    @Test
    fun aKeptCardSaveKeepsEveryStoredValue() {
        val v = open()
        val form = assertNotNull(v.c.keptCardForm(v.visa)).edited(name = "Visa two")
        assertEquals(ActionResult.Ok, await { v.c.saveCard(v.visa, form, null) })
        assertEquals("Visa two", v.c.serverDoc(v.visa)?.name)
        assertEquals(digits, v.card(v.visa).number)
        assertEquals("123", v.card(v.visa).securityCode)
        assertEquals("94110", v.card(v.visa).postalCode)
        assertEquals("07", v.card(v.visa).expMonth)
        assertEquals("2031", v.card(v.visa).expYear)
        assertEquals("Ana Ex", v.card(v.visa).cardholderName)
        assertEquals(note, v.c.serverDoc(v.visa)?.notes)
    }

    @Test
    fun aTypedValueReplacesItsFieldAndAnEmptyOneClearsIt() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank)).edited(password = "pw-b2", notes = "")
        assertEquals(setOf(SecretField.TOTP_SECRET), form.keptFields)
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(v.bank, form, null) })
        assertEquals("pw-b2", v.login(v.bank).password)
        assertNull(v.c.serverDoc(v.bank)?.notes, "cleared")
        assertEquals(key, v.login(v.bank).totp, "still kept")
    }

    @Test
    fun aKeptFieldThatHoldsAValueFailsAndWritesNothing() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank))
        val filled = LoginInput("Bank", "me", "pw-x9", listOf("https://bank.example"), "", "", true)
            .keptAt(v.bank, assertNotNull(form.openedRev), setOf(SecretField.PASSWORD, SecretField.NOTES, SecretField.TOTP_SECRET))
        assertIs<ActionResult.Failed>(await { v.c.saveLogin(v.bank, filled, null) })
        assertEquals(stored, v.login(v.bank).password)
        val card = assertNotNull(v.c.keptCardForm(v.visa))
        val typed = CardInput("Visa", "Ana Ex", "4242424242424242", "07", "2031", "", "94110", "", false)
            .keptAt(v.visa, assertNotNull(card.openedRev), setOf(SecretField.CARD_NUMBER))
        assertIs<ActionResult.Failed>(await { v.c.saveCard(v.visa, typed, null) })
        assertEquals(digits, v.card(v.visa).number)
    }

    @Test
    fun aKeptFieldChangedSinceTheOpenIsRefusedAsChangedElsewhere() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank))
        val meanwhile = LoginInput("Bank", "me", "pw-c3", listOf("https://bank.example"), note, key, true)
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(v.bank, meanwhile, null) })
        assertEquals(ActionResult.Failed(changedElsewhere), await { v.c.saveLogin(v.bank, form.edited(name = "Old view"), null) })
        assertEquals("pw-c3", v.login(v.bank).password, "the newer value stands")
        assertEquals("Bank", v.c.serverDoc(v.bank)?.name, "nothing was written")

        val card = assertNotNull(v.c.keptCardForm(v.visa))
        val cardMeanwhile = CardInput("Visa", "Ana Ex", digits, "07", "2031", "999", "94110", note, false)
        assertEquals(ActionResult.Ok, await { v.c.saveCard(v.visa, cardMeanwhile, null) })
        assertEquals(ActionResult.Failed(changedElsewhere), await { v.c.saveCard(v.visa, card.edited(name = "Old view"), null) })
        assertEquals("999", v.card(v.visa).securityCode)
    }

    @Test
    fun aRevisionThatMovedWithoutTouchingAKeptFieldStillSaves() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank))
        val meanwhile = LoginInput("Bank", "someone", stored, listOf("https://bank.example"), note, key, true)
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(v.bank, meanwhile, null) })
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(v.bank, form.edited(name = "Bank two"), null) })
        assertEquals(stored, v.login(v.bank).password)
        assertEquals(note, v.c.serverDoc(v.bank)?.notes)
    }

    @Test
    fun aKeptSaveWritesEachValueBackExactlyAsStored() {
        val v = open()
        val bare = "JBSWY3DPEHPK3PXP"
        val blank = "   "
        val raw = v.c.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Raw", notes = blank, login = LoginData(username = "me", password = stored, uris = listOf("https://raw.example"), totp = bare)),
        )
        val form = assertNotNull(v.c.keptLoginForm(raw))
        assertEquals(setOf(SecretField.PASSWORD, SecretField.NOTES, SecretField.TOTP_SECRET), form.keptFields)
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(raw, form.edited(name = "Raw two"), null) })
        val login = assertNotNull(v.c.serverDoc(raw))
        assertEquals("Raw two", login.name)
        assertEquals(bare, login.login?.totp, "a bare key is not turned into a link")
        assertEquals(blank, login.notes, "notes of spaces only stay")
        assertEquals(stored, login.login?.password)

        val spaced = v.c.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "card", name = "Raw card", notes = blank, card = CardData(number = "4111 1111 1111 1111", expMonth = "07", expYear = "2031", securityCode = "1 23")),
        )
        val cardForm = assertNotNull(v.c.keptCardForm(spaced))
        assertEquals(setOf(SecretField.CARD_NUMBER, SecretField.CARD_CODE, SecretField.NOTES), cardForm.keptFields)
        assertEquals(ActionResult.Ok, await { v.c.saveCard(spaced, cardForm.edited(name = "Raw card two"), null) })
        val card = assertNotNull(v.c.serverDoc(spaced))
        assertEquals("Raw card two", card.name)
        assertEquals("4111 1111 1111 1111", card.card?.number, "the number keeps its spaces")
        assertEquals("1 23", card.card?.securityCode, "the code keeps its space")
        assertEquals(blank, card.notes)
    }

    @Test
    fun aKeptFieldChangedByAnEditNotYetSentIsRefusedAsChangedElsewhere() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank))
        v.c.setOffline(true)
        val waiting = LoginInput("Bank", "me", "pw-c3", listOf("https://bank.example"), note, key, true)
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(v.bank, waiting, null) })
        assertEquals(ActionResult.Failed(changedElsewhere), await { v.c.saveLogin(v.bank, form.edited(name = "Old view"), null) })
        assertEquals("pw-c3", v.c.revealSecret(v.bank, SecretField.PASSWORD), "the waiting edit stands")
        v.c.setOffline(false)
        assertEquals(ActionResult.Ok, await { v.c.refresh() })
        assertEquals("pw-c3", v.login(v.bank).password)
        assertEquals("Bank", v.c.serverDoc(v.bank)?.name, "the old view was never written")
    }

    @Test
    fun aSyncThatLeftEveryKeptValueAsOpenedIsNotRefused() {
        val v = open()
        v.c.setOffline(true)
        val waiting = LoginInput("Bank", "me", "pw-c3", listOf("https://bank.example"), note, key, true)
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(v.bank, waiting, null) })
        val form = assertNotNull(v.c.keptLoginForm(v.bank))
        v.c.setOffline(false)
        assertEquals(ActionResult.Ok, await { v.c.refresh() })
        assertEquals("pw-c3", v.login(v.bank).password, "the waiting edit was sent")
        assertEquals(ActionResult.Ok, await { v.c.saveLogin(v.bank, form.edited(name = "Bank two"), null) })
        assertEquals("Bank two", v.c.serverDoc(v.bank)?.name)
        assertEquals("pw-c3", v.login(v.bank).password)
        assertEquals(key, v.login(v.bank).totp)
        assertEquals(note, v.c.serverDoc(v.bank)?.notes)
    }

    @Test
    fun aKeptFormSavedAsAnotherItemFailsAndCopiesNothing() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank))
        assertIs<ActionResult.Failed>(await { v.c.saveLogin(v.mail, form, null) })
        assertEquals(other, v.login(v.mail).password, "the other item keeps its own value")
        assertEquals("Mail", v.c.serverDoc(v.mail)?.name)
        val second = v.c.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "card", name = "Spare", card = CardData(number = "4242424242424242")))
        assertIs<ActionResult.Failed>(await { v.c.saveCard(second, assertNotNull(v.c.keptCardForm(v.visa)), null) })
        assertEquals("4242424242424242", v.card(second).number)
    }

    @Test
    fun aNewItemWithAKeptFieldFailsAndAddsNothing() {
        val v = open()
        val before = v.c.state.items.size
        assertIs<ActionResult.Failed>(await { v.c.saveLogin(null, assertNotNull(v.c.keptLoginForm(v.bank)), null) })
        assertIs<ActionResult.Failed>(await { v.c.saveCard(null, assertNotNull(v.c.keptCardForm(v.visa)), null) })
        assertEquals(before, v.c.state.items.size)
    }

    @Test
    fun editedOnlyNarrowsTheKeptFieldsAndKeepsWhereTheFormCameFrom() {
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.bank))
        val all = form.keptFields
        val pick = listOf<String?>(null, "", "pw-z7")
        for (p in pick) for (n in pick) for (t in pick) {
            val e = form.edited(password = p, notes = n, totp = t)
            assertTrue(all.containsAll(e.keptFields), "never wider")
            assertEquals(p == null, SecretField.PASSWORD in e.keptFields)
            assertEquals(n == null, SecretField.NOTES in e.keptFields)
            assertEquals(t == null, SecretField.TOTP_SECRET in e.keptFields)
            assertEquals(form.openedRev, e.openedRev)
            assertEquals(form.openedItemId, e.openedItemId)
            assertTrue(e.edited().keptFields == e.keptFields, "an edit with no secret keeps the set as it is")
        }
        val card = assertNotNull(v.c.keptCardForm(v.visa))
        val e = card.edited(number = "4242424242424242")
        assertEquals(setOf(SecretField.CARD_CODE, SecretField.NOTES), e.keptFields)
        assertEquals(card.openedItemId, e.edited(securityCode = "").openedItemId)
        assertEquals(setOf(SecretField.NOTES), e.edited(securityCode = "").keptFields)
    }

    @Test
    fun anInputAScreenBuildsHoldsNothingKeptAndCannotBeMadeTo() {
        val login = LoginInput("Bank", "me", "", emptyList(), "", "", false)
        val none = emptySet<SecretField>()
        assertEquals(none, login.keptFields)
        assertNull(login.openedRev)
        assertNull(login.openedItemId)
        assertEquals(none, login.edited(name = "x").keptFields)
        val card = CardInput("Visa", "", "", "", "", "", "", "", false)
        assertEquals(none, card.edited(name = "x").keptFields)
        assertNull(card.edited().openedRev)
        // The set handed out is a copy: changing it changes nothing in the form.
        val v = open()
        val form = assertNotNull(v.c.keptLoginForm(v.mail)).edited(password = "pw-n4")
        (form.keptFields as? MutableSet<SecretField>)?.add(SecretField.PASSWORD)
        assertEquals(none, form.keptFields)
    }
}
