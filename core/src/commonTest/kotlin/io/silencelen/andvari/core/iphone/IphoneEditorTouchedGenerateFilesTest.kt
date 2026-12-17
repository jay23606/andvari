package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AttachmentDraftView
import io.silencelen.andvari.core.app.AttachmentView
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The fake, counting what the editor tells its content of work not saved yet. Its generator answers [made] where one is
 * set; an add answers [answer] without the engine's own work; its draft lists [standIn] beside the engine's own files
 * while one is set, and a remove of it takes it off.
 */
private class Marks(val fake: FakeAppApi) : AppApi by fake {
    val told = ArrayList<Boolean>()
    var made: String? = null
    var answer: ActionResult = ActionResult.Ok
    var standIn: AttachmentView? = null
    private var handed: Content? = null

    inner class Content(val inner: VaultContent) : VaultContent by inner {
        override fun editorUnsaved(unsaved: Boolean) {
            told += unsaved
            inner.editorUnsaved(unsaved)
        }

        override fun generatePassword(settings: GeneratorSettings): String = made ?: inner.generatePassword(settings)

        override suspend fun addAttachment(name: String, bytes: ByteArray): ActionResult {
            bytes.fill(0)
            return answer
        }

        override fun removeAttachment(attachmentId: String) {
            if (standIn?.id == attachmentId) standIn = null else inner.removeAttachment(attachmentId)
        }

        override val state: ContentState
            get() = inner.state.let { s ->
                val extra = standIn
                val draft = s.attachmentDraft?.let { d ->
                    if (extra == null) d else AttachmentDraftView(d.kept, d.added + extra, d.totalBytes + extra.size, d.limits)
                }
                ContentState(
                    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
                    sync = s.sync, queued = s.queued,
                    serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy,
                    error = s.error, notice = s.notice, trash = s.trash, history = s.history,
                    attachmentDraft = draft,
                    upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                    health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                    space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                    removingLine = s.removingLine,
                )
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
 * Beside a typed change, an editor on the iPhone holds work not saved yet once its Generate press made a password or a
 * file was added to or taken off its draft, as the other apps' editors count changed files: the content is told so
 * once, and a lock that closes the editor is said at the next unlock. A press that made nothing, an add the engine did
 * not take, or a remove of a file the draft does not list, tells nothing.
 */
class IphoneEditorTouchedGenerateFilesTest {
    /** The bed over [Marks], for the editor [key]: an existing login's or a new login's. */
    private class Bed(val key: String) {
        private var wrapped: Marks? = null
        val b = SheetBed { f -> Marks(f).also { wrapped = it } }
        val t: Marks = assertNotNull(wrapped, "the bed: the fake is wrapped")
        val kind = if (key == SheetKeys.EDIT) LockCutKind.EDIT else LockCutKind.ADDING

        /** The editor opened: its root. */
        fun open(): String = if (key == SheetKeys.EDIT) b.edit(b.login) else b.add("login")

        /** The number of the editor that stands. */
        fun number(): Long = assertNotNull(
            if (key == SheetKeys.EDIT) b.m.itemOnShow.value?.editor?.number else b.m.addingItem?.number,
            "the bed: the editor stands",
        )

        /** What the content was told of work not saved yet, the trues alone. */
        fun marked(): List<Boolean> = t.told.filter { it }

        /** The Generate press of the editor [root], the password field's text handed as [typed]. */
        fun generate(root: String, typed: String) {
            b.press("$root.generate").tap.press(mapOf("$root.password" to typed))
            b.seen()
        }

        /** The model's own call for the Generate press of the editor that stands, with an empty field: its answer. */
        fun call(): Boolean {
            val n = number()
            return if (key == SheetKeys.EDIT) {
                val page = assertNotNull(b.m.itemOnShow.value, "the bed: the page")
                b.actions.generateInItemEditor(page.itemId, page.opening, n, "")
            } else {
                b.actions.generateInAddingItem(assertNotNull(b.m.addingItem, "the bed: the new item").opening, n, "")
            }
        }

        /** A file chosen through the Add press of the editor that stands. */
        fun addFile() {
            b.press("vault.editor.${number()}.files.add").tap.fileChosen(ADDED, byteArrayOf(7, 8, 9))
            b.seen()
        }

        /** The Remove press of the file [id] in the editor that stands. */
        fun removeFile(id: String) = b.tap("vault.editor.${number()}.file.$id.remove")

        /** After a lock and an unlock: the editor's work is said once, in the shared code's line the list draws. */
        fun saidAfterALock(what: String) {
            b.lock()
            b.unlock()
            val state = assertNotNull(b.m.content.value, "the bed: opened again").state
            assertEquals(listOf(kind), state.lockCut.map { it.kind }, "$what: the editor's work is said once")
            val said = state.lockCut.single().line
            val lines = b.rows().filterIsInstance<IphoneRow.Line>().map { it.text.shown() }
            assertTrue(said in lines, "$what: the list draws the shared code's line [$said]; it draws $lines")
            b.crashes.none()
        }
    }

    private companion object {
        val KEYS = listOf(SheetKeys.EDIT, SheetKeys.NEW)
        const val TYPED = "g16-typed"
        const val ADDED = "g16-added.txt"
        const val SEEDED = "g16-seeded.txt"
    }

    /** Attack: a password the Generate press made, with nothing typed, goes unsaid after a lock, or is told more than once. */
    @Test
    fun aGeneratedPasswordIsSaidAfterALock() {
        for (key in KEYS) {
            for (asked in listOf(false, true)) {
                val x = Bed(key)
                val root = x.open()
                val what = "$key, asked first: $asked"
                if (asked) {
                    x.generate(root, TYPED)
                    assertEquals(emptyList(), x.marked(), "$what: a press that only asks tells nothing")
                    // The question answered: the same text handed again.
                    x.generate(root, TYPED)
                } else {
                    x.generate(root, "")
                }
                assertEquals(listOf(true), x.marked(), "$what: the made password tells the content once")
                x.generate(root, "")
                assertEquals(listOf(true), x.marked(), "$what: a later press tells nothing more")
                x.saidAfterALock(what)
            }
        }
    }

    /** Attack: a Generate press that made nothing counts as work; or one that made a password after it is left unsaid. */
    @Test
    fun aGeneratePressThatMadeNothingTellsNothing() {
        for (key in KEYS) {
            val x = Bed(key)
            x.open()
            x.t.made = ""
            assertFalse(x.call(), "$key: the engine made nothing")
            x.b.seen()
            assertEquals(emptyList(), x.marked(), "$key: nothing made, nothing told")
            x.t.made = null
            assertTrue(x.call(), "$key: the next press made one")
            x.b.seen()
            assertEquals(listOf(true), x.marked(), "$key: the made password tells the content once")
            x.saidAfterALock(key)
        }
    }

    /** Attack: a file added with nothing typed goes unsaid after a lock; or an add the engine did not take counts as work. */
    @Test
    fun aFileAddedIsSaidAfterALock() {
        for (key in KEYS) {
            val x = Bed(key)
            x.open()
            x.t.answer = ActionResult.Failed("g16-refused")
            x.addFile()
            x.t.answer = ActionResult.NotDone(null)
            x.addFile()
            assertEquals(emptyList(), x.marked(), "$key: an add the engine did not take tells nothing")
            x.t.answer = ActionResult.Ok
            x.addFile()
            assertEquals(listOf(true), x.marked(), "$key: the added file tells the content once")
            x.addFile()
            assertEquals(listOf(true), x.marked(), "$key: a later add tells nothing more")
            x.saidAfterALock(key)
        }
    }

    /** Attack: a file taken off with nothing typed goes unsaid after a lock; or a remove of a file not listed counts as work. */
    @Test
    fun aFileRemovedIsSaidAfterALock() {
        for (key in KEYS) {
            val x = Bed(key)
            val listed = if (key == SheetKeys.EDIT) {
                x.b.content().seedAttachment(x.b.login, SEEDED, byteArrayOf(1, 2, 3, 4))
            } else {
                "g16-standing"
            }
            x.b.seen()
            x.open()
            if (key == SheetKeys.NEW) x.t.standIn = AttachmentView(listed, SEEDED, 4L)
            x.b.actions.removeEditorFile(x.number(), "g16-not-listed")
            x.b.seen()
            assertEquals(emptyList(), x.marked(), "$key: a file the draft does not list tells nothing")
            x.removeFile(listed)
            val draft = assertNotNull(x.b.m.content.value?.state?.attachmentDraft, "$key: the draft")
            assertTrue((draft.kept + draft.added).none { it.id == listed }, "$key: the bed: the file is off the draft")
            assertEquals(listOf(true), x.marked(), "$key: the removed file tells the content once")
            x.saidAfterALock(key)
        }
    }
}
