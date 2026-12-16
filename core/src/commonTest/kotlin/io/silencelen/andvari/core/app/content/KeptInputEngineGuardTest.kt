package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The vault's own content, which does not write kept fields back yet: an editor's input that holds a kept field fails
 * with the save's failure line and writes nothing, for an edit and for a new item alike, while the same values in an
 * input a screen builds save as before.
 */
class KeptInputEngineGuardTest {
    private val bank = "00000000-0000-4000-8000-0000000000b1"
    private val visa = "00000000-0000-4000-8000-0000000000c1"
    private val diary = "00000000-0000-4000-8000-0000000000d1"
    private val vault = FakeVaultContent.PERSONAL_VAULT_ID

    private class Rig(val f: FakeContentSource, val c: ContentController)

    private fun rig(): Rig {
        val f = FakeContentSource(createCryptoProvider())
        f.live[bank] = VaultItem(
            bank, vault, 1, f.nowMs,
            ItemDoc(type = "login", name = "Bank", notes = "note-a", login = LoginData(username = "me", password = "pw-a1", uris = listOf("https://bank.example"))),
        )
        f.live[visa] = VaultItem(
            visa, vault, 1, f.nowMs,
            ItemDoc(type = "card", name = "Visa", notes = "note-a", card = CardData(number = "4111111111111111", securityCode = "123")),
        )
        val c = ContentController(f, f.crypto, f, null)
        c.publish()
        return Rig(f, c)
    }

    @Test
    fun aLoginInputWithKeptFieldsFailsAndWritesNothing() = runBlocking<Unit> {
        val r = rig()
        val before = r.f.live.toMap()
        val edit = LoginInput("Bank two", "me", "", listOf("https://bank.example"), "", "", false)
            .keptAt(bank, 1L, setOf(SecretField.PASSWORD, SecretField.NOTES))
        assertEquals(ActionResult.Failed(ContentCopy.SAVE_FAILED), r.c.saveLogin(bank, edit, null))
        val made = LoginInput("New", "me", "", listOf("https://new.example"), "", "", false).keptAt(bank, 1L, setOf(SecretField.PASSWORD))
        assertEquals(ActionResult.Failed(ContentCopy.SAVE_FAILED), r.c.saveLogin(null, made, null))
        assertEquals(before, r.f.live.toMap(), "nothing was written")
        assertTrue(r.f.queue.isEmpty(), "nothing waits to be sent")
        // The same edit from a screen saves: the failure above is the kept fields', nothing else's.
        assertEquals(ActionResult.Ok, r.c.saveLogin(bank, LoginInput("Bank two", "me", "pw-b2", listOf("https://bank.example"), "", "", false), null))
        assertEquals("Bank two", r.f.live[bank]?.doc?.name)
    }

    @Test
    fun aCardInputWithKeptFieldsFailsAndWritesNothing() = runBlocking<Unit> {
        val r = rig()
        val before = r.f.live.toMap()
        val edit = CardInput("Visa two", "", "", "", "", "", "", "", false)
            .keptAt(visa, 1L, setOf(SecretField.CARD_NUMBER, SecretField.CARD_CODE, SecretField.NOTES))
        assertEquals(ActionResult.Failed(ContentCopy.SAVE_FAILED), r.c.saveCard(visa, edit, null))
        val made = CardInput("New", "", "", "", "", "", "", "", false).keptAt(visa, 1L, setOf(SecretField.CARD_NUMBER))
        assertEquals(ActionResult.Failed(ContentCopy.SAVE_FAILED), r.c.saveCard(null, made, null))
        assertEquals(before, r.f.live.toMap(), "nothing was written")
        assertTrue(r.f.queue.isEmpty(), "nothing waits to be sent")
        assertEquals(ActionResult.Ok, r.c.saveCard(visa, CardInput("Visa two", "", "4111111111111111", "", "", "123", "", "", false), null))
        assertEquals("Visa two", r.f.live[visa]?.doc?.name)
    }

    @Test
    fun aNoteInputWithAKeptBodyFailsAndWritesNothing() = runBlocking<Unit> {
        val r = rig()
        r.f.live[diary] = VaultItem(diary, vault, 1, r.f.nowMs, ItemDoc(type = "note", name = "Diary", notes = "body-a"))
        r.c.publish()
        assertNotNull(r.c.keptNoteForm(diary), "a form is handed out")
        val before = r.f.live.toMap()
        val edit = NoteInput("Diary two", "", false).keptAt(diary, 1L, setOf(SecretField.NOTES))
        assertEquals(ActionResult.Failed(ContentCopy.SAVE_FAILED), r.c.saveNote(diary, edit, null))
        val made = NoteInput("New", "", false).keptAt(diary, 1L, setOf(SecretField.NOTES))
        assertEquals(ActionResult.Failed(ContentCopy.SAVE_FAILED), r.c.saveNote(null, made, null))
        assertEquals(before, r.f.live.toMap(), "nothing was written")
        assertTrue(r.f.queue.isEmpty(), "nothing waits to be sent")
        assertEquals(ActionResult.Ok, r.c.saveNote(diary, NoteInput("Diary two", "body-b", false), null))
        assertEquals("Diary two", r.f.live[diary]?.doc?.name)
    }
}
