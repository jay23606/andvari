package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What Swift reads of the iPhone's model ([IphoneScreens]): one call for each change of anything a screen draws and none
 * without one, nothing after the end, a callback's throw said as the model's fault, and a snapshot handed only once the
 * model's own subscription has followed it. Over the engine's fake as the iPhone runs it.
 */
class IphoneScreensTest {
    /** The parts that name a flow of the model's: every part but the form's. */
    private val modelParts = IphoneScreenPart.entries.filter { it != IphoneScreenPart.FORM }

    /** Delivers what is launched only when the case says so, as the iPhone's main queue does, later. */
    private class Queue : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun drain() {
            var n = 0
            while (true) {
                val t = tasks.removeFirstOrNull() ?: return
                t.run()
                check(++n < 10_000)
            }
        }
    }

    /** Attack: a flow a screen draws is not watched, or is watched as another part. */
    @Test
    fun everyFlowAScreenDrawsIsWatchedAsItsOwnPart() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val screens = IphoneScreens(b.m, b.crashes.scope, {})
        val m = b.m
        val expected = listOf(
            IphoneScreenPart.SNAPSHOT to m.snapshots, IphoneScreenPart.SAID to m.said, IphoneScreenPart.WENT_WRONG to m.wentWrong,
            IphoneScreenPart.CONTENT to m.content, IphoneScreenPart.CONTENT_STATE to m.contentState, IphoneScreenPart.ITEM to m.itemOnShow,
            IphoneScreenPart.CODE_BEAT to m.codeBeat, IphoneScreenPart.SAVED_SIGN_IN_UNREADABLE to m.savedSignInUnreadable,
            IphoneScreenPart.KIT_COVERED to m.kitCovered, IphoneScreenPart.KIT_COVERED_BY_FAULT to m.kitCoveredByFault,
            IphoneScreenPart.KIT_IDLE_WARNING to m.kitIdleWarning, IphoneScreenPart.KEEP_SCREEN_ON to m.keepScreenOn,
            IphoneScreenPart.KIT_REFUSAL to m.kitRefusal, IphoneScreenPart.SIGN_IN_CODE_SPENT to m.signInCodeSpent,
            IphoneScreenPart.REMOVE_HELD_ASKED to m.removeHeldAsked, IphoneScreenPart.SIGN_OUT_ASK to m.signOutAskShown,
            IphoneScreenPart.FORGET_UNKNOWN_ASKED to m.forgetUnknownAsked,
            IphoneScreenPart.NAME_ASK to m.nameAsk,
            IphoneScreenPart.DEVICE_LINK_BEAT to m.deviceLinkBeat,
            IphoneScreenPart.MOVE_RUN to m.moveRunOut,
            IphoneScreenPart.AUTOFILL_PROVIDER to m.autofillProviderAndRound,
            IphoneScreenPart.AUTOFILL_SETTINGS_ASK to m.autofillSettingsAsked,
            IphoneScreenPart.FORGET_SERVER_ASK to m.forgetServerAsked,
            IphoneScreenPart.FORGET_OTHER_SERVER_ASK to m.forgetOtherServerAsked,
            IphoneScreenPart.LINKS_BEAT to m.linksBeat,
            IphoneScreenPart.LOCK_QUICK to m.lockQuickRunning,
            IphoneScreenPart.SETTINGS_COPIED to m.settingsCopied,
            IphoneScreenPart.HEALTH_COPIED to m.healthCopiedSign,
            IphoneScreenPart.HEALTH_TAB to m.healthTab,
        )
        assertEquals(modelParts, screens.watched.map { it.first }, "every part, once, in order")
        expected.forEachIndexed { i, (part, flow) -> assertSame(flow, screens.watched[i].second, "$part is its own flow") }
    }

    /** Attack: a change is handed twice, or not at all, or a call comes with no change. */
    @Test
    fun oneCallForEachChangeOfEachPartAndNoneWithoutOne() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val flows = modelParts.map { it to MutableStateFlow<Any?>(0) }
        val calls = ArrayList<IphoneScreenPart>()
        IphoneScreens(b.m, b.crashes.scope, { calls += it }, flows)
        assertEquals(emptyList(), calls, "nothing without a change")
        for ((part, flow) in flows) {
            flow.value = 1
            flow.value = 1
            assertEquals(listOf(part), calls, "$part: one call for one change, none for the same value again")
            calls.clear()
        }
        flows.forEach { it.second.value = 0 }
        assertEquals(modelParts, calls, "each change back, once")
        b.crashes.none()
    }

    /** Attack: the model's own changes reach Swift twice, or not at all (the flows as the model hands them). */
    @Test
    fun theModelsOwnChangesAreEachHandedOnce() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val calls = ArrayList<IphoneScreenPart>()
        IphoneScreens(b.m, b.crashes.scope, { calls += it })
        assertEquals(emptyList(), calls, "nothing without a change")
        b.m.say(ModelLine.LOCK_OVERTOOK)
        assertEquals(listOf(IphoneScreenPart.SAID), calls)
        calls.clear()
        assertTrue(b.m.keepScreenOn.value, "the bed: the kit keeps the screen on")
        b.api.snapshotFails = true
        b.m.tick()
        b.api.snapshotFails = false
        assertEquals(
            setOf(IphoneScreenPart.WENT_WRONG, IphoneScreenPart.KIT_COVERED, IphoneScreenPart.KIT_COVERED_BY_FAULT, IphoneScreenPart.KEEP_SCREEN_ON),
            calls.toSet(),
            "a fault in the kit's work: $calls",
        )
        assertEquals(calls.toSet().size, calls.size, "each once: $calls")
        calls.clear()
        b.m.dismissWentWrong()
        assertEquals(listOf(IphoneScreenPart.WENT_WRONG), calls)
        b.crashes.none()
    }

    /** Attack: a change after the end reaches Swift, which draws a model that is gone. */
    @Test
    fun nothingIsCalledAfterTheEnd() {
        val (api, m) = openVault()
        val calls = ArrayList<IphoneScreenPart>()
        val crashes = Crashes()
        val screens = IphoneScreens(m, crashes.scope, { calls += it })
        m.say(ModelLine.LOCK_OVERTOOK)
        assertEquals(listOf(IphoneScreenPart.SAID), calls, "the bed: a change is handed")
        calls.clear()
        screens.close()
        m.fault(null)
        m.clearSaid()
        api.lock()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: the engine changed")
        assertEquals(emptyList(), calls, "nothing after the end")
        assertEquals(null, m.content.value, "the end is the model's end too")
        crashes.none()
    }

    /** The engine's snapshots, counting every call that reaches them: a read of the value, a listener, and each snapshot handed. */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private class CountedSnapshots(private val engine: StateFlow<AppSnapshot>) : StateFlow<AppSnapshot> {
        var calls = 0

        override val value: AppSnapshot
            get() {
                calls++
                return engine.value
            }

        override val replayCache: List<AppSnapshot> get() = engine.replayCache

        override suspend fun collect(collector: FlowCollector<AppSnapshot>): Nothing {
            calls++
            engine.collect { s ->
                calls++
                collector.emit(s)
            }
        }
    }

    /** The engine's fake, whose snapshots are counted ([CountedSnapshots]). */
    private class CountingSnapshots(val fake: FakeAppApi) : AppApi by fake {
        override val snapshots = CountedSnapshots(fake.snapshots)
    }

    /**
     * Attack: the model is ended by its own close, not through the watcher, and the watcher goes on listening to the
     * engine's snapshots and calling Swift, which draws a model that is gone. The bed: before the end, the watcher hands
     * the engine's snapshots.
     */
    @Test
    fun afterTheModelsOwnCloseTheWatcherListensToNothingAndCallsNothing() {
        val q = Queue()
        val crashes = ArrayList<Throwable>()
        val scope = CoroutineScope(q + SupervisorJob() + CoroutineExceptionHandler { _, t -> crashes += t })
        val api = CountingSnapshots(fake(FakeScene.LOCKED))
        val m = IphoneTrustModel(api, scope, JOIN_BASE, { 0L })
        // The vault is opened by the master password here, not by a quick unlock the model asks for by itself.
        m.asksQuickByItself = false
        val calls = ArrayList<IphoneScreenPart>()
        IphoneScreens(m, scope, { calls += it })
        q.drain()
        m.onSnapshot(api.snapshot)
        scope.launch { api.unlock(assertNotNull(api.snapshot.locked), FakeScenes.PASSWORD) }
        q.drain()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
        assertNotNull(m.content.value, "the bed: the model hands the content")
        assertTrue(IphoneScreenPart.SNAPSHOT in calls, "the bed: the watcher hands the engine's snapshots: $calls")
        calls.clear()
        val reached = api.snapshots.calls
        m.close()
        q.drain()
        api.lock()
        q.drain()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: the engine changed")
        assertEquals(reached, api.snapshots.calls, "nothing reaches the engine's snapshots after the model's end")
        assertEquals(emptyList(), calls, "nothing is called after the model's end")
        assertEquals(emptyList(), crashes)
    }

    /** Attack: a throw in Swift's callback crosses into the scope (on the phone, the end of the process), or stops the calls. */
    @Test
    fun aCallbackThatThrowsIsSaidAsTheModelsFaultAndTheNextChangeStillCallsIt() {
        val b = KitBed(FakeScene.VAULTS)
        val calls = ArrayList<IphoneScreenPart>()
        // Counted, and from the fiftieth call on it no longer throws: a fault said again for each throw ends there.
        var count = 0
        IphoneScreens(b.m, b.crashes.scope, { part ->
            calls += part
            if (++count < 50) throw IllegalStateException("the screen failed")
        })
        b.m.say(ModelLine.LOCK_OVERTOOK)
        assertTrue(count < 50, "the fault is said once, not again for each throw it causes: $count calls")
        val said = assertNotNull(b.m.wentWrong.value, "said above the screen")
        assertEquals(ModelLine.WENT_WRONG, said.line)
        assertEquals(null, said.vaultId)
        b.m.clearSaid()
        assertTrue(calls.count { it == IphoneScreenPart.SAID } == 2, "the next change still calls it: $calls")
        assertSame(said, b.m.wentWrong.value, "said once while it is on show")
        assertTrue(count < 50, "the calls stayed under fifty: $count")
        b.crashes.none()
    }

    /**
     * A cancellation thrown into Swift's callback is passed on: it ends the watch of the part it was thrown in, as a
     * cancellation ends the work it is thrown in, and it is not said as the model's fault. The other parts are still handed.
     */
    @Test
    fun aCancellationThrownIntoTheCallbackIsPassedOnAndNotSaidAsAFault() {
        val b = KitBed(FakeScene.VAULTS)
        val calls = ArrayList<IphoneScreenPart>()
        var count = 0
        IphoneScreens(b.m, b.crashes.scope, { part ->
            calls += part
            if (++count < 50 && part == IphoneScreenPart.SAID) throw CancellationException("the screen's work was cancelled")
        })
        b.m.say(ModelLine.LOCK_OVERTOOK)
        assertNull(b.m.wentWrong.value, "a cancellation is not said as the model's fault")
        b.m.clearSaid()
        assertEquals(listOf(IphoneScreenPart.SAID), calls, "passed on: the watch of the part it was thrown in ended, so its next change is not handed")
        b.m.fault(null)
        assertEquals(listOf(IphoneScreenPart.SAID, IphoneScreenPart.WENT_WRONG), calls, "the other parts are still handed")
        assertTrue(count < 50, "the calls stayed under fifty: $count")
        b.crashes.none()
    }

    /**
     * A lock thrown into Swift's callback (the keys gone: no fault, the model says the lock as the lock) is not said as
     * the model's fault, and the next change still calls the callback.
     */
    @Test
    fun aLockThrownIntoTheCallbackIsNotSaidAsTheModelsFault() {
        val b = KitBed(FakeScene.VAULTS)
        val calls = ArrayList<IphoneScreenPart>()
        var count = 0
        IphoneScreens(b.m, b.crashes.scope, { part ->
            calls += part
            if (++count < 50) throw KeysGoneException()
        })
        b.m.say(ModelLine.LOCK_OVERTOOK)
        assertNull(b.m.wentWrong.value, "a lock is not said as the model's fault")
        b.m.clearSaid()
        assertEquals(listOf(IphoneScreenPart.SAID, IphoneScreenPart.SAID), calls, "the next change still calls it")
        assertTrue(count < 50, "the calls stayed under fifty: $count")
        b.crashes.none()
    }

    /** Attack: under the main queue, Swift draws a snapshot before the model's own subscription has followed it. */
    @Test
    fun underTheQueueACallComesOnceTheQueueRunsAfterTheModelFollowedTheSnapshot() {
        val q = Queue()
        val crashes = ArrayList<Throwable>()
        val scope = CoroutineScope(q + SupervisorJob() + CoroutineExceptionHandler { _, t -> crashes += t })
        val api = fake(FakeScene.LOCKED)
        val m = IphoneTrustModel(api, scope, JOIN_BASE, { 0L })
        // The vault is opened by the master password here, not by a quick unlock the model asks for by itself.
        m.asksQuickByItself = false
        val seen = ArrayList<Pair<AppPhase, Boolean>>()
        IphoneScreens(m, scope, { part -> if (part == IphoneScreenPart.SNAPSHOT) seen += m.snapshots.value.phase to (m.content.value != null) })
        q.drain()
        m.onSnapshot(api.snapshot)
        assertEquals(emptyList(), seen, "nothing without a change")
        // The engine opens the vault by itself: only the model's subscription hands its content.
        scope.launch { api.unlock(assertNotNull(api.snapshot.locked), FakeScenes.PASSWORD) }
        assertEquals(emptyList(), seen, "nothing before the queue runs")
        q.drain()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
        assertTrue(seen.isNotEmpty(), "the call comes once the queue runs")
        assertTrue(seen.filter { it.first == AppPhase.UNLOCKED }.all { it.second } && seen.any { it.first == AppPhase.UNLOCKED }, "the model had followed it: $seen")
        assertEquals(emptyList(), crashes)
    }
}
