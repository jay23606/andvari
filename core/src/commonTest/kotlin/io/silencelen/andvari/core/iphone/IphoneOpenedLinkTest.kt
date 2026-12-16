package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.ServerResult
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

/** The page of a link opened while the vault is open: what it shows by kind, Continue, and the way out. */
class IphoneOpenedLinkTest {
    /** The engine's links, counting every ask the page could make. */
    private class Counted(val inner: LinksApi) : LinksApi by inner {
        val acked = ArrayList<OpenedInvite.KeyChanged>()
        var connects = 0
        var dismisses = 0

        /** While set, a connect waits for it before it answers. */
        var gate: CompletableDeferred<Unit>? = null

        /** While set, a connect answers this and asks the engine nothing. */
        var answer: ConnectResult? = null

        override fun acknowledgeKeyChange(prompt: OpenedInvite.KeyChanged) {
            acked += prompt
            inner.acknowledgeKeyChange(prompt)
        }

        override suspend fun connect(prompt: OpenedInvite.Connect): ConnectResult {
            connects++
            gate?.await()
            answer?.let { return it }
            return inner.connect(prompt)
        }

        override fun dismissOpened() {
            dismisses++
            inner.dismissOpened()
        }

        /** Every gate whose confirm was asked, in order. */
        val gates = ArrayList<OpenedInvite.TrustGate>()

        /** While set, a confirm of a gate waits for it before it asks the engine. */
        var gateHold: CompletableDeferred<Unit>? = null

        override suspend fun confirmOpenedGate(prompt: OpenedInvite.TrustGate): ServerResult {
            gates += prompt
            gateHold?.await()
            return inner.confirmOpenedGate(prompt)
        }
    }

    /** The fake, whose snapshot can say busy. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake.links)
        override val links: LinksApi get() = counted
        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }
    }

    private class Bed(scene: FakeScene) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> =
            ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun page(): List<String> = ids().filter { it.startsWith(IphoneOpenedRows.ROOT) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)

        /** Every text the drawn rows show, as shown. */
        fun texts(): List<String> = all().flatMap { r ->
            when (r) {
                is IphoneRow.Title -> listOf(r.text.shown())
                is IphoneRow.Line -> listOf(r.text.shown())
                is IphoneRow.Notice -> listOf(r.text.shown())
                is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
                is IphoneRow.Back -> listOf(r.label.shown())
                is IphoneRow.Input -> listOf(r.label.shown())
                is IphoneRow.Waiting -> listOf(r.text.shown())
                is IphoneRow.Ask -> listOf(r.question.shown())
                is IphoneRow.Many -> r.entries.flatMap { listOfNotNull(it.title.shown(), it.detail?.shown(), it.mark?.shown()) }
                is IphoneRow.Header -> listOf(r.line.shown())
                else -> emptyList()
            }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun opened(): OpenedInvite? = api.snapshot.account?.opened

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        /** Another link is opened while signed in, through the engine: a question to connect from [from]. */
        fun openConnect(from: String) {
            val script = api.fake.script
            val engine = api.fake.links
            val invite = script.connectInvite(script.publicInstance, from)
            m.run({ engine.openInvite(invite, PayloadSource.SCANNED) })
            seen()
        }

        /** Another link from the contact [label], under a key other than the pinned one. */
        fun openKeyChanged(label: String) {
            val script = api.fake.script
            val invite = script.connectInvite(script.publicInstance, label)
            val contact = assertNotNull(api.fake.session).account.contacts.first { it.label == label }
            script.inviteIsNewKeyOf(invite, contact)
            val engine = api.fake.links
            m.run({ engine.openInvite(invite, PayloadSource.PASTED) })
            seen()
        }
    }

    @Test
    fun aPressKeptFromOneLinkDoesNothingOnTheNext() {
        val b = Bed(FakeScene.OPENED_KEY_CHANGED)
        val first = assertIs<OpenedInvite.KeyChanged>(b.opened())
        val label = first.label
        val cont = b.press(IphoneOpenedRows.CONTINUE)
        val out = b.press(IphoneOpenedRows.OUT)
        // Put away and another link of the same kind opened, with no list read between.
        b.api.fake.links.dismissOpened()
        b.seen()
        b.openKeyChanged(label)
        val second = assertIs<OpenedInvite.KeyChanged>(b.opened())
        assertFalse(first === second, "the bed: another link")
        cont.tap.press(emptyMap())
        b.seen()
        out.tap.press(emptyMap())
        b.seen()
        // The actions themselves, called with the link a press was drawn for, act on that link only.
        b.screens.actions.acknowledgeKeyChange(first)
        b.screens.actions.dismissOpened(first)
        b.seen()
        assertTrue(b.asks.acked.isEmpty(), "a kept Continue asks nothing")
        assertEquals(0, b.asks.dismisses, "a kept way out puts nothing away")
        assertSame(second, b.opened(), "the second link stands")
        assertTrue(IphoneOpenedRows.OUT in b.page(), "its page is drawn")
        b.crashes.none()
    }

    @Test
    fun theQuestionShowsTheServerAndTheConnectPress() {
        val b = Bed(FakeScene.OPENED_CONNECT)
        val opened = assertIs<OpenedInvite.Connect>(b.opened())
        val server = IphoneEntryRows.instanceRows(IphoneOpenedRows.SERVER, opened.instance).map { it.id }
        assertEquals(
            listOf(IphoneOpenedRows.QUESTION) + server + listOf(IphoneOpenedRows.CONNECT, IphoneOpenedRows.OUT),
            b.page(),
        )
        assertEquals(IphoneSentences.line(opened.question).shown(), b.line(IphoneOpenedRows.QUESTION).text.shown())
        val presses = b.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(IphoneOpenedRows.ROOT) }
        assertEquals(listOf(IphoneOpenedRows.CONNECT, IphoneOpenedRows.OUT), presses.map { it.id })
        val connect = b.press(IphoneOpenedRows.CONNECT)
        assertEquals(IphonePressStyle.MAIN, connect.style)
        assertEquals(IphoneSentences.key(CopyKey.CONNECT).shown(), connect.label.shown())
        assertTrue(connect.enabled)
        b.crashes.none()
    }

    @Test
    fun theWayOutIsOffWhileBusyAndPutsTheLinkAway() {
        val b = Bed(FakeScene.VAULTS)
        val before = b.screens.rows.screenKey
        b.openConnect("Eve")
        val opened = assertIs<OpenedInvite.Connect>(b.opened())
        assertTrue(IphoneOpenedRows.OUT in b.page(), "the bed: the page is drawn")
        b.api.busy = true
        val s = b.api.snapshot
        val busyList = IphoneOpenedRows.page(IphoneForm(b.m, null, {}, {}), b.m, "case", { s }, b.screens.actions) { it }
        val kept = assertIs<IphoneRow.Press>(b.all(busyList).single { it.id == IphoneOpenedRows.OUT })
        assertFalse(kept.enabled, "off while busy")
        b.screens.actions.dismissOpened(opened)
        assertEquals(0, b.asks.dismisses, "nothing is put away while busy")
        b.api.busy = false
        b.seen()
        assertEquals(IphonePressStyle.QUIET, b.press(IphoneOpenedRows.OUT).style)
        assertEquals(IphoneSentences.key(CopyKey.CANCEL).shown(), b.press(IphoneOpenedRows.OUT).label.shown())
        b.tap(IphoneOpenedRows.OUT)
        assertEquals(1, b.asks.dismisses, "put away once")
        assertTrue(b.asks.acked.isEmpty(), "nothing else is asked")
        assertEquals(0, b.asks.connects, "nothing else is asked")
        assertNull(b.opened())
        assertEquals(before, b.screens.rows.screenKey, "the vault's page as it was")
        assertTrue(b.page().isEmpty())
        b.crashes.none()
    }

    @Test
    fun continueAcknowledgesTheKeyOnShowOnce() {
        val b = Bed(FakeScene.OPENED_KEY_CHANGED)
        val opened = assertIs<OpenedInvite.KeyChanged>(b.opened())
        assertEquals(listOf(IphoneOpenedRows.LINE, IphoneOpenedRows.CONTINUE, IphoneOpenedRows.OUT), b.page())
        assertEquals(IphoneSentences.line(opened.line).shown(), b.line(IphoneOpenedRows.LINE).text.shown())
        val cont = b.press(IphoneOpenedRows.CONTINUE)
        assertEquals(IphonePressStyle.SECOND, cont.style)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CONTINUE).shown(), cont.label.shown())
        b.tap(IphoneOpenedRows.CONTINUE)
        assertEquals(1, b.asks.acked.size, "asked once")
        assertSame(opened, b.asks.acked.single())
        assertEquals(0, b.asks.dismisses)
        val next = assertIs<OpenedInvite.Connect>(b.opened(), "the engine holds the question next")
        assertTrue(IphoneOpenedRows.QUESTION in b.page(), "the page draws it")
        assertEquals(IphoneSentences.line(next.question).shown(), b.line(IphoneOpenedRows.QUESTION).text.shown())
        // The engine's next state is another object: a busy Continue was never drawn for it.
        b.api.busy = true
        b.seen()
        b.screens.actions.acknowledgeKeyChange(opened)
        assertEquals(1, b.asks.acked.size, "nothing more is asked")
        b.crashes.none()
    }

    @Test
    fun aLockLeavesNothingOfThePage() {
        val b = Bed(FakeScene.OPENED_KEY_CHANGED)
        val cont = b.press(IphoneOpenedRows.CONTINUE)
        val out = b.press(IphoneOpenedRows.OUT)
        assertNotNull(b.m.openedNumberNow, "the bed: the page has its mark")
        b.lock()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase)
        assertTrue(b.screens.rows.screenKey.startsWith(AppPhase.LOCKED.name), "the lock screen's list")
        assertTrue(b.page().isEmpty(), "no row of the page")
        assertNull(b.m.openedNumberNow, "no mark of the page is left")
        b.unlock()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase)
        cont.tap.press(emptyMap())
        b.seen()
        out.tap.press(emptyMap())
        b.seen()
        assertTrue(b.asks.acked.isEmpty(), "a kept Continue asks nothing")
        assertEquals(0, b.asks.dismisses, "a kept way out puts nothing away")
        b.crashes.none()
    }

    @Test
    fun theConnectedLinkHasItsLineAndDone() {
        // A link whose server changed draws that server's card here (IphoneOpenedServerChangedTest).
        val b = Bed(FakeScene.OPENED_SERVER_CHANGED)
        assertNotNull(b.opened(), "the bed: a link whose server changed")
        assertFalse(IphoneOpenedRows.NOT_DRAWN in b.page(), "never the not-drawn line")
        assertEquals(IphoneOpenedRows.OUT, b.page().last(), "the way out comes last")
        b.tap(IphoneOpenedRows.OUT)
        assertEquals(1, b.asks.dismisses, "put away")
        assertNull(b.opened())
        b.crashes.none()
        val c = Bed(FakeScene.OPENED_CONNECTED)
        val done = assertIs<OpenedInvite.Connected>(c.opened())
        assertEquals(listOf(IphoneOpenedRows.CONNECTED, IphoneOpenedRows.OUT), c.page())
        val said = assertIs<IphoneText.Ph>(c.line(IphoneOpenedRows.CONNECTED).text)
        assertEquals(IphonePlaceholder.LINK_CONNECTED, said.placeholder)
        assertEquals(listOf(done.contact.label), said.args)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.DONE).shown(), c.press(IphoneOpenedRows.OUT).label.shown())
        c.tap(IphoneOpenedRows.OUT)
        assertEquals(1, c.asks.dismisses)
        assertNull(c.opened())
        c.crashes.none()
    }

    @Test
    fun nothingTheLinkCarriesBecomesARowId() {
        val other = Char(0x0416)
        val name = Char(0x202E).toString() + other.toString().repeat(399)
        assertEquals(400, name.length, "the bed: the name")
        val b = Bed(FakeScene.VAULTS)
        b.openConnect(name)
        val opened = assertIs<OpenedInvite.Connect>(b.opened(), "the bed: the question")
        assertTrue(IphoneOpenedRows.QUESTION in b.page(), "the page is drawn")
        val mark = Char(0x202E)
        assertTrue(opened.question.values.any { mark in it }, "the bed: the engine's question carries the name")
        val origin = opened.instance.origin
        for (id in b.all().map { it.id }) {
            assertFalse(id.any { it in name }, "no character of the name: $id")
            assertFalse(origin in id, "no server address: $id")
        }
        // The name is shown as a label: no direction mark in any text, and a long name is held to a label's length.
        for (text in b.texts()) assertFalse(mark in text, "no direction mark: $text")
        assertTrue(b.line(IphoneOpenedRows.QUESTION).text.shown().length < 400, "the question is shorter than the name")
        // Connected with that name: the contact's label is held to a label's length, as every row of a label is.
        val engine = b.api.fake.links
        b.m.run({ engine.connect(opened) })
        b.seen()
        val done = assertIs<OpenedInvite.Connected>(b.opened(), "the bed: connected")
        val said = assertIs<IphoneText.Ph>(b.line(IphoneOpenedRows.CONNECTED).text)
        assertEquals(listOf(io.silencelen.andvari.core.app.content.ItemText.label(done.contact.label)), said.args)
        for (id in b.all().map { it.id }) assertFalse(id.any { it in name }, "no character of the name: $id")
        // A link of that contact under another key: its line carries the name and is shown as a label too.
        b.openKeyChanged(done.contact.label)
        val changed = assertIs<OpenedInvite.KeyChanged>(b.opened(), "the bed: a changed key")
        assertTrue(changed.line.values.any { mark in it }, "the bed: the engine's line carries the name")
        assertTrue(IphoneOpenedRows.LINE in b.page(), "the line is drawn")
        for (text in b.texts()) assertFalse(mark in text, "no direction mark: $text")
        for (id in b.all().map { it.id }) assertFalse(id.any { it in name }, "no character of the name: $id")
        b.crashes.none()
    }

    @Test
    fun connectAsksOnceAndSaysItsAnswerOnce() {
        val b = Bed(FakeScene.OPENED_CONNECT)
        val opened = assertIs<OpenedInvite.Connect>(b.opened())
        // Busy: the press is off, and the action asks nothing.
        b.api.busy = true
        val s = b.api.snapshot
        val busyList = IphoneOpenedRows.page(IphoneForm(b.m, null, {}, {}), b.m, "case", { s }, b.screens.actions) { it }
        assertFalse(assertIs<IphoneRow.Press>(b.all(busyList).single { it.id == IphoneOpenedRows.CONNECT }).enabled, "off while busy")
        var answered = 0
        b.screens.actions.connectOpened(opened) { answered++ }
        assertEquals(0, b.asks.connects, "nothing is asked while busy")
        assertEquals(1, answered, "answered once")
        b.api.busy = false
        b.seen()
        // The server does not answer; while the first connect is awaited, a second tap and a direct call ask nothing.
        val gate = CompletableDeferred<Unit>()
        b.asks.gate = gate
        b.asks.answer = ConnectResult.UNREACHABLE
        b.tap(IphoneOpenedRows.CONNECT)
        assertEquals(1, b.asks.connects, "asked once")
        assertFalse(b.press(IphoneOpenedRows.CONNECT).enabled, "off while its connect is awaited")
        b.press(IphoneOpenedRows.CONNECT).tap.press(emptyMap())
        b.seen()
        b.screens.actions.connectOpened(opened) { answered++ }
        assertEquals(1, b.asks.connects, "a second tap asks nothing")
        assertEquals(2, answered)
        gate.complete(Unit)
        b.seen()
        assertIs<OpenedInvite.Connect>(b.opened(), "the question stays")
        assertTrue(IphoneOpenedRows.QUESTION in b.page())
        assertEquals(1, b.all().count { it.id == "frame.said" }, "the answer is said once")
        assertTrue(b.press(IphoneOpenedRows.CONNECT).enabled, "the press works again")
        // Asked again, the engine connects.
        b.asks.gate = null
        b.asks.answer = null
        b.tap(IphoneOpenedRows.CONNECT)
        assertEquals(2, b.asks.connects, "a new tap asks again")
        assertIs<OpenedInvite.Connected>(b.opened())
        assertEquals(listOf(IphoneOpenedRows.CONNECTED, IphoneOpenedRows.OUT), b.page())
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.DONE).shown(), b.press(IphoneOpenedRows.OUT).label.shown())
        assertNull(b.m.nameAsk.value)
        b.crashes.none()
    }

    @Test
    fun aConnectKeptFromOneLinkConnectsNothingOnTheNext() {
        val b = Bed(FakeScene.VAULTS)
        b.openConnect("Eve")
        val first = assertIs<OpenedInvite.Connect>(b.opened())
        val kept = b.press(IphoneOpenedRows.CONNECT)
        b.api.fake.links.dismissOpened()
        b.seen()
        b.openConnect("Eve")
        val second = assertIs<OpenedInvite.Connect>(b.opened())
        assertFalse(first === second, "the bed: another link")
        kept.tap.press(emptyMap())
        b.seen()
        var answered = 0
        b.screens.actions.connectOpened(first) { answered++ }
        b.seen()
        assertEquals(0, b.asks.connects, "nothing is asked")
        assertEquals(1, answered, "answered once")
        assertNull(b.m.nameAsk.value, "no question is opened")
        assertSame(second, b.opened(), "the second link stands")
        assertTrue(b.press(IphoneOpenedRows.CONNECT).enabled)
        b.crashes.none()
    }

    @Test
    fun noQuestionForTheNameIsDrawnWhileNoneIsOpen() {
        for (scene in FakeScene.entries) {
            val b = Bed(scene)
            assertNull(b.m.nameAsk.value, "the bed: $scene")
            val over = b.all().filter { it.id.startsWith(IphoneNameAskRows.ASK) }
            assertTrue(over.isEmpty(), "$scene: ${over.map { it.id }}")
        }
        val c = Bed(FakeScene.OPENED_OTHER_INSTANCE)
        assertFalse(IphoneOpenedRows.NOT_DRAWN in c.page(), "${c.page()}")
        assertEquals(IphoneOpenedRows.OUT, c.page().last())
    }

    /** An enrol link to [server] opened while signed in, through the engine. */
    private fun Bed.openGate(server: io.silencelen.andvari.core.app.fake.FakeServer) {
        val script = api.fake.script
        val engine = api.fake.links
        m.run({ engine.openInvite(script.enrolLink(server, null), PayloadSource.SCANNED) })
        seen()
    }

    /** The rows of the opened page and the texts they show. */
    private fun Bed.pageTexts(): List<String> = all().filter { it.id.startsWith(IphoneOpenedRows.ROOT) }.flatMap { r ->
        when (r) {
            is IphoneRow.Title -> listOf(r.text.shown())
            is IphoneRow.Line -> listOf(r.text.shown())
            is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
            else -> emptyList()
        }
    }

    @Test
    fun theGateIsDrawnWithItsConfirmAndTheWayOut() {
        val b = Bed(FakeScene.OPENED_TRUST_GATE)
        val opened = assertIs<OpenedInvite.TrustGate>(b.opened())
        val p = opened.gate
        val body = IphoneEntryRows.trustGateBody(IphoneOpenedRows.GATE, p)
        assertTrue(body.all { it.id.startsWith("${IphoneOpenedRows.ROOT}.") }, "the bed: ids under the page")
        assertEquals(body.map { it.id } + listOf(IphoneOpenedRows.CONFIRM, IphoneOpenedRows.OUT), b.page())
        val title = assertIs<IphoneRow.Title>(b.all().single { it.id == "${IphoneOpenedRows.GATE}.title" })
        assertEquals(IphoneEntryRows.trustGateTitle(p).shown(), title.text.shown())
        p.lines.forEachIndexed { i, l ->
            assertEquals(IphoneSharingRows.line(l).shown(), b.line("${IphoneOpenedRows.GATE}.line.$i").text.shown())
        }
        val presses = b.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(IphoneOpenedRows.ROOT) }
        assertEquals(listOf(IphoneOpenedRows.CONFIRM, IphoneOpenedRows.OUT), presses.map { it.id })
        val confirm = b.press(IphoneOpenedRows.CONFIRM)
        assertEquals(IphonePressStyle.MAIN, confirm.style)
        assertEquals(IphoneEntryRows.trustGateConfirmLabel(p).shown(), confirm.label.shown())
        assertTrue(confirm.enabled)
        assertFalse(confirm.busy)
        assertEquals(IphonePressStyle.QUIET, b.press(IphoneOpenedRows.OUT).style)
        assertEquals(IphoneSentences.key(CopyKey.CANCEL).shown(), b.press(IphoneOpenedRows.OUT).label.shown())
        b.tap(IphoneOpenedRows.OUT)
        assertEquals(1, b.asks.dismisses, "put away once")
        assertTrue(b.asks.gates.isEmpty(), "nothing is confirmed")
        assertNull(b.opened())
        assertTrue(b.page().isEmpty())
        b.crashes.none()
    }

    @Test
    fun theGateIsConfirmedOnceAndThePageMovesOn() {
        val b = Bed(FakeScene.OPENED_TRUST_GATE)
        val opened = assertIs<OpenedInvite.TrustGate>(b.opened())
        val before = b.screens.rows.screenKey
        // Busy: the press is off, and the action asks nothing.
        b.api.busy = true
        val s = b.api.snapshot
        val busyList = IphoneOpenedRows.page(IphoneForm(b.m, null, {}, {}), b.m, "case", { s }, b.screens.actions) { it }
        assertFalse(assertIs<IphoneRow.Press>(b.all(busyList).single { it.id == IphoneOpenedRows.CONFIRM }).enabled, "off while busy")
        var answered = 0
        b.screens.actions.confirmOpenedGate(opened) { answered++ }
        assertTrue(b.asks.gates.isEmpty(), "nothing is asked while busy")
        assertEquals(1, answered, "answered once")
        b.api.busy = false
        b.seen()
        // While the first confirm is awaited, a second tap and a direct call ask nothing.
        val hold = CompletableDeferred<Unit>()
        b.asks.gateHold = hold
        b.tap(IphoneOpenedRows.CONFIRM)
        assertEquals(1, b.asks.gates.size, "asked once")
        assertTrue(b.m.openedGateConfirmAwaited(opened))
        val waiting = b.press(IphoneOpenedRows.CONFIRM)
        assertFalse(waiting.enabled, "off while its confirm is awaited")
        assertTrue(waiting.busy, "the busy look while awaited")
        waiting.tap.press(emptyMap())
        b.seen()
        b.screens.actions.confirmOpenedGate(opened) { answered++ }
        assertEquals(1, b.asks.gates.size, "a second tap asks nothing")
        assertEquals(2, answered)
        hold.complete(Unit)
        b.seen()
        assertFalse(b.m.openedGateConfirmAwaited(opened), "no mark is left")
        // Done: nothing is said, and the page shows the next kind under a new key.
        assertIs<OpenedInvite.OtherInstance>(b.opened())
        assertEquals(listOf(IphoneOpenedRows.SWITCH, IphoneOpenedRows.OUT), b.page().takeLast(2))
        assertEquals(0, b.all().count { it.id == "frame.said" }, "a confirm that was done says nothing")
        assertFalse(before == b.screens.rows.screenKey, "a new key")
        assertEquals(1, b.asks.gates.size)
        assertSame(opened, b.asks.gates.single())
        b.crashes.none()
    }

    @Test
    fun aConfirmThatFailsIsSaidOnceAndAsksAgainOnlyOnANewTap() {
        val b = Bed(FakeScene.OPENED_TRUST_GATE)
        val opened = assertIs<OpenedInvite.TrustGate>(b.opened())
        val server = assertNotNull(b.api.fake.script.server(FakeScenes.FAMILY_ORIGIN))
        server.reachable = false
        b.tap(IphoneOpenedRows.CONFIRM)
        assertEquals(1, b.asks.gates.size)
        assertEquals(1, b.all().count { it.id == "frame.said" }, "the answer is said once")
        assertFalse(b.m.openedGateConfirmAwaited(opened))
        assertSame(opened, b.opened(), "the fake keeps the gate")
        assertTrue(b.press(IphoneOpenedRows.CONFIRM).enabled, "the press works again")
        server.reachable = true
        b.tap(IphoneOpenedRows.CONFIRM)
        assertEquals(2, b.asks.gates.size, "a new tap asks again")
        assertIs<OpenedInvite.OtherInstance>(b.opened())
        b.crashes.none()
    }

    @Test
    fun aConfirmKeptFromOneGateConfirmsNothingLater() {
        val b = Bed(FakeScene.OPENED_TRUST_GATE)
        val server = assertNotNull(b.api.fake.script.server(FakeScenes.FAMILY_ORIGIN))
        val first = assertIs<OpenedInvite.TrustGate>(b.opened())
        val kept = b.press(IphoneOpenedRows.CONFIRM)
        b.api.fake.links.dismissOpened()
        b.seen()
        b.openGate(server)
        val second = assertIs<OpenedInvite.TrustGate>(b.opened(), "the bed: another gate")
        assertFalse(first === second, "the bed: another link")
        kept.tap.press(emptyMap())
        b.seen()
        var answered = 0
        b.screens.actions.confirmOpenedGate(first) { answered++ }
        b.seen()
        assertTrue(b.asks.gates.isEmpty(), "nothing is asked for the first gate")
        assertEquals(1, answered, "answered once")
        assertSame(second, b.opened(), "the second gate stands")
        assertTrue(b.press(IphoneOpenedRows.CONFIRM).enabled)
        // The second confirmed: its own press, kept, asks nothing once the page moved on.
        val keptSecond = b.press(IphoneOpenedRows.CONFIRM)
        b.tap(IphoneOpenedRows.CONFIRM)
        assertEquals(listOf(second), b.asks.gates.toList())
        assertIs<OpenedInvite.OtherInstance>(b.opened())
        keptSecond.tap.press(emptyMap())
        b.seen()
        b.screens.actions.confirmOpenedGate(second) { answered++ }
        b.seen()
        assertEquals(1, b.asks.gates.size, "a confirm runs once")
        assertEquals(2, answered)
        b.crashes.none()
    }

    @Test
    fun aLockLeavesNoConfirmOfTheGate() {
        val b = Bed(FakeScene.OPENED_TRUST_GATE)
        val opened = assertIs<OpenedInvite.TrustGate>(b.opened())
        val kept = b.press(IphoneOpenedRows.CONFIRM)
        val hold = CompletableDeferred<Unit>()
        b.asks.gateHold = hold
        b.tap(IphoneOpenedRows.CONFIRM)
        assertTrue(b.m.openedGateConfirmAwaited(opened), "the bed: awaited")
        b.lock()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase)
        assertFalse(b.m.openedGateConfirmAwaited(opened), "the mark goes with the lock")
        assertTrue(b.page().isEmpty())
        hold.complete(Unit)
        b.seen()
        b.unlock()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase)
        kept.tap.press(emptyMap())
        b.seen()
        var answered = 0
        b.screens.actions.confirmOpenedGate(opened) { answered++ }
        b.seen()
        assertEquals(1, b.asks.gates.size, "a kept press asks nothing after the unlock")
        assertEquals(1, answered)
        assertFalse(b.m.openedGateConfirmAwaited(opened))
        b.crashes.none()
    }

    @Test
    fun nothingTheGatesServerSaysIsShownRaw() {
        val mark = Char(0x202E)
        val name = mark.toString() + "\n" + Char(0x0416).toString().repeat(398)
        assertEquals(400, name.length, "the bed: the name")
        val b = Bed(FakeScene.VAULTS)
        val server = b.api.fake.script.addServer("https://odd.example", name, ServerKind.PRIVATE_SERVER)
        b.openGate(server)
        val opened = assertIs<OpenedInvite.TrustGate>(b.opened(), "the bed: the gate")
        assertEquals(name, opened.gate.name, "the bed: the gate carries the name")
        assertTrue(opened.gate.lines.any { l -> l.values.any { mark in it } }, "the bed: a line carries the name")
        assertTrue(IphoneOpenedRows.CONFIRM in b.page(), "the page is drawn")
        val texts = b.pageTexts()
        assertTrue(texts.isNotEmpty())
        for (text in texts) {
            assertFalse(mark in text, "no direction mark: $text")
            assertFalse('\n' in text, "no line break: $text")
            assertTrue(text.length < 400, "no text as long as the name: $text")
        }
        for (id in b.all().map { it.id }) {
            assertFalse(id.any { it in name }, "no character of the name: $id")
            assertFalse(server.origin in id, "no server address: $id")
        }
        b.crashes.none()
    }

    @Test
    fun aRunningDeviceLinkIsDrawnInFrontOfAnOpenedLink() {
        val b = Bed(FakeScene.HOST_LINK_SHOWN)
        assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: a device link runs")
        b.openConnect("Eve")
        val opened = assertIs<OpenedInvite.Connect>(b.opened(), "the bed: a link is opened")
        assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: the device link still runs")
        val s = b.api.snapshot
        assertTrue(IphoneDeviceLinkRows.shows(b.m.placeOf(s), s))
        assertFalse(IphoneOpenedRows.shows(b.m.placeOf(s), s))
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the Sharing page's look refuses")
        assertTrue("+deviceLink" in b.screens.rows.screenKey, "the device link's key")
        assertTrue(b.ids().any { it.startsWith(IphoneDeviceLinkRows.ROOT) }, "the device link's rows")
        assertTrue(b.page().isEmpty(), "no row of the opened page")
        // The opened page is not drawn, so a call kept from it asks nothing meanwhile.
        var answered = 0
        b.screens.actions.connectOpened(opened) { answered++ }
        b.screens.actions.dismissOpened(opened)
        b.seen()
        assertEquals(0, b.asks.connects)
        assertEquals(0, b.asks.dismisses)
        assertEquals(1, answered)
        assertSame(opened, b.opened(), "the opened link stands behind")
        // The device link left: the opened page comes, with its way out.
        b.screens.actions.leaveDeviceLink()
        b.seen()
        assertNull(b.api.snapshot.account?.deviceLink, "the bed: the device link is gone")
        assertSame(opened, b.opened())
        val server = IphoneEntryRows.instanceRows(IphoneOpenedRows.SERVER, opened.instance).map { it.id }
        assertEquals(listOf(IphoneOpenedRows.QUESTION) + server + listOf(IphoneOpenedRows.CONNECT, IphoneOpenedRows.OUT), b.page())
        assertTrue(b.ids().none { it.startsWith(IphoneDeviceLinkRows.ROOT) })
        assertTrue(b.press(IphoneOpenedRows.OUT).enabled)
        b.crashes.none()
    }

    @Test
    fun aDeviceLinkStartedOverAnOpenedLinkIsDrawnInFront() {
        val b = Bed(FakeScene.OPENED_CONNECT)
        val opened = assertIs<OpenedInvite.Connect>(b.opened())
        // The model starts no device link while the opened page stands.
        var started = 0
        b.screens.actions.startDeviceLink { started++ }
        b.seen()
        assertNull(b.api.snapshot.account?.deviceLink, "the model starts none")
        assertEquals(1, started, "answered once")
        // The engine starts one all the same: it is drawn in front.
        val devices = b.api.fake.devices
        b.m.run({ devices.startDeviceLink() })
        b.seen()
        assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: a device link runs")
        assertSame(opened, b.opened())
        assertTrue(b.page().isEmpty(), "no row of the opened page")
        assertTrue(b.ids().any { it.startsWith(IphoneDeviceLinkRows.ROOT) })
        b.screens.actions.leaveDeviceLink()
        b.seen()
        assertNull(b.api.snapshot.account?.deviceLink)
        assertTrue(IphoneOpenedRows.CONNECT in b.page(), "the opened page again")
        b.crashes.none()
    }

    @Test
    fun withNoDeviceLinkEveryKindIsDrawnAsBefore() {
        val kinds = listOf(
            FakeScene.OPENED_CONNECT, FakeScene.OPENED_KEY_CHANGED, FakeScene.OPENED_CONNECTED,
            FakeScene.OPENED_OTHER_INSTANCE, FakeScene.OPENED_TRUST_GATE, FakeScene.OPENED_SERVER_CHANGED,
        )
        for (scene in kinds) {
            val b = Bed(scene)
            val s = b.api.snapshot
            assertNull(s.account?.deviceLink, "the bed: $scene")
            assertTrue(IphoneOpenedRows.shows(b.m.placeOf(s), s), "$scene")
            assertFalse(IphoneDeviceLinkRows.shows(b.m.placeOf(s), s), "$scene")
            assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "$scene: the Sharing page's look refuses")
            assertTrue("+opened" in b.screens.rows.screenKey, "$scene")
            assertTrue(b.ids().all { it.startsWith(IphoneOpenedRows.ROOT) }, "$scene: ${b.ids()}")
            assertEquals(IphoneOpenedRows.OUT, b.page().last(), "$scene")
            b.crashes.none()
        }
        val d = Bed(FakeScene.HOST_LINK_SHOWN)
        val s = d.api.snapshot
        assertNull(s.account?.opened)
        assertTrue(IphoneDeviceLinkRows.shows(d.m.placeOf(s), s))
        assertFalse(IphoneOpenedRows.shows(d.m.placeOf(s), s))
        assertFalse(IphoneVaultRows.shows(d.m.placeOf(s), s))
        d.crashes.none()
    }

    @Test
    fun aRecoveryKitIsDrawnInFrontOfAnOpenedLink() {
        val b = Bed(FakeScene.OPENED_CONNECT)
        val opened = assertIs<OpenedInvite.Connect>(b.opened(), "the bed: a link is opened")
        b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        b.seen()
        val standing = assertNotNull(b.api.snapshot.account?.kit, "the bed: a kit stands with the vault open")
        assertSame(opened, b.opened(), "the bed: the opened link still stands behind")
        val s = b.api.snapshot
        val place = b.m.placeOf(s)
        assertTrue(IphoneKitRows.showsInVault(place, s), "the kit is drawn")
        assertFalse(IphoneOpenedRows.shows(place, s), "the opened page steps aside")
        assertFalse("+opened" in b.screens.rows.screenKey, "no mark of the opened link: ${b.screens.rows.screenKey}")
        assertTrue(b.page().isEmpty(), "no row of the opened page")
        // The opened page is not drawn, so a call kept from it asks nothing meanwhile.
        var answered = 0
        b.screens.actions.connectOpened(opened) { answered++ }
        b.screens.actions.dismissOpened(opened)
        b.seen()
        assertEquals(0, b.asks.connects)
        assertEquals(0, b.asks.dismisses)
        assertEquals(1, answered)
        assertSame(opened, b.opened(), "the opened link stands behind")
        // The kit is made and confirmed: the opened page comes, with its way out.
        val doc = assertNotNull(b.api.fake.kit.kitDocument(standing), "the bed: the kit's document")
        b.screens.actions.proceedKitToConfirm(standing)
        b.seen()
        val asked = assertNotNull(b.api.snapshot.account?.kit, "the bed: the kit asks its groups")
        val typed = asked.groupsToType.map { doc.groups[it - 1] }
        assertEquals(3, typed.size, "the bed: three groups asked")
        b.m.run({ kit.confirmKit(asked, typed) })
        b.seen()
        assertNull(b.api.snapshot.account?.kit, "the bed: the kit is gone")
        assertSame(opened, b.opened())
        assertTrue(IphoneOpenedRows.shows(b.m.placeOf(b.api.snapshot), b.api.snapshot))
        assertTrue("+opened" in b.screens.rows.screenKey, "the key of the opened page: ${b.screens.rows.screenKey}")
        assertTrue(IphoneOpenedRows.OUT in b.page(), "the way out is drawn")
        assertTrue(b.press(IphoneOpenedRows.OUT).enabled)
        b.crashes.none()
    }

    @Test
    fun anOpenedLinkWithADeviceLinkAndAThirdScreenIsDrawnWithItsWayOut() {
        val b = Bed(FakeScene.HOST_LINK_SHOWN)
        b.openConnect("Eve")
        assertIs<OpenedInvite.Connect>(b.opened(), "the bed: a link is opened")
        b.m.run({ links.openLinks() })
        b.seen()
        val a = assertNotNull(b.api.snapshot.account, "the bed: signed in")
        assertNotNull(a.deviceLink, "the bed: a device link")
        assertNotNull(a.links, "the bed: the links screen")
        val s = b.api.snapshot
        val place = b.m.placeOf(s)
        assertFalse(IphoneDeviceLinkRows.shows(place, s), "the third screen keeps the device link's page away")
        assertTrue(IphoneOpenedRows.shows(place, s), "the opened page is drawn in its place")
        assertTrue(b.page().isNotEmpty(), "rows of the opened page: ${b.ids()}")
        assertTrue(IphoneOpenedRows.OUT in b.page(), "the way out is drawn")
        assertTrue(b.ids().none { it.startsWith(IphoneOpenedRows.NOT_DRAWN) }, "never the empty not-drawn list: ${b.ids()}")
        assertTrue(b.press(IphoneOpenedRows.OUT).enabled)
        b.crashes.none()
    }

    @Test
    fun aGateBehindARunningDeviceLinkIsNotConfirmedByACallKeptFromIt() {
        val b = Bed(FakeScene.HOST_LINK_SHOWN)
        val mark = Char(0x202E)
        val server = b.api.fake.script.addServer("https://odd.example", mark.toString() + "\n" + "x".repeat(398), ServerKind.PRIVATE_SERVER)
        b.openGate(server)
        val opened = assertIs<OpenedInvite.TrustGate>(b.opened(), "the bed: a gate is opened")
        assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: a device link runs")
        assertTrue(b.page().isEmpty(), "no row of the gate: ${b.ids()}")
        var answered = 0
        b.screens.actions.confirmOpenedGate(opened) { answered++ }
        b.seen()
        assertEquals(1, answered)
        assertTrue(b.asks.gates.isEmpty(), "nothing is confirmed")
        assertSame(opened, b.opened(), "the gate stands behind")
        assertFalse(b.m.openedGateConfirmAwaited(opened))
        b.crashes.none()
    }
}
