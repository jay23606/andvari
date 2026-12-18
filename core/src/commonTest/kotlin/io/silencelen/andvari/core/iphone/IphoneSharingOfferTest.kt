package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IphoneSharingOfferTest {
    /**
     * The fake, whose snapshot can say busy and can carry the case's own shared vaults and prompts, whose content can be
     * handed as a new instance over the same vault, which counts every reach for its shared vaults and its contacts, and
     * whose answers to an ownership offer, ends, accepts and creates record each ask and answer at once or when a case
     * lets them.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var rows: List<SharedVaultRow>? = null
        var prompts: List<AccountPrompt>? = null
        var vaultsReached = 0
        var contactsReached = 0
        val asked = ArrayList<Pair<String, SharedVaultRow>>()
        val accepted = ArrayList<AccountPrompt.IncomingVault>()
        val created = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var answer: VaultActionResult = VaultActionResult.DONE
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            private suspend fun record(what: String, vault: SharedVaultRow): VaultActionResult {
                asked += what to vault
                return gate?.await() ?: answer
            }

            override suspend fun acceptOwnership(vault: SharedVaultRow): VaultActionResult = record(BECOME, vault)
            override suspend fun cancelOffer(vault: SharedVaultRow): VaultActionResult = record(CANCEL, vault)
            override suspend fun restoreVault(vault: SharedVaultRow): VaultActionResult = record(RESTORED, vault)
            override suspend fun deleteVault(vault: SharedVaultRow): VaultActionResult = record(DELETED, vault)
            override suspend fun leaveVault(vault: SharedVaultRow): VaultActionResult = record(LEFT, vault)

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
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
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
         * The presses drawn for [vaultId]: its rows stand together, the presses last among them and after its state
         * lines (the offer's line among them where it has one), and the next vault's name ([next]) directly after them.
         */
        fun presses(vaultId: String, next: String): List<String> {
            val ids = ids()
            val own = ids.filter { it.startsWith("vault.sharing.vault.$vaultId.") }
            assertTrue(own.isNotEmpty(), "the bed: drawn: $ids")
            val start = ids.indexOf(own.first())
            assertEquals(own, ids.subList(start, start + own.size), "together: $ids")
            val presses = own.filter { isPress(it) }
            assertEquals(presses, own.takeLast(presses.size), "after the state lines: $own")
            val offerLine = IphoneSharingRows.vaultRowId(vaultId, OFFER)
            if (offerLine in own && presses.isNotEmpty()) assertTrue(own.indexOf(offerLine) < own.indexOf(presses.first()), "$own")
            assertEquals(name(next), ids[start + own.size], "before the next vault: $ids")
            return presses
        }
    }

    private companion object {
        const val BACK = "vault.sharing.back"
        const val NAME = "vault.sharing.create.name"
        const val CREATE = "vault.sharing.create"
        const val OFFER = "offer"
        const val BECOME = "becomeOwner"
        const val CANCEL = "cancelOffer"
        const val RESTORED = "restore"
        const val DELETED = "delete"
        const val LEFT = "leave"
        val END_PARTS = setOf(RESTORED, DELETED, LEFT)
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val VAULT_C = "vault-c"
        const val DAY = 1_900_000_000_000L
        const val LATER_DAY = 1_900_086_400_000L

        const val RENAME = "rename"

        fun isPress(id: String) = id.contains(".$BECOME.") || id.contains(".$CANCEL.") || id.substringAfterLast('.') in END_PARTS || id.substringAfterLast('.') == RENAME
        fun isOfferPress(id: String) = id.contains(".$BECOME.") || id.contains(".$CANCEL.")
        fun name(vaultId: String) = "vault.sharing.vault.$vaultId.name"
        fun become(vaultId: String, ends: Long) = IphoneSharingRows.vaultRowId(vaultId, BECOME) + "." + ends
        fun cancel(vaultId: String, ends: Long) = IphoneSharingRows.vaultRowId(vaultId, CANCEL) + "." + ends
        fun restore(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, RESTORED)
        fun delete(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, DELETED)
        fun leave(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, LEFT)

        fun offer(toMe: Boolean, ends: Long) = OwnershipOfferRow(PersonName.Contact("Bo"), toMe, ends)

        fun vault(
            vaultId: String,
            role: RoleInVault?,
            offer: OwnershipOfferRow? = null,
            deleted: Boolean = false,
            writable: Boolean = true,
        ) = SharedVaultRow(
            vaultId = vaultId,
            name = "Team",
            role = role,
            log = VaultLogState.VERIFIED,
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

    /** Attack: a press drawn without Android's condition, a press missing, or drawn after the ends or away from its vault. */
    @Test
    fun eachOfferPressIsDrawnOnlyUnderAndroidsConditionBeforeTheEnds() {
        val b = Bed()
        b.open()
        val cases = listOf(
            vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)) to listOf(become(VAULT_A, DAY), leave(VAULT_A)),
            vault(VAULT_A, RoleInVault.READER, offer(true, DAY), writable = false) to listOf(become(VAULT_A, DAY), leave(VAULT_A)),
            vault(VAULT_A, RoleInVault.OWNER, offer(false, DAY)) to listOf(cancel(VAULT_A, DAY), IphoneSharingRows.vaultRowId(VAULT_A, RENAME), delete(VAULT_A)),
            vault(VAULT_A, RoleInVault.OWNER, offer(false, DAY), deleted = true) to listOf(cancel(VAULT_A, DAY), restore(VAULT_A)),
            vault(VAULT_A, RoleInVault.OWNER, offer(false, DAY), writable = false) to listOf(cancel(VAULT_A, DAY)),
            vault(VAULT_A, RoleInVault.WRITER, offer(false, DAY)) to listOf(leave(VAULT_A)),
            vault(VAULT_A, RoleInVault.READER, offer(false, DAY)) to listOf(leave(VAULT_A)),
            vault(VAULT_A, null, offer(false, DAY)) to emptyList(),
            vault(VAULT_A, RoleInVault.OWNER) to listOf(IphoneSharingRows.vaultRowId(VAULT_A, RENAME), delete(VAULT_A)),
            vault(VAULT_A, RoleInVault.WRITER) to listOf(leave(VAULT_A)),
            vault(VAULT_A, null) to emptyList(),
        )
        for ((row, expected) in cases) {
            b.stand(row, vault(VAULT_B, RoleInVault.WRITER))
            val label = "${row.role} toMe=${row.offer?.toMe} deleted=${row.deleted} writable=${row.writable}"
            assertEquals(expected, b.presses(VAULT_A, VAULT_B), label)
            if (row.offer != null) assertTrue(IphoneSharingRows.vaultRowId(VAULT_A, OFFER) in b.ids(), "the offer's line: $label")
            val nextPresses = b.ids().filter { it.startsWith("vault.sharing.vault.$VAULT_B.") && isPress(it) }
            assertEquals(listOf(leave(VAULT_B)), nextPresses, "the next vault keeps its own")
        }

        // The look, the label and the state of each press.
        b.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)), vault(VAULT_B, RoleInVault.OWNER, offer(false, LATER_DAY)))
        val labels = listOf(
            Triple(become(VAULT_A, DAY), IphonePlaceholder.VAULT_ACCEPT_OWNERSHIP, IphonePressStyle.SECOND),
            Triple(cancel(VAULT_B, LATER_DAY), IphonePlaceholder.VAULT_CANCEL_OFFER, IphonePressStyle.QUIET),
        )
        for ((id, placeholder, style) in labels) {
            val p = b.press(id)
            assertEquals(placeholder, assertIs<IphoneText.Ph>(p.label).placeholder, id)
            assertEquals(style, p.style, id)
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
        val a = vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY))
        val o = vault(VAULT_B, RoleInVault.OWNER, offer(false, LATER_DAY))
        b.stand(a, o)
        b.api.vaultsReached = 0
        b.api.contactsReached = 0
        b.tap(become(VAULT_A, DAY))
        b.tap(cancel(VAULT_B, LATER_DAY))
        assertEquals(listOf(BECOME, CANCEL), b.api.asked.map { it.first })
        assertSame(a, b.api.asked[0].second)
        assertSame(o, b.api.asked[1].second)
        assertEquals(2, b.api.vaultsReached, "only the two asks")
        assertEquals(0, b.api.contactsReached, "never the contacts")
        assertEquals(emptyList(), b.api.created)
        assertEquals(emptyList(), b.api.accepted)

        // New objects for the same vaults and the same offers: the ones that stand now are the ones asked with.
        val again = vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY))
        val againOwned = vault(VAULT_B, RoleInVault.OWNER, offer(false, LATER_DAY))
        val keptBecome = b.press(become(VAULT_A, DAY)).tap
        val keptCancel = b.press(cancel(VAULT_B, LATER_DAY)).tap
        b.stand(again, againOwned)
        keptBecome.press(emptyMap())
        b.seen()
        keptCancel.press(emptyMap())
        b.seen()
        assertEquals(listOf(BECOME, CANCEL, BECOME, CANCEL), b.api.asked.map { it.first })
        assertSame(again, b.api.asked[2].second)
        assertSame(againOwned, b.api.asked[3].second)
        assertEquals(4, b.api.vaultsReached)
        assertEquals(0, b.api.contactsReached)
        b.crashes.none()
    }

    /** Attack: a kept press that acts on an offer that went, on another or a renewed offer, or on another vault. */
    @Test
    fun aKeptPressOfAnOfferThatIsNoLongerTheOneDrawnAsksNothing() {
        val b = Bed()
        b.open()

        // The offer went.
        b.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)), vault(VAULT_B, RoleInVault.OWNER, offer(false, DAY)))
        val keptBecome = b.press(become(VAULT_A, DAY)).tap
        val keptCancel = b.press(cancel(VAULT_B, DAY)).tap
        b.stand(vault(VAULT_A, RoleInVault.WRITER), vault(VAULT_B, RoleInVault.OWNER))
        keptBecome.press(emptyMap())
        keptCancel.press(emptyMap())
        b.seen()
        var answered: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.acceptOwnership(VAULT_A, DAY) { answered = it }
        assertNull(answered, "nothing asked: null")
        answered = VaultActionResult.DONE
        b.screens.actions.cancelOffer(VAULT_B, DAY) { answered = it }
        assertNull(answered, "nothing asked: null")
        assertEquals(emptyList(), b.api.asked, "gone")

        // Taken back and made to somebody else, with the same end; and the owner's offer now made to this account.
        b.stand(vault(VAULT_A, RoleInVault.WRITER, offer(false, DAY)), vault(VAULT_B, RoleInVault.WRITER, offer(true, DAY)))
        keptBecome.press(emptyMap())
        keptCancel.press(emptyMap())
        b.seen()
        b.screens.actions.acceptOwnership(VAULT_A, DAY) {}
        b.screens.actions.cancelOffer(VAULT_B, DAY) {}
        assertEquals(emptyList(), b.api.asked, "another person's offer")

        // Taken back and made anew, with another end.
        b.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, LATER_DAY)), vault(VAULT_B, RoleInVault.OWNER, offer(false, LATER_DAY)))
        keptBecome.press(emptyMap())
        keptCancel.press(emptyMap())
        b.seen()
        b.screens.actions.acceptOwnership(VAULT_A, DAY) {}
        b.screens.actions.cancelOffer(VAULT_B, DAY) {}
        assertEquals(emptyList(), b.api.asked, "a renewed offer")
        val renewed = b.ids()
        assertNotEquals(become(VAULT_A, DAY), become(VAULT_A, LATER_DAY))
        assertNotEquals(cancel(VAULT_B, DAY), cancel(VAULT_B, LATER_DAY))
        assertTrue(become(VAULT_A, LATER_DAY) in renewed && cancel(VAULT_B, LATER_DAY) in renewed, "$renewed")
        assertFalse(become(VAULT_A, DAY) in renewed || cancel(VAULT_B, DAY) in renewed, "$renewed")

        // A press drawn for one vault never acts on another.
        b.stand(vault(VAULT_C, RoleInVault.WRITER, offer(true, DAY)), vault(VAULT_C + "x", RoleInVault.OWNER, offer(false, DAY)))
        keptBecome.press(emptyMap())
        keptCancel.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "another vault")

        // The drawn offer stands again: the kept press acts on the row that stands.
        val standing = vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY))
        val standingOwned = vault(VAULT_B, RoleInVault.OWNER, offer(false, DAY))
        b.stand(standing, standingOwned)
        keptBecome.press(emptyMap())
        b.seen()
        keptCancel.press(emptyMap())
        b.seen()
        assertEquals(listOf(BECOME, CANCEL), b.api.asked.map { it.first })
        assertSame(standing, b.api.asked[0].second)
        assertSame(standingOwned, b.api.asked[1].second)
        assertNull(b.m.saidOn(b.api.snapshot), "nothing said for what was not asked")
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited by any road, a mark never let go. */
    @Test
    fun oneAskOfThePageAtATimeAndTheNextAsksAgainOnEveryRoad() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)), vault(VAULT_B, RoleInVault.OWNER, offer(false, DAY)), vault(VAULT_C, RoleInVault.READER))
        val presses = listOf(become(VAULT_A, DAY), cancel(VAULT_B, DAY))
        var gate = b.api.hold()
        // The first ask awaited: Become the owner (Leave asks its own question first and sends nothing at its press).
        b.tap(become(VAULT_A, DAY))
        for (id in presses) b.tap(id)
        var answered: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.acceptOwnership(VAULT_A, DAY) { answered = it }
        assertNull(answered, "nothing asked: null")
        b.screens.actions.cancelOffer(VAULT_B, DAY) {}
        b.seen()
        assertEquals(1, b.api.asked.size, "one at a time")
        val drawn = b.drawn()
        for (id in presses) assertFalse(b.press(id, drawn).enabled, "disabled while awaited: $id")

        // An answer.
        gate.complete(VaultActionResult.NOT_ALLOWED)
        b.seen()
        for (id in presses) assertTrue(b.press(id, b.drawn()).enabled, "after an answer: $id")
        gate = b.api.hold()
        b.tap(become(VAULT_A, DAY))
        assertEquals(2, b.api.asked.size, "after an answer")

        // While one of the two is awaited, the other and the ends ask nothing.
        b.tap(cancel(VAULT_B, DAY))
        b.tap(leave(VAULT_C))
        b.create("Team")
        assertEquals(2, b.api.asked.size, "one at a time")
        assertEquals(emptyList(), b.api.created, "no create meanwhile")
        for (id in presses + leave(VAULT_C)) assertFalse(b.press(id, b.drawn()).enabled, "disabled while awaited: $id")

        // A fault.
        gate.completeExceptionally(IllegalStateException("k9-fault"))
        b.seen()
        assertTrue(b.press(cancel(VAULT_B, DAY), b.drawn()).enabled, "after a fault")
        gate = b.api.hold()
        b.tap(cancel(VAULT_B, DAY))
        assertEquals(3, b.api.asked.size, "after a fault")

        // A lock, while the ask is still awaited.
        b.lock()
        b.unlock()
        b.open()
        b.screens.actions.acceptOwnership(VAULT_A, DAY) {}
        assertEquals(4, b.api.asked.size, "after a lock")
        gate.complete(VaultActionResult.DONE)
        b.seen()

        // A new content, while an ask is still awaited.
        gate = b.api.hold()
        b.tap(cancel(VAULT_B, DAY))
        assertEquals(5, b.api.asked.size, "the bed: awaited")
        b.api.other = true
        b.seen()
        b.open()
        b.tap(become(VAULT_A, DAY))
        assertEquals(6, b.api.asked.size, "after a new content")
        gate.complete(VaultActionResult.DONE)
        b.seen()

        // A busy snapshot.
        val f = Bed()
        f.open()
        f.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)), vault(VAULT_B, RoleInVault.OWNER, offer(false, DAY)))
        f.api.busy = true
        f.seen()
        for (id in presses) assertFalse(f.press(id, f.drawn()).enabled, "disabled while busy: $id")
        f.screens.actions.acceptOwnership(VAULT_A, DAY) {}
        f.screens.actions.cancelOffer(VAULT_B, DAY) {}
        assertEquals(emptyList(), f.api.asked, "busy")
        for (bed in listOf(b, f)) bed.crashes.none()
    }

    /** Attack: an answer said in other words or in another place, a done answer said, a direct call where the page is not alone. */
    @Test
    fun eachAnswerIsSaidAsTheIphoneSaysItAndADirectCallAsksNothingElsewhere() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)), vault(VAULT_B, RoleInVault.OWNER, offer(false, DAY)))
        val results = listOf(
            VaultActionResult.NOT_ALLOWED,
            VaultActionResult.CHANGED_MEANWHILE,
            VaultActionResult.CLOCK_AHEAD,
            VaultActionResult.READ_ONLY,
        )
        val presses = listOf(become(VAULT_A, DAY), cancel(VAULT_B, DAY))
        for (r in results) {
            for (id in presses) {
                b.api.answer = r
                b.tap(id)
                b.saidAs(r)
            }
        }
        assertEquals(results.size * presses.size, b.api.asked.size)
        b.api.answer = VaultActionResult.DONE
        b.tap(become(VAULT_A, DAY))
        assertNull(b.m.saidOn(b.api.snapshot), "done says nothing")
        var given: VaultActionResult? = null
        b.screens.actions.cancelOffer(VAULT_B, DAY) { given = it }
        b.seen()
        assertEquals(VaultActionResult.DONE, given, "the caller gets the answer")

        // The list, before the page and after its way back.
        val c = Bed()
        c.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)), vault(VAULT_B, RoleInVault.OWNER, offer(false, DAY)))
        c.screens.actions.acceptOwnership(VAULT_A, DAY) {}
        c.screens.actions.cancelOffer(VAULT_B, DAY) {}
        c.open()
        c.back()
        c.screens.actions.acceptOwnership(VAULT_A, DAY) {}
        c.screens.actions.cancelOffer(VAULT_B, DAY) {}
        assertEquals(emptyList(), c.api.asked, "the list")

        // The item's page over the Sharing page.
        val e = Bed()
        e.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        e.seen()
        val id = e.fakeContent().state.items.single().itemId
        e.open()
        e.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)), vault(VAULT_B, RoleInVault.OWNER, offer(false, DAY)))
        e.screens.actions.openItem(id)
        e.seen()
        assertTrue(e.m.sharingOnShow(), "the bed: held under the item's page")
        assertFalse(become(VAULT_A, DAY) in e.ids(), "the bed: the item's page on show: ${e.ids()}")
        e.api.vaultsReached = 0
        e.screens.actions.acceptOwnership(VAULT_A, DAY) {}
        e.screens.actions.cancelOffer(VAULT_B, DAY) {}
        assertEquals(emptyList(), e.api.asked, "the item's page")
        assertEquals(0, e.api.vaultsReached)
        for (bed in listOf(b, c, e)) bed.crashes.none()
    }

    /** Attack: a call with no fault row, a foreign or doubled id. */
    @Test
    fun theCallsHaveTheirRowsAndEveryIdIsTheVaultsAndStandsOnce() {
        for (call in listOf("actions.acceptOwnership", "actions.cancelOffer")) {
            assertEquals(1, faultRows.count { it.name == call }, call)
        }
        val b = Bed()
        b.open()
        b.api.prompts = listOf(incoming(VAULT_A, 3), incoming(VAULT_B, 4))
        b.stand(
            vault(VAULT_A, RoleInVault.OWNER, offer(false, DAY)),
            vault(VAULT_B, RoleInVault.WRITER, offer(true, DAY)),
            vault(VAULT_C, RoleInVault.OWNER, offer(false, LATER_DAY), deleted = true),
            vault("vault-d", RoleInVault.READER, offer(true, LATER_DAY)),
            vault("vault-e", RoleInVault.WRITER, offer(false, DAY)),
            vault("v.a", RoleInVault.OWNER, offer(false, DAY)),
            vault("v/a", RoleInVault.OWNER, offer(false, DAY)),
        )
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
        assertTrue(ids.all { it.startsWith("vault.") }, "$ids")
        assertEquals(6, ids.count { isOfferPress(it) }, "$ids")
        b.tap(cancel("v/a", DAY))
        assertEquals(1, b.api.asked.size)
        assertEquals("v/a", b.api.asked[0].second.vaultId)
        b.crashes.none()
    }

    /** Attack: a kept cancel acting once this account no longer owns the vault, a kept become reaching the cancel. */
    @Test
    fun aKeptCancelNeedsThisAccountToOwnTheVaultStill() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_B, RoleInVault.OWNER, offer(false, DAY)))
        val kept = b.press(cancel(VAULT_B, DAY)).tap
        for (role in listOf(RoleInVault.WRITER, RoleInVault.READER, null)) {
            b.stand(vault(VAULT_B, role, offer(false, DAY)))
            kept.press(emptyMap())
            b.seen()
            b.screens.actions.cancelOffer(VAULT_B, DAY) {}
        }
        b.stand(vault(VAULT_A, RoleInVault.WRITER, offer(true, DAY)))
        val keptBecome = b.press(become(VAULT_A, DAY)).tap
        b.stand(vault(VAULT_A, RoleInVault.OWNER, offer(false, DAY)))
        keptBecome.press(emptyMap())
        b.seen()
        b.screens.actions.acceptOwnership(VAULT_A, DAY) {}
        b.screens.actions.acceptOwnership(VAULT_B, DAY) {}
        b.screens.actions.cancelOffer(VAULT_A, DAY + 1) {}
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }
}
