package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.UnfinishedMove
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every move it is asked to finish and every move it is asked to follow. A finish answers
 * [answer] where it is set (else the fake's own), waits for [hold] where it is set, and runs [then] before it answers.
 * [over] is the snapshot read in place of the fake's where set; the content says busy while [contentBusy]. The engine's
 * own snapshots reach the model only when a case hands them ([FinishBed.seen]).
 */
private class FinishRecorder(val inner: FaultyEngine) : AppApi by inner {
    val finishes = ArrayList<UnfinishedMove>()
    val follows = ArrayList<InstanceCardState.Moved>()
    var answer: MoveResult? = null
    var hold: CompletableDeferred<MoveResult>? = null
    var then: (() -> Unit)? = null
    var over: AppSnapshot? = null
    var contentBusy = false
    private var wrapped: BusyContent? = null

    inner class BusyContent(val within: VaultContent) : VaultContent by within {
        override val state: ContentState get() = if (contentBusy) busyContentState(within.state) else within.state
    }

    override val content: VaultContent?
        get() {
            val c = inner.content ?: return null
            val w = wrapped
            return if (w != null && w.within === c) w else BusyContent(c).also { wrapped = it }
        }

    override val snapshot: AppSnapshot get() = over ?: inner.snapshot

    val shown = MutableStateFlow(inner.snapshot)

    override val snapshots: StateFlow<AppSnapshot> = shown

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun followMove(card: InstanceCardState.Moved): MoveResult {
            follows += card
            return inner.instance.followMove(card)
        }

        override suspend fun finishMove(move: UnfinishedMove): MoveResult {
            finishes += move
            val r = hold?.await() ?: answer ?: inner.instance.finishMove(move)
            then?.invoke()
            return r
        }
    }
}

/** One place that draws a server's card: the scene it is on and the ids of the move's two rows there. */
private class Spot(val what: String, val scene: FakeScene, val line: String, val finish: String)

private val changedScreen = Spot("the changed server's screen", FakeScene.SERVER_CHANGED, "serverChanged.move.line", "serverChanged.move.finish")
private val openVault = Spot("the open vault", FakeScene.VAULTS, "vault.card.move.line", "vault.card.move.finish")
private val lockScreen = Spot("the lock screen", FakeScene.LOCKED, "lock.move.line", "lock.move.finish")
private val spots = listOf(changedScreen, openVault, lockScreen)

/** The iPhone's model and screens on [scene], with a snapshot the case can hand. */
private class FinishBed(val scene: FakeScene) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = FinishRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    fun seen() {
        api.shown.value = api.snapshot
        m.onSnapshot(api.snapshot)
    }

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

    fun instance(): InstanceSnapshot = assertNotNull(api.snapshot.instance, "the bed: a server on show")

    /** The fake's snapshot with its server's card [card] and its move [move], said busy where [busy], handed as the engine's. */
    fun hand(move: UnfinishedMove?, card: InstanceCardState = InstanceCardState.NotVerified(), busy: Boolean = false) {
        val s = faulty.snapshot
        val i = assertNotNull(s.instance, "the bed: a server")
        val inst = InstanceSnapshot(i.label, card, i.details, move)
        val entry = (s.entry as? EntryScreen.ServerChanged)?.let { EntryScreen.ServerChanged(assertNotNull(it.flow, "the bed: a journey"), inst) } ?: s.entry
        api.over = AppSnapshot(s.phase, entry, s.locked, s.account, inst, s.oldData, busy)
        seen()
    }

    /** What every row shows, frame rows left out: its id, its kind and its text. */
    fun drawn(): List<String> = all().filter { !it.id.startsWith("frame.") }.map { drawnOf(it) }

    companion object {
        const val FROM = "https://before.example"

        fun drawnOf(r: IphoneRow): String = when (r) {
            is IphoneRow.Title -> r.id + "|title|" + r.text.shown()
            is IphoneRow.Line -> r.id + "|line|" + r.look.name + "|" + r.text.shown()
            is IphoneRow.Press -> r.id + "|press|" + r.style.name + "|" + r.enabled + "|" + r.busy + "|" + r.label.shown()
            else -> r.id + "|" + r::class.simpleName
        }

        /** Every text a row shows. */
        fun textsOf(r: IphoneRow): List<IphoneText> = when (r) {
            is IphoneRow.Title -> listOf(r.text)
            is IphoneRow.Line -> listOf(r.text)
            is IphoneRow.Press -> listOf(r.label)
            is IphoneRow.Waiting -> listOf(r.text)
            is IphoneRow.Back -> listOf(r.label)
            is IphoneRow.Ask -> listOf(r.question, r.yes.label, r.no.label) + r.body.flatMap { textsOf(it) }
            else -> emptyList()
        }
    }
}

/**
 * A followed move whose data on this device did not reach the new address, as the iPhone draws it wherever it draws the
 * server's card: a line with the old and the new address in place of the card, and a press that tries again.
 */
class IphoneFinishMoveTest {
    private fun line(b: FinishBed, spot: Spot): IphoneRow.Line = assertIs(b.all().single { it.id == spot.line }, "${spot.what}: the line")

    private fun finish(b: FinishBed, spot: Spot): IphoneRow.Press = assertIs(b.all().single { it.id == spot.finish }, "${spot.what}: the press")

    private fun notVerifiedDrawn(b: FinishBed): Boolean = b.all().any { r -> FinishBed.textsOf(r).any { it.shown() == IphoneApproved.CARD_NOT_VERIFIED } }

    private fun saidText(b: FinishBed): IphoneText? = b.m.saidOn(b.api.snapshot)?.let { IphoneSentences.said(it) }

    private fun noStandIn(b: FinishBed, what: String) {
        val standIns = b.all().filter { r -> FinishBed.textsOf(r).any { it.isPlaceholder } }.map { it.id }
        assertTrue(standIns.isEmpty(), "$what: no stand-in on the page: $standIns")
    }

    private fun saidAgain(b: FinishBed, what: String) {
        val said = assertNotNull(saidText(b), "$what: the answer is said")
        assertEquals(IphonePlaceholder.MOVE_NOT_FINISHED_AGAIN, assertIs<IphoneText.Ph>(said, "$what: the entry").placeholder, "$what: the entry")
        assertFalse(said.isPlaceholder, "$what: no stand-in")
    }

    private fun lineHoldsBoth(l: IphoneRow.Line, from: String, to: String, what: String) {
        val ph = assertIs<IphoneText.Ph>(l.text, "$what: the entry")
        assertEquals(IphonePlaceholder.MOVE_UNFINISHED, ph.placeholder, "$what: the entry")
        assertEquals(listOf(from, to), ph.args, "$what: the old address, then the new one")
        assertEquals(IphoneText.ph(IphonePlaceholder.MOVE_UNFINISHED, from, to).shown(), l.text.shown(), "$what: as the entry shows them")
        assertEquals(IphoneLineLook.ERROR, l.look, "$what: the error look")
    }

    /** Attack: a place that draws the card and not the line, the addresses in the wrong order, or "not verified" beside them. */
    @Test
    fun eachPlaceDrawsTheLineAndThePressInPlaceOfTheCard() {
        for (spot in spots) {
            val b = FinishBed(spot.scene)
            b.hand(UnfinishedMove(FinishBed.FROM))
            val to = b.instance().label.origin
            val ids = b.ids()
            assertEquals(ids.size, ids.toSet().size, "${spot.what}: no id twice: $ids")
            assertEquals(1, ids.count { it == spot.line }, "${spot.what}: one line")
            assertEquals(1, ids.count { it == spot.finish }, "${spot.what}: one press")
            assertTrue(ids.indexOf(spot.line) < ids.indexOf(spot.finish), "${spot.what}: the line, then the press")
            lineHoldsBoth(line(b, spot), FinishBed.FROM, to, spot.what)
            val p = finish(b, spot)
            assertEquals(IphonePlaceholder.TRY_AGAIN, assertIs<IphoneText.Ph>(p.label, "${spot.what}: the label").placeholder, "${spot.what}: the label")
            assertEquals(IphonePressStyle.MAIN, p.style, "${spot.what}: the main press")
            assertTrue(p.enabled, "${spot.what}: enabled")
            assertFalse(p.busy, "${spot.what}: not busy")
            assertTrue(p.sends.isEmpty(), "${spot.what}: sends nothing typed")
            assertFalse(notVerifiedDrawn(b), "${spot.what}: no line of a card not verified")
            assertTrue(ids.none { it.contains(".follow") }, "${spot.what}: no follow")
            b.crashes.none()
        }
    }

    /** Attack: the move's rows put in where other rows stood, or a row of the page left out beside them. */
    @Test
    fun theMovesRowsStandWhereTheCardsLineStood() {
        for (spot in spots) {
            val b = FinishBed(spot.scene)
            b.hand(null)
            val before = b.drawn().filter { !it.contains("|" + IphoneApproved.CARD_NOT_VERIFIED) }
            b.hand(UnfinishedMove(FinishBed.FROM))
            val with = b.drawn()
            val ownIds = setOf(spot.line, spot.finish)
            assertEquals(before, with.filter { d -> ownIds.none { d.startsWith("$it|") } }, "${spot.what}: every other row as it was")
            b.crashes.none()
        }
    }

    /** Attack: the press asking another move, asking twice on a double tap, or asking again while the first is in flight. */
    @Test
    fun thePressAsksOnceWithTheMoveOnShow() {
        for (spot in spots) {
            val b = FinishBed(spot.scene)
            val move = UnfinishedMove(FinishBed.FROM)
            b.hand(move)
            val hold = CompletableDeferred<MoveResult>()
            b.api.hold = hold
            val p = finish(b, spot)
            b.faulty.asked.clear()
            p.tap.press(emptyMap())
            p.tap.press(emptyMap())
            assertEquals(1, b.api.finishes.size, "${spot.what}: asked once")
            b.all().filterIsInstance<IphoneRow.Press>().singleOrNull { it.id == spot.finish }?.tap?.press(emptyMap())
            assertEquals(1, b.api.finishes.size, "${spot.what}: a fresh press asks nothing while the first runs")
            assertSame(move, b.api.finishes.single(), "${spot.what}: with the move on show")
            hold.complete(MoveResult.NOT_FINISHED)
            b.seen()
            assertEquals(1, b.api.finishes.size, "${spot.what}: still once")
            assertTrue(b.faulty.asked.none { it != "finishMove" }, "${spot.what}: nothing else asked: ${b.faulty.asked}")
            assertTrue(b.api.follows.isEmpty(), "${spot.what}: no follow asked")
            b.crashes.none()
        }
    }

    /** Attack: an answer that it did not finish drawn as a stand-in, or leaving no way to try again. */
    @Test
    fun notFinishedKeepsTheLineAndThePressAndSaysItsEntry() {
        for (spot in spots) {
            val b = FinishBed(spot.scene)
            val move = UnfinishedMove(FinishBed.FROM)
            b.hand(move)
            val to = b.instance().label.origin
            b.api.answer = MoveResult.NOT_FINISHED
            finish(b, spot).tap.press(emptyMap())
            b.seen()
            assertEquals(1, b.api.finishes.size, "${spot.what}: asked once")
            lineHoldsBoth(line(b, spot), FinishBed.FROM, to, spot.what)
            val p = finish(b, spot)
            assertTrue(p.enabled, "${spot.what}: the press can be pressed again")
            assertFalse(p.busy, "${spot.what}: not left busy")
            saidAgain(b, spot.what)
            noStandIn(b, spot.what)
            p.tap.press(emptyMap())
            b.seen()
            assertEquals(2, b.api.finishes.size, "${spot.what}: asked again")
            assertTrue(b.api.finishes.all { it === move }, "${spot.what}: with the same move")
            saidAgain(b, "${spot.what}, again")
            b.crashes.none()
        }
    }

    /** Attack: the line or the press left standing once the move finished, or the card drawn otherwise than before. */
    @Test
    fun doneTakesTheLineAndThePressAway() {
        for (spot in spots) {
            val b = FinishBed(spot.scene)
            val before = b.drawn()
            b.hand(UnfinishedMove(FinishBed.FROM))
            b.api.answer = MoveResult.DONE
            b.api.then = { b.api.over = null }
            finish(b, spot).tap.press(emptyMap())
            b.seen()
            assertEquals(1, b.api.finishes.size, "${spot.what}: asked once")
            val ids = b.ids()
            assertTrue(spot.line !in ids && spot.finish !in ids, "${spot.what}: gone: $ids")
            assertEquals(before, b.drawn(), "${spot.what}: the rows as before")
            assertNull(saidText(b), "${spot.what}: nothing said")
            b.crashes.none()
        }
    }

    /** Attack: a row of a move drawn where no move is unfinished. */
    @Test
    fun withoutAnUnfinishedMoveNothingChanges() {
        val cards: List<Pair<String, () -> InstanceCardState>> = listOf(
            "ok" to { InstanceCardState.Ok() },
            "not verified" to { InstanceCardState.NotVerified() },
            "withheld" to { InstanceCardState.Withheld() },
            "stopped" to { InstanceCardState.Stopped() },
            "damaged" to { InstanceCardState.Damaged() },
        )
        for (spot in spots) {
            val own = FinishBed(spot.scene)
            val start = own.drawn()
            assertTrue(own.ids().none { it.contains(".move.") }, "${spot.what}: the scene's own card: no row of a move")
            own.hand(null, own.instance().card)
            assertEquals(start, own.drawn(), "${spot.what}: handed the same card, the same rows")
            for ((what, make) in cards) {
                val b = FinishBed(spot.scene)
                b.hand(null, make())
                val ids = b.ids()
                assertTrue(ids.none { it == spot.line || it == spot.finish || it.contains(".move.") }, "${spot.what}, $what: no row of a move: $ids")
                assertTrue(b.all().none { r -> FinishBed.textsOf(r).any { t -> t is IphoneText.Ph && (t.placeholder == IphonePlaceholder.MOVE_UNFINISHED || t.placeholder == IphonePlaceholder.TRY_AGAIN) } }, "${spot.what}, $what: no line or press of a move")
                b.crashes.none()
            }
        }
    }

    /** Attack: the press alive while the engine is busy. */
    @Test
    fun whileTheEngineIsBusyThePressIsOff() {
        for (spot in spots) {
            val b = FinishBed(spot.scene)
            b.hand(UnfinishedMove(FinishBed.FROM), busy = true)
            val p = finish(b, spot)
            assertFalse(p.enabled, "${spot.what}: drawn off")
            assertTrue(p.busy, "${spot.what}: drawn busy")
            p.tap.press(emptyMap())
            assertTrue(b.api.finishes.isEmpty(), "${spot.what}: nothing asked")
            b.crashes.none()
        }
    }

    /** Attack: the press alive above the new item's editor, or while the content is busy. */
    @Test
    fun inTheOpenVaultThePressIsOffWhereTheFollowWouldBe() {
        val ways: List<Pair<String, (FinishBed) -> Unit>> = listOf(
            "above the new item's editor" to { b ->
                b.actions.openAddingItem("login")
                assertNotNull(b.m.addingOnShow(), "the bed: the new item's editor")
            },
            "the content busy" to { b -> b.api.contentBusy = true },
        )
        for ((what, way) in ways) {
            val b = FinishBed(openVault.scene)
            b.hand(UnfinishedMove(FinishBed.FROM))
            assertTrue(finish(b, openVault).enabled, "$what: the bed: on before")
            way(b)
            b.seen()
            val p = finish(b, openVault)
            assertFalse(p.enabled, "$what: drawn off")
            p.tap.press(emptyMap())
            assertTrue(b.api.finishes.isEmpty(), "$what: nothing asked")
            b.crashes.none()
        }
    }

    /**
     * Attack: a follow that did not finish leaving the page on "not verified" with no way on, said as a stand-in, or
     * the new rows on one page that holds a follow and not on another. The fake's mover refuses here.
     */
    @Test
    fun aFollowThatDidNotFinishShowsTheLineAndThePress() {
        val roads: List<Triple<String, FakeScene, String>> = listOf(
            Triple("the changed server's screen", FakeScene.SERVER_CHANGED, "serverChanged."),
            Triple("the page of a link", FakeScene.OPENED_SERVER_CHANGED, IphoneOpenedRows.CARD),
            Triple("the open vault, then the lock screen", FakeScene.CARD_MOVED, "lock."),
        )
        for ((what, scene, prefix) in roads) {
            val b = FinishBed(scene)
            b.faulty.fake.script.namespaceMoveFails = true
            val follow = b.all().filterIsInstance<IphoneRow.Press>().single { (it.label as? IphoneText.Ph)?.placeholder == IphonePlaceholder.FOLLOW_MOVE }
            val moved = assertNotNull(movedCardOn(b), "$what: the bed: a moved card")
            val from = moved.from.origin
            val to = moved.toOrigin
            follow.tap.press(emptyMap())
            b.seen()
            assertEquals(1, b.api.follows.size, "$what: the follow asked once")
            val lines = b.all().filter { it.id.startsWith(prefix) && it.id.endsWith(".move.line") }
            val presses = b.all().filter { it.id.startsWith(prefix) && it.id.endsWith(".move.finish") }
            assertEquals(1, lines.size, "$what: one line: ${b.ids()}")
            assertEquals(1, presses.size, "$what: one press: ${b.ids()}")
            lineHoldsBoth(assertIs(lines.single()), from, to, what)
            val p = assertIs<IphoneRow.Press>(presses.single())
            assertEquals(IphonePlaceholder.TRY_AGAIN, assertIs<IphoneText.Ph>(p.label).placeholder, "$what: the label")
            assertTrue(p.enabled, "$what: enabled")
            assertFalse(notVerifiedDrawn(b), "$what: no line of a card not verified")
            if (scene == FakeScene.CARD_MOVED) {
                saidText(b)?.let { assertEquals(IphonePlaceholder.MOVE_NOT_FINISHED_AGAIN, assertIs<IphoneText.Ph>(it).placeholder, "$what: the entry") }
            } else {
                saidAgain(b, what)
            }
            noStandIn(b, what)
            b.crashes.none()
        }
    }

    /** The moved card on show: the changed server's, the link page's, or the open vault's. */
    private fun movedCardOn(b: FinishBed): InstanceCardState.Moved? {
        val s = b.api.snapshot
        val onScreen = (s.entry as? EntryScreen.ServerChanged)?.instance?.card
        val onLink = (s.account?.opened as? io.silencelen.andvari.core.app.OpenedInvite.ServerChanged)?.instance?.card
        return (onScreen ?: onLink ?: s.instance?.card) as? InstanceCardState.Moved
    }
}
