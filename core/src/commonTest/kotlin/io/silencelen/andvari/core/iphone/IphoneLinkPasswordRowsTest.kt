package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, keeping each password, code and start over it is asked; it may hold a call open or answer in the fake's place. */
private class LinkPasswordRecorder(val inner: FaultyEngine) : AppApi by inner {
    val passwords = ArrayList<Pair<EntryScreen.LinkDevicePassword, String>>()
    val codes = ArrayList<Pair<EntryScreen.LinkDevicePassword, String>>()
    var startedOver = 0
    var hold: CompletableDeferred<Unit>? = null
    var reply: LinkPasswordResult? = null
    var fault = false

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun submitLinkPassword(screen: EntryScreen.LinkDevicePassword, password: String): LinkPasswordResult {
            passwords += screen to password
            hold?.await()
            if (fault) throw IllegalStateException("the engine call failed")
            return reply ?: inner.entry.submitLinkPassword(screen, password)
        }

        override suspend fun submitLinkCode(screen: EntryScreen.LinkDevicePassword, code: String): LinkPasswordResult {
            codes += screen to code
            hold?.await()
            return reply ?: inner.entry.submitLinkCode(screen, code)
        }

        override fun startOver() {
            startedOver++
            inner.entry.startOver()
        }
    }
}

/** The iPhone's model and screens over the app that asks for the master password of the account being linked. */
private class LinkPasswordBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.LINK_DEVICE_PASSWORD))
    val api = LinkPasswordRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.LinkDevicePassword = assertIs(api.snapshot.entry, "the bed: the password step is on show")

    /** The account being linked: the one the scene added last. */
    fun account(): FakeAccount = faulty.fake.script.publicInstance.accounts.values.last()

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The code step, reached through the engine itself with the right password, not through the screen's press. */
    fun toCode(): EntryScreen.LinkDevicePassword {
        account().twoStepCode = CODE
        val on = shown()
        crashes.scope.launch { faulty.fake.entry.submitLinkPassword(on, FakeScenes.PASSWORD) }
        seen()
        val now = shown()
        assertTrue(now.codeNeeded, "the bed: the code step")
        return now
    }

    /** The first screen, the link given up by the engine itself. */
    fun firstRun(): EntryScreen.FirstRun {
        faulty.fake.entry.startOver()
        seen()
        return assertIs(api.snapshot.entry, "the bed: the first screen")
    }

    companion object {
        const val PREFIX = "linkPassword."
        const val TITLE = "linkPassword.title"
        const val INSTANCE = "linkPassword.instance"
        const val ORIGIN = "linkPassword.origin"
        const val SELF_NAMED = "linkPassword.selfNamed"
        const val PASSWORD_FIELD = "linkPassword.password"
        const val SEND = "linkPassword.send"
        const val CODE_FIELD = "linkPassword.code"
        const val CODE_SEND = "linkPassword.codeSend"
        const val START_OVER = "linkPassword.startOver"
        const val CODE = "654321"
    }
}

/**
 * The master-password step of a device link drawn as rows: the head as the phone names the account and its server, the
 * password or the code with its send, the quiet start over and no way back; each secret sent once and let go at the
 * answer, the password never sent again with the code, and nothing pressable while the engine is busy.
 */
class IphoneLinkPasswordRowsTest {
    private val secret = "  correct horse  "
    private val marker = "correct horse"
    private val typedCode = "  ${LinkPasswordBed.CODE} \t"

    /** Every text a row carries, its id too, as shown. */
    private fun words(r: IphoneRow): List<String> = listOf(r.id) + when (r) {
        is IphoneRow.Title -> listOf(r.text.shown())
        is IphoneRow.Line -> listOf(r.text.shown())
        is IphoneRow.Notice -> listOf(r.text.shown())
        is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
        is IphoneRow.Back -> listOf(r.label.shown())
        is IphoneRow.Input -> listOf(r.label.shown())
        is IphoneRow.Waiting -> listOf(r.text.shown())
        is IphoneRow.Code -> listOf(r.label.shown()) + r.groups
        else -> emptyList()
    }

    /** The head's ids for [screen]: the title, the address on its own line and the self-named mark where the prompt has a title, else the server. */
    private fun headIds(screen: EntryScreen.LinkDevicePassword): List<String> {
        val label = screen.prompt.instance
        return if (screen.prompt.title != null) {
            listOfNotNull("linkPassword.mark", LinkPasswordBed.TITLE, LinkPasswordBed.ORIGIN, LinkPasswordBed.SELF_NAMED.takeIf { label.selfNamed })
        } else {
            listOfNotNull("linkPassword.mark", LinkPasswordBed.INSTANCE.takeIf { label.name.isNotEmpty() }, LinkPasswordBed.ORIGIN, LinkPasswordBed.SELF_NAMED.takeIf { label.selfNamed })
        }
    }

    private fun stepIds(screen: EntryScreen.LinkDevicePassword): List<String> =
        headIds(screen) + (if (screen.codeNeeded) listOf(LinkPasswordBed.CODE_FIELD, LinkPasswordBed.CODE_SEND) else listOf(LinkPasswordBed.PASSWORD_FIELD, LinkPasswordBed.SEND)) +
            LinkPasswordBed.START_OVER

    /** The list of [b] read now: its key, no way back, its ids in the phone's order, its fields and presses as the sign-in's. */
    private fun checkList(b: LinkPasswordBed, what: String) {
        val screen = b.shown()
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "$what: the screen's key")
        assertTrue(l.backRefused, "$what: the system's way back does nothing")
        assertFalse(l.keepAwake, "$what: nothing kept awake")
        val all = b.all(l).map { it.id }
        assertEquals(all.size, all.toSet().size, "$what: no two rows share an id: $all")
        assertEquals(stepIds(screen), b.ids(l), "$what: the phone's order")
        assertTrue(b.all(l).none { it.id.endsWith(".back") || it is IphoneRow.Back }, "$what: no row of the way back: $all")
        checkHead(b, l, screen, what)
        if (!screen.codeNeeded) {
            val field = b.row<IphoneRow.Input>(LinkPasswordBed.PASSWORD_FIELD, l)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD).shown(), field.label.shown(), "$what: the field by its constant")
            assertEquals(IphoneInputKind.MASTER_PASSWORD, field.kind, "$what: a password field")
            assertFalse(field.echo, "$what: the password is never echoed")
            assertTrue(field.eye, "$what: with its eye")
            checkMain(b.row(LinkPasswordBed.SEND, l), listOf(LinkPasswordBed.PASSWORD_FIELD), what)
        } else {
            val field = b.row<IphoneRow.Input>(LinkPasswordBed.CODE_FIELD, l)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_CODE_FIELD).shown(), field.label.shown(), "$what: the field by its constant")
            assertEquals(IphoneInputKind.ONE_TIME_CODE, field.kind, "$what: a one-time-code field")
            assertFalse(field.echo, "$what: the code is never echoed")
            checkMain(b.row(LinkPasswordBed.CODE_SEND, l), listOf(LinkPasswordBed.CODE_FIELD), what)
        }
        val quiet = b.row<IphoneRow.Press>(LinkPasswordBed.START_OVER, l)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.START_OVER).shown(), quiet.label.shown(), "$what: start over by its constant")
        assertEquals(IphonePressStyle.QUIET, quiet.style, "$what: the quietest press")
        assertTrue(quiet.enabled, "$what: start over enabled")
        assertFalse(quiet.busy, "$what: start over never drawn busy")
        assertTrue(quiet.sends.isEmpty(), "$what: start over sends nothing typed")
    }

    private fun checkMain(press: IphoneRow.Press, sends: List<String>, what: String) {
        assertSharedSignIn(press.label, "$what: the send")
        assertEquals(IphonePressStyle.MAIN, press.style, "$what: the main press")
        assertTrue(press.enabled, "$what: enabled while the engine is not busy")
        assertFalse(press.busy, "$what: not drawn busy while the engine is not")
        assertEquals(sends, press.sends, "$what: what it sends")
        assertNull(press.under, "$what: no line under it")
    }

    private fun checkHead(b: LinkPasswordBed, l: IphoneRowList, screen: EntryScreen.LinkDevicePassword, what: String) {
        val label = screen.prompt.instance
        val title = screen.prompt.title
        if (title != null) {
            assertEquals(IphoneText.of(title).shown(), b.row<IphoneRow.Title>(LinkPasswordBed.TITLE, l).text.shown(), "$what: the prompt's title")
        } else {
            if (label.name.isNotEmpty()) assertEquals(label.name, b.row<IphoneRow.Line>(LinkPasswordBed.INSTANCE, l).text.shown(), "$what: the instance's name")
        }
        val origin = b.row<IphoneRow.Line>(LinkPasswordBed.ORIGIN, l)
        assertEquals(label.origin, origin.text.shown().filter { it != Char(0x200B) }, "$what: the origin")
        assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin monospaced")
        if (label.selfNamed) {
            val mark = b.row<IphoneRow.Line>(LinkPasswordBed.SELF_NAMED, l)
            assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), mark.text.shown(), "$what: the mark by its key")
        }
    }

    /** A list built for [b]'s form from a snapshot that shows [made] in place of the screen on show. */
    private fun listWith(b: LinkPasswordBed, made: EntryScreen.LinkDevicePassword): IphoneRowList {
        val s = b.api.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, made, null, null, s.instance, s.oldData, s.busy)
        return IphoneEntryRows.linkPassword(b.screens.form, b.screens.rows.screenKey, { snap }, b.screens.actions)
    }

    /** Attack: a row missing or out of the phone's order, an id twice, a way back, or a head other than the phone's. */
    @Test
    fun bothStepsInThePhonesOrderWithNoWayBack() {
        val b = LinkPasswordBed()
        assertFalse(b.shown().codeNeeded, "the bed: the password step")
        assertNotNull(b.shown().prompt.title, "the bed: the scene's prompt has a title")
        checkList(b, "the password step")
        b.toCode()
        checkList(b, "the code step")
        b.crashes.none()

        // The head of a prompt without a title, and of one with a title whose server names itself.
        val on = b.shown()
        val self = InstanceLabel("Home", "https://vault.example.org", on.prompt.instance.kind, true)
        val flow = assertNotNull(on.flow, "the bed: the screen's journey")
        for ((made, what) in listOf(
            EntryScreen.LinkDevicePassword(flow, MasterPasswordPrompt(null, self), false) to "no title",
            EntryScreen.LinkDevicePassword(flow, MasterPasswordPrompt(null, self), true) to "no title, the code",
            EntryScreen.LinkDevicePassword(flow, MasterPasswordPrompt(FakeScenes.EMAIL, self), false) to "a title, self-named",
        )) {
            val l = listWith(b, made)
            val ids = b.all(l).map { it.id }.filter { it.startsWith(LinkPasswordBed.PREFIX) }
            assertEquals(stepIds(made), ids, "$what: the phone's order")
            assertTrue(l.backRefused, "$what: the system's way back does nothing")
            checkHead(b, l, made, what)
        }
        b.crashes.none()
    }

    /** Attack: the password trimmed, sent twice on a double tap, for another screen, or sent while empty or busy. */
    @Test
    fun thePasswordGoesOnceExactlyAsTyped() {
        val b = LinkPasswordBed()
        val screen = b.shown()
        b.api.hold = CompletableDeferred()
        b.api.reply = LinkPasswordResult.WRONG
        val kept = b.row<IphoneRow.Press>(LinkPasswordBed.SEND)
        kept.tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to secret))
        kept.tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to secret))
        assertNotNull(b.api.hold).complete(Unit)
        b.seen()
        val one = b.api.passwords.single()
        assertSame(screen, one.first, "the screen on show")
        assertEquals(secret, one.second, "the password exactly as typed")
        assertTrue(b.api.codes.isEmpty(), "no code")
        b.crashes.none()

        val empty = LinkPasswordBed()
        empty.row<IphoneRow.Press>(LinkPasswordBed.SEND).tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to ""))
        empty.seen()
        assertTrue(empty.api.passwords.isEmpty(), "an empty password asks nothing")
        empty.crashes.none()

        val busy = LinkPasswordBed()
        val before = busy.row<IphoneRow.Press>(LinkPasswordBed.SEND)
        busy.holdBusy()
        val press = busy.row<IphoneRow.Press>(LinkPasswordBed.SEND)
        assertFalse(press.enabled, "disabled while busy")
        assertTrue(press.busy, "drawn busy")
        assertFalse(busy.row<IphoneRow.Press>(LinkPasswordBed.START_OVER).enabled, "start over disabled while busy")
        before.tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to secret))
        press.tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to secret))
        assertTrue(busy.api.passwords.isEmpty(), "nothing asked while busy")
        busy.crashes.none()
    }

    /** Attack: a wrong password left standing in the field or the form, or the password in a row's text or id. */
    @Test
    fun theAnswerLetsThePasswordGoAndItStandsInNoRow() {
        val b = LinkPasswordBed()
        fun none(when_: String) {
            val texts = b.all(b.screens.rows).flatMap { words(it) }
            assertTrue(texts.none { it.contains(marker) }, "$when_: in no row: $texts")
            assertEquals("", b.screens.form.echoed(LinkPasswordBed.PASSWORD_FIELD), "$when_: not echoed")
            assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "$when_: kept nowhere")
        }
        val reset = b.row<IphoneRow.Input>(LinkPasswordBed.PASSWORD_FIELD).reset
        b.screens.typed(LinkPasswordBed.PASSWORD_FIELD, secret)
        none("before the send")
        b.api.hold = CompletableDeferred()
        b.row<IphoneRow.Press>(LinkPasswordBed.SEND).tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to secret))
        none("while it is asked")
        assertNotNull(b.api.hold).complete(Unit)
        b.seen()
        assertEquals(1, b.api.passwords.size, "the bed: asked once")
        assertFalse(b.shown().codeNeeded, "the bed: a wrong password keeps the password step")
        assertEquals(reset + 1, b.screens.form.resetOf(LinkPasswordBed.PASSWORD_FIELD), "the password is let go")
        assertEquals(reset + 1, b.row<IphoneRow.Input>(LinkPasswordBed.PASSWORD_FIELD).reset, "the field is drawn empty")
        none("after the answer")
        b.crashes.none()
    }

    /** The password typed and sent once on a fresh bed, the engine answering as [arrange] sets it up; the field's reset count before the send comes back too. */
    private fun sendTypedOnce(arrange: (LinkPasswordBed) -> Unit): Pair<LinkPasswordBed, Int> {
        val b = LinkPasswordBed()
        arrange(b)
        val reset = b.screens.form.resetOf(LinkPasswordBed.PASSWORD_FIELD)
        b.screens.typed(LinkPasswordBed.PASSWORD_FIELD, secret)
        b.row<IphoneRow.Press>(LinkPasswordBed.SEND).tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to secret))
        b.seen()
        assertEquals(1, b.api.passwords.size, "the bed: asked once")
        return b to reset
    }

    /** Attack: a proof the engine refused leaving the password in the field or kept by the form. */
    @Test
    fun aRefusedProofLetsThePasswordGo() {
        val (b, reset) = sendTypedOnce { it.api.reply = LinkPasswordResult.PROOF_REFUSED }
        assertFalse(b.shown().codeNeeded, "the bed: the password step stays")
        assertEquals(reset + 1, b.screens.form.resetOf(LinkPasswordBed.PASSWORD_FIELD), "the password is let go")
        assertEquals(reset + 1, b.row<IphoneRow.Input>(LinkPasswordBed.PASSWORD_FIELD).reset, "the field is drawn empty")
        assertEquals("", b.screens.form.echoed(LinkPasswordBed.PASSWORD_FIELD), "not echoed")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "kept nowhere")
    }

    /** Attack: an engine call that throws leaving the password in the field or kept by the form. */
    @Test
    fun anEngineFaultLetsThePasswordGo() {
        val (b, reset) = sendTypedOnce { it.api.fault = true }
        assertEquals(reset + 1, b.screens.form.resetOf(LinkPasswordBed.PASSWORD_FIELD), "the password is let go")
        assertEquals("", b.screens.form.echoed(LinkPasswordBed.PASSWORD_FIELD), "not echoed")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "kept nowhere")
        val field = b.all().filterIsInstance<IphoneRow.Input>().singleOrNull { it.id == LinkPasswordBed.PASSWORD_FIELD }
        if (field != null) assertEquals(reset + 1, field.reset, "the field is drawn empty")
    }

    /** Attack: the answer that a code is needed leaving the password in the form. */
    @Test
    fun aCodeNeededLetsThePasswordGo() {
        val b = LinkPasswordBed()
        b.account().twoStepCode = LinkPasswordBed.CODE
        val reset = b.screens.form.resetOf(LinkPasswordBed.PASSWORD_FIELD)
        b.screens.typed(LinkPasswordBed.PASSWORD_FIELD, FakeScenes.PASSWORD)
        b.row<IphoneRow.Press>(LinkPasswordBed.SEND).tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to FakeScenes.PASSWORD))
        b.seen()
        assertTrue(b.shown().codeNeeded, "the bed: the code step")
        assertEquals(reset + 1, b.screens.form.resetOf(LinkPasswordBed.PASSWORD_FIELD), "the password is let go")
        assertEquals("", b.screens.form.echoed(LinkPasswordBed.PASSWORD_FIELD), "not echoed")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(FakeScenes.PASSWORD) }, "kept nowhere")
        assertTrue(b.all().none { it.id == LinkPasswordBed.PASSWORD_FIELD }, "no password field on the code step")
    }

    /** Attack: a server's name that holds a text looking like another address standing in for the real address, or the address cut or changed. */
    @Test
    fun theAddressHasItsOwnLineWhateverTheNameHolds() {
        val b = LinkPasswordBed()
        val on = b.shown()
        val flow = assertNotNull(on.flow, "the bed: the screen's journey")
        val name = "Bank (https://bank.example) " + "x".repeat(200)
        val real = "https://evil.example"
        for (selfNamed in listOf(false, true)) {
            val label = InstanceLabel(name, real, on.prompt.instance.kind, selfNamed)
            val made = EntryScreen.LinkDevicePassword(flow, MasterPasswordPrompt(FakeScenes.EMAIL, label), false)
            val l = listWith(b, made)
            val ids = b.all(l).map { it.id }.filter { it.startsWith(LinkPasswordBed.PREFIX) }
            assertEquals(stepIds(made), ids, "$selfNamed: the phone's order")
            assertEquals(listOf("linkPassword.mark", LinkPasswordBed.TITLE), ids.take(2), "$selfNamed: the Mark, then the title")
            assertEquals(LinkPasswordBed.ORIGIN, ids[2], "$selfNamed: the address right after the title")
            val origin = b.row<IphoneRow.Line>(LinkPasswordBed.ORIGIN, l)
            assertEquals(real, origin.text.shown().filter { it != Char(0x200B) }, "$selfNamed: the address and nothing else")
            assertEquals(IphoneLineLook.MONO, origin.look, "$selfNamed: monospaced")
        }
        b.crashes.none()
    }

    /** Attack: the code sent untrimmed, twice, while blank, not let go, or the password sent again with it. */
    @Test
    fun theCodeGoesOnceTrimmedAndThePasswordIsNotSentAgain() {
        val b = LinkPasswordBed()
        b.account().twoStepCode = LinkPasswordBed.CODE
        b.row<IphoneRow.Press>(LinkPasswordBed.SEND).tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to FakeScenes.PASSWORD))
        b.seen()
        val step = b.shown()
        assertTrue(step.codeNeeded, "the bed: the code step")
        assertEquals(1, b.api.passwords.size, "the bed: the password asked once")

        b.row<IphoneRow.Press>(LinkPasswordBed.CODE_SEND).tap.press(mapOf(LinkPasswordBed.CODE_FIELD to " \t "))
        b.seen()
        assertTrue(b.api.codes.isEmpty(), "a code blank once trimmed asks nothing")

        val reset = b.row<IphoneRow.Input>(LinkPasswordBed.CODE_FIELD).reset
        b.api.reply = LinkPasswordResult.CODE_REFUSED_LINK_STAYS
        b.api.hold = CompletableDeferred()
        val send = b.row<IphoneRow.Press>(LinkPasswordBed.CODE_SEND)
        send.tap.press(mapOf(LinkPasswordBed.CODE_FIELD to typedCode))
        send.tap.press(mapOf(LinkPasswordBed.CODE_FIELD to typedCode))
        assertNotNull(b.api.hold).complete(Unit)
        b.seen()
        val one = b.api.codes.single()
        assertSame(step, one.first, "the screen on show")
        assertEquals(LinkPasswordBed.CODE, one.second, "the code, trimmed")
        assertEquals(reset + 1, b.screens.form.resetOf(LinkPasswordBed.CODE_FIELD), "the code is let go")
        assertEquals(reset + 1, b.row<IphoneRow.Input>(LinkPasswordBed.CODE_FIELD).reset, "the field is drawn empty")
        assertEquals(1, b.api.passwords.size, "the password is not handed over again with the code")

        b.api.reply = null
        b.api.hold = null
        b.row<IphoneRow.Press>(LinkPasswordBed.CODE_SEND).tap.press(mapOf(LinkPasswordBed.CODE_FIELD to typedCode))
        b.seen()
        assertEquals(2, b.api.codes.size, "the bed: the code asked again")
        assertEquals(LinkPasswordBed.CODE, b.api.codes.last().second, "the code, trimmed")
        assertEquals(1, b.api.passwords.size, "the password is still handed over once only")
        assertFalse(b.api.snapshot.entry is EntryScreen.LinkDevicePassword, "the bed: the link went on")
        b.crashes.none()
    }

    /** Attack: a send kept from one step acting on the other step, or on another screen. */
    @Test
    fun aKeptSendAsksNothingElsewhere() {
        val b = LinkPasswordBed()
        val keptSend = b.row<IphoneRow.Press>(LinkPasswordBed.SEND)
        val code = b.toCode()
        keptSend.tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to secret))
        b.seen()
        assertTrue(b.api.passwords.isEmpty() && b.api.codes.isEmpty(), "the code step: nothing asked")
        assertSame(code, b.api.snapshot.entry, "the code step stays on show")

        val keptCode = b.row<IphoneRow.Press>(LinkPasswordBed.CODE_SEND)
        b.crashes.scope.launch { b.faulty.fake.entry.submitLinkCode(code, "000000") }
        b.seen()
        val back = b.shown()
        assertFalse(back.codeNeeded, "the bed: the password step again")
        keptCode.tap.press(mapOf(LinkPasswordBed.CODE_FIELD to typedCode))
        b.seen()
        assertTrue(b.api.passwords.isEmpty() && b.api.codes.isEmpty(), "the password step: nothing asked")
        assertSame(back, b.api.snapshot.entry, "the password step stays on show")

        val first = b.firstRun()
        keptSend.tap.press(mapOf(LinkPasswordBed.PASSWORD_FIELD to secret))
        keptCode.tap.press(mapOf(LinkPasswordBed.CODE_FIELD to typedCode))
        b.seen()
        assertTrue(b.api.passwords.isEmpty() && b.api.codes.isEmpty(), "another screen: nothing asked")
        assertEquals(0, b.api.startedOver, "another screen: no start over asked")
        assertSame(first, b.api.snapshot.entry, "the first screen stays on show")
        b.crashes.none()
    }

    /** Attack: start over asking twice or not at all, acting while busy, or leaving something typed kept. */
    @Test
    fun startOverAsksOncePerTapAndKeepsNothing() {
        for (codeStep in listOf(false, true)) {
            val b = LinkPasswordBed()
            if (codeStep) b.toCode()
            b.screens.typed(LinkPasswordBed.PASSWORD_FIELD, secret)
            b.screens.typed(LinkPasswordBed.CODE_FIELD, typedCode)
            b.row<IphoneRow.Press>(LinkPasswordBed.START_OVER).tap.press(emptyMap())
            b.seen()
            assertEquals(1, b.api.startedOver, "$codeStep: asked once for one tap")
            assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "$codeStep: the first screen on show")
            val kept = b.screens.form.keptTexts.values
            assertTrue(kept.none { it.contains(marker) || it.contains(LinkPasswordBed.CODE) }, "$codeStep: nothing typed is kept: $kept")
            assertTrue(b.api.passwords.isEmpty() && b.api.codes.isEmpty(), "$codeStep: nothing sent")
            b.crashes.none()
        }

        val busy = LinkPasswordBed()
        val before = busy.row<IphoneRow.Press>(LinkPasswordBed.START_OVER)
        busy.holdBusy()
        val press = busy.row<IphoneRow.Press>(LinkPasswordBed.START_OVER)
        assertFalse(press.enabled, "disabled while busy")
        assertFalse(press.busy, "never drawn busy")
        before.tap.press(emptyMap())
        press.tap.press(emptyMap())
        assertEquals(0, busy.api.startedOver, "nothing asked while busy")
        busy.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds
        val prefixes = drawnEntryPrefixes
        var steps = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertEquals(keyWithVault(b.screens.form, place, s, l), l.screenKey, "$scene: its key")
            val shown = place.screen
            val own = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }.map { it.id }.filter { !it.startsWith("frame.") }
            when {
                shown != null && shown in built -> assertEquals(built[shown], own, "$scene: its ids")
                shown != null && shown in prefixes -> {
                    if (shown == EntryScreen.LinkDevicePassword::class) steps++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(steps >= 1, "the bed: a scene shows the password step: $steps")
    }
}
