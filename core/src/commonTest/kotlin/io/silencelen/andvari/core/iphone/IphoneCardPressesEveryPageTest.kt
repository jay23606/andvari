package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every card a follow, an accepted change of kind or a "not now" is asked for and every
 * forgetting (each handed on to the fake). The model reads [shown] as the engine's snapshot: the fake's own pictures
 * reach it only when a case hands them ([EveryPageBed.seen]), and a case can hand one of its own.
 */
private class EveryPageRecorder(val fake: FakeAppApi) : AppApi by fake {
    val moves = ArrayList<InstanceCardState.Moved>()
    val accepted = ArrayList<InstanceCardState.KindChanged>()
    val notNow = ArrayList<InstanceCardState.KindChanged>()
    val forgets = ArrayList<Any>()
    val others = ArrayList<Any>()
    val shown = MutableStateFlow(fake.snapshot)

    override val snapshots: StateFlow<AppSnapshot> = shown
    override val snapshot: AppSnapshot get() = shown.value

    override val instance: InstanceApi = object : InstanceApi by fake.instance {
        override suspend fun followMove(card: InstanceCardState.Moved): MoveResult {
            moves += card
            return fake.instance.followMove(card)
        }

        override suspend fun finishMove(move: io.silencelen.andvari.core.app.UnfinishedMove): MoveResult {
            others += move
            return fake.instance.finishMove(move)
        }

        override suspend fun acceptKindChange(card: InstanceCardState.KindChanged): PlainResult {
            accepted += card
            return fake.instance.acceptKindChange(card)
        }

        override fun kindChangeNotNow(card: InstanceCardState.KindChanged) {
            notNow += card
            fake.instance.kindChangeNotNow(card)
        }

        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            forgets += instance
            return fake.instance.forgetServer(instance)
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            forgets += check
            return fake.instance.forgetServerConfirmed(check)
        }

        override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult {
            others += card
            return fake.instance.forgetServerAtNewAddress(card)
        }

        override suspend fun forgetServerAtNewAddressConfirmed(check: ForgetServerCheck): PlainResult {
            others += check
            return fake.instance.forgetServerAtNewAddressConfirmed(check)
        }
    }

    fun asked(): Int = moves.size + accepted.size + notNow.size + forgets.size + others.size
}

/** One page of the open vault: the step to it and the step back, each with no snapshot handed after it. */
private class Page(val what: String, val away: (EveryPageBed) -> Unit, val back: (EveryPageBed) -> Unit)

/** The iPhone's model and screens over an open vault whose server's card is [scene]'s, on a clock the case sets. */
private class EveryPageBed(val scene: FakeScene) {
    val crashes = Crashes()
    val fake = fake(scene)
    val api = EveryPageRecorder(fake)
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    /** The fake's newest picture, handed to the model. */
    fun seen() {
        api.shown.value = fake.snapshot
        m.onSnapshot(api.shown.value)
    }

    /** The snapshot on show with its card replaced by [card], handed as the engine's. */
    fun hand(card: InstanceCardState) {
        val s = api.snapshot
        val i = assertNotNull(s.instance, "the bed: a server")
        api.shown.value = AppSnapshot(s.phase, s.entry, s.locked, s.account, InstanceSnapshot(i.label, card, i.details), s.oldData, s.busy)
    }

    /** The snapshot on show, said busy, with the same card object. */
    fun busy() {
        val s = api.snapshot
        api.shown.value = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
    }

    fun card(): InstanceCardState = assertNotNull(api.snapshot.instance, "the bed: a server").card

    fun list(): IphoneRowList = screens.rows

    fun all(list: IphoneRowList = list()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

    /** The card's own rows, in order. */
    fun cardRows(): List<IphoneRow> = all().filter { it.id.startsWith(CARD) }

    fun cardPresses(): List<IphoneRow.Press> = cardRows().filterIsInstance<IphoneRow.Press>()

    inline fun <reified T : IphoneRow> row(id: String): T = assertIs<T>(all().single { it.id == id }, id)

    fun bare(): Boolean = IphoneVaultRows.shows(m.placeOf(api.snapshot), api.snapshot) && ids().contains(IphoneVaultRows.SEARCH)

    fun instance(): InstanceSnapshot = assertNotNull(api.snapshot.instance, "the bed: a server on show")

    /** An item of the open vault: the first one there, else one saved for the case. */
    fun itemId(): String {
        m.contentState.value?.items?.firstOrNull()?.let { return it.itemId }
        val content = assertNotNull(fake.fakeContent, "the bed: the vault is open")
        val saved = runBlocking { content.saveLogin(null, LoginInput("kept", "me", "", listOf("https://kept.test"), "", "", false), null) }
        assertEquals(ActionResult.Ok, saved, "the bed: an item, sent")
        return assertNotNull(m.contentState.value?.items?.firstOrNull(), "the bed: an item").itemId
    }

    companion object {
        const val CARD = "vault.card."
        const val NOT_DRAWN = "vault.card.notDrawn"
        const val FORGET = "vault.card.forget.forget"
        const val FORGET_YES = "vault.card.forget.yes"
        const val FORGET_CANCEL = "vault.card.forget.cancel"
        const val OTHER = "vault.card.forgetOther.forget"
        const val FOLLOW = "vault.card.follow."
        const val ANSWER_NOW = "vault.card.answerNow"
        const val NOT_NOW = "vault.card.notNow."
        const val ACCEPT = "vault.card.accept."
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        /** The cards that need the person: a press, a question or a gate stands in them. */
        val PRESSED = listOf(
            FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED, FakeScene.CARD_MOVED, FakeScene.CARD_MOVE_ALREADY_PINNED,
            FakeScene.CARD_KIND_CHANGED, FakeScene.CARD_KIND_CHANGE_PUT_OFF,
        )

        /** The cards with no press, and a server with no card. */
        val QUIET = listOf(FakeScene.CARD_WITHHELD, FakeScene.CARD_NOT_VERIFIED, FakeScene.CARD_UPDATE_ANDVARI, FakeScene.VAULTS)
    }
}

private val item = Page(
    "an item's page",
    { b ->
        b.actions.openItem(b.itemId())
        assertNotNull(b.m.itemOnShow.value, "the bed: the item's page")
    },
    { b -> b.actions.closeItem() },
)

private val trash = Page(
    "the Trash",
    { b ->
        b.actions.openTrash {}
        assertNotNull(b.m.contentState.value?.trash, "the bed: the Trash")
    },
    { b -> b.actions.closeTrash() },
)

private val health = Page("Password health", { b -> b.actions.openHealth(); assertTrue(b.m.healthOnShow(), "the bed: Password health") }, { b -> b.actions.closeHealth() })

private val sharing = Page("Sharing", { b -> b.actions.openSharing(); assertTrue(b.m.sharingOnShow(), "the bed: Sharing") }, { b -> b.actions.closeSharing() })

private val settings = Page("Settings", { b -> b.actions.openSettings(); assertTrue(b.m.settingsOnShow(), "the bed: Settings") }, { b -> b.actions.closeSettings() })

private val importSource = Page(
    "the import's first page",
    { b -> b.actions.openImportSource(); assertTrue(b.m.importSourceOnShow(), "the bed: the import's first page") },
    { b -> b.actions.closeImportSource() },
)

private val adding = Page(
    "a new item",
    { b ->
        b.actions.openAddingItem("login")
        assertNotNull(b.m.addingOnShow(), "the bed: the new item's editor")
    },
    { b ->
        val number = assertNotNull(b.m.addingOnShow()).number
        b.actions.askLeaveAddingItem(number)
        b.actions.leaveAddingItem(number)
    },
)

/** The pages where nothing of an item is typed and that hold no forget press of their own. */
private val plainPages = listOf(item, trash, health, sharing)

/**
 * The server's card above every page of the open vault, presses included, as Android draws it: drawn off above the
 * new item's editor, and without a second "Forget this server" in Settings.
 */
class IphoneCardPressesEveryPageTest {
    private fun shown(t: IphoneText): String = t.shown()

    /** What a row shows and how: its id, kind, look or style, text, and for a press whether it is on and busy. */
    private fun drawn(r: IphoneRow): String = when (r) {
        is IphoneRow.Press -> "press ${r.id} ${r.style} ${shown(r.label)} on=${r.enabled} busy=${r.busy}"
        is IphoneRow.Line -> "line ${r.id} ${r.look} ${shown(r.text)}"
        is IphoneRow.Title -> "title ${r.id} ${r.small} ${shown(r.text)}"
        else -> "row ${r.id} ${r::class.simpleName}"
    }

    private fun forgetThisServer(r: IphoneRow): Boolean = r is IphoneRow.Press && shown(r.label) == shown(IphoneText.of(CopyKey.FORGET_THIS_SERVER))

    /** Attack: a page draws the card with fewer presses, other presses, other looks or another order than the bare list. */
    @Test
    fun everyPageDrawsTheCardAsTheBareListDoes() {
        for (scene in EveryPageBed.PRESSED) {
            for (p in plainPages + importSource) {
                val b = EveryPageBed(scene)
                assertTrue(b.bare(), "$scene: the bed: the bare list")
                val want = b.cardRows().map { drawn(it) }
                assertTrue(b.cardPresses().isNotEmpty(), "$scene: the bed: the list draws a press")
                p.away(b)
                assertFalse(b.bare(), "$scene ${p.what}: the bed: a page")
                assertEquals(want, b.cardRows().map { drawn(it) }, "$scene ${p.what}")
                assertFalse(b.ids().contains(EveryPageBed.NOT_DRAWN), "$scene ${p.what}: no quiet line")
                assertEquals(0, b.api.asked(), "$scene ${p.what}: drawing asks nothing")
                b.crashes.none()
            }
        }
    }

    /** Attack: a press kept from a page that showed another card object acts on the card that took its place. */
    @Test
    fun aPressKeptFromAnotherCardActsOnNothing() {
        for (scene in listOf(FakeScene.CARD_MOVED, FakeScene.CARD_MOVE_ALREADY_PINNED, FakeScene.CARD_KIND_CHANGED)) {
            for (p in plainPages) {
                val b = EveryPageBed(scene)
                p.away(b)
                val kept = b.cardPresses().filter { it.enabled }
                assertTrue(kept.isNotEmpty(), "$scene ${p.what}: the bed: a press of the card")
                val card = b.card()
                val other = when (card) {
                    is InstanceCardState.Moved -> InstanceCardState.Moved(card.from, card.toOrigin, card.alreadyPinnedThere)
                    is InstanceCardState.KindChanged -> InstanceCardState.KindChanged(card.gate, card.putOff)
                    else -> error("$scene: the bed: another card")
                }
                b.hand(other)
                assertTrue(other !== b.api.fake.snapshot.instance?.card, "$scene: the bed: another object")
                for (r in kept) r.tap.press(emptyMap())
                assertEquals(0, b.api.asked(), "$scene ${p.what}: a kept press asks nothing")
                assertNull(b.actions.forgetOtherServerAsked, "$scene ${p.what}: no question opened")
                assertNull(b.actions.forgetServerAsked, "$scene ${p.what}: no question opened")
                b.crashes.none()
            }
        }
    }

    /**
     * Attack: the forget press of a stopped or damaged card, read while on, then pressed after the engine handed out
     * another card object (stopped, damaged or fine), opens the question for that other card or asks the engine.
     */
    @Test
    fun aKeptForgetPressAfterAnotherCardOpensNothing() {
        val bareList = Page("the bare list", { b -> assertTrue(b.bare(), "the bed: the bare list") }, {})
        val out = ArrayList<String>()
        for (scene in listOf(FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED)) {
            for (p in listOf(item, trash, bareList)) {
                for (swap in listOf("stopped", "damaged", "ok")) {
                    for (told in listOf(false, true)) {
                        val b = EveryPageBed(scene)
                        p.away(b)
                        val kept = b.row<IphoneRow.Press>(EveryPageBed.FORGET)
                        assertTrue(kept.enabled, "$scene ${p.what}: the bed: on")
                        val other = when (swap) {
                            "stopped" -> InstanceCardState.Stopped()
                            "damaged" -> InstanceCardState.Damaged()
                            else -> InstanceCardState.Ok()
                        }
                        b.hand(other)
                        assertTrue(other !== b.api.fake.snapshot.instance?.card, "$scene: the bed: another object")
                        if (told) b.m.onSnapshot(b.api.snapshot)
                        kept.tap.press(emptyMap())
                        val opened = b.actions.forgetServerAsked != null
                        if (opened || b.api.asked() != 0) out += "$scene ${p.what} -> $swap told=$told: opened=$opened asked=${b.api.asked()}"
                        b.crashes.none()
                    }
                }
            }
        }
        assertEquals(emptyList(), out, "a kept forget press acted")
    }

    /** Attack: a press of the card above the new item's editor acts, opens a question, or loses what was typed there. */
    @Test
    fun aboveTheNewItemTheCardsPressesWaitAndTheTypedTextStays() {
        for (scene in EveryPageBed.PRESSED) {
            val b = EveryPageBed(scene)
            val onList = b.cardPresses().map { it.id }
            val enabledOnList = b.cardPresses().map { it.enabled }
            adding.away(b)
            val number = assertNotNull(b.m.addingOnShow()).number
            val name = "${IphoneItemNewRows.ROOT}.$number.name"
            b.screens.typed(name, "k9-kept")
            val key = b.screens.form.key
            val screenKey = b.list().screenKey
            val presses = b.cardPresses()
            assertEquals(onList, presses.map { it.id }, "$scene: the card's presses stand")
            assertTrue(presses.none { it.enabled }, "$scene: drawn off: ${presses.map { it.id to it.enabled }}")
            assertFalse(b.ids().contains(EveryPageBed.NOT_DRAWN), "$scene: no quiet line")
            for (r in presses) r.tap.press(emptyMap())
            if (b.card() is InstanceCardState.Stopped || b.card() is InstanceCardState.Damaged || b.card() is InstanceCardState.Moved) {
                b.actions.askToForgetServer(b.instance())
            }
            (b.card() as? InstanceCardState.Moved)?.let { b.actions.askToForgetOtherServer(it) }
            assertEquals(0, b.api.asked(), "$scene: nothing asked")
            assertNull(b.actions.forgetServerAsked, "$scene: no question")
            assertNull(b.actions.forgetOtherServerAsked, "$scene: no question")
            assertEquals(presses.map { drawn(it) }, b.cardPresses().map { drawn(it) }, "$scene: the presses as they were")
            assertEquals(number, b.m.addingOnShow()?.number, "$scene: the editor stands")
            assertEquals(key, b.screens.form.key, "$scene: the same form")
            assertEquals(screenKey, b.list().screenKey, "$scene: the same screen")
            assertTrue(b.ids().contains(name), "$scene: the field stands")
            adding.back(b)
            assertTrue(b.bare(), "$scene: the bed: back")
            assertEquals(onList, b.cardPresses().map { it.id }, "$scene: back")
            assertEquals(enabledOnList, b.cardPresses().map { it.enabled }, "$scene: back: the presses work")
            assertTrue(enabledOnList.any { it }, "$scene: the bed: a press on the list")
            b.crashes.none()
        }
    }

    /** Attack: an item's editor on its page leaves the card's presses on. */
    @Test
    fun aboveAnItemBeingEditedTheCardsPressesWait() {
        for (scene in EveryPageBed.PRESSED) {
            val b = EveryPageBed(scene)
            val id = b.itemId()
            b.actions.openItem(id)
            assertTrue(b.cardPresses().any { it.enabled }, "$scene: the bed: on over the item's page")
            b.actions.openItemEditor(id)
            assertNotNull(b.m.itemOnShow.value?.editor, "$scene: the bed: the editor")
            val presses = b.cardPresses()
            assertTrue(presses.isNotEmpty() && presses.none { it.enabled }, "$scene: drawn off")
            for (r in presses) r.tap.press(emptyMap())
            assertEquals(0, b.api.asked(), "$scene: nothing asked")
            assertNull(b.actions.forgetServerAsked, "$scene: no question")
            assertNull(b.actions.forgetOtherServerAsked, "$scene: no question")
            assertNotNull(b.m.itemOnShow.value?.editor, "$scene: the editor stands")
            b.crashes.none()
        }
    }

    /** Attack: Settings draws "Forget this server" twice, two questions, two yes presses, or loses the card's other press. */
    @Test
    fun settingsDrawsOneForgetThisServer() {
        val held = EveryPageBed(FakeScene.CARD_MOVE_ALREADY_PINNED)
        settings.away(held)
        val forgets = held.all().filter { forgetThisServer(it) }
        assertEquals(listOf(IphoneVaultRows.SETTINGS_SERVER_FORGET + ".forget"), forgets.map { it.id }, "one press")
        val other = held.row<IphoneRow.Press>(EveryPageBed.OTHER)
        assertTrue(other.enabled, "the press of the new address stands, on")
        assertTrue(held.ids().indexOf(EveryPageBed.OTHER) < held.ids().indexOf(IphoneVaultRows.SETTINGS_SERVER_FORGET + ".forget"), "the card above")
        held.row<IphoneRow.Press>(IphoneVaultRows.SETTINGS_SERVER_FORGET + ".forget").tap.press(emptyMap())
        assertNotNull(held.actions.forgetServerAsked, "the question opens")
        val yeses = held.all().filter { forgetThisServer(it) && it.id.endsWith(".yes") }
        assertEquals(1, yeses.size, "one yes: ${held.ids()}")
        assertEquals(1, held.ids().count { it.endsWith(".cancel") && it.contains("forget") && !it.contains("forgetOther") }, "one question")
        assertTrue(held.ids().none { it.startsWith("vault.card.forget.") }, "nothing of it on the card")
        held.crashes.none()

        for (scene in listOf(FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED)) {
            val b = EveryPageBed(scene)
            settings.away(b)
            val own = b.all().filter { forgetThisServer(it) }
            assertEquals(listOf(EveryPageBed.FORGET), own.map { it.id }, "$scene: the card's own, alone")
            assertTrue(assertIs<IphoneRow.Press>(own.single()).enabled, "$scene: on")
            b.crashes.none()
        }
    }

    /** Attack: the follow above a page acts while busy, twice, for another card, or for a move whose mark changed. */
    @Test
    fun theFollowAboveAPageFollowsItsOwnCardOnce() {
        val b = EveryPageBed(FakeScene.CARD_MOVED)
        item.away(b)
        val card = assertIs<InstanceCardState.Moved>(b.card())
        val follow = b.cardPresses().single { it.id.startsWith(EveryPageBed.FOLLOW) }
        assertTrue(follow.enabled, "on")
        follow.tap.press(emptyMap())
        assertSame(card, b.api.moves.single(), "once, with that card")
        b.crashes.none()

        val c = EveryPageBed(FakeScene.CARD_MOVED)
        item.away(c)
        c.busy()
        val busy = c.cardPresses().single { it.id.startsWith(EveryPageBed.FOLLOW) }
        assertFalse(busy.enabled, "busy: off")
        assertTrue(busy.busy, "busy: drawn busy")
        busy.tap.press(emptyMap())
        assertEquals(0, c.api.asked(), "busy: nothing asked")
        c.crashes.none()

        val d = EveryPageBed(FakeScene.CARD_MOVED)
        item.away(d)
        val was = assertIs<InstanceCardState.Moved>(d.card())
        val kept = d.cardPresses().single { it.id.startsWith(EveryPageBed.FOLLOW) }
        d.hand(InstanceCardState.Moved(was.from, was.toOrigin + "x", false))
        assertTrue(d.all().none { it.id == kept.id }, "no row for another move's mark")
        kept.tap.press(emptyMap())
        assertEquals(0, d.api.asked(), "another move: nothing asked")
        d.crashes.none()
    }

    /** Attack: the gate of a changed kind above a page loses its presses, or "answer now" opens nothing there. */
    @Test
    fun theKindChangeGateAboveAPageAnswersAsOnTheList() {
        val b = EveryPageBed(FakeScene.CARD_KIND_CHANGE_PUT_OFF)
        item.away(b)
        assertTrue(b.ids().contains(EveryPageBed.ANSWER_NOW), "put off: answer now")
        assertTrue(b.ids().none { it.startsWith(EveryPageBed.ACCEPT) }, "put off: no gate yet")
        b.row<IphoneRow.Press>(EveryPageBed.ANSWER_NOW).tap.press(emptyMap())
        assertTrue(b.ids().any { it.startsWith(EveryPageBed.ACCEPT) } && b.ids().any { it.startsWith(EveryPageBed.NOT_NOW) }, "the gate opens: ${b.ids()}")
        assertEquals(0, b.api.asked(), "nothing asked")
        b.crashes.none()

        val c = EveryPageBed(FakeScene.CARD_KIND_CHANGED)
        health.away(c)
        val card = assertIs<InstanceCardState.KindChanged>(c.card())
        c.cardPresses().single { it.id.startsWith(EveryPageBed.NOT_NOW) }.tap.press(emptyMap())
        assertSame(card, c.api.notNow.single(), "not now, once, for that card")
        c.crashes.none()
    }

    /** Attack: a card with no press gains or loses a row on a page, or the quiet line stands anywhere. */
    @Test
    fun aCardWithNoPressDrawsTheSameRowsOnEveryPage() {
        for (scene in EveryPageBed.QUIET) {
            for (p in plainPages + settings + importSource + adding) {
                val b = EveryPageBed(scene)
                val want = when (b.card()) {
                    is InstanceCardState.Withheld, is InstanceCardState.NotVerified, is InstanceCardState.UpdateAndvari -> listOf("vault.card.line")
                    else -> emptyList()
                }
                assertEquals(want, b.cardRows().map { it.id }, "$scene: the list")
                val onList = b.cardRows().map { drawn(it) }
                p.away(b)
                assertEquals(want, b.cardRows().map { it.id }, "$scene ${p.what}")
                assertEquals(onList, b.cardRows().map { drawn(it) }, "$scene ${p.what}")
                assertFalse(b.ids().contains(EveryPageBed.NOT_DRAWN), "$scene ${p.what}: no quiet line")
                b.crashes.none()
            }
        }
    }

    /** Attack: the forget question above an item's page changes the page at Cancel, or leaves it standing for a gone vault. */
    @Test
    fun aForgetQuestionAboveAnItemsPage() {
        for (scene in listOf(FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED)) {
            val b = EveryPageBed(scene)
            item.away(b)
            val page = b.ids()
            val key = b.screens.form.key
            b.row<IphoneRow.Press>(EveryPageBed.FORGET).tap.press(emptyMap())
            assertNotNull(b.actions.forgetServerAsked, "$scene: the question opens")
            assertTrue(b.ids().contains(IphoneItemRows.BACK), "$scene: the page under it")
            b.row<IphoneRow.Press>(EveryPageBed.FORGET_CANCEL).tap.press(emptyMap())
            assertNull(b.actions.forgetServerAsked, "$scene: cancel closes it")
            assertEquals(page, b.ids(), "$scene: the page as it was")
            assertEquals(key, b.screens.form.key, "$scene: the same form")
            assertEquals(0, b.api.asked(), "$scene: nothing forgotten")
            b.crashes.none()

            val c = EveryPageBed(scene)
            item.away(c)
            c.row<IphoneRow.Press>(EveryPageBed.FORGET).tap.press(emptyMap())
            val opened = c.m.content.value
            c.t += EveryPageBed.HOLD
            c.row<IphoneRow.Press>(EveryPageBed.FORGET_YES).tap.press(emptyMap())
            assertEquals(1, c.api.forgets.size, "$scene: forgotten once")
            c.seen()
            val gone = c.api.snapshot.phase != AppPhase.UNLOCKED || c.m.content.value !== opened
            if (scene == FakeScene.CARD_STOPPED) assertTrue(gone, "$scene: the bed: the vault goes")
            if (gone) {
                assertNull(c.m.itemOnShow.value, "$scene: no page of a gone vault")
                assertFalse(c.ids().contains(IphoneItemRows.BACK), "$scene: the item's page is gone: ${c.ids()}")
            }
            c.crashes.none()
        }

        val d = EveryPageBed(FakeScene.CARD_MOVED)
        item.away(d)
        val before = d.m.content.value
        d.cardPresses().single { it.id.startsWith(EveryPageBed.FOLLOW) }.tap.press(emptyMap())
        assertEquals(1, d.api.moves.size, "followed once")
        d.seen()
        if (d.api.snapshot.phase != AppPhase.UNLOCKED || d.m.content.value !== before) {
            assertNull(d.m.itemOnShow.value, "no page of the vault that went")
            assertFalse(d.ids().contains(IphoneItemRows.BACK), "the item's page is gone")
        }
        d.crashes.none()
    }
}
