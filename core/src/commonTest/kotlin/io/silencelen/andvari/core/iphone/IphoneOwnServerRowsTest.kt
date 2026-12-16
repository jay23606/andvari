package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, keeping each address it is handed, on this screen and on the sign-in's server screen, with its screen. */
private class AddressRecorder(val inner: FaultyEngine) : AppApi by inner {
    val submitted = ArrayList<Pair<EntryScreen.OwnServer, String>>()
    val chosen = ArrayList<Pair<EntryScreen.SignInServer, String>>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun submitServerAddress(screen: EntryScreen.OwnServer, input: String): ServerResult {
            submitted += screen to input
            return inner.entry.submitServerAddress(screen, input)
        }

        override suspend fun chooseOwnServer(screen: EntryScreen.SignInServer, address: String): ServerResult {
            chosen += screen to address
            return inner.entry.chooseOwnServer(screen, address)
        }
    }
}

/** The iPhone's model and screens over [scene]. */
private class OwnServerBed(scene: FakeScene = FakeScene.OWN_SERVER) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = AddressRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }

    inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun own(): EntryScreen.OwnServer = assertIs(api.snapshot.entry, "the bed: the own server's screen is on show")

    fun asked(): Int = api.submitted.size + api.chosen.size
}

/**
 * "Use your own server" drawn as rows: the title, the address, the main press and the way back in the phone's order,
 * the address sent trimmed once for the screen at the tap, a blank one asking nothing, nothing pressable while the
 * engine is busy, a kept press acting on no other screen, and the typed address shown in no row.
 */
class IphoneOwnServerRowsTest {
    private val title = "ownServer.title"
    private val address = "ownServer.address"
    private val connect = "ownServer.connect"
    private val gap = "ownServer.gap"
    private val back = "ownServer.back"
    private val rows = listOf("ownServer.mark", title, address, connect, gap, back)

    private val otherAddress = "signInServer.address"
    private val otherConnect = "signInServer.connect"

    /** An address the fake knows nothing of: the screen stays on show after it is sent. */
    private val unknown = "https://vault.example.com"

    private fun placeholderOf(text: IphoneText, label: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, label).placeholder

    private fun own(b: OwnServerBed, l: IphoneRowList = b.screens.rows): List<String> = b.ids(l).filter { !it.startsWith("frame.") }

    /** The engine is held midway through an intent: the snapshot is busy, on the same screen. */
    private fun holdBusy(b: OwnServerBed) {
        b.faulty.fake.script.holdNext()
        b.crashes.scope.launch { b.faulty.fake.openAppLink("andvari://held") }
        assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
    }

    /** From the own server's screen back to the first screen, its list read as the view reads it. */
    private fun leaveToFirstRun(b: OwnServerBed) {
        b.screens.actions.back()
        b.seen()
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen is on show")
        b.screens.rows
    }

    /** From the first screen to the sign-in's server screen, each list read on the way. */
    private fun toSignInServer(b: OwnServerBed) {
        b.screens.actions.openSignIn(assertIs(b.api.snapshot.entry))
        b.seen()
        b.screens.rows
        b.screens.actions.openPasswordSignIn(assertIs(b.api.snapshot.entry))
        b.seen()
        assertIs<EntryScreen.SignInServer>(b.api.snapshot.entry, "the bed: the sign-in's server screen is on show")
    }

    /** The words a row shows, of every kind this screen and its frame draw. */
    private fun wordsOf(row: IphoneRow): List<String> = when (row) {
        is IphoneRow.Title -> listOf(row.text.shown())
        is IphoneRow.Line -> listOf(row.text.shown())
        is IphoneRow.Notice -> listOf(row.text.shown())
        is IphoneRow.Press -> listOfNotNull(row.label.shown(), row.under?.shown())
        is IphoneRow.Back -> listOf(row.label.shown())
        is IphoneRow.Input -> listOf(row.label.shown())
        is IphoneRow.Ask -> listOf(row.question.shown())
        is IphoneRow.Waiting -> listOf(row.text.shown())
        else -> emptyList()
    }

    /** Attack: a row missing, out of the phone's order, of another kind or look, or drawn twice. */
    @Test
    fun theRowsAreThePhonesInItsOrder() {
        val b = OwnServerBed()
        b.own()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.m.placeOf(b.api.snapshot)), l.screenKey, "the screen's key: of its phase and class")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.backRefused, "the screen can be left")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        assertEquals(rows, own(b, l), "the phone's rows in its order")
        assertEquals(b.ids(l).size, b.ids(l).toSet().size, "no id twice: ${b.ids(l)}")

        val t = b.row<IphoneRow.Title>(l, title)
        assertEquals(IphoneText.of(CopyKey.FIRST_OWN_SERVER).shown(), t.text.shown(), "the title's key")
        assertFalse(t.small, "the title: the large look")
        val a = b.row<IphoneRow.Input>(l, address)
        assertEquals(IphonePlaceholder.SERVER_ADDRESS_FIELD, placeholderOf(a.label, "the address"), "the address field's label")
        assertEquals(IphoneInputKind.ADDRESS, a.kind, "the address: a web address")
        assertTrue(a.mono, "the address: monospaced")
        assertFalse(a.eye, "the address: no eye")
        assertFalse(a.strength, "the address: no strength")
        assertFalse(a.echo, "the address: not echoed")
        val c = b.row<IphoneRow.Press>(l, connect)
        assertEquals(IphonePlaceholder.SUBMIT_ADDRESS, placeholderOf(c.label, "connect"), "connect's label")
        assertEquals(IphonePressStyle.MAIN, c.style, "connect: the main button")
        assertTrue(c.enabled, "connect: enabled")
        assertFalse(c.busy, "connect: not drawn busy")
        assertEquals(listOf(address), c.sends, "connect: sends the address")
        b.row<IphoneRow.Gap>(l, gap)
        val k = b.row<IphoneRow.Back>(l, back)
        assertEquals(IphonePlaceholder.BACK, placeholderOf(k.label, "the back"), "the back's label")
        assertTrue(k.enabled, "the back: enabled")
        b.crashes.none()
    }

    /** Attack: the address sent untrimmed, with what was typed around it, twice for a doubled tap, or with the screen the list was read with. */
    @Test
    fun theAddressIsSentTrimmedOnceForTheScreenAtTheTap() {
        val b = OwnServerBed()
        val s = b.own()
        val press = b.row<IphoneRow.Press>(b.screens.rows, connect)
        b.faulty.fake.script.holdNext()
        press.tap.press(mapOf(address to " \t ${FakeScenes.FAMILY_ORIGIN}\n "))
        press.tap.press(mapOf(address to " \t ${FakeScenes.FAMILY_ORIGIN}\n "))
        b.faulty.fake.script.releaseHold()
        assertEquals(listOf(s to FakeScenes.FAMILY_ORIGIN), b.api.submitted, "once, trimmed, with the screen on show")
        assertTrue(b.api.chosen.isEmpty(), "the sign-in's choice not asked")
        b.crashes.none()

        val n = OwnServerBed()
        val old = n.own()
        val held = n.row<IphoneRow.Press>(n.screens.rows, connect)
        n.api.entry.back()
        n.api.entry.openOwnServer(assertIs(n.api.snapshot.entry))
        n.seen()
        val newer = n.own()
        assertNotSame(old, newer, "the bed: a newer screen object")
        held.tap.press(mapOf(address to " $unknown "))
        assertEquals(listOf(newer to unknown), n.api.submitted, "with the screen of the snapshot at the tap")
        n.crashes.none()
    }

    /** Attack: a blank address handed to the engine, or the press left busy or held after it. */
    @Test
    fun aBlankAddressAsksNothingAndLeavesNothingBusy() {
        for (typed in listOf("", "   ", " \t\n ")) {
            val b = OwnServerBed()
            val before = b.api.snapshot.entry
            b.row<IphoneRow.Press>(b.screens.rows, connect).tap.press(mapOf(address to typed))
            assertEquals(0, b.asked(), "'$typed': the engine is asked nothing")
            assertSame(before, b.api.snapshot.entry, "'$typed': the screen stays")
            assertFalse(b.api.snapshot.busy, "'$typed': the engine is not busy")
            val after = b.row<IphoneRow.Press>(b.screens.rows, connect)
            assertFalse(after.busy, "'$typed': connect is not left busy")
            assertTrue(after.enabled, "'$typed': connect can be pressed again")
            after.tap.press(mapOf(address to " $unknown"))
            assertEquals(listOf(b.own() to unknown), b.api.submitted, "'$typed': a real address typed afterwards is sent")
            b.crashes.none()
        }
    }

    /** Attack: the press drawn enabled or not busy while the engine is busy, or a tap made then asking the engine. */
    @Test
    fun whileBusyThePressIsDisabledDrawnBusyAndAsksNothing() {
        for (keptFirst in listOf(true, false)) {
            val b = OwnServerBed()
            val kept = b.row<IphoneRow.Press>(b.screens.rows, connect)
            holdBusy(b)
            val l = b.screens.rows
            val c = b.row<IphoneRow.Press>(l, connect)
            assertFalse(c.enabled, "connect: disabled while busy")
            assertTrue(c.busy, "connect: drawn busy")
            assertFalse(b.row<IphoneRow.Back>(l, back).enabled, "the back: disabled while busy")
            val before = b.api.snapshot.entry
            (if (keptFirst) kept else c).tap.press(mapOf(address to unknown))
            assertEquals(0, b.asked(), "kept from before the busy: $keptFirst; nothing asked")
            assertSame(before, b.api.snapshot.entry, "the screen stays")
            b.crashes.none()
        }
    }

    /** Attack: a send kept from one address screen acting on the other, or on this screen after it was left and came back. */
    @Test
    fun aKeptSendActsOnNoOtherScreenAndNotAfterComingBack() {
        val typed = mapOf(address to unknown, otherAddress to unknown)

        val b = OwnServerBed()
        val kept = b.row<IphoneRow.Press>(b.screens.rows, connect)
        leaveToFirstRun(b)
        toSignInServer(b)
        val there = b.screens.rows
        assertTrue(otherConnect in b.ids(there), "the bed: the sign-in's server screen is drawn")
        kept.tap.press(typed)
        assertEquals(0, b.asked(), "this screen's send on the sign-in's server screen: nothing asked")
        b.crashes.none()

        val o = OwnServerBed(FakeScene.SIGN_IN_SERVER)
        val keptOther = o.row<IphoneRow.Press>(o.screens.rows, otherConnect)
        o.screens.actions.back()
        o.seen()
        o.screens.rows
        o.screens.actions.back()
        o.seen()
        o.screens.rows
        o.screens.actions.openOwnServer(assertIs(o.api.snapshot.entry))
        o.seen()
        o.own()
        assertEquals(rows, own(o), "the bed: this screen is drawn")
        keptOther.tap.press(typed)
        assertEquals(0, o.asked(), "the sign-in's server send on this screen: nothing asked")
        o.crashes.none()

        val r = OwnServerBed()
        val before = r.row<IphoneRow.Press>(r.screens.rows, connect)
        leaveToFirstRun(r)
        r.screens.actions.openOwnServer(assertIs(r.api.snapshot.entry))
        r.seen()
        val again = r.own()
        before.tap.press(typed)
        assertEquals(0, r.asked(), "a send kept from before the screen was left: nothing asked")
        r.row<IphoneRow.Press>(r.screens.rows, connect).tap.press(typed)
        assertEquals(listOf(again to unknown), r.api.submitted, "once the list was read again, its send is asked")
        r.crashes.none()
    }

    /** Attack: the typed address echoed back in a row's words or id. */
    @Test
    fun theTypedAddressIsInNoRow() {
        val b = OwnServerBed()
        b.row<IphoneRow.Press>(b.screens.rows, connect).tap.press(mapOf(address to unknown))
        assertEquals(1, b.api.submitted.size, "the bed: the address was sent")
        b.own()
        val l = b.screens.rows
        assertEquals(rows, own(b, l), "the bed: the same rows")
        for (row in b.all(l)) {
            assertFalse(unknown in row.id, "${row.id}: the address in its id")
            for (w in wordsOf(row)) assertFalse("vault.example.com" in w, "${row.id}: the address in its words")
        }
        b.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, the not-drawn line left on this screen, or another drawn screen's ids changed. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds + (EntryScreen.OwnServer::class to rows)
        val prefixes = drawnEntryPrefixes
        var owns = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertEquals(keyWithVault(b.screens.form, place, s, l), l.screenKey, "$scene: its key")
            val shown = place.screen
            val got = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            when {
                shown != null && shown in built -> {
                    if (shown == EntryScreen.OwnServer::class) owns++
                    assertEquals(built[shown], got, "$scene: its ids")
                }
                shown != null && shown in prefixes -> {
                    val prefix = prefixes.getValue(shown)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith(prefix) }, "$scene: its own rows: $got")
                }
                drawsOpenVault(place, s) -> assertTrue(got.isNotEmpty() && got.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $got")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), got, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(owns > 0, "the bed: a scene shows this screen")
    }
}
