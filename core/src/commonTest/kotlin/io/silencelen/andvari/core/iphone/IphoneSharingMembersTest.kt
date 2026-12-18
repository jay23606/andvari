package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.OwnershipOfferRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.VaultContent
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

class IphoneSharingMembersTest {
    /**
     * The fake, whose snapshot can say busy and carries the case's own shared vaults, prompts and members screen, whose
     * content can be handed as a new instance over the same vault, and whose shared vaults record every ask: the open of
     * the members (answering at once or when a case lets it, and standing the case's members up when done), their close,
     * every other ask about members, a copy and a removal from this device.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var rows: List<SharedVaultRow>? = null
        var prompts: List<AccountPrompt>? = null
        var members: MembersScreen? = null
        var next: List<MemberRow> = emptyList()
        var incomplete = false
        val asked = ArrayList<Pair<String, Any?>>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun openMembers(vault: SharedVaultRow): VaultActionResult {
                asked += OPEN to vault
                val r = gate?.await() ?: VaultActionResult.DONE
                if (r.done) members = MembersScreen(vault, next, incomplete, false)
                return r
            }

            override fun closeMembers() {
                asked += CLOSE to null
                members = null
            }

            override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
                asked += OTHER to screen
                return VaultActionResult.DONE
            }

            override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
                asked += OTHER to member
                return VaultActionResult.DONE
            }

            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                asked += OTHER to member
                return VaultActionResult.DONE
            }

            override suspend fun offerOwnership(member: MemberRow): VaultActionResult {
                asked += OTHER to member
                return VaultActionResult.DONE
            }

            override suspend fun openMoveEverythingRemoving(member: MemberRow): VaultActionResult {
                asked += OTHER to member
                return VaultActionResult.DONE
            }

            override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
                asked += SAVE to vault
                return VaultActionResult.DONE
            }

            override fun removeFromThisDevice(vault: SharedVaultRow) {
                asked += REMOVE to vault
            }
        }

        override val vaults: SharedVaultsApi
            get() = Vaults(fake.vaults)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withAccount(a, rows ?: a.vaults, prompts ?: a.prompts, members) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        /** The next open waits until the case answers it. */
        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gate = it }

        fun kinds(): List<String> = asked.map { it.first }
    }

    private class Bed {
        var now = 0L
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = drawn()): List<IphoneRow> = rowsWithMenus(list)
        fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = drawn()): IphoneRow = all(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id, list), id)
        fun line(id: String, list: IphoneRowList = drawn()): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id, list), id)

        /** The entry of the member at place [n] of the members' row: the person, their role as its mark, a deleted member's line under it. */
        fun memberEntry(n: Int, list: IphoneRowList = drawn()): IphoneEntry = assertIs<IphoneRow.Many>(row(LIST, list), LIST).entries[n]

        /** The ids of the members list, in their order. */
        fun mine(list: IphoneRowList = drawn()): List<String> = ids(list).filter { it.startsWith(M) }

        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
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

        /** A lock; the engine lets go of its members screen at every end of a session, and so does this fake. */
        fun lock() {
            screens.actions.lock()
            api.members = null
            seen()
        }

        fun open() {
            screens.actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun stand(vararg v: SharedVaultRow) {
            api.rows = v.toList()
            seen()
        }

        /** The members list of [vaultId] opened by its press, with [who] as the vault's members. */
        fun list(vaultId: String, vararg who: MemberRow, incomplete: Boolean = false) {
            api.next = who.toList()
            api.incomplete = incomplete
            tap(members(vaultId))
            assertNotNull(api.members, "the bed: the members stand")
        }

        /** The engine's members screen stood up by the case itself, for [v]. */
        fun put(v: SharedVaultRow, vararg who: MemberRow, incomplete: Boolean = false) {
            api.members = MembersScreen(v, who.toList(), incomplete, false)
            seen()
        }
    }

    private companion object {
        const val BACK = "vault.sharing.back"
        const val VAULTS_TITLE = "vault.sharing.vaults.title"
        const val INCOMING_TITLE = "vault.above.prompts.title"
        const val M = "vault.sharing.members."
        const val M_TITLE = "vault.sharing.members.title"
        const val M_MORE = "vault.sharing.members.more.notDrawn"
        const val M_CLOSE = "vault.sharing.members.close"
        const val M_INCOMPLETE = "vault.sharing.members.incomplete"
        const val OPEN = "open"
        const val CLOSE = "close"
        const val OTHER = "other"
        const val SAVE = "copyItems"
        const val REMOVE = "removeFromDevice"
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val VAULT_C = "vault-c"
        const val VAULT_D = "vault-d"
        const val DAY = 1_900_000_000_000L
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        const val SEP = "  ·  "

        fun members(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "members")
        const val LIST = "vault.sharing.members.list"
        fun copy(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, SAVE)
        fun remove(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, REMOVE)
        fun copyAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "copyAsk")
        fun removeAsk(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "removeAsk")

        fun member(n: Int, who: PersonName, role: RoleInVault = RoleInVault.READER, gone: Boolean = false) =
            MemberRow(VAULT_A, "uid-k9-$n", who, role, gone)

        fun vault(
            vaultId: String,
            role: RoleInVault? = RoleInVault.WRITER,
            log: VaultLogState = VaultLogState.VERIFIED,
            offer: OwnershipOfferRow? = null,
            deleted: Boolean = false,
            name: String = "Team",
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
            offer = offer,
            changeWaiting = false,
            writable = true,
            canSaveElsewhere = true,
            canRemoveFromDevice = true,
            deleted = deleted,
        )

        /** A vault whose copy Android asks about first: its history frozen. */
        fun warned(vaultId: String) = vault(vaultId, log = VaultLogState.FROZEN)

        /** What a member's entry says: the person as one safe line, and the role as its mark. */
        fun whoLine(text: String, role: RoleInVault) = text to IphoneSharingRows.roleWord(role)

        fun withAccount(a: AccountSnapshot, v: List<SharedVaultRow>, p: List<AccountPrompt>, m: MembersScreen?) = AccountSnapshot(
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

    /** Attack: a press for a vault with no role or a purged one, a second ask, a kept tap, an old or a gone row. */
    @Test
    fun theMembersPressComesFirstUnderAndroidsConditionAndAsksTheStandingRowOnce() {
        val b = Bed()
        b.open()
        val a = vault(VAULT_A, RoleInVault.OWNER, offer = OwnershipOfferRow(PersonName.Contact("Bo"), false, DAY), deleted = true)
        val d = vault(VAULT_D)
        b.stand(a, vault(VAULT_B, role = null), vault(VAULT_C, log = VaultLogState.PURGED), d)
        val ids = b.ids()
        for (v in listOf(VAULT_A, VAULT_D)) {
            val own = b.all().filterIsInstance<IphoneRow.Press>().map { it.id }.filter { it.startsWith(IphoneSharingRows.vaultRowId(v, "")) }
            assertTrue(own.size > 1, "the bed: more presses of $v: $own")
            assertEquals(members(v), own.first(), "first among the presses of $v")
        }
        assertFalse(members(VAULT_B) in ids, "no role")
        assertFalse(members(VAULT_C) in ids, "purged")
        val press = b.press(members(VAULT_D))
        assertEquals(IphonePressStyle.QUIET, press.style)
        assertEquals(IphonePlaceholder.VAULT_MEMBERS, assertIs<IphoneText.Ph>(press.label).placeholder)
        assertTrue(press.enabled && !press.busy, "free")
        assertEquals(emptyList(), press.sends)

        val again = vault(VAULT_D)
        b.stand(a, again)
        val kept = b.press(members(VAULT_D)).tap
        val gate = b.api.hold()
        b.tap(members(VAULT_D))
        assertEquals(listOf(OPEN), b.api.kinds(), "once")
        assertSame(again, b.api.asked[0].second, "the row that stands")
        kept.press(emptyMap())
        b.seen()
        b.screens.actions.openMembers(VAULT_D) {}
        b.screens.actions.openMembers(VAULT_A) {}
        b.seen()
        assertEquals(listOf(OPEN), b.api.kinds(), "nothing more while awaited")
        assertFalse(b.press(members(VAULT_A)).enabled, "disabled while awaited")

        gate.complete(VaultActionResult.DONE)
        b.seen()
        assertNotNull(b.api.members, "the bed: the list stands")
        b.tap(M_CLOSE)
        assertNull(b.api.members, "the bed: closed")

        // A vault that went, a row no longer offering the press: a kept tap and a direct call ask nothing.
        val keptA = b.press(members(VAULT_A)).tap
        val keptD = b.press(members(VAULT_D)).tap
        b.stand(vault(VAULT_D, log = VaultLogState.PURGED))
        keptA.press(emptyMap())
        keptD.press(emptyMap())
        b.seen()
        b.screens.actions.openMembers(VAULT_A) {}
        b.screens.actions.openMembers(VAULT_D) {}
        b.stand(vault(VAULT_D, role = null))
        b.screens.actions.openMembers(VAULT_D) {}
        b.seen()
        assertEquals(1, b.api.kinds().count { it == OPEN }, "a gone or changed row asks nothing")
        b.crashes.none()
    }

    /** Attack: the list under the vaults, a member lost or reordered, a person named by another word, presses that act. */
    @Test
    fun theOpenListDrawsWhoIsInTheVaultUnderTheOffersAndNothingElse() {
        val b = Bed()
        b.open()
        b.api.prompts = listOf(AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 1L))
        b.stand(vault(VAULT_A), vault(VAULT_B))
        assertEquals(emptyList(), b.mine(), "nothing before the open")
        b.list(
            VAULT_A,
            member(0, PersonName.Contact("Ann"), RoleInVault.WRITER),
            member(1, PersonName.Unverified("srv-k9")),
            member(2, PersonName.Unverified(null)),
            member(3, PersonName.You(), RoleInVault.OWNER),
        )
        val drawn = b.drawn()
        val ids = b.ids(drawn)
        val mine = b.mine(drawn)
        assertEquals(listOf(M_TITLE, LIST, M_CLOSE), mine)
        assertEquals(4, assertIs<IphoneRow.Many>(b.row(LIST, drawn)).entries.size, "one entry per member")
        val first = ids.indexOf(M_TITLE)
        assertEquals(mine, ids.subList(first, first + mine.size), "one block")
        assertTrue(ids.indexOf(INCOMING_TITLE) in 0 until first && first < ids.indexOf(VAULTS_TITLE), "under the offers drawn above the page, above the vaults: $ids")

        val title = assertIs<IphoneRow.Title>(b.row(M_TITLE, drawn))
        val heading = assertIs<IphoneText.Ph>(title.text)
        assertEquals(IphonePlaceholder.VAULT_MEMBERS_OF, heading.placeholder)
        assertEquals(listOf(ItemText.label("Team")), heading.args)
        val expected = listOf(
            whoLine(ItemText.label("Ann"), RoleInVault.WRITER),
            whoLine(CopyKey.MEMBER_UNVERIFIED.english + ": " + ItemText.label("srv-k9"), RoleInVault.READER),
            whoLine(CopyKey.MEMBER_UNVERIFIED.english, RoleInVault.READER),
            whoLine(IphoneText.ph(IphonePlaceholder.VAULT_YOU).shown(), RoleInVault.OWNER),
        )
        for (n in 0 until 4) {
            val e = b.memberEntry(n, drawn)
            assertEquals(expected[n], e.title.shown() to e.mark?.shown(), "member $n")
            assertNull(e.detail, "member $n: no second line")
            assertFalse(e.acts, "member $n: a list not managed here: it only says, with no menu")
            assertEquals(emptyList(), e.menu, "member $n: no menu")
        }
        assertTrue(M_MORE !in ids, "the quiet line stands nowhere under the members: $ids")
        val close = b.press(M_CLOSE, drawn)
        assertEquals(IphonePlaceholder.CLOSE, assertIs<IphoneText.Ph>(close.label).placeholder)
        assertTrue(close.enabled, "close free")
        val presses = b.all(drawn).filterIsInstance<IphoneRow.Press>().map { it.id }.filter { it.startsWith(M) }
        assertEquals(listOf(M_CLOSE), presses, "no press of the members but Close")
        assertEquals(listOf(OPEN), b.api.kinds())
        b.crashes.none()
    }

    /** Attack: a deleted member's line or the incomplete mark missing, or drawn where the engine did not say so. */
    @Test
    fun aDeletedMemberAndAnIncompleteListHaveTheirLinesAndOnlyThen() {
        val b = Bed()
        b.open()
        val a = vault(VAULT_A)
        b.stand(a)
        val gone = member(1, PersonName.Contact("Cy"), gone = true)
        b.put(a, member(0, PersonName.Contact("Ann")), gone, member(2, PersonName.Unverified("srv-k9")), incomplete = true)
        val drawn = b.drawn()
        assertEquals(listOf(M_TITLE, LIST, M + "unlist." + b.screens.actions.memberNumber(gone), M_INCOMPLETE, M_CLOSE), b.mine(drawn))
        assertEquals(listOf(M + "unlist." + b.screens.actions.memberNumber(gone)), b.memberEntry(1, drawn).menu.map { it.id }, "in the deleted member's menu")
        val l = assertNotNull(gone.deletedLine)
        assertEquals(IphoneText.of(CopyLine(l.key, l.values.map { ItemText.label(it) })).shown(), b.memberEntry(1, drawn).detail?.shown())
        assertNull(b.memberEntry(0, drawn).detail, "a member not deleted: no second line")
        assertNull(b.memberEntry(2, drawn).detail, "a member not deleted: no second line")
        assertEquals(IphoneApproved.MEMBERS_MAY_BE_INCOMPLETE_WHY, b.line(M_INCOMPLETE, drawn).text.shown())
        val mark = " (" + IphoneText.of(CopyKey.MEMBERS_MAY_BE_INCOMPLETE).shown() + ")"
        val plain = IphoneText.phNamed(IphonePlaceholder.VAULT_MEMBERS_OF, NameSlot.said(ItemText.label("Team"))).shown()
        assertEquals(plain + mark, assertIs<IphoneRow.Title>(b.row(M_TITLE, drawn)).text.shown())

        b.put(a, member(0, PersonName.Contact("Ann")), member(1, PersonName.Contact("Cy")), member(2, PersonName.Unverified("srv-k9")))
        val whole = b.drawn()
        assertEquals(listOf(M_TITLE, LIST, M_CLOSE), b.mine(whole))
        assertEquals(3, assertIs<IphoneRow.Many>(b.row(LIST, whole)).entries.size)
        assertEquals(plain, assertIs<IphoneRow.Title>(b.row(M_TITLE, whole)).text.shown())
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }

    /** Attack: a hostile label or server name breaking a line, turning text around, growing an id or filling a slot. */
    @Test
    fun hostileNamesStayTextInTheirOwnLineAndNeverReachAnId() {
        val b = Bed()
        b.open()
        val rtl = Char(0x202E).toString()
        val nasty = listOf("a\nb\rc", rtl + "evil", "x".repeat(5000), "{0}", "⟦k9⟧ {1}")
        val a = vault(VAULT_A, name = rtl + "Team\n{0}")
        b.stand(a, vault(VAULT_B))
        val before = b.ids()
        val who = ArrayList<MemberRow>()
        for (s in nasty) who += member(who.size, PersonName.Contact(s))
        for (s in nasty) who += member(who.size, PersonName.Unverified(s))
        b.put(a, *who.toTypedArray())
        val drawn = b.drawn()
        val ids = b.ids(drawn)
        assertEquals(before, ids.filter { !it.startsWith(M) }, "no other row changed")
        assertEquals(listOf(M_TITLE, LIST, M_CLOSE), b.mine(drawn))
        val entryIds = assertIs<IphoneRow.Many>(b.row(LIST, drawn)).entries.map { it.id }
        assertEquals(who.size, entryIds.size, "one entry per member")
        for (id in ids + entryIds) {
            for (s in nasty) assertFalse(id.contains(s), "a name in an id: $id")
            assertFalse(id.contains("uid-k9"), "a user's id in an id: $id")
        }
        for (n in 0 until who.size) {
            val e = b.memberEntry(n, drawn)
            val s = nasty[n % nasty.size]
            val named = if (n < nasty.size) ItemText.label(s) else CopyKey.MEMBER_UNVERIFIED.english + ": " + ItemText.label(s)
            assertEquals(whoLine(named, RoleInVault.READER), e.title.shown() to e.mark?.shown(), "member $n")
            for (shown in listOfNotNull(e.title.shown(), e.mark?.shown())) {
                assertFalse('\n' in shown || '\r' in shown || rtl in shown, "one safe line: $n")
            }
        }
        val heading = assertIs<IphoneRow.Title>(b.row(M_TITLE, drawn)).text.shown()
        assertFalse('\n' in heading || rtl in heading, "the vault's name as one safe line")

        // Two members with the same label, then fifty.
        b.put(a, member(0, PersonName.Contact("Same")), member(1, PersonName.Contact("Same")))
        val two = b.mine()
        assertEquals(two.size, two.toSet().size)
        b.put(a, *(0 until 50).map { member(it, PersonName.Contact("Same")) }.toTypedArray())
        val fifty = b.ids()
        assertEquals(fifty.size, fifty.toSet().size, "none twice")
        val entries = assertIs<IphoneRow.Many>(b.row(LIST)).entries.map { it.id }
        assertEquals(50, entries.size)
        assertEquals(entries.size, entries.toSet().size, "no entry id twice")
        b.crashes.none()
    }

    /** Attack: a list that stays after Close or the way back, a list hiding the vault's list, another call of the members. */
    @Test
    fun closeAndTheWayBackLetTheListGoAndNothingElseOfTheMembersIsAsked() {
        val b = Bed()
        b.open()
        val a = vault(VAULT_A)
        b.stand(a, vault(VAULT_B))
        b.list(VAULT_A, member(0, PersonName.Contact("Ann")))
        b.tap(M_CLOSE)
        assertEquals(listOf(OPEN, CLOSE), b.api.kinds())
        assertNull(b.api.members)
        val after = b.ids()
        assertEquals(emptyList(), after.filter { it.startsWith(M) })
        assertTrue(VAULTS_TITLE in after && b.m.sharingOnShow(), "the page stays")

        // The way back with the list open closes it too, and the vault's list is drawn.
        b.list(VAULT_A, member(0, PersonName.Contact("Ann")))
        b.back()
        assertEquals(listOf(OPEN, CLOSE, OPEN, CLOSE), b.api.kinds())
        assertNull(b.api.members)
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the list stands")
        // The way back with no list open asks nothing.
        b.open()
        b.back()
        assertEquals(4, b.api.asked.size)

        // A members screen that stands while the page does not never hides the vault's list.
        b.put(a, member(0, PersonName.Contact("Ann")))
        val list = b.ids()
        assertTrue(IphoneVaultRows.SEARCH in list, "the list drawn: $list")
        assertEquals(emptyList(), list.filter { it.startsWith(M) })
        b.api.members = null
        b.seen()

        // A lock and an unlock: nothing of the members is drawn.
        b.open()
        b.list(VAULT_A, member(0, PersonName.Contact("Ann")))
        b.lock()
        b.unlock()
        b.open()
        b.stand(a, vault(VAULT_B))
        assertEquals(emptyList(), b.mine())
        assertTrue(b.api.kinds().all { it == OPEN || it == CLOSE }, "${b.api.kinds()}")
        b.crashes.none()
    }

    /** Attack: an open or a close asked with no page or under another page; the page's questions broken by the list. */
    @Test
    fun directCallsWithoutThePageAskNothingAndTheQuestionsStillWork() {
        val b = Bed()
        val a = vault(VAULT_A)
        b.stand(a, warned(VAULT_B))
        b.put(a, member(0, PersonName.Contact("Ann")))
        b.screens.actions.openMembers(VAULT_A) {}
        b.screens.actions.closeMembers()
        b.seen()
        assertEquals(emptyList(), b.api.asked, "no page")
        assertNotNull(b.api.members)

        b.open()
        b.screens.actions.openHealth()
        assertTrue(b.m.healthOnShow(), "the bed: Password health over the page")
        b.screens.actions.openMembers(VAULT_A) {}
        b.screens.actions.closeMembers()
        b.seen()
        assertEquals(emptyList(), b.api.asked, "under another page")
        assertNotNull(b.api.members)
        b.screens.actions.closeHealth()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the page again")

        // With the list open, the question before a removal and the copy's question work as before.
        assertTrue(M_TITLE in b.ids(), "the bed: the list")
        b.tap(remove(VAULT_A))
        assertEquals(VAULT_A, b.screens.actions.removeAsked)
        assertTrue(removeAsk(VAULT_A) in b.ids())
        b.now += HOLD * 2
        assertIs<IphoneRow.Ask>(b.row(removeAsk(VAULT_A))).yes.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(REMOVE), b.api.kinds())
        assertSame(a, b.api.asked[0].second)
        b.tap(copy(VAULT_B))
        assertEquals(VAULT_B, b.screens.actions.saveElsewhereAsked)
        assertIs<IphoneRow.Ask>(b.row(copyAsk(VAULT_B))).yes.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(REMOVE, SAVE), b.api.kinds())
        assertTrue(M_TITLE in b.ids(), "the list still stands")
        b.crashes.none()
    }

    /** Attack: a call with no fault row, a foreign or doubled id with the list and either question open. */
    @Test
    fun theNewCallsHaveTheirRowsAndEveryIdStandsOnce() {
        for (call in listOf("actions.openMembers", "actions.closeMembers")) assertEquals(1, faultRows.count { it.name == call }, call)
        val b = Bed()
        b.open()
        b.stand(
            vault(VAULT_A, RoleInVault.OWNER, offer = OwnershipOfferRow(PersonName.Contact("Bo"), false, DAY)),
            warned(VAULT_B),
            vault("v.a", RoleInVault.OWNER, VaultLogState.FAILED),
            vault("v/a", RoleInVault.OWNER),
        )
        val me = member(1, PersonName.You(), RoleInVault.OWNER, gone = true)
        b.list(VAULT_A, member(0, PersonName.Contact("Ann")), me, incomplete = true)
        val opens = listOf(copy(VAULT_B) to copyAsk(VAULT_B), remove(VAULT_B) to removeAsk(VAULT_B), remove("v/a") to removeAsk("v/a"))
        for ((tap, open) in opens) {
            b.tap(tap)
            val ids = b.ids()
            assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
            assertTrue(ids.all { it.startsWith("vault.") }, "$ids")
            assertTrue(open in ids, "$open: $ids")
            assertEquals(listOf(M_TITLE, LIST, M + "unlist." + b.screens.actions.memberNumber(me), M_INCOMPLETE, M_CLOSE), b.mine(), "the list: $ids")
            assertTrue(ids.filter { it.contains(".members.") || it.startsWith(M) }.all { it.startsWith(M) || it.endsWith(".members") }, "$ids")
        }
        assertEquals(listOf(OPEN), b.api.kinds())
        b.crashes.none()
    }

    /** Attack: the phone's own dispatcher hiding the page while the engine's members screen stands. */
    @Test
    fun thePhonesDispatcherDrawsThePageWithTheListWhileTheMembersStand() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A), vault(VAULT_B))
        b.list(VAULT_A, member(0, PersonName.Contact("Ann")))
        val s = b.api.snapshot
        val list = IphoneScreenRows.of(IphoneForm(b.m, null, {}, {}), b.m, b.m.placeOf(s), s, b.screens.actions) { s }
        val ids = b.ids(list)
        assertTrue(M_TITLE in ids && M_CLOSE in ids, "the list on the page: $ids")
        assertTrue(VAULTS_TITLE in ids, "the page: $ids")
        assertTrue(ids.none { it.startsWith("notDrawn") }, "no page hidden: $ids")
        b.crashes.none()
    }
}
