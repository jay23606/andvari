package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A secure note's editor opened without reading the note's body
 * ([io.silencelen.andvari.core.app.content.VaultContent.keptNoteForm]), on the fake: the body comes empty and held
 * kept, the save writes the stored body back byte for byte, and a save that could put a body the person did not see,
 * or another note's body, fails and writes nothing.
 */
class KeptNoteFormTest {
    private val body = "Line one\n  indented line two\n"
    private val blank = " \n\t  "
    private val long = "0123456789abcdef ".repeat(4_000)

    private class Vault(val app: io.silencelen.andvari.core.app.fake.FakeAppApi, val c: FakeVaultContent, val diary: String, val spare: String)

    private fun open(): Vault {
        val app = FakeScenes.desktopAt(FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the scene opened the vault")
        val c = assertNotNull(app.fakeContent)
        val diary = c.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "note", name = "Diary", notes = body, favorite = true))
        val spare = c.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Spare", "note-s")
        return Vault(app, c, diary, spare)
    }

    private fun Vault.storedBody(id: String): String? = c.serverDoc(id)?.notes

    private val changedElsewhere = ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE)

    @Test
    fun theNoteFormHoldsNoBodyAndMarksItKeptWhenSet() {
        val v = open()
        val form = assertNotNull(v.c.keptNoteForm(v.diary))
        assertEquals("Diary", form.name)
        assertTrue(form.favorite)
        assertEquals("", form.text)
        assertEquals(setOf(SecretField.NOTES), form.keptFields)
        assertEquals(v.diary, form.openedItemId)
        assertNotNull(form.openedRev)
        val empty = v.c.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "note", name = "Empty"))
        assertEquals(emptySet<SecretField>(),assertNotNull(v.c.keptNoteForm(empty)).keptFields, "an empty body is not held kept")
        val login = v.c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Mail", "me", "pw-m2", "https://mail.example")
        assertNull(v.c.keptNoteForm(login), "a login is not a note")
        assertNull(v.c.keptNoteForm("00000000-0000-4000-8000-00000000ffff"), "no such item")
    }

    @Test
    fun aKeptBodyIsWrittenBackByteForByteWhateverItHolds() {
        val v = open()
        for ((i, held) in listOf(body, blank, long).withIndex()) {
            val id = v.c.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "note", name = "Kept $i", notes = held))
            val form = assertNotNull(v.c.keptNoteForm(id)).edited(name = "Kept $i two")
            assertEquals(ActionResult.Ok, await { v.c.saveNote(id, form, null) })
            assertEquals("Kept $i two", v.c.serverDoc(id)?.name)
            assertEquals(held, v.storedBody(id), "body $i kept exactly")
        }
    }

    @Test
    fun aTitleOnlyEditSavesWithoutAskingOrReadingTheBody() {
        val v = open()
        v.app.script.advance(31_000L)
        val form = assertNotNull(v.app.content?.keptNoteForm(v.diary)).edited(name = "Journal", favorite = false)
        assertEquals("", form.text, "the body was never read into the form")
        assertEquals(ActionResult.Ok, await { assertNotNull(v.app.content).saveNote(v.diary, form, null) })
        assertNull(v.app.snapshot.ask, "nothing was asked")
        assertEquals("Journal", v.c.serverDoc(v.diary)?.name)
        assertEquals(false, v.c.serverDoc(v.diary)?.favorite)
        assertEquals(body, v.storedBody(v.diary))
    }

    @Test
    fun editedTextReplacesTheBodyAndDropsItFromKept() {
        val v = open()
        val form = assertNotNull(v.c.keptNoteForm(v.diary))
        val typed = form.edited(text = "A new body")
        assertEquals(emptySet<SecretField>(),typed.keptFields)
        assertEquals("A new body", typed.text)
        assertEquals(form.openedItemId, typed.openedItemId)
        assertEquals(form.openedRev, typed.openedRev)
        assertEquals(ActionResult.Ok, await { v.c.saveNote(v.diary, typed, null) })
        assertEquals("A new body", v.storedBody(v.diary))
        val cleared = assertNotNull(v.c.keptNoteForm(v.diary)).edited(text = "")
        assertEquals(emptySet<SecretField>(),cleared.keptFields)
        assertEquals(ActionResult.Ok, await { v.c.saveNote(v.diary, cleared, null) })
        assertNull(v.storedBody(v.diary), "an empty body clears it")
    }

    @Test
    fun editedOnlyNarrowsAndAnInputAScreenBuildsHoldsNothingKept() {
        val v = open()
        val form = assertNotNull(v.c.keptNoteForm(v.diary))
        val renamed = form.edited(name = "x")
        assertEquals(setOf(SecretField.NOTES), renamed.keptFields)
        assertEquals(form.openedItemId, renamed.openedItemId)
        assertEquals(setOf(SecretField.NOTES), renamed.edited().keptFields, "an edit with no body keeps the set")
        val screen = NoteInput("Note", "", false)
        assertEquals(emptySet<SecretField>(),screen.keptFields)
        assertNull(screen.openedRev)
        assertNull(screen.openedItemId)
        assertEquals(emptySet<SecretField>(),screen.edited(name = "y").keptFields)
        assertNull(screen.edited().openedItemId)
        runCatching { (form.keptFields as? MutableSet<SecretField>)?.clear() }
        assertEquals(setOf(SecretField.NOTES), form.keptFields, "the set handed out is a copy")
    }

    @Test
    fun aFilledKeptBodyOrAKeptFieldOfAnotherKindFailsAndWritesNothing() {
        val v = open()
        val form = assertNotNull(v.c.keptNoteForm(v.diary))
        val rev = assertNotNull(form.openedRev)
        val filled = NoteInput("Diary two", "typed", false).keptAt(v.diary, rev, setOf(SecretField.NOTES))
        assertIs<ActionResult.Failed>(await { v.c.saveNote(v.diary, filled, null) })
        val odd = NoteInput("Diary two", "", false).keptAt(v.diary, rev, setOf(SecretField.PASSWORD))
        assertIs<ActionResult.Failed>(await { v.c.saveNote(v.diary, odd, null) })
        assertEquals("Diary", v.c.serverDoc(v.diary)?.name)
        assertEquals(body, v.storedBody(v.diary))
    }

    @Test
    fun aKeptFormSavedAsAnotherNoteOrAsANewOneFailsAndCopiesNothing() {
        val v = open()
        val form = assertNotNull(v.c.keptNoteForm(v.diary))
        assertIs<ActionResult.Failed>(await { v.c.saveNote(v.spare, form, null) })
        assertEquals("Spare", v.c.serverDoc(v.spare)?.name)
        assertEquals("note-s", v.storedBody(v.spare), "the other note keeps its own body")
        val before = v.c.state.items.size
        assertIs<ActionResult.Failed>(await { v.c.saveNote(null, form, null) })
        assertEquals(before, v.c.state.items.size, "nothing added")
    }

    @Test
    fun aBodyChangedSinceTheOpenIsRefusedAsChangedElsewhere() {
        val v = open()
        val form = assertNotNull(v.c.keptNoteForm(v.diary))
        assertEquals(ActionResult.Ok, await { v.c.saveNote(v.diary, NoteInput("Diary", "newer body", true), null) })
        assertEquals(ActionResult.Failed(changedElsewhere), await { v.c.saveNote(v.diary, form.edited(name = "Old view"), null) })
        assertEquals("newer body", v.storedBody(v.diary), "the newer body stands")
        assertEquals("Diary", v.c.serverDoc(v.diary)?.name)
    }

    @Test
    fun aBodyChangedByAnEditNotYetSentIsRefusedAsChangedElsewhere() {
        val v = open()
        val form = assertNotNull(v.c.keptNoteForm(v.diary))
        v.c.setOffline(true)
        assertEquals(ActionResult.Ok, await { v.c.saveNote(v.diary, NoteInput("Diary", "waiting body", true), null) })
        assertEquals(ActionResult.Failed(changedElsewhere), await { v.c.saveNote(v.diary, form.edited(name = "Old view"), null) })
        v.c.setOffline(false)
        assertEquals(ActionResult.Ok, await { v.c.refresh() })
        assertEquals("waiting body", v.storedBody(v.diary))
        assertEquals("Diary", v.c.serverDoc(v.diary)?.name, "the old view was never written")
    }

    @Test
    fun aMovedRevisionWithTheBodyAsOpenedSaves() {
        val v = open()
        val form = assertNotNull(v.c.keptNoteForm(v.diary))
        assertEquals(ActionResult.Ok, await { v.c.saveNote(v.diary, NoteInput("Renamed elsewhere", body, true), null) })
        assertEquals(ActionResult.Ok, await { v.c.saveNote(v.diary, form.edited(name = "Diary two"), null) })
        assertEquals("Diary two", v.c.serverDoc(v.diary)?.name)
        assertEquals(body, v.storedBody(v.diary))
    }
}
