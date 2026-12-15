package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.KitWipedNotice
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The fake, with the notice that the server's policy removed this device's copy handed in its snapshot as the test sets
 * it ([notice]), and where [kitNotice] is set a wiped kit's notice beside it. Every dismiss of the policy's notice that reaches
 * it is recorded; only the notice on show is taken.
 */
private class PolicyBeside(val ends: Ends) : AppApi by ends {
    var notice: PolicyWipeNotice? = null
    var kitNotice: KitWipedNotice? = null
    val dismissed = ArrayList<PolicyWipeNotice>()
    private var cachedBase: AppSnapshot? = null
    private var cachedNotice: PolicyWipeNotice? = null
    private var cachedKit: KitWipedNotice? = null
    private var cached: AppSnapshot? = null
    private val drawn = MutableStateFlow(ends.snapshot)

    override val snapshots: StateFlow<AppSnapshot> get() = drawn
    override val snapshot: AppSnapshot get() = derive().also { drawn.value = it }

    init {
        CoroutineScope(Dispatchers.Unconfined).launch { ends.snapshots.collect { drawn.value = derive() } }
    }

    private fun derive(): AppSnapshot {
        val base = ends.snapshot
        val n = notice
        val k = kitNotice
        val c = cached
        if (c != null && cachedBase === base && cachedNotice === n && cachedKit === k) return c
        val s = AppSnapshot(
            base.phase, base.entry, base.locked, base.account, base.instance, base.oldData, base.busy,
            keptSignedOut = base.keptSignedOut,
            keptSignedOutNotConfirmed = base.keptSignedOutNotConfirmed,
            keptSignedOutLine = base.keptSignedOutLine,
            keptSignedOutSignOutFirstLine = base.keptSignedOutSignOutFirstLine,
            containedFaults = base.containedFaults,
            kitWiped = k,
            earlierAccount = base.earlierAccount,
            rememberedNewAccount = base.rememberedNewAccount,
            policyWipe = n,
            closedForPolicy = base.closedForPolicy,
            policyWipeOwed = base.policyWipeOwed,
        )
        cachedBase = base
        cachedNotice = n
        cachedKit = k
        cached = s
        return s
    }

    fun publish() {
        drawn.value = derive()
    }

    override fun dismissPolicyWipe(notice: PolicyWipeNotice) {
        dismissed += notice
        if (this.notice !== notice) return
        this.notice = null
        publish()
    }

    override fun dismissKitWiped(notice: KitWipedNotice) {
        if (kitNotice !== notice) return
        kitNotice = null
        publish()
    }
}

/** The iPhone's screens over the fake on [scene]. */
private class PolicyBed(scene: FakeScene) {
    val crashes = Crashes()
    val ends = Ends(fake(scene))
    val api = PolicyBeside(ends)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    /** [n] handed by the engine, as it hands a new notice. */
    fun wipe(n: PolicyWipeNotice?) {
        api.notice = n
        api.publish()
        m.onSnapshot(api.snapshot)
    }

    /** A wiped kit's notice [n] handed beside it. */
    fun kitWiped(n: KitWipedNotice?) {
        api.kitNotice = n
        api.publish()
        m.onSnapshot(api.snapshot)
    }

    fun rows(): IphoneRowList = screens.rows

    fun all(l: IphoneRowList = rows()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }

    fun ids(l: IphoneRowList = rows()): List<String> = all(l).map { it.id }

    fun tap(p: IphoneRow.Press) {
        p.tap.press(emptyMap())
        m.onSnapshot(api.snapshot)
    }
}

private const val SERVER = "Home server"
private const val FRAME = "frame.policyWipe."
private const val DISMISS_ROW = "frame.policyWipe.dismiss."
private const val GAP_ROW = "frame.policyWipe.gap"
private const val KIT_DISMISS_ROW = "frame.kitWiped.dismiss."

private fun notice(notSent: Int = 0, unsure: Int = 0, cannotTell: Boolean = false, moves: Int = 0, held: Int = 0, parked: Int = 0): PolicyWipeNotice =
    PolicyWipeNotice(
        origin = "https://home.example",
        serverName = SERVER,
        notSent = notSent,
        unsure = unsure,
        cannotTell = cannotTell,
        unfinishedMoves = moves,
        held = held,
        parked = parked,
    )

/** The rows of [l] the notice draws above the screen. */
private fun noticeRows(b: PolicyBed, l: IphoneRowList): List<IphoneRow> = b.all(l).filter { it.id.startsWith(FRAME) }

/** The notice's one dismiss in [l]. */
private fun dismissOf(b: PolicyBed, l: IphoneRowList = b.rows()): IphoneRow.Press =
    assertIs<IphoneRow.Press>(b.all(l).single { it.id.startsWith(DISMISS_ROW) }, "one dismiss: ${b.ids(l)}")

/**
 * The notice that the server's policy removed this device's copy of the vault ([AppSnapshot.policyWipe]), drawn above
 * every screen as the phone's other app draws it: the engine's lines in its order and in its words, each in the plain
 * look (it says what happened, it is not a fault), then one quiet dismiss bound to the notice it was drawn for.
 */
class IphonePolicyWipeNoticeTest {
    /** Attack: the lines reworded, reordered, dropped or drawn as a fault, a known number hidden, a second press. */
    @Test
    fun theNoticeDrawsTheEnginesLinesInOrderThenOneDismiss() {
        val cases = listOf(
            "nothing lost" to notice(),
            "one lost" to notice(notSent = 1),
            "some lost, some unsure" to notice(notSent = 3, unsure = 2),
            "the copy could not be opened" to notice(cannotTell = true),
            "at least some lost, more cannot be told" to notice(notSent = 2, cannotTell = true),
            "held copies with changes parked" to notice(held = 1, parked = 2),
            "a move left half-done" to notice(notSent = 1, moves = 2),
        )
        val b = PolicyBed(FakeScene.VAULTS)
        assertTrue(noticeRows(b, b.rows()).isEmpty(), "the bed: nothing of a notice yet")
        for ((what, n) in cases) {
            b.wipe(n)
            val rows = noticeRows(b, b.rows())
            val lines = n.lines
            assertTrue(lines.isNotEmpty(), "the bed: $what has lines")
            assertEquals(lines.size + 2, rows.size, "$what: a gap, its lines, then the dismiss: ${rows.map { it.id }}")
            assertEquals(GAP_ROW, assertIs<IphoneRow.Gap>(rows[0], "$what: a gap first, so no line above shares its box").id)
            lines.forEachIndexed { i, line ->
                val row = assertIs<IphoneRow.Line>(rows[i + 1], "$what: line ${i + 1}")
                assertEquals(line.english, row.text.shown(), "$what: line ${i + 1} in the engine's words, byte for byte")
                assertEquals(IphoneLineLook.PLAIN, row.look, "$what: line ${i + 1} in the plain look")
            }
            val close = assertIs<IphoneRow.Press>(rows.last(), "$what: the dismiss last")
            assertTrue(close.id.startsWith(DISMISS_ROW), close.id)
            assertEquals(IphonePlaceholder.DISMISS, assertIs<IphoneText.Ph>(close.label).placeholder, "$what: the dismiss says so")
            assertEquals(IphonePressStyle.QUIET, close.style, "$what: a quiet press, as the other app's")
            assertTrue(close.enabled, "$what: it can be pressed")
            assertEquals(1, rows.count { it is IphoneRow.Press }, "$what: one press only")
        }
        b.crashes.none()
    }

    /** Attack: the notice left off a screen or a phase the other app draws it on, drawn where there is none, or drawn twice. */
    @Test
    fun theNoticeStandsAboveEveryScreenInEveryPhaseOnce() {
        val phases = HashSet<AppPhase>()
        var seen = 0
        for (scene in FakeScene.entries) {
            val b = PolicyBed(scene)
            val bare = b.rows()
            assertTrue(b.ids(bare).none { it.startsWith(FRAME) }, "$scene: nothing without a notice: ${b.ids(bare)}")
            val n = notice(notSent = 2, unsure = 1)
            b.wipe(n)
            val l = b.rows()
            val ids = b.ids(l)
            assertEquals(n.lines.size + 2, ids.count { it.startsWith(FRAME) }, "$scene: the gap, the lines and the dismiss once: $ids")
            assertEquals(1, ids.count { it.startsWith(DISMISS_ROW) }, "$scene: one dismiss: $ids")
            // In front of the screen's own rows: nothing before the notice's last row but the frame's rows.
            val last = ids.indexOfLast { it.startsWith(FRAME) }
            assertTrue(ids.take(last + 1).all { it.startsWith("frame.") }, "$scene: in front of the screen's own rows: $ids")
            assertEquals(ids.size, ids.toSet().size, "$scene: no two rows share an id: $ids")
            phases += b.api.snapshot.phase
            seen++
            b.crashes.none()
        }
        assertEquals(FakeScene.entries.size, seen, "the bed: every scene was seen")
        assertTrue(AppPhase.ENTRY in phases && AppPhase.LOCKED in phases && AppPhase.UNLOCKED in phases, "the entry, the lock and the open vault: $phases")
    }

    /** Attack: a dismiss kept from an earlier notice takes a newer one, or one already dismissed acts again. */
    @Test
    fun theDismissTakesTheNoticeOnShowAndOnlyThatOne() {
        val b = PolicyBed(FakeScene.VAULTS)
        val a = notice(notSent = 1)
        b.wipe(a)
        val keptA = dismissOf(b)
        // Another removal since: a notice with the same words, the same server, another object.
        val n = notice(notSent = 1)
        b.wipe(n)
        b.tap(keptA)
        assertSame(n, b.api.snapshot.policyWipe, "the dismiss drawn for the earlier notice leaves the one on show")
        assertTrue(b.api.dismissed.isEmpty(), "nothing was asked: ${b.api.dismissed.size}")
        val ownN = dismissOf(b)
        assertNotEquals(keptA.id, ownN.id, "the two notices' dismisses tell them apart")
        assertTrue(SERVER !in ownN.id, "without the server's name: ${ownN.id}")

        b.tap(ownN)
        assertNull(b.api.snapshot.policyWipe, "its own dismiss takes it")
        assertEquals(1, b.api.dismissed.size, "asked once")
        assertSame(n, b.api.dismissed.single(), "for the notice on show")
        b.tap(ownN)
        assertEquals(1, b.api.dismissed.size, "a dismiss of a notice already dismissed asks nothing")
        assertTrue(noticeRows(b, b.rows()).isEmpty(), "nothing of it stands")
        b.crashes.none()
    }

    /**
     * Attack: the model passes on a dismiss for a notice that is no longer the one on show (a press that reached it from an
     * earlier drawing, past the form), so the engine is asked to take a notice it no longer shows, or the newer one goes.
     */
    @Test
    fun theModelPassesOnADismissOnlyForTheNoticeOnShow() {
        val b = PolicyBed(FakeScene.VAULTS)
        val a = notice(notSent = 1)
        b.wipe(a)
        val n = notice(notSent = 2)
        b.wipe(n)
        b.m.dismissPolicyWipe(a)
        assertSame(n, b.api.snapshot.policyWipe, "the newer notice stands")
        assertTrue(b.api.dismissed.isEmpty(), "the engine was not asked for the earlier notice: ${b.api.dismissed.size}")
        b.m.dismissPolicyWipe(n)
        assertNull(b.api.snapshot.policyWipe, "the notice on show is taken")
        assertSame(n, b.api.dismissed.single(), "asked once, for the notice on show")
        b.crashes.none()
    }

    /** Attack: with a wiped kit's notice beside it, a drawing again gives either notice's dismiss a new id, so a tap finds no row. */
    @Test
    fun besideAWipedKitsNoticeEachKeepsItsOwnDismiss() {
        val b = PolicyBed(FakeScene.VAULTS)
        val kit = KitWipedNotice("kit.owner@example.org", CopyKey.KIT_WIPED_AFTER_RECOVERY, null, null, false, null)
        val n = notice(notSent = 1)
        b.kitWiped(kit)
        b.wipe(n)
        val first = b.rows()
        val policyId = dismissOf(b, first).id
        val kitId = assertIs<IphoneRow.Press>(b.all(first).single { it.id.startsWith(KIT_DISMISS_ROW) }, "the kit's dismiss").id
        val firstIds = b.ids(first)
        assertTrue(firstIds.indexOf(kitId) < firstIds.indexOf(GAP_ROW), "after the wiped kit's notice, as the other app orders them: $firstIds")
        val again = b.rows()
        assertEquals(policyId, dismissOf(b, again).id, "the policy notice's dismiss keeps its id")
        assertEquals(kitId, b.all(again).single { it.id.startsWith(KIT_DISMISS_ROW) }.id, "the kit notice's dismiss keeps its id")

        b.tap(dismissOf(b, again))
        assertNull(b.api.snapshot.policyWipe, "the policy notice's dismiss takes it")
        assertNotNull(b.api.snapshot.kitWiped, "and leaves the kit's notice")
        assertEquals(kitId, b.all(b.rows()).single { it.id.startsWith(KIT_DISMISS_ROW) }.id, "the kit notice's dismiss still keeps its id")
        b.crashes.none()
    }
}
