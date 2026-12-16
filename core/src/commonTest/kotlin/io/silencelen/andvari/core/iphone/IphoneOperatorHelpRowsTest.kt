package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AssistKeyChange
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** One code sent: the screen it was sent for and the code as sent. */
private class OperatorHelpCodeSent(val screen: EntryScreen.OperatorHelp, val code: String)

/** The engine's fake, keeping each code sent, each look at the request and each drop; it may hold a call open or answer itself. */
private class OperatorHelpRecorder(val inner: FaultyEngine) : AppApi by inner {
    val verified = ArrayList<OperatorHelpCodeSent>()
    val refreshed = ArrayList<EntryScreen.OperatorHelp>()
    val abandoned = ArrayList<EntryScreen.OperatorHelp>()
    var hold: CompletableDeferred<Unit>? = null

    /** The answer the code gets in place of the engine's own; null for the engine's own. */
    var answer: CodeResult? = null

    /** The code's call ends without an answer. */
    var never = false

    /** The code's call ends in a thrown fault, not a cancellation. */
    var fault = false

    /** With [own] set, the snapshots the model follows are these, so that a test can turn the screen on show. */
    val turned = MutableStateFlow(inner.snapshot)
    var own = false
    override val snapshots: StateFlow<AppSnapshot> get() = if (own) turned else inner.snapshots
    override val snapshot: AppSnapshot get() = if (own) turned.value else inner.snapshot

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun verifyOperatorHelp(screen: EntryScreen.OperatorHelp, code: String): CodeResult {
            verified += OperatorHelpCodeSent(screen, code)
            hold?.await()
            if (never) throw CancellationException("the bed: no answer")
            if (fault) throw IllegalStateException("the bed: a fault")
            return answer ?: inner.entry.verifyOperatorHelp(screen, code)
        }

        override suspend fun refreshOperatorHelp(screen: EntryScreen.OperatorHelp): ServerResult {
            refreshed += screen
            hold?.await()
            return inner.entry.refreshOperatorHelp(screen)
        }

        override fun abandonOperatorHelp(screen: EntryScreen.OperatorHelp) {
            abandoned += screen
            inner.entry.abandonOperatorHelp(screen)
            // As the engine does: the dropped request leaves the screen at once.
            if (own) turned.value = inner.snapshot
        }
    }

    fun asked(): Int = verified.size + refreshed.size + abandoned.size
}

/** An account its server signed out and this phone keeps, as the fake keeps it. */
private fun keptAccount(): MasterPasswordPrompt {
    val f = fake(FakeScene.VAULTS)
    f.script.sessionEndedByServer()
    f.signInAgain(assertNotNull(f.snapshot.locked, "the bed: locked"))
    return assertNotNull(f.snapshot.keptSignedOut, "the bed: an account kept")
}

/** What a row shows and how it acts, for comparing rows made by the same function. */
private fun drawnAs(r: IphoneRow): String = r.id + " " + (r::class.simpleName ?: "") + " " + when (r) {
    is IphoneRow.Press -> listOf(r.label.shown(), r.under?.shown(), r.style, r.enabled, r.busy, r.sends).toString()
    is IphoneRow.Line -> listOf(r.text.shown(), r.look).toString()
    is IphoneRow.Title -> r.text.shown()
    else -> ""
}

/** The iPhone's model and screens over a request for the operator's help. */
private class OperatorHelpBed(scene: FakeScene = FakeScene.OPERATOR_HELP_CODE_NEEDED, own: Boolean = false) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = OperatorHelpRecorder(faulty).also { it.own = own }
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun has(id: String, list: IphoneRowList = screens.rows): Boolean = all(list).any { it.id == id }

    fun shown(): EntryScreen.OperatorHelp = assertIs(api.snapshot.entry, "the bed: the request is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** A screen made from the shown one with the given parts, and its snapshot. */
    fun made(
        stage: OperatorHelpStage = shown().stage,
        holdEndsAtMs: Long = shown().holdEndsAtMs,
        answerReplaced: CopyKey? = null,
        keyChange: AssistKeyChange? = null,
        requestUnknown: CopyKey? = null,
        keysNotKnownHere: CopyKey? = null,
        anotherAccountKept: CopyKey? = null,
        identityFault: CopyKey? = null,
        operatorAccountHeld: CopyKey? = null,
        keptCopyDamaged: CopyKey? = null,
        notTheKeptAccount: CopyKey? = null,
        busy: Boolean = false,
        kept: MasterPasswordPrompt? = null,
    ): AppSnapshot {
        val s = api.snapshot
        val on = shown()
        val screen = EntryScreen.OperatorHelp(
            assertNotNull(on.flow, "the bed: a journey"), on.instance, on.email, stage, on.requestCode, holdEndsAtMs,
            answerReplaced = answerReplaced, keyChange = keyChange, requestUnknown = requestUnknown,
            keysNotKnownHere = keysNotKnownHere, anotherAccountKept = anotherAccountKept, identityFault = identityFault,
            operatorAccountHeld = operatorAccountHeld, keptCopyDamaged = keptCopyDamaged, notTheKeptAccount = notTheKeptAccount,
        )
        return AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, busy, keptSignedOut = kept)
    }

    /** A screen made from the shown one with the stops of [keys] set, each in its own part, and the other parts given. */
    fun stopped(
        keys: Collection<CopyKey>,
        kept: MasterPasswordPrompt? = null,
        busy: Boolean = false,
        keyChange: AssistKeyChange? = null,
        requestUnknown: CopyKey? = null,
    ): AppSnapshot = made(
        operatorAccountHeld = CopyKey.OPERATOR_ACCOUNT_HELD_HERE.takeIf { it in keys },
        keptCopyDamaged = CopyKey.KEPT_COPY_DAMAGED.takeIf { it in keys },
        anotherAccountKept = CopyKey.ASSIST_ANOTHER_ACCOUNT_KEPT.takeIf { it in keys },
        keysNotKnownHere = CopyKey.SIGN_IN_SERVER_KEYS_NOT_KNOWN_HERE.takeIf { it in keys },
        notTheKeptAccount = CopyKey.ASSIST_NOT_THE_KEPT_ACCOUNT.takeIf { it in keys },
        identityFault = CopyKey.IDENTITY_FAULT_ADDRESS_KNOWN.takeIf { it in keys },
        keyChange = keyChange,
        requestUnknown = requestUnknown,
        busy = busy,
        kept = kept,
    )

    /** The rows the one way-out function draws for [snap]'s screen under the stop's id, built on a form of their own. */
    fun wayOutRows(snap: AppSnapshot): List<IphoneRow> {
        val screen = assertIs<EntryScreen.OperatorHelp>(snap.entry, "the bed: the request")
        val form = IphoneForm(m, null, {}, {})
        val actions = IphoneActions(m)
        val l = form.list("case", false, false, false) { IphoneAskRows.wayOut(screen.wayOut, snap, WAY_OUT, form, actions) }
        return all(l)
    }

    /** A change of the server's recovery key that the old key did not sign. */
    fun unsigned(): AssistKeyChange = AssistKeyChange(shown().instance, false, 0L)

    /** With [own] set: [snap] on show, followed by the model, and the screens' list read. */
    fun turn(snap: AppSnapshot): IphoneRowList {
        api.turned.value = snap
        m.onSnapshot(snap)
        return screens.rows
    }

    /** The rows above every road of [screen]: the server, the address, the request's code, its read-out line, a gap. */
    fun headIds(screen: EntryScreen.OperatorHelp): List<String> {
        val ids = arrayListOf("operatorHelp.mark")
        if (screen.instance.name.isNotEmpty()) ids += INSTANCE
        ids += ORIGIN
        if (screen.instance.selfNamed) ids += SELF_NAMED
        ids += listOf(EMAIL, REQUEST_CODE, READ_OUT, GAP)
        return ids
    }

    /** The list the screens draw for [snap], under the place the model gives it. */
    fun drawn(snap: AppSnapshot): IphoneRowList = IphoneScreenRows.of(screens.form, m, m.placeOf(snap), snap, screens.actions) { snap }

    /** Every text the rows of [list] show, and every id. */
    fun texts(list: IphoneRowList = screens.rows): List<String> = all(list).flatMap { r ->
        listOf(r.id) + when (r) {
            is IphoneRow.Title -> listOf(r.text.shown())
            is IphoneRow.Line -> listOf(r.text.shown())
            is IphoneRow.Notice -> listOf(r.text.shown())
            is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
            is IphoneRow.Back -> listOf(r.label.shown())
            is IphoneRow.Input -> listOf(r.label.shown())
            is IphoneRow.Code -> r.groups + r.label.shown()
            is IphoneRow.Moment -> listOf(r.label.shown())
            else -> emptyList()
        }
    }

    /** The line said on the screen on show, if any. */
    fun said(): String? = m.saidOn(api.snapshot)?.let { IphoneSentences.said(it)?.shown() }

    /** From the first screen, a new request through the engine's own steps, without reading a list. */
    fun askAgain() {
        val e = faulty.fake.entry
        e.openSignIn(assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "the bed: the first screen"))
        e.openForgot(assertIs<EntryScreen.SignInChoice>(api.snapshot.entry, "the bed: the sign-in's choice"))
        e.openAskOperator(assertIs<EntryScreen.Forgot>(api.snapshot.entry, "the bed: the forgotten password"))
        (api.snapshot.entry as? EntryScreen.SignInServer)?.let { on -> crashes.scope.launch { e.chooseOwnServer(on, FakeScenes.FAMILY_ORIGIN) } }
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { on -> crashes.scope.launch { e.confirmTrustGate(on) } }
        val ask = assertIs<EntryScreen.AskOperator>(api.snapshot.entry, "the bed: the ask")
        crashes.scope.launch { e.requestOperatorHelp(ask, FakeScenes.EMAIL) }
        seen()
        shown()
    }

    companion object {
        const val PREFIX = "operatorHelp."
        const val INSTANCE = "operatorHelp.instance"
        const val ORIGIN = "operatorHelp.origin"
        const val SELF_NAMED = "operatorHelp.selfNamed"
        const val EMAIL = "operatorHelp.email"
        const val REQUEST_CODE = "operatorHelp.requestCode"
        const val READ_OUT = "operatorHelp.readOut"
        const val GAP = "operatorHelp.gap"
        const val STAGE = "operatorHelp.stage"
        const val KEY_CHANGE = "operatorHelp.keyChange"
        const val ANSWER_REPLACED = "operatorHelp.answerReplaced"
        const val HOLD_ENDS = "operatorHelp.holdEnds"
        const val CHECK_SPAM = "operatorHelp.checkSpam"
        const val CODE = "operatorHelp.code"
        const val VERIFY = "operatorHelp.verify"
        const val TRY_AGAIN = "operatorHelp.tryAgain"
        const val START_OVER = "operatorHelp.startOver"
        const val KEY_CHANGED = "operatorHelp.keyChanged."
        const val KC_TITLE = "operatorHelp.keyChanged.title"
        const val KC_BODY = "operatorHelp.keyChanged.body"
        const val KC_GAP = "operatorHelp.keyChanged.gap"
        const val KC_STOP = "operatorHelp.keyChanged.stop"
        const val KC_KEEP_WAITING = "operatorHelp.keyChanged.keepWaiting"
        const val KC_TRY_AGAIN = "operatorHelp.keyChanged.tryAgain"
        const val UNKNOWN = "operatorHelp.unknown."
        const val UN_LINE = "operatorHelp.unknown.line"
        const val UN_WAIT = "operatorHelp.unknown.wait"
        const val UN_START_AGAIN = "operatorHelp.unknown.startAgain"
        const val STOP = "operatorHelp.stop."
        const val ST_LINE = "operatorHelp.stop.line"
        const val ST_KEYS_WAY_OUT = "operatorHelp.stop.keysWayOut"
        const val WAY_OUT = "operatorHelp.stop.wayOut"
        const val ST_TRY_AGAIN = "operatorHelp.stop.tryAgain"
        const val ST_START_OVER = "operatorHelp.stop.startOver"
        const val TYPED = "  864209 "

        /** The keys of the stops, in the order the phone's other app takes the first one that is set. */
        val STOPS = listOf(
            CopyKey.OPERATOR_ACCOUNT_HELD_HERE, CopyKey.KEPT_COPY_DAMAGED, CopyKey.ASSIST_ANOTHER_ACCOUNT_KEPT,
            CopyKey.SIGN_IN_SERVER_KEYS_NOT_KNOWN_HERE, CopyKey.ASSIST_NOT_THE_KEPT_ACCOUNT, CopyKey.IDENTITY_FAULT_ADDRESS_KNOWN,
        )

        /** The rows of the plain road below the head rows, whatever its stage. */
        val PLAIN_ROAD = setOf(STAGE, KEY_CHANGE, ANSWER_REPLACED, HOLD_ENDS, CHECK_SPAM, CODE, VERIFY, TRY_AGAIN, START_OVER)
        val PLAIN_SCENES = listOf(
            FakeScene.OPERATOR_HELP_CODE_NEEDED, FakeScene.OPERATOR_HELP_HOLDING,
            FakeScene.OPERATOR_HELP_AWAITING, FakeScene.OPERATOR_HELP_VETOED,
        )
    }
}

/**
 * The request for the operator's help on its plain way, drawn as rows: the server, the address, the request's code and
 * how to read it out, the stage's line and what goes with it, the code's field and its press at the stage that needs it,
 * the look again while the request waits, and the drop; the code sent trimmed once and let go at every answer; the
 * warning of a key change the old key did not sign and the line of a request the server no longer knows, each with its
 * own presses; and the stop of a request whose answer cannot be used on this phone now: its line, the way out the one
 * way-out function draws, the look again and the drop.
 */
class IphoneOperatorHelpRowsTest {
    private fun expectedIds(screen: EntryScreen.OperatorHelp): List<String> {
        val ids = arrayListOf("operatorHelp.mark")
        if (screen.instance.name.isNotEmpty()) ids += OperatorHelpBed.INSTANCE
        ids += OperatorHelpBed.ORIGIN
        if (screen.instance.selfNamed) ids += OperatorHelpBed.SELF_NAMED
        ids += listOf(OperatorHelpBed.EMAIL, OperatorHelpBed.REQUEST_CODE, OperatorHelpBed.READ_OUT, OperatorHelpBed.GAP, OperatorHelpBed.STAGE)
        if (screen.keyChange?.line != null) ids += OperatorHelpBed.KEY_CHANGE
        if (screen.answerReplaced != null) ids += OperatorHelpBed.ANSWER_REPLACED
        if (screen.stage == OperatorHelpStage.HOLDING && screen.holdEndsAtMs > 0) ids += OperatorHelpBed.HOLD_ENDS
        when (screen.stage) {
            OperatorHelpStage.CODE_NEEDED -> ids += listOf(OperatorHelpBed.CHECK_SPAM, OperatorHelpBed.CODE, OperatorHelpBed.VERIFY)
            OperatorHelpStage.HOLDING, OperatorHelpStage.AWAITING_OPERATOR -> ids += OperatorHelpBed.TRY_AGAIN
            else -> {}
        }
        ids += OperatorHelpBed.START_OVER
        return ids
    }

    /** Attack: a row missing or out of the phone's order, an id twice, a way back drawn, the request's code changed, the code field echoed. */
    @Test
    fun theListAtEachStage() {
        val stages = HashSet<OperatorHelpStage>()
        for (scene in OperatorHelpBed.PLAIN_SCENES) {
            val b = OperatorHelpBed(scene)
            val screen = b.shown()
            stages += screen.stage
            val l = b.screens.rows
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "$scene: the screen's key")
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$scene: no two rows share an id: $all")
            assertEquals(expectedIds(screen), b.ids(l), "$scene: the phone's order")
            assertTrue(b.all(l).none { it is IphoneRow.Back }, "$scene: no way back")
            val email = b.row<IphoneRow.Line>(OperatorHelpBed.EMAIL, l)
            assertEquals(screen.email, email.text.shown(), "$scene: the address")
            assertEquals(IphoneLineLook.QUIET, email.look, "$scene: the address quiet")
            val code = b.row<IphoneRow.Code>(OperatorHelpBed.REQUEST_CODE, l)
            assertTrue(screen.requestCode.isNotEmpty(), "$scene: the bed: a request code")
            assertEquals(screen.requestCode, code.groups, "$scene: the request's code as its groups")
            val readOut = b.row<IphoneRow.Line>(OperatorHelpBed.READ_OUT, l)
            assertEquals(IphoneText.of(CopyKey.REQUEST_CODE_READ_OUT).shown(), readOut.text.shown(), "$scene: the read-out line by its key")
            assertEquals(IphoneLineLook.QUIET, readOut.look, "$scene: the read-out line quiet")
            assertIs<IphoneRow.Gap>(b.all(l).single { it.id == OperatorHelpBed.GAP }, "$scene: a gap")
            val startOver = b.row<IphoneRow.Press>(OperatorHelpBed.START_OVER, l)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.START_OVER).shown(), startOver.label.shown(), "$scene: the drop's label")
            assertEquals(IphonePressStyle.QUIET, startOver.style, "$scene: the drop quiet")
            assertTrue(startOver.enabled, "$scene: the drop enabled")
            if (screen.stage == OperatorHelpStage.CODE_NEEDED) {
                val spam = b.row<IphoneRow.Line>(OperatorHelpBed.CHECK_SPAM, l)
                assertEquals(IphoneText.of(CopyKey.EMAIL_CHECK_SPAM).shown(), spam.text.shown(), "$scene: the spam line by its key")
                assertEquals(IphoneLineLook.QUIET, spam.look, "$scene: the spam line quiet")
                val input = b.row<IphoneRow.Input>(OperatorHelpBed.CODE, l)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CODE_FIELD).shown(), input.label.shown(), "$scene: the field's label")
                assertEquals(IphoneInputKind.ONE_TIME_CODE, input.kind, "$scene: a one-time code")
                assertTrue(input.kind.secret, "$scene: a secret kind")
                assertFalse(input.echo, "$scene: never echoed")
                assertNull(input.tap, "$scene: no echo tap")
                assertEquals(OperatorHelpBed.VERIFY, input.returnKey, "$scene: its return key presses the verify")
                val verify = b.row<IphoneRow.Press>(OperatorHelpBed.VERIFY, l)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.VERIFY_CODE).shown(), verify.label.shown(), "$scene: the verify's label")
                assertEquals(IphonePressStyle.MAIN, verify.style, "$scene: the main press")
                assertEquals(listOf(OperatorHelpBed.CODE), verify.sends, "$scene: the verify sends the code")
                assertTrue(verify.enabled, "$scene: the verify enabled")
                assertFalse(verify.busy, "$scene: the verify not drawn busy")
            }
            b.crashes.none()
        }
        assertEquals(4, stages.size, "the bed: four stages: $stages")
    }

    /** Attack: the code untrimmed, another screen sent, a doubled tap asking twice, a blank code asking. */
    @Test
    fun theVerifySendsTheCodeTrimmedOnce() {
        val b = OperatorHelpBed()
        val screen = b.shown()
        assertTrue(OperatorHelpBed.TYPED.trim() != b.faulty.fake.script.emailCode, "the bed: a wrong code")
        b.screens.rows
        b.api.hold = CompletableDeferred()
        val kept = b.row<IphoneRow.Press>(OperatorHelpBed.VERIFY)
        kept.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
        kept.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
        assertNotNull(b.api.hold).complete(Unit)
        b.seen()
        val one = b.api.verified.single()
        assertSame(screen, one.screen, "the screen on show at the tap")
        assertEquals(OperatorHelpBed.TYPED.trim(), one.code, "the code, trimmed")
        assertTrue(b.api.refreshed.isEmpty() && b.api.abandoned.isEmpty(), "the verify asks nothing else")
        b.crashes.none()

        for (blank in listOf("", "   ")) {
            val n = OperatorHelpBed()
            n.row<IphoneRow.Press>(OperatorHelpBed.VERIFY).tap.press(mapOf(OperatorHelpBed.CODE to blank))
            n.seen()
            assertEquals(0, n.api.asked(), "'$blank': nothing asked")
            assertFalse(n.screens.form.running(OperatorHelpBed.VERIFY), "'$blank': no verify under way")
            n.crashes.none()
        }
    }

    /** Attack: the code kept after an answer of any kind, or after a call that ended without one. */
    @Test
    fun theCodeDoesNotStay() {
        val answers: List<CodeResult?> = CodeResult.entries + listOf<CodeResult?>(null)
        for (answer in answers) {
            val what = answer?.name ?: "no answer"
            val b = OperatorHelpBed()
            if (answer == null) b.api.never = true else b.api.answer = answer
            b.screens.rows
            val reset = b.screens.form.resetOf(OperatorHelpBed.CODE)
            b.screens.typed(OperatorHelpBed.CODE, OperatorHelpBed.TYPED)
            b.row<IphoneRow.Press>(OperatorHelpBed.VERIFY).tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
            b.seen()
            assertEquals(1, b.api.verified.size, "$what: the bed: the code was sent")
            val marker = OperatorHelpBed.TYPED.trim()
            assertEquals(reset + 1, b.screens.form.resetOf(OperatorHelpBed.CODE), "$what: the code is let go")
            val l = b.screens.rows
            if (b.has(OperatorHelpBed.CODE, l)) assertEquals(reset + 1, b.row<IphoneRow.Input>(OperatorHelpBed.CODE, l).reset, "$what: the field is drawn empty")
            assertFalse(b.screens.form.running(OperatorHelpBed.VERIFY), "$what: the verify is over")
            assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "$what: the form keeps nothing of the code")
            assertEquals("", b.screens.form.echoed(OperatorHelpBed.CODE), "$what: not echoed")
            assertTrue(b.texts(l).none { it.contains(marker) }, "$what: the code in no row and no id")
            assertFalse(b.said()?.contains(marker) ?: false, "$what: the code not in the said line")
        }
    }

    /** Attack: the look again drawn at the wrong stages or asking twice; the moment missing, wrong or drawn at zero; the ended line not the screen's. */
    @Test
    fun theStages() {
        for (scene in OperatorHelpBed.PLAIN_SCENES + FakeScene.OPERATOR_HELP_NOT_GENUINE) {
            val b = OperatorHelpBed(scene)
            val screen = b.shown()
            val l = b.screens.rows
            val waits = screen.stage == OperatorHelpStage.HOLDING || screen.stage == OperatorHelpStage.AWAITING_OPERATOR
            assertEquals(waits, b.has(OperatorHelpBed.TRY_AGAIN, l), "$scene: the look again only while the request waits")
            if (waits) {
                val tryAgain = b.row<IphoneRow.Press>(OperatorHelpBed.TRY_AGAIN, l)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN).shown(), tryAgain.label.shown(), "$scene: its label")
                assertEquals(IphonePressStyle.SECOND, tryAgain.style, "$scene: the second style")
                assertEquals(emptyList<String>(), tryAgain.sends, "$scene: it sends nothing typed")
                b.api.hold = CompletableDeferred()
                tryAgain.tap.press(emptyMap())
                tryAgain.tap.press(emptyMap())
                assertNotNull(b.api.hold).complete(Unit)
                b.seen()
                assertSame(screen, b.api.refreshed.single(), "$scene: one look, for the screen at the tap")
                assertTrue(b.api.verified.isEmpty() && b.api.abandoned.isEmpty(), "$scene: nothing else asked")
            }
            if (screen.stage == OperatorHelpStage.VETOED) {
                val ended = assertNotNull(screen.endedLine, "$scene: the bed: an ended line")
                assertEquals(IphoneText.of(ended).shown(), b.row<IphoneRow.Line>(OperatorHelpBed.STAGE, l).text.shown(), "$scene: the screen's ended line")
            }
            if (screen.stage == OperatorHelpStage.HOLDING) {
                assertTrue(screen.holdEndsAtMs > 0, "$scene: the bed: an end time")
                assertEquals(screen.holdEndsAtMs, b.row<IphoneRow.Moment>(OperatorHelpBed.HOLD_ENDS, l).atMs, "$scene: the end time")
                val zero = b.drawn(b.made(holdEndsAtMs = 0))
                assertFalse(b.has(OperatorHelpBed.HOLD_ENDS, zero), "$scene: no moment at zero")
            } else {
                assertFalse(b.has(OperatorHelpBed.HOLD_ENDS, l), "$scene: no moment")
            }
            b.crashes.none()
        }

        val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING)
        val signed = b.drawn(b.made(keyChange = AssistKeyChange(b.shown().instance, true, 1_700_000_000_000L), answerReplaced = CopyKey.ASSIST_ANSWER_REPLACED))
        val ids = b.ids(signed)
        assertEquals(listOf(OperatorHelpBed.STAGE, OperatorHelpBed.KEY_CHANGE, OperatorHelpBed.ANSWER_REPLACED, OperatorHelpBed.HOLD_ENDS), ids.filter { it in setOf(OperatorHelpBed.STAGE, OperatorHelpBed.KEY_CHANGE, OperatorHelpBed.ANSWER_REPLACED, OperatorHelpBed.HOLD_ENDS) }, "a signed change and a replaced answer: beside the stage")
        assertEquals(IphoneLineLook.ERROR, b.row<IphoneRow.Line>(OperatorHelpBed.ANSWER_REPLACED, signed).look, "the replaced answer in the error look")
        assertEquals(IphoneText.of(CopyKey.ASSIST_ANSWER_REPLACED).shown(), b.row<IphoneRow.Line>(OperatorHelpBed.ANSWER_REPLACED, signed).text.shown(), "the replaced answer by its key")
        assertEquals(
            IphoneText.of(CopyKey.ASSIST_RECOVERY_KEY_ROTATED, daySlot(1_700_000_000_000L)).shown(),
            b.row<IphoneRow.Line>(OperatorHelpBed.KEY_CHANGE, signed).text.shown(),
            "the signed change by its key, with the day of the signature as the phone writes a day",
        )
        val unknown = b.drawn(b.made(keyChange = AssistKeyChange(b.shown().instance, true, 0L)))
        val unknownShown = b.row<IphoneRow.Line>(OperatorHelpBed.KEY_CHANGE, unknown).text.shown()
        assertEquals(IphoneText.of(CopyKey.ASSIST_RECOVERY_KEY_ROTATED, daySlot(0L)).shown(), unknownShown, "a change with no known time: the words for a time not known")
        assertFalse(unknownShown.contains("1970") || unknownShown.contains("1969"), "no day of 1969 or 1970")
        b.crashes.none()
    }

    /** Attack: the drop asking anything else or twice; a press kept from this list acting on another screen or on the same screen of another journey, or carrying what was typed. */
    @Test
    fun theDropAndNothingOnAnotherScreen() {
        val b = OperatorHelpBed()
        b.screens.rows
        b.screens.typed(OperatorHelpBed.CODE, OperatorHelpBed.TYPED)
        val keptVerify = b.row<IphoneRow.Press>(OperatorHelpBed.VERIFY)
        val keptDrop = b.row<IphoneRow.Press>(OperatorHelpBed.START_OVER)
        val screen = b.shown()
        keptDrop.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
        b.seen()
        assertSame(screen, b.api.abandoned.single(), "one drop, for the screen at the tap")
        assertTrue(b.api.verified.isEmpty() && b.api.refreshed.isEmpty(), "the drop asks nothing else")
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen")
        b.screens.rows
        fun none(what: String) {
            keptVerify.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
            keptDrop.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
            b.seen()
            assertEquals(1, b.api.asked(), "$what: nothing asked")
            assertTrue(b.screens.form.keptTexts.values.none { it.contains(OperatorHelpBed.TYPED.trim()) }, "$what: the code kept nowhere")
        }
        none("the first screen")

        b.askAgain()
        val again = b.screens.rows
        none("another journey")
        assertEquals("", b.screens.form.echoed(OperatorHelpBed.CODE), "another journey: no code stands")
        assertTrue(b.texts(again).none { it.contains(OperatorHelpBed.TYPED.trim()) }, "another journey: the code in no row")

        val w = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING)
        val keptLook = w.row<IphoneRow.Press>(OperatorHelpBed.TRY_AGAIN)
        w.row<IphoneRow.Press>(OperatorHelpBed.START_OVER).tap.press(emptyMap())
        w.seen()
        w.screens.rows
        keptLook.tap.press(emptyMap())
        w.seen()
        assertTrue(w.api.refreshed.isEmpty(), "a kept look after the drop asks nothing")
        assertEquals(1, w.api.abandoned.size, "the bed: one drop")
        b.crashes.none()
        w.crashes.none()
    }

    /** Attack: a press enabled or acting while the engine is busy, the verify not drawn busy. */
    @Test
    fun nothingWhileBusy() {
        for (scene in listOf(FakeScene.OPERATOR_HELP_CODE_NEEDED, FakeScene.OPERATOR_HELP_HOLDING)) {
            val b = OperatorHelpBed(scene)
            val kept = b.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) }
            b.holdBusy()
            val busy = b.screens.rows
            val presses = b.all(busy).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) }
            assertTrue(presses.isNotEmpty(), "$scene: the bed: presses")
            assertTrue(presses.none { it.enabled }, "$scene: no press enabled while busy")
            if (scene == FakeScene.OPERATOR_HELP_CODE_NEEDED) assertTrue(b.row<IphoneRow.Press>(OperatorHelpBed.VERIFY, busy).busy, "$scene: the verify drawn busy")
            val before = b.api.snapshot.entry
            for (p in kept + presses) p.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
            assertEquals(0, b.api.asked(), "$scene: nothing asked while busy")
            assertSame(before, b.api.snapshot.entry, "$scene: the screen stays on show")
            b.crashes.none()
        }
    }

    /** The ids of the stop's road over [snap]: the head rows, the line, the keys' way out for its own stop, the way out, the look again, the drop. */
    private fun stopIds(b: OperatorHelpBed, snap: AppSnapshot, line: CopyKey): List<String> {
        val screen = assertIs<EntryScreen.OperatorHelp>(snap.entry, "the bed: the request")
        return b.headIds(screen) + OperatorHelpBed.ST_LINE +
            (if (line == CopyKey.SIGN_IN_SERVER_KEYS_NOT_KNOWN_HERE) listOf(OperatorHelpBed.ST_KEYS_WAY_OUT) else emptyList()) +
            b.wayOutRows(snap).map { it.id } + OperatorHelpBed.ST_TRY_AGAIN + OperatorHelpBed.ST_START_OVER
    }

    /** Attack: a stop drawn as the not-drawn line or as another road; its line missing, of another stop or not in the error look; the keys' way out on the wrong stop; the way out not the one function's rows; a press of the wrong style or label; an id twice. */
    @Test
    fun eachStopAloneDrawsItsRoad() {
        val kept = keptAccount()
        var offers = 0
        for (key in OperatorHelpBed.STOPS) {
            for (scene in listOf(FakeScene.OPERATOR_HELP_HOLDING, FakeScene.OPERATOR_HELP_CODE_NEEDED)) {
                val b = OperatorHelpBed(scene)
                val snap = b.stopped(listOf(key), kept)
                val screen = assertIs<EntryScreen.OperatorHelp>(snap.entry)
                val l = b.drawn(snap)
                val all = b.all(l).map { it.id }
                assertEquals(all.size, all.toSet().size, "$key $scene: no two rows share an id: $all")
                assertEquals(stopIds(b, snap, key), b.ids(l), "$key $scene: the head rows, then the stop's road")
                assertTrue(b.ids(l).none { it.startsWith("notDrawn.") }, "$key $scene: no not-drawn line")
                assertTrue(
                    b.ids(l).none { it in OperatorHelpBed.PLAIN_ROAD || it.startsWith(OperatorHelpBed.KEY_CHANGED) || it.startsWith(OperatorHelpBed.UNKNOWN) },
                    "$key $scene: nothing of the other roads",
                )
                assertTrue(b.all(l).none { it is IphoneRow.Back }, "$key $scene: no way back")
                val line = b.row<IphoneRow.Line>(OperatorHelpBed.ST_LINE, l)
                assertEquals(IphoneText.of(key).shown(), line.text.shown(), "$key $scene: the stop's own line")
                assertEquals(IphoneLineLook.ERROR, line.look, "$key $scene: in the error look")
                if (key == CopyKey.SIGN_IN_SERVER_KEYS_NOT_KNOWN_HERE) {
                    val keys = b.row<IphoneRow.Line>(OperatorHelpBed.ST_KEYS_WAY_OUT, l)
                    assertEquals(IphoneSentences.placeholder(IphonePlaceholder.SIGN_IN_KEYS_WAY_OUT).shown(), keys.text.shown(), "$key $scene: by its placeholder")
                    assertEquals(IphoneLineLook.PLAIN, keys.look, "$key $scene: a plain line")
                } else {
                    assertFalse(b.has(OperatorHelpBed.ST_KEYS_WAY_OUT, l), "$key $scene: no keys' way out")
                }
                val way = b.wayOutRows(snap)
                if (screen.wayOut != null) {
                    assertTrue(way.isNotEmpty(), "$key $scene: the bed: the way out offers a press")
                    offers++
                }
                assertEquals(way.map(::drawnAs), b.all(l).filter { it.id.startsWith(OperatorHelpBed.WAY_OUT) }.map(::drawnAs), "$key $scene: the way out as the one function draws it")
                val tryAgain = b.row<IphoneRow.Press>(OperatorHelpBed.ST_TRY_AGAIN, l)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN).shown(), tryAgain.label.shown(), "$key $scene: the look again's label")
                assertEquals(IphonePressStyle.SECOND, tryAgain.style, "$key $scene: the look again in the second style")
                assertTrue(tryAgain.enabled && !tryAgain.busy, "$key $scene: the look again enabled, not busy")
                assertEquals(emptyList<String>(), tryAgain.sends, "$key $scene: it sends nothing typed")
                val drop = b.row<IphoneRow.Press>(OperatorHelpBed.ST_START_OVER, l)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.START_OVER).shown(), drop.label.shown(), "$key $scene: the drop's label")
                assertEquals(IphonePressStyle.QUIET, drop.style, "$key $scene: the drop quiet")
                assertTrue(drop.enabled && !drop.busy, "$key $scene: the drop enabled, not busy")
                assertEquals(emptyList<String>(), drop.sends, "$key $scene: it sends nothing typed")
                b.crashes.none()
            }
        }
        assertEquals(8, offers, "the bed: four stops offer a way out, at two stages")
    }

    /** Attack: the line of two stops set at once taken from another than the first set in the phone's other app's order. */
    @Test
    fun twoStopsSayTheFirstInOrder() {
        val kept = keptAccount()
        var pairs = 0
        for (i in OperatorHelpBed.STOPS.indices) {
            for (j in i + 1 until OperatorHelpBed.STOPS.size) {
                val first = OperatorHelpBed.STOPS[i]
                val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING)
                val snap = b.stopped(listOf(first, OperatorHelpBed.STOPS[j]), kept)
                val l = b.drawn(snap)
                assertEquals(IphoneText.of(first).shown(), b.row<IphoneRow.Line>(OperatorHelpBed.ST_LINE, l).text.shown(), "$first with ${OperatorHelpBed.STOPS[j]}: the first one's line")
                assertEquals(stopIds(b, snap, first), b.ids(l), "$first with ${OperatorHelpBed.STOPS[j]}: the stop's road")
                pairs++
                b.crashes.none()
            }
        }
        assertEquals(15, pairs, "the bed: every pair")
    }

    /** Attack: the look again asking twice per tap, for another screen, or anything else; the drop asking twice on a double tap or anything else; either reaching a sign-out or a removal. */
    @Test
    fun theStopsLookAgainAndDropAskOnlyTheirOwn() {
        val kept = keptAccount()
        for (key in OperatorHelpBed.STOPS) {
            val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING, own = true)
            val snap = b.stopped(listOf(key), kept)
            b.turn(snap)
            val screen = b.shown()
            val askBefore = b.screens.actions.signOutAskShown
            val tryAgain = b.row<IphoneRow.Press>(OperatorHelpBed.ST_TRY_AGAIN)
            b.api.hold = CompletableDeferred()
            tryAgain.tap.press(emptyMap())
            tryAgain.tap.press(emptyMap())
            assertNotNull(b.api.hold).complete(Unit)
            b.api.hold = null
            b.seen()
            assertSame(screen, b.api.refreshed.single(), "$key: one look for one run, for the screen at the tap")
            b.row<IphoneRow.Press>(OperatorHelpBed.ST_TRY_AGAIN).tap.press(emptyMap())
            b.seen()
            assertEquals(2, b.api.refreshed.size, "$key: a second tap, a second look")
            assertTrue(b.api.refreshed.all { it === screen }, "$key: each for the screen at the tap")
            assertTrue(b.api.verified.isEmpty() && b.api.abandoned.isEmpty(), "$key: the look again asks nothing else")
            assertEquals(askBefore, b.screens.actions.signOutAskShown, "$key: the look again opens no sign-out")
            assertSame(screen, b.shown(), "$key: the screen stays")
            val drop = b.row<IphoneRow.Press>(OperatorHelpBed.ST_START_OVER)
            drop.tap.press(emptyMap())
            drop.tap.press(emptyMap())
            b.seen()
            assertSame(screen, b.api.abandoned.single(), "$key: one drop on a double tap, for the screen at the tap")
            assertEquals(2, b.api.refreshed.size, "$key: the drop looks at nothing")
            assertTrue(b.api.verified.isEmpty(), "$key: no code sent")
            assertEquals(askBefore, b.screens.actions.signOutAskShown, "$key: the drop opens no sign-out")
            b.crashes.none()
        }
    }

    /** Attack: a press kept from the stop's road acting after the same journey's screen turned to another road. */
    @Test
    fun aKeptPressOfTheStopAsksNothingOnAnotherRoad() {
        val kept = keptAccount()
        val roads = listOf<(OperatorHelpBed) -> AppSnapshot>(
            { b -> b.made(keyChange = b.unsigned(), kept = kept) },
            { b -> b.made(requestUnknown = CopyKey.ASSIST_REQUEST_UNKNOWN, kept = kept) },
            { b -> b.made(kept = kept) },
        )
        for (key in OperatorHelpBed.STOPS) {
            for ((i, road) in roads.withIndex()) {
                val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING, own = true)
                val l = b.turn(b.stopped(listOf(key), kept))
                val kept1 = b.all(l).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) }
                assertTrue(kept1.size >= 2, "$key road $i: the bed: kept presses")
                val askBefore = b.screens.actions.signOutAskShown
                val other = b.turn(road(b))
                assertTrue(b.ids(other).none { it.startsWith(OperatorHelpBed.STOP) }, "$key road $i: the bed: another road on show")
                for (p in kept1) p.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
                b.seen()
                assertEquals(0, b.api.asked(), "$key road $i: a kept press of the stop asks nothing")
                assertEquals(askBefore, b.screens.actions.signOutAskShown, "$key road $i: no sign-out opened")
                b.crashes.none()
            }
        }
    }

    /** Attack: a press of the stop's road, the way out's included, enabled or acting while busy. */
    @Test
    fun nothingOfTheStopWhileBusy() {
        val kept = keptAccount()
        for (key in OperatorHelpBed.STOPS) {
            val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING, own = true)
            val free = b.turn(b.stopped(listOf(key), kept))
            val before = b.all(free).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) }
            val busySnap = b.stopped(listOf(key), kept, busy = true)
            val busy = b.turn(busySnap)
            assertEquals(stopIds(b, busySnap, key), b.ids(busy), "$key: the stop's road while busy")
            val presses = b.all(busy).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) }
            assertTrue(presses.size >= 2, "$key: the bed: presses")
            assertTrue(presses.none { it.enabled }, "$key: no press enabled while busy: ${presses.filter { it.enabled }.map { it.id }}")
            assertEquals(b.wayOutRows(busySnap).map(::drawnAs), b.all(busy).filter { it.id.startsWith(OperatorHelpBed.WAY_OUT) }.map(::drawnAs), "$key: the way out as the one function draws it while busy")
            val askBefore = b.screens.actions.signOutAskShown
            for (p in before + presses) p.tap.press(emptyMap())
            assertEquals(0, b.api.asked(), "$key: nothing asked while busy")
            assertEquals(askBefore, b.screens.actions.signOutAskShown, "$key: no sign-out opened while busy")
            b.crashes.none()
        }
    }

    /** Attack: a press kept from the plain list acting after the same journey's screen turned to another road; the rows drawing the plain way for such a screen. */
    @Test
    fun aKeptPressAfterTheScreenTurnsToAnotherRoadAsksNothing() {
        val account = keptAccount()
        val roads = listOf<(OperatorHelpBed) -> AppSnapshot>(
            { b -> b.made(keyChange = b.unsigned()) },
            { b -> b.made(requestUnknown = CopyKey.ASSIST_REQUEST_UNKNOWN) },
            { b -> b.made(anotherAccountKept = CopyKey.ASSIST_ANOTHER_ACCOUNT_KEPT, kept = account) },
            { b -> b.made(keptCopyDamaged = CopyKey.KEPT_COPY_DAMAGED, kept = account) },
            { b -> b.made(operatorAccountHeld = CopyKey.OPERATOR_ACCOUNT_HELD_HERE) },
        )
        for ((i, road) in roads.withIndex()) {
            for (scene in listOf(FakeScene.OPERATOR_HELP_HOLDING, FakeScene.OPERATOR_HELP_CODE_NEEDED)) {
                val b = OperatorHelpBed(scene, own = true)
                val l = b.screens.rows
                val keyBefore = l.screenKey
                val kept = b.all(l).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) }
                assertTrue(kept.isNotEmpty(), "road $i $scene: the bed: kept presses")
                val stop = road(b)
                b.api.turned.value = stop
                b.m.onSnapshot(stop)
                assertEquals(keyBefore, IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(stop), stop), "road $i $scene: the same key")
                assertTrue(b.m.snapshots.value === stop, "road $i $scene: the model holds the turned snapshot")
                val askBefore = b.screens.actions.signOutAskShown
                for (p in kept) p.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
                assertEquals(0, b.api.asked(), "road $i $scene: a kept press of the plain way asks nothing")
                assertEquals(askBefore, b.screens.actions.signOutAskShown, "road $i $scene: no sign-out opened")
                assertTrue(b.ids().none { it in OperatorHelpBed.PLAIN_ROAD }, "road $i $scene: nothing of the plain road on show")
                if (i >= 2) assertTrue(OperatorHelpBed.ST_LINE in b.ids(), "road $i $scene: the stop's road on show")
                b.crashes.none()
            }
        }
    }

    /** Attack: the code kept after a call that ended in a thrown fault. */
    @Test
    fun aFaultLetsTheCodeGo() {
        val b = OperatorHelpBed()
        b.api.fault = true
        b.screens.rows
        val reset = b.screens.form.resetOf(OperatorHelpBed.CODE)
        b.screens.typed(OperatorHelpBed.CODE, OperatorHelpBed.TYPED)
        b.row<IphoneRow.Press>(OperatorHelpBed.VERIFY).tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
        b.seen()
        assertEquals(listOf(OperatorHelpBed.TYPED.trim()), b.api.verified.map { it.code }, "sent once, trimmed")
        assertEquals(reset + 1, b.screens.form.resetOf(OperatorHelpBed.CODE), "the code is let go")
        assertFalse(b.screens.form.running(OperatorHelpBed.VERIFY), "the verify is over")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(OperatorHelpBed.TYPED.trim()) }, "the form keeps nothing of the code")
        assertEquals("", b.screens.form.echoed(OperatorHelpBed.CODE), "not echoed")
    }

    /** Attack: an ended stage not drawn plain, drawn without its own line, or offering a look again. */
    @Test
    fun theEndedStagesAreDrawnPlainWithoutTryAgain() {
        val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING)
        val expired = b.drawn(b.made(stage = OperatorHelpStage.EXPIRED))
        assertTrue(OperatorHelpBed.STAGE in b.ids(expired), "expired: drawn plain: ${b.ids(expired)}")
        assertFalse(b.has(OperatorHelpBed.TRY_AGAIN, expired), "expired: no look again")
        val expiredLine = b.row<IphoneRow.Line>(OperatorHelpBed.STAGE, expired).text.shown()
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELP_EXPIRED).shown(), expiredLine, "expired: its own line")

        val n = OperatorHelpBed(FakeScene.OPERATOR_HELP_NOT_GENUINE)
        assertEquals(OperatorHelpStage.DID_NOT_CHECK_OUT, n.shown().stage, "the bed: the answer did not check out")
        val l = n.screens.rows
        assertTrue(OperatorHelpBed.STAGE in n.ids(l), "did not check out: drawn plain: ${n.ids(l)}")
        assertFalse(n.has(OperatorHelpBed.TRY_AGAIN, l), "did not check out: no look again")
        assertNotEquals(expiredLine, n.row<IphoneRow.Line>(OperatorHelpBed.STAGE, l).text.shown(), "did not check out: its own line")
        b.crashes.none()
        n.crashes.none()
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
                    if (shown == EntryScreen.OperatorHelp::class) shownHere++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(shownHere >= 5, "the bed: scenes show the screen: $shownHere")
    }

    /** Attack: the warning missing, out of order or not in the error look; stop not the main press; an id twice; a row of another road drawn. */
    @Test
    fun anUnsignedKeyChangeDrawsTheWarning() {
        for (scene in listOf(FakeScene.OPERATOR_HELP_HOLDING, FakeScene.OPERATOR_HELP_CODE_NEEDED)) {
            val b = OperatorHelpBed(scene, own = true)
            val l = b.turn(b.made(keyChange = b.unsigned()))
            val screen = b.shown()
            val change = assertNotNull(screen.keyChange, "$scene: the bed: a key change")
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$scene: no two rows share an id: $all")
            val road = listOf(OperatorHelpBed.KC_TITLE, OperatorHelpBed.KC_BODY, OperatorHelpBed.KC_GAP, OperatorHelpBed.KC_STOP, OperatorHelpBed.KC_KEEP_WAITING)
            assertEquals(b.headIds(screen) + road, b.ids(l), "$scene: the head rows, then the warning")
            assertTrue(b.ids(l).none { it in OperatorHelpBed.PLAIN_ROAD || it.startsWith(OperatorHelpBed.UNKNOWN) }, "$scene: nothing of the other roads")
            assertTrue(b.all(l).none { it is IphoneRow.Back }, "$scene: no way back")
            val title = b.row<IphoneRow.Line>(OperatorHelpBed.KC_TITLE, l)
            assertEquals(IphoneSentences.line(assertNotNull(change.warningTitle)).shown(), title.text.shown(), "$scene: the warning's title")
            assertEquals(IphoneLineLook.ERROR, title.look, "$scene: the title in the error look")
            val body = b.row<IphoneRow.Line>(OperatorHelpBed.KC_BODY, l)
            assertEquals(IphoneText.of(assertNotNull(change.warningBody)).shown(), body.text.shown(), "$scene: the warning's body")
            assertEquals(IphoneLineLook.PLAIN, body.look, "$scene: the body plain")
            assertIs<IphoneRow.Gap>(b.all(l).single { it.id == OperatorHelpBed.KC_GAP }, "$scene: a gap")
            val stop = b.row<IphoneRow.Press>(OperatorHelpBed.KC_STOP, l)
            assertEquals(IphoneText.of(change.stop).shown(), stop.label.shown(), "$scene: the stop's label")
            assertEquals(IphonePressStyle.MAIN, stop.style, "$scene: stop is the main press")
            assertTrue(stop.enabled, "$scene: stop enabled")
            assertFalse(stop.busy, "$scene: stop not drawn busy")
            assertEquals(emptyList<String>(), stop.sends, "$scene: stop sends nothing typed")
            val keep = b.row<IphoneRow.Press>(OperatorHelpBed.KC_KEEP_WAITING, l)
            assertEquals(IphoneText.of(change.keepWaiting).shown(), keep.label.shown(), "$scene: the keep-waiting label")
            assertEquals(IphonePressStyle.QUIET, keep.style, "$scene: keep waiting quiet")
            assertTrue(keep.enabled, "$scene: keep waiting enabled")
            b.crashes.none()
        }
    }

    /** Attack: stop asking anything else, or twice on a double tap. */
    @Test
    fun theStopDropsTheRequestOnce() {
        val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING, own = true)
        b.turn(b.made(keyChange = b.unsigned()))
        val screen = b.shown()
        val stop = b.row<IphoneRow.Press>(OperatorHelpBed.KC_STOP)
        stop.tap.press(emptyMap())
        stop.tap.press(emptyMap())
        b.seen()
        assertSame(screen, b.api.abandoned.single(), "one drop, for the screen at the tap")
        assertTrue(b.api.verified.isEmpty() && b.api.refreshed.isEmpty(), "stop asks nothing else")
        b.crashes.none()
    }

    /** Attack: keep waiting reaching the engine; the look again missing, asking twice per tap, or for another screen; stop gone. */
    @Test
    fun keepWaitingSendsNothingAndTheLookAgainAsksOncePerTap() {
        val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING, own = true)
        b.turn(b.made(keyChange = b.unsigned()))
        val screen = b.shown()
        b.row<IphoneRow.Press>(OperatorHelpBed.KC_KEEP_WAITING).tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.asked(), "keep waiting reaches no engine call")
        val l = b.screens.rows
        val road = listOf(OperatorHelpBed.KC_TITLE, OperatorHelpBed.KC_BODY, OperatorHelpBed.KC_GAP, OperatorHelpBed.KC_STOP, OperatorHelpBed.KC_TRY_AGAIN)
        assertEquals(b.headIds(screen) + road, b.ids(l), "the look again in keep waiting's place, stop above it")
        assertEquals(IphonePressStyle.MAIN, b.row<IphoneRow.Press>(OperatorHelpBed.KC_STOP, l).style, "stop still the main press")
        val tryAgain = b.row<IphoneRow.Press>(OperatorHelpBed.KC_TRY_AGAIN, l)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN).shown(), tryAgain.label.shown(), "its label")
        assertEquals(IphonePressStyle.SECOND, tryAgain.style, "the second style")
        assertTrue(tryAgain.enabled, "enabled")
        assertEquals(emptyList<String>(), tryAgain.sends, "it sends nothing typed")
        b.api.hold = CompletableDeferred()
        tryAgain.tap.press(emptyMap())
        tryAgain.tap.press(emptyMap())
        assertNotNull(b.api.hold).complete(Unit)
        b.api.hold = null
        b.seen()
        assertSame(screen, b.api.refreshed.single(), "one look for one run, for the screen at the tap")
        b.row<IphoneRow.Press>(OperatorHelpBed.KC_TRY_AGAIN).tap.press(emptyMap())
        b.seen()
        assertEquals(2, b.api.refreshed.size, "a second tap, a second look")
        assertTrue(b.api.refreshed.all { it === screen }, "each for the screen at the tap")
        assertTrue(b.api.verified.isEmpty() && b.api.abandoned.isEmpty(), "nothing else asked")
        assertTrue(b.has(OperatorHelpBed.KC_STOP), "stop still stands")
        b.crashes.none()
    }

    /** Attack: the unknown request's line missing or not in the error look; wait or start again asking the wrong call or twice; a row of another road drawn. */
    @Test
    fun anUnknownRequestDrawsItsLineWaitAndStartAgain() {
        for (scene in listOf(FakeScene.OPERATOR_HELP_HOLDING, FakeScene.OPERATOR_HELP_CODE_NEEDED)) {
            val b = OperatorHelpBed(scene, own = true)
            val l = b.turn(b.made(requestUnknown = CopyKey.ASSIST_REQUEST_UNKNOWN))
            val screen = b.shown()
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$scene: no two rows share an id: $all")
            val road = listOf(OperatorHelpBed.UN_LINE, OperatorHelpBed.UN_WAIT, OperatorHelpBed.UN_START_AGAIN)
            assertEquals(b.headIds(screen) + road, b.ids(l), "$scene: the head rows, then the unknown request's road")
            assertTrue(b.ids(l).none { it in OperatorHelpBed.PLAIN_ROAD || it.startsWith(OperatorHelpBed.KEY_CHANGED) }, "$scene: nothing of the other roads")
            val line = b.row<IphoneRow.Line>(OperatorHelpBed.UN_LINE, l)
            assertEquals(IphoneText.of(assertNotNull(screen.requestUnknown)).shown(), line.text.shown(), "$scene: the screen's line")
            assertEquals(IphoneLineLook.ERROR, line.look, "$scene: in the error look")
            val wait = b.row<IphoneRow.Press>(OperatorHelpBed.UN_WAIT, l)
            assertEquals(IphoneText.of(CopyKey.ASSIST_REQUEST_UNKNOWN_WAIT).shown(), wait.label.shown(), "$scene: wait's label by its key")
            assertEquals(IphonePressStyle.SECOND, wait.style, "$scene: wait in the second style")
            assertTrue(wait.enabled, "$scene: wait enabled")
            val again = b.row<IphoneRow.Press>(OperatorHelpBed.UN_START_AGAIN, l)
            assertEquals(IphoneText.of(CopyKey.ASSIST_REQUEST_UNKNOWN_START_AGAIN).shown(), again.label.shown(), "$scene: start again's label by its key")
            assertEquals(IphonePressStyle.QUIET, again.style, "$scene: start again quiet")
            assertTrue(again.enabled, "$scene: start again enabled")
            b.api.hold = CompletableDeferred()
            wait.tap.press(emptyMap())
            wait.tap.press(emptyMap())
            assertNotNull(b.api.hold).complete(Unit)
            b.api.hold = null
            b.seen()
            assertSame(screen, b.api.refreshed.single(), "$scene: one look, for the screen at the tap")
            assertTrue(b.api.abandoned.isEmpty(), "$scene: wait drops nothing")
            val drop = b.row<IphoneRow.Press>(OperatorHelpBed.UN_START_AGAIN)
            drop.tap.press(emptyMap())
            drop.tap.press(emptyMap())
            b.seen()
            assertSame(screen, b.api.abandoned.single(), "$scene: one drop, for the screen at the tap")
            assertEquals(1, b.api.refreshed.size, "$scene: start again looks at nothing")
            assertTrue(b.api.verified.isEmpty(), "$scene: no code sent")
            b.crashes.none()
        }
    }

    /** Attack: the roads taken in another order than the phone's other app: a stop or an unknown request above the warning, a stop above the unknown request. */
    @Test
    fun theRoadsInOrder() {
        val b = OperatorHelpBed(FakeScene.OPERATOR_HELP_HOLDING)
        val screen = b.shown()
        val warning = listOf(OperatorHelpBed.KC_TITLE, OperatorHelpBed.KC_BODY, OperatorHelpBed.KC_GAP, OperatorHelpBed.KC_STOP, OperatorHelpBed.KC_KEEP_WAITING)
        val unknown = listOf(OperatorHelpBed.UN_LINE, OperatorHelpBed.UN_WAIT, OperatorHelpBed.UN_START_AGAIN)
        val all = b.drawn(b.made(keyChange = b.unsigned(), requestUnknown = CopyKey.ASSIST_REQUEST_UNKNOWN, anotherAccountKept = CopyKey.ASSIST_ANOTHER_ACCOUNT_KEPT))
        assertEquals(b.headIds(screen) + warning, b.ids(all), "the warning above every other road")
        val two = b.drawn(b.made(requestUnknown = CopyKey.ASSIST_REQUEST_UNKNOWN, keptCopyDamaged = CopyKey.KEPT_COPY_DAMAGED))
        assertEquals(b.headIds(screen) + unknown, b.ids(two), "the unknown request above a stop")
        for (key in OperatorHelpBed.STOPS) {
            val withWarning = b.drawn(b.stopped(listOf(key), keyChange = b.unsigned()))
            assertEquals(b.headIds(screen) + warning, b.ids(withWarning), "$key with the warning: the warning only")
            val withUnknown = b.drawn(b.stopped(listOf(key), requestUnknown = CopyKey.ASSIST_REQUEST_UNKNOWN))
            assertEquals(b.headIds(screen) + unknown, b.ids(withUnknown), "$key with an unknown request: its road only")
            val stopSnap = b.stopped(listOf(key))
            val stop = b.drawn(stopSnap)
            assertEquals(stopIds(b, stopSnap, key), b.ids(stop), "$key alone: the stop's road")
            assertTrue(b.ids(stop).none { it.startsWith("notDrawn.") }, "$key alone: no not-drawn line")
            val direct = IphoneEntryRows.operatorHelp(b.screens.form, "bed", { stopSnap }, b.screens.actions)
            assertEquals(stopIds(b, stopSnap, key), b.ids(direct), "$key alone: the rows themselves")
        }
        val signedSnap = b.made(keyChange = AssistKeyChange(screen.instance, true, 1_700_000_000_000L))
        val signed = b.drawn(signedSnap)
        assertEquals(expectedIds(assertIs<EntryScreen.OperatorHelp>(signedSnap.entry)), b.ids(signed), "a signed change: the plain road")
        assertTrue(OperatorHelpBed.KEY_CHANGE in b.ids(signed), "a signed change: its one line")
        assertTrue(b.ids(signed).none { it.startsWith(OperatorHelpBed.KEY_CHANGED) || it.startsWith(OperatorHelpBed.UNKNOWN) }, "a signed change: no warning")
        b.crashes.none()
    }

    /** Attack: a press kept from a warning road acting after the screen turned to the plain road; a press of a warning road enabled or acting while busy; stop not drawn busy. */
    @Test
    fun theWarningRoadsKeptPressesAndBusy() {
        val roads = listOf<(OperatorHelpBed, Boolean) -> AppSnapshot>(
            { b, busy -> b.made(keyChange = b.unsigned(), busy = busy) },
            { b, busy -> b.made(requestUnknown = CopyKey.ASSIST_REQUEST_UNKNOWN, busy = busy) },
        )
        for ((i, road) in roads.withIndex()) {
            for (scene in listOf(FakeScene.OPERATOR_HELP_HOLDING, FakeScene.OPERATOR_HELP_CODE_NEEDED)) {
                val b = OperatorHelpBed(scene, own = true)
                val plain = b.api.snapshot
                val l = b.turn(road(b, false))
                val kept = ArrayList(b.all(l).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) })
                if (i == 0) {
                    b.row<IphoneRow.Press>(OperatorHelpBed.KC_KEEP_WAITING, l).tap.press(emptyMap())
                    kept += b.row<IphoneRow.Press>(OperatorHelpBed.KC_TRY_AGAIN)
                }
                assertTrue(kept.size >= 2, "road $i $scene: the bed: kept presses")
                b.turn(plain)
                assertTrue(OperatorHelpBed.STAGE in b.ids(), "road $i $scene: the bed: the plain road again")
                for (p in kept) p.tap.press(mapOf(OperatorHelpBed.CODE to OperatorHelpBed.TYPED))
                b.seen()
                assertEquals(0, b.api.asked(), "road $i $scene: a kept press of a warning road asks nothing on the plain road")

                val n = OperatorHelpBed(scene, own = true)
                val free = n.turn(road(n, false))
                val before = n.all(free).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) }
                val busy = n.turn(road(n, true))
                val presses = n.all(busy).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(OperatorHelpBed.PREFIX) }
                assertTrue(presses.isNotEmpty(), "road $i $scene: the bed: presses")
                assertTrue(presses.none { it.enabled }, "road $i $scene: no press enabled while busy")
                if (i == 0) assertTrue(n.row<IphoneRow.Press>(OperatorHelpBed.KC_STOP, busy).busy, "road $i $scene: stop drawn busy")
                for (p in before + presses) p.tap.press(emptyMap())
                assertEquals(0, n.api.asked(), "road $i $scene: nothing asked while busy")
                b.crashes.none()
                n.crashes.none()
            }
        }
    }
}
