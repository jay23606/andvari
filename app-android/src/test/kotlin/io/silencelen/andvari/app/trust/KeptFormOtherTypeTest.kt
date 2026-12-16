package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * An editor's save through a kept form of another type than what is typed: nothing may be saved through it, since every
 * field the editor never read is empty and would be written over the stored one.
 */
class KeptFormOtherTypeTest {
    private val storedPw = "pw-o1"
    private val storedNotes = "nb-o1"
    private val storedNumber = "4242424242424242"
    private val storedCode = "7373"

    private class World(val c: FakeVaultContent, val vault: String, val loginId: String, val cardId: String, val noteId: String)

    private fun world(): World {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(fake.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val loginId = c.seed(vault, ItemDoc(type = "login", name = "Kept login", notes = storedNotes, login = LoginData(username = "me", password = storedPw)))
        val cardId = c.seed(vault, ItemDoc(type = "card", name = "Kept card", card = CardData(cardholderName = "Ana", number = storedNumber, securityCode = storedCode)))
        val noteId = c.seed(vault, ItemDoc(type = "note", name = "Kept note", notes = storedNotes))
        return World(c, vault, loginId, cardId, noteId)
    }

    /** What each editor holds typed while its kept fields are untouched: every secret empty. */
    private fun typedLogin() = LoginInput("Kept login", "me", "", emptyList(), "", "", false)
    private fun typedCard() = CardInput("Kept card", "Ana", "", "", "", "", "", "", false)
    private fun typedNote() = NoteInput("Kept note", "", false)

    @Test
    fun aFormOfAnotherTypeGivesNothingToSave() {
        val w = world()
        val loginForm = assertNotNull(w.c.keptLoginForm(w.loginId))
        val cardForm = assertNotNull(w.c.keptCardForm(w.cardId))
        val noteForm = assertNotNull(w.c.keptNoteForm(w.noteId))
        assertNull(typedLogin().keeping(cardForm, keptFieldsOf(cardForm)), "a login typed over a card's form")
        assertNull(typedLogin().keeping(noteForm, keptFieldsOf(noteForm)), "a login typed over a note's form")
        assertNull(typedCard().keeping(noteForm, keptFieldsOf(noteForm)), "a card typed over a note's form")
        assertNull(typedCard().keeping(loginForm, keptFieldsOf(loginForm)), "a card typed over a login's form")
        assertNull(typedNote().keeping(loginForm, keptFieldsOf(loginForm)), "a note typed over a login's form")
        assertNull(typedNote().keeping(cardForm, keptFieldsOf(cardForm)), "a note typed over a card's form")
        // Its own type's form gives the edit, and a new item (no form) is what was typed.
        assertNotNull(typedLogin().keeping(loginForm, keptFieldsOf(loginForm)))
        assertNotNull(typedCard().keeping(cardForm, keptFieldsOf(cardForm)))
        assertNotNull(typedNote().keeping(noteForm, keptFieldsOf(noteForm)))
        val fresh = typedLogin()
        assertSame(fresh, fresh.keeping(null, emptySet()))
    }

    /** The content, counting each save handed to it. */
    private class Counting(private val inner: VaultContent) : VaultContent by inner {
        var saves = 0
        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult { saves++; return inner.saveLogin(itemId, input, vaultId) }
        override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult { saves++; return inner.saveCard(itemId, input, vaultId) }
        override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult { saves++; return inner.saveNote(itemId, input, vaultId) }
    }

    @Test
    fun aSaveThroughAFormOfAnotherTypeSavesNothingAndAnswersTheSaveFailedLine() {
        val w = world()
        val c = Counting(w.c)
        val failed = ActionResult.Failed(ContentCopy.SAVE_FAILED)
        val cardForm = assertNotNull(w.c.keptCardForm(w.cardId))
        assertEquals(failed, runBlocking { saveTyped(c, w.loginId, typedLogin(), cardForm, keptFieldsOf(cardForm), w.vault) })
        val noteForm = assertNotNull(w.c.keptNoteForm(w.noteId))
        assertEquals(failed, runBlocking { saveTyped(c, w.cardId, typedCard(), noteForm, keptFieldsOf(noteForm), w.vault) })
        val loginForm = assertNotNull(w.c.keptLoginForm(w.loginId))
        assertEquals(failed, runBlocking { saveTyped(c, w.noteId, typedNote(), loginForm, keptFieldsOf(loginForm), w.vault) })
        assertEquals(0, c.saves, "nothing is saved")
        assertEquals(storedPw, w.c.revealSecret(w.loginId, SecretField.PASSWORD))
        assertEquals(storedNotes, w.c.revealSecret(w.loginId, SecretField.NOTES))
        assertEquals(storedNumber, w.c.revealSecret(w.cardId, SecretField.CARD_NUMBER))
        assertEquals(storedCode, w.c.revealSecret(w.cardId, SecretField.CARD_CODE))
        assertEquals(storedNotes, w.c.revealSecret(w.noteId, SecretField.NOTES))
        // The same save through the item's own form is handed on, and keeps each untouched field as stored.
        assertEquals(ActionResult.Ok, runBlocking { saveTyped(c, w.loginId, typedLogin(), loginForm, keptFieldsOf(loginForm), w.vault) })
        assertEquals(1, c.saves, "the edit is saved")
        assertEquals(storedPw, w.c.revealSecret(w.loginId, SecretField.PASSWORD))
        assertEquals(storedNotes, w.c.revealSecret(w.loginId, SecretField.NOTES))
    }
}
