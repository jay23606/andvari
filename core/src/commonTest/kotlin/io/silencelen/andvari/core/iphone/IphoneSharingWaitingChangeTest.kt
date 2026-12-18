package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PersonName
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IphoneSharingWaitingChangeTest {
    /** The engine's acts on a change that waits, counted, each answering [answer] once [hold] lets it go, or throwing [fault]. */
    private class Acts(val inner: SharedVaultsApi) : SharedVaultsApi by inner, WaitingChanges {
        val withdrawn = ArrayList<WaitingChange>()
        val deleted = ArrayList<WaitingChange>()
        val copied = ArrayList<String>()
        var answer: WaitingResult = WaitingResult.WITHDRAWN_NOT_MADE
        var hold: CompletableDeferred<Unit>? = null
        var copyHold: CompletableDeferred<Unit>? = null
        var fault: Throwable? = null

        override suspend fun withdrawWaiting(change: WaitingChange): WaitingResult {
            withdrawn += change
            return reply()
        }

        override suspend fun deleteWaitingNow(change: WaitingChange): WaitingResult {
            deleted += change
            return reply()
        }

        private suspend fun reply(): WaitingResult {
            hold?.await()
            fault?.let { throw it }
            return answer
        }

        override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
            copied += vault.vaultId
            copyHold?.await()
            return inner.saveItemsElsewhere(vault, toVaultId)
        }

        override fun dismissWaitingNotice(notice: WaitingNotice) = (inner as WaitingChanges).dismissWaitingNotice(notice)
        override fun closeFrozenMove(vault: SharedVaultRow): VaultActionResult = (inner as WaitingChanges).closeFrozenMove(vault)
    }

    /** The shared vaults with no acts on a change that waits. */
    private class NoActs(inner: SharedVaultsApi) : SharedVaultsApi by inner

    private class Api(val fake: FakeAppApi, withActs: Boolean) : AppApi by fake {
        var shared: List<SharedVaultRow> = emptyList()
        val acts = Acts(fake.vaults)
        private val given: SharedVaultsApi = if (withActs) acts else NoActs(fake.vaults)

        override val vaults: SharedVaultsApi get() = given

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return AppSnapshot(s.phase, s.entry, s.locked, s.account?.let { withVaults(it, shared) }, s.instance, s.oldData, s.busy)
            }
    }

    private class Bed(withActs: Boolean = true) {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS), withActs)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions get() = screens.actions

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn().rows) { out += it } }

        /** The list drawn from this bed's own snapshot, which lists the shared vaults a case sets. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }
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

        /** The press of [vaultId] whose id begins with [part] and the number after it; null where none is drawn. */
        fun pressOf(vaultId: String, part: String): IphoneRow.Press? =
            all().filterIsInstance<IphoneRow.Press>().singleOrNull { it.id.startsWith(IphoneSharingRows.vaultRowId(vaultId, part) + ".") }

        fun lineOf(vaultId: String, part: String): IphoneRow.Line? =
            all().filterIsInstance<IphoneRow.Line>().singleOrNull { it.id == IphoneSharingRows.vaultRowId(vaultId, part) }

        fun tap(p: IphoneRow.Press) {
            p.tap.press(emptyMap())
            seen()
        }

        /** The parts of [vaultId]'s rows that belong to its change that waits, in their order, each without its number. */
        fun waitingParts(vaultId: String): List<String> {
            val start = IphoneSharingRows.vaultRowId(vaultId, "")
            return ids().filter { it.startsWith(start + "waiting.") }.map { waitingPart(it.removePrefix(start)) }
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

        /** A part of a waiting row's id, without the number a press carries after it. */
        fun waitingPart(rest: String): String = listOf(W.WAITING_DELETE_NOW, W.WAITING_WITHDRAW).firstOrNull { rest.startsWith("$it.") } ?: rest

        fun withVaults(a: AccountSnapshot, rows: List<SharedVaultRow>) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, rows, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            a.liveUpdates, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun row(id: String, waiting: WaitingChange?, name: String? = "Team", role: RoleInVault = RoleInVault.OWNER) = SharedVaultRow(
            id, name, role, VaultLogState.VERIFIED, null, null, null, false, false, 0L, 0L, false, null,
            waiting != null, true, true, false, waiting = waiting,
        )

        fun change(
            vaultId: String,
            kind: WaitingKind,
            names: PersonName? = null,
            role: RoleInVault? = null,
            roleBack: RoleInVault? = null,
            known: WaitingKnown = WaitingKnown.CANNOT_TELL,
            sending: Boolean = false,
            canWithdraw: Boolean = true,
            asks: Boolean = false,
            vaultName: String? = "Team",
            memberId: String? = null,
        ) = WaitingChange(vaultId, kind, names, role, 1L, known, sending, canWithdraw, asks, vaultName, memberId, roleBack, "h-$vaultId", Any())
    }

    private fun ph(row: IphoneRow.Line?, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(assertNotNull(row, what).text, what)

    /** Attack: the member named otherwise than by the change, the role left out, the lines out of Android's order, the mark beside them, a press with no label. */
    @Test
    fun aMembersChangeDrawsWhichChangeItsLineTheSendingLineAndWithdrawInAndroidsOrder() {
        val b = Bed()
        val sam = PersonName.Unverified("Sam")
        val add = change("a", WaitingKind.ADD, names = sam, role = RoleInVault.WRITER, sending = true)
        val remove = change("r", WaitingKind.REMOVE, names = PersonName.Contact("Kim"), canWithdraw = false, known = WaitingKnown.SERVER_SAYS_STORED)
        val roleFrom = change("f", WaitingKind.ROLE, names = sam, role = RoleInVault.READER, roleBack = RoleInVault.WRITER)
        val roleTo = change("t", WaitingKind.ROLE, names = sam, role = RoleInVault.READER)
        val offer = change("o", WaitingKind.OFFER, names = sam, known = WaitingKnown.NOT_STORED)
        b.set(row("a", add), row("r", remove), row("f", roleFrom), row("t", roleTo), row("o", offer))
        b.open()
        assertEquals(listOf(W.WAITING_KIND, W.WAITING_LINE, W.WAITING_SENDING, W.WAITING_WITHDRAW), b.waitingParts("a"))
        assertNull(b.lineOf("a", W.CHANGE_WAITING), "no plain mark beside the change's own lines")
        val kind = ph(b.lineOf("a", W.WAITING_KIND), "which change")
        assertEquals(IphonePlaceholder.WAITING_KIND_ADD, kind.placeholder)
        assertEquals(listOf(IphoneSharingRows.personLine(sam), IphoneSharingRows.roleWord(RoleInVault.WRITER)), kind.args)
        assertEquals(IphoneText.of(add.line).shown(), assertNotNull(b.lineOf("a", W.WAITING_LINE)).text.shown())
        assertEquals(IphoneText.of(CopyKey.WAITING_SENDING).shown(), assertNotNull(b.lineOf("a", W.WAITING_SENDING)).text.shown())
        val withdraw = assertNotNull(b.pressOf("a", W.WAITING_WITHDRAW))
        assertEquals(IphoneText.of(CopyKey.WAITING_WITHDRAW).shown(), withdraw.label.shown())
        assertEquals(IphonePressStyle.QUIET, withdraw.style)
        assertTrue(withdraw.enabled)

        assertEquals(listOf(W.WAITING_KIND, W.WAITING_LINE), b.waitingParts("r"), "no label, no press")
        assertEquals(IphonePlaceholder.WAITING_KIND_REMOVE, ph(b.lineOf("r", W.WAITING_KIND), "remove").placeholder)
        assertEquals(listOf("Kim"), ph(b.lineOf("r", W.WAITING_KIND), "remove").args)
        assertEquals(IphoneText.of(CopyKey.WAITING_SERVER_SAYS_STORED).shown(), assertNotNull(b.lineOf("r", W.WAITING_LINE)).text.shown())
        val from = ph(b.lineOf("f", W.WAITING_KIND), "role from")
        assertEquals(IphonePlaceholder.WAITING_KIND_ROLE, from.placeholder)
        assertEquals(listOf(IphoneSharingRows.personLine(sam), "writer", "reader"), from.args)
        val to = ph(b.lineOf("t", W.WAITING_KIND), "role to")
        assertEquals(IphonePlaceholder.WAITING_KIND_ROLE_TO, to.placeholder)
        assertEquals(listOf(IphoneSharingRows.personLine(sam), "reader"), to.args)
        assertEquals(IphonePlaceholder.WAITING_KIND_OFFER, ph(b.lineOf("o", W.WAITING_KIND), "offer").placeholder)
        assertEquals(IphoneText.of(CopyKey.WAITING_NOT_MADE_YET).shown(), assertNotNull(b.lineOf("o", W.WAITING_LINE)).text.shown())
        assertEquals(listOf(W.WAITING_KIND, W.WAITING_LINE, W.WAITING_WITHDRAW), b.waitingParts("o"))
        b.crashes.none()
    }

    /** Attack: the question left out, Delete it now without it, Keep the vault under another label, a press for a deletion not asked about. */
    @Test
    fun aDeletionThatAsksDrawsTheQuestionWithItsTwoPressesAndOneNotAskedDrawsItsLineOnly() {
        val b = Bed()
        val asks = change("d", WaitingKind.DELETION, asks = true, vaultName = "Ops")
        val quiet = change("q", WaitingKind.DELETION, asks = false, canWithdraw = true)
        b.set(row("d", asks), row("q", quiet))
        b.open()
        assertEquals(listOf(W.WAITING_LINE, W.WAITING_ASK, W.WAITING_DELETE_NOW, W.WAITING_WITHDRAW), b.waitingParts("d"))
        assertEquals(IphoneText.of(CopyKey.WAITING_DELETE).shown(), assertNotNull(b.lineOf("d", W.WAITING_LINE)).text.shown())
        assertEquals(IphoneText.of(assertNotNull(asks.askLine)).shown(), assertNotNull(b.lineOf("d", W.WAITING_ASK)).text.shown())
        assertEquals(IphoneText.of(CopyKey.WAITING_DELETE_NOW).shown(), assertNotNull(b.pressOf("d", W.WAITING_DELETE_NOW)).label.shown())
        assertEquals(IphoneText.of(CopyKey.WAITING_KEEP_VAULT).shown(), assertNotNull(b.pressOf("d", W.WAITING_WITHDRAW)).label.shown())
        assertEquals(listOf(W.WAITING_LINE), b.waitingParts("q"), "not asked yet: its line and no press")
        b.crashes.none()
    }

    /** Attack: a press acting on a change it was not drawn for, twice, on another vault's, or on a newer change of the same vault. */
    @Test
    fun eachPressActsOnceOnTheVeryChangeOfItsRowAndAKeptPressAsksNothing() {
        val b = Bed()
        val one = change("one", WaitingKind.ADD, names = PersonName.Unverified("Sam"), role = RoleInVault.READER)
        val two = change("two", WaitingKind.DELETION, asks = true)
        b.set(row("one", one), row("two", two))
        b.open()
        b.tap(assertNotNull(b.pressOf("one", W.WAITING_WITHDRAW)))
        assertEquals(1, b.api.acts.withdrawn.size)
        assertSame(one, b.api.acts.withdrawn.single())
        b.tap(assertNotNull(b.pressOf("two", W.WAITING_DELETE_NOW)))
        assertSame(two, b.api.acts.deleted.single())
        b.tap(assertNotNull(b.pressOf("two", W.WAITING_WITHDRAW)))
        assertEquals(2, b.api.acts.withdrawn.size)
        assertSame(two, b.api.acts.withdrawn[1])

        val kept = assertNotNull(b.pressOf("one", W.WAITING_WITHDRAW))
        val keptDelete = assertNotNull(b.pressOf("two", W.WAITING_DELETE_NOW))
        val newer = change("one", WaitingKind.ADD, names = PersonName.Unverified("Sam"), role = RoleInVault.READER)
        val newerDeletion = change("two", WaitingKind.DELETION, asks = true)
        b.set(row("one", newer), row("two", newerDeletion))
        b.tap(kept)
        b.tap(keptDelete)
        assertEquals(2, b.api.acts.withdrawn.size, "a kept press asks nothing")
        assertEquals(1, b.api.acts.deleted.size, "a kept press asks nothing")
        b.tap(assertNotNull(b.pressOf("one", W.WAITING_WITHDRAW)))
        assertSame(newer, b.api.acts.withdrawn.last())

        val keptNow = assertNotNull(b.pressOf("one", W.WAITING_WITHDRAW))
        val number = b.actions.waitingChangeNumber(newer)
        b.set(row("one", null), row("two", newerDeletion))
        b.tap(keptNow)
        var answered = false
        b.actions.withdrawWaiting(number) { answered = it != null }
        assertEquals(3, b.api.acts.withdrawn.size, "none waits now: nothing is asked")
        assertFalse(answered)
        b.crashes.none()
    }

    /** Attack: two asks at once, a press drawn on while another act runs, a mark left after the engine threw. */
    @Test
    fun oneAskAtATimeAndNoMarkIsLeftAlsoWhenTheEngineThrows() {
        val b = Bed()
        val one = change("one", WaitingKind.REMOVE, names = PersonName.Unverified("Sam"))
        val two = change("two", WaitingKind.DELETION, asks = true)
        b.set(row("one", one), row("two", two))
        b.open()
        val hold = CompletableDeferred<Unit>()
        b.api.acts.hold = hold
        b.tap(assertNotNull(b.pressOf("one", W.WAITING_WITHDRAW)))
        assertEquals(1, b.api.acts.withdrawn.size)
        assertFalse(assertNotNull(b.pressOf("two", W.WAITING_DELETE_NOW)).enabled, "drawn off while one runs")
        assertFalse(assertNotNull(b.pressOf("two", W.WAITING_WITHDRAW)).enabled)
        assertFalse(assertIs<IphoneRow.Press>(b.all().single { it.id == W.vaultRowId("one", W.COPY_ITEMS) }).enabled, "the page's other acts are off")
        assertFalse(b.actions.sharingCreateFree)
        b.actions.deleteWaitingNow(b.actions.waitingChangeNumber(two)) {}
        b.actions.withdrawWaiting(b.actions.waitingChangeNumber(two)) {}
        assertEquals(0, b.api.acts.deleted.size, "its act asks nothing")
        assertEquals(1, b.api.acts.withdrawn.size)
        hold.complete(Unit)
        b.seen()
        assertTrue(b.actions.sharingCreateFree, "no mark is left")
        assertTrue(assertNotNull(b.pressOf("two", W.WAITING_DELETE_NOW)).enabled)

        b.api.acts.hold = null
        b.api.acts.fault = IllegalStateException("thrown by the engine")
        b.tap(assertNotNull(b.pressOf("two", W.WAITING_DELETE_NOW)))
        assertEquals(1, b.api.acts.deleted.size)
        assertTrue(b.actions.sharingCreateFree, "no mark is left after a throw")
        assertTrue(assertNotNull(b.pressOf("one", W.WAITING_WITHDRAW)).enabled)
        b.api.acts.fault = null

        val copyHold = CompletableDeferred<Unit>()
        b.api.acts.copyHold = copyHold
        b.tap(assertIs<IphoneRow.Press>(b.all().single { it.id == W.vaultRowId("one", W.COPY_ITEMS) }))
        assertEquals(listOf("one"), b.api.acts.copied)
        assertFalse(assertNotNull(b.pressOf("one", W.WAITING_WITHDRAW)).enabled, "drawn off while another act of the page runs")
        assertFalse(assertNotNull(b.pressOf("two", W.WAITING_DELETE_NOW)).enabled)
        b.actions.withdrawWaiting(b.actions.waitingChangeNumber(one)) {}
        b.actions.deleteWaitingNow(b.actions.waitingChangeNumber(two)) {}
        assertEquals(1, b.api.acts.withdrawn.size)
        assertEquals(1, b.api.acts.deleted.size)
        copyHold.complete(Unit)
        b.seen()
        b.crashes.none()
    }

    /** Attack: a result's sentence lost where it means done, a trouble said in other words, STALE said, the line under another vault or kept past a lock. */
    @Test
    fun theResultIsSaidUnderItsVaultAndGoesAtALockAndWithTheVault() {
        val b = Bed()
        val one = change("one", WaitingKind.REMOVE, names = PersonName.Unverified("Sam"))
        val two = change("two", WaitingKind.REMOVE, names = PersonName.Unverified("Lee"))
        b.set(row("one", one), row("two", two))
        b.open()
        b.api.acts.answer = WaitingResult.WITHDRAWN_NOT_MADE
        b.tap(assertNotNull(b.pressOf("one", W.WAITING_WITHDRAW)))
        b.set(row("one", null), row("two", two))
        assertEquals(IphoneText.of(CopyKey.WAITING_WITHDRAWN_NOT_MADE).shown(), assertNotNull(b.lineOf("one", W.WAITING_SAID), "said where done").text.shown())
        assertNull(b.lineOf("two", W.WAITING_SAID), "under that vault only")

        b.api.acts.answer = WaitingResult.UNREACHABLE
        b.tap(assertNotNull(b.pressOf("two", W.WAITING_WITHDRAW)))
        val trouble = IphoneSentences.said(Said(b.m.placeOf(b.api.snapshot), WaitingResult.UNREACHABLE, Words.ofResult(), retryAfterSeconds = b.api.retryAfterSeconds()))
        assertEquals(assertNotNull(trouble).shown(), assertNotNull(b.lineOf("two", W.WAITING_SAID)).text.shown())

        b.api.acts.answer = WaitingResult.STALE
        b.tap(assertNotNull(b.pressOf("two", W.WAITING_WITHDRAW)))
        assertNull(b.lineOf("two", W.WAITING_SAID), "nothing for STALE")
        assertNotNull(b.lineOf("one", W.WAITING_SAID), "the other vault's line stays")

        b.set(row("two", two))
        b.set(row("one", null), row("two", two))
        assertNull(b.lineOf("one", W.WAITING_SAID), "gone with the vault")

        b.api.acts.answer = WaitingResult.NOT_OFFERED
        b.tap(assertNotNull(b.pressOf("two", W.WAITING_WITHDRAW)))
        assertNotNull(b.lineOf("two", W.WAITING_SAID))
        b.lock()
        b.unlock()
        if (!b.m.sharingOnShow()) b.open()
        assertNull(b.lineOf("two", W.WAITING_SAID), "gone at a lock")
        b.crashes.none()
    }

    /** Attack: Delete it now reaching a change that is no deletion, a deletion not asked about, a hidden page, a locked vault, or an account with no acts. */
    @Test
    fun deleteItNowIsNeverDrawnNorActsWhereItIsNotOffered() {
        val b = Bed()
        val member = change("m", WaitingKind.ADD, names = PersonName.Unverified("Sam"), role = RoleInVault.READER, asks = true)
        val notAsked = change("n", WaitingKind.DELETION, asks = false)
        val asks = change("d", WaitingKind.DELETION, asks = true)
        b.set(row("m", member), row("n", notAsked), row("d", asks))
        b.open()
        assertNull(b.pressOf("m", W.WAITING_DELETE_NOW))
        assertNull(b.pressOf("n", W.WAITING_DELETE_NOW))
        b.actions.deleteWaitingNow(b.actions.waitingChangeNumber(member)) {}
        b.actions.deleteWaitingNow(b.actions.waitingChangeNumber(notAsked)) {}
        b.actions.withdrawWaiting(b.actions.waitingChangeNumber(notAsked)) {}
        assertEquals(0, b.api.acts.deleted.size)
        assertEquals(0, b.api.acts.withdrawn.size)

        val drawn = assertNotNull(b.pressOf("d", W.WAITING_DELETE_NOW))
        b.actions.closeSharing()
        b.seen()
        b.tap(drawn)
        b.actions.deleteWaitingNow(b.actions.waitingChangeNumber(asks)) {}
        assertEquals(0, b.api.acts.deleted.size, "a hidden page asks nothing")

        b.open()
        val again = assertNotNull(b.pressOf("d", W.WAITING_DELETE_NOW))
        val number = b.actions.waitingChangeNumber(asks)
        b.lock()
        b.tap(again)
        b.actions.deleteWaitingNow(number) {}
        assertEquals(0, b.api.acts.deleted.size, "after a lock nothing is asked")
        b.crashes.none()

        val none = Bed(withActs = false)
        val plain = change("d", WaitingKind.DELETION, asks = true)
        none.set(row("d", plain))
        none.open()
        assertEquals(listOf(W.WAITING_LINE, W.WAITING_ASK), none.waitingParts("d"), "lines only")
        none.actions.deleteWaitingNow(none.actions.waitingChangeNumber(plain)) {}
        none.actions.withdrawWaiting(none.actions.waitingChangeNumber(plain)) {}
        assertEquals(0, none.api.acts.deleted.size)
        assertEquals(0, none.api.acts.withdrawn.size)
        none.crashes.none()
    }

    /** Attack: a row id that carries the member's name, their account id or the vault's name. */
    @Test
    fun noRowIdHoldsAMembersNameAnAccountIdOrAVaultsName() {
        val b = Bed()
        val c = change("v-9", WaitingKind.ROLE, names = PersonName.Contact("Zorblax"), role = RoleInVault.READER, roleBack = RoleInVault.WRITER, memberId = "acct-7781", vaultName = "Quixvault")
        val d = change("v-8", WaitingKind.DELETION, asks = true, vaultName = "Quixvault")
        b.set(row("v-9", c, name = "Quixvault"), row("v-8", d, name = "Quixvault"))
        b.open()
        b.api.acts.answer = WaitingResult.FAILED
        b.tap(assertNotNull(b.pressOf("v-9", W.WAITING_WITHDRAW)))
        val waiting = b.ids().filter { it.contains("waiting.") && it.startsWith("vault.sharing.vault.") }
        assertTrue(waiting.size >= 6, "$waiting")
        for (id in b.ids()) {
            assertFalse(id.contains("Zorblax") || id.contains("acct-7781") || id.contains("Quixvault"), id)
        }
        for (id in waiting) {
            assertTrue(id.startsWith(W.vaultRowId("v-9", "")) || id.startsWith(W.vaultRowId("v-8", "")), id)
        }
        b.crashes.none()
    }
}
