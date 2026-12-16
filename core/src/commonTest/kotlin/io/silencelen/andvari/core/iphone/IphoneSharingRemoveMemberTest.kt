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

class IphoneSharingRemoveMemberTest {
    /**
     * The fake, whose snapshot can say busy and carries the case's own shared vaults and members screen, and whose shared
     * vaults record every removal of a member (answering at once, when a case lets it, or with a fault) and every other
     * ask a press of the members could reach.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        val removed = ArrayList<MemberRow>()
        val other = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var fault = false

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                removed += member
                if (fault) {
                    fault = false
                    throw IllegalStateException("fault")
                }
                return gate?.await() ?: VaultActionResult.DONE
            }

            override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
                other += "role"
                return VaultActionResult.DONE
            }

            override suspend fun offerOwnership(member: MemberRow): VaultActionResult {
                other += "offer"
                return VaultActionResult.DONE
            }

            override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
                other += "add"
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

        /** What reached the engine other than a removal, leaving out the list's own open and close. */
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
        fun yes(who: MemberRow): String = rem(who) + ".yes"
        fun cancel(who: MemberRow): String = rem(who) + ".cancel"
        fun moveAll(who: MemberRow): String = rem(who) + ".moveEverything"
        fun unlist(who: MemberRow): String = M + "unlist." + actions.memberNumber(who)

        /** The page with vault A open and its members [who] listed, manageable unless [manage] says otherwise. */
        fun ready(vararg who: MemberRow, manage: Boolean = true): SharedVaultRow {
            open()
            val a = vault(VAULT_A)
            stand(a, warned(VAULT_B))
            put(a, *who, manage = manage)
            return a
        }

        /** The question before a removal of [who] opened by its press; its yes. */
        fun opened(who: MemberRow): IphoneRow.Press {
            tap(rem(who))
            assertEquals(actions.memberNumber(who), actions.memberRemoveAsked)
            return ask(rem(who)).yes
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

        /** The entry of [who] in the members' row of entries of [list]. */
        fun entryOf(list: IphoneRowList, who: MemberRow, actions: IphoneActions): IphoneEntry =
            rowsWithMenus(list).filterIsInstance<IphoneRow.Many>().single { it.id == LIST }.entries.single { it.id == actions.memberNumber(who).toString() }

        /** The ids of the entries of the members' row of entries of [list] that are a member's number. */
        fun numbers(list: IphoneRowList): List<String> =
            rowsWithMenus(list).filterIsInstance<IphoneRow.Many>().filter { it.id == LIST }.flatMap { m -> m.entries.map { it.id } }.filter { id -> id.isNotEmpty() && id.all { it.isDigit() } }
        fun copy(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "copyItems")
        fun remove(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "removeFromDevice")

        fun person(user: String, name: String, role: RoleInVault = RoleInVault.READER, gone: Boolean = false, vaultId: String = VAULT_A) =
            MemberRow(vaultId, "uid-$user", PersonName.Contact(name), role, gone)

        fun you() = MemberRow(VAULT_A, "uid-you", PersonName.You(), RoleInVault.OWNER, false)

        fun vault(vaultId: String, role: RoleInVault? = RoleInVault.OWNER, log: VaultLogState = VaultLogState.VERIFIED) = SharedVaultRow(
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
            writable = true,
            canSaveElsewhere = true,
            canRemoveFromDevice = true,
            deleted = false,
        )

        fun warned(vaultId: String) = vault(vaultId, log = VaultLogState.FROZEN)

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

    /** Attack: a press for this account, a deleted member or an unmanaged list; an owner's press drawn off; a misplaced unlist. */
    @Test
    fun thePressesStandUnderAndroidsConditionsOnly() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val gone = person("gone", "Gone", gone = true)
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        val cy = person("cy", "Cy", RoleInVault.OWNER)
        val twin = person("ann", "Ann again", RoleInVault.WRITER)
        val a = b.ready(ann, you(), gone, bo, cy, twin)
        assertEquals(
            listOf(
                M_TITLE, LIST, b.role(ann), b.rem(ann), M + "offer." + b.actions.memberNumber(ann), b.unlist(gone), b.role(bo), b.rem(bo), M + "offer." + b.actions.memberNumber(bo),
                b.role(cy), b.rem(cy), M + "offer." + b.actions.memberNumber(cy), M + "add", M_CLOSE,
            ),
            b.mine(),
        )
        val drawn = b.drawn()
        assertEquals(6, assertIs<IphoneRow.Many>(b.row(LIST, drawn)).entries.size, "one entry per member row, this account's and the twin's too")
        assertEquals(listOf(b.unlist(gone)), entryOf(drawn, gone, b.actions).menu.map { it.id }, "a deleted member's menu")
        assertEquals(emptyList(), entryOf(drawn, you(), b.actions).menu, "this account's entry has no menu")
        for (p in listOf(b.rem(ann), b.rem(bo), b.rem(cy), b.unlist(gone))) {
            assertTrue(b.press(p).enabled, p)
            assertEquals(IphonePressStyle.DANGER, b.press(p).style, p)
        }
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.VAULT_REMOVE_MEMBER).shown(), b.press(b.rem(ann)).label.shown())
        assertEquals(IphoneText.of(CopyKey.REMOVE_FROM_THE_LIST).shown(), b.press(b.unlist(gone)).label.shown())

        b.api.busy = true
        b.seen()
        assertFalse(b.press(b.rem(ann)).enabled, "busy")
        assertFalse(b.press(b.unlist(gone)).enabled, "busy")
        b.api.busy = false
        b.seen()

        val gate = b.api.hold()
        b.tap(b.unlist(gone))
        assertEquals(1, b.api.removed.size)
        assertFalse(b.press(b.rem(ann)).enabled, "an ask awaited")
        assertFalse(b.press(b.unlist(gone)).enabled, "an ask awaited")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        assertTrue(b.press(b.rem(ann)).enabled)

        b.put(a, ann, gone, bo, manage = false)
        assertEquals(listOf(M_TITLE, LIST, b.unlist(gone), M_CLOSE), b.mine(), "not manageable")
        b.crashes.none()
    }

    /** Attack: a press that asks the engine, a question without the warning, two questions open at once. */
    @Test
    fun thePressOpensTheQuestionInItsPlaceAndOnlyOneQuestionStands() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        b.ready(ann, bo)
        b.tap(b.rem(ann))
        assertEquals(emptyList(), b.api.removed)
        assertEquals(emptyList(), b.api.asked())
        assertEquals(
            listOf(M_TITLE, LIST, b.role(ann), M + "offer." + b.actions.memberNumber(ann), b.role(bo), b.rem(bo), M + "offer." + b.actions.memberNumber(bo), b.rem(ann), b.rem(ann) + ".warning", b.moveAll(ann), b.yes(ann), b.cancel(ann), M + "add", M_CLOSE),
            b.mine(),
        )
        val q = b.ask(b.rem(ann))
        assertTrue(q.over && !q.sheet, "drawn over the page as the system's alert")
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_REMOVE_MEMBER_ASK, IphoneSharingRows.personLine(ann.who)).shown(), q.question.shown())
        assertEquals(IphoneText.of(CopyKey.REMOVE_MEMBER_WARNING).shown(), assertIs<IphoneRow.Line>(q.body.first()).text.shown())
        assertEquals(2, q.body.size)
        val more = assertIs<IphoneRow.Press>(q.body.last())
        assertEquals(IphonePressStyle.QUIET, more.style)
        assertEquals(IphoneText.of(CopyKey.MOVE_EVERYTHING).shown(), more.label.shown())
        assertEquals(b.yes(ann), q.yes.id)
        assertEquals(b.cancel(ann), q.no.id)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.VAULT_REMOVE_MEMBER).shown(), q.yes.label.shown())
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), q.no.label.shown())

        // Another member's press moves it.
        b.tap(b.rem(bo))
        assertIs<IphoneRow.Press>(b.row(b.rem(ann)))
        b.ask(b.rem(bo))
        assertEquals(b.actions.memberNumber(bo), b.actions.memberRemoveAsked)

        // The role question closes it, and it closes that one.
        b.tap(b.role(ann))
        assertNull(b.actions.memberRemoveAsked)
        assertNotNull(b.actions.roleChangeAsked)
        b.tap(b.rem(bo))
        assertNull(b.actions.roleChangeAsked)
        assertEquals(b.actions.memberNumber(bo), b.actions.memberRemoveAsked)

        // The question before a removal from this device closes it, and it closes that one.
        b.tap(remove(VAULT_A))
        assertNull(b.actions.memberRemoveAsked)
        assertEquals(VAULT_A, b.actions.removeAsked)
        b.tap(b.rem(bo))
        assertNull(b.actions.removeAsked)

        // The question before a copy closes it, and it closes that one.
        b.tap(copy(VAULT_B))
        assertEquals(VAULT_B, b.actions.saveElsewhereAsked)
        assertNull(b.actions.memberRemoveAsked)
        b.tap(b.rem(ann))
        assertNull(b.actions.saveElsewhereAsked)
        assertEquals(listOf(b.rem(ann)), b.all().filterIsInstance<IphoneRow.Ask>().map { it.id })
        assertEquals(emptyList(), b.api.removed)
        assertEquals(emptyList(), b.api.asked())
        b.crashes.none()
    }

    /** Attack: a question that names nobody, or names the person otherwise than their own line does, or fills a name twice. */
    @Test
    fun theQuestionNamesThePersonAsTheirMemberLineDoes() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val brace = person("brace", "{0} and {1} {{x}} }{")
        val checked = MemberRow(VAULT_A, "uid-srv", PersonName.Unverified("srv-k9"), RoleInVault.READER, false)
        val unknown = MemberRow(VAULT_A, "uid-unknown", PersonName.Unverified(null), RoleInVault.WRITER, false)
        b.ready(ann, brace, checked, unknown)
        for ((place, m) in listOf(ann, brace, checked, unknown).withIndex()) {
            val line = IphoneSharingRows.personLine(m.who)
            val own = assertIs<IphoneRow.Many>(b.row(LIST), "the members' entries").entries[place].title.shown()
            assertEquals(line, own, "the member entry names them: $own")
            b.tap(b.rem(m))
            val q = b.ask(b.rem(m)).question
            assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_REMOVE_MEMBER_ASK, line).shown(), q.shown(), "the question for $line")
            assertTrue(q.shown().contains(line), "the name stands as it is, filled once: ${q.shown()}")
        }
        b.crashes.none()
    }

    /** Attack: the warning left as the question, or drawn after the press, or in another look, or the press Move everything lost. */
    @Test
    fun theWarningStandsAsAPlainLineUnderTheQuestionBeforeMoveEverything() {
        val b = Bed()
        val ann = person("ann", "Ann")
        b.ready(ann)
        b.tap(b.rem(ann))
        val q = b.ask(b.rem(ann))
        assertEquals(2, q.body.size, "the body")
        val warning = assertIs<IphoneRow.Line>(q.body[0])
        assertEquals(b.rem(ann) + ".warning", warning.id)
        assertEquals(IphoneLineLook.PLAIN, warning.look)
        assertEquals(IphoneText.of(CopyKey.REMOVE_MEMBER_WARNING).shown(), warning.text.shown())
        val more = assertIs<IphoneRow.Press>(q.body[1])
        assertEquals(b.moveAll(ann), more.id)
        assertEquals(IphonePressStyle.QUIET, more.style)
        assertEquals(IphoneText.of(CopyKey.MOVE_EVERYTHING).shown(), more.label.shown())
        assertTrue(q.question.shown() != warning.text.shown(), "the question is not the warning")
        b.crashes.none()
    }

    /** Attack: the yes, the cancel or Move everything changed in id, style, state or call when the words moved. */
    @Test
    fun theYesTheCancelAndMoveEverythingStandAndActAsBefore() {
        val b = Bed()
        val ann = person("ann", "Ann")
        b.ready(ann)
        b.tap(b.rem(ann))
        val q = b.ask(b.rem(ann))
        val more = assertIs<IphoneRow.Press>(q.body.last())
        assertEquals(listOf(b.yes(ann), b.cancel(ann), b.moveAll(ann)), listOf(q.yes.id, q.no.id, more.id))
        assertEquals(listOf(IphonePressStyle.DANGER, IphonePressStyle.QUIET, IphonePressStyle.QUIET), listOf(q.yes.style, q.no.style, more.style))
        assertEquals(listOf(true, true, true), listOf(q.yes.enabled, q.no.enabled, more.enabled))
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.VAULT_REMOVE_MEMBER).shown(), q.yes.label.shown())
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), q.no.label.shown())

        b.tap(q.no)
        assertNull(b.actions.memberRemoveAsked, "the cancel closes it")
        assertEquals(emptyList(), b.api.removed)

        b.tap(b.rem(ann))
        b.tap(b.press(b.moveAll(ann)))
        assertNull(b.actions.memberRemoveAsked, "Move everything closes it")
        assertEquals(emptyList(), b.api.removed, "and removes nobody")

        b.tap(b.rem(ann))
        b.now += HOLD
        b.tap(b.press(b.yes(ann)))
        assertEquals(1, b.api.removed.size, "the yes removes")
        assertSame(ann, b.api.removed[0])
        b.crashes.none()
    }

    /** Attack: a double tap through the hold, a second yes while one is awaited, a kept tap, a direct call. */
    @Test
    fun theYesWaitsForTheHoldAndAsksOnceWithTheStandingRow() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        val gone = person("gone", "Gone", gone = true)
        b.ready(ann, bo, gone)
        val yes = b.opened(ann)
        b.tap(yes)
        assertEquals(emptyList(), b.api.removed, "inside the hold")
        assertNotNull(b.actions.memberRemoveAsked, "still open")
        b.now += HOLD - 1
        b.tap(yes)
        assertEquals(emptyList(), b.api.removed)
        b.now += 1
        val gate = b.api.hold()
        b.tap(yes)
        assertEquals(1, b.api.removed.size)
        assertSame(ann, b.api.removed[0])
        assertNull(b.actions.memberRemoveAsked, "closed at its yes")

        // While it is awaited: a second yes, another press, a kept tap and a direct call ask nothing.
        val number = b.actions.memberNumber(ann)
        val keptUnlist = b.press(b.unlist(gone))
        b.tap(yes)
        b.tap(keptUnlist)
        b.actions.removeMember(b.actions.memberNumber(bo))
        b.actions.removeMember(number)
        b.actions.confirmRemoveMember(number) {}
        b.actions.unlistMember(b.actions.memberNumber(gone)) {}
        b.seen()
        assertEquals(1, b.api.removed.size)
        assertNull(b.actions.memberRemoveAsked)
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.api.gate = null

        // After an answer the next asks again.
        b.opened(ann)
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(2, b.api.removed.size)

        // After a fault the next asks again.
        b.api.fault = true
        b.opened(bo)
        b.now += HOLD
        b.tap(b.yes(bo))
        assertEquals(3, b.api.removed.size)
        assertSame(bo, b.api.removed[2])
        b.ids()
        b.now += HOLD
        b.tap(b.unlist(gone))
        assertEquals(4, b.api.removed.size)
        assertSame(gone, b.api.removed[3])

        // After a lock and with a new content the next asks again.
        val held = b.api.hold()
        b.opened(ann)
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(5, b.api.removed.size)
        b.lock()
        b.unlock()
        b.ready(ann, bo, gone)
        b.api.gate = null
        b.opened(ann)
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(6, b.api.removed.size)
        b.ids()
        b.now += HOLD
        b.tap(b.unlist(gone))
        assertEquals(7, b.api.removed.size)
        held.complete(VaultActionResult.DONE)
        b.seen()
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
        assertEquals(number, b.actions.memberRemoveAsked, "the bed: still open")
        b.actions.confirmRemoveMember(number) {}
        b.seen()
        assertEquals(1, b.api.removed.size, "an ask awaited")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.api.gate = null

        b.opened(ann)
        b.now += HOLD
        b.api.busy = true
        b.seen()
        assertEquals(number, b.actions.memberRemoveAsked, "the bed: still open")
        b.actions.confirmRemoveMember(number) {}
        b.seen()
        assertEquals(1, b.api.removed.size, "busy")
        assertEquals(emptyList(), b.api.asked())
    }

    /** Attack: a kept Remove, yes or unlist meaning another member after the list changed. */
    @Test
    fun aKeptTapMeansItsOwnMemberOrNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        val cy = person("cy", "Cy")
        val gone = person("gone", "Gone", gone = true)
        val a = b.ready(ann, bo, cy, gone)

        // Another order: the kept press of Bo still opens Bo's question; the kept unlist still means the deleted member.
        val keptBo = b.press(b.rem(bo))
        val keptGone = b.press(b.unlist(gone))
        val gone2 = person("gone", "Gone", gone = true)
        b.put(a, gone2, cy, bo, ann)
        b.tap(keptBo)
        assertEquals(b.actions.memberNumber(bo), b.actions.memberRemoveAsked)
        val keptYes = b.ask(b.rem(bo)).yes
        b.now += HOLD
        b.tap(keptGone)
        assertEquals(1, b.api.removed.size)
        assertSame(gone2, b.api.removed[0])

        // The member above went: Bo is still Bo.
        val bo2 = person("bo", "Bo")
        b.put(a, bo2, cy, gone2)
        b.now += HOLD
        b.tap(keptYes)
        assertEquals(2, b.api.removed.size)
        assertSame(bo2, b.api.removed[1])

        // A new member first; the member gone and back is not the kept press's member any more.
        val dee = person("dee", "Dee")
        b.put(a, dee, ann, bo, cy, gone)
        val keptAnn = b.press(b.rem(ann))
        val keptGone2 = b.press(b.unlist(gone))
        b.put(a, dee, bo, cy)
        b.ids()
        b.put(a, dee, ann, bo, cy, gone)
        b.tap(keptAnn)
        assertNull(b.actions.memberRemoveAsked, "a number forgotten while the member was gone")
        b.tap(keptGone2)
        assertEquals(2, b.api.removed.size, "a number forgotten while the member was gone")
        val annYes = b.opened(ann)
        b.put(a, dee, bo, cy, gone)
        b.put(a, dee, ann, bo, cy, gone)
        b.now += HOLD
        b.tap(annYes)
        assertEquals(2, b.api.removed.size, "the question closed when the member went")

        // A member deleted by the operator meanwhile: the kept yes asks nothing.
        val cyYes = b.opened(cy)
        b.put(a, dee, ann, bo, person("cy", "Cy", gone = true), gone)
        b.now += HOLD
        b.tap(cyYes)
        assertEquals(2, b.api.removed.size, "deleted meanwhile")
        assertNull(b.actions.memberRemoveAsked)

        // A deleted member no longer deleted: the kept unlist asks nothing.
        val keptGone3 = b.press(b.unlist(gone))
        b.put(a, dee, ann, bo, cy, person("gone", "Gone"))
        b.tap(keptGone3)
        assertEquals(2, b.api.removed.size, "no longer deleted")

        // The list no longer manageable: the kept yes and the kept press ask nothing.
        b.put(a, dee, ann, bo, cy, gone)
        val deeYes = b.opened(dee)
        val keptAnn2 = b.press(b.rem(ann))
        b.put(a, dee, ann, bo, cy, gone, manage = false)
        b.now += HOLD
        b.tap(deeYes)
        b.tap(keptAnn2)
        assertEquals(2, b.api.removed.size, "not manageable")
        assertNull(b.actions.memberRemoveAsked)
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
            assertNull(b.actions.memberRemoveAsked, why)
            b.now += HOLD * 2
            kept.tap.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.removed, why)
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
            assertEquals(emptyList(), b.api.removed, "kept yes after $name")
            assertNull(b.actions.memberRemoveAsked, "question after $name")
            b.crashes.none()
        }
        assertEquals(listOf("settings", "health", "import"), opened, "covers that really opened")
    }

    /** Attack: a direct call with no question, a number never given, this account's, a member not deleted, or no page. */
    @Test
    fun aDirectCallAsksNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val gone = person("gone", "Gone", gone = true)
        val me = you()
        val a = b.ready(ann, gone, me)
        b.now += HOLD * 2
        val na = b.actions.memberNumber(ann)
        val ng = b.actions.memberNumber(gone)
        b.actions.confirmRemoveMember(na) {}
        var bounded = 0
        for (n in listOf(0L, -1L, Long.MIN_VALUE, maxOf(na, ng) + 1000)) {
            bounded += 1
            assertTrue(bounded <= 4, "the loop's bound")
            b.actions.removeMember(n)
            b.actions.confirmRemoveMember(n) {}
            b.actions.cancelRemoveMember(n)
            b.actions.unlistMember(n) {}
        }
        b.actions.removeMember(b.actions.memberNumber(me))
        b.actions.removeMember(ng)
        b.now += HOLD * 2
        b.actions.confirmRemoveMember(b.actions.memberNumber(me)) {}
        b.actions.confirmRemoveMember(ng) {}
        b.actions.unlistMember(na) {}
        b.actions.unlistMember(b.actions.memberNumber(me)) {}
        b.seen()
        assertNull(b.actions.memberRemoveAsked)
        assertEquals(emptyList(), b.api.removed)

        // Covered, busy, the list closed, the page not drawn.
        b.actions.openSettings()
        b.seen()
        b.actions.removeMember(na)
        b.actions.unlistMember(ng) {}
        assertNull(b.actions.memberRemoveAsked, "covered")
        b.actions.closeSettings()
        b.seen()
        b.api.busy = true
        b.seen()
        b.actions.removeMember(na)
        b.actions.unlistMember(ng) {}
        assertNull(b.actions.memberRemoveAsked, "busy")
        b.api.busy = false
        b.seen()
        b.tap(M_CLOSE)
        b.actions.removeMember(na)
        b.actions.unlistMember(ng) {}
        assertNull(b.actions.memberRemoveAsked, "the list closed")
        b.put(a, ann, gone, me)
        b.back()
        b.actions.removeMember(na)
        b.now += HOLD * 2
        b.actions.confirmRemoveMember(na) {}
        b.actions.unlistMember(ng) {}
        b.seen()
        assertNull(b.actions.memberRemoveAsked, "no page")
        assertEquals(emptyList(), b.api.removed)
        assertEquals(emptyList(), b.api.asked(), "no other road")
        b.crashes.none()
    }

    /** Attack: a foreign or doubled id with many members, deleted ones among them, and a question open; a call with no fault row. */
    @Test
    fun everyIdIsTheListsAndStandsOnce() {
        for (call in listOf("actions.removeMember", "actions.confirmRemoveMember", "actions.cancelRemoveMember", "actions.memberRemoveAsked", "actions.unlistMember")) {
            assertEquals(1, faultRows.count { it.name == call }, call)
        }
        val b = Bed()
        val fifty = (0 until 50).map { person("f$it", "Same", gone = it % 7 == 3) }
        b.ready(*fifty.toTypedArray())
        b.tap(b.rem(fifty[8]))
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice")
        val removes = ids.filter { it.contains(".remove.") }
        val unlists = ids.filter { it.contains(".unlist.") }
        val gone = fifty.count { it.deletedByOperator }
        assertEquals(50 - gone + 4, removes.size, "the presses, the question, its line, the yes and the cancel")
        assertEquals(gone, unlists.size)
        assertTrue((removes + unlists).all { it.startsWith(M) }, "$removes $unlists")
        for (id in ids) assertFalse(id.contains("uid-"), "a user's id in an id: $id")
        assertEquals(emptyList(), b.api.removed)
        b.crashes.none()
    }

    /**
     * Attack: Remove from the list made to ask a question or to wait, or acting on another member: the dialog of the
     * member's menu, titled with the member, is its step, so one tap acts at once on the member as the list stands now.
     */
    @Test
    fun theUnlistPressActsAtOnceFromItsMembersMenu() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val gone = person("gone", "Gone", gone = true)
        val a = b.ready(ann, gone)
        val id = b.unlist(gone)
        val entry = entryOf(b.drawn(), gone, b.actions)
        assertEquals(IphoneSharingRows.personLine(gone.who), entry.menuTitle?.shown(), "the dialog is titled with the member")
        assertEquals(IphonePressStyle.DANGER, b.press(id).style)
        val standing = person("gone", "Gone", gone = true)
        b.put(a, ann, standing)
        b.tap(id)
        assertEquals(1, b.api.removed.size, "one tap, at once, with the clock never moved")
        assertSame(standing, b.api.removed[0], "the member as the list stands now")
        assertNull(b.actions.memberRemoveAsked, "no question")
        assertEquals(emptyList(), b.api.asked())
        b.crashes.none()
    }

    /** Attack: a member deleted under a kept Remove, the kept press then acting, or the member's new press asking a question. */
    @Test
    fun aMemberDeletedUnderAKeptRemoveTakesOnlyRemoveFromTheList() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        val a = b.ready(ann, bo)
        val keptRemove = b.press(b.rem(ann))
        val keptRole = b.press(b.role(ann))
        val annGone = person("ann", "Ann", gone = true)
        b.put(a, annGone, bo)
        // The deleted member's menu holds Remove from the list only: the kept presses of the menu before act on nothing.
        assertEquals(listOf(b.unlist(annGone)), entryOf(b.drawn(), annGone, b.actions).menu.map { it.id }, "the menu now")
        b.tap(keptRemove)
        b.tap(keptRole)
        b.now += HOLD * 2
        assertEquals(emptyList(), b.api.removed, "a kept press of the menu before")
        assertNull(b.actions.memberRemoveAsked, "no question from a kept press")
        assertNull(b.actions.roleChangeAsked, "no question from a kept press")
        // Remove from the list acts at once, on that member only.
        b.tap(b.unlist(annGone))
        assertEquals(1, b.api.removed.size, "at once")
        assertSame(annGone, b.api.removed[0])
        assertNull(b.actions.memberRemoveAsked, "no question")
        assertEquals(emptyList(), b.api.asked())
        b.crashes.none()
    }

    /** Attack: a kept Remove from the list acting for another member, for a member gone and back, or after a lock. */
    @Test
    fun theUnlistPressIsTheMembersOwnWhereverItStands() {
        val b = Bed()
        val gone = person("gone", "Gone", gone = true)
        val a = b.ready(person("ann", "Ann"), gone)
        // Every member number drawn in this model's life so far.
        val had = HashSet<String>(numbers(b.drawn()))
        val id = b.unlist(gone)
        val annGone = person("ann", "Ann", gone = true)
        val gone2 = person("gone", "Gone", gone = true)
        b.put(a, annGone, gone2)
        had += numbers(b.drawn())
        val annId = b.unlist(annGone)
        b.tap(id)
        assertEquals(1, b.api.removed.size, "the first member's own")
        assertSame(gone2, b.api.removed[0])
        b.tap(annId)
        assertEquals(2, b.api.removed.size, "the later member's own")
        assertSame(annGone, b.api.removed[1])

        // A number given once is never given to another member: no number drawn, no id of the members, holds it.
        fun unused(number: String, why: String) {
            val list = b.drawn()
            assertFalse(number in numbers(list), "$why: the number $number is given to nobody")
            assertTrue(b.mine(list).none { it.split('.').contains(number) }, "$why: no id carries the number $number")
        }

        // Gone from the list and back: the member who stays keeps its number; the member gone and back has a number no
        // member has had, and its old number is given to nobody; the newest press acts again, for that member.
        b.put(a, you(), gone, manage = false)
        had += numbers(b.drawn())
        val stays = b.actions.memberNumber(you())
        val old = b.actions.memberNumber(gone).toString()
        b.put(a, you(), manage = false)
        had += numbers(b.drawn())
        b.put(a, you(), gone, manage = false)
        assertEquals(stays, b.actions.memberNumber(you()), "the member who stays keeps its number")
        val returned = b.actions.memberNumber(gone).toString()
        assertFalse(returned in had, "gone and back: $returned is a number no member has had: $had")
        unused(old, "gone and back")
        b.tap(b.unlist(gone))
        assertEquals(3, b.api.removed.size, "gone and back")

        b.tap(M_CLOSE)
        b.put(a, you(), gone, manage = false)
        unused(old, "the list closed and opened again")
        b.tap(b.unlist(gone))
        assertEquals(4, b.api.removed.size, "the list closed and opened again")

        // A press kept from before a lock asks nothing; the page's own press after it acts.
        val kept = b.press(b.unlist(gone))
        b.lock()
        b.unlock()
        b.ready(you(), gone, manage = false)
        unused(old, "a lock and a new content")
        b.tap(kept)
        assertEquals(4, b.api.removed.size, "a press kept from before the lock")
        b.tap(b.unlist(gone))
        assertEquals(5, b.api.removed.size, "a lock and a new content")
        assertEquals(emptyList(), b.api.asked())
        b.crashes.none()
    }

    /** Attack: a direct call that acts for a member not deleted, or not standing, or that asks a question first. */
    @Test
    fun aDirectUnlistActsAtOnceOnlyForADeletedMemberStanding() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val gone = person("gone", "Gone", gone = true)
        val a = b.ready(ann, gone)
        val n = b.actions.memberNumber(gone)
        b.actions.unlistMember(b.actions.memberNumber(ann)) {}
        b.seen()
        assertEquals(emptyList(), b.api.removed, "not deleted")
        b.put(a, ann)
        b.actions.unlistMember(n) {}
        b.seen()
        assertEquals(emptyList(), b.api.removed, "not standing")
        b.put(a, ann, gone)
        b.actions.unlistMember(b.actions.memberNumber(gone)) {}
        b.seen()
        assertEquals(1, b.api.removed.size, "at once, with the clock never moved")
        assertSame(gone, b.api.removed[0])
        assertNull(b.actions.memberRemoveAsked, "no question")
        b.crashes.none()
    }
}
