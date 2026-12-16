package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping each sign-in, each code and each back it is asked; a code may be held open, answered in
 * the fake's place (the code step then stays on show) or refused with a throw.
 */
private class CodeRecorder(val inner: FaultyEngine) : AppApi by inner {
    val passwords = ArrayList<Triple<EntryScreen.SignIn, String, String>>()
    val codes = ArrayList<Pair<EntryScreen.SignIn, String>>()
    var backs = 0
    var hold: CompletableDeferred<Unit>? = null
    var reply: SignInAnswer? = null
    var throwing = false

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun submitSignIn(screen: EntryScreen.SignIn, email: String, password: String): SignInAnswer {
            passwords += Triple(screen, email, password)
            return inner.entry.submitSignIn(screen, email, password)
        }

        override suspend fun submitSignInCode(screen: EntryScreen.SignIn, code: String): SignInAnswer {
            codes += screen to code
            hold?.await()
            if (throwing) throw IllegalStateException("the code could not be sent")
            return reply ?: inner.entry.submitSignInCode(screen, code)
        }

        override fun back(): Boolean {
            backs++
            return inner.entry.back()
        }
    }
}

/** The iPhone's model and screens over a sign-in whose account asks for the two-step code. */
private class CodeBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.SIGN_IN))
    val api = CodeRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    init {
        faulty.fake.script.publicInstance.addAccount(ACCOUNT, PASSWORD).twoStepCode = CODE
    }

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith("signIn.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun signIn(): EntryScreen.SignIn = assertIs(api.snapshot.entry, "the bed: a sign-in is on show")

    /** The address typed and the password sent on the password step: the code step is on show. */
    fun toCode() {
        // A text is typed into a row the phone has drawn: the list is read first.
        assertTrue(EMAIL in ids(), "the bed: the address is drawn")
        screens.typed(EMAIL, ADDRESS)
        assertEquals(ADDRESS, screens.form.echoed(EMAIL), "the bed: the address is typed")
        row<IphoneRow.Press>(SEND).tap.press(mapOf(EMAIL to ADDRESS, PASSWORD_ID to PASSWORD))
        seen()
        assertTrue(signIn().codeNeeded, "the bed: the code step is on show")
    }

    /** Spend the step's code: the answer keeps the code step on show. */
    fun spend() {
        api.reply = SignInAnswer.WRONG
        row<IphoneRow.Press>(CODE_SEND).tap.press(mapOf(CODE_ID to TYPED))
        seen()
        api.reply = null
        assertTrue(signIn().codeNeeded, "the bed: the code step stays")
        assertTrue(m.signInCodeSpent.value, "the bed: the code is spent")
    }

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    companion object {
        const val ACCOUNT = "ada@example.com"
        const val PASSWORD = "  correct horse  "
        const val CODE = "654321"
        const val ADDRESS = "  ada@example.com \t"
        const val TYPED = "  987123 \t"
        const val TITLE = "signIn.title"
        const val INSTANCE = "signIn.instance"
        const val ORIGIN = "signIn.origin"
        const val SELF_NAMED = "signIn.selfNamed"
        const val EMAIL = "signIn.email"
        const val PASSWORD_ID = "signIn.password"
        const val SEND = "signIn.send"
        const val CODE_ID = "signIn.code"
        const val CODE_SEND = "signIn.codeSend"
        const val SPENT = "signIn.codeSpent"
        const val START_AGAIN = "signIn.startAgain"
        const val GAP = "signIn.gap"
        const val BACK = "signIn.back"
    }
}

/**
 * The sign-in's two-step code drawn as rows on the same screen as the password: the phone's rows in its order, the code
 * sent trimmed once for the screen at the tap and forgotten at every answer, the spent step's way back, and no kept tap
 * of one step acting on another.
 */
class IphoneSignInCodeRowsTest {
    private fun head(screen: EntryScreen.SignIn): List<String> {
        val label = screen.prompt.instance
        return listOfNotNull(
            "signIn.mark",
            CodeBed.TITLE,
            CodeBed.INSTANCE.takeIf { label.name.isNotEmpty() },
            CodeBed.ORIGIN,
            CodeBed.SELF_NAMED.takeIf { label.selfNamed },
            CodeBed.EMAIL,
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

    /** Attack: a password asked again on the code step, a row out of the phone's order or twice, or the address lost. */
    @Test
    fun theCodeStepsRowsAreThePhonesInItsOrder() {
        val b = CodeBed()
        val keyBefore = b.screens.rows.screenKey
        b.toCode()
        val screen = b.signIn()
        val l = b.screens.rows
        assertEquals(keyBefore, l.screenKey, "one key for both steps of the journey")
        val ids = b.ids(l)
        assertEquals(head(screen) + listOf(CodeBed.CODE_ID, CodeBed.CODE_SEND, CodeBed.GAP, CodeBed.BACK), ids, "the phone's rows in its order")
        assertEquals(ids.toSet().size, ids.size, "no id twice: $ids")
        assertFalse(CodeBed.PASSWORD_ID in ids, "no password input")
        assertFalse(CodeBed.SEND in ids, "not the password's send")

        assertEquals(CodeBed.ADDRESS, b.screens.form.echoed(CodeBed.EMAIL), "the address typed stays")
        assertEquals(
            IphoneText.of(screen.prompt.titleFor(CodeBed.ADDRESS.trim())).shown(),
            b.row<IphoneRow.Title>(CodeBed.TITLE, l).text.shown(),
            "the title follows the address",
        )
        val e = b.row<IphoneRow.Input>(CodeBed.EMAIL, l)
        assertEquals(IphoneInputKind.USERNAME, e.kind, "the address: a sign-in's email")
        assertTrue(e.echo, "the address: echoed")
        assertEquals(CodeBed.CODE_ID, e.returnKey, "the address's return key moves to the code")
        val c = b.row<IphoneRow.Input>(CodeBed.CODE_ID, l)
        assertEquals(IphonePlaceholder.TWO_STEP_CODE_FIELD, assertIs<IphoneText.Ph>(c.label, "the code's label").placeholder, "the code's words")
        assertEquals(IphoneInputKind.ONE_TIME_CODE, c.kind, "the code's kind")
        assertTrue(c.mono, "the code: monospaced")
        assertFalse(c.echo, "the code: never echoed")
        assertFalse(c.eye, "the code: no eye")
        assertEquals(CodeBed.CODE_SEND, c.returnKey, "the code's return key presses its send")
        val s = b.row<IphoneRow.Press>(CodeBed.CODE_SEND, l)
        assertSharedSignIn(s.label, "the send")
        assertEquals(IphonePressStyle.MAIN, s.style, "the send: the main button")
        assertEquals(listOf(CodeBed.CODE_ID), s.sends, "the send: the code alone")
        assertTrue(s.enabled, "the send: enabled")
        assertFalse(s.busy, "the send: not busy")
        assertTrue(b.row<IphoneRow.Back>(CodeBed.BACK, l).enabled, "the back: enabled")
        b.crashes.none()
    }

    /** Attack: the code untrimmed, another screen sent, a doubled tap asking twice, a send while busy, or a blank code asking. */
    @Test
    fun theSendAsksOnceWithTheCodeTrimmed() {
        val b = CodeBed()
        b.toCode()
        val screen = b.signIn()
        b.api.hold = CompletableDeferred()
        b.api.reply = SignInAnswer.WRONG
        val kept = b.row<IphoneRow.Press>(CodeBed.CODE_SEND)
        kept.tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        kept.tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        b.row<IphoneRow.Press>(CodeBed.CODE_SEND).tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        assertNotNull(b.api.hold).complete(Unit)
        val one = b.api.codes.single()
        assertSame(screen, one.first, "the screen on show")
        assertEquals(CodeBed.TYPED.trim(), one.second, "the code, trimmed")
        b.crashes.none()

        val busy = CodeBed()
        busy.toCode()
        val before = busy.row<IphoneRow.Press>(CodeBed.CODE_SEND)
        busy.holdBusy()
        val drawn = busy.row<IphoneRow.Press>(CodeBed.CODE_SEND)
        assertFalse(drawn.enabled, "the send: disabled while busy")
        assertTrue(drawn.busy, "the send: drawn busy")
        before.tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        drawn.tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        assertTrue(busy.api.codes.isEmpty(), "busy: nothing sent")
        busy.crashes.none()

        for (blank in listOf("   \t ", "")) {
            val n = CodeBed()
            n.toCode()
            n.row<IphoneRow.Press>(CodeBed.CODE_SEND).tap.press(mapOf(CodeBed.CODE_ID to blank))
            n.seen()
            assertTrue(n.api.codes.isEmpty(), "'$blank': the engine is asked nothing")
            assertFalse(n.api.snapshot.busy, "'$blank': the engine is not busy")
            assertFalse(n.screens.form.running(CodeBed.CODE_SEND), "'$blank': no send under way")
            val after = n.row<IphoneRow.Press>(CodeBed.CODE_SEND)
            assertTrue(after.enabled && !after.busy, "'$blank': the send stays free")
            assertFalse(n.m.signInCodeSpent.value, "'$blank': the code is not spent")
            n.crashes.none()
        }
    }

    /** Attack: the code echoed, kept, in a row, or left standing after an answer, a throw or a screen left meanwhile. */
    @Test
    fun theCodeIsKeptNowhereAndForgottenAtEveryAnswer() {
        val marker = CodeBed.TYPED.trim()
        fun none(b: CodeBed, when_: String) {
            val texts = b.all().flatMap { words(it) }
            assertTrue(texts.none { it.contains(marker) }, "$when_: in no row: $texts")
            assertEquals("", b.screens.form.echoed(CodeBed.CODE_ID), "$when_: not echoed")
            assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "$when_: kept nowhere")
        }
        for (answer in listOf("the fake's refusal", "kept on the code step", "a throw")) {
            val b = CodeBed()
            b.toCode()
            if (answer == "kept on the code step") b.api.reply = SignInAnswer.WRONG
            if (answer == "a throw") b.api.throwing = true
            b.screens.typed(CodeBed.CODE_ID, CodeBed.TYPED)
            none(b, "$answer, typed")
            assertEquals(CodeBed.ADDRESS, b.screens.form.echoed(CodeBed.EMAIL), "$answer: the address before the send")
            val reset = b.screens.form.resetOf(CodeBed.CODE_ID)
            b.row<IphoneRow.Press>(CodeBed.CODE_SEND).tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
            b.seen()
            assertEquals(1, b.api.codes.size, "$answer: asked once")
            assertEquals(reset + 1, b.screens.form.resetOf(CodeBed.CODE_ID), "$answer: the code is forgotten")
            assertFalse(b.screens.form.running(CodeBed.CODE_SEND), "$answer: the send is over")
            assertEquals(CodeBed.ADDRESS, b.screens.form.echoed(CodeBed.EMAIL), "$answer: the address stays")
            none(b, "$answer, answered")
            b.crashes.none()
        }

        val left = CodeBed()
        left.toCode()
        val key = left.screens.rows.screenKey
        left.api.hold = CompletableDeferred()
        left.api.reply = SignInAnswer.WRONG
        left.screens.typed(CodeBed.CODE_ID, CodeBed.TYPED)
        left.row<IphoneRow.Press>(CodeBed.CODE_SEND).tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        left.screens.actions.back()
        left.seen()
        assertNotEquals(key, left.screens.rows.screenKey, "the bed: the screen was left")
        assertNotNull(left.api.hold).complete(Unit)
        left.seen()
        assertEquals(1, left.api.codes.size, "left: asked once")
        none(left, "left while under way")
        assertFalse(left.screens.form.running(CodeBed.CODE_SEND), "left: the send is over")
        left.crashes.none()
    }

    /** Attack: a code asked on a spent step, the way back missing, offered while busy, drawn busy, or calling back twice. */
    @Test
    fun theSpentStepOffersTheWayBackInstead() {
        val b = CodeBed()
        b.toCode()
        val keptSend = b.row<IphoneRow.Press>(CodeBed.CODE_SEND)
        b.spend()
        val l = b.screens.rows
        val ids = b.ids(l)
        assertEquals(head(b.signIn()) + listOf(CodeBed.SPENT, CodeBed.START_AGAIN, CodeBed.GAP, CodeBed.BACK), ids, "the spent step's rows")
        assertFalse(CodeBed.CODE_ID in ids || CodeBed.CODE_SEND in ids, "no code and no send: $ids")
        assertEquals(
            IphonePlaceholder.SIGN_IN_CODE_STEP_SPENT,
            assertIs<IphoneText.Ph>(b.row<IphoneRow.Line>(CodeBed.SPENT, l).text, "the spent line").placeholder,
            "the spent line's words",
        )
        assertNotEquals(CodeBed.CODE_ID, b.row<IphoneRow.Input>(CodeBed.EMAIL, l).returnKey, "the address moves to no code")
        val again = b.row<IphoneRow.Press>(CodeBed.START_AGAIN, l)
        assertEquals(IphonePlaceholder.SIGN_IN_START_AGAIN, assertIs<IphoneText.Ph>(again.label, "the press's label").placeholder, "the press's words")
        assertTrue(again.enabled, "start again: enabled")
        assertFalse(again.busy, "start again: not busy")

        keptSend.tap.press(mapOf(CodeBed.CODE_ID to "112233"))
        assertEquals(1, b.api.codes.size, "a send kept from before: nothing asked")

        val backsBefore = b.api.backs
        again.tap.press(emptyMap())
        again.tap.press(emptyMap())
        b.seen()
        assertEquals(backsBefore + 1, b.api.backs, "start again: back once")
        b.crashes.none()

        val busy = CodeBed()
        busy.toCode()
        busy.spend()
        val keptAgain = busy.row<IphoneRow.Press>(CodeBed.START_AGAIN)
        busy.holdBusy()
        val drawn = busy.row<IphoneRow.Press>(CodeBed.START_AGAIN)
        assertFalse(drawn.enabled, "start again: disabled while busy")
        assertFalse(drawn.busy, "start again: never drawn busy")
        val backs = busy.api.backs
        keptAgain.tap.press(emptyMap())
        drawn.tap.press(emptyMap())
        assertEquals(backs, busy.api.backs, "busy: no back")
        busy.crashes.none()
    }

    /** Attack: the password's send, kept, acting on the code step with the texts typed there. */
    @Test
    fun aPasswordSendKeptAsksNothingOnTheCodeStep() {
        val b = CodeBed()
        b.screens.typed(CodeBed.EMAIL, CodeBed.ADDRESS)
        val kept = b.row<IphoneRow.Press>(CodeBed.SEND)
        b.toCode()
        assertEquals(1, b.api.passwords.size, "the bed: the password was sent once")
        kept.tap.press(mapOf(CodeBed.EMAIL to CodeBed.ADDRESS, CodeBed.PASSWORD_ID to CodeBed.PASSWORD))
        kept.tap.press(mapOf(CodeBed.EMAIL to CodeBed.ADDRESS, CodeBed.PASSWORD_ID to CodeBed.PASSWORD, CodeBed.CODE_ID to CodeBed.TYPED))
        assertEquals(1, b.api.passwords.size, "no password asked")
        assertTrue(b.api.codes.isEmpty(), "no code asked")
        assertTrue(b.signIn().codeNeeded, "the code step stays")
        b.crashes.none()
    }

    /** Attack: a code send kept from the code step acting on the password step again, or on another journey's sign-in. */
    @Test
    fun aCodeSendKeptAsksNothingOnAnotherStepOrJourney() {
        val b = CodeBed()
        b.toCode()
        val kept = b.row<IphoneRow.Press>(CodeBed.CODE_SEND)
        b.row<IphoneRow.Press>(CodeBed.CODE_SEND).tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        b.seen()
        assertFalse(b.signIn().codeNeeded, "the bed: the password step is on show again")
        assertEquals(1, b.api.codes.size, "the bed: one code asked")
        kept.tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        kept.tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED, CodeBed.EMAIL to CodeBed.ADDRESS, CodeBed.PASSWORD_ID to CodeBed.PASSWORD))
        assertEquals(1, b.api.codes.size, "the password step: no code asked")
        assertEquals(1, b.api.passwords.size, "the password step: no password asked")
        b.crashes.none()

        val o = CodeBed()
        o.toCode()
        val keptOther = o.row<IphoneRow.Press>(CodeBed.CODE_SEND)
        val key = o.screens.rows.screenKey
        o.screens.actions.back()
        o.seen()
        val server = assertIs<EntryScreen.SignInServer>(o.api.snapshot.entry, "the bed: the server's choice")
        o.screens.actions.choosePublicInstance(server) {}
        o.seen()
        o.toCode()
        assertNotEquals(key, o.screens.rows.screenKey, "the bed: another journey")
        keptOther.tap.press(mapOf(CodeBed.CODE_ID to CodeBed.TYPED))
        assertTrue(o.api.codes.isEmpty(), "another journey: no code asked")
        o.crashes.none()
    }

    /** Attack: a scene whose rows cannot be built, or the password step's rows changed. */
    @Test
    fun everySceneBuildsAndThePasswordStepIsAsBefore() {
        for (scene in FakeScene.entries) {
            val crashes = Crashes()
            val api = fake(scene)
            val m = model(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            val rows = screens.rows
            assertTrue(rows.rows.isNotEmpty(), "$scene: a list")
            crashes.none()
        }

        val b = CodeBed()
        val screen = b.signIn()
        assertFalse(screen.codeNeeded, "the bed: the password step")
        assertEquals(
            head(screen) + listOf(CodeBed.PASSWORD_ID, CodeBed.SEND, CodeBed.GAP, CodeBed.BACK),
            b.ids(),
            "the password step as before",
        )
        assertEquals(CodeBed.PASSWORD_ID, b.row<IphoneRow.Input>(CodeBed.EMAIL).returnKey, "the address still moves to the password")
        b.crashes.none()
    }
}
