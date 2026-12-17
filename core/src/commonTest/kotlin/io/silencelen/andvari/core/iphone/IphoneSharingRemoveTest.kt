package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OwnershipOfferRow
import io.silencelen.andvari.core.app.PersonName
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
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IphoneSharingRemoveTest {
    /**
     * The fake, whose snapshot can say busy and can carry the case's own shared vaults, whose content can be handed as a
     * new instance over the same vault, which counts every reach for its shared vaults, and whose copy of a vault's items
     * and removal from this device record each ask, the copy answering at once or when a case lets it, the removal
     * throwing where a case says so.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var rows: List<SharedVaultRow>? = null
        var vaultsReached = 0
        val asked = ArrayList<Pair<String, SharedVaultRow>>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var removeFault = false
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
                asked += SAVE to vault
                return gate?.await() ?: VaultActionResult.DONE
            }

            override fun removeFromThisDevice(vault: SharedVaultRow) {
                asked += REMOVE to vault
                if (removeFault) throw IllegalStateException("k9-fault")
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

        /** The next copy waits until the case answers it. */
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

        /** The question before a removal drawn for [vaultId]. */
        fun question(vaultId: String, list: IphoneRowList = drawn()): IphoneRow.Ask =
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

        /** The confirming action called directly, as no press of the page calls it, for any count lost. */
        fun confirm(vaultId: String) {
            screens.actions.confirmRemoveFromThisDevice(vaultId, Int.MAX_VALUE)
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

        /** The removal's press is drawn for [vaultId] and its question is not, nor is any question open for it. */
        fun pressBack(vaultId: String, what: String) {
            val ids = ids()
            assertTrue(remove(vaultId) in ids && removeAsk(vaultId) !in ids, "the press stands again: $what: $ids")
            assertNull(screens.actions.removeAsked, "no question open: $what")
        }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val BACK = "vault.sharing.back"
        const val SAVE = "copyItems"
        const val REMOVE = "removeFromDevice"
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val DAY = 1_900_000_000_000L
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        fun copy(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, SAVE)
        fun remove(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, REMOVE)
        fun copyAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "copyAsk")
        fun removeAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "removeAsk")

        fun vault(
            vaultId: String,
            role: RoleInVault? = RoleInVault.WRITER,
            log: VaultLogState = VaultLogState.VERIFIED,
            save: Boolean = true,
            remove: Boolean = true,
            offer: OwnershipOfferRow? = null,
            lost: Int = 0,
        ) = SharedVaultRow(
            vaultId = vaultId,
            name = "Team",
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
            offer = offer,
            changeWaiting = false,
            writable = true,
            canSaveElsewhere = save,
            canRemoveFromDevice = remove,
            deleted = false,
            lostWithCopy = lost,
        )

        /** A vault whose copy Android asks about first: its history frozen. */
        fun warned(vaultId: String) = vault(vaultId, log = VaultLogState.FROZEN)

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

    /** Attack: a tap that drops the copy at once, a question for another vault, other rows of the vault changed. */
    @Test
    fun aTapOnTheRemovePressAsksNothingAndDrawsTheQuestionInItsPlace() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A), vault(VAULT_B))
        val press = b.press(remove(VAULT_A))
        assertEquals(IphonePressStyle.QUIET, press.style)
        assertTrue(press.enabled && !press.busy, "free")
        val before = b.ids()
        b.api.vaultsReached = 0
        b.tap(remove(VAULT_A))
        assertEquals(emptyList(), b.api.asked, "the engine is asked nothing")
        assertEquals(0, b.api.vaultsReached, "not even reached")
        assertEquals(VAULT_A, b.screens.actions.removeAsked)

        val after = b.ids()
        val own = after.filter { !it.startsWith(removeAsk(VAULT_A) + ".") }
        assertEquals(before.map { if (it == remove(VAULT_A)) removeAsk(VAULT_A) else it }, own, "only the press is in another place")
        assertTrue(remove(VAULT_B) in after && removeAsk(VAULT_B) !in after, "the other vault keeps its press")
        assertNull(b.screens.actions.saveElsewhereAsked)

        val q = b.question(VAULT_A)
        assertEquals(IphonePlaceholder.HELD_REMOVE_CONFIRM, assertIs<IphoneText.Ph>(q.question).placeholder)
        assertEquals(emptyList(), q.body, "no line between")
        assertEquals(IphoneText.of(CopyKey.REMOVE_FROM_THIS_DEVICE).shown(), q.yes.label.shown())
        assertEquals(IphonePressStyle.DANGER, q.yes.style)
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), q.no.label.shown())
        assertTrue(q.yes.enabled && q.no.enabled, "both enabled")
        assertEquals(emptyList(), q.yes.sends)
        b.crashes.none()
    }

    /** Attack: the second touch of a double tap taken as a yes, a yes asked twice or with an old row, a clock set back. */
    @Test
    fun theYesDropsTheStandingRowOnceAndOnlyAfterTheHold() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, save = false), vault(VAULT_B, save = false))
        b.now = 50_000
        b.tap(remove(VAULT_A))
        b.yes(VAULT_A)
        b.now = 50_000 + HOLD - 1
        b.yes(VAULT_A)
        b.confirm(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "inside the hold")
        assertEquals(VAULT_A, b.screens.actions.removeAsked, "the question still stands")
        assertTrue(removeAsk(VAULT_A) in b.ids())

        b.now = 50_000 + HOLD
        val again = vault(VAULT_A, save = false)
        b.stand(again, vault(VAULT_B, save = false))
        b.api.vaultsReached = 0
        val yes = b.question(VAULT_A).yes.tap
        yes.press(emptyMap())
        yes.press(emptyMap())
        b.seen()
        assertEquals(listOf(REMOVE), b.api.asked.map { it.first }, "once")
        assertSame(again, b.api.asked[0].second, "the row that stands")
        assertEquals(1, b.api.vaultsReached)
        b.pressBack(VAULT_A, "after the yes")

        // A clock that went back while the question stood: the hold counts from the lower reading, and still ends.
        b.now = 80_000
        b.tap(remove(VAULT_A))
        val kept = b.question(VAULT_A).yes.tap
        b.now = 20_000
        kept.press(emptyMap())
        b.now = 20_000 + HOLD - 1
        kept.press(emptyMap())
        assertEquals(1, b.api.asked.size, "a clock set back")
        assertEquals(VAULT_A, b.screens.actions.removeAsked)
        b.now = 20_000 + HOLD
        kept.press(emptyMap())
        assertEquals(2, b.api.asked.size, "the yes does not stand dead")
        assertSame(again, b.api.asked[1].second)
        assertNull(b.screens.actions.removeAsked, "closed after the second yes")
        b.seen()
        b.crashes.none()
    }

    /** Attack: a cancel that drops, a question that outlives its page, a kept yes or a direct call that drops, an old hold. */
    @Test
    fun cancelAndEveryWayAwayCloseTheQuestionAndNothingDropsWithoutOne() {
        val b = Bed()
        b.open()
        val r = vault(VAULT_A)
        b.stand(r, vault(VAULT_B))
        b.tap(remove(VAULT_A))
        b.now += HOLD * 3
        b.no(VAULT_A)
        b.pressBack(VAULT_A, "cancel")
        b.confirm(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "cancel, and a direct call with no question open")

        val closings = listOf<Pair<String, (Bed) -> Unit>>(
            "the way back" to { it.back(); it.open() },
            "a lock" to { it.lock(); it.unlock(); it.open() },
            "a new content" to { it.api.other = !it.api.other; it.seen(); it.open() },
        )
        for ((what, close) in closings) {
            b.tap(remove(VAULT_A))
            assertEquals(VAULT_A, b.screens.actions.removeAsked, "the bed: open before $what")
            val kept = b.question(VAULT_A).yes.tap
            b.now += HOLD * 2
            close(b)
            b.stand(r, vault(VAULT_B))
            b.pressBack(VAULT_A, what)
            kept.press(emptyMap())
            b.seen()
            b.confirm(VAULT_A)
            assertEquals(emptyList(), b.api.asked, "a kept yes after $what")
        }

        // A page over it.
        val e = Bed()
        e.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        e.seen()
        val item = e.fakeContent().state.items.single().itemId
        e.open()
        e.stand(r, vault(VAULT_B))
        e.tap(remove(VAULT_A))
        val kept = e.question(VAULT_A).yes.tap
        e.now += HOLD * 2
        e.screens.actions.openItem(item)
        e.seen()
        assertTrue(e.m.sharingOnShow(), "the bed: held under the item's page")
        e.screens.actions.closeItem()
        e.seen()
        e.pressBack(VAULT_A, "another page over it")
        kept.press(emptyMap())
        e.seen()
        e.confirm(VAULT_A)
        assertEquals(emptyList(), e.api.asked, "a kept yes after another page")

        // Opened again, the hold counts anew.
        b.now = 100_000
        b.tap(remove(VAULT_A))
        b.now = 100_000 + HOLD * 2
        b.no(VAULT_A)
        b.tap(remove(VAULT_A))
        b.yes(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "the hold anew")
        b.now += HOLD
        b.yes(VAULT_A)
        assertEquals(listOf(REMOVE), b.api.asked.map { it.first })
        for (bed in listOf(b, e)) bed.crashes.none()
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

    /** A bed with one item in the vault, the Sharing page on show and the question before a removal of A's copy open. */
    private fun questionOpen(cover: Cover): Bed {
        val b = Bed()
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        b.open()
        b.stand(vault(VAULT_A), vault(VAULT_B))
        b.tap(remove(VAULT_A))
        assertEquals(VAULT_A, b.screens.actions.removeAsked, "the bed: open before ${cover.what}")
        return b
    }

    /** [cover] comes over the page, two holds of the clock pass under it, and it goes by its own way back: no snapshot and no build between. */
    private fun coverAndUncover(b: Bed, cover: Cover) {
        cover.over(b)
        assertTrue(cover.stands(b), "the bed: ${cover.what} stands")
        b.now += HOLD * 2
        cover.away(b)
        assertFalse(cover.stands(b), "the bed: ${cover.what} went")
        assertTrue(b.m.sharingOnShow(), "the bed: the page under ${cover.what}")
    }

    /** Attack: a question left standing under another page, its hold spent unseen, and a yes at once on the way back. */
    @Test
    fun aQuestionClosesWhenAnotherPageComesOverThePage() {
        assertEquals(6, covers.size)
        val red = ArrayList<String>()
        for (n in 0 until 6) {
            val cover = covers[n]
            val b = questionOpen(cover)
            coverAndUncover(b, cover)
            b.screens.actions.confirmRemoveFromThisDevice(VAULT_A, Int.MAX_VALUE)
            if (b.api.asked.isNotEmpty()) red += "${cover.what}: a yes at once dropped"
            val ids = b.ids()
            if (remove(VAULT_A) !in ids || removeAsk(VAULT_A) in ids) red += "${cover.what}: drawn $ids"
            b.crashes.none()
        }
        assertEquals(emptyList(), red)
    }

    /** Attack: an old hold that counts across a cover; the question opened again after the return holds for its own time. */
    @Test
    fun afterACoverThePressOpensTheQuestionAnewWithAHoldOfItsOwn() {
        assertEquals(6, covers.size)
        for (n in 0 until 6) {
            val cover = covers[n]
            val b = questionOpen(cover)
            coverAndUncover(b, cover)
            b.pressBack(VAULT_A, cover.what)
            b.tap(remove(VAULT_A))
            b.now += HOLD - 1
            b.yes(VAULT_A)
            assertEquals(emptyList(), b.api.asked, "inside the new hold after ${cover.what}")
            assertEquals(VAULT_A, b.screens.actions.removeAsked, "still open after ${cover.what}")
            b.now += 1
            val yes = b.question(VAULT_A).yes.tap
            yes.press(emptyMap())
            yes.press(emptyMap())
            b.seen()
            assertEquals(listOf(REMOVE to VAULT_A), b.api.asked.map { it.first to it.second.vaultId }, "once after ${cover.what}")
            b.crashes.none()
        }
    }

    /** Attack: a yes kept from the question before the cover, pressed after the return. */
    @Test
    fun aYesKeptFromBeforeACoverDropsNothingAfterTheReturn() {
        assertEquals(6, covers.size)
        for (n in 0 until 6) {
            val cover = covers[n]
            val b = questionOpen(cover)
            val kept = b.question(VAULT_A).yes.tap
            coverAndUncover(b, cover)
            kept.press(emptyMap())
            kept.press(emptyMap())
            assertEquals(emptyList(), b.api.asked, "a kept yes after ${cover.what}")
            b.seen()
            b.pressBack(VAULT_A, cover.what)
            b.crashes.none()
        }
    }

    /** Attack: a question that outlives its row or its offer, a yes that drops another vault's copy. */
    @Test
    fun aQuestionWhoseRowWentOrNoLongerOffersItIsClosedAndNeverDropsAnotherVault() {
        val b = Bed()
        b.open()
        val gone = listOf(arrayOf(vault(VAULT_B)), arrayOf(vault(VAULT_A, remove = false), vault(VAULT_B)))
        for (now in gone) {
            b.stand(vault(VAULT_A), vault(VAULT_B))
            b.tap(remove(VAULT_A))
            val kept = b.question(VAULT_A).yes.tap
            b.now += HOLD * 2
            b.stand(*now)
            assertNull(b.screens.actions.removeAsked, "closed: ${now.size}")
            kept.press(emptyMap())
            b.seen()
            b.confirm(VAULT_A)
            b.stand(vault(VAULT_A), vault(VAULT_B))
            b.pressBack(VAULT_A, "back: ${now.size}")
            kept.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "a kept yes: ${now.size}")
        }

        b.tap(remove(VAULT_A))
        b.now += HOLD * 2
        b.confirm(VAULT_B)
        assertEquals(emptyList(), b.api.asked, "another vault's id")
        assertEquals(VAULT_A, b.screens.actions.removeAsked, "still open for its own vault")
        b.yes(VAULT_A)
        assertEquals(listOf(VAULT_A), b.api.asked.map { it.second.vaultId })
        b.crashes.none()
    }

    /** Attack: two questions open at once, a yes of a closed question acting. */
    @Test
    fun oneQuestionOfThePageAtATime() {
        val b = Bed()
        b.open()
        b.stand(warned(VAULT_A), warned(VAULT_B))
        b.tap(copy(VAULT_A))
        assertEquals(VAULT_A, b.screens.actions.saveElsewhereAsked, "the bed: the copy's question")
        val keptCopyYes = b.copyQuestion(VAULT_A).yes.tap
        b.tap(remove(VAULT_A))
        assertNull(b.screens.actions.saveElsewhereAsked, "the copy's question closed")
        assertEquals(VAULT_A, b.screens.actions.removeAsked)
        val ids = b.ids()
        assertTrue(copy(VAULT_A) in ids && copyAsk(VAULT_A) !in ids && removeAsk(VAULT_A) in ids, "$ids")
        b.now += HOLD * 2
        keptCopyYes.press(emptyMap())
        b.seen()
        b.screens.actions.confirmSaveItemsElsewhere(VAULT_A) {}
        b.seen()
        assertEquals(emptyList(), b.api.asked, "the closed copy's question")
        assertEquals(VAULT_A, b.screens.actions.removeAsked)

        // The other way round.
        val keptRemoveYes = b.question(VAULT_A).yes.tap
        b.tap(copy(VAULT_A))
        assertEquals(VAULT_A, b.screens.actions.saveElsewhereAsked)
        b.pressBack(VAULT_A, "the copy's question opened")
        assertTrue(copyAsk(VAULT_A) in b.ids())
        keptRemoveYes.press(emptyMap())
        b.seen()
        b.confirm(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "the closed removal's question")

        // Across vaults too.
        b.tap(remove(VAULT_B))
        assertNull(b.screens.actions.saveElsewhereAsked)
        assertEquals(VAULT_B, b.screens.actions.removeAsked)
        b.tap(remove(VAULT_A))
        assertEquals(VAULT_A, b.screens.actions.removeAsked, "one at a time")
        assertFalse(removeAsk(VAULT_B) in b.ids())
        b.now += HOLD * 2
        b.confirm(VAULT_B)
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }

    /** Attack: a question opened or a copy dropped while an ask is awaited or the snapshot is busy, a fault thrown out. */
    @Test
    fun whileAnAskIsAwaitedNothingOpensOrDropsAndAFaultAtTheYesIsContained() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A), vault(VAULT_B))
        b.tap(remove(VAULT_B))
        val gate = b.api.hold()
        b.tap(copy(VAULT_A))
        assertEquals(listOf(SAVE), b.api.asked.map { it.first }, "the bed: awaited")
        b.now += HOLD * 2
        b.tap(remove(VAULT_A))
        b.screens.actions.removeFromThisDevice(VAULT_A)
        assertEquals(VAULT_B, b.screens.actions.removeAsked, "nothing opened while awaited")
        b.yes(VAULT_B)
        b.confirm(VAULT_B)
        assertEquals(1, b.api.asked.size, "nothing dropped while awaited")
        val drawn = b.drawn()
        assertFalse(b.press(remove(VAULT_A), drawn).enabled, "the press disabled while awaited")
        assertFalse(b.question(VAULT_B, drawn).yes.enabled, "the yes disabled while awaited")

        gate.complete(VaultActionResult.DONE)
        b.seen()
        val free = b.drawn()
        assertTrue(b.press(remove(VAULT_A), free).enabled && b.question(VAULT_B, free).yes.enabled, "after the answer")
        b.yes(VAULT_B)
        assertEquals(listOf(SAVE, REMOVE), b.api.asked.map { it.first })
        assertEquals(VAULT_B, b.api.asked[1].second.vaultId)

        // A fault the engine throws at the yes.
        b.api.removeFault = true
        b.tap(remove(VAULT_A))
        b.now += HOLD * 2
        b.yes(VAULT_A)
        assertEquals(3, b.api.asked.size)
        b.pressBack(VAULT_A, "after a fault")
        assertTrue(remove(VAULT_B) in b.ids(), "the page still draws")
        b.api.removeFault = false
        b.tap(remove(VAULT_A))
        b.now += HOLD * 2
        b.yes(VAULT_A)
        assertEquals(4, b.api.asked.size, "the next yes after a fault")

        // A busy snapshot.
        val f = Bed()
        f.open()
        f.stand(vault(VAULT_A), vault(VAULT_B))
        f.tap(remove(VAULT_B))
        f.api.busy = true
        f.seen()
        f.now += HOLD * 2
        val busy = f.drawn()
        assertFalse(f.press(remove(VAULT_A), busy).enabled || f.question(VAULT_B, busy).yes.enabled, "disabled while busy")
        f.screens.actions.removeFromThisDevice(VAULT_A)
        f.confirm(VAULT_B)
        assertEquals(VAULT_B, f.screens.actions.removeAsked)
        assertEquals(emptyList(), f.api.asked, "busy")
        for (bed in listOf(b, f)) bed.crashes.none()
    }

    /** Attack: a call with no fault row, a foreign or doubled id with either question open. */
    @Test
    fun theNewCallsHaveTheirRowsAndEveryIdStandsOnceWithEitherQuestionOpen() {
        val calls = listOf(
            "actions.removeFromThisDevice",
            "actions.confirmRemoveFromThisDevice",
            "actions.cancelRemoveFromThisDevice",
            "actions.removeAsked",
        )
        for (call in calls) assertEquals(1, faultRows.count { it.name == call }, call)
        val b = Bed()
        b.open()
        b.stand(
            vault(VAULT_A, RoleInVault.OWNER, offer = OwnershipOfferRow(PersonName.Contact("Bo"), false, DAY)),
            warned(VAULT_B),
            vault("v.a", RoleInVault.OWNER, VaultLogState.FAILED),
            vault("v/a", RoleInVault.OWNER),
        )
        val opens = listOf(copy(VAULT_B) to copyAsk(VAULT_B), remove(VAULT_B) to removeAsk(VAULT_B), remove("v/a") to removeAsk("v/a"))
        for ((tap, open) in opens) {
            b.tap(tap)
            val ids = b.ids()
            assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
            assertTrue(ids.all { it.startsWith("vault.") }, "$ids")
            assertTrue(open in ids, "$open: $ids")
            assertEquals(1, ids.count { it.endsWith(".copyAsk") || it.endsWith(".removeAsk") }, "one question: $ids")
        }
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }

    /** Attack: the plain question where changes would be lost, the counted one where none would, or a count off by one. */
    @Test
    fun theQuestionBeforeARemovalNamesTheChangesLostWithTheCopy() {
        for (lost in listOf(-1, 0, 1, 3)) {
            val b = Bed()
            b.open()
            b.stand(vault(VAULT_A, lost = lost))
            b.tap(remove(VAULT_A))
            assertRemoveQuestion(b.question(VAULT_A).question, lost, "lost $lost")
            assertEquals(emptyList(), b.api.asked, "lost $lost: asks first")
            b.crashes.none()
        }
    }

    /** Attack: the count of another copy, or a question drawn for a copy whose question is not open. */
    @Test
    fun eachQuestionNamesItsOwnCopysCount() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, lost = 1), vault(VAULT_B, lost = 3))
        b.tap(remove(VAULT_A))
        assertRemoveQuestion(b.question(VAULT_A).question, 1, "the first copy")
        assertTrue(removeAsk(VAULT_B) !in b.ids(), "no question for the other copy")
        assertEquals(1, countedTexts(b.all()).size, "one count on the page")
        b.no(VAULT_A)
        b.tap(remove(VAULT_B))
        assertRemoveQuestion(b.question(VAULT_B).question, 3, "the second copy")
        assertTrue(removeAsk(VAULT_A) !in b.ids(), "the first question closed")
        assertEquals(listOf(listOf("3")), countedTexts(b.all()).map { it.args }, "only the open question's count")
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }

    /** Attack: a count kept from the picture the question opened on, a yes that acts twice, on the old row or on another copy. */
    @Test
    fun theQuestionFollowsTheRowThatStandsAndItsYesActsOnceOnThatCopy() {
        val b = Bed()
        b.open()
        val other = vault(VAULT_B, save = false, lost = 5)
        b.stand(vault(VAULT_A, save = false, lost = 2), other)
        b.now = 10_000
        b.screens.actions.removeFromThisDevice(VAULT_A)
        assertEquals(VAULT_A, b.screens.actions.removeAsked, "the model's own act opens it")
        assertRemoveQuestion(b.question(VAULT_A).question, 2, "as opened")
        b.stand(vault(VAULT_A, save = false, lost = 0), other)
        assertRemoveQuestion(b.question(VAULT_A).question, 0, "the changes were sent")
        val standing = vault(VAULT_A, save = false, lost = 2)
        b.stand(standing, other)
        assertRemoveQuestion(b.question(VAULT_A).question, 2, "new changes wait")
        assertEquals(VAULT_A, b.screens.actions.removeAsked, "still open")
        assertEquals(emptyList(), b.api.asked, "no picture acts")

        b.now = 10_000 + HOLD
        val yes = b.question(VAULT_A).yes.tap
        yes.press(emptyMap())
        yes.press(emptyMap())
        b.confirm(VAULT_A)
        assertEquals(listOf(REMOVE), b.api.asked.map { it.first }, "once")
        assertSame(standing, b.api.asked[0].second, "the row that stands, on that copy")
        assertTrue(remove(VAULT_B) in b.ids(), "the other copy keeps its press")
        b.crashes.none()
    }

    /** Attack: a counted question that drops the hold, opens a second ask, or lets a kept yes act once the ask closed. */
    @Test
    fun theCountedQuestionKeepsEveryGuardOfTheRemoval() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, save = false, lost = 3), vault(VAULT_B, save = false, lost = 1))
        b.now = 50_000
        b.tap(remove(VAULT_A))
        assertRemoveQuestion(b.question(VAULT_A).question, 3, "open")
        b.yes(VAULT_A)
        b.now = 50_000 + HOLD - 1
        b.yes(VAULT_A)
        b.confirm(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "inside the hold")
        assertEquals(VAULT_A, b.screens.actions.removeAsked)

        val kept = b.question(VAULT_A).yes.tap
        b.screens.actions.removeFromThisDevice(VAULT_B)
        b.seen()
        assertEquals(VAULT_B, b.screens.actions.removeAsked, "one ask at a time: the newer one stands")
        assertTrue(removeAsk(VAULT_A) !in b.ids(), "the first question closed")
        assertRemoveQuestion(b.question(VAULT_B).question, 1, "its own count")
        assertEquals(1, countedTexts(b.all()).size, "one count on the page")

        b.now = 50_000 + 2 * HOLD
        kept.press(emptyMap())
        b.seen()
        b.confirm(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "a kept yes after the ask closed")
        assertEquals(VAULT_B, b.screens.actions.removeAsked, "the other question still stands")
        b.no(VAULT_B)
        b.pressBack(VAULT_B, "after cancel")
        kept.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "a kept yes with no question open")

        b.tap(remove(VAULT_A))
        b.now = 50_000 + 4 * HOLD
        b.yes(VAULT_A)
        assertEquals(listOf(REMOVE), b.api.asked.map { it.first }, "the yes after its hold acts")
        assertEquals(VAULT_A, b.api.asked[0].second.vaultId)
        b.crashes.none()
    }

    /** Attack: a count on a copy that cannot be removed, or on the question before a copy of the items. */
    @Test
    fun noOtherQuestionAndNoCopyThatCannotBeRemovedNamesACount() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, remove = false, lost = 3), vault(VAULT_B, log = VaultLogState.FROZEN, lost = 4))
        assertTrue(remove(VAULT_A) !in b.ids() && removeAsk(VAULT_A) !in b.ids(), "no removal offered")
        b.screens.actions.removeFromThisDevice(VAULT_A)
        b.seen()
        assertNull(b.screens.actions.removeAsked, "no question opens")
        assertEquals(emptyList(), countedTexts(b.all()), "no count drawn")

        b.tap(copy(VAULT_B))
        assertEquals(IphoneText.of(CopyKey.CHECK_WHAT_YOU_COPY).shown(), b.copyQuestion(VAULT_B).question.shown(), "its own words")
        assertEquals(emptyList(), countedTexts(b.all()), "no count on the copy's question")
        b.screens.actions.cancelSaveItemsElsewhere(VAULT_B)
        b.seen()

        b.tap(remove(VAULT_B))
        assertRemoveQuestion(b.question(VAULT_B).question, 4, "the removal names it")
        assertEquals(1, countedTexts(b.all()).size)
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }

    /**
     * Attack: a yes drawn while nothing would be lost, kept or tapped as the count rises, that removes the copy with the
     * changes it never named; the question closed by that refusal; the new count's yes acting inside a hold not started again.
     */
    @Test
    fun aYesDrawnWhileNothingWouldBeLostRemovesNothingOnceMoreWould() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, save = false, lost = 0), vault(VAULT_B, save = false, lost = 1))
        b.now = 10_000
        b.tap(remove(VAULT_A))
        assertRemoveQuestion(b.question(VAULT_A).question, 0, "opened")
        val plain = b.question(VAULT_A).yes.tap
        b.now = 10_000 + HOLD
        b.stand(vault(VAULT_A, save = false, lost = 4), vault(VAULT_B, save = false, lost = 1))
        plain.press(emptyMap())
        assertEquals(emptyList(), b.api.asked, "the yes of the earlier question")
        assertEquals(VAULT_A, b.screens.actions.removeAsked, "the question stays open")
        assertRemoveQuestion(b.question(VAULT_A).question, 4, "drawn with the count")
        b.now = 10_000 + HOLD + 1
        plain.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "kept, pressed again")

        val counted = b.question(VAULT_A).yes.tap
        b.now = 10_000 + HOLD + 1 + HOLD - 1
        counted.press(emptyMap())
        assertEquals(emptyList(), b.api.asked, "inside the hold started again")
        assertEquals(VAULT_A, b.screens.actions.removeAsked)
        b.now = 10_000 + HOLD + 1 + HOLD
        val standing = vault(VAULT_A, save = false, lost = 4)
        b.stand(standing, vault(VAULT_B, save = false, lost = 1))
        counted.press(emptyMap())
        counted.press(emptyMap())
        plain.press(emptyMap())
        b.seen()
        assertEquals(listOf(REMOVE), b.api.asked.map { it.first }, "once")
        assertSame(standing, b.api.asked[0].second, "the row that stands")
        assertNull(b.screens.actions.removeAsked)
        b.crashes.none()

        val c = Bed()
        c.open()
        c.stand(vault(VAULT_A, save = false, lost = 0))
        c.now = 10_000
        c.tap(remove(VAULT_A))
        c.now = 10_000 + HOLD
        c.stand(vault(VAULT_A, save = false, lost = 2))
        val risen = c.question(VAULT_A).yes.tap
        risen.press(emptyMap())
        c.now = 10_000 + 2 * HOLD - 1
        risen.press(emptyMap())
        assertEquals(emptyList(), c.api.asked, "the new count's own yes, inside the hold of the new picture")
        c.now = 10_000 + 2 * HOLD
        c.stand(vault(VAULT_A, save = false, lost = 1))
        risen.press(emptyMap())
        c.seen()
        assertEquals(listOf(REMOVE), c.api.asked.map { it.first }, "a count that fell starts no hold")
        c.crashes.none()
    }

    /** Attack: a person kept from the removal although less would be lost than the question said. */
    @Test
    fun aYesActsOnceWhereLessWouldBeLostThanItsQuestionSaid() {
        for (after in listOf(2, 0, -1)) {
            val b = Bed()
            b.open()
            b.stand(vault(VAULT_A, save = false, lost = 4))
            b.now = 10_000
            b.tap(remove(VAULT_A))
            val yes = b.question(VAULT_A).yes.tap
            val standing = vault(VAULT_A, save = false, lost = after)
            b.stand(standing)
            b.now = 10_000 + HOLD
            yes.press(emptyMap())
            yes.press(emptyMap())
            b.seen()
            assertEquals(listOf(REMOVE), b.api.asked.map { it.first }, "$after: once")
            assertSame(standing, b.api.asked[0].second, "$after: the row that stands")
            assertNull(b.screens.actions.removeAsked, "$after: closed")
            b.crashes.none()
        }
    }

    /** Attack: a count that stays and yet starts the hold again, a second question at once, a yes kept after its question. */
    @Test
    fun aYesForTheCountThatStandsKeepsEveryGuardOfTheRemoval() {
        val b = Bed()
        b.open()
        val rows = arrayOf(vault(VAULT_A, save = false, lost = 3), vault(VAULT_B, save = false, lost = 3))
        b.stand(*rows)
        b.now = 10_000
        b.tap(remove(VAULT_A))
        val yes = b.question(VAULT_A).yes.tap
        b.now = 10_000 + HOLD - 1
        b.stand(*rows)
        yes.press(emptyMap())
        assertEquals(emptyList(), b.api.asked, "inside the hold")
        assertEquals(VAULT_A, b.screens.actions.removeAsked)

        b.tap(remove(VAULT_B))
        assertEquals(VAULT_B, b.screens.actions.removeAsked, "one question at a time")
        b.now = 10_000 + 3 * HOLD
        yes.press(emptyMap())
        assertEquals(emptyList(), b.api.asked, "a yes of the question gone")
        val other = b.question(VAULT_B).yes.tap
        b.no(VAULT_B)
        other.press(emptyMap())
        yes.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "kept after the cancel")
        assertNull(b.screens.actions.removeAsked)

        b.now = 100_000
        b.tap(remove(VAULT_A))
        val again = b.question(VAULT_A).yes.tap
        b.now = 100_000 + HOLD - 1
        again.press(emptyMap())
        b.stand(*rows)
        assertEquals(emptyList(), b.api.asked, "inside the hold")
        b.now = 100_000 + HOLD
        again.press(emptyMap())
        again.press(emptyMap())
        b.seen()
        assertEquals(listOf(REMOVE), b.api.asked.map { it.first }, "once, the hold counted from the opening")
        assertEquals(VAULT_A, b.api.asked[0].second.vaultId)
        b.crashes.none()
    }

    /** Attack: a yes for one copy, with a count as large as any, that removes the copy whose question stands. */
    @Test
    fun aYesForOneCopyNeverRemovesTheOther() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, save = false, lost = 0), vault(VAULT_B, save = false, lost = 5))
        b.now = 10_000
        b.tap(remove(VAULT_B))
        b.now = 10_000 + HOLD
        for (lost in listOf(-1, 0, 5, Int.MAX_VALUE)) b.screens.actions.confirmRemoveFromThisDevice(VAULT_A, lost)
        b.seen()
        assertEquals(emptyList(), b.api.asked, "the other copy's question")
        assertEquals(VAULT_B, b.screens.actions.removeAsked)
        b.screens.actions.confirmRemoveFromThisDevice(VAULT_B, 4)
        b.seen()
        assertEquals(emptyList(), b.api.asked, "less than would be lost")
        assertEquals(VAULT_B, b.screens.actions.removeAsked)
        b.now = 10_000 + 2 * HOLD
        b.question(VAULT_B).yes.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(VAULT_B), b.api.asked.map { it.second.vaultId }, "its own copy, once")
        b.crashes.none()
    }

    /** Attack: a count below zero taken as more than none, or none as more than one below zero. */
    @Test
    fun noneAndLessThanNoneAreOneForTheYes() {
        for ((drawn, standing) in listOf(0 to -1, -1 to 0, -3 to -1)) {
            val b = Bed()
            b.open()
            b.stand(vault(VAULT_A, save = false, lost = drawn))
            b.now = 10_000
            b.tap(remove(VAULT_A))
            val yes = b.question(VAULT_A).yes.tap
            b.stand(vault(VAULT_A, save = false, lost = standing))
            b.now = 10_000 + HOLD
            yes.press(emptyMap())
            b.seen()
            assertEquals(listOf(REMOVE), b.api.asked.map { it.first }, "$drawn then $standing")
            b.crashes.none()
        }
    }
}

/** The key of the question before a held copy's removal that names one change lost with it, by its name. */
internal fun oneChangeLost(): IphonePlaceholder = IphonePlaceholder.valueOf("HELD_REMOVE_CONFIRM_WAITING_ONE")

/** The key of the question before a held copy's removal that names how many changes are lost with it, by its name. */
internal fun changesLost(): IphonePlaceholder = IphonePlaceholder.valueOf("HELD_REMOVE_CONFIRM_WAITING")

/** Every line and question of [rows] that names changes lost with a copy. */
internal fun countedTexts(rows: List<IphoneRow>): List<IphoneText.Ph> = rows.flatMap {
    when (it) {
        is IphoneRow.Ask -> listOf(it.question)
        is IphoneRow.Line -> listOf(it.text)
        else -> emptyList()
    }
}.filterIsInstance<IphoneText.Ph>().filter { it.placeholder.name.startsWith("HELD_REMOVE_CONFIRM_WAITING") }

/** [text] is the question before a held copy's removal for [lost] changes lost with it, by Android's rule. */
internal fun assertRemoveQuestion(text: IphoneText, lost: Int, what: String) {
    val ph = assertIs<IphoneText.Ph>(text, what)
    val want = when {
        lost <= 0 -> IphoneSentences.placeholder(IphonePlaceholder.HELD_REMOVE_CONFIRM)
        lost == 1 -> IphoneText.ph(oneChangeLost())
        else -> IphoneText.ph(changesLost(), lost.toString())
    }
    val wantPh = assertIs<IphoneText.Ph>(want, what)
    assertEquals(wantPh.placeholder, ph.placeholder, "$what: the key")
    assertEquals(wantPh.args, ph.args, "$what: the count")
    assertEquals(want.shown(), text.shown(), what)
}
