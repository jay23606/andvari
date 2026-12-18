package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionBlockerKind
import io.silencelen.andvari.core.app.DeletionBlockerRow
import io.silencelen.andvari.core.app.DeletionPlan
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings' card Delete account, open: the typed confirmation, the delete press, what it asks and when it asks nothing. */
class IphoneDeletionConfirmTest {
    /** The engine's account settings: every deletion asked is kept with what it was handed; it can hold, answer or fail. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        val asked = ArrayList<List<Any?>>()
        var closes = 0
        var gate: CompletableDeferred<DeletionResult>? = null
        var answer: DeletionResult = DeletionResult.WRONG_PASSWORD
        var fault = false

        override fun closeDeletion() {
            closes++
            inner.closeDeletion()
        }

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            asked += listOf(screen, typedEmail, password, code)
            if (fault) throw IllegalStateException("fault-a")
            gate?.let { return it.await() }
            return answer
        }
    }

    /** The fake, whose snapshot and content can say busy and whose content can be handed as a new instance. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var stateBusy = false
        val counted = Counted(fake.settings)
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
        }

        override val settings: AccountSettingsApi get() = counted

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(list: IphoneRowList = screens.rows): List<String> = ids(list).filter { it.startsWith(ROOT) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun input(id: String): IphoneRow.Input = assertIs<IphoneRow.Input>(all().single { it.id == id }, id)
        fun back(): IphoneRow.Back = assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun screen(): DeletionScreen = assertNotNull(assertNotNull(api.snapshot.account).deletion, "the bed: the card is open")
        fun address(): String = screen().email
        fun session() = assertNotNull(api.fake.session, "the bed: a session")

        fun publish() {
            api.fake.publish()
            seen()
        }

        /** Settings on show and the card open, its plan in. */
        fun openCard() {
            screens.actions.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
            // The scene's shared vaults stand in the way; marked as going, they no longer do.
            for (v in session().account.vaults) v.purgeAtMs = 1L
            session().account.isOperator = false
            tap(OPEN)
            assertTrue(assertNotNull(screen().plan, "the bed: the plan").canProceed, "the bed: no blocker")
            known = address()
        }

        fun needCode() {
            session().account.twoStepCode = CODE_SAMPLE
            publish()
        }

        /** What the press sends: the address, the word and, while its field is drawn, the code. */
        fun typed(email: String = address(), word: String = WORD_SAMPLE): Map<String, String> {
            val out = mutableMapOf(ADDRESS to email, MASTER to word)
            if (CODE in card()) out[CODE] = CODE_SAMPLE
            return out
        }

        fun delete(typed: Map<String, String> = typed()) {
            press(DELETE).tap.press(typed)
            seen()
        }

        /** The account's address, read when the card was last opened: it serves while the card is closed too. */
        var known = ""

        fun direct(email: String = known, code: String? = null) {
            screens.actions.deleteAccount(email, WORD_SAMPLE, code) {}
            seen()
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun built(screen: DeletionScreen?, said: IphoneText? = null, codeAsked: Boolean = false): List<IphoneRow> =
            IphoneDeletionRows.card(IphoneForm(m, null, {}, {}), screen, false, false, false, said, screens.actions, false, codeAsked)

        /** No row of the page and no said line holds what was typed into the hidden fields. */
        fun nothingTypedShown() {
            val texts = ArrayList<String>()
            for (r in all()) {
                texts += r.id
                when (r) {
                    is IphoneRow.Line -> texts += r.text.shown()
                    is IphoneRow.Title -> texts += r.text.shown()
                    is IphoneRow.Press -> texts += r.label.shown()
                    is IphoneRow.Input -> texts += r.label.shown()
                    else -> Unit
                }
            }
            m.saidIn(api.snapshot, SaidSection.DELETION)?.let { said -> IphoneSentences.said(said)?.let { texts += it.shown() } }
            for (t in texts) {
                assertFalse(WORD_SAMPLE in t, "a row holds the typed word: $t")
                assertFalse(CODE_SAMPLE in t, "a row holds the typed code: $t")
            }
        }
    }

    private companion object {
        const val ROOT = "vault.settings.deletion."
        const val BACK = "vault.settings.back"
        const val OPEN = "vault.settings.deletion.open"
        const val SAID = "vault.settings.deletion.said"
        const val TITLE = "vault.settings.deletion.title"
        const val WORKING = "vault.settings.deletion.working"
        const val CANNOT_UNDO = "vault.settings.deletion.cannotUndo"
        const val TYPE_EMAIL = "vault.settings.deletion.typeEmail"
        const val ADDRESS = "vault.settings.deletion.email"
        const val MASTER = "vault.settings.deletion.password"
        const val CODE = "vault.settings.deletion.code"
        const val RUNNING = "vault.settings.deletion.running"
        const val DELETE = "vault.settings.deletion.delete"
        const val UNKNOWN = "vault.settings.deletion.unknown"
        const val CHECK = "vault.settings.deletion.check"
        const val CLOSE = "vault.settings.deletion.close"
        const val GIVEN_ADDRESS = "bo@example.org"
        const val WORD_SAMPLE = "word-sample-a"
        const val CODE_SAMPLE = "135791"

        fun screen(plan: DeletionPlan?, unknown: Boolean = false, retrying: Boolean = false) = DeletionScreen(GIVEN_ADDRESS, plan, retrying, unknown)
        fun plan(blockers: List<DeletionBlockerRow> = emptyList(), code: Boolean = false) = DeletionPlan(listOf("vault-a"), listOf("vault-b"), blockers, code)
        fun notKnown() = DeletionBlockerRow(DeletionBlockerKind.NOT_KNOWN, null, 0)
    }

    private fun ph(text: IphoneText?, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(assertNotNull(text, what), what)

    private fun entry(rows: List<IphoneRow>, id: String): IphonePlaceholder {
        val text = when (val r = rows.single { it.id == id }) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }
        return ph(text, id).placeholder
    }

    private fun look(rows: List<IphoneRow>, id: String): IphoneLineLook = assertIs<IphoneRow.Line>(rows.single { it.id == id }, id).look

    private val confirmIds = listOf(ADDRESS, MASTER, CODE, DELETE, TYPE_EMAIL, RUNNING)

    /** Attack: the confirmation out of Android's order, drawn where the plan cannot proceed, or the word field echoed. */
    @Test
    fun theRowsStandInAndroidsOrderOnlyWhileThePlanCanProceed() {
        val b = Bed()
        b.openCard()
        val card = b.card()
        assertFalse(ROOT + "confirm.notDrawn" in card, "$card")
        assertEquals(listOf(TYPE_EMAIL, ADDRESS, MASTER, DELETE, CLOSE), card.subList(card.indexOf(CANNOT_UNDO) + 1, card.size))
        val rows = b.all()
        assertEquals(IphonePlaceholder.DELETION_TYPE_EMAIL, entry(rows, TYPE_EMAIL))
        assertEquals(listOf(b.address()), ph(b.all().single { it.id == TYPE_EMAIL }.let { (it as IphoneRow.Line).text }, "line").args)
        assertEquals(IphonePlaceholder.EMAIL_FIELD, entry(rows, ADDRESS))
        assertEquals(IphoneInputKind.USERNAME, b.input(ADDRESS).kind)
        assertEquals(IphonePlaceholder.PASSWORD_FIELD, entry(rows, MASTER))
        assertEquals(IphoneInputKind.MASTER_PASSWORD, b.input(MASTER).kind)
        assertFalse(b.input(MASTER).echo, "never echoed")
        val p = b.press(DELETE)
        assertEquals(IphonePlaceholder.DELETE_ACCOUNT, entry(rows, DELETE))
        assertEquals(IphonePressStyle.DANGER, p.style)
        assertEquals(listOf(ADDRESS, MASTER), p.sends)
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.asks.asked.size, "nothing typed asks nothing")

        b.needCode()
        val coded = b.card()
        assertEquals(listOf(TYPE_EMAIL, ADDRESS, MASTER, CODE, DELETE, CLOSE), coded.subList(coded.indexOf(CANNOT_UNDO) + 1, coded.size))
        assertEquals(IphonePlaceholder.TWO_STEP_CODE_FIELD, entry(b.all(), CODE))
        assertEquals(IphoneInputKind.ONE_TIME_CODE, b.input(CODE).kind)
        assertFalse(b.input(CODE).echo, "never echoed")
        assertEquals(listOf(ADDRESS, MASTER, CODE), b.press(DELETE).sends)

        // The code asked by an answer draws the field although the plan does not need it.
        assertTrue(CODE in b.built(screen(plan()), codeAsked = true).map { it.id })
        assertFalse(CODE in b.built(screen(plan())).map { it.id })

        for (other in listOf(screen(plan(listOf(notKnown()))), screen(null), screen(plan(), unknown = true), null)) {
            val ids = b.built(other).map { it.id }
            for (id in confirmIds) assertFalse(id in ids, "$id in $ids")
        }
        b.crashes.none()
    }

    /** Attack: a deletion asked with another address, in a state where Android's press is off, or more than once. */
    @Test
    fun thePressAsksOnceWithTheStandingScreenAndNothingInAnyOtherState() {
        val b = Bed()
        b.openCard()
        val standing = b.screen()
        val typedAddress = "  " + b.address().uppercase() + " "
        b.delete(b.typed(email = typedAddress))
        assertEquals(listOf(listOf<Any?>(standing, typedAddress, WORD_SAMPLE, null)), b.asks.asked)
        assertTrue(b.asks.asked.single()[0] === standing, "the standing screen")

        b.needCode()
        b.delete()
        assertEquals(2, b.asks.asked.size)
        assertEquals(listOf<Any?>(b.address(), WORD_SAMPLE, CODE_SAMPLE), b.asks.asked[1].drop(1))
        assertTrue(b.asks.asked[1][0] === b.screen(), "the standing screen")

        // Another address: nothing asked, the mismatch said in the deletion's section.
        b.delete(b.typed(email = "other@example.org"))
        assertEquals(2, b.asks.asked.size, "a mismatch asks nothing")
        val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DELETION), "said")
        assertEquals(DeletionResult.EMAIL_MISMATCH, said.result)
        assertEquals(IphonePlaceholder.DELETION_EMAIL_MISMATCH, ph(IphoneSentences.said(said), "said").placeholder)
        assertEquals(IphonePlaceholder.DELETION_EMAIL_MISMATCH, entry(b.all(), SAID))
        b.direct(email = "other@example.org", code = CODE_SAMPLE)
        assertEquals(2, b.asks.asked.size)
        // The code field drawn and the code missing or blank: nothing asked.
        b.direct(code = null)
        b.direct(code = "  ")
        assertEquals(2, b.asks.asked.size, "no code")

        val kept = b.press(DELETE)
        val typed = b.typed()
        fun none(what: String) {
            kept.tap.press(typed)
            b.seen()
            if (DELETE in b.card()) b.delete(typed)
            b.direct(code = CODE_SAMPLE)
            assertEquals(2, b.asks.asked.size, what)
        }

        b.session().deletionRetrying = true
        b.publish()
        none("retrying")
        b.session().deletionRetrying = false
        b.session().deletionUnknown = true
        b.publish()
        none("unknown")
        b.session().deletionUnknown = false
        b.publish()
        b.api.busy = true
        b.seen()
        none("the engine busy")
        b.api.busy = false
        b.api.stateBusy = true
        b.seen()
        none("the content busy")
        b.api.stateBusy = false
        b.seen()
        b.tap(CLOSE)
        none("closed")
        b.tap(OPEN)
        b.back().tap.press(emptyMap())
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the bed: the list")
        none("the list")
        b.screens.actions.openSettings()
        b.seen()
        b.screens.actions.openExport(ExportKind.BACKUP) {}
        b.seen()
        assertNotNull(assertNotNull(b.m.content.value).state.exporting, "the bed: a page over Settings")
        none("a page over Settings")
        b.crashes.none()
    }

    /** Attack: a press kept from a free plan asks after a blocker; a second ask, a way back or a Close while it runs. */
    @Test
    fun aKeptPressAfterABlockerAndEveryAskWhileUnderWayAskNothing() {
        val b = Bed()
        b.openCard()
        val kept = b.press(DELETE)
        val typed = b.typed()
        b.api.fake.script.unknownDeletionBlocker = true
        b.session().deletionRetrying = true
        b.publish()
        b.session().deletionRetrying = false
        b.publish()
        assertFalse(assertNotNull(b.screen().plan).canProceed, "the bed: a blocker")
        kept.tap.press(typed)
        b.direct()
        assertEquals(0, b.asks.asked.size, "a blocker")

        val c = Bed()
        c.openCard()
        val gate = CompletableDeferred<DeletionResult>()
        c.asks.gate = gate
        val held = c.press(DELETE)
        c.delete()
        assertEquals(1, c.asks.asked.size)
        assertTrue(c.m.deletionUnderWay, "under way")
        c.delete()
        held.tap.press(c.typed())
        c.direct()
        assertEquals(1, c.asks.asked.size, "once while under way")
        assertEquals(IphonePlaceholder.DELETION_RUNNING, entry(c.all(), RUNNING))
        assertEquals(IphoneLineLook.QUIET, look(c.all(), RUNNING))
        assertEquals(listOf(true, IphonePressStyle.QUIET), listOf(c.press(DELETE).busy, c.press(CLOSE).style), "under way: the press is busy, Close stays quiet")
        assertFalse(c.back().enabled, "the way back held")
        assertFalse(c.press(CLOSE).enabled, "Close held")
        c.screens.actions.closeSettings()
        c.seen()
        assertTrue(c.m.settingsOnShow(), "closeSettings does nothing")
        c.screens.actions.closeDeletion()
        c.seen()
        assertEquals(0, c.asks.closes, "Close asks nothing")
        c.session().deletionRetrying = true
        c.publish()
        assertEquals(IphonePlaceholder.DELETION_RETRYING, entry(c.all(), RUNNING))
        c.session().deletionRetrying = false
        c.publish()

        gate.complete(DeletionResult.WRONG_PASSWORD)
        c.seen()
        assertFalse(c.m.deletionUnderWay, "answered")
        assertFalse(RUNNING in c.card())
        assertTrue(c.back().enabled)
        assertTrue(c.press(CLOSE).enabled)
        c.tap(CLOSE)
        assertEquals(1, c.asks.closes)
        c.back().tap.press(emptyMap())
        c.seen()
        assertFalse(c.m.settingsOnShow(), "the way back works again")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: the typed word kept after any end of the press, the code kept after an answer, or either shown in a row. */
    @Test
    fun theWordIsEmptiedOnEveryRoadTheCodeAfterAnAnswerAndNothingTypedIsShown() {
        val b = Bed()
        b.openCard()
        b.needCode()
        fun resets() = Triple(b.input(ADDRESS).reset, b.input(MASTER).reset, b.input(CODE).reset)

        var before = resets()
        b.delete()
        assertEquals(1, b.asks.asked.size)
        var now = resets()
        assertEquals(before.first, now.first, "the address stays after an answer")
        assertTrue(now.second != before.second, "the word goes after an answer")
        assertTrue(now.third != before.third, "the code goes after an answer")
        b.nothingTypedShown()

        before = now
        b.delete(b.typed(email = "other@example.org"))
        now = resets()
        assertEquals(before.first, now.first, "the address stays after a refusal")
        assertTrue(now.second != before.second, "the word goes after a refusal")
        assertEquals(before.third, now.third, "the code stays after a refusal")
        b.nothingTypedShown()

        before = now
        b.asks.fault = true
        b.delete()
        b.asks.fault = false
        assertEquals(2, b.asks.asked.size)
        now = resets()
        assertTrue(now.second != before.second, "the word goes after a fault")
        assertFalse(b.m.deletionUnderWay)
        b.nothingTypedShown()

        val gate = CompletableDeferred<DeletionResult>()
        b.asks.gate = gate
        b.delete()
        assertEquals(3, b.asks.asked.size)
        b.lock()
        assertFalse(MASTER in b.ids(), "a lock: no field stands")
        gate.complete(DeletionResult.WRONG_PASSWORD)
        b.seen()
        assertFalse(b.m.deletionUnderWay)
        b.nothingTypedShown()
        b.unlock()
        b.screens.actions.openSettings()
        b.seen()
        b.nothingTypedShown()
        b.crashes.none()
    }

    /** Attack: an answer said in other words than its copied entry, done or unknown said in place, or the code field lost. */
    @Test
    fun eachAnswerSaysItsCopiedEntryAndTheCodeFieldFollowsTheAsk() {
        val pairs = listOf(
            DeletionResult.EMAIL_MISMATCH to IphonePlaceholder.DELETION_EMAIL_MISMATCH,
            DeletionResult.WRONG_PASSWORD to IphonePlaceholder.DELETION_WRONG_PASSWORD,
            DeletionResult.CODE_NEEDED to IphonePlaceholder.DELETION_CODE_NEEDED,
            DeletionResult.WRONG_CODE to IphonePlaceholder.DELETION_WRONG_CODE,
            DeletionResult.BLOCKED to IphonePlaceholder.DELETION_BLOCKED,
            DeletionResult.STILL_CHANGING to IphonePlaceholder.DELETION_STILL_CHANGING,
            DeletionResult.CHANGED_ELSEWHERE to IphonePlaceholder.DELETION_CHANGED_ELSEWHERE,
        )
        val b = Bed()
        b.openCard()
        for ((r, p) in pairs) {
            b.asks.answer = r
            b.delete()
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DELETION), "$r")
            assertEquals(r, said.result)
            assertEquals(p, ph(IphoneSentences.said(said), "$r").placeholder, "$r")
            assertEquals(p, entry(b.all(), SAID), "$r")
            assertEquals(IphoneLineLook.ERROR, look(b.all(), SAID))
        }
        assertEquals(pairs.size, b.asks.asked.size)

        for (r in listOf(DeletionResult.DONE, DeletionResult.OUTCOME_UNKNOWN)) {
            val c = Bed()
            c.openCard()
            c.asks.answer = r
            c.delete()
            assertEquals(1, c.asks.asked.size)
            assertNull(c.m.saidIn(c.api.snapshot, SaidSection.DELETION)?.let { IphoneSentences.said(it) }, "$r says nothing there")
            c.crashes.none()
        }

        for (r in listOf(DeletionResult.CODE_NEEDED, DeletionResult.WRONG_CODE)) {
            val c = Bed()
            c.openCard()
            assertFalse(CODE in c.card())
            c.asks.answer = r
            c.delete()
            assertTrue(CODE in c.card(), "the code asked: $r")
            assertEquals(listOf(ADDRESS, MASTER, CODE), c.press(DELETE).sends)
            c.asks.answer = DeletionResult.WRONG_PASSWORD
            c.delete()
            assertTrue(CODE in c.card(), "it stays: $r")
            c.tap(CLOSE)
            c.tap(OPEN)
            assertFalse(CODE in c.card(), "gone after Close and a new open: $r")
            c.asks.answer = r
            c.delete()
            assertTrue(CODE in c.card())
            c.lock()
            c.unlock()
            c.screens.actions.openSettings()
            c.seen()
            if (c.api.snapshot.account?.deletion == null) c.tap(OPEN)
            assertFalse(CODE in c.card(), "gone after a lock: $r")
            c.crashes.none()
        }
        b.crashes.none()
    }

    /** Attack: an unknown outcome drawing a field or a delete press; a kept press asking there; Close enabled while busy. */
    @Test
    fun anUnknownOutcomeDrawsItsLineTheCheckAndCloseAndAsksNothing() {
        val b = Bed()
        for (p in listOf(null, plan(), plan(code = true))) {
            val rows = b.built(screen(p, unknown = true), said = IphoneText.Plain("said-a"))
            assertEquals(listOf(TITLE, UNKNOWN, SAID, CHECK, CLOSE), rows.map { it.id })
            assertEquals(IphonePlaceholder.DELETION_OUTCOME_UNKNOWN, entry(rows, UNKNOWN))
            assertEquals(IphoneLineLook.ERROR, look(rows, UNKNOWN))
        }
        b.openCard()
        val kept = b.press(DELETE)
        val typed = b.typed()
        b.session().deletionUnknown = true
        b.publish()
        assertEquals(listOf(TITLE, UNKNOWN, CHECK, CLOSE).map { it }, b.card())
        kept.tap.press(typed)
        b.direct()
        assertEquals(0, b.asks.asked.size)
        assertFalse(b.press(CLOSE, b.busyList()).enabled, "busy: Close off")
        b.crashes.none()
    }

    /** Attack: an id outside the card, or twice in one drawing. */
    @Test
    fun everyIdIsTheCardsAndNoneStandsTwice() {
        val b = Bed()
        val screens = listOf(
            screen(plan(code = true)), screen(plan(), retrying = true), screen(plan(listOf(notKnown()))),
            screen(null), screen(plan(), unknown = true),
        )
        for (s in screens) {
            for (asked in listOf(false, true)) {
                val ids = b.built(s, said = IphoneText.Plain("said-a"), codeAsked = asked).map { it.id }
                for (id in ids) assertTrue(id.startsWith(ROOT), id)
                assertEquals(ids.size, ids.toSet().size, "$ids")
            }
        }
        assertEquals(WORKING, b.built(screen(null)).map { it.id }[1])
        b.crashes.none()
    }
}
