package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.JoinMode
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeServer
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

/** The mark the phone puts before each dot and slash of an origin so that it breaks between its parts. */
private val SIGN_UP_BREAK_MARK: Char = Char(0x200B)

/** One request for a code: the screen it was asked for, the address and the tick as sent. */
private class SignUpAsked(val screen: EntryScreen.SignUpEmail, val email: String, val ageConfirmed: Boolean)

/** The engine's fake, keeping each request for a code; it may hold the call open. */
private class SignUpRecorder(val inner: FaultyEngine) : AppApi by inner {
    val asked = ArrayList<SignUpAsked>()
    var hold: CompletableDeferred<Unit>? = null

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun startSignUp(screen: EntryScreen.SignUpEmail, email: String, ageConfirmed: Boolean): SignUpStartResult {
            asked += SignUpAsked(screen, email, ageConfirmed)
            hold?.await()
            return inner.entry.startSignUp(screen, email, ageConfirmed)
        }
    }
}

/** The iPhone's model and screens over the first step of sign-up. */
private class SignUpBed(scene: FakeScene = FakeScene.SIGN_UP_EMAIL) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = SignUpRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    val family: FakeServer get() =
        faulty.fake.script.server(FakeScenes.FAMILY_ORIGIN) ?: faulty.fake.script.addServer(FakeScenes.FAMILY_ORIGIN, "Family", ServerKind.PRIVATE_SERVER)

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.SignUpEmail = assertIs(api.snapshot.entry, "the bed: the first step of sign-up is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** Back to the first screen, then sign-up on the public instance again, asking the tick or not. */
    fun again(ageAsked: Boolean) {
        faulty.fake.script.publicInstance.ageConfirmRequired = ageAsked
        screens.actions.startOver()
        seen()
        val first = assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "the bed: the first screen")
        crashes.scope.launch { faulty.fake.entry.createAccountOnAndvari(first) }
        seen()
        assertEquals(ageAsked, shown().ageConfirmRequired, "the bed: the tick asked or not")
    }

    /** From wherever, without reading a list, to this step of sign-up on the family server, which asks the tick. */
    fun toFamilySignUp() {
        family.mode = JoinMode.ANYONE
        family.ageConfirmRequired = true
        screens.actions.startOver()
        seen()
        faulty.fake.entry.openOwnServer(assertIs(api.snapshot.entry, "the bed: the first screen"))
        seen()
        val own = assertIs<EntryScreen.OwnServer>(api.snapshot.entry, "the bed: the server's address")
        crashes.scope.launch { faulty.fake.entry.submitServerAddress(own, FakeScenes.FAMILY_ORIGIN) }
        seen()
        val gate = assertIs<EntryScreen.TrustGate>(api.snapshot.entry, "the bed: the Trust Gate")
        crashes.scope.launch { faulty.fake.entry.confirmTrustGate(gate) }
        seen()
        val server = assertIs<EntryScreen.Server>(api.snapshot.entry, "the bed: the server's own screen")
        crashes.scope.launch { faulty.fake.entry.createAccountHere(server) }
        seen()
        assertEquals(FakeScenes.FAMILY_ORIGIN, shown().instance.origin, "the bed: sign-up on the family server")
    }

    /** The rows of a screen made from the shown one with the given parts, under a key of the case's own. */
    fun rowsWith(
        label: InstanceLabel = shown().instance,
        age: Boolean,
        connectWith: String?,
        proving: Boolean,
        percent: Int = 0,
        busy: Boolean = false,
    ): Pair<EntryScreen.SignUpEmail, IphoneRowList> {
        val s = api.snapshot
        val on = shown()
        val screen = EntryScreen.SignUpEmail(assertNotNull(on.flow, "the bed: a journey"), label, age, connectWith, proving, percent)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, busy)
        return screen to IphoneEntryRows.signUpEmail(screens.form, "case", { snap }, screens.actions)
    }

    /** Every text the rows of [list] show. */
    fun texts(list: IphoneRowList = screens.rows): List<String> = all(list).flatMap { r ->
        when (r) {
            is IphoneRow.Title -> listOf(r.text.shown())
            is IphoneRow.Line -> listOf(r.text.shown())
            is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
            is IphoneRow.Back -> listOf(r.label.shown())
            is IphoneRow.Tick -> listOf(r.label.shown())
            is IphoneRow.Waiting -> listOf(r.text.shown())
            is IphoneRow.Input -> listOf(r.label.shown())
            else -> emptyList()
        }
    }

    companion object {
        const val PREFIX = "signUpEmail."
        const val TITLE = "signUpEmail.title"
        const val INSTANCE = "signUpEmail.instance"
        const val ORIGIN = "signUpEmail.origin"
        const val SELF_NAMED = "signUpEmail.selfNamed"
        const val CONNECT_WITH = "signUpEmail.connectWith"
        const val EMAIL = "signUpEmail.email"
        const val AGE = "signUpEmail.age"
        const val WORK = "signUpEmail.work"
        const val SEND = "signUpEmail.send"
        const val GAP = "signUpEmail.gap"
        const val BACK = "signUpEmail.back"
    }
}

/**
 * The first step of sign-up drawn as rows: the title, the server as the sign-in names it, the person the account will
 * connect with, the address, the age tick where the server asks for it, the note while the proof of work runs, the send
 * and the way back; the send asking once with the address trimmed and the tick as it stands, and nothing of the step
 * carried to another screen.
 */
class IphoneSignUpEmailRowsTest {
    private val address = "  ada@example.com "
    private val serverRowIds = setOf(SignUpBed.INSTANCE, SignUpBed.ORIGIN, SignUpBed.SELF_NAMED)

    private fun serverIds(label: InstanceLabel): List<String> {
        val ids = ArrayList<String>()
        if (label.name.isNotEmpty()) ids += SignUpBed.INSTANCE
        ids += SignUpBed.ORIGIN
        if (label.selfNamed) ids += SignUpBed.SELF_NAMED
        return ids
    }

    private fun expectedIds(label: InstanceLabel, age: Boolean, connectWith: Boolean, proving: Boolean): List<String> {
        val ids = ArrayList<String>()
        ids += "signUpEmail.mark"
        ids += SignUpBed.TITLE
        ids += serverIds(label)
        if (connectWith) ids += SignUpBed.CONNECT_WITH
        ids += SignUpBed.EMAIL
        if (age) ids += SignUpBed.AGE
        if (proving) ids += SignUpBed.WORK
        ids += listOf(SignUpBed.SEND, SignUpBed.GAP, SignUpBed.BACK)
        return ids
    }

    /** Attack: a row missing or out of the phone's order, an id twice, the title by another line, the connect line holding more. */
    @Test
    fun theLists() {
        val engine = SignUpBed()
        val shown = engine.shown()
        val l = engine.screens.rows
        assertEquals(IphoneScreenRows.keyOf(engine.screens.form, engine.m.placeOf(engine.api.snapshot), engine.api.snapshot), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        assertEquals(expectedIds(shown.instance, shown.ageConfirmRequired, shown.connectWith != null, shown.provingWork), engine.ids(l), "the engine's own screen")
        engine.crashes.none()

        val connect = "Bo (bo@example.com)"
        for (age in listOf(true, false)) for (withConnect in listOf(true, false)) for (proving in listOf(true, false)) {
            val what = "tick $age, connect $withConnect, proving $proving"
            val b = SignUpBed()
            val (screen, list) = b.rowsWith(age = age, connectWith = if (withConnect) connect else null, proving = proving, percent = 40)
            val all = b.all(list).map { it.id }
            assertEquals(all.size, all.toSet().size, "$what: no two rows share an id: $all")
            assertEquals(expectedIds(screen.instance, age, withConnect, proving), b.ids(list), "$what: the phone's order")
            val title = b.row<IphoneRow.Title>(SignUpBed.TITLE, list)
            assertEquals(IphoneText.of(CopyKey.SERVER_CREATE_ACCOUNT).shown(), title.text.shown(), "$what: the title is the engine's own sentence")
            if (withConnect) {
                val line = b.row<IphoneRow.Line>(SignUpBed.CONNECT_WITH, list)
                assertEquals(connect, line.text.shown(), "$what: the connect line holds the screen's text and nothing else")
                assertEquals(IphoneLineLook.QUIET, line.look, "$what: the connect line quiet")
            }
            val input = b.row<IphoneRow.Input>(SignUpBed.EMAIL, list)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.EMAIL_FIELD).shown(), input.label.shown(), "$what: the field's label")
            assertEquals(IphoneInputKind.EMAIL, input.kind, "$what: an email, not a sign-in's")
            assertTrue(input.echo, "$what: the address is echoed")
            if (age) {
                val tick = b.row<IphoneRow.Tick>(SignUpBed.AGE, list)
                assertEquals(IphoneText.of(CopyKey.AGE_13_OR_OLDER).shown(), tick.label.shown(), "$what: the tick's sentence")
                assertTrue(tick.enabled, "$what: the tick enabled while the engine is not busy")
                assertFalse(tick.on, "$what: the tick starts clear")
            }
            val send = b.row<IphoneRow.Press>(SignUpBed.SEND, list)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.SEND_CODE).shown(), send.label.shown(), "$what: the send's label")
            assertEquals(IphonePressStyle.MAIN, send.style, "$what: the phone's main button")
            assertEquals(listOf(SignUpBed.EMAIL), send.sends, "$what: the send sends the address")
            assertFalse(send.enabled, "$what: the send not enabled while the address is blank")
            assertIs<IphoneRow.Back>(b.all(list).single { it.id == SignUpBed.BACK }, "$what: the way back")
            b.crashes.none()
        }
    }

    /** Attack: the address untrimmed, the tick sent other than as it stands, another screen sent, a doubled tap asking twice. */
    @Test
    fun theSendAsksOnceWithTheAddressTrimmedAndTheTickAsItStands() {
        for (ticked in listOf(true, false)) {
            val b = SignUpBed()
            val screen = b.shown()
            assertTrue(screen.ageConfirmRequired, "the bed: the tick is asked")
            b.screens.rows
            b.screens.tick(SignUpBed.AGE, ticked)
            b.screens.typed(SignUpBed.EMAIL, address)
            assertEquals(ticked, b.row<IphoneRow.Tick>(SignUpBed.AGE).on, "$ticked: the bed: the tick as set")
            b.api.hold = CompletableDeferred()
            val kept = b.row<IphoneRow.Press>(SignUpBed.SEND)
            assertTrue(kept.enabled, "$ticked: the send enabled with an address")
            kept.tap.press(mapOf(SignUpBed.EMAIL to address))
            kept.tap.press(mapOf(SignUpBed.EMAIL to address))
            assertNotNull(b.api.hold).complete(Unit)
            val one = b.api.asked.single()
            assertSame(screen, one.screen, "$ticked: the screen on show")
            assertEquals(address.trim(), one.email, "$ticked: the address, trimmed")
            assertEquals(ticked, one.ageConfirmed, "$ticked: the tick as it stands")
            b.crashes.none()
        }

        val none = SignUpBed()
        none.again(false)
        val screen = none.shown()
        none.screens.rows
        none.screens.tick(SignUpBed.AGE, true)
        none.screens.typed(SignUpBed.EMAIL, address)
        assertTrue(none.all().none { it.id == SignUpBed.AGE }, "no tick where the server does not ask it")
        none.row<IphoneRow.Press>(SignUpBed.SEND).tap.press(mapOf(SignUpBed.EMAIL to address))
        val one = none.api.asked.single()
        assertSame(screen, one.screen, "no tick: the screen on show")
        assertEquals(address.trim(), one.email, "no tick: the address, trimmed")
        assertFalse(one.ageConfirmed, "no tick asked: sent as not ticked")
        none.crashes.none()
    }

    /** Attack: a blank address enabling the send, or a press with a blank address asking something. */
    @Test
    fun aBlankAddressAsksNothing() {
        for (blank in listOf("", "   ")) {
            val b = SignUpBed()
            b.screens.rows
            b.screens.tick(SignUpBed.AGE, true)
            b.screens.typed(SignUpBed.EMAIL, blank)
            val send = b.row<IphoneRow.Press>(SignUpBed.SEND)
            assertFalse(send.enabled, "'$blank': the send not enabled")
            send.tap.press(mapOf(SignUpBed.EMAIL to blank))
            send.tap.press(mapOf(SignUpBed.EMAIL to address))
            assertTrue(b.api.asked.isEmpty(), "'$blank': nothing asked")
            b.crashes.none()
        }
    }

    /** Attack: the tick or the send enabled or acting while the engine is busy, the send not drawn busy. */
    @Test
    fun nothingWhileBusy() {
        val b = SignUpBed()
        b.screens.rows
        b.screens.typed(SignUpBed.EMAIL, address)
        val keptTick = b.row<IphoneRow.Tick>(SignUpBed.AGE)
        val keptSend = b.row<IphoneRow.Press>(SignUpBed.SEND)
        assertTrue(keptSend.enabled, "the bed: the send enabled before")
        b.holdBusy()
        val busy = b.screens.rows
        val tick = b.row<IphoneRow.Tick>(SignUpBed.AGE, busy)
        val send = b.row<IphoneRow.Press>(SignUpBed.SEND, busy)
        assertFalse(tick.enabled, "the tick disabled while busy")
        assertFalse(send.enabled, "the send disabled while busy")
        assertTrue(send.busy, "the send drawn busy while busy")
        val before = b.api.snapshot.entry
        keptTick.tap.tick(true)
        tick.tap.tick(true)
        b.screens.tick(SignUpBed.AGE, true)
        assertFalse(b.screens.form.ticked(SignUpBed.AGE), "a tick tap while busy changes nothing")
        assertFalse(b.row<IphoneRow.Tick>(SignUpBed.AGE).on, "the tick stays clear")
        keptSend.tap.press(mapOf(SignUpBed.EMAIL to address))
        send.tap.press(mapOf(SignUpBed.EMAIL to address))
        assertTrue(b.api.asked.isEmpty(), "nothing asked while busy")
        assertSame(before, b.api.snapshot.entry, "the screen stays on show")
        b.crashes.none()
    }

    /** Attack: the note shown without the work, missing while it runs, with a spinner, or a bar off the screen's percent. */
    @Test
    fun theWork() {
        val still = SignUpBed()
        assertFalse(still.shown().provingWork, "the bed: no work")
        assertTrue(still.all().none { it is IphoneRow.Waiting && it.id.startsWith(SignUpBed.PREFIX) }, "no waiting row while no work runs")
        still.crashes.none()

        val running = SignUpBed(FakeScene.SIGN_UP_PROVING_WORK)
        val shown = running.shown()
        assertTrue(shown.provingWork, "the bed: the work runs")
        val engine = running.row<IphoneRow.Waiting>(SignUpBed.WORK)
        assertEquals(shown.workPercent, engine.percent, "the engine's own percent")
        assertEquals(1, running.all().count { it is IphoneRow.Waiting && it.id.startsWith(SignUpBed.PREFIX) }, "one waiting row")
        running.crashes.none()

        for (percent in listOf(0, 40, 100)) {
            val b = SignUpBed()
            val (_, on) = b.rowsWith(age = true, connectWith = null, proving = true, percent = percent)
            val w = b.row<IphoneRow.Waiting>(SignUpBed.WORK, on)
            assertTrue(w.hasPercent, "$percent: a bar")
            assertFalse(w.spinner, "$percent: no spinner")
            assertEquals(percent, w.percent, "$percent: the bar at the screen's percent")
            assertEquals(IphoneText.ph(IphonePlaceholder.PROVING_WORK, percent.toString()).shown(), w.text.shown(), "$percent: the note given the percent")
            val c = SignUpBed()
            val (_, off) = c.rowsWith(age = true, connectWith = null, proving = false, percent = percent)
            assertTrue(c.all(off).none { it is IphoneRow.Waiting && it.id.startsWith(SignUpBed.PREFIX) },"$percent: no waiting row once the work is not running")
            b.crashes.none()
            c.crashes.none()
        }
    }

    /** Attack: the tick kept when the step is met again, or carried to another server's sign-up. */
    @Test
    fun theTickDoesNotTravel() {
        val b = SignUpBed()
        b.screens.rows
        b.screens.tick(SignUpBed.AGE, true)
        assertTrue(b.row<IphoneRow.Tick>(SignUpBed.AGE).on, "the bed: ticked")
        b.screens.actions.back()
        b.seen()
        assertFalse(b.api.snapshot.entry is EntryScreen.SignUpEmail, "the bed: the step was left")
        b.screens.rows
        b.again(true)
        assertFalse(b.row<IphoneRow.Tick>(SignUpBed.AGE).on, "met again: the tick is clear")
        b.screens.typed(SignUpBed.EMAIL, address)
        b.row<IphoneRow.Press>(SignUpBed.SEND).tap.press(mapOf(SignUpBed.EMAIL to address))
        assertFalse(b.api.asked.single().ageConfirmed, "met again: sent as not ticked")
        b.crashes.none()

        val c = SignUpBed()
        c.screens.rows
        c.screens.tick(SignUpBed.AGE, true)
        val keyBefore = c.screens.rows.screenKey
        c.toFamilySignUp()
        val l = c.screens.rows
        assertTrue(keyBefore != l.screenKey, "the bed: another journey's key")
        assertFalse(c.row<IphoneRow.Tick>(SignUpBed.AGE, l).on, "another server's sign-up: the tick is clear")
        c.screens.typed(SignUpBed.EMAIL, address)
        c.row<IphoneRow.Press>(SignUpBed.SEND).tap.press(mapOf(SignUpBed.EMAIL to address))
        assertFalse(c.api.asked.single().ageConfirmed, "another server's sign-up: sent as not ticked")
        c.crashes.none()
    }

    /** Attack: the tick kept when a person comes back from the code step to the first step. */
    @Test
    fun theTickDoesNotComeBackFromTheCodeStep() {
        val b = SignUpBed()
        b.screens.rows
        b.screens.tick(SignUpBed.AGE, true)
        b.screens.typed(SignUpBed.EMAIL, address)
        assertTrue(b.row<IphoneRow.Tick>(SignUpBed.AGE).on, "the bed: ticked")
        b.row<IphoneRow.Press>(SignUpBed.SEND).tap.press(mapOf(SignUpBed.EMAIL to address))
        b.seen()
        assertIs<EntryScreen.SignUpCode>(b.api.snapshot.entry, "the code step is on show")
        assertTrue(b.api.asked.single().ageConfirmed, "the bed: the first send was ticked")
        b.screens.rows
        b.screens.actions.back()
        b.seen()
        assertIs<EntryScreen.SignUpEmail>(b.api.snapshot.entry, "back: the first step is on show")
        val l = b.screens.rows
        assertFalse(b.row<IphoneRow.Tick>(SignUpBed.AGE, l).on, "back from the code step: the tick is clear")
        assertEquals("", b.screens.form.echoed(SignUpBed.EMAIL), "back from the code step: the address is not echoed")
        assertFalse(b.row<IphoneRow.Press>(SignUpBed.SEND, l).enabled, "back from the code step: the send is not enabled")
        b.screens.typed(SignUpBed.EMAIL, "bob@example.com")
        b.row<IphoneRow.Press>(SignUpBed.SEND).tap.press(mapOf(SignUpBed.EMAIL to "bob@example.com"))
        assertEquals(2, b.api.asked.size, "the second address was sent")
        assertFalse(b.api.asked.last().ageConfirmed, "back from the code step: the second send is not ticked")
        b.crashes.none()
    }

    /** Attack: a send kept from this list acting on another screen, or the typed address showing on one. */
    @Test
    fun nothingOfTheStepOnAnotherScreen() {
        val typed = "only.here@example.com"
        val b = SignUpBed()
        b.screens.rows
        b.screens.tick(SignUpBed.AGE, true)
        b.screens.typed(SignUpBed.EMAIL, typed)
        val kept = b.row<IphoneRow.Press>(SignUpBed.SEND)
        assertTrue(kept.enabled, "the bed: the send enabled")
        b.screens.actions.startOver()
        b.seen()
        val first = assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen")
        val firstRows = b.screens.rows
        kept.tap.press(mapOf(SignUpBed.EMAIL to typed))
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "nothing asked on the first screen")
        assertSame(first, b.api.snapshot.entry, "the first screen stays on show")
        assertTrue(b.texts(firstRows).none { it.contains(typed) }, "the address in no row of the first screen")

        b.toFamilySignUp()
        val family = b.screens.rows
        kept.tap.press(mapOf(SignUpBed.EMAIL to typed))
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "nothing asked on another server's sign-up")
        assertTrue(b.texts(family).none { it.contains(typed) }, "the address in no row of another server's sign-up")
        assertEquals("", b.screens.form.echoed(SignUpBed.EMAIL), "the address not kept for another server's sign-up")
        assertFalse(b.row<IphoneRow.Press>(SignUpBed.SEND, family).enabled, "its send not enabled")

        b.again(true)
        val again = b.screens.rows
        kept.tap.press(mapOf(SignUpBed.EMAIL to typed))
        assertTrue(b.api.asked.isEmpty(), "nothing asked when the step is met again")
        assertEquals("", b.screens.form.echoed(SignUpBed.EMAIL), "the address not kept when the step is met again")
        assertFalse(b.row<IphoneRow.Press>(SignUpBed.SEND, again).enabled, "its send not enabled")
        b.crashes.none()
    }

    /** Attack: the origin cut or changed or taken from a name or from the connect text, the self-named mark wrong. */
    @Test
    fun theServerAsTheSignInNamesIt() {
        val lookalike = "https://vault.other.example"
        val cases = listOf(
            InstanceLabel("", "https://vault.a-rather-long-host-name-for-a-family-server.example.org", ServerKind.PRIVATE_SERVER, true) to null,
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, false) to "Bo",
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, true) to "Bo",
            InstanceLabel(lookalike, "https://vault.example", ServerKind.PRIVATE_SERVER, true) to null,
            InstanceLabel("Family", "https://vault.example", ServerKind.PRIVATE_SERVER, false) to lookalike,
            InstanceLabel("", "https://vault.example", ServerKind.PRIVATE_SERVER, true) to "Bo at $lookalike",
        )
        for ((label, connect) in cases) {
            val what = "${label.name.ifEmpty { "no name" }} ${label.origin} ${label.selfNamed} with $connect"
            val b = SignUpBed()
            val (screen, l) = b.rowsWith(label = label, age = true, connectWith = connect, proving = false)
            assertSame(label, screen.instance, "$what: the bed: the label")
            val own = b.all(l).map { it.id }
            assertEquals(own.size, own.toSet().size, "$what: no two rows share an id: $own")
            assertEquals(serverIds(label), own.filter { it in serverRowIds }, "$what: the server's rows")
            if (label.name.isNotEmpty()) {
                assertEquals(label.name, b.row<IphoneRow.Line>(SignUpBed.INSTANCE, l).text.shown(), "$what: the name")
            }
            val origin = b.row<IphoneRow.Line>(SignUpBed.ORIGIN, l)
            assertEquals(label.origin, origin.text.shown().filter { it != SIGN_UP_BREAK_MARK }, "$what: the origin whole")
            assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin monospaced")
            val mono = b.all(l).filter { it is IphoneRow.Line && it.look == IphoneLineLook.MONO && it.id.startsWith(SignUpBed.PREFIX) }.map { it.id }
            assertEquals(listOf(SignUpBed.ORIGIN), mono, "$what: the origin alone on a row of its own")
            if (label.selfNamed) {
                assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), b.row<IphoneRow.Line>(SignUpBed.SELF_NAMED, l).text.shown(), "$what: the mark by its key")
            } else {
                assertTrue(b.all(l).none { it.id == SignUpBed.SELF_NAMED }, "$what: no mark")
            }
            if (connect != null) assertEquals(connect, b.row<IphoneRow.Line>(SignUpBed.CONNECT_WITH, l).text.shown(), "$what: the connect text as it is")
            b.crashes.none()
        }
    }

    /** Attack: no way back, or one that acts while the engine is busy. */
    @Test
    fun theWayBack() {
        val b = SignUpBed()
        val before = b.shown()
        val back = b.row<IphoneRow.Back>(SignUpBed.BACK)
        assertEquals(IphoneText.ph(IphonePlaceholder.BACK).shown(), back.label.shown(), "the way back's label")
        assertTrue(back.enabled, "enabled while the engine is not busy")
        assertIs<IphoneRow.Gap>(b.all().single { it.id == SignUpBed.GAP }, "a gap before it")
        back.tap.press(emptyMap())
        b.seen()
        assertNotSame<Any?>(before, b.api.snapshot.entry, "the way back leaves the screen")
        assertTrue(b.api.asked.isEmpty(), "nothing asked of the server")
        b.crashes.none()

        val c = SignUpBed()
        val kept = c.row<IphoneRow.Back>(SignUpBed.BACK)
        c.holdBusy()
        val busy = c.row<IphoneRow.Back>(SignUpBed.BACK, c.screens.rows)
        assertFalse(busy.enabled, "disabled while busy")
        val on = c.api.snapshot.entry
        kept.tap.press(emptyMap())
        busy.tap.press(emptyMap())
        assertSame(on, c.api.snapshot.entry, "the screen stays on show while busy")
        c.crashes.none()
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
                    if (shown == EntryScreen.SignUpEmail::class) shownHere++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(shownHere >= 2, "the bed: scenes show the screen: $shownHere")
    }
}
