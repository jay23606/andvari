package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.MoveEverythingScreen
import io.silencelen.andvari.core.app.MoveMemberRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.trust.MemberRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Move everything to a new vault, offered inside the question before a member's removal: drawn as Android draws it,
 * opened through the engine for the member the question was drawn for, and removing nobody before the move runs.
 */
class IphoneRemoveMemberMoveTest {
    /**
     * The fake, whose snapshot can say busy and carries the case's own shared vaults, members screen and move screen,
     * whose content can say busy, and whose shared vaults record every opening of the move with a member, every removal
     * and every close of the move. An opening that the case lets succeed puts the move's screen up for that member.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var stateBusy = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        var moving: MoveEverythingScreen? = null
        var answer = VaultActionResult.DONE
        val opened = ArrayList<MemberRow>()
        val removed = ArrayList<MemberRow>()
        var closes = 0
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
        }

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun openMoveEverythingRemoving(member: MemberRow): VaultActionResult {
                opened += member
                val r = answer
                val list = members
                if (r == VaultActionResult.DONE && list != null) moving = moveFor(list.vault, member)
                return r
            }

            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                removed += member
                return VaultActionResult.DONE
            }

            override fun closeMoveEverything() {
                closes += 1
                moving = null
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
                val account = if (a != null) withAccount(a, rows ?: a.vaults, members, moving) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        /** Always the same wrapper over the same content, so that a busy content is not a new content. */
        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    /**
     * The rows of the Sharing page, or of the move's page where it stands, drawn from the snapshot a read is given (the
     * engine's own by default) in one form of the bed's own, which counts every time it tells the page to draw again in
     * [told]. A tap is built again from the snapshot of the newest read, as a view drawn from that picture would be.
     */
    private class Bed {
        var now = 0L
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions get() = screens.actions
        var told = 0
        val form = IphoneForm(m, null, {}, { told += 1 })

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)

        fun drawn(s: AppSnapshot = api.snapshot): IphoneRowList {
            if (IphoneMoveRows.shows(m.placeOf(s), s)) return IphoneMoveRows.page(form, m, "case" + IphoneMoveRows.keyMark(m), { s }, actions) { it }
            if (!m.sharingOnShow()) return screens.rows
            return IphoneVaultRows.open(form, m, "case", { s }, actions) { it }
        }

        fun all(s: AppSnapshot = api.snapshot): List<IphoneRow> = rowsWithMenus(drawn(s))
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun asks(s: AppSnapshot = api.snapshot): List<IphoneRow.Ask> = all(s).filterIsInstance<IphoneRow.Ask>()

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun stand(vararg v: SharedVaultRow) {
            api.rows = v.toList()
            seen()
        }

        fun put(v: SharedVaultRow, vararg who: MemberRow) {
            api.members = MembersScreen(v, who.toList(), false, true)
            seen()
        }

        fun rem(who: MemberRow): String = M + "remove." + actions.memberNumber(who)
        fun move(who: MemberRow): String = rem(who) + ".moveEverything"

        /** The page with vault A open and its members [who] listed, manageable. */
        fun ready(vararg who: MemberRow): SharedVaultRow {
            tap(SHARING)
            assertTrue(m.sharingOnShow(), "the bed: the page")
            val a = vault(VAULT_A)
            stand(a, vault(VAULT_B))
            put(a, *who)
            return a
        }

        /** The question before a removal of [who], opened by its press. */
        fun asked(who: MemberRow): IphoneRow.Ask {
            tap(rem(who))
            assertEquals(actions.memberNumber(who), actions.memberRemoveAsked, "the bed: the question")
            return assertIs<IphoneRow.Ask>(row(rem(who)))
        }

        /** Nothing has reached the engine: no opening of the move and no removal. */
        fun nothingAsked(why: String) {
            assertEquals(emptyList(), api.opened, why)
            assertEquals(emptyList(), api.removed, why)
        }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val M = "vault.sharing.members."
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"

        fun person(user: String, name: String, vaultId: String = VAULT_A) =
            MemberRow(vaultId, "uid-$user", PersonName.Contact(name), RoleInVault.READER, false)

        fun vault(vaultId: String) = SharedVaultRow(
            vaultId = vaultId,
            name = "Team",
            role = RoleInVault.OWNER,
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

        fun moveFor(v: SharedVaultRow, member: MemberRow) = MoveEverythingScreen(
            vault = v,
            sourceStays = false,
            members = emptyList(),
            shortOfSpace = false,
            running = false,
            copied = 0,
            total = 0,
            removing = MoveMemberRow(member.userId, member.who, MemberRole.READER, false, true),
            ticksOffered = false,
            unreadable = 0,
            oldVaultKept = null,
            whatMoves = CopyKey.MOVE_ONLY_LIVE_ITEMS,
            stopped = null,
            finished = null,
        )

        fun withAccount(a: AccountSnapshot, v: List<SharedVaultRow>, m: MembersScreen?, moving: MoveEverythingScreen?) = AccountSnapshot(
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
            moving = moving,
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

    /** Attack: the quiet line left in the press's place; a press in the main or the danger look; a removal at the tap. */
    @Test
    fun theQuestionDrawsThePressAndOneTapOpensTheMoveForThatMember() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        b.ready(ann, bo)
        val q = b.asked(ann)
        assertTrue(b.ids().none { it.endsWith("moveEverything.notDrawn") }, "no quiet line in its place")
        assertEquals(2, q.body.size, "the warning line, then the press")
        val p = assertIs<IphoneRow.Press>(q.body.last(), "the press in the question")
        assertEquals(b.move(ann), p.id)
        assertTrue(p.id.endsWith("moveEverything"))
        assertEquals(IphoneText.of(CopyKey.MOVE_EVERYTHING).shown(), p.label.shown())
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertTrue(p.enabled, "enabled while nothing is busy")
        assertEquals(b.move(ann), b.ids()[b.ids().indexOf(b.rem(ann)) + 2], "second in the question's body, after the warning line")

        b.tap(b.move(ann))
        assertEquals(1, b.api.opened.size)
        assertSame(ann, b.api.opened[0], "the very member the question was drawn for")
        assertEquals(emptyList(), b.api.removed, "no removal at the opening")
        b.crashes.none()
    }

    /** Attack: a question that waits for the engine's next picture to close, or a page that is never told. */
    @Test
    fun theTapClosesTheQuestionWithNoNewPictureAndTheMovePageThenNamesTheMember() {
        val b = Bed()
        val ann = person("ann", "Ann")
        b.ready(ann, person("bo", "Bo"))
        b.asked(ann)
        val before = b.api.snapshot
        val p = b.press(b.move(ann))
        val told = b.told
        // The press is taken without handing the model a snapshot afterwards, as the bed's own tap would.
        p.tap.press(emptyMap())
        assertEquals(1, b.api.opened.size, "the bed: the engine was asked")
        assertTrue(b.told > told, "the page is told to draw again")
        assertNull(b.actions.memberRemoveAsked, "closed by the model itself")
        assertEquals(emptyList(), b.asks(before), "no question drawn from the picture of before the tap")

        b.seen()
        val n = assertNotNull(b.m.moveNumber(), "the move's page stands")
        val ids = b.ids()
        val title = ids.indexOf(IphoneMoveRows.id(n, IphoneMoveRows.TITLE))
        assertTrue(title >= 0, "the move's page is in front")
        assertEquals(IphoneMoveRows.id(n, IphoneMoveRows.REMOVING), ids[title + 1], "its first line")
        val line = assertIs<IphoneRow.Line>(b.row(ids[title + 1]))
        assertEquals(IphoneText.ph(IphonePlaceholder.MOVE_REMOVING, IphoneSharingRows.personLine(ann.who)).shown(), line.text.shown())
        assertEquals(emptyList(), b.api.removed)
        b.crashes.none()
    }

    /** Attack: a press kept from a list the engine replaced since, reaching the engine with another or a new row. */
    @Test
    fun aKeptPressOfAReplacedListAsksNothing() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val bo = person("bo", "Bo")
        val a = b.ready(ann, bo)
        val ann2 = person("ann", "Ann")
        val replaced = listOf<Pair<String, () -> Unit>>(
            "the member gone" to { b.api.members = MembersScreen(a, listOf(bo), false, true) },
            "another vault's list" to { b.api.members = MembersScreen(vault(VAULT_B), listOf(person("ann", "Ann", VAULT_B)), false, true) },
            "the same person as a new row" to { b.api.members = MembersScreen(a, listOf(ann2, bo), false, true) },
        )
        var kept: IphoneRow.Press? = null
        var bounded = 0
        for ((why, replace) in replaced) {
            bounded += 1
            assertTrue(bounded <= 3, "the loop's bound")
            b.put(a, ann, bo)
            b.asked(ann)
            val old = b.press(b.move(ann))
            kept = old
            // The engine replaced the list; the page has not drawn that picture yet.
            replace()
            old.tap.press(emptyMap())
            b.nothingAsked("$why, before the picture")
            assertNull(b.api.moving, why)
            b.seen()
            b.ids()
            if (why == "the same person as a new row") break
            old.tap.press(emptyMap())
            b.seen()
            b.nothingAsked("$why, after the picture")
            assertNull(b.actions.memberRemoveAsked, "$why: the question closed with its member")
        }

        // Once the page drew the new picture, the press of that id is drawn for the new row, and means that row.
        assertEquals(b.actions.memberNumber(ann2), b.actions.memberRemoveAsked, "the bed: the question stands for the same person")
        assertNotNull(kept).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.opened.size)
        assertSame(ann2, b.api.opened[0])
        assertEquals(emptyList(), b.api.removed)
        b.crashes.none()
    }

    /** Attack: a press drawn on while the engine or the content is busy, or a tap or a direct call that asks then. */
    @Test
    fun whileBusyThePressIsOffAndAsksNothing() {
        val busy = listOf<Pair<String, (Api, Boolean) -> Unit>>(
            "the engine" to { api, on -> api.busy = on },
            "the content" to { api, on -> api.stateBusy = on },
        )
        var bounded = 0
        for ((why, set) in busy) {
            bounded += 1
            assertTrue(bounded <= 2, "the loop's bound")
            val b = Bed()
            val ann = person("ann", "Ann")
            b.ready(ann)
            b.asked(ann)
            set(b.api, true)
            b.seen()
            val p = b.press(b.move(ann))
            assertFalse(p.enabled, "$why busy")
            assertFalse(b.row(b.rem(ann)).let { assertIs<IphoneRow.Ask>(it) }.yes.enabled, "$why busy: as the yes")
            p.tap.press(emptyMap())
            b.seen()
            b.actions.moveEverythingRemoving(b.actions.memberNumber(ann), ann) {}
            b.seen()
            b.nothingAsked("$why busy")
            assertEquals(b.actions.memberNumber(ann), b.actions.memberRemoveAsked, "$why busy: the question stands whole")

            set(b.api, false)
            b.seen()
            assertTrue(b.press(b.move(ann)).enabled, "$why free again")
            b.crashes.none()
        }
    }

    /** Attack: a refused opening that removes, opens a page, says nothing, or leaves the question half open. */
    @Test
    fun aRefusedOpeningRemovesNobodyAndIsSaid() {
        val b = Bed()
        val ann = person("ann", "Ann")
        b.ready(ann)
        b.asked(ann)
        b.api.answer = VaultActionResult.NOT_ALLOWED
        b.tap(b.move(ann))
        assertEquals(1, b.api.opened.size, "the bed: asked once")
        assertEquals(emptyList(), b.api.removed)
        assertNull(b.api.moving, "no page")
        assertNull(b.m.moveNumber(), "no page")
        assertEquals(VaultActionResult.NOT_ALLOWED, b.m.said.value?.result, "the refusal is said")
        assertNull(b.actions.memberRemoveAsked, "the question is closed")
        assertEquals(emptyList(), b.asks(), "no question drawn")
        assertTrue(b.press(b.rem(ann)).enabled, "the press Remove stands again")
        b.crashes.none()
    }

    /** Attack: a way back from the move's page that removes the member or brings the question back by itself. */
    @Test
    fun theWayBackFromTheMovePageRemovesNobody() {
        val b = Bed()
        val ann = person("ann", "Ann")
        b.ready(ann)
        b.asked(ann)
        b.tap(b.move(ann))
        val n = assertNotNull(b.m.moveNumber(), "the bed: the move's page")
        b.tap(IphoneMoveRows.id(n, IphoneMoveRows.CLOSE))
        assertEquals(1, b.api.closes, "the bed: the way back")
        assertNull(b.api.moving)
        assertEquals(emptyList(), b.api.removed, "nobody removed")
        assertSame(ann, assertNotNull(b.api.members).members.single(), "still a member")
        assertNull(b.actions.memberRemoveAsked, "the question does not come back")
        assertEquals(emptyList(), b.asks())
        assertTrue(b.press(b.rem(ann)).enabled, "the press Remove stands again")
        assertEquals(1, b.api.opened.size)
        b.crashes.none()
    }
}
