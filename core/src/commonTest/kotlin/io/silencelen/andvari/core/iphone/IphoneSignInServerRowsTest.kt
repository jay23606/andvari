package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ServerPurpose
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, keeping each choice of a server it is asked with its screen and its address. */
private class ChoiceRecorder(val inner: FaultyEngine) : AppApi by inner {
    val publicAsked = ArrayList<EntryScreen.SignInServer>()
    val ownAsked = ArrayList<Pair<EntryScreen.SignInServer, String>>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun choosePublicInstance(screen: EntryScreen.SignInServer): ServerResult {
            publicAsked += screen
            return inner.entry.choosePublicInstance(screen)
        }

        override suspend fun chooseOwnServer(screen: EntryScreen.SignInServer, address: String): ServerResult {
            ownAsked += screen to address
            return inner.entry.chooseOwnServer(screen, address)
        }
    }
}

/** The iPhone's model and screens over [scene], then moved on as [to] says. */
private class ServerBed(scene: FakeScene, to: (ServerBed) -> Unit = {}) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = ChoiceRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    init {
        to(this)
    }

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }

    inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun server(): EntryScreen.SignInServer = assertIs(api.snapshot.entry, "the bed: the server choice is on show")
}

/**
 * "Email and master password" drawn as rows: the server choice the phone draws, in its order and with its words, the
 * public instance only where the build offers one, the typed address sent trimmed, nothing pressable while the engine is
 * busy, and each press acting only on the screen as it stands at the tap.
 */
class IphoneSignInServerRowsTest {
    private val title = "signInServer.title"
    private val public = "signInServer.public"
    private val publicGap = "signInServer.publicGap"
    private val own = "signInServer.own"
    private val address = "signInServer.address"
    private val connect = "signInServer.connect"
    private val gap = "signInServer.gap"
    private val back = "signInServer.back"

    private val withPublic = listOf("signInServer.mark", title, public, publicGap, own, address, connect, gap, back)
    private val withoutPublic = listOf("signInServer.mark", title, own, address, connect, gap, back)

    /** From the first screen through the sign-in choice to the server choice of a sign-in. */
    private fun toSignIn(b: ServerBed) {
        b.screens.actions.openSignIn(assertIs(b.api.snapshot.entry))
        b.seen()
        b.screens.actions.openPasswordSignIn(assertIs(b.api.snapshot.entry))
        b.seen()
    }

    /** From the first screen through the forgotten password to the server choice of a request for the operator's help. */
    private fun toAskOperator(b: ServerBed) {
        b.screens.actions.openSignIn(assertIs(b.api.snapshot.entry))
        b.seen()
        b.screens.actions.openForgot(assertIs(b.api.snapshot.entry))
        b.seen()
        b.screens.actions.openAskOperator(assertIs(b.api.snapshot.entry))
        b.seen()
    }

    private fun placeholderOf(text: IphoneText, label: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, label).placeholder

    private fun sameWords(expected: IphoneText, actual: IphoneText, label: String) {
        assertEquals(expected.shown(), actual.shown(), "$label: the key's own words")
        assertEquals(expected.isPlaceholder, actual.isPlaceholder, "$label: shown as a placeholder only where its key is one")
    }

    /** The engine is held midway through an intent: the snapshot is busy, on the same screen. */
    private fun holdBusy(b: ServerBed) {
        b.faulty.fake.script.holdNext()
        b.crashes.scope.launch { b.faulty.fake.openAppLink("andvari://held") }
        assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
    }

    /** Attack: a row missing, out of the phone's order, of another kind or look, or the public instance drawn where the build has none. */
    @Test
    fun theRowsAreThePhonesInItsOrderThePublicInstanceOnlyWhereOffered() {
        val b = ServerBed(FakeScene.SIGN_IN_SERVER)
        assertTrue(b.server().offersPublicInstance, "the bed: this build offers the public instance")
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.m.placeOf(b.api.snapshot)), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.backRefused, "the screen can be left")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        assertEquals(withPublic, b.ids(l), "the phone's rows in its order")

        val t = b.row<IphoneRow.Title>(l, title)
        sameWords(IphoneText.of(CopyKey.SIGN_IN_SERVER_TITLE), t.text, "the title: the step asks only for the server")
        assertFalse(t.small, "the title: the large look")
        val p = b.row<IphoneRow.Press>(l, public)
        assertEquals(IphonePlaceholder.PUBLIC_INSTANCE_CHOICE, placeholderOf(p.label, "the public instance"), "the public instance's words")
        assertEquals(IphonePressStyle.SECOND, p.style, "the public instance: a second button")
        assertTrue(p.enabled, "the public instance: enabled")
        assertTrue(p.sends.isEmpty(), "the public instance: sends no typed text")
        b.row<IphoneRow.Gap>(l, publicGap)
        val o = b.row<IphoneRow.Title>(l, own)
        sameWords(IphoneText.of(CopyKey.FIRST_OWN_SERVER), o.text, "the own server's heading")
        assertTrue(o.small, "the own server's heading: the small look")
        val a = b.row<IphoneRow.Input>(l, address)
        assertEquals(IphonePlaceholder.SERVER_ADDRESS_FIELD, placeholderOf(a.label, "the address"), "the address field's words")
        assertEquals(IphoneInputKind.ADDRESS, a.kind, "the address: a web address")
        assertTrue(a.mono, "the address: monospaced")
        assertFalse(a.eye, "the address: no eye")
        assertFalse(a.strength, "the address: no strength")
        val c = b.row<IphoneRow.Press>(l, connect)
        assertEquals(IphonePlaceholder.SUBMIT_ADDRESS, placeholderOf(c.label, "connect"), "connect's words")
        assertEquals(IphonePressStyle.MAIN, c.style, "connect: the main button")
        assertTrue(c.enabled, "connect: enabled")
        assertEquals(listOf(address), c.sends, "connect: sends the address")
        b.row<IphoneRow.Gap>(l, gap)
        val k = b.row<IphoneRow.Back>(l, back)
        assertEquals(IphonePlaceholder.BACK, placeholderOf(k.label, "the back"), "the back's words")
        assertTrue(k.enabled, "the back: enabled")
        b.crashes.none()

        val none = ServerBed(FakeScene.FIRST_RUN_NO_PUBLIC_INSTANCE, ::toSignIn)
        assertFalse(none.server().offersPublicInstance, "the bed: no public instance")
        assertEquals(withoutPublic, none.ids(), "no public instance and no gap after it; the rest as before")
        none.crashes.none()
    }

    /** Attack: the public press asks another call, asks twice for a doubled tap, or asks with the screen it was read with. */
    @Test
    fun thePublicPressAsksOnceForTheScreenAtTheTap() {
        val b = ServerBed(FakeScene.SIGN_IN_SERVER)
        val s = b.server()
        val kept = b.row<IphoneRow.Press>(b.screens.rows, public)
        kept.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        assertEquals(1, b.api.publicAsked.size, "asked once: ${b.api.publicAsked}")
        assertSame(s, b.api.publicAsked.single(), "with the screen on show")
        assertEquals(listOf("choosePublicInstance"), b.faulty.asked.filter { it.startsWith("choose") }, "the public instance's call only")
        b.crashes.none()

        val n = ServerBed(FakeScene.SIGN_IN_SERVER)
        val old = n.server()
        val held = n.row<IphoneRow.Press>(n.screens.rows, public)
        n.api.entry.back()
        n.api.entry.openPasswordSignIn(assertIs(n.api.snapshot.entry))
        n.seen()
        val newer = n.server()
        assertNotSame(old, newer, "the bed: a newer server choice")
        held.tap.press(emptyMap())
        assertEquals(1, n.api.publicAsked.size, "asked once: ${n.api.publicAsked}")
        assertSame(newer, n.api.publicAsked.single(), "with the screen of the snapshot at the tap")
        n.crashes.none()
    }

    /** Attack: the address sent untrimmed, or a blank one handed to the engine. */
    @Test
    fun connectSendsTheAddressTrimmedAndABlankOneAsksNothing() {
        val b = ServerBed(FakeScene.SIGN_IN_SERVER)
        val s = b.server()
        b.row<IphoneRow.Press>(b.screens.rows, connect).tap.press(mapOf(address to "  https://vault.example.com \t"))
        assertEquals(listOf(s to "https://vault.example.com"), b.api.ownAsked, "the address, trimmed, with the screen on show")
        assertTrue(b.api.publicAsked.isEmpty(), "the public instance not asked")
        b.crashes.none()

        for (typed in listOf("", "   ")) {
            val e = ServerBed(FakeScene.SIGN_IN_SERVER)
            val before = e.api.snapshot.entry
            e.row<IphoneRow.Press>(e.screens.rows, connect).tap.press(mapOf(address to typed))
            assertTrue(e.api.ownAsked.isEmpty(), "'$typed': the engine is asked nothing")
            assertTrue(e.faulty.asked.none { it.startsWith("choose") }, "'$typed': no choice asked")
            assertSame(before, e.api.snapshot.entry, "'$typed': the screen stays")
            val after = e.row<IphoneRow.Press>(e.screens.rows, connect)
            assertFalse(after.busy, "'$typed': connect is not left busy")
            assertTrue(after.enabled, "'$typed': connect can be pressed again")
            e.crashes.none()
        }
    }

    /** Attack: a press or the back drawn enabled while the engine is busy, or a tap kept from before the busy acts. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        for (id in listOf(public, connect, back)) {
            val b = ServerBed(FakeScene.SIGN_IN_SERVER)
            val kept = b.all(b.screens.rows).single { it.id == id }
            holdBusy(b)
            val busy = b.screens.rows
            val presses = b.all(busy).filterIsInstance<IphoneRow.Press>()
            assertEquals(listOf(public, connect), presses.map { it.id }, "the bed: both presses drawn")
            for (p in presses) assertFalse(p.enabled, "${p.id}: disabled while busy")
            assertFalse(b.row<IphoneRow.Back>(busy, back).enabled, "the back: disabled while busy")
            val before = b.api.snapshot.entry
            when (kept) {
                is IphoneRow.Press -> kept.tap.press(mapOf(address to "https://vault.example.com"))
                is IphoneRow.Back -> kept.tap.press(emptyMap())
                else -> error("$id is not a tap")
            }
            assertSame(before, b.api.snapshot.entry, "$id: a tap kept from before the busy leaves the screen on show")
            assertTrue(b.api.publicAsked.isEmpty() && b.api.ownAsked.isEmpty(), "$id: no server asked")
            b.crashes.none()
        }
    }

    /** Attack: a tap kept from the server choice acts once another screen is on show. */
    @Test
    fun aKeptTapDoesNothingOnAnotherScreen() {
        for (id in listOf(public, connect)) {
            val b = ServerBed(FakeScene.SIGN_IN_SERVER)
            val kept = b.row<IphoneRow.Press>(b.screens.rows, id)
            b.screens.actions.back()
            b.seen()
            val choice = assertIs<EntryScreen.SignInChoice>(b.api.snapshot.entry, "the bed: the sign-in choice is on show")
            kept.tap.press(mapOf(address to "https://vault.example.com"))
            assertSame(choice, b.api.snapshot.entry, "$id: the sign-in choice stays")
            assertTrue(b.api.publicAsked.isEmpty() && b.api.ownAsked.isEmpty(), "$id: no server asked")
            b.crashes.none()
        }
    }

    /** Attack: the two purposes drawn differently, the not-drawn line left on the screen, or the screens drawn before changed. */
    @Test
    fun bothPurposesDrawTheSameRowsAndTheOtherScreensKeepTheirs() {
        for (scene in listOf(FakeScene.FIRST_RUN, FakeScene.FIRST_RUN_NO_PUBLIC_INSTANCE)) {
            val asking = ServerBed(scene, ::toAskOperator)
            assertEquals(ServerPurpose.ASK_OPERATOR, asking.server().purpose, "$scene, the bed: a request for the operator's help")
            val signing = ServerBed(scene, ::toSignIn)
            assertEquals(ServerPurpose.SIGN_IN, signing.server().purpose, "$scene, the bed: a sign-in")
            assertEquals(if (asking.server().offersPublicInstance) withPublic else withoutPublic, asking.ids(), "$scene: the operator's help")
            assertEquals(if (signing.server().offersPublicInstance) withPublic else withoutPublic, signing.ids(), "$scene: the sign-in")
            asking.crashes.none()
            signing.crashes.none()
        }
        val noPublic = ServerBed(FakeScene.FIRST_RUN_NO_PUBLIC_INSTANCE, ::toAskOperator).ids()
        assertEquals(noPublic, ServerBed(FakeScene.FIRST_RUN_NO_PUBLIC_INSTANCE, ::toSignIn).ids(), "the same ids for both purposes")

        val b = ServerBed(FakeScene.SIGN_IN_SERVER)
        assertTrue(b.ids().none { it.startsWith("notDrawn.") }, "no not-drawn line: ${b.ids()}")
        b.crashes.none()

        val before = mapOf(
            FakeScene.FIRST_RUN to listOf("firstRun.mark", "firstRun.invite", "firstRun.createAccount", "firstRun.ownServer", "firstRun.gap", "firstRun.signIn"),
            FakeScene.SIGN_IN_CHOICE to listOf("signInChoice.mark", "signInChoice.title", "signInChoice.link", "signInChoice.password", "signInChoice.forgot", "signInChoice.gap", "signInChoice.back"),
            FakeScene.FORGOT to listOf("forgot.mark", "forgot.title", "forgot.kit", "forgot.operator", "forgot.gap", "forgot.back"),
        )
        for ((scene, ids) in before) {
            val each = ServerBed(scene)
            assertEquals(ids, each.ids(), "$scene: as before")
            each.crashes.none()
        }
    }
}
