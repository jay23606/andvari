package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A press that signs in is drawn with the shared code's own Sign in line ([CopyKey.SERVER_SIGN_IN]), exactly its
 * words, as plain words and with no placeholder's mark.
 */
internal fun assertSharedSignIn(label: IphoneText, what: String) {
    assertIs<IphoneText.Plain>(IphoneText.of(CopyKey.SERVER_SIGN_IN), "$what: the shared line has its words")
    assertIs<IphoneText.Plain>(label, "$what: words, not a placeholder")
    assertEquals(CopyKey.SERVER_SIGN_IN.english, label.shown(), "$what: exactly the shared code's words")
    assertEquals(IphoneText.of(CopyKey.SERVER_SIGN_IN).shown(), label.shown(), "$what: the shared code's line")
    assertFalse(label.shown().contains('⟦') || label.shown().contains('⟧'), "$what: no placeholder's mark")
}

/** The engine's fake, keeping each sign-in it is asked; it may hold the call open, or answer in the fake's place. */
private class SignInRecorder(val inner: FaultyEngine) : AppApi by inner {
    val asked = ArrayList<Triple<EntryScreen.SignIn, String, String>>()
    var hold: CompletableDeferred<Unit>? = null
    var reply: SignInAnswer? = null

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun submitSignIn(screen: EntryScreen.SignIn, email: String, password: String): SignInAnswer {
            asked += Triple(screen, email, password)
            hold?.await()
            return reply ?: inner.entry.submitSignIn(screen, email, password)
        }
    }
}

/** The iPhone's model and screens over [scene]. */
private class SignInBed(scene: FakeScene = FakeScene.SIGN_IN) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = SignInRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }

    inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun signIn(): EntryScreen.SignIn = assertIs(api.snapshot.entry, "the bed: the sign-in is on show")
}

/**
 * The password screen of a sign-in drawn as rows while no code is needed: the phone's rows in its order, the title that
 * follows the typed address, the address sent trimmed and the password as typed, the password forgotten at the answer,
 * nothing pressable while the engine is busy, and the password in no row.
 */
class IphoneSignInRowsTest {
    private val title = "signIn.title"
    private val instance = "signIn.instance"
    private val origin = "signIn.origin"
    private val selfNamed = "signIn.selfNamed"
    private val email = "signIn.email"
    private val password = "signIn.password"
    private val send = "signIn.send"
    private val gap = "signIn.gap"
    private val back = "signIn.back"

    private val secret = "  correct horse  "
    private val address = "  ada@example.com \t"

    private val breakMark: Char = Char(0x200B)

    private fun expectedIds(screen: EntryScreen.SignIn): List<String> {
        val label = screen.prompt.instance
        return listOfNotNull(
            "signIn.mark",
            title,
            instance.takeIf { label.name.isNotEmpty() },
            origin,
            selfNamed.takeIf { label.selfNamed },
            email,
            password,
            send,
            gap,
            back,
        )
    }

    /** Every text a row carries, its id too, as shown. */
    private fun words(r: IphoneRow): List<String> = listOf(r.id) + when (r) {
        is IphoneRow.Title -> listOf(r.text.shown())
        is IphoneRow.Line -> listOf(r.text.shown())
        is IphoneRow.Notice -> listOf(r.text.shown())
        is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
        is IphoneRow.Back -> listOf(r.label.shown())
        is IphoneRow.Input -> listOf(r.label.shown())
        else -> emptyList()
    }

    private fun holdBusy(b: SignInBed) {
        b.faulty.fake.script.holdNext()
        b.crashes.scope.launch { b.faulty.fake.openAppLink("andvari://held") }
        assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
    }

    /** Attack: the phone's own sign-in line kept beside the shared code's, so a press could still draw it. */
    @Test
    fun thePhoneHasNoSignInLineOfItsOwn() {
        assertTrue(IphonePlaceholder.entries.none { it.name == "SIGN_IN_BUTTON" }, "no entry of that name")
    }

    /** Attack: a row missing or out of the phone's order, the title not following the typed address, or the instance unnamed. */
    @Test
    fun theRowsAreThePhonesInItsOrderAndTheTitleFollowsTheAddress() {
        val b = SignInBed()
        val screen = b.signIn()
        assertFalse(screen.codeNeeded, "the bed: no code is needed")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "the screen's key")
        assertFalse(l.backRefused, "the screen can be left")
        assertEquals(expectedIds(screen), b.ids(l), "the phone's rows in its order")

        val label = screen.prompt.instance
        assertEquals(IphoneText.of(CopyKey.SIGN_IN_PASSWORD).shown(), b.row<IphoneRow.Title>(l, title).text.shown(), "the plain title before an address")
        if (label.name.isNotEmpty()) assertEquals(label.name, b.row<IphoneRow.Line>(l, instance).text.shown(), "the instance's name, as it is")
        val o = b.row<IphoneRow.Line>(l, origin)
        assertEquals(IphoneLineLook.MONO, o.look, "the origin: monospaced")
        assertEquals(label.origin, o.text.shown().filter { it != breakMark }, "the origin, with break marks only")

        val e = b.row<IphoneRow.Input>(l, email)
        assertEquals(IphonePlaceholder.EMAIL_FIELD, assertIs<IphoneText.Ph>(e.label, "the email field's label").placeholder, "the email field's words")
        assertEquals(IphoneInputKind.USERNAME, e.kind, "the address: a sign-in's email")
        assertTrue(e.echo, "the address: echoed")
        assertEquals(password, e.returnKey, "the address's return key moves to the password")
        val p = b.row<IphoneRow.Input>(l, password)
        assertEquals(IphonePlaceholder.PASSWORD_FIELD, assertIs<IphoneText.Ph>(p.label, "the password field's label").placeholder, "the password field's words")
        assertEquals(IphoneInputKind.MASTER_PASSWORD, p.kind, "the password's kind")
        assertTrue(p.eye, "the password: the eye")
        assertFalse(p.strength, "the password: no strength")
        assertFalse(p.echo, "the password: never echoed")
        assertEquals(send, p.returnKey, "the password's return key presses the send")
        val s = b.row<IphoneRow.Press>(l, send)
        assertSharedSignIn(s.label, "the send")
        assertEquals(IphonePressStyle.MAIN, s.style, "the send: the main button")
        assertEquals(listOf(email, password), s.sends, "the send: both inputs")
        assertTrue(s.enabled, "the send: enabled")
        assertFalse(s.busy, "the send: not busy")
        assertTrue(b.row<IphoneRow.Back>(l, back).enabled, "the back: enabled")

        b.screens.typed(email, address)
        val typed = b.row<IphoneRow.Title>(b.screens.rows, title).text.shown()
        assertEquals(IphoneText.of(screen.prompt.titleFor(address.trim())).shown(), typed, "the prompt's title for the trimmed address")
        b.screens.typed(email, "   ")
        assertEquals(IphoneText.of(CopyKey.SIGN_IN_PASSWORD).shown(), b.row<IphoneRow.Title>(b.screens.rows, title).text.shown(), "a blank address: the plain title")
        b.crashes.none()
    }

    /** Attack: the password trimmed, the address untrimmed, another screen sent, or a doubled tap asking twice. */
    @Test
    fun theSendAsksOnceWithTheAddressTrimmedAndThePasswordAsTyped() {
        val b = SignInBed()
        val screen = b.signIn()
        b.api.hold = CompletableDeferred()
        b.api.reply = SignInAnswer.WRONG
        val kept = b.row<IphoneRow.Press>(b.screens.rows, send)
        kept.tap.press(mapOf(email to address, password to secret))
        kept.tap.press(mapOf(email to address, password to secret))
        assertNotNull(b.api.hold).complete(Unit)
        val one = b.api.asked.single()
        assertSame(screen, one.first, "the screen on show")
        assertEquals("ada@example.com", one.second, "the address, trimmed")
        assertEquals(secret, one.third, "the password exactly as typed")
        b.crashes.none()
    }

    /** Attack: an answer that leaves the password standing, or one that forgets the address. */
    @Test
    fun theAnswerForgetsThePasswordAndKeepsTheAddress() {
        for (reply in listOf(SignInAnswer.WRONG, SignInAnswer.UNREACHABLE, null)) {
            val b = SignInBed()
            if (reply == null) b.faulty.fake.script.publicInstance.addAccount("ada@example.com", secret)
            b.api.reply = reply
            val l = b.screens.rows
            val pBefore = b.row<IphoneRow.Input>(l, password).reset
            val eBefore = b.row<IphoneRow.Input>(l, email).reset
            b.screens.typed(email, address)
            b.row<IphoneRow.Press>(b.screens.rows, send).tap.press(mapOf(email to address, password to secret))
            assertEquals(1, b.api.asked.size, "$reply: asked once")
            assertEquals(pBefore + 1, b.screens.form.resetOf(password), "$reply: the password is forgotten")
            assertEquals(eBefore, b.screens.form.resetOf(email), "$reply: the address is not")
            assertEquals(address, b.screens.form.echoed(email), "$reply: the typed address stays")
            if (reply == null) {
                b.seen()
                assertFalse(b.api.snapshot.entry is EntryScreen.SignIn, "the bed: the journey moved on")
            } else {
                val after = b.screens.rows
                assertEquals(pBefore + 1, b.row<IphoneRow.Input>(after, password).reset, "$reply: the password's row is reset")
                assertEquals(eBefore, b.row<IphoneRow.Input>(after, email).reset, "$reply: the address's row is not")
            }
            b.crashes.none()
        }
    }

    /** Attack: the send or the back drawn enabled while the engine is busy, or a kept tap acting there or on another screen. */
    @Test
    fun nothingActsWhileBusyNorOnAnotherScreen() {
        for (id in listOf(send, back)) {
            val b = SignInBed()
            val kept = b.all(b.screens.rows).single { it.id == id }
            holdBusy(b)
            val busy = b.screens.rows
            val s = b.row<IphoneRow.Press>(busy, send)
            assertFalse(s.enabled, "the send: disabled while busy")
            assertTrue(s.busy, "the send: drawn busy")
            assertFalse(b.row<IphoneRow.Back>(busy, back).enabled, "the back: disabled while busy")
            val before = b.api.snapshot.entry
            when (kept) {
                is IphoneRow.Press -> kept.tap.press(mapOf(email to address, password to secret))
                is IphoneRow.Back -> kept.tap.press(emptyMap())
                else -> error("$id is not a tap")
            }
            assertSame(before, b.api.snapshot.entry, "$id: the screen stays")
            assertTrue(b.api.asked.isEmpty(), "$id: nothing asked")
            b.crashes.none()
        }

        val n = SignInBed()
        val kept = n.row<IphoneRow.Press>(n.screens.rows, send)
        n.screens.actions.back()
        n.seen()
        val other = n.api.snapshot.entry
        assertFalse(other is EntryScreen.SignIn, "the bed: another screen is on show")
        kept.tap.press(mapOf(email to address, password to secret))
        assertSame(other, n.api.snapshot.entry, "the other screen stays")
        assertTrue(n.api.asked.isEmpty(), "nothing asked")
        n.crashes.none()
    }

    /** Attack: the password shown in a row, an id, the title or the said line, or echoed. */
    @Test
    fun thePasswordIsInNoRow() {
        val b = SignInBed()
        val marker = "correct horse"
        fun none(when_: String) {
            val texts = b.all(b.screens.rows).flatMap { words(it) }
            assertTrue(texts.none { it.contains(marker) }, "$when_: in no row: $texts")
            assertEquals("", b.screens.form.echoed(password), "$when_: not echoed")
            assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "$when_: kept nowhere")
            assertFalse(b.m.said.value?.let { s -> IphoneSentences.said(s)?.shown() }.orEmpty().contains(marker), "$when_: not said")
        }
        b.screens.typed(email, address)
        b.screens.typed(password, secret)
        none("before the send")
        b.api.reply = SignInAnswer.WRONG
        b.row<IphoneRow.Press>(b.screens.rows, send).tap.press(mapOf(email to address, password to secret))
        b.seen()
        assertEquals(1, b.api.asked.size, "the bed: the send was asked")
        none("after the send")
        b.crashes.none()
    }

    /** A password of spaces only is a password: it is sent exactly as typed, once; an empty one asks nothing. */
    @Test
    fun aPasswordOfSpacesOnlyIsSentAsTyped() {
        val none = SignInBed()
        none.row<IphoneRow.Press>(none.screens.rows, send).tap.press(mapOf(email to address, password to ""))
        assertTrue(none.api.asked.isEmpty(), "an empty password: the engine is asked nothing")
        none.crashes.none()

        val b = SignInBed()
        b.row<IphoneRow.Press>(b.screens.rows, send).tap.press(mapOf(email to address, password to "   "))
        val one = b.api.asked.single()
        assertEquals("   ", one.third, "the password of spaces, exactly as typed")
        b.crashes.none()
    }

    /** Attack: the screens drawn before changed. */
    @Test
    fun theOtherScreensKeepTheirs() {
        val before = mapOf(
            FakeScene.FIRST_RUN to listOf("firstRun.mark", "firstRun.invite", "firstRun.createAccount", "firstRun.ownServer", "firstRun.gap", "firstRun.signIn"),
            FakeScene.SIGN_IN_CHOICE to listOf("signInChoice.mark", "signInChoice.title", "signInChoice.link", "signInChoice.password", "signInChoice.forgot", "signInChoice.gap", "signInChoice.back"),
            FakeScene.FORGOT to listOf("forgot.mark", "forgot.title", "forgot.kit", "forgot.operator", "forgot.gap", "forgot.back"),
            FakeScene.SIGN_IN_SERVER to listOf(
                "signInServer.mark", "signInServer.title", "signInServer.public", "signInServer.publicGap", "signInServer.own", "signInServer.address",
                "signInServer.connect", "signInServer.gap", "signInServer.back",
            ),
        )
        for ((scene, expected) in before) {
            val each = SignInBed(scene)
            assertEquals(expected, each.ids(), "$scene: as before")
            each.crashes.none()
        }
    }
}
