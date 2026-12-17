package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The lines the open vault draws above its search on the iPhone, over the engine's fake as the iPhone runs it. */
class IphoneVaultAboveRowsTest {
    /** The fake, counting the dismissals of an opened link. */
    private class Counts(val fake: FakeAppApi) : AppApi by fake {
        var dismissals = 0

        override val links: LinksApi = object : LinksApi by fake.links {
            override fun dismissOpened() {
                dismissals++
                fake.links.dismissOpened()
            }
        }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val fake = fake(scene)
        val api = Counts(fake)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        fun seen() = m.onSnapshot(api.snapshot)
        fun snapshot(): AppSnapshot = api.snapshot
        fun shows(): Boolean = snapshot().let { IphoneVaultRows.shows(m.placeOf(it), it) }
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

        /** The rows before the search, the frame's own, the list's large title and the line of how the last sync went left out. */
        fun above(list: IphoneRowList = screens.rows): List<IphoneRow> =
            all(list).filter { !it.id.startsWith("frame.") && it.id != IphoneVaultRows.SYNC && it.id != IphoneVaultRows.TITLE }.takeWhile { it.id != IphoneVaultRows.SEARCH }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, snapshot().phase, "the bed: opened")
        }

        /** A link of this account's own server opened while signed in: it was not used. */
        fun linkNotUsed() {
            val link = fake.script.enrolLink(fake.script.publicInstance, null)
            crashes.scope.launch { fake.links.openInvite(link, PayloadSource.PASTED) }
            seen()
            assertNotNull(snapshot().account?.inviteNotUsed, "the bed: the link was not used")
        }
    }

    private fun shown(t: IphoneText): String = t.shown()

    private fun line(rows: List<IphoneRow>, id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(rows.single { it.id == id }, id)

    /** The press that puts a link notice away: its id starts with the fixed name and carries a mark of its notice. */
    private fun dismissPress(rows: List<IphoneRow>): IphoneRow.Press =
        assertIs<IphoneRow.Press>(rows.single { it.id.startsWith(IphoneVaultRows.LINK_NOT_USED_DISMISS) })

    /** Attack: a plain open vault gains a row above its search, or its ids change. */
    @Test
    fun aPlainVaultDrawsNothingAbove() {
        val b = Bed()
        assertTrue(b.shows(), "the bed: the list")
        val l = b.screens.rows
        assertEquals(emptyList(), b.above(l).map { it.id })
        val menus = listOf(IphoneVaultRows.SORT_FILTER + ".", IphoneVaultRows.NEW + ".")
        val ids = b.ids(l).filter { id -> !id.startsWith(IphoneVaultRows.ITEMS + ".") && id != IphoneVaultRows.SYNC && menus.none { id.startsWith(it) } }
        assertEquals(listOf(IphoneVaultRows.TITLE, IphoneVaultRows.SEARCH), ids.subList(0, 2), "$ids")
        assertEquals(
            listOf(
                IphoneImportRows.ROOT, IphoneVaultRows.HEALTH, IphoneVaultRows.SYNC_NOW, IphoneVaultRows.TRASH, IphoneVaultRows.SHARING,
                IphoneVaultRows.SORT_FILTER, IphoneVaultRows.SETTINGS, IphoneVaultRows.LOCK, IphoneVaultRows.NEW,
            ),
            ids.takeLast(9),
        )
        val body = if (ids[2] == IphoneVaultRows.ITEMS) listOf(IphoneVaultRows.ITEMS) else listOf("${IphoneVaultRows.EMPTY}.mark", IphoneVaultRows.EMPTY)
        assertEquals(body, ids.subList(2, 2 + body.size), "$ids")
        assertEquals(11 + body.size, ids.size, "$ids")
        b.crashes.none()
    }

    /** Attack: a copy the server signed out is drawn as a working vault, or with another text than the phone's. */
    @Test
    fun aSessionTheServerEndedIsSaidAboveTheList() {
        for (unconfirmed in listOf(false, true)) {
            val b = Bed()
            if (unconfirmed) b.fake.script.sessionNotConfirmed() else b.fake.script.sessionEndedByServer()
            b.seen()
            b.unlock()
            assertTrue(b.shows(), "the bed: the copy open")
            val s = b.snapshot()
            val a = assertNotNull(s.account)
            assertTrue(a.serverStopped && b.m.openedSignedOutByServer(s), "the bed: the open copy")
            val l = b.screens.rows
            val above = b.above(l)
            val stopped = line(above, "vault.stopped")
            assertEquals(IphoneLineLook.ERROR, stopped.look)
            val want = a.endLine?.let { shown(IphoneText.of(it)) } ?: shown(IphoneSentences.placeholder(IphonePlaceholder.SIGNED_OUT_BY_SERVER_OPEN))
            assertEquals(want, shown(stopped.text))
            assertTrue(above.none { it.id.startsWith("vault.restored.") }, "no restored stop")
            assertTrue(b.ids(l).contains(IphoneVaultRows.SEARCH) && b.ids(l).contains(IphoneVaultRows.LOCK), "the list stands")
            b.crashes.none()
        }
    }

    /** What the changed-server screen draws for [card], by id and text, before its presses. */
    private fun cardWords(card: InstanceCardState, origin: String): List<Pair<String, String>> = when (card) {
        is InstanceCardState.Withheld -> listOf("vault.card.line" to shown(IphoneText.of(CopyKey.CARD_WITHHELD)))
        is InstanceCardState.NotVerified -> listOf("vault.card.line" to IphoneApproved.CARD_NOT_VERIFIED)
        is InstanceCardState.UpdateAndvari -> listOf("vault.card.line" to shown(IphoneText.of(card.sentence)))
        is InstanceCardState.Moved -> listOf("vault.card.line" to shown(IphoneSentences.line(card.line))) +
            if (card.alreadyPinnedThere) listOf(
                "vault.card.title" to IphoneApproved.CARD_MOVE_NOT_FOLLOWED_TITLE,
                "vault.card.body" to shown(IphoneText.approved(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_BODY, card.toOrigin)),
            ) else emptyList()
        is InstanceCardState.KindChanged -> if (card.putOff) listOf("vault.card.putOff" to shown(IphoneSentences.placeholder(IphonePlaceholder.KIND_CHANGE_PUT_OFF))) else emptyList()
        is InstanceCardState.Stopped -> listOf("vault.card.line" to shown(IphoneText.of(CopyKey.CARD_FORK)))
        is InstanceCardState.Damaged -> listOf(
            "vault.card.title" to IphoneApproved.CARD_RECORD_DAMAGED_TITLE,
            "vault.card.body" to shown(IphoneText.approved(IphoneApproved.CARD_RECORD_DAMAGED_BODY, origin)),
        )
        else -> emptyList()
    }

    /** A move free to follow or a changed kind: the card draws a follow press or a gate ([IphoneListCardPressesTest]). */
    private fun hasPress(card: InstanceCardState): Boolean =
        (card is InstanceCardState.Moved && !card.alreadyPinnedThere) || card is InstanceCardState.KindChanged

    /** Where the open vault with nothing over it draws "Forget this server" for [card]. */
    private fun forgets(card: InstanceCardState): Boolean = card is InstanceCardState.Stopped || card is InstanceCardState.Damaged || held(card)

    /** A move to an address this device already holds: "Forget the server at the new address" stands first. */
    private fun held(card: InstanceCardState): Boolean = card is InstanceCardState.Moved && card.alreadyPinnedThere

    private fun text(r: IphoneRow): String = when (r) {
        is IphoneRow.Line -> shown(r.text)
        is IphoneRow.Title -> shown(r.text)
        is IphoneRow.Press -> shown(r.label)
        else -> error("not a line: ${r.id}")
    }

    /**
     * Attack: a card above the open vault draws a press or a question other than the closed "Forget this server" of a
     * stopped or damaged server (and, for a move this device already holds, the closed question of the server at the new
     * address before it), other texts or looks, or no word where a press stands. A move free to follow and a
     * changed kind draw their own presses on the bare list ([IphoneListCardPressesTest]).
     */
    @Test
    fun everyCardIsDrawnAsItsLinesOnly() {
        val scenes = listOf(
            FakeScene.CARD_WITHHELD, FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED, FakeScene.CARD_NOT_VERIFIED,
            FakeScene.CARD_MOVE_ALREADY_PINNED, FakeScene.CARD_UPDATE_ANDVARI,
        )
        for (scene in scenes) {
            val b = Bed(scene)
            assertTrue(b.shows(), "$scene: the bed: the vault open")
            val s = b.snapshot()
            val instance = assertNotNull(s.instance, "$scene: the bed: a server")
            val card = instance.card
            val above = b.above()
            val forgetPress = "vault.card.forget.forget"
            val otherPress = "vault.card.forgetOther.forget"
            val presses = (if (held(card)) listOf(otherPress) else emptyList()) + (if (forgets(card)) listOf(forgetPress) else emptyList())
            assertEquals(presses, above.filter { it is IphoneRow.Press }.map { it.id }, "$scene: the presses above the search")
            val cardRows = above.filter { it.id.startsWith("vault.card.") }
            assertFalse(hasPress(card), "$scene: the bed: no follow or gate here")
            assertTrue(b.ids().none { it == "vault.card.notDrawn" }, "$scene: no quiet line anywhere")
            val other = if (held(card)) listOf(otherPress to shown(IphoneSentences.placeholder(IphonePlaceholder.FORGET_OTHER_SERVER))) else emptyList()
            val forget = if (forgets(card)) listOf(forgetPress to shown(IphoneText.of(CopyKey.FORGET_THIS_SERVER))) else emptyList()
            val want = cardWords(card, instance.label.origin) + other + forget
            assertEquals(want, cardRows.map { it.id to text(it) }, "$scene")
            for (r in cardRows) {
                when {
                    r.id == forgetPress || r.id == otherPress -> assertTrue(assertIs<IphoneRow.Press>(r).enabled, "$scene: the press is drawn on")
                    r is IphoneRow.Line && card is InstanceCardState.Stopped -> assertEquals(IphoneLineLook.ERROR, r.look, "$scene ${r.id}")
                    r is IphoneRow.Line -> assertEquals(IphoneLineLook.PLAIN, r.look, "$scene ${r.id}")
                }
            }
            assertEquals(cardRows, above.take(cardRows.size), "$scene: the card first")
            if (card is InstanceCardState.Stopped) assertTrue(above.none { it.id == "vault.stopped" }, "$scene: the card says the fork")
            if (card !is InstanceCardState.Stopped && s.account?.serverStopped == true) {
                assertEquals(shown(IphoneText.of(CopyKey.CARD_FORK)), shown(line(above, "vault.stopped").text), "$scene")
            }
            b.crashes.none()
        }
    }

    /** Attack: a copy stopped at a jump draws other lines, another order, or its lines beside a stop said first. */
    @Test
    fun aStopAtAJumpIsSaidOnlyWhereNothingIsSaidFirst() {
        val b = Bed()
        b.fake.script.jumpStopsTheCopy()
        b.seen()
        val lines = assertNotNull(b.snapshot().account).restoredStop
        assertTrue(lines.isNotEmpty(), "the bed: the stop")
        val above = b.above()
        assertEquals(lines.indices.map { "vault.restored.$it" }, above.map { it.id })
        assertEquals(lines.map { shown(IphoneSentences.line(it)) }, above.map { text(it) })
        assertTrue(above.all { (it as IphoneRow.Line).look == IphoneLineLook.ERROR }, "the error look")

        b.fake.script.sessionEndedByServer()
        b.seen()
        b.unlock()
        assertTrue(b.shows(), "the bed: the copy open")
        assertTrue(b.above().none { it.id.startsWith("vault.restored.") }, "none once the server ended the session")

        for (scene in listOf(FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED)) {
            val c = Bed(scene)
            c.fake.script.jumpStopsTheCopy()
            c.seen()
            assertTrue(assertNotNull(c.snapshot().account).restoredStop.isNotEmpty(), "$scene: the bed: the stop")
            assertTrue(c.above().none { it.id.startsWith("vault.restored.") }, "$scene: none beside the card")
            c.crashes.none()
        }
        b.crashes.none()
    }

    /** Attack: the line of a link not used has no way out, its press acts while busy, twice, or for a line no longer there. */
    @Test
    fun aLinkNotUsedIsSaidUntilDismissed() {
        val b = Bed()
        b.linkNotUsed()
        val l = b.screens.rows
        val said = line(b.above(l), "vault.linkNotUsed")
        assertEquals(IphoneLineLook.PLAIN, said.look)
        assertEquals(shown(IphoneSentences.line(assertNotNull(b.snapshot().account?.inviteNotUsed))), shown(said.text))
        val press = dismissPress(b.all(l))
        assertEquals(shown(IphoneSentences.placeholder(IphonePlaceholder.DISMISS)), shown(press.label))
        assertTrue(press.enabled, "enabled while not busy")

        val s = b.snapshot()
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val form = IphoneForm(b.m, null, {}, {})
        val held = IphoneVaultRows.open(form, b.m, "case", { busy }, b.screens.actions) { it }
        assertFalse(dismissPress(b.all(held)).enabled, "busy: not enabled")

        press.tap.press(emptyMap())
        assertEquals(1, b.api.dismissals, "dismissed once")
        b.seen()
        assertTrue(b.ids().none { it.startsWith("vault.linkNotUsed") }, "gone from the next list")
        press.tap.press(emptyMap())
        assertEquals(1, b.api.dismissals, "a kept press calls nothing")
        b.screens.actions.dismissLinkNotUsed(assertNotNull(s.account?.inviteNotUsed))
        assertEquals(1, b.api.dismissals, "a line no longer the account's dismisses nothing")
        b.crashes.none()
    }

    /** Attack: a press read while one notice stood dismisses a later, different notice the person never saw. */
    @Test
    fun aPressKeptFromOneNoticeDismissesNoLaterNotice() {
        val b = Bed()
        b.linkNotUsed()
        val first = assertNotNull(b.snapshot().account?.inviteNotUsed)
        val kept = dismissPress(b.all(b.screens.rows))
        assertTrue(kept.enabled, "the bed: the first notice's press")

        b.crashes.scope.launch { b.fake.links.openInvite(b.fake.script.invitation(b.fake.script.publicInstance, "Ann"), PayloadSource.PASTED) }
        b.seen()
        val second = assertNotNull(b.snapshot().account?.inviteNotUsed, "the bed: a second notice")
        assertTrue(first !== second, "the bed: another notice")

        kept.tap.press(emptyMap())
        assertEquals(0, b.api.dismissals, "the kept press dismissed nothing")
        b.seen()
        assertNotNull(b.snapshot().account?.inviteNotUsed, "the second notice still stands")
        val next = b.all(b.screens.rows)
        line(next, IphoneVaultRows.LINK_NOT_USED)
        assertNotEquals(kept.id, dismissPress(next).id, "the press is another notice's own")

        dismissPress(next).tap.press(emptyMap())
        assertEquals(1, b.api.dismissals, "its own press dismisses it once")
        b.seen()
        assertTrue(b.ids().none { it.startsWith("vault.linkNotUsed") }, "gone from the next list")
        b.crashes.none()
    }

    /** Attack: the lines of a stop at a jump are drawn beside a stop said first, or left out where nothing is said first. */
    @Test
    fun theRestoredLinesHoldOnlyWhereNoOtherStopIsSaid() {
        fun card(scene: FakeScene) = assertNotNull(Bed(scene).snapshot().instance, "$scene: the bed: a server").card
        val stopped = card(FakeScene.CARD_STOPPED)
        val damaged = card(FakeScene.CARD_DAMAGED)
        assertIs<InstanceCardState.Stopped>(stopped)
        assertIs<InstanceCardState.Damaged>(damaged)
        assertFalse(IphoneVaultRows.restoredStopSaid(true, false, null), "a stopped server")
        assertFalse(IphoneVaultRows.restoredStopSaid(false, true, null), "a session the server ended")
        assertFalse(IphoneVaultRows.restoredStopSaid(false, false, stopped), "a fork's card")
        assertFalse(IphoneVaultRows.restoredStopSaid(false, false, damaged), "an unreadable record's card")
        assertTrue(IphoneVaultRows.restoredStopSaid(false, false, null), "none of these")
        assertTrue(IphoneVaultRows.restoredStopSaid(false, false, card(FakeScene.CARD_WITHHELD)), "another card")
    }

    /** Attack: what is drawn later is said more than once, a row outlives a lock, an id stands twice, or a scene builds no list. */
    @Test
    fun theRestIsSaidOnceAndNothingOutlivesALock() {
        // Every kind these scenes carry is drawn in the section of prompts (a person another device made among them): no
        // quiet line for them.
        for (scene in listOf(FakeScene.PROMPTS, FakeScene.PROMPT_RECOVERY_KEY_CHANGED, FakeScene.PROMPT_KEEP_OPERATOR_RECOVERY)) {
            val b = Bed(scene)
            if (!b.shows()) continue
            assertTrue(assertNotNull(b.snapshot().account).prompts.isNotEmpty(), "$scene: the bed: a prompt")
            assertEquals(0, b.above().count { it.id == "vault.above.notDrawn" }, "$scene")
        }
        val b = Bed()
        b.linkNotUsed()
        b.fake.script.jumpStopsTheCopy()
        b.seen()
        assertTrue(b.above().isNotEmpty(), "the bed: lines above")
        b.m.lock()
        b.seen()
        assertTrue(b.ids().none { it.startsWith("vault.") }, "locked: none of the vault's rows")
        b.crashes.none()

        var shown = 0
        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            val l = c.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val ids = c.all(l).map { it.id }
            assertTrue(ids.none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(ids.size, ids.toSet().size, "$scene: no id twice: $ids")
            if (!c.shows()) continue
            shown++
            val a = assertNotNull(c.snapshot().account)
            // Every kind above the pages is drawn (a kit due after a move, the unfinished moves and every kind of prompt
            // among them): no quiet line stands for any, and each of those three is drawn where the scene holds it.
            val above = c.above(l).map { it.id }
            assertEquals(0, above.count { it == "vault.above.notDrawn" }, "$scene")
            assertEquals(if (a.kitAfterMove != null) 1 else 0, above.count { it == "vault.above.kitAfterMove.title" }, "$scene: $above")
            assertEquals(a.unfinishedMoves.size, above.count { it.startsWith("vault.above.unfinishedMove.") && it.endsWith(".line") }, "$scene: $above")
            assertEquals(
                a.prompts.count { it is AccountPrompt.FinishServerSetup },
                above.count { it.startsWith("vault.above.prompts.finishSetup.") },
                "$scene: $above",
            )
        }
        assertTrue(shown > 0, "some scene opens the vault")
    }
}
