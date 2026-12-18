package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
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

/** Settings' card Two-step sign-in while it is off: the hidden field, Turn on, what it asks and says, and the landing on Settings inside a set-up. */
class IphoneTwoStepOnTest {
    /** The engine's account settings, counting every call of the card, able to hold, fail or answer the start as asked. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var opens = 0
        var keys = 0
        var starts = 0
        var forbidden = 0
        var startScreen: TwoStepScreen? = null
        var startWord: String? = null
        var gate: CompletableDeferred<TwoStepResult>? = null
        var fault = false
        var answer: TwoStepResult? = null

        override suspend fun openTwoStep(): PlainResult {
            opens++
            return inner.openTwoStep()
        }

        override fun twoStepKey(enrolment: TwoStepEnrolment): TwoStepKey? {
            keys++
            return inner.twoStepKey(enrolment)
        }

        override suspend fun startTwoStep(screen: TwoStepScreen, password: String): TwoStepResult {
            starts++
            startScreen = screen
            startWord = password
            if (fault) throw IllegalStateException("fault-d")
            gate?.let { return it.await() }
            answer?.let { return it }
            return inner.startTwoStep(screen, password)
        }

        override suspend fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String): TwoStepResult {
            forbidden++
            return inner.confirmTwoStep(enrolment, code)
        }

        override suspend fun replaceTwoStepKey(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            forbidden++
            return inner.replaceTwoStepKey(screen, code, password)
        }

        override suspend fun turnOffTwoStepWithPassword(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            forbidden++
            return inner.turnOffTwoStepWithPassword(screen, code, password)
        }

        override suspend fun turnOffTwoStep(screen: TwoStepScreen, code: String): TwoStepResult {
            forbidden++
            return inner.turnOffTwoStep(screen, code)
        }
    }

    /** The fake, whose snapshot can say busy and whose content can be handed as a new instance. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        val counted = Counted(fake.settings)
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state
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

        /** Every drawing of the page this bed read. */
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

        /** Settings drawn and the card open and off with no enrolment. */
        fun off() {
            if (!m.settingsOnShow()) open()
            openCard()
            val screen = assertNotNull(twoStep())
            assertFalse(screen.enabled, "the bed: off")
            assertNull(screen.enrolment, "the bed: no enrolment")
        }

        /** A set-up under way, brought about past the counted settings. */
        fun enrolPast(): TwoStepEnrolment {
            val screen = assertNotNull(twoStep())
            m.run({ api.fake.settings.startTwoStep(screen, FakeScenes.PASSWORD) })
            seen()
            return assertNotNull(twoStep()?.enrolment, "the bed: an enrolment")
        }

        /** Two-step sign-in on with no enrolment, brought about past the counted settings. */
        fun onPast() {
            val enrolment = twoStep()?.enrolment ?: enrolPast()
            m.run({ api.fake.settings.confirmTwoStep(enrolment, api.fake.script.authenticatorCode) })
            seen()
            val now = assertNotNull(twoStep())
            assertTrue(now.enabled && now.enrolment == null, "the bed: on")
        }

        fun fakeKey(enrolment: TwoStepEnrolment): TwoStepKey = assertNotNull(api.fake.settings.twoStepKey(enrolment), "the bed: a key")

        fun pressOn(word: String = FakeScenes.PASSWORD) {
            press(TURN_ON).tap.press(mapOf(FIELD to word))
            seen()
        }

        fun direct(word: String = FakeScenes.PASSWORD) {
            screens.actions.startTwoStep(word) {}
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

        fun built(screen: TwoStepScreen?, said: IphoneText? = null, appBusy: Boolean = false, awaited: Boolean = false): List<IphoneRow> =
            IphoneTwoStepRows.card(IphoneForm(m, null, {}, {}), screen, appBusy, false, awaited, said, screens.actions)

        /** Neither Verify, a new key nor turning it off was ever asked of the engine. */
        fun noOtherAsked() {
            assertEquals(0, asks.forbidden, "only the open, the key and the start")
        }

        /** No drawing this bed read holds [texts] in an id, and none draws them in a said line. */
        fun nothingHolds(vararg texts: String) {
            assertTrue(drawings.size < 100_000, "bounded")
            for (rows in drawings) for (r in rows) {
                for (t in texts) {
                    assertFalse(t in r.id, "${r.id} holds a text it must not")
                    if (r.id == SAID) assertFalse(t in assertNotNull(textOf(r)).shown(), "the said line holds a text it must not")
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
        const val GONE_LINE = "vault.settings.twoStep.more.notDrawn"
        const val CLOSE = "vault.settings.twoStep.close"
        const val MASTER = "vault.settings.twoStep.password"
        const val CODE = "vault.settings.twoStep.code"
        const val TURN_OFF = "vault.settings.twoStep.turnOff"
        const val NEW_KEY = "vault.settings.twoStep.newKey"
        const val SCAN = "vault.settings.twoStep.scan"
        const val QR = "vault.settings.twoStep.qr"
        const val TYPE_KEY = "vault.settings.twoStep.typeKey"
        const val KEY = "vault.settings.twoStep.key"
        const val VERIFY_FIELD = "vault.settings.twoStep.verifyCode"
        const val VERIFY = "vault.settings.twoStep.verify"
        const val FIELD = "vault.settings.twoStep.turnOnPassword"
        const val TURN_ON = "vault.settings.twoStep.turnOn"
        const val WRONG_WORD = "q7-not-the-word"
        const val SAMPLE_KEY = "ABCDEFGHIJKLMNOPQ"
        const val SAMPLE_URI = "otpauth://totp/sample?issuer=sample"

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }

        fun fours(text: String): String = text.chunked(4).joinToString(" ")

        /** The ids with the Verify press's number taken off, so that a list can be compared in order. */
        fun plain(ids: List<String>): List<String> = ids.map { if (it.startsWith("$VERIFY.")) VERIFY else it }
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun entry(rows: List<IphoneRow>, id: String): IphonePlaceholder = ph(assertNotNull(textOf(rows.single { it.id == id }), id), id).placeholder

    /** Attack: the field or Turn on out of Android's order, shown in plain text, or drawn in a state where they do not belong. */
    @Test
    fun theOffCardDrawsTheHiddenFieldAndTurnOnInAndroidsOrder() {
        val b = Bed()
        val off = TwoStepScreen(false, null)
        val rows = b.built(off, IphoneText.Plain("said-d"))
        assertEquals(listOf(TITLE, STATE, FIELD, TURN_ON, SAID, CLOSE), rows.map { it.id })
        assertEquals(listOf(TITLE, STATE, FIELD, TURN_ON, CLOSE), b.built(off).map { it.id })
        assertEquals(IphonePlaceholder.TWO_STEP_OFF, entry(rows, STATE))
        val field = assertIs<IphoneRow.Input>(rows.single { it.id == FIELD })
        assertEquals(IphoneInputKind.MASTER_PASSWORD, field.kind)
        assertTrue(field.kind.secret, "hidden")
        assertEquals(IphonePlaceholder.PASSWORD_FIELD, entry(rows, FIELD))
        val turnOn = assertIs<IphoneRow.Press>(rows.single { it.id == TURN_ON })
        assertEquals(IphonePlaceholder.TURN_ON, entry(rows, TURN_ON))
        assertEquals(IphonePressStyle.SECOND, turnOn.style)
        assertEquals(listOf(FIELD), turnOn.sends, "it sends the field and is drawn off while it is empty")
        assertTrue(turnOn.enabled)
        assertFalse(assertIs<IphoneRow.Press>(b.built(off, appBusy = true).single { it.id == TURN_ON }).enabled, "busy")
        assertFalse(assertIs<IphoneRow.Press>(b.built(off, awaited = true).single { it.id == TURN_ON }).enabled, "awaited")

        // The same arguments as Turn off's password field.
        val master = assertIs<IphoneRow.Input>(b.built(TwoStepScreen(true, null)).single { it.id == MASTER })
        assertEquals(master.kind, field.kind)
        assertEquals(master.mono, field.mono)
        assertEquals(master.eye, field.eye)
        assertEquals(master.strength, field.strength)
        assertEquals(master.echo, field.echo)

        // The gone line stands in no state; the on and the set-up cards draw what they drew.
        val sample = TwoStepKey(SAMPLE_KEY, SAMPLE_URI)
        for (screen in listOf(off, TwoStepScreen(true, null), TwoStepScreen(false, TwoStepEnrolment()), TwoStepScreen(true, TwoStepEnrolment()))) {
            for (key in listOf(sample, null)) {
                val ids = IphoneTwoStepRows.card(IphoneForm(b.m, null, {}, {}), screen, false, false, false, IphoneText.Plain("said-d"), b.screens.actions, key).map { it.id }
                assertFalse(GONE_LINE in ids, "$ids")
                if (screen.enabled || screen.enrolment != null) assertFalse(FIELD in ids || TURN_ON in ids, "$ids")
            }
        }
        assertEquals(listOf(TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY, CLOSE), b.built(TwoStepScreen(true, null)).map { it.id })
        val setUp = IphoneTwoStepRows.card(IphoneForm(b.m, null, {}, {}), TwoStepScreen(false, TwoStepEnrolment()), false, false, false, null, b.screens.actions, sample)
        assertEquals(listOf(TITLE, STATE, SCAN, QR, TYPE_KEY, KEY, VERIFY_FIELD, VERIFY, CLOSE), plain(setUp.map { it.id }))

        // On the page, from the engine's own state.
        b.off()
        assertEquals(listOf(TITLE, STATE, FIELD, TURN_ON, CLOSE), b.card().filter { it != SAID })
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: Turn on asks twice, with another screen or word, or in a state the card does not allow. */
    @Test
    fun turnOnAsksOnceWithTheStandingScreenAndOnlyWhereAllHolds() {
        val b = Bed()
        b.off()
        val standing = assertNotNull(b.twoStep())
        val gate = CompletableDeferred<TwoStepResult>()
        b.asks.gate = gate
        b.pressOn(WRONG_WORD)
        assertEquals(1, b.asks.starts)
        assertSame(standing, b.asks.startScreen, "the standing screen")
        assertEquals(WRONG_WORD, b.asks.startWord)
        gate.complete(TwoStepResult.WRONG_PASSWORD)
        b.seen()
        b.asks.gate = null
        b.asks.answer = TwoStepResult.WRONG_PASSWORD

        // An empty password, pressed and called.
        b.pressOn("")
        b.direct("")
        assertEquals(1, b.asks.starts, "empty")

        // Busy, pressed from a drawing made before and called.
        val list = b.screens.rows
        b.api.busy = true
        b.seen()
        b.press(TURN_ON, list).tap.press(mapOf(FIELD to WRONG_WORD))
        b.direct()
        b.api.busy = false
        b.seen()
        assertEquals(1, b.asks.starts, "busy")

        // A page over Settings.
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(b.fakeContent().state.exporting, "the bed: an export over the page")
        b.direct()
        assertEquals(1, b.asks.starts, "an export over the page")
        b.screens.actions.closeExport()
        b.seen()

        // Settings not drawn.
        b.back()
        assertFalse(b.m.settingsOnShow())
        b.direct()
        assertEquals(1, b.asks.starts, "the list stands")
        b.open()

        // The card closed.
        if (b.twoStep() != null) b.tap(CLOSE)
        assertNull(b.twoStep(), "the bed: closed")
        b.direct()
        assertEquals(1, b.asks.starts, "closed")

        // An enrolment.
        b.openCard()
        b.enrolPast()
        b.direct()
        assertEquals(1, b.asks.starts, "an enrolment")

        // On.
        b.onPast()
        b.direct()
        assertEquals(1, b.asks.starts, "on")
        assertFalse(TURN_ON in b.card() || FIELD in b.card(), "on: no Turn on drawn")

        // Where all holds it asks again.
        val c = Bed()
        c.off()
        c.asks.answer = TwoStepResult.WRONG_PASSWORD
        c.direct(WRONG_WORD)
        assertEquals(1, c.asks.starts, "a direct call where all holds")
        assertSame(c.twoStep(), c.asks.startScreen)
        b.noOtherAsked()
        c.noOtherAsked()
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a kept Turn on asks once the screen moved on; a second ask while awaited; a road that keeps the mark. */
    @Test
    fun aKeptTurnOnAsksNothingAndTheMarkIsLetGoOnEveryRoad() {
        val k = Bed()
        k.off()
        val kept = k.press(TURN_ON)
        k.enrolPast()
        kept.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        k.seen()
        assertEquals(0, k.asks.starts, "a kept Turn on once an enrolment stands")
        k.onPast()
        kept.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        k.seen()
        k.direct()
        assertEquals(0, k.asks.starts, "a kept Turn on once it is on")

        val b = Bed()
        b.off()
        val opens = b.asks.opens
        val gate = CompletableDeferred<TwoStepResult>()
        b.asks.gate = gate
        val held = b.press(TURN_ON)
        held.tap.press(mapOf(FIELD to WRONG_WORD))
        b.seen()
        assertEquals(1, b.asks.starts)
        assertTrue(b.m.twoStepOpenAwaited, "awaited")
        assertFalse(b.press(TURN_ON).enabled && !b.press(TURN_ON).busy, "not free while awaited")
        b.press(TURN_ON).tap.press(mapOf(FIELD to WRONG_WORD))
        held.tap.press(mapOf(FIELD to WRONG_WORD))
        b.screens.actions.openTwoStep {}
        b.screens.actions.turnOffTwoStepWithPassword(b.code, FakeScenes.PASSWORD) {}
        b.screens.actions.confirmTwoStep(TwoStepEnrolment(), b.code) {}
        b.direct(WRONG_WORD)
        b.seen()
        assertEquals(1, b.asks.starts, "nothing more while awaited")
        assertEquals(opens, b.asks.opens, "no open while awaited")

        // An answer lets the mark go.
        gate.complete(TwoStepResult.WRONG_PASSWORD)
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "an answer")
        b.asks.gate = null
        b.asks.answer = TwoStepResult.WRONG_PASSWORD
        b.pressOn(WRONG_WORD)
        assertEquals(2, b.asks.starts, "again after an answer")

        // A fault lets it go.
        b.asks.fault = true
        b.pressOn(WRONG_WORD)
        assertEquals(3, b.asks.starts)
        assertFalse(b.m.twoStepOpenAwaited, "a fault")
        b.asks.fault = false
        b.pressOn(WRONG_WORD)
        assertEquals(4, b.asks.starts, "again after a fault")

        // A lock lets it go.
        val second = CompletableDeferred<TwoStepResult>()
        b.asks.gate = second
        b.pressOn(WRONG_WORD)
        assertEquals(5, b.asks.starts)
        b.lock()
        assertFalse(b.m.twoStepOpenAwaited, "a lock")
        b.unlock()
        b.asks.gate = null
        b.off()
        b.pressOn(WRONG_WORD)
        assertEquals(6, b.asks.starts, "again after a lock")

        // A new content lets it go.
        val third = CompletableDeferred<TwoStepResult>()
        b.asks.gate = third
        b.pressOn(WRONG_WORD)
        assertEquals(7, b.asks.starts)
        assertTrue(b.m.twoStepOpenAwaited)
        b.api.other = true
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "a new content")
        b.asks.gate = null
        b.off()
        b.direct(WRONG_WORD)
        assertEquals(8, b.asks.starts, "again after a new content")
        b.m.close()
        second.complete(TwoStepResult.WRONG_PASSWORD)
        third.complete(TwoStepResult.WRONG_PASSWORD)
        k.noOtherAsked()
        b.noOtherAsked()
        k.crashes.none()
    }

    /** Attack: the field keeps its text after the work ended, or a drawing holds what was typed. */
    @Test
    fun theFieldIsEmptiedAfterTheWorkAndNoDrawingHoldsWhatWasTyped() {
        val b = Bed()
        b.off()
        fun reset(): Int = b.input(FIELD).reset
        b.asks.answer = TwoStepResult.WRONG_PASSWORD
        var before = reset()
        b.pressOn(WRONG_WORD)
        var now = reset()
        assertTrue(now > before, "an answer: $before $now")
        before = now
        b.asks.fault = true
        b.pressOn(WRONG_WORD)
        b.asks.fault = false
        now = reset()
        assertTrue(now > before, "a fault: $before $now")
        assertEquals(2, b.asks.starts)

        // A done answer: the set-up's card is drawn, and nothing drawn holds the word.
        b.asks.answer = null
        b.pressOn()
        assertNotNull(b.twoStep()?.enrolment, "done: a set-up")
        b.all()
        b.nothingHolds(WRONG_WORD, FakeScenes.PASSWORD)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a done answer says something false or draws no key; a result said in words of another, or away from the card. */
    @Test
    fun eachAnswerIsSaidByItsEntryAtTheCardAndDoneDrawsTheSetUp() {
        val b = Bed()
        b.off()
        val results = TwoStepResult.entries.filter { it != TwoStepResult.DONE }
        assertTrue(results.size < 100, "bounded")
        for (result in results) {
            b.asks.answer = result
            b.pressOn(WRONG_WORD)
            val said = b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)
            val text = said?.let { IphoneTwoStepRows.saidText(it) }
            if (said != null) assertEquals(result, said.result, "$result")
            if (text == null) {
                assertFalse(SAID in b.card(), "$result: nothing said")
            } else {
                val line = b.line(SAID).text
                if (text is IphoneText.Ph) assertEquals(text.placeholder, ph(line, "$result").placeholder, "$result") else assertEquals(text.shown(), line.shown(), "$result")
                val card = b.card()
                assertEquals(card.indexOf(TURN_ON) + 1, card.indexOf(SAID), "$result under the press: $card")
            }
            val ids = b.ids()
            assertTrue(ids.count { it.endsWith(".said") } <= 1, "$result nowhere else: $ids")
            assertFalse(BACKUP_SAID in ids || DELETION_SAID in ids, "$result: $ids")
            if (b.twoStep() == null) b.openCard()
        }
        assertEquals(results.size, b.asks.starts)

        // Done: the set-up's card with the fake's key.
        b.asks.answer = null
        b.pressOn()
        val enrolment = assertNotNull(b.twoStep()?.enrolment, "done: a set-up")
        val done = b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)
        if (done != null) {
            assertEquals(TwoStepResult.DONE, done.result)
            val text = IphoneTwoStepRows.saidText(done)
            if (text == null) assertFalse(SAID in b.card()) else assertEquals(text.shown(), b.line(SAID).text.shown())
        }
        assertEquals(listOf(TITLE, STATE, SCAN, QR, TYPE_KEY, KEY, VERIFY_FIELD, VERIFY, CLOSE), plain(b.card().filter { it != SAID }))
        assertEquals(fours(b.fakeKey(enrolment).secret), b.line(KEY).text.shown())
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an unlock inside a set-up lands on the list, an unlock with none lands on Settings, or the landing asks the engine. */
    @Test
    fun anUnlockInsideASetUpLandsOnSettingsWithTheCardAndItsKey() {
        val b = Bed()
        b.off()
        b.enrolPast()
        b.lock()
        val opens = b.asks.opens
        val keys = b.asks.keys
        val locked = b.ids()
        assertFalse(locked.any { it.startsWith(SETTINGS) }, "locked: $locked")
        assertEquals(keys, b.asks.keys, "locked: no key read")
        b.unlock()
        assertEquals(opens, b.asks.opens, "the landing opens nothing")
        assertEquals(keys, b.asks.keys, "the landing reads no key")
        assertTrue(b.m.settingsOnShow(), "Settings stands")
        val enrolment = assertNotNull(b.twoStep()?.enrolment, "the bed: the set-up stands")
        assertEquals(listOf(TITLE, STATE, SCAN, QR, TYPE_KEY, KEY, VERIFY_FIELD, VERIFY, CLOSE), plain(b.card().filter { it != SAID }))
        assertEquals(fours(b.fakeKey(enrolment).secret), b.line(KEY).text.shown())
        assertEquals(opens, b.asks.opens)

        // A new content inside a set-up lands there too.
        b.back()
        assertFalse(b.m.settingsOnShow())
        b.api.other = true
        b.seen()
        assertTrue(b.m.settingsOnShow(), "a new content")

        // With no set-up the same lock and unlock land on the list.
        val c = Bed()
        c.off()
        c.lock()
        val cOpens = c.asks.opens
        val cKeys = c.asks.keys
        c.unlock()
        assertFalse(c.m.settingsOnShow(), "no set-up: the list")
        c.press(SETTINGS)
        assertEquals(cOpens, c.asks.opens)
        assertEquals(cKeys, c.asks.keys)

        // With the card closed (no screen), the same.
        val d = Bed()
        d.open()
        d.lock()
        d.unlock()
        assertFalse(d.m.settingsOnShow(), "no screen: the list")
        b.noOtherAsked()
        c.noOtherAsked()
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
    }

    /** Attack: an id outside the card, or one that stands twice in the off card or on the page. */
    @Test
    fun everyIdOfTheOffCardIsTheCardsAndStandsOnce() {
        val b = Bed()
        val off = TwoStepScreen(false, null)
        for (rows in listOf(b.built(off, IphoneText.Plain("said-d")), b.built(off), b.built(off, appBusy = true))) {
            val ids = rows.map { it.id }
            for (id in ids) assertTrue(id.startsWith(ROOT), id)
            assertEquals(ids.size, ids.toSet().size, "distinct: $ids")
        }
        b.off()
        b.asks.answer = TwoStepResult.WRONG_PASSWORD
        b.pressOn(WRONG_WORD)
        val ids = b.ids()
        assertTrue(FIELD in ids && TURN_ON in ids, "$ids")
        assertEquals(ids.size, ids.toSet().size, "distinct on the page: $ids")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the way back from the landing undone by a later snapshot or a sync, or the key read on the list. */
    @Test
    fun theWayBackAfterTheLandingStaysOverSnapshotsAndSyncs() {
        val b = Bed()
        b.off()
        b.enrolPast()
        b.lock()
        val before = b.asks.keys
        b.unlock()
        assertTrue(b.m.settingsOnShow(), "landed")
        assertEquals(before, b.asks.keys, "the landing itself reads no key")
        b.all()
        assertTrue(b.asks.keys > before, "the card's drawing reads the key")
        b.back()
        assertFalse(b.m.settingsOnShow(), "back")
        b.all()
        val listed = b.asks.keys
        for (i in 0 until 6) {
            b.seen()
            if (i % 2 == 0) {
                b.screens.actions.syncNow {}
                b.seen()
            }
            assertFalse(b.m.settingsOnShow(), "round $i")
            assertFalse(b.ids().any { it.startsWith(ROOT) }, "round $i")
        }
        assertEquals(listed, b.asks.keys, "no key read on the list")
        b.crashes.none()
    }

    /** Attack: an unlock with two-step sign-in on and no set-up lands on Settings. */
    @Test
    fun anUnlockWithTwoStepOnLandsOnTheList() {
        val b = Bed()
        b.off()
        b.onPast()
        b.lock()
        b.unlock()
        assertFalse(b.m.settingsOnShow(), "on: the list")
        b.crashes.none()
    }

    /** Attack: Turn on asked, or the landing made, on a copy stopped at a jump of the server's counter. */
    @Test
    fun onAStoppedCopyTurnOnAsksNothingAndAnUnlockInASetUpLandsOnTheList() {
        val b = Bed()
        b.off()
        b.fakeContent().stopAtJump()
        b.seen()
        assertTrue(assertNotNull(b.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        b.direct()
        assertEquals(0, b.asks.starts, "stopped: nothing asked")

        val c = Bed()
        c.off()
        c.enrolPast()
        c.fakeContent().stopAtJump()
        c.seen()
        c.lock()
        c.unlock()
        assertTrue(assertNotNull(c.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: still stopped")
        assertNotNull(c.twoStep()?.enrolment, "the bed: the set-up stands")
        assertFalse(c.m.settingsOnShow(), "stopped: the list")
        b.noOtherAsked()
        c.noOtherAsked()
        b.crashes.none()
        c.crashes.none()
    }
}
