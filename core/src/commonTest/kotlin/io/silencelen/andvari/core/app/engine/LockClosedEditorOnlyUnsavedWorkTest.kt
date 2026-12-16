package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.engine.EditorLockRig.alicesPhone
import io.silencelen.andvari.core.app.engine.EditorLockRig.atRest
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.EditorLockRig.contains
import io.silencelen.andvari.core.app.engine.EditorLockRig.forms
import io.silencelen.andvari.core.app.engine.EditorLockRig.login
import io.silencelen.andvari.core.app.engine.EditorLockRig.saved
import io.silencelen.andvari.core.app.engine.EditorLockRig.unlock
import io.silencelen.andvari.core.app.engine.EditorLockSeam.EDIT
import io.silencelen.andvari.core.app.engine.EditorLockSeam.NEW_ITEM
import io.silencelen.andvari.core.app.engine.EditorLockSeam.closeEditor
import io.silencelen.andvari.core.app.engine.EditorLockSeam.editorUnsaved
import io.silencelen.andvari.core.app.engine.EditorLockSeam.lock
import io.silencelen.andvari.core.app.engine.EditorLockSeam.openEditor
import io.silencelen.andvari.core.app.engine.EditorLockSeam.said
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The line is raised only where the editor held work not saved when the lock came: never for an editor opened and left
 * as it was (or turned back to it), never for a new item with nothing typed or picked, never for an editor the person
 * closed, and never where a pressed Save finished or was said as a save by itself (a Save pressed as the lock came is
 * told as that save alone, once).
 */
class LockClosedEditorOnlyUnsavedWorkTest {
    private fun aboutEditors(w: EditorLockRig.World): List<String> = said(w.content).filter { it.kind == EDIT || it.kind == NEW_ITEM }.map { it.toString() }

    @Test
    fun anEditorOpenedAndLeftAsItWas_isNeverSaid() = bounded {
        val shapes: List<Pair<String, (io.silencelen.andvari.core.app.content.VaultContent) -> Unit>> = listOf(
            "opened only" to { _ -> },
            "told it holds nothing" to { c -> editorUnsaved(c, false) },
            "changed, then turned back" to { c -> editorUnsaved(c, true); editorUnsaved(c, false) },
        )
        for ((shape, act) in shapes) {
            val w = alicesPhone()
            val id = saved(w, "Acme Bank", "old-Pw-1")
            val c = w.content
            openEditor(c, id)
            act(c)
            lock(w.app)
            unlock(w)
            assertEquals(emptyList(), aboutEditors(w), "$shape: nothing said")
        }
    }

    @Test
    fun aNewItemWithNothingTypedOrPicked_isNeverSaid() = bounded {
        val shapes: List<Pair<String, (io.silencelen.andvari.core.app.content.VaultContent) -> Unit>> = listOf(
            "opened only" to { _ -> },
            "told it holds nothing" to { c -> editorUnsaved(c, false) },
            "typed, then emptied again" to { c -> editorUnsaved(c, true); editorUnsaved(c, false) },
        )
        for ((shape, act) in shapes) {
            val w = alicesPhone()
            val c = w.content
            openEditor(c, null)
            act(c)
            lock(w.app)
            unlock(w)
            assertEquals(emptyList(), aboutEditors(w), "$shape: nothing said")
        }
    }

    @Test
    fun anEditorThePersonClosed_isNeverSaid() = bounded {
        val w = alicesPhone()
        val id = saved(w, "Acme Bank", "old-Pw-1")
        val c = w.content
        openEditor(c, id)
        editorUnsaved(c, true)
        closeEditor(c)
        lock(w.app)
        unlock(w)
        assertEquals(emptyList(), aboutEditors(w), "the person closed it: nothing said")
    }

    /** The app is not asked to say "nothing unsaved" after its Save: a Save that is kept ends the editor's unsaved work in core. */
    @Test
    fun aPressedSaveThatFinished_isNeverSaid() = bounded {
        val w = alicesPhone()
        val id = saved(w, "Acme Bank", "old-Pw-1")
        val c = w.content
        openEditor(c, id)
        editorUnsaved(c, true)
        assertEquals(ActionResult.Ok, c.saveLogin(id, login("Acme Bank", "new-Pw-2"), null), "the Save")
        lock(w.app)
        unlock(w)
        w.app.showForSetup(id, SecretField.PASSWORD, EditorLockRig.STRONG)
        assertEquals("new-Pw-2", w.content.revealSecret(id, SecretField.PASSWORD), "the bed: the Save landed")
        assertEquals(emptyList(), aboutEditors(w), "the Save finished: nothing said of the editor")
    }

    /** The path a Save already has: pressed as the lock came, it is told as a save that was not kept, by itself, once. */
    @Test
    fun aSavePressedAsTheLockCame_isToldAsThatSaveAlone() = bounded {
        val w = alicesPhone()
        val id = saved(w, "Acme Bank", "old-Pw-1")
        val c = w.content
        openEditor(c, id)
        editorUnsaved(c, true)
        lock(w.app)
        assertEquals(ActionResult.NotDone(null), c.saveLogin(id, login("Acme Bank", "typed-Pw-9"), null), "the Save reaches a content the lock closed")
        unlock(w)
        assertEquals(listOf("${LockCutKind.SAVE.name}<Acme Bank>"), said(w.content).map { it.toString() }, "the save alone, not the editor as well")
        for ((name, bytes) in atRest(w)) {
            for (f in forms("typed-Pw-9")) assertFalse(contains(bytes, f), "the typed password lies at rest in $name")
        }
    }

    @Test
    fun aSavePressedAsTheLockCameOnANewItem_isToldAsThatSaveAlone() = bounded {
        val w = alicesPhone()
        val c = w.content
        openEditor(c, null)
        editorUnsaved(c, true)
        lock(w.app)
        assertEquals(ActionResult.NotDone(null), c.saveLogin(null, login("Typed Shop", "typed-Pw-8"), null), "the Save reaches a content the lock closed")
        unlock(w)
        val told = said(w.content).map { it.kind }
        assertEquals(listOf(LockCutKind.SAVE.name), told, "the save alone, not the new item as well")
    }
}
