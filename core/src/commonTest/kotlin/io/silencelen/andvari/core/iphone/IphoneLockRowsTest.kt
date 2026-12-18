package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping each unlock and each "sign in again" asked for, answering [answer] where it is set, holding
 * an unlock until [hold] completes where it is set, and throwing where [throwing] is set.
 */
private class LockRecorder(val inner: FaultyEngine) : AppApi by inner {
    val unlocks = ArrayList<Pair<LockedScreen, String>>()
    val signInAgains = ArrayList<LockedScreen>()
    var answer: VaultUnlockResult? = null
    var hold: CompletableDeferred<VaultUnlockResult>? = null
    var throwing = false

    override suspend fun unlock(screen: LockedScreen, password: String): VaultUnlockResult {
        unlocks += screen to password
        hold?.let { return it.await() }
        if (throwing) throw IllegalStateException("the engine's fault")
        return answer ?: inner.unlock(screen, password)
    }

    override fun signInAgain(screen: LockedScreen) {
        signInAgains += screen
        inner.signInAgain(screen)
    }
}

/** The iPhone's model and screens over a locked account, and a snapshot the case can set by hand. */
private class LockBed(scene: FakeScene = FakeScene.LOCKED) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = LockRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    /** The snapshot a hand-built list reads; null reads the engine's. */
    var set: AppSnapshot? = null
    val now: () -> AppSnapshot = { set ?: api.snapshot }

    /** A form whose taps hold whatever the screen's key is now, so that a hand-built list can be tapped. */
    val form = IphoneForm(m, null, {}, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun shown(): LockedScreen = assertNotNull(api.snapshot.locked, "the bed: the lock screen is on show")

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun list(): IphoneRowList = IphoneLockRows.locked(form, m, "case", now, screens.actions)

    /** Another lock screen object of the account on show, with these flags. */
    fun other(quick: Boolean = false, signedOut: Boolean = false, deletion: Boolean = false): LockedScreen =
        LockedScreen(shown().prompt, quick, signedOut, false, deletion)

    /** [locked] set as the lock screen on show, with the server's card replaced by [card] where it is given. */
    fun lockWith(locked: LockedScreen, busy: Boolean = false, card: InstanceCardState? = null): LockedScreen {
        val s = api.snapshot
        val inst = s.instance?.let { if (card == null) it else InstanceSnapshot(it.label, card, it.details) }
        set = AppSnapshot(AppPhase.LOCKED, null, locked, null, inst, s.oldData, busy)
        return locked
    }

    fun presses(list: IphoneRowList): List<IphoneRow.Press> = all(list).filterIsInstance<IphoneRow.Press>()

    /** Every text the list shows or keys by: its key, each row's id, and each row's own words. */
    fun texts(list: IphoneRowList): List<String> {
        val out = arrayListOf(list.screenKey)
        for (r in all(list)) {
            out += r.id
            when (r) {
                is IphoneRow.Title -> out += r.text.shown()
                is IphoneRow.Line -> out += r.text.shown()
                is IphoneRow.Press -> {
                    out += r.label.shown()
                    r.under?.let { out += it.shown() }
                }
                is IphoneRow.Notice -> {
                    out += r.text.shown()
                    r.dismiss?.let { out += it.label.shown() }
                    r.action?.let { out += it.label.shown() }
                }
                is IphoneRow.Input -> out += r.label.shown()
                is IphoneRow.Waiting -> out += r.text.shown()
                is IphoneRow.Ask -> out += r.question.shown()
                else -> Unit
            }
        }
        return out
    }

    companion object {
        const val TITLE = "lock.title"
        const val FIELD = "lock.password"
        const val UNLOCK = "lock.unlock"
        const val UNLOCKING = "lock.unlocking"
        const val CARD_LINE = "lock.card.line"
        const val END = "lock.end"
        const val SIGN_IN_AGAIN = "lock.signInAgain"
        const val SIGN_OUT = "lock.signOut"
        const val FORGET = "lock.forget.forget"
        const val DELETION = "lock.deletion.notDrawn"
    }
}

/**
 * The lock screen drawn as rows in the phone's order: the title, the server's stop, the end and the account's lines, the
 * password field and its unlock, the second ways on, the sign-out. The typed text goes to the engine once per press, for
 * the lock screen on show, and nowhere else.
 */
class IphoneLockRowsTest {
    private fun placeholderOf(t: IphoneText, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(t, what).placeholder

    /** Attack: a row missing or twice, the not-drawn line of the whole screen kept, or a quiet line that brings a press. */
    @Test
    fun theLockScreenDrawsItsRowsAndEachLaterPieceOneQuietLine() {
        val b = LockBed()
        val plain = b.lockWith(b.other())
        val l = b.list()
        val ids = b.ids(l)
        assertEquals(ids.distinct(), ids, "no id twice: $ids")
        assertEquals(listOf("lock.mark", TITLE_FIRST), ids.take(2), "the Mark, then the title")
        val field = b.row<IphoneRow.Input>(LockBed.FIELD, l)
        assertEquals(IphoneInputKind.MASTER_PASSWORD, field.kind, "a secret field")
        assertEquals(IphonePlaceholder.PASSWORD_FIELD, placeholderOf(field.label, "the field's label"))
        assertEquals(LockBed.UNLOCK, field.returnKey, "the return key unlocks")
        val unlock = b.row<IphoneRow.Press>(LockBed.UNLOCK, l)
        assertSame(IphonePlaceholder.UNLOCK_BUTTON, placeholderOf(unlock.label, "the unlock's label"))
        assertEquals(IphonePressStyle.MAIN, unlock.style, "the main press")
        assertEquals(listOf(LockBed.FIELD), unlock.sends, "it sends the field")
        assertTrue(unlock.enabled && !unlock.busy, "enabled, not busy")
        val signOut = b.row<IphoneRow.Press>(LockBed.SIGN_OUT, l)
        assertSame(IphonePlaceholder.SIGN_OUT, placeholderOf(signOut.label, "the sign-out's label"))
        assertTrue(b.all(l).none { it is IphoneRow.Ask }, "the sign-out question closed")
        assertTrue(ids.none { it.startsWith("notDrawn.") }, "no not-drawn line of the screen: $ids")
        assertTrue(ids.none { it == LockBed.END || it == LockBed.SIGN_IN_AGAIN || it == LockBed.CARD_LINE || it.endsWith(".notDrawn") }, "nothing else: $ids")
        val plainPresses = b.presses(l).map { it.id }
        assertEquals(listOf(LockBed.UNLOCK, LockBed.SIGN_OUT), plainPresses, "the presses of a plain lock")
        assertSame(plain, b.now().locked, "the bed: the plain lock on show")

        val shownList = b.screens.rows
        assertTrue(b.ids(shownList).none { it.startsWith("notDrawn.") }, "the screen on show draws it: ${b.ids(shownList)}")
        assertTrue(b.ids(shownList).all { it.startsWith("lock.") }, "its own rows: ${b.ids(shownList)}")

        val stopped = LockBed(FakeScene.LOCKED_SERVER_STOPPED)
        val sl = stopped.screens.rows
        val card = stopped.row<IphoneRow.Line>(LockBed.CARD_LINE, sl)
        assertEquals(IphoneLineLook.ERROR, card.look, "the stop in the error look")
        assertEquals(IphoneText.of(CopyKey.CARD_FORK).shown(), card.text.shown(), "the stop's line")
        stopped.crashes.none()

        val ended = LockBed()
        ended.lockWith(ended.other(signedOut = true))
        val el = ended.list()
        val end = ended.row<IphoneRow.Line>(LockBed.END, el)
        assertSame(IphonePlaceholder.SIGNED_OUT_BY_SERVER, placeholderOf(end.text, "the end line"))
        val again = ended.row<IphoneRow.Press>(LockBed.SIGN_IN_AGAIN, el)
        assertSame(IphonePlaceholder.SIGN_IN_AGAIN, placeholderOf(again.label, "the sign-in-again label"))
        assertEquals(IphonePressStyle.SECOND, again.style, "a second-style press")
        ended.crashes.none()

        // The offer to forget after an unknown deletion is drawn now: where the engine gives no check, nothing stands in its place.
        val unknown = LockBed()
        unknown.lockWith(unknown.other(deletion = true))
        val ul = unknown.list()
        val uids = unknown.ids(ul)
        assertTrue(uids.none { it == LockBed.DELETION || it.endsWith(".notDrawn") || it.startsWith("lock.deletionForget") }, "no offer and no quiet line: $uids")
        assertEquals(plainPresses, unknown.presses(ul).map { it.id }, "unknown deletion: no press of its own")
        unknown.crashes.none()
        // A damaged record: no quiet line; the forget press stands where Android draws its button.
        val damaged = LockBed()
        damaged.lockWith(damaged.other(), card = InstanceCardState.Damaged())
        val dl = damaged.list()
        val dids = damaged.ids(dl)
        assertTrue(dids.none { it.endsWith(".notDrawn") }, "damaged record: no quiet line: $dids")
        assertEquals(listOf(LockBed.UNLOCK, LockBed.FORGET, LockBed.SIGN_OUT).sorted(), damaged.presses(dl).map { it.id }.sorted(), "damaged record: the forget press beside the plain ones")
        assertEquals(dids.distinct(), dids, "damaged record: no id twice")
        damaged.crashes.none()
        b.crashes.none()
    }

    /** Attack: the typed text not sent, sent twice on a double tap, sent for another screen, or an empty field asking. */
    @Test
    fun anUnlockAsksOnceWithTheTextAndTheScreenOnShow() {
        val b = LockBed()
        val shown = b.shown()
        val p = b.row<IphoneRow.Press>(LockBed.UNLOCK, b.screens.rows)
        p.tap.press(mapOf(LockBed.FIELD to "not the one"))
        b.seen()
        assertEquals(1, b.api.unlocks.size, "asked once")
        assertSame(shown, b.api.unlocks.single().first, "with the screen on show")
        assertEquals("not the one", b.api.unlocks.single().second, "with the typed text")
        b.crashes.none()

        val held = LockBed()
        val hold = CompletableDeferred<VaultUnlockResult>()
        held.api.hold = hold
        val hp = held.row<IphoneRow.Press>(LockBed.UNLOCK, held.screens.rows)
        hp.tap.press(mapOf(LockBed.FIELD to "first"))
        hp.tap.press(mapOf(LockBed.FIELD to "first"))
        held.row<IphoneRow.Press>(LockBed.UNLOCK, held.screens.rows).tap.press(mapOf(LockBed.FIELD to "first"))
        assertEquals(1, held.api.unlocks.size, "a double tap asks once while the first is under way")
        hold.complete(VaultUnlockResult.WRONG_PASSWORD)
        held.seen()
        assertEquals(1, held.api.unlocks.size, "still once")
        held.crashes.none()

        val empty = LockBed()
        val ep = empty.row<IphoneRow.Press>(LockBed.UNLOCK, empty.screens.rows)
        ep.tap.press(mapOf(LockBed.FIELD to ""))
        ep.tap.press(emptyMap())
        assertTrue(empty.api.unlocks.isEmpty(), "an empty field asks nothing")
        empty.crashes.none()
    }

    /** Attack: the typed text kept in a row, an id, the list's key, the said line or an echo. */
    @Test
    fun theTypedTextIsNowhereAfterAPress() {
        val typed = "Zq7-lock-typed-text-91"
        for (answer in listOf(VaultUnlockResult.WRONG_PASSWORD, VaultUnlockResult.FAILED, VaultUnlockResult.STALE)) {
            val b = LockBed()
            b.api.answer = answer
            b.row<IphoneRow.Press>(LockBed.UNLOCK, b.screens.rows).tap.press(mapOf(LockBed.FIELD to typed))
            b.seen()
            assertEquals(typed, b.api.unlocks.single().second, "$answer: the bed: sent")
            for (l in listOf(b.screens.rows, b.list())) {
                val found = b.texts(l).filter { it.contains(typed) }
                assertTrue(found.isEmpty(), "$answer: nowhere in the list: $found")
            }
            val said = b.m.saidOn(b.api.snapshot)
            val words = said?.let { IphoneSentences.said(it) }?.shown().orEmpty()
            assertFalse(words.contains(typed), "$answer: not in the said line")
            assertEquals("", b.form.echoed(LockBed.FIELD), "$answer: never echoed")
            b.crashes.none()
        }
        // While the unlock is under way, and after its answer.
        val held = LockBed()
        val hold = CompletableDeferred<VaultUnlockResult>()
        held.api.hold = hold
        held.row<IphoneRow.Press>(LockBed.UNLOCK, held.screens.rows).tap.press(mapOf(LockBed.FIELD to typed))
        assertEquals(typed, held.api.unlocks.single().second, "under way: the bed: sent")
        for (phase in listOf("under way", "answered")) {
            for (l in listOf(held.screens.rows, held.list())) {
                val found = held.texts(l).filter { it.contains(typed) }
                assertTrue(found.isEmpty(), "$phase: nowhere in the list: $found")
            }
            if (phase == "under way") {
                hold.complete(VaultUnlockResult.WRONG_PASSWORD)
                held.seen()
            }
        }
        assertEquals("", held.form.echoed(LockBed.FIELD), "never echoed")
        held.crashes.none()
    }

    /** Opens the lock screen's sign-out question as a press does, and reads the list again. */
    private fun openedQuestion(b: LockBed): IphoneRow.Ask {
        b.lockWith(b.other())
        b.row<IphoneRow.Press>(LockBed.SIGN_OUT, b.list()).tap.press(emptyMap())
        return assertNotNull(b.all(b.list()).filterIsInstance<IphoneRow.Ask>().singleOrNull(), "the bed: the question open")
    }

    /** Attack: the lock screen's question without Android's title, body or word for no. */
    @Test
    fun theSignOutQuestionOnTheLockScreenAsksWithAndroidsTexts() {
        val b = LockBed()
        val ask = openedQuestion(b)
        assertSame(IphonePlaceholder.SIGN_OUT_CONFIRM, placeholderOf(ask.question, "the title"))
        val body = ask.body.filter { it.id.endsWith(".body") }
        assertEquals(1, body.size, "one body line: ${ask.body.map { it.id }}")
        val line = assertIs<IphoneRow.Line>(body.single())
        assertEquals(IphoneLineLook.PLAIN, line.look, "a plain line")
        assertSame(IphonePlaceholder.SIGN_OUT_BODY, placeholderOf(line.text, "the body"))
        assertTrue(ask.body.none { it.id.endsWith(".warning") }, "no warning")
        assertSame(IphonePlaceholder.STAY_SIGNED_IN, placeholderOf(ask.no.label, "the no"))
        b.faulty.asked.clear()
        b.list()
        assertTrue(b.faulty.asked.none { it.startsWith("signOut") }, "nothing asked before the yes: ${b.faulty.asked}")
        b.crashes.none()
    }

    /** Attack: the second step or a copy that cannot be opened drawn with the first step's body, or with the engine's word for no. */
    @Test
    fun theSecondStepAndTheUnopenableCopyKeepAndroidsWordForNoAndNoBody() {
        val b = LockBed(FakeScene.VAULTS)
        b.faulty.fake.offlineSave("Bank")
        b.faulty.fake.lock()
        b.seen()
        val first = openedQuestion(b)
        assertTrue(first.body.any { it.id.endsWith(".body") }, "the first step: the body")
        first.yes.tap.press(emptyMap())
        assertEquals(SignOutStep.SECOND, b.screens.actions.signOutAskShown.step, "the bed: the second step")
        val second = assertNotNull(b.all(b.list()).filterIsInstance<IphoneRow.Ask>().singleOrNull(), "the second step's question")
        assertTrue(second.body.none { it.id.endsWith(".body") }, "the second step: no body: ${second.body.map { it.id }}")
        assertSame(IphonePlaceholder.STAY_SIGNED_IN, placeholderOf(second.no.label, "the second step's no"))
        b.crashes.none()

        val u = LockBed(FakeScene.VAULTS)
        u.faulty.fake.lock()
        u.faulty.fake.script.openingFails(true)
        u.seen()
        val stuck = openedQuestion(u)
        assertTrue(u.screens.actions.signOutAskShown.check?.unopenableCopy == true, "the bed: the copy cannot be opened")
        assertTrue(stuck.body.none { it.id.endsWith(".body") }, "no body over a copy that cannot be opened: ${stuck.body.map { it.id }}")
        assertSame(IphonePlaceholder.STAY_SIGNED_IN, placeholderOf(stuck.no.label, "the no over a copy that cannot be opened"))
        u.crashes.none()
    }

    /** Attack: the field kept after an answer, emptied twice, emptied after a throw, or a press left busy. */
    @Test
    fun everyAnswerEmptiesTheFieldOnceAndAThrowDoesNot() {
        val answers = listOf<VaultUnlockResult?>(null, VaultUnlockResult.WRONG_PASSWORD, VaultUnlockResult.STALE, VaultUnlockResult.FAILED)
        for (answer in answers) {
            val b = LockBed()
            b.api.answer = answer
            val typed = if (answer == null) FakeScenes.PASSWORD else "not the one"
            b.row<IphoneRow.Press>(LockBed.UNLOCK, b.list()).tap.press(mapOf(LockBed.FIELD to typed))
            b.seen()
            assertEquals(1, b.api.unlocks.size, "$answer: asked once")
            assertEquals(1, b.form.resetOf(LockBed.FIELD), "$answer: the field emptied once")
            assertFalse(b.form.running(LockBed.UNLOCK), "$answer: the press free")
            val l = b.list()
            assertTrue(b.presses(l).none { it.busy }, "$answer: no press busy")
            assertTrue(b.screens.rows.rows.isNotEmpty(), "$answer: a list")
            if (answer == null) assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: opened")
            b.crashes.none()
        }
        val t = LockBed()
        t.api.throwing = true
        t.row<IphoneRow.Press>(LockBed.UNLOCK, t.list()).tap.press(mapOf(LockBed.FIELD to "typed"))
        t.seen()
        assertEquals(1, t.api.unlocks.size, "the bed: asked")
        assertEquals(0, t.form.resetOf(LockBed.FIELD), "a throw keeps the field")
        assertFalse(t.form.running(LockBed.UNLOCK), "the press free after a throw")
        t.crashes.none()
    }

    /** Attack: the two answers with words of their own said as the result's name, or another refusal said otherwise. */
    @Test
    fun theUnlocksAnswersAreSaidInTheirOwnWords() {
        val own = mapOf(VaultUnlockResult.WRONG_PASSWORD to IphonePlaceholder.UNLOCK_WRONG_PASSWORD, VaultUnlockResult.STALE to IphonePlaceholder.UNLOCK_STALE)
        for ((answer, ph) in own) {
            val b = LockBed()
            b.api.answer = answer
            b.row<IphoneRow.Press>(LockBed.UNLOCK, b.screens.rows).tap.press(mapOf(LockBed.FIELD to "typed"))
            b.seen()
            val said = assertNotNull(b.m.saidOn(b.api.snapshot), "$answer: said")
            assertSame(ph, placeholderOf(assertNotNull(IphoneSentences.said(said), "$answer: words"), "$answer"), "$answer: its own words")
            b.crashes.none()
        }
        val b = LockBed()
        b.row<IphoneRow.Press>(LockBed.UNLOCK, b.screens.rows).tap.press(mapOf(LockBed.FIELD to "not the one"))
        b.seen()
        assertSame(VaultUnlockResult.WRONG_PASSWORD, b.m.saidOn(b.api.snapshot)?.result, "the bed: the engine's own refusal")
        assertSame(IphonePlaceholder.UNLOCK_WRONG_PASSWORD, placeholderOf(assertNotNull(IphoneSentences.said(assertNotNull(b.m.saidOn(b.api.snapshot)))), "engine"))
        b.crashes.none()
        for (answer in listOf(VaultUnlockResult.FAILED, VaultUnlockResult.SERVER_STOPPED, VaultUnlockResult.IDENTITY_FAULT)) {
            val c = LockBed()
            c.api.answer = answer
            c.row<IphoneRow.Press>(LockBed.UNLOCK, c.screens.rows).tap.press(mapOf(LockBed.FIELD to "typed"))
            c.seen()
            val said = assertNotNull(c.m.saidOn(c.api.snapshot), "$answer: said")
            val expected = answer.sentence?.let { IphoneText.of(it) } ?: IphoneText.forResult(answer, said.retryAfterSeconds)
            assertEquals(assertNotNull(expected, "$answer: words").shown(), IphoneSentences.said(said)?.shown(), "$answer: the result's own sentence")
            c.crashes.none()
        }
    }

    /** Attack: a press kept from one lock screen acting on another lock screen, the entry or the open vault. */
    @Test
    fun keptPressesAskNothingOnceAnotherScreenIsOnShow() {
        val ons: List<Pair<String, (LockBed) -> AppSnapshot>> = listOf(
            "another lock screen" to { b -> b.lockWith(b.other(signedOut = true)); assertNotNull(b.set) },
            "the entry" to { _ -> fake(FakeScene.FIRST_RUN).snapshot },
            "the open vault" to { _ -> openVault().first.snapshot },
        )
        for ((what, on) in ons) {
            val b = LockBed()
            b.lockWith(b.other(signedOut = true))
            val first = b.list()
            val unlock = b.row<IphoneRow.Press>(LockBed.UNLOCK, first)
            val again = b.row<IphoneRow.Press>(LockBed.SIGN_IN_AGAIN, first)
            b.row<IphoneRow.Press>(LockBed.SIGN_OUT, first).tap.press(emptyMap())
            val ask = assertNotNull(b.all(b.list()).filterIsInstance<IphoneRow.Ask>().singleOrNull(), "$what: the bed: the question open")
            val yes = ask.yes
            assertTrue(yes.enabled, "$what: the bed: the yes enabled")
            b.set = on(b)
            b.faulty.asked.clear()
            unlock.tap.press(mapOf(LockBed.FIELD to "typed"))
            again.tap.press(emptyMap())
            yes.tap.press(emptyMap())
            assertTrue(b.api.unlocks.isEmpty(), "$what: no unlock asked")
            assertTrue(b.api.signInAgains.isEmpty(), "$what: no sign-in again asked")
            assertTrue(b.faulty.asked.none { it.startsWith("signOut") }, "$what: no sign-out asked: ${b.faulty.asked}")
            b.crashes.none()
        }
        // The same presses act while their own lock screen is on show.
        val c = LockBed()
        val mine = c.lockWith(c.other(signedOut = true))
        c.row<IphoneRow.Press>(LockBed.SIGN_IN_AGAIN, c.list()).tap.press(emptyMap())
        assertEquals(listOf(mine), c.api.signInAgains, "the sign-in again for the screen on show")
        c.crashes.none()
    }

    /** Attack: a scene that builds no list, a locked scene left to another screen, or a press enabled while busy. */
    @Test
    fun everySceneBuildsAListAndBusyEnablesNothing() {
        var locked = 0
        for (scene in FakeScene.entries) {
            val b = LockBed(scene)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            if (b.api.snapshot.phase == AppPhase.LOCKED) {
                locked++
                val own = b.ids(l)
                assertTrue(own.isNotEmpty() && own.all { it.startsWith("lock.") }, "$scene: the lock screen's rows: $own")
            }
            b.crashes.none()
        }
        assertTrue(locked >= 2, "the bed: the locked scenes: $locked")
        for (s in listOf(FakeScene.LOCKED, FakeScene.LOCKED_SERVER_STOPPED)) assertEquals(AppPhase.LOCKED, LockBed(s).api.snapshot.phase, "$s: locked")

        val b = LockBed()
        b.lockWith(b.other(quick = true, signedOut = true), busy = true)
        val l = b.list()
        assertTrue(b.presses(l).isNotEmpty(), "the bed: presses")
        assertTrue(b.presses(l).none { it.enabled }, "no press enabled while busy: ${b.presses(l).filter { it.enabled }.map { it.id }}")
        assertTrue(b.row<IphoneRow.Press>(LockBed.UNLOCK, l).busy, "the unlock drawn busy")
        assertSame(IphonePlaceholder.UNLOCKING, placeholderOf(b.row<IphoneRow.Waiting>(LockBed.UNLOCKING, l).text, "the waiting row"))
        b.row<IphoneRow.Press>(LockBed.UNLOCK, l).tap.press(mapOf(LockBed.FIELD to "typed"))
        assertTrue(b.api.unlocks.isEmpty(), "nothing asked while busy")
        assertNull(b.all(b.list()).firstOrNull { it.id == LockBed.UNLOCKING && !b.now().busy }, "the bed: the waiting row only while busy")
        b.crashes.none()
    }

    private companion object {
        const val TITLE_FIRST = LockBed.TITLE
    }
}
