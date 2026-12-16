package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AttachmentRules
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The Add a file press of both of the iPhone's editors, as Android's editor offers it: after the limits, asking the
 * phone for one file within the room the draft leaves; a file read goes to the engine once, a file too large or not
 * read is said in place, and an answer for an editor that went asks nothing, says nothing and leaves only zeros.
 */
class IphoneEditorFilesAddTest {
    /** The fake, its content counting the adds, holding them while asked and drawing its state as chosen here. */
    private class Adds(val fake: FakeAppApi) : AppApi by fake {
        val asked = ArrayList<Pair<String, ByteArray>>()
        var answer: ActionResult = ActionResult.Ok
        var holding = false
        var throwing = false
        var holdSave = false
        var engineBusy = false
        var stopped = false
        var upload: UploadView? = null
        private var gate: CompletableDeferred<Unit>? = null
        private var saveGate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        fun release() {
            gate?.complete(Unit)
        }

        fun releaseSave() {
            saveGate?.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = inner.state.let { s ->
                    ContentState(
                        revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
                        sync = s.sync, queued = s.queued,
                        serverStopped = stopped || s.serverStopped, syncing = s.syncing, busy = engineBusy || s.busy,
                        error = s.error, notice = s.notice, trash = s.trash, history = s.history,
                        attachmentDraft = s.attachmentDraft,
                        upload = upload ?: s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }

            override suspend fun addAttachment(name: String, bytes: ByteArray): ActionResult {
                asked += name to bytes
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                check(!throwing) { "the bed: the engine throws" }
                return answer
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                if (holdSave) CompletableDeferred<Unit>().also { saveGate = it }.await()
                return inner.saveLogin(itemId, input, vaultId)
            }

            override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult {
                if (holdSave) CompletableDeferred<Unit>().also { saveGate = it }.await()
                return inner.saveNote(itemId, input, vaultId)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed(perFile: Long? = null, perItem: Long? = null) {
        val crashes = Crashes()
        val api = Adds(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions
        val first: String
        val a: String
        val b: String

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            first = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("e7-user", "e7-held-word", listOf("https://e7.example"))))
            a = f.seedAttachment(first, A_NAME, A_BYTES)
            b = f.seedAttachment(first, B_NAME, B_BYTES)
            if (perFile != null && perItem != null) f.setAttachmentLimits(perFile, perItem)
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = rowsWithMenus(screens.rows)

        /**
         * The rows as drawn, the files' row of entries said file by file: the file's [name] id, then its menu's presses. The
         * menu presses the walk gives after the row of entries are said here with their entry, not again.
         */
        private fun drawn(): List<String> {
            val walked = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
            val inMenus = walked.filterIsInstance<IphoneRow.Many>().flatMap { m -> m.entries.flatMap { it.menu } }
            return walked.filter { r -> inMenus.none { it === r } }.flatMap { r ->
                if (r is IphoneRow.Many && plain(r.id) == FILE_LIST) r.entries.flatMap { e -> listOf(name(e.id)) + e.menu.map { plain(it.id) } } else listOf(plain(r.id))
            }
        }
        /** The editor that stands: its number; null where none does. */
        fun current(): Long? = m.itemOnShow.value?.editor?.number ?: m.addingItem?.number

        /** [id] with the number of the editor that stands taken out, so that the cases name a part of the editor. */
        fun plain(id: String): String {
            val n = current() ?: return id
            val root = "vault.editor.$n."
            return if (id.startsWith(root)) "vault.editor." + id.removePrefix(root) else id
        }

        /** The Add press of the editor [n] has its run in flight. */
        fun running(n: Long): Boolean = screens.form.running("vault.editor.$n.files.add")

        fun ids(): List<String> = drawn().filter { !it.startsWith("frame.") }
        fun fileIds(): List<String> = ids().filter { it.startsWith("vault.editor.") }
        fun row(id: String): IphoneRow = rows().single { plain(it.id) == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun said(): String? = rows().firstOrNull { plain(it.id) == SAID }?.let { assertIs<IphoneText.Plain>(assertIs<IphoneRow.Line>(it).text).text }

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

        fun leave(n: Long) {
            actions.askLeaveItemEditor(first, n)
            actions.leaveItemEditor(first, n)
        }

        fun save(root: String) {
            val p = press("$root.save")
            p.tap.press(p.mayBeEmpty.associateWith { "" } + ("$root.name" to "Renamed"))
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
        const val ADDED = "e7-added.txt"
        val A_BYTES = "e7 first file".encodeToByteArray()
        val B_BYTES = "e7 the second file, longer".encodeToByteArray()
        const val FILE_LIST = "vault.editor.file"
        fun name(id: String) = "vault.editor.file.$id.name"
        fun remove(id: String) = "vault.editor.file.$id.remove"
        fun fresh() = byteArrayOf(7, 8, 9, 10)
        fun zeros(bytes: ByteArray) = bytes.isNotEmpty() && bytes.all { it == 0.toByte() }
    }

    private fun notRead(): String = IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENT_NOT_READ).shown()

    @Test
    fun thePressStandsAfterTheLimitsAndTheSendingLineOnlyWithADraft() {
        val x = Bed()
        val n = x.edit()
        assertEquals(listOf(FILES, name(x.a), remove(x.a), name(x.b), remove(x.b), LIMITS, ADD), x.fileIds())
        val ids = x.ids()
        assertEquals(1, ids.count { it == ADD }, "once")
        assertEquals("$EDIT$n.save", ids[ids.indexOf(ADD) + 1], "directly before the Save")
        val press = x.press(ADD)
        assertEquals(IphonePlaceholder.ATTACHMENT_ADD, assertIs<IphoneText.Ph>(press.label).placeholder)
        assertTrue(press.asksFile, "it asks a file")
        assertTrue(press.enabled)
        assertEquals(IphonePressStyle.QUIET, press.style)

        x.api.upload = UploadView(1, 3)
        val sending = x.ids()
        assertEquals(sending.indexOf(LIMITS) + 1, sending.indexOf(SENDING))
        assertEquals(sending.indexOf(SENDING) + 1, sending.indexOf(ADD), "after the sending line")
        x.api.upload = null

        x.api.engineBusy = true
        assertFalse(x.press(ADD).enabled, "not while busy")
        x.api.engineBusy = false
        x.api.stopped = true
        assertFalse(x.press(ADD).enabled, "not where the content cannot save")
        x.api.stopped = false
        assertTrue(x.press(ADD).enabled)

        x.api.holdSave = true
        x.save("$EDIT$n")
        assertTrue(assertNotNull(x.m.itemOnShow.value?.editor).saving, "the bed: the save runs")
        assertFalse(x.press(ADD).enabled, "not while the editor's save runs")
        x.api.releaseSave()

        // The new item's editor: the same press after its limits.
        val y = Bed()
        val k = y.add()
        assertEquals(listOf(FILES, LIMITS, ADD), y.fileIds())
        val yIds = y.ids()
        assertEquals("$NEW$k.save", yIds[yIds.indexOf(ADD) + 1])
        assertTrue(y.press(ADD).enabled)

        // No draft: no press.
        val z = Bed()
        z.actions.openItem(z.first)
        assertTrue(ADD !in z.ids(), "no editor, no press")
        for (bed in listOf(x, y, z)) bed.crashes.none()
    }

    @Test
    fun theRoomIsTheSmallerOfOneFileAndWhatTheItemHasLeftNeverBelowZero() {
        val total = (A_BYTES.size + B_BYTES.size).toLong()
        val shapes: List<Triple<Long, Long, Long>> = listOf(
            Triple(1_000L, 100_000L, 1_000L),
            Triple(1_000L, total + 300L, 300L),
            Triple(1_000L, 1L, 0L),
        )
        assertEquals(3, shapes.size, "the bound of the loop")
        for ((perFile, perItem, room) in shapes.take(3)) {
            val x = Bed(perFile, perItem)
            x.edit()
            val draft = assertNotNull(x.m.content.value?.state?.attachmentDraft, "the bed: the draft")
            assertEquals(total, draft.totalBytes, "the bed: the two files")
            assertEquals(room, x.press(ADD).tap.fileRoom(), "$perFile, $perItem")
            x.crashes.none()
        }
    }

    @Test
    fun aFileReadGoesToTheEngineOnceAndItsAnswerIsSaidInPlace() {
        val x = Bed()
        val n = x.edit()
        x.api.answer = ActionResult.Failed("e7-refused")
        val bytes = fresh()
        x.press(ADD).tap.fileChosen(ADDED, bytes)
        assertEquals(1, x.api.asked.size, "asked once")
        assertEquals(ADDED, x.api.asked.single().first)
        assertSame(bytes, x.api.asked.single().second, "the same array")
        assertEquals("e7-refused", x.said())
        assertEquals("e7-refused", x.actions.editorFilesSaid(n))
        assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(x.row(SAID)).look)
        assertFalse(x.running(n), "the run ended")

        x.api.answer = ActionResult.NotDone("e7-not-now")
        x.press(ADD).tap.fileChosen(ADDED, fresh())
        assertEquals("e7-not-now", x.said())

        x.api.answer = ActionResult.Ok
        x.press(ADD).tap.fileChosen(ADDED, fresh())
        assertNull(x.said(), "a done add clears it")
        assertEquals(3, x.api.asked.size)

        x.api.answer = ActionResult.Failed("e7-refused")
        x.press(ADD).tap.fileChosen(ADDED, fresh())
        x.api.answer = ActionResult.NotDone(null)
        x.press(ADD).tap.fileChosen(ADDED, fresh())
        assertNull(x.said(), "no message clears it")

        // A contained fault: said once above, nothing set in place.
        x.api.answer = ActionResult.Failed("e7-refused")
        x.press(ADD).tap.fileChosen(ADDED, fresh())
        x.api.throwing = true
        x.press(ADD).tap.fileChosen(ADDED, fresh())
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(x.api, x.m))
        assertEquals("e7-refused", x.said(), "the line in place stays as it was")
        assertFalse(x.running(n), "the run ended")
        x.crashes.none()
    }

    @Test
    fun aFileTooLargeAsksNothingAndSaysTheEnginesRefusal() {
        val x = Bed(1_000L, 100_000L)
        val n = x.edit()
        val draft = assertNotNull(x.m.content.value?.state?.attachmentDraft)
        x.press(ADD).tap.fileTooLarge(5_000L)
        assertTrue(x.api.asked.isEmpty(), "the engine is asked nothing")
        val refusal = assertNotNull(AttachmentRules.refusal(5_000L, draft.totalBytes, draft.limits))
        assertEquals(refusal, x.said())
        assertFalse(x.running(n))

        // Bytes past the room come as too large, zeroed.
        val bytes = ByteArray(1_500) { 5 }
        x.press(ADD).tap.fileChosen(ADDED, bytes)
        assertTrue(x.api.asked.isEmpty())
        assertTrue(zeros(bytes))
        assertEquals(AttachmentRules.refusal(1_500L, draft.totalBytes, draft.limits), x.said())

        // A size the rules let through: the not-read entry.
        x.press(ADD).tap.fileTooLarge(10L)
        assertNull(AttachmentRules.refusal(10L, draft.totalBytes, draft.limits), "the bed: a size the rules take")
        assertEquals(notRead(), x.said())

        x.api.answer = ActionResult.Ok
        x.press(ADD).tap.fileChosen(ADDED, fresh())
        assertNull(x.said())
        x.press(ADD).tap.fileNotRead()
        assertEquals(notRead(), x.said())
        assertEquals(notRead(), x.actions.editorFilesSaid(n))
        assertEquals(1, x.api.asked.size, "only the file read")
        x.crashes.none()
    }

    @Test
    fun aLateAnswerAsksNothingSaysNothingAndLeavesOnlyZeros() {
        val roads: List<Pair<String, (Bed, Long) -> Long>> = listOf(
            "a leave" to { y, n -> y.leave(n); n },
            "a lock" to { y, n -> y.actions.lock(); y.seen(); n },
            "a new content" to { y, n -> y.api.fake.lock(); y.seen(); n },
            "another number" to { _, n -> n + 1 },
        )
        assertEquals(4, roads.size, "the bound of the loop")
        for ((road, go) in roads.take(4)) {
            val x = Bed()
            val n = x.edit()
            val asked = go(x, n)
            val bytes = fresh()
            var answered: ActionResult? = ActionResult.Ok
            x.actions.addEditorFile(asked, ADDED, bytes) { answered = it }
            assertTrue(x.api.asked.isEmpty(), "$road: the engine is asked nothing")
            assertTrue(zeros(bytes), "$road: only zeros")
            assertNull(answered, "$road: nothing launched")
            x.actions.editorFileTooLarge(asked, 5_000L)
            x.actions.editorFileNotRead(asked)
            assertNull(x.actions.editorFilesSaid(asked), "$road: nothing said in place")
            assertNull(x.actions.editorFilesSaid(n), "$road: nothing said in place")
            assertTrue(SAID !in x.ids(), "$road: no line")
            assertNull(ownSaid(x.api, x.m), "$road: nothing said above")
            x.crashes.none()
        }
    }

    @Test
    fun anAddPressKeptFromAnEarlierEditorDoesNothingInTheNext() {
        val x = Bed()
        val n = x.edit()
        val kept = x.press(ADD).tap
        x.leave(n)
        x.actions.openItemEditor(x.first)
        val k = assertNotNull(x.m.itemOnShow.value?.editor, "the bed: the next editor").number
        assertTrue(k != n, "the bed: another number")
        assertTrue(x.press(ADD).enabled, "the bed: the next editor's press")
        val bytes = fresh()
        kept.fileChosen(ADDED, bytes)
        assertTrue(x.api.asked.isEmpty(), "the engine is asked nothing")
        assertTrue(zeros(bytes), "only zeros")
        kept.fileNotRead()
        assertNull(x.said(), "nothing said in place")
        x.crashes.none()
    }

    @Test
    fun anAddThatRunsWhileTheEditorGoesSaysNothingWhenItEnds() {
        val outcomes: List<Pair<String, (Adds) -> Unit>> = listOf(
            "a message" to { api -> api.answer = ActionResult.Failed("e7-refused") },
            "a fault" to { api -> api.throwing = true },
        )
        assertEquals(2, outcomes.size, "the bound of the loop")
        for ((outcome, arm) in outcomes.take(2)) {
            val x = Bed()
            val n = x.edit()
            arm(x.api)
            x.api.holding = true
            val bytes = fresh()
            x.press(ADD).tap.fileChosen(ADDED, bytes)
            assertEquals(1, x.api.asked.size, "$outcome: the bed: the add runs")
            assertTrue(x.running(n), "$outcome: the bed: the press runs")
            x.leave(n)
            x.actions.openItemEditor(x.first)
            val k = assertNotNull(x.m.itemOnShow.value?.editor, "$outcome: the bed: a new editor").number
            x.api.release()
            assertNull(x.actions.editorFilesSaid(k), "$outcome: the next editor's line is empty")
            assertNull(x.actions.editorFilesSaid(n), outcome)
            assertNull(x.said(), "$outcome: no line")
            assertNull(ownSaid(x.api, x.m), "$outcome: nothing said above")
            assertTrue(zeros(bytes), "$outcome: only zeros")
            assertFalse(x.running(n), "$outcome: the run ended")
            x.crashes.none()
        }
    }

    @Test
    fun anAddWhoseLaunchIsQueuedAsksNothingOnceTheNextEditorStands() {
        val x = Bed()
        val n = x.edit()
        val tap = x.press(ADD).tap
        val bytes = fresh()
        var k: Long? = null
        x.crashes.scope.launch {
            tap.fileChosen(ADDED, bytes)
            x.leave(n)
            x.actions.openItemEditor(x.first)
            k = x.m.itemOnShow.value?.editor?.number
        }
        val next = assertNotNull(k, "the bed: the next editor stands")
        assertTrue(next != n, "the bed: another number")
        assertTrue(x.api.asked.isEmpty(), "the engine is asked nothing")
        assertTrue(zeros(bytes), "only zeros")
        assertNull(x.actions.editorFilesSaid(next), "nothing said in the next editor")
        assertNull(x.said(), "no line")
        assertFalse(x.running(n), "the run ended")
        x.crashes.none()
    }

    @Test
    fun theNewCallsHaveTheirFaultRowsAndTheRowsHoldNoWords() {
        for (call in listOf("actions.addEditorFile", "actions.editorFileTooLarge", "actions.editorFileNotRead")) {
            assertEquals(1, faultRows.count { it.name == call }, call)
        }
        val x = Bed()
        x.edit()
        x.api.upload = UploadView(2, 5)
        x.api.answer = ActionResult.Failed("e7-refused")
        x.press(ADD).tap.fileChosen(ADDED, fresh())
        val ids = x.ids()
        assertEquals(ids.size, ids.toSet().size, "no id stands twice")
        assertTrue(ids.all { it.startsWith("vault.") })
        val limits = assertNotNull(x.m.content.value?.state?.attachmentDraft).limits
        val sizes = setOf(A_BYTES.size, B_BYTES.size, A_BYTES.size + B_BYTES.size).map { IphoneItemRows.sizeText(it.toLong()) }.toSet() +
            setOf(IphoneItemRows.sizeText(limits.perFileBytes), IphoneItemRows.sizeText(limits.perItemBytes))
        val names = setOf("$A_NAME  ·  ${IphoneItemRows.sizeText(A_BYTES.size.toLong())}", "$B_NAME  ·  ${IphoneItemRows.sizeText(B_BYTES.size.toLong())}")
        // Each file's entry says its title; the menu's presses stand among the rows.
        val mine = x.rows().filter { it.id.startsWith("vault.editor.") }.flatMap { r ->
            when (r) {
                is IphoneRow.Many -> r.entries.map { e -> assertNull(e.detail, r.id); r.id to e.title }
                is IphoneRow.Line -> listOf(r.id to r.text)
                is IphoneRow.Press -> listOf(r.id to r.label)
                else -> error("an unknown row: ${r.id}")
            }
        }
        assertEquals(9, mine.size, "the bed: the rows")
        for ((id, text) in mine.take(9)) {
            when (text) {
                is IphoneText.Plain -> assertTrue(text.text in names + "e7-refused", id)
                is IphoneText.Ph -> {
                    assertTrue(text.args.all { it in sizes + setOf("2", "5") }, id)
                    assertNull(text.ownGloss, id)
                }
                else -> error("an unknown text: $id")
            }
        }
        x.crashes.none()
    }
}
