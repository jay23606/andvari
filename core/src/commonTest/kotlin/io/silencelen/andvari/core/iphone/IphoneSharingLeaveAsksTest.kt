package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The press Leave this vault on the Sharing page opens a question first: leaving removes this account from the shared
 * vault on the server at once, and the person cannot get back in alone, so one stray tap never leaves.
 */
class IphoneSharingLeaveAsksTest {
    /**
     * The fake, whose snapshot can say busy and can carry the case's own shared vaults, whose content can be handed as a
     * new instance over the same vault, which counts every reach for its shared vaults, and whose leave, copy of a
     * vault's items and removal from this device record each ask, the leave and the copy answering at once or when a
     * case lets them.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var rows: List<SharedVaultRow>? = null
        var vaultsReached = 0
        val asked = ArrayList<Pair<String, SharedVaultRow>>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var answer: VaultActionResult = VaultActionResult.DONE
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun leaveVault(vault: SharedVaultRow): VaultActionResult {
                asked += LEFT to vault
                return gate?.await() ?: answer
            }

            override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
                asked += SAVE to vault
                return gate?.await() ?: VaultActionResult.DONE
            }

            override fun removeFromThisDevice(vault: SharedVaultRow) {
                asked += REMOVE to vault
            }
        }

        override val vaults: SharedVaultsApi
            get() {
                vaultsReached++
                return Vaults(fake.vaults)
            }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withVaults(a, rows ?: a.vaults) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        /** The next leave or copy waits until the case answers it. */
        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gate = it }
    }

    private class Bed {
        /** The model's clock, which only the case moves. */
        var now = 0L
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = drawn()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)

        /** The question before leaving drawn for [vaultId]. */
        fun question(vaultId: String, list: IphoneRowList = drawn()): IphoneRow.Ask =
            assertIs<IphoneRow.Ask>(all(list).single { it.id == leaveAsk(vaultId) }, leaveAsk(vaultId))

        /** The question before a removal drawn for [vaultId]. */
        fun removeQuestion(vaultId: String, list: IphoneRowList = drawn()): IphoneRow.Ask =
            assertIs<IphoneRow.Ask>(all(list).single { it.id == removeAsk(vaultId) }, removeAsk(vaultId))

        /** The question before a copy drawn for [vaultId]. */
        fun copyQuestion(vaultId: String, list: IphoneRowList = drawn()): IphoneRow.Ask =
            assertIs<IphoneRow.Ask>(all(list).single { it.id == copyAsk(vaultId) }, copyAsk(vaultId))

        /** The page drawn from this bed's own snapshot. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun yes(vaultId: String) {
            question(vaultId).yes.tap.press(emptyMap())
            seen()
        }

        fun no(vaultId: String) {
            question(vaultId).no.tap.press(emptyMap())
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun open() {
            tap(SHARING)
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        /** [v] stand as the account's shared vaults, and the page on show is drawn from them. */
        fun stand(vararg v: SharedVaultRow) {
            api.rows = v.toList()
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        /** The leave's press is drawn for [vaultId] and no part of its question is. */
        fun pressBack(vaultId: String, what: String) {
            val ids = ids()
            assertTrue(leave(vaultId) in ids, "the press stands again: $what: $ids")
            assertTrue(ids.none { it == leaveAsk(vaultId) || it.startsWith(leaveAsk(vaultId) + ".") }, "no question: $what: $ids")
            assertEquals(null, screens.actions.leaveAsked, "no question open: $what")
        }

        /** The answer that was said on the screen on show, by what the model says for [r]. */
        fun saidAs(r: VaultActionResult) {
            val said = assertNotNull(m.saidOn(api.snapshot), "said on the screen on show: $r")
            assertEquals(r, said.result, "$r")
            val expected = assertNotNull(m.wordsFor(r), "$r has words")
            assertEquals(expected.own, said.words.own, "$r")
            assertEquals(expected.key, said.words.key, "$r")
            assertEquals(expected.line, said.words.line, "$r")
        }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val BACK = "vault.sharing.back"
        const val LEFT = "leave"
        const val SAVE = "copyItems"
        const val REMOVE = "removeFromDevice"
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        fun leave(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, LEFT)
        fun leaveAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "leaveAsk")
        fun copy(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, SAVE)
        fun remove(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, REMOVE)
        fun copyAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "copyAsk")
        fun removeAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "removeAsk")

        fun vault(
            vaultId: String,
            role: RoleInVault? = RoleInVault.WRITER,
            log: VaultLogState = VaultLogState.VERIFIED,
            name: String? = "Team",
            deleted: Boolean = false,
            writable: Boolean = true,
            save: Boolean = false,
            remove: Boolean = false,
        ) = SharedVaultRow(
            vaultId = vaultId,
            name = name,
            role = role,
            log = log,
            owner = null,
            sharedBy = null,
            senderToConfirm = null,
            historyHint = false,
            ownerOutOfSpace = false,
            purgeAtMs = 0L,
            heldUntilMs = 0L,
            removedByOwner = false,
            offer = null,
            changeWaiting = false,
            writable = writable,
            canSaveElsewhere = save,
            canRemoveFromDevice = remove,
            deleted = deleted,
        )

        /** A vault this account may leave, copy (Android asks first: its history is frozen) and remove from this device. */
        fun warned(vaultId: String) = vault(vaultId, log = VaultLogState.FROZEN, save = true, remove = true)

        /** [a] as it is, with [v] as its shared vaults. */
        fun withVaults(a: AccountSnapshot, v: List<SharedVaultRow>) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = a.prompts,
            vaults = v,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = a.opened,
            members = a.members,
            shareWarning = a.shareWarning,
            moving = a.moving,
            devices = a.devices,
            deviceLink = a.deviceLink,
            recovery = a.recovery,
            kit = a.kit,
            deletion = a.deletion,
            quickUnlock = a.quickUnlock,
            policy = a.policy,
            twoStep = a.twoStep,
            kitAfterMove = a.kitAfterMove,
            contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer,
            sessionNotConfirmed = a.sessionNotConfirmed,
            endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed,
            liveUpdates = a.liveUpdates,
            unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside,
            signInNotice = a.signInNotice,
            kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes,
            waitingNotices = a.waitingNotices,
            restoredStop = a.restoredStop,
        )
    }

    /** Attack: a tap that leaves at once, a question for another vault, other rows of the vault changed, other words. */
    @Test
    fun aTapOnLeaveAsksNothingAndDrawsTheQuestionInItsPlace() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A), vault(VAULT_B))
        val press = b.press(leave(VAULT_A))
        assertEquals(IphonePressStyle.QUIET, press.style)
        assertTrue(press.enabled && !press.busy, "free")
        val before = b.ids()
        b.api.vaultsReached = 0
        b.tap(leave(VAULT_A))
        assertEquals(emptyList(), b.api.asked, "no leave is sent")
        assertEquals(0, b.api.vaultsReached, "not even reached")
        assertEquals(VAULT_A, b.screens.actions.leaveAsked)

        val after = b.ids()
        val own = after.filter { !it.startsWith(leaveAsk(VAULT_A) + ".") }
        assertEquals(before.map { if (it == leave(VAULT_A)) leaveAsk(VAULT_A) else it }, own, "only the press is in another place")
        assertTrue(leave(VAULT_B) in after && leaveAsk(VAULT_B) !in after, "the other vault keeps its press")

        val q = b.question(VAULT_A)
        assertFalse(q.over, "drawn in place")
        val asked = assertIs<IphoneText.Ph>(q.question)
        assertEquals(IphonePlaceholder.VAULT_LEAVE_QUESTION, asked.placeholder)
        assertEquals(listOf("Team"), asked.args, "the vault's name")
        assertTrue("Team" in asked.shown(), asked.shown())
        val under = assertIs<IphoneRow.Line>(q.body.single(), "one line under the question")
        assertEquals(leaveAsk(VAULT_A) + ".under", under.id)
        assertEquals(IphoneLineLook.QUIET, under.look)
        assertEquals(IphonePlaceholder.VAULT_LEAVE_UNDER, assertIs<IphoneText.Ph>(under.text).placeholder)
        assertEquals(leaveAsk(VAULT_A) + ".yes", q.yes.id)
        assertEquals(IphonePlaceholder.VAULT_LEAVE_YES, assertIs<IphoneText.Ph>(q.yes.label).placeholder)
        assertEquals(IphonePressStyle.DANGER, q.yes.style)
        assertEquals(leaveAsk(VAULT_A) + ".cancel", q.no.id)
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), q.no.label.shown())
        assertEquals(IphonePressStyle.QUIET, q.no.style)
        assertTrue(q.yes.enabled && q.no.enabled, "both enabled")
        assertEquals(emptyList(), q.yes.sends)
        assertEquals(emptyList(), q.no.sends)

        // A vault with no name: the question without one.
        for (nameless in listOf(null, "", "  ")) {
            val c = Bed()
            c.open()
            c.stand(vault(VAULT_A, name = nameless), vault(VAULT_B))
            c.tap(leave(VAULT_A))
            val unnamed = assertIs<IphoneText.Ph>(c.question(VAULT_A).question, "nameless: '$nameless'")
            assertEquals(IphonePlaceholder.VAULT_LEAVE_QUESTION_UNNAMED, unnamed.placeholder, "nameless: '$nameless'")
            assertEquals(emptyList(), unnamed.args, "nameless: '$nameless'")
            assertEquals(emptyList(), c.api.asked, "nameless: '$nameless'")
            c.crashes.none()
        }
        b.crashes.none()
    }

    /** Attack: the second touch of a double tap taken as a yes, a leave sent twice or with an old row, a clock set back. */
    @Test
    fun theYesLeavesTheStandingRowOnceAndOnlyAfterTheHold() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A), vault(VAULT_B))
        b.now = 50_000
        b.tap(leave(VAULT_A))
        b.yes(VAULT_A)
        b.now = 50_000 + HOLD - 1
        b.yes(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "inside the hold")
        assertTrue(leaveAsk(VAULT_A) in b.ids(), "the question stays")

        b.now = 50_000 + HOLD
        val again = vault(VAULT_A)
        b.stand(again, vault(VAULT_B))
        b.api.vaultsReached = 0
        val yes = b.question(VAULT_A).yes.tap
        yes.press(emptyMap())
        yes.press(emptyMap())
        b.seen()
        assertEquals(listOf(LEFT), b.api.asked.map { it.first }, "once")
        assertSame(again, b.api.asked[0].second, "the row that stands")
        assertEquals(1, b.api.vaultsReached)
        b.pressBack(VAULT_A, "after the yes")
        assertEquals(null, b.screens.actions.leaveAsked, "closed after the yes")
        yes.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.asked.size, "a second tap on the kept yes")

        // A clock that went back while the question stood: the hold counts from the lower reading, and still ends.
        b.now = 80_000
        b.tap(leave(VAULT_A))
        val kept = b.question(VAULT_A).yes.tap
        b.now = 20_000
        kept.press(emptyMap())
        b.now = 20_000 + HOLD - 1
        kept.press(emptyMap())
        assertEquals(1, b.api.asked.size, "a clock set back")
        assertTrue(leaveAsk(VAULT_A) in b.ids(), "still open")
        b.now = 20_000 + HOLD
        kept.press(emptyMap())
        b.seen()
        assertEquals(2, b.api.asked.size, "the yes does not stand dead")
        assertSame(again, b.api.asked[1].second)
        assertEquals(null, b.screens.actions.leaveAsked, "closed after the second yes")

        // What the leave answers is said where it is said today.
        val c = Bed()
        c.open()
        c.stand(vault(VAULT_A))
        c.api.answer = VaultActionResult.NOT_ALLOWED
        c.tap(leave(VAULT_A))
        c.now += HOLD
        c.yes(VAULT_A)
        assertEquals(listOf(LEFT), c.api.asked.map { it.first })
        c.saidAs(VaultActionResult.NOT_ALLOWED)
        for (bed in listOf(b, c)) bed.crashes.none()
    }

    /** Attack: a cancel that leaves or asks the engine, a press that does not stand again, a kept yes that leaves. */
    @Test
    fun theCancelSendsNothingAndThePressStandsAgain() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A), vault(VAULT_B))
        b.tap(leave(VAULT_A))
        val kept = b.question(VAULT_A).yes.tap
        b.now += HOLD * 3
        b.api.vaultsReached = 0
        b.no(VAULT_A)
        assertEquals(0, b.api.vaultsReached, "the cancel reaches nothing")
        b.pressBack(VAULT_A, "cancel")
        kept.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "cancel, then the kept yes")
        b.pressBack(VAULT_A, "the kept yes after the cancel")

        // Opened again, the hold counts anew.
        b.tap(leave(VAULT_A))
        b.yes(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "the hold anew")
        b.now += HOLD
        b.yes(VAULT_A)
        assertEquals(listOf(LEFT to VAULT_A), b.api.asked.map { it.first to it.second.vaultId })
        b.crashes.none()
    }

    /** Attack: a question that outlives its row or the row's offer to leave, a kept yes that leaves after it. */
    @Test
    fun aQuestionWhoseRowWentOrNoLongerOffersLeavingIsClosed() {
        val b = Bed()
        b.open()
        val changes = listOf(
            "the row went" to arrayOf(vault(VAULT_B)),
            "now the owner" to arrayOf(vault(VAULT_A, RoleInVault.OWNER), vault(VAULT_B)),
            "no role" to arrayOf(vault(VAULT_A, null), vault(VAULT_B)),
            "removed" to arrayOf(vault(VAULT_A, log = VaultLogState.REMOVED), vault(VAULT_B)),
            "purged" to arrayOf(vault(VAULT_A, log = VaultLogState.PURGED), vault(VAULT_B)),
        )
        for ((what, rows) in changes) {
            b.stand(vault(VAULT_A), vault(VAULT_B))
            b.tap(leave(VAULT_A))
            assertTrue(leaveAsk(VAULT_A) in b.ids(), "the bed: open before $what")
            val kept = b.question(VAULT_A).yes.tap
            b.now += HOLD * 2
            b.stand(*rows)
            assertTrue(b.ids().none { it.startsWith(leaveAsk(VAULT_A)) }, "gone: $what")
            kept.press(emptyMap())
            b.seen()
            b.stand(vault(VAULT_A), vault(VAULT_B))
            b.pressBack(VAULT_A, what)
            kept.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "a kept yes: $what")
        }
        b.crashes.none()
    }

    /** A page that comes to stand over the Sharing page: how it comes, the proof that it stands, and its own way back. */
    private class Cover(val what: String, val over: (Bed) -> Unit, val stands: (Bed) -> Boolean, val away: (Bed) -> Unit)

    /** Every page that can come over the Sharing page while it is on show. */
    private val covers = listOf(
        Cover(
            "an item's page",
            { it.screens.actions.openItem(it.fakeContent().state.items.single().itemId) },
            { it.m.itemOnShowDetail() != null },
            { it.screens.actions.closeItem() },
        ),
        Cover(
            "a new item's editor",
            { b ->
                b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
            },
            { it.m.addingItem != null },
            { b ->
                val n = assertNotNull(b.m.addingItem, "the bed: the editor").number
                b.screens.actions.askLeaveAddingItem(n)
                b.screens.actions.leaveAddingItem(n)
            },
        ),
        Cover("the Trash", { it.screens.actions.openTrash {} }, { it.m.contentState.value?.trash != null }, { it.screens.actions.closeTrash() }),
        Cover("Settings", { it.screens.actions.openSettings() }, { it.m.settingsOnShow() }, { it.screens.actions.closeSettings() }),
        Cover("the import's page", { it.screens.actions.openImportSource() }, { it.m.importSourceOnShow() }, { it.screens.actions.closeImportSource() }),
        Cover("Password health", { it.screens.actions.openHealth() }, { it.m.healthOnShow() }, { it.screens.actions.closeHealth() }),
    )

    /** Attack: a question left standing under another page or after the page, a lock or a new account; a kept yes after it. */
    @Test
    fun anotherPageTheWayBackALockOrANewContentCloseTheQuestion() {
        assertEquals(6, covers.size)
        val red = ArrayList<String>()
        for (cover in covers) {
            val b = Bed()
            b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            b.seen()
            b.open()
            b.stand(vault(VAULT_A), vault(VAULT_B))
            b.tap(leave(VAULT_A))
            val kept = b.question(VAULT_A).yes.tap
            cover.over(b)
            assertTrue(cover.stands(b), "the bed: ${cover.what} stands")
            b.now += HOLD * 2
            cover.away(b)
            assertFalse(cover.stands(b), "the bed: ${cover.what} went")
            assertTrue(b.m.sharingOnShow(), "the bed: the page under ${cover.what}")
            kept.press(emptyMap())
            b.seen()
            if (b.api.asked.isNotEmpty()) red += "${cover.what}: a kept yes left"
            val ids = b.ids()
            if (leave(VAULT_A) !in ids || leaveAsk(VAULT_A) in ids) red += "${cover.what}: drawn $ids"
            b.crashes.none()
        }
        assertEquals(emptyList(), red)

        val b = Bed()
        b.open()
        val r = vault(VAULT_A)
        b.stand(r, vault(VAULT_B))
        val closings = listOf<Pair<String, (Bed) -> Unit>>(
            "the way back" to { it.back(); it.open() },
            "a lock" to { it.lock(); it.unlock(); it.open() },
            "a new content" to { it.api.other = !it.api.other; it.seen(); it.open() },
        )
        for ((what, close) in closings) {
            b.tap(leave(VAULT_A))
            assertTrue(leaveAsk(VAULT_A) in b.ids(), "the bed: open before $what")
            val kept = b.question(VAULT_A).yes.tap
            b.now += HOLD * 2
            close(b)
            b.stand(r, vault(VAULT_B))
            b.pressBack(VAULT_A, what)
            kept.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "a kept yes after $what")
        }

        // Opened again after them, the question holds for its own time.
        b.tap(leave(VAULT_A))
        b.now += HOLD - 1
        b.yes(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "inside the new hold")
        b.now += 1
        b.yes(VAULT_A)
        assertEquals(listOf(LEFT to VAULT_A), b.api.asked.map { it.first to it.second.vaultId })
        b.crashes.none()
    }

    /** Attack: two questions open at once, a yes of a closed question acting, a yes acting while the page is busy. */
    @Test
    fun oneQuestionOfThePageAtATimeAndNoYesWhileBusy() {
        val b = Bed()
        b.open()
        b.stand(warned(VAULT_A), warned(VAULT_B))

        // The leave question, then a removal's: of another vault, then of the same.
        for (other in listOf(VAULT_B, VAULT_A)) {
            b.tap(leave(VAULT_A))
            val keptLeave = b.question(VAULT_A).yes.tap
            b.tap(remove(other))
            val ids = b.ids()
            assertTrue(removeAsk(other) in ids && leave(VAULT_A) in ids && leaveAsk(VAULT_A) !in ids, "the removal's question closed the leave's: $other: $ids")
            b.now += HOLD * 2
            keptLeave.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "the closed leave question: $other")

            // The other way round.
            val keptRemove = b.removeQuestion(other).yes.tap
            b.tap(leave(VAULT_A))
            val back = b.ids()
            assertTrue(leaveAsk(VAULT_A) in back && remove(other) in back && removeAsk(other) !in back, "the leave's question closed the removal's: $other: $back")
            b.now += HOLD * 2
            keptRemove.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "the closed removal question: $other")
            b.no(VAULT_A)
        }

        // The leave question, then a copy's: of another vault, then of the same; and back.
        for (other in listOf(VAULT_B, VAULT_A)) {
            b.tap(leave(VAULT_A))
            val keptLeave = b.question(VAULT_A).yes.tap
            b.tap(copy(other))
            val ids = b.ids()
            assertTrue(copyAsk(other) in ids && leave(VAULT_A) in ids && leaveAsk(VAULT_A) !in ids, "the copy's question closed the leave's: $other: $ids")
            b.now += HOLD * 2
            keptLeave.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "the closed leave question: $other")

            val keptCopy = b.copyQuestion(other).yes.tap
            b.tap(leave(VAULT_A))
            val back = b.ids()
            assertTrue(leaveAsk(VAULT_A) in back && copy(other) in back && copyAsk(other) !in back, "the leave's question closed the copy's: $other: $back")
            keptCopy.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "the closed copy question: $other")
            b.no(VAULT_A)
        }

        // Across vaults: one leave question at a time.
        b.tap(leave(VAULT_B))
        val keptB = b.question(VAULT_B).yes.tap
        b.tap(leave(VAULT_A))
        val ids = b.ids()
        assertTrue(leaveAsk(VAULT_A) in ids && leaveAsk(VAULT_B) !in ids && leave(VAULT_B) in ids, "one at a time: $ids")
        b.now += HOLD * 2
        keptB.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "the closed question of the other vault")
        b.crashes.none()

        // A busy snapshot: the yes drawn not enabled, the cancel enabled, and a tap on the yes sends nothing.
        val f = Bed()
        f.open()
        f.stand(vault(VAULT_A), vault(VAULT_B))
        f.tap(leave(VAULT_A))
        f.now += HOLD * 2
        f.api.busy = true
        f.seen()
        val busy = f.drawn()
        val q = f.question(VAULT_A, busy)
        assertFalse(q.yes.enabled, "the yes disabled while busy")
        assertTrue(q.no.enabled, "the cancel enabled while busy")
        assertFalse(f.press(leave(VAULT_B), busy).enabled, "the press disabled while busy")
        q.yes.tap.press(emptyMap())
        f.seen()
        f.tap(leave(VAULT_B))
        assertEquals(emptyList(), f.api.asked, "busy")
        assertTrue(leaveAsk(VAULT_A) in f.ids() && leaveAsk(VAULT_B) !in f.ids(), "nothing else opened while busy")
        f.api.busy = false
        f.seen()
        f.yes(VAULT_A)
        assertEquals(listOf(LEFT to VAULT_A), f.api.asked.map { it.first to it.second.vaultId }, "after the busy spell")

        // An ask of the page awaited: the same.
        val g = Bed()
        g.open()
        g.stand(vault(VAULT_A), vault(VAULT_B, save = true))
        g.tap(leave(VAULT_A))
        g.now += HOLD * 2
        val gate = g.api.hold()
        g.tap(copy(VAULT_B))
        assertEquals(listOf(SAVE), g.api.asked.map { it.first }, "the bed: a copy awaited")
        val awaited = g.drawn()
        assertFalse(g.question(VAULT_A, awaited).yes.enabled, "the yes disabled while awaited")
        g.yes(VAULT_A)
        assertEquals(1, g.api.asked.size, "nothing sent while awaited")
        gate.complete(VaultActionResult.DONE)
        g.seen()
        g.yes(VAULT_A)
        assertEquals(listOf(SAVE, LEFT), g.api.asked.map { it.first }, "after the answer")
        for (bed in listOf(f, g)) bed.crashes.none()
    }

    /** Attack: a deleted, frozen or failed vault whose leave is refused on the phone although the engine allows it. */
    @Test
    fun aDeletedFrozenOrFailedVaultStillAsksAndLeaves() {
        val rows = listOf(
            "deleted" to vault(VAULT_A, RoleInVault.READER, deleted = true, writable = false),
            "frozen" to vault(VAULT_A, log = VaultLogState.FROZEN, writable = false),
            "failed" to vault(VAULT_A, log = VaultLogState.FAILED),
        )
        for ((what, row) in rows) {
            val b = Bed()
            b.open()
            b.stand(row)
            b.tap(leave(VAULT_A))
            assertEquals(emptyList(), b.api.asked, "asks first: $what")
            assertTrue(leaveAsk(VAULT_A) in b.ids(), "the question: $what")
            b.now += HOLD
            b.yes(VAULT_A)
            assertEquals(listOf(LEFT), b.api.asked.map { it.first }, what)
            assertSame(row, b.api.asked.single().second, what)
            b.crashes.none()
        }
    }

    /** Attack: a call with no fault row, a foreign or doubled id with the question open. */
    @Test
    fun theNewCallsHaveTheirRowsAndEveryIdStandsOnceWithTheQuestionOpen() {
        val calls = listOf("actions.leaveVault", "actions.confirmLeaveVault", "actions.cancelLeaveVault", "actions.leaveAsked")
        for (call in calls) assertEquals(1, faultRows.count { it.name == call }, call)
        val b = Bed()
        b.open()
        b.stand(warned(VAULT_A), vault("v.a"), vault("v/a"))
        for (id in listOf(VAULT_A, "v/a", "v.a")) {
            b.tap(leave(id))
            val ids = b.ids()
            assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
            assertTrue(ids.all { it.startsWith("vault.") }, "$ids")
            assertTrue(leaveAsk(id) in ids, "$id: $ids")
            assertEquals(1, ids.count { it.endsWith(".leaveAsk") }, "one question: $ids")
        }
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }
}
