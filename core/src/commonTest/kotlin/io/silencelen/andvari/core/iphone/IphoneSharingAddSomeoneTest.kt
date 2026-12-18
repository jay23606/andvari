package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IphoneSharingAddSomeoneTest {
    /**
     * The fake, whose snapshot can say busy and carries the case's own shared vaults and members screen, whose contacts
     * count every opening (held by a gate, answered as the case says) and every close, and whose shared vaults record
     * every other ask a press of the page could reach.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        val removed = ArrayList<MemberRow>()
        val other = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var contactsGate: CompletableDeferred<PlainResult>? = null
        var answer: PlainResult = PlainResult.DONE
        var contactAsks = 0
        var closes = 0

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                removed += member
                return gate?.await() ?: VaultActionResult.DONE
            }

            override suspend fun offerOwnership(member: MemberRow): VaultActionResult {
                other += "offer"
                return VaultActionResult.DONE
            }

            override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
                other += "role"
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
        }

        /** Held before the contacts open, where a case wants the moment between the ask and the opening. */
        var openingGate: CompletableDeferred<Unit>? = null

        /** How many of the next closes of the contacts throw. */
        var closeFaults = 0

        /** Run inside every close of the contacts, before it closes or throws. */
        var duringClose: (() -> Unit)? = null

        /** A content handed in place of the fake's own one. */
        var contentNow: VaultContent? = null

        /** As the engine does: the contacts open before the answer is read, whatever it answers. */
        inner class Contacts(val inner: ContactsApi) : ContactsApi by inner {
            override suspend fun openContacts(): PlainResult {
                contactAsks += 1
                openingGate?.await()
                inner.openContacts()
                return contactsGate?.await() ?: answer
            }

            override fun closeContacts() {
                closes += 1
                duringClose?.invoke()
                if (closeFaults > 0) {
                    closeFaults -= 1
                    throw IllegalStateException()
                }
                inner.closeContacts()
            }
        }

        /** A new content over the same vault. */
        class Again(inner: VaultContent) : VaultContent by inner

        override val content: VaultContent?
            get() = contentNow ?: fake.content

        override val vaults: SharedVaultsApi
            get() = Vaults(fake.vaults)

        override val contacts: ContactsApi
            get() = Contacts(fake.contacts)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withAccount(a, rows ?: a.vaults, members) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gate = it }

        fun holdContacts(): CompletableDeferred<PlainResult> = CompletableDeferred<PlainResult>().also { contactsGate = it }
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
            screens.actions.openSharing()
            seen()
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

        /** The page with vault A listed and, where [who] names any, its members listed, managed as [manage] says. */
        fun ready(vararg who: MemberRow, manage: Boolean = true): SharedVaultRow {
            open()
            val a = vault(VAULT_A)
            api.rows = listOf(a, vault(VAULT_B))
            seen()
            if (who.isNotEmpty()) put(a, manage, *who)
            return a
        }

        /** The contacts opened by another road than the page's press. */
        fun elsewhere() {
            m.run({ contacts.openContacts() })
            seen()
        }

        fun contactsOpen(): Boolean = api.snapshot.account?.contacts != null

        /** Five snapshots more, with nothing changed between them. */
        fun settle() {
            var bounded = 0
            while (bounded < 5) {
                bounded += 1
                seen()
            }
        }

        /** Whether the vault's pages show for the snapshot now. */
        fun shows(): Boolean {
            val s = api.snapshot
            return IphoneVaultRows.shows(m.placeOf(s), s)
        }

        /** The answer that was said on the screen on show, by what the model says for [r]. */
        fun saidAs(r: PlainResult) {
            val said = assertNotNull(m.saidOn(api.snapshot), "said on the screen on show: $r")
            assertEquals<Any?>(r, said.result, "$r")
            val expected = assertNotNull(m.wordsFor(r), "$r has words")
            assertEquals(expected.own, said.words.own, "$r")
            assertEquals(expected.key, said.words.key, "$r")
            assertEquals(expected.line, said.words.line, "$r")
        }
    }

    private companion object {
        const val TITLE = "vault.sharing.title"
        const val M = "vault.sharing.members."
        const val ADD = "vault.sharing.members.add"
        const val CLOSE = "vault.sharing.members.close"
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        fun person(user: String, name: String, gone: Boolean = false) =
            MemberRow(VAULT_A, "uid-$user", PersonName.Contact(name), RoleInVault.READER, gone)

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

        fun withAccount(a: AccountSnapshot, v: List<SharedVaultRow>, m: MembersScreen?) = AccountSnapshot(
            email = a.email, accountId = a.accountId, operatorAccount = a.operatorAccount, serverStopped = a.serverStopped,
            prompts = a.prompts, vaults = v, contacts = a.contacts, comparing = a.comparing, links = a.links,
            opened = a.opened, members = m, shareWarning = a.shareWarning, moving = a.moving, devices = a.devices,
            deviceLink = a.deviceLink, recovery = a.recovery, kit = a.kit, deletion = a.deletion, quickUnlock = a.quickUnlock,
            policy = a.policy, twoStep = a.twoStep, kitAfterMove = a.kitAfterMove, contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer, sessionNotConfirmed = a.sessionNotConfirmed, endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed, liveUpdates = a.liveUpdates, unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside, signInNotice = a.signInNotice, kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes, waitingNotices = a.waitingNotices, restoredStop = a.restoredStop,
        )
    }

    /** Attack: the press for a reader or a writer, with no members list, or while the contacts are open. */
    @Test
    fun theOpeningPressStandsAboveCloseOnlyForAManagerWhileTheContactsAreClosed() {
        val b = Bed()
        val a = b.ready()
        assertFalse(ADD in b.ids(), "no members list")
        val ann = person("ann", "Ann")
        b.put(a, true, ann)
        val ids = b.ids()
        assertEquals(1, ids.count { it == ADD })
        assertEquals(ids.indexOf(CLOSE) - 1, ids.indexOf(ADD), "directly above Close")
        assertTrue(b.press(ADD).enabled)
        var bounded = 0
        for (role in listOf(RoleInVault.READER, RoleInVault.WRITER)) {
            bounded += 1
            assertTrue(bounded <= 2, "the loop's bound")
            b.put(vault(VAULT_A, role), false, ann)
            val drawn = b.ids()
            assertTrue(CLOSE in drawn,"the bed: the list stands for $role")
            assertFalse(ADD in drawn, "$role")
        }
        b.put(a, true, ann)
        b.elsewhere()
        assertTrue(b.contactsOpen(), "the bed: the contacts open")
        val open = b.ids()
        assertTrue(CLOSE in open, "Close stands")
        assertFalse(ADD in open, "with the contacts open")
        b.crashes.none()
    }

    /** Attack: a second tap, a kept tap or a direct call while awaited; a done answer that speaks; a failure that hides the press. */
    @Test
    fun aTapAsksOnceAndOnlyAnAnswerThatIsNotDoneIsSaid() {
        val b = Bed()
        b.ready(person("ann", "Ann"))
        val add = b.press(ADD)
        val gate = CompletableDeferred<Unit>().also { b.api.openingGate = it }
        b.tap(add)
        assertEquals(1, b.api.contactAsks)
        assertFalse(b.press(ADD).enabled, "awaited")
        b.tap(add)
        b.tap(ADD)
        b.actions.addSomeone {}
        b.seen()
        assertEquals(1, b.api.contactAsks, "awaited")
        gate.complete(Unit)
        b.seen()
        assertNull(b.m.saidOn(b.api.snapshot), "done says nothing")
        assertTrue(b.contactsOpen())
        assertFalse(ADD in b.ids(), "the press is gone")
        b.tap(add)
        b.actions.addSomeone {}
        b.seen()
        assertEquals(1, b.api.contactAsks, "with the contacts open")
        b.crashes.none()

        val c = Bed()
        c.ready(person("ann", "Ann"))
        c.api.answer = PlainResult.UNREACHABLE
        var got: PlainResult? = null
        c.actions.addSomeone { got = it }
        c.seen()
        assertEquals(1, c.api.contactAsks)
        assertEquals(PlainResult.UNREACHABLE, got)
        c.saidAs(PlainResult.UNREACHABLE)
        assertTrue(c.contactsOpen(), "left open, as the engine leaves them")
        assertFalse(ADD in c.ids(), "no press while they are open")
        c.m.act { contacts.closeContacts() }
        c.seen()
        assertFalse(c.contactsOpen())
        assertTrue(c.press(ADD).enabled, "the press stands again")
        c.tap(ADD)
        assertEquals(2, c.api.contactAsks, "asked again")
        c.crashes.none()
    }

    /** Attack: another ask awaited, the engine busy, a lock, no members list. */
    @Test
    fun nothingIsAskedWhileAnotherAskIsAwaitedBusyLockedOrWithNoMembersList() {
        val b = Bed()
        val gone = person("gone", "Gone", gone = true)
        b.ready(gone)
        val add = b.press(ADD)
        b.now += HOLD
        val gate = b.api.hold()
        b.tap(M + "unlist." + b.actions.memberNumber(gone))
        assertEquals(1, b.api.removed.size, "the bed: another ask awaited")
        assertFalse(b.press(ADD).enabled, "awaited")
        b.tap(add)
        b.actions.addSomeone {}
        b.seen()
        assertEquals(0, b.api.contactAsks, "awaited")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.api.gate = null

        b.api.busy = true
        b.seen()
        assertFalse(b.press(ADD).enabled, "busy")
        b.tap(add)
        b.actions.addSomeone {}
        b.seen()
        assertEquals(0, b.api.contactAsks, "busy")
        b.api.busy = false
        b.seen()

        b.lock()
        add.tap.press(emptyMap())
        b.actions.addSomeone {}
        b.seen()
        assertEquals(0, b.api.contactAsks, "after a lock")
        b.crashes.none()

        val n = Bed()
        n.ready()
        n.actions.addSomeone {}
        n.seen()
        assertEquals(0, n.api.contactAsks, "no members list")
        n.crashes.none()
    }

    /** Attack: an item, the Trash or Password health over the page with no snapshot seen between. */
    @Test
    fun aCoverOverThePageAsksNothing() {
        val covers = listOf<Triple<String, (IphoneActions, String) -> Unit, (IphoneActions) -> Unit>>(
            Triple("item", { x, id -> x.openItem(id) }, { it.closeItem() }),
            Triple("trash", { x, _ -> x.openTrash {} }, { it.closeTrash() }),
            Triple("health", { x, _ -> x.openHealth() }, { it.closeHealth() }),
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
            b.ready(person("ann", "Ann"))
            val add = b.press(ADD)
            open(b.actions, id)
            if (!b.actions.sharingCreateFree) opened += name
            add.tap.press(emptyMap())
            b.actions.addSomeone {}
            assertEquals(0, b.api.contactAsks, "under $name")
            close(b.actions)
            b.tap(ADD)
            assertEquals(1, b.api.contactAsks, "the bed: free again after $name")
            b.crashes.none()
        }
        assertEquals(listOf("item", "trash", "health"), opened, "covers that really opened")
    }

    /** Attack: the contacts open hiding the pages under a members list, or showing them with none. */
    @Test
    fun withTheContactsOpenThePagesDrawWhileAMembersListStandsAndAreHiddenWithoutOne() {
        val b = Bed()
        b.ready(person("ann", "Ann"))
        val screen = assertNotNull(b.api.members)
        val page = b.ids()
        assertEquals(page.indexOf(IphoneSharingRows.PEOPLE_OPEN) + 1, page.indexOf(IphoneSharingRows.LINKS), "the people's press, then the links' press: $page")
        assertTrue(page.none { it.startsWith("vault.sharing.") && it.endsWith(".notDrawn") }, "no quiet line of the page: $page")
        b.actions.closeSharing()
        b.seen()
        b.api.members = screen
        b.seen()
        val list = b.ids()
        assertTrue(IphoneVaultRows.SEARCH in list, "the bed: the vault's list")
        b.actions.openSettings()
        b.seen()
        val settings = b.ids()
        b.actions.closeSettings()
        b.seen()

        b.elsewhere()
        assertTrue(b.contactsOpen(), "the bed: the contacts open")
        assertTrue(b.shows(), "the vault's list shows")
        assertEquals(list, b.ids(), "the vault's list")
        b.actions.openSettings()
        b.seen()
        assertTrue(b.shows(), "Settings shows")
        assertEquals(settings, b.ids(), "Settings")
        b.actions.closeSettings()
        b.seen()
        b.open()
        assertTrue(b.shows(), "the Sharing page shows")
        // With the contacts open, the presses that add them stand in the opening press's place, and the presses that open
        // a comparison of codes stand at the page's end, in place of the press that opens the people.
        assertEquals(page.filter { it != ADD && it != IphoneSharingRows.PEOPLE_OPEN }, b.ids().filter { !it.startsWith("$ADD.") && !it.startsWith("vault.sharing.compare.") }, "the Sharing page")

        b.api.members = null
        b.seen()
        assertTrue(b.contactsOpen(), "the bed: still open")
        assertFalse(b.shows(), "hidden with no members list")
        b.actions.closeSharing()
        b.seen()
        assertFalse(b.shows(), "the list hidden with no members list")
        b.crashes.none()
    }

    /** Attack: a Close that leaves the contacts open, or one that asks about contacts that are not open. */
    @Test
    fun closeClosesTheMembersListAndTheContacts() {
        val b = Bed()
        b.ready(person("ann", "Ann"))
        b.elsewhere()
        assertTrue(b.contactsOpen(), "the bed: the contacts open")
        b.press(CLOSE).tap.press(emptyMap())
        assertEquals(1, b.api.closes, "the contacts closed with the list")
        assertNull(b.api.members)
        b.seen()
        assertFalse(b.contactsOpen())
        assertTrue(b.shows(), "the pages show")
        val ids = b.ids()
        assertTrue(TITLE in ids, "the page draws")
        assertFalse(CLOSE in ids, "no members list")
        b.crashes.none()

        val p = Bed()
        p.ready(person("ann", "Ann"))
        p.tap(ADD)
        assertTrue(p.contactsOpen(), "the bed: opened by the press")
        p.press(CLOSE).tap.press(emptyMap())
        assertEquals(1, p.api.closes, "the contacts closed with the list")
        assertNull(p.api.members)
        p.seen()
        assertEquals(1, p.api.closes, "once")
        assertFalse(p.contactsOpen())
        assertTrue(TITLE in p.ids(), "the page draws")
        p.crashes.none()

        val n = Bed()
        n.ready(person("ann", "Ann"))
        n.tap(CLOSE)
        assertNull(n.api.members)
        assertEquals(0, n.api.closes, "nothing asked about contacts not open")
        n.crashes.none()
    }

    /** Attack: the list ending under contacts this page opened; contacts of another road closed by the model. */
    @Test
    fun theListGoingClosesOnlyTheContactsThisPageOpened() {
        val b = Bed()
        b.ready(person("ann", "Ann"))
        b.tap(ADD)
        assertTrue(b.contactsOpen(), "the bed: opened by the press")
        b.api.members = null
        b.seen()
        assertEquals(1, b.api.closes)
        assertFalse(b.contactsOpen())
        assertTrue(b.shows(), "the pages draw again")
        assertTrue(TITLE in b.ids(), "the page draws again")
        b.seen()
        assertEquals(1, b.api.closes, "once")
        b.crashes.none()

        val s = Bed()
        s.ready(person("ann", "Ann"))
        s.tap(ADD)
        s.actions.closeSharing()
        s.seen()
        assertFalse(s.contactsOpen(), "the way back")
        assertTrue(s.shows(), "the vault's list shows")
        assertTrue(IphoneVaultRows.SEARCH in s.ids(), "the vault's list draws")
        s.crashes.none()

        val o = Bed()
        o.ready(person("ann", "Ann"))
        o.elsewhere()
        o.api.members = null
        o.seen()
        assertEquals(0, o.api.closes, "another road")
        assertTrue(o.contactsOpen())
        o.crashes.none()

        val l = Bed()
        l.ready(person("ann", "Ann"))
        l.tap(ADD)
        l.m.act { contacts.closeContacts() }
        l.seen()
        assertEquals(1, l.api.closes, "the bed: closed by another road")
        l.elsewhere()
        l.api.members = null
        l.seen()
        assertEquals(1, l.api.closes, "a later opening of another road")
        assertTrue(l.contactsOpen())
        l.crashes.none()
    }

    /** Attack: a road to adding a member, an id twice, a call with no fault row. */
    @Test
    fun noRoadAddsAMemberAndTheNewIdStandsOnceWithItsFaultRow() {
        assertEquals(1, faultRows.count { it.name == "actions.addSomeone" }, "actions.addSomeone")
        val b = Bed()
        val people = (0 until 6).map { person("p$it", "Same", gone = it % 5 == 2) }
        b.ready(*people.toTypedArray())
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice")
        assertEquals(1, ids.count { it == ADD })
        b.tap(ADD)
        b.api.members = null
        b.seen()
        b.put(vault(VAULT_A), true, *people.toTypedArray())
        b.tap(ADD)
        assertFalse("add" in b.api.other, "no member added")
        b.crashes.none()
    }

    /** Attack: an ask that fails after the engine opened the contacts, then the way back, leaving the pages hidden. */
    @Test
    fun aFaultAfterTheOpeningThenTheWayBackClosesTheContacts() {
        val b = Bed()
        b.ready(person("ann", "Ann"))
        val gate = b.api.holdContacts()
        b.actions.addSomeone {}
        b.seen()
        assertTrue(b.contactsOpen(), "the bed: open while awaited")
        gate.completeExceptionally(IllegalStateException())
        b.seen()
        assertTrue(b.contactsOpen(), "the members list still stands")
        assertTrue(b.shows(), "the pages draw under the list")
        b.actions.closeSharing()
        b.settle()
        assertNull(b.api.members, "the bed: the way back closed the list")
        assertEquals(1, b.api.closes, "closed once")
        assertFalse(b.contactsOpen())
        assertTrue(b.shows(), "the pages draw")
    }

    /** Attack: the way back while the ask is awaited, then the ask throws. */
    @Test
    fun theWayBackWhileTheAskIsAwaitedThenAFaultClosesTheContacts() {
        val b = Bed()
        b.ready(person("ann", "Ann"))
        val gate = b.api.holdContacts()
        b.actions.addSomeone {}
        b.seen()
        assertTrue(b.contactsOpen(), "the bed: open while awaited")
        b.actions.closeSharing()
        b.seen()
        assertNull(b.api.members, "the bed: the way back closed the list")
        gate.completeExceptionally(IllegalStateException())
        b.settle()
        assertFalse(b.contactsOpen())
        assertTrue(b.shows(), "the pages draw")
        val closes = b.api.closes
        assertTrue(closes in 1..2, "closed, at most once on each side of the answer: $closes")
        b.settle()
        assertEquals(closes, b.api.closes, "nothing more once closed")
    }

    /** Attack: a close of the contacts that faults once and is never asked again; a second close while one is awaited. */
    @Test
    fun aCloseThatFaultsIsAskedAgainAtTheNextSnapshotAndNeverTwiceAtOnce() {
        val b = Bed()
        b.ready(person("ann", "Ann"))
        b.tap(ADD)
        assertTrue(b.contactsOpen(), "the bed: opened by the press")
        var inside = 0
        b.api.duringClose = {
            inside += 1
            b.seen()
        }
        b.api.closeFaults = 1
        b.api.members = null
        b.seen()
        assertEquals(1, b.api.closes, "one close, no second while it was awaited")
        assertEquals(1, inside)
        assertTrue(b.contactsOpen(), "the bed: the close faulted")
        assertFalse(b.shows(), "the bed: hidden while open")
        b.seen()
        assertEquals(2, b.api.closes, "asked again")
        assertEquals(2, inside, "no second while it was awaited")
        assertFalse(b.contactsOpen())
        assertTrue(b.shows(), "the pages draw")
        b.settle()
        assertEquals(2, b.api.closes, "nothing more once closed")
    }

    /** Attack: the note of the opening let go by a new content while the engine keeps the contacts and the list. */
    @Test
    fun aNewContentKeepsTheContactsThisPageOpenedClosingWithTheList() {
        val b = Bed()
        b.ready(person("ann", "Ann"))
        b.tap(ADD)
        assertTrue(b.contactsOpen(), "the bed: opened by the press")
        val first = assertNotNull(b.api.fake.content, "the bed: a content")
        b.api.contentNow = Api.Again(first)
        b.settle()
        assertEquals(0, b.api.closes, "the list stands")
        b.api.members = null
        b.seen()
        assertEquals(1, b.api.closes)
        assertFalse(b.contactsOpen())
        assertTrue(b.shows(), "the pages draw")
    }

    /** Attack: contacts of another road closed by the model; the note let go between the ask and the opening. */
    @Test
    fun anotherRoadIsNeverClosedAndTheMomentBeforeTheOpeningKeepsTheNote() {
        val o = Bed()
        o.ready(person("ann", "Ann"))
        o.elsewhere()
        o.api.members = null
        o.settle()
        assertEquals(0, o.api.closes, "another road")
        assertTrue(o.contactsOpen())
        o.crashes.none()

        val b = Bed()
        b.ready(person("ann", "Ann"))
        val opening = CompletableDeferred<Unit>().also { b.api.openingGate = it }
        val gate = b.api.holdContacts()
        b.actions.addSomeone {}
        b.settle()
        assertFalse(b.contactsOpen(), "the bed: not open yet")
        assertEquals(0, b.api.closes)
        opening.complete(Unit)
        b.seen()
        assertTrue(b.contactsOpen(), "the bed: open while awaited")
        b.api.members = null
        b.seen()
        assertEquals(1, b.api.closes, "closed while the answer is awaited")
        assertFalse(b.contactsOpen())
        assertTrue(b.shows(), "the pages draw")
        gate.complete(PlainResult.DONE)
        b.settle()
        assertEquals(1, b.api.closes, "nothing more once closed")
        b.crashes.none()
    }
}
