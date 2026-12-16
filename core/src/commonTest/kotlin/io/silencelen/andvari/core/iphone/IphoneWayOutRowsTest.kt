package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KeptStops
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The fake, its own sign-out check said for a copy that cannot be opened. */
private class UnopenableCopy(val ends: Ends) : AppApi by ends {
    val unopenable: SignOutCheck by lazy {
        val c = assertNotNull(ends.fake.signOutCheck(), "the bed: the fake's check")
        SignOutCheck(1, false, c.origin, c.userId, unopenableCopy = true)
    }

    override fun signOutCheck(): SignOutCheck = unopenable
}

/**
 * The fake, its snapshots handed on as they are published, or kept back while [held]: the drawings a phone conflates,
 * where the model sees only the latest of several.
 */
private class Conflating(val ends: Ends) : AppApi by ends {
    var held = false
    private val drawn = MutableStateFlow(ends.snapshot)
    override val snapshots: StateFlow<AppSnapshot> get() = drawn

    init {
        CoroutineScope(Dispatchers.Unconfined).launch { ends.snapshots.collect { if (!held) drawn.value = it } }
    }

    /** The latest snapshot handed on, and the ones kept back since [held] dropped. */
    fun handOn() {
        held = false
        drawn.value = ends.snapshot
    }
}

/**
 * An ended device link over the fake, with the account its server signed out kept here where [kept]. The model's clock
 * reads [now], which only the test moves; [seen] keeps every state of the sign-out's confirmation.
 */
private class WayOutBed(scene: FakeScene = FakeScene.VAULTS, kept: Boolean = true, wrap: (Ends) -> AppApi = { it }) {
    val crashes = Crashes()
    val ends = Ends(fake(scene))
    var now = 0L
    val api: AppApi
    val m: IphoneTrustModel
    val screens: IphoneScreens
    val seen = ArrayList<SignOutAskState>()

    init {
        if (kept) {
            ends.fake.script.sessionEndedByServer()
            ends.fake.signInAgain(assertNotNull(ends.fake.snapshot.locked, "the bed: locked"))
        }
        api = wrap(ends)
        m = model(api, crashes, { now })
        screens = IphoneScreens(m, crashes.scope, {})
        crashes.scope.launch { m.signOutAskShown.collect { seen += it } }
    }

    val actions: IphoneActions get() = screens.actions
    val state: SignOutAskState get() = actions.signOutAskShown

    fun show(end: LinkDeviceEnd): EntryScreen.LinkDeviceEnded {
        val screen = EntryScreen.LinkDeviceEnded(end, null)
        ends.fake.entryScreen = screen
        ends.fake.publish()
        m.onSnapshot(api.snapshot)
        assertSame(screen, api.snapshot.entry, "the bed: the ended link is published")
        return screen
    }

    fun rows(): IphoneRowList = screens.rows

    fun all(l: IphoneRowList = rows()): List<IphoneRow> = walkAll(l)

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(l: IphoneRowList = rows()): List<String> = all(l).map { it.id }.filter { it.startsWith("linkEnded.") }

    fun has(id: String, l: IphoneRowList = rows()): Boolean = all(l).any { it.id == id }

    fun press(id: String, l: IphoneRowList = rows()): IphoneRow.Press = assertIs<IphoneRow.Press>(all(l).single { it.id == id }, id)

    fun ask(l: IphoneRowList = rows()): IphoneRow.Ask = assertIs<IphoneRow.Ask>(all(l).single { it.id == ASK }, ASK)

    /** [p] tapped as Swift taps it, and the snapshot after it told to the model. */
    fun tap(p: IphoneRow.Press) {
        p.tap.press(emptyMap())
        m.onSnapshot(api.snapshot)
    }

    fun holdBusy() {
        ends.fake.script.holdNext()
        crashes.scope.launch { ends.fake.openAppLink("andvari://held") }
        m.onSnapshot(api.snapshot)
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }
}

private fun walkAll(l: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }

private const val LINE = "linkEnded.line"
private const val GAP = "linkEnded.gap"
private const val LINK_AGAIN = "linkEnded.linkAgain"
private const val PASSWORD_SIGN_IN = "linkEnded.passwordSignIn"
private const val START_OVER = "linkEnded.startOver"
private const val SIGN_OUT = "linkEnded.wayOut.signOut"
private const val REMOVE_COPY = "linkEnded.wayOut.removeCopy"
private const val REMOVE_HELD = "linkEnded.wayOut.removeHeld"
private const val ASK = "linkEnded.wayOut.ask"
private const val HOLD_MS = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

/**
 * The way out of a stop that something kept on this phone stands behind ([IphoneAskRows.wayOut]), drawn on the ended
 * device link under its line: the kept account's sign-out, the removal of this phone's copy, the removal of the
 * operator's account held here; each only where its condition holds, and each through its own confirmation.
 */
class IphoneWayOutRowsTest {
    /** The ended link's ids without any way out. */
    private fun withoutWayOut(end: LinkDeviceEnd): List<String> =
        listOf("linkEnded.mark", LINE, GAP, LINK_AGAIN) + (if (end == LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL) listOf(PASSWORD_SIGN_IN) else emptyList()) + START_OVER

    /** The ended link's ids over [s]: the way out the end names, where its condition holds, under the line. */
    private fun expectedIds(end: LinkDeviceEnd, s: AppSnapshot): List<String> {
        val way = when (KeptStops.linkWayOut(end)) {
            KeptWayOut.SIGN_OUT_KEPT_ACCOUNT -> if (s.keptSignedOut != null) listOf(SIGN_OUT) else emptyList()
            KeptWayOut.REMOVE_THIS_COPY -> if (s.keptSignedOut != null) listOf(REMOVE_COPY) else emptyList()
            KeptWayOut.REMOVE_HELD_OPERATOR_ACCOUNT -> if (s.phase == AppPhase.ENTRY) listOf(REMOVE_HELD) else emptyList()
            null -> emptyList()
        }
        return listOf("linkEnded.mark", LINE) + way + withoutWayOut(end).drop(2)
    }

    /** [base] with [entry] on show, the kept account [kept], in [phase]. */
    private fun snapshotOf(base: AppSnapshot, entry: EntryScreen?, kept: MasterPasswordPrompt?, phase: AppPhase = AppPhase.ENTRY): AppSnapshot =
        AppSnapshot(phase, entry, null, null, base.instance, base.oldData, base.busy, keptSignedOut = kept)

    /** The ids the way out [way] draws over [s], with the confirmation as [m] shows it. */
    private fun offer(m: IphoneTrustModel, way: KeptWayOut?, s: AppSnapshot): List<String> {
        val form = IphoneForm(m, null, {}, {})
        val actions = IphoneActions(m)
        val l = form.list("case", false, false, false) { IphoneAskRows.wayOut(way, s, "case.wayOut", form, actions) }
        return walkAll(l).map { it.id }
    }

    // ---- 1 ----

    /** Attack: an offer drawn where its condition fails, missing where it holds, out of place, or an id twice. */
    @Test
    fun eachEndOffersItsWayOutUnderTheLineOnlyWhereItsConditionHolds() {
        val drawn = HashSet<String>()
        for (kept in listOf(true, false)) {
            for (end in LinkDeviceEnd.entries) {
                val b = if (kept) WayOutBed() else WayOutBed(FakeScene.LINK_DEVICE_CANCELLED, kept = false)
                b.show(end)
                val s = b.api.snapshot
                assertEquals(kept, s.keptSignedOut != null, "$end, kept $kept: the bed")
                val l = b.rows()
                val all = b.all(l).map { it.id }
                assertEquals(all.distinct(), all, "$end, kept $kept: no id twice")
                val ids = b.ids(l)
                assertEquals(expectedIds(end, s), ids, "$end, kept $kept: the order")
                if (KeptStops.linkWayOut(end) == null) assertEquals(withoutWayOut(end), ids, "$end: no way out, the list as it was")
                drawn += ids.filter { it.startsWith("linkEnded.wayOut.") }
                if (!kept) assertTrue(SIGN_OUT !in ids && REMOVE_COPY !in ids, "$end: no kept account, no sign-out nor removal of a copy")
                b.crashes.none()
            }
        }
        assertEquals(setOf(SIGN_OUT, REMOVE_COPY, REMOVE_HELD), drawn, "the bed: every way out drawn somewhere")
    }

    // ---- 2 ----

    /** Attack: the press signing out by itself, the question not in the press's place, or a sign-out by one step. */
    @Test
    fun theKeptAccountsSignOutGoesThroughItsQuestion() {
        val b = WayOutBed()
        b.show(LinkDeviceEnd.ANOTHER_SESSION_KEPT)
        val kept = assertNotNull(b.api.snapshot.keptSignedOut)
        val p = b.press(SIGN_OUT)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KEPT_ACCOUNT_SIGN_OUT).shown(), p.label.shown(), "the press by its constant")
        assertEquals(IphonePressStyle.SECOND, p.style)
        assertTrue(p.enabled)
        assertFalse(p.busy)
        b.tap(p)
        assertEquals(SignOutStep.FIRST, b.state.step, "the press opens the question")
        assertFalse(b.state.switching)
        assertEquals(0, b.ends.count("signOut"), "the press asks no sign-out")

        val open = b.rows()
        assertFalse(b.has(SIGN_OUT, open), "the question stands in the press's place")
        val ids = b.ids(open)
        assertTrue(ids.indexOf(LINE) < ids.indexOf(ASK) && ids.indexOf(ASK) < ids.indexOf(GAP), "under the line, before the gap: $ids")
        val q = b.ask(open)
        assertFalse(q.over, "drawn in place")
        val w = assertIs<IphoneRow.Line>(q.body.first())
        assertEquals("$ASK.warning", w.id)
        assertEquals(IphoneSentences.keptSignOutWarning(kept).shown(), w.text.shown(), "the kept account's warning")
        assertEquals("$ASK.yes.first", q.yes.id)
        assertTrue(q.yes.enabled)

        b.tap(q.yes)
        assertEquals(SignOutStep.SECOND, b.state.step, "the kept account asks twice")
        assertEquals(0, b.ends.count("signOut"))
        val second = b.ask().yes
        assertEquals("$ASK.yes.second", second.id)
        b.tap(second)
        assertEquals(0, b.ends.count("signOut"), "the second yes at once: held")
        b.now += HOLD_MS
        b.tap(second)
        assertEquals(1, b.ends.count("signOut"), "the hold waited out: one sign-out")
        b.tap(second)
        assertEquals(1, b.ends.count("signOut"), "once")
        b.crashes.none()

        for (onSecond in listOf(false, true)) {
            val c = WayOutBed()
            c.show(LinkDeviceEnd.ANOTHER_SESSION_KEPT)
            c.tap(c.press(SIGN_OUT))
            if (onSecond) c.tap(c.ask().yes)
            assertEquals(if (onSecond) SignOutStep.SECOND else SignOutStep.FIRST, c.state.step, "second step $onSecond: the bed")
            c.tap(c.ask().no)
            assertEquals(SignOutStep.CLOSED, c.state.step, "second step $onSecond: cancel closes")
            assertFalse(c.has(ASK), "second step $onSecond: the question is gone")
            assertTrue(c.press(SIGN_OUT).enabled, "second step $onSecond: the press is back")
            assertEquals(0, c.ends.count("signOut"), "second step $onSecond: no sign-out")
            assertNotNull(c.api.snapshot.keptSignedOut, "second step $onSecond: the account still kept")
            c.crashes.none()
        }
    }

    // ---- 3 ----

    /** Attack: a quick hand reaching the second yes before its hold, or a kept tap opening or confirming anything. */
    @Test
    fun aQuickHandLosesNothing() {
        for (end in listOf(LinkDeviceEnd.ANOTHER_SESSION_KEPT, LinkDeviceEnd.KEPT_COPY_DAMAGED)) {
            val b = WayOutBed()
            b.show(end)
            val keptPress = b.press(if (end == LinkDeviceEnd.ANOTHER_SESSION_KEPT) SIGN_OUT else REMOVE_COPY)
            b.tap(keptPress)
            val firstYes = b.ask().yes
            b.tap(firstYes)
            b.tap(b.ask().yes)
            assertEquals(SignOutStep.SECOND, b.state.step, "$end: still the second step")
            assertEquals(0, b.ends.count("signOut"), "$end: no sign-out")
            val open = assertNotNull(b.m.signOutAskOpenNow, "$end: the bed: open")
            b.tap(keptPress)
            b.tap(firstYes)
            assertSame(open, b.m.signOutAskOpenNow, "$end: nothing opened anew")
            assertEquals(SignOutStep.SECOND, b.state.step, "$end: the step kept")
            assertEquals(0, b.ends.count("signOut"), "$end: nothing confirmed")
            b.crashes.none()
        }

        val f = WayOutBed()
        f.show(LinkDeviceEnd.ANOTHER_SESSION_KEPT)
        val keptPress = f.press(SIGN_OUT)
        f.tap(keptPress)
        val open = assertNotNull(f.m.signOutAskOpenNow, "the bed: open")
        f.tap(keptPress)
        assertSame(open, f.m.signOutAskOpenNow, "the first step: nothing opened anew")
        assertEquals(SignOutStep.FIRST, f.state.step, "the first step kept")
        assertEquals(0, f.ends.count("signOut"))
        f.crashes.none()
    }

    // ---- 4 ----

    /** Attack: the copy's removal under the sign-out's label or warning, by one step, or a second step over a copy that cannot be opened. */
    @Test
    fun theCopysRemovalTakesTheSameRoads() {
        val b = WayOutBed()
        b.show(LinkDeviceEnd.KEPT_COPY_DAMAGED)
        val kept = assertNotNull(b.api.snapshot.keptSignedOut)
        assertFalse(b.has(SIGN_OUT), "no sign-out beside the removal")
        val p = b.press(REMOVE_COPY)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.COPY_REMOVE).shown(), p.label.shown(), "the press by its constant")
        assertEquals(IphonePressStyle.SECOND, p.style)
        assertTrue(p.enabled)
        b.tap(p)
        assertEquals(SignOutStep.FIRST, b.state.step, "the press opens the question")
        assertEquals(0, b.ends.count("signOut"))
        assertFalse(b.has(REMOVE_COPY), "the question in the press's place")
        val q = b.ask()
        val w = assertIs<IphoneRow.Line>(q.body.first())
        assertEquals("$ASK.warning", w.id)
        assertEquals(IphoneSentences.copyRemovalWarning(kept).shown(), w.text.shown(), "the copy's own warning")
        b.tap(q.yes)
        assertEquals(SignOutStep.SECOND, b.state.step)
        val second = b.ask().yes
        b.tap(second)
        assertEquals(0, b.ends.count("signOut"), "the second yes at once: held")
        b.now += HOLD_MS
        b.tap(second)
        assertEquals(1, b.ends.count("signOut"), "removed once")
        b.crashes.none()

        val c = WayOutBed()
        c.show(LinkDeviceEnd.SERVER_KEYS_NOT_KNOWN_HERE)
        c.tap(c.press(REMOVE_COPY))
        c.tap(c.ask().no)
        assertEquals(SignOutStep.CLOSED, c.state.step, "cancel closes")
        assertTrue(c.has(REMOVE_COPY), "the press is back")
        assertEquals(0, c.ends.count("signOut"))
        c.crashes.none()

        var u: UnopenableCopy? = null
        val ub = WayOutBed(wrap = { e -> UnopenableCopy(e).also { u = it } })
        assertNotNull(u, "the bed: the stand-in")
        ub.show(LinkDeviceEnd.SERVER_KEYS_NOT_KNOWN_HERE)
        ub.tap(ub.press(REMOVE_COPY))
        assertTrue(ub.state.check?.unopenableCopy == true, "the bed: the copy cannot be opened")
        val uq = ub.ask()
        assertFalse(ub.has("$ASK.warning"), "no warning over a copy that cannot be opened")
        assertEquals("$ASK.yes.delete", uq.yes.id)
        ub.tap(uq.yes)
        assertEquals(1, ub.ends.count("signOut"), "deleted by its one yes")
        assertTrue(ub.seen.none { it.step == SignOutStep.SECOND }, "never a second step")
        ub.crashes.none()
    }

    // ---- 5 ----

    /** Attack: the press removing the held account by itself, asking twice, or drawn on the first screen or beside the kit. */
    @Test
    fun theHeldOperatorAccountsPressOnlyAsksForItsRemoval() {
        val crashes = Crashes()
        val faulty = FaultyEngine(fake(FakeScene.LINK_DEVICE_CANCELLED))
        faulty.fake.script.heldAsOperator = FakeScript.HeldOperator("held@example.com", "Held", "https://held.example.com", 0)
        val m = model(faulty, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val screen = EntryScreen.LinkDeviceEnded(LinkDeviceEnd.OPERATOR_ACCOUNT_HELD, null)
        faulty.fake.entryScreen = screen
        faulty.fake.publish()
        m.onSnapshot(faulty.snapshot)
        assertSame(screen, faulty.snapshot.entry, "the bed: the ended link")
        val p = assertIs<IphoneRow.Press>(walkAll(screens.rows).single { it.id == REMOVE_HELD })
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELD_REMOVE).shown(), p.label.shown(), "the press by its constant")
        assertEquals(IphonePressStyle.SECOND, p.style)
        assertTrue(p.enabled)
        val before = faulty.asked.size
        p.tap.press(emptyMap())
        m.onSnapshot(faulty.snapshot)
        p.tap.press(emptyMap())
        m.onSnapshot(faulty.snapshot)
        assertEquals(listOf("startOver"), faulty.asked.drop(before), "the model's move to the first screen, once, and nothing removed")
        val first = assertIs<EntryScreen.FirstRun>(faulty.snapshot.entry, "the first screen")
        assertNotNull(first.heldAsOperator, "the account still held")
        assertTrue(m.removeHeldAsked.value, "its confirmation open there")
        crashes.none()

        val kb = WayOutBed()
        kb.show(LinkDeviceEnd.ANOTHER_SESSION_KEPT)
        val base = kb.api.snapshot
        val kept = assertNotNull(base.keptSignedOut)
        val kit = assertIs<EntryScreen.Kit>(fake(FakeScene.KIT_REVEAL).snapshot.entry, "the bed: the kit")
        val firstRun = assertIs<EntryScreen.FirstRun>(fake(FakeScene.FIRST_RUN).snapshot.entry, "the bed: the first screen")
        for (way in KeptWayOut.entries) {
            assertTrue(offer(kb.m, way, base).isNotEmpty(), "$way: the bed: drawn on the ended link")
            assertEquals(emptyList(), offer(kb.m, way, snapshotOf(base, kit, kept)), "$way: nothing beside the kit")
        }
        assertEquals(emptyList(), offer(kb.m, KeptWayOut.REMOVE_HELD_OPERATOR_ACCOUNT, snapshotOf(base, firstRun, kept)), "not on the first screen")
        assertEquals(emptyList(), offer(kb.m, KeptWayOut.REMOVE_HELD_OPERATOR_ACCOUNT, snapshotOf(base, null, kept, AppPhase.UNLOCKED)), "only in the journey")
        assertEquals(emptyList(), offer(kb.m, null, base), "no way out: nothing")
        kb.crashes.none()
    }

    // ---- 6 ----

    /** Attack: a press enabled or asking while the app is busy, or an open question that cannot be cancelled then. */
    @Test
    fun aBusyAppAsksNothingButCancelStillCloses() {
        for (end in listOf(LinkDeviceEnd.ANOTHER_SESSION_KEPT, LinkDeviceEnd.KEPT_COPY_DAMAGED)) {
            val id = if (end == LinkDeviceEnd.ANOTHER_SESSION_KEPT) SIGN_OUT else REMOVE_COPY
            val b = WayOutBed()
            b.show(end)
            val keptPress = b.press(id)
            b.holdBusy()
            val p = b.press(id)
            assertFalse(p.enabled, "$end: busy, not enabled")
            b.tap(p)
            b.tap(keptPress)
            assertEquals(SignOutStep.CLOSED, b.state.step, "$end: busy, nothing opened")
            assertNull(b.m.signOutAskOpenNow, "$end: none open")
            assertEquals(0, b.ends.count("signOut"), "$end: no sign-out")
            b.crashes.none()

            val o = WayOutBed()
            o.show(end)
            o.tap(o.press(id))
            val keptYes = o.ask().yes
            o.holdBusy()
            val q = o.ask()
            assertFalse(q.yes.enabled, "$end: busy, the yes not enabled")
            o.tap(q.yes)
            o.tap(keptYes)
            assertEquals(SignOutStep.FIRST, o.state.step, "$end: busy, no step taken")
            assertEquals(0, o.ends.count("signOut"), "$end: busy, no sign-out")
            assertTrue(q.no.enabled, "$end: the cancel enabled")
            o.tap(q.no)
            assertEquals(SignOutStep.CLOSED, o.state.step, "$end: busy, cancel still closes")
            o.crashes.none()
        }

        val h = WayOutBed(FakeScene.LINK_DEVICE_CANCELLED, kept = false)
        val screen = h.show(LinkDeviceEnd.OPERATOR_ACCOUNT_HELD)
        val keptHeld = h.press(REMOVE_HELD)
        h.holdBusy()
        val hp = h.press(REMOVE_HELD)
        assertFalse(hp.enabled, "the held account's press: busy, not enabled")
        h.tap(hp)
        h.tap(keptHeld)
        assertFalse(h.m.removeHeldAsked.value, "busy: nothing asked")
        assertSame(screen, h.api.snapshot.entry, "busy: the screen stays on show")
        h.crashes.none()
    }

    // ---- 7 ----

    /** Attack: an offer drawn over a switch's confirmation, a scene whose list cannot be built, or another screen's ids changed. */
    @Test
    fun nothingOverASwitchAndEveryOtherScreenAsItWas() {
        val kb = WayOutBed()
        kb.show(LinkDeviceEnd.ANOTHER_SESSION_KEPT)
        val base = kb.api.snapshot
        val sw = WayOutBed(FakeScene.OPENED_OTHER_INSTANCE, kept = false)
        val opened = assertIs<OpenedInvite.OtherInstance>(sw.api.snapshot.account?.opened, "the bed: an invitation of another server")
        // The page opened the switch's confirmation on show: closed for the bed, so that nothing is open.
        sw.m.signOutAskOpenNow?.close()
        for (way in listOf(KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, KeptWayOut.REMOVE_THIS_COPY)) {
            assertTrue(offer(sw.m, way, base).isNotEmpty(), "$way: the bed: drawn while nothing is open")
        }
        sw.m.switchAsk(opened).open()
        assertTrue(sw.state.switching, "the bed: the switch's confirmation is open")
        for (way in listOf(KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, KeptWayOut.REMOVE_THIS_COPY)) {
            assertEquals(emptyList(), offer(sw.m, way, base), "$way: nothing over a switch's confirmation")
        }
        assertEquals(0, sw.ends.count("switch"), "no switch asked")
        sw.crashes.none()
        kb.crashes.none()

        var ends = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            val shown = place.screen
            val entry = s.entry
            when {
                entry is EntryScreen.LinkDeviceEnded -> {
                    ends++
                    assertEquals(expectedIds(entry.outcome, s), own, "$scene: its ids")
                }
                shown != null && shown in drawnEntryIds -> assertEquals(drawnEntryIds[shown], own, "$scene: its ids")
                else -> assertTrue(own.none { it.contains(".wayOut.") }, "$scene: no way out drawn: $own")
            }
            b.crashes.none()
        }
        assertTrue(ends >= 2, "the bed: scenes show the ended link: $ends")
    }

    // ---- the confirmation and the entry screen it was opened over ----

    /** The kept account's sign-out offered on an ended link, pressed, and its first yes tapped: its second yes. */
    private fun atSecondStep(b: WayOutBed): IphoneRow.Press {
        b.show(LinkDeviceEnd.ANOTHER_SESSION_KEPT)
        assertNotNull(b.api.snapshot.keptSignedOut, "the bed: an account kept")
        b.tap(b.press(SIGN_OUT))
        b.tap(b.ask().yes)
        assertEquals(SignOutStep.SECOND, b.state.step, "the bed: the second step")
        val second = b.ask().yes
        assertEquals("$ASK.yes.second", second.id, "the bed: the second yes")
        return second
    }

    /** The confirmation is closed; a later ended link of the same kept account offers the press, and [kept] does nothing. */
    private fun closedAndLaterOffered(b: WayOutBed, kept: IphoneRow.Press, label: String) {
        assertEquals(SignOutStep.CLOSED, b.state.step, "$label: the confirmation closed")
        assertNull(b.m.signOutAskOpenNow, "$label: none open")
        b.now += HOLD_MS * 30
        b.show(LinkDeviceEnd.ANOTHER_SESSION_KEPT)
        laterOffered(b, kept, label)
    }

    /** On the later ended link on show: the offer's press, no question, and [kept] tapped does nothing. */
    private fun laterOffered(b: WayOutBed, kept: IphoneRow.Press, label: String) {
        assertNotNull(b.api.snapshot.keptSignedOut, "$label: the bed: the same account kept")
        assertTrue(b.has(SIGN_OUT), "$label: the later ended link draws the offer's press")
        assertFalse(b.has(ASK), "$label: and no question")
        assertEquals(SignOutStep.CLOSED, b.state.step, "$label: closed on the later ended link")
        b.tap(kept)
        assertEquals(SignOutStep.CLOSED, b.state.step, "$label: the kept second yes opens nothing")
        assertFalse(b.has(ASK), "$label: no question after the kept tap")
        assertEquals(0, b.ends.count("signOut"), "$label: nothing signed out")
        assertNotNull(b.api.snapshot.keptSignedOut, "$label: the account still kept")
        b.crashes.none()
    }

    /**
     * [away] tapped over the open second step: drawn snapshot by snapshot, and with the drawings and the model's
     * subscription conflated (the later ended link of the same kept account reached before any drawing in between).
     */
    private fun leavingByPressCloses(away: String) {
        val b = WayOutBed()
        val kept = atSecondStep(b)
        b.tap(b.press(away))
        assertFalse(b.api.snapshot.entry is EntryScreen.LinkDeviceEnded, "$away: the bed: another screen")
        closedAndLaterOffered(b, kept, away)

        var c: Conflating? = null
        val cb = WayOutBed(wrap = { e -> Conflating(e).also { c = it } })
        val conflating = assertNotNull(c, "the bed: the stand-in")
        val keptC = atSecondStep(cb)
        val p = cb.press(away)
        conflating.held = true
        p.tap.press(emptyMap())
        cb.now += HOLD_MS * 30
        val later = EntryScreen.LinkDeviceEnded(LinkDeviceEnd.ANOTHER_SESSION_KEPT, null)
        cb.ends.fake.entryScreen = later
        cb.ends.fake.publish()
        conflating.handOn()
        cb.m.onSnapshot(cb.api.snapshot)
        assertSame(later, cb.api.snapshot.entry, "$away, conflated: the bed: the later ended link")
        laterOffered(cb, keptC, "$away, conflated")
        assertNull(cb.m.signOutAskOpenNow, "$away, conflated: none open")
    }

    /** Attack: "link again" leaves the second step open, to come back on a later ended link already held long enough. */
    @Test
    fun linkAgainClosesTheConfirmation() = leavingByPressCloses(LINK_AGAIN)

    /** Attack: "start over" leaves the second step open, to come back on a later ended link already held long enough. */
    @Test
    fun startOverClosesTheConfirmation() = leavingByPressCloses(START_OVER)

    /** Attack: the engine's own move to another entry screen leaves the second step open over it. */
    @Test
    fun theEnginesOwnMoveClosesTheConfirmation() {
        val same = WayOutBed()
        val keptSame = atSecondStep(same)
        same.show(LinkDeviceEnd.ANOTHER_SESSION_KEPT)
        laterOffered(same, keptSame, "the same kind anew")
        assertNull(same.m.signOutAskOpenNow, "the same kind anew: none open")

        val other = WayOutBed()
        val keptOther = atSecondStep(other)
        other.show(LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL)
        closedAndLaterOffered(other, keptOther, "another end")
    }

    /** Attack: a confirmation opened anew after the close starts at its second step, or with its hold already over. */
    @Test
    fun aConfirmationOpenedAnewCountsItsHoldAnew() {
        val b = WayOutBed()
        val kept = atSecondStep(b)
        b.tap(b.press(LINK_AGAIN))
        closedAndLaterOffered(b, kept, "the bed")
        b.tap(b.press(SIGN_OUT))
        assertEquals(SignOutStep.FIRST, b.state.step, "opened anew at its first step")
        assertEquals("$ASK.yes.first", b.ask().yes.id)
        b.tap(b.ask().yes)
        assertEquals(SignOutStep.SECOND, b.state.step)
        val second = b.ask().yes
        b.tap(second)
        assertEquals(0, b.ends.count("signOut"), "the second yes at once: held")
        b.now += HOLD_MS - 1
        b.tap(second)
        assertEquals(0, b.ends.count("signOut"), "a moment short of the hold: held")
        b.now += 1
        b.tap(second)
        assertEquals(1, b.ends.count("signOut"), "the hold waited out: one sign-out")
        b.crashes.none()
    }

    /** Attack: the same screen drawn again closing the confirmation, or counting its hold anew. */
    @Test
    fun theSameScreenDrawnAgainKeepsTheConfirmation() {
        for (road in listOf("drawn again", "busy on and off")) {
            val b = WayOutBed()
            val second = atSecondStep(b)
            val screen = assertIs<EntryScreen.LinkDeviceEnded>(b.api.snapshot.entry)
            val open = assertNotNull(b.m.signOutAskOpenNow, "$road: the bed: open")
            b.now = HOLD_MS / 2
            if (road == "drawn again") {
                val before = b.api.snapshot
                b.ends.fake.publish()
                assertTrue(before !== b.api.snapshot, "$road: the bed: a new snapshot")
                b.m.onSnapshot(b.api.snapshot)
            } else {
                b.holdBusy()
                b.ends.fake.script.releaseHold()
                b.m.onSnapshot(b.api.snapshot)
                assertFalse(b.api.snapshot.busy, "$road: the bed: busy no more")
            }
            assertSame(screen, b.api.snapshot.entry, "$road: the bed: the same screen object")
            assertSame(open, b.m.signOutAskOpenNow, "$road: still open")
            assertEquals(SignOutStep.SECOND, b.state.step, "$road: still the second step")
            assertTrue(b.has(ASK), "$road: the question on show")
            b.now = HOLD_MS
            b.tap(b.ask().yes)
            assertEquals(1, b.ends.count("signOut"), "$road: the hold counted from its first showing")
            b.crashes.none()
        }
    }

    /** Attack: the held operator account's removal no longer asking on the first screen after the closing. */
    @Test
    fun theHeldAccountsRemovalStillAsksOnTheFirstScreen() {
        val b = WayOutBed()
        b.ends.fake.script.heldAsOperator = FakeScript.HeldOperator("held@example.com", "Held", "https://held.example.com", 0)
        atSecondStep(b)
        b.tap(b.press(START_OVER))
        assertEquals(SignOutStep.CLOSED, b.state.step, "the bed: closed")
        b.show(LinkDeviceEnd.OPERATOR_ACCOUNT_HELD)
        b.tap(b.press(REMOVE_HELD))
        val first = assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the first screen")
        assertNotNull(first.heldAsOperator, "the account still held")
        assertTrue(b.m.removeHeldAsked.value, "its confirmation open there")
        assertEquals(SignOutStep.CLOSED, b.state.step, "no sign-out asked")
        assertEquals(0, b.ends.count("signOut"))
        b.crashes.none()
    }

    /** Attack: a confirmation outside the entry phase closing over a new snapshot of the same account. */
    @Test
    fun outsideTheEntryPhaseANewSnapshotKeepsTheConfirmation() {
        val api = Ends(fake(FakeScene.VAULTS))
        val m = model(api)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: unlocked")
        api.fake.offlineSave("Bank")
        val ask = m.signOutAsk().also { it.open() }
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step, "the bed: the second step")
        val before = api.snapshot
        api.fake.publish()
        assertTrue(before !== api.snapshot, "the bed: a new snapshot")
        m.onSnapshot(api.snapshot)
        assertSame(ask, m.signOutAskOpenNow, "still open")
        assertEquals(SignOutStep.SECOND, m.signOutAskShown.value.step, "still the second step")
        assertEquals(0, api.count("signOut"))
    }
}
