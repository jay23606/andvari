package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IphoneSharingOfferOwnerTest {
    /**
     * The fake, whose snapshot can say busy and carries the case's own shared vaults and members screen, and whose shared
     * vaults record every offer of the ownership (answering at once, when a case lets it, or with a fault), every removal
     * of a member (held by the same gate) and every other ask a press of the members could reach.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        val offered = ArrayList<MemberRow>()
        val removed = ArrayList<MemberRow>()
        val other = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var fault = false

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun offerOwnership(member: MemberRow): VaultActionResult {
                offered += member
                if (fault) {
                    fault = false
                    throw IllegalStateException("fault")
                }
                return gate?.await() ?: VaultActionResult.DONE
            }

            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                removed += member
                return gate?.await() ?: VaultActionResult.DONE
            }

            override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
                other += "role"
                return VaultActionResult.DONE
            }

            override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
                other += "add"
                return VaultActionResult.DONE
            }

            override suspend fun acceptOwnership(vault: SharedVaultRow): VaultActionResult {
                other += "accept"
                return VaultActionResult.DONE
            }

            override suspend fun cancelOffer(vault: SharedVaultRow): VaultActionResult {
                other += "cancelOffer"
                return VaultActionResult.DONE
            }

            override suspend fun openMembers(vault: SharedVaultRow): VaultActionResult {
                other += "open"
                return VaultActionResult.DONE
            }

            override fun closeMembers() {
                other += "close"
                members = null
            }

            override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
                other += "copy"
                return VaultActionResult.DONE
            }

            override fun removeFromThisDevice(vault: SharedVaultRow) {
                other += "device"
            }
        }

        override val vaults: SharedVaultsApi
            get() = Vaults(fake.vaults)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withAccount(a, rows ?: a.vaults, members) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gate = it }

        /** What reached the engine other than an offer, leaving out the list's own open and close. */
        fun asked(): List<String> = other.filter { it != "open" && it != "close" }
    }

    private class Bed {
        var now = 0L
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions get() = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = drawn()): List<IphoneRow> = rowsWithMenus(list)
        fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = drawn()): IphoneRow = all(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id, list), id)
        fun ask(id: String, list: IphoneRowList = drawn()): IphoneRow.Ask = assertIs<IphoneRow.Ask>(row(id, list), id)
        fun mine(list: IphoneRowList = drawn()): List<String> = ids(list).filter { it.startsWith(M) }

        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun tap(p: IphoneRow.Press) {
            p.tap.press(emptyMap())
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(SHARING)
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun stand(vararg v: SharedVaultRow) {
            api.rows = v.toList()
            seen()
        }

        fun put(v: SharedVaultRow, vararg who: MemberRow, manage: Boolean = true) {
            api.members = MembersScreen(v, who.toList(), false, manage)
            seen()
        }

        fun lock() {
            actions.lock()
            api.members = null
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun role(who: MemberRow): String = M + "role." + actions.memberNumber(who)
        fun rem(who: MemberRow): String = M + "remove." + actions.memberNumber(who)
        fun off(who: MemberRow): String = M + "offer." + actions.memberNumber(who)
        fun body(who: MemberRow): String = off(who) + ".body"
        fun yes(who: MemberRow): String = off(who) + ".yes"
        fun cancel(who: MemberRow): String = off(who) + ".cancel"
        fun unlist(who: MemberRow): String = M + "unlist." + actions.memberNumber(who)

        /** The page with vault A open and its members [who] listed, manageable unless [manage] says otherwise. */
        fun ready(vararg who: MemberRow, manage: Boolean = true, vaultName: String = "Team"): SharedVaultRow {
            open()
            val a = vault(VAULT_A, name = vaultName)
            stand(a, warned(VAULT_B))
            put(a, *who, manage = manage)
            return a
        }

        /** The question before an offer to [who] opened by its press; its yes. */
        fun opened(who: MemberRow): IphoneRow.Press {
            tap(off(who))
            assertEquals(actions.memberNumber(who), actions.ownershipOfferAsked)
            return ask(off(who)).yes
        }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val BACK = "vault.sharing.back"
        const val M = "vault.sharing.members."
        const val M_TITLE = "vault.sharing.members.title"
        const val M_CLOSE = "vault.sharing.members.close"
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        const val LIST = "vault.sharing.members.list"
        fun copy(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "copyItems")
        fun remove(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "removeFromDevice")

        fun person(user: String, name: String, role: RoleInVault = RoleInVault.READER, gone: Boolean = false, vaultId: String = VAULT_A) =
            MemberRow(vaultId, "uid-$user", PersonName.Contact(name), role, gone)

        fun you() = MemberRow(VAULT_A, "uid-you", PersonName.You(), RoleInVault.OWNER, false)

        fun vault(vaultId: String, role: RoleInVault? = RoleInVault.OWNER, log: VaultLogState = VaultLogState.VERIFIED, name: String = "Team") = SharedVaultRow(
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
            writable = true,
            canSaveElsewhere = true,
            canRemoveFromDevice = true,
            deleted = false,
        )

        fun warned(vaultId: String) = vault(vaultId, log = VaultLogState.FROZEN)

        /** The approved title with [person] and [vaultName] in its two slots, by the template's own parts around them. */
        fun titleWith(person: String, vaultName: String): String {
            val t = IphoneApproved.OWNERSHIP_OFFER_TITLE
            return t.substringBefore("{0}") + person + t.substringAfter("{0}").substringBefore("{1}") + vaultName + t.substringAfter("{1}")
        }

        fun withAccount(a: AccountSnapshot, v: List<SharedVaultRow>, m: MembersScreen?) = AccountSnapshot(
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
            members = m,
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

    /** Attack: a press for this account, a deleted member or an unmanaged list; an owner's press enabled; a press while busy or awaited. */
    @Test
    fun thePressStandsAfterRemoveUnderAndroidsConditionsOnly() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val gone = person("gone", "Gone", gone = true)
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        val cy = person("cy", "Cy", RoleInVault.OWNER)
        val a = b.ready(ann, you(), gone, bo, cy)
        assertEquals(
            listOf(
                M_TITLE, LIST, b.role(ann), b.rem(ann), b.off(ann), b.unlist(gone), b.role(bo), b.rem(bo), b.off(bo),
                b.role(cy), b.rem(cy), b.off(cy), M + "add", M_CLOSE,
            ),
            b.mine(),
        )
        for (p in listOf(b.off(ann), b.off(bo), b.off(cy))) assertEquals(IphonePressStyle.DANGER, b.press(p).style, p)
        assertTrue(b.press(b.off(ann)).enabled)
        assertTrue(b.press(b.off(bo)).enabled)
        assertFalse(b.press(b.off(cy)).enabled, "an owner")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.VAULT_OFFER_OWNERSHIP).shown(), b.press(b.off(ann)).label.shown())

        b.api.busy = true
        b.seen()
        assertFalse(b.press(b.off(ann)).enabled, "busy")
        b.api.busy = false
        b.seen()

        val gate = b.api.hold()
        b.tap(b.unlist(gone))
        assertEquals(1, b.api.removed.size)
        assertFalse(b.press(b.off(ann)).enabled, "an ask awaited")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        assertTrue(b.press(b.off(ann)).enabled)

        b.put(a, ann, gone, bo, manage = false)
        assertEquals(emptyList(), b.mine().filter { it.contains(".offer.") }, "not manageable")
        assertEquals(emptyList(), b.api.offered)
        b.crashes.none()
    }

    /** Attack: a press that asks the engine, a question without its parts, two questions open at once. */
    @Test
    fun thePressOpensTheQuestionInItsPlaceAndOnlyOneQuestionStands() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        b.ready(ann, bo)
        b.tap(b.off(ann))
        assertEquals(emptyList(), b.api.offered)
        assertEquals(emptyList(), b.api.asked())
        assertEquals(
            listOf(M_TITLE, LIST, b.role(ann), b.rem(ann), b.role(bo), b.rem(bo), b.off(bo), b.off(ann), b.body(ann), b.yes(ann), b.cancel(ann), M + "add", M_CLOSE),
            b.mine(),
        )
        val q = b.ask(b.off(ann))
        assertTrue(q.over && !q.sheet, "drawn over the page as the system's alert")
        assertEquals(titleWith("Ann", "Team"), q.question.shown())
        val line = assertIs<IphoneRow.Line>(q.body.single())
        assertEquals(b.body(ann), line.id)
        assertEquals(IphoneApproved.OWNERSHIP_OFFER_BODY, line.text.shown())
        assertEquals(b.yes(ann), q.yes.id)
        assertEquals(b.cancel(ann), q.no.id)
        assertEquals(IphoneApproved.OWNERSHIP_OFFER_ASK.replace("{0}", "Ann"), q.yes.label.shown())
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), q.no.label.shown())

        // Another member's press moves it.
        b.tap(b.off(bo))
        assertIs<IphoneRow.Press>(b.row(b.off(ann)))
        assertEquals(titleWith("Bo", "Team"), b.ask(b.off(bo)).question.shown())
        assertEquals(b.actions.memberNumber(bo), b.actions.ownershipOfferAsked)

        // The role question closes it, and it closes that one.
        b.tap(b.role(ann))
        assertNull(b.actions.ownershipOfferAsked)
        assertNotNull(b.actions.roleChangeAsked)
        b.tap(b.off(bo))
        assertNull(b.actions.roleChangeAsked)
        assertEquals(b.actions.memberNumber(bo), b.actions.ownershipOfferAsked)

        // The removal's question closes it, and it closes that one.
        b.tap(b.rem(ann))
        assertNull(b.actions.ownershipOfferAsked)
        assertNotNull(b.actions.memberRemoveAsked)
        b.tap(b.off(bo))
        assertNull(b.actions.memberRemoveAsked)
        assertEquals(b.actions.memberNumber(bo), b.actions.ownershipOfferAsked)

        // The question before a removal from this device closes it, and it closes that one.
        b.tap(remove(VAULT_A))
        assertNull(b.actions.ownershipOfferAsked)
        assertEquals(VAULT_A, b.actions.removeAsked)
        b.tap(b.off(bo))
        assertNull(b.actions.removeAsked)

        // The question before a copy closes it, and it closes that one.
        b.tap(copy(VAULT_B))
        assertEquals(VAULT_B, b.actions.saveElsewhereAsked)
        assertNull(b.actions.ownershipOfferAsked)
        b.tap(b.off(ann))
        assertNull(b.actions.saveElsewhereAsked)
        assertEquals(listOf(b.off(ann)), b.all().filterIsInstance<IphoneRow.Ask>().map { it.id })
        assertEquals(emptyList(), b.api.offered)
        assertEquals(emptyList(), b.api.removed)
        assertEquals(emptyList(), b.api.asked())
        b.crashes.none()
    }

    /** Attack: a double tap through the hold, a second yes while one is awaited, a kept tap, a direct call. */
    @Test
    fun theYesWaitsForTheHoldAndAsksOnceWithTheStandingRow() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        b.ready(ann, bo)
        val yes = b.opened(ann)
        b.tap(yes)
        assertEquals(emptyList(), b.api.offered, "inside the hold")
        assertNotNull(b.actions.ownershipOfferAsked, "still open")
        b.now += HOLD - 1
        b.tap(yes)
        assertEquals(emptyList(), b.api.offered)
        assertNotNull(b.actions.ownershipOfferAsked, "still open")
        b.now += 1
        val gate = b.api.hold()
        b.tap(yes)
        assertEquals(1, b.api.offered.size)
        assertSame(ann, b.api.offered[0])
        assertNull(b.actions.ownershipOfferAsked, "closed at its yes")

        // While it is awaited: a second yes, another press, a kept tap and a direct call ask nothing.
        val number = b.actions.memberNumber(ann)
        val keptBo = b.press(b.off(bo))
        b.tap(yes)
        b.tap(keptBo)
        b.actions.makeOwner(b.actions.memberNumber(bo))
        b.actions.makeOwner(number)
        b.actions.confirmOwnershipOffer(number) {}
        b.seen()
        assertEquals(1, b.api.offered.size)
        assertNull(b.actions.ownershipOfferAsked)
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.api.gate = null

        // After an answer the next asks again.
        b.opened(ann)
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(2, b.api.offered.size)

        // After a fault the next asks again.
        b.api.fault = true
        b.opened(bo)
        b.now += HOLD
        b.tap(b.yes(bo))
        assertEquals(3, b.api.offered.size)
        assertSame(bo, b.api.offered[2])
        b.opened(ann)
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(4, b.api.offered.size)

        // After a lock and with a new content the next asks again.
        val held = b.api.hold()
        b.opened(ann)
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(5, b.api.offered.size)
        b.lock()
        b.unlock()
        b.ready(ann, bo)
        b.api.gate = null
        b.opened(ann)
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(6, b.api.offered.size)
        held.complete(VaultActionResult.DONE)
        b.seen()
        assertEquals(emptyList(), b.api.removed)
        assertEquals(emptyList(), b.api.asked())
    }

    /** Attack: a direct yes on a question still open and past its hold, while another ask of the page is awaited or the engine is busy. */
    @Test
    fun anOpenQuestionsYesAsksNothingWhileAnAskIsAwaitedOrBusy() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val gone = person("gone", "Gone", gone = true)
        b.ready(ann, gone)
        b.opened(ann)
        b.now += HOLD
        val number = b.actions.memberNumber(ann)
        val gate = b.api.hold()
        b.tap(b.unlist(gone))
        assertEquals(1, b.api.removed.size, "the bed: another ask awaited")
        assertEquals(number, b.actions.ownershipOfferAsked, "the bed: still open")
        b.actions.confirmOwnershipOffer(number) {}
        b.seen()
        assertEquals(emptyList(), b.api.offered, "an ask awaited")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.api.gate = null

        b.opened(ann)
        b.now += HOLD
        b.api.busy = true
        b.seen()
        assertEquals(number, b.actions.ownershipOfferAsked, "the bed: still open")
        b.actions.confirmOwnershipOffer(number) {}
        b.seen()
        assertEquals(emptyList(), b.api.offered, "busy")
        assertEquals(emptyList(), b.api.asked())
    }

    /** Attack: a kept press or yes meaning another member, or an owner, after the list changed. */
    @Test
    fun aKeptTapMeansItsOwnMemberOrNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        val cy = person("cy", "Cy")
        val a = b.ready(ann, bo, cy)

        // Another order: the kept press of Bo still opens Bo's question.
        val keptBo = b.press(b.off(bo))
        b.put(a, cy, bo, ann)
        b.tap(keptBo)
        assertEquals(b.actions.memberNumber(bo), b.actions.ownershipOfferAsked)
        val keptYes = b.ask(b.off(bo)).yes

        // The member above went: Bo is still Bo, and the standing row is the one asked with.
        val bo2 = person("bo", "Bo")
        b.put(a, bo2, cy)
        b.now += HOLD
        b.tap(keptYes)
        assertEquals(1, b.api.offered.size)
        assertSame(bo2, b.api.offered[0])

        // A new member first; the member gone and back is not the kept press's member any more.
        val dee = person("dee", "Dee")
        b.put(a, dee, ann, bo, cy)
        val keptAnn = b.press(b.off(ann))
        b.put(a, dee, bo, cy)
        b.ids()
        b.put(a, dee, ann, bo, cy)
        b.tap(keptAnn)
        assertNull(b.actions.ownershipOfferAsked, "a number forgotten while the member was gone")
        val annYes = b.opened(ann)
        b.put(a, dee, bo, cy)
        b.put(a, dee, ann, bo, cy)
        b.now += HOLD
        b.tap(annYes)
        assertEquals(1, b.api.offered.size, "the question closed when the member went")

        // The member meanwhile an owner: the kept yes asks nothing and the question closes.
        val cyYes = b.opened(cy)
        b.put(a, dee, ann, bo, person("cy", "Cy", RoleInVault.OWNER))
        b.now += HOLD
        b.tap(cyYes)
        assertEquals(1, b.api.offered.size, "an owner meanwhile")
        assertNull(b.actions.ownershipOfferAsked)

        // The list no longer manageable: the kept yes and the kept press ask nothing.
        b.put(a, dee, ann, bo, cy)
        val deeYes = b.opened(dee)
        val keptAnn2 = b.press(b.off(ann))
        b.put(a, dee, ann, bo, cy, manage = false)
        b.now += HOLD
        b.tap(deeYes)
        b.tap(keptAnn2)
        assertEquals(1, b.api.offered.size, "not manageable")
        assertNull(b.actions.ownershipOfferAsked)
        assertEquals(emptyList(), b.api.removed)
        assertEquals(emptyList(), b.api.asked())
        b.crashes.none()
    }

    /** Attack: a question, or its hold, that outlives Cancel, Close, the way back, a lock, the member, or a cover. */
    @Test
    fun theQuestionClosesAndAKeptYesThenAsksNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        var a = b.ready(ann, bo)
        fun none(why: String, kept: IphoneRow.Press) {
            assertNull(b.actions.ownershipOfferAsked, why)
            b.now += HOLD * 2
            kept.tap.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.offered, why)
        }

        var kept = b.opened(ann)
        b.tap(b.cancel(ann))
        none("cancel", kept)

        kept = b.opened(ann)
        b.tap(M_CLOSE)
        none("close", kept)
        b.put(a, ann, bo)

        kept = b.opened(ann)
        b.back()
        none("the way back", kept)
        b.open()
        b.put(a, ann, bo)

        kept = b.opened(ann)
        b.lock()
        b.unlock()
        a = b.ready(ann, bo)
        none("a lock", kept)

        kept = b.opened(ann)
        b.put(a, bo)
        b.put(a, ann, bo)
        none("the member went", kept)

        kept = b.opened(ann)
        b.actions.openSettings()
        b.seen()
        b.actions.closeSettings()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the page again")
        none("a cover", kept)
        assertEquals(emptyList(), b.api.asked())
        b.crashes.none()
    }

    /** Attack: a cover opened and taken away with no snapshot seen between, after which a kept yes still asks. */
    @Test
    fun aCoverWithNoSnapshotBetweenClosesTheQuestion() {
        val covers = listOf<Triple<String, (IphoneActions) -> Unit, (IphoneActions) -> Unit>>(
            Triple("settings", { it.openSettings() }, { it.closeSettings() }),
            Triple("health", { it.openHealth() }, { it.closeHealth() }),
            Triple("import", { it.openImportSource() }, { it.closeImportSource() }),
        )
        val opened = ArrayList<String>()
        var bounded = 0
        for ((name, open, close) in covers) {
            bounded += 1
            assertTrue(bounded <= 3, "the loop's bound")
            val b = Bed()
            val ann = person("ann", "Ann")
            b.ready(ann)
            val yes = b.opened(ann)
            open(b.actions)
            if (!b.actions.sharingCreateFree) opened += name
            close(b.actions)
            b.now += HOLD * 3
            yes.tap.press(emptyMap())
            assertEquals(emptyList(), b.api.offered, "kept yes after $name")
            assertNull(b.actions.ownershipOfferAsked, "question after $name")
            b.crashes.none()
        }
        assertEquals(listOf("settings", "health", "import"), opened, "covers that really opened")
    }

    /** Attack: an item's page, an item's editor or the Trash over the page and taken away with no snapshot seen between. */
    @Test
    fun anItemOrTheTrashOverThePageWithNoSnapshotBetweenClosesTheQuestion() {
        val covers = listOf<Triple<String, (IphoneActions, String) -> Unit, (IphoneActions) -> Unit>>(
            Triple("item", { x, id -> x.openItem(id) }, { it.closeItem() }),
            Triple("editor", { x, id ->
                x.openItem(id)
                x.openItemEditor(id)
            }, { it.closeItem() }),
            Triple("trash", { x, _ -> x.openTrash {} }, { it.closeTrash() }),
        )
        val opened = ArrayList<String>()
        var bounded = 0
        for ((name, open, close) in covers) {
            bounded += 1
            assertTrue(bounded <= 3, "the loop's bound")
            val b = Bed()
            val content = assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open")
            content.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            b.seen()
            val id = content.state.items.single().itemId
            val ann = person("ann", "Ann")
            b.ready(ann)
            val yes = b.opened(ann)
            open(b.actions, id)
            if (!b.actions.sharingCreateFree) opened += name
            assertEquals(name, opened.lastOrNull(), "the bed: $name covers the page")
            close(b.actions)
            b.now += HOLD * 3
            yes.tap.press(emptyMap())
            assertEquals(emptyList(), b.api.offered, "kept yes after $name")
            assertNull(b.actions.ownershipOfferAsked, "question after $name")
            b.crashes.none()
        }
        assertEquals(listOf("item", "editor", "trash"), opened, "covers that really opened")
    }

    /** Attack: a press or a yes kept from one vault's list tapped while the same person stands in another vault's list. */
    @Test
    fun theSamePersonInAnotherVaultsListIsNotTheKeptMember() {
        var bounded = 0
        for (between in listOf(false, true)) {
            bounded += 1
            assertTrue(bounded <= 2, "the loop's bound")
            val b = Bed()
            val annA = person("ann", "Ann")
            val annB = person("ann", "Ann", vaultId = VAULT_B)
            b.ready(annA)
            val kept = b.press(b.off(annA))
            b.tap(kept)
            val yes = b.ask(b.off(annA)).yes
            b.api.members = MembersScreen(vault(VAULT_B), listOf(annB), false, true)
            if (between) b.seen()
            b.now += HOLD * 2
            yes.tap.press(emptyMap())
            kept.tap.press(emptyMap())
            b.now += HOLD * 2
            yes.tap.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.offered, "a snapshot between: $between")
            assertNull(b.actions.ownershipOfferAsked, "a snapshot between: $between")
            assertFalse(b.off(annA) == b.off(annB), "numbers differ across vaults")
            b.crashes.none()
        }
    }

    /** Attack: the member the question stands for deleted by the operator meanwhile, then a kept yes. */
    @Test
    fun aMemberDeletedUnderTheQuestionGetsNoOfferFromAKeptYes() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        val a = b.ready(ann, bo)
        val yes = b.opened(ann)
        b.put(a, person("ann", "Ann", gone = true), bo)
        b.now += HOLD * 2
        b.tap(yes)
        assertEquals(emptyList(), b.api.offered, "deleted meanwhile")
        assertNull(b.actions.ownershipOfferAsked)
        assertEquals(emptyList(), b.api.asked())
        b.crashes.none()
    }

    /** Attack: a direct call with no question, a number never given, this account's, an owner's, or no page; another road. */
    @Test
    fun aDirectCallAsksNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val cy = person("cy", "Cy", RoleInVault.OWNER)
        val me = you()
        val a = b.ready(ann, cy, me)
        b.now += HOLD * 2
        val na = b.actions.memberNumber(ann)
        val nc = b.actions.memberNumber(cy)
        b.actions.confirmOwnershipOffer(na) {}
        var bounded = 0
        for (n in listOf(0L, -1L, Long.MIN_VALUE, maxOf(na, nc) + 1000)) {
            bounded += 1
            assertTrue(bounded <= 4, "the loop's bound")
            b.actions.makeOwner(n)
            b.actions.confirmOwnershipOffer(n) {}
            b.actions.cancelOwnershipOffer(n)
        }
        b.actions.makeOwner(b.actions.memberNumber(me))
        b.actions.makeOwner(nc)
        b.now += HOLD * 2
        b.actions.confirmOwnershipOffer(b.actions.memberNumber(me)) {}
        b.actions.confirmOwnershipOffer(nc) {}
        b.seen()
        assertNull(b.actions.ownershipOfferAsked)
        assertEquals(emptyList(), b.api.offered)

        // Covered, busy, the list closed, the page not drawn.
        b.actions.openSettings()
        b.seen()
        b.actions.makeOwner(na)
        assertNull(b.actions.ownershipOfferAsked, "covered")
        b.actions.closeSettings()
        b.seen()
        b.api.busy = true
        b.seen()
        b.actions.makeOwner(na)
        assertNull(b.actions.ownershipOfferAsked, "busy")
        b.api.busy = false
        b.seen()
        b.tap(M_CLOSE)
        b.actions.makeOwner(na)
        assertNull(b.actions.ownershipOfferAsked, "the list closed")
        b.put(a, ann, cy, me)
        b.back()
        b.actions.makeOwner(na)
        b.now += HOLD * 2
        b.actions.confirmOwnershipOffer(na) {}
        b.seen()
        assertNull(b.actions.ownershipOfferAsked, "no page")
        assertEquals(emptyList(), b.api.offered)
        assertEquals(emptyList(), b.api.removed, "no other road")
        assertEquals(emptyList(), b.api.asked(), "no other road")
        b.crashes.none()
    }

    /** Attack: a hostile name leaving its slot or reaching an id; a foreign or doubled id with many members; a call with no fault row. */
    @Test
    fun namesStayInTheirSlotsAndEveryIdIsTheListsAndStandsOnce() {
        for (call in listOf("actions.makeOwner", "actions.confirmOwnershipOffer", "actions.cancelOwnershipOffer", "actions.ownershipOfferAsked")) {
            assertEquals(1, faultRows.count { it.name == call }, call)
        }
        val breakLine = Char(10).toString()
        val turn = Char(0x202E).toString()
        val likeTitle = titleWith("Bo", "Other")
        val likeYes = IphoneApproved.OWNERSHIP_OFFER_ASK.replace("{0}", "Bo")
        val names = listOf(
            "Ann" + breakLine + "x" + turn + "y",
            "“Ann”" + likeTitle,
            likeYes,
        )
        val vaultName = "V" + breakLine + "”? " + turn + likeYes
        var bounded = 0
        for (name in names) {
            bounded += 1
            assertTrue(bounded <= 3, "the loop's bound")
            val b = Bed()
            val evil = person("evil", name)
            b.ready(evil, vaultName = vaultName)
            b.tap(b.off(evil))
            val q = b.ask(b.off(evil))
            val title = q.question.shown()
            assertEquals(titleWith(ItemText.label(name), ItemText.label(vaultName)), title, name)
            assertFalse(title.contains(breakLine), name)
            assertFalse(title.contains(turn), name)
            assertEquals(IphoneApproved.OWNERSHIP_OFFER_ASK.replace("{0}", ItemText.label(name)), q.yes.label.shown(), name)
            assertFalse(q.yes.label.shown().contains(breakLine), name)
            for (id in b.ids()) {
                assertFalse(id.contains("uid-"), id)
                assertFalse(id.contains("Ann") || id.contains("Bo") || id.contains(breakLine) || id.contains(turn), id)
            }
            assertEquals(emptyList(), b.api.offered)
            b.crashes.none()
        }

        val b = Bed()
        val fifty = (0 until 50).map { person("f$it", "Same", role = if (it % 9 == 4) RoleInVault.OWNER else RoleInVault.READER, gone = it % 7 == 3) }
        b.ready(*fifty.toTypedArray())
        b.tap(b.off(fifty[8]))
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice")
        val offers = ids.filter { it.contains(".offer.") }
        val gone = fifty.count { it.deletedByOperator }
        assertEquals(50 - gone + 3, offers.size, "the presses, the body, the yes and the cancel")
        assertTrue(offers.all { it.startsWith(M) }, "$offers")
        assertEquals(emptyList(), b.api.offered)
        b.crashes.none()
    }
}
