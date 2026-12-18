package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fake as the engine, with the ask on show replaced by [asking] while it is set; the fake itself does not move for it. */
private class AskDoctored(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
    var asking: AskState.Asking? = null
    val followed = MutableStateFlow(fake.snapshot)

    override val snapshots: StateFlow<AppSnapshot> get() = followed

    override val snapshot: AppSnapshot
        get() {
            val s = fake.snapshot
            val a = asking ?: return s
            return AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, s.busy, ask = a, askAgainOn = s.askAgainOn)
        }
}

/** The fake as the engine, keeping the characters an answer was handed and what they said at the call, answering nothing. */
private class AnswerKeeper(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
    var handed: CharArray? = null
    var saidAtCall: String? = null

    override fun answerAskWithPassword(password: CharArray) {
        handed = password
        saidAtCall = password.concatToString()
    }
}

/** The iPhone's model and screens over the fake with the vault open and one login in it; [asks] false: an engine that does not ask. */
private class AskBed(asks: Boolean = true, wrap: ((FakeAppApi) -> AppApi)? = null) {
    val crashes = Crashes()
    val fake = fake(FakeScene.VAULTS)
    val api: AppApi = wrap?.invoke(fake) ?: if (asks) fake else CountingLinks(fake)

    /** The model's own clock, in the case's hand; it stands at zero unless a case moves it. */
    val clock = HandClock(0L)
    val m = model(api, crashes, clock.read)
    val screens = IphoneScreens(m, crashes.scope, {})
    val itemId: String = assertNotNull(fake.fakeContent, "the bed: the vault is open").seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", STORED, "https://bank.example")

    /** What each call back of a request handed over, in order. */
    val got = ArrayList<String?>()

    init {
        assertEquals(AppPhase.UNLOCKED, fake.snapshot.phase, "the bed: the vault is open")
        seen()
    }

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }

    fun panel(): IphoneRow.Ask? = all().filterIsInstance<IphoneRow.Ask>().singleOrNull { it.id == PANEL }

    /** A request of the item's password for [use], raised on the fake itself. */
    fun request(use: SecretUse) {
        fake.requestSecret(itemId, SecretField.PASSWORD, use) { got += it }
        seen()
    }

    /** Confirm pressed on the panel on show with [typed] in its field. */
    fun confirm(typed: String) {
        assertNotNull(panel(), "the bed: the panel stands").yes.tap.press(mapOf(FIELD to typed))
        seen()
    }

    fun input(): IphoneRow.Input = assertIs<IphoneRow.Input>(all().single { it.id == FIELD })

    fun switch(): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all().single { it.id == SWITCH })

    /** Every id and every text a person or a screen reader meets on the page on show. */
    fun words(): List<String> = all().flatMap { r ->
        listOf(r.id) + when (r) {
            is IphoneRow.Line -> listOf(r.text.shown())
            is IphoneRow.Title -> listOf(r.text.shown())
            is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
            is IphoneRow.Ask -> listOf(r.question.shown())
            is IphoneRow.Input -> listOf(r.label.shown())
            is IphoneRow.Pick -> listOfNotNull(r.label.shown(), r.detail?.shown())
            else -> emptyList()
        }
    }
}

/**
 * The ask before a secret is shown or copied, as the iPhone draws it: one sheet over whichever page of the open vault
 * stands, with its title, the quiet line, the master password field and its two answers; the Settings switch; and the
 * lock screen's line after the lock that five wrong answers bring. Drawn only where the engine asks.
 */
class IphoneAskAgainRowsTest {
    private fun place(b: AskBed, page: String) {
        when (page) {
            "item" -> b.screens.actions.openItem(b.itemId)
            "settings" -> b.screens.actions.openSettings()
            else -> Unit
        }
        b.seen()
    }

    private fun Any?.placeholder(): IphonePlaceholder = assertIs<IphoneText.Ph>(this).placeholder

    @Test
    fun anEngineThatDoesNotAskDrawsNoPanelAndNoSwitchOnAnyPage() {
        for (page in listOf("list", "item", "settings")) {
            val b = AskBed(asks = false)
            place(b, page)
            // An ask stands in the engine's own snapshot: the model's engine still does not ask.
            b.request(SecretUse.SHOW)
            assertTrue(b.fake.snapshot.ask is AskState.Asking, "$page: the bed: an ask stands")
            val ids = b.ids()
            assertTrue(ids.none { it.startsWith("ask.") }, "$page: no panel: $ids")
            assertTrue(ids.none { it.startsWith("vault.settings.ask.") }, "$page: no switch: $ids")
            assertNull(b.m.askAgain, page)
            b.crashes.none()
        }
    }

    @Test
    fun aShowACopyAndTurningTheSwitchOffEachStandAsOneSheetWithTheirTitle() {
        for (page in listOf("list", "item", "settings")) {
            val b = AskBed()
            place(b, page)
            assertNull(b.panel(), "$page: nothing before a request")
            b.request(SecretUse.SHOW)
            val ask = assertNotNull(b.panel(), "$page: the panel stands")
            assertTrue(ask.over, page)
            assertTrue(ask.sheet, page)
            assertEquals(IphonePlaceholder.ASK_TITLE_SHOW, ask.question.placeholder(), page)
            assertEquals(listOf(LINE, FIELD), ask.body.map { it.id }, page)
            val line = assertIs<IphoneRow.Line>(ask.body[0])
            assertEquals(IphonePlaceholder.ASK_LINE, line.text.placeholder())
            assertEquals(IphoneLineLook.QUIET, line.look)
            val field = assertIs<IphoneRow.Input>(ask.body[1])
            assertEquals(IphonePlaceholder.ASK_PASSWORD_FIELD, field.label.placeholder())
            assertEquals(IphoneInputKind.MASTER_PASSWORD, field.kind)
            assertTrue(field.eye)
            assertFalse(field.strength)
            assertFalse(field.echo)
            assertEquals(CONFIRM, ask.yes.id)
            assertEquals(IphonePlaceholder.ASK_CONFIRM, ask.yes.label.placeholder())
            assertTrue(ask.yes.enabled, "$page: confirm stands enabled")
            assertEquals(CANCEL, ask.no.id)
            assertEquals(CopyKey.CANCEL.english, ask.no.label.shown())
            assertEquals(1, b.all().count { it is IphoneRow.Ask && it.id == PANEL }, "$page: drawn once")

            ask.no.tap.press(emptyMap())
            b.seen()
            assertNull(b.panel(), "$page: cancel takes it away")
            assertEquals(listOf<String?>(null), b.got, "$page: the action heard nothing but null")

            b.request(SecretUse.CLIPBOARD_COPY)
            val copy = assertNotNull(b.panel(), "$page: the copy's panel")
            assertEquals(IphonePlaceholder.ASK_TITLE_COPY, copy.question.placeholder())
            assertEquals(listOf(LINE, FIELD), copy.body.map { it.id })
            copy.no.tap.press(emptyMap())
            b.seen()
            b.crashes.none()
        }

        // The switch: on by default, off only after the ask, on again at once.
        val b = AskBed()
        place(b, "settings")
        val ids = b.ids()
        val at = ids.indexOf(SWITCH)
        assertEquals("vault.settings.quick.turnOff", ids[at - 1], "right under the quick-unlock card: $ids")
        assertEquals(SWITCH_LINE, ids[at + 1])
        assertTrue(b.switch().onOff)
        assertTrue(b.switch().chosen, "on by default")
        assertEquals(IphonePlaceholder.ASK_SETTING_ROW, b.switch().label.placeholder())
        val explanation = assertIs<IphoneRow.Line>(b.all().single { it.id == SWITCH_LINE })
        assertEquals(IphonePlaceholder.ASK_SETTING_LINE_MASTER, explanation.text.placeholder())
        assertEquals(IphoneLineLook.QUIET, explanation.look)
        b.switch().tap.press(emptyMap())
        b.seen()
        val off = assertNotNull(b.panel(), "turning it off is asked")
        assertEquals(IphonePlaceholder.ASK_TITLE_SETTING_OFF, off.question.placeholder())
        assertEquals(listOf(FIELD), off.body.map { it.id }, "no quiet line for the switch")
        assertTrue(b.switch().chosen, "still on while it is asked")
        b.confirm(FakeScenes.PASSWORD)
        assertNull(b.panel())
        assertFalse(b.switch().chosen, "off after the yes")
        b.switch().tap.press(emptyMap())
        b.seen()
        assertNull(b.panel(), "turning it on asks nothing")
        assertTrue(b.switch().chosen, "on at once")
        b.crashes.none()
    }

    @Test
    fun aWrongAnswerKeepsTheSheetSaysSoAndTheTypedTextStandsNowhere() {
        val b = AskBed()
        b.request(SecretUse.SHOW)
        val before = b.input().reset
        b.confirm(TYPED_WRONG)
        val ask = assertNotNull(b.panel(), "the panel still stands")
        assertEquals(listOf(LINE, FIELD, SAID), ask.body.map { it.id })
        val said = assertIs<IphoneRow.Line>(ask.body[2])
        assertEquals(IphonePlaceholder.ASK_WRONG_ANSWER, said.text.placeholder())
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertTrue(b.input().reset > before, "the field let its text go")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(TYPED_WRONG) }, "the form keeps nothing of it")
        assertTrue(b.got.isEmpty(), "the action did not run")
        for (page in listOf("list", "item", "settings")) {
            place(b, page)
            val found = b.words().filter { it.contains(TYPED_WRONG) }
            assertTrue(found.isEmpty(), "$page: nowhere: $found")
            assertNotNull(b.panel(), "$page: the panel stands")
            if (page == "item") {
                b.screens.actions.closeItem()
                b.seen()
            }
        }
        b.crashes.none()
    }

    @Test
    fun theRightAnswerRunsTheActionOnceAndTheGraceAsksNothing() {
        val b = AskBed()
        b.request(SecretUse.SHOW)
        b.confirm(FakeScenes.PASSWORD)
        assertNull(b.panel(), "the panel is gone")
        assertTrue(b.ids().none { it.startsWith("ask.") })
        assertEquals(listOf<String?>(STORED), b.got, "the action ran once, with the value")
        b.request(SecretUse.SHOW)
        assertNull(b.panel(), "nothing asked inside the grace")
        assertEquals(listOf<String?>(STORED, STORED), b.got)

        // An empty field asks nothing and counts nothing.
        val e = AskBed()
        e.request(SecretUse.SHOW)
        e.confirm("")
        val stands = assertNotNull(e.panel(), "still asked")
        assertEquals(listOf(LINE, FIELD), stands.body.map { it.id }, "no wrong line for an empty field")
        assertEquals(0, (e.fake.snapshot.ask as AskState.Asking).wrongTries)
        b.crashes.none()
        e.crashes.none()
    }

    @Test
    fun aLockOrASignOutWhileTheSheetStandsTakesItAwayAndTheActionGetsNull() {
        val locked = AskBed()
        locked.request(SecretUse.SHOW)
        assertNotNull(locked.panel(), "the bed: the panel stands")
        locked.fake.lock()
        locked.seen()
        assertEquals(AppPhase.LOCKED, locked.fake.snapshot.phase)
        assertTrue(locked.ids().none { it.startsWith("ask.") }, "${locked.ids()}")
        assertEquals(listOf<String?>(null), locked.got, "null, never the value")
        locked.crashes.none()

        val out = AskBed()
        out.request(SecretUse.CLIPBOARD_COPY)
        assertNotNull(out.panel(), "the bed: the panel stands")
        out.m.run({
            val check = signOutCheck()
            if (check != null && check.needsConfirmation) signOutConfirmed(check) else signOut()
        })
        out.seen()
        assertTrue(out.fake.snapshot.phase != AppPhase.UNLOCKED, "the bed: signed out")
        assertTrue(out.ids().none { it.startsWith("ask.") }, "${out.ids()}")
        assertEquals(listOf<String?>(null), out.got, "null, never the value")
        out.crashes.none()
    }

    @Test
    fun duringAWaitTheWaitLineStandsWithItsSecondsAndConfirmIsOff() {
        var doctored: AskDoctored? = null
        val b = AskBed(wrap = { f -> AskDoctored(f).also { doctored = it } })
        val api = assertNotNull(doctored)
        val start = 1_800_000_000_000L
        var clock = start
        api.asking = AskState.Asking(b.itemId, SecretUse.SHOW, AskMethod.PASSWORD, 3, start + 4_200L)
        api.followed.value = api.snapshot
        b.seen()
        // Before the app hands its wall clock in, the wait stands uncounted: Confirm off, no seconds made up.
        val uncounted = assertNotNull(b.panel(), "the panel stands")
        assertEquals(IphonePlaceholder.ASK_WRONG_ANSWER, assertIs<IphoneRow.Line>(uncounted.body[2]).text.placeholder())
        assertFalse(uncounted.yes.enabled)
        b.m.askWallClock = { clock }
        val ask = assertNotNull(b.panel(), "the panel stands")
        assertEquals(listOf(LINE, FIELD, SAID), ask.body.map { it.id })
        val said = assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(ask.body[2]).text)
        assertEquals(IphonePlaceholder.ASK_WAIT, said.placeholder)
        assertEquals(listOf("5"), said.args, "whole seconds, rounded up")
        assertEquals(IphoneLineLook.ERROR, (ask.body[2] as IphoneRow.Line).look)
        assertFalse(ask.yes.enabled, "no answer during the wait")

        clock = start + 3_500L
        val one = assertNotNull(b.panel())
        assertEquals(IphonePlaceholder.ASK_WAIT_ONE, assertIs<IphoneRow.Line>(one.body[2]).text.placeholder())
        assertFalse(one.yes.enabled)

        clock = start + 4_200L
        val over = assertNotNull(b.panel())
        assertEquals(listOf(LINE, FIELD), over.body.map { it.id }, "the wait is over: nothing said")
        assertTrue(over.yes.enabled)
        b.crashes.none()
    }

    @Test
    fun whileAnAskCarriesAWaitEachTickMovesTheBeatAndWithoutAWaitItStays() {
        var doctored: AskDoctored? = null
        val b = AskBed(wrap = { f -> AskDoctored(f).also { doctored = it } })
        val api = assertNotNull(doctored)
        val start = 1_800_000_000_000L
        var wall = start
        b.m.askWallClock = { wall }
        fun stand(asking: AskState.Asking?) {
            api.asking = asking
            api.followed.value = api.snapshot
            b.seen()
        }
        fun ticked(): Long {
            b.clock.now += 1_000L
            b.m.tick()
            return b.m.codeBeat.value
        }

        // An ask with no wait, after one wrong answer: the ticks leave the beat as it is.
        stand(AskState.Asking(b.itemId, SecretUse.SHOW, AskMethod.PASSWORD, 1, null))
        assertNotNull(b.panel(), "the bed: the panel stands")
        val still = b.m.codeBeat.value
        assertEquals(still, ticked(), "no wait: the beat stays")
        assertEquals(still, ticked(), "no wait: the beat stays a second later too")

        // The ask carries a wait: a tick in a later second moves the beat, so its seconds are read again.
        stand(AskState.Asking(b.itemId, SecretUse.SHOW, AskMethod.PASSWORD, 3, start + 4_200L))
        assertFalse(assertNotNull(b.panel()).yes.enabled, "the bed: no answer during the wait")
        val before = b.m.codeBeat.value
        val during = ticked()
        assertNotEquals(before, during, "during the wait the tick moves the beat")

        // The wall clock is past the wait while the snapshot still carries it: the tick still moves the beat, and the
        // rows read after it let the answer be given again.
        wall = start + 4_200L
        val after = ticked()
        assertNotEquals(during, after, "past the wait the tick still moves the beat")
        val over = assertNotNull(b.panel(), "the panel stands")
        assertEquals(listOf(LINE, FIELD), over.body.map { it.id }, "no wait line")
        assertTrue(over.yes.enabled, "confirm is on again")

        // No ask at all: the ticks leave the beat as it is.
        stand(null)
        assertNull(b.panel(), "the bed: no panel")
        val none = b.m.codeBeat.value
        assertEquals(none, ticked(), "no ask: the beat stays")
        assertEquals(none, ticked(), "no ask: the beat stays a second later too")
        b.crashes.none()
    }

    @Test
    fun fiveWrongAnswersLockAndTheLockScreenSaysWhyWithQuickUnlockAsTheEngineSays() {
        val b = AskBed()
        b.request(SecretUse.SHOW)
        repeat(4) { n ->
            b.confirm(TYPED_WRONG)
            assertNotNull(b.panel(), "after wrong answer ${n + 1} the panel still stands")
        }
        b.confirm(TYPED_WRONG)
        assertEquals(AppPhase.LOCKED, b.fake.snapshot.phase, "the fifth locks")
        val ids = b.ids()
        assertTrue(ids.none { it.startsWith("ask.") }, "$ids")
        val line = assertIs<IphoneRow.Line>(b.all().single { it.id == "lock.askLocked" })
        assertEquals(IphonePlaceholder.ASK_LOCKED_WRONG, line.text.placeholder())
        assertTrue(ids.indexOf("lock.askLocked") < ids.indexOf("lock.password"), "with the lock screen's lines, above the field")
        val locked = assertNotNull(b.api.snapshot.locked)
        assertEquals(locked.quickUnlock, "lock.quick" in ids, "quick unlock exactly as the engine's flag says")
        // The fake gives the one way: after this lock only the master password opens.
        assertFalse(locked.quickUnlock)
        assertEquals(listOf<String?>(null), b.got)
        b.crashes.none()
    }

    /** The status lines among [rows]: the ids of the lines that carry an announce key. */
    private fun statusIds(rows: List<IphoneRow>): List<String> = rows.filter { it is IphoneRow.Line && it.announceKey != null }.map { it.id }

    private fun saidKey(b: AskBed): String? = assertIs<IphoneRow.Line>(assertNotNull(b.panel(), "the panel stands").body.single { it.id == SAID }).announceKey

    /**
     * Attack: the line after a wrong answer is not a status line, keeps no key from one drawing to the next (a screen
     * reader would say it at every redraw), keeps the same key at the next wrong answer (the new answer would go unsaid),
     * or another line of the sheet or the page is one.
     */
    @Test
    fun theLineAfterAWrongAnswerIsAStatusLineWithOneKeyPerWrongAnswer() {
        val b = AskBed()
        b.request(SecretUse.SHOW)
        assertEquals(emptyList<String>(), statusIds(b.all()), "no status line before an answer")
        b.confirm(TYPED_WRONG)
        val first = assertNotNull(saidKey(b), "a status line after the first wrong answer")
        assertEquals(listOf(SAID), statusIds(b.all()), "the only one")
        b.seen()
        assertEquals(first, saidKey(b), "the same key at the next drawing")
        b.confirm(TYPED_WRONG)
        assertEquals(2, (b.fake.snapshot.ask as AskState.Asking).wrongTries, "the bed: a second wrong answer")
        val second = assertNotNull(saidKey(b), "a status line after the second wrong answer")
        assertNotEquals(first, second, "a new wrong answer is a new appearance")
        assertEquals(listOf(SAID), statusIds(b.all()), "still the only one")
        b.crashes.none()
    }

    /**
     * Attack: the line of a wait is said at each of its seconds or again when the wait ends and the wrong-answer line
     * stands in its place: its key moves with its words.
     */
    @Test
    fun theWaitsSecondsAndItsEndKeepTheKeyOfTheAnswerThatBroughtIt() {
        var doctored: AskDoctored? = null
        val b = AskBed(wrap = { f -> AskDoctored(f).also { doctored = it } })
        val api = assertNotNull(doctored)
        val start = 1_800_000_000_000L
        var clock = start
        api.asking = AskState.Asking(b.itemId, SecretUse.SHOW, AskMethod.PASSWORD, 3, start + 4_200L)
        api.followed.value = api.snapshot
        b.seen()
        val uncounted = assertNotNull(saidKey(b), "a status line before the clock is handed in")
        b.m.askWallClock = { clock }
        val words = ArrayList<String>()
        val keys = ArrayList<String?>()
        for (at in listOf(0L, 1_500L, 3_500L)) {
            clock = start + at
            val line = assertIs<IphoneRow.Line>(assertNotNull(b.panel()).body.single { it.id == SAID })
            val t = line.text
            words += if (t is IphoneText.Ph) t.placeholder.name + t.args else t.shown()
            keys += line.announceKey
        }
        assertEquals(3, words.distinct().size, "the bed: the wait's words change with its seconds: $words")
        assertEquals(listOf<String?>(uncounted, uncounted, uncounted), keys, "one key through the wait")
        b.crashes.none()
    }

    /** Attack: the lock screen's line after five wrong answers is not a status line, its key moves, or another line is one. */
    @Test
    fun theLockScreensLineAfterFiveWrongAnswersIsItsOnlyStatusLine() {
        val b = AskBed()
        b.request(SecretUse.SHOW)
        repeat(5) { b.confirm(TYPED_WRONG) }
        assertEquals(AppPhase.LOCKED, b.fake.snapshot.phase, "the bed: the fifth locks")
        val first = assertNotNull(assertIs<IphoneRow.Line>(b.all().single { it.id == "lock.askLocked" }).announceKey, "a status line")
        assertEquals(listOf("lock.askLocked"), statusIds(b.all()), "the only one")
        b.seen()
        assertEquals(first, assertIs<IphoneRow.Line>(b.all().single { it.id == "lock.askLocked" }).announceKey, "the same key at the next drawing")
        b.crashes.none()
    }

    @Test
    fun theTypedTextReachesTheEngineAsCharactersThatAreZeroedAfterTheCall() {
        var keeper: AnswerKeeper? = null
        val b = AskBed(wrap = { f -> AnswerKeeper(f).also { keeper = it } })
        val k = assertNotNull(keeper)
        b.request(SecretUse.SHOW)
        b.m.answerAsk(TYPED_WRONG)
        assertEquals(TYPED_WRONG, k.saidAtCall, "the engine was handed the typed text")
        val handed = assertNotNull(k.handed)
        assertEquals(TYPED_WRONG.length, handed.size)
        assertTrue(handed.all { it == Char(0) }, "every character is zero after the call")
        b.crashes.none()
    }
}

private const val STORED = "pw-a1"
private const val TYPED_WRONG = "k9-not-the-one"
private const val PANEL = "ask.panel"
private const val LINE = "ask.line"
private const val FIELD = "ask.password"
private const val SAID = "ask.said"
private const val CONFIRM = "ask.confirm"
private const val CANCEL = "ask.cancel"
private const val SWITCH = "vault.settings.ask.switch"
private const val SWITCH_LINE = "vault.settings.ask.line"
