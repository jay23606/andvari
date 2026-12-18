package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.WaitingChange
import io.silencelen.andvari.core.app.WaitingChanges
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.WaitingKnown
import io.silencelen.andvari.core.app.WaitingNotice
import io.silencelen.andvari.core.app.WaitingResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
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

/** A shared vault's row on the iPhone answers what Android's row answers: a stopped move's close, the sender's confirmation here, and a finished act said. */
class IphoneSharingRowAnswersTest {
    /** The engine's acts on a vault's waiting change and on a stopped move, counted; [real] hands them to the stand-in itself. */
    private class Acts(val inner: SharedVaultsApi) : SharedVaultsApi by inner, WaitingChanges {
        val withdrawn = ArrayList<WaitingChange>()
        val deleted = ArrayList<WaitingChange>()
        val closed = ArrayList<SharedVaultRow>()
        var answer: WaitingResult = WaitingResult.WITHDRAWN_NOT_MADE
        var closeAnswer: VaultActionResult = VaultActionResult.DONE
        var hold: CompletableDeferred<Unit>? = null
        var closeFault: Throwable? = null
        var during: () -> Unit = {}
        var real = false

        private val own get() = inner as WaitingChanges

        override suspend fun withdrawWaiting(change: WaitingChange): WaitingResult {
            withdrawn += change
            hold?.await()
            return if (real) own.withdrawWaiting(change) else answer
        }

        override suspend fun deleteWaitingNow(change: WaitingChange): WaitingResult {
            deleted += change
            hold?.await()
            return if (real) own.deleteWaitingNow(change) else answer
        }

        override fun dismissWaitingNotice(notice: WaitingNotice) = own.dismissWaitingNotice(notice)

        override fun closeFrozenMove(vault: SharedVaultRow): VaultActionResult {
            closed += vault
            during()
            closeFault?.let { throw it }
            return closeAnswer
        }
    }

    /** The shared vaults with no acts on a change that waits. */
    private class NoActs(inner: SharedVaultsApi) : SharedVaultsApi by inner

    /** The contacts, with Confirm on this device counted, held by [hold] and throwing [fault]. */
    private class People(inner: ContactsApi) : ContactsApi by inner {
        val confirmed = ArrayList<ContactRow>()
        var hold: CompletableDeferred<Unit>? = null
        var fault: Throwable? = null

        override suspend fun confirmOnThisDevice(contact: ContactRow): PlainResult {
            confirmed += contact
            hold?.await()
            fault?.let { throw it }
            return PlainResult.DONE
        }
    }

    /** The bed's engine; [shared] null draws the stand-in's own shared vaults. */
    private class Api(val fake: FakeAppApi, withActs: Boolean) : AppApi by fake {
        var shared: List<SharedVaultRow>? = emptyList()
        val acts = Acts(fake.vaults)
        val people = People(fake.contacts)
        private val given: SharedVaultsApi = if (withActs) acts else NoActs(fake.vaults)

        override val vaults: SharedVaultsApi get() = given
        override val contacts: ContactsApi get() = people

        /** The pictures the model and the Swift side's list read, told by the bed. */
        val pictures = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = pictures

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val rows = shared ?: return s
                return AppSnapshot(s.phase, s.entry, s.locked, s.account?.let { withVaults(it, rows) }, s.instance, s.oldData, s.busy)
            }
    }

    private class Bed(withActs: Boolean = true) {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS), withActs)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions get() = screens.actions

        fun seen() {
            val s = api.snapshot
            api.pictures.value = s
            m.onSnapshot(s)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn().rows) { out += it } }

        /** The list drawn from this bed's own snapshot. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }

        /** The list the Swift side is handed. */
        fun handed(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        fun ids(): List<String> = all().map { it.id }

        fun set(vararg rows: SharedVaultRow) {
            api.shared = rows.toList()
            seen()
        }

        fun open() {
            actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun press(id: String): IphoneRow.Press? = all().filterIsInstance<IphoneRow.Press>().singleOrNull { it.id == id }

        /** The press of [vaultId] whose id begins with [part] and the number after it; null where none is drawn. */
        fun numbered(vaultId: String, part: String): IphoneRow.Press? =
            all().filterIsInstance<IphoneRow.Press>().singleOrNull { it.id.startsWith(IphoneSharingRows.vaultRowId(vaultId, part) + ".") }

        fun lineOf(vaultId: String, part: String): IphoneRow.Line? =
            all().filterIsInstance<IphoneRow.Line>().singleOrNull { it.id == IphoneSharingRows.vaultRowId(vaultId, part) }

        /** The lines said at the top of the page. */
        fun above(): List<IphoneRow.Line> = all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith(IphoneSharingRows.PAGE_SAID + ".") }

        fun tap(p: IphoneRow.Press) {
            p.tap.press(emptyMap())
            seen()
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }
    }

    private companion object {
        val W = IphoneSharingRows

        fun withVaults(a: AccountSnapshot, rows: List<SharedVaultRow>) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, rows, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            a.liveUpdates, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun row(
            id: String,
            waiting: WaitingChange? = null,
            name: String? = "Team",
            log: VaultLogState = VaultLogState.VERIFIED,
            sender: ContactRow? = null,
            frozen: CopyLine? = null,
        ) = SharedVaultRow(
            id, name, RoleInVault.OWNER, log, null, null, sender, false, false, 0L, 0L, false, null,
            waiting != null, true, true, false, waiting = waiting, frozenMoveClose = frozen,
        )

        fun change(vaultId: String, kind: WaitingKind, asks: Boolean = false, names: PersonName? = null, vaultName: String? = "Team") =
            WaitingChange(vaultId, kind, names, null, 1L, WaitingKnown.CANNOT_TELL, false, true, asks, vaultName, null, null, "h-$vaultId", Any())

        fun contact(userId: String, label: String = "Ann") = ContactRow(userId, label, 1L, true, false, "", false)

        fun frozenLine(name: String = "Team") = CopyLine.of(CopyKey.MOVE_FROZEN_CLOSE, "New", name, "3")
    }

    private fun closeId(vaultId: String) = W.vaultRowId(vaultId, W.FROZEN_MOVE_CLOSE)
    private fun confirmId(vaultId: String) = W.vaultRowId(vaultId, W.CONFIRM_SENDER)

    /** Attack: the line or the press left out or out of order, a press reaching another vault's move or a row that no longer offers it, DONE or STALE said. */
    @Test
    fun aStoppedMoveDrawsItsLineAndAPressThatClosesTheRowThatStandsNow() {
        val b = Bed()
        val first = row("f", change("f", WaitingKind.REMOVE, names = PersonName.Unverified("Sam")), frozen = frozenLine())
        b.set(first, row("g", frozen = frozenLine()))
        b.open()
        val ids = b.ids()
        val waitingLast = ids.indexOfLast { it.startsWith(W.vaultRowId("f", "waiting.")) }
        val lineAt = ids.indexOf(W.vaultRowId("f", W.FROZEN_MOVE))
        assertTrue(waitingLast >= 0 && lineAt > waitingLast, "after the waiting change's rows: $ids")
        assertEquals(lineAt + 1, ids.indexOf(closeId("f")), "the press under its line")
        assertEquals(W.line(frozenLine()).shown(), assertNotNull(b.lineOf("f", W.FROZEN_MOVE)).text.shown())
        val close = assertNotNull(b.press(closeId("f")))
        assertEquals(IphonePressStyle.QUIET, close.style)
        assertEquals(IphonePlaceholder.MOVE_FROZEN_CLOSE_BUTTON, assertIs<IphoneText.Ph>(close.label).placeholder)
        assertTrue(close.enabled)

        val now = row("f", frozen = frozenLine())
        b.set(now, row("g", frozen = frozenLine()))
        b.tap(close)
        assertSame(now, b.api.acts.closed.single(), "once, with the row that stands now")
        assertNull(b.lineOf("f", W.WAITING_SAID), "nothing for DONE")
        b.api.acts.closeAnswer = VaultActionResult.STALE
        b.tap(assertNotNull(b.press(closeId("f"))))
        assertNull(b.lineOf("f", W.WAITING_SAID), "nothing for STALE")
        b.api.acts.closeAnswer = VaultActionResult.UNREACHABLE
        b.tap(assertNotNull(b.press(closeId("f"))))
        assertEquals(3, b.api.acts.closed.size)
        val said = assertNotNull(b.lineOf("f", W.WAITING_SAID), "another result is said under the vault")
        assertEquals(IphoneLineLook.ERROR, said.look)
        val words = IphoneSentences.said(Said(b.m.placeOf(b.api.snapshot), VaultActionResult.UNREACHABLE, Words.ofResult(), retryAfterSeconds = b.api.retryAfterSeconds()))
        assertEquals(assertNotNull(words).shown(), said.text.shown())
        assertNull(b.lineOf("g", W.WAITING_SAID))
        assertTrue(b.above().isEmpty())

        val kept = assertNotNull(b.press(closeId("f")))
        b.set(row("f"), row("g", frozen = frozenLine()))
        assertNull(b.press(closeId("f")), "no longer offered: not drawn")
        b.tap(kept)
        b.actions.closeFrozenMove("f") {}
        assertEquals(3, b.api.acts.closed.size, "a row that no longer offers it asks nothing")
        b.tap(assertNotNull(b.press(closeId("g"))))
        assertEquals("g", b.api.acts.closed.last().vaultId)
        b.crashes.none()

        val none = Bed(withActs = false)
        none.set(row("f", frozen = frozenLine()))
        none.open()
        assertNotNull(none.lineOf("f", W.FROZEN_MOVE), "the line")
        assertNull(none.press(closeId("f")), "no press")
        none.actions.closeFrozenMove("f") {}
        none.crashes.none()
    }

    /** Attack: the confirmation reaching another person than the row's sender, twice, a kept press after the row names another or none. */
    @Test
    fun theSendersConfirmationActsOnceOnTheSenderTheRowNamesNow() {
        val b = Bed()
        b.set(row("c", log = VaultLogState.CONFIRM_FIRST, sender = contact("u-1")), row("p"))
        b.open()
        val press = assertNotNull(b.press(confirmId("c")))
        assertEquals(IphonePressStyle.SECOND, press.style)
        assertEquals(IphoneText.of(CopyKey.CONFIRM_ON_THIS_DEVICE).shown(), press.label.shown())
        assertTrue(press.enabled)
        assertNull(b.press(confirmId("p")), "only where the row names a sender to confirm")

        val held = contact("u-1")
        b.set(row("c", log = VaultLogState.CONFIRM_FIRST, sender = held), row("p"))
        b.tap(press)
        assertSame(held, b.api.people.confirmed.single(), "the contact held now for that person, once")

        val kept = assertNotNull(b.press(confirmId("c")))
        b.set(row("c", log = VaultLogState.CONFIRM_FIRST, sender = contact("u-2")), row("p"))
        b.tap(kept)
        assertEquals(1, b.api.people.confirmed.size, "another sender: nothing is asked")
        val again = assertNotNull(b.press(confirmId("c")))
        b.set(row("c"), row("p"))
        assertNull(b.press(confirmId("c")))
        b.tap(again)
        b.actions.confirmVaultSender("c", "u-2") {}
        assertEquals(1, b.api.people.confirmed.size, "none named: nothing is asked")
        b.crashes.none()
    }

    /** Attack: two asks at once, a press drawn on while another act runs, a mark left after the engine threw. */
    @Test
    fun bothPressesObeyThePagesOneAskAndLeaveNoMark() {
        val b = Bed()
        b.set(
            row("f", frozen = frozenLine()),
            row("c", log = VaultLogState.CONFIRM_FIRST, sender = contact("u-1")),
            row("w", change("w", WaitingKind.REMOVE, names = PersonName.Unverified("Sam"))),
        )
        b.open()
        val hold = CompletableDeferred<Unit>()
        b.api.people.hold = hold
        b.tap(assertNotNull(b.press(confirmId("c"))))
        assertEquals(1, b.api.people.confirmed.size)
        assertFalse(b.actions.sharingCreateFree)
        assertFalse(assertNotNull(b.press(closeId("f"))).enabled, "drawn off while Confirm runs")
        assertFalse(assertNotNull(b.press(confirmId("c"))).enabled)
        b.actions.closeFrozenMove("f") {}
        b.actions.confirmVaultSender("c", "u-1") {}
        b.actions.withdrawWaiting(b.actions.waitingChangeNumber(assertNotNull(b.api.snapshot.account).vaults.first { it.vaultId == "w" }.waiting!!)) {}
        assertEquals(0, b.api.acts.closed.size)
        assertEquals(1, b.api.people.confirmed.size)
        assertEquals(0, b.api.acts.withdrawn.size, "the page's acts are off")
        hold.complete(Unit)
        b.seen()
        assertTrue(b.actions.sharingCreateFree, "no mark is left")

        var freeDuring: Boolean? = null
        b.api.acts.during = {
            freeDuring = b.actions.sharingCreateFree
            b.actions.confirmVaultSender("c", "u-1") {}
        }
        b.tap(assertNotNull(b.press(closeId("f"))))
        assertEquals(1, b.api.acts.closed.size)
        assertEquals(false, freeDuring, "the page's acts are off while Close runs")
        assertEquals(1, b.api.people.confirmed.size)
        assertTrue(b.actions.sharingCreateFree)
        b.api.acts.during = {}

        b.api.acts.closeFault = IllegalStateException("thrown by the engine")
        b.tap(assertNotNull(b.press(closeId("f"))))
        assertEquals(2, b.api.acts.closed.size)
        assertTrue(b.actions.sharingCreateFree, "no mark is left after a throw")
        b.api.acts.closeFault = null
        b.api.people.hold = null
        b.api.people.fault = IllegalStateException("thrown by the engine")
        b.tap(assertNotNull(b.press(confirmId("c"))))
        assertEquals(2, b.api.people.confirmed.size)
        assertTrue(b.actions.sharingCreateFree, "no mark is left after a throw")
        assertTrue(assertNotNull(b.press(closeId("f"))).enabled)
        b.api.people.fault = null

        val waitHold = CompletableDeferred<Unit>()
        b.api.acts.hold = waitHold
        b.tap(assertNotNull(b.numbered("w", W.WAITING_WITHDRAW)))
        assertEquals(1, b.api.acts.withdrawn.size)
        assertFalse(assertNotNull(b.press(closeId("f"))).enabled, "drawn off while another act of the page runs")
        assertFalse(assertNotNull(b.press(confirmId("c"))).enabled)
        b.actions.closeFrozenMove("f") {}
        b.actions.confirmVaultSender("c", "u-1") {}
        assertEquals(2, b.api.acts.closed.size)
        assertEquals(2, b.api.people.confirmed.size)
        waitHold.complete(Unit)
        b.seen()
        b.crashes.none()
    }

    /** Attack: a finished deletion lost with its row, said twice, kept past a lock, a new content or the next act. */
    @Test
    fun aFinishedActWhoseRowWentIsSaidAtTheTopOfThePageUntilTheNextAct() {
        // The stand-in's own engine: after a successful Delete it now the vault's row stays, read deleted.
        val own = Bed()
        own.api.shared = null
        own.api.acts.real = true
        own.seen()
        val vault = assertNotNull(own.api.snapshot.account).vaults.first { it.name != null && it.log == VaultLogState.VERIFIED }
        assertTrue(own.api.fake.script.changeWaits(assertNotNull(vault.name), WaitingKind.DELETION))
        assertTrue(own.api.fake.script.waitingDeletionLooked(assertNotNull(vault.name)))
        own.seen()
        own.open()
        own.tap(assertNotNull(own.numbered(vault.vaultId, W.WAITING_DELETE_NOW)))
        assertEquals(1, own.api.acts.deleted.size)
        val after = assertNotNull(assertNotNull(own.api.snapshot.account).vaults.firstOrNull { it.vaultId == vault.vaultId }, "the row stays")
        assertTrue(after.deleted)
        assertEquals(IphoneText.of(CopyKey.WAITING_DELETED).shown(), assertNotNull(own.lineOf(vault.vaultId, W.WAITING_SAID)).text.shown())
        assertTrue(own.above().isEmpty(), "said once, under its row")
        own.crashes.none()

        // A picture in which the row goes: the sentence stands at the top of the page.
        val b = Bed()
        b.set(row("d", change("d", WaitingKind.DELETION, asks = true)), row("e", change("e", WaitingKind.REMOVE, names = PersonName.Unverified("Sam"))))
        b.open()
        b.api.acts.answer = WaitingResult.DELETED
        b.tap(assertNotNull(b.numbered("d", W.WAITING_DELETE_NOW)))
        b.set(row("e", change("e", WaitingKind.REMOVE, names = PersonName.Unverified("Sam"))))
        val top = b.above().single()
        assertEquals(IphoneText.of(CopyKey.WAITING_DELETED).shown(), top.text.shown())
        assertEquals(IphoneLineLook.PLAIN, top.look)
        assertEquals(b.ids().indexOf(W.TITLE) + 1, b.ids().indexOf(top.id), "at the top of the page")
        assertNull(b.lineOf("e", W.WAITING_SAID))
        b.seen()
        assertEquals(1, b.above().size, "said once")
        b.api.acts.answer = WaitingResult.STALE
        b.tap(assertNotNull(b.numbered("e", W.WAITING_WITHDRAW)))
        assertTrue(b.above().isEmpty(), "gone at the next act of the page")

        // The row gone before the answer came; then a lock.
        b.set(row("d", change("d", WaitingKind.DELETION, asks = true)), row("e", change("e", WaitingKind.REMOVE, names = PersonName.Unverified("Sam"))))
        b.api.acts.answer = WaitingResult.DELETED
        val hold = CompletableDeferred<Unit>()
        b.api.acts.hold = hold
        b.tap(assertNotNull(b.numbered("d", W.WAITING_DELETE_NOW)))
        b.set(row("e", change("e", WaitingKind.REMOVE, names = PersonName.Unverified("Sam"))))
        hold.complete(Unit)
        b.seen()
        b.api.acts.hold = null
        assertEquals(1, b.above().size, "said where it still stands")
        b.lock()
        b.unlock()
        if (!b.m.sharingOnShow()) b.open()
        assertTrue(b.above().isEmpty(), "gone at a lock and a new content")

        // Withdraw's result where the row goes: the same.
        b.api.acts.answer = WaitingResult.WITHDRAWN_NOT_MADE
        b.tap(assertNotNull(b.numbered("e", W.WAITING_WITHDRAW)))
        b.set()
        assertEquals(IphoneText.of(CopyKey.WAITING_WITHDRAWN_NOT_MADE).shown(), b.above().single().text.shown())
        b.crashes.none()
    }

    /** Attack: a refused deletion said at the top as well as under its row, or not in the error look. */
    @Test
    fun aRefusedDeletionIsSaidUnderItsRowOnly() {
        val b = Bed()
        val d = row("d", change("d", WaitingKind.DELETION, asks = true))
        b.set(d)
        b.open()
        b.api.acts.answer = WaitingResult.DELETE_REFUSED
        b.tap(assertNotNull(b.numbered("d", W.WAITING_DELETE_NOW)))
        b.set(d)
        val said = assertNotNull(b.lineOf("d", W.WAITING_SAID))
        assertEquals(IphoneText.of(CopyKey.WAITING_DELETE_REFUSED).shown(), said.text.shown())
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertTrue(b.above().isEmpty(), "not also at the top")
        b.crashes.none()
    }

    /** Attack: the presses drawn only by the page's own function and never on the list the Swift side is handed. */
    @Test
    fun theListTheSwiftSideIsHandedCarriesThePressesAndTheyAct() {
        val b = Bed()
        b.set(
            row("w", change("w", WaitingKind.DELETION, asks = true)),
            row("f", frozen = frozenLine()),
            row("c", log = VaultLogState.CONFIRM_FIRST, sender = contact("u-1")),
        )
        b.open()
        val handed = b.handed().filterIsInstance<IphoneRow.Press>()
        val delete = handed.single { it.id.startsWith(W.vaultRowId("w", W.WAITING_DELETE_NOW) + ".") }
        val close = handed.single { it.id == closeId("f") }
        val confirm = handed.single { it.id == confirmId("c") }
        b.api.acts.answer = WaitingResult.DELETE_REFUSED
        b.tap(delete)
        assertEquals(1, b.api.acts.deleted.size)
        assertTrue(b.handed().any { it.id == W.vaultRowId("w", W.WAITING_SAID) }, "its answer on the handed list")
        b.tap(close)
        assertEquals("f", b.api.acts.closed.single().vaultId)
        b.tap(confirm)
        assertEquals("u-1", b.api.people.confirmed.single().userId)
        b.crashes.none()
    }

    /** Attack: a row id that carries a name, an account id or a vault's name; a hidden page or a lock that still draws or asks. */
    @Test
    fun noNewRowIdHoldsANameAndAHiddenOrLockedPageDrawsAndAsksNothing() {
        val b = Bed()
        b.set(
            row("v-9", frozen = frozenLine("Quixvault"), name = "Quixvault"),
            row("v-8", log = VaultLogState.CONFIRM_FIRST, sender = contact("acct-7781", "Zorblax"), name = "Quixvault"),
            row("v-7", change("v-7", WaitingKind.DELETION, asks = true, vaultName = "Quixvault"), name = "Quixvault"),
        )
        b.open()
        b.api.acts.closeAnswer = VaultActionResult.FAILED
        b.tap(assertNotNull(b.press(closeId("v-9"))))
        b.api.acts.answer = WaitingResult.DELETED
        b.tap(assertNotNull(b.numbered("v-7", W.WAITING_DELETE_NOW)))
        b.set(
            row("v-9", frozen = frozenLine("Quixvault"), name = "Quixvault"),
            row("v-8", log = VaultLogState.CONFIRM_FIRST, sender = contact("acct-7781", "Zorblax"), name = "Quixvault"),
        )
        assertEquals(1, b.above().size)
        assertNotNull(b.lineOf("v-9", W.WAITING_SAID))
        for (id in b.ids()) {
            assertFalse(id.contains("Zorblax") || id.contains("acct-7781") || id.contains("Quixvault"), id)
        }

        val close = assertNotNull(b.press(closeId("v-9")))
        val confirm = assertNotNull(b.press(confirmId("v-8")))
        b.actions.closeSharing()
        b.seen()
        assertFalse(b.ids().any { it.startsWith(W.vaultRowId("v-9", "")) || it.startsWith(W.PAGE_SAID) }, "a hidden page draws nothing")
        b.tap(close)
        b.tap(confirm)
        b.actions.closeFrozenMove("v-9") {}
        b.actions.confirmVaultSender("v-8", "acct-7781") {}
        assertEquals(1, b.api.acts.closed.size, "a hidden page asks nothing")
        assertEquals(0, b.api.people.confirmed.size)

        b.open()
        val closeAgain = assertNotNull(b.press(closeId("v-9")))
        val confirmAgain = assertNotNull(b.press(confirmId("v-8")))
        b.lock()
        assertFalse(b.ids().any { it.startsWith(W.vaultRowId("v-9", "")) || it.startsWith(W.PAGE_SAID) }, "a lock draws nothing")
        b.tap(closeAgain)
        b.tap(confirmAgain)
        b.actions.closeFrozenMove("v-9") {}
        b.actions.confirmVaultSender("v-8", "acct-7781") {}
        assertEquals(1, b.api.acts.closed.size, "after a lock nothing is asked")
        assertEquals(0, b.api.people.confirmed.size)
        b.crashes.none()
    }
}
