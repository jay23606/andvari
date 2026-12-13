package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.ContentState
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
private fun csvContentState(s: ContentState, export: ExportView?): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = s.csvImport, exporting = export, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/** The export's page for a CSV: the formula cells and their tick, and the press that makes the file and hands it on. */
class IphoneExportCsvFileTest {
    /**
     * The fake, its content wrapped once per content: the wrapper's state holds [view] as its export; its file calls are
     * counted, the file it makes is [making]'s, and [during] runs once inside the making. Closing the export lets [view]
     * go, as the engine's close does. A new content (a lock, or [gen] moved) holds no export.
     */
    private class Api(val ends: Ends) : AppApi by ends {
        var view: ExportView? = null
        var making: () -> ExportFile? = { null }
        var during: (() -> Unit)? = null
        val acks = ArrayList<Boolean>()
        val saved = ArrayList<Pair<String, String>>()
        val notSaved = ArrayList<Boolean>()
        var backupCalls = 0
        var closes = 0
        var gen = 0
        private var wrapped: Wrapped? = null
        private var wrappedGen = 0

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() {
                    val s = inner.state
                    return if (view == null) s else csvContentState(s, view)
                }

            override fun closeExport() {
                closes++
                view = null
            }

            override fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? {
                acks += acknowledged
                val then = during
                during = null
                then?.invoke()
                return making()
            }

            override suspend fun backupFile(passphrase: String, confirm: String): ExportFile? {
                backupCalls++
                return null
            }

            override suspend fun backupFileChars(passphrase: CharArray, confirm: CharArray): ExportFile? {
                backupCalls++
                return null
            }

            override fun setExportAttachments(include: Boolean) {
                backupCalls++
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
        fun tick(): IphoneRow.Tick = assertIs<IphoneRow.Tick>(row(ACK))

        /** The export [v] stands, read by a list. */
        fun show(v: ExportView?) {
            api.view = v
            seen()
            ids()
        }

        /** The plain-text warning's tick, put on where it is drawn and off. */
        fun plainTickOn() {
            val tick = all().filterIsInstance<IphoneRow.Tick>().singleOrNull { it.id == PLAIN_ACK } ?: return
            if (!tick.on) {
                tick.tap.tick(true)
                seen()
            }
        }

        fun save() {
            plainTickOn()
            press(SAVE).tap.press(emptyMap())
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
    }

    private companion object {
        const val ROOT = "vault.export."
        const val TITLE = "vault.export.title"
        const val VAULT = "vault.export.vault"
        const val COUNT = "vault.export.count"
        const val FILES = "vault.export.files"
        const val PASSPHRASE = "vault.export.passphrase"
        const val PASSPHRASE_AGAIN = "vault.export.passphrase.again"
        const val CELL = "vault.export.cell"
        const val ACK = "vault.export.ack"
        const val PLAIN = "vault.export.plain"
        const val PLAIN_ACK = "vault.export.plain.ack"
        const val ERROR = "vault.export.error"
        const val DONE = "vault.export.done"
        const val WORKING = "vault.export.working"
        const val SAVE = "vault.export.save"
        const val CANCEL = "vault.export.cancel"
        const val NAME = "andvari-export-day.csv"

        /** How many presses a loop of a case makes at most. */
        const val BOUND = 8

        val personal = ExportVaultView("v-one", "name-one", true, 2, true)

        fun view(
            kind: ExportKind = ExportKind.CSV,
            cells: List<String> = listOf("cell-a", "cell-b"),
            busy: Boolean = false,
            error: String? = null,
            done: String? = null,
        ) = ExportView(
            kind = kind, vaults = listOf(personal), offlineNote = null, count = 2, warnings = emptyList(), formulaCells = cells,
            includeAttachments = false, attachmentBytes = 0L, attachmentsLeftOut = emptyList(), busy = busy, error = error, done = done,
        )

        fun bytes(): ByteArray = byteArrayOf(11, 22, 33, 44, 55)

        fun zeroed(b: ByteArray): Boolean = b.all { it == 0.toByte() }

        fun placeholderOf(t: IphoneText): IphonePlaceholder? = (t as? IphoneText.Ph)?.placeholder
        fun plainOf(t: IphoneText): String? = (t as? IphoneText.Plain)?.text
    }

    @Test
    fun aCsvViewDrawsItsCellsTickAndSavePressInAndroidsOrder() {
        val b = Bed()
        b.show(view(error = "error-a", done = "done-a", busy = true))
        assertEquals(listOf(TITLE, "$VAULT.v-one", COUNT, "$CELL.0", "$CELL.1", ACK, PLAIN, PLAIN_ACK, ERROR, DONE, WORKING, SAVE, CANCEL), b.page())
        assertEquals("cell-a", plainOf((b.row("$CELL.0") as IphoneRow.Line).text))
        assertEquals(IphoneLineLook.QUIET, (b.row("$CELL.1") as IphoneRow.Line).look)
        assertEquals(ExportCopy.FORMULA_ACK, plainOf(b.tick().label))
        assertFalse(b.tick().on)
        assertEquals(IphonePlaceholder.EXPORT_CHOOSE_PLACE, placeholderOf(b.press(SAVE).label))
        assertEquals(IphonePressStyle.MAIN, b.press(SAVE).style)
        assertFalse(b.press(SAVE).enabled)

        b.show(view(cells = emptyList()))
        assertEquals(listOf(TITLE, "$VAULT.v-one", COUNT, PLAIN, PLAIN_ACK, SAVE, CANCEL), b.page())
        b.plainTickOn()
        assertTrue(b.press(SAVE).enabled)

        b.show(view(kind = ExportKind.BACKUP))
        assertEquals(listOf(TITLE, "$VAULT.v-one", COUNT, FILES, PASSPHRASE, PASSPHRASE_AGAIN, SAVE, CANCEL), b.page())
        assertTrue(b.press(CANCEL).enabled)
        b.crashes.none()
    }

    @Test
    fun thePressAsksOnceWithTheTickAndASecondAsksNothingWhileAFileStands() {
        val b = Bed()
        b.show(view())
        b.save()
        assertEquals(listOf(false), b.api.acks)
        b.tick().tap.tick(true)
        b.seen()
        assertTrue(b.tick().on)
        b.save()
        assertEquals(listOf(false, true), b.api.acks)

        // A new opening of the export starts unticked, and its tick is its own.
        b.actions.closeExport()
        b.show(null)
        b.show(view())
        assertFalse(b.tick().on)
        b.save()
        assertEquals(listOf(false, true, false), b.api.acks)

        // While the file is being made: a second press, a kept tap and a direct call ask nothing.
        val kept = b.press(SAVE).tap
        b.api.making = { ExportFile(NAME, bytes()) }
        b.api.during = {
            repeat(BOUND) {
                kept.press(emptyMap())
                b.actions.saveExportCsv(true, true, assertNotNull(b.m.exportOpeningNow())) {}
            }
            assertTrue(b.m.exportFileMaking)
            b.actions.closeExport()
        }
        b.save()
        assertEquals(4, b.api.acks.size)
        // The one close is the earlier opening's own.
        assertEquals(1, b.api.closes)

        // While it is with the phone: the same.
        assertFalse(b.press(SAVE).enabled)
        repeat(BOUND) {
            kept.press(emptyMap())
            b.actions.saveExportCsv(false, true, assertNotNull(b.m.exportOpeningNow())) {}
            b.seen()
        }
        assertEquals(4, b.api.acks.size)
        val file = assertNotNull(b.taken())
        file.copied()
        file.notSaved()
        b.seen()
        b.plainTickOn()
        assertTrue(b.press(SAVE).enabled)
        b.save()
        assertEquals(5, b.api.acks.size)
        assertEquals(0, b.api.backupCalls)
        b.crashes.none()
    }

    @Test
    fun aNullFileHandsNothingAndTellsNothing() {
        val b = Bed()
        b.show(view(cells = emptyList()))
        repeat(3) { b.save() }
        assertEquals(3, b.api.acks.size)
        assertNull(b.taken())
        assertEquals(emptyList(), b.api.saved)
        assertEquals(emptyList(), b.api.notSaved)
        assertTrue(b.press(SAVE).enabled)
        b.crashes.none()
    }

    @Test
    fun aMadeFileIsHandedOnceAndItsEndIsToldOnce() {
        val b = Bed()
        b.show(view(cells = emptyList()))
        val made = bytes()
        b.api.making = { ExportFile(NAME, made) }
        b.save()
        val file = assertNotNull(b.taken())
        assertNull(b.taken())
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
        b.save()
        val second = assertNotNull(b.taken())
        second.notSaved()
        second.saved("name-late")
        second.notSaved()
        assertTrue(zeroed(again))
        assertEquals(listOf(false), b.api.notSaved)
        assertEquals(1, b.api.saved.size)
        b.crashes.none()
    }

    @Test
    fun theBytesAreZeroedOnEveryRoadOfLettingGo() {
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
            val b = Bed()
            b.show(view(cells = emptyList()))
            val made = bytes()
            b.api.making = { ExportFile(NAME, made) }
            b.save()
            assertFalse(zeroed(made), what)
            go(b)
            b.seen()
            assertTrue(zeroed(made), what)
            assertEquals(emptyList(), b.api.saved, what)
            assertEquals(emptyList(), b.api.notSaved, what)
            b.crashes.none()
        }

        // A fault in the making hands nothing.
        val b = Bed()
        b.show(view(cells = emptyList()))
        b.api.making = { throw IllegalStateException("bed") }
        b.save()
        assertNull(b.taken())
        assertTrue(b.press(SAVE).enabled)
        assertEquals(emptyList(), b.api.notSaved)
    }

    @Test
    fun aLateFileIsNotHandedAndALateEndTellsNothing() {
        val late = listOf<Pair<String, (Bed) -> Unit>>(
            "closed" to { bed -> bed.api.view = null },
            "closed and opened again" to { bed ->
                bed.api.view = null
                assertNull(bed.m.exportOpeningNow())
                bed.api.view = view(cells = emptyList())
                assertNotNull(bed.m.exportOpeningNow())
            },
            "content gone" to { bed ->
                bed.api.gen++
                bed.seen()
            },
        )
        for ((what, go) in late) {
            val b = Bed()
            b.show(view(cells = emptyList()))
            val made = bytes()
            b.api.making = { ExportFile(NAME, made) }
            b.api.during = { go(b) }
            b.save()
            assertNull(b.taken(), what)
            assertTrue(zeroed(made), what)
            assertEquals(emptyList(), b.api.saved, what)
            assertEquals(emptyList(), b.api.notSaved, what)
            b.crashes.none()
        }

        val ends = listOf<Pair<String, (Bed) -> Unit>>(
            "closed" to { bed -> bed.actions.closeExport() },
            "closed by the engine and opened again" to { bed ->
                bed.show(null)
                bed.show(view(cells = emptyList()))
            },
            "lock" to { bed ->
                bed.lock()
                bed.unlock()
                bed.show(view(cells = emptyList()))
            },
            "new content" to { bed ->
                bed.api.gen++
                bed.seen()
                bed.show(view(cells = emptyList()))
            },
        )
        for ((what, go) in ends) {
            for (saved in listOf(true, false)) {
                val b = Bed()
                b.show(view(cells = emptyList()))
                b.api.making = { ExportFile(NAME, bytes()) }
                b.save()
                val file = assertNotNull(b.taken(), what)
                go(b)
                if (saved) file.saved("name-late") else file.notSaved()
                assertEquals(emptyList(), b.api.saved, what)
                assertEquals(emptyList(), b.api.notSaved, what)
                assertTrue(zeroed(file.bytes), what)
                b.crashes.none()
            }
        }
    }

    @Test
    fun everyIdIsTheVaultsOnceAndNoRowHoldsAByteOfTheFile() {
        val b = Bed()
        b.show(view(error = "error-a", done = "done-a"))
        val made = byteArrayOf(80, 81, 82, 83, 84, 85, 86, 87)
        b.api.making = { ExportFile(NAME, made) }
        b.save()
        val ids = b.ids()
        assertTrue(ids.all { it.startsWith("vault.") }, ids.toString())
        assertEquals(ids.distinct(), ids)
        val held = made.decodeToString()
        for (r in b.all()) {
            val texts = when (r) {
                is IphoneRow.Line -> listOf(r.text)
                is IphoneRow.Title -> listOf(r.text)
                is IphoneRow.Press -> listOf(r.label)
                is IphoneRow.Tick -> listOf(r.label)
                else -> emptyList()
            }
            for (t in texts) assertFalse(t.shown().contains(held), r.id)
        }
        assertNotNull(b.taken()).notSaved()
        assertEquals(0, b.api.backupCalls)
        b.crashes.none()
    }
}
