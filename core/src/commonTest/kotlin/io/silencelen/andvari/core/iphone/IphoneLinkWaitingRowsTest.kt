package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeServer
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

/** The mark the phone puts before each dot and slash of an origin so that it breaks between its parts. */
private val LINK_ORIGIN_BREAK: Char = Char(0x200B)

/** The engine's fake, counting each time it is asked to give the journey up. */
private class StartOverRecorder(val inner: FaultyEngine) : AppApi by inner {
    var startedOver = 0

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override fun startOver() {
            startedOver++
            inner.entry.startOver()
        }
    }
}

/** The iPhone's model and screens over the app whose device link is claimed and waits for the other device. */
private class LinkWaitingBed(scene: FakeScene = FakeScene.LINK_DEVICE_WAITING) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = StartOverRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun waiting(): EntryScreen.LinkDeviceWaiting = assertIs(api.snapshot.entry, "the bed: the waiting screen is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The first screen, the link given up by the engine itself, not through the screen's press. */
    fun firstRun(): EntryScreen.FirstRun {
        faulty.fake.entry.startOver()
        seen()
        return assertIs(api.snapshot.entry, "the bed: the first screen")
    }

    /** A new link from the first screen to an account at [server], its gate confirmed where one is raised. */
    fun linkTo(server: FakeServer) {
        val account = server.addAccount(FakeScenes.EMAIL, "link-bed-password")
        faulty.fake.entry.openSignIn(firstRun())
        seen()
        faulty.fake.entry.openLinkDevice(assertIs(api.snapshot.entry, "the bed: the sign-in's choice"))
        seen()
        val entry: EntryScreen.LinkDeviceEntry = assertIs(api.snapshot.entry, "the bed: the link's entry")
        crashes.scope.launch { faulty.fake.entry.submitDeviceLink(entry, faulty.fake.script.deviceLinkFrom(account, "MacBook"), PayloadSource.SCANNED) }
        seen()
        var steps = 0
        while (api.snapshot.entry is EntryScreen.TrustGate) {
            assertTrue(steps++ < 3, "the bed: the gate is confirmed")
            screens.actions.confirmTrustGate(assertIs(api.snapshot.entry)) {}
            seen()
        }
        waiting()
    }

    /** A server of its own, named [name], that nothing vouches for. */
    fun family(name: String): FakeServer {
        val script = faulty.fake.script
        val server = script.server(FakeScenes.FAMILY_ORIGIN) ?: script.addServer(FakeScenes.FAMILY_ORIGIN, name, ServerKind.PRIVATE_SERVER)
        server.name = name
        return server
    }

    companion object {
        const val PREFIX = "linkWaiting."
        const val INSTANCE = "linkWaiting.instance"
        const val ORIGIN = "linkWaiting.origin"
        const val SELF_NAMED = "linkWaiting.selfNamed"
        const val LINE = "linkWaiting.line"
        const val START_OVER = "linkWaiting.startOver"
    }
}

/**
 * The screen of a claimed device link waiting for the other device, drawn as rows: the server, the waiting line and the
 * one quiet press that gives the link up; no way back, and nothing pressable while the engine is busy.
 */
class IphoneLinkWaitingRowsTest {
    private fun instanceRows(b: LinkWaitingBed, what: String): List<String> {
        val label = b.waiting().instance
        val ids = arrayListOf("linkWaiting.mark")
        if (label.name.isNotEmpty()) {
            ids += LinkWaitingBed.INSTANCE
            val name = b.row<IphoneRow.Line>(LinkWaitingBed.INSTANCE)
            assertEquals(label.name, name.text.shown(), "$what: the instance's name")
            assertEquals(IphoneLineLook.PLAIN, name.look, "$what: the name plain")
        } else {
            assertTrue(b.all().none { it.id == LinkWaitingBed.INSTANCE }, "$what: no name row")
        }
        ids += LinkWaitingBed.ORIGIN
        val origin = b.row<IphoneRow.Line>(LinkWaitingBed.ORIGIN)
        assertEquals(label.origin, origin.text.shown().filter { it != LINK_ORIGIN_BREAK }, "$what: the origin's line is the origin")
        assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin monospaced")
        if (label.selfNamed) {
            ids += LinkWaitingBed.SELF_NAMED
            val mark = b.row<IphoneRow.Line>(LinkWaitingBed.SELF_NAMED)
            assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), mark.text.shown(), "$what: the mark by its key")
            assertEquals(IphoneLineLook.QUIET, mark.look, "$what: the mark quiet")
        } else {
            assertTrue(b.all().none { it.id == LinkWaitingBed.SELF_NAMED }, "$what: no mark")
        }
        return ids
    }

    /** Attack: a row missing or out of the phone's order, an id twice, or a way back on a link that has none. */
    @Test
    fun theListInThePhonesOrderWithNoWayBack() {
        val b = LinkWaitingBed()
        val screen = b.waiting()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        assertTrue(l.backRefused, "the system's way back does nothing")
        val all = b.all(l).map { it.id }
        assertEquals(all.size, all.toSet().size, "no two rows share an id: $all")
        val head = instanceRows(b, "the scene")
        assertEquals(head + listOf(LinkWaitingBed.LINE, LinkWaitingBed.START_OVER), b.ids(l), "the phone's order")
        val line = b.row<IphoneRow.Line>(LinkWaitingBed.LINE)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.LINK_DEVICE_WAITING).shown(), line.text.shown(), "the waiting line by its constant")
        val press = b.row<IphoneRow.Press>(LinkWaitingBed.START_OVER)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.START_OVER).shown(), press.label.shown(), "the press by its constant")
        assertEquals(IphonePressStyle.QUIET, press.style, "the quietest press")
        assertTrue(press.enabled, "enabled while the engine is not busy")
        assertFalse(press.busy, "not drawn busy")
        assertNull(press.under, "no line under it")
        assertTrue(press.sends.isEmpty(), "sends no typed text")
        assertFalse(press.returnsFile, "makes no file")
        // The other screens give their way back an id that ends ".back" and draw it as a back row.
        assertTrue(b.all(l).none { it.id.endsWith(".back") }, "no row of the way back: $all")
        assertTrue(b.all(l).none { it is IphoneRow.Back }, "no back row")
        assertTrue(b.all(l).none { it is IphoneRow.Input }, "no input")
        assertSame(screen, b.api.snapshot.entry, "the bed: the screen stays on show")
        b.crashes.none()
    }

    /** Attack: the name drawn when empty, the origin cut or altered, the self-named mark on a vouched server or missing. */
    @Test
    fun theServerAsTheSignInNamesIt() {
        val cases = listOf<Pair<String, (LinkWaitingBed) -> Unit>>(
            "as the scene has it" to {},
            "named, its own" to { it.linkTo(it.family("Family")) },
            "no name, its own" to { it.linkTo(it.family("")) },
            "no name, vouched" to { it.faulty.fake.script.publicInstance.name = ""; it.linkTo(it.faulty.fake.script.publicInstance) },
        )
        var marks = 0
        var names = 0
        for ((what, set) in cases) {
            val b = LinkWaitingBed()
            set(b)
            val screen = b.waiting()
            if (screen.instance.selfNamed) marks++
            if (screen.instance.name.isNotEmpty()) names++
            val l = b.screens.rows
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$what: no two rows share an id: $all")
            val head = instanceRows(b, what)
            assertEquals(head + listOf(LinkWaitingBed.LINE, LinkWaitingBed.START_OVER), b.ids(l), "$what: the phone's order")
            assertEquals(0, b.api.startedOver, "$what: the bed asked nothing through the screen")
            b.crashes.none()
        }
        assertTrue(marks in 1 until cases.size, "the bed: the mark both present and absent: $marks")
        assertTrue(names in 1 until cases.size, "the bed: the name both present and absent: $names")
    }

    /** Attack: a tap asking twice, asking nothing, or leaving the screen without giving the link up. */
    @Test
    fun startOverAsksOncePerTap() {
        val b = LinkWaitingBed()
        b.waiting()
        b.row<IphoneRow.Press>(LinkWaitingBed.START_OVER).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.startedOver, "asked once for one tap")
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the first screen on show")
        b.crashes.none()
    }

    /** Attack: the press enabled while the engine is busy, drawn busy, or a tap, kept or fresh, acting then. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        val b = LinkWaitingBed()
        val kept = b.row<IphoneRow.Press>(LinkWaitingBed.START_OVER)
        b.holdBusy()
        val busy = b.screens.rows
        val press = b.row<IphoneRow.Press>(LinkWaitingBed.START_OVER, busy)
        assertFalse(press.enabled, "disabled while busy")
        assertFalse(press.busy, "not drawn busy")
        val before = b.api.snapshot.entry
        kept.tap.press(emptyMap())
        press.tap.press(emptyMap())
        assertEquals(0, b.api.startedOver, "nothing asked")
        assertSame(before, b.api.snapshot.entry, "the screen stays on show")
        b.crashes.none()
    }

    /** Attack: a press kept from this list acting on the first screen or on another journey's waiting screen. */
    @Test
    fun aKeptPressAsksNothingElsewhere() {
        val f = LinkWaitingBed()
        val keptHere = f.row<IphoneRow.Press>(LinkWaitingBed.START_OVER)
        val first = f.firstRun()
        keptHere.tap.press(emptyMap())
        f.seen()
        assertEquals(0, f.api.startedOver, "the first screen: nothing asked")
        assertSame(first, f.api.snapshot.entry, "the first screen stays on show")
        f.crashes.none()

        val o = LinkWaitingBed()
        val earlier = o.waiting()
        val key = o.screens.rows.screenKey
        val kept = o.row<IphoneRow.Press>(LinkWaitingBed.START_OVER)
        o.linkTo(o.faulty.fake.script.publicInstance)
        val now = o.waiting()
        assertNotSame(earlier.journey, now.journey, "the bed: another journey")
        assertNotEquals(key, o.screens.rows.screenKey, "the bed: another key")
        kept.tap.press(emptyMap())
        o.seen()
        assertEquals(0, o.api.startedOver, "another journey: nothing asked")
        assertSame(now, o.api.snapshot.entry, "another journey: its screen stays on show")
        o.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds
        val prefixes = drawnEntryPrefixes
        var waits = 0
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
                    if (shown == EntryScreen.LinkDeviceWaiting::class) waits++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(waits >= 1, "the bed: a scene shows the waiting screen: $waits")
    }
}
