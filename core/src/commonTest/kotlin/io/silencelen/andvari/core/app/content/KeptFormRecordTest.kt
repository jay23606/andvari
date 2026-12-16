package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.edited
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The editors' kept forms in the vault's own content: a form holds no secret, a save writes each kept field back as it
 * is stored, a change is judged by each kept value, and the record of each open is the content's own, its digests keyed
 * per unlock, dropped at the save and wiped at the close.
 */
class KeptFormRecordTest {
    private val vault = FakeVaultContent.PERSONAL_VAULT_ID
    private val bank = "00000000-0000-4000-8000-0000000000b1"
    private val visa = "00000000-0000-4000-8000-0000000000c1"
    private val diary = "00000000-0000-4000-8000-0000000000d1"
    private val changedElsewhere = ActionResult.Failed(ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE))
    private val failed = ActionResult.Failed(ContentCopy.SAVE_FAILED)

    private class Rig(val f: FakeContentSource, val c: ContentController)

    /** A bare base32 key, whitespace-only notes, a spaced card number and code: values a save must not reshape. */
    private fun rig(f: FakeContentSource = FakeContentSource(createCryptoProvider())): Rig {
        f.live[bank] = VaultItem(
            bank, vault, 1, f.nowMs,
            ItemDoc(type = "login", name = "Bank", notes = "  \n ", login = LoginData(username = "me", password = "pw-a1", uris = listOf("https://bank.example"), totp = "JBSWY3DPEHPK3PXP")),
        )
        f.live[visa] = VaultItem(visa, vault, 1, f.nowMs, ItemDoc(type = "card", name = "Visa", card = CardData(number = "4111 1111 1111 1111", securityCode = " 123 ")))
        f.live[diary] = VaultItem(diary, vault, 1, f.nowMs, ItemDoc(type = "note", name = "Diary", notes = " \t "))
        return Rig(f, ContentController(f, f.crypto, f, null).also { it.publish() })
    }

    @Test
    fun eachKeptFormHoldsNoSecret() {
        val r = rig()
        val login = assertNotNull(r.c.keptLoginForm(bank))
        assertEquals(listOf("", "", ""), listOf(login.password, login.notes, login.totp))
        assertEquals(setOf(SecretField.PASSWORD, SecretField.NOTES, SecretField.TOTP_SECRET), login.keptFields)
        assertEquals(listOf("Bank", "me", "https://bank.example"), listOf(login.name, login.username) + login.uris)
        val card = assertNotNull(r.c.keptCardForm(visa))
        assertEquals(listOf("", "", ""), listOf(card.number, card.securityCode, card.notes))
        assertEquals(setOf(SecretField.CARD_NUMBER, SecretField.CARD_CODE), card.keptFields)
        val note = assertNotNull(r.c.keptNoteForm(diary))
        assertEquals("", note.text)
        assertEquals(setOf(SecretField.NOTES), note.keptFields)
        assertTrue(r.f.uses.isEmpty(), "nothing was revealed, so no use is recorded")
        assertNull(r.c.keptCardForm(bank), "a login opens no card form")
        assertNull(r.c.keptNoteForm(visa), "a card opens no note form")
    }

    @Test
    fun aSaveWritesEachKeptValueBackAsStored() = runBlocking<Unit> {
        val r = rig()
        val before = r.f.live.toMap()
        assertEquals(ActionResult.Ok, r.c.saveLogin(bank, assertNotNull(r.c.keptLoginForm(bank)).edited(name = "Bank two"), null))
        assertEquals(ActionResult.Ok, r.c.saveCard(visa, assertNotNull(r.c.keptCardForm(visa)).edited(name = "Visa two"), null))
        assertEquals(ActionResult.Ok, r.c.saveNote(diary, assertNotNull(r.c.keptNoteForm(diary)).edited(name = "Diary two"), null))
        assertEquals(before.getValue(bank).doc.copy(name = "Bank two"), r.f.live.getValue(bank).doc, "the key, the password and the notes byte for byte")
        assertEquals(before.getValue(visa).doc.copy(name = "Visa two"), r.f.live.getValue(visa).doc, "the spaced number and code byte for byte")
        assertEquals(before.getValue(diary).doc.copy(name = "Diary two"), r.f.live.getValue(diary).doc, "the whitespace-only body byte for byte")
    }

    @Test
    fun anUnsentEditAfterTheOpenIsRefused_aChangeOfNoKeptValueIsNot() = runBlocking<Unit> {
        val r = rig()
        val form = assertNotNull(r.c.keptLoginForm(bank))
        r.f.offline = true
        assertEquals(ActionResult.Ok, r.c.saveLogin(bank, LoginInput("Bank", "me", "pw-b2", listOf("https://bank.example"), "", "", false), null))
        assertEquals(1L, r.f.item(bank)?.rev, "an edit not yet sent leaves the revision as it was")
        assertEquals(changedElsewhere, r.c.saveLogin(bank, form.edited(name = "Bank three"), null))
        assertEquals("pw-b2", r.f.item(bank)?.doc?.login?.password, "the newer password stays")

        val s = rig()
        val other = assertNotNull(s.c.keptLoginForm(bank))
        s.f.live[bank] = s.f.live.getValue(bank).let { it.copy(rev = 5, doc = it.doc.copy(name = "Bank elsewhere")) }
        assertEquals(ActionResult.Ok, s.c.saveLogin(bank, other.edited(name = "Bank four"), null), "the revision moved, no kept value did")
        assertEquals("pw-a1", s.f.live.getValue(bank).doc.login?.password)
    }

    @Test
    fun aCreateWithKeptFieldsAndAKeptFieldTheSaveFillsFail() = runBlocking<Unit> {
        val r = rig()
        val form = assertNotNull(r.c.keptLoginForm(bank))
        val before = r.f.live.toMap()
        assertEquals(failed, r.c.saveLogin(null, form, null), "a create with kept fields")
        assertEquals(failed, r.c.saveLogin(visa, form, null), "another item than the form's")
        val filled = LoginInput("Bank", "me", "typed", listOf("https://bank.example"), "", "", false).keptAt(bank, assertNotNull(form.openedRev), form.keptFields, form.openId)
        assertEquals(failed, r.c.saveLogin(bank, filled, null), "a kept field the save fills")
        assertEquals(before, r.f.live.toMap(), "nothing was written")
        assertTrue(r.f.queue.isEmpty(), "nothing waits to be sent")
        assertEquals(ActionResult.Ok, r.c.saveLogin(bank, form.edited(password = "typed"), null), "typed, the field is no longer kept")
        assertEquals(listOf("typed", "JBSWY3DPEHPK3PXP"), listOf(r.f.live.getValue(bank).doc.login?.password, r.f.live.getValue(bank).doc.login?.totp))
    }

    @Test
    fun theRecordOfAnOpenIsDroppedAtTheSaveAndWipedAtTheClose() = runBlocking<Unit> {
        val r = rig()
        val form = assertNotNull(r.c.keptLoginForm(bank))
        assertNotNull(r.c.keptNoteForm(diary))
        assertEquals(2, r.c.keptOpensHeld)
        assertTrue(r.c.keptKeyHeld)
        assertEquals(ActionResult.Ok, r.c.saveLogin(bank, form.edited(name = "Bank two"), null))
        assertEquals(1, r.c.keptOpensHeld, "the save dropped its own record")
        assertEquals(changedElsewhere, r.c.saveLogin(bank, form.edited(name = "Bank three"), null), "a save of an open no record vouches for")
        assertEquals("Bank two", r.f.live.getValue(bank).doc.name)
        r.c.close()
        assertEquals(0, r.c.keptOpensHeld, "the close wiped every record")
        assertFalse(r.c.keptKeyHeld, "and the key of their digests")
        assertNull(r.c.keptLoginForm(bank), "a closed content opens no form")
    }

    @Test
    fun theDigestIsKeyedPerUnlock() {
        val f = FakeContentSource(createCryptoProvider())
        val one = rig(f)
        assertNotNull(one.c.keptNoteForm(diary))
        assertNotNull(one.c.keptNoteForm(diary))
        val (a, again) = one.c.heldKeptDigests
        assertTrue(a.contentEquals(again), "one key for this unlock")
        assertEquals(32, a.size)
        assertFalse(a.contentEquals(f.crypto.sha256(" \t ".encodeToByteArray())), "never a plain hash")
        one.c.close()
        val two = ContentController(f, f.crypto, f, null).also { it.publish() }
        assertNotNull(two.keptNoteForm(diary))
        assertFalse(a.contentEquals(two.heldKeptDigests.single()), "the next unlock keys the same value apart")
    }
}
