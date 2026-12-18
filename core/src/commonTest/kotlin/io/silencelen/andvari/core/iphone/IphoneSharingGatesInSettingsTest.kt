package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsScreen
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.trust.MemberRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The ten gates of the Sharing page's own asks read the order in which the pages are drawn. With the Sharing page on top,
 * alone over the list or opened inside Settings' sheet, each gate reads as it does with the page alone. With a page
 * drawn over it (an item's page, a new item's editor, the Trash, Password health, the import's first page), each gate is
 * closed: its question goes, and so does what a drawing would note for a hold, so that nothing of it acts once the cover
 * goes. Inside Settings' sheet a new item's editor does not open, and the Sharing page stays on top.
 */
class IphoneSharingGatesInSettingsTest {
    /** The fake world, with the shared vaults, the members, the people and the warning the case sets, and every ask of the page noted. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        var people: List<ContactRow> = emptyList()
        var warning: UncomparedShareWarning? = null
        val asked = ArrayList<String>()

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
                asked += "add/" + contact.userId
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

            override suspend fun leaveVault(vault: SharedVaultRow): VaultActionResult {
                asked += "leave/" + vault.vaultId
                return VaultActionResult.DONE
            }

            override fun removeFromThisDevice(vault: SharedVaultRow) {
                asked += "removeCopy/" + vault.vaultId
            }

            override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
                asked += "copy/" + vault.vaultId
                return VaultActionResult.DONE
            }

            override suspend fun confirmUncomparedShare(warning: UncomparedShareWarning): VaultActionResult {
                asked += "share/" + warning.vaultId
                if (this@Api.warning === warning) this@Api.warning = null
                return VaultActionResult.DONE
            }

            override fun closeMembers() {
                members = null
            }
        }

        override val vaults: SharedVaultsApi
            get() = Vaults(fake.vaults)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val contacts = if (a?.contacts != null) ContactsScreen(people, false) else null
                val account = if (a != null) withAccount(a, rows ?: a.vaults, members, contacts, warning) else null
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
        val item: String = assertNotNull(api.fake.fakeContent, "the bed: the vault is open").seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")

        /** The number of the warning a case raised, and of the contact a case's add press was drawn for. */
        var warningNumber = 0L
        var addNumber = 0L

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)

        /** The open vault's pages drawn from the snapshot that stands, as the phone draws them, with a form of their own. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }

        fun pressIds(): List<String> = rowsWithMenus(drawn()).filterIsInstance<IphoneRow.Press>().map { it.id }

        /** The press [id] tapped where it is drawn; false where it is not. */
        fun tapIfDrawn(id: String): Boolean {
            val p = rowsWithMenus(drawn()).firstOrNull { it.id == id } as? IphoneRow.Press ?: return false
            p.tap.press(emptyMap())
            seen()
            return true
        }

        /** The Sharing page on top: by the model's own call over the list, or, [inside], by the press of Settings' first section. */
        fun sharing(inside: Boolean): Boolean {
            if (inside) {
                actions.openSettings()
                seen()
                if (!m.settingsOnShow() || !tapIfDrawn(SettingsPages.SHARING)) return false
            } else {
                actions.openSharing()
                seen()
            }
            return m.sharingOnShow() && m.settingsOnShow() == inside
        }

        fun put(v: SharedVaultRow) {
            api.rows = listOf(v)
            seen()
        }

        fun members(vararg who: MemberRow) {
            api.members = MembersScreen(vault(), who.toList(), false, true)
            seen()
        }
    }

    /** A page drawn over the Sharing page: how it comes, how it goes, and whether it stands. */
    private class Cover(val what: String, val open: (Bed) -> Unit, val close: (Bed) -> Unit, val stands: (Bed) -> Boolean)

    private val covers = listOf(
        Cover("an item's page", { it.actions.openItem(it.item) }, { it.actions.closeItem() }, { it.m.itemOnShow.value != null }),
        Cover(EDITOR, { it.actions.openAddingItem("login") }, { b ->
            val n = b.m.addingItem?.number
            if (n != null) {
                b.actions.askLeaveAddingItem(n)
                b.actions.leaveAddingItem(n)
            }
        }, { it.m.addingItem != null }),
        Cover("the Trash", { it.actions.openTrash {} }, { it.actions.closeTrash() }, { it.m.content.value?.state?.trash != null }),
        Cover("Password health", { it.actions.openHealth() }, { it.actions.closeHealth() }, { it.m.healthOnShow() }),
        Cover("the import's first page", { it.actions.openImportSource() }, { it.actions.closeImportSource() }, { it.m.importSourceOnShow() }),
    )

    /**
     * A gate of the Sharing page: [ready] makes it read on the page on top (its question opened, its hold noted by a
     * drawing), false where the bed failed; [open] says whether it reads open now; [underCover] is what a drawing kept
     * from before does with a cover standing; [kept] says whether, once the cover went, something of before acts: its
     * question back, or a hold noted under the cover.
     */
    private class Gate(
        val what: String,
        val ready: (Bed) -> Boolean,
        val open: (Bed) -> Boolean,
        val underCover: (Bed) -> Unit = {},
        val kept: (Bed) -> Boolean = { false },
    )

    private val gates = listOf(
        Gate("the page's own presses (the page alone)", { b -> b.put(vault()); true }, { it.actions.sharingCreateFree }),
        Gate("the question before a copy", { b ->
            b.put(vault(log = VaultLogState.FROZEN))
            b.actions.saveItemsElsewhere(VAULT) {}
            b.seen()
            b.actions.saveElsewhereAsked == VAULT && b.api.asked.isEmpty()
        }, { it.actions.saveElsewhereAsked == VAULT }, kept = { it.actions.saveElsewhereAsked != null }),
        Gate("the question before a removal from this device", { b ->
            b.put(vault())
            b.actions.removeFromThisDevice(VAULT)
            b.seen()
            b.actions.removeAsked == VAULT
        }, { it.actions.removeAsked == VAULT }, kept = { it.actions.removeAsked != null }),
        Gate("the question before leaving", { b ->
            b.put(vault(role = RoleInVault.READER))
            b.actions.leaveVault(VAULT)
            b.seen()
            b.actions.leaveAsked == VAULT
        }, { it.actions.leaveAsked == VAULT }, kept = { it.actions.leaveAsked != null }),
        Gate("the question before a role change", { b ->
            b.put(vault())
            b.members(ANN)
            b.actions.changeRole(b.actions.memberNumber(ANN))
            b.seen()
            b.actions.roleChangeAsked != null
        }, { it.actions.roleChangeAsked != null }, kept = { it.actions.roleChangeAsked != null }),
        Gate("the question before a member's removal", { b ->
            b.put(vault())
            b.members(ANN)
            b.actions.removeMember(b.actions.memberNumber(ANN))
            b.seen()
            b.actions.memberRemoveAsked != null
        }, { it.actions.memberRemoveAsked != null }, kept = { it.actions.memberRemoveAsked != null }),
        Gate("the question before an offer of the ownership", { b ->
            b.put(vault())
            b.members(ANN)
            b.actions.makeOwner(b.actions.memberNumber(ANN))
            b.seen()
            b.actions.ownershipOfferAsked != null
        }, { it.actions.ownershipOfferAsked != null }, kept = { it.actions.ownershipOfferAsked != null }),
        Gate("the page of the people", { b ->
            b.put(vault())
            b.actions.openPeople {}
            b.seen()
            val a = b.api.snapshot.account
            a?.contacts != null && a.members == null
        }, { it.actions.peopleFree }),
        Gate("the hold of Share now under a warning", { b ->
            b.put(vault())
            val w = UncomparedShareWarning(VAULT, "Team", "uid-3", "Ann", MemberRole.WRITER)
            b.api.warning = w
            b.seen()
            b.drawn()
            b.warningNumber = b.actions.warningNumber(w)
            true
        }, { b ->
            b.now += HOLD
            b.actions.confirmUncomparedShare(b.warningNumber) {}
            b.seen()
            "share/$VAULT" in b.api.asked
        }, underCover = { b -> b.actions.warningDrawn(b.warningNumber) }, kept = { b ->
            b.actions.confirmUncomparedShare(b.warningNumber) {}
            b.seen()
            "share/$VAULT" in b.api.asked
        }),
        Gate("the hold of a press that adds a contact", { b ->
            b.put(vault())
            b.members(ANN)
            b.api.people = listOf(BOB)
            b.actions.addSomeone {}
            b.seen()
            val adds = b.pressIds().filter { it.startsWith(ADD_AT) }
            if (adds.size == 1) b.addNumber = adds.single().removePrefix(ADD_AT).toLong()
            adds.size == 1
        }, { b ->
            b.now += HOLD
            b.actions.addContact(b.addNumber) {}
            b.seen()
            "add/${BOB.userId}" in b.api.asked
        }, underCover = { b -> b.m.addPressesDrawn(listOf(b.addNumber)) }, kept = { b ->
            b.actions.addContact(b.addNumber) {}
            b.seen()
            "add/${BOB.userId}" in b.api.asked
        }),
    )

    /**
     * What [gate] reads on [b]'s Sharing page: with no cover, open or closed; with [cover], closed where the gate read
     * closed under it and nothing of before acted once it went; "refused" first where the cover did not come.
     */
    private fun outcome(b: Bed, gate: Gate, cover: Cover?): String {
        if (cover == null) return if (gate.open(b)) "open" else "closed"
        cover.open(b)
        b.seen()
        if (!cover.stands(b)) return "refused, " + (if (gate.open(b)) "open" else "closed")
        val under = gate.open(b)
        gate.underCover(b)
        b.now += HOLD * 3
        cover.close(b)
        b.seen()
        if (cover.stands(b)) return "the cover did not go"
        val kept = gate.kept(b)
        return if (!under && !kept) "closed" else "open (under it: $under, after it: $kept)"
    }

    /** Attack: a gate that reads Settings as a cover (the page dead inside Settings), or a cover as nothing (an ask acting unseen). */
    @Test
    fun eachGateOfTheSharingPageReadsTheOrderThePagesAreDrawnIn() {
        assertEquals(10, gates.size, "the ten gates")
        val wrong = ArrayList<String>()
        val bedsFailed = HashSet<String>()
        for (inside in listOf(false, true)) {
            for (cover in listOf<Cover?>(null) + covers) {
                val case = (if (inside) "inside Settings" else "alone") + (cover?.let { ", under ${it.what}" } ?: ", on top")
                val expected = when {
                    cover == null -> "open"
                    inside && cover.what == EDITOR -> "refused, open"
                    else -> "closed"
                }
                for (gate in gates) {
                    val b = Bed()
                    if (!b.sharing(inside)) {
                        if (bedsFailed.add(case)) wrong += "$case: the bed: the Sharing page did not open"
                        continue
                    }
                    if (!gate.ready(b)) {
                        wrong += "$case, ${gate.what}: the bed: not ready"
                        continue
                    }
                    val got = outcome(b, gate, cover)
                    if (got != expected) wrong += "$case, ${gate.what}: $got, not $expected"
                    if (b.crashes.seen.isNotEmpty()) wrong += "$case, ${gate.what}: escaped ${b.crashes.seen}"
                }
            }
        }
        assertEquals(emptyList(), wrong, "every gate in every case")
    }

    private companion object {
        const val VAULT = "vault-a"
        const val EDITOR = "a new item's editor"
        const val ADD_AT = IphoneSharingRows.MEMBERS_ADD + "."
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        val ANN = MemberRow(VAULT, "uid-ann", PersonName.Contact("Ann"), RoleInVault.READER, false)
        val BOB = ContactRow("uid-bob", "Bob", 0L, true, true, "", false)

        fun vault(role: RoleInVault = RoleInVault.OWNER, log: VaultLogState = VaultLogState.VERIFIED) = SharedVaultRow(
            vaultId = VAULT, name = "Team", role = role, log = log, owner = null,
            sharedBy = null, senderToConfirm = null, historyHint = false, ownerOutOfSpace = false, purgeAtMs = 0L,
            heldUntilMs = 0L, removedByOwner = false, offer = null, changeWaiting = false, writable = true,
            canSaveElsewhere = true, canRemoveFromDevice = true, deleted = false,
        )

        fun withAccount(a: AccountSnapshot, v: List<SharedVaultRow>, m: MembersScreen?, c: ContactsScreen?, w: UncomparedShareWarning?) = AccountSnapshot(
            email = a.email, accountId = a.accountId, operatorAccount = a.operatorAccount, serverStopped = a.serverStopped,
            prompts = a.prompts, vaults = v, contacts = c, comparing = a.comparing, links = a.links,
            opened = a.opened, members = m, shareWarning = w, moving = a.moving, devices = a.devices,
            deviceLink = a.deviceLink, recovery = a.recovery, kit = a.kit, deletion = a.deletion, quickUnlock = a.quickUnlock,
            policy = a.policy, twoStep = a.twoStep, kitAfterMove = a.kitAfterMove, contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer, sessionNotConfirmed = a.sessionNotConfirmed, endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed, liveUpdates = a.liveUpdates, unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside, signInNotice = a.signInNotice, kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes, waitingNotices = a.waitingNotices, restoredStop = a.restoredStop,
        )
    }
}
