package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.ContactsScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.trust.MemberRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * While one of the account's own screens hides the vault's pages (the links, comparing, a move, a device link), the
 * Sharing page asks the engine nothing: neither a press kept from before nor a direct call of the model, and every hold
 * of a press that adds a contact starts anew once the screen is closed. The rows and the model read that from one rule.
 */
class IphoneSharingHiddenPageTest {
    /** The fake world, with the shared vaults, the members and the contacts the case sets, and every ask of the page noted. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        var people: List<ContactRow> = emptyList()
        val asked = ArrayList<String>()

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
                asked += "add/" + screen.vault.vaultId + "/" + contact.userId
                return VaultActionResult.DONE
            }

            override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
                asked += "role/" + member.userId
                return VaultActionResult.DONE
            }

            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                asked += "remove/" + member.userId
                return VaultActionResult.DONE
            }

            override suspend fun offerOwnership(member: MemberRow): VaultActionResult {
                asked += "offer/" + member.userId
                return VaultActionResult.DONE
            }

            override suspend fun createVault(name: String): VaultActionResult {
                asked += "create"
                return VaultActionResult.DONE
            }

            override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
                asked += "copy/" + vault.vaultId
                return VaultActionResult.DONE
            }

            override fun closeMembers() {
                members = null
            }
        }

        inner class Contacts(val inner: ContactsApi) : ContactsApi by inner {
            override suspend fun openContacts(): PlainResult {
                asked += "contacts"
                return inner.openContacts()
            }
        }

        override val vaults: SharedVaultsApi
            get() = Vaults(fake.vaults)

        override val contacts: ContactsApi
            get() = Contacts(fake.contacts)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withAccount(a, rows ?: a.vaults, members, if (a.contacts != null) ContactsScreen(people, false) else null) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, s.busy)
            }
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
        fun all(): List<IphoneRow> = rowsWithMenus(drawn())
        fun ids(): List<String> = all().map { it.id }
        fun pressIds(): List<String> = all().filterIsInstance<IphoneRow.Press>().map { it.id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun adds(): List<String> = pressIds().filter { it.startsWith(ADD_AT) }
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }

        fun tap(id: String, typed: Map<String, String> = emptyMap()) {
            press(id).tap.press(typed)
            seen()
        }

        fun <R : IntentResult> engine(block: suspend AppApi.() -> R) {
            m.run(block)
            seen()
        }

        /** The Sharing page with vault A's members listed, the contacts closed. */
        fun page(vararg who: MemberRow) {
            actions.openSharing()
            seen()
            api.rows = listOf(vault(VAULT_A))
            seen()
            api.members = MembersScreen(vault(VAULT_A), who.toList(), false, true)
            seen()
        }

        /** The page as [page] leaves it, then the contacts opened under the members list. */
        fun ready(people: List<ContactRow>, vararg who: MemberRow) {
            page(*who)
            api.people = people
            tap(IphoneSharingRows.MEMBERS_ADD)
            assertNotNull(api.snapshot.account?.contacts, "the bed: contacts open")
            api.asked.clear()
        }

        /** Whether the rows draw the vault's pages, and with them the Sharing page, for the snapshot that stands. */
        fun rowsDrawPage(): Boolean {
            val s = api.snapshot
            return IphoneVaultRows.shows(m.placeOf(s), s)
        }
    }

    /** One of the account's own screens: how the fake world raises it, how it is seen standing, and how it closes. */
    private class Cover(
        val what: String,
        val open: Bed.() -> Unit,
        val stands: (AccountSnapshot) -> Boolean,
        val close: Bed.() -> Unit,
    )

    private val covers = listOf(
        Cover("links", { engine { links.openLinks() } }, { it.links != null }, { api.links.closeLinks(); seen() }),
        Cover(
            "comparing",
            {
                val c = assertNotNull(api.fake.snapshot.account?.contacts?.contacts?.firstOrNull(), "the bed: a contact of the fake world")
                engine { contacts.openCompare(c) }
            },
            { it.comparing != null },
            { api.contacts.closeCompare(); seen() },
        ),
        Cover(
            "moving",
            {
                val v = assertNotNull(
                    api.fake.snapshot.account?.vaults?.firstOrNull { it.role == RoleInVault.OWNER && it.log == VaultLogState.VERIFIED && it.purgeAtMs == 0L },
                    "the bed: a vault of the fake world this account owns",
                )
                engine { vaults.openMoveEverything(v) }
            },
            { it.moving != null },
            { api.vaults.closeMoveEverything(); seen() },
        ),
        Cover("deviceLink", { engine { devices.startDeviceLink() } }, { it.deviceLink != null }, {
            engine { devices.cancelDeviceLink() }
            api.devices.dismissDeviceLink()
            seen()
        }),
    )

    @Test
    fun anAccountScreenOverThePageStopsTheAddPressAndRestartsItsHold() {
        assertTrue(covers.size <= BOUND)
        for (i in 0 until minOf(covers.size, BOUND)) {
            val cover = covers[i]
            val b = Bed()
            b.ready(listOf(contact("bob", "Bob")), person("ann", "Ann"))
            val bob = b.press(b.adds().single())
            val n = bob.id.removePrefix(ADD_AT).toLong()
            b.now += HOLD
            b.pressIds()
            cover.open(b)
            assertTrue(cover.stands(assertNotNull(b.api.snapshot.account)), "the bed: ${cover.what} stands")
            b.pressIds()
            bob.tap.press(emptyMap())
            b.seen()
            b.actions.addContact(n) {}
            b.seen()
            assertEquals(emptyList(), b.api.asked, "${cover.what}: kept tap and direct call")
            cover.close(b)
            assertFalse(cover.stands(assertNotNull(b.api.snapshot.account)), "the bed: ${cover.what} closed")
            val again = b.adds().single()
            b.tap(again)
            assertEquals(emptyList(), b.api.asked, "${cover.what}: the hold starts anew once closed")
            b.now += HOLD
            b.pressIds()
            b.tap(again)
            assertEquals(listOf("add/$VAULT_A/uid-bob"), b.api.asked, "${cover.what}: acts after its new hold")
        }
    }

    /** A press of the page: what makes it ready to ask, the press kept then, and the model's own call. */
    private class PagePress(
        val what: String,
        val ready: Bed.() -> String,
        val typed: Map<String, String>,
        val direct: Bed.() -> Unit,
    )

    private fun questionYes(b: Bed, first: String): String {
        val before = b.ids().toSet()
        b.tap(first)
        b.now += HOLD
        val fresh = b.pressIds().filter { it !in before }
        return assertNotNull(fresh.singleOrNull { it.endsWith("." + IphoneSharingRows.COPY_YES) }, "the bed: the question of $first, among $fresh")
    }

    private val pagePresses = listOf(
        PagePress("unlist", { pressIds().first { it.startsWith(IphoneSharingRows.MEMBER_UNLIST + ".") } }, emptyMap(), {
            actions.unlistMember(actions.memberNumber(GONE)) {}
        }),
        PagePress("role", { questionYes(this, pressIds().first { it.startsWith(IphoneSharingRows.MEMBER_ROLE + ".") }) }, emptyMap(), {
            actions.confirmRoleChange(actions.memberNumber(ANN)) {}
        }),
        PagePress("remove", { questionYes(this, pressIds().first { it.startsWith(IphoneSharingRows.MEMBER_REMOVE + ".") }) }, emptyMap(), {
            actions.confirmRemoveMember(actions.memberNumber(ANN)) {}
        }),
        PagePress("offer", { questionYes(this, pressIds().first { it.startsWith(IphoneSharingRows.MEMBER_OFFER + ".") }) }, emptyMap(), {
            actions.confirmOwnershipOffer(actions.memberNumber(ANN)) {}
        }),
        PagePress("addSomeone", { IphoneSharingRows.MEMBERS_ADD }, emptyMap(), { actions.addSomeone {} }),
        PagePress("create", { IphoneSharingRows.CREATE }, mapOf(IphoneSharingRows.CREATE_NAME to NEW_NAME), {
            actions.createSharedVault(NEW_NAME) {}
        }),
        PagePress("copy", { pressIds().first { it.endsWith("." + IphoneSharingRows.COPY_ITEMS) } }, emptyMap(), {
            actions.saveItemsElsewhere(VAULT_A) {}
            actions.confirmSaveItemsElsewhere(VAULT_A) {}
        }),
    )

    @Test
    fun withTheLinksOpenNoPressOfThePageAsks() {
        assertTrue(pagePresses.size <= BOUND)
        val asked = ArrayList<String>()
        for (i in 0 until minOf(pagePresses.size, BOUND)) {
            val p = pagePresses[i]
            val b = Bed()
            b.page(ANN, GONE)
            b.api.asked.clear()
            val id = p.ready(b)
            b.now += HOLD
            val kept = b.press(id)
            b.api.asked.clear()
            b.engine { links.openLinks() }
            assertNotNull(b.api.snapshot.account?.links, "the bed: links open")
            b.pressIds()
            kept.tap.press(p.typed)
            b.seen()
            p.direct(b)
            b.seen()
            if (b.api.asked.isNotEmpty()) asked += p.what + "=" + b.api.asked
        }
        assertEquals(emptyList(), asked, "kept taps and direct calls under the links")
    }

    @Test
    fun theRowsAndTheModelAgreeWhetherThePageStands() {
        assertTrue(covers.size <= BOUND)
        for (i in 0 until minOf(covers.size, BOUND)) {
            val cover = covers[i]
            val b = Bed()
            b.ready(listOf(contact("bob", "Bob")), person("ann", "Ann"))
            assertTrue(b.rowsDrawPage(), "${cover.what}: rows before")
            assertTrue(b.m.sharingCreateFree(), "${cover.what}: model before")
            cover.open(b)
            assertTrue(cover.stands(assertNotNull(b.api.snapshot.account)), "the bed: ${cover.what} stands")
            assertFalse(b.rowsDrawPage(), "${cover.what}: rows while it stands")
            assertFalse(b.m.sharingCreateFree(), "${cover.what}: model while it stands")
            cover.close(b)
            assertTrue(b.rowsDrawPage(), "${cover.what}: rows once closed")
            assertTrue(b.m.sharingCreateFree(), "${cover.what}: model once closed")
        }
    }

    @Test
    fun contactsOpenUnderTheMembersHideNothing() {
        val b = Bed()
        b.ready(listOf(contact("bob", "Bob")), person("ann", "Ann"))
        assertTrue(b.rowsDrawPage())
        assertTrue(b.m.sharingCreateFree())
        val bob = b.adds().single()
        b.now += HOLD
        b.pressIds()
        b.tap(bob)
        assertEquals(listOf("add/$VAULT_A/uid-bob"), b.api.asked)
    }

    private companion object {
        const val ADD_AT = IphoneSharingRows.MEMBERS_ADD + "."
        const val VAULT_A = "vault-a"
        const val NEW_NAME = "Team two"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        const val BOUND = 16

        fun person(user: String, name: String, gone: Boolean = false) =
            MemberRow(VAULT_A, "uid-$user", PersonName.Contact(name), RoleInVault.READER, gone)

        val ANN = person("ann", "Ann")
        val GONE = person("dan", "Dan", gone = true)

        fun contact(user: String, name: String) = ContactRow("uid-$user", name, 0L, true, true, "", false)

        fun vault(vaultId: String) = SharedVaultRow(
            vaultId = vaultId, name = "Team", role = RoleInVault.OWNER, log = VaultLogState.VERIFIED, owner = null,
            sharedBy = null, senderToConfirm = null, historyHint = false, ownerOutOfSpace = false, purgeAtMs = 0L,
            heldUntilMs = 0L, removedByOwner = false, offer = null, changeWaiting = false, writable = true,
            canSaveElsewhere = true, canRemoveFromDevice = true, deleted = false,
        )

        fun withAccount(a: AccountSnapshot, v: List<SharedVaultRow>, m: MembersScreen?, c: ContactsScreen?) = AccountSnapshot(
            email = a.email, accountId = a.accountId, operatorAccount = a.operatorAccount, serverStopped = a.serverStopped,
            prompts = a.prompts, vaults = v, contacts = c, comparing = a.comparing, links = a.links,
            opened = a.opened, members = m, shareWarning = a.shareWarning, moving = a.moving, devices = a.devices,
            deviceLink = a.deviceLink, recovery = a.recovery, kit = a.kit, deletion = a.deletion, quickUnlock = a.quickUnlock,
            policy = a.policy, twoStep = a.twoStep, kitAfterMove = a.kitAfterMove, contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer, sessionNotConfirmed = a.sessionNotConfirmed, endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed, liveUpdates = a.liveUpdates, unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside, signInNotice = a.signInNotice, kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes, waitingNotices = a.waitingNotices, restoredStop = a.restoredStop,
        )
    }
}
