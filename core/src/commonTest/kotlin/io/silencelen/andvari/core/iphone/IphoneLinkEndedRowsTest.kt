package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.NamedWait
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The wait the app itself names in this bed, in seconds: never the wait kept with an ended link. */
private const val APP_WAIT = 7200

/** The engine's fake, keeping each ended link it is asked to leave, and naming a wait of its own. */
private class LinkEndedRecorder(val inner: FaultyEngine) : AppApi by inner {
    val dismissed = ArrayList<EntryScreen.LinkDeviceEnded>()

    override fun retryAfterSeconds(): Int = APP_WAIT

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override fun dismissLinkDevice(screen: EntryScreen.LinkDeviceEnded) {
            dismissed += screen
            inner.entry.dismissLinkDevice(screen)
        }
    }
}

/** The iPhone's model and screens over the app whose device link ended without linking this device. */
private class LinkEndedBed(scene: FakeScene = FakeScene.LINK_DEVICE_CANCELLED) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = LinkEndedRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun ended(): EntryScreen.LinkDeviceEnded = assertIs(api.snapshot.entry, "the bed: the ended link is on show")

    /** The engine's members asked from now on, by name. */
    fun askedSince(before: Int): List<String> = faulty.asked.drop(before)

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** A snapshot of the fake's own with [screen] on show in its place. */
    fun snapshotWith(screen: EntryScreen.LinkDeviceEnded): AppSnapshot {
        val s = faulty.fake.snapshot
        return AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, s.busy)
    }

    /** [screen] on show, published by the fake as the engine publishes an ended link. */
    fun show(screen: EntryScreen.LinkDeviceEnded) {
        faulty.fake.entryScreen = screen
        faulty.fake.publish()
        seen()
        assertSame(screen, api.snapshot.entry, "the bed: the ended link is published")
    }

    /** The rows of [screen] on a snapshot of its own, under [key]. */
    fun rowsOf(screen: EntryScreen.LinkDeviceEnded, key: String): IphoneRowList {
        val snap = snapshotWith(screen)
        return IphoneEntryRows.linkEnded(screens.form, key, { snap }, screens.actions)
    }

    companion object {
        const val PREFIX = "linkEnded."
        const val LINE = "linkEnded.line"
        const val GAP = "linkEnded.gap"
        const val LINK_AGAIN = "linkEnded.linkAgain"
        const val PASSWORD_SIGN_IN = "linkEnded.passwordSignIn"
        const val START_OVER = "linkEnded.startOver"
        const val REMOVE_HELD = "linkEnded.wayOut.removeHeld"
        val PRESSES = listOf(LINK_AGAIN, PASSWORD_SIGN_IN, START_OVER)
    }
}

/**
 * The screen of a device link that ended without linking this device, drawn as rows: the end's line, the press that
 * starts another link, the password sign-in only where the line points to it, and the quiet start over; no way back
 * drawn and the system's own not refused; nothing pressable while the engine is busy.
 */
class IphoneLinkEndedRowsTest {
    /** The ids in the journey with no account kept: the held operator account's way out is the only one drawn there. */
    private fun idsFor(end: LinkDeviceEnd): List<String> =
        listOf("linkEnded.mark", LinkEndedBed.LINE) +
            (if (end == LinkDeviceEnd.OPERATOR_ACCOUNT_HELD) listOf(LinkEndedBed.REMOVE_HELD) else emptyList()) +
            listOf(LinkEndedBed.GAP, LinkEndedBed.LINK_AGAIN) +
            (if (end == LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL) listOf(LinkEndedBed.PASSWORD_SIGN_IN) else emptyList()) +
            LinkEndedBed.START_OVER

    /** Attack: a row missing or out of the phone's order, an id twice, or a line other than the end's own. */
    @Test
    fun everyEndInThePhonesOrderWithItsLine() {
        val b = LinkEndedBed()
        for (end in LinkDeviceEnd.entries) {
            val l = b.rowsOf(EntryScreen.LinkDeviceEnded(end, null), "case:" + end.name)
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$end: no two rows share an id: $all")
            assertEquals(idsFor(end), b.ids(l), "$end: the phone's order")
            val line = b.row<IphoneRow.Line>(LinkEndedBed.LINE, l)
            assertEquals(IphoneSentences.linkDeviceEnd(end, 0).shown(), line.text.shown(), "$end: the end's line")
            assertEquals(IphoneLineLook.PLAIN, line.look, "$end: the line plain")
            assertIs<IphoneRow.Gap>(b.all(l).single { it.id == LinkEndedBed.GAP }, "$end: a gap")
        }
        assertEquals(0, b.api.dismissed.size, "the bed asked nothing")
        b.crashes.none()
    }

    /** Attack: the password sign-in drawn for an end whose line does not point to it, or missing where it does. */
    @Test
    fun thePasswordSignInOnlyWhereTheLinePointsToIt() {
        val b = LinkEndedBed()
        val drawnFor = LinkDeviceEnd.entries.filter { end ->
            LinkEndedBed.PASSWORD_SIGN_IN in b.ids(b.rowsOf(EntryScreen.LinkDeviceEnded(end, null), "case:" + end.name))
        }
        assertEquals(listOf(LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL), drawnFor, "the ends that draw it")
        b.crashes.none()
    }

    /** Attack: the line read from the app's own wait, a wait that ran out said as running, or no wait said as one. */
    @Test
    fun tooManyReadsTheScreensOwnWait() {
        val b = LinkEndedBed()
        var clock = 0L
        val wait = NamedWait(90_500L, { clock })
        val screen = EntryScreen.LinkDeviceEnded(LinkDeviceEnd.TOO_MANY, wait)
        fun line(key: String): IphoneText = b.row<IphoneRow.Line>(LinkEndedBed.LINE, b.rowsOf(screen, key)).text

        val left = wait.secondsLeft()
        assertTrue(left > 0, "the bed: the wait runs")
        assertNotEquals(APP_WAIT, left, "the bed: the screen's wait is not the app's")
        assertNotEquals(
            IphoneSentences.linkDeviceEnd(LinkDeviceEnd.TOO_MANY, APP_WAIT).shown(),
            IphoneSentences.linkDeviceEnd(LinkDeviceEnd.TOO_MANY, left).shown(),
            "the bed: the two waits are said apart",
        )
        assertEquals(IphoneSentences.linkDeviceEnd(LinkDeviceEnd.TOO_MANY, left).shown(), line("case:running").shown(), "running: the seconds left of the screen's wait")

        clock = 90_500L
        assertTrue(wait.over, "the bed: the wait is over")
        val over = screen.lineNow()
        assertEquals(CopyKey.DEVICE_LINK_TOO_MANY_WAIT_OVER, over, "the bed: the engine's own key for a wait that ran out")
        assertEquals(IphoneText.of(CopyKey.DEVICE_LINK_TOO_MANY_WAIT_OVER).shown(), line("case:over").shown(), "over: the engine's own key")

        val none = EntryScreen.LinkDeviceEnded(LinkDeviceEnd.TOO_MANY, null)
        assertNotEquals(
            IphoneSentences.linkDeviceEnd(LinkDeviceEnd.TOO_MANY, APP_WAIT).shown(),
            IphoneSentences.linkDeviceEnd(LinkDeviceEnd.TOO_MANY, 0).shown(),
            "the bed: no wait is said apart from the app's",
        )
        val noWait = b.row<IphoneRow.Line>(LinkEndedBed.LINE, b.rowsOf(none, "case:none")).text
        assertEquals(IphoneSentences.linkDeviceEnd(LinkDeviceEnd.TOO_MANY, 0).shown(), noWait.shown(), "no wait: the sentence given 0")
        assertEquals(APP_WAIT, b.api.retryAfterSeconds(), "the bed: the app names its own wait throughout")
        b.crashes.none()
    }

    /** Attack: a way back drawn, the system's own refused, a press drawn busy, in another style or with other words. */
    @Test
    fun thePressesAndNoWayBack() {
        for (scene in listOf(FakeScene.LINK_DEVICE_CANCELLED, FakeScene.LINK_DEVICE_WRONG_SERVER)) {
            val b = LinkEndedBed(scene)
            val screen = b.ended()
            assertFalse(b.api.snapshot.busy, "$scene, the bed: the engine is not busy")
            val l = b.screens.rows
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "$scene: the screen's key")
            assertFalse(l.centred, "$scene: the rows stand at the top")
            assertFalse(l.backRefused, "$scene: the system's way back is not refused")
            assertFalse(l.keepAwake, "$scene: the screen keeps nothing awake")
            assertEquals(idsFor(screen.outcome), b.ids(l), "$scene: the phone's order")
            assertTrue(b.all(l).none { it.id.endsWith(".back") }, "$scene: no row of the way back")
            assertTrue(b.all(l).none { it is IphoneRow.Back }, "$scene: no back row")
            assertTrue(b.all(l).none { it is IphoneRow.Input }, "$scene: no input")
            val again = b.row<IphoneRow.Press>(LinkEndedBed.LINK_AGAIN, l)
            assertEquals(IphoneText.of(CopyKey.SIGN_IN_LINK_DEVICE).shown(), again.label.shown(), "$scene: link again by its key")
            assertEquals(IphonePressStyle.MAIN, again.style, "$scene: the main press")
            val startOver = b.row<IphoneRow.Press>(LinkEndedBed.START_OVER, l)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.START_OVER).shown(), startOver.label.shown(), "$scene: start over by its constant")
            assertEquals(IphonePressStyle.QUIET, startOver.style, "$scene: the quietest press")
            for (p in listOf(again, startOver)) {
                assertTrue(p.enabled, "${p.id}: enabled while the engine is not busy")
                assertFalse(p.busy, "${p.id}: not drawn busy")
                assertNull(p.under, "${p.id}: no line under it")
                assertTrue(p.sends.isEmpty(), "${p.id}: sends no typed text")
                assertFalse(p.returnsFile, "${p.id}: makes no file")
            }
            b.crashes.none()
        }
        val b = LinkEndedBed()
        val l = b.rowsOf(EntryScreen.LinkDeviceEnded(LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL, null), "case:cannotTell")
        val password = b.row<IphoneRow.Press>(LinkEndedBed.PASSWORD_SIGN_IN, l)
        assertEquals(IphoneText.of(CopyKey.SIGN_IN_PASSWORD).shown(), password.label.shown(), "the password sign-in by its key")
        assertEquals(IphonePressStyle.SECOND, password.style, "the second press")
        assertTrue(password.enabled, "enabled while the engine is not busy")
        assertFalse(password.busy, "not drawn busy")
        assertFalse(l.backRefused, "the system's way back is not refused")
        b.crashes.none()
    }

    /** Attack: link again asking twice on a double tap, for another screen, or asking anything else. */
    @Test
    fun linkAgainAsksOnceForTheScreenAtTheTap() {
        val b = LinkEndedBed()
        val screen = b.ended()
        val before = b.faulty.asked.size
        val p = b.row<IphoneRow.Press>(LinkEndedBed.LINK_AGAIN)
        p.tap.press(emptyMap())
        b.seen()
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.dismissed.size, "asked once: ${b.api.dismissed.size}")
        assertSame(screen, b.api.dismissed.single(), "for the screen at the tap")
        assertEquals(listOf("dismissLinkDevice"), b.askedSince(before), "the engine's own call, once, and nothing else")
        assertIs<EntryScreen.LinkDeviceEntry>(b.api.snapshot.entry, "another link's entry on show")
        b.crashes.none()
    }

    /** Attack: the password sign-in reached by another road than the model's own move, asked twice, or asking anything else. */
    @Test
    fun thePasswordSignInIsTheModelsOwnMove() {
        fun cannotTell(): LinkEndedBed = LinkEndedBed().also { b ->
            b.show(EntryScreen.LinkDeviceEnded(LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL, null))
            assertEquals(LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL, b.ended().outcome, "the bed: the end on show")
        }
        val twin = cannotTell()
        val twinBefore = twin.faulty.asked.size
        twin.m.openPasswordSignInAfterLink(twin.ended())
        val twinAsked = twin.askedSince(twinBefore)
        assertTrue(twinAsked.isNotEmpty(), "the bed: the model's move asks the engine")

        val b = cannotTell()
        val before = b.faulty.asked.size
        val p = b.row<IphoneRow.Press>(LinkEndedBed.PASSWORD_SIGN_IN)
        p.tap.press(emptyMap())
        b.seen()
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(twinAsked, b.askedSince(before), "the model's move, once")
        assertEquals(0, b.api.dismissed.size, "no other link asked")
        assertEquals(twin.api.snapshot.entry?.let { it::class }, b.api.snapshot.entry?.let { it::class }, "the screen the model's move leads to")
        b.crashes.none()
        twin.crashes.none()
    }

    /** Attack: start over asking twice on a double tap, or asking anything else. */
    @Test
    fun startOverAsksOncePerTap() {
        val b = LinkEndedBed()
        b.ended()
        val before = b.faulty.asked.size
        val p = b.row<IphoneRow.Press>(LinkEndedBed.START_OVER)
        p.tap.press(emptyMap())
        b.seen()
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("startOver"), b.askedSince(before), "start over, once")
        assertEquals(0, b.api.dismissed.size, "no other link asked")
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the first screen on show")
        b.crashes.none()
    }

    /** Attack: a press enabled or drawn busy while the engine is busy, or a tap, kept or fresh, asking then. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        val b = LinkEndedBed()
        val keptAgain = b.row<IphoneRow.Press>(LinkEndedBed.LINK_AGAIN)
        val keptStartOver = b.row<IphoneRow.Press>(LinkEndedBed.START_OVER)
        b.holdBusy()
        val before = b.faulty.asked.size
        val busy = b.screens.rows
        val on = b.api.snapshot.entry
        for (id in listOf(LinkEndedBed.LINK_AGAIN, LinkEndedBed.START_OVER)) {
            val p = b.row<IphoneRow.Press>(id, busy)
            assertFalse(p.enabled, "$id: disabled while busy")
            assertFalse(p.busy, "$id: not drawn busy")
            p.tap.press(emptyMap())
        }
        keptAgain.tap.press(emptyMap())
        keptStartOver.tap.press(emptyMap())
        assertEquals(0, b.api.dismissed.size, "no link asked")
        assertEquals(emptyList<String>(), b.askedSince(before), "nothing asked")
        assertSame(on, b.api.snapshot.entry, "the screen stays on show")
        b.crashes.none()

        val c = LinkEndedBed()
        c.show(EntryScreen.LinkDeviceEnded(LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL, null))
        val kept = c.row<IphoneRow.Press>(LinkEndedBed.PASSWORD_SIGN_IN)
        c.holdBusy()
        val cBefore = c.faulty.asked.size
        val fresh = c.row<IphoneRow.Press>(LinkEndedBed.PASSWORD_SIGN_IN, c.screens.rows)
        assertFalse(fresh.enabled, "the password sign-in disabled while busy")
        assertFalse(fresh.busy, "the password sign-in not drawn busy")
        val cOn = c.api.snapshot.entry
        fresh.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        assertEquals(emptyList<String>(), c.askedSince(cBefore), "the password sign-in: nothing asked")
        assertSame(cOn, c.api.snapshot.entry, "the password sign-in: the screen stays on show")
        c.crashes.none()
    }

    /** Attack: a press kept from this list acting on another screen, or on another ended link. */
    @Test
    fun aKeptPressAsksNothingElsewhere() {
        val f = LinkEndedBed()
        val kept = LinkEndedBed.PRESSES.mapNotNull { id -> f.all().singleOrNull { it.id == id } as? IphoneRow.Press }
        assertEquals(2, kept.size, "the bed: two presses kept")
        f.faulty.fake.entry.startOver()
        f.seen()
        val first = assertIs<EntryScreen.FirstRun>(f.api.snapshot.entry, "the bed: the first screen")
        assertTrue(f.all().any { it.id.startsWith("firstRun.") }, "the bed: the first screen is drawn")
        val before = f.faulty.asked.size
        for (p in kept) p.tap.press(emptyMap())
        f.seen()
        assertEquals(0, f.api.dismissed.size, "the first screen: no link asked")
        assertEquals(emptyList<String>(), f.askedSince(before), "the first screen: nothing asked")
        assertSame(first, f.api.snapshot.entry, "the first screen stays on show")
        f.crashes.none()

        val o = LinkEndedBed()
        val earlier = o.ended()
        val keptHere = LinkEndedBed.PRESSES.mapNotNull { id -> o.all().singleOrNull { it.id == id } as? IphoneRow.Press }
        o.faulty.fake.entry.startOver()
        o.seen()
        assertTrue(o.all().any { it.id.startsWith("firstRun.") }, "the bed: the first screen is drawn between")
        val other = EntryScreen.LinkDeviceEnded(LinkDeviceEnd.WRONG_SERVER, null)
        o.show(other)
        val now = o.ended()
        assertNotSame(earlier, now, "the bed: another ended link")
        assertEquals(idsFor(now.outcome), o.ids(), "the bed: the other ended link is drawn")
        val oBefore = o.faulty.asked.size
        for (p in keptHere) p.tap.press(emptyMap())
        o.seen()
        assertEquals(0, o.api.dismissed.size, "another ended link: no link asked")
        assertEquals(emptyList<String>(), o.askedSince(oBefore), "another ended link: nothing asked")
        assertSame(now, o.api.snapshot.entry, "another ended link: its screen stays on show")
        o.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds
        val prefixes = drawnEntryPrefixes
        var ends = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertEquals(keyWithVault(b.screens.form, place, s, l), l.screenKey, "$scene: its key")
            val shown = place.screen
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            val entry = s.entry
            when {
                entry is EntryScreen.LinkDeviceEnded -> {
                    ends++
                    assertEquals(idsFor(entry.outcome), own, "$scene: its ids")
                }
                shown != null && shown in built -> assertEquals(built[shown], own, "$scene: its ids")
                shown != null && shown in prefixes -> {
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(ends >= 2, "the bed: scenes show the ended link: $ends")
    }
}
