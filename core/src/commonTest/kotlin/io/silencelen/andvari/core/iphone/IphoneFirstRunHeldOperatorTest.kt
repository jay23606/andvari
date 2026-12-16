package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionOutcomeUnknownNotice
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.LateRecoveryNotice
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.RecoveryRoute
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The account a verified card names as its server's operator, held locked on this phone, drawn on the first screen: a
 * notice in the shared code's words that no close takes away, whose one action only opens the question; the question
 * over the screen, whose danger answer alone removes the account, and only the account it was asked about.
 */
class IphoneFirstRunHeldOperatorTest {
    private val held = "firstRun.heldOperator"
    private val remove = "firstRun.heldOperator.remove"
    private val ask = "firstRun.heldOperator.ask"
    private val notConfirmed = "firstRun.sessionNotConfirmed"
    private val late = "firstRun.lateRecovery"
    private val deleted = "firstRun.accountDeleted"
    private val unknown = "firstRun.deletionUnknown"
    private val mark = "firstRun.mark"
    private val choices = listOf("firstRun.invite", "firstRun.createAccount", "firstRun.ownServer", "firstRun.gap", "firstRun.signIn")
    private val removal = "removeHeldOperatorAccount"

    private val label = InstanceLabel("Example", "https://example.com", ServerKind.PUBLIC_SERVER, false)

    private fun firstRun(b: RowsBed): EntryScreen.FirstRun = assertIs(b.api.snapshot.entry, "the bed: the first screen is on show")

    private fun heldNow(b: RowsBed): HeldOperatorAccount? = firstRun(b).heldAsOperator

    private fun top(l: IphoneRowList): List<String> = l.rows.map { it.id }.filter { !it.startsWith("frame.") }

    private fun notices(l: IphoneRowList): List<String> = l.rows.filterIsInstance<IphoneRow.Notice>().map { it.id }

    private fun removals(b: RowsBed): Int = b.api.asked.count { it == removal }

    private fun sameWords(expected: IphoneText, actual: IphoneText, what: String) = assertEquals(expected.shown(), actual.shown(), "$what: its words")

    /** A first screen with an operator account held on this phone and the notices given, as the engine would hand them. */
    private fun bed(d: AccountDeletedNotice? = null, u: DeletionOutcomeUnknownNotice? = null, nc: Boolean = false, holds: Boolean = true): RowsBed {
        val b = RowsBed(FakeScene.FIRST_RUN)
        if (holds) b.api.fake.script.heldAsOperator = FakeScript.HeldOperator("held@example.com", "Held", "https://held.example.com", 0)
        b.api.fake.entryFlow.reset(null, d, u, nc)
        b.api.fake.publish()
        b.m.onSnapshot(b.api.snapshot)
        if (holds) assertNotNull(heldNow(b), "the bed: an operator account held") else assertNull(heldNow(b), "the bed: none held")
        return b
    }

    private fun opened(b: RowsBed): IphoneRow.Ask {
        val action = assertNotNull(b.row<IphoneRow.Notice>(b.screens.rows, held).action, "the bed: the action")
        action.tap.press(emptyMap())
        assertTrue(b.screens.actions.removeHeldAsked, "the bed: the question is open")
        return b.row(b.screens.rows, ask)
    }

    /** Attack: the held account drawn out of the phone's place, in other words, with a close, or taken away by another notice's close. */
    @Test
    fun theHeldAccountStandsAtItsPlaceAndNoCloseTakesItAway() {
        val b = bed(d = AccountDeletedNotice("ada@example.com", label), u = DeletionOutcomeUnknownNotice("ada@example.com", label), nc = true)
        b.api.fake.entryFlow.lateOutcome(LateRecoveryNotice("ada@example.com", label, RecoveryRoute.OPERATOR_HELP, LateRecoveryResult.RESET))
        b.m.onSnapshot(b.api.snapshot)
        val l = b.screens.rows
        assertEquals(listOf(notConfirmed, held, late, deleted, unknown), notices(l), "after the session not confirmed, before the late recovery")
        val n = b.row<IphoneRow.Notice>(l, held)
        sameWords(IphoneText.of(assertNotNull(heldNow(b)).line), n.text, "the held account")
        assertEquals(IphoneTone.PLAIN, n.tone, "plain")
        assertTrue(n.announce, "announced")
        assertNull(n.dismiss, "no close")
        val action = assertNotNull(n.action, "one action")
        assertTrue(action.id.startsWith("$remove.") && action.id.length > remove.length + 1, "its id, with the mark of the lines shown: ${action.id}")
        assertEquals(IphonePlaceholder.OPERATOR_HELD_REMOVE, assertIs<IphoneText.Ph>(action.label).placeholder, "its label")
        assertTrue(action.enabled, "enabled while the engine is not busy")

        assertNotNull(b.row<IphoneRow.Notice>(l, notConfirmed).dismiss).tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(listOf(held), notices(b.screens.rows), "the other notices' close leaves the held account")
        assertNotNull(heldNow(b), "still held")
        assertEquals(0, removals(b), "nothing removed")
        b.crashes.none()
    }

    /** Attack: the action that removes at once, or opens nothing a person can answer. */
    @Test
    fun theActionOnlyOpensTheQuestion() {
        val b = bed()
        val before = assertNotNull(heldNow(b))
        val q = opened(b)
        assertEquals(0, removals(b), "the engine's removal was not asked")
        assertNotNull(heldNow(b), "nothing removed")
        assertTrue(q.over, "over the screen")
        val lines = q.body.filterIsInstance<IphoneRow.Line>()
        assertEquals(q.body.size, lines.size, "the body is lines")
        assertTrue(lines.any { it.text.shown() == IphoneText.of(before.removeLine).shown() }, "the line of what is lost")
        assertEquals(IphonePressStyle.DANGER, q.yes.style, "a danger answer")
        val words = assertNotNull(IphoneSentences.removeHeldAsked(true, before))
        sameWords(assertNotNull(words.confirm), q.yes.label, "the danger answer")
        sameWords(IphoneText.of(CopyKey.CANCEL), q.no.label, "the cancel")
        assertTrue(q.yes.enabled, "the danger answer enabled")
        assertTrue(q.no.enabled, "the cancel enabled")
        b.crashes.none()
    }

    /** Attack: a cancel that removes, a danger answer that removes twice, another account, or leaves the rows standing. */
    @Test
    fun theCancelKeepsAndTheDangerAnswerRemovesTheHeldAccountOnce() {
        val b = bed()
        opened(b).no.tap.press(emptyMap())
        assertFalse(b.screens.actions.removeHeldAsked, "the cancel closes the question")
        assertTrue(b.all(b.screens.rows).none { it.id == ask }, "no question row")
        assertEquals(0, removals(b), "the cancel removes nothing")
        assertNotNull(heldNow(b), "still held")

        opened(b).yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "the engine's removal asked once")
        assertNull(heldNow(b), "the held account of the snapshot at the tap was removed")
        assertFalse(b.screens.actions.removeHeldAsked, "the question closed")
        val ids = b.all(b.screens.rows).map { it.id }
        assertTrue(held !in ids && ask !in ids, "neither the notice nor the question: $ids")
        b.crashes.none()
    }

    /** Attack: the action or the danger answer drawn enabled while the engine is busy, or a tap read before that acts. */
    @Test
    fun whileTheEngineIsBusyTheActionAndTheDangerAnswerDoNothing() {
        val b = bed()
        val kept = assertNotNull(b.row<IphoneRow.Notice>(b.screens.rows, held).action)
        b.api.fake.script.holdNext()
        b.crashes.scope.launch { b.api.fake.openAppLink("andvari://held") }
        assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
        assertFalse(assertNotNull(b.row<IphoneRow.Notice>(b.screens.rows, held).action).enabled, "the action disabled while busy")
        kept.tap.press(emptyMap())
        assertFalse(b.screens.actions.removeHeldAsked, "an action read before the busy opens nothing")
        b.crashes.none()

        val c = bed()
        val yes = opened(c).yes
        c.api.fake.script.holdNext()
        c.crashes.scope.launch { c.api.fake.openAppLink("andvari://held") }
        assertTrue(c.api.snapshot.busy, "the bed: the engine is busy")
        assertFalse(c.row<IphoneRow.Ask>(c.screens.rows, ask).yes.enabled, "the danger answer disabled while busy")
        yes.tap.press(emptyMap())
        assertEquals(0, removals(c), "a danger answer read before the busy removes nothing")
        assertNotNull(heldNow(c), "still held")
        c.crashes.none()
    }

    /** Attack: an answer given for the account the question was opened for, after it changed under the question. */
    @Test
    fun aHeldAccountThatChangedUnderTheQuestionClosesIt() {
        val b = bed()
        val yes = opened(b).yes
        val h = assertNotNull(b.api.fake.script.heldAsOperator)
        val before = assertNotNull(heldNow(b))
        b.api.fake.script.heldAsOperator = FakeScript.HeldOperator(h.email, h.serverName, h.origin, unsentChanges = 3)
        b.api.fake.entry.startOver()
        b.m.onSnapshot(b.api.snapshot)
        val now = assertNotNull(heldNow(b))
        assertNotEquals<Any?>(before, now, "the bed: the held account changed")
        // The change closes the question: the list read after it draws no answer with the new account's line.
        assertFalse(b.screens.actions.removeHeldAsked, "the question closed at the change")
        assertTrue(b.all(b.screens.rows).none { it.id == ask }, "no question row after the change")
        yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(0, removals(b), "nothing removed on the old account")
        assertFalse(b.screens.actions.removeHeldAsked, "the question closed")
        assertTrue(b.all(b.screens.rows).none { it.id == ask }, "no question row")
        sameWords(IphoneText.of(now.line), b.row<IphoneRow.Notice>(b.screens.rows, held).text, "the notice for the new account")
        val q = opened(b)
        assertTrue(q.body.any { it is IphoneRow.Line && it.text.shown() == IphoneText.of(now.removeLine).shown() }, "asked again: for the new account")
        b.crashes.none()
    }

    /** Attack: a held account's row without one, or a question row with nothing asked. */
    @Test
    fun noRowWithoutAHeldAccountAndNoQuestionWithNothingAsked() {
        val none = bed(holds = false)
        val ids = none.all(none.screens.rows).map { it.id }
        assertTrue(ids.none { it.startsWith(held) }, "no held account's row: $ids")
        none.screens.actions.askRemoveHeldOperator()
        assertTrue(none.all(none.screens.rows).none { it.id.startsWith(held) }, "nothing to ask about, nothing drawn")
        none.crashes.none()

        val b = bed()
        assertFalse(b.screens.actions.removeHeldAsked, "the bed: nothing asked")
        assertTrue(b.all(b.screens.rows).none { it.id.startsWith(ask) }, "no question row")
        b.crashes.none()
    }

    /** Attack: a notice or a choice of before moved, renamed, or drawn twice beside the held account and its question. */
    @Test
    fun theRowsOfBeforeKeepTheirIdsAndOrder() {
        val none = bed(holds = false)
        assertEquals(listOf(mark) + choices, top(none.screens.rows), "without a held account, the list of before")
        none.crashes.none()

        val b = bed()
        assertEquals(listOf(held, mark) + choices, top(b.screens.rows), "the held account above the Mark and the choices of before")
        opened(b)
        val l = b.screens.rows
        assertEquals(listOf(held, mark) + choices + ask, top(l), "the question after every row of before")
        val all = b.all(l).map { it.id }
        assertEquals(all.size, all.toSet().size, "every id its own: $all")
        b.crashes.none()

        val n = bed(d = AccountDeletedNotice("ada@example.com", label), u = DeletionOutcomeUnknownNotice("ada@example.com", label), nc = true)
        val without = bed(d = AccountDeletedNotice("ada@example.com", label), u = DeletionOutcomeUnknownNotice("ada@example.com", label), nc = true, holds = false)
        assertEquals(top(without.screens.rows), top(n.screens.rows).filter { it != held }, "the other notices and the choices as before")
        assertEquals(listOf(notConfirmed, deleted, unknown), notices(without.screens.rows), "the notices of before, in their order")
        n.crashes.none()
        without.crashes.none()
    }
}
