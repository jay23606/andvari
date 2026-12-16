package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.JoinMode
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

/** The engine's fake, keeping each screen it is asked to begin sign-up or sign in from. */
private class JoinRecorder(val inner: FaultyEngine) : AppApi by inner {
    val joined = ArrayList<EntryScreen.JoinInvite>()
    val signedIn = ArrayList<EntryScreen.JoinInvite>()
    val serverAsked = ArrayList<EntryScreen.Server>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun joinFromInvite(screen: EntryScreen.JoinInvite): ServerResult {
            joined += screen
            return inner.entry.joinFromInvite(screen)
        }

        override suspend fun signInFromInvite(screen: EntryScreen.JoinInvite): ServerResult {
            signedIn += screen
            return inner.entry.signInFromInvite(screen)
        }

        override suspend fun createAccountHere(screen: EntryScreen.Server): ServerResult {
            serverAsked += screen
            return inner.entry.createAccountHere(screen)
        }

        override suspend fun signInHere(screen: EntryScreen.Server): ServerResult {
            serverAsked += screen
            return inner.entry.signInHere(screen)
        }
    }

    fun asked(): Int = joined.size + signedIn.size + serverAsked.size
}

/** The iPhone's model and screens over an invitation that led to a server where the person has no account yet. */
private class JoinBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.JOIN_INVITE))
    val api = JoinRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    val family: FakeServer get() =
        faulty.fake.script.server(FakeScenes.FAMILY_ORIGIN) ?: faulty.fake.script.addServer(FakeScenes.FAMILY_ORIGIN, "Family", ServerKind.PRIVATE_SERVER)

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.JoinInvite = assertIs(api.snapshot.entry, "the bed: the screen of an invitation without an account is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** From the first screen to the server's own screen of a server that takes anyone. */
    fun toServerScreen() {
        family.mode = JoinMode.ANYONE
        screens.actions.startOver()
        seen()
        faulty.fake.entry.openOwnServer(assertIs(api.snapshot.entry, "the bed: the first screen"))
        seen()
        val own = assertIs<EntryScreen.OwnServer>(api.snapshot.entry, "the bed: the server's address")
        crashes.scope.launch { faulty.fake.entry.submitServerAddress(own, FakeScenes.FAMILY_ORIGIN) }
        seen()
        val gate = assertIs<EntryScreen.TrustGate>(api.snapshot.entry, "the bed: the Trust Gate")
        crashes.scope.launch { faulty.fake.entry.confirmTrustGate(gate) }
        seen()
        assertIs<EntryScreen.Server>(api.snapshot.entry, "the bed: the server's own screen")
    }

    /** The rows of the shown screen with its server's label replaced by [label] and its inviter by [from], under a key of the case's own. */
    fun rowsWith(label: InstanceLabel, from: String): Pair<EntryScreen.JoinInvite, IphoneRowList> {
        val s = api.snapshot
        val on = shown()
        val screen = EntryScreen.JoinInvite(assertNotNull(on.flow, "the bed: a journey"), label, from)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, s.busy)
        return screen to IphoneEntryRows.joinInvite(screens.form, "case", { snap }, screens.actions)
    }

    companion object {
        const val PREFIX = "joinInvite."
        const val TITLE = "joinInvite.title"
        const val INSTANCE = "joinInvite.instance"
        const val ORIGIN = "joinInvite.origin"
        const val SELF_NAMED = "joinInvite.selfNamed"
        const val INSTANCE_GAP = "joinInvite.instanceGap"
        const val CREATE = "joinInvite.create"
        const val SIGN_IN = "joinInvite.signIn"
        const val GAP = "joinInvite.gap"
        const val BACK = "joinInvite.back"
    }
}

/**
 * The screen an invitation leads to when the person has no account on its server, drawn as rows: its title, the server
 * as the sign-in names it, the press that begins sign-up there, the press that signs in to an account there, and the
 * way back; each press asking once for the screen at the tap, and nothing pressable while the engine is busy.
 */
class IphoneJoinInviteRowsTest {
    private val serverRowIds = setOf(JoinBed.INSTANCE, JoinBed.ORIGIN, JoinBed.SELF_NAMED)

    private fun serverIds(label: InstanceLabel): List<String> {
        val ids = ArrayList<String>()
        if (label.name.isNotEmpty()) ids += JoinBed.INSTANCE
        ids += JoinBed.ORIGIN
        if (label.selfNamed) ids += JoinBed.SELF_NAMED
        return ids
    }

    /** Attack: a row missing or out of the phone's order, an id twice, the title by another line, an input. */
    @Test
    fun theList() {
        val b = JoinBed()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val screen = b.shown()
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        val all = b.all(l).map { it.id }
        assertEquals(all.size, all.toSet().size, "no two rows share an id: $all")
        val expected = listOf("joinInvite.mark", JoinBed.TITLE) + serverIds(screen.instance) + listOf(JoinBed.INSTANCE_GAP, JoinBed.CREATE, JoinBed.SIGN_IN, JoinBed.GAP, JoinBed.BACK)
        assertEquals(expected, b.ids(l), "the phone's order")
        val title = b.row<IphoneRow.Title>(JoinBed.TITLE, l)
        assertEquals(IphoneText.of(screen.headline).shown(), title.text.shown(), "the title is the screen's own line")
        assertIs<IphoneRow.Gap>(b.all(l).single { it.id == JoinBed.INSTANCE_GAP }, "a gap")
        val create = b.row<IphoneRow.Press>(JoinBed.CREATE, l)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CREATE_ACCOUNT_BUTTON).shown(), create.label.shown(), "the create's label")
        assertEquals(IphonePressStyle.MAIN, create.style, "the phone's main button")
        assertTrue(create.enabled, "the create enabled while the engine is not busy")
        assertFalse(create.busy, "the create not busy")
        assertNull(create.under, "no line under the create")
        assertTrue(create.sends.isEmpty(), "the create sends no typed text")
        val signIn = b.row<IphoneRow.Press>(JoinBed.SIGN_IN, l)
        assertSharedSignIn(signIn.label, "the sign-in")
        assertEquals(IphonePressStyle.SECOND, signIn.style, "the phone's second button")
        assertTrue(signIn.enabled, "the sign-in enabled while the engine is not busy")
        assertFalse(signIn.busy, "the sign-in not busy")
        assertNull(signIn.under, "no line under the sign-in")
        assertTrue(signIn.sends.isEmpty(), "the sign-in sends no typed text")
        assertTrue(b.all(l).none { it is IphoneRow.Input }, "no input")
        b.crashes.none()
    }

    /** Attack: a name row for no name, the origin cut or changed or taken from a name, the self-named line missing or shown for a vouched name. */
    @Test
    fun theServerAsTheSignInNamesIt() {
        val lookalike = "https://vault.other.example"
        val cases = listOf(
            InstanceLabel("", "https://vault.a-rather-long-host-name-for-a-family-server.example.org", ServerKind.PRIVATE_SERVER, true) to "Bo",
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, false) to "Bo",
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, true) to "Bo",
            InstanceLabel("", "https://vault.example", ServerKind.PRIVATE_SERVER, false) to "Bo",
            InstanceLabel(lookalike, "https://vault.example", ServerKind.PRIVATE_SERVER, true) to "Bo",
            InstanceLabel("Family", "https://vault.example", ServerKind.PRIVATE_SERVER, false) to lookalike,
            InstanceLabel("", "https://vault.example", ServerKind.PRIVATE_SERVER, true) to lookalike,
        )
        val engine = JoinBed()
        assertEquals(serverIds(engine.shown().instance), engine.ids().filter { it in serverRowIds }, "the engine's own label")
        for ((label, from) in cases) {
            val what = "${label.name.ifEmpty { "no name" }} ${label.origin} ${label.selfNamed} from $from"
            val b = JoinBed()
            val (screen, l) = b.rowsWith(label, from)
            assertSame(label, screen.instance, "$what: the bed: the label")
            val own = b.all(l).map { it.id }
            assertEquals(own.size, own.toSet().size, "$what: no two rows share an id: $own")
            assertEquals(serverIds(label), own.filter { it in serverRowIds }, "$what: the server's rows")
            val title = b.row<IphoneRow.Title>(JoinBed.TITLE, l)
            assertEquals(IphoneText.of(screen.headline).shown(), title.text.shown(), "$what: the title is the screen's own line")
            if (label.name.isNotEmpty()) {
                val name = b.row<IphoneRow.Line>(JoinBed.INSTANCE, l)
                assertEquals(label.name, name.text.shown(), "$what: the name")
                assertEquals(IphoneLineLook.PLAIN, name.look, "$what: the name plain")
            } else {
                assertTrue(b.all(l).none { it.id == JoinBed.INSTANCE }, "$what: no name row")
            }
            val origin = b.row<IphoneRow.Line>(JoinBed.ORIGIN, l)
            assertEquals(label.origin, origin.text.shown().filter { it != ORIGIN_BREAK_MARK }, "$what: the origin whole")
            assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin monospaced")
            val mono = b.all(l).filter { it is IphoneRow.Line && it.look == IphoneLineLook.MONO && it.id.startsWith(JoinBed.PREFIX) }.map { it.id }
            assertEquals(listOf(JoinBed.ORIGIN), mono, "$what: the origin alone on a row of its own")
            if (label.selfNamed) {
                val mark = b.row<IphoneRow.Line>(JoinBed.SELF_NAMED, l)
                assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), mark.text.shown(), "$what: the mark by its key")
                assertEquals(IphoneLineLook.QUIET, mark.look, "$what: the mark quiet")
            } else {
                assertTrue(b.all(l).none { it.id == JoinBed.SELF_NAMED }, "$what: no mark")
            }
            b.crashes.none()
        }
    }

    /** Attack: the create asking for another screen, twice on a double tap, or asking the sign-in. */
    @Test
    fun createAsksOnceForTheScreenAtTheTap() {
        val b = JoinBed()
        val screen = b.shown()
        val p = b.row<IphoneRow.Press>(JoinBed.CREATE)
        p.tap.press(emptyMap())
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.joined.size, "asked once: ${b.api.joined.size}")
        assertSame(screen, b.api.joined.single(), "for the screen at the tap")
        assertTrue(b.api.signedIn.isEmpty(), "the sign-in not asked")
        b.crashes.none()
    }

    /** Attack: the sign-in asking for another screen, twice on a double tap, or asking the create. */
    @Test
    fun signInAsksOnceForTheScreenAtTheTap() {
        val b = JoinBed()
        val screen = b.shown()
        val p = b.row<IphoneRow.Press>(JoinBed.SIGN_IN)
        p.tap.press(emptyMap())
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.signedIn.size, "asked once: ${b.api.signedIn.size}")
        assertSame(screen, b.api.signedIn.single(), "for the screen at the tap")
        assertTrue(b.api.joined.isEmpty(), "the create not asked")
        b.crashes.none()
    }

    /** Attack: a press enabled or acting while the engine is busy, the create not drawn busy. */
    @Test
    fun nothingWhileBusy() {
        val c = JoinBed()
        val keptCreate = c.row<IphoneRow.Press>(JoinBed.CREATE)
        val keptSignIn = c.row<IphoneRow.Press>(JoinBed.SIGN_IN)
        c.holdBusy()
        val busy = c.screens.rows
        val create = c.row<IphoneRow.Press>(JoinBed.CREATE, busy)
        val signIn = c.row<IphoneRow.Press>(JoinBed.SIGN_IN, busy)
        assertFalse(create.enabled, "the create disabled while busy")
        assertTrue(create.busy, "the create drawn busy while busy")
        assertFalse(signIn.enabled, "the sign-in disabled while busy")
        assertFalse(signIn.busy, "the sign-in not drawn busy")
        val before = c.api.snapshot.entry
        keptCreate.tap.press(emptyMap())
        keptSignIn.tap.press(emptyMap())
        create.tap.press(emptyMap())
        signIn.tap.press(emptyMap())
        assertEquals(0, c.api.asked(), "nothing asked while busy")
        assertSame(before, c.api.snapshot.entry, "the screen stays on show")
        c.crashes.none()
    }

    /** Attack: a press kept from this list acting on the first screen or on the server's own screen, whose presses mean the same. */
    @Test
    fun aKeptPressAsksNothingOnAnotherScreen() {
        val b = JoinBed()
        val create = b.row<IphoneRow.Press>(JoinBed.CREATE)
        val signIn = b.row<IphoneRow.Press>(JoinBed.SIGN_IN)
        b.screens.actions.startOver()
        b.seen()
        val first = assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen")
        b.screens.rows
        create.tap.press(emptyMap())
        signIn.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.asked(), "nothing asked on the first screen")
        assertSame(first, b.api.snapshot.entry, "the first screen stays on show")

        b.toServerScreen()
        val server = b.api.snapshot.entry
        b.screens.rows
        create.tap.press(emptyMap())
        signIn.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.asked(), "nothing asked on the server's own screen")
        assertSame(server, b.api.snapshot.entry, "the server's own screen stays on show")
        b.crashes.none()
    }

    /** Attack: no way back, a way back that acts while the engine is busy, or one that does not leave the screen. */
    @Test
    fun theWayBack() {
        val b = JoinBed()
        val before = b.shown()
        val back = b.row<IphoneRow.Back>(JoinBed.BACK)
        assertEquals(IphoneText.ph(IphonePlaceholder.BACK).shown(), back.label.shown(), "the way back's label")
        assertTrue(back.enabled, "enabled while the engine is not busy")
        assertIs<IphoneRow.Gap>(b.all().single { it.id == JoinBed.GAP }, "a gap before it")
        back.tap.press(emptyMap())
        b.seen()
        assertNotSame(before, b.api.snapshot.entry, "the way back leaves the screen")
        assertFalse(b.api.snapshot.entry is EntryScreen.JoinInvite, "another screen on show")
        assertEquals(0, b.api.asked(), "nothing asked of the server")
        b.crashes.none()

        val c = JoinBed()
        val kept = c.row<IphoneRow.Back>(JoinBed.BACK)
        c.holdBusy()
        val busy = c.row<IphoneRow.Back>(JoinBed.BACK, c.screens.rows)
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
                    if (shown == EntryScreen.JoinInvite::class) shownHere++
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
