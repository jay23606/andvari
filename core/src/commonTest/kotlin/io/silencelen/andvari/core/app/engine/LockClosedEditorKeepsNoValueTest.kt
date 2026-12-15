package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.engine.EditorLockRig.alicesPhone
import io.silencelen.andvari.core.app.engine.EditorLockRig.atRest
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.EditorLockRig.contains
import io.silencelen.andvari.core.app.engine.EditorLockRig.forms
import io.silencelen.andvari.core.app.engine.EditorLockRig.record
import io.silencelen.andvari.core.app.engine.EditorLockRig.saved
import io.silencelen.andvari.core.app.engine.EditorLockRig.unlock
import io.silencelen.andvari.core.app.engine.EditorLockSeam.EDIT
import io.silencelen.andvari.core.app.engine.EditorLockSeam.NEW_ITEM
import io.silencelen.andvari.core.app.engine.EditorLockSeam.editorUnsaved
import io.silencelen.andvari.core.app.engine.EditorLockSeam.kindsAtRest
import io.silencelen.andvari.core.app.engine.EditorLockSeam.lock
import io.silencelen.andvari.core.app.engine.EditorLockSeam.openEditor
import io.silencelen.andvari.core.app.engine.EditorLockSeam.said
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What a lock that closed an editor leaves at rest is its kind and a count: never a value the editor held (a generated
 * password, typed text), never the item's name and never its id. The line at the next unlock names the item as the
 * vault holds it, never by a name typed into the editor.
 */
class LockClosedEditorKeepsNoValueTest {
    private fun noneAtRest(w: EditorLockRig.World, what: String, text: String) {
        for ((name, bytes) in atRest(w)) {
            for (f in forms(text)) assertFalse(contains(bytes, f), "$what lies at rest in $name")
        }
    }

    @Test
    fun anEditCutByALock_leavesItsKindAtRest_andNoValueNameOrId() = bounded {
        val w = alicesPhone()
        val uid = w.userId
        val id = saved(w, "Acme Bank", "old-Pw-1")
        val c = w.content
        openEditor(c, id)
        // The person presses Generate in the editor and types a new name and a note; none of it is saved.
        val generated = c.generatePassword(GeneratorSettings.standard)
        assertTrue(generated.length >= 16, "the bed: a password was made")
        editorUnsaved(c, true)
        lock(w.app)

        val rest = assertNotNull(record(w, uid), "a record lies at rest after the lock")
        val kinds = kindsAtRest(rest)
        assertTrue(kinds != null && EDIT in kinds, "the record at rest holds the editor's kind: $kinds")
        for ((what, text) in listOf("the item's name" to "Acme Bank", "the item's id" to id, "the item's id without dashes" to id.replace("-", ""))) {
            for (f in forms(text)) assertFalse(contains(rest, f), "$what lies in the record at rest: ${rest.decodeToString()}")
        }
        noneAtRest(w, "the generated password", generated)
        noneAtRest(w, "the typed name", "Typed Name 7")
        noneAtRest(w, "the typed note", "typed note words 7")
        noneAtRest(w, "the old password", "old-Pw-1")

        unlock(w)
        assertEquals(listOf(EDIT to "Acme Bank"), said(w.content).map { it.kind to it.name }, "named as the vault holds it")
    }

    @Test
    fun aNewItemCutByALock_leavesItsKindAtRest_andNothingTyped() = bounded {
        val w = alicesPhone()
        val uid = w.userId
        val c = w.content
        openEditor(c, null)
        val generated = c.generatePassword(GeneratorSettings.standard)
        editorUnsaved(c, true)
        lock(w.app)
        val rest = assertNotNull(record(w, uid), "a record lies at rest after the lock")
        val kinds = kindsAtRest(rest)
        assertTrue(kinds != null && NEW_ITEM in kinds, "the record at rest holds the new item's kind: $kinds")
        noneAtRest(w, "the generated password", generated)
        noneAtRest(w, "the typed name", "Typed Shop 7")
        unlock(w)
        assertEquals(listOf(NEW_ITEM to ""), said(w.content).map { it.kind to it.name }, "no name")
    }
}
