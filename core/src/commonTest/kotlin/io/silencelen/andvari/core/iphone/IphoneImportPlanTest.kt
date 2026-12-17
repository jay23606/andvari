package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.ImportBucketView
import io.silencelen.andvari.core.app.ScanProgressView
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.SpaceCheck
import io.silencelen.andvari.core.app.content.SpaceFor
import io.silencelen.andvari.core.app.content.SpaceVerdict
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

/** [s] with [view] as the import it holds open, [space] as its check of space, and a stopped server where [stopped]. */
private fun importContentState(s: ContentState, view: CsvImportView?, space: SpaceCheck?, stopped: Boolean): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = stopped || s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = view, exporting = s.exporting, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = space ?: s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/** The iPhone draws the import the content holds open as a page of its own, first of all the vault's pages. */
class IphoneImportPlanTest {
    /**
     * The fake, its content wrapped once per content: the wrapper's state holds [view] as its import, and its import's
     * calls are counted, held on [gate] where one is set, or thrown where [throwing]. A new content (a lock, or [gen]
     * moved) holds no import, as the engine's import goes with its content.
     */
    private class Api(val ends: Ends) : AppApi by ends {
        var view: CsvImportView? = null
        var space: SpaceCheck? = null
        var stopped = false
        var gate: CompletableDeferred<ActionResult>? = null
        var throwing = false
        var confirms = 0
        val vaultsAsked = ArrayList<String>()
        var closes = 0
        var gen = 0
        private var wrapped: Wrapped? = null
        private var wrappedGen = 0

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() {
                    val s = inner.state
                    return if (view == null && space == null && !stopped) s else importContentState(s, view, space, stopped)
                }

            override suspend fun confirmImport(): ActionResult {
                confirms++
                if (throwing) throw IllegalStateException("bed")
                return gate?.await() ?: ActionResult.Ok
            }

            override suspend fun setImportVault(vaultId: String): ActionResult {
                vaultsAsked += vaultId
                if (throwing) throw IllegalStateException("bed")
                return gate?.await() ?: ActionResult.Ok
            }

            override fun closeImport() {
                closes++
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
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(row(id), id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id), id)

        fun show(v: CsvImportView?) {
            api.view = v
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
        const val ROOT = "vault.import."
        const val TITLE = "vault.import.title"
        const val SOURCE = "vault.import.source"
        const val NOTE = "vault.import.note"
        const val VAULT = "vault.import.vault"
        const val VAULT_NAME = "vault.import.vaultName"
        const val COUNT = "vault.import.count"
        const val COUNTS = "vault.import.counts"
        const val BUCKET = "vault.import.bucket"
        const val SPACE = "vault.import.space"
        const val ERRORS = "vault.import.errors"
        const val PROGRESS = "vault.import.progress"
        const val STOP = "vault.import.stop"
        const val DONE = "vault.import.done"
        const val RUN = "vault.import.run"
        const val CANCEL = "vault.import.cancel"
        const val CLOSE = "vault.import.close"
        const val LOCK = "vault.lock"
        const val SEARCH = "vault.search"

        /** How many presses a loop of a case makes at most. */
        const val BOUND = 8

        val first = VaultChoiceView("v-one", "name-one", true)
        val second = VaultChoiceView("v-two", "name-two", false)

        fun view(
            note: String? = null,
            choices: List<VaultChoiceView> = emptyList(),
            toImport: Int = 3,
            counts: List<String> = emptyList(),
            buckets: List<ImportBucketView> = emptyList(),
            errors: List<String> = emptyList(),
            progress: ScanProgressView? = null,
            busy: Boolean = false,
            error: String? = null,
            retryable: Boolean = true,
            done: String? = null,
            kept: Boolean = false,
        ) = CsvImportView(
            source = "source-a", vaultId = first.vaultId, vaultName = "name-held", vaultChoices = choices, toImport = toImport,
            counts = counts, buckets = buckets, errors = errors, note = note, progress = progress, busy = busy, error = error,
            retryable = retryable, done = done, kept = kept,
        )

        fun shortSpace(forWhat: SpaceFor = SpaceFor.CSV_IMPORT, verdict: SpaceVerdict = SpaceVerdict.NOT_ENOUGH) =
            SpaceCheck(verdict, forWhat, first.vaultId, emptyList(), CopyLine(CopyKey.SPACE_SHORT_BYTES, listOf("1", "2", "3")))

        fun placeholderOf(t: IphoneText): IphonePlaceholder? = (t as? IphoneText.Ph)?.placeholder
        fun plainOf(t: IphoneText): String? = (t as? IphoneText.Plain)?.text
    }

    @Test
    fun theRowsStandInTheOrderOfTheFullPlan() {
        val b = Bed()
        b.api.space = shortSpace()
        val buckets = listOf(ImportBucketView("bucket-a", 2, listOf("n-1", "n-2")), ImportBucketView("bucket-b", 4, emptyList()))
        b.show(
            view(
                note = "note-a", choices = listOf(first, second), counts = listOf("count-a", "count-b"), buckets = buckets,
                errors = listOf("error-a", "error-b"), progress = ScanProgressView(1, 3),
            ),
        )
        assertEquals(
            listOf(
                TITLE, SOURCE, NOTE, "$VAULT.v-one", "$VAULT.v-two", COUNT, "$COUNTS.0", "$COUNTS.1",
                "$BUCKET.0", "$BUCKET.0.names", "$BUCKET.1", SPACE, "$ERRORS.0", "$ERRORS.1", PROGRESS, RUN, CANCEL,
            ),
            b.page(),
        )
        assertEquals(IphoneLineLook.ERROR, b.line(NOTE).look)
        assertEquals(IphoneLineLook.ERROR, b.line(SPACE).look)
        assertEquals(IphoneLineLook.ERROR, b.line("$ERRORS.1").look)
        assertEquals("bucket-a (2)", plainOf(b.line("$BUCKET.0").text))
        assertEquals("n-1, n-2", plainOf(b.line("$BUCKET.0.names").text))
        assertEquals("bucket-b (4)", plainOf(b.line("$BUCKET.1").text))
        val count = assertIs<IphoneText.Ph>(b.line(COUNT).text)
        assertEquals(IphonePlaceholder.IMPORT_COUNT, count.placeholder)
        assertEquals(listOf("3"), count.args)
        val progress = assertIs<IphoneText.Ph>(b.line(PROGRESS).text)
        assertEquals(IphonePlaceholder.IMPORT_PROGRESS, progress.placeholder)
        assertEquals(listOf("1", "3"), progress.args)
        assertTrue(b.pick("$VAULT.v-one").chosen)
        assertFalse(b.pick("$VAULT.v-two").chosen)
        assertEquals(LOCK, b.ids().last())
        b.crashes.none()
    }

    @Test
    fun aPlanWithNoChoiceSaysTheVaultsNameAndNothingElseOptional() {
        val b = Bed()
        b.api.space = shortSpace(forWhat = SpaceFor.MOVE_OR_COPY)
        b.show(view())
        assertEquals(listOf(TITLE, SOURCE, VAULT_NAME, COUNT, RUN, CANCEL), b.page())
        assertEquals("name-held", plainOf(b.line(VAULT_NAME).text))
        assertEquals(IphonePlaceholder.IMPORT_CSV, placeholderOf(assertIs<IphoneRow.Title>(b.row(TITLE)).text))
        b.api.space = shortSpace(verdict = SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES)
        b.seen()
        assertFalse(SPACE in b.ids())
        b.crashes.none()
    }

    @Test
    fun theImportsPageStandsFirstAndThePageBeforeComesBack() {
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
            "vault.settings.title" to { b -> b.actions.openSettings() },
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
    }

    @Test
    fun thePressesFollowTheViewsState() {
        val b = Bed()
        b.show(view())
        assertEquals(IphonePlaceholder.IMPORT_CONFIRM, placeholderOf(b.press(RUN).label))
        assertTrue(b.press(RUN).enabled)
        assertTrue(b.press(CANCEL).enabled)
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), b.press(CANCEL).label.shown())

        b.show(view(busy = true, progress = ScanProgressView(1, 2)))
        assertFalse(b.press(RUN).enabled)
        assertFalse(b.press(CANCEL).enabled)

        b.show(view(error = "stop-a", retryable = true))
        assertEquals(IphonePlaceholder.TRY_AGAIN, placeholderOf(b.press(RUN).label))
        assertTrue(b.press(RUN).enabled)
        assertTrue(CANCEL in b.ids())
        assertFalse(CLOSE in b.ids())

        val onlyClose = listOf(view(error = "stop-a", retryable = false), view(error = "stop-a", kept = true), view(done = "done-a"))
        for (v in onlyClose) {
            b.show(v)
            assertEquals(listOf(CLOSE), b.page().filter { it == RUN || it == CANCEL || it == CLOSE })
            assertEquals(IphonePlaceholder.CLOSE, placeholderOf(b.press(CLOSE).label))
            assertTrue(b.press(CLOSE).enabled)
        }

        b.show(view(toImport = 0))
        assertFalse(b.press(RUN).enabled)
        assertTrue(b.press(CANCEL).enabled)

        b.api.stopped = true
        b.show(view())
        assertFalse(b.press(RUN).enabled)
        b.crashes.none()
    }

    @Test
    fun eachPressAsksTheEngineOnceAndASecondAsksNothingWhileOneIsAwaited() {
        val b = Bed()
        b.show(view(choices = listOf(first, second)))
        val gate = CompletableDeferred<ActionResult>()
        b.api.gate = gate
        b.press(RUN).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.confirms)
        repeat(BOUND) {
            b.press(RUN).tap.press(emptyMap())
            b.actions.confirmImport {}
            b.actions.setImportVault(second.vaultId) {}
        }
        b.seen()
        assertEquals(1, b.api.confirms)
        assertEquals(emptyList(), b.api.vaultsAsked)
        gate.complete(ActionResult.Failed("engine-a"))
        b.seen()
        assertEquals(TITLE, b.page().first())

        val vaultGate = CompletableDeferred<ActionResult>()
        b.api.gate = vaultGate
        b.pick("$VAULT.v-two").tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(second.vaultId), b.api.vaultsAsked)
        repeat(BOUND) {
            b.pick("$VAULT.v-two").tap.press(emptyMap())
            b.actions.setImportVault(first.vaultId) {}
            b.actions.confirmImport {}
        }
        assertEquals(listOf(second.vaultId), b.api.vaultsAsked)
        assertEquals(1, b.api.confirms)
        vaultGate.complete(ActionResult.Ok)
        b.api.gate = null

        b.press(CANCEL).tap.press(emptyMap())
        assertEquals(1, b.api.closes)
        b.crashes.none()
    }

    @Test
    fun aDirectRunTheViewDoesNotOfferAsksNothing() {
        val cases = listOf(
            "done" to view(done = "done-a"),
            "kept" to view(error = "stop-a", kept = true),
            "stopped without retry" to view(error = "stop-a", retryable = false),
            "empty" to view(toImport = 0),
            "busy" to view(busy = true),
        )
        for ((what, v) in cases) {
            val b = Bed()
            b.show(v)
            val answers = ArrayList<ActionResult?>()
            b.actions.confirmImport { answers += it }
            assertEquals(0, b.api.confirms, what)
            assertEquals(listOf<ActionResult?>(null), answers, what)
            b.crashes.none()
        }
    }

    @Test
    fun aDirectVaultChoiceTheViewDoesNotOfferOrWhileBusyAsksNothing() {
        val b = Bed()
        b.show(view(choices = listOf(first, second)))
        val answers = ArrayList<ActionResult?>()
        b.actions.setImportVault("v-none") { answers += it }
        b.show(view(choices = listOf(first, second), busy = true))
        b.actions.setImportVault(second.vaultId) { answers += it }
        assertEquals(emptyList(), b.api.vaultsAsked)
        assertEquals(listOf<ActionResult?>(null, null), answers)
        b.crashes.none()
    }

    @Test
    fun aContainedFaultIsSaidOnce() {
        val b = Bed()
        b.show(view())
        b.api.throwing = true
        b.press(RUN).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.confirms)
        assertEquals(1, b.faultsSaid.size)
        assertEquals(TITLE, b.page().first())
        b.crashes.none()
    }

    @Test
    fun theStopIsAnErrorOnlyWhereTheImportWasNotKept() {
        val b = Bed()
        b.show(view(error = "stop-a", retryable = false))
        assertEquals(IphoneLineLook.ERROR, b.line(STOP).look)
        b.show(view(error = "stop-a", kept = true))
        assertEquals(IphoneLineLook.PLAIN, b.line(STOP).look)
        assertEquals("stop-a", plainOf(b.line(STOP).text))
        b.show(view(done = "done-a"))
        assertEquals("done-a", plainOf(b.line(DONE).text))
        b.crashes.none()
    }

    @Test
    fun aLockOrANewContentTakesThePageAndItsKeptTapsAskNothing() {
        val b = Bed()
        b.show(view(choices = listOf(first, second)))
        val run = b.press(RUN).tap
        val cancel = b.press(CANCEL).tap
        val choice = b.pick("$VAULT.v-two").tap
        b.lock()
        b.unlock()
        assertTrue(b.page().isEmpty())
        run.press(emptyMap())
        cancel.press(emptyMap())
        choice.press(emptyMap())
        b.actions.confirmImport {}
        b.actions.setImportVault(second.vaultId) {}
        b.actions.closeImport()
        assertEquals(0, b.api.confirms)
        assertEquals(emptyList(), b.api.vaultsAsked)
        assertEquals(0, b.api.closes)

        b.show(view(choices = listOf(first, second)))
        val run2 = b.press(RUN).tap
        val cancel2 = b.press(CANCEL).tap
        val choice2 = b.pick("$VAULT.v-two").tap
        b.api.gen++
        b.seen()
        assertTrue(b.page().isEmpty())
        run2.press(emptyMap())
        cancel2.press(emptyMap())
        choice2.press(emptyMap())
        assertEquals(0, b.api.confirms)
        assertEquals(emptyList(), b.api.vaultsAsked)
        assertEquals(0, b.api.closes)
        b.crashes.none()
    }

    @Test
    fun theIdsAreUniqueAndTheRowsHoldOnlyTheViewsOwnText() {
        val b = Bed()
        b.api.space = shortSpace()
        val twin = VaultChoiceView("v-three", first.name, false)
        val v = view(
            note = "note-a", choices = listOf(first, twin), counts = listOf("count-a"), buckets = listOf(ImportBucketView("bucket-a", 1, listOf("n-1"))),
            errors = listOf("error-a"), progress = ScanProgressView(0, 1), error = "stop-a",
        )
        b.show(v)
        val page = b.all().filter { it.id.startsWith(ROOT) }
        assertEquals(page.map { it.id }.distinct(), page.map { it.id })
        assertTrue(b.ids().all { it.startsWith("vault.") }, b.ids().toString())
        val own = setOf(
            "source-a", "note-a", "count-a", "bucket-a (1)", "n-1", "error-a", "stop-a", first.name,
            IphoneText.of(CopyKey.CANCEL).shown(), IphoneSentences.line(assertNotNull(b.api.space?.line)).shown(),
        )
        for (r in page) {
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
        b.crashes.none()
    }
}
