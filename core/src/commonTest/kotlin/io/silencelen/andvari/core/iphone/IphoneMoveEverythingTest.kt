package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.MoveEverythingScreen
import io.silencelen.andvari.core.app.MoveMemberRow
import io.silencelen.andvari.core.app.MoveStage
import io.silencelen.andvari.core.app.MoveStop
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IphoneMoveEverythingTest {
    /**
     * The fake, whose snapshot can say busy, can stand a case's own move screen or none, and a case's opened link, and
     * whose shared vaults record every opening of a move, every tick, every close and every move asked (with who the
     * engine's screen had ticked then); a move can be held until the case lets it go on.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var moving: MoveEverythingScreen? = null
        var hideMoving = false
        var opened: OpenedInvite? = null
        val opens = ArrayList<String>()
        val ticks = ArrayList<Pair<String, Boolean>>()
        val moves = ArrayList<Pair<String, String>>()
        val tickedAtMove = ArrayList<Set<String>>()
        var closes = 0
        var gate: CompletableDeferred<Unit>? = null
        var retry: Int? = null

        /** An account id shown in place of the fake's own, as another account's snapshot would carry. */
        var otherAccount: String? = null

        /** What the engine answers a move with, in place of the fake's own run, leaving its screen as it stands. */
        var answer: VaultActionResult? = null
        private val inner: SharedVaultsApi = fake.vaults

        override fun retryAfterSeconds(): Int = retry ?: fake.retryAfterSeconds()

        override val vaults: SharedVaultsApi = object : SharedVaultsApi by inner {
            override suspend fun openMoveEverything(vault: SharedVaultRow): VaultActionResult {
                opens += vault.vaultId
                return inner.openMoveEverything(vault)
            }

            override fun tickMember(screen: MoveEverythingScreen, member: MoveMemberRow, ticked: Boolean) {
                ticks += member.userId to ticked
                inner.tickMember(screen, member, ticked)
            }

            override fun closeMoveEverything() {
                closes++
                inner.closeMoveEverything()
            }

            override suspend fun moveEverything(screen: MoveEverythingScreen, name: String): VaultActionResult {
                moves += screen.vault.vaultId to name
                tickedAtMove += screen.members.filter { it.ticked }.map { it.userId }.toSet()
                gate?.let {
                    gate = null
                    it.await()
                }
                answer?.let { return it }
                return inner.moveEverything(screen, name)
            }
        }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val screen = if (hideMoving) null else moving ?: a?.moving
                val account = if (a != null) withParts(a, screen, opened ?: a.opened, otherAccount) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        fun hold(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gate = it }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions get() = screens.actions

        init {
            seen()
        }

        /** The move's page is drawn from this bed's own snapshot, in one form of its own; any other page as the screens draw it. */
        val form = IphoneForm(m, null, {}, {})

        fun seen() = m.onSnapshot(api.snapshot)

        fun drawn(): IphoneRowList {
            val s = api.snapshot
            if (!IphoneMoveRows.shows(m.placeOf(s), s)) return screens.rows
            return IphoneMoveRows.page(form, m, "case" + IphoneMoveRows.keyMark(m), { api.snapshot }, actions) { it }
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn().rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow? = all().singleOrNull { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun tickRow(id: String): IphoneRow.Tick = assertIs<IphoneRow.Tick>(row(id), id)
        fun screen(): MoveEverythingScreen = assertNotNull(api.snapshot.account?.moving, "the bed: a move stands")
        fun number(): Long = assertNotNull(m.moveNumber(), "the bed: an opening")
        fun shown(): Boolean = IphoneMoveRows.shows(m.placeOf(api.snapshot), api.snapshot)

        fun tap(id: String, typed: Map<String, String> = emptyMap()) {
            press(id).tap.press(typed)
            seen()
        }

        fun typeName(text: String) {
            val input = assertIs<IphoneRow.Input>(row(part("name")), "the name field")
            assertNotNull(input.tap, "echoed").typed(text)
            seen()
        }

        fun part(p: String) = "$MOVE.${number()}.$p"
        fun memberPart(userId: String, p: String) = "$MOVE.${number()}.member.${IphoneSharingRows.idPart(userId)}.$p"

        /** The press of the main way on, with [typed] in the name field where it is drawn. */
        fun move(typed: String) {
            val main = part("main")
            val field = part("name")
            tap(main, if (row(field) != null) mapOf(field to typed) else emptyMap())
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun sharing() {
            if (!m.sharingOnShow()) {
                actions.openSharing()
                seen()
            }
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        /** The fake's own vault [name] of this account. */
        fun vault(name: String) = assertNotNull(api.fake.session).account.vaults.first { it.name == name }

        fun rowOf(name: String): SharedVaultRow = assertNotNull(api.snapshot.account).vaults.first { it.name == name }

        /** Opened from the Sharing page, for the vault named [name]. */
        fun openFor(name: String) {
            tap(IphoneSharingRows.vaultRowId(rowOf(name).vaultId, "moveEverything"))
            assertNotNull(api.snapshot.account?.moving, "the bed: the move opened")
        }

        /** An opened link's page comes in front of the move's page. */
        fun aside() {
            api.opened = otherInstance()
            seen()
            assertFalse(shown(), "the bed: the page steps aside")
        }

        /** The opened link's page goes, and the move's page stands again. */
        fun back() {
            api.opened = null
            seen()
            assertTrue(shown(), "the bed: the page stands again")
        }

        /** The main way on is pressed with [typed] as the name and the engine holds the run until the gate answered. */
        fun runHeld(typed: String): CompletableDeferred<Unit> {
            typeName(typed)
            val gate = api.hold()
            val before = api.moves.size
            move(typed)
            assertEquals(before + 1, api.moves.size, "the bed: the run is out: ${m.said.value}")
            return gate
        }

        /** The fake's vault [name] keeps only members who can be added again, so a move deletes it at its end. */
        fun onlyAddable(name: String) {
            vault(name).members.removeAll { it.contact == null && it.role != RoleInVault.OWNER }
            api.fake.script.changed()
            seen()
        }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val MOVE = "vault.move"
        const val FAMILY = "Family"
        const val HOME = "Home"
        const val BOUND = 12

        fun running(s: MoveEverythingScreen) = MoveEverythingScreen(
            s.vault, s.sourceStays, s.members, s.shortOfSpace, true, 1, 3, s.removing, s.ticksOffered, s.unreadable,
            s.oldVaultKept, s.whatMoves, s.stopped, s.finished, s.startsFresh, s.space,
        )

        fun withStop(s: MoveEverythingScreen, stop: MoveStop) = MoveEverythingScreen(
            s.vault, s.sourceStays, s.members, s.shortOfSpace, false, 0, 3, s.removing, s.ticksOffered, s.unreadable,
            s.oldVaultKept, s.whatMoves, stop, null, s.startsFresh, s.space,
        )

        /** A link of another server opened while signed in: its page is drawn in front of the move's. */
        fun otherInstance(): OpenedInvite = OpenedInvite.OtherInstance(
            InstanceLabel("Far", "https://far.example", ServerKind.PRIVATE_SERVER, false),
            InstanceLabel("Near", "https://near.example", ServerKind.PRIVATE_SERVER, false),
            false,
        )

        /**
         * The move's page stands again under a new opening while the run of [n] is still held by [gate]: its main press
         * and Close are drawn off and do nothing, whether tapped or called; once the run has ended they are on again.
         */
        fun heldOff(b: Bed, n: Long, gate: CompletableDeferred<Unit>, way: String, newOpening: Boolean = true) {
            assertTrue(b.shown(), "$way: the page stands again")
            val again = b.number()
            if (newOpening) assertNotEquals(n, again, "$way: a new opening") else assertEquals(n, again, "$way: the same opening")
            b.typeName("Run")
            val main = b.press(b.part("main"))
            val close = b.press(b.part("close"))
            assertFalse(main.enabled, "$way: main off while the run is out")
            assertTrue(main.busy, "$way: drawn busy")
            assertFalse(close.enabled, "$way: Close off while the run is out")
            main.tap.press(mapOf(b.part("name") to "Run"))
            close.tap.press(emptyMap())
            b.actions.moveEverything(again, "Run", emptySet()) {}
            b.actions.closeMoveEverything(again)
            b.seen()
            assertEquals(1, b.api.moves.size, "$way: one move reached the engine: ${b.api.moves}")
            assertEquals(0, b.api.closes, "$way: nothing closed")
            assertTrue(b.shown(), "$way: the page still stands")
            gate.complete(Unit)
            b.seen()
            assertEquals(again, b.number(), "$way: the same opening")
            assertTrue(b.press(b.part("close")).enabled, "$way: Close on once the run ended")
            assertTrue(b.press(b.part("main")).enabled, "$way: main on once the run ended")
        }

        fun withParts(a: AccountSnapshot, moving: MoveEverythingScreen?, opened: OpenedInvite?, accountId: String? = null) = AccountSnapshot(
            email = a.email,
            accountId = accountId ?: a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = a.prompts,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = opened,
            members = a.members,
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

    /** Attack: a press kept from an earlier opening, or a direct call with an old number, runs a move of another opening. */
    @Test
    fun aMainPressOfAnEarlierOpeningRunsNothing() {
        val b = Bed()
        b.vault(FAMILY)
        assertNotNull(b.api.fake.session).account.addVault(HOME, RoleInVault.OWNER)
        b.api.fake.script.changed()
        b.seen()
        b.sharing()
        b.openFor(FAMILY)
        val first = b.number()
        b.typeName("New")
        val kept = b.press(b.part("main")).tap
        b.tap(b.part("close"))
        assertNull(b.m.moveNumber(), "closed: no opening")
        b.sharing()
        b.openFor(HOME)
        val second = b.number()
        assertNotEquals(first, second)
        b.tap("$MOVE.$second.close")
        b.sharing()
        b.openFor(FAMILY)
        val third = b.number()
        assertTrue(third != first && third != second, "a new number for every opening")
        val closes = b.api.closes
        kept.press(mapOf("$MOVE.$first.name" to "New"))
        b.seen()
        b.actions.moveEverything(first, "New", emptySet()) {}
        b.actions.moveEverything(second, "New", emptySet()) {}
        b.actions.closeMoveEverything(first)
        b.seen()
        assertTrue(b.api.moves.isEmpty(), "nothing ran: ${b.api.moves}")
        assertEquals(closes, b.api.closes, "nothing closed")
        assertNotNull(b.api.snapshot.account?.moving, "the third opening still stands")
        assertTrue(b.ids().none { it.startsWith("$MOVE.$first.") }, "no row of the first opening")
        b.crashes.none()
    }

    /** Attack: the Sharing press drawn where Android does not offer it, or an opening asked where the page does not stand alone. */
    @Test
    fun theMoveOpensOnlyWhereOfferedFromTheSharingPageStandingAlone() {
        val b = Bed()
        b.sharing()
        val rows = assertNotNull(b.api.snapshot.account).vaults
        assertTrue(rows.size <= BOUND)
        for (i in 0 until minOf(rows.size, BOUND)) {
            val v = rows[i]
            val id = IphoneSharingRows.vaultRowId(v.vaultId, "moveEverything")
            assertEquals(IphoneSharingRows.moveEverythingOffered(v), id in b.ids(), "${v.vaultId}: drawn only where offered")
            if (id in b.ids()) {
                val press = b.press(id)
                assertEquals(IphonePressStyle.QUIET, press.style)
                assertEquals(IphoneText.of(CopyKey.MOVE_EVERYTHING).shown(), press.label.shown())
                assertTrue(press.enabled)
            }
        }
        val family = b.rowOf(FAMILY)
        val work = b.rowOf("Work")
        assertFalse(IphoneSharingRows.moveEverythingOffered(work))
        b.actions.openMoveEverything(work.vaultId) {}
        b.seen()
        assertTrue(b.api.opens.isEmpty(), "not the owner's: ${b.api.opens}")

        b.api.busy = true
        b.seen()
        assertFalse(b.press(IphoneSharingRows.vaultRowId(family.vaultId, "moveEverything")).enabled, "off while busy")
        b.actions.openMoveEverything(family.vaultId) {}
        b.api.busy = false
        b.seen()

        b.tap(IphoneSharingRows.vaultRowId(family.vaultId, "rename"))
        b.actions.openMoveEverything(family.vaultId) {}
        b.tap(IphoneSharingRows.vaultRowId(family.vaultId, "rename.cancel"))

        val far = InstanceLabel("Far", "https://far.example", ServerKind.PRIVATE_SERVER, false)
        val near = InstanceLabel("Near", "https://near.example", ServerKind.PRIVATE_SERVER, false)
        b.api.opened = OpenedInvite.OtherInstance(far, near, false)
        b.seen()
        b.actions.openMoveEverything(family.vaultId) {}
        b.api.opened = null
        b.seen()

        b.m.run({ vaults.openMembers(family) })
        b.seen()
        b.actions.openMoveEverything(family.vaultId) {}
        b.m.act { vaults.closeMembers() }
        b.seen()

        b.lock()
        b.actions.openMoveEverything(family.vaultId) {}
        assertTrue(b.api.opens.isEmpty(), "nothing opened: ${b.api.opens}")
        b.unlock()
        b.sharing()
        b.openFor(FAMILY)
        assertEquals(listOf(family.vaultId), b.api.opens)

        // While the move's page stands, the Sharing page's own presses ask nothing.
        b.actions.openRename(family.vaultId)
        assertNull(b.actions.renameOpen)
        b.actions.openMoveEverything(family.vaultId) {}
        b.actions.deleteVault(family.vaultId) {}
        b.seen()
        assertEquals(1, b.api.opens.size)
        assertNotNull(b.api.snapshot.account?.moving, "still standing")
        assertTrue(b.ids().none { it.startsWith(SHARING + ".vault.") }, "the vault's pages step aside")
        b.crashes.none()
    }

    /** Attack: a blank name run, a name of spaces run, a typed name sent untrimmed, the stop's name not sent after a stop. */
    @Test
    fun theNameSentIsTheStopsNameElseTheTypedNameTrimmed() {
        val b = Bed(FakeScene.MOVE_EVERYTHING)
        b.onlyAddable(FAMILY)
        val n = b.number()
        assertFalse(b.press(b.part("main")).enabled, "an empty name: off")
        b.typeName("   ")
        assertFalse(b.press(b.part("main")).enabled, "a name of spaces: off")
        b.actions.moveEverything(n, "   ", emptySet()) {}
        b.actions.moveEverything(n, "", emptySet()) {}
        b.seen()
        assertTrue(b.api.moves.isEmpty(), "blank: ${b.api.moves}")

        b.api.fake.script.nextMoveStop = FakeScript.MoveStopAt.OLD_VAULT_CHANGED_AFTER_READ
        b.typeName("  Fresh  ")
        assertTrue(b.press(b.part("main")).enabled)
        b.move("  Fresh  ")
        assertEquals("Fresh", b.api.moves.single().second, "trimmed")
        val stop = assertNotNull(b.screen().stopped, "stopped")
        assertNull(b.row(b.part("name")), "no name field after a stop")
        assertTrue(b.press(b.part("main")).enabled, "on after a stop with no name typed")
        b.move("")
        assertEquals(2, b.api.moves.size)
        assertEquals(stop.toVaultName, b.api.moves[1].second, "the stop's own name")
        b.crashes.none()
    }

    /** Attack: tick rows where none are offered, ticks by place, a member not listed, a move run with other ticks than shown. */
    @Test
    fun ticksReachTheEngineByIdOnlyAtTheMainPress() {
        val good = Bed(FakeScene.MOVE_EVERYTHING)
        val gs = good.screen()
        assertFalse(gs.ticksOffered)
        assertTrue(good.all().none { it is IphoneRow.Tick }, "no tick row in good standing")
        good.onlyAddable(FAMILY)
        val listed = good.screen().members.map { it.userId }.toSet()
        good.typeName("Next")
        good.actions.moveEverything(good.number(), "Next", listed + "someone-else") {}
        good.seen()
        assertTrue(good.api.ticks.isEmpty(), "never ticked in good standing")
        assertEquals(1, good.api.moves.size, "ids are not read where ticks are not offered")
        good.crashes.none()

        val b = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        val s = b.screen()
        assertTrue(s.ticksOffered)
        val ticks = b.all().filterIsInstance<IphoneRow.Tick>()
        assertEquals(s.members.size, ticks.size)
        assertTrue(ticks.none { it.on }, "none ticked at first")
        val addable = s.members.first { it.canBeAdded }
        val other = s.members.first { !it.canBeAdded }
        assertTrue(b.tickRow(b.memberPart(addable.userId, "tick")).enabled)
        assertFalse(b.tickRow(b.memberPart(other.userId, "tick")).enabled)
        assertTrue(b.memberPart(other.userId, "connectFirst") in b.ids())
        assertFalse(b.memberPart(addable.userId, "connectFirst") in b.ids())

        b.tickRow(b.memberPart(addable.userId, "tick")).tap.tick(true)
        b.seen()
        assertTrue(b.api.ticks.isEmpty(), "a tick asks the engine nothing")
        assertTrue(b.tickRow(b.memberPart(addable.userId, "tick")).on)
        // The list reordered between the drawing and the tap.
        b.vault(FAMILY).members.reverse()
        b.api.fake.script.changed()
        b.seen()
        assertNotEquals(s.members.map { it.userId }, b.screen().members.map { it.userId }, "the bed: reordered")

        // A member no longer listed, named by a direct call: nothing runs.
        b.actions.moveEverything(b.number(), "Kept", setOf(addable.userId, "not-listed")) {}
        b.seen()
        assertTrue(b.api.moves.isEmpty(), "an id not listed runs nothing: ${b.api.moves}")
        assertNotNull(b.m.said.value, "the stale answer is said")

        b.typeName("Kept")
        b.move("Kept")
        assertEquals(listOf(addable.userId to true), b.api.ticks, "ticked by id")
        assertEquals(1, b.api.moves.size)
        assertEquals(setOf(addable.userId), b.api.tickedAtMove.single(), "the engine's ticks are the form's")
        b.crashes.none()
    }

    /** Attack: a second move while one runs, a tick or a close during a run. */
    @Test
    fun whileAMoveRunsTheMainPressTicksAndCloseAreOff() {
        val b = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        val n = b.number()
        b.typeName("Run")
        val gate = b.api.hold()
        b.move("Run")
        assertEquals(1, b.api.moves.size)
        val main = b.press(b.part("main"))
        assertFalse(main.enabled, "off while asked")
        b.actions.moveEverything(n, "Run", emptySet()) {}
        b.actions.closeMoveEverything(n)
        b.seen()
        assertEquals(1, b.api.moves.size, "no second move")
        assertEquals(0, b.api.closes, "no close while asked")
        gate.complete(Unit)
        b.seen()

        // The engine's own screen while it runs.
        val c = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        val cn = c.number()
        c.api.moving = running(c.screen())
        c.seen()
        assertEquals(cn, c.number(), "the same opening")
        val cMain = c.press(c.part("main"))
        assertFalse(cMain.enabled)
        assertTrue(cMain.busy, "drawn busy while running")
        assertFalse(c.press(c.part("close")).enabled, "Close is off while running")
        assertTrue(c.all().filterIsInstance<IphoneRow.Tick>().none { it.enabled }, "ticks off")
        assertTrue(c.part("progress") in c.ids())
        c.actions.moveEverything(cn, "Run", emptySet()) {}
        c.actions.closeMoveEverything(cn)
        c.seen()
        assertTrue(c.api.moves.isEmpty())
        assertEquals(0, c.api.closes)
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a stop drawn without its lines or with the name field, a finish without Close, a deleted vault that leaves a page. */
    @Test
    fun stopsAndFinishesAreDrawnAsTheEngineLeavesThem() {
        val ways = FakeScript.MoveStopAt.entries.map { it.name } + listOf("unanswered", "otherChange", "space")
        assertTrue(ways.size <= BOUND)
        var stops = 0
        for (i in 0 until minOf(ways.size, BOUND)) {
            val way = ways[i]
            val b = Bed(FakeScene.MOVE_EVERYTHING)
            b.onlyAddable(FAMILY)
            val script = b.api.fake.script
            when (way) {
                "unanswered" -> script.moveDeleteUnanswered = true
                "otherChange" -> script.moveOtherChangeWaiting = true
                "space" -> {
                    script.noSpaceForVaults = true
                    b.tap(b.part("close"))
                    b.sharing()
                    b.openFor(FAMILY)
                }
                else -> script.nextMoveStop = FakeScript.MoveStopAt.valueOf(way)
            }
            b.typeName("Into")
            b.move("Into")
            val stop = b.api.snapshot.account?.moving?.stopped
            if (stop == null) {
                // A stop this vault does not meet: the move ran and ended without one.
                continue
            }
            stops++
            val ids = b.ids()
            assertTrue(b.part("stop.0") in ids && b.part("stop.1") in ids, "$way: $ids")
            assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(b.row(b.part("stop.0"))).look)
            assertFalse(b.part("name") in ids, "$way: no name field")
            assertNull(b.m.said.value, "$way: a stop is not said at the top")
            script.moveDeleteUnanswered = false
            script.moveOtherChangeWaiting = false
            script.noSpaceForVaults = false
            b.move("")
            assertEquals(stop.toVaultName, b.api.moves.last().second, "$way: moving again")
            b.crashes.none()
        }
        assertTrue(stops >= 4, "the stops played: $stops")

        // A finished move that kept the old vault: its lines and Close, and no main press.
        val kept = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        kept.typeName("Kept")
        kept.move("Kept")
        assertNotNull(kept.screen().finished, "the bed: kept")
        val ids = kept.ids()
        assertTrue(kept.part("finished.0") in ids && kept.part("finished.1") in ids, "$ids")
        assertFalse(kept.part("main") in ids)
        assertTrue(kept.press(kept.part("close")).enabled)
        kept.tap(kept.part("close"))
        assertNull(kept.api.snapshot.account?.moving)
        assertNull(kept.m.moveNumber())

        // A move that deleted the old vault: no page and nothing held.
        val gone = Bed(FakeScene.MOVE_EVERYTHING)
        gone.onlyAddable(FAMILY)
        gone.typeName("Gone")
        gone.move("Gone")
        assertNull(gone.api.snapshot.account?.moving, "the bed: deleted")
        assertNull(gone.m.moveNumberNow, "nothing held")
        assertTrue(gone.ids().none { it.startsWith("$MOVE.") })
        assertNull(gone.m.said.value)
        kept.crashes.none()
        gone.crashes.none()
    }

    /** Attack: an opening held after Close, a lock or the screen's end, and a late answer said on what came after. */
    @Test
    fun nothingOfAnOpeningIsHeldOnceItsPageEnds() {
        val ways = listOf("close", "lock", "gone")
        for (i in 0 until minOf(ways.size, BOUND)) {
            val way = ways[i]
            val b = Bed(FakeScene.MOVE_EVERYTHING)
            val n = b.number()
            when (way) {
                "close" -> b.tap(b.part("close"))
                "lock" -> b.lock()
                "gone" -> {
                    b.api.hideMoving = true
                    b.seen()
                }
            }
            assertNull(b.m.moveNumberNow, "$way: no number held")
            assertFalse(b.m.moveAsking(), "$way: no mark")
            b.actions.moveEverything(n, "Late", emptySet()) {}
            b.seen()
            assertTrue(b.api.moves.isEmpty(), "$way: ${b.api.moves}")
            b.crashes.none()
        }

        // A late answer says nothing.
        val b = Bed(FakeScene.MOVE_EVERYTHING)
        b.typeName("Late")
        val gate = b.api.hold()
        b.move("Late")
        assertTrue(b.m.moveAsking())
        b.api.hideMoving = true
        b.seen()
        assertNull(b.m.moveNumberNow)
        assertFalse(b.m.moveAsking())
        gate.complete(Unit)
        b.seen()
        assertNull(b.m.said.value, "a late answer says nothing")
        b.api.hideMoving = false
        b.seen()
        val again = b.number()
        assertTrue(b.ids().none { it.startsWith("$MOVE.") && !it.startsWith("$MOVE.$again.") })
        b.crashes.none()
    }

    /** Attack: a moment with an opened link in front of the page lets a second move or a Close through while a run is out. */
    @Test
    fun aRunOutHoldsThePressesOfThePageThatComesBack() {
        val b = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        b.api.fake.script.nextMoveStop = FakeScript.MoveStopAt.HALF_MADE_CHANGED_AFTER_READ
        val n = b.number()
        b.typeName("Run")
        val gate = b.api.hold()
        b.move("Run")
        assertEquals(1, b.api.moves.size, "the bed: the run is out")
        b.api.opened = otherInstance()
        b.seen()
        assertFalse(b.shown(), "the bed: the page steps aside")
        b.api.opened = null
        b.seen()
        heldOff(b, n, gate, "opened")
        b.crashes.none()
    }

    /** Attack: a lock and unlock, or a device link started and ended, lets a second move or a Close through while a run is out. */
    @Test
    fun aRunOutHoldsThePressesAcrossALockOrADeviceLink() {
        val ways = listOf("lock", "deviceLink")
        for (i in 0 until minOf(ways.size, BOUND)) {
            val way = ways[i]
            val b = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
            b.api.fake.script.nextMoveStop = FakeScript.MoveStopAt.HALF_MADE_CHANGED_AFTER_READ
            val n = b.number()
            b.typeName("Run")
            val gate = b.api.hold()
            b.move("Run")
            assertEquals(1, b.api.moves.size, "$way: the bed: the run is out")
            when (way) {
                "lock" -> {
                    // The case keeps the move's screen standing across the lock, as an engine whose run is out keeps it.
                    b.api.moving = b.screen()
                    b.lock()
                    assertFalse(b.shown(), "$way: the bed: locked")
                    b.unlock()
                }
                else -> {
                    // A device link started and ended while the run is out; the move's page stays in front of it.
                    b.m.run({ devices.startDeviceLink() })
                    b.seen()
                    assertNotNull(b.api.snapshot.account?.deviceLink, "$way: the bed: a link")
                    assertTrue(b.shown(), "$way: the move's page stays in front")
                    assertFalse(b.press(b.part("close")).enabled, "$way: Close off with a link standing")
                    b.m.run({ devices.cancelDeviceLink() })
                    b.seen()
                    b.m.act { devices.dismissDeviceLink() }
                    b.seen()
                    assertNull(b.api.snapshot.account?.deviceLink, "$way: the bed: the link went")
                }
            }
            heldOff(b, n, gate, way, newOpening = way == "lock")
            b.crashes.none()
        }
    }

    /** Attack: the Sharing page opens a move of another vault while a run is out. */
    @Test
    fun whileARunIsOutTheSharingPageOpensNoOtherMove() {
        val b = Bed()
        assertNotNull(b.api.fake.session).account.addVault(HOME, RoleInVault.OWNER)
        b.api.fake.script.changed()
        b.seen()
        b.sharing()
        b.openFor(FAMILY)
        b.typeName("Run")
        val gate = b.api.hold()
        b.move("Run")
        assertEquals(1, b.api.moves.size, "the bed: the run is out")
        b.api.hideMoving = true
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the Sharing page stands under it")
        val home = b.rowOf(HOME)
        val opened = b.api.opens.size
        assertTrue(IphoneSharingRows.moveEverythingOffered(home), "the bed: offered for the other vault")
        // The screens draw from the fake's own flow, where the move still stands; the press's state is read where it is drawn from.
        assertTrue(b.actions.moveRuns, "the press is drawn off while the run is out")
        assertTrue(b.actions.sharingCreateFree, "the bed: nothing else holds the page")
        b.actions.openMoveEverything(home.vaultId) {}
        b.seen()
        assertEquals(opened, b.api.opens.size, "nothing opened: ${b.api.opens}")
        gate.complete(Unit)
        b.seen()
        assertFalse(b.actions.moveRuns, "on again once the run ended")
        b.crashes.none()
    }

    /** Attack: a run that keeps the old vault ends while its page stood aside, and what came of it is never drawn. */
    @Test
    fun aKeptFinishOfARunOutIsDrawnWhenItsPageStandsAgain() {
        val b = Bed(FakeScene.MOVE_EVERYTHING)
        assertTrue(b.screen().members.any { !it.canBeAdded }, "the bed: someone cannot be added")
        val n = b.number()
        b.typeName("Kept")
        val gate = b.api.hold()
        b.move("Kept")
        b.api.opened = otherInstance()
        b.seen()
        assertFalse(b.shown(), "the bed: the page steps aside")
        b.api.opened = null
        b.seen()
        val again = b.number()
        assertNotEquals(n, again)
        gate.complete(Unit)
        b.seen()
        val finished = assertNotNull(b.screen().finished, "the bed: the old vault kept")
        val notAdded = finished.notAdded
        assertTrue(notAdded.isNotEmpty() && notAdded.size <= BOUND, "the bed: people not added")
        val ids = b.ids()
        assertEquals(2 + notAdded.size, ids.count { it.startsWith(b.part("finished.")) }, "$ids")
        for (i in 0 until minOf(notAdded.size, BOUND)) {
            val line = assertIs<IphoneRow.Line>(b.row(b.part("finished.${2 + i}")))
            assertEquals(IphoneText.Plain(IphoneSharingRows.personLine(notAdded[i])).shown(), line.text.shown())
        }
        assertFalse(b.part("main") in ids)
        assertTrue(b.press(b.part("close")).enabled, "Close on")
        assertNull(b.m.said.value, "drawn by the page, not said above it")
        b.crashes.none()
    }

    /** Attack: Close and a new opening of the same vault, with no read between them, keep the number of the first. */
    @Test
    fun closeAndANewOpeningWithNoReadBetweenGiveANewNumber() {
        val b = Bed()
        b.sharing()
        b.openFor(FAMILY)
        val first = b.number()
        b.typeName("Kept")
        val field = b.part("name")
        val kept = b.press(b.part("main")).tap
        b.actions.closeMoveEverything(first)
        b.actions.openMoveEverything(b.rowOf(FAMILY).vaultId) {}
        val after = assertNotNull(b.m.moveNumber(), "the bed: opened again")
        assertNotEquals(first, after, "a new number for the new opening")
        kept.press(mapOf(field to "Kept"))
        b.actions.moveEverything(first, "Kept", emptySet()) {}
        b.seen()
        assertTrue(b.api.moves.isEmpty(), "a press of the first opening runs nothing: ${b.api.moves}")
        assertEquals(1, b.api.closes)
        assertEquals(after, b.number(), "the new opening stands")
        b.crashes.none()
    }

    /** Attack: a stop's lines that drop the seconds to wait the engine gives. */
    @Test
    fun aStopsLinesCarryTheSecondsToWait() {
        val b = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        b.api.retry = 42
        b.api.moving = withStop(b.screen(), MoveStop(MoveStage.CREATE_VAULT, "Into", 0, 3, VaultActionResult.RATE_LIMITED, CopyKey.MOVE_STOPPED))
        b.seen()
        val want = assertNotNull(IphoneText.forResult(VaultActionResult.RATE_LIMITED, 42)).shown()
        assertNotEquals(assertNotNull(IphoneText.forResult(VaultActionResult.RATE_LIMITED, 0)).shown(), want, "the bed: the seconds count")
        val lines = b.all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith(b.part("stop.")) }.map { it.text.shown() }
        assertTrue(want in lines, "$lines")
        b.crashes.none()
    }

    /** Attack: a tick the form holds for a member who can no longer be added is sent, so every press answers stale. */
    @Test
    fun aTickOfAMemberWhoCanNoLongerBeAddedIsNotSent() {
        val b = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        val vaultId = b.screen().vault.vaultId
        val addable = b.screen().members.first { it.canBeAdded }
        val tick = b.memberPart(addable.userId, "tick")
        b.tickRow(tick).tap.tick(true)
        b.seen()
        assertTrue(b.tickRow(tick).on, "the bed: ticked")
        val session = assertNotNull(b.api.fake.session)
        val member = session.account.vaults.first { it.vaultId == vaultId }.members.first { it.userId == addable.userId }
        session.currentContacts -= assertNotNull(member.contact).userId
        b.api.fake.script.changed()
        b.seen()
        assertFalse(b.screen().members.first { it.userId == addable.userId }.canBeAdded, "the bed: no longer addable")
        assertFalse(b.tickRow(tick).enabled, "the bed: its row is off")
        b.typeName("Kept")
        b.move("Kept")
        assertEquals(1, b.api.moves.size, "the move runs: ${b.m.said.value}")
        assertTrue(b.api.ticks.none { it.first == addable.userId && it.second }, "${b.api.ticks}")
        assertEquals(emptySet<String>(), b.api.tickedAtMove.single())
        b.crashes.none()
    }

    /**
     * Attack: an answer that leaves neither a stop nor a finish is said nowhere once the page stepped aside and came
     * back, whether it came back before the answer (no snapshot handed between the answer and the look) or after it.
     */
    @Test
    fun anAnswerWithNoStopIsSaidOnceWhenItsPageStandsAgain() {
        val ways = listOf("backBeforeTheAnswer", "backAfterTheAnswer")
        for (i in 0 until minOf(ways.size, BOUND)) {
            val way = ways[i]
            val b = Bed(FakeScene.MOVE_EVERYTHING)
            b.api.answer = VaultActionResult.FAILED
            val n = b.number()
            val gate = b.runHeld("Run")
            b.aside()
            if (way == "backBeforeTheAnswer") {
                b.back()
                assertNotEquals(n, b.number(), "$way: the bed: a new opening")
                gate.complete(Unit)
            } else {
                gate.complete(Unit)
                assertNull(b.m.said.value, "$way: nothing said while the page stands aside")
                b.back()
            }
            val said = assertNotNull(b.m.said.value, "$way: said as the page stands again")
            assertEquals(VaultActionResult.FAILED, said.result, way)
            assertNotNull(b.m.saidOn(b.api.snapshot), "$way: said above the move's page")
            assertNull(b.screen().stopped, "$way: the bed: no stop")
            assertNull(b.screen().finished, "$way: the bed: no finish")
            b.m.clearSaid()
            b.seen()
            b.all()
            assertNull(b.m.said.value, "$way: a further snapshot says nothing again")
            b.aside()
            b.back()
            assertNull(b.m.said.value, "$way: nor a further coming back")
            b.crashes.none()
        }
    }

    /** Attack: an answer held for the move's page is said after a lock and an unlock. */
    @Test
    fun aHeldAnswerGoesUnsaidAtALock() {
        val b = Bed(FakeScene.MOVE_EVERYTHING)
        b.api.answer = VaultActionResult.FAILED
        val gate = b.runHeld("Run")
        b.aside()
        gate.complete(Unit)
        assertNull(b.m.said.value, "the bed: nothing said while aside")
        // The case keeps the move's screen standing across the lock, as an engine keeps an unfinished move.
        b.api.moving = b.screen()
        b.lock()
        assertFalse(b.shown(), "the bed: locked")
        b.unlock()
        b.m.clearSaid()
        b.back()
        assertNull(b.m.said.value, "let go at the lock")
        b.crashes.none()
    }

    /** Attack: an answer held for one vault's move is said on another vault's move page, or later on its own. */
    @Test
    fun aHeldAnswerGoesUnsaidWhenThePageStandsForAnotherVault() {
        val b = Bed()
        assertNotNull(b.api.fake.session).account.addVault(HOME, RoleInVault.OWNER)
        b.api.fake.script.changed()
        b.seen()
        b.sharing()
        b.openFor(FAMILY)
        b.api.answer = VaultActionResult.FAILED
        val gate = b.runHeld("Run")
        b.api.hideMoving = true
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the Sharing page stands")
        gate.complete(Unit)
        assertNull(b.m.said.value, "the bed: nothing said while the page is away")
        b.api.fake.vaults.closeMoveEverything()
        b.api.hideMoving = false
        b.seen()
        b.openFor(HOME)
        assertEquals(b.rowOf(HOME).vaultId, b.screen().vault.vaultId, "the bed: the other vault's page")
        assertNull(b.m.said.value, "not said on another vault's page")
        b.tap(b.part("close"))
        assertNull(b.api.snapshot.account?.moving, "the bed: closed")
        b.openFor(FAMILY)
        assertEquals(b.rowOf(FAMILY).vaultId, b.screen().vault.vaultId, "the bed: its own vault's page again")
        assertNull(b.m.said.value, "let go: not said when its own vault's page stands later")
        b.crashes.none()
    }

    /** Attack: a held answer said over the answer of a newer move of the same vault, or said again after it. */
    @Test
    fun onlyTheNewerMovesAnswerIsSaid() {
        val b = Bed(FakeScene.MOVE_EVERYTHING)
        b.api.answer = VaultActionResult.FAILED
        val gate = b.runHeld("Run")
        b.aside()
        gate.complete(Unit)
        b.back()
        assertEquals(VaultActionResult.FAILED, b.m.said.value?.result, "the bed: the first answer said")
        b.api.answer = VaultActionResult.STALE
        val again = b.runHeld("Again")
        again.complete(Unit)
        b.seen()
        assertEquals(2, b.api.moves.size, "the bed: two moves")
        assertEquals(VaultActionResult.STALE, b.m.said.value?.result, "the newer answer is said")
        b.m.clearSaid()
        b.aside()
        b.back()
        assertNull(b.m.said.value, "nothing of either is said again")
        b.crashes.none()
    }

    /** Attack: an answer the screen shows by its own stop is held and said above it too, or said twice. */
    @Test
    fun anAnswerLeftAsAStopIsNeitherHeldNorSaid() {
        val b = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        b.api.fake.script.nextMoveStop = FakeScript.MoveStopAt.HALF_MADE_CHANGED_AFTER_READ
        val gate = b.runHeld("Run")
        b.aside()
        gate.complete(Unit)
        b.back()
        assertNotNull(b.screen().stopped, "the bed: a stop")
        assertTrue(b.ids().any { it.startsWith(b.part("stop.")) }, "the stop is drawn: ${b.ids()}")
        assertNull(b.m.said.value, "not said above the page")
        b.aside()
        b.back()
        assertNull(b.m.said.value, "nor at a later coming back")
        b.crashes.none()
    }

    /**
     * Attack: the Sharing page's press that opens a move is drawn off while a run is out but stays off once it ended,
     * with no snapshot handed after the end.
     */
    @Test
    fun aRunsEndDrawsTheSharingPagesPressOnAgain() {
        val b = Bed()
        assertNotNull(b.api.fake.session).account.addVault(HOME, RoleInVault.OWNER)
        b.api.fake.script.changed()
        b.seen()
        b.sharing()
        b.openFor(FAMILY)
        b.api.answer = VaultActionResult.FAILED
        val gate = b.runHeld("Run")
        // The page goes in the fake itself, so the screens draw the Sharing page.
        b.api.fake.vaults.closeMoveEverything()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the Sharing page")
        val id = IphoneSharingRows.vaultRowId(b.rowOf(HOME).vaultId, "moveEverything")
        assertFalse(b.press(id).enabled, "off while the run is out")
        gate.complete(Unit)
        assertFalse(b.actions.moveRuns, "the run's mark went with its end")
        assertTrue(b.press(id).enabled, "rows built anew draw it on, with no snapshot handed")
        b.crashes.none()
    }

    /** Attack: the drawn press that opens a move of another vault on the Sharing page is on while a run is out. */
    @Test
    fun theDrawnSharingPressOfAnotherVaultIsOffWhileARunIsOut() {
        val b = Bed()
        assertNotNull(b.api.fake.session).account.addVault(HOME, RoleInVault.OWNER)
        b.api.fake.script.changed()
        b.seen()
        b.sharing()
        b.openFor(FAMILY)
        val gate = b.runHeld("Run")
        // The page goes in the fake itself, as a lock or the engine might, so the screens draw the Sharing page.
        b.api.fake.vaults.closeMoveEverything()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the Sharing page")
        val id = IphoneSharingRows.vaultRowId(b.rowOf(HOME).vaultId, "moveEverything")
        val drawn = b.press(id)
        assertFalse(drawn.enabled, "drawn off while the run is out")
        val opens = b.api.opens.size
        drawn.tap.press(emptyMap())
        b.seen()
        assertEquals(opens, b.api.opens.size, "a tap opens nothing: ${b.api.opens}")
        gate.complete(Unit)
        b.seen()
        assertTrue(b.press(id).enabled, "drawn on again once the run ended")
        b.crashes.none()
    }

    /** Attack: a member who can no longer be added is drawn with the tick the form holds on, though not moved. */
    @Test
    fun aMemberWhoCannotBeAddedIsDrawnWithItsTickOff() {
        val b = Bed(FakeScene.MOVE_EVERYTHING_FROZEN)
        val vaultId = b.screen().vault.vaultId
        val addable = b.screen().members.first { it.canBeAdded }
        val tick = b.memberPart(addable.userId, "tick")
        b.tickRow(tick).tap.tick(true)
        b.seen()
        assertTrue(b.tickRow(tick).on, "the bed: ticked")
        val session = assertNotNull(b.api.fake.session)
        val member = session.account.vaults.first { it.vaultId == vaultId }.members.first { it.userId == addable.userId }
        session.currentContacts -= assertNotNull(member.contact).userId
        b.api.fake.script.changed()
        b.seen()
        assertFalse(b.screen().members.first { it.userId == addable.userId }.canBeAdded, "the bed: no longer addable")
        val row = b.tickRow(tick)
        assertFalse(row.on, "its tick is drawn off")
        assertFalse(row.enabled, "its row is off")
        assertNotNull(b.row(b.memberPart(addable.userId, "connectFirst")), "the connect-first line stays")
        b.typeName("Kept")
        b.move("Kept")
        assertEquals(1, b.api.moves.size, "the move runs: ${b.m.said.value}")
        assertTrue(b.api.ticks.none { it.first == addable.userId && it.second }, "${b.api.ticks}")
        assertEquals(emptySet<String>(), b.api.tickedAtMove.single())
        b.crashes.none()
    }

    /**
     * Attack: a run ends with an answer that publishes no snapshot while the Sharing page is drawn, and nothing the
     * phone watches changes, so the presses drawn off for the run stay off.
     */
    @Test
    fun aRunsEndWithNoSnapshotMakesTheWatcherCallForTheRunsPart() {
        val b = Bed()
        assertNotNull(b.api.fake.session).account.addVault(HOME, RoleInVault.OWNER)
        b.api.fake.script.changed()
        b.seen()
        b.sharing()
        b.openFor(FAMILY)
        b.api.answer = VaultActionResult.FAILED
        val gate = b.runHeld("Run")
        b.api.fake.vaults.closeMoveEverything()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the Sharing page")
        val id = IphoneSharingRows.vaultRowId(b.rowOf(HOME).vaultId, "moveEverything")
        assertFalse(b.press(id).enabled, "off while the run is out")
        val calls = ArrayList<IphoneScreenPart>()
        IphoneScreens(b.m, b.crashes.scope, { calls += it })
        assertTrue(calls.isEmpty(), "the bed: nothing called yet: $calls")
        gate.complete(Unit)
        assertTrue(IphoneScreenPart.MOVE_RUN in calls, "the watcher is called for the run's part: $calls")
        assertFalse(IphoneScreenPart.SNAPSHOT in calls, "no snapshot was handed: $calls")
        assertTrue(calls.size <= BOUND, "$calls")
        assertFalse(b.actions.moveRuns, "the run's mark went with its end")
        assertTrue(b.press(id).enabled, "rows built anew draw the press on")
        b.crashes.none()
    }

    /** Attack: the run's flow is true before a move, stays true after the end, or is not true again for a second move. */
    @Test
    fun theRunsFlowIsTrueOnlyWhileARunIsOut() {
        val b = Bed(FakeScene.MOVE_EVERYTHING)
        assertFalse(b.m.moveRunOut.value, "false before any move")
        b.api.answer = VaultActionResult.FAILED
        val first = b.runHeld("Run")
        assertTrue(b.m.moveRunOut.value, "true while the run is out")
        first.complete(Unit)
        b.seen()
        assertFalse(b.m.moveRunOut.value, "false after its end")
        val second = b.runHeld("Again")
        assertEquals(2, b.api.moves.size, "the bed: a second move")
        assertTrue(b.m.moveRunOut.value, "true again for a second move")
        second.complete(Unit)
        b.seen()
        assertFalse(b.m.moveRunOut.value, "false after the second end")
        b.crashes.none()
    }

    /** Attack: the held answer is said only when a snapshot follows the page's coming back, not by the rows' own look. */
    @Test
    fun aHeldAnswerIsSaidByTheRowsLookAlone() {
        val b = Bed(FakeScene.MOVE_EVERYTHING)
        b.api.answer = VaultActionResult.FAILED
        val gate = b.runHeld("Run")
        b.aside()
        gate.complete(Unit)
        assertNull(b.m.said.value, "held while the page stands aside")
        b.api.opened = null
        val ids = b.ids()
        assertTrue(ids.isNotEmpty(), "the bed: rows were built")
        val said = b.m.said.value
        assertEquals(VaultActionResult.FAILED, said?.result, "the rows' look says it")
        b.seen()
        assertTrue(b.m.said.value === said, "the snapshot after does not say it again")
        b.m.clearSaid()
        b.seen()
        b.all()
        assertNull(b.m.said.value, "nothing later")
        b.crashes.none()
    }

    /**
     * Attack: an answer held for a vault is said on the page of a vault with the same id under another account, or after
     * a sign-out. The bed signs no second account in: another account is shown by the snapshot's own account id.
     */
    @Test
    fun aHeldAnswerIsNotSaidUnderAnotherAccountOrAfterASignOut() {
        val b = Bed(FakeScene.MOVE_EVERYTHING)
        b.api.answer = VaultActionResult.FAILED
        val gate = b.runHeld("Run")
        b.aside()
        gate.complete(Unit)
        assertNull(b.m.said.value, "held while the page stands aside")
        b.api.otherAccount = "other-account"
        b.api.opened = null
        b.seen()
        assertTrue(b.shown(), "the bed: the page stands under the other account")
        assertTrue(b.ids().isNotEmpty())
        assertNull(b.m.said.value, "nothing said under another account")
        b.api.otherAccount = null
        b.aside()
        b.back()
        assertNull(b.m.said.value, "and the held answer is gone")

        val c = Bed(FakeScene.MOVE_EVERYTHING)
        c.api.answer = VaultActionResult.FAILED
        val held = c.runHeld("Run")
        c.aside()
        held.complete(Unit)
        c.m.run({ signOut() })
        c.seen()
        assertTrue(c.api.snapshot.phase != AppPhase.UNLOCKED, "the bed: signed out")
        assertNull(c.m.moveNumber(), "no page after the sign-out")
        assertNull(c.m.said.value, "nothing said after the sign-out")
        b.crashes.none()
        c.crashes.none()
    }
}
