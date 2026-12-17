package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The fake, recording in order the drafts of files an editor opens and closes, and the engine's lock. */
private class SheetDrafts(val fake: FakeAppApi) : AppApi by fake {
    val order = ArrayList<String>()
    private var handed: Content? = null

    override fun lock() {
        order += "lock"
        fake.lock()
    }

    inner class Content(val inner: VaultContent) : VaultContent by inner {
        override fun openAttachmentDraft(itemId: String?) {
            order += "open " + (itemId ?: "new")
            inner.openAttachmentDraft(itemId)
        }

        override fun closeAttachmentDraft() {
            order += "close"
            inner.closeAttachmentDraft()
        }
    }

    override val content: VaultContent?
        get() {
            val c = fake.content ?: return null
            val h = handed
            return if (h != null && h.inner === c) h else Content(c).also { handed = it }
        }
}

/**
 * An editor drawn in a sheet is the editor it always was: it opens the engine's draft of files as it opens, so that the
 * engine knows an editor stands; a lock reaches the engine while that draft is still open, closes the draft after it and
 * ends the sheet; and a lock that closes an editor holding unsaved work is told at the next unlock.
 */
class IphoneSheetEditorLockTest {
    /**
     * Attack: an editor in a sheet opened by another road than the draft of files, so that the engine never knows it
     * stands; the draft closed before the engine's lock, so that the lock finds no editor; the sheet left standing over the
     * lock screen.
     */
    @Test
    fun anEditorSheetOpensItsDraftAndALockReachesTheEngineBeforeTheDraftCloses() {
        for (key in listOf(SheetKeys.EDIT, SheetKeys.NEW)) {
            var drafts: SheetDrafts? = null
            val b = SheetBed { f -> SheetDrafts(f).also { drafts = it } }
            val d = assertNotNull(drafts)
            if (key == SheetKeys.EDIT) b.edit(b.login) else b.add("login")
            b.inSheet(key, "$key: the bed")
            val opened = if (key == SheetKeys.EDIT) "open ${b.login}" else "open new"
            assertEquals(listOf(opened), d.order, "$key: the editor's draft opened once as the sheet opened")
            d.order.clear()
            b.actions.lock()
            b.seen()
            assertEquals(listOf("lock", "close"), d.order, "$key: the engine locks with the draft open, then the draft closes")
            b.noSheet("$key: after the lock")
            b.crashes.none()
        }
    }

    /**
     * Attack: a lock that closes an editor sheet holding unsaved work goes unsaid at the next unlock (an item's editor as
     * the item's edit, a new item's as an item being added), is said twice, or the sheet stands again after the unlock.
     */
    @Test
    fun aLockThatClosesAnEditorSheetWithUnsavedWorkIsToldAtTheNextUnlock() {
        for ((key, told) in listOf(SheetKeys.EDIT to "EDIT", SheetKeys.NEW to "ADDING")) {
            val b = SheetBed()
            if (key == SheetKeys.EDIT) b.edit(b.login) else b.add("login")
            b.inSheet(key, "$key: the bed")
            editorHoldsUnsavedWork(assertNotNull(b.m.content.value, "$key: the bed: a content"))
            b.lock()
            b.noSheet("$key: the lock ended the sheet")
            b.unlock()
            val said = assertNotNull(b.m.content.value, "$key: the bed: opened again").state.lockCut.map { it.kind.name }
            assertEquals(listOf(told), said, "$key: told once at the next unlock")
            b.noSheet("$key: after the unlock")
            b.crashes.none()
        }
    }
}
