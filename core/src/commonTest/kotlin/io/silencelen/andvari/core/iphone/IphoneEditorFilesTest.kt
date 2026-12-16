package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AttachmentDraftView
import io.silencelen.andvari.core.app.AttachmentLimitsView
import io.silencelen.andvari.core.app.AttachmentView
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.UploadView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The files of an item in both of the iPhone's editors, as Android's editor lists them: the engine's draft opened once
 * as the editor opens and closed once on every way the editor goes; the files the draft keeps and adds, each with a
 * Remove; the limits; the sending line while files go up.
 */
class IphoneEditorFilesTest {
    /** The fake, its content counting the calls of the draft and drawing its state as chosen here. */
    private class Drafts(val fake: FakeAppApi) : AppApi by fake {
        val opened = ArrayList<String?>()
        var closes = 0
        val order = ArrayList<String>()

        override fun lock() {
            order += "lock"
            fake.lock()
        }
        val removed = ArrayList<String>()
        var engineBusy = false
        var noDraft = false
        var draft: AttachmentDraftView? = null
        var upload: UploadView? = null
        var failing = false
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = inner.state.let { s ->
                    ContentState(
                        revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
                        sync = s.sync, queued = s.queued,
                        serverStopped = s.serverStopped, syncing = s.syncing, busy = engineBusy || s.busy,
                        error = s.error, notice = s.notice, trash = s.trash, history = s.history,
                        attachmentDraft = if (noDraft) null else (draft ?: s.attachmentDraft),
                        upload = upload ?: s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }

            override fun itemDetail(itemId: String): ItemDetail? = inner.itemDetail(itemId)

            override fun openAttachmentDraft(itemId: String?) {
                opened += itemId
                inner.openAttachmentDraft(itemId)
            }

            override fun closeAttachmentDraft() {
                closes++
                order += "close"
                inner.closeAttachmentDraft()
            }

            override fun removeAttachment(attachmentId: String) {
                removed += attachmentId
                inner.removeAttachment(attachmentId)
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult =
                if (failing) ActionResult.Failed("e7-refused") else inner.saveLogin(itemId, input, vaultId)

            override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult =
                if (failing) ActionResult.Failed("e7-refused") else inner.saveNote(itemId, input, vaultId)
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Drafts(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions
        val first: String
        val second: String
        val a: String
        val b: String

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            first = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("e7-user", "e7-held-word", listOf("https://e7.example"))))
            second = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("e7-other", "e7-other-word", listOf("https://mail.e7.example"))))
            a = f.seedAttachment(first, A_NAME, A_BYTES)
            b = f.seedAttachment(first, B_NAME, B_BYTES)
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = rowsWithMenus(screens.rows)

        /**
         * The rows as drawn, the files' row of entries said file by file: the file's [name] id, then its menu's presses. The
         * menu presses the walk gives after the row of entries are said here with their entry, not again.
         */
        private fun said(): List<String> {
            val walked = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
            val inMenus = walked.filterIsInstance<IphoneRow.Many>().flatMap { m -> m.entries.flatMap { it.menu } }
            return walked.filter { r -> inMenus.none { it === r } }.flatMap { r ->
                if (r is IphoneRow.Many && plain(r.id) == FILE_LIST) r.entries.flatMap { e -> listOf(name(e.id)) + e.menu.map { plain(it.id) } } else listOf(plain(r.id))
            }
        }

        /** The entry of the file [id] in the files' row of entries. */
        fun entry(id: String): IphoneEntry = assertIs<IphoneRow.Many>(row(FILE_LIST), FILE_LIST).entries.single { it.id == id }
        /** [id] with the number of the editor that stands taken out, so that the cases name a part of the editor. */
        fun plain(id: String): String {
            val n = m.itemOnShow.value?.editor?.number ?: m.addingItem?.number ?: return id
            val root = "vault.editor.$n."
            return if (id.startsWith(root)) "vault.editor." + id.removePrefix(root) else id
        }

        fun ids(): List<String> = said().filter { !it.startsWith("frame.") }
        fun fileIds(): List<String> = ids().filter { it.startsWith("vault.editor.") }
        fun row(id: String): IphoneRow = rows().single { plain(it.id) == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun tap(id: String) = press(id).tap.press(emptyMap())

        /** The page of the item with two files, then its editor: the editor's number. */
        fun edit(): Long {
            actions.openItem(first)
            actions.openItemEditor(first)
            return assertNotNull(m.itemOnShow.value?.editor, "the bed: the editor stands").number
        }

        /** A new note's editor: its number. */
        fun add(): Long {
            actions.askAddKinds()
            actions.openAddingItem("note")
            return assertNotNull(m.addingItem, "the bed: a new item's editor stands").number
        }

        fun save(root: String, name: String) {
            val p = press("$root.save")
            p.tap.press(p.mayBeEmpty.associateWith { "" } + ("$root.name" to name))
        }
    }

    private companion object {
        const val FILES = "vault.editor.files"
        const val SAID = "vault.editor.files.said"
        const val LIMITS = "vault.editor.files.limits"
        const val SENDING = "vault.editor.files.sending"
        const val ADD = "vault.editor.files.add"
        const val EDIT = "vault.item.edit."
        const val NEW = "vault.item.new."
        const val A_NAME = "e7-first.txt"
        const val B_NAME = "e7-second.pdf"
        val A_BYTES = "e7 first file".encodeToByteArray()
        val B_BYTES = "e7 the second file, longer".encodeToByteArray()
        const val FILE_LIST = "vault.editor.file"
        fun name(id: String) = "vault.editor.file.$id.name"
        fun remove(id: String) = "vault.editor.file.$id.remove"
    }

    private fun ph(r: IphoneRow): IphoneText.Ph = when (r) {
        is IphoneRow.Press -> assertIs<IphoneText.Ph>(r.label)
        is IphoneRow.Line -> assertIs<IphoneText.Ph>(r.text)
        else -> error("no label: ${r.id}")
    }

    private fun plainText(r: IphoneRow): String = assertIs<IphoneText.Plain>(assertIs<IphoneRow.Line>(r).text).text

    private fun line(n: String, bytes: Int) = "$n  ·  ${IphoneItemRows.sizeText(bytes.toLong())}"

    @Test
    fun anItemsEditorListsItsFilesDirectlyBeforeItsSave() {
        val x = Bed()
        val n = x.edit()
        assertEquals(listOf<String?>(x.first), x.api.opened, "opened once, with the item's id")
        val ids = x.ids()
        val files = listOf(FILES, name(x.a), remove(x.a), name(x.b), remove(x.b), LIMITS, ADD)
        assertEquals(files, x.fileIds())
        val at = ids.indexOf(FILES)
        assertEquals(files, ids.subList(at, at + files.size), "together")
        assertEquals("$EDIT$n.save", ids[at + files.size], "directly before the Save")
        assertEquals(IphonePlaceholder.ATTACHMENTS, ph(x.row(FILES)).placeholder)
        assertEquals(IphoneLineLook.QUIET, assertIs<IphoneRow.Line>(x.row(FILES)).look)
        assertEquals(listOf(x.a, x.b), assertIs<IphoneRow.Many>(x.row(FILE_LIST)).entries.map { it.id }, "one row of entries, by the files' own ids")
        assertEquals(line(A_NAME, A_BYTES.size), assertIs<IphoneText.Plain>(x.entry(x.a).title).text)
        assertEquals(line(B_NAME, B_BYTES.size), assertIs<IphoneText.Plain>(x.entry(x.b).title).text)
        assertEquals(x.entry(x.a).title.shown(), x.entry(x.a).menuTitle?.shown(), "the dialog is titled with the file")
        assertNull(x.entry(x.a).detail, "the file's one line")
        val press = x.press(remove(x.a))
        assertEquals(listOf(remove(x.a)), x.entry(x.a).menu.map { x.plain(it.id) }, "Remove alone in the file's menu")
        assertEquals(IphonePlaceholder.ATTACHMENT_REMOVE, ph(press).placeholder)
        assertEquals(IphonePressStyle.DANGER, press.style, "a menu's losing press")
        assertTrue(press.enabled)
        assertEquals(IphonePlaceholder.ATTACHMENT_LIMITS, ph(x.row(LIMITS)).placeholder)
        assertTrue(SAID !in ids && SENDING !in ids, "nothing said, nothing sent")

        // Drawn again, nothing is opened again.
        x.rows()
        x.rows()
        assertEquals(1, x.api.opened.size, "opened once")
        assertEquals(0, x.api.closes)

        // No draft in the state: none of the rows.
        x.api.noDraft = true
        assertTrue(x.fileIds().isEmpty(), "no draft, no row")
        assertTrue("$EDIT$n.save" in x.ids())
        x.crashes.none()
    }

    @Test
    fun aNewItemsEditorOpensADraftWithNoId() {
        val x = Bed()
        val n = x.add()
        assertEquals(listOf<String?>(null), x.api.opened, "opened once, with no id")
        val ids = x.ids()
        assertEquals(listOf(FILES, LIMITS, ADD), x.fileIds(), "the label, the limits and the press")
        assertEquals("$NEW$n.save", ids[ids.indexOf(ADD) + 1], "directly before the Save")
        assertEquals(ids.indexOf(FILES) + 1, ids.indexOf(LIMITS))
        x.rows()
        assertEquals(1, x.api.opened.size)
        x.api.noDraft = true
        assertTrue(x.fileIds().isEmpty(), "no draft, no row")
        x.crashes.none()
    }

    @Test
    fun removeAsksTheEngineOnceAndTheRowsFollowTheState() {
        val x = Bed()
        val n = x.edit()
        x.tap(remove(x.a))
        assertEquals(listOf(x.a), x.api.removed, "asked once, that file")
        assertTrue(name(x.a) !in x.ids(), "the state no longer lists it")
        assertTrue(name(x.b) in x.ids())

        // Busy: disabled, and a call made all the same asks nothing.
        x.api.engineBusy = true
        assertTrue(!x.press(remove(x.b)).enabled, "busy: disabled")
        x.actions.removeEditorFile(n, x.b)
        assertEquals(1, x.api.removed.size, "busy: nothing asked")
        x.api.engineBusy = false
        assertTrue(x.press(remove(x.b)).enabled)

        // Another editor's number asks nothing.
        x.actions.removeEditorFile(n + 1, x.b)
        assertEquals(1, x.api.removed.size, "another editor: nothing asked")

        // The kept files, then the added ones, as the state lists them.
        val limits = AttachmentLimitsView(1024L * 1024L, 4L * 1024L * 1024L)
        x.api.draft = AttachmentDraftView(listOf(AttachmentView("e7-k", "e7-k.txt", 10L)), listOf(AttachmentView("e7-n", "e7-n.txt", 2048L)), 2058L, limits)
        assertEquals(listOf(FILES, name("e7-k"), remove("e7-k"), name("e7-n"), remove("e7-n"), LIMITS, ADD), x.fileIds())
        x.api.draft = AttachmentDraftView(emptyList(), listOf(AttachmentView("e7-n", "e7-n.txt", 2048L)), 2048L, limits)
        assertEquals(listOf(FILES, name("e7-n"), remove("e7-n"), LIMITS, ADD), x.fileIds(), "not drawn once the state drops it")
        x.tap(remove("e7-n"))
        assertEquals(listOf(x.a, "e7-n"), x.api.removed)
        x.crashes.none()
    }

    @Test
    fun aRemoveKeptFromAnEarlierEditorAsksNothingInTheNext() {
        val x = Bed()
        val n = x.edit()
        val kept = x.press(remove(x.a)).tap
        x.actions.askLeaveItemEditor(x.first, n)
        x.actions.leaveItemEditor(x.first, n)
        x.actions.openItemEditor(x.first)
        val k = assertNotNull(x.m.itemOnShow.value?.editor, "the bed: the next editor").number
        assertTrue(k != n, "the bed: another number")
        assertTrue(x.press(remove(x.a)).enabled, "the bed: the next editor's press")
        kept.press(emptyMap())
        assertTrue(x.api.removed.isEmpty(), "the engine is asked nothing")
        x.crashes.none()
    }

    @Test
    fun aLockClosesTheDraftOnceAfterTheEngineLocked() {
        val x = Bed()
        x.edit()
        x.actions.lock()
        x.seen()
        assertEquals(listOf("lock", "close"), x.api.order, "the engine locks first, then the draft is closed")
        assertEquals(1, x.api.closes, "closed once")
        x.crashes.none()
    }

    @Test
    fun everyWayAnEditorGoesClosesTheDraftOnce() {
        val itemRoads: List<Pair<String, (Bed, Long) -> Unit>> = listOf(
            "a save that is done" to { y, n -> y.save("$EDIT$n", "Bank renamed") },
            "a leave after its ask" to { y, n -> y.actions.askLeaveItemEditor(y.first, n); y.actions.leaveItemEditor(y.first, n) },
            "the way back" to { y, _ -> y.actions.closeItem() },
            "another item" to { y, _ -> y.actions.openItem(y.second) },
            "the model's lock" to { y, _ -> y.actions.lock(); y.seen() },
            "a new content" to { y, _ -> y.api.fake.lock(); y.seen() },
            "the model's close" to { y, _ -> y.m.close() },
        )
        assertEquals(7, itemRoads.size, "the bound of the loop")
        for ((road, go) in itemRoads.take(7)) {
            val x = Bed()
            val n = x.edit()
            assertEquals(0, x.api.closes, "$road: the bed: open")
            go(x, n)
            assertNull(x.m.itemOnShow.value?.editor, "$road: the editor went")
            assertEquals(1, x.api.closes, "$road: closed once")
            // Nothing that follows closes it again.
            x.seen()
            x.rows()
            x.actions.closeItem()
            x.m.close()
            assertEquals(1, x.api.closes, "$road: never twice")
            x.crashes.none()
        }

        val newRoads: List<Pair<String, (Bed, Long) -> Unit>> = listOf(
            "a save that is done" to { y, n -> y.save("$NEW$n", "Plans") },
            "a leave after its ask" to { y, n -> y.actions.askLeaveAddingItem(n); y.actions.leaveAddingItem(n) },
            "the model's lock" to { y, _ -> y.actions.lock(); y.seen() },
            "a new content" to { y, _ -> y.api.fake.lock(); y.seen() },
            "the model's close" to { y, _ -> y.m.close() },
        )
        assertEquals(5, newRoads.size, "the bound of the loop")
        for ((road, go) in newRoads.take(5)) {
            val x = Bed()
            val n = x.add()
            assertEquals(0, x.api.closes, "new, $road: the bed: open")
            go(x, n)
            assertNull(x.m.addingItem, "new, $road: the editor went")
            assertEquals(1, x.api.closes, "new, $road: closed once")
            x.seen()
            x.rows()
            x.m.close()
            assertEquals(1, x.api.closes, "new, $road: never twice")
            x.crashes.none()
        }
    }

    @Test
    fun aSaveThatFailsKeepsTheEditorAndItsDraft() {
        val x = Bed()
        val n = x.edit()
        x.api.failing = true
        x.save("$EDIT$n", "Bank renamed")
        assertNotNull(x.m.itemOnShow.value?.editor, "the editor stands")
        assertEquals(0, x.api.closes, "nothing closed")
        assertEquals("e7-refused", plainText(x.row("$EDIT$n.said")))
        assertEquals(listOf(FILES, name(x.a), remove(x.a), name(x.b), remove(x.b), LIMITS, ADD), x.fileIds(), "the rows still stand")

        val y = Bed()
        val k = y.add()
        y.api.failing = true
        y.save("$NEW$k", "Plans")
        assertNotNull(y.m.addingItem, "the new item's editor stands")
        assertEquals(0, y.api.closes, "nothing closed")
        assertEquals(listOf(FILES, LIMITS, ADD), y.fileIds(), "the rows still stand")
        for (bed in listOf(x, y)) bed.crashes.none()
    }

    @Test
    fun theSendingLineStandsWhileFilesGoUpAndTheLimitsAreTheStates() {
        val x = Bed()
        x.fake().setAttachmentLimits(5L * 1024L * 1024L, 20L * 1024L * 1024L)
        x.seen()
        x.edit()
        val draft = assertNotNull(x.m.contentState.value?.attachmentDraft ?: x.m.content.value?.state?.attachmentDraft)
        val limits = ph(x.row(LIMITS))
        assertEquals(
            listOf(IphoneItemRows.sizeText(draft.totalBytes), IphoneItemRows.sizeText(draft.limits.perFileBytes), IphoneItemRows.sizeText(draft.limits.perItemBytes)),
            limits.args,
        )
        assertEquals(IphoneItemRows.sizeText((A_BYTES.size + B_BYTES.size).toLong()), limits.args[0], "the total of the two files")
        assertTrue(SENDING !in x.ids())

        x.api.upload = UploadView(1, 3)
        val sending = ph(x.row(SENDING))
        assertEquals(IphonePlaceholder.ATTACHMENT_UPLOADING, sending.placeholder)
        assertEquals(listOf("1", "3"), sending.args)
        val ids = x.ids()
        assertEquals(ids.indexOf(LIMITS) + 1, ids.indexOf(SENDING), "after the limits")
        x.api.upload = null
        assertTrue(SENDING !in x.ids(), "gone with the upload")
        x.crashes.none()
    }

    @Test
    fun theNewCallHasItsFaultRowAndTheRowsHoldNoWords() {
        assertEquals(1, faultRows.count { it.name == "actions.removeEditorFile" }, "the call's row")
        assertEquals(1, faultRows.count { it.name == "actions.editorFilesSaid" }, "the call's row")
        val x = Bed()
        x.edit()
        x.api.upload = UploadView(2, 5)
        val ids = x.ids()
        assertEquals(ids.size, ids.toSet().size, "no id stands twice")
        assertTrue(ids.all { it.startsWith("vault.") })
        val sizes = setOf(A_BYTES.size, B_BYTES.size, A_BYTES.size + B_BYTES.size).map { IphoneItemRows.sizeText(it.toLong()) }.toSet()
        // Each file's entry says its title; the menu's presses stand among the rows.
        val mine = x.rows().filter { it.id.startsWith("vault.editor.") }.flatMap { r ->
            when (r) {
                is IphoneRow.Many -> r.entries.map { e -> assertNull(e.detail, r.id); r.id to e.title }
                is IphoneRow.Line -> listOf(r.id to r.text)
                is IphoneRow.Press -> listOf(r.id to r.label)
                else -> error("an unknown row: ${r.id}")
            }
        }
        assertEquals(8, mine.size, "the bed: the rows")
        for ((id, text) in mine.take(8)) {
            when (text) {
                is IphoneText.Plain -> assertTrue(text.text in setOf(line(A_NAME, A_BYTES.size), line(B_NAME, B_BYTES.size)), id)
                is IphoneText.Ph -> {
                    val limits = assertNotNull(x.m.content.value?.state?.attachmentDraft).limits
                    val allowed = sizes + setOf("2", "5", IphoneItemRows.sizeText(limits.perFileBytes), IphoneItemRows.sizeText(limits.perItemBytes))
                    assertTrue(text.args.all { it in allowed }, id)
                    assertNull(text.ownGloss, id)
                }
                else -> error("an unknown text: $id")
            }
        }
        x.crashes.none()
    }
}
