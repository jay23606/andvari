package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.ImportBucketView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** [s] with [export] as its open export, [import] as its open import, and busy where [busy]. */
private fun exportContentState(s: ContentState, export: ExportView?, import: CsvImportView?, busy: Boolean): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = busy || s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = import ?: s.csvImport, exporting = export, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/** Settings' section Vault backup and the page of an open export, up to its choices. */
class IphoneExportPageTest {
    /**
     * The fake, its content wrapped once per content: the wrapper's state holds [view] as its export, and its export's
     * calls are counted, held on [gate] where one is set, or thrown where [throwing]. A new content (a lock, or [gen]
     * moved) holds no export, as the engine's export goes with its content.
     */
    private class Api(val ends: Ends) : AppApi by ends {
        var view: ExportView? = null
        var importView: CsvImportView? = null
        var busy = false
        var gate: CompletableDeferred<ActionResult>? = null
        var throwing = false
        val kinds = ArrayList<ExportKind>()
        val vaultCalls = ArrayList<Pair<String, Boolean>>()
        var closes = 0
        var fileCalls = 0
        var gen = 0
        private var wrapped: Wrapped? = null
        private var wrappedGen = 0

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() {
                    val s = inner.state
                    return if (view == null && importView == null && !busy) s else exportContentState(s, view, importView, busy)
                }

            override suspend fun openExport(kind: ExportKind): ActionResult {
                kinds += kind
                if (throwing) throw IllegalStateException("bed")
                return gate?.await() ?: ActionResult.Ok
            }

            override fun setExportVault(vaultId: String, included: Boolean) {
                vaultCalls += vaultId to included
            }

            override fun closeExport() {
                closes++
            }

            override fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? {
                fileCalls++
                return null
            }

            override suspend fun backupFile(passphrase: String, confirm: String): ExportFile? {
                fileCalls++
                return null
            }

            override suspend fun backupFileChars(passphrase: CharArray, confirm: CharArray): ExportFile? {
                fileCalls++
                return null
            }

            override fun exportSaved(fileName: String, folder: String) {
                fileCalls++
            }

            override fun exportNotSaved(written: Boolean) {
                fileCalls++
            }

            override fun setExportAttachments(include: Boolean) {
                fileCalls++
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
        val faultsSaid = ArrayList<WentWrong>()

        init {
            crashes.scope.launch { m.wentWrong.collect { if (it != null) faultsSaid += it } }
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun page(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun section(): List<String> = ids().filter { it.startsWith(SECTION) }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(row(id), id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id), id)

        fun show(v: ExportView?) {
            api.view = v
            seen()
        }

        fun settings() {
            actions.openSettings()
            seen()
            assertTrue(SETTINGS_TITLE in ids(), "the bed: Settings")
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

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
        const val SETTINGS_TITLE = "vault.settings.title"
        const val SECTION = "vault.settings.backup."
        const val SECTION_TITLE = "vault.settings.backup.title"
        const val SAID = "vault.settings.backup.said"
        const val BACKUP = "vault.settings.backup.backup"
        const val CSV = "vault.settings.backup.csv"
        const val ROOT = "vault.export."
        const val TITLE = "vault.export.title"
        const val NOTE = "vault.export.note"
        const val VAULT = "vault.export.vault"
        const val COUNT = "vault.export.count"
        const val WARNING = "vault.export.warning"
        const val FILES = "vault.export.files"
        const val PASSPHRASE = "vault.export.passphrase"
        const val PASSPHRASE_AGAIN = "vault.export.passphrase.again"
        const val SAVE = "vault.export.save"
        const val ERROR = "vault.export.error"
        const val DONE = "vault.export.done"
        const val WORKING = "vault.export.working"
        const val CANCEL = "vault.export.cancel"
        const val LOCK = "vault.lock"
        const val SEARCH = "vault.search"

        /** How many presses a loop of a case makes at most. */
        const val BOUND = 8

        val personal = ExportVaultView("v-one", "name-one", true, 2, true)
        val shared = ExportVaultView("v-two", "name-two", false, 5, false)

        fun view(
            kind: ExportKind = ExportKind.CSV,
            vaults: List<ExportVaultView> = listOf(personal, shared),
            note: String? = null,
            count: Int = 3,
            warnings: List<ImportBucketView> = emptyList(),
            busy: Boolean = false,
            error: String? = null,
            done: String? = null,
        ) = ExportView(
            kind = kind, vaults = vaults, offlineNote = note, count = count, warnings = warnings, formulaCells = listOf("cell-a"),
            includeAttachments = false, attachmentBytes = 0L, attachmentsLeftOut = emptyList(), busy = busy, error = error, done = done,
        )

        fun importView() = CsvImportView(
            source = "source-a", vaultId = "v-one", vaultName = "name-held", vaultChoices = emptyList(), toImport = 1,
            counts = emptyList(), buckets = emptyList(), errors = emptyList(), note = null, progress = null, busy = false, error = null,
            retryable = true, done = null, kept = false,
        )

        fun placeholderOf(t: IphoneText): IphonePlaceholder? = (t as? IphoneText.Ph)?.placeholder
        fun plainOf(t: IphoneText): String? = (t as? IphoneText.Plain)?.text
    }

    @Test
    fun theSectionStandsBeforeTheLockAndItsPressesFollowTheState() {
        val b = Bed()
        b.settings()
        assertEquals(listOf(SECTION_TITLE, BACKUP, CSV), b.section())
        val ids = b.ids()
        assertEquals(ids.indexOf(IphoneAutofillRows.TITLE) - 1, ids.indexOf(CSV))
        assertTrue(ids.indexOf(CSV) < ids.indexOf(IphoneQuickUnlockRows.TITLE))
        assertTrue(ids.indexOf(CSV) < ids.indexOf(IphoneVaultRows.SETTINGS_LOCK))
        assertEquals(ids.indexOf(BACKUP) + 1, ids.indexOf(CSV))
        assertEquals(IphonePlaceholder.VAULT_BACKUP, placeholderOf(assertIs<IphoneRow.Title>(b.row(SECTION_TITLE)).text))
        assertEquals(IphonePlaceholder.EXPORT_BACKUP, placeholderOf(b.press(BACKUP).label))
        assertEquals(IphonePlaceholder.EXPORT_CSV, placeholderOf(b.press(CSV).label))
        assertEquals(IphonePressStyle.QUIET, b.press(BACKUP).style)
        assertEquals(IphonePressStyle.QUIET, b.press(CSV).style)
        assertEquals("square.and.arrow.up", b.press(BACKUP).symbol)
        assertEquals(null, b.press(CSV).symbol)
        assertTrue(b.press(BACKUP).enabled)
        assertTrue(b.press(CSV).enabled)

        b.api.busy = true
        b.seen()
        assertFalse(b.press(BACKUP).enabled)
        assertFalse(b.press(CSV).enabled)
        b.api.busy = false
        b.seen()

        val plain = assertNotNull(b.m.contentState.value)
        assertTrue(IphoneVaultRows.backupEnabled(false, plain))
        assertFalse(IphoneVaultRows.backupEnabled(true, plain))
        assertFalse(IphoneVaultRows.backupEnabled(false, exportContentState(plain, view(), null, false)))
        assertFalse(IphoneVaultRows.backupEnabled(false, exportContentState(plain, null, null, true)))
        b.crashes.none()
    }

    @Test
    fun eachPressAsksOnceWithItsKindAndASecondAsksNothingWhileOneIsAwaited() {
        val b = Bed()
        b.settings()
        val gate = CompletableDeferred<ActionResult>()
        b.api.gate = gate
        val kept = b.press(CSV).tap
        b.tap(BACKUP)
        assertEquals(listOf(ExportKind.BACKUP), b.api.kinds)
        repeat(BOUND) {
            b.press(BACKUP).tap.press(emptyMap())
            b.press(CSV).tap.press(emptyMap())
            kept.press(emptyMap())
            b.actions.openExport(ExportKind.CSV) {}
        }
        b.seen()
        assertEquals(listOf(ExportKind.BACKUP), b.api.kinds)

        // An answer lets the mark go.
        gate.complete(ActionResult.Ok)
        b.seen()
        b.api.gate = null
        b.tap(CSV)
        assertEquals(listOf(ExportKind.BACKUP, ExportKind.CSV), b.api.kinds)

        // A fault lets it go, and is said once.
        b.api.throwing = true
        b.tap(CSV)
        assertEquals(1, b.faultsSaid.size)
        b.api.throwing = false
        b.tap(BACKUP)
        assertEquals(4, b.api.kinds.size)

        // A lock lets it go.
        val held = CompletableDeferred<ActionResult>()
        b.api.gate = held
        b.tap(BACKUP)
        assertEquals(5, b.api.kinds.size)
        b.lock()
        b.unlock()
        b.settings()
        b.tap(BACKUP)
        assertEquals(6, b.api.kinds.size)

        // A new content lets it go.
        b.api.gen++
        b.seen()
        b.settings()
        b.tap(CSV)
        assertEquals(7, b.api.kinds.size)
        held.complete(ActionResult.Ok)
        b.seen()
        b.crashes.none()
    }

    @Test
    fun theAnswerStandsInTheSectionForThisOpeningOnly() {
        val b = Bed()
        b.settings()
        b.api.gate = CompletableDeferred<ActionResult>().also { it.complete(ActionResult.Failed("engine-a")) }
        b.tap(CSV)
        assertEquals(listOf(SECTION_TITLE, SAID, BACKUP, CSV), b.section())
        assertEquals("engine-a", plainOf(b.line(SAID).text))
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
        b.api.gate = null
        b.tap(CSV)
        assertFalse(SAID in b.ids())

        b.api.gate = CompletableDeferred<ActionResult>().also { it.complete(ActionResult.NotDone("engine-b")) }
        b.tap(BACKUP)
        assertEquals("engine-b", plainOf(b.line(SAID).text))
        b.actions.closeSettings()
        b.seen()
        b.settings()
        assertFalse(SAID in b.ids())

        val ways = listOf<Pair<String, (Bed) -> Unit>>(
            "back" to { bed -> bed.actions.closeSettings() },
            "lock" to { bed ->
                bed.lock()
                bed.unlock()
            },
            "new content" to { bed -> bed.api.gen++ },
        )
        for ((what, go) in ways) {
            val late = CompletableDeferred<ActionResult>()
            b.api.gate = late
            b.tap(CSV)
            go(b)
            b.seen()
            late.complete(ActionResult.Failed("engine-late"))
            b.seen()
            b.settings()
            assertFalse(SAID in b.ids(), what)
            b.api.gate = null
        }
        b.crashes.none()
    }

    @Test
    fun thePageHoldsTheViewsRowsInOrder() {
        val b = Bed()
        val warnings = listOf(ImportBucketView("bucket-a", 2, listOf("n-1", "n-2")), ImportBucketView("bucket-b", 4, emptyList()))
        b.show(view(note = "note-a", warnings = warnings, error = "error-a"))
        assertEquals(
            listOf(TITLE, NOTE, "$VAULT.v-one", "$VAULT.v-two", COUNT, "$WARNING.0", "$WARNING.0.names", "$WARNING.1", "$ROOT" + "cell.0", "$ROOT" + "ack", "$ROOT" + "plain", "$ROOT" + "plain.ack", ERROR, "$ROOT" + "save", CANCEL),
            b.page(),
        )
        assertEquals(LOCK, b.ids().last())
        assertEquals(IphonePlaceholder.EXPORT_CSV, placeholderOf(assertIs<IphoneRow.Title>(b.row(TITLE)).text))
        assertEquals("note-a", plainOf(b.line(NOTE).text))
        assertEquals("bucket-a (2)", plainOf(b.line("$WARNING.0").text))
        assertEquals("n-1, n-2", plainOf(b.line("$WARNING.0.names").text))
        assertEquals(IphoneLineLook.QUIET, b.line("$WARNING.0.names").look)
        assertEquals("bucket-b (4)", plainOf(b.line("$WARNING.1").text))
        assertEquals(IphoneLineLook.ERROR, b.line(ERROR).look)
        val count = assertIs<IphoneText.Ph>(b.line(COUNT).text)
        assertEquals(IphonePlaceholder.EXPORT_COUNT, count.placeholder)
        assertEquals(listOf("3"), count.args)
        assertEquals("name-one (2)", plainOf(b.pick("$VAULT.v-one").label))
        assertTrue(b.pick("$VAULT.v-one").chosen)
        assertFalse(b.pick("$VAULT.v-two").chosen)
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), b.press(CANCEL).label.shown())
        assertTrue(b.press(CANCEL).enabled)

        b.show(view(kind = ExportKind.BACKUP, vaults = listOf(personal), count = 1, busy = true, done = "done-a"))
        assertEquals(listOf(TITLE, "$VAULT.v-one", COUNT, FILES, PASSPHRASE, PASSPHRASE_AGAIN, DONE, WORKING, SAVE, CANCEL), b.page())
        assertEquals(IphonePlaceholder.EXPORT_BACKUP, placeholderOf(assertIs<IphoneRow.Title>(b.row(TITLE)).text))
        assertEquals(IphonePlaceholder.EXPORT_COUNT_ONE, placeholderOf(b.line(COUNT).text))
        assertEquals("done-a", plainOf(b.line(DONE).text))
        assertEquals(IphoneLineLook.PLAIN, b.line(DONE).look)
        assertEquals(IphonePlaceholder.WORKING, placeholderOf(b.line(WORKING).text))
        assertFalse(b.press(CANCEL).enabled)
        b.press(CANCEL).tap.press(emptyMap())
        b.actions.closeExport()
        assertEquals(0, b.api.closes)

        b.show(view())
        b.press(CANCEL).tap.press(emptyMap())
        assertEquals(1, b.api.closes)
        b.crashes.none()
    }

    @Test
    fun thePageStandsAfterAnImportAndBeforeEveryOtherPage() {
        val opens = listOf<Pair<String, (Bed) -> Unit>>(
            "vault.item." to { b ->
                assertNotNull(b.ends.fake.fakeContent).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "item-a", "x")
                b.seen()
                b.actions.openItem(assertNotNull(b.m.contentState.value).items.single().itemId)
            },
            "vault.item.new" to { b ->
                b.actions.openAddingItem("login")
            },
            "vault.trash.title" to { b -> b.actions.openTrash {} },
            "vault.health." to { b -> b.actions.openHealth() },
            SETTINGS_TITLE to { b -> b.actions.openSettings() },
            "vault.import.source.title" to { b -> b.actions.openImportSource() },
        )
        for ((mark, go) in opens) {
            val b = Bed()
            go(b)
            b.seen()
            assertTrue(b.ids().any { it.startsWith(mark) }, "the bed: $mark")
            b.show(view())
            assertEquals(TITLE, b.page().first(), mark)
            assertFalse(b.ids().any { it.startsWith(mark) }, mark)
            assertFalse(SEARCH in b.ids(), mark)
            b.show(null)
            assertTrue(b.ids().any { it.startsWith(mark) }, "back: $mark")
            assertTrue(b.page().isEmpty(), mark)
            b.crashes.none()
        }
        val b = Bed()
        b.api.importView = importView()
        b.show(view())
        assertTrue("vault.import.title" in b.ids())
        assertTrue(b.page().isEmpty())
        b.api.importView = null
        b.seen()
        assertEquals(TITLE, b.page().first())
        b.crashes.none()
    }

    @Test
    fun aVaultsChoiceAsksForExactlyThatVault() {
        val b = Bed()
        b.show(view())
        assertFalse(b.pick("$VAULT.v-one").enabled)
        assertTrue(b.pick("$VAULT.v-two").enabled)
        b.pick("$VAULT.v-two").tap.press(emptyMap())
        b.pick("$VAULT.v-one").tap.press(emptyMap())
        b.actions.setExportVault(personal.vaultId, false)
        b.actions.setExportVault("v-none", true)
        assertEquals(listOf(shared.vaultId to true), b.api.vaultCalls)

        b.show(view(vaults = listOf(personal, ExportVaultView("v-two", "name-two", false, 5, true))))
        b.pick("$VAULT.v-two").tap.press(emptyMap())
        assertEquals(listOf(shared.vaultId to true, shared.vaultId to false), b.api.vaultCalls)

        b.show(view(busy = true))
        assertFalse(b.pick("$VAULT.v-two").enabled)
        b.actions.setExportVault(shared.vaultId, true)
        assertEquals(2, b.api.vaultCalls.size)

        val dot = ExportVaultView("v.x", "name-dot", false, 1, false)
        val under = ExportVaultView("v_x", "name-under", false, 1, false)
        val name = "name" + Char(0x202E) + "a\nb"
        val odd = ExportVaultView("v-odd", name, false, 2, false)
        b.show(view(vaults = listOf(personal, dot, under, odd)))
        val picks = b.all().filterIsInstance<IphoneRow.Pick>().filter { it.id.startsWith(VAULT) }
        assertEquals(4, picks.map { it.id }.distinct().size)
        val oddPick = b.all().filterIsInstance<IphoneRow.Pick>().single { it.id == "$VAULT.v-odd" }
        assertEquals("$name (2)", plainOf(oddPick.label))
        val dotPick = picks.single { plainOf(it.label) == "name-dot (1)" }
        dotPick.tap.press(emptyMap())
        assertEquals(dot.vaultId to true, b.api.vaultCalls.last())
        b.crashes.none()
    }

    @Test
    fun theIdsAreUniqueAndTheRowsHoldOnlyTheViewsOwnText() {
        val b = Bed()
        b.settings()
        b.api.gate = CompletableDeferred<ActionResult>().also { it.complete(ActionResult.Failed("engine-a")) }
        b.tap(CSV)
        val sectionRows = b.all().filter { it.id.startsWith(SECTION) }
        b.show(view(note = "note-a", warnings = listOf(ImportBucketView("bucket-a", 1, listOf("n-1"))), error = "error-a", done = "done-a", busy = true))
        val page = b.all().filter { it.id.startsWith(ROOT) }
        assertEquals(page.map { it.id }.distinct(), page.map { it.id })
        assertTrue(b.ids().all { it.startsWith("vault.") }, b.ids().toString())
        assertEquals(b.ids().distinct(), b.ids())
        val own = setOf(
            "engine-a", "note-a", "bucket-a (1)", "n-1", "error-a", "done-a", "name-one (2)", "name-two (5)", "cell-a",
            IphoneText.of(CopyKey.CANCEL).shown(), ExportCopy.CSV_PLAIN_WARNING,
        )
        for (r in sectionRows + page) {
            val texts = when (r) {
                is IphoneRow.Line -> listOf(r.text)
                is IphoneRow.Title -> listOf(r.text)
                is IphoneRow.Press -> listOf(r.label)
                is IphoneRow.Pick -> listOfNotNull(r.label, r.detail)
                else -> emptyList()
            }
            for (t in texts) {
                val plain = plainOf(t) ?: continue
                assertTrue(plain in own, r.id)
            }
        }
        b.press(CANCEL).tap.press(emptyMap())
        b.show(view())
        b.press(CANCEL).tap.press(emptyMap())
        b.pick("$VAULT.v-two").tap.press(emptyMap())
        assertEquals(0, b.api.fileCalls)
        b.crashes.none()
    }
}
