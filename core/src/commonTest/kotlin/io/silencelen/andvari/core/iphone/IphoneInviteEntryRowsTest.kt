package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitScanResult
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
private class InviteHanded(val screen: EntryScreen.InviteEntry, val payload: String, val source: PayloadSource) {
    var answer: InviteResult? = null
}

/** The engine's fake, keeping each payload this screen hands it, and each payload handed to the other two entries. */
private class InviteEntryRecorder(val inner: FaultyEngine) : AppApi by inner {
    val handed = ArrayList<InviteHanded>()
    val elsewhere = ArrayList<String>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun submitInvite(screen: EntryScreen.InviteEntry, payload: String, source: PayloadSource): InviteResult {
            val h = InviteHanded(screen, payload, source)
            handed += h
            return inner.entry.submitInvite(screen, payload, source).also { h.answer = it }
        }

        override suspend fun submitDeviceLink(screen: EntryScreen.LinkDeviceEntry, payload: String, source: PayloadSource): DeviceLinkScanResult {
            elsewhere += payload
            return inner.entry.submitDeviceLink(screen, payload, source)
        }

        override suspend fun submitKit(screen: EntryScreen.KitEntry, payload: String, source: PayloadSource): KitScanResult {
            elsewhere += payload
            return inner.entry.submitKit(screen, payload, source)
        }
    }
}

/** The iPhone's model and screens over [scene]. */
private class InviteEntryBed(scene: FakeScene = FakeScene.INVITE_ENTRY) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = InviteEntryRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }

    inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun entry(): EntryScreen.InviteEntry = assertIs(api.snapshot.entry, "the bed: the invitation's entry is on show")

    /** The account on the public instance whose kit and other device are handed in here; made once. */
    val account by lazy { faulty.fake.script.publicInstance.addAccount(FakeScenes.EMAIL, "invite-entry-password") }

    /** A new invitation to the public instance. */
    fun invitation(): String = faulty.fake.script.invitation(faulty.fake.script.publicInstance, "Ana")

    /** A new device link another device of [account] shows. */
    fun deviceLink(): String = faulty.fake.script.deviceLinkFrom(account, "MacBook")

    /** [text] typed into the field [id] of the list read now; the list is read again, as the view does at the change. */
    fun type(text: String, id: String = FIELD) {
        val input = row<IphoneRow.Input>(screens.rows, id)
        assertNotNull(input.tap, "the bed: the field hands its text").typed(text)
        screens.rows
    }

    companion object {
        const val FIELD = "inviteEntry.field"
        const val LINK_FIELD = "linkEntry.field"
    }
}

/**
 * "Scan an invite" drawn as rows: the title, the scan, the field, the main press and the way back in the phone's order;
 * the field's text sent once as pasted and a scan's text once as scanned, for the screen at the tap; nothing pressable
 * while the engine is busy; a kept press or scan acting on no other screen; a device link or a kit handed in here
 * refused with nothing begun.
 */
class IphoneInviteEntryRowsTest {
    private val title = "inviteEntry.title"
    private val scan = "inviteEntry.scan"
    private val scanGap = "inviteEntry.scanGap"
    private val field = InviteEntryBed.FIELD
    private val paste = "inviteEntry.paste"
    private val gap = "inviteEntry.gap"
    private val back = "inviteEntry.back"
    private val rows = listOf("inviteEntry.mark", title, scan, scanGap, field, paste, gap, back)

    private fun placeholderOf(text: IphoneText, label: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, label).placeholder

    private fun own(b: InviteEntryBed, l: IphoneRowList = b.screens.rows): List<String> = b.ids(l).filter { !it.startsWith("frame.") }

    /** The engine is held midway through an intent: the snapshot is busy, on the same screen. */
    private fun holdBusy(b: InviteEntryBed) {
        b.faulty.fake.script.holdNext()
        b.crashes.scope.launch { b.faulty.fake.openAppLink("andvari://held") }
        b.seen()
        assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The next snapshot seen and its screen drawn, as the view does. */
    private fun shown(b: InviteEntryBed) {
        b.seen()
        b.screens.rows
    }

    /** From this screen to the device link's screen, through the first screen and the sign-in's choice. */
    private fun toLinkEntry(b: InviteEntryBed) {
        b.screens.actions.back()
        shown(b)
        b.screens.actions.openSignIn(assertIs(b.api.snapshot.entry, "the bed: the first screen"))
        shown(b)
        b.screens.actions.openLinkDevice(assertIs(b.api.snapshot.entry, "the bed: the sign-in's choice"))
        shown(b)
        assertIs<EntryScreen.LinkDeviceEntry>(b.api.snapshot.entry, "the bed: the device link's screen is on show")
    }

    /** From the device link's screen back to this one, through the sign-in's choice and the first screen. */
    private fun backToInviteEntry(b: InviteEntryBed) {
        b.screens.actions.back()
        shown(b)
        b.screens.actions.back()
        shown(b)
        b.screens.actions.openInviteEntry(assertIs(b.api.snapshot.entry, "the bed: the first screen"))
        shown(b)
        b.entry()
    }

    /** Attack: a row missing, out of the phone's order, of another kind or look, drawn twice, or worded other than by the engine. */
    @Test
    fun theRowsAreThePhonesInItsOrder() {
        val b = InviteEntryBed()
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
        assertEquals(IphoneText.of(CopyKey.FIRST_SCAN_INVITE).shown(), t.text.shown(), "the title's key")
        assertFalse(t.small, "the title: the large look")
        val s = b.row<IphoneRow.Scan>(l, scan)
        assertEquals(IphonePlaceholder.SCAN_OPEN, placeholderOf(s.label, "the scan"), "the scan's label")
        assertTrue(s.enabled, "the scan: enabled")
        b.row<IphoneRow.Gap>(l, scanGap)
        val f = b.row<IphoneRow.Input>(l, field)
        assertEquals(IphonePlaceholder.LINK_FIELD, placeholderOf(f.label, "the field"), "the field's label")
        assertEquals(IphoneInputKind.ADDRESS, f.kind, "the field: the address's kind")
        assertTrue(f.mono, "the field: monospaced")
        assertFalse(f.eye, "the field: no eye")
        assertFalse(f.strength, "the field: no strength")
        assertTrue(f.echo, "the field: shown as typed")
        val p = b.row<IphoneRow.Press>(l, paste)
        assertEquals(IphoneText.of(CopyKey.FIRST_PASTE_LINK).shown(), p.label.shown(), "the press's key")
        assertEquals(IphonePressStyle.MAIN, p.style, "the press: the main button")
        assertFalse(p.enabled, "the press: not enabled while the field is empty")
        assertFalse(p.busy, "the press: not drawn busy")
        assertEquals(listOf(field), p.sends, "the press: sends the field")
        b.row<IphoneRow.Gap>(l, gap)
        val k = b.row<IphoneRow.Back>(l, back)
        assertEquals(IphonePlaceholder.BACK, placeholderOf(k.label, "the back"), "the back's label")
        assertTrue(k.enabled, "the back: enabled")

        b.type(b.invitation())
        assertTrue(b.row<IphoneRow.Press>(b.screens.rows, paste).enabled, "the press: enabled once the field holds a link")
        b.crashes.none()
    }

    /** Attack: the text trimmed or changed, sent as scanned, twice for a doubled tap, or with the screen the list was read with. */
    @Test
    fun thePressSendsTheFieldOnceAsPastedForTheScreenAtTheTap() {
        val b = InviteEntryBed()
        val s = b.entry()
        val link = " " + b.invitation() + " "
        b.type(link)
        val press = b.row<IphoneRow.Press>(b.screens.rows, paste)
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

        val n = InviteEntryBed()
        val old = n.entry()
        val typed = n.invitation()
        n.type(typed)
        val held = n.row<IphoneRow.Press>(n.screens.rows, paste)
        n.api.entry.back()
        n.api.entry.openInviteEntry(assertIs(n.api.snapshot.entry))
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
            val b = InviteEntryBed()
            b.type(typed)
            val p = b.row<IphoneRow.Press>(b.screens.rows, paste)
            assertFalse(p.enabled, "'$typed': the press not enabled")
            p.tap.press(mapOf(field to typed))
            assertTrue(b.api.handed.isEmpty(), "'$typed': the engine is asked nothing")
            assertFalse(b.api.snapshot.busy, "'$typed': the engine is not busy")
            b.entry()
            b.crashes.none()
        }
    }

    /** Attack: a scan's text sent as pasted, twice, or the field's text sent in its place. */
    @Test
    fun aScanReadSendsItsTextOnceAsScanned() {
        val b = InviteEntryBed()
        val s = b.entry()
        val inField = b.invitation()
        val code = b.invitation()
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
        assertEquals(code, h.payload, "the scan's text, never the field's")
        assertEquals(PayloadSource.SCANNED, h.source, "as scanned")
        assertTrue(b.api.handed.none { it.source == PayloadSource.PASTED }, "nothing as pasted")
        b.crashes.none()
    }

    /** Attack: two reads of the same scan row, made one after the other before any new snapshot is seen, each handing the engine a text. */
    @Test
    fun twoReadsBeforeAnySnapshotIsSeenHandOneText() {
        for (held in listOf(true, false)) {
            val b = InviteEntryBed()
            val s = b.entry()
            val code = b.invitation()
            val read = b.row<IphoneRow.Scan>(b.screens.rows, scan).read
            if (held) b.faulty.fake.script.holdNext()
            read.read(code)
            read.read(code)
            if (held) b.faulty.fake.script.releaseHold()
            b.seen()
            assertEquals(1, b.api.handed.size, "held: $held; asked once")
            val h = b.api.handed.single()
            assertTrue(h.screen === s, "held: $held; with the screen on show")
            assertEquals(code, h.payload, "held: $held; the text read")
            assertEquals(PayloadSource.SCANNED, h.source, "held: $held; as scanned")
            b.crashes.none()
        }
    }

    /** Attack: the press or the scan drawn usable while the engine is busy, the press not drawn busy, or a tap or read made then asking the engine. */
    @Test
    fun whileBusyNothingIsUsableAndNothingIsAsked() {
        for (keptFirst in listOf(true, false)) {
            val b = InviteEntryBed()
            val link = b.invitation()
            b.type(link)
            val keptPress = b.row<IphoneRow.Press>(b.screens.rows, paste)
            val keptScan = b.row<IphoneRow.Scan>(b.screens.rows, scan)
            holdBusy(b)
            val l = b.screens.rows
            val p = b.row<IphoneRow.Press>(l, paste)
            assertFalse(p.enabled, "the press: not enabled while busy")
            assertTrue(p.busy, "the press: drawn busy")
            val s = b.row<IphoneRow.Scan>(l, scan)
            assertFalse(s.enabled, "the scan: not enabled while busy")
            assertFalse(b.row<IphoneRow.Back>(l, back).enabled, "the back: not enabled while busy")
            (if (keptFirst) keptPress else p).tap.press(mapOf(field to link))
            (if (keptFirst) keptScan else s).read.read(link)
            assertTrue(b.api.handed.isEmpty(), "kept from before the busy: $keptFirst; nothing asked")
            b.entry()
            b.crashes.none()
        }
    }

    /** Attack: a device link or a recovery kit taken here as something to act on, forwarded to another entry, or a journey begun for it. */
    @Test
    fun aDeviceLinkOrAKitIsRefusedAndBeginsNothing() {
        for (kind in listOf("device link", "kit")) {
            for (source in PayloadSource.entries) {
                val b = InviteEntryBed()
                val payload = if (kind == "device link") b.deviceLink() else b.faulty.fake.script.kitOf(b.account)
                val named = if (kind == "device link") InviteResult.DEVICE_LINK_NOT_HERE else InviteResult.KIT_NOT_AN_INVITE
                if (source == PayloadSource.PASTED) {
                    b.type(payload)
                    b.row<IphoneRow.Press>(b.screens.rows, paste).tap.press(mapOf(field to payload))
                } else {
                    b.row<IphoneRow.Scan>(b.screens.rows, scan).read.read(payload)
                }
                b.seen()
                assertEquals(1, b.api.handed.size, "$kind, $source: handed once")
                assertEquals(source, b.api.handed.single().source, "$kind, $source: its source")
                assertEquals(named, b.api.handed.single().answer, "$kind, $source: the engine's answer for it")
                assertTrue(b.api.elsewhere.isEmpty(), "$kind, $source: handed to no other entry")
                val on = b.entry()
                assertNull(on.journey, "$kind, $source: no journey begun")
                assertEquals(rows, own(b), "$kind, $source: this screen's rows")
                b.crashes.none()
            }
        }
    }

    /** Attack: a kept press or scan acting on another screen, the typed text shown in another field, or kept for the screen's return. */
    @Test
    fun aKeptSendActsOnNoOtherScreenAndTheFieldIsEmptyOnReturn() {
        val b = InviteEntryBed()
        val link = b.invitation()
        b.type(link)
        val keptPress = b.row<IphoneRow.Press>(b.screens.rows, paste)
        val keptScan = b.row<IphoneRow.Scan>(b.screens.rows, scan)
        b.screens.actions.back()
        b.seen()
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen is on show")
        assertTrue(b.ids().any { it.startsWith("firstRun.") }, "the bed: the first screen is drawn")
        keptPress.tap.press(mapOf(field to link))
        keptScan.read.read(link)
        assertTrue(b.api.handed.isEmpty() && b.api.elsewhere.isEmpty(), "on the first screen: nothing asked")

        b.screens.actions.openInviteEntry(assertIs(b.api.snapshot.entry))
        b.seen()
        b.entry()
        val again = b.screens.rows
        assertEquals(rows, own(b, again), "the bed: this screen is drawn again")
        assertEquals("", b.screens.form.echoed(field), "the field is empty on return")
        assertFalse(b.row<IphoneRow.Press>(again, paste).enabled, "the press: not enabled on return")
        keptPress.tap.press(mapOf(field to link))
        keptScan.read.read(link)
        assertTrue(b.api.handed.isEmpty(), "a send or scan kept from before the screen was left: nothing asked")

        b.type(link)
        val keptHere = b.row<IphoneRow.Press>(b.screens.rows, paste)
        val keptRead = b.row<IphoneRow.Scan>(b.screens.rows, scan)
        toLinkEntry(b)
        val there = b.screens.rows
        assertTrue(InviteEntryBed.LINK_FIELD in b.ids(there), "the bed: the device link's screen is drawn")
        assertEquals("", b.screens.form.echoed(InviteEntryBed.LINK_FIELD), "the text typed here is not in the device link's field")
        assertFalse(link in b.screens.form.keptTexts.values, "the text typed here kept on the device link's screen")
        keptHere.tap.press(mapOf(field to link))
        keptRead.read.read(link)
        assertTrue(b.api.handed.isEmpty() && b.api.elsewhere.isEmpty(), "on the device link's screen: nothing asked")

        val typedThere = b.deviceLink()
        b.type(typedThere, InviteEntryBed.LINK_FIELD)
        backToInviteEntry(b)
        assertEquals("", b.screens.form.echoed(field), "the text typed on the device link's screen is not in this field")
        assertFalse(typedThere in b.screens.form.keptTexts.values, "the device link's text kept on this screen")
        assertTrue(b.api.handed.isEmpty() && b.api.elsewhere.isEmpty(), "nothing asked on the way")
        b.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, the not-drawn line left on this screen, or another drawn screen's ids changed. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds + (EntryScreen.InviteEntry::class to rows)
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
                    if (shown == EntryScreen.InviteEntry::class) entries++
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
