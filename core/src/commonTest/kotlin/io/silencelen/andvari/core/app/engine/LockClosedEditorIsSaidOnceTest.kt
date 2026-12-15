package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.engine.EditorLockRig.alicesPhone
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.EditorLockRig.process
import io.silencelen.andvari.core.app.engine.EditorLockRig.record
import io.silencelen.andvari.core.app.engine.EditorLockRig.saved
import io.silencelen.andvari.core.app.engine.EditorLockRig.unlock
import io.silencelen.andvari.core.app.engine.EditorLockSeam.EDIT
import io.silencelen.andvari.core.app.engine.EditorLockSeam.NEW_ITEM
import io.silencelen.andvari.core.app.engine.EditorLockSeam.editorUnsaved
import io.silencelen.andvari.core.app.engine.EditorLockSeam.lock
import io.silencelen.andvari.core.app.engine.EditorLockSeam.openEditor
import io.silencelen.andvari.core.app.engine.EditorLockSeam.reportShown
import io.silencelen.andvari.core.app.engine.EditorLockSeam.said
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A lock that closes an editor holding work not saved yet is said at the next unlock of the same account: that a lock
 * closed the editor of that item (named as the vault holds it), or of a new item (with no name), before it was saved.
 * It is said once: once the app reports the notice shown, no later unlock says it again. An app the system ended while
 * locked still says it at its next start, from the record at rest, by its kind alone.
 */
class LockClosedEditorIsSaidOnceTest {
    private fun told(w: EditorLockRig.World): List<Pair<String, String>> = said(w.content).map { it.kind to it.name }

    private fun aboutEditors(w: EditorLockRig.World): List<Pair<String, String>> = told(w).filter { it.first == EDIT || it.first == NEW_ITEM }

    @Test
    fun anEditOfAnItemThatALockClosed_isSaidAtTheNextUnlock_namingTheItem_once() = bounded {
        val w = alicesPhone()
        val id = saved(w, "Acme Bank", "old-Pw-1")
        val c = w.content
        openEditor(c, id)
        editorUnsaved(c, true)
        lock(w.app)
        unlock(w)
        assertEquals(ContentNoticeKind.LOCK, w.content.state.noticeKind, "the unlock says what the lock cut short: ${told(w)}")
        assertEquals(listOf(EDIT to "Acme Bank"), told(w), "the editor of that item, by the name the vault holds")
        reportShown(w.content)
        lock(w.app)
        unlock(w)
        assertEquals(emptyList(), aboutEditors(w), "said once: the next unlock says nothing of it")
        lock(w.app)
        unlock(w)
        assertEquals(emptyList(), aboutEditors(w), "nor the one after")
    }

    @Test
    fun aNewItemThatALockClosed_isSaidAtTheNextUnlock_withNoName_once() = bounded {
        val w = alicesPhone()
        val c = w.content
        openEditor(c, null)
        editorUnsaved(c, true)
        lock(w.app)
        unlock(w)
        assertEquals(ContentNoticeKind.LOCK, w.content.state.noticeKind, "the unlock says what the lock cut short: ${told(w)}")
        assertEquals(listOf(NEW_ITEM to ""), told(w), "a new item, with no name")
        reportShown(w.content)
        lock(w.app)
        unlock(w)
        assertEquals(emptyList(), aboutEditors(w), "said once")
    }

    /** The phone case: the system ends the app while it is locked in the background, and the person starts it again. */
    @Test
    fun anAppEndedWhileLocked_saysItAtItsNextStart_byItsKindAlone_once() = bounded {
        val server = EditorLockRig.Server()
        val w = alicesPhone(server)
        val uid = w.userId
        val id = saved(w, "Acme Bank", "old-Pw-1")
        val c = w.content
        openEditor(c, id)
        editorUnsaved(c, true)
        lock(w.app)
        val kinds = EditorLockSeam.kindsAtRest(assertNotNull(record(w, uid), "a record lies at rest after the lock"))
        assertTrue(kinds != null && EDIT in kinds, "the record at rest holds the editor's kind: $kinds")
        // The system ends the app; the person starts it again on the same phone.
        val next = process(server, w.device)
        unlock(next)
        assertEquals(listOf(EDIT to ""), told(next), "said from the record at rest, by its kind alone")
        reportShown(next.content)
        lock(next.app)
        unlock(next)
        assertEquals(emptyList(), aboutEditors(next), "said once")
        val third = process(server, w.device)
        unlock(third)
        assertEquals(emptyList(), aboutEditors(third), "and no later start says it again")
    }
}
