package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/** One payload handed to the engine on this screen: the screen, the text and its source. */
private class KitHanded(val screen: EntryScreen.KitEntry, val payload: String, val source: PayloadSource)

/** One kit typed by hand and handed to the engine on this screen: the screen and the three texts. */
private class TypedKitHanded(val screen: EntryScreen.KitEntry, val email: String, val server: String, val groups: String)

/** The engine's fake, keeping each payload and each typed kit this screen hands it; it may answer in the fake's place or throw. */
private class KitEntryRecorder(val inner: FaultyEngine) : AppApi by inner {
    val handed = ArrayList<KitHanded>()
    val typedHanded = ArrayList<TypedKitHanded>()
    var reply: KitScanResult? = null
    var fault = false

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun submitKit(screen: EntryScreen.KitEntry, payload: String, source: PayloadSource): KitScanResult {
            handed += KitHanded(screen, payload, source)
            if (fault) throw IllegalStateException("the engine call failed")
            return reply ?: inner.entry.submitKit(screen, payload, source)
        }

        override suspend fun submitTypedKit(screen: EntryScreen.KitEntry, email: String, serverAddress: String, groups: String): KitScanResult {
            typedHanded += TypedKitHanded(screen, email, serverAddress, groups)
            if (fault) throw IllegalStateException("the engine call failed")
            return reply ?: inner.entry.submitTypedKit(screen, email, serverAddress, groups)
        }
    }
}

/** The iPhone's model and screens over the screen that takes a recovery kit. */
private class KitEntryBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.KIT_ENTRY))
    val api = KitEntryRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }

    inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun entry(): EntryScreen.KitEntry = assertIs(api.snapshot.entry, "the bed: the kit's entry is on show")

    /** The account on the public instance whose kit is handed in here; made once. */
    val account by lazy { faulty.fake.script.publicInstance.addAccount(FakeScenes.EMAIL, FakeScenes.PASSWORD) }

    /** The text of [account]'s recovery kit. */
    fun kit(): String = faulty.fake.script.kitOf(account)

    /** [text] typed into the field, handed to the form as the view hands every change; the list is read again, as the view does at the change. */
    fun type(text: String) {
        row<IphoneRow.Input>(screens.rows, FIELD)
        screens.typed(FIELD, text)
        screens.rows
    }

    fun press(text: String) = row<IphoneRow.Press>(screens.rows, CONTINUE).tap.press(mapOf(FIELD to text))

    /** [text] typed into the input [id], handed to the form as the view hands every change; the list is read again. */
    fun fill(id: String, text: String) {
        row<IphoneRow.Input>(screens.rows, id)
        screens.typed(id, text)
        screens.rows
    }

    /** The email and the server's address typed into their fields. */
    fun fillTyped() {
        fill(EMAIL, TYPED_EMAIL)
        fill(SERVER, TYPED_SERVER)
    }

    /** The four texts as the view hands them at a tap: the pasted text, the email, the address and [groups]. */
    fun texts(groups: String, pasted: String = "") = mapOf(FIELD to pasted, EMAIL to TYPED_EMAIL, SERVER to TYPED_SERVER, GROUPS to groups)

    /** The engine is held midway through an intent: the snapshot is busy, on the same screen. */
    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    companion object {
        const val FIELD = "kitEntry.text"
        const val CONTINUE = "kitEntry.continue"
        const val TYPED_GAP = "kitEntry.typedGap"
        const val EMAIL = "kitEntry.email"
        const val SERVER = "kitEntry.server"
        const val GROUPS = "kitEntry.groups"
        const val TYPED_CONTINUE = "kitEntry.typedContinue"
        const val TYPED_EMAIL = "  kit.person@example.test "
        const val TYPED_SERVER = " https://kit.example.test  "
    }
}

/**
 * "Scan your recovery kit" drawn as rows, its upper half: the title, the scan, the kit's text field (a secret), the
 * main press and the way back in the phone's order; the text sent once as pasted and exactly as typed, a scan's code
 * once as scanned, for the screen at the tap; the text let go at every answer and kept nowhere; nothing pressable while
 * the engine is busy; a kept press or scan acting on no other screen.
 */
class IphoneKitEntryRowsTest {
    private val title = "kitEntry.title"
    private val scan = "kitEntry.scan"
    private val field = KitEntryBed.FIELD
    private val cont = KitEntryBed.CONTINUE
    private val gap = "kitEntry.gap"
    private val back = "kitEntry.back"
    private val typedGap = KitEntryBed.TYPED_GAP
    private val email = KitEntryBed.EMAIL
    private val server = KitEntryBed.SERVER
    private val groups = KitEntryBed.GROUPS
    private val typedCont = KitEntryBed.TYPED_CONTINUE
    private val rows = listOf("kitEntry.mark", title, scan, field, cont, typedGap, email, server, groups, typedCont, gap, back)

    private fun placeholderOf(text: IphoneText, label: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, label).placeholder

    private fun own(b: KitEntryBed, l: IphoneRowList = b.screens.rows): List<String> = b.ids(l).filter { !it.startsWith("frame.") }

    /** Every text a row carries, its id too, as shown. */
    private fun words(r: IphoneRow): List<String> = listOf(r.id) + when (r) {
        is IphoneRow.Title -> listOf(r.text.shown())
        is IphoneRow.Line -> listOf(r.text.shown())
        is IphoneRow.Notice -> listOf(r.text.shown())
        is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
        is IphoneRow.Back -> listOf(r.label.shown())
        is IphoneRow.Input -> listOf(r.label.shown())
        is IphoneRow.Scan -> listOf(r.label.shown())
        is IphoneRow.Picture -> listOfNotNull(r.label?.shown())
        is IphoneRow.Ask -> listOf(r.question.shown())
        is IphoneRow.Waiting -> listOf(r.text.shown())
        is IphoneRow.Code -> listOf(r.label.shown()) + r.groups
        else -> emptyList()
    }

    /** The kit's text [kitText] stands in no row of the list read now, is not echoed and is kept nowhere by the form. */
    private fun keptNowhere(b: KitEntryBed, kitText: String, what: String) {
        val texts = b.all().flatMap { words(it) }
        assertTrue(texts.none { it.contains(kitText) }, "$what: in no row")
        assertEquals("", b.screens.form.echoed(field), "$what: not echoed")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(kitText) }, "$what: kept nowhere")
    }

    /** Attack: a row missing, out of the phone's order, of another kind or look, drawn twice, or the field shown as typed. */
    @Test
    fun theRowsAreThePhonesInItsOrder() {
        val b = KitEntryBed()
        b.entry()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.backRefused, "the screen can be left")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        assertEquals(rows, own(b, l), "the phone's rows in its order")
        assertEquals(b.ids(l).size, b.ids(l).toSet().size, "no id twice: ${b.ids(l)}")

        val t = b.row<IphoneRow.Title>(l, title)
        assertEquals(IphoneText.of(CopyKey.SIGN_IN_SCAN_KIT).shown(), t.text.shown(), "the title's key")
        assertFalse(t.small, "the title: the large look")
        val s = b.row<IphoneRow.Scan>(l, scan)
        assertEquals(IphonePlaceholder.SCAN_OPEN, placeholderOf(s.label, "the scan"), "the scan's label")
        assertTrue(s.enabled, "the scan: enabled")
        val f = b.row<IphoneRow.Input>(l, field)
        assertEquals(IphonePlaceholder.KIT_TEXT_FIELD, placeholderOf(f.label, "the field"), "the field's label")
        assertEquals(IphoneInputKind.NO_LEARN, f.kind, "the field: a secret's kind")
        assertTrue(f.mono, "the field: monospaced")
        assertTrue(f.eye, "the field: the eye")
        assertFalse(f.strength, "the field: no strength")
        assertFalse(f.echo, "the field: never echoed")
        val c = b.row<IphoneRow.Press>(l, cont)
        assertEquals(IphonePlaceholder.CONTINUE, placeholderOf(c.label, "continue"), "continue's label")
        assertEquals(IphonePressStyle.MAIN, c.style, "continue: the main button")
        assertTrue(c.enabled, "continue: enabled")
        assertFalse(c.busy, "continue: not drawn busy")
        assertEquals(listOf(field), c.sends, "continue: sends the field")
        b.row<IphoneRow.Gap>(l, gap)
        val k = b.row<IphoneRow.Back>(l, back)
        assertEquals(IphonePlaceholder.BACK, placeholderOf(k.label, "the back"), "the back's label")
        assertTrue(k.enabled, "the back: enabled")

        val kitText = b.kit()
        b.type(kitText)
        assertEquals("", b.screens.form.echoed(field), "the typed text is not echoed")
        b.crashes.none()
    }

    /** Attack: the text trimmed or changed, sent as scanned, twice for a doubled tap, or with the screen the list was read with. */
    @Test
    fun continueSendsTheTextOnceAsTypedAsPastedForTheScreenAtTheTap() {
        val b = KitEntryBed()
        val s = b.entry()
        val kitText = " " + b.kit() + " "
        b.type(kitText)
        val press = b.row<IphoneRow.Press>(b.screens.rows, cont)
        b.faulty.fake.script.holdNext()
        press.tap.press(mapOf(field to kitText))
        press.tap.press(mapOf(field to kitText))
        b.faulty.fake.script.releaseHold()
        assertEquals(1, b.api.handed.size, "asked once")
        val h = b.api.handed.single()
        assertTrue(h.screen === s, "with the screen on show")
        assertEquals(kitText, h.payload, "the text exactly as typed")
        assertEquals(PayloadSource.PASTED, h.source, "as pasted")
        b.crashes.none()

        val n = KitEntryBed()
        val old = n.entry()
        val typed = n.kit()
        val held = n.row<IphoneRow.Press>(n.screens.rows, cont)
        n.api.entry.back()
        n.api.entry.openKitEntry(assertIs(n.api.snapshot.entry))
        n.seen()
        val newer = n.entry()
        assertNotSame(old, newer, "the bed: a newer screen object")
        held.tap.press(mapOf(field to typed))
        assertEquals(1, n.api.handed.size, "asked once")
        assertTrue(n.api.handed.single().screen === newer, "with the screen of the snapshot at the tap")
        assertEquals(typed, n.api.handed.single().payload, "the text as typed")
        assertEquals(PayloadSource.PASTED, n.api.handed.single().source, "as pasted")
        n.crashes.none()
    }

    /** Attack: a blank text handed to the engine. */
    @Test
    fun aBlankTextAsksNothing() {
        for (typed in listOf("", "   ", " \t\n ")) {
            val b = KitEntryBed()
            b.press(typed)
            assertTrue(b.api.handed.isEmpty(), "'$typed': the engine is asked nothing")
            assertFalse(b.api.snapshot.busy, "'$typed': the engine is not busy")
            assertTrue(b.row<IphoneRow.Press>(b.screens.rows, cont).enabled, "'$typed': continue free again")
            b.entry()
            b.crashes.none()
        }
    }

    /** Attack: the kit's text left in the field or the form, or standing in a row, after any answer or a call that failed. */
    @Test
    fun everyAnswerLetsTheTextGo() {
        val cases = KitScanResult.entries.map { it.name to { r: KitEntryRecorder -> r.reply = it } } +
            listOf("fault" to { r: KitEntryRecorder -> r.fault = true })
        for ((what, arrange) in cases) {
            val b = KitEntryBed()
            arrange(b.api)
            val kitText = b.kit()
            val reset = b.screens.form.resetOf(field)
            b.type(kitText)
            keptNowhere(b, kitText, "$what, before the send")
            b.press(kitText)
            b.seen()
            assertEquals(1, b.api.handed.size, "$what: the bed: asked once")
            assertEquals(reset + 1, b.screens.form.resetOf(field), "$what: the text is let go")
            assertEquals(reset + 1, b.row<IphoneRow.Input>(b.screens.rows, field).reset, "$what: the field is drawn empty")
            keptNowhere(b, kitText, what)
            if (!b.api.fault) b.crashes.none()
        }

        val b = KitEntryBed()
        val kitText = b.kit()
        b.type(kitText)
        b.press(kitText)
        b.seen()
        assertEquals(1, b.api.handed.size, "a kit taken: the bed: asked once")
        assertIs<EntryScreen.KitRecover>(b.api.snapshot.entry, "the bed: a good kit leads on")
        keptNowhere(b, kitText, "the next screen")
        b.crashes.none()
    }

    /** Attack: a scan's code sent as pasted, twice, or the field's text sent in its place; the press sending a scanned code. */
    @Test
    fun aScanReadSendsItsCodeOnceAsScanned() {
        val b = KitEntryBed()
        val s = b.entry()
        val inField = "andvari-kit:typed"
        val code = " " + b.kit() + " "
        b.type(inField)
        val read = b.row<IphoneRow.Scan>(b.screens.rows, scan).read
        b.faulty.fake.script.holdNext()
        read.read(code)
        b.seen()
        read.read(code)
        b.faulty.fake.script.releaseHold()
        b.seen()
        assertEquals(1, b.api.handed.size, "asked once")
        val h = b.api.handed.single()
        assertTrue(h.screen === s, "with the screen on show")
        assertEquals(code, h.payload, "the scan's code as it is, never the field's text")
        assertEquals(PayloadSource.SCANNED, h.source, "as scanned")
        b.crashes.none()

        val n = KitEntryBed()
        n.api.reply = KitScanResult.NOT_A_KIT
        n.type(inField)
        n.row<IphoneRow.Scan>(n.screens.rows, scan).read.read(code)
        n.seen()
        n.press(inField)
        assertEquals(2, n.api.handed.size, "a scan, then the press: each asked once")
        assertEquals(PayloadSource.SCANNED, n.api.handed.first().source, "the scan: as scanned")
        val p = n.api.handed.last()
        assertEquals(inField, p.payload, "the press: the field's text, never the scanned code")
        assertEquals(PayloadSource.PASTED, p.source, "the press: as pasted")
        n.crashes.none()
    }

    /** Attack: the press, the scan or the back drawn usable while the engine is busy, or a tap or read made then asking the engine. */
    @Test
    fun whileBusyNothingIsUsableAndNothingIsAsked() {
        for (keptFirst in listOf(true, false)) {
            val b = KitEntryBed()
            val kitText = b.kit()
            val keptPress = b.row<IphoneRow.Press>(b.screens.rows, cont)
            val keptScan = b.row<IphoneRow.Scan>(b.screens.rows, scan)
            b.holdBusy()
            val l = b.screens.rows
            val c = b.row<IphoneRow.Press>(l, cont)
            assertFalse(c.enabled, "continue: not enabled while busy")
            assertTrue(c.busy, "continue: drawn busy")
            val s = b.row<IphoneRow.Scan>(l, scan)
            assertFalse(s.enabled, "the scan: not enabled while busy")
            assertFalse(b.row<IphoneRow.Back>(l, back).enabled, "the back: not enabled while busy")
            (if (keptFirst) keptPress else c).tap.press(mapOf(field to kitText))
            (if (keptFirst) keptScan else s).read.read(kitText)
            assertTrue(b.api.handed.isEmpty(), "kept from before the busy: $keptFirst; nothing asked")
            b.entry()
            b.crashes.none()
        }
    }

    /** Attack: a kept press or scan acting on the screen before or the screen after, or a typed text kept for the screen's return. */
    @Test
    fun aKeptSendActsOnNoOtherScreenAndNothingTypedStays() {
        val b = KitEntryBed()
        val kitText = b.kit()
        b.type(kitText)
        val keptPress = b.row<IphoneRow.Press>(b.screens.rows, cont)
        val keptScan = b.row<IphoneRow.Scan>(b.screens.rows, scan)
        b.screens.actions.back()
        b.seen()
        assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the bed: the screen before is on show")
        assertTrue(b.ids().any { it.startsWith("forgot.") }, "the bed: the screen before is drawn")
        keptPress.tap.press(mapOf(field to kitText))
        keptScan.read.read(kitText)
        assertTrue(b.api.handed.isEmpty(), "on the screen before: nothing asked")
        keptNowhere(b, kitText, "the screen before")

        b.screens.actions.openKitEntry(assertIs(b.api.snapshot.entry))
        b.seen()
        b.entry()
        assertEquals(rows, own(b), "the bed: this screen is drawn again")
        keptNowhere(b, kitText, "met again")
        keptPress.tap.press(mapOf(field to kitText))
        keptScan.read.read(kitText)
        assertTrue(b.api.handed.isEmpty(), "a send or scan kept from before the screen was left: nothing asked")
        b.crashes.none()

        val n = KitEntryBed()
        val typed = "andvari-kit:typed"
        n.type(typed)
        val press = n.row<IphoneRow.Press>(n.screens.rows, cont)
        val read = n.row<IphoneRow.Scan>(n.screens.rows, scan).read
        read.read(n.kit())
        n.seen()
        assertIs<EntryScreen.KitRecover>(n.api.snapshot.entry, "the bed: a good kit leads on")
        n.screens.rows
        press.tap.press(mapOf(field to typed))
        read.read(n.kit())
        assertEquals(1, n.api.handed.size, "on the screen after: nothing more asked")
        assertTrue(n.api.handed.none { it.payload == typed }, "the typed text never sent")
        keptNowhere(n, typed, "the screen after")
        n.crashes.none()
    }

    /** The groups typed here, with spaces among them and around them. */
    private val typedGroups = " 1111 2222  3333 "

    /** Attack: a typed row missing or out of the phone's order, the groups echoed or without the eye, the email or the address not echoed. */
    @Test
    fun theTypedRowsStandInThePhonesOrder() {
        val b = KitEntryBed()
        val l = b.screens.rows
        assertEquals(rows, own(b, l), "the phone's rows in its order")
        assertEquals(b.ids(l).size, b.ids(l).toSet().size, "no id twice: ${b.ids(l)}")
        b.row<IphoneRow.Gap>(l, typedGap)

        val e = b.row<IphoneRow.Input>(l, email)
        assertEquals(IphonePlaceholder.EMAIL_FIELD, placeholderOf(e.label, "the email"), "the email's label")
        assertEquals(IphoneInputKind.EMAIL, e.kind, "the email: an email's kind")
        assertFalse(e.mono, "the email: not monospaced")
        assertFalse(e.eye, "the email: no eye")
        assertTrue(e.echo, "the email: echoed")

        val a = b.row<IphoneRow.Input>(l, server)
        val own = RowsBed(FakeScene.OWN_SERVER)
        val ownAddress = own.row<IphoneRow.Input>(own.screens.rows, "ownServer.address")
        assertEquals(IphonePlaceholder.SERVER_ADDRESS_FIELD, placeholderOf(a.label, "the address"), "the address's label")
        assertEquals(ownAddress.kind, a.kind, "the address: the own-server address's kind")
        assertEquals(ownAddress.mono, a.mono, "the address: the own-server address's look")
        assertFalse(a.eye, "the address: no eye")
        assertTrue(a.echo, "the address: echoed")

        val g = b.row<IphoneRow.Input>(l, groups)
        assertEquals(IphonePlaceholder.KIT_GROUPS_FIELD, placeholderOf(g.label, "the groups"), "the groups' label")
        assertEquals(IphoneInputKind.NO_LEARN, g.kind, "the groups: kind")
        assertTrue(g.kind.secret, "the groups: a secret's kind")
        assertTrue(g.mono, "the groups: monospaced")
        assertTrue(g.eye, "the groups: the eye")
        assertFalse(g.strength, "the groups: no strength")
        assertFalse(g.echo, "the groups: never echoed")

        val c = b.row<IphoneRow.Press>(l, typedCont)
        assertEquals(IphonePlaceholder.CONTINUE, placeholderOf(c.label, "the typed continue"), "the typed continue's label")
        assertEquals(IphonePressStyle.SECOND, c.style, "the typed continue: the second style")
        assertEquals(listOf(email, server, groups), c.sends, "the typed continue: sends the three typed fields")
        assertFalse(c.enabled, "the typed continue: not enabled while the email and the address are blank")

        b.fillTyped()
        b.screens.typed(groups, typedGroups)
        assertEquals(KitEntryBed.TYPED_EMAIL, b.screens.form.echoed(email), "the email: echoed as typed")
        assertEquals(KitEntryBed.TYPED_SERVER, b.screens.form.echoed(server), "the address: echoed as typed")
        assertEquals("", b.screens.form.echoed(groups), "the groups: never echoed")
        assertTrue(b.row<IphoneRow.Press>(b.screens.rows, typedCont).enabled, "the typed continue: enabled once both are typed")
        b.crashes.none()
    }

    /** Attack: the email or the address untrimmed, the groups trimmed or changed, a doubled tap asking twice, the screen the list was read with, blank fields asking. */
    @Test
    fun theTypedContinueSendsOnceTrimmedAndTheGroupsAsTyped() {
        val b = KitEntryBed()
        val s = b.entry()
        b.fillTyped()
        val press = b.row<IphoneRow.Press>(b.screens.rows, typedCont)
        assertTrue(press.enabled, "the bed: enabled")
        b.faulty.fake.script.holdNext()
        press.tap.press(b.texts(typedGroups))
        press.tap.press(b.texts(typedGroups))
        b.faulty.fake.script.releaseHold()
        b.seen()
        assertEquals(1, b.api.typedHanded.size, "asked once")
        val h = b.api.typedHanded.single()
        assertTrue(h.screen === s, "with the screen on show")
        assertEquals(KitEntryBed.TYPED_EMAIL.trim(), h.email, "the email trimmed")
        assertEquals(KitEntryBed.TYPED_SERVER.trim(), h.server, "the address trimmed")
        assertEquals(typedGroups, h.groups, "the groups exactly as typed")
        assertTrue(b.api.handed.isEmpty(), "the pasted text's call never made")
        b.crashes.none()

        val n = KitEntryBed()
        val old = n.entry()
        n.fillTyped()
        val held = n.row<IphoneRow.Press>(n.screens.rows, typedCont)
        n.api.entry.back()
        n.api.entry.openKitEntry(assertIs(n.api.snapshot.entry))
        n.seen()
        val newer = n.entry()
        assertNotSame(old, newer, "the bed: a newer screen object")
        held.tap.press(n.texts(typedGroups))
        assertEquals(1, n.api.typedHanded.size, "asked once")
        assertTrue(n.api.typedHanded.single().screen === newer, "with the screen of the snapshot at the tap")
        n.crashes.none()

        for (blank in listOf("", "   ", " \t\n ")) {
            val k = KitEntryBed()
            k.fillTyped()
            k.row<IphoneRow.Press>(k.screens.rows, typedCont).tap.press(k.texts(blank))
            assertTrue(k.api.typedHanded.isEmpty(), "'$blank' groups: the engine is asked nothing")
            assertFalse(k.api.snapshot.busy, "'$blank' groups: the engine is not busy")
            assertTrue(k.row<IphoneRow.Press>(k.screens.rows, typedCont).enabled, "'$blank' groups: the press free again")
            k.crashes.none()
        }

        for ((what, typedId) in listOf("only the email" to email, "only the address" to server, "neither" to null)) {
            val k = KitEntryBed()
            if (typedId == email) k.fill(email, KitEntryBed.TYPED_EMAIL)
            if (typedId == server) k.fill(server, KitEntryBed.TYPED_SERVER)
            if (typedId == null) {
                k.fill(email, "   ")
                k.fill(server, " ")
            }
            val p = k.row<IphoneRow.Press>(k.screens.rows, typedCont)
            assertFalse(p.enabled, "$what typed: the press not enabled")
            p.tap.press(k.texts(typedGroups))
            assertTrue(k.api.typedHanded.isEmpty(), "$what typed: nothing asked")
            k.crashes.none()
        }
    }

    /** The groups stand in no row of the list read now, are not echoed and are kept nowhere by the form. */
    private fun groupsKeptNowhere(b: KitEntryBed, what: String) {
        val kept = typedGroups.trim()
        assertTrue(b.all().flatMap { words(it) }.none { it.contains(kept) }, "$what: the groups in no row")
        assertEquals("", b.screens.form.echoed(groups), "$what: the groups not echoed")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(kept) || it == typedGroups }, "$what: the groups kept nowhere")
    }

    /** Attack: the groups left in their field or the form after any answer or a call that failed, or the email or the address let go with them. */
    @Test
    fun everyAnswerLetsTheGroupsGoAndKeepsTheEmailAndTheAddress() {
        val cases = KitScanResult.entries.map { it.name to { r: KitEntryRecorder -> r.reply = it } } +
            listOf("fault" to { r: KitEntryRecorder -> r.fault = true })
        for ((what, arrange) in cases) {
            val b = KitEntryBed()
            arrange(b.api)
            b.fillTyped()
            b.screens.typed(groups, typedGroups)
            val reset = b.screens.form.resetOf(groups)
            groupsKeptNowhere(b, "$what, before the send")
            b.row<IphoneRow.Press>(b.screens.rows, typedCont).tap.press(b.texts(typedGroups))
            b.seen()
            assertEquals(1, b.api.typedHanded.size, "$what: the bed: asked once")
            assertEquals(reset + 1, b.screens.form.resetOf(groups), "$what: the groups are let go")
            if (b.api.snapshot.entry is EntryScreen.KitEntry) {
                assertEquals(reset + 1, b.row<IphoneRow.Input>(b.screens.rows, groups).reset, "$what: the groups' field is drawn empty")
                assertEquals(KitEntryBed.TYPED_EMAIL, b.screens.form.echoed(email), "$what: the email stays")
                assertEquals(KitEntryBed.TYPED_SERVER, b.screens.form.echoed(server), "$what: the address stays")
            }
            groupsKeptNowhere(b, what)
            if (!b.api.fault) b.crashes.none()
        }
    }

    /** Attack: the main press sending a typed text or the typed press sending the pasted one; either press calling the other's engine call; a scan sending a typed text. */
    @Test
    fun theTwoHalvesDoNotMix() {
        val b = KitEntryBed()
        b.api.reply = KitScanResult.NOT_A_KIT
        val pasted = "andvari-kit:pasted"
        b.type(pasted)
        b.fillTyped()
        b.press(pasted)
        b.row<IphoneRow.Press>(b.screens.rows, cont).tap.press(b.texts(typedGroups, pasted))
        b.seen()
        assertEquals(2, b.api.handed.size, "the main press: asked at each tap")
        for (h in b.api.handed) {
            assertEquals(pasted, h.payload, "the main press: the pasted text only")
            assertEquals(PayloadSource.PASTED, h.source, "the main press: as pasted")
        }
        assertTrue(b.api.typedHanded.isEmpty(), "the main press: the typed call never made")

        b.row<IphoneRow.Press>(b.screens.rows, typedCont).tap.press(b.texts(typedGroups, pasted))
        b.seen()
        assertEquals(2, b.api.handed.size, "the typed press: the pasted text's call never made")
        val t = b.api.typedHanded.single()
        assertEquals(typedGroups, t.groups, "the typed press: the groups, never the pasted text")
        assertTrue(listOf(t.email, t.server, t.groups).none { it.contains(pasted) }, "the typed press: the pasted text in none of its texts")

        b.row<IphoneRow.Scan>(b.screens.rows, scan).read.read(pasted)
        b.seen()
        assertEquals(3, b.api.handed.size, "the scan: asked once")
        assertEquals(PayloadSource.SCANNED, b.api.handed.last().source, "the scan: as scanned")
        assertEquals(pasted, b.api.handed.last().payload, "the scan: its own code")
        assertEquals(1, b.api.typedHanded.size, "the scan: the typed call never made")
        b.crashes.none()
    }

    /** Attack: the typed press usable while the engine is busy, or a tap made then asking the engine. */
    @Test
    fun whileBusyTheTypedPressAsksNothing() {
        for (keptFirst in listOf(true, false)) {
            val b = KitEntryBed()
            b.fillTyped()
            val keptTyped = b.row<IphoneRow.Press>(b.screens.rows, typedCont)
            val keptMain = b.row<IphoneRow.Press>(b.screens.rows, cont)
            val keptScan = b.row<IphoneRow.Scan>(b.screens.rows, scan)
            b.holdBusy()
            val l = b.screens.rows
            val t = b.row<IphoneRow.Press>(l, typedCont)
            val c = b.row<IphoneRow.Press>(l, cont)
            val s = b.row<IphoneRow.Scan>(l, scan)
            assertFalse(t.enabled, "the typed press: not enabled while busy")
            assertFalse(c.enabled, "the main press: not enabled while busy")
            assertTrue(c.busy, "the main press: drawn busy")
            assertFalse(s.enabled, "the scan: not enabled while busy")
            (if (keptFirst) keptTyped else t).tap.press(b.texts(typedGroups, "andvari-kit:pasted"))
            (if (keptFirst) keptMain else c).tap.press(b.texts(typedGroups, "andvari-kit:pasted"))
            (if (keptFirst) keptScan else s).read.read("andvari-kit:scanned")
            assertTrue(b.api.typedHanded.isEmpty(), "kept from before the busy: $keptFirst; the typed call not made")
            assertTrue(b.api.handed.isEmpty(), "kept from before the busy: $keptFirst; the pasted call not made")
            b.entry()
            b.crashes.none()
        }
    }

    /** Attack: a kept typed press acting on another screen, or a typed text kept for the screen's return or standing on another screen. */
    @Test
    fun aKeptTypedSendActsOnNoOtherScreenAndNothingTypedStays() {
        val b = KitEntryBed()
        b.fillTyped()
        b.screens.typed(groups, typedGroups)
        val kept = b.row<IphoneRow.Press>(b.screens.rows, typedCont)
        b.screens.actions.back()
        b.seen()
        assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the bed: the screen before is on show")
        assertTrue(b.ids().any { it.startsWith("forgot.") }, "the bed: the screen before is drawn")
        kept.tap.press(b.texts(typedGroups))
        assertTrue(b.api.typedHanded.isEmpty(), "on the screen before: nothing asked")
        val typedEmail = KitEntryBed.TYPED_EMAIL.trim()
        assertTrue(b.all().flatMap { words(it) }.none { it.contains(typedEmail) }, "the email in no row of the screen before")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(typedEmail) }, "the email kept nowhere on the screen before")
        groupsKeptNowhere(b, "the screen before")

        b.screens.actions.openKitEntry(assertIs(b.api.snapshot.entry))
        b.seen()
        b.entry()
        assertEquals(rows, own(b), "the bed: this screen is drawn again")
        assertEquals("", b.screens.form.echoed(email), "met again: the email gone")
        assertEquals("", b.screens.form.echoed(server), "met again: the address gone")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(typedEmail) || it.contains(KitEntryBed.TYPED_SERVER.trim()) }, "met again: neither kept")
        groupsKeptNowhere(b, "met again")
        assertFalse(b.row<IphoneRow.Press>(b.screens.rows, typedCont).enabled, "met again: the typed press not enabled")
        kept.tap.press(b.texts(typedGroups))
        assertTrue(b.api.typedHanded.isEmpty(), "a typed send kept from before the screen was left: nothing asked")
        b.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, the not-drawn line left on this screen, or another drawn screen's ids changed. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds + (EntryScreen.KitEntry::class to rows)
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
                    if (shown == EntryScreen.KitEntry::class) entries++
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
