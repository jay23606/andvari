package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [s] with [export] as its open export. */
private fun backupContentState(s: ContentState, export: ExportView?): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = s.csvImport, exporting = export, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/** The export's page for a backup: the files tick, the two hidden fields, and the press that makes the file and hands it on. */
class IphoneExportBackupFileTest {
    /**
     * The fake, its content wrapped once per content: the wrapper's state holds [view] as its export. The backup's calls
     * are recorded with what they were handed; the file it makes is [making]'s, and [during] runs once inside the making.
     * A null file puts [refusal] into the view's error line, as the engine does. The tick's call moves the view's value.
     */
    private class Api(val ends: Ends) : AppApi by ends {
        var view: ExportView? = null
        var making: () -> ExportFile? = { null }
        var during: (() -> Unit)? = null
        var refusal: String? = null
        val asked = ArrayList<Pair<String, String>>()
        val arrays = ArrayList<CharArray>()
        val attachments = ArrayList<Boolean>()
        val saved = ArrayList<Pair<String, String>>()
        val notSaved = ArrayList<Boolean>()
        var otherCalls = 0
        var closes = 0
        var gen = 0
        private var wrapped: Wrapped? = null
        private var wrappedGen = 0

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() {
                    val s = inner.state
                    return if (view == null) s else backupContentState(s, view)
                }

            override fun closeExport() {
                closes++
                view = null
            }

            override fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? {
                otherCalls++
                return null
            }

            override suspend fun backupFile(passphrase: String, confirm: String): ExportFile? {
                otherCalls++
                return null
            }

            override suspend fun backupFileChars(passphrase: CharArray, confirm: CharArray): ExportFile? {
                asked += passphrase.concatToString() to confirm.concatToString()
                arrays += passphrase
                arrays += confirm
                val then = during
                during = null
                then?.invoke()
                val file = making()
                if (file == null) view = view?.copy(error = refusal)
                return file
            }

            override fun setExportAttachments(include: Boolean) {
                attachments += include
                view = view?.copy(includeAttachments = include)
            }

            override fun exportSaved(fileName: String, folder: String) {
                saved += fileName to folder
            }

            override fun exportNotSaved(written: Boolean) {
                notSaved += written
            }
        }

        override val content: VaultContent?
            get() {
                val c = ends.content
                if (c == null) {
                    wrapped = null
                    return null
                }
                val w = wrapped
                return if (w != null && w.inner === c && wrappedGen == gen) w else Wrapped(c).also {
                    if (w != null) view = null
                    wrapped = it
                    wrappedGen = gen
                }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val ends = Ends(fake(FakeScene.VAULTS))
        val api = Api(ends)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun page(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun pick(): IphoneRow.Pick = assertIs<IphoneRow.Pick>(row(FILES))
        fun input(id: String): IphoneRow.Input = assertIs<IphoneRow.Input>(row(id), id)
        fun opening(): Int = assertNotNull(m.exportOpeningNow())

        /** The export [v] stands, read by a list. */
        fun show(v: ExportView?) {
            api.view = v
            seen()
            ids()
        }

        fun save(first: String, second: String) {
            press(SAVE).tap.press(mapOf(PHRASE to first, PHRASE_AGAIN to second))
            seen()
        }

        /** The file a list offers the phone now, taken once; null where none waits. */
        fun taken(): IphoneFile? = screens.rows.takeFile()

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        /** No row, id or line said above the screen holds a character of [typed]. */
        fun holdsNone(typed: String, what: String) {
            for (r in all()) {
                val texts = when (r) {
                    is IphoneRow.Line -> listOf(r.text)
                    is IphoneRow.Title -> listOf(r.text)
                    is IphoneRow.Press -> listOfNotNull(r.label)
                    is IphoneRow.Pick -> listOfNotNull(r.label, r.detail)
                    is IphoneRow.Input -> listOf(r.label)
                    else -> emptyList()
                }
                val shown = texts.joinToString("|") { it.shown() } + r.id
                assertTrue(typed.none { it in shown }, "$what: ${r.id}")
            }
            val said = actions.said?.toString().orEmpty()
            assertTrue(typed.none { it in said }, "$what: the line above")
        }
    }

    private companion object {
        const val ROOT = "vault.export."
        const val TITLE = "vault.export.title"
        const val VAULT = "vault.export.vault"
        const val COUNT = "vault.export.count"
        const val MORE = "vault.export.more.notDrawn"
        const val CELL = "vault.export.cell"
        const val ACK = "vault.export.ack"
        const val FILES = "vault.export.files"
        const val LEFT_OUT = "vault.export.files.leftOut"
        const val PHRASE = "vault.export.passphrase"
        const val PHRASE_AGAIN = "vault.export.passphrase.again"
        const val ERROR = "vault.export.error"
        const val DONE = "vault.export.done"
        const val WORKING = "vault.export.working"
        const val SAVE = "vault.export.save"
        const val CANCEL = "vault.export.cancel"
        const val NAME = "andvari-backup-day.andvari"
        const val SAMPLE_WORD = "word-one-two"

        /** How many presses a loop of a case makes at most. */
        const val BOUND = 8

        val personal = ExportVaultView("v-one", "name-one", true, 2, true)

        fun view(
            kind: ExportKind = ExportKind.BACKUP,
            include: Boolean = false,
            size: Long = 0L,
            leftOut: List<String> = emptyList(),
            busy: Boolean = false,
            error: String? = null,
            done: String? = null,
        ) = ExportView(
            kind = kind, vaults = listOf(personal), offlineNote = null, count = 2, warnings = emptyList(), formulaCells = listOf("cell-a"),
            includeAttachments = include, attachmentBytes = size, attachmentsLeftOut = leftOut, busy = busy, error = error, done = done,
        )

        fun bytes(): ByteArray = byteArrayOf(11, 22, 33, 44, 55)

        fun zeroed(b: ByteArray): Boolean = b.all { it == 0.toByte() }

        fun placeholderOf(t: IphoneText?): IphonePlaceholder? = (t as? IphoneText.Ph)?.placeholder
        fun plainOf(t: IphoneText): String? = (t as? IphoneText.Plain)?.text

        /** A typed text with a character that turns the reading direction, made at run time. */
        fun turned(): String = "left" + Char(0x202E) + "right"

        /** A typed text of characters no row of the page draws, made at run time. */
        fun rare(): String = buildString {
            append(Char(0x2603))
            append(Char(0x00B6))
            append(Char(0x2622))
        }
    }

    @Test
    fun aBackupDrawsTheFilesTickAndTwoHiddenFieldsInAndroidsOrder() {
        val b = Bed()
        val names = listOf("file-a", "file-b" + Char(0x202E) + "z")
        b.show(view(include = true, size = 2048L, leftOut = names, busy = true, error = "error-a", done = "done-a"))
        assertEquals(listOf(TITLE, "$VAULT.v-one", COUNT, FILES, LEFT_OUT, PHRASE, PHRASE_AGAIN, ERROR, DONE, WORKING, SAVE, CANCEL), b.page())
        val files = assertIs<IphoneText.Ph>(b.pick().label)
        assertEquals(IphonePlaceholder.EXPORT_FILES, files.placeholder)
        assertEquals(listOf(IphoneItemRows.sizeText(2048L)), files.args)
        assertTrue(b.pick().chosen)
        assertFalse(b.pick().enabled)
        assertEquals(names.joinToString(", ") { ItemText.label(it) }, plainOf((b.row(LEFT_OUT) as IphoneRow.Line).text))
        for ((id, ph) in listOf(PHRASE to IphonePlaceholder.EXPORT_PASSPHRASE, PHRASE_AGAIN to IphonePlaceholder.EXPORT_PASSPHRASE_AGAIN)) {
            val field = b.input(id)
            assertTrue(field.kind.secret, id)
            assertFalse(field.echo, id)
            assertNull(field.tap, id)
            assertEquals(ph, placeholderOf(field.label), id)
        }
        assertEquals(IphonePlaceholder.EXPORT_CHOOSE_PLACE, placeholderOf(b.press(SAVE).label))
        assertFalse(b.press(SAVE).enabled)

        b.show(view())
        assertEquals(listOf(TITLE, "$VAULT.v-one", COUNT, FILES, PHRASE, PHRASE_AGAIN, SAVE, CANCEL), b.page())
        assertFalse(b.pick().chosen)
        assertTrue(b.pick().enabled)
        assertTrue(b.press(SAVE).enabled)
        assertTrue(b.page().none { it == MORE || it == ACK || it.startsWith(CELL) })

        // A CSV export draws none of them.
        b.show(view(kind = ExportKind.CSV, include = true, leftOut = names))
        assertTrue(b.page().none { it == FILES || it == LEFT_OUT || it == PHRASE || it == PHRASE_AGAIN }, b.page().toString())
        assertTrue(ACK in b.page())
        b.crashes.none()

        // A copy stopped at a jump of the server's counter draws no files tick, as on Android; the fields stay.
        val stopped = Bed()
        assertNotNull(stopped.ends.fake.fakeContent).stopAtJump()
        stopped.seen()
        stopped.show(view(leftOut = names))
        assertEquals(listOf(TITLE, "$VAULT.v-one", COUNT, PHRASE, PHRASE_AGAIN, SAVE, CANCEL), stopped.page())
        stopped.crashes.none()
    }

    @Test
    fun theTickAsksTheOtherValueOncePerPress() {
        val b = Bed()
        b.show(view())
        b.pick().tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(true), b.api.attachments)
        assertTrue(b.pick().chosen)
        b.pick().tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(true, false), b.api.attachments)

        // A tap kept from an opening that went asks nothing.
        val kept = b.pick().tap
        b.actions.closeExport()
        b.show(null)
        b.show(view())
        repeat(BOUND) { kept.press(emptyMap()) }
        b.seen()
        assertEquals(2, b.api.attachments.size)

        // While the view is busy the tick is disabled, and a direct call asks nothing.
        b.show(view(busy = true))
        assertFalse(b.pick().enabled)
        b.actions.setExportAttachments(true)
        assertEquals(2, b.api.attachments.size)

        // A CSV export has no files to tick.
        b.show(view(kind = ExportKind.CSV))
        b.actions.setExportAttachments(true)
        assertEquals(2, b.api.attachments.size)
        assertEquals(0, b.api.otherCalls)
        b.crashes.none()
    }

    @Test
    fun thePressAsksOnceWithBothTextsExactlyAsTyped() {
        val b = Bed()
        b.show(view())
        val pairs = listOf(SAMPLE_WORD to SAMPLE_WORD, "  $SAMPLE_WORD " to " $SAMPLE_WORD  ", turned() to turned(), SAMPLE_WORD to turned())
        for ((n, pair) in pairs.withIndex()) {
            b.save(pair.first, pair.second)
            assertEquals(n + 1, b.api.asked.size)
            assertEquals(pair, b.api.asked.last())
        }
        assertTrue(b.api.arrays.all { a -> a.all { it == Char(0) } }, "every array zeroed")

        // While the file is being made: a second press, a kept tap and a direct call ask nothing.
        val kept = b.press(SAVE).tap
        b.api.making = { ExportFile(NAME, bytes()) }
        b.api.during = {
            repeat(BOUND) {
                kept.press(mapOf(PHRASE to SAMPLE_WORD, PHRASE_AGAIN to SAMPLE_WORD))
                b.actions.saveExportBackup(SAMPLE_WORD, SAMPLE_WORD, b.opening()) {}
            }
            assertTrue(b.m.exportFileMaking)
        }
        b.save(SAMPLE_WORD, SAMPLE_WORD)
        assertEquals(pairs.size + 1, b.api.asked.size)

        // While it is with the phone: the same.
        assertFalse(b.press(SAVE).enabled)
        repeat(BOUND) {
            kept.press(mapOf(PHRASE to SAMPLE_WORD, PHRASE_AGAIN to SAMPLE_WORD))
            b.actions.saveExportBackup(SAMPLE_WORD, SAMPLE_WORD, b.opening()) {}
            b.seen()
        }
        assertEquals(pairs.size + 1, b.api.asked.size)
        val file = assertNotNull(b.taken())
        file.copied()
        file.notSaved()
        b.seen()
        assertTrue(b.press(SAVE).enabled)
        b.save(SAMPLE_WORD, SAMPLE_WORD)
        assertEquals(pairs.size + 2, b.api.asked.size)
        assertEquals(0, b.api.otherCalls)
        b.crashes.none()
    }

    @Test
    fun aRefusalHandsNothingTellsNothingAndEmptiesBothFields() {
        val b = Bed()
        b.show(view())
        b.api.refusal = "refusal-a"
        val before = b.input(PHRASE).reset to b.input(PHRASE_AGAIN).reset
        b.save(SAMPLE_WORD, "other-word")
        assertEquals(1, b.api.asked.size)
        assertNull(b.taken())
        assertEquals(emptyList(), b.api.saved)
        assertEquals(emptyList(), b.api.notSaved)
        assertEquals("refusal-a", plainOf((b.row(ERROR) as IphoneRow.Line).text))
        assertTrue(b.input(PHRASE).reset != before.first, "the first field forgets its text")
        assertTrue(b.input(PHRASE_AGAIN).reset != before.second, "the second field forgets its text")
        assertTrue(b.press(SAVE).enabled)
        b.save(SAMPLE_WORD, SAMPLE_WORD)
        assertEquals(2, b.api.asked.size)
        b.crashes.none()
    }

    /** Attack: a fault of the engine while the file is made leaves a passphrase in memory, hands a file, or ends the press for good. */
    @Test
    fun aFaultInTheMakingZeroesBothArraysHandsNothingAndTheNextPressAsksAgain() {
        val b = Bed()
        b.show(view())
        b.api.making = { throw IllegalStateException("fault-a") }
        b.save(SAMPLE_WORD, SAMPLE_WORD)
        assertTrue(b.api.arrays.size == 2 && b.api.arrays.all { a -> a.all { it == Char(0) } })
        assertNull(b.taken())
        assertEquals(emptyList(), b.api.saved)
        assertEquals(emptyList(), b.api.notSaved)
        b.api.making = { null }
        b.save(SAMPLE_WORD, SAMPLE_WORD)
        assertEquals(2, b.api.asked.size)
    }

    @Test
    fun aMadeFileIsHandedOnceAndItsEndIsToldOnce() {
        val b = Bed()
        b.show(view())
        val made = bytes()
        b.api.making = { ExportFile(NAME, made) }
        val before = b.input(PHRASE).reset
        b.save(SAMPLE_WORD, SAMPLE_WORD)
        val file = assertNotNull(b.taken())
        assertNull(b.taken())
        assertTrue(b.input(PHRASE).reset != before, "the field forgets its text")
        assertEquals(NAME, file.name)
        assertTrue(file.bytes === made)
        file.copied()
        assertTrue(zeroed(made))
        file.saved("name-chosen")
        file.saved("name-other")
        file.notSaved()
        assertEquals(listOf("name-chosen" to ""), b.api.saved)
        assertEquals(emptyList(), b.api.notSaved)

        val again = bytes()
        b.api.making = { ExportFile(NAME, again) }
        b.save(SAMPLE_WORD, SAMPLE_WORD)
        val second = assertNotNull(b.taken())
        second.notSaved()
        second.saved("name-late")
        assertTrue(zeroed(again))
        assertEquals(listOf(false), b.api.notSaved)
        assertEquals(1, b.api.saved.size)

        // The roads of letting go: zeros, and nothing told.
        val ways = listOf<Pair<String, (Bed) -> Unit>>(
            "lock" to { bed ->
                bed.lock()
                bed.unlock()
            },
            "new content" to { bed -> bed.api.gen++ },
            "export closed" to { bed -> bed.actions.closeExport() },
            "model closed" to { bed -> bed.m.close() },
        )
        for ((what, go) in ways) {
            val w = Bed()
            w.show(view())
            val held = bytes()
            w.api.making = { ExportFile(NAME, held) }
            w.save(SAMPLE_WORD, SAMPLE_WORD)
            assertFalse(zeroed(held), what)
            go(w)
            w.seen()
            assertTrue(zeroed(held), what)
            assertEquals(emptyList(), w.api.saved, what)
            assertEquals(emptyList(), w.api.notSaved, what)
            w.crashes.none()
        }

        // An end after the opening went tells nothing.
        val ends = listOf<Pair<String, (Bed) -> Unit>>(
            "closed" to { bed -> bed.actions.closeExport() },
            "closed by the engine and opened again" to { bed ->
                bed.show(null)
                bed.show(view())
            },
            "lock" to { bed ->
                bed.lock()
                bed.unlock()
                bed.show(view())
            },
            "new content" to { bed ->
                bed.api.gen++
                bed.seen()
                bed.show(view())
            },
        )
        for ((what, go) in ends) {
            for (savedEnd in listOf(true, false)) {
                val e = Bed()
                e.show(view())
                e.api.making = { ExportFile(NAME, bytes()) }
                e.save(SAMPLE_WORD, SAMPLE_WORD)
                val late = assertNotNull(e.taken(), what)
                go(e)
                if (savedEnd) late.saved("name-late") else late.notSaved()
                assertEquals(emptyList(), e.api.saved, what)
                assertEquals(emptyList(), e.api.notSaved, what)
                assertTrue(zeroed(late.bytes), what)
                e.crashes.none()
            }
        }
        b.crashes.none()
    }

    @Test
    fun aLateFileIsNotHandedAndNothingKeepsThePassphrase() {
        val late = listOf<Pair<String, (Bed) -> Unit>>(
            "lock" to { bed -> bed.lock() },
            "new content" to { bed ->
                bed.api.gen++
                bed.seen()
            },
            "cancel" to { bed ->
                // Cancel waits while the file is being made; the engine's export then closes.
                bed.actions.closeExport()
                assertEquals(0, bed.api.closes)
                bed.api.view = null
            },
            "model closed" to { bed -> bed.m.close() },
        )
        for ((what, go) in late) {
            val b = Bed()
            b.show(view())
            val made = bytes()
            val typed = rare()
            b.api.making = { ExportFile(NAME, made) }
            b.api.during = { go(b) }
            b.save(typed, typed)
            b.seen()
            assertNull(b.taken(), what)
            assertTrue(zeroed(made), what)
            assertEquals(emptyList(), b.api.saved, what)
            assertEquals(emptyList(), b.api.notSaved, what)
            assertTrue(b.api.arrays.all { a -> a.all { it == Char(0) } }, "$what: the arrays zeroed")
            assertFalse(b.m.exportFileRuns, what)
            b.holdsNone(typed, what)
            b.crashes.none()
        }

        // A file made and let go leaves nothing of the passphrase either.
        val b = Bed()
        b.show(view())
        val typed = rare()
        b.api.making = { ExportFile(NAME, bytes()) }
        b.save(typed, typed)
        b.holdsNone(typed, "handed")
        assertNotNull(b.taken()).notSaved()
        b.seen()
        b.holdsNone(typed, "let go")
        b.crashes.none()
    }

    @Test
    fun everyIdIsTheVaultsOnceAndNoRowHoldsAByteOfTheFile() {
        val b = Bed()
        b.show(view(include = true, size = 10L, leftOut = listOf("file-a"), error = "error-a", done = "done-a"))
        val made = byteArrayOf(80, 81, 82, 83, 84, 85, 86, 87)
        b.api.making = { ExportFile(NAME, made) }
        b.save(SAMPLE_WORD, SAMPLE_WORD)
        val ids = b.ids()
        assertTrue(ids.all { it.startsWith("vault.") }, ids.toString())
        assertEquals(ids.distinct(), ids)
        val held = made.decodeToString()
        for (r in b.all()) {
            val texts = when (r) {
                is IphoneRow.Line -> listOf(r.text)
                is IphoneRow.Title -> listOf(r.text)
                is IphoneRow.Press -> listOf(r.label)
                is IphoneRow.Pick -> listOf(r.label)
                is IphoneRow.Input -> listOf(r.label)
                else -> emptyList()
            }
            for (t in texts) assertFalse(t.shown().contains(held), r.id)
        }
        assertNotNull(b.taken()).notSaved()
        assertEquals(0, b.api.otherCalls)
        b.crashes.none()
    }
}
