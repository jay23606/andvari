package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SignUpStartResult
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

/** The mark the phone puts before each dot and slash of an origin so that it breaks between its parts. */
private val CODE_STEP_BREAK_MARK: Char = Char(0x200B)

/** One code sent: the screen it was sent for and the code as sent. */
private class CodeSent(val screen: EntryScreen.SignUpCode, val code: String)

/** The engine's fake, keeping each code sent and each request for another code; it may hold a call open. */
private class CodeStepRecorder(val inner: FaultyEngine) : AppApi by inner {
    val verified = ArrayList<CodeSent>()
    val resent = ArrayList<EntryScreen.SignUpCode>()
    var hold: CompletableDeferred<Unit>? = null

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun verifySignUpCode(screen: EntryScreen.SignUpCode, code: String): CodeResult {
            verified += CodeSent(screen, code)
            hold?.await()
            return inner.entry.verifySignUpCode(screen, code)
        }

        override suspend fun resendSignUpCode(screen: EntryScreen.SignUpCode): SignUpStartResult {
            resent += screen
            hold?.await()
            return inner.entry.resendSignUpCode(screen)
        }
    }
}

/** The iPhone's model and screens over the code step of sign-up. */
private class CodeStepBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.SIGN_UP_CODE))
    val api = CodeStepRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.SignUpCode = assertIs(api.snapshot.entry, "the bed: the code step of sign-up is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** From the first step of sign-up, ask a code again without reading a list. */
    fun askAgain() {
        val first = assertIs<EntryScreen.SignUpEmail>(api.snapshot.entry, "the bed: the first step of sign-up")
        crashes.scope.launch { faulty.fake.entry.startSignUp(first, FakeScenes.EMAIL, true) }
        seen()
        shown()
    }

    /** The rows of a screen made from the shown one with the given parts, under a key of the case's own. */
    fun rowsWith(label: InstanceLabel = shown().instance, email: String = shown().email, busy: Boolean = false): Pair<EntryScreen.SignUpCode, IphoneRowList> {
        val s = api.snapshot
        val on = shown()
        val screen = EntryScreen.SignUpCode(assertNotNull(on.flow, "the bed: a journey"), label, email, on.connectWith)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, busy)
        return screen to IphoneEntryRows.signUpCode(screens.form, "case", { snap }, screens.actions)
    }

    /** Every text the rows of [list] show. */
    fun texts(list: IphoneRowList = screens.rows): List<String> = all(list).flatMap { r ->
        when (r) {
            is IphoneRow.Title -> listOf(r.text.shown())
            is IphoneRow.Line -> listOf(r.text.shown())
            is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
            is IphoneRow.Back -> listOf(r.label.shown())
            is IphoneRow.Input -> listOf(r.label.shown())
            else -> emptyList()
        }
    }

    companion object {
        const val PREFIX = "signUpCode."
        const val INSTANCE = "signUpCode.instance"
        const val ORIGIN = "signUpCode.origin"
        const val SELF_NAMED = "signUpCode.selfNamed"
        const val EMAIL = "signUpCode.email"
        const val SPAM = "signUpCode.spam"
        const val CODE_LINE = "signUpCode.codeLine"
        const val CODE = "signUpCode.code"
        const val VERIFY = "signUpCode.verify"
        const val RESEND = "signUpCode.resend"
        const val GAP = "signUpCode.gap"
        const val BACK = "signUpCode.back"
        const val TYPED = "  654321 "
    }
}

/**
 * The code step of sign-up drawn as rows: the server as the sign-in names it, the address as typed, the line to check
 * spam, the screen's own line above the code, the code field, the verify, the resend and the way back; the verify
 * asking once with the code trimmed and letting it go at the answer, the resend asking once per tap, and nothing of the
 * step carried to another screen.
 */
class IphoneSignUpCodeRowsTest {
    private val serverRowIds = setOf(CodeStepBed.INSTANCE, CodeStepBed.ORIGIN, CodeStepBed.SELF_NAMED)

    private fun serverIds(label: InstanceLabel): List<String> {
        val ids = ArrayList<String>()
        if (label.name.isNotEmpty()) ids += CodeStepBed.INSTANCE
        ids += CodeStepBed.ORIGIN
        if (label.selfNamed) ids += CodeStepBed.SELF_NAMED
        return ids
    }

    private fun expectedIds(label: InstanceLabel): List<String> =
        listOf("signUpCode.mark") + serverIds(label) + listOf(
            CodeStepBed.EMAIL, CodeStepBed.SPAM, CodeStepBed.CODE_LINE, CodeStepBed.CODE,
            CodeStepBed.VERIFY, CodeStepBed.RESEND, CodeStepBed.GAP, CodeStepBed.BACK,
        )

    /** Attack: a row missing or out of the phone's order, an id twice, a line not the engine's own, the address holding more. */
    @Test
    fun theList() {
        val b = CodeStepBed()
        val shown = b.shown()
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top")
        assertFalse(l.backRefused, "the way back is not refused")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        val all = b.all(l).map { it.id }
        assertEquals(all.size, all.toSet().size, "no two rows share an id: $all")
        assertEquals(expectedIds(shown.instance), b.ids(l), "the phone's order")

        val email = b.row<IphoneRow.Line>(CodeStepBed.EMAIL, l)
        assertEquals(shown.email, email.text.shown(), "the address as typed and nothing else")
        assertEquals(IphoneLineLook.QUIET, email.look, "the address quiet")
        val spam = b.row<IphoneRow.Line>(CodeStepBed.SPAM, l)
        assertEquals(IphoneText.of(CopyKey.EMAIL_CHECK_SPAM).shown(), spam.text.shown(), "the spam line by its key")
        assertEquals(IphoneLineLook.QUIET, spam.look, "the spam line quiet")
        val codeLine = b.row<IphoneRow.Line>(CodeStepBed.CODE_LINE, l)
        assertEquals(IphoneText.of(shown.codeLine).shown(), codeLine.text.shown(), "the screen's own line above the code")
        assertEquals(IphoneLineLook.QUIET, codeLine.look, "the code line quiet")

        val input = b.row<IphoneRow.Input>(CodeStepBed.CODE, l)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CODE_FIELD).shown(), input.label.shown(), "the field's label")
        assertEquals(IphoneInputKind.ONE_TIME_CODE, input.kind, "a one-time code")
        assertTrue(input.mono, "monospaced")
        assertFalse(input.echo, "never echoed")
        assertNull(input.tap, "no echo tap")
        assertEquals(CodeStepBed.VERIFY, input.returnKey, "its return key presses the verify")

        val verify = b.row<IphoneRow.Press>(CodeStepBed.VERIFY, l)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.VERIFY_CODE).shown(), verify.label.shown(), "the verify's label")
        assertEquals(IphonePressStyle.MAIN, verify.style, "the phone's main button")
        assertEquals(listOf(CodeStepBed.CODE), verify.sends, "the verify sends the code")
        assertTrue(verify.enabled, "the verify enabled while the engine is not busy")
        assertFalse(verify.busy, "the verify not drawn busy")
        val resend = b.row<IphoneRow.Press>(CodeStepBed.RESEND, l)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.RESEND_CODE).shown(), resend.label.shown(), "the resend's label")
        assertEquals(IphonePressStyle.QUIET, resend.style, "a quiet press")
        assertEquals(emptyList<String>(), resend.sends, "the resend sends nothing typed")
        assertTrue(resend.enabled, "the resend enabled while the engine is not busy")
        assertEquals(IphoneText.ph(IphonePlaceholder.BACK).shown(), b.row<IphoneRow.Back>(CodeStepBed.BACK, l).label.shown(), "the way back")
        assertIs<IphoneRow.Gap>(b.all(l).single { it.id == CodeStepBed.GAP }, "a gap before it")
        b.crashes.none()

        val other = "other+tag@example.org"
        val c = CodeStepBed()
        val (screen, list) = c.rowsWith(email = other)
        assertEquals(other, c.row<IphoneRow.Line>(CodeStepBed.EMAIL, list).text.shown(), "another address: the screen's own")
        assertEquals(IphoneText.of(screen.codeLine).shown(), c.row<IphoneRow.Line>(CodeStepBed.CODE_LINE, list).text.shown(), "another address: its own code line")
        c.crashes.none()
    }

    /** Attack: the code untrimmed, another screen sent, a doubled tap asking twice, a blank code asking, the code kept after a wrong answer. */
    @Test
    fun theVerifySendsTheCodeTrimmedOnceAndLetsItGo() {
        val b = CodeStepBed()
        val screen = b.shown()
        assertTrue(CodeStepBed.TYPED.trim() != b.faulty.fake.script.emailCode, "the bed: a wrong code")
        b.screens.rows
        b.api.hold = CompletableDeferred()
        val kept = b.row<IphoneRow.Press>(CodeStepBed.VERIFY)
        val reset = b.screens.form.resetOf(CodeStepBed.CODE)
        kept.tap.press(mapOf(CodeStepBed.CODE to CodeStepBed.TYPED))
        kept.tap.press(mapOf(CodeStepBed.CODE to CodeStepBed.TYPED))
        assertNotNull(b.api.hold).complete(Unit)
        b.seen()
        val one = b.api.verified.single()
        assertSame(screen, one.screen, "the screen on show at the tap")
        assertEquals(CodeStepBed.TYPED.trim(), one.code, "the code, trimmed")
        assertTrue(b.api.resent.isEmpty(), "the verify never asks for another code")
        assertTrue(b.api.snapshot.entry is EntryScreen.SignUpCode, "the bed: a wrong code keeps the step on show")
        assertEquals(reset + 1, b.screens.form.resetOf(CodeStepBed.CODE), "the code is let go at the answer")
        assertEquals(reset + 1, b.row<IphoneRow.Input>(CodeStepBed.CODE).reset, "the field is drawn empty")
        assertFalse(b.screens.form.running(CodeStepBed.VERIFY), "the verify is over")
        val marker = CodeStepBed.TYPED.trim()
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "the form keeps nothing of the code")
        assertEquals("", b.screens.form.echoed(CodeStepBed.CODE), "not echoed")
        assertTrue(b.texts().none { it.contains(marker) }, "the code in no row")
        b.crashes.none()

        for (blank in listOf("", "   ")) {
            val n = CodeStepBed()
            n.row<IphoneRow.Press>(CodeStepBed.VERIFY).tap.press(mapOf(CodeStepBed.CODE to blank))
            n.seen()
            assertTrue(n.api.verified.isEmpty() && n.api.resent.isEmpty(), "'$blank': nothing asked")
            assertFalse(n.screens.form.running(CodeStepBed.VERIFY), "'$blank': no verify under way")
            n.crashes.none()
        }
    }

    /** Attack: the resend asking twice for a tap, not at all for a second, carrying the typed code, or the presses' calls crossed. */
    @Test
    fun theResendAsksOncePerTap() {
        val b = CodeStepBed()
        val screen = b.shown()
        b.screens.rows
        b.api.hold = CompletableDeferred()
        val held = b.row<IphoneRow.Press>(CodeStepBed.RESEND)
        held.tap.press(mapOf(CodeStepBed.CODE to CodeStepBed.TYPED))
        held.tap.press(mapOf(CodeStepBed.CODE to CodeStepBed.TYPED))
        assertNotNull(b.api.hold).complete(Unit)
        b.api.hold = null
        b.seen()
        assertEquals(1, b.api.resent.size, "a doubled tap asks once")
        assertSame(screen, b.api.resent.single(), "the screen on show at the tap")
        b.row<IphoneRow.Press>(CodeStepBed.RESEND).tap.press(mapOf(CodeStepBed.CODE to CodeStepBed.TYPED))
        b.seen()
        assertEquals(2, b.api.resent.size, "another tap asks again")
        assertTrue(b.api.verified.isEmpty(), "the resend never sends the typed code")
        b.crashes.none()
    }

    /** Attack: a press enabled or acting while the engine is busy, the verify not drawn busy. */
    @Test
    fun nothingWhileBusy() {
        val b = CodeStepBed()
        b.screens.rows
        val keptVerify = b.row<IphoneRow.Press>(CodeStepBed.VERIFY)
        val keptResend = b.row<IphoneRow.Press>(CodeStepBed.RESEND)
        b.holdBusy()
        val busy = b.screens.rows
        val verify = b.row<IphoneRow.Press>(CodeStepBed.VERIFY, busy)
        val resend = b.row<IphoneRow.Press>(CodeStepBed.RESEND, busy)
        assertFalse(verify.enabled, "the verify disabled while busy")
        assertTrue(verify.busy, "the verify drawn busy while busy")
        assertFalse(resend.enabled, "the resend disabled while busy")
        assertFalse(resend.busy, "the resend not drawn busy")
        assertFalse(b.row<IphoneRow.Back>(CodeStepBed.BACK, busy).enabled, "the way back disabled while busy")
        val before = b.api.snapshot.entry
        for (p in listOf(keptVerify, keptResend, verify, resend)) p.tap.press(mapOf(CodeStepBed.CODE to CodeStepBed.TYPED))
        assertTrue(b.api.verified.isEmpty() && b.api.resent.isEmpty(), "nothing asked while busy")
        assertSame(before, b.api.snapshot.entry, "the screen stays on show")
        b.crashes.none()
    }

    /** Attack: a press kept from this list acting on another screen, or a code typed here standing when the step is met again. */
    @Test
    fun nothingOfTheStepOnAnotherScreen() {
        val b = CodeStepBed()
        b.screens.rows
        b.screens.typed(CodeStepBed.CODE, CodeStepBed.TYPED)
        val keptVerify = b.row<IphoneRow.Press>(CodeStepBed.VERIFY)
        val keptResend = b.row<IphoneRow.Press>(CodeStepBed.RESEND)
        fun none(what: String) {
            keptVerify.tap.press(mapOf(CodeStepBed.CODE to CodeStepBed.TYPED))
            keptResend.tap.press(mapOf(CodeStepBed.CODE to CodeStepBed.TYPED))
            b.seen()
            assertTrue(b.api.verified.isEmpty() && b.api.resent.isEmpty(), "$what: nothing asked")
            assertTrue(b.screens.form.keptTexts.values.none { it.contains(CodeStepBed.TYPED.trim()) }, "$what: the code kept nowhere")
        }

        b.screens.actions.back()
        b.seen()
        val first = assertIs<EntryScreen.SignUpEmail>(b.api.snapshot.entry, "the bed: the first step of sign-up")
        val firstRows = b.screens.rows
        none("the first step of sign-up")
        assertSame(first, b.api.snapshot.entry, "the first step stays on show")
        assertTrue(b.texts(firstRows).none { it.contains(CodeStepBed.TYPED.trim()) }, "the code in no row of the first step")

        b.askAgain()
        val again = b.screens.rows
        none("met again")
        assertEquals("", b.screens.form.echoed(CodeStepBed.CODE), "met again: no code stands")
        assertTrue(b.texts(again).none { it.contains(CodeStepBed.TYPED.trim()) }, "met again: the code in no row")

        b.screens.actions.startOver()
        b.seen()
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen")
        b.screens.rows
        none("the first screen")
        b.crashes.none()
    }

    /** Attack: the origin cut or changed or taken from a name or from the address, the self-named mark wrong. */
    @Test
    fun theServerAsTheSignInNamesIt() {
        val lookalike = "https://vault.other.example"
        val cases = listOf(
            InstanceLabel("", "https://vault.a-rather-long-host-name-for-a-family-server.example.org", ServerKind.PRIVATE_SERVER, true) to "ada@example.com",
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, false) to "ada@example.com",
            InstanceLabel("Family", "https://vault.example:8443", ServerKind.PRIVATE_SERVER, true) to "ada@example.com",
            InstanceLabel(lookalike, "https://vault.example", ServerKind.PRIVATE_SERVER, true) to "ada@example.com",
            InstanceLabel("Family", "https://vault.example", ServerKind.PRIVATE_SERVER, false) to "$lookalike@example.com",
            InstanceLabel("", "https://vault.example", ServerKind.PRIVATE_SERVER, true) to "ada@vault.other.example",
        )
        for ((label, email) in cases) {
            val what = "${label.name.ifEmpty { "no name" }} ${label.origin} ${label.selfNamed} with $email"
            val b = CodeStepBed()
            val (screen, l) = b.rowsWith(label = label, email = email)
            assertSame(label, screen.instance, "$what: the bed: the label")
            val own = b.all(l).map { it.id }
            assertEquals(own.size, own.toSet().size, "$what: no two rows share an id: $own")
            assertEquals(expectedIds(label), b.ids(l), "$what: the phone's order")
            assertEquals(serverIds(label), own.filter { it in serverRowIds }, "$what: the server's rows")
            if (label.name.isNotEmpty()) {
                assertEquals(label.name, b.row<IphoneRow.Line>(CodeStepBed.INSTANCE, l).text.shown(), "$what: the name")
            }
            val origin = b.row<IphoneRow.Line>(CodeStepBed.ORIGIN, l)
            assertEquals(label.origin, origin.text.shown().filter { it != CODE_STEP_BREAK_MARK }, "$what: the origin whole")
            assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin monospaced")
            val mono = b.all(l).filter { it is IphoneRow.Line && it.look == IphoneLineLook.MONO && it.id.startsWith(CodeStepBed.PREFIX) }.map { it.id }
            assertEquals(listOf(CodeStepBed.ORIGIN), mono, "$what: the origin alone on a row of its own")
            if (label.selfNamed) {
                assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), b.row<IphoneRow.Line>(CodeStepBed.SELF_NAMED, l).text.shown(), "$what: the mark by its key")
            } else {
                assertTrue(b.all(l).none { it.id == CodeStepBed.SELF_NAMED }, "$what: no mark")
            }
            assertEquals(email, b.row<IphoneRow.Line>(CodeStepBed.EMAIL, l).text.shown(), "$what: the address as typed")
            b.crashes.none()
        }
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
                    if (shown == EntryScreen.SignUpCode::class) shownHere++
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
