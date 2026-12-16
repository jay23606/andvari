package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskOperatorResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** One request for help: the screen it was asked for and the address as sent. */
private class HelpAsked(val screen: EntryScreen.AskOperator, val email: String)

/** The engine's fake, keeping each request for help, each way back and each call of the mailbox value; it may hold or answer by itself. */
private class HelpRecorder(val inner: FaultyEngine) : AppApi by inner {
    val asked = ArrayList<HelpAsked>()
    var backs = 0
    var withValue = 0
    var opened = 0
    var hold: CompletableDeferred<Unit>? = null

    /** Where set, the answer given without asking the fake, so the screen stays on show. */
    var answer: AskOperatorResult? = null

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun requestOperatorHelp(screen: EntryScreen.AskOperator, email: String): AskOperatorResult {
            asked += HelpAsked(screen, email)
            hold?.await()
            return answer ?: inner.entry.requestOperatorHelp(screen, email)
        }

        override suspend fun requestOperatorHelpWithValue(screen: EntryScreen.AskOperator, email: String, mailboxValue: String): AskOperatorResult {
            withValue++
            return inner.entry.requestOperatorHelpWithValue(screen, email, mailboxValue)
        }

        override fun openMailboxValue(screen: EntryScreen.AskOperator) {
            opened++
            inner.entry.openMailboxValue(screen)
        }

        override fun back(): Boolean {
            backs++
            return inner.entry.back()
        }
    }
}

/** The iPhone's model and screens over the screen that asks the operator for help. */
private class HelpBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.ASK_OPERATOR))
    val api = HelpRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.AskOperator = assertIs(api.snapshot.entry, "the bed: the screen that asks the operator is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** From wherever, without reading a list, to this screen again in a journey of its own. */
    fun again() {
        screens.actions.startOver()
        seen()
        faulty.fake.entry.openSignIn(assertIs(api.snapshot.entry, "the bed: the first screen"))
        seen()
        faulty.fake.entry.openForgot(assertIs(api.snapshot.entry, "the bed: the sign-in's choice"))
        seen()
        faulty.fake.entry.openAskOperator(assertIs(api.snapshot.entry, "the bed: the forgotten password"))
        seen()
        val server = assertIs<EntryScreen.SignInServer>(api.snapshot.entry, "the bed: the server's choice")
        crashes.scope.launch { faulty.fake.entry.chooseOwnServer(server, FakeScenes.FAMILY_ORIGIN) }
        seen()
        val gate = api.snapshot.entry
        if (gate is EntryScreen.TrustGate) {
            crashes.scope.launch { faulty.fake.entry.confirmTrustGate(gate) }
            seen()
        }
        shown()
    }

    companion object {
        const val PREFIX = "askOperator."
        const val TITLE = "askOperator.title"
        const val INSTANCE = "askOperator.instance"
        const val ORIGIN = "askOperator.origin"
        const val SELF_NAMED = "askOperator.selfNamed"
        const val WHO_CAN = "askOperator.whoCan"
        const val EMAIL = "askOperator.email"
        const val ASK = "askOperator.ask"
        const val GAP = "askOperator.gap"
        const val BACK = "askOperator.back"
    }
}

/**
 * The screen that asks the server's operator for help drawn as rows: the title, the server as the sign-in names it, the
 * line on who can help, the address, the main press and the way back; the press asking once with the address trimmed
 * for the screen at the tap, and nothing of the screen's mailbox value drawn or sent.
 */
class IphoneAskOperatorRowsTest {
    private val address = "  ada@example.com "

    private fun expectedIds(screen: EntryScreen.AskOperator): List<String> {
        val ids = arrayListOf("askOperator.mark", HelpBed.TITLE)
        if (screen.instance.name.isNotEmpty()) ids += HelpBed.INSTANCE
        ids += HelpBed.ORIGIN
        if (screen.instance.selfNamed) ids += HelpBed.SELF_NAMED
        ids += listOf(HelpBed.WHO_CAN, HelpBed.EMAIL, HelpBed.ASK, HelpBed.GAP, HelpBed.BACK)
        return ids
    }

    /** The rows of a screen made from the shown one, with its mailbox value's field open or not, under a key of the case's own. */
    private fun rowsWith(b: HelpBed, open: Boolean): IphoneRowList {
        val s = b.api.snapshot
        val on = b.shown()
        val screen = EntryScreen.AskOperator(assertNotNull(on.flow, "the bed: a journey"), on.instance, open)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, false)
        return IphoneEntryRows.askOperator(b.screens.form, "case", { snap }, b.screens.actions)
    }

    /** Attack: a row missing or out of the phone's order, an id twice, a line by another key, a secret field, a mailbox value's row. */
    @Test
    fun theList() {
        val b = HelpBed()
        val shown = b.shown()
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "the screen's key")
        val mailbox = setOf(IphoneText.of(CopyKey.ASSIST_MAILBOX_VALUE_LINE).shown(), IphoneText.of(CopyKey.ASSIST_MAILBOX_VALUE_FIELD).shown())
        for ((what, list) in listOf("on show" to l, "closed" to rowsWith(b, false), "open" to rowsWith(b, true))) {
            val all = b.all(list).map { it.id }
            assertEquals(all.size, all.toSet().size, "$what: no two rows share an id: $all")
            assertEquals(expectedIds(shown), b.ids(list), "$what: the phone's order")
            assertEquals(IphoneText.of(CopyKey.ASK_THE_OPERATOR).shown(), b.row<IphoneRow.Title>(HelpBed.TITLE, list).text.shown(), "$what: the title by its key")
            val who = b.row<IphoneRow.Line>(HelpBed.WHO_CAN, list)
            assertEquals(IphoneText.of(CopyKey.ASK_OPERATOR_WHO_CAN).shown(), who.text.shown(), "$what: who can help, by its key")
            assertEquals(IphoneLineLook.QUIET, who.look, "$what: quiet")
            val input = b.row<IphoneRow.Input>(HelpBed.EMAIL, list)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.EMAIL_FIELD).shown(), input.label.shown(), "$what: the field's label")
            assertEquals(IphoneInputKind.EMAIL, input.kind, "$what: the kind for an address")
            assertFalse(input.kind.secret, "$what: not a secret kind")
            assertTrue(input.echo, "$what: the address is echoed")
            val ask = b.row<IphoneRow.Press>(HelpBed.ASK, list)
            assertEquals(IphoneText.of(CopyKey.ASK_THE_OPERATOR).shown(), ask.label.shown(), "$what: the press by its key")
            assertEquals(IphonePressStyle.MAIN, ask.style, "$what: the main press")
            assertEquals(listOf(HelpBed.EMAIL), ask.sends, "$what: the press sends the address")
            assertFalse(ask.enabled, "$what: not enabled while the field is blank")
            assertIs<IphoneRow.Back>(b.all(list).single { it.id == HelpBed.BACK }, "$what: the way back")
            assertTrue(all.none { it.contains("mailbox", ignoreCase = true) }, "$what: no id of the mailbox value")
            assertTrue(b.all(list).none { r -> (r is IphoneRow.Line && r.text.shown() in mailbox) || (r is IphoneRow.Press && r.label.shown() in mailbox) || (r is IphoneRow.Input && r.label.shown() in mailbox) }, "$what: no row of the mailbox value")
        }
        assertEquals(0, b.api.opened, "the mailbox value's field never opened")
        b.crashes.none()
    }

    /** Attack: the address untrimmed, another screen sent, a doubled tap asking twice, a blank address asking something. */
    @Test
    fun thePressAsksOnceWithTheAddressTrimmed() {
        val b = HelpBed()
        val screen = b.shown()
        b.screens.rows
        b.screens.typed(HelpBed.EMAIL, address)
        b.api.hold = CompletableDeferred()
        val kept = b.row<IphoneRow.Press>(HelpBed.ASK)
        assertTrue(kept.enabled, "enabled with an address")
        kept.tap.press(mapOf(HelpBed.EMAIL to address))
        kept.tap.press(mapOf(HelpBed.EMAIL to address))
        assertNotNull(b.api.hold).complete(Unit)
        val one = b.api.asked.single()
        assertSame(screen, one.screen, "the screen on show")
        assertEquals(address.trim(), one.email, "the address, trimmed")
        b.crashes.none()

        for (blank in listOf("", "   ")) {
            val c = HelpBed()
            c.screens.rows
            c.screens.typed(HelpBed.EMAIL, blank)
            val ask = c.row<IphoneRow.Press>(HelpBed.ASK)
            assertFalse(ask.enabled, "'$blank': not enabled")
            ask.tap.press(mapOf(HelpBed.EMAIL to blank))
            ask.tap.press(mapOf(HelpBed.EMAIL to address))
            assertTrue(c.api.asked.isEmpty(), "'$blank': nothing asked")
            c.crashes.none()
        }
    }

    /** Attack: the address lost or the press left disabled after an answer that keeps the screen, or after none. */
    @Test
    fun theAddressStaysAfterAnAnswerThatKeepsTheScreen() {
        val answers: List<AskOperatorResult?> = AskOperatorResult.entries.filter { it != AskOperatorResult.DONE } + listOf(null)
        for (answer in answers) {
            val what = answer?.name ?: "no answer"
            val b = HelpBed()
            val screen = b.shown()
            b.screens.rows
            b.screens.typed(HelpBed.EMAIL, address)
            if (answer == null) b.faulty.membersThrow = true else b.api.answer = answer
            b.row<IphoneRow.Press>(HelpBed.ASK).tap.press(mapOf(HelpBed.EMAIL to address))
            b.faulty.heal()
            b.seen()
            assertSame(screen, b.api.snapshot.entry, "$what: the bed: the screen stays on show")
            assertFalse(b.api.snapshot.busy, "$what: the bed: not busy")
            val l = b.screens.rows
            assertEquals(address, b.screens.form.echoed(HelpBed.EMAIL), "$what: the address still in the field")
            val ask = b.row<IphoneRow.Press>(HelpBed.ASK, l)
            assertTrue(ask.enabled, "$what: the press enabled again")
            ask.tap.press(mapOf(HelpBed.EMAIL to address))
            assertEquals(2, b.api.asked.size, "$what: asked again")
            assertEquals(address.trim(), b.api.asked.last().email, "$what: the address, trimmed, again")
            b.crashes.none()
        }
    }

    /** Attack: the press or the way back enabled or acting while the engine is busy, the press not drawn busy. */
    @Test
    fun nothingWhileBusy() {
        val b = HelpBed()
        b.screens.rows
        b.screens.typed(HelpBed.EMAIL, address)
        val keptAsk = b.row<IphoneRow.Press>(HelpBed.ASK)
        val keptBack = b.row<IphoneRow.Back>(HelpBed.BACK)
        assertTrue(keptAsk.enabled, "the bed: the press enabled before")
        b.holdBusy()
        val busy = b.screens.rows
        val ask = b.row<IphoneRow.Press>(HelpBed.ASK, busy)
        val back = b.row<IphoneRow.Back>(HelpBed.BACK, busy)
        assertFalse(ask.enabled, "the press disabled while busy")
        assertTrue(ask.busy, "the press drawn busy while busy")
        assertFalse(back.enabled, "the way back disabled while busy")
        val before = b.api.snapshot.entry
        keptAsk.tap.press(mapOf(HelpBed.EMAIL to address))
        ask.tap.press(mapOf(HelpBed.EMAIL to address))
        keptBack.tap.press(emptyMap())
        back.tap.press(emptyMap())
        assertTrue(b.api.asked.isEmpty(), "nothing asked while busy")
        assertEquals(0, b.api.backs, "no way back while busy")
        assertSame(before, b.api.snapshot.entry, "the screen stays on show")
        b.crashes.none()
    }

    /** Attack: the way back asking the operator or going back twice; a kept press acting on another screen or journey. */
    @Test
    fun theWayBackAndAKeptPress() {
        val b = HelpBed()
        val before = b.shown()
        b.screens.rows
        b.screens.typed(HelpBed.EMAIL, address)
        val kept = b.row<IphoneRow.Press>(HelpBed.ASK)
        assertTrue(kept.enabled, "the bed: the press enabled")
        val back = b.row<IphoneRow.Back>(HelpBed.BACK)
        assertEquals(IphoneText.ph(IphonePlaceholder.BACK).shown(), back.label.shown(), "the way back's label")
        assertIs<IphoneRow.Gap>(b.all().single { it.id == HelpBed.GAP }, "a gap before it")
        back.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.backs, "the engine's back, once")
        assertNotSame<Any?>(before, b.api.snapshot.entry, "the way back leaves the screen")
        assertTrue(b.api.asked.isEmpty(), "nothing asked of the operator")
        b.screens.rows
        kept.tap.press(mapOf(HelpBed.EMAIL to address))
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "a kept press asks nothing on another screen")

        b.again()
        val other = b.shown()
        assertNotSame(before.flow, other.flow, "the bed: another journey")
        val l = b.screens.rows
        kept.tap.press(mapOf(HelpBed.EMAIL to address))
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "a kept press asks nothing on another journey's same screen")
        assertEquals("", b.screens.form.echoed(HelpBed.EMAIL), "the address not kept for another journey")
        assertFalse(b.row<IphoneRow.Press>(HelpBed.ASK, l).enabled, "its press not enabled")
        b.crashes.none()
    }

    /** Attack: a text that has a mailbox value's form, or any text, going out with the call that carries one. */
    @Test
    fun theCallWithAMailboxValueIsNeverMade() {
        for (typed in listOf(address, "ABCD-EFGH-JKMN-PQRS", "abcd efgh jkmn pqrs ada@example.com", "ada@example.com ABCDEFGHJKMNPQRS")) {
            val b = HelpBed()
            b.screens.rows
            b.screens.typed(HelpBed.EMAIL, typed)
            b.row<IphoneRow.Press>(HelpBed.ASK).tap.press(mapOf(HelpBed.EMAIL to typed))
            b.seen()
            assertEquals(1, b.api.asked.size, "'$typed': asked once, without a value")
            assertEquals(0, b.api.withValue, "'$typed': never the call with a value")
            assertEquals(0, b.api.opened, "'$typed': the value's field never opened")
            b.crashes.none()
        }
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds
        val prefixes = drawnEntryPrefixes
        var shownHere = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertEquals(keyWithVault(b.screens.form, place, s, l), l.screenKey, "$scene: its key")
            val shown = place.screen
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            when {
                shown != null && shown in built -> assertEquals(built[shown], own, "$scene: its ids")
                shown != null && shown in prefixes -> {
                    if (shown == EntryScreen.AskOperator::class) shownHere++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(shownHere >= 1, "the bed: a scene shows the screen: $shownHere")
    }
}
