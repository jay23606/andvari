package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PayloadSource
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
private val CODE_ORIGIN_BREAK: Char = Char(0x200B)

/** The engine's fake, counting each time it is asked to give the journey up. */
private class CodeStartOverRecorder(val inner: FaultyEngine) : AppApi by inner {
    var startedOver = 0

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override fun startOver() {
            startedOver++
            inner.entry.startOver()
        }
    }
}

/** The iPhone's model and screens over the app that shows the digits of a device link. */
private class LinkCodeBed(scene: FakeScene = FakeScene.LINK_DEVICE_CODE) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = CodeStartOverRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.LinkDeviceCode = assertIs(api.snapshot.entry, "the bed: the code screen is on show")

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

    /** The waiting link answered by the other device, every link of the fake carrying [code]. */
    fun answer(code: String) {
        for (l in faulty.fake.deviceLinks.values) l.code = code
        faulty.fake.script.otherDeviceAnswers()
        seen()
        assertEquals(code, shown().code, "the bed: the screen's code")
    }

    /** A new link from the first screen to an account at [server], its gate confirmed where one is raised, waiting. */
    fun linkTo(server: FakeServer) {
        val account = server.addAccount(FakeScenes.EMAIL, "link-code-bed-password")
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
        assertIs<EntryScreen.LinkDeviceWaiting>(api.snapshot.entry, "the bed: the link waits")
    }

    companion object {
        const val PREFIX = "linkCode."
        const val INSTANCE = "linkCode.instance"
        const val ORIGIN = "linkCode.origin"
        const val SELF_NAMED = "linkCode.selfNamed"
        const val GAP = "linkCode.gap"
        const val CODE = "linkCode.code"
        const val START_OVER = "linkCode.startOver"
    }
}

/**
 * The screen that shows the digits of a device link, drawn as rows: the server, one large code row and the one quiet
 * press that gives the link up; no way back, no press that confirms the digits, and nothing pressable while the engine
 * is busy.
 */
class IphoneLinkCodeRowsTest {
    /** The words a row shows, of every kind this screen and its frame draw. */
    private fun wordsOf(row: IphoneRow): List<String> = when (row) {
        is IphoneRow.Title -> listOf(row.text.shown())
        is IphoneRow.Line -> listOf(row.text.shown())
        is IphoneRow.Notice -> listOf(row.text.shown())
        is IphoneRow.Press -> listOfNotNull(row.label.shown(), row.under?.shown())
        is IphoneRow.Back -> listOf(row.label.shown())
        is IphoneRow.Input -> listOf(row.label.shown())
        is IphoneRow.Scan -> listOf(row.label.shown())
        is IphoneRow.Picture -> listOfNotNull(row.label?.shown())
        is IphoneRow.Ask -> listOf(row.question.shown())
        is IphoneRow.Waiting -> listOf(row.text.shown())
        is IphoneRow.Code -> listOf(row.label.shown()) + row.groups
        else -> emptyList()
    }

    private fun instanceRows(b: LinkCodeBed): List<String> {
        val label = b.shown().instance
        val ids = arrayListOf("linkCode.mark")
        if (label.name.isNotEmpty()) {
            ids += LinkCodeBed.INSTANCE
            val name = b.row<IphoneRow.Line>(LinkCodeBed.INSTANCE)
            assertEquals(label.name, name.text.shown(), "the instance's name")
            assertEquals(IphoneLineLook.PLAIN, name.look, "the name plain")
        }
        ids += LinkCodeBed.ORIGIN
        val origin = b.row<IphoneRow.Line>(LinkCodeBed.ORIGIN)
        assertEquals(label.origin, origin.text.shown().filter { it != CODE_ORIGIN_BREAK }, "the origin's line is the origin")
        assertEquals(IphoneLineLook.MONO, origin.look, "the origin monospaced")
        if (label.selfNamed) {
            ids += LinkCodeBed.SELF_NAMED
            val mark = b.row<IphoneRow.Line>(LinkCodeBed.SELF_NAMED)
            assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), mark.text.shown(), "the mark by its key")
            assertEquals(IphoneLineLook.QUIET, mark.look, "the mark quiet")
        }
        return ids
    }

    /** The code row of the list read now, checked against the screen's code: cut in threes, nothing added or dropped. */
    private fun checkCode(b: LinkCodeBed, what: String) {
        val code = b.shown().code
        val l = b.screens.rows
        val row = b.row<IphoneRow.Code>(LinkCodeBed.CODE, l)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.LINK_CODE_TYPE_THERE).shown(), row.label.shown(), "$what: the label by its constant")
        assertEquals(code, row.groups.joinToString(""), "$what: the groups joined are the code")
        assertEquals(code.chunked(3), row.groups, "$what: cut in threes")
        assertTrue(row.groups.all { it.isNotEmpty() && it.length <= 3 }, "$what: no empty group, none longer than three: ${row.groups}")
        assertTrue(row.groups.dropLast(1).all { it.length == 3 }, "$what: every group but the last is three long: ${row.groups}")
        assertFalse(row.numbered, "$what: not numbered")
        assertTrue(row.large, "$what: large")
        val all = b.all(l)
        assertEquals(1, all.count { it is IphoneRow.Code }, "$what: one code row")
        for (r in all) assertFalse(code in r.id, "$what: ${r.id}: the code in an id")
        // A one-digit code could stand in any text; the whole code is looked for where it is longer than one.
        if (code.length > 1) {
            for (r in all) {
                if (r.id == LinkCodeBed.CODE) continue
                for (w in wordsOf(r)) {
                    assertFalse(code in w, "$what: ${r.id}: the code in its words")
                    assertFalse(row.groups.joinToString(" ") in w, "$what: ${r.id}: the grouped code in its words")
                }
            }
        }
    }

    /** Attack: a row missing or out of the phone's order, an id twice, a way back, or a press that confirms the digits. */
    @Test
    fun theListInThePhonesOrderWithNoWayBackAndOnePress() {
        val b = LinkCodeBed()
        val screen = b.shown()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        assertTrue(l.backRefused, "the system's way back does nothing")
        val all = b.all(l).map { it.id }
        assertEquals(all.size, all.toSet().size, "no two rows share an id: $all")
        val head = instanceRows(b)
        assertEquals(head + listOf(LinkCodeBed.GAP, LinkCodeBed.CODE, LinkCodeBed.START_OVER), b.ids(l), "the phone's order")
        assertIs<IphoneRow.Gap>(b.all(l).single { it.id == LinkCodeBed.GAP }, "the gap")
        val press = b.row<IphoneRow.Press>(LinkCodeBed.START_OVER)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.START_OVER).shown(), press.label.shown(), "the press by its constant")
        assertEquals(IphonePressStyle.QUIET, press.style, "the quietest press")
        assertTrue(press.enabled, "enabled while the engine is not busy")
        assertFalse(press.busy, "not drawn busy")
        assertNull(press.under, "no line under it")
        assertTrue(press.sends.isEmpty(), "sends no typed text")
        assertFalse(press.returnsFile, "makes no file")
        val own = b.all(l).filter { it.id.startsWith(LinkCodeBed.PREFIX) }
        assertEquals(listOf(LinkCodeBed.START_OVER), own.filterIsInstance<IphoneRow.Press>().map { it.id }, "no press but start over")
        // The other screens give their way back an id that ends ".back" and draw it as a back row.
        assertTrue(b.all(l).none { it.id.endsWith(".back") }, "no row of the way back: $all")
        assertTrue(b.all(l).none { it is IphoneRow.Back }, "no back row")
        assertTrue(b.all(l).none { it is IphoneRow.Input }, "no input")
        assertTrue(own.none { it is IphoneRow.Ask || it is IphoneRow.Pick || it is IphoneRow.Tick || it is IphoneRow.Scan }, "nothing else to answer or choose")
        assertSame(screen, b.api.snapshot.entry, "the bed: the screen stays on show")
        b.crashes.none()
    }

    /** Attack: a digit dropped or added, the code cut otherwise than in threes, numbered, small, or standing elsewhere. */
    @Test
    fun theDigitsAreTheScreensCodeCutInThrees() {
        val scene = LinkCodeBed()
        checkCode(scene, "the scene's code")
        scene.crashes.none()
        for (code in listOf("12345678", "7")) {
            val b = LinkCodeBed(FakeScene.LINK_DEVICE_WAITING)
            b.answer(code)
            assertTrue(code.length % 3 != 0, "the bed: a length that is no multiple of three")
            checkCode(b, "the code $code")
            assertEquals(instanceRows(b) + listOf(LinkCodeBed.GAP, LinkCodeBed.CODE, LinkCodeBed.START_OVER), b.ids(), "$code: the phone's order")
            b.crashes.none()
        }
    }

    /** Attack: a tap asking twice, asking nothing, or leaving the screen without giving the link up. */
    @Test
    fun startOverAsksOncePerTap() {
        val b = LinkCodeBed()
        b.shown()
        b.row<IphoneRow.Press>(LinkCodeBed.START_OVER).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.startedOver, "asked once for one tap")
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the first screen on show")
        b.crashes.none()
    }

    /** Attack: the press enabled while the engine is busy, drawn busy, or a tap, kept or fresh, acting then. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        val b = LinkCodeBed()
        val kept = b.row<IphoneRow.Press>(LinkCodeBed.START_OVER)
        b.holdBusy()
        val busy = b.screens.rows
        val press = b.row<IphoneRow.Press>(LinkCodeBed.START_OVER, busy)
        assertFalse(press.enabled, "disabled while busy")
        assertFalse(press.busy, "not drawn busy")
        val before = b.api.snapshot.entry
        kept.tap.press(emptyMap())
        press.tap.press(emptyMap())
        assertEquals(0, b.api.startedOver, "nothing asked")
        assertSame(before, b.api.snapshot.entry, "the screen stays on show")
        b.crashes.none()
    }

    /** Attack: a press kept from this list acting on the first screen, or on another journey's code or waiting screen. */
    @Test
    fun aKeptPressAsksNothingElsewhere() {
        val f = LinkCodeBed()
        val keptHere = f.row<IphoneRow.Press>(LinkCodeBed.START_OVER)
        val first = f.firstRun()
        keptHere.tap.press(emptyMap())
        f.seen()
        assertEquals(0, f.api.startedOver, "the first screen: nothing asked")
        assertSame(first, f.api.snapshot.entry, "the first screen stays on show")
        f.crashes.none()

        val o = LinkCodeBed()
        val earlier = o.shown()
        val key = o.screens.rows.screenKey
        val kept = o.row<IphoneRow.Press>(LinkCodeBed.START_OVER)
        o.linkTo(o.faulty.fake.script.publicInstance)
        val waiting = o.api.snapshot.entry
        kept.tap.press(emptyMap())
        o.seen()
        assertEquals(0, o.api.startedOver, "another journey's waiting screen: nothing asked")
        assertSame(waiting, o.api.snapshot.entry, "another journey's waiting screen stays on show")
        o.answer("305617")
        val now = o.shown()
        assertNotSame(earlier.journey, now.journey, "the bed: another journey")
        assertNotEquals(key, o.screens.rows.screenKey, "the bed: another key")
        kept.tap.press(emptyMap())
        o.seen()
        assertEquals(0, o.api.startedOver, "another journey's code screen: nothing asked")
        assertSame(now, o.api.snapshot.entry, "another journey's code screen stays on show")
        o.crashes.none()
    }

    /** Attack: the list of an earlier code screen kept, or its digits shown beside the new ones. */
    @Test
    fun anotherCodeScreenShowsItsOwnDigitsOnly() {
        val b = LinkCodeBed()
        val old = b.shown().code
        val oldGroups = b.row<IphoneRow.Code>(LinkCodeBed.CODE).groups
        b.linkTo(b.faulty.fake.script.publicInstance)
        val new = "305617"
        b.answer(new)
        assertNotEquals(old, new, "the bed: other digits")
        assertTrue(new.chunked(3).none { it in oldGroups }, "the bed: no group shared")
        val l = b.screens.rows
        val row = b.row<IphoneRow.Code>(LinkCodeBed.CODE, l)
        assertEquals(new.chunked(3), row.groups, "the new digits")
        checkCode(b, "the new code")
        for (r in b.all(l)) {
            assertFalse(old in r.id, "${r.id}: the old code in an id")
            for (w in wordsOf(r)) {
                assertFalse(old in w, "${r.id}: the old code in its words")
                for (g in oldGroups) assertFalse(w == g, "${r.id}: an old group as its words")
            }
        }
        b.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds
        val prefixes = drawnEntryPrefixes
        var codes = 0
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
                    if (shown == EntryScreen.LinkDeviceCode::class) codes++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(codes >= 1, "the bed: a scene shows the code screen: $codes")
    }
}
