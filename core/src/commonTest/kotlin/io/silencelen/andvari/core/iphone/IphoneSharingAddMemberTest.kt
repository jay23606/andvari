package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.ContactsScreen
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UncomparedShareWarning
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

class IphoneSharingAddMemberTest {
    /**
     * The fake, whose snapshot can say busy and carries the case's own shared vaults, members screen, contacts (while the
     * fake's contacts are open) and warning before a share; whose shared vaults record every add with what it was given
     * and answer as the case says (a done add makes the person a reader of the list, a warning answer raises the warning),
     * and record every other ask a press of the page could reach.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        var people: List<ContactRow> = emptyList()
        var warning: UncomparedShareWarning? = null
        val added = ArrayList<Triple<MembersScreen, ContactRow, MemberRole>>()
        val other = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var answer: VaultActionResult = VaultActionResult.DONE

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
                added += Triple(screen, contact, role)
                val r = gate?.await() ?: answer
                if (r == VaultActionResult.DONE) {
                    val joined = MemberRow(screen.vault.vaultId, contact.userId, PersonName.Contact(contact.label), RoleInVault.READER, false)
                    members = MembersScreen(screen.vault, screen.members + joined, false, screen.canManage)
                }
                if (r == VaultActionResult.NEEDS_UNCOMPARED_WARNING) {
                    warning = UncomparedShareWarning(screen.vault.vaultId, "Team", contact.userId, contact.label, role)
                }
                return r
            }

            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                other += "remove"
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

            override suspend fun confirmUncomparedShare(warning: UncomparedShareWarning): VaultActionResult {
                other += "share"
                this@Api.warning = null
                return VaultActionResult.DONE
            }

            override fun cancelUncomparedShare(warning: UncomparedShareWarning) {
                other += "cancel"
                this@Api.warning = null
            }

            override fun closeMembers() {
                other += "close"
                members = null
            }
        }

        inner class Contacts(val inner: ContactsApi) : ContactsApi by inner

        override val vaults: SharedVaultsApi
            get() = Vaults(fake.vaults)

        override val contacts: ContactsApi
            get() = Contacts(fake.contacts)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withAccount(a, rows ?: a.vaults, members, if (a.contacts != null) ContactsScreen(people, false) else null, warning) else null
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
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)

        /** The ids of the presses that add a contact, in the order drawn. */
        fun adds(): List<String> = ids().filter { it.startsWith(ADD_AT) }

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

        fun open() {
            tap(SHARING)
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun put(v: SharedVaultRow, manage: Boolean, vararg who: MemberRow) {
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

        /** The page with vault A listed, its members as [who] names them, managed as [manage] says, and [people] as the contacts. */
        fun ready(people: List<ContactRow>, vararg who: MemberRow, manage: Boolean = true): SharedVaultRow {
            open()
            val a = vault(VAULT_A)
            api.rows = listOf(a, vault(VAULT_B))
            api.people = people
            seen()
            put(a, manage, *who)
            return a
        }

        /** The contacts opened by the page's own press. */
        fun openContacts() {
            tap(ADD)
            assertNotNull(api.snapshot.account?.contacts, "the bed: the contacts open")
        }

        fun asked(): List<String> = api.added.map { it.second.userId }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val TITLE = "vault.sharing.title"
        const val ADD = "vault.sharing.members.add"
        const val ADD_AT = "vault.sharing.members.add."
        const val CLOSE = "vault.sharing.members.close"
        const val WARNING_LINE = "vault.sharing.warning.line"
        const val WARNING_CANCEL = "vault.sharing.warning.cancel."
        const val WARNING_SHARE = "vault.sharing.warning.share."
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        fun person(user: String, name: String, vaultId: String = VAULT_A) =
            MemberRow(vaultId, "uid-$user", PersonName.Contact(name), RoleInVault.READER, false)

        fun contact(user: String, name: String, compared: Boolean = true) =
            ContactRow("uid-$user", name, 0L, compared, true, "", false)

        fun vault(vaultId: String, role: RoleInVault = RoleInVault.OWNER) = SharedVaultRow(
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
            offer = null,
            changeWaiting = false,
            writable = true,
            canSaveElsewhere = true,
            canRemoveFromDevice = true,
            deleted = false,
        )

        fun withAccount(a: AccountSnapshot, v: List<SharedVaultRow>, m: MembersScreen?, c: ContactsScreen?, w: UncomparedShareWarning?) = AccountSnapshot(
            email = a.email, accountId = a.accountId, operatorAccount = a.operatorAccount, serverStopped = a.serverStopped,
            prompts = a.prompts, vaults = v, contacts = c, comparing = a.comparing, links = a.links,
            opened = a.opened, members = m, shareWarning = w ?: a.shareWarning, moving = a.moving, devices = a.devices,
            deviceLink = a.deviceLink, recovery = a.recovery, kit = a.kit, deletion = a.deletion, quickUnlock = a.quickUnlock,
            policy = a.policy, twoStep = a.twoStep, kitAfterMove = a.kitAfterMove, contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer, sessionNotConfirmed = a.sessionNotConfirmed, endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed, liveUpdates = a.liveUpdates, unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside, signInNotice = a.signInNotice, kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes, waitingNotices = a.waitingNotices, restoredStop = a.restoredStop,
        )
    }

    /** Attack: a press for a member, out of the contacts' order, away from the opening press's place, or for a reader or a writer. */
    @Test
    fun withTheContactsOpenOnePressPerContactNotInTheVaultStandsWhereTheOpeningPressStood() {
        val b = Bed()
        val ann = person("ann", "Ann")
        b.ready(listOf(contact("cid", "Cid"), contact("ann", "Ann"), contact("bob", "Bob")), ann)
        val before = b.ids()
        val at = before.indexOf(ADD)
        b.openContacts()
        val ids = b.ids()
        val adds = b.adds()
        assertEquals(2, adds.size, "none for the member")
        assertEquals(before.subList(0, at), ids.subList(0, at), "the rows above stay")
        assertEquals(adds, ids.subList(at, at + 2), "where the opening press stood")
        assertEquals(CLOSE, ids[at + 2])
        assertFalse(ADD in ids, "the opening press is gone")
        val labels = adds.map { b.press(it).label.shown() }
        assertEquals(
            listOf("Cid", "Bob").map { IphoneText.ph(IphonePlaceholder.VAULT_ADD_THIS_PERSON, it).shown() },
            labels,
            "the contacts' order",
        )
        var bounded = 0
        for (id in adds) {
            bounded += 1
            assertTrue(bounded <= 2, "the loop's bound")
            val p = b.press(id)
            assertEquals(IphonePressStyle.QUIET, p.style, id)
            assertTrue(p.enabled, id)
            assertTrue(id.removePrefix(ADD_AT).toLong() > 0, id)
        }
        var roles = 0
        for (role in listOf(RoleInVault.READER, RoleInVault.WRITER)) {
            roles += 1
            assertTrue(roles <= 2, "the loop's bound")
            b.put(vault(VAULT_A, role), false, ann)
            val drawn = b.ids()
            assertTrue(CLOSE in drawn,"the bed: the list stands for $role")
            assertEquals(emptyList(), drawn.filter { it.startsWith(ADD) }, "$role")
        }
        b.crashes.none()
    }

    /** Attack: a label with line breaks, direction marks or another press's id that leaves its press or reaches an id. */
    @Test
    fun aHostileLabelStaysInItsPressAndReachesNoId() {
        val b = Bed()
        // A name no id of the page holds by itself: a vault's press id holds the letters of another name.
        val hostile = "Zed" + Char(0x202E) + "\n" + CLOSE + Char(0x2028) + "vault.sharing.members.add.1"
        b.ready(listOf(contact("eve", hostile), contact("bob", "Bob")), person("ann", "Ann"))
        b.openContacts()
        val adds = b.adds()
        assertEquals(2, adds.size)
        var bounded = 0
        for (id in b.ids()) {
            bounded += 1
            assertTrue(bounded <= 100, "the loop's bound")
            assertFalse("Zed" in id, id)
            assertFalse('\n' in id, id)
        }
        val shown = b.press(adds[0]).label.shown()
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_ADD_THIS_PERSON, ItemText.label(hostile)).shown(), shown)
        assertFalse('\n' in shown, "one line")
        assertFalse(Char(0x202E) in shown, "no direction mark")
        assertEquals(1, b.ids().count { it == CLOSE }, "no second Close")
        b.crashes.none()
    }

    /** Attack: a tap inside the hold that asks, shortens or restarts it; an ask with another screen, row or role; a double tap on the opening press. */
    @Test
    fun aPressAsksOnceAfterItsHoldWithTheStandingScreenTheStandingRowAndReader() {
        val b = Bed()
        b.ready(listOf(contact("bob", "Bob"), contact("cid", "Cid")), person("ann", "Ann"))
        b.openContacts()
        val first = b.press(b.adds()[0])
        b.tap(first)
        assertEquals(emptyList(), b.asked(), "a double tap on the opening press adds nobody")
        b.now += HOLD - 1
        b.tap(first)
        b.actions.addContact(first.id.removePrefix(ADD_AT).toLong()) {}
        b.seen()
        assertEquals(emptyList(), b.asked(), "inside the hold")
        b.now += 1
        val renewed = contact("bob", "Bob")
        b.api.people = listOf(renewed, contact("cid", "Cid"))
        val screen = assertNotNull(b.api.members)
        b.seen()
        val gate = b.api.hold()
        b.tap(first)
        b.tap(first)
        assertEquals(listOf("uid-bob"), b.asked(), "once, the tap inside the hold neither shortened nor restarted it")
        val (asked, row, role) = b.api.added.single()
        assertSame(screen, asked, "the standing members screen")
        assertSame(renewed, row, "the standing contact row")
        assertEquals(MemberRole.READER, role)
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.crashes.none()
    }

    /** Attack: a kept press that reaches another person after the contacts changed, or another vault's list. */
    @Test
    fun aKeptPressAsksForTheSamePersonOrNothing() {
        val b = Bed()
        val a = b.ready(listOf(contact("bob", "Bob"), contact("cid", "Cid")), person("ann", "Ann"))
        b.openContacts()
        val bob = b.press(b.adds()[0])
        val cid = b.press(b.adds()[1])
        b.now += HOLD
        b.api.people = listOf(contact("dan", "Dan"), contact("cid", "Cid"))
        b.seen()
        b.tap(bob)
        assertEquals(emptyList(), b.asked(), "the contact went")
        b.api.people = listOf(contact("dan", "Dan"), contact("bob", "Bob"), contact("cid", "Cid"))
        b.seen()
        b.ids()
        b.tap(cid)
        assertEquals(listOf("uid-cid"), b.asked(), "a new contact first: the same person")
        b.api.answer = VaultActionResult.STALE
        b.put(vault(VAULT_B), true, person("eve", "Eve", VAULT_B))
        b.ids()
        b.now += HOLD
        b.tap(bob)
        b.actions.addContact(bob.id.removePrefix(ADD_AT).toLong()) {}
        b.seen()
        assertEquals(listOf("uid-cid"), b.asked(), "another vault's list")
        b.put(a, true, person("ann", "Ann"))
        b.crashes.none()
    }

    /** Attack: an uncompared contact added, the warning hidden or unsaid, its Share now or Cancel broken. */
    @Test
    fun theWarningAnswerAddsNobodyAndItsRowsStandAndWork() {
        val b = Bed()
        b.ready(listOf(contact("bob", "Bob", compared = false)), person("ann", "Ann"))
        b.openContacts()
        val bob = b.press(b.adds().single())
        b.now += HOLD
        b.api.answer = VaultActionResult.NEEDS_UNCOMPARED_WARNING
        var got: VaultActionResult? = null
        b.actions.addContact(bob.id.removePrefix(ADD_AT).toLong()) { got = it }
        b.seen()
        assertEquals(VaultActionResult.NEEDS_UNCOMPARED_WARNING, got)
        assertEquals(1, b.api.added.size)
        assertEquals(listOf("uid-ann"), b.api.members?.members?.map { it.userId }, "nobody added")
        val said = assertNotNull(b.m.saidOn(b.api.snapshot), "said")
        assertEquals<Any?>(VaultActionResult.NEEDS_UNCOMPARED_WARNING, said.result)
        val ids = b.ids()
        assertTrue(ids.indexOf(WARNING_LINE) > ids.indexOf(TITLE), "under the title")
        assertEquals(listOf(bob.id), b.adds(), "the press stands")
        b.tap(ids.single { it.startsWith(WARNING_CANCEL) })
        assertEquals(listOf("cancel"), b.api.other)
        assertNull(b.api.warning)

        b.tap(bob)
        assertNotNull(b.api.warning, "the bed: raised again")
        b.now += HOLD
        b.ids()
        b.now += HOLD
        b.tap(b.ids().single { it.startsWith(WARNING_SHARE) })
        assertEquals(listOf("cancel", "share"), b.api.other)
        b.crashes.none()
    }

    /** Attack: a done add that leaves the person's press, or moves the others' numbers or holds. */
    @Test
    fun afterDoneTheNewMembersPressIsGoneAndTheOthersKeepTheirNumbersAndHolds() {
        val b = Bed()
        b.ready(listOf(contact("bob", "Bob"), contact("cid", "Cid"), contact("dan", "Dan")), person("ann", "Ann"))
        b.openContacts()
        val before = b.adds()
        b.now += HOLD
        b.tap(before[0])
        assertEquals(listOf("uid-bob"), b.asked())
        assertEquals(before.drop(1), b.adds(), "the others keep their numbers")
        b.tap(before[1])
        assertEquals(listOf("uid-bob", "uid-cid"), b.asked(), "the others keep their holds")
        b.crashes.none()
    }

    /** Attack: an ask while awaited, busy, covered, after a lock, with the contacts closed or no list; a hold kept over a cover or a lock; a bad number. */
    @Test
    fun nothingIsAskedWhenThePageIsNotFreeAndTheHoldStartsAnewBackOnThePage() {
        val b = Bed()
        val gone = MemberRow(VAULT_A, "uid-gone", PersonName.Contact("Gone"), RoleInVault.READER, true)
        b.ready(listOf(contact("bob", "Bob")), person("ann", "Ann"), gone)
        b.openContacts()
        val bob = b.press(b.adds().single())
        val n = bob.id.removePrefix(ADD_AT).toLong()
        b.now += HOLD
        b.ids()
        val gate = b.api.hold()
        b.tap("vault.sharing.members.unlist." + b.actions.memberNumber(gone))
        assertEquals(listOf("remove"), b.api.other, "the bed: another ask awaited")
        assertFalse(b.press(bob.id).enabled, "awaited")
        b.tap(bob)
        b.actions.addContact(n) {}
        b.seen()
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.api.gate = null
        b.api.busy = true
        b.seen()
        assertFalse(b.press(bob.id).enabled, "busy")
        b.tap(bob)
        b.actions.addContact(n) {}
        b.seen()
        b.api.busy = false
        b.seen()
        var bad = 0
        for (k in listOf(0L, -1L, n + 1000L)) {
            bad += 1
            assertTrue(bad <= 3, "the loop's bound")
            b.actions.addContact(k) {}
            b.seen()
        }
        assertEquals(emptyList(), b.asked(), "awaited, busy, a bad number")

        b.lock()
        b.tap(bob)
        b.actions.addContact(n) {}
        b.seen()
        assertEquals(emptyList(), b.asked(), "after a lock")
        b.unlock()
        b.ready(listOf(contact("bob", "Bob")), person("ann", "Ann"))
        b.openContacts()
        val again = b.press(b.adds().single())
        b.tap(again)
        assertEquals(emptyList(), b.asked(), "after a lock the hold starts anew")
        b.now += HOLD
        b.tap(again)
        assertEquals(listOf("uid-bob"), b.asked(), "the bed: after the hold")
        b.crashes.none()

        val c = Bed()
        c.ready(listOf(contact("bob", "Bob")), person("ann", "Ann"))
        c.openContacts()
        val kept = c.press(c.adds().single())
        c.now += HOLD
        c.m.act { contacts.closeContacts() }
        c.seen()
        assertTrue(ADD in c.ids(), "the bed: the contacts closed")
        c.tap(kept)
        c.actions.addContact(kept.id.removePrefix(ADD_AT).toLong()) {}
        c.seen()
        c.tap(CLOSE)
        c.tap(kept)
        c.actions.addContact(kept.id.removePrefix(ADD_AT).toLong()) {}
        c.seen()
        assertEquals(emptyList(), c.asked(), "contacts closed, no list")
        c.crashes.none()
    }

    /** Attack: an item, the Trash or Settings over the page with no snapshot seen between, and a hold that outlives it. */
    @Test
    fun aCoverAsksNothingAndTheHoldStartsAnewAfterIt() {
        val covers = listOf<Triple<String, (IphoneActions, String) -> Unit, (IphoneActions) -> Unit>>(
            Triple("item", { x, id -> x.openItem(id) }, { it.closeItem() }),
            Triple("trash", { x, _ -> x.openTrash {} }, { it.closeTrash() }),
            Triple("settings", { x, _ -> x.openSettings() }, { it.closeSettings() }),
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
            b.ready(listOf(contact("bob", "Bob")), person("ann", "Ann"))
            b.openContacts()
            val bob = b.press(b.adds().single())
            b.now += HOLD
            open(b.actions, id)
            if (!b.actions.sharingCreateFree) opened += name
            bob.tap.press(emptyMap())
            b.actions.addContact(bob.id.removePrefix(ADD_AT).toLong()) {}
            assertEquals(emptyList(), b.asked(), "under $name")
            close(b.actions)
            b.tap(bob.id)
            assertEquals(emptyList(), b.asked(), "after $name the hold starts anew")
            b.now += HOLD
            b.tap(bob.id)
            assertEquals(listOf("uid-bob"), b.asked(), "the bed: free again after $name")
            b.crashes.none()
        }
        assertEquals(listOf("item", "trash", "settings"), opened, "covers that really opened")
    }

    /** Attack: a road that hands another role, an id twice or without the prefix, a new call with no fault row. */
    @Test
    fun onlyReaderIsHandedAndTheNewIdsStandOnceWithTheirFaultRows() {
        var rows = 0
        for (name in listOf("actions.contactNumber", "actions.addContact", "actions.addDrawn")) {
            rows += 1
            assertTrue(rows <= 3, "the loop's bound")
            assertEquals(1, faultRows.count { it.name == name }, name)
        }
        val b = Bed()
        val people = (0 until 6).map { contact("p$it", "Same") }
        b.ready(people + contact("p0", "Same"), person("ann", "Same"))
        b.openContacts()
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice")
        val adds = b.adds()
        assertEquals(6, adds.size)
        b.now += HOLD
        var bounded = 0
        for (id in adds) {
            bounded += 1
            assertTrue(bounded <= 6, "the loop's bound")
            b.tap(id)
        }
        assertEquals(6, b.api.added.size)
        assertTrue(b.api.added.all { it.third == MemberRole.READER }, "reader only")
        assertEquals(emptyList(), b.adds(), "everybody is a member")
        assertEquals(emptyList(), b.api.other.filter { it == "role" || it == "offer" })
        b.crashes.none()
    }
}
