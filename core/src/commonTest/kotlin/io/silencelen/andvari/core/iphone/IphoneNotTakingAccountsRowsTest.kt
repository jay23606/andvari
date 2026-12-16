package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.JoinMode
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeServer
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The mark the phone puts before each dot and slash of an origin so that it breaks between its parts. */
private val ORIGIN_BREAK_MARK: Char = Char(0x200B)

/** The engine's fake, keeping each screen it is asked to sign in from. */
private class InvitedRecorder(val inner: FaultyEngine) : AppApi by inner {
    val invited = ArrayList<EntryScreen.NotTakingAccounts>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun signInWhereInvited(screen: EntryScreen.NotTakingAccounts): ServerResult {
            invited += screen
            return inner.entry.signInWhereInvited(screen)
        }
    }
}

/** The iPhone's model and screens over an invitation that led to a server taking no new accounts. */
private class NotTakingBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.NOT_TAKING_ACCOUNTS))
    val api = InvitedRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    val family: FakeServer get() = assertNotNull(faulty.fake.script.server(FakeScenes.FAMILY_ORIGIN), "the bed: the invitation's server")

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.NotTakingAccounts = assertIs(api.snapshot.entry, "the bed: the screen of a server taking no accounts is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The server set to [mode] and [full], then a new invitation to it opened from the first screen. */
    fun reopened(mode: JoinMode, full: Boolean) {
        family.mode = mode
        family.full = full
        screens.actions.startOver()
        seen()
        screens.actions.openInviteEntry(assertIs(api.snapshot.entry, "the bed: the first screen"))
        seen()
        val entry = assertIs<EntryScreen.InviteEntry>(api.snapshot.entry, "the bed: the invitation's field")
        crashes.scope.launch { faulty.fake.entry.submitInvite(entry, faulty.fake.script.connectInvite(family, "Bo"), PayloadSource.SCANNED) }
        seen()
        shown()
    }

    /** The rows of the shown screen with its server's label replaced by [label], under a key of the case's own. */
    fun rowsWith(label: InstanceLabel): Pair<EntryScreen.NotTakingAccounts, IphoneRowList> {
        val s = api.snapshot
        val on = shown()
        val screen = EntryScreen.NotTakingAccounts(assertNotNull(on.flow, "the bed: a journey"), label, on.from, on.signup)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, s.busy)
        return screen to IphoneEntryRows.notTakingAccounts(screens.form, "case", { snap }, screens.actions)
    }

    companion object {
        const val PREFIX = "notTaking."
        const val TITLE = "notTaking.title"
        const val WHY = "notTaking.why"
        const val INSTANCE = "notTaking.instance"
        const val ORIGIN = "notTaking.origin"
        const val SELF_NAMED = "notTaking.selfNamed"
        const val INSTANCE_GAP = "notTaking.instanceGap"
        const val SIGN_IN = "notTaking.signIn"
        const val GAP = "notTaking.gap"
        const val BACK = "notTaking.back"
    }
}

/**
 * The screen of a server that takes no new accounts, reached through an invitation, drawn as rows: its title and the
 * reason where the engine knows one, the server as the sign-in names it, the press that signs in there, and the way
 * back; the press asking once for the screen at the tap, and nothing pressable while the engine is busy.
 */
class IphoneNotTakingAccountsRowsTest {
    private fun serverIds(label: InstanceLabel): List<String> {
        val ids = ArrayList<String>()
        if (label.name.isNotEmpty()) ids += NotTakingBed.INSTANCE
        ids += NotTakingBed.ORIGIN
        if (label.selfNamed) ids += NotTakingBed.SELF_NAMED
        return ids
    }

    /** Attack: a row missing or out of the phone's order, an id twice, the title or the reason by another line, a reason where none is known. */
    @Test
    fun theListForEachReason() {
        val cases = listOf(
            Triple("by invitation only", null as Pair<JoinMode, Boolean>?, CopyKey.NOT_TAKING_INVITATION_ONLY as CopyKey?),
            Triple("closed", JoinMode.CLOSED to false, CopyKey.NOT_TAKING_CLOSED),
            Triple("full", JoinMode.ANYONE to true, CopyKey.NOT_TAKING_FULL),
            Triple("not known", JoinMode.NOT_KNOWN to false, null),
        )
        for ((what, set, why) in cases) {
            val b = NotTakingBed()
            if (set != null) b.reopened(set.first, set.second)
            assertFalse(b.api.snapshot.busy, "$what: the bed: the engine is not busy")
            val screen = b.shown()
            assertEquals(why, screen.whyNot?.key, "$what: the bed: the screen's reason")
            val l = b.screens.rows
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "$what: the screen's key")
            assertFalse(l.centred, "$what: the rows stand at the top")
            assertFalse(l.keepAwake, "$what: the screen keeps nothing awake")
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$what: no two rows share an id: $all")
            val head = if (why == null) listOf("notTaking.mark", NotTakingBed.TITLE) else listOf("notTaking.mark", NotTakingBed.TITLE, NotTakingBed.WHY)
            val tail = listOf(NotTakingBed.INSTANCE_GAP, NotTakingBed.SIGN_IN, NotTakingBed.GAP, NotTakingBed.BACK)
            assertEquals(head + serverIds(screen.instance) + tail, b.ids(l), "$what: the phone's order")
            val title = b.row<IphoneRow.Title>(NotTakingBed.TITLE, l)
            assertEquals(IphoneText.of(screen.headline).shown(), title.text.shown(), "$what: the title is the screen's own line")
            val whyNot = screen.whyNot
            if (whyNot == null) {
                assertTrue(b.all(l).none { it.id == NotTakingBed.WHY }, "$what: no reason")
            } else {
                val line = b.row<IphoneRow.Line>(NotTakingBed.WHY, l)
                assertEquals(IphoneText.of(whyNot).shown(), line.text.shown(), "$what: the reason is the screen's own line")
                assertEquals(IphoneLineLook.PLAIN, line.look, "$what: the reason plain")
            }
            assertIs<IphoneRow.Gap>(b.all(l).single { it.id == NotTakingBed.INSTANCE_GAP }, "$what: a gap")
            val p = b.row<IphoneRow.Press>(NotTakingBed.SIGN_IN, l)
            assertSharedSignIn(p.label, "$what: the sign-in")
            assertEquals(IphonePressStyle.SECOND, p.style, "$what: the phone's second button")
            assertTrue(p.enabled, "$what: enabled while the engine is not busy")
            assertFalse(p.busy, "$what: not busy")
            assertNull(p.under, "$what: no line under it")
            assertTrue(p.sends.isEmpty(), "$what: sends no typed text")
            assertTrue(b.all(l).none { it is IphoneRow.Input }, "$what: no input")
            b.crashes.none()
        }
    }

    /** Attack: a name row for no name, the origin cut or changed, the self-named line missing or shown for a vouched name. */
    @Test
    fun theServerAsTheSignInNamesIt() {
        val labels = listOf(
            InstanceLabel("", "https://vault.a-rather-long-host-name-for-a-family-server.example.org", ServerKind.PRIVATE_SERVER, true),
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, false),
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, true),
            InstanceLabel("", "https://vault.example", ServerKind.PRIVATE_SERVER, false),
        )
        val engine = NotTakingBed()
        assertEquals(serverIds(engine.shown().instance), engine.ids().filter { it in setOf(NotTakingBed.INSTANCE, NotTakingBed.ORIGIN, NotTakingBed.SELF_NAMED) }, "the engine's own label")
        for (label in labels) {
            val what = "${label.name.ifEmpty { "no name" }} ${label.origin} ${label.selfNamed}"
            val b = NotTakingBed()
            val (screen, l) = b.rowsWith(label)
            assertSame(label, screen.instance, "$what: the bed: the label")
            val own = b.all(l).map { it.id }
            assertEquals(own.size, own.toSet().size, "$what: no two rows share an id: $own")
            assertEquals(serverIds(label), own.filter { it in setOf(NotTakingBed.INSTANCE, NotTakingBed.ORIGIN, NotTakingBed.SELF_NAMED) }, "$what: the server's rows")
            if (label.name.isNotEmpty()) {
                val name = b.row<IphoneRow.Line>(NotTakingBed.INSTANCE, l)
                assertEquals(label.name, name.text.shown(), "$what: the name")
                assertEquals(IphoneLineLook.PLAIN, name.look, "$what: the name plain")
            } else {
                assertTrue(b.all(l).none { it.id == NotTakingBed.INSTANCE }, "$what: no name row")
            }
            val origin = b.row<IphoneRow.Line>(NotTakingBed.ORIGIN, l)
            assertEquals(label.origin, origin.text.shown().filter { it != ORIGIN_BREAK_MARK }, "$what: the origin whole")
            assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin monospaced")
            if (label.selfNamed) {
                val mark = b.row<IphoneRow.Line>(NotTakingBed.SELF_NAMED, l)
                assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), mark.text.shown(), "$what: the mark by its key")
                assertEquals(IphoneLineLook.QUIET, mark.look, "$what: the mark quiet")
            } else {
                assertTrue(b.all(l).none { it.id == NotTakingBed.SELF_NAMED }, "$what: no mark")
            }
            b.crashes.none()
        }
    }

    /** Attack: the press asking for another screen, asking twice on a double tap, or acting while the engine is busy. */
    @Test
    fun signInAsksOnceForTheScreenAtTheTap() {
        val b = NotTakingBed()
        val screen = b.shown()
        val p = b.row<IphoneRow.Press>(NotTakingBed.SIGN_IN)
        p.tap.press(emptyMap())
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.invited.size, "asked once: ${b.api.invited.size}")
        assertSame(screen, b.api.invited.single(), "for the screen at the tap")
        b.crashes.none()

        val c = NotTakingBed()
        val kept = c.row<IphoneRow.Press>(NotTakingBed.SIGN_IN)
        c.holdBusy()
        val busy = c.screens.rows
        val press = c.row<IphoneRow.Press>(NotTakingBed.SIGN_IN, busy)
        assertFalse(press.enabled, "disabled while busy")
        assertTrue(press.busy, "drawn busy while busy")
        val before = c.api.snapshot.entry
        kept.tap.press(emptyMap())
        press.tap.press(emptyMap())
        assertEquals(0, c.api.invited.size, "nothing asked while busy")
        assertSame(before, c.api.snapshot.entry, "the screen stays on show")
        c.crashes.none()
    }

    /** Attack: no way back, a way back that acts while the engine is busy, or one that does not leave the screen. */
    @Test
    fun theWayBack() {
        val b = NotTakingBed()
        val before = b.shown()
        val back = b.row<IphoneRow.Back>(NotTakingBed.BACK)
        assertEquals(IphoneText.ph(IphonePlaceholder.BACK).shown(), back.label.shown(), "the way back's label")
        assertTrue(back.enabled, "enabled while the engine is not busy")
        assertIs<IphoneRow.Gap>(b.all().single { it.id == NotTakingBed.GAP }, "a gap before it")
        back.tap.press(emptyMap())
        b.seen()
        assertNotSame(before, b.api.snapshot.entry, "the way back leaves the screen")
        assertFalse(b.api.snapshot.entry is EntryScreen.NotTakingAccounts, "another screen on show")
        assertTrue(b.api.invited.isEmpty(), "nothing asked of the sign-in")
        b.crashes.none()

        val c = NotTakingBed()
        val kept = c.row<IphoneRow.Back>(NotTakingBed.BACK)
        c.holdBusy()
        val busy = c.row<IphoneRow.Back>(NotTakingBed.BACK, c.screens.rows)
        assertFalse(busy.enabled, "disabled while busy")
        val on = c.api.snapshot.entry
        kept.tap.press(emptyMap())
        busy.tap.press(emptyMap())
        assertSame(on, c.api.snapshot.entry, "the screen stays on show while busy")
        c.crashes.none()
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
                    if (shown == EntryScreen.NotTakingAccounts::class) shownHere++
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
