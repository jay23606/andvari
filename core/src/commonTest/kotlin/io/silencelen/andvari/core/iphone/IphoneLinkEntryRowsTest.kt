package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One payload handed to the engine on this screen: the screen, the text, its source and the engine's answer. */
private class LinkHanded(val screen: EntryScreen.LinkDeviceEntry, val payload: String, val source: PayloadSource) {
    var answer: DeviceLinkScanResult? = null
}

/** The engine's fake, keeping each payload this screen hands it. */
private class LinkEntryRecorder(val inner: FaultyEngine) : AppApi by inner {
    val handed = ArrayList<LinkHanded>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun submitDeviceLink(screen: EntryScreen.LinkDeviceEntry, payload: String, source: PayloadSource): DeviceLinkScanResult {
            val h = LinkHanded(screen, payload, source)
            handed += h
            return inner.entry.submitDeviceLink(screen, payload, source).also { h.answer = it }
        }
    }
}

/** The iPhone's model and screens over [scene]. */
private class LinkEntryBed(scene: FakeScene = FakeScene.LINK_DEVICE_ENTRY) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = LinkEntryRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }

    inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun entry(): EntryScreen.LinkDeviceEntry = assertIs(api.snapshot.entry, "the bed: the link's entry is on show")

    /** The account on the public instance whose kit and other device are handed in here; made once. */
    val account by lazy { faulty.fake.script.publicInstance.addAccount(FakeScenes.EMAIL, "link-entry-password") }

    /** A new device link another device of [account] shows. */
    fun deviceLink(): String = faulty.fake.script.deviceLinkFrom(account, "MacBook")

    /** [text] typed into the field of the list read now; the list is read again, as the view does at the change. */
    fun type(text: String) {
        val input = row<IphoneRow.Input>(screens.rows, FIELD)
        assertNotNull(input.tap, "the bed: the field hands its text").typed(text)
        screens.rows
    }

    companion object {
        const val FIELD = "linkEntry.field"
    }
}

/**
 * "Link from your other device" drawn as rows: the title, the scan, the field, the main press and the way back in the
 * phone's order; the field's text sent once as pasted and a scan's code once as scanned, for the screen at the tap;
 * nothing pressable while the engine is busy; a kept press or scan acting on no other screen; an invitation or a kit
 * handed in here refused with nothing begun.
 */
class IphoneLinkEntryRowsTest {
    private val title = "linkEntry.title"
    private val scan = "linkEntry.scan"
    private val field = LinkEntryBed.FIELD
    private val cont = "linkEntry.continue"
    private val gap = "linkEntry.gap"
    private val back = "linkEntry.back"
    private val rows = listOf("linkEntry.mark", title, scan, field, cont, gap, back)

    private fun placeholderOf(text: IphoneText, label: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, label).placeholder

    private fun own(b: LinkEntryBed, l: IphoneRowList = b.screens.rows): List<String> = b.ids(l).filter { !it.startsWith("frame.") }

    /** The engine is held midway through an intent: the snapshot is busy, on the same screen. */
    private fun holdBusy(b: LinkEntryBed) {
        b.faulty.fake.script.holdNext()
        b.crashes.scope.launch { b.faulty.fake.openAppLink("andvari://held") }
        b.seen()
        assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The words a row shows, of every kind this screen, the sign-in's choice and their frame draw. */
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
        else -> emptyList()
    }

    /** Attack: a row missing, out of the phone's order, of another kind or look, or drawn twice. */
    @Test
    fun theRowsAreThePhonesInItsOrder() {
        val b = LinkEntryBed()
        b.entry()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.m.placeOf(b.api.snapshot)), l.screenKey, "the screen's key: of its phase and class")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.backRefused, "the screen can be left")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        assertEquals(rows, own(b, l), "the phone's rows in its order")
        assertEquals(b.ids(l).size, b.ids(l).toSet().size, "no id twice: ${b.ids(l)}")

        val t = b.row<IphoneRow.Title>(l, title)
        assertEquals(IphoneText.of(CopyKey.SIGN_IN_LINK_DEVICE).shown(), t.text.shown(), "the title's key")
        assertFalse(t.small, "the title: the large look")
        val s = b.row<IphoneRow.Scan>(l, scan)
        assertEquals(IphonePlaceholder.SCAN_OPEN, placeholderOf(s.label, "the scan"), "the scan's label")
        assertTrue(s.enabled, "the scan: enabled")
        val f = b.row<IphoneRow.Input>(l, field)
        assertEquals(IphonePlaceholder.LINK_FIELD, placeholderOf(f.label, "the field"), "the field's label")
        assertEquals(IphoneInputKind.ADDRESS, f.kind, "the field: the server address's kind")
        assertTrue(f.mono, "the field: monospaced")
        assertFalse(f.eye, "the field: no eye")
        assertFalse(f.strength, "the field: no strength")
        assertTrue(f.echo, "the field: shown as typed")
        val c = b.row<IphoneRow.Press>(l, cont)
        assertEquals(IphonePlaceholder.CONTINUE, placeholderOf(c.label, "continue"), "continue's label")
        assertEquals(IphonePressStyle.MAIN, c.style, "continue: the main button")
        assertFalse(c.enabled, "continue: not enabled while the field is empty")
        assertFalse(c.busy, "continue: not drawn busy")
        assertEquals(listOf(field), c.sends, "continue: sends the field")
        b.row<IphoneRow.Gap>(l, gap)
        val k = b.row<IphoneRow.Back>(l, back)
        assertEquals(IphonePlaceholder.BACK, placeholderOf(k.label, "the back"), "the back's label")
        assertTrue(k.enabled, "the back: enabled")

        b.type(b.deviceLink())
        assertTrue(b.row<IphoneRow.Press>(b.screens.rows, cont).enabled, "continue: enabled once the field holds a link")
        b.crashes.none()
    }

    /** Attack: the text trimmed or changed, sent as scanned, twice for a doubled tap, or with the screen the list was read with. */
    @Test
    fun continueSendsTheFieldOnceAsPastedForTheScreenAtTheTap() {
        val b = LinkEntryBed()
        val s = b.entry()
        val link = " " + b.deviceLink() + " "
        b.type(link)
        val press = b.row<IphoneRow.Press>(b.screens.rows, cont)
        b.faulty.fake.script.holdNext()
        press.tap.press(mapOf(field to link))
        press.tap.press(mapOf(field to link))
        b.faulty.fake.script.releaseHold()
        assertEquals(1, b.api.handed.size, "asked once")
        val h = b.api.handed.single()
        assertTrue(h.screen === s, "with the screen on show")
        assertEquals(link, h.payload, "the field's text as it stands")
        assertEquals(PayloadSource.PASTED, h.source, "as pasted")
        b.crashes.none()

        val n = LinkEntryBed()
        val old = n.entry()
        val typed = n.deviceLink()
        n.type(typed)
        val held = n.row<IphoneRow.Press>(n.screens.rows, cont)
        n.api.entry.back()
        n.api.entry.openLinkDevice(assertIs(n.api.snapshot.entry))
        n.seen()
        val newer = n.entry()
        assertNotSame(old, newer, "the bed: a newer screen object")
        held.tap.press(mapOf(field to typed))
        assertEquals(1, n.api.handed.size, "asked once")
        assertTrue(n.api.handed.single().screen === newer, "with the screen of the snapshot at the tap")
        assertEquals(PayloadSource.PASTED, n.api.handed.single().source, "as pasted")
        n.crashes.none()
    }

    /** Attack: a blank field drawn pressable, or a press made then handed to the engine. */
    @Test
    fun aBlankFieldIsNotPressableAndAsksNothing() {
        for (typed in listOf("", "   ", " \t\n ")) {
            val b = LinkEntryBed()
            b.type(typed)
            val c = b.row<IphoneRow.Press>(b.screens.rows, cont)
            assertFalse(c.enabled, "'$typed': continue not enabled")
            c.tap.press(mapOf(field to typed))
            assertTrue(b.api.handed.isEmpty(), "'$typed': the engine is asked nothing")
            assertFalse(b.api.snapshot.busy, "'$typed': the engine is not busy")
            b.entry()
            b.crashes.none()
        }
    }

    /** Attack: a scan's code sent as pasted, twice, or the field's text sent in its place. */
    @Test
    fun aScanReadSendsItsCodeOnceAsScanned() {
        val b = LinkEntryBed()
        val s = b.entry()
        val inField = b.deviceLink()
        val code = b.deviceLink()
        b.type(inField)
        val read = b.row<IphoneRow.Scan>(b.screens.rows, scan).read
        b.faulty.fake.script.holdNext()
        read.read(code)
        b.seen()
        read.read(code)
        b.faulty.fake.script.releaseHold()
        assertEquals(1, b.api.handed.size, "asked once")
        val h = b.api.handed.single()
        assertTrue(h.screen === s, "with the screen on show")
        assertEquals(code, h.payload, "the scan's code, never the field's text")
        assertEquals(PayloadSource.SCANNED, h.source, "as scanned")
        assertTrue(b.api.handed.none { it.source == PayloadSource.PASTED }, "nothing as pasted")
        b.crashes.none()
    }

    /** Attack: two reads of the same scan row, made one after the other before any new snapshot is seen, each handing the engine a link. */
    @Test
    fun twoReadsBeforeAnySnapshotIsSeenHandOneLink() {
        for (held in listOf(true, false)) {
            val b = LinkEntryBed()
            val s = b.entry()
            val code = b.deviceLink()
            val read = b.row<IphoneRow.Scan>(b.screens.rows, scan).read
            if (held) b.faulty.fake.script.holdNext()
            read.read(code)
            read.read(code)
            if (held) b.faulty.fake.script.releaseHold()
            b.seen()
            assertEquals(1, b.api.handed.size, "held: $held; asked once")
            val h = b.api.handed.single()
            assertTrue(h.screen === s, "held: $held; with the screen on show")
            assertEquals(code, h.payload, "held: $held; the code read")
            assertEquals(PayloadSource.SCANNED, h.source, "held: $held; as scanned")
            b.crashes.none()
        }
    }

    /** Attack: the press or the scan drawn usable while the engine is busy, or a tap or read made then asking the engine. */
    @Test
    fun whileBusyNothingIsUsableAndNothingIsAsked() {
        for (keptFirst in listOf(true, false)) {
            val b = LinkEntryBed()
            val link = b.deviceLink()
            b.type(link)
            val keptPress = b.row<IphoneRow.Press>(b.screens.rows, cont)
            val keptScan = b.row<IphoneRow.Scan>(b.screens.rows, scan)
            holdBusy(b)
            val l = b.screens.rows
            val c = b.row<IphoneRow.Press>(l, cont)
            assertFalse(c.enabled, "continue: not enabled while busy")
            assertTrue(c.busy, "continue: drawn busy")
            val s = b.row<IphoneRow.Scan>(l, scan)
            assertFalse(s.enabled, "the scan: not enabled while busy")
            assertFalse(b.row<IphoneRow.Back>(l, back).enabled, "the back: not enabled while busy")
            (if (keptFirst) keptPress else c).tap.press(mapOf(field to link))
            (if (keptFirst) keptScan else s).read.read(link)
            assertTrue(b.api.handed.isEmpty(), "kept from before the busy: $keptFirst; nothing asked")
            b.entry()
            b.crashes.none()
        }
    }

    /** Attack: an invitation or a recovery kit taken here as something to act on, or a journey begun for it. */
    @Test
    fun anInvitationOrAKitIsRefusedAndBeginsNothing() {
        for (kind in listOf("invitation", "kit")) {
            for (source in PayloadSource.entries) {
                val b = LinkEntryBed()
                val script = b.faulty.fake.script
                val payload = if (kind == "invitation") {
                    script.invitation(script.publicInstance, "Ana")
                } else {
                    script.kitOf(b.account)
                }
                if (source == PayloadSource.PASTED) {
                    b.type(payload)
                    b.row<IphoneRow.Press>(b.screens.rows, cont).tap.press(mapOf(field to payload))
                } else {
                    b.row<IphoneRow.Scan>(b.screens.rows, scan).read.read(payload)
                }
                b.seen()
                assertEquals(1, b.api.handed.size, "$kind, $source: handed once")
                assertEquals(source, b.api.handed.single().source, "$kind, $source: its source")
                assertEquals(DeviceLinkScanResult.NOT_A_DEVICE_LINK, b.api.handed.single().answer, "$kind, $source: no device link")
                val on = b.entry()
                assertNull(on.journey, "$kind, $source: no journey begun")
                assertEquals(rows, own(b), "$kind, $source: this screen's rows")
                b.crashes.none()
            }
        }
    }

    /** Attack: a kept press or scan acting on another screen, the typed text shown there, or kept for the screen's return. */
    @Test
    fun aKeptSendActsOnNoOtherScreenAndTheFieldIsEmptyOnReturn() {
        val b = LinkEntryBed()
        val link = b.deviceLink()
        b.type(link)
        val keptPress = b.row<IphoneRow.Press>(b.screens.rows, cont)
        val keptScan = b.row<IphoneRow.Scan>(b.screens.rows, scan)
        b.screens.actions.back()
        b.seen()
        assertIs<EntryScreen.SignInChoice>(b.api.snapshot.entry, "the bed: the sign-in's choice is on show")
        val there = b.screens.rows
        assertTrue("signInChoice.link" in b.ids(there), "the bed: the sign-in's choice is drawn")
        keptPress.tap.press(mapOf(field to link))
        keptScan.read.read(link)
        assertTrue(b.api.handed.isEmpty(), "this screen's send and scan on another screen: nothing asked")
        for (row in b.all(there)) {
            assertFalse(link in row.id, "${row.id}: the link in its id")
            for (w in wordsOf(row)) assertFalse(link in w, "${row.id}: the link in its words")
        }
        assertFalse(link in b.screens.form.keptTexts.values, "the link kept on another screen")

        b.screens.actions.openLinkDevice(assertIs(b.api.snapshot.entry))
        b.seen()
        b.entry()
        val again = b.screens.rows
        assertEquals(rows, own(b, again), "the bed: this screen is drawn again")
        assertEquals("", b.screens.form.echoed(field), "the field is empty on return")
        assertFalse(b.row<IphoneRow.Press>(again, cont).enabled, "continue: not enabled on return")
        keptPress.tap.press(mapOf(field to link))
        keptScan.read.read(link)
        assertTrue(b.api.handed.isEmpty(), "a send or scan kept from before the screen was left: nothing asked")
        b.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, the not-drawn line left on this screen, or another drawn screen's ids changed. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds + (EntryScreen.LinkDeviceEntry::class to rows)
        val prefixes = drawnEntryPrefixes
        var entries = 0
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
                    if (shown == EntryScreen.LinkDeviceEntry::class) entries++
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
        assertTrue(entries > 0, "the bed: a scene shows this screen")
    }
}
