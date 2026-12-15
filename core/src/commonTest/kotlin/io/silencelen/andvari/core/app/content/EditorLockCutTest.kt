package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.LoginInput
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A lock that closes an editor holding work not saved yet says so once at
 * the next unlock, in the approved words. An existing item's editor is named by the item's name as core holds it
 * (EDIT), a new item's is not (ADDING, with a count for more than one). Nothing is said for an editor with
 * no such work, one whose Save was kept, or one closed first. Told from the record at rest alone (the app was ended while
 * locked), EDIT names no item, and only then. The lock here is the one the engine's lock road runs: the editor
 * noted ([FakeVaultContent.editorAtLock]), the content closed, the next unlock's content made.
 */
class EditorLockCutTest {
    private val secret = "pw-very-secret-9"
    private val user = "me@bank-user.example"
    private val notes = "branch on Main Street"

    private fun login(name: String) = LoginInput(name, user, secret, listOf("https://bank.example"), notes, "", false)

    private fun locked(c: FakeVaultContent): FakeVaultContent {
        c.editorAtLock()
        c.close()
        return c.reopened()
    }

    private fun bank(c: FakeVaultContent): String = c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", user, secret, "https://bank.example")

    private fun assertNothingSaid(c: FakeVaultContent, what: String) {
        assertNull(c.state.notice, "$what: ${c.state.notice}")
        assertEquals(emptyList(), c.state.lockCut.map { it.kind }, what)
    }

    // The approved words, byte for byte: the named edit, a new item, the edits told from rest (one, many), new items (many).
    private val edit = "andvari locked while you were editing “{0}”, so the changes you hadn't saved weren't kept."
    private val newItem = "andvari locked while you were adding an item, so it wasn't saved."
    private val newItems = "andvari locked while you were adding {0} items, so they weren't saved."
    private val editAtRestOne = "Before andvari was last closed, it locked while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val editAtRestMany = "Before andvari was last closed, it locked while you were editing {0} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."

    @Test
    fun theLinesAreVoicesWordsByteForByte() {
        assertEquals(edit, CopyKey.LOCK_CUT_EDIT.english)
        assertEquals(newItem, CopyKey.LOCK_CUT_NEW_ITEM.english)
        assertEquals(newItems, CopyKey.LOCK_CUT_NEW_ITEMS.english)
        assertEquals(editAtRestOne, CopyKey.LOCK_CUT_EDIT_AT_REST_ONE.english)
        assertEquals(editAtRestMany, CopyKey.LOCK_CUT_EDIT_AT_REST.english)
    }

    @Test
    fun anEditWithUnsavedWorkClosedByALockIsSaidOnceByTheItemsName() {
        val c = FakeVaultContent()
        val id = bank(c)
        c.openAttachmentDraft(id)
        c.editorUnsaved(true)
        val next = locked(c)
        assertEquals(ContentNoticeKind.LOCK, next.state.noticeKind)
        val cut = next.state.lockCut.single()
        assertEquals(LockCutKind.EDIT, cut.kind)
        assertEquals("Bank", cut.name)
        assertTrue(cut.named, "in this process the name is held, so the named line and never the nameless one")
        val line = edit.replace("{0}", "Bank")
        assertEquals(line, cut.line)
        assertEquals(line, next.state.notice)
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(locked(next), "said once: gone after it was shown")
    }

    @Test
    fun aNoticeNotShownBeforeTheNextLockIsSaidAgainStillNamed() {
        val c = FakeVaultContent()
        val id = bank(c)
        c.openAttachmentDraft(id)
        c.editorUnsaved(true)
        val second = locked(locked(c))
        val cut = second.state.lockCut.single()
        assertEquals(LockCutKind.EDIT, cut.kind)
        assertEquals(edit.replace("{0}", "Bank"), cut.line)
    }

    @Test
    fun aNewItemsEditorIsSaidWithoutAName() {
        val c = FakeVaultContent()
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        val next = locked(c)
        val cut = next.state.lockCut.single()
        assertEquals(LockCutKind.ADDING, cut.kind)
        assertEquals("", cut.name)
        assertEquals(newItem, cut.line)
        assertEquals(newItem, next.state.notice)
    }

    @Test
    fun twoNewItemsNotShownYetAreSaidTogetherWithTheirCount() {
        val c = FakeVaultContent()
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        val next = locked(c)
        next.openAttachmentDraft(null)
        next.editorUnsaved(true)
        val third = locked(next)
        val cut = third.state.lockCut.single()
        assertEquals(LockCutKind.ADDING, cut.kind)
        assertEquals(2, cut.total)
        assertEquals(newItems.replace("{0}", "2"), third.state.notice)
    }

    @Test
    fun anEditorWithNoUnsavedWorkSaysNothing() {
        // Opened and never marked: an untouched editor.
        FakeVaultContent().let { c ->
            c.openAttachmentDraft(bank(c))
            assertNothingSaid(locked(c), "untouched editor")
        }
        // An empty add form: never marked.
        FakeVaultContent().let { c ->
            c.openAttachmentDraft(null)
            assertNothingSaid(locked(c), "empty add form")
        }
        // Marked, then the work undone.
        FakeVaultContent().let { c ->
            c.openAttachmentDraft(bank(c))
            c.editorUnsaved(true)
            c.editorUnsaved(false)
            assertNothingSaid(locked(c), "unsaved false")
        }
        // Marked, then the editor closed by the person.
        FakeVaultContent().let { c ->
            c.openAttachmentDraft(null)
            c.editorUnsaved(true)
            c.closeAttachmentDraft()
            assertNothingSaid(locked(c), "editor closed first")
        }
        // Marked with no editor open: nothing, and an editor opened after starts unmarked.
        FakeVaultContent().let { c ->
            c.editorUnsaved(true)
            assertNothingSaid(locked(c), "no editor open")
            c.openAttachmentDraft(bank(c))
            assertNothingSaid(locked(c), "an editor opened after the mark")
        }
        // A new editor opened over a marked one starts unmarked.
        FakeVaultContent().let { c ->
            c.openAttachmentDraft(null)
            c.editorUnsaved(true)
            c.openAttachmentDraft(bank(c))
            assertNothingSaid(locked(c), "a new editor over a marked one")
        }
    }

    @Test
    fun aSaveThatWasKeptEndsTheMark() = runBlocking<Unit> {
        FakeVaultContent().let { c ->
            val id = bank(c)
            c.openAttachmentDraft(id)
            c.editorUnsaved(true)
            assertEquals(ActionResult.Ok, c.saveLogin(id, login("Bank"), null))
            assertNothingSaid(locked(c), "an edit's kept Save")
        }
        FakeVaultContent().let { c ->
            c.openAttachmentDraft(null)
            c.editorUnsaved(true)
            assertEquals(ActionResult.Ok, c.saveLogin(null, login("Mail"), null))
            assertNothingSaid(locked(c), "a new item's kept Save")
        }
        // Kept while offline (it waits in the queue): kept all the same.
        FakeVaultContent().let { c ->
            val id = bank(c)
            c.openAttachmentDraft(id)
            c.editorUnsaved(true)
            c.setOffline(true)
            assertEquals(ActionResult.Ok, c.saveLogin(id, login("Bank"), null))
            assertNothingSaid(locked(c), "a Save kept offline")
        }
    }

    @Test
    fun aSaveThatWasNotKeptLeavesTheWorkUnsaved() = runBlocking<Unit> {
        val c = FakeVaultContent()
        val id = bank(c)
        c.openAttachmentDraft(id)
        c.editorUnsaved(true)
        assertEquals(ActionResult.Failed(ContentCopy.NAME_REQUIRED), c.saveLogin(id, login(""), null))
        assertEquals(LockCutKind.EDIT, locked(c).state.lockCut.single().kind)
    }

    @Test
    fun aSavePressedAsTheLockCameIsToldAloneWithoutTheEditor() = runBlocking<Unit> {
        FakeVaultContent().let { c ->
            val id = bank(c)
            c.openAttachmentDraft(id)
            c.editorUnsaved(true)
            c.editorAtLock()
            c.close()
            assertEquals(ActionResult.NotDone(null), c.saveLogin(id, login("Bank"), null))
            assertEquals(listOf(LockCutKind.SAVE), c.reopened().state.lockCut.map { it.kind }, "an edit's Save")
        }
        FakeVaultContent().let { c ->
            c.openAttachmentDraft(null)
            c.editorUnsaved(true)
            c.editorAtLock()
            c.close()
            assertEquals(ActionResult.NotDone(null), c.saveLogin(null, login("Mail"), null))
            assertEquals(listOf(LockCutKind.SAVE), c.reopened().state.lockCut.map { it.kind }, "a new item's Save")
        }
        // A Save with no name notes no save: the editor's own line stays, so the person is still told.
        FakeVaultContent().let { c ->
            c.openAttachmentDraft(null)
            c.editorUnsaved(true)
            c.editorAtLock()
            c.close()
            assertEquals(ActionResult.NotDone(null), c.saveLogin(null, login(""), null))
            assertEquals(listOf(LockCutKind.ADDING), c.reopened().state.lockCut.map { it.kind }, "a nameless Save")
        }
    }

    @Test
    fun aSignOutTakesTheEditorsEntriesAndLeavesTheOtherKinds() {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        h.save("Mail", "item-1")
        h.cut(LockCutKind.ITEM_DELETE, "Old")
        h.editor(LockCutKind.EDIT, "Bank")
        h.editor(LockCutKind.ADDING, "")
        h.dropEditors()
        assertEquals(listOf(Triple(LockCutKind.ITEM_DELETE, 0, 0)), assertNotNull(UnsavedAtLock.decode(store.bytes!!)).cuts)
        assertEquals(listOf(LockCutKind.SAVE, LockCutKind.ITEM_DELETE), assertNotNull(h.taken()).cuts.map { it.kind })
    }

    @Test
    fun theRecordInMemoryHoldsNoValueNoPasswordAndNoFile() = runBlocking<Unit> {
        val c = FakeVaultContent()
        val id = bank(c)
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("scan-of-passport.pdf", "file-bytes-xyz".encodeToByteArray()))
        c.editorUnsaved(true)
        val next = locked(c)
        val cut = next.state.lockCut.single()
        assertEquals("Bank", cut.name)
        assertEquals("", cut.target)
        val said = listOf(cut.name, cut.target, cut.line, next.state.notice.orEmpty()).joinToString("|")
        for (gone in listOf(secret, user, notes, "bank.example", "scan-of-passport", "file-bytes-xyz", id)) assertFalse(said.contains(gone), "\"$gone\" in $said")
    }

    @Test
    fun atRestAnEditIsKeptAsAKindAndACount_andToldWithoutANameOnlyAfterARestart() {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        h.cut(LockCutKind.EDIT, "Bank", total = 1)
        val text = assertNotNull(store.bytes).decodeToString()
        assertFalse(text.contains("Bank"), text)
        assertTrue(text.replace(Regex("\"[^\"]*\""), "").all { it in "{}[],:0123456789" }, text)
        assertEquals(listOf(Triple(LockCutKind.EDIT, 0, 1)), assertNotNull(UnsavedAtLock.decode(store.bytes!!)).cuts)
        // The same process holds the name: the named line, also when the notice is given back unseen.
        val t = assertNotNull(h.taken())
        assertEquals(edit.replace("{0}", "Bank"), t.text)
        h.giveBack(t)
        assertEquals(edit.replace("{0}", "Bank"), assertNotNull(h.taken()).text)
        // A new process over the same record: the name is gone, so the nameless line.
        val restarted = assertNotNull(UnsavedAtLock(store).taken())
        val cut = restarted.cuts.single()
        assertEquals(LockCutKind.EDIT, cut.kind)
        assertFalse(cut.named)
        assertEquals("", cut.name)
        assertEquals(editAtRestOne, restarted.text)
    }

    @Test
    fun atRestManyEditsAreOneLineWithTheirCount_andNewItemsReadAsInMemory() {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        h.cut(LockCutKind.EDIT, "Bank", total = 1)
        h.cut(LockCutKind.EDIT, "Mail", total = 1)
        h.cut(LockCutKind.ADDING, "", total = 1)
        val t = assertNotNull(UnsavedAtLock(store).taken())
        assertEquals(listOf(LockCutKind.EDIT, LockCutKind.ADDING), t.cuts.map { it.kind })
        assertEquals(editAtRestMany.replace("{0}", "2") + " " + newItem, t.text)
        assertFalse(t.text.contains("Bank") || t.text.contains("Mail"), t.text)

        val two = InMemoryFillSnapshots()
        UnsavedAtLock(two).let {
            it.cut(LockCutKind.ADDING, "", total = 1)
            it.cut(LockCutKind.ADDING, "", total = 1)
        }
        assertEquals(newItems.replace("{0}", "2"), assertNotNull(UnsavedAtLock(two).taken()).text)
    }
}
