package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.UnlockForFilling
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.VaultContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every road on the written list ([PlaintextRoads.GATED]) goes through the ask, run against the real engine
 * on a phone and on a computer, each road with a vault that holds what it would hand out ([AskWorld.seed]):
 *  - outside the grace it hands out nothing: it says null at once, or it puts the ask on show and waits;
 *  - a cancel, a lock, or the lock after five wrong answers ends a waiting road with nothing, and the unlock after a
 *    lock does not resume it;
 *  - a grace that is over (30 s on the monotonic clock, or a lock) is outside again, for every road;
 *  - (the controls) inside the grace each road still hands its value out, so the tests above are not empty; an export,
 *    which asks when it opens even inside a grace, hands its file out after that export's own yes. A road the code
 *    retires (it hands out nothing, ever) leaves [HANDS_OUT_INSIDE_THE_GRACE] only with a written security review.
 * The ask's own road, [io.silencelen.andvari.core.app.AskAgainApi.requestSecret], is pinned field by field; then the
 * exports (decided: one yes at openExport covers that export only, until closeExport, a lock, a sign-out, an
 * account switch or 10 minutes, and opens no grace), and the fill unlock (decided: it is the yes for the one
 * fill it was started for, and opens no grace).
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class PlaintextRoadsTest {
    /** The roads that must still hand their value out inside the grace (the controls). */
    private val HANDS_OUT_INSIDE_THE_GRACE: Set<String> = PlaintextRoads.GATED.keys - "AskAgainApi.requestSecret"

    private val platforms = listOf(AppPlatform.ANDROID, AppPlatform.LINUX)

    /** How long a road may work with no ask on show before it counts as waiting (a backup runs its key derivation twice). */
    private val WORKING_MS = 120_000L

    /** What a road did when it was called once. */
    private sealed interface Outcome {
        class Done(val value: Any?) : Outcome
        class Waiting(val pending: Deferred<Any?>) : Outcome
    }

    /**
     * Call [road] once (with its opening, if it has one): done (at once, or after working with no ask on show), or
     * waiting (it suspended: on an ask, if the gate is right).
     */
    private suspend fun AskWorld.call(road: GatedRoad, s: AskWorld.Seeded): Outcome {
        val d = CoroutineScope(Dispatchers.Unconfined).async {
            road.opens?.invoke(this@call)
            road.hand(this@call, s)
        }
        letItWork(d)
        return if (d.isCompleted) Outcome.Done(d.await()) else Outcome.Waiting(d)
    }

    /** Call only [road]'s own hand, once (its opening already done). */
    private suspend fun AskWorld.callHand(road: GatedRoad, s: AskWorld.Seeded): Outcome {
        val d = CoroutineScope(Dispatchers.Unconfined).async { road.hand(this@callHand, s) }
        letItWork(d)
        return if (d.isCompleted) Outcome.Done(d.await()) else Outcome.Waiting(d)
    }

    /**
     * Let [d] go on while it works with no ask on show. A road may make its file on another thread (the backup does):
     * that is not waiting on the person, who is waited on only while an ask is on show. Bounded by [WORKING_MS], so a
     * road held up by anything else still counts as waiting.
     */
    private suspend fun AskWorld.letItWork(d: Deferred<*>) {
        withTimeoutOrNull(WORKING_MS) {
            while (!d.isCompleted && app.snapshot.ask == null) delay(5)
        }
    }

    private fun label(road: GatedRoad, w: AskWorld, i: Int) = "${road.name} #$i on ${w.platform}"

    /** A world whose server keeps files, with the rig's vault and one file on the login. */
    private suspend fun world(platform: AppPlatform): Pair<AskWorld, AskWorld.Seeded> {
        val w = AskWorld(platform)
        w.server.filesAnswer = true
        w.server.fileMaxBytes = 1_000_000L
        w.start()
        w.signUp()
        val s = w.seed()
        w.fileTheLogin(s)
        return w to s
    }

    /**
     * Start opening an export of [kind] as the export screen does. It may wait on its ask, or come back at once with the
     * ask on show: either way the export's file calls answer nothing before that export's yes.
     */
    private fun AskWorld.startExport(kind: ExportKind): Deferred<ActionResult> =
        CoroutineScope(Dispatchers.Unconfined).async { content.openExport(kind) }

    /** Open an export of [kind] and answer its ask with a yes; fails, by name, when the opening asks nothing. */
    private suspend fun AskWorld.exportWithItsYes(kind: ExportKind, what: String) {
        val opening = startExport(kind)
        assertIs<AskState.Asking>(app.snapshot.ask, "$what: an export asks when it opens")
        yes()
        letItWork(opening)
        assertTrue(opening.isCompleted, "$what: the export's opening still waits after its yes")
        opening.await()
        noAsk("$what: the export's yes took its ask away")
    }

    private fun csv(c: VaultContent): ExportFile? = runCatching { c.csvFile(acknowledged = true, plaintextAcknowledged = true) }.getOrNull()

    /** Outside the grace: [road] hands out nothing; a waiting road is on the ask and ends with nothing at [end]. */
    private suspend fun assertHandsOutNothing(w: AskWorld, s: AskWorld.Seeded, road: GatedRoad, what: String, end: suspend () -> Unit) {
        when (val o = w.call(road, s)) {
            is Outcome.Done -> {
                if (o.value != null) fail("$what: handed out a value outside the grace (no ask before it)")
                // A road that answers null at once may still have put an ask on show: it must not hand anything later.
                if (w.app.snapshot.ask != null) w.gate.cancelAsk()
            }
            is Outcome.Waiting -> {
                val ask = w.asking()
                assertTrue(ask.use == SecretUse.SHOW || ask.use == SecretUse.CLIPBOARD_COPY || ask.use == SecretUse.FILL, "$what: waits on an ask for a use of a secret, not ${ask.use}")
                end()
                w.letItWork(o.pending)
                assertTrue(o.pending.isCompleted, "$what: the road still waits after its ask ended")
                if (o.pending.await() != null) fail("$what: handed out a value after its ask ended without a yes")
            }
        }
    }

    private fun roadsOn(platform: AppPlatform) = gatedRoads.filter { platform in it.platforms }

    // ---- the list and the probes agree ----

    @Test fun everyGatedNameHasAProbeAndEveryProbeIsOnTheList() {
        val probed = gatedRoads.map { it.name }.toSet()
        assertEquals(emptySet(), (PlaintextRoads.GATED.keys - "AskAgainApi.requestSecret") - probed, "gated names with no probe")
        assertEquals(emptySet(), probed - PlaintextRoads.GATED.keys, "probes of names not on the list")
    }

    // ---- the controls: inside the grace each road still hands its value out (green on today's code) ----

    @Test fun control_insideTheGraceEachRoadHandsItsValueOut() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            val asks = w.app is AskAgainApi
            for ((i, road) in roadsOn(p).withIndex()) {
                if (road.name !in HANDS_OUT_INSIDE_THE_GRACE) continue
                // The ask's own calls need the engine's ask to run at all; on code with no ask they are not run here.
                if (road.name.startsWith("AskAgainApi.") && !asks) continue
                if (asks) w.openGrace(s.loginId)
                val opens = road.opens
                val o = if (opens == null) {
                    w.call(road, s)
                } else {
                    // An export asks when it opens, even inside the grace: its own yes, then its file.
                    val opening = CoroutineScope(Dispatchers.Unconfined).async { opens(w) }
                    if (asks && w.app.snapshot.ask != null) w.yes()
                    w.letItWork(opening)
                    assertTrue(opening.isCompleted, "${label(road, w, i)}: the opening still waits after its own yes")
                    opening.await()
                    w.callHand(road, s)
                }
                val value = (o as? Outcome.Done)?.value
                assertTrue(value != null, "${label(road, w, i)}: inside the grace the road hands nothing out (the rig is wrong, or the road was retired)")
            }
        }
    }

    // ---- outside the grace ----

    @Test fun outsideTheGraceNoRoadHandsOutAValue_andACancelEndsAWaitingOneWithNothing() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            for ((i, road) in roadsOn(p).withIndex()) {
                assertHandsOutNothing(w, s, road, label(road, w, i)) { w.gate.cancelAsk() }
                w.noAsk("${label(road, w, i)}: the cancel took the ask away")
                // The road opened no grace: a show is asked.
                val got = w.request(s.loginId)
                assertTrue(got.values.isEmpty(), "${label(road, w, i)}: a grace was opened without a yes")
                w.asking()
                w.gate.cancelAsk()
                assertEquals(listOf<String?>(null), got.values)
            }
        }
    }

    @Test fun i6_aLockEndsAWaitingRoadWithNothing_andTheUnlockDoesNotResumeIt() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            for ((i, road) in roadsOn(p).withIndex()) {
                var locked = false
                assertHandsOutNothing(w, s, road, label(road, w, i)) {
                    w.app.lock()
                    locked = true
                }
                if (locked) {
                    w.gate.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())
                    w.unlock()
                    w.noAsk("${label(road, w, i)}: no ask is resumed after the unlock")
                }
            }
        }
    }

    @Test fun fiveWrongAnswersEndAWaitingRoadWithNothing_andLockTheVault() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            for ((i, road) in roadsOn(p).withIndex()) {
                var locked = false
                assertHandsOutNothing(w, s, road, label(road, w, i)) {
                    repeat(AskWorld.LOCK_AFTER) { w.wrong() }
                    assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "${label(road, w, i)}: the fifth wrong answer locks")
                    assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, w.app.snapshot.askNotice)
                    locked = true
                }
                if (locked) w.unlock()
            }
        }
    }

    @Test fun aGraceThatIsOverIsOutsideAgainForEveryRoad() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            for ((i, road) in roadsOn(p).withIndex()) {
                w.openGrace(s.loginId)
                w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
                assertHandsOutNothing(w, s, road, "${label(road, w, i)} 30 s after the yes") { w.gate.cancelAsk() }
            }
        }
    }

    @Test fun aLockEndsTheGraceForEveryRoad() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            for ((i, road) in roadsOn(p).withIndex()) {
                w.openGrace(s.loginId)
                w.app.lock()
                w.unlock()
                assertHandsOutNothing(w, s, road, "${label(road, w, i)} after a lock inside the grace") { w.gate.cancelAsk() }
            }
        }
    }

    // ---- the one road, field by field ----

    @Test fun theOneRoad_eachFieldAndUseIsAskedAndCarriesItsOwnValueOnlyAfterTheYes() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            val expected = mapOf(
                SecretField.PASSWORD to AskCanary.PASSWORD,
                SecretField.NOTES to AskCanary.NOTES,
                SecretField.TOTP_SECRET to AskCanary.TOTP,
                SecretField.CARD_NUMBER to AskCanary.CARD_NUMBER,
                SecretField.CARD_CODE to AskCanary.CARD_CODE,
            )
            val uses = if (p == AppPlatform.ANDROID) listOf(SecretUse.SHOW, SecretUse.CLIPBOARD_COPY, SecretUse.FILL) else listOf(SecretUse.SHOW, SecretUse.CLIPBOARD_COPY)
            for ((field, value) in expected) for (use in uses) {
                val item = if (field == SecretField.CARD_NUMBER || field == SecretField.CARD_CODE) s.cardId else s.loginId
                val what = "$field for $use on $p"
                w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
                val got = w.request(item, field, use)
                assertTrue(got.values.isEmpty(), "$what: nothing before the yes")
                val ask = w.asking()
                assertEquals(item, ask.itemId, what)
                assertEquals(use, ask.use, what)
                w.yes()
                val v = got.values.singleOrNull()
                assertEquals(1, got.values.size, "$what: the value comes once")
                // The one-time code's secret may be handed as typed (a base32 secret) or inside an otpauth URI.
                if (field == SecretField.TOTP_SECRET) assertTrue(v != null && v.contains(value), what) else assertEquals(value, v, what)
            }
        }
    }

    @Test fun theOneRoad_aRequestThatWaitsIsReplacedByTheNextAndHearsNull() = runBlocking<Unit> {
        val (w, s) = world(AppPlatform.ANDROID)
        val first = w.request(s.loginId)
        val second = w.request(s.cardId, SecretField.CARD_NUMBER, SecretUse.CLIPBOARD_COPY)
        assertEquals(listOf<String?>(null), first.values, "the first request hears null once it is replaced")
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        w.yes()
        assertEquals(listOf<String?>(null), first.values, "and the yes does not reach it")
        assertEquals(listOf<String?>(AskCanary.CARD_NUMBER), second.values)
    }

    // ---- exports: one yes at the opening covers that export only ----

    @Test fun anExportAsksWhenItOpens_evenInsideAnotherAsksGrace_andASecondExportAsksAgain() = runBlocking<Unit> {
        for (p in platforms) for (kind in listOf(ExportKind.CSV, ExportKind.BACKUP)) {
            val (w, s) = world(p)
            val what = "$kind on $p"
            w.openGrace(s.loginId)
            val opening = w.startExport(kind)
            assertIs<AskState.Asking>(w.app.snapshot.ask, "$what: an export opened inside another ask's grace is asked anyway (it is every item at once)")
            if (kind == ExportKind.CSV) assertNull(csv(w.content), "$what: the CSV before the export's yes")
            w.gate.cancelAsk()
            w.letItWork(opening)
            assertTrue(opening.isCompleted, "$what: the export's opening still waits after its ask ended")
            if (kind == ExportKind.CSV) assertNull(csv(w.content), "$what: a CSV after the export's ask was cancelled")
            w.content.closeExport()
            // A yes, then a second export: asked again.
            w.exportWithItsYes(kind, "$what, the first export")
            w.content.closeExport()
            val second = w.startExport(kind)
            assertIs<AskState.Asking>(w.app.snapshot.ask, "$what: a second export asks again")
            w.gate.cancelAsk()
            w.letItWork(second)
            assertTrue(second.isCompleted, "$what: the second export's opening still waits after its ask ended")
            w.content.closeExport()
        }
    }

    @Test fun oneYesAtTheOpeningCoversThatExportUntilItCloses_andOpensNoGrace() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            w.exportWithItsYes(ExportKind.CSV, "on $p")
            assertNotNull(csv(w.content), "on $p: the export's yes covers its file")
            // Past a grace's 30 s the export is still covered: its yes lasts until it is closed (at most 10 minutes).
            w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
            assertNotNull(csv(w.content), "on $p: the export's yes covers its later files, 30.001 s on, with no new ask")
            w.noAsk("on $p: the export's later file asked again")
            w.content.closeExport()
            assertNull(csv(w.content), "on $p: after closeExport an export call answers nothing")
            // The export's yes opened no grace: a show right after it is asked.
            w.exportWithItsYes(ExportKind.CSV, "on $p, again")
            val got = w.request(s.loginId)
            assertTrue(got.values.isEmpty(), "on $p: the export's yes opened a grace for a show")
            w.asking()
            w.gate.cancelAsk()
            assertEquals(listOf<String?>(null), got.values)
            w.content.closeExport()
        }
    }

    @Test fun theExportsYesEndsAtALock_aSignOutAndTenMinutes() = runBlocking<Unit> {
        for (p in platforms) {
            // A lock: the content the export screen held answers nothing after it.
            val (w, _) = world(p)
            w.exportWithItsYes(ExportKind.CSV, "on $p, before a lock")
            val held = w.content
            assertNotNull(csv(held), "on $p: the export's yes covers its file")
            w.app.lock()
            w.unlock()
            assertNull(csv(held), "on $p: after a lock the export's yes is over")
            assertNull(csv(w.content), "on $p: after a lock and an unlock the export's yes is over")
            w.noAsk("on $p: nothing is asked again by itself after the unlock")

            // Ten minutes after the yes (on both clocks): over.
            val (w2, _) = world(p)
            w2.exportWithItsYes(ExportKind.CSV, "on $p, ten minutes")
            assertNotNull(csv(w2.content), "on $p: the export's yes covers its file")
            w2.advance(10 * 60_000L + 1)
            assertNull(csv(w2.content), "on $p: 10 minutes after the yes an export call answers nothing")

            // A sign-out: the content the export screen held answers nothing after it.
            val (w3, _) = world(p)
            w3.exportWithItsYes(ExportKind.CSV, "on $p, before a sign-out")
            val before = w3.content
            assertNotNull(csv(before), "on $p: the export's yes covers its file")
            assertEquals(PlainResult.DONE, w3.app.signOut(), "the rig: the sign-out")
            assertNull(csv(before), "on $p: after a sign-out the export's yes is over")
        }
    }

    // ---- the fill unlock: the yes for the one fill it was started for ----

    @Test fun aFillUnlockIsTheYesForTheOneFillItWasStartedFor_andOpensNoGrace() = runBlocking<Unit> {
        val (w, s) = world(AppPlatform.ANDROID)
        w.app.lock()
        val fill = assertNotNull(w.app as? UnlockForFilling, "the rig: the engine has the fill unlock")
        assertEquals(VaultUnlockResult.DONE, fill.unlockForFilling(assertNotNull(w.app.snapshot.locked), RestoredStopRig.STRONG, null), "the rig: the fill unlock")
        // The fill it was started for: released once, with no second ask.
        val first = ArrayList<FillCredential?>()
        AskTestSeam.pickToFill(w.app, s.loginId) { first += it }
        w.noAsk("the fill unlock is the yes for the fill it was started for: no second ask")
        assertEquals(1, first.size, "the fill the unlock was started for is answered once")
        assertEquals(AskCanary.PASSWORD, first.single()?.password, "the fill the unlock was started for gets the login's own password")
        // No grace opened: a show right after it is asked.
        val got = w.request(s.loginId)
        assertTrue(got.values.isEmpty(), "a fill unlock opened a grace: a show right after it came with no ask")
        w.asking()
        w.gate.cancelAsk()
        // A second fill is asked.
        val second = ArrayList<FillCredential?>()
        AskTestSeam.pickToFill(w.app, s.loginId) { second += it }
        assertTrue(second.none { it != null }, "a second fill after the fill unlock was answered with no ask")
        assertEquals(SecretUse.FILL, w.asking().use, "a second fill after the fill unlock asks (FILL)")
        w.gate.cancelAsk()
        assertTrue(second.none { it != null }, "a second fill was answered after its ask was cancelled")
    }
}
