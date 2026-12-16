package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Asking before showing or copying, second set, the editor's KEPT form in the engine (the contract's "Editing" part), on a phone and a computer:
 *  - the form an editor opens on an item whose secrets were not revealed holds none of them, and nothing of their length;
 *  - a save of it writes each stored secret back unchanged, byte for byte (values a careless round trip would change:
 *    two forms of e-acute, a tab, a zero-width space, a line separator, a character outside the BMP), takes it from the
 *    sealed item at the opening point with NO ask, opens no grace, and does not count the untouched password as changed
 *    (no earlier password is added);
 *  - a typed password replaces only the password, and the other kept fields stay as stored; an editor save adds no
 *    earlier password (spec 02 section 3); a card's kept number and code stay as stored;
 *  - revealing in the editor is the one road ([io.silencelen.andvari.core.app.AskAgainApi.requestSecret]): asked.
 * Reading a value back goes through the ask (a yes), as a screen would. Uses the first set's rig unchanged.
 * These cases pin required behaviour; change one only with a written security review.
 */
class EditorKeptFormTest {
    private val platforms = listOf(AppPlatform.ANDROID, AppPlatform.LINUX)

    private val trickyPassword = "pw-\u00E9e\u0301 \t\u200B\uD83D\uDD11-Rk2"
    private val trickyNotes = "line one\r\nline two\u2028\u00A0end "
    private val totpKey = "GEZDGNBVGY3TQOJQ"
    private val storedValues get() = listOf(trickyPassword, trickyNotes, totpKey, AskCanary.CARD_NUMBER)

    private class Tricky(val w: AskWorld, val s: AskWorld.Seeded, val loginId: String)

    private suspend fun world(p: AppPlatform): Tricky {
        val w = AskWorld(p)
        w.start()
        w.signUp()
        val s = w.seed()
        val c = w.content
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Tricky", "robin", trickyPassword, listOf("https://tricky.test"), trickyNotes, totpKey, false), null))
        val id = c.state.items.single { it.name == "Tricky" }.itemId
        assertEquals(ActionResult.Ok, c.syncQuietly())
        return Tricky(w, s, id)
    }

    /** The stored value of [field] of [itemId], through the one road: asked, then a yes (or inside the grace at once). */
    private fun AskWorld.stored(itemId: String, field: SecretField): String? {
        val got = request(itemId, field, SecretUse.SHOW)
        if (got.values.isEmpty()) yes()
        assertEquals(1, got.values.size, "the one road hands $field over once")
        return got.values.single()
    }

    @Test fun theEditorsFormHoldsNoSecretAndNothingOfItsLength() = runBlocking<Unit> {
        for (p in platforms) {
            val t = world(p)
            val login = KeptEditorTestSeam.keptLoginForm(t.w.content, t.loginId)
            val card = KeptEditorTestSeam.keptCardForm(t.w.content, t.s.cardId)
            for (text in KeptEditorTestSeam.textOf(login) + KeptEditorTestSeam.textOf(card)) {
                for (v in storedValues + AskCanary.searchable) assertFalse(v in text, "on $p: the editor's form holds a stored secret")
            }
            val kept = listOf(
                Triple("password", login.password, trickyPassword),
                Triple("notes", login.notes, trickyNotes),
                Triple("one-time code key", login.totp, totpKey),
                Triple("card number", card.number, AskCanary.CARD_NUMBER),
                Triple("card code", card.securityCode, AskCanary.CARD_CODE),
            )
            for ((what, text, value) in kept) {
                assertTrue(text.isEmpty() || text.length != value.length, "on $p: the kept $what is as long as the stored value")
                assertFalse(value.isNotEmpty() && text == value, "on $p: the kept $what holds the stored value")
            }
            t.w.noAsk("on $p: opening the editor asked")
        }
    }

    @Test fun aTitleOnlySaveWritesEveryKeptSecretBackByteForByte_withNoAsk_noGrace_andNoEarlierPasswordAdded() = runBlocking<Unit> {
        for (p in platforms) {
            val t = world(p)
            val c = t.w.content
            val earlierBefore = assertNotNull(c.itemDetail(t.loginId)).previousPasswords
            val sentBefore = t.w.server.sent.size
            val form = KeptEditorTestSeam.keptLoginForm(c, t.loginId)
            assertEquals(ActionResult.Ok, c.saveLogin(t.loginId, KeptEditorTestSeam.renamed(form, "Tricky 2"), null), "on $p: the kept save")
            t.w.noAsk("on $p: the kept save asked")
            assertEquals(ActionResult.Ok, c.syncQuietly())
            assertTrue(t.w.server.sent.size > sentBefore, "on $p: the rig: the save went to the server")
            val d = assertNotNull(c.itemDetail(t.loginId))
            assertEquals("Tricky 2", d.name)
            assertTrue(d.hasPassword && d.hasNotes && d.hasTotp, "on $p: a kept field was cleared by the save")
            assertEquals(earlierBefore, d.previousPasswords, "on $p: an untouched password was counted as changed")
            // No grace was opened by the save: the next show is asked.
            val next = t.w.request(t.loginId)
            assertTrue(next.values.isEmpty(), "on $p: the kept save opened a grace")
            t.w.asking()
            t.w.yes()
            assertContentEquals(trickyPassword.encodeToByteArray(), assertNotNull(next.values.single()).encodeToByteArray(), "on $p: the password's bytes")
            assertContentEquals(trickyNotes.encodeToByteArray(), assertNotNull(t.w.stored(t.loginId, SecretField.NOTES)).encodeToByteArray(), "on $p: the notes' bytes")
            assertEquals(totpKey, t.w.stored(t.loginId, SecretField.TOTP_SECRET)?.uppercase()?.substringAfter("SECRET=")?.substringBefore('&'), "on $p: the one-time code key")
        }
    }

    @Test fun aTypedPasswordReplacesOnlyThePassword() = runBlocking<Unit> {
        for (p in platforms) {
            val t = world(p)
            val c = t.w.content
            val earlierBefore = assertNotNull(c.itemDetail(t.loginId)).previousPasswords
            val form = KeptEditorTestSeam.withTypedPassword(KeptEditorTestSeam.keptLoginForm(c, t.loginId), "pw-typed-Nz7")
            assertEquals(ActionResult.Ok, c.saveLogin(t.loginId, form, null))
            t.w.noAsk("on $p: a save asked")
            assertEquals("pw-typed-Nz7", t.w.stored(t.loginId, SecretField.PASSWORD), "on $p: the typed password")
            assertContentEquals(trickyNotes.encodeToByteArray(), assertNotNull(t.w.stored(t.loginId, SecretField.NOTES)).encodeToByteArray(), "on $p: the kept notes")
            assertTrue(t.w.stored(t.loginId, SecretField.TOTP_SECRET).orEmpty().uppercase().contains(totpKey), "on $p: the kept one-time code key")
            assertEquals(earlierBefore, assertNotNull(c.itemDetail(t.loginId)).previousPasswords, "on $p: an editor save keeps no earlier password (spec 02 section 3)")
        }
    }

    @Test fun aCardsKeptNumberAndCodeStayAsStored() = runBlocking<Unit> {
        for (p in platforms) {
            val t = world(p)
            val c = t.w.content
            val form: CardInput = KeptEditorTestSeam.keptCardForm(c, t.s.cardId)
            assertEquals(ActionResult.Ok, c.saveCard(t.s.cardId, KeptEditorTestSeam.renamed(form, "Visa 2"), null))
            t.w.noAsk("on $p: the kept save asked")
            val card = assertNotNull(assertNotNull(c.itemDetail(t.s.cardId)).card)
            assertTrue(card.hasNumber && card.hasCode, "on $p: a kept card field was cleared by the save")
            assertEquals(AskCanary.CARD_NUMBER, t.w.stored(t.s.cardId, SecretField.CARD_NUMBER), "on $p: the number")
            assertEquals(AskCanary.CARD_CODE, t.w.stored(t.s.cardId, SecretField.CARD_CODE), "on $p: the code")
        }
    }

    @Test fun revealingInTheEditorIsTheOneRoad_askedOutsideTheGrace() = runBlocking<Unit> {
        for (p in platforms) {
            val t = world(p)
            for (field in listOf(SecretField.PASSWORD, SecretField.NOTES, SecretField.TOTP_SECRET)) {
                t.w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
                val got = t.w.request(t.loginId, field)
                assertTrue(got.values.isEmpty(), "on $p: $field was revealed in the editor with no ask")
                assertEquals(SecretUse.SHOW, t.w.asking().use)
                t.w.gate.cancelAsk()
                assertEquals(listOf<String?>(null), got.values)
            }
        }
    }
}
