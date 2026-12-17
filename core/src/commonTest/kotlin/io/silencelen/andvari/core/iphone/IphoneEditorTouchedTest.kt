package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What Swift hands the shared code at every change of an input's typed text: the change alone, never the text. */
private fun typedInto(row: IphoneRow.Input) = row.changed()

/** The fake, counting what the editor tells its content of work not saved yet. */
private class Touches(val fake: FakeAppApi) : AppApi by fake {
    val told = ArrayList<Boolean>()
    private var handed: Content? = null

    inner class Content(val inner: VaultContent) : VaultContent by inner {
        override fun editorUnsaved(unsaved: Boolean) {
            told += unsaved
            inner.editorUnsaved(unsaved)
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
 * An editor on the iPhone tells its content that it holds work not saved yet at the first change of any of its inputs,
 * as the other apps' editors do, so that a lock that closes it is said at the next unlock in the shared code's words;
 * an editor with nothing changed, or one saved, cancelled or closed after its change, leaves nothing to say.
 */
class IphoneEditorTouchedTest {
    /** The input [name] of the editor [root] on show. */
    private fun input(b: SheetBed, root: String, name: String): IphoneRow.Input = assertIs(b.row("$root.$name"), "$root.$name")

    /** The editor of [key] opened: an existing login's or a new login's; its root. */
    private fun open(b: SheetBed, key: String): String = if (key == SheetKeys.EDIT) b.edit(b.login) else b.add("login")

    /** After a lock and an unlock: what the content says the lock cut short, and the lines the list on show draws. */
    private fun afterALock(b: SheetBed): Pair<List<LockCutKind>, List<String>> {
        b.lock()
        b.unlock()
        val state = assertNotNull(b.m.content.value, "the bed: opened again").state
        val lines = b.rows().filterIsInstance<IphoneRow.Line>().map { it.text.shown() }
        return state.lockCut.map { it.kind } to lines
    }

    /** Attack: an editor opened and left untouched is said after a lock as if it held work. */
    @Test
    fun nothingChangedLeavesNothingToSay() {
        for (key in listOf(SheetKeys.EDIT, SheetKeys.NEW)) {
            val b = SheetBed()
            open(b, key)
            val (cut, _) = afterALock(b)
            assertEquals(emptyList(), cut, "$key: nothing changed, nothing said")
            b.crashes.none()
        }
    }

    /** Attack: a change in an editor that a lock closes goes unsaid at the next unlock, or is said in other words. */
    @Test
    fun oneChangeIsSaidAfterALockInTheSharedCodesWords() {
        for ((key, told) in listOf(SheetKeys.EDIT to LockCutKind.EDIT, SheetKeys.NEW to LockCutKind.ADDING)) {
            val b = SheetBed()
            val root = open(b, key)
            typedInto(input(b, root, "password"))
            b.seen()
            val (cut, lines) = afterALock(b)
            assertEquals(listOf(told), cut, "$key: the editor's work is said once")
            val said = assertNotNull(b.m.content.value).state.lockCut.single().line
            assertTrue(said in lines, "$key: the list draws the shared code's line [$said]; it draws $lines")
            b.crashes.none()
        }
    }

    /** Attack: a change saved, cancelled or closed with its editor is still said after a lock. */
    @Test
    fun aChangeSavedCancelledOrClosedLeavesNothingToSay() {
        val ends = listOf<Triple<String, String, (SheetBed, String) -> Unit>>(
            Triple(SheetKeys.EDIT, "saved", { b, root -> b.save(root, "Bank") }),
            Triple(SheetKeys.EDIT, "cancelled", { b, root -> b.leave(root) }),
            Triple(SheetKeys.EDIT, "closed", { b, _ -> b.actions.closeItem(); b.seen() }),
            Triple(SheetKeys.NEW, "saved", { b, root -> b.save(root, "Added") }),
            Triple(SheetKeys.NEW, "cancelled", { b, root -> b.leave(root) }),
        )
        for ((key, how, end) in ends) {
            val b = SheetBed()
            val root = open(b, key)
            typedInto(input(b, root, "name"))
            b.seen()
            end(b, root)
            if (key == SheetKeys.EDIT) {
                assertEquals(null, b.m.itemOnShow.value?.editor, "$key $how: the editor went")
            } else {
                assertEquals(null, b.m.addingItem, "$key $how: the editor went")
            }
            val (cut, _) = afterALock(b)
            assertEquals(emptyList(), cut, "$key $how: nothing said")
            b.crashes.none()
        }
    }

    /**
     * Attack: the content told of unsaved work never, or at every change rather than the first; or told by a row kept
     * from an earlier editor, so that a new editor counts as changed before anything in it changed.
     */
    @Test
    fun theFirstChangeAtTheIphoneRoadTellsTheContentOnce() {
        for (key in listOf(SheetKeys.EDIT, SheetKeys.NEW)) {
            var touches: Touches? = null
            val b = SheetBed { f -> Touches(f).also { touches = it } }
            val t = assertNotNull(touches)
            val root = open(b, key)
            val kept = input(b, root, "name")
            assertEquals(emptyList(), t.told.filter { it }, "$key: nothing told before a change")
            typedInto(kept)
            assertEquals(listOf(true), t.told.filter { it }, "$key: the first change tells it once")
            typedInto(input(b, root, "password"))
            typedInto(input(b, root, "notes"))
            typedInto(kept)
            assertEquals(listOf(true), t.told.filter { it }, "$key: later changes tell nothing more")
            b.leave(root)
            val again = open(b, key)
            typedInto(kept)
            assertEquals(listOf(true), t.told.filter { it }, "$key: a row of the earlier editor tells the new one nothing")
            typedInto(input(b, again, "username"))
            assertEquals(listOf(true, true), t.told.filter { it }, "$key: the new editor's own first change tells it")
            b.crashes.none()
        }
    }
}
