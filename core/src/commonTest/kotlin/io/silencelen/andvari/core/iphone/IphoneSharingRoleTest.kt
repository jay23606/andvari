package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IphoneSharingRoleTest {
    /**
     * The fake, whose snapshot can say busy and carries the case's own shared vaults and members screen, and whose shared
     * vaults record every role change (answering at once, when a case lets it, or with a fault), every open and close of
     * the members, a copy and a removal from this device.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        val roles = ArrayList<Pair<MemberRow, MemberRole>>()
        val other = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var fault = false

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
                roles += member to role
                if (fault) {
                    fault = false
                    throw IllegalStateException("fault")
                }
                return gate?.await() ?: VaultActionResult.DONE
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
                other += "remove"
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

        /** The id of [who]'s press, by the number the page draws for them. */
        fun role(who: MemberRow): String = M + "role." + actions.memberNumber(who)
        fun yes(who: MemberRow): String = role(who) + ".yes"
        fun cancel(who: MemberRow): String = role(who) + ".cancel"
        fun rem(who: MemberRow): String = M + "remove." + actions.memberNumber(who)

        /** The page with vault A open and its members [who] listed, manageable. */
        fun ready(vararg who: MemberRow): SharedVaultRow {
            open()
            val a = vault(VAULT_A)
            stand(a, warned(VAULT_B))
            put(a, *who)
            return a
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
        fun copyAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "copyAsk")
        fun removeAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "removeAsk")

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

        fun askLine(name: String, next: RoleInVault): String =
            IphoneText.ph(IphonePlaceholder.ROLE_CHANGE_ASK, ItemText.label(name), IphoneSharingRows.roleWord(next)).shown()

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

    /** Attack: a press for this account, a deleted member, an unmanaged list or a doubled user; an owner's press that works. */
    @Test
    fun thePressStandsAfterEachMemberUnderAndroidsConditionOnly() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val gone = person("gone", "Gone", gone = true)
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        val cy = person("cy", "Cy", RoleInVault.OWNER)
        val twin = person("ann", "Ann again", RoleInVault.WRITER)
        val a = b.ready(ann, you(), gone, bo, cy, twin)
        assertEquals(
            listOf(M_TITLE, LIST, b.role(ann), b.rem(ann), M + "offer." + b.actions.memberNumber(ann), M + "unlist." + b.actions.memberNumber(gone), b.role(bo), b.rem(bo), M + "offer." + b.actions.memberNumber(bo), b.role(cy), b.rem(cy), M + "offer." + b.actions.memberNumber(cy), M + "add", M_CLOSE),
            b.mine(),
        )
        assertTrue(b.press(b.role(ann)).enabled)
        assertTrue(b.press(b.role(bo)).enabled)
        assertFalse(b.press(b.role(cy)).enabled, "an owner's press is drawn off")
        assertEquals(IphonePressStyle.QUIET, b.press(b.role(ann)).style, "a reader's press raises the role: not destructive")
        assertEquals(IphonePressStyle.DANGER, b.press(b.role(bo)).style, "a writer's press lowers the role: destructive")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.LINK_ROLE_SWITCH).shown(), b.press(b.role(ann)).label.shown())

        b.api.busy = true
        b.seen()
        assertFalse(b.press(b.role(ann)).enabled, "busy")
        b.api.busy = false
        b.seen()

        val gate = b.api.hold()
        b.tap(b.role(bo))
        b.now += HOLD * 2
        b.tap(b.yes(bo))
        assertEquals(1, b.api.roles.size)
        assertFalse(b.press(b.role(ann)).enabled, "an ask awaited")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        assertTrue(b.press(b.role(ann)).enabled)

        b.put(a, ann, bo, manage = false)
        assertEquals(emptyList(), b.mine().filter { it.contains(".role.") }, "not manageable")
        b.crashes.none()
    }

    /** Attack: a press that asks the engine, an ask about the wrong role, two questions open at once. */
    @Test
    fun aPressOpensTheQuestionInItsPlaceAndOnlyOneQuestionStands() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        b.ready(ann, bo)
        b.tap(b.role(ann))
        assertEquals(emptyList(), b.api.roles)
        assertEquals(emptyList(), b.api.other)
        assertEquals(listOf(M_TITLE, LIST, b.rem(ann), M + "offer." + b.actions.memberNumber(ann), b.role(bo), b.rem(bo), M + "offer." + b.actions.memberNumber(bo), b.role(ann), b.role(ann) + ".allows", b.yes(ann), b.cancel(ann), M + "add", M_CLOSE), b.mine())
        val q = b.ask(b.role(ann))
        assertTrue(q.over && !q.sheet, "drawn over the page as the system's alert")
        assertEquals(askLine("Ann", RoleInVault.WRITER), q.question.shown())
        assertEquals(listOf(IphoneText.ph(IphonePlaceholder.ROLE_WRITER_ALLOWS).shown()), q.body.map { assertIs<IphoneRow.Line>(it).text.shown() })
        assertEquals(IphoneLineLook.QUIET, assertIs<IphoneRow.Line>(q.body.single()).look)
        assertEquals(b.yes(ann), q.yes.id)
        assertEquals(b.cancel(ann), q.no.id)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.ROLE_CHANGE_CONFIRM).shown(), q.yes.label.shown())
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), q.no.label.shown())
        assertEquals(b.actions.memberNumber(ann) to MemberRole.WRITER, b.actions.roleChangeAsked)

        // Another member's press moves it: a writer is asked about reader.
        b.tap(b.role(bo))
        assertIs<IphoneRow.Press>(b.row(b.role(ann)))
        val q2 = b.ask(b.role(bo))
        assertEquals(askLine("Bo", RoleInVault.READER), q2.question.shown())
        assertEquals(listOf(IphoneText.ph(IphonePlaceholder.ROLE_READER_ALLOWS).shown()), q2.body.map { assertIs<IphoneRow.Line>(it).text.shown() })

        // The question before a removal closes it, and it closes that one.
        b.tap(remove(VAULT_A))
        assertNull(b.actions.roleChangeAsked)
        assertTrue(removeAsk(VAULT_A) in b.ids())
        b.tap(b.role(bo))
        assertNull(b.actions.removeAsked)
        assertFalse(removeAsk(VAULT_A) in b.ids())
        assertNotNull(b.actions.roleChangeAsked)

        // The question before a copy closes it, and it closes that one.
        b.tap(copy(VAULT_B))
        assertEquals(VAULT_B, b.actions.saveElsewhereAsked)
        assertNull(b.actions.roleChangeAsked)
        b.tap(b.role(ann))
        assertNull(b.actions.saveElsewhereAsked)
        assertFalse(copyAsk(VAULT_B) in b.ids())
        val asks = b.all().filterIsInstance<IphoneRow.Ask>()
        assertEquals(listOf(b.role(ann)), asks.map { it.id })
        assertEquals(emptyList(), b.api.roles)
        assertEquals(emptyList(), b.api.other)
        b.crashes.none()
    }

    /** Attack: a double tap through the hold, a second yes while one is awaited, a kept tap, a direct call. */
    @Test
    fun theYesWaitsForTheHoldAndAsksOnceWithTheStandingRow() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo", RoleInVault.WRITER)
        b.ready(ann, bo)
        b.tap(b.role(ann))
        val yes = b.ask(b.role(ann)).yes
        b.tap(yes)
        assertEquals(emptyList(), b.api.roles, "inside the hold")
        assertNotNull(b.actions.roleChangeAsked, "still open")
        b.now += HOLD - 1
        b.tap(yes)
        assertEquals(emptyList(), b.api.roles)
        b.now += 1
        val gate = b.api.hold()
        b.tap(yes)
        assertEquals(1, b.api.roles.size)
        assertSame(ann, b.api.roles[0].first)
        assertEquals(MemberRole.WRITER, b.api.roles[0].second)
        assertNull(b.actions.roleChangeAsked, "closed at its yes")

        // While it is awaited: a second yes, another press, a kept tap and a direct call ask nothing.
        val number = b.actions.memberNumber(ann)
        b.tap(yes)
        b.actions.changeRole(b.actions.memberNumber(bo))
        b.actions.changeRole(number)
        b.actions.confirmRoleChange(number) {}
        b.seen()
        assertEquals(1, b.api.roles.size)
        assertNull(b.actions.roleChangeAsked)
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.api.gate = null

        // After an answer the next asks again.
        b.tap(b.role(ann))
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(2, b.api.roles.size)

        // After a fault the next asks again.
        b.api.fault = true
        b.tap(b.role(bo))
        b.now += HOLD
        b.tap(b.yes(bo))
        assertEquals(3, b.api.roles.size)
        assertSame(bo, b.api.roles[2].first)
        assertEquals(MemberRole.READER, b.api.roles[2].second)
        b.tap(b.role(bo))
        b.now += HOLD
        b.tap(b.yes(bo))
        assertEquals(4, b.api.roles.size)

        // After a lock and with a new content the next asks again.
        val held = b.api.hold()
        b.tap(b.role(ann))
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(5, b.api.roles.size)
        b.lock()
        b.unlock()
        b.ready(ann, bo)
        b.api.gate = null
        b.tap(b.role(ann))
        b.now += HOLD
        b.tap(b.yes(ann))
        assertEquals(6, b.api.roles.size)
        held.complete(VaultActionResult.DONE)
        b.seen()
    }

    /** Attack: a kept press or yes meaning another member or another role after the list changed. */
    @Test
    fun aKeptTapMeansItsOwnMemberAndItsNamedRoleOrNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        val cy = person("cy", "Cy")
        val a = b.ready(ann, bo, cy)
        val numbers = HashMap<String, Long>()
        for (m in listOf(ann, bo, cy)) numbers[m.userId] = b.actions.memberNumber(m)
        assertEquals(3, numbers.values.toSet().size)

        // Another order: the kept press of Bo still opens Bo's question.
        val keptBo = b.press(b.role(bo))
        b.put(a, cy, bo, ann)
        b.tap(keptBo)
        assertEquals(numbers.getValue(bo.userId) to MemberRole.WRITER, b.actions.roleChangeAsked)
        val keptYes = b.ask(b.role(bo)).yes

        // The member above went: Bo is still Bo.
        val bo2 = person("bo", "Bo")
        b.put(a, bo2, cy)
        b.now += HOLD
        b.tap(keptYes)
        assertEquals(1, b.api.roles.size)
        assertSame(bo2, b.api.roles[0].first)
        assertEquals(MemberRole.WRITER, b.api.roles[0].second)

        // A new member first; the member gone and back keeps its number; a new member never takes a known one.
        val dee = person("dee", "Dee")
        b.put(a, dee, ann, bo, cy)
        val nd = b.actions.memberNumber(dee)
        assertFalse(nd in numbers.values, "a number given twice")
        val keptAnn = b.press(b.role(ann))
        val annBefore = b.actions.memberNumber(ann)
        b.put(a, dee, bo, cy)
        b.ids()
        b.actions.changeRole(annBefore)
        assertNull(b.actions.roleChangeAsked, "the member is gone")
        b.put(a, dee, ann, bo, cy)
        b.tap(keptAnn)
        assertNull(b.actions.roleChangeAsked, "a number forgotten while the member was gone")
        val annAfter = b.actions.memberNumber(ann)
        assertFalse(annAfter == annBefore || annAfter in numbers.values || annAfter == nd, "a number given twice")
        b.tap(b.role(ann))
        assertEquals(annAfter to MemberRole.WRITER, b.actions.roleChangeAsked)
        val annYes = b.ask(b.role(ann)).yes
        b.put(a, dee, bo, cy)
        b.put(a, dee, ann, bo, cy)
        b.now += HOLD
        b.tap(annYes)
        assertEquals(1, b.api.roles.size, "the question closed when the member went")

        // The role changed meanwhile to the named role: nothing is asked.
        b.tap(b.role(cy))
        val cyYes = b.ask(b.role(cy)).yes
        b.put(a, dee, ann, bo, person("cy", "Cy", RoleInVault.WRITER))
        b.now += HOLD
        b.tap(cyYes)
        assertEquals(1, b.api.roles.size, "role changed to the named one")
        assertNull(b.actions.roleChangeAsked)

        // The role changed meanwhile to owner: nothing is asked.
        b.put(a, dee, ann, bo, cy)
        b.tap(b.role(cy))
        val cyYes2 = b.ask(b.role(cy)).yes
        b.put(a, dee, ann, bo, person("cy", "Cy", RoleInVault.OWNER))
        b.now += HOLD
        b.tap(cyYes2)
        assertEquals(1, b.api.roles.size, "role changed to owner")

        // The list no longer manageable: nothing is asked.
        b.put(a, dee, ann, bo, cy)
        b.tap(b.role(dee))
        val deeYes = b.ask(b.role(dee)).yes
        val keptDee = b.press(b.role(ann))
        b.put(a, dee, ann, bo, cy, manage = false)
        b.now += HOLD
        b.tap(deeYes)
        b.tap(keptDee)
        assertEquals(1, b.api.roles.size, "not manageable")
        assertNull(b.actions.roleChangeAsked)

        // The same user in another vault's list is another member.
        val other = vault("vault-c")
        b.stand(a, warned(VAULT_B), other)
        val annC = person("ann", "Ann", vaultId = "vault-c")
        b.put(other, annC)
        assertNotEquals(numbers.getValue(ann.userId), b.actions.memberNumber(annC))
        b.crashes.none()
    }

    /** Attack: a question, or its hold, that outlives Cancel, Close, the way back, a lock, the member, or a cover. */
    @Test
    fun theQuestionClosesAndAKeptYesThenAsksNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        var a = b.ready(ann, bo)
        fun opened(): IphoneRow.Press {
            b.tap(b.role(ann))
            assertNotNull(b.actions.roleChangeAsked)
            return b.ask(b.role(ann)).yes
        }
        fun none(why: String, kept: IphoneRow.Press) {
            assertNull(b.actions.roleChangeAsked, why)
            b.now += HOLD * 2
            kept.tap.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.roles, why)
        }

        var kept = opened()
        b.tap(b.cancel(ann))
        none("cancel", kept)

        kept = opened()
        b.tap(M_CLOSE)
        none("close", kept)
        b.put(a, ann, bo)

        kept = opened()
        b.back()
        none("the way back", kept)
        b.open()
        b.put(a, ann, bo)

        kept = opened()
        b.lock()
        b.unlock()
        a = b.ready(ann, bo)
        none("a lock", kept)

        kept = opened()
        b.put(a, bo)
        b.put(a, ann, bo)
        none("the member went", kept)

        kept = opened()
        b.actions.openSettings()
        b.seen()
        b.actions.closeSettings()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the page again")
        none("a cover", kept)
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
            b.tap(b.role(ann))
            val yes = b.ask(b.role(ann)).yes
            open(b.actions)
            if (!b.actions.sharingCreateFree) opened += name
            close(b.actions)
            b.now += HOLD * 3
            yes.tap.press(emptyMap())
            assertEquals(emptyList(), b.api.roles, "kept yes after $name")
            assertNull(b.actions.roleChangeAsked, "question after $name")
            b.crashes.none()
        }
        assertEquals(listOf("settings", "health", "import"), opened, "covers that really opened")
    }

    /** Attack: a direct call with no question, a number never given, this account's or an owner's, or no page. */
    @Test
    fun aDirectCallAsksNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val cy = person("cy", "Cy", RoleInVault.OWNER)
        val me = you()
        val a = b.ready(ann, cy, me)
        b.now += HOLD * 2
        val na = b.actions.memberNumber(ann)
        b.actions.confirmRoleChange(na) {}
        for (n in listOf(0L, -1L, Long.MIN_VALUE, na + 1000)) {
            b.actions.changeRole(n)
            b.actions.confirmRoleChange(n) {}
            b.actions.cancelRoleChange(n)
        }
        b.actions.changeRole(b.actions.memberNumber(me))
        b.actions.changeRole(b.actions.memberNumber(cy))
        b.now += HOLD * 2
        b.actions.confirmRoleChange(b.actions.memberNumber(me)) {}
        b.actions.confirmRoleChange(b.actions.memberNumber(cy)) {}
        b.seen()
        assertNull(b.actions.roleChangeAsked)
        assertEquals(emptyList(), b.api.roles)

        // Covered, busy, the list closed, the page not drawn.
        b.actions.openSettings()
        b.seen()
        b.actions.changeRole(na)
        assertNull(b.actions.roleChangeAsked, "covered")
        b.actions.closeSettings()
        b.seen()
        b.api.busy = true
        b.seen()
        b.actions.changeRole(na)
        assertNull(b.actions.roleChangeAsked, "busy")
        b.api.busy = false
        b.seen()
        b.tap(M_CLOSE)
        b.actions.changeRole(na)
        assertNull(b.actions.roleChangeAsked, "the list closed")
        b.put(a, ann, cy, me)
        b.back()
        b.actions.changeRole(na)
        b.now += HOLD * 2
        b.actions.confirmRoleChange(na) {}
        b.seen()
        assertNull(b.actions.roleChangeAsked, "no page")
        assertEquals(emptyList(), b.api.roles)
        b.crashes.none()
    }

    /** Attack: a hostile name in the ask or an id, a foreign or doubled id, a call with no fault row. */
    @Test
    fun hostileNamesStayTextAndEveryIdIsTheListsAndStandsOnce() {
        for (call in listOf("actions.memberNumber", "actions.changeRole", "actions.confirmRoleChange", "actions.cancelRoleChange", "actions.roleChangeAsked")) {
            assertEquals(1, faultRows.count { it.name == call }, call)
        }
        val b = Bed()
        val rtl = Char(0x202E).toString()
        val nasty = listOf("a\nb\rc", rtl + "evil", "{0}", "writer", askLine("Ann", RoleInVault.WRITER))
        val who = nasty.mapIndexed { n, s -> person("h$n", s) }
        b.ready(*who.toTypedArray())
        for (n in nasty.indices) {
            b.tap(b.role(who[n]))
            val q = b.ask(b.role(who[n]))
            val shown = q.question.shown()
            assertEquals(askLine(nasty[n], RoleInVault.WRITER), shown, "member $n")
            assertFalse('\n' in shown || '\r' in shown || rtl in shown, "one safe line: $n")
            for (id in b.ids()) {
                for (s in nasty) assertFalse(id.contains(s), "a name in an id: $id")
                assertFalse(id.contains("uid-"), "a user's id in an id: $id")
            }
        }

        val fifty = (0 until 50).map { person("f$it", "Same") }
        val a = vault(VAULT_A)
        b.put(a, *fifty.toTypedArray())
        b.tap(b.role(fifty[7]))
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice")
        val new = ids.filter { it.contains(".role.") }
        assertEquals(50 + 3, new.size, "forty-nine presses, the question, its line, the yes and the cancel")
        assertTrue(new.all { it.startsWith(M) }, "$new")
        assertEquals(emptyList(), b.api.roles)
        b.crashes.none()
    }
}
