package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.DeletionOutcomeUnknownNotice
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KitWipedNotice
import io.silencelen.andvari.core.app.LateRecoveryNotice
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.RecoveryRoute
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A notice is read first and the app's mark is only its sign: on every screen that carries the mark, any notice that is
 * showing stands above it, all of them in their own order, and the mark comes after them. With no notice showing, the
 * mark stands first, as before.
 */
class IphoneNoticesAboveMarkTest {
    private val label = InstanceLabel("Example", "https://example.com", ServerKind.PUBLIC_SERVER, false)

    /** The ids of the top rows of [l] that are the screen's own: the rows above every screen left out. */
    private fun own(l: IphoneRowList): List<String> = l.rows.map { it.id }.filter { !it.startsWith("frame.") }

    /** The ids of the top rows of [l], those above every screen too. */
    private fun top(l: IphoneRowList): List<String> = l.rows.map { it.id }

    // ---- the first screen ----

    /** The first page's notices and what belongs to them, by the start of their ids. */
    private val firstRunNotices = listOf(
        "firstRun.notice", "firstRun.sessionNotConfirmed", "firstRun.heldOperator", "firstRun.kitWiped.",
        "firstRun.savedSignInUnreadable", "firstRun.lateRecovery", "firstRun.accountDeleted", "firstRun.deletionUnknown",
        "firstRun.deletionForget",
    )

    private fun isFirstRunNotice(id: String): Boolean = firstRunNotices.any { id == it || id.startsWith("$it.") || (it.endsWith(".") && id.startsWith(it)) }

    /** Attack: the mark not first on a first screen with nothing to say, or anything drawn above it. */
    @Test
    fun withNoNoticeTheFirstScreensMarkStandsFirst() {
        val b = RowsBed(FakeScene.FIRST_RUN)
        val l = b.screens.rows
        assertTrue(l.rows.none { it is IphoneRow.Notice }, "the bed: no notice")
        assertEquals("firstRun.mark", top(l).first(), "the mark first: ${top(l)}")
        assertEquals(IphoneMarkSize.FULL, b.row<IphoneRow.Mark>(l, "firstRun.mark").size, "FULL")
        b.crashes.none()
    }

    /** Attack: the first screen's one notice drawn under its mark. */
    @Test
    fun theFirstScreensOneNoticeStandsAboveItsMark() {
        val b = RowsBed(FakeScene.FIRST_RUN_RECOVERY_STOPPED)
        b.m.onSnapshot(b.api.snapshot)
        val ids = own(b.screens.rows)
        assertEquals(listOf("firstRun.notice", "firstRun.mark", "firstRun.invite"), ids.take(3), "the notice, then the mark, then the choices: $ids")
        b.crashes.none()
    }

    /** Attack: one notice left under the mark, the notices out of their order, or a choice drawn above the mark. */
    @Test
    fun everyNoticeOfTheFirstScreenStandsAboveItsMarkInTheirOrder() {
        val b = RowsBed(FakeScene.FIRST_RUN) { true }
        b.api.fake.entryFlow.reset(
            FirstRunNotice.SIGNED_OUT_BY_SERVER,
            AccountDeletedNotice("ada@example.com", label),
            DeletionOutcomeUnknownNotice("ada@example.com", label),
            false,
        )
        b.api.fake.publish()
        b.m.onSnapshot(b.api.snapshot)
        b.api.fake.entryFlow.lateOutcome(LateRecoveryNotice("ada@example.com", label, RecoveryRoute.OPERATOR_HELP, LateRecoveryResult.REFUSED))
        b.m.onSnapshot(b.api.snapshot)
        val l = b.screens.rows
        val ids = own(l)
        val at = ids.indexOf("firstRun.mark")
        assertTrue(at > 0, "something above the mark: $ids")
        val notices = l.rows.filterIsInstance<IphoneRow.Notice>().map { it.id }
        assertEquals(
            listOf("firstRun.notice", "firstRun.savedSignInUnreadable", "firstRun.lateRecovery", "firstRun.accountDeleted", "firstRun.deletionUnknown"),
            notices,
            "the bed: five notices, in their order",
        )
        assertTrue(ids.take(at).all { isFirstRunNotice(it) }, "only notices above the mark: $ids")
        assertEquals(notices, ids.take(at).filter { it in notices }, "every notice above the mark, in their order: $ids")
        assertTrue(ids.drop(at + 1).none { isFirstRunNotice(it) }, "nothing of a notice under the mark: $ids")
        assertEquals("firstRun.invite", ids[at + 1], "the choices directly under the mark: $ids")
        b.crashes.none()
    }

    // ---- the lock screen ----

    /** The model and the lock rows over a locked account, with a lock screen the case builds by hand. */
    private class LockBed {
        val crashes = Crashes()
        val api = fake(FakeScene.LOCKED)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val form = IphoneForm(m, null, {}, {})
        var set: AppSnapshot? = null

        fun screen(signedOutByServer: Boolean = false, notConfirmed: Boolean = false, previous: Boolean = false, keys: CopyLine? = null, deletion: Boolean = false): LockedScreen {
            val p = assertNotNull(api.snapshot.locked, "the bed: locked").prompt
            return LockedScreen(
                MasterPasswordPrompt(p.email, p.instance, ""),
                quickUnlock = false,
                signedOutByServer = signedOutByServer,
                previousPasswordOpensCopy = previous,
                deletionOutcomeUnknown = deletion,
                sessionNotConfirmed = notConfirmed,
                keysAtServerLine = keys,
            )
        }

        fun lockWith(locked: LockedScreen) {
            val s = api.snapshot
            set = AppSnapshot(AppPhase.LOCKED, null, locked, null, s.instance, s.oldData, false)
        }

        fun ids(): List<String> = IphoneLockRows.locked(form, m, "case", { set ?: api.snapshot }, screens.actions).rows.map { it.id }
    }

    /** Attack: the lock screen's mark not first with nothing to say, or not directly over its title. */
    @Test
    fun withNoNoticeTheLockScreensMarkStandsFirst() {
        val b = RowsBed(FakeScene.LOCKED)
        b.m.onSnapshot(b.api.snapshot)
        val ids = top(b.screens.rows)
        assertEquals(listOf("lock.mark", "lock.title"), ids.take(2), "the mark, then the title: $ids")
        b.crashes.none()
    }

    /** Attack: the line of the session's end drawn under the mark, or the mark parted from its title. */
    @Test
    fun theLockScreensEndLineStandsAboveItsMark() {
        val b = LockBed()
        b.lockWith(b.screen(signedOutByServer = true, notConfirmed = true))
        val ids = b.ids()
        assertEquals(listOf("lock.end", "lock.mark", "lock.title"), ids.take(3), "the notice, then the mark and its title: $ids")
        b.crashes.none()
    }

    /** Attack: a line that is no notice moved above the mark, or the notices out of their order. */
    @Test
    fun onTheLockScreenOnlyItsNoticesStandAboveTheMarkInTheirOrder() {
        val b = LockBed()
        b.lockWith(b.screen(signedOutByServer = true, notConfirmed = true, previous = true, keys = CopyLine.of(CopyKey.UNLOCK_KEYS_AT_SERVER), deletion = true))
        val ids = b.ids()
        assertEquals(listOf("lock.end", "lock.deletion", "lock.mark", "lock.title"), ids.filter { it in setOf("lock.end", "lock.deletion", "lock.mark", "lock.title") }, "the notices, then the mark and its title: $ids")
        val at = ids.indexOf("lock.mark")
        assertTrue(ids.take(at).all { it == "lock.end" || it.startsWith("lock.deletion") }, "only notices above the mark: $ids")
        assertEquals("lock.title", ids[at + 1], "the title directly under the mark: $ids")
        val under = ids.filter { it in setOf("lock.title", "lock.keysAtServer", "lock.previous", "lock.gap", "lock.password") }
        assertEquals(listOf("lock.title", "lock.keysAtServer", "lock.previous", "lock.gap", "lock.password"), under, "the other lines under the title as before: $ids")
        b.crashes.none()
    }

    /** Attack: the deletion's line or its offer to forget drawn under the mark. */
    @Test
    fun theLockScreensDeletionAndItsOfferStandAboveItsMark() {
        val crashes = Crashes()
        val api = fake(FakeScene.LOCKED)
        val m = model(api, crashes)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault open")
        api.script.deletionOutcomeUnknown = true
        api.lock()
        m.onSnapshot(api.snapshot)
        assertTrue(assertNotNull(api.snapshot.locked, "the bed: locked").deletionOutcomeUnknown, "the bed: the flag")
        val screens = IphoneScreens(m, crashes.scope, {})
        val ids = own(screens.rows)
        val at = ids.indexOf("lock.mark")
        assertEquals(listOf("lock.deletion", "lock.deletionForget.offer"), ids.take(at), "the deletion's line and its offer, then the mark: $ids")
        assertEquals("lock.title", ids[at + 1], "the title directly under the mark: $ids")
        crashes.none()
    }

    // ---- the other screens with the mark ----

    private fun wiped(): KitWipedNotice = KitWipedNotice("ann@example.test", CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, null, null, false, null)

    /**
     * The screen of [scene], built by [build] over a snapshot that carries [notice] (none where null), with the rows above
     * every screen in front: the ids of its top rows.
     */
    private fun framed(
        scene: FakeScene,
        notice: KitWipedNotice?,
        build: (IphoneForm, String, () -> AppSnapshot, IphoneActions, (List<IphoneRow>) -> List<IphoneRow>) -> IphoneRowList,
    ): List<String> {
        val b = RowsBed(scene)
        b.m.onSnapshot(b.api.snapshot)
        val s = b.api.snapshot
        val set = AppSnapshot(s.phase, s.entry, s.locked, null, s.instance, s.oldData, false, kitWiped = notice)
        val now = { set }
        val form = IphoneForm(b.m, null, {}, {})
        val actions = b.screens.actions
        val ids = top(build(form, "case", now, actions) { own -> IphoneFrameRows.inFront(form, b.m, now, actions, own) })
        b.crashes.none()
        return ids
    }

    /** Attack: a notice above every screen drawn under the mark of a sign-in or recovery screen, or the mark not first with none. */
    @Test
    fun onTheSignInAndRecoveryScreensANoticeStandsAboveTheMarkAndWithNoneTheMarkIsFirst() {
        val cases: List<Pair<String, Pair<FakeScene, (IphoneForm, String, () -> AppSnapshot, IphoneActions, (List<IphoneRow>) -> List<IphoneRow>) -> IphoneRowList>>> = listOf(
            "signIn" to (FakeScene.SIGN_IN to { f, k, n, a, fr -> IphoneEntryRows.signIn(f, k, n, a, fr) }),
            "kitEntry" to (FakeScene.KIT_ENTRY to { f, k, n, a, fr -> IphoneEntryRows.kitEntry(f, k, n, a, fr) }),
            "kitRecover" to (FakeScene.KIT_RECOVER to { f, k, n, a, fr -> IphoneEntryRows.kitRecover(f, k, n, a, fr) }),
        )
        for ((name, case) in cases) {
            val (scene, build) = case
            val none = framed(scene, null, build)
            assertEquals("$name.mark", none.first(), "$scene, no notice: the mark first: $none")
            val with = framed(scene, wiped(), build)
            val at = with.indexOf("$name.mark")
            assertTrue("frame.kitWiped.account" in with, "$scene, the bed: the notice stands: $with")
            assertTrue(at > 0 && with.take(at).all { it.startsWith("frame.kitWiped.") }, "$scene: the notice, then the mark: $with")
            assertTrue(with.drop(at + 1).all { it.startsWith("$name.") }, "$scene: the screen's own rows under the mark: $with")
        }
    }

    /** The bed itself: the scenes above are the screens they name. */
    @Test
    fun theScenesAreTheScreensTheyName() {
        for ((scene, kind) in listOf(
            FakeScene.SIGN_IN to io.silencelen.andvari.core.app.EntryScreen.SignIn::class,
            FakeScene.KIT_ENTRY to io.silencelen.andvari.core.app.EntryScreen.KitEntry::class,
            FakeScene.KIT_RECOVER to io.silencelen.andvari.core.app.EntryScreen.KitRecover::class,
        )) {
            val b = RowsBed(scene)
            assertTrue(kind.isInstance(b.api.snapshot.entry), "$scene: ${b.api.snapshot.entry}")
            assertIs<AppSnapshot>(b.api.snapshot)
            b.crashes.none()
        }
    }
}
