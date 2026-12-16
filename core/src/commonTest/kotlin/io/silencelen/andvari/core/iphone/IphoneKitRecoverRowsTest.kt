package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The mark the phone puts before each dot and slash of an origin so that it breaks between its parts. */
private val KIT_ORIGIN_BREAK_MARK: Char = Char(0x200B)

/** The engine's fake, keeping each screen it is asked to recover from and each back; it may answer in the fake's place or throw. */
private class KitRecoverRecorder(val inner: FaultyEngine) : AppApi by inner {
    val recovered = ArrayList<EntryScreen.KitRecover>()
    var backs = 0
    var reply: KitRecoverResult? = null
    var fault = false

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun confirmKitRecovery(screen: EntryScreen.KitRecover): KitRecoverResult {
            recovered += screen
            if (fault) throw IllegalStateException("the engine call failed")
            return reply ?: inner.entry.confirmKitRecovery(screen)
        }

        override fun back(): Boolean {
            backs++
            return inner.entry.back()
        }
    }
}

/** The iPhone's model and screens over the screen before a recovery kit recovers its account. */
private class KitRecoverBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.KIT_RECOVER))
    val api = KitRecoverRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.KitRecover = assertIs(api.snapshot.entry, "the bed: the screen before the recovery is on show")

    fun key(): String = IphoneScreenRows.keyOf(screens.form, m.placeOf(api.snapshot), api.snapshot)

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The kit of the account the scene recovers. */
    fun kit(): String = faulty.fake.script.kitOf(faulty.fake.script.publicInstance.accounts.values.single())

    /** From the first screen, through a new journey, to this screen again with the same kit. */
    fun toAnotherJourney() {
        screens.actions.startOver()
        seen()
        faulty.fake.entry.openSignIn(assertIs(api.snapshot.entry, "the bed: the first screen"))
        seen()
        faulty.fake.entry.openForgot(assertIs(api.snapshot.entry, "the bed: the sign-in's choice"))
        seen()
        faulty.fake.entry.openKitEntry(assertIs(api.snapshot.entry, "the bed: the forgotten password"))
        seen()
        val entry = assertIs<EntryScreen.KitEntry>(api.snapshot.entry, "the bed: the kit's entry")
        val text = kit()
        crashes.scope.launch { faulty.fake.entry.submitKit(entry, text, PayloadSource.SCANNED) }
        seen()
        shown()
    }

    /** The rows of the shown screen with its server's label replaced by [label], under a key of the case's own. */
    fun rowsWith(label: InstanceLabel): Pair<EntryScreen.KitRecover, IphoneRowList> {
        val s = api.snapshot
        val on = shown()
        val screen = EntryScreen.KitRecover(assertNotNull(on.flow, "the bed: a journey"), on.email, label)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, s.busy)
        return screen to IphoneEntryRows.kitRecover(screens.form, "case", { snap }, screens.actions)
    }

    companion object {
        const val PREFIX = "kitRecover."
        const val TITLE = "kitRecover.title"
        const val SETS_LINE = "kitRecover.setsPassword"
        const val INSTANCE = "kitRecover.instance"
        const val ORIGIN = "kitRecover.origin"
        const val SELF_NAMED = "kitRecover.selfNamed"
        const val INSTANCE_GAP = "kitRecover.instanceGap"
        const val CONTINUE = "kitRecover.continue"
        const val GAP = "kitRecover.gap"
        const val BACK = "kitRecover.back"
    }
}

/**
 * The screen before a recovery kit recovers its account, drawn as rows: its title, the line that a new master password
 * is set, the server as the sign-in names it, the press that recovers the account and the way back; the press asking
 * once for the screen at the tap, nothing pressable while the engine is busy, and a kept press acting on no other screen.
 */
class IphoneKitRecoverRowsTest {
    private val serverRowIds = setOf(KitRecoverBed.INSTANCE, KitRecoverBed.ORIGIN, KitRecoverBed.SELF_NAMED)

    private fun serverIds(label: InstanceLabel): List<String> {
        val ids = ArrayList<String>()
        if (label.name.isNotEmpty()) ids += KitRecoverBed.INSTANCE
        ids += KitRecoverBed.ORIGIN
        if (label.selfNamed) ids += KitRecoverBed.SELF_NAMED
        return ids
    }

    /** The rows a server's label gives, checked against the label itself. */
    private fun checkServer(b: KitRecoverBed, l: IphoneRowList, label: InstanceLabel, what: String) {
        assertEquals(serverIds(label), b.all(l).map { it.id }.filter { it in serverRowIds }, "$what: the server's rows")
        if (label.name.isNotEmpty()) {
            val name = b.row<IphoneRow.Line>(KitRecoverBed.INSTANCE, l)
            assertEquals(label.name, name.text.shown(), "$what: the name")
            assertEquals(IphoneLineLook.PLAIN, name.look, "$what: the name plain")
        }
        val origin = b.row<IphoneRow.Line>(KitRecoverBed.ORIGIN, l)
        assertEquals(label.origin, origin.text.shown().filter { it != KIT_ORIGIN_BREAK_MARK }, "$what: the origin whole")
        assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin monospaced")
        if (label.selfNamed) {
            val mark = b.row<IphoneRow.Line>(KitRecoverBed.SELF_NAMED, l)
            assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), mark.text.shown(), "$what: the mark by its key")
            assertEquals(IphoneLineLook.QUIET, mark.look, "$what: the mark quiet")
        }
    }

    /** Attack: a row missing or out of the phone's order, an id twice, the title or the line by another line, an input. */
    @Test
    fun theList() {
        val b = KitRecoverBed()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val screen = b.shown()
        val l = b.screens.rows
        assertEquals(b.key(), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        val all = b.all(l).map { it.id }
        assertEquals(all.size, all.toSet().size, "no two rows share an id: $all")
        val expected = listOf("kitRecover.mark", KitRecoverBed.TITLE, KitRecoverBed.SETS_LINE) + serverIds(screen.instance) +
            listOf(KitRecoverBed.INSTANCE_GAP, KitRecoverBed.CONTINUE, KitRecoverBed.GAP, KitRecoverBed.BACK)
        assertEquals(expected, b.ids(l), "the phone's order")
        val title = b.row<IphoneRow.Title>(KitRecoverBed.TITLE, l)
        assertEquals(IphoneText.of(screen.title).shown(), title.text.shown(), "the title is the screen's own line")
        val sets = b.row<IphoneRow.Line>(KitRecoverBed.SETS_LINE, l)
        assertEquals(IphoneText.of(screen.setsPasswordLine).shown(), sets.text.shown(), "the line is the screen's own")
        assertEquals(IphoneLineLook.QUIET, sets.look, "the line quiet")
        checkServer(b, l, screen.instance, "the engine's label")
        assertIs<IphoneRow.Gap>(b.all(l).single { it.id == KitRecoverBed.INSTANCE_GAP }, "a gap")
        val press = b.row<IphoneRow.Press>(KitRecoverBed.CONTINUE, l)
        assertEquals(IphoneText.ph(IphonePlaceholder.CONTINUE).shown(), press.label.shown(), "the press's label")
        assertEquals(IphonePressStyle.MAIN, press.style, "the phone's main button")
        assertTrue(press.enabled, "enabled while the engine is not busy")
        assertFalse(press.busy, "not busy")
        assertNull(press.under, "no line under the press")
        assertTrue(press.sends.isEmpty(), "the press sends no typed text")
        assertTrue(b.all(l).none { it is IphoneRow.Input }, "no input")
        assertTrue(b.api.recovered.isEmpty(), "nothing asked at a read")
        b.crashes.none()
    }

    /** Attack: a name row for no name, the origin cut or changed, the self-named line missing or shown for a vouched name. */
    @Test
    fun theServerAsTheSignInNamesIt() {
        val cases = listOf(
            InstanceLabel("", "https://vault.a-rather-long-host-name-for-a-family-server.example.org", ServerKind.PRIVATE_SERVER, true),
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, false),
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, true),
            InstanceLabel("", "https://vault.example", ServerKind.PRIVATE_SERVER, false),
        )
        for (label in cases) {
            val what = "${label.name.ifEmpty { "no name" }} ${label.origin} ${label.selfNamed}"
            val b = KitRecoverBed()
            val (screen, l) = b.rowsWith(label)
            assertSame(label, screen.instance, "$what: the bed: the label")
            val own = b.all(l).map { it.id }
            assertEquals(own.size, own.toSet().size, "$what: no two rows share an id: $own")
            assertEquals(listOf("kitRecover.mark", KitRecoverBed.TITLE, KitRecoverBed.SETS_LINE) + serverIds(label) +
                listOf(KitRecoverBed.INSTANCE_GAP, KitRecoverBed.CONTINUE, KitRecoverBed.GAP, KitRecoverBed.BACK), own, "$what: the phone's order")
            checkServer(b, l, label, what)
            b.crashes.none()
        }
    }

    /** Attack: the press asking for another screen, or twice on a double tap. */
    @Test
    fun thePressAsksOnceForTheScreenAtTheTap() {
        val b = KitRecoverBed()
        val screen = b.shown()
        val p = b.row<IphoneRow.Press>(KitRecoverBed.CONTINUE)
        p.tap.press(emptyMap())
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.recovered.size, "asked once: ${b.api.recovered.size}")
        assertSame(screen, b.api.recovered.single(), "for the screen at the tap")
        assertIs<EntryScreen.ReplacePassword>(b.api.snapshot.entry, "the bed: the recovery leads on")
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.recovered.size, "nothing asked on the next screen")
        b.crashes.none()

        val h = KitRecoverBed()
        val held = h.shown()
        val q = h.row<IphoneRow.Press>(KitRecoverBed.CONTINUE)
        h.faulty.fake.script.holdNext()
        q.tap.press(emptyMap())
        h.seen()
        q.tap.press(emptyMap())
        h.row<IphoneRow.Press>(KitRecoverBed.CONTINUE).tap.press(emptyMap())
        h.seen()
        assertEquals(1, h.api.recovered.size, "asked once while the answer is held: ${h.api.recovered.size}")
        assertSame(held, h.api.recovered.single(), "for the screen at the tap")
    }

    /** Attack: a press left stuck after an answer or a call that failed, or a second tap asking for a screen not on show. */
    @Test
    fun afterEveryAnswerASecondTapAsksOnlyForTheScreenOnShow() {
        val cases = KitRecoverResult.entries.map { it.name to { r: KitRecoverRecorder -> r.reply = it } } +
            listOf("fault" to { r: KitRecoverRecorder -> r.fault = true })
        for ((what, arrange) in cases) {
            val b = KitRecoverBed()
            arrange(b.api)
            val p = b.row<IphoneRow.Press>(KitRecoverBed.CONTINUE)
            p.tap.press(emptyMap())
            b.seen()
            assertEquals(1, b.api.recovered.size, "$what: asked once")
            val on = b.shown()
            assertFalse(b.row<IphoneRow.Press>(KitRecoverBed.CONTINUE).busy, "$what: the press is free again")
            p.tap.press(emptyMap())
            b.seen()
            assertEquals(2, b.api.recovered.size, "$what: a second tap asks again")
            assertSame(on, b.api.recovered[1], "$what: for the screen then on show")
            b.screens.actions.back()
            b.seen()
            assertFalse(b.api.snapshot.entry is EntryScreen.KitRecover, "$what: the bed: another screen on show")
            b.screens.rows
            p.tap.press(emptyMap())
            b.seen()
            assertEquals(2, b.api.recovered.size, "$what: nothing asked on another screen")
            if (!b.api.fault) b.crashes.none()
        }
    }

    /** Attack: the press enabled, drawn free or acting while the engine is busy. */
    @Test
    fun nothingWhileBusy() {
        val c = KitRecoverBed()
        val kept = c.row<IphoneRow.Press>(KitRecoverBed.CONTINUE)
        c.holdBusy()
        val press = c.row<IphoneRow.Press>(KitRecoverBed.CONTINUE, c.screens.rows)
        assertFalse(press.enabled, "disabled while busy")
        assertTrue(press.busy, "drawn busy while busy")
        val before = c.api.snapshot.entry
        kept.tap.press(emptyMap())
        press.tap.press(emptyMap())
        assertTrue(c.api.recovered.isEmpty(), "nothing asked while busy")
        assertSame(before, c.api.snapshot.entry, "the screen stays on show")
        c.crashes.none()
    }

    /** Attack: a press kept from this list acting on the new password's screen, the kit's screen, or another journey's same screen. */
    @Test
    fun aKeptPressAsksNothingOnAnotherScreen() {
        val a = KitRecoverBed()
        val keptA = a.row<IphoneRow.Press>(KitRecoverBed.CONTINUE)
        val on = a.shown()
        a.crashes.scope.launch { a.faulty.fake.entry.confirmKitRecovery(on) }
        a.seen()
        val replace = assertIs<EntryScreen.ReplacePassword>(a.api.snapshot.entry, "the bed: the new password's screen")
        a.screens.rows
        keptA.tap.press(emptyMap())
        a.seen()
        assertTrue(a.api.recovered.isEmpty(), "nothing asked on the new password's screen")
        assertSame(replace, a.api.snapshot.entry, "the new password's screen stays on show")
        a.crashes.none()

        val b = KitRecoverBed()
        val keptB = b.row<IphoneRow.Press>(KitRecoverBed.CONTINUE)
        b.screens.actions.back()
        b.seen()
        val kitEntry = assertIs<EntryScreen.KitEntry>(b.api.snapshot.entry, "the bed: the kit's screen after the way back")
        b.screens.rows
        keptB.tap.press(emptyMap())
        b.seen()
        assertTrue(b.api.recovered.isEmpty(), "nothing asked on the kit's screen")
        assertSame(kitEntry, b.api.snapshot.entry, "the kit's screen stays on show")
        b.crashes.none()

        val c = KitRecoverBed()
        val keptC = c.row<IphoneRow.Press>(KitRecoverBed.CONTINUE)
        val firstKey = c.key()
        val first = c.shown()
        c.toAnotherJourney()
        val again = c.shown()
        assertNotSame(first, again, "the bed: another screen object")
        assertNotEquals(firstKey, c.key(), "the bed: another journey's key")
        c.screens.rows
        keptC.tap.press(emptyMap())
        c.seen()
        assertTrue(c.api.recovered.isEmpty(), "nothing asked on another journey's same screen")
        assertSame(again, c.api.snapshot.entry, "that screen stays on show")
        c.crashes.none()
    }

    /** Attack: no way back, a way back that asks the recovery, acts twice, or does not leave the screen. */
    @Test
    fun theWayBack() {
        val b = KitRecoverBed()
        val before = b.shown()
        val back = b.row<IphoneRow.Back>(KitRecoverBed.BACK)
        assertEquals(IphoneText.ph(IphonePlaceholder.BACK).shown(), back.label.shown(), "the way back's label")
        assertTrue(back.enabled, "enabled while the engine is not busy")
        assertIs<IphoneRow.Gap>(b.all().single { it.id == KitRecoverBed.GAP }, "a gap before it")
        back.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.backs, "the engine's back once")
        assertNotSame(before, b.api.snapshot.entry, "the way back leaves the screen")
        assertFalse(b.api.snapshot.entry is EntryScreen.KitRecover, "another screen on show")
        back.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.backs, "a kept way back acts on no other screen")
        assertTrue(b.api.recovered.isEmpty(), "the recovery never asked")
        b.crashes.none()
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
                    if (shown == EntryScreen.KitRecover::class) shownHere++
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
