package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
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

class IphoneSharingVaultEndsTest {
    /**
     * The fake, whose snapshot can say busy and can carry the case's own shared vaults and prompts, whose content can be
     * handed as a new instance over the same vault, which counts every reach for its shared vaults and its contacts, and
     * whose restore, delete, leave, answers to an offered vault and create record each ask and answer at once or when a
     * case lets them.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var rows: List<SharedVaultRow>? = null
        var prompts: List<AccountPrompt>? = null
        var vaultsReached = 0
        var contactsReached = 0
        val ended = ArrayList<Pair<String, SharedVaultRow>>()
        val accepted = ArrayList<AccountPrompt.IncomingVault>()
        val created = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var answer: VaultActionResult = VaultActionResult.DONE
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun restoreVault(vault: SharedVaultRow): VaultActionResult {
                ended += RESTORED to vault
                return gate?.await() ?: answer
            }

            override suspend fun deleteVault(vault: SharedVaultRow): VaultActionResult {
                ended += DELETED to vault
                return gate?.await() ?: answer
            }

            override suspend fun leaveVault(vault: SharedVaultRow): VaultActionResult {
                ended += LEFT to vault
                return gate?.await() ?: answer
            }

            override suspend fun acceptIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                accepted += prompt
                return gate?.await() ?: answer
            }

            override suspend fun createVault(name: String): VaultActionResult {
                created += name
                return gate?.await() ?: answer
            }
        }

        override val vaults: SharedVaultsApi
            get() {
                vaultsReached++
                return Vaults(fake.vaults)
            }

        override val contacts: ContactsApi
            get() {
                contactsReached++
                return fake.contacts
            }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withParts(a, rows ?: a.vaults, prompts ?: a.prompts) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        /** The next ask waits until the case answers it. */
        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gate = it }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        /** The model's clock, which only the case moves. */
        var now = 0L
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = drawn()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)

        /** The page drawn from this bed's own snapshot. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /**
         * Leave [vaultId] as the page lets a person leave: the press opens the question before leaving, its hold passes
         * and its yes asks the leave.
         */
        fun leaveByYes(vaultId: String) {
            tap(leave(vaultId))
            now += HOLD
            assertIs<IphoneRow.Ask>(all().single { it.id == leaveAsk(vaultId) }, leaveAsk(vaultId)).yes.tap.press(emptyMap())
            seen()
        }

        /** Both calls of a leave made directly, as no press of the page makes them: the question's opening and its yes. */
        fun leaveDirectly(vaultId: String) {
            screens.actions.leaveVault(vaultId)
            screens.actions.confirmLeaveVault(vaultId) {}
        }

        fun create(typed: String) {
            press(CREATE).tap.press(mapOf(NAME to typed))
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
            screens.actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        /** [v] stand as the account's shared vaults, and the page on show is drawn from them. */
        fun stand(vararg v: SharedVaultRow) {
            api.rows = v.toList()
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        /** The answer that was said on the screen on show, by what the model says for [r]. */
        fun saidAs(r: VaultActionResult) {
            val said = assertNotNull(m.saidOn(api.snapshot), "said on the screen on show: $r")
            assertEquals(r, said.result, "$r")
            val expected = assertNotNull(m.wordsFor(r), "$r has words")
            assertEquals(expected.own, said.words.own, "$r")
            assertEquals(expected.key, said.words.key, "$r")
            assertEquals(expected.line, said.words.line, "$r")
        }

        /**
         * The ends drawn for [vaultId]: its rows stand together, the ends last among them, and the next vault's name
         * ([next]) directly after them.
         */
        fun ends(vaultId: String, next: String): List<String> {
            val ids = ids()
            val own = ids.filter { it.startsWith("vault.sharing.vault.$vaultId.") }
            assertTrue(own.isNotEmpty(), "the bed: drawn: $ids")
            val start = ids.indexOf(own.first())
            assertEquals(own, ids.subList(start, start + own.size), "together: $ids")
            val ends = own.filter { it.substringAfterLast('.') in END_PARTS }
            assertEquals(ends, own.takeLast(ends.size), "after the state lines: $own")
            assertEquals(name(next), ids[start + own.size], "before the next vault: $ids")
            return ends
        }
    }

    private companion object {
        const val BACK = "vault.sharing.back"
        const val NAME = "vault.sharing.create.name"
        const val CREATE = "vault.sharing.create"
        const val RESTORED = "restore"
        const val DELETED = "delete"
        const val LEFT = "leave"
        val END_PARTS = setOf(RESTORED, DELETED, LEFT)
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val VAULT_C = "vault-c"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        fun name(vaultId: String) = "vault.sharing.vault.$vaultId.name"
        fun restore(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, RESTORED)
        fun delete(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, DELETED)
        fun leave(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, LEFT)
        fun leaveAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "leaveAsk")

        fun vault(
            vaultId: String,
            role: RoleInVault?,
            log: VaultLogState = VaultLogState.VERIFIED,
            deleted: Boolean = false,
            writable: Boolean = true,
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
            offer = null,
            changeWaiting = false,
            writable = writable,
            canSaveElsewhere = false,
            canRemoveFromDevice = false,
            deleted = deleted,
        )

        fun incoming(vaultId: String, addSeq: Long) = AccountPrompt.IncomingVault(vaultId, "Ann", "Team", addSeq)

        /** [a] as it is, with [v] as its shared vaults and [p] as what waits for the person's answer. */
        fun withParts(a: AccountSnapshot, v: List<SharedVaultRow>, p: List<AccountPrompt>) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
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

    /** Attack: a press drawn without Android's condition, a press missing, or drawn away from its vault's rows. */
    @Test
    fun eachEndIsDrawnOnlyUnderAndroidsConditionAfterItsVaultsLines() {
        val b = Bed()
        b.open()
        val cases = listOf(
            vault(VAULT_A, RoleInVault.OWNER) to listOf(delete(VAULT_A)),
            vault(VAULT_A, RoleInVault.OWNER, deleted = true) to listOf(restore(VAULT_A)),
            vault(VAULT_A, RoleInVault.OWNER, deleted = true, writable = false) to listOf(restore(VAULT_A)),
            vault(VAULT_A, RoleInVault.OWNER, writable = false) to emptyList(),
            vault(VAULT_A, RoleInVault.WRITER) to listOf(leave(VAULT_A)),
            vault(VAULT_A, RoleInVault.READER, writable = false) to listOf(leave(VAULT_A)),
            vault(VAULT_A, RoleInVault.READER, deleted = true, writable = false) to listOf(leave(VAULT_A)),
            vault(VAULT_A, null) to emptyList(),
            vault(VAULT_A, null, deleted = true) to emptyList(),
            vault(VAULT_A, RoleInVault.WRITER, VaultLogState.REMOVED) to emptyList(),
            vault(VAULT_A, RoleInVault.READER, VaultLogState.REMOVED) to emptyList(),
            vault(VAULT_A, RoleInVault.WRITER, VaultLogState.PURGED) to emptyList(),
            vault(VAULT_A, RoleInVault.READER, VaultLogState.PURGED) to emptyList(),
            vault(VAULT_A, RoleInVault.WRITER, VaultLogState.FROZEN, writable = false) to listOf(leave(VAULT_A)),
        )
        for ((row, expected) in cases) {
            b.stand(row, vault(VAULT_B, RoleInVault.WRITER))
            assertEquals(expected, b.ends(VAULT_A, VAULT_B), "${row.role} ${row.log} deleted=${row.deleted} writable=${row.writable}")
            val nextEnds = b.ids().filter { it.startsWith("vault.sharing.vault.$VAULT_B.") && it.substringAfterLast('.') in END_PARTS }
            assertEquals(listOf(leave(VAULT_B)), nextEnds, "the next vault keeps its own")
        }

        // The look, the label and the state of each press.
        b.stand(vault(VAULT_A, RoleInVault.OWNER), vault(VAULT_B, RoleInVault.OWNER, deleted = true), vault(VAULT_C, RoleInVault.READER))
        val labels = listOf(
            delete(VAULT_A) to IphonePlaceholder.VAULT_DELETE,
            restore(VAULT_B) to IphonePlaceholder.VAULT_RESTORE,
            leave(VAULT_C) to IphonePlaceholder.VAULT_LEAVE,
        )
        for ((id, placeholder) in labels) {
            val p = b.press(id)
            assertEquals(placeholder, assertIs<IphoneText.Ph>(p.label).placeholder, id)
            assertEquals(IphonePressStyle.QUIET, p.style, id)
            assertTrue(p.enabled && !p.busy, "free: $id")
            assertEquals(emptyList(), p.sends, id)
        }
        b.crashes.none()
    }

    /** Attack: another row object, another function of the shared vaults or the contacts, or an ask made twice. */
    @Test
    fun eachPressAsksItsOwnFunctionOnceWithTheRowThatStands() {
        val b = Bed()
        b.open()
        val a = vault(VAULT_A, RoleInVault.OWNER)
        val bb = vault(VAULT_B, RoleInVault.OWNER, deleted = true)
        val c = vault(VAULT_C, RoleInVault.WRITER)
        b.stand(a, bb, c)
        b.api.vaultsReached = 0
        b.api.contactsReached = 0
        b.tap(delete(VAULT_A))
        b.tap(restore(VAULT_B))
        // Leave asks its question first; its yes asks the leave.
        b.leaveByYes(VAULT_C)
        assertEquals(listOf(DELETED, RESTORED, LEFT), b.api.ended.map { it.first })
        assertSame(a, b.api.ended[0].second)
        assertSame(bb, b.api.ended[1].second)
        assertSame(c, b.api.ended[2].second)
        assertEquals(3, b.api.vaultsReached, "only the three asks")
        assertEquals(0, b.api.contactsReached, "never the contacts")
        assertEquals(emptyList(), b.api.created)
        assertEquals(emptyList(), b.api.accepted)

        // A new object for the same vault: the one that stands now is the one asked with.
        val again = vault(VAULT_A, RoleInVault.OWNER)
        val kept = b.press(delete(VAULT_A)).tap
        b.stand(again, bb, c)
        kept.press(emptyMap())
        b.seen()
        assertEquals(4, b.api.ended.size)
        assertSame(again, b.api.ended[3].second)
        b.crashes.none()
    }

    /** Attack: a kept press that acts on a vault that went, whose condition no longer holds, or on another vault. */
    @Test
    fun aKeptPressWhoseConditionNoLongerHoldsAsksNothing() {
        val b = Bed()
        b.open()

        // A vault that went.
        b.stand(vault(VAULT_A, RoleInVault.OWNER), vault(VAULT_B, RoleInVault.WRITER))
        val keptDelete = b.press(delete(VAULT_A)).tap
        val keptLeave = b.press(leave(VAULT_B)).tap
        b.stand()
        keptDelete.press(emptyMap())
        keptLeave.press(emptyMap())
        b.seen()
        var answered: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.deleteVault(VAULT_A) { answered = it }
        assertNull(answered, "nothing asked: null")
        assertEquals(emptyList(), b.api.ended, "gone")

        // A press drawn for one vault never acts on another.
        b.stand(vault(VAULT_C, RoleInVault.OWNER), vault(VAULT_C + "x", RoleInVault.WRITER))
        keptDelete.press(emptyMap())
        keptLeave.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.ended, "another vault")

        // A delete kept from before the vault was deleted, never a second delete.
        b.stand(vault(VAULT_A, RoleInVault.OWNER))
        val before = b.press(delete(VAULT_A)).tap
        b.tap(delete(VAULT_A))
        assertEquals(1, b.api.ended.size, "the bed: one delete")
        b.stand(vault(VAULT_A, RoleInVault.OWNER, deleted = true))
        before.press(emptyMap())
        b.seen()
        b.screens.actions.deleteVault(VAULT_A) {}
        assertEquals(1, b.api.ended.size, "already deleted")

        // A restore kept from before the vault was restored.
        val keptRestore = b.press(restore(VAULT_A)).tap
        b.stand(vault(VAULT_A, RoleInVault.OWNER))
        keptRestore.press(emptyMap())
        b.seen()
        b.screens.actions.restoreVault(VAULT_A) {}
        assertEquals(1, b.api.ended.size, "already restored")

        // A leave kept from before the account became the owner, or after it left.
        b.stand(vault(VAULT_A, RoleInVault.READER))
        val keptLeaveA = b.press(leave(VAULT_A)).tap
        b.stand(vault(VAULT_A, RoleInVault.OWNER))
        keptLeaveA.press(emptyMap())
        b.seen()
        b.leaveDirectly(VAULT_A)
        b.stand(vault(VAULT_A, RoleInVault.READER, VaultLogState.REMOVED))
        keptLeaveA.press(emptyMap())
        b.seen()
        b.stand(vault(VAULT_A, null))
        b.leaveDirectly(VAULT_A)
        b.now += HOLD * 2
        b.leaveDirectly(VAULT_A)
        assertEquals(1, b.api.ended.size, "the role changed")
        assertTrue(b.ids().none { it.startsWith(leaveAsk(VAULT_A)) }, "no question opened")

        // Not writable any more: no delete.
        b.stand(vault(VAULT_A, RoleInVault.OWNER))
        val keptWritable = b.press(delete(VAULT_A)).tap
        b.stand(vault(VAULT_A, RoleInVault.OWNER, writable = false))
        keptWritable.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.ended.size, "not writable")

        // The condition holds again: the kept press acts on the row that stands.
        val standing = vault(VAULT_A, RoleInVault.OWNER)
        b.stand(standing)
        keptWritable.press(emptyMap())
        b.seen()
        assertEquals(2, b.api.ended.size)
        assertSame(standing, b.api.ended[1].second)
        assertNull(b.m.saidOn(b.api.snapshot), "nothing said for what was not asked")
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited by any road, an end beside an accept or a create, a mark never let go. */
    @Test
    fun oneAskOfThePageAtATimeAndTheNextAsksAgainOnEveryRoad() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, RoleInVault.OWNER), vault(VAULT_B, RoleInVault.OWNER, deleted = true), vault(VAULT_C, RoleInVault.READER))
        val ends = listOf(delete(VAULT_A), restore(VAULT_B), leave(VAULT_C))
        val kept = b.press(leave(VAULT_C)).tap
        var gate = b.api.hold()
        b.tap(delete(VAULT_A))
        for (id in ends) b.tap(id)
        kept.press(emptyMap())
        b.create("Team")
        var answered: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.restoreVault(VAULT_B) { answered = it }
        assertNull(answered, "nothing asked: null")
        b.screens.actions.deleteVault(VAULT_A) {}
        b.leaveDirectly(VAULT_C)
        b.seen()
        assertEquals(1, b.api.ended.size, "one at a time")
        assertTrue(b.ids().none { it.startsWith(leaveAsk(VAULT_C)) }, "no question opened while awaited")
        assertEquals(emptyList(), b.api.created, "no create meanwhile")
        val drawn = b.drawn()
        for (id in ends) assertFalse(b.press(id, drawn).enabled, "disabled while awaited: $id")

        // An answer.
        gate.complete(VaultActionResult.NOT_ALLOWED)
        b.seen()
        for (id in ends) assertTrue(b.press(id, b.drawn()).enabled, "after an answer: $id")
        gate = b.api.hold()
        b.tap(restore(VAULT_B))
        assertEquals(2, b.api.ended.size, "after an answer")

        // A fault.
        gate.completeExceptionally(IllegalStateException("k9-fault"))
        b.seen()
        assertTrue(b.press(leave(VAULT_C), b.drawn()).enabled, "after a fault")
        gate = b.api.hold()
        b.leaveByYes(VAULT_C)
        assertEquals(3, b.api.ended.size, "after a fault")

        // A lock, while the ask is still awaited.
        b.lock()
        b.unlock()
        b.open()
        b.screens.actions.deleteVault(VAULT_A) {}
        assertEquals(4, b.api.ended.size, "after a lock")
        gate.complete(VaultActionResult.DONE)
        b.seen()

        // An accept awaited holds the three back.
        val c = Bed()
        c.open()
        c.stand(vault(VAULT_A, RoleInVault.OWNER), vault(VAULT_B, RoleInVault.OWNER, deleted = true), vault(VAULT_C, RoleInVault.READER))
        c.api.prompts = listOf(incoming(VAULT_C + "x", 3))
        c.seen()
        val gateC = c.api.hold()
        c.tap(c.ids().single { it.startsWith("vault.sharing.incoming.${VAULT_C}x.3.") && it.endsWith(".accept") })
        assertEquals(1, c.api.accepted.size, "the bed: the accept asked")
        val drawnC = c.drawn()
        for (id in ends) assertFalse(c.press(id, drawnC).enabled, "disabled while the accept is awaited: $id")
        for (id in ends) c.tap(id)
        c.screens.actions.restoreVault(VAULT_B) {}
        assertEquals(emptyList(), c.api.ended, "nothing while the accept is awaited")

        // A new content, while the accept is still awaited.
        c.api.other = true
        c.seen()
        c.open()
        c.tap(restore(VAULT_B))
        assertEquals(1, c.api.ended.size, "after a new content")
        gateC.complete(VaultActionResult.DONE)
        c.seen()

        // A create awaited holds the three back.
        val d = Bed()
        d.open()
        d.stand(vault(VAULT_A, RoleInVault.OWNER))
        d.api.hold()
        d.create("Team")
        assertEquals(listOf("Team"), d.api.created, "the bed: the create asked")
        assertFalse(d.press(delete(VAULT_A), d.drawn()).enabled, "disabled while the create is awaited")
        d.tap(delete(VAULT_A))
        d.screens.actions.deleteVault(VAULT_A) {}
        assertEquals(emptyList(), d.api.ended, "nothing while the create is awaited")
        for (bed in listOf(b, c, d)) bed.crashes.none()
    }

    /** Attack: an answer said in other words or in another place, a done answer said, a direct call where the page is not alone. */
    @Test
    fun eachAnswerIsSaidAsTheIphoneSaysItAndADirectCallAsksNothingElsewhere() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, RoleInVault.OWNER), vault(VAULT_B, RoleInVault.OWNER, deleted = true), vault(VAULT_C, RoleInVault.WRITER))
        val results = listOf(
            VaultActionResult.NOT_ALLOWED,
            VaultActionResult.CHANGED_MEANWHILE,
            VaultActionResult.CLOCK_AHEAD,
            VaultActionResult.READ_ONLY,
        )
        val ends = listOf(delete(VAULT_A), restore(VAULT_B), leave(VAULT_C))
        for (r in results) {
            for (id in ends) {
                b.api.answer = r
                if (id == leave(VAULT_C)) b.leaveByYes(VAULT_C) else b.tap(id)
                b.saidAs(r)
            }
        }
        assertEquals(results.size * ends.size, b.api.ended.size)
        b.api.answer = VaultActionResult.DONE
        b.leaveByYes(VAULT_C)
        assertNull(b.m.saidOn(b.api.snapshot), "done says nothing")
        var given: VaultActionResult? = null
        b.screens.actions.restoreVault(VAULT_B) { given = it }
        b.seen()
        assertEquals(VaultActionResult.DONE, given, "the caller gets the answer")

        // The list, before the page and after its way back.
        val c = Bed()
        c.stand(vault(VAULT_A, RoleInVault.OWNER), vault(VAULT_B, RoleInVault.OWNER, deleted = true), vault(VAULT_C, RoleInVault.WRITER))
        c.screens.actions.deleteVault(VAULT_A) {}
        c.screens.actions.restoreVault(VAULT_B) {}
        c.leaveDirectly(VAULT_C)
        c.open()
        c.back()
        c.screens.actions.deleteVault(VAULT_A) {}
        c.screens.actions.restoreVault(VAULT_B) {}
        c.now += HOLD * 2
        c.leaveDirectly(VAULT_C)
        c.now += HOLD * 2
        c.leaveDirectly(VAULT_C)
        assertEquals(emptyList(), c.api.ended, "the list")

        // The item's page over the Sharing page.
        val e = Bed()
        e.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        e.seen()
        val id = e.fakeContent().state.items.single().itemId
        e.open()
        e.stand(vault(VAULT_A, RoleInVault.OWNER), vault(VAULT_B, RoleInVault.OWNER, deleted = true), vault(VAULT_C, RoleInVault.WRITER))
        e.screens.actions.openItem(id)
        e.seen()
        assertTrue(e.m.sharingOnShow(), "the bed: held under the item's page")
        assertFalse(delete(VAULT_A) in e.ids(), "the bed: the item's page on show: ${e.ids()}")
        e.api.vaultsReached = 0
        e.screens.actions.deleteVault(VAULT_A) {}
        e.screens.actions.restoreVault(VAULT_B) {}
        e.leaveDirectly(VAULT_C)
        e.now += HOLD * 2
        e.leaveDirectly(VAULT_C)
        assertEquals(emptyList(), e.api.ended, "the item's page")
        assertEquals(0, e.api.vaultsReached)

        // A busy snapshot.
        val f = Bed()
        f.open()
        f.stand(vault(VAULT_A, RoleInVault.OWNER))
        f.api.busy = true
        f.seen()
        assertFalse(f.press(delete(VAULT_A), f.drawn()).enabled, "disabled while busy")
        f.screens.actions.deleteVault(VAULT_A) {}
        assertEquals(emptyList(), f.api.ended, "busy")
        for (bed in listOf(b, c, e, f)) bed.crashes.none()
    }

    /** Attack: two vaults whose ids part alike share a row id, or a press that acts on the other one. */
    @Test
    fun vaultsWhoseIdsDifferOnlyInChangedCharactersKeepTheirOwnRowsAndPresses() {
        val b = Bed()
        b.open()
        val first = vault("v.a", RoleInVault.OWNER)
        val second = vault("v/a", RoleInVault.OWNER)
        val third = vault("v_2e_a", RoleInVault.WRITER)
        b.stand(first, second, third)
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
        b.tap(delete("v/a"))
        b.tap(delete("v.a"))
        b.leaveByYes("v_2e_a")
        assertEquals(3, b.api.ended.size)
        assertSame(second, b.api.ended[0].second)
        assertSame(first, b.api.ended[1].second)
        assertSame(third, b.api.ended[2].second)
        b.crashes.none()
    }

    /** Attack: a call with no fault row, a foreign or doubled id. */
    @Test
    fun theCallsHaveTheirRowsAndEveryIdIsTheVaultsAndStandsOnce() {
        for (call in listOf("actions.restoreVault", "actions.deleteVault", "actions.leaveVault")) {
            assertEquals(1, faultRows.count { it.name == call }, call)
        }
        val b = Bed()
        b.open()
        b.api.prompts = listOf(incoming(VAULT_A, 3), incoming(VAULT_B, 4))
        b.stand(
            vault(VAULT_A, RoleInVault.OWNER),
            vault(VAULT_B, RoleInVault.OWNER, deleted = true),
            vault(VAULT_C, RoleInVault.READER),
            vault("vault-d", null),
        )
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
        assertTrue(ids.all { it.startsWith("vault.") }, "$ids")
        assertEquals(3, ids.count { it.substringAfterLast('.') in END_PARTS && it.startsWith("vault.sharing.vault.") }, "$ids")
        b.crashes.none()
    }
}
