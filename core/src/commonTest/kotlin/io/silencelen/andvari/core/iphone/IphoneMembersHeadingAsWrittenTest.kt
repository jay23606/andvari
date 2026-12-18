package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The heading over a shared vault's members carries the vault's name, so it is drawn as written, never in the capitals
 * of a section's header; every other title of the Sharing page keeps the header's capitals.
 */
class IphoneMembersHeadingAsWrittenTest {
    /** The fake, whose snapshot carries the case's own shared vaults and members screen. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withAccount(a, rows ?: a.vaults, members) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, s.busy)
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { 0L })
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)

        /** Every title the open vault draws now, with the rows inside menus. */
        fun titles(): List<IphoneRow.Title> {
            val s = api.snapshot
            val list = IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
            return rowsWithMenus(list).filterIsInstance<IphoneRow.Title>()
        }

        fun open() {
            screens.actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }
    }

    private companion object {
        const val VAULTS_TITLE = "vault.sharing.vaults.title"
        const val M_TITLE = "vault.sharing.members.title"
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"

        fun vault(vaultId: String, name: String) = SharedVaultRow(
            vaultId = vaultId,
            name = name,
            role = RoleInVault.WRITER,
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

    /** Attack: the members heading drawn in capitals as every other header is, or another title of the page drawn as written. */
    @Test
    fun theMembersHeadingAloneIsDrawnAsWritten() {
        val b = Bed()
        b.open()
        val team = vault(VAULT_A, "Team")
        b.api.rows = listOf(team, vault(VAULT_B, "Home"))
        b.seen()
        val before = b.titles()
        assertTrue(before.any { it.id == VAULTS_TITLE && it.small }, "the bed: the vaults' header stands: ${before.map { it.id }}")
        assertEquals(emptyList(), before.filter { it.asWritten }.map { it.id }, "no title is drawn as written while no members stand")

        for (incomplete in listOf(false, true)) {
            b.api.members = MembersScreen(team, listOf(MemberRow(VAULT_A, "uid-k9-0", PersonName.Contact("Ann"), RoleInVault.WRITER, false)), incomplete, false)
            b.seen()
            val titles = b.titles()
            val heading = titles.single { it.id == M_TITLE }
            assertTrue(heading.small, "incomplete $incomplete: the heading is a section's header")
            assertTrue(heading.asWritten, "incomplete $incomplete: the heading is drawn as written")
            val others = titles.filter { it.id != M_TITLE }
            assertTrue(others.any { it.id == VAULTS_TITLE && it.small }, "incomplete $incomplete, the bed: the vaults' header stands: ${others.map { it.id }}")
            assertEquals(emptyList(), others.filter { it.asWritten }.map { it.id }, "incomplete $incomplete: no other title is drawn as written")
        }
        b.crashes.none()
    }
}
