package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The results drawn as nothing in place, because the screen the person is moved to, or the page's own rows beside the
 * line, say them already: no line of their own, nothing a person should read is lost, and the page's own rows still
 * stand where such a result is answered.
 */
class IphoneOutcomeSaysNothingTest {

    private class Bed(scene: FakeScene) {
        val crashes = Crashes()
        val api: FakeAppApi = fake(scene)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun comparing(): CompareScreen? = api.snapshot.account?.comparing

        /** Every text the drawn rows show, as shown. */
        fun texts(): List<String> = all().flatMap { r ->
            when (r) {
                is IphoneRow.Title -> listOf(r.text.shown())
                is IphoneRow.Line -> listOf(r.text.shown())
                is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
                is IphoneRow.Input -> listOf(r.label.shown())
                else -> emptyList()
            }
        }
    }

    private fun named(r: IntentResult): String = (r as? Enum<*>)?.name ?: r.toString()

    @Test
    fun noResultOfTheSetDrawsALine() {
        assertTrue(IphoneOutcomeWords.saysNothing.isNotEmpty(), "the set")
        for (r in IphoneOutcomeWords.saysNothing) {
            assertFalse(r.done, "${named(r)}: not done")
            assertNull(IphoneText.forResult(r, 0), "${named(r)}: no line")
            assertNull(IphoneText.forResult(r, 30), "${named(r)}: no line with a wait")
        }
    }

    /** Attack: a result with words a person should read is left unsaid. */
    @Test
    fun nothingOfTheSetHasWordsOfItsOwn() {
        for (r in IphoneOutcomeWords.saysNothing) {
            assertNull(r.sentence, "${named(r)}: no sentence of the design's")
            assertNull(r.trouble, "${named(r)}: no trouble")
            val e = assertIs<Enum<*>>(r, "${named(r)}: a value")
            assertFalse(e in IphoneOutcomeWords.words, "${named(r)}: no approved words")
        }
    }

    @Test
    fun theSetHoldsTheResultsThePageAlreadySays() {
        val expected: Set<IntentResult> = setOf(
            QuickUnlockResult.CANCELLED,
            QuickEnrolResult.CANCELLED,
            SignInAnswer.LINK_REQUIRED,
            SignInAnswer.TRUST_GATE_FIRST,
            SignInAnswer.SERVER_MOVED,
            LinkPasswordResult.ENDED,
            ProofResult.PROOF_REFUSED_LINK_ENDED,
            ComparisonResult.LINK_FAILED,
            ServerResult.SERVER_CHANGED,
            InviteResult.SERVER_CHANGED,
            DeviceLinkScanResult.SERVER_CHANGED,
            KitScanResult.SERVER_CHANGED,
            DeviceLinkScanResult.OTHER_ADDRESS,
            KitScanResult.OTHER_ADDRESS,
            ServerResult.NOT_TAKING_ACCOUNTS,
            MoveResult.ALREADY_PINNED_THERE,
            VaultActionResult.NEEDS_UNCOMPARED_WARNING,
            DeletionResult.BLOCKED,
            DeletionResult.OUTCOME_UNKNOWN,
        )
        assertEquals(expected, IphoneOutcomeWords.saysNothing)
    }

    /**
     * Attack: the compare page answered with a failed link loses its own row, or the frame still draws the result's
     * stand-in beside it. The second nonce reaches the server while the person types, so Verify meets it.
     */
    @Test
    fun aFailedLinkAtVerifyLeavesTheComparePagesOwnRowAndNoStandIn() {
        val b = Bed(FakeScene.COMPARE_READY)
        if (b.api.snapshot.account?.opened != null) {
            b.api.links.dismissOpened()
            b.seen()
        }
        val ready = assertIs<CompareScreen.Ready>(b.comparing(), "the bed: the codes are ready")
        val contact = assertNotNull(b.api.session, "the bed: signed in").account.contacts.first { it.userId == ready.userId }
        val typed = b.api.script.codeTheyReadOut(ready.userId) ?: "123456"
        contact.linkFailed = true
        b.press(IphoneCompareRows.VERIFY).tap.press(mapOf(IphoneCompareRows.FIELD to typed))
        b.seen()

        assertIs<CompareScreen.LinkFailed>(b.comparing(), "the engine's page says the link failed")
        val said = assertNotNull(b.m.saidOn(b.api.snapshot), "the answer is kept")
        assertEquals<Any?>(ComparisonResult.LINK_FAILED, said.result)
        assertTrue(b.all().any { it.id == IphoneCompareRows.LINK_FAILED }, "the page's own row stands")
        val gloss = assertNotNull(IphoneOutcomeWords.refusals[ComparisonResult.LINK_FAILED], "the result's gloss")
        assertTrue(b.texts().none { it.contains(gloss) }, "no row draws the stand-in: ${b.texts()}")
        b.crashes.none()
    }

    /** Attack: the step meant for the set keeps every other result quiet too. */
    @Test
    fun aResultOutsideTheSetStillDrawsItsLine() {
        val quiet = IphoneOutcomeWords.saysNothing
        fun plain(r: IntentResult) = !r.done && r.sentence == null && r.trouble == null && r !in quiet
        val approved = assertNotNull(
            IphoneOutcomeWords.words.keys.firstOrNull { plain(it as IntentResult) },
            "a result with approved words",
        )
        val line = assertNotNull(IphoneText.forResult(approved as IntentResult, 0), "${approved.name}: a line")
        assertFalse(line.isPlaceholder, "${approved.name}: its approved words")
        assertEquals(IphoneOutcomeWords.words[approved], line.shown(), approved.name)

        // A result without approved words, of a type the set also holds: the one refusal line, never nothing.
        val unworded: IntentResult = SignInAnswer.ANOTHER_ACCOUNT_KEPT
        val asEnum: Enum<*> = SignInAnswer.ANOTHER_ACCOUNT_KEPT
        assertTrue(plain(unworded) && !IphoneOutcomeWords.words.containsKey(asEnum), "a result without approved words")
        assertTrue(asEnum.declaringClass() in quietTypes(quiet), "of a type the set also holds")
        val shown = assertNotNull(IphoneText.forResult(unworded, 0), "a line")
        assertEquals(IphoneText.ph(IphonePlaceholder.REFUSAL).shown(), shown.shown())
    }

    /** Attack: a move that did not finish said as a stand-in, or not at all. */
    @Test
    fun aMoveNotFinishedIsSaidByItsOwnEntry() {
        val line = assertIs<IphoneText.Ph>(IphoneText.forResult(MoveResult.NOT_FINISHED, 0), "a line")
        assertEquals(IphonePlaceholder.MOVE_NOT_FINISHED_AGAIN, line.placeholder)
        assertNull(line.ownGloss, "no gloss of its own")
        assertTrue(line.args.isEmpty(), "no value")
        assertFalse(MoveResult.NOT_FINISHED in IphoneOutcomeWords.saysNothing, "not quiet")
    }

    private fun Enum<*>.declaringClass(): Any = this::class

    private fun quietTypes(quiet: Set<IntentResult>): Set<Any> = quiet.mapNotNull { (it as? Enum<*>)?.declaringClass() }.toSet()
}
