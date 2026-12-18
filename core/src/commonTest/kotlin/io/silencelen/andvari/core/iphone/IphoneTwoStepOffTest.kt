package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.TwoStepEnrolment
import io.silencelen.andvari.core.app.TwoStepKey
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.TwoStepScreen
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Settings' card Two-step sign-in while it is on: the two hidden fields, Turn off, what it asks, what it says and what it forgets. */
class IphoneTwoStepOffTest {
    /** The engine's account settings, counting every call of the card, able to hold or fail the turning off. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var opens = 0
        var offs = 0
        var others = 0
        var offScreen: TwoStepScreen? = null
        var offCode: String? = null
        var offWord: String? = null
        var gate: CompletableDeferred<TwoStepResult>? = null
        var fault = false

        override suspend fun openTwoStep(): PlainResult {
            opens++
            return inner.openTwoStep()
        }

        override suspend fun turnOffTwoStepWithPassword(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            offs++
            offScreen = screen
            offCode = code
            offWord = password
            if (fault) throw IllegalStateException("fault-b")
            gate?.let { return it.await() }
            return inner.turnOffTwoStepWithPassword(screen, code, password)
        }

        override suspend fun startTwoStep(screen: TwoStepScreen, password: String): TwoStepResult {
            others++
            return inner.startTwoStep(screen, password)
        }

        override fun twoStepKey(enrolment: TwoStepEnrolment): TwoStepKey? {
            return inner.twoStepKey(enrolment)
        }

        override suspend fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String): TwoStepResult {
            others++
            return inner.confirmTwoStep(enrolment, code)
        }

        override suspend fun turnOffTwoStep(screen: TwoStepScreen, code: String): TwoStepResult {
            others++
            return inner.turnOffTwoStep(screen, code)
        }

        override suspend fun replaceTwoStepKey(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            others++
            return inner.replaceTwoStepKey(screen, code, password)
        }

        override suspend fun openDeletion(): PlainResult {
            others++
            return inner.openDeletion()
        }

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            others++
            return inner.deleteAccount(screen, typedEmail, password, code)
        }
    }

    /** The fake, whose snapshot can say busy, whose content can be handed as a new instance, and whose wait can be set. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var wait: Int? = null
        val counted = Counted(fake.settings)
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state
        }

        override val settings: AccountSettingsApi get() = counted

        override fun retryAfterSeconds(): Int = wait ?: fake.retryAfterSeconds()

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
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
        val code: String get() = api.fake.script.authenticatorCode

        /** Every drawing of the page this bed read, so that a case can look for a typed text in each. */
        val drawings = ArrayList<List<IphoneRow>>()

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> =
            ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }.also { drawings += it }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun input(id: String): IphoneRow.Input = assertIs<IphoneRow.Input>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            press(SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun openCard() {
            if (twoStep() == null) tap(OPEN)
            assertNotNull(twoStep(), "the bed: the card is open")
        }

        /** Settings drawn, the card open, two-step sign-in on and no enrolment, set up past the counted settings. */
        fun on() {
            open()
            openCard()
            val screen = assertNotNull(twoStep())
            m.run({ api.fake.settings.startTwoStep(screen, FakeScenes.PASSWORD) })
            seen()
            val enrolment = assertNotNull(twoStep()?.enrolment, "the bed: an enrolment")
            m.run({ api.fake.settings.confirmTwoStep(enrolment, api.fake.script.authenticatorCode) })
            seen()
            val now = assertNotNull(twoStep(), "the bed: open")
            assertTrue(now.enabled, "the bed: on")
            assertNull(now.enrolment, "the bed: no enrolment")
        }

        fun typed(word: String = FakeScenes.PASSWORD, typedCode: String = code): Map<String, String> = mapOf(MASTER to word, CODE to typedCode)

        fun pressOff(typed: Map<String, String> = typed()) {
            press(TURN_OFF).tap.press(typed)
            seen()
        }

        fun direct(word: String = FakeScenes.PASSWORD) {
            screens.actions.turnOffTwoStepWithPassword(code, word) {}
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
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

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun twoStep(): TwoStepScreen? = assertNotNull(api.snapshot.account).twoStep

        fun built(screen: TwoStepScreen?, said: IphoneText? = null, appBusy: Boolean = false): List<IphoneRow> =
            IphoneTwoStepRows.card(IphoneForm(m, null, {}, {}), screen, appBusy, false, false, said, screens.actions)

        /** Nothing of the settings but the open and the turning off with the password was ever asked. */
        fun noOtherAsked() {
            assertEquals(0, asks.others, "only the open and the turning off")
        }

        /** No drawing this bed read holds [typed] in an id or a text. */
        fun nothingHolds(vararg typed: String) {
            assertTrue(drawings.size < 100_000, "bounded")
            for (rows in drawings) for (r in rows) {
                val shown = textOf(r)?.shown()
                for (t in typed) {
                    assertFalse(t in r.id, "${r.id} holds a typed text")
                    if (shown != null) assertFalse(t in shown, "${r.id} draws a typed text")
                }
            }
        }
    }

    private companion object {
        const val ROOT = "vault.settings.twoStep."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val BACKUP_SAID = "vault.settings.backup.said"
        const val DELETION_SAID = "vault.settings.deletion.said"
        const val TITLE = "vault.settings.twoStep.title"
        const val OPEN = "vault.settings.twoStep.open"
        const val SAID = "vault.settings.twoStep.said"
        const val STATE = "vault.settings.twoStep.state"
        const val TURN_ON_FIELD = "vault.settings.twoStep.turnOnPassword"
        const val TURN_ON = "vault.settings.twoStep.turnOn"
        const val CLOSE = "vault.settings.twoStep.close"
        const val MASTER = "vault.settings.twoStep.password"
        const val CODE = "vault.settings.twoStep.code"
        const val TURN_OFF = "vault.settings.twoStep.turnOff"
        const val NEW_KEY = "vault.settings.twoStep.newKey"
        const val WRONG_WORD = "quartz-lantern-91"
        const val WRONG_CODE = "135797"

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun entry(rows: List<IphoneRow>, id: String): IphonePlaceholder = ph(assertNotNull(textOf(rows.single { it.id == id }), id), id).placeholder

    /** Attack: the fields or Turn off drawn while off or with an enrolment, out of order, or a field that is not hidden. */
    @Test
    fun theOnCardDrawsTheTwoFieldsTurnOffAndTheQuietNewKeyPress() {
        val b = Bed()
        val on = b.built(TwoStepScreen(true, null), IphoneText.Plain("said-b"))
        assertEquals(listOf(TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY, SAID, CLOSE), on.map { it.id })
        assertEquals(listOf(TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY, CLOSE), b.built(TwoStepScreen(true, null)).map { it.id })
        assertEquals(IphonePlaceholder.TWO_STEP_ON, entry(on, STATE))
        val master = assertIs<IphoneRow.Input>(on.single { it.id == MASTER })
        assertEquals(IphoneInputKind.MASTER_PASSWORD, master.kind)
        assertTrue(master.kind.secret, "hidden")
        assertFalse(master.echo, "never echoed")
        assertEquals(IphonePlaceholder.PASSWORD_FIELD, entry(on, MASTER))
        val code = assertIs<IphoneRow.Input>(on.single { it.id == CODE })
        assertEquals(IphoneInputKind.ONE_TIME_CODE, code.kind)
        assertEquals(IphonePlaceholder.TWO_STEP_CODE_FIELD, entry(on, CODE))
        val off = assertIs<IphoneRow.Press>(on.single { it.id == TURN_OFF })
        assertEquals(IphonePlaceholder.TURN_OFF, entry(on, TURN_OFF))
        assertEquals(IphonePressStyle.SECOND, off.style)
        assertEquals(listOf(MASTER, CODE), off.sends, "it sends both fields and is drawn off while either is empty")
        assertTrue(off.enabled)
        assertEquals(IphonePlaceholder.TWO_STEP_NEW_KEY, entry(on, NEW_KEY))
        assertEquals(IphonePressStyle.QUIET, assertIs<IphoneRow.Press>(on.single { it.id == NEW_KEY }).style)

        val busy = b.built(TwoStepScreen(true, null), appBusy = true)
        assertFalse(assertIs<IphoneRow.Press>(busy.single { it.id == CLOSE }).enabled, "busy: Close not enabled")
        assertFalse(assertIs<IphoneRow.Press>(busy.single { it.id == TURN_OFF }).enabled, "busy: Turn off not enabled")

        assertEquals(listOf(TITLE, STATE, TURN_ON_FIELD, TURN_ON, CLOSE), b.built(TwoStepScreen(false, null)).map { it.id }, "off")
        for (enabled in listOf(true, false)) {
            val enrolled = b.built(TwoStepScreen(enabled, TwoStepEnrolment()))
            assertEquals(listOf(TITLE, STATE, IphoneTwoStepRows.KEY_GONE, CLOSE), enrolled.map { it.id }, "with an enrolment and no key")
        }

        // On the page, from the engine's own state.
        b.on()
        assertEquals(listOf(TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY, CLOSE), b.card())
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the press asks with a screen kept from before, with other texts, twice, or in a state the card does not allow. */
    @Test
    fun thePressAsksOnceWithTheStandingScreenAndOnlyWhereTheCardAllows() {
        val b = Bed()
        b.on()
        val screen = assertNotNull(b.twoStep())
        b.pressOff()
        assertEquals(1, b.asks.offs)
        assertSame(screen, b.asks.offScreen, "the standing screen")
        assertEquals(b.code, b.asks.offCode)
        assertEquals(FakeScenes.PASSWORD, b.asks.offWord)
        assertEquals(false, b.twoStep()?.enabled, "turned off")

        // Off: neither a press nor a direct call asks.
        assertFalse(TURN_OFF in b.card(), "${b.card()}")
        b.direct()
        assertEquals(1, b.asks.offs, "off")

        // With an enrolment while on.
        val e = Bed()
        e.on()
        val now = assertNotNull(e.twoStep())
        e.m.run({ e.api.fake.settings.replaceTwoStepKey(now, e.code, FakeScenes.PASSWORD) })
        e.seen()
        val enrolled = assertNotNull(e.twoStep())
        assertTrue(enrolled.enabled && enrolled.enrolment != null, "the bed: on with an enrolment")
        assertFalse(TURN_OFF in e.card(), "${e.card()}")
        e.direct()
        assertEquals(0, e.asks.offs, "with an enrolment")

        // Busy: a direct call asks nothing (the drawn press is off while busy: the first case).
        val c = Bed()
        c.on()
        c.api.busy = true
        c.seen()
        c.direct()
        c.api.busy = false
        c.seen()
        assertEquals(0, c.asks.offs, "busy")

        // The card closed.
        c.tap(CLOSE)
        assertNull(c.twoStep(), "the bed: closed")
        c.direct()
        assertEquals(0, c.asks.offs, "closed")

        // Settings not drawn.
        c.openCard()
        c.back()
        assertFalse(c.m.settingsOnShow())
        c.direct()
        assertEquals(0, c.asks.offs, "the list stands")

        // A page over Settings.
        c.open()
        c.screens.actions.openExport(ExportKind.CSV) {}
        c.seen()
        assertNotNull(c.fakeContent().state.exporting, "the bed: an export over the page")
        c.direct()
        assertEquals(0, c.asks.offs, "an export over the page")
        c.screens.actions.closeExport()
        c.seen()

        // A blank code or an empty password asks nothing, by a direct call too.
        c.screens.actions.turnOffTwoStepWithPassword(" ", FakeScenes.PASSWORD) {}
        c.screens.actions.turnOffTwoStepWithPassword(c.code, "") {}
        c.seen()
        assertEquals(0, c.asks.offs, "blank code or empty password")
        c.pressOff()
        assertEquals(1, c.asks.offs, "the bed: it asks where all holds")

        for (x in listOf(b, e, c)) {
            x.noOtherAsked()
            x.crashes.none()
        }
    }

    /** Attack: a press kept from the on state asks after the screen says off; a second ask while awaited; a road that keeps the mark. */
    @Test
    fun aKeptPressAsksNothingOnceOffAndTheMarkIsLetGoOnEveryRoad() {
        val k = Bed()
        k.on()
        val kept = k.press(TURN_OFF)
        val screen = assertNotNull(k.twoStep())
        k.m.run({ k.api.fake.settings.turnOffTwoStepWithPassword(screen, k.code, FakeScenes.PASSWORD) })
        k.seen()
        assertEquals(false, k.twoStep()?.enabled, "the bed: off")
        kept.tap.press(k.typed())
        k.seen()
        k.direct()
        assertEquals(0, k.asks.offs, "a kept press or a direct call once off")

        val b = Bed()
        b.on()
        val opens = b.asks.opens
        val first = CompletableDeferred<TwoStepResult>()
        b.asks.gate = first
        val held = b.press(TURN_OFF)
        held.tap.press(b.typed())
        b.seen()
        assertEquals(1, b.asks.offs)
        assertTrue(b.m.twoStepOpenAwaited, "awaited")
        assertFalse(b.press(TURN_OFF).enabled && !b.press(TURN_OFF).busy, "not free while awaited")
        b.press(TURN_OFF).tap.press(b.typed())
        held.tap.press(b.typed())
        b.screens.actions.openTwoStep {}
        b.direct()
        assertEquals(1, b.asks.offs, "nothing more while awaited")
        assertEquals(opens, b.asks.opens, "no open while awaited")

        // An answer lets the mark go.
        first.complete(TwoStepResult.WRONG_CODE)
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "an answer")
        b.asks.gate = null
        b.pressOff(b.typed(typedCode = WRONG_CODE))
        assertEquals(2, b.asks.offs, "again after an answer")

        // A fault lets it go.
        b.asks.fault = true
        b.pressOff()
        assertEquals(3, b.asks.offs)
        assertFalse(b.m.twoStepOpenAwaited, "a fault")
        b.asks.fault = false
        b.pressOff(b.typed(typedCode = WRONG_CODE))
        assertEquals(4, b.asks.offs, "again after a fault")

        // A lock lets it go.
        val second = CompletableDeferred<TwoStepResult>()
        b.asks.gate = second
        b.pressOff()
        assertEquals(5, b.asks.offs)
        b.lock()
        assertFalse(b.m.twoStepOpenAwaited, "a lock")
        b.unlock()
        b.open()
        b.openCard()
        b.pressOff()
        assertEquals(6, b.asks.offs, "again after a lock")

        // A new content lets it go.
        assertTrue(b.m.twoStepOpenAwaited)
        b.api.other = true
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "a new content")
        b.open()
        b.openCard()
        b.direct()
        assertEquals(7, b.asks.offs, "again after a new content")
        b.m.close()
        second.complete(TwoStepResult.WRONG_CODE)
        k.noOtherAsked()
        b.noOtherAsked()
        k.crashes.none()
    }

    /** Attack: a field keeps its text after the work ended, or a drawing holds what was typed. */
    @Test
    fun bothFieldsAreEmptiedOnEveryRoadAndNoDrawingHoldsWhatWasTyped() {
        val b = Bed()
        b.on()
        fun resets(): Pair<Int, Int> = b.input(MASTER).reset to b.input(CODE).reset

        // An answer.
        var before = resets()
        b.pressOff(b.typed(WRONG_WORD, WRONG_CODE))
        var after = resets()
        assertTrue(after.first > before.first && after.second > before.second, "an answer: $before $after")

        // A fault.
        before = after
        b.asks.fault = true
        b.pressOff(b.typed(WRONG_WORD, WRONG_CODE))
        b.asks.fault = false
        after = resets()
        assertTrue(after.first > before.first && after.second > before.second, "a fault: $before $after")

        // A refusal at the press: the engine busy at the tap.
        val asked = b.asks.offs
        val list = b.screens.rows
        before = resets()
        b.api.busy = true
        b.press(TURN_OFF, list).tap.press(b.typed(WRONG_WORD, WRONG_CODE))
        b.api.busy = false
        b.seen()
        assertEquals(asked, b.asks.offs, "the bed: nothing asked while busy")
        after = resets()
        assertTrue(after.first >= before.first && after.second >= before.second, "a refusal: $before $after")

        // A lock while it is awaited: the run ends and the fields start empty again.
        val gate = CompletableDeferred<TwoStepResult>()
        b.asks.gate = gate
        before = resets()
        b.pressOff(b.typed(WRONG_WORD, WRONG_CODE))
        assertTrue(b.press(TURN_OFF).busy || b.m.twoStepOpenAwaited, "the bed: awaited")
        b.lock()
        gate.complete(TwoStepResult.STALE)
        b.seen()
        b.unlock()
        b.open()
        b.openCard()
        after = resets()
        assertFalse(b.press(TURN_OFF).busy, "the run ended")
        assertTrue(after != before || (after.first == 0 && after.second == 0), "a lock: $before $after")

        b.nothingHolds(WRONG_WORD, WRONG_CODE, FakeScenes.PASSWORD, b.code)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a Turn off refused at the press keeps what was typed in either field. */
    @Test
    fun aTurnOffRefusedAtThePressEmptiesBothFields() {
        val b = Bed()
        b.on()
        val list = b.screens.rows
        val before = b.input(MASTER).reset to b.input(CODE).reset
        val asked = b.asks.offs
        b.api.busy = true
        b.press(TURN_OFF, list).tap.press(b.typed(WRONG_WORD, WRONG_CODE))
        b.api.busy = false
        b.seen()
        assertEquals(asked, b.asks.offs, "the bed: nothing asked while busy")
        val after = b.input(MASTER).reset to b.input(CODE).reset
        assertTrue(after.first > before.first, "the password field: $before $after")
        assertTrue(after.second > before.second, "the code field: $before $after")
        b.nothingHolds(WRONG_WORD, WRONG_CODE)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the wait said without its seconds, the count of one said as many, or a result said in words of another. */
    @Test
    fun eachAnswerIsSaidByItsEntryAtTheCard() {
        val b = Bed()
        b.on()
        b.api.fake.script.twoStepTriesLocked = true
        b.api.wait = 7
        b.pressOff()
        assertEquals(TwoStepResult.TOO_MANY_TRIES, b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)?.result)
        val many = ph(b.line(SAID).text, "wait")
        assertEquals(IphonePlaceholder.TWO_STEP_WAIT, many.placeholder)
        assertEquals(listOf("7"), many.args)

        b.api.wait = 1
        b.pressOff()
        assertEquals(IphonePlaceholder.TWO_STEP_WAIT_ONE, ph(b.line(SAID).text, "one").placeholder)

        b.api.wait = 0
        b.pressOff()
        val unknown = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP))
        assertEquals(TwoStepResult.TOO_MANY_TRIES, unknown.result)
        assertEquals(assertNotNull(IphoneSentences.said(unknown)).shown(), b.line(SAID).text.shown(), "no wait known")

        b.api.fake.script.twoStepTriesLocked = false
        b.api.wait = null
        for ((typed, result) in listOf(b.typed(word = WRONG_WORD) to TwoStepResult.WRONG_PASSWORD, b.typed(typedCode = WRONG_CODE) to TwoStepResult.WRONG_CODE)) {
            b.pressOff(typed)
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP))
            assertEquals(result, said.result)
            assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), b.line(SAID).text.shown(), "$result")
            val card = b.card()
            assertEquals(card.indexOf(NEW_KEY) + 1, card.indexOf(SAID), "under the press: $card")
            val ids = b.ids()
            assertEquals(1, ids.count { it.endsWith(".said") }, "nowhere else: $ids")
            assertFalse(BACKUP_SAID in ids || DELETION_SAID in ids, "$ids")
        }

        b.pressOff()
        assertEquals(false, b.twoStep()?.enabled, "done")
        val done = b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)
        if (done != null) {
            val text = IphoneSentences.said(done)
            if (text == null) assertFalse(SAID in b.card()) else assertEquals(text.shown(), b.line(SAID).text.shown())
        }
        assertEquals(IphonePlaceholder.TWO_STEP_OFF, ph(b.line(STATE).text, "off").placeholder)
        assertFalse(MASTER in b.card() || CODE in b.card() || TURN_OFF in b.card(), "${b.card()}")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an id outside the card, or one that stands twice in the on card or on the page. */
    @Test
    fun everyIdOfTheOnCardIsTheCardsAndStandsOnce() {
        val b = Bed()
        val said = IphoneText.Plain("said-b")
        for (rows in listOf(b.built(TwoStepScreen(true, null), said), b.built(TwoStepScreen(true, null)))) {
            val ids = rows.map { it.id }
            for (id in ids) assertTrue(id.startsWith(ROOT), id)
            assertEquals(ids.size, ids.toSet().size, "distinct: $ids")
        }
        b.on()
        b.pressOff(b.typed(typedCode = WRONG_CODE))
        val ids = b.ids()
        assertTrue(SAID in ids, "$ids")
        assertEquals(ids.size, ids.toSet().size, "distinct on the page: $ids")
        b.noOtherAsked()
        b.crashes.none()
    }
}
