package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.engine.EditorLockRig.ALICE
import io.silencelen.andvari.core.app.engine.EditorLockRig.BOB
import io.silencelen.andvari.core.app.engine.EditorLockRig.alicesPhone
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.EditorLockRig.forgetTheServer
import io.silencelen.andvari.core.app.engine.EditorLockRig.process
import io.silencelen.andvari.core.app.engine.EditorLockRig.record
import io.silencelen.andvari.core.app.engine.EditorLockRig.saved
import io.silencelen.andvari.core.app.engine.EditorLockRig.signIn
import io.silencelen.andvari.core.app.engine.EditorLockRig.signOut
import io.silencelen.andvari.core.app.engine.EditorLockRig.signUp
import io.silencelen.andvari.core.app.engine.EditorLockRig.unlock
import io.silencelen.andvari.core.app.engine.EditorLockSeam.EDIT
import io.silencelen.andvari.core.app.engine.EditorLockSeam.NEW_ITEM
import io.silencelen.andvari.core.app.engine.EditorLockSeam.closedByThePerson
import io.silencelen.andvari.core.app.engine.EditorLockSeam.editorUnsaved
import io.silencelen.andvari.core.app.engine.EditorLockSeam.kindsAtRest
import io.silencelen.andvari.core.app.engine.EditorLockSeam.lock
import io.silencelen.andvari.core.app.engine.EditorLockSeam.openEditor
import io.silencelen.andvari.core.app.engine.EditorLockSeam.said
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Only a lock records an editor it closed. A sign-out, a sign-in to another account after it, or the person closing the
 * app ends the session by the person's own act: nothing is recorded, and nothing is said. A record a lock made never
 * outlives the account's sign-out or "Forget this server", and another account never hears it.
 */
class LockClosedEditorEndsTest {
    private fun aboutEditors(w: EditorLockRig.World): List<String> = said(w.content).filter { it.kind == EDIT || it.kind == NEW_ITEM }.map { it.toString() }

    private fun editorKindsAtRest(w: EditorLockRig.World, userId: String): List<String> =
        record(w, userId)?.let { kindsAtRest(it) }.orEmpty().filter { it == EDIT || it == NEW_ITEM }

    /** Alice's phone with an item, its editor open with work not saved; and Bob's account, made on his own computer. */
    private suspend fun editing(server: EditorLockRig.Server = EditorLockRig.Server()): EditorLockRig.World {
        signUp(process(server, EditorLockRig.Device(AppPlatform.WINDOWS)).app, BOB)
        val w = alicesPhone(server)
        val id = saved(w, "Acme Bank", "old-Pw-1")
        val c = w.content
        openEditor(c, id)
        editorUnsaved(c, true)
        return w
    }

    /** The lock's record, as the tests below start from it. */
    private fun recorded(w: EditorLockRig.World, userId: String) {
        val kinds = kindsAtRest(assertNotNull(record(w, userId), "a record lies at rest after the lock"))
        assertTrue(kinds != null && EDIT in kinds, "the record at rest holds the editor's kind: $kinds")
    }

    @Test
    fun aSignOutWithTheEditorOpen_recordsNothing_forTheNextAccountOrForTheSameOne() = bounded {
        val w = editing()
        val alice = w.userId
        signOut(w)
        assertEquals(emptyList(), editorKindsAtRest(w, alice), "nothing recorded by the sign-out")
        signIn(w, BOB)
        assertEquals(emptyList(), aboutEditors(w), "the next account hears nothing")
        signOut(w)
        signIn(w, ALICE)
        assertEquals(emptyList(), aboutEditors(w), "the same account hears nothing: it signed out itself")
    }

    @Test
    fun aLockThenASignOut_takesTheRecord() = bounded {
        val w = editing()
        val alice = w.userId
        lock(w.app)
        recorded(w, alice)
        signOut(w)
        assertEquals(emptyList(), editorKindsAtRest(w, alice), "the sign-out took the editor's record")
        signIn(w, ALICE)
        assertEquals(emptyList(), aboutEditors(w), "signed in again: nothing said")
    }

    @Test
    fun aLockThenForgetThisServer_takesTheRecord() = bounded {
        val w = editing()
        val alice = w.userId
        lock(w.app)
        recorded(w, alice)
        signOut(w)
        forgetTheServer(w)
        assertEquals(emptyList(), editorKindsAtRest(w, alice), "forgetting the server took the editor's record")
        signIn(w, ALICE)
        assertEquals(emptyList(), aboutEditors(w), "signed in again: nothing said")
    }

    @Test
    fun anotherAccountSigningInNext_neverHearsIt() = bounded {
        val w = editing()
        val alice = w.userId
        lock(w.app)
        recorded(w, alice)
        signOut(w)
        signIn(w, BOB)
        assertEquals(emptyList(), aboutEditors(w), "Bob hears nothing of Alice's editor")
        lock(w.app)
        unlock(w)
        assertEquals(emptyList(), aboutEditors(w), "nor at his next unlock")
    }

    @Test
    fun theAppClosedByThePerson_recordsNothing() = bounded {
        val server = EditorLockRig.Server()
        val w = editing(server)
        val alice = w.userId
        closedByThePerson(w.app)
        assertEquals(emptyList(), editorKindsAtRest(w, alice), "nothing recorded by the person's own close")
        val next = process(server, w.device)
        unlock(next)
        assertEquals(emptyList(), aboutEditors(next), "the next start says nothing")
    }
}
