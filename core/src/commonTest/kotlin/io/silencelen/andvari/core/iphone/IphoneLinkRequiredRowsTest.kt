package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, keeping each screen it is asked to link instead from, and each back. */
private class LinkRecorder(val inner: FaultyEngine) : AppApi by inner {
    val linkedFrom = ArrayList<EntryScreen.LinkRequired>()
    var backs = 0

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override fun linkInstead(screen: EntryScreen.LinkRequired) {
            linkedFrom += screen
            inner.entry.linkInstead(screen)
        }

        override fun back(): Boolean {
            backs++
            return inner.entry.back()
        }
    }
}

/** The iPhone's model and screens over a sign-in whose account takes new devices only by a link. */
private class LinkBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.LINK_REQUIRED))
    val api = LinkRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith("linkRequired.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun required(): EntryScreen.LinkRequired = assertIs(api.snapshot.entry, "the bed: the screen that asks for a link is on show")

    fun shown(): KClass<*>? = api.snapshot.entry?.let { it::class }

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** Back to the choice of the server, then the same account signed in again: a new journey reaches the same screen. */
    fun anotherJourney() {
        var steps = 0
        while (api.snapshot.entry !is EntryScreen.SignInServer) {
            assertTrue(steps++ < 5, "the bed: back reaches the choice of the server")
            screens.actions.back()
            seen()
        }
        screens.actions.choosePublicInstance(assertIs(api.snapshot.entry)) {}
        seen()
        screens.actions.submitSignIn(assertIs(api.snapshot.entry, "the bed: a sign-in"), FakeScenes.EMAIL, FakeScenes.PASSWORD) {}
        seen()
        required()
    }

    companion object {
        const val TITLE = "linkRequired.title"
        const val BODY = "linkRequired.body"
        const val GAP = "linkRequired.gap"
        const val LINK = "linkRequired.link"
        const val CANCEL = "linkRequired.cancel"
    }
}

/**
 * The screen that says the account takes new devices only by a link, drawn as rows: what the phone's screen draws, in
 * its order and with the screen's own key and line, the main press linking this device instead for the screen at the tap,
 * the second press going back, and nothing pressable while the engine is busy.
 */
class IphoneLinkRequiredRowsTest {
    /** Attack: a row missing, out of the phone's order, in another style, with other words, or two rows under one id. */
    @Test
    fun theListIsThePhonesScreenInItsOrder() {
        val b = LinkBed()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val screen = b.required()
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top, as the phone's column does")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        val ids = b.all(l).map { it.id }
        assertEquals(ids.size, ids.toSet().size, "no two rows share an id: $ids")
        assertEquals(listOf("linkRequired.mark", LinkBed.TITLE, LinkBed.BODY, LinkBed.GAP, LinkBed.LINK, LinkBed.CANCEL), l.rows.map { it.id }, "the phone's order")

        val title = b.row<IphoneRow.Title>(LinkBed.TITLE)
        assertEquals(IphoneText.of(screen.title).shown(), title.text.shown(), "the title: the screen's own key")
        assertEquals(IphoneText.of(screen.title).isPlaceholder, title.text.isPlaceholder, "the title: as its key is")
        assertFalse(title.small, "the phone's large title")

        val body = b.row<IphoneRow.Line>(LinkBed.BODY)
        assertEquals(IphoneSentences.line(screen.body).shown(), body.text.shown(), "the body: the screen's own line")
        assertEquals(IphoneLineLook.PLAIN, body.look, "the body: plain")

        val presses = listOf(Triple(LinkBed.LINK, CopyKey.SIGN_IN_LINK_DEVICE, IphonePressStyle.MAIN), Triple(LinkBed.CANCEL, CopyKey.CANCEL, IphonePressStyle.SECOND))
        for ((id, key, style) in presses) {
            val p = b.row<IphoneRow.Press>(id)
            assertEquals(IphoneText.of(key).shown(), p.label.shown(), "$id: its key")
            assertEquals(style, p.style, "$id: the phone's button")
            assertTrue(p.enabled, "$id: enabled while the engine is not busy")
            assertFalse(p.busy, "$id: not busy")
            assertNull(p.under, "$id: no line under it")
            assertTrue(p.sends.isEmpty(), "$id: sends no typed text")
            assertFalse(p.returnsFile, "$id: makes no file")
        }
        assertTrue(b.all(l).none { it is IphoneRow.Input }, "no input")
        b.crashes.none()
    }

    /** Attack: the main press asks for another screen, asks twice on a double tap, or the second press does not go back once. */
    @Test
    fun eachPressMakesItsOwnCallOnce() {
        val b = LinkBed()
        val screen = b.required()
        val link = b.row<IphoneRow.Press>(LinkBed.LINK)
        link.tap.press(emptyMap())
        link.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.linkedFrom.size, "asked once: ${b.api.linkedFrom.size}")
        assertSame(screen, b.api.linkedFrom.single(), "for the screen at the tap")
        assertEquals(0, b.api.backs, "no back")
        assertIs<EntryScreen.LinkDeviceEntry>(b.api.snapshot.entry, "the link's entry is on show")
        b.crashes.none()

        val c = LinkBed()
        val cancel = c.row<IphoneRow.Press>(LinkBed.CANCEL)
        cancel.tap.press(emptyMap())
        cancel.tap.press(emptyMap())
        c.seen()
        assertEquals(1, c.api.backs, "back once")
        assertTrue(c.api.linkedFrom.isEmpty(), "no link asked")
        assertNotEquals<KClass<*>?>(EntryScreen.LinkRequired::class, c.shown(), "the screen was left")
        c.crashes.none()
    }

    /** Attack: a press drawn enabled or busy while the engine is busy, or a tap kept from before the busy acts. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        for (id in listOf(LinkBed.LINK, LinkBed.CANCEL)) {
            val b = LinkBed()
            val kept = b.row<IphoneRow.Press>(id)
            b.holdBusy()
            val busy = b.screens.rows
            for (p in b.all(busy).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith("linkRequired.") }) {
                assertFalse(p.enabled, "${p.id}: disabled while busy")
                assertFalse(p.busy, "${p.id}: never drawn busy")
            }
            val before = b.api.snapshot.entry
            kept.tap.press(emptyMap())
            b.row<IphoneRow.Press>(id, busy).tap.press(emptyMap())
            assertTrue(b.api.linkedFrom.isEmpty(), "$id: no link asked")
            assertEquals(0, b.api.backs, "$id: no back")
            assertSame(before, b.api.snapshot.entry, "$id: the screen stays on show")
            b.crashes.none()
        }
    }

    /** Attack: a press kept from this list acting on another screen, or on another journey's screen of the same class. */
    @Test
    fun aKeptPressAsksNothingElsewhere() {
        val b = LinkBed()
        val keptLink = b.row<IphoneRow.Press>(LinkBed.LINK)
        b.row<IphoneRow.Press>(LinkBed.CANCEL).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.backs, "the bed: one back")
        keptLink.tap.press(emptyMap())
        assertTrue(b.api.linkedFrom.isEmpty(), "another screen: no link asked")
        b.crashes.none()

        val c = LinkBed()
        val keptCancel = c.row<IphoneRow.Press>(LinkBed.CANCEL)
        c.row<IphoneRow.Press>(LinkBed.LINK).tap.press(emptyMap())
        c.seen()
        assertEquals(1, c.api.linkedFrom.size, "the bed: one link asked")
        val after = c.api.snapshot.entry
        keptCancel.tap.press(emptyMap())
        assertEquals(0, c.api.backs, "another screen: no back")
        assertSame(after, c.api.snapshot.entry, "another screen: it stays on show")
        c.crashes.none()

        val o = LinkBed()
        val first = o.required()
        val key = o.screens.rows.screenKey
        val keptOther = o.row<IphoneRow.Press>(LinkBed.LINK)
        val keptOtherCancel = o.row<IphoneRow.Press>(LinkBed.CANCEL)
        o.anotherJourney()
        assertNotSame(first.journey, o.required().journey, "the bed: another journey")
        assertNotEquals(key, o.screens.rows.screenKey, "the bed: another key")
        val backsBefore = o.api.backs
        val now = o.api.snapshot.entry
        keptOther.tap.press(emptyMap())
        keptOtherCancel.tap.press(emptyMap())
        assertTrue(o.api.linkedFrom.isEmpty(), "another journey: no link asked")
        assertEquals(backsBefore, o.api.backs, "another journey: no back")
        assertSame(now, o.api.snapshot.entry, "another journey: its screen stays on show")
        o.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds
        val prefixes = drawnEntryPrefixes
        var linkRequired = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertEquals(keyWithVault(b.screens.form, place, s, l), l.screenKey, "$scene: its key")
            val shown = place.screen
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            when {
                shown != null && shown in built -> {
                    if (shown == EntryScreen.LinkRequired::class) linkRequired++
                    assertEquals(built[shown], own, "$scene: its ids")
                }
                shown != null && shown in prefixes -> {
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(linkRequired > 0, "the bed: a scene shows the screen")
    }
}
