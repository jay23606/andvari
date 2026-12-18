package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.client.ImportHelp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/** [s] with [view] as the import it holds open, a stopped server where [stopped], and busy where [busy]. */
private fun sourceContentState(s: ContentState, view: CsvImportView?, stopped: Boolean, busy: Boolean): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = stopped || s.serverStopped, syncing = s.syncing, busy = busy || s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = view, exporting = s.exporting, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/** The vault's Import press and the page before the file is chosen, where a chosen file is handed to the engine. */
class IphoneImportSourceTest {
    /**
     * The fake, its content wrapped once per content: the wrapper's state holds [view] as its import, and its import of a
     * file records the array it was handed and what it held then, waits on [gate] where one is set, then throws where
     * [throwing] or answers [answer]. A new content (a lock, or [gen] moved) holds no import.
     */
    private class Api(val ends: Ends) : AppApi by ends {
        var view: CsvImportView? = null
        var stopped = false
        var busy = false
        var gate: CompletableDeferred<ActionResult>? = null
        var throwing = false
        var answer: ActionResult = ActionResult.Ok
        val handed = ArrayList<ByteArray>()
        val heldAtCall = ArrayList<List<Byte>>()
        var confirms = 0
        val vaultsAsked = ArrayList<String>()
        var gen = 0
        private var wrapped: Wrapped? = null
        private var wrappedGen = 0

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() {
                    val s = inner.state
                    return if (view == null && !stopped && !busy) s else sourceContentState(s, view, stopped, busy)
                }

            override suspend fun importCsv(bytes: ByteArray): ActionResult {
                handed += bytes
                heldAtCall += bytes.toList()
                val r = gate?.await() ?: answer
                if (throwing) throw IllegalStateException("bed")
                return r
            }

            override suspend fun confirmImport(): ActionResult {
                confirms++
                return ActionResult.Ok
            }

            override suspend fun setImportVault(vaultId: String): ActionResult {
                vaultsAsked += vaultId
                return ActionResult.Ok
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

    /** Delivers what the model launches only when the case says so, as the iPhone's main queue does, later. */
    private class Queue : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun drain() {
            var n = 0
            while (n < TASKS) {
                val t = tasks.removeFirstOrNull() ?: return
                t.run()
                n++
            }
            fail("the queue did not empty")
        }
    }

    private class Bed(queued: Boolean = false) {
        val crashes = Crashes()
        val queue: Queue? = if (queued) Queue() else null
        val scope = CoroutineScope((queue ?: Dispatchers.Unconfined) + CoroutineExceptionHandler { _, t -> crashes.seen += t })
        val ends = Ends(fake(FakeScene.VAULTS))
        val api = Api(ends)
        val m = IphoneTrustModel(api, scope, JOIN_BASE, { 0L }, { false }, {})
        val screens = IphoneScreens(m, scope, {})
        val actions = screens.actions
        val faultsSaid = ArrayList<WentWrong>()

        init {
            scope.launch { m.wentWrong.collect { if (it != null) faultsSaid += it } }
            seen()
        }

        fun drain() {
            queue?.drain()
        }

        fun seen() {
            m.onSnapshot(api.snapshot)
            drain()
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun page(): List<String> = ids().filter { it.startsWith(PAGE) }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id), id)
        fun back() = assertIs<IphoneRow.Back>(row(BACK), BACK).tap.press(emptyMap())

        fun open() {
            actions.openImportSource()
            drain()
            assertEquals(BACK, page().firstOrNull(), "the bed: the page stands")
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
        const val OPEN = "vault.import"
        const val PAGE = "vault.import.source."
        const val BACK = "vault.import.source.back"
        const val TITLE = "vault.import.source.title"
        const val SOURCES = "vault.import.source.sources"
        const val PLAIN = "vault.import.source.plainText"
        const val HELP = "vault.import.source.help"
        const val SAID = "vault.import.source.said"
        const val CHOOSE = "vault.import.source.choose"
        const val PLAN_TITLE = "vault.import.title"
        const val PRESS = "vault.settings.pages.import"
        const val TRASH_PRESS = "vault.settings.pages.trash"
        const val SETTINGS_TITLE = "vault.settings.title"
        const val SEARCH = "vault.search"
        const val LOCK = "vault.lock"

        /** How many presses a loop of a case makes at most. */
        const val BOUND = 8

        /** How many launched tasks the queue runs at most in one drain. */
        const val TASKS = 1000

        fun view() = CsvImportView(
            source = "source-a", vaultId = "v-one", vaultName = "name-held", vaultChoices = emptyList(), toImport = 3,
            counts = emptyList(), buckets = emptyList(), errors = emptyList(), note = null, progress = null, busy = false,
            error = null, retryable = true, done = null, kept = false,
        )

        fun placeholderOf(t: IphoneText): IphonePlaceholder? = (t as? IphoneText.Ph)?.placeholder
        fun plainOf(t: IphoneText): String? = (t as? IphoneText.Plain)?.text
        fun fresh(): ByteArray = byteArrayOf(4, 5, 6)
        fun zeros(b: ByteArray): Boolean = b.all { it == 0.toByte() }

        /** The help's rows as the page draws them while it is open: each source's label, its numbered steps, its note. */
        fun helpIds(): List<String> = ImportHelp.SOURCES.flatMapIndexed { n, s ->
            listOf("$HELP.$n") + s.steps.indices.map { i -> "$HELP.$n.$i" } + listOfNotNull(s.note?.let { "$HELP.$n.note" })
        }
    }

    @Test
    fun thePressStandsAfterTheTrashsInSettingsOnlyWhereTheVaultCanSaveAndOpensThePage() {
        val b = Bed()
        assertFalse(OPEN in b.ids(), "the list draws no import: ${b.ids()}")
        b.actions.openSettings()
        b.seen()
        val ids = b.ids()
        assertEquals(ids.indexOf(TRASH_PRESS) + 1, ids.indexOf(PRESS))
        assertEquals(IphonePlaceholder.IMPORT_CSV, placeholderOf(b.press(PRESS).label))
        assertTrue(b.press(PRESS).enabled)

        b.api.busy = true
        b.seen()
        assertFalse(b.press(PRESS).enabled)
        b.api.busy = false
        b.api.stopped = true
        b.seen()
        assertFalse(PRESS in b.ids())
        assertTrue(TRASH_PRESS in b.ids())
        b.api.stopped = false
        b.seen()

        b.press(PRESS).tap.press(emptyMap())
        b.drain()
        assertEquals(BACK, b.page().firstOrNull(), "the page stands over Settings")
        assertTrue(b.m.settingsOnShow(), "Settings held under the page")
        assertEquals(emptyList(), b.api.handed)
        b.back()
        b.seen()
        assertTrue(SETTINGS_TITLE in b.ids(), "Settings again: ${b.ids()}")
        assertIs<IphoneRow.Back>(b.row(IphoneVaultRows.SETTINGS_BACK)).tap.press(emptyMap())
        b.seen()
        assertTrue(SEARCH in b.ids(), "the list again: ${b.ids()}")

        b.open()
        assertEquals(emptyList(), b.api.handed)
        assertEquals(listOf(BACK, TITLE, SOURCES, PLAIN, HELP, CHOOSE), b.page())
        assertFalse(SEARCH in b.ids())
        assertEquals(LOCK, b.ids().last())
        assertEquals(IphonePlaceholder.IMPORT_CSV, placeholderOf(assertIs<IphoneRow.Title>(b.row(TITLE)).text))
        assertEquals(IphonePlaceholder.IMPORT_SOURCES, placeholderOf(b.line(SOURCES).text))
        assertEquals(IphoneLineLook.QUIET, b.line(SOURCES).look)
        assertEquals(IphonePlaceholder.IMPORT_PLAIN_TEXT, placeholderOf(b.line(PLAIN).text))
        assertEquals(IphoneLineLook.ERROR, b.line(PLAIN).look)
        assertEquals(IphonePlaceholder.IMPORT_HELP, placeholderOf(b.press(HELP).label))
        assertEquals(IphonePlaceholder.IMPORT_CHOOSE_FILE, placeholderOf(b.press(CHOOSE).label))
        assertTrue(b.press(CHOOSE).asksFile)

        b.press(HELP).tap.press(emptyMap())
        assertEquals(listOf(BACK, TITLE, SOURCES, PLAIN, HELP) + helpIds() + CHOOSE, b.page())
        assertEquals(IphonePlaceholder.IMPORT_HELP_HIDE, placeholderOf(b.press(HELP).label))
        ImportHelp.SOURCES.forEachIndexed { n, s ->
            assertEquals(s.label, plainOf(assertIs<IphoneRow.Title>(b.row("$HELP.$n")).text))
            s.steps.forEachIndexed { i, step -> assertEquals("${i + 1}. $step", plainOf(b.line("$HELP.$n.$i").text)) }
            s.note?.let { assertEquals(it, plainOf(b.line("$HELP.$n.note").text)) }
        }
        b.press(HELP).tap.press(emptyMap())
        assertEquals(listOf(BACK, TITLE, SOURCES, PLAIN, HELP, CHOOSE), b.page())

        b.press(HELP).tap.press(emptyMap())
        b.back()
        assertTrue(b.page().isEmpty())
        assertTrue(SEARCH in b.ids())
        b.open()
        assertEquals(listOf(BACK, TITLE, SOURCES, PLAIN, HELP, CHOOSE), b.page())
        assertEquals(emptyList(), b.api.handed)
        b.crashes.none()
    }

    @Test
    fun aChosenFileIsHandedOnceAndHoldsOnlyZerosAfterwards() {
        val b = Bed()
        b.open()
        val bytes = fresh()
        b.press(CHOOSE).tap.fileChosen("file-a.csv", bytes)
        b.seen()
        assertEquals(1, b.api.handed.size)
        assertSame(bytes, b.api.handed.single())
        assertEquals(listOf<Byte>(4, 5, 6), b.api.heldAtCall.single())
        assertTrue(zeros(bytes))
        // A done lets the page go: the plan's page while the import is open, then the list.
        assertTrue(b.page().isEmpty())
        b.api.view = view()
        b.seen()
        assertEquals(PLAN_TITLE, b.ids().first { it.startsWith("vault.import.") })
        assertTrue(b.page().isEmpty())
        b.api.view = null
        b.seen()
        assertTrue(b.page().isEmpty())
        assertTrue(SEARCH in b.ids())
        b.crashes.none()
    }

    @Test
    fun theEnginesAnswerIsSaidAsAndroidSaysIt() {
        val b = Bed()
        b.open()
        b.api.answer = ActionResult.Failed("engine-a")
        b.press(CHOOSE).tap.fileChosen("file-a.csv", fresh())
        assertEquals(listOf(BACK, TITLE, SOURCES, PLAIN, HELP, SAID, CHOOSE), b.page())
        assertEquals("engine-a", plainOf(b.line(SAID).text))
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
        assertFalse(b.press(CHOOSE).busy)

        b.api.answer = ActionResult.NotDone(null)
        b.press(CHOOSE).tap.fileChosen("file-a.csv", fresh())
        assertFalse(SAID in b.ids())
        assertEquals(BACK, b.page().first())

        b.api.answer = ActionResult.NotDone("engine-b")
        b.press(CHOOSE).tap.fileChosen("file-a.csv", fresh())
        assertEquals("engine-b", plainOf(b.line(SAID).text))

        // The line goes at the next choice, while its answer is awaited.
        val gate = CompletableDeferred<ActionResult>()
        b.api.gate = gate
        b.press(CHOOSE).tap.fileChosen("file-a.csv", fresh())
        assertFalse(SAID in b.ids())
        assertTrue(b.press(CHOOSE).busy)
        gate.complete(ActionResult.NotDone(""))
        assertFalse(SAID in b.ids())
        assertFalse(b.press(CHOOSE).busy)
        b.api.gate = null

        b.api.throwing = true
        val bytes = fresh()
        b.press(CHOOSE).tap.fileChosen("file-a.csv", bytes)
        b.seen()
        assertEquals(1, b.faultsSaid.size)
        assertFalse(SAID in b.ids())
        assertEquals(BACK, b.page().first())
        assertTrue(zeros(bytes))
        assertEquals(5, b.api.handed.size)
        b.crashes.none()
    }

    @Test
    fun tooLargeAndNotReadAreSaidAndAskNothing() {
        val b = Bed()
        b.open()
        assertEquals(CsvImport.MAX_BYTES.toLong(), b.press(CHOOSE).tap.fileRoom())
        b.press(CHOOSE).tap.fileTooLarge(CsvImport.MAX_BYTES.toLong() + 1)
        val large = assertIs<IphoneText.Ph>(b.line(SAID).text)
        assertEquals(IphonePlaceholder.IMPORT_TOO_LARGE, large.placeholder)
        assertEquals(listOf(IphoneItemRows.sizeText(CsvImport.MAX_BYTES.toLong())), large.args)
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
        assertFalse(b.press(CHOOSE).busy)

        b.press(CHOOSE).tap.fileNotRead()
        assertEquals(IphonePlaceholder.ATTACHMENT_NOT_READ, placeholderOf(b.line(SAID).text))
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
        assertFalse(b.press(CHOOSE).busy)
        assertEquals(emptyList(), b.api.handed)

        // The line goes with the page and does not come back at the next opening.
        b.back()
        b.open()
        assertFalse(SAID in b.ids())
        b.actions.importTooLarge()
        assertTrue(SAID in b.ids())
        b.lock()
        b.unlock()
        b.open()
        assertFalse(SAID in b.ids())
        b.actions.importNotRead()
        b.m.close()
        b.actions.importTooLarge()
        b.actions.importNotRead()
        assertEquals(emptyList(), b.api.handed)
        b.crashes.none()
    }

    @Test
    fun aFileChosenBeforeTheWorkStartsAsksNothingOnceThePageWent() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "back" to { b -> b.back() },
            "lock" to { b -> b.lock() },
            "content" to { b ->
                b.api.gen++
                b.seen()
            },
            "close" to { b -> b.m.close() },
        )
        for ((road, go) in roads) {
            val b = Bed(queued = true)
            b.open()
            val tapped = fresh()
            b.press(CHOOSE).tap.fileChosen("file-a.csv", tapped)
            val direct = fresh()
            val answers = ArrayList<ActionResult?>()
            b.actions.importCsv(direct) { answers += it }
            go(b)
            b.drain()
            assertEquals(emptyList(), b.api.handed, road)
            assertTrue(zeros(tapped), road)
            assertTrue(zeros(direct), road)
            assertEquals(listOf<ActionResult?>(null), answers, road)
            assertTrue(b.page().isEmpty(), road)
            if (road == "back" || road == "content") {
                b.open()
                assertFalse(b.press(CHOOSE).busy, road)
                assertFalse(SAID in b.ids(), road)
            }
            assertEquals(emptyList(), b.faultsSaid, road)
            b.crashes.none()
        }
    }

    @Test
    fun anAnswerAfterThePageWentSaysNothingAndLetsNothingGo() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "back" to { b ->
                b.back()
                b.open()
            },
            "lock" to { b ->
                b.lock()
                b.unlock()
                b.open()
            },
            "content" to { b ->
                b.api.gen++
                b.seen()
                b.open()
            },
        )
        val answers = listOf<Pair<String, (CompletableDeferred<ActionResult>, Api) -> Unit>>(
            "failed" to { g, _ -> g.complete(ActionResult.Failed("engine-a")) },
            "done" to { g, _ -> g.complete(ActionResult.Ok) },
            "fault" to { g, api ->
                api.throwing = true
                g.complete(ActionResult.Ok)
            },
        )
        for ((road, go) in roads) {
            for ((what, answer) in answers) {
                val b = Bed()
                b.open()
                val gate = CompletableDeferred<ActionResult>()
                b.api.gate = gate
                val bytes = fresh()
                val given = ArrayList<ActionResult?>()
                b.actions.importCsv(bytes) { given += it }
                assertEquals(1, b.api.handed.size, "$road, $what")
                go(b)
                answer(gate, b.api)
                b.seen()
                assertTrue(zeros(bytes), "$road, $what")
                assertEquals(1, given.size, "$road, $what: the run ended")
                assertEquals(BACK, b.page().firstOrNull(), "$road, $what: the new opening stands")
                assertFalse(SAID in b.ids(), "$road, $what")
                assertEquals(emptyList(), b.faultsSaid, "$road, $what")
                b.crashes.none()
            }
        }
    }

    @Test
    fun openingIsRefusedWhileAnotherPageStandsAndOnePageIsDrawnAtATime() {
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
        )
        for ((mark, go) in opens) {
            val b = Bed()
            go(b)
            b.seen()
            assertTrue(b.ids().any { it.startsWith(mark) }, "the bed: $mark")
            b.actions.openImportSource()
            b.seen()
            assertFalse(b.m.importSourceOnShow(), mark)
            assertTrue(b.page().isEmpty(), mark)
            b.crashes.none()
        }

        // Over Settings the page opens, inside Settings' sheet, as Settings' first section opens it.
        val s = Bed()
        s.actions.openSettings()
        s.seen()
        assertTrue(SETTINGS_TITLE in s.ids(), "the bed: Settings")
        s.actions.openImportSource()
        s.seen()
        assertTrue(s.m.importSourceOnShow(), "Settings: the page opens over it")
        assertEquals(BACK, s.page().first(), "Settings: the page drawn")
        assertFalse(SETTINGS_TITLE in s.ids(), "Settings: one page drawn")
        s.crashes.none()

        // Settings is refused over the page, which stays.
        val b = Bed()
        b.open()
        b.actions.openSettings()
        b.seen()
        assertFalse(SETTINGS_TITLE in b.ids(), "Settings refused")
        assertEquals(BACK, b.page().first(), "the page stays")

        // A second choice while the first is awaited asks nothing.
        val gate = CompletableDeferred<ActionResult>()
        b.api.gate = gate
        b.press(CHOOSE).tap.fileChosen("file-a.csv", fresh())
        val refused = ArrayList<ByteArray>()
        repeat(BOUND) {
            val again = fresh()
            refused += again
            val answers = ArrayList<ActionResult?>()
            b.actions.importCsv(again) { answers += it }
            assertEquals(listOf<ActionResult?>(null), answers)
            b.press(CHOOSE).tap.fileChosen("file-a.csv", fresh())
        }
        assertEquals(1, b.api.handed.size)
        assertTrue(refused.all { zeros(it) })
        gate.complete(ActionResult.Failed("engine-a"))
        assertEquals("engine-a", plainOf(b.line(SAID).text))
        b.crashes.none()
    }

    @Test
    fun theIdsAreUniqueAndTheRowsHoldOnlyTheEnginesAndTheHelpsOwnText() {
        val b = Bed()
        b.open()
        b.api.answer = ActionResult.Failed("engine-a")
        b.press(CHOOSE).tap.fileChosen("file-a.csv", fresh())
        b.press(HELP).tap.press(emptyMap())
        val all = b.all()
        assertEquals(all.map { it.id }.distinct(), all.map { it.id })
        assertTrue(b.ids().all { it.startsWith("vault.") }, b.ids().toString())
        val own = HashSet<String>()
        own += "engine-a"
        for (s in ImportHelp.SOURCES) {
            own += s.label
            s.steps.forEachIndexed { i, step -> own += "${i + 1}. $step" }
            s.note?.let { own += it }
        }
        val page = all.filter { it.id == OPEN || it.id.startsWith(PAGE) }
        assertTrue(page.size > helpIds().size)
        for (r in page) {
            val texts = when (r) {
                is IphoneRow.Line -> listOf(r.text)
                is IphoneRow.Title -> listOf(r.text)
                is IphoneRow.Press -> listOf(r.label)
                is IphoneRow.Back -> listOf(r.label)
                else -> emptyList()
            }
            for (t in texts) {
                val plain = plainOf(t) ?: continue
                assertTrue(plain in own, r.id)
            }
        }
        b.crashes.none()
    }
}
