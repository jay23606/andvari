package io.silencelen.andvari.app.autofill

import android.app.Application
import android.os.Looper
import io.silencelen.andvari.app.InProcessOverlays
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.EngineLike
import io.silencelen.andvari.app.trust.ProcessStop
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.processStop
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A vault the autofill window opened is locked the moment the phone's screen goes off (or its keyguard locks), through
 * the model's own lock as at the idle window, so that andvari's own window opened after the phone is unlocked again
 * shows the unlock. Without a screen-off the idle window holds as before; with no open vault a screen-off does nothing;
 * the hook is registered only while such a vault is open; the main app's lock on leaving is as it was.
 *
 * The model runs over the shared code's fake, its lock calls counted ([EngineLike.locks]); it is the process's one
 * model for the run ([ScreenOffLockSeam.processModel]), so the product's own hard lock and hook reach it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class ScreenOffLockTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private var now = 0L
    private lateinit var fake: FakeAppApi
    private lateinit var api: EngineLike
    private lateinit var m: TrustModel

    private fun at(scene: FakeScene) {
        fake = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        api = EngineLike(fake)
        m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { now })
        m.onSnapshot(api.snapshot)
        ScreenOffLockSeam.processModel(m)
    }

    /**
     * Also runs what the case left on the main thread, inside the case. A lock writes the kit screen's Compose state,
     * and Compose's one main-thread dispatcher posts its work for that. Robolectric empties the main queue as the next
     * case starts, and a post dropped there leaves that dispatcher waiting for good: a drawn test later in the same
     * process then never scrolls (SearchFieldGoesToTheTopTest, "offset 0").
     */
    @After
    fun clear() {
        ScreenOffLockSeam.processModel(null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The person fills a login: the autofill window's unlock opens the vault, and the window closes. */
    private fun openedFromTheFillWindow() {
        assertEquals(VaultUnlockResult.DONE, runBlocking { overlayUnlock(fake, assertNotNull(fake.snapshot.locked), FakeScenes.PASSWORD, null) })
        m.touched()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the rig: open for filling")
        ScreenOffLockSeam.fillWindowOpenedTheVault(app)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the rig: the window's close holds the vault for the idle window")
        assertEquals(0, api.locks)
    }

    private fun assertLocked(at: String) {
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "$at: locked")
        assertNotNull(api.snapshot.locked, "$at: the unlock screen")
        assertNull(api.snapshot.account, "$at: nothing of the vault")
        assertNull(m.contentNow(), "$at: no content open")
    }

    @Test
    fun aScreenOffLocksTheVaultTheAutofillWindowOpenedAtOnce() {
        at(FakeScene.LOCKED)
        openedFromTheFillWindow()
        ScreenOffLockSeam.screenGoesOff(app)
        assertLocked("as the screen went off")
        assertEquals(1, api.locks, "through the model's own lock, once, as the idle lock does")
    }

    @Test
    fun afterTheScreenOffAndvarisOwnWindowOpensOnTheUnlock() {
        at(FakeScene.LOCKED)
        openedFromTheFillWindow()
        ScreenOffLockSeam.screenGoesOff(app)
        // A minute later someone unlocks the phone and opens andvari: its window starts, the process comes back.
        now += 60_000
        InProcessOverlays.noteStarted(isOverlay = false)
        m.openedAsTheApp()
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        assertLocked("andvari's own window after the screen-off")
        assertEquals(1, api.locks)
    }

    @Test
    fun withoutAScreenOffTheIdleWindowStillHolds() {
        at(FakeScene.LOCKED)
        openedFromTheFillWindow()
        val window = assertNotNull(m.idleLockDueInMs(), "under the idle clock")
        assertTrue(window > 0)
        now += window - 1
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ContentFillSession.HARD_LOCK_MAX_WAIT_MS))
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "a fill on the same unlocked screen keeps the vault until the window ends")
        assertEquals(0, api.locks)
        now += 1
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ContentFillSession.HARD_LOCK_MAX_WAIT_MS))
        assertLocked("at the end of the idle window")
        assertEquals(1, api.locks)
    }

    @Test
    fun aScreenOffWithNoOpenVaultDoesNothing() {
        // Signed out.
        at(FakeScene.FIRST_RUN)
        val first = api.snapshot.phase
        ScreenOffLockSeam.screenGoesOff(app)
        assertEquals(first, api.snapshot.phase)
        assertEquals(0, api.locks, "signed out: nothing locked")

        // Locked, never opened.
        at(FakeScene.LOCKED)
        ScreenOffLockSeam.screenGoesOff(app)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertEquals(0, api.locks, "locked already: nothing more")

        // Opened from autofill, then locked by hand before the screen went off.
        at(FakeScene.LOCKED)
        openedFromTheFillWindow()
        api.lock()
        assertEquals(1, api.locks)
        ScreenOffLockSeam.screenGoesOff(app)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertEquals(1, api.locks, "a vault already locked is not locked again")
    }

    @Test
    fun theHookIsRegisteredWhileTheFillSessionIsOpenOnceAndGoneAfterTheScreenOffLock() {
        at(FakeScene.LOCKED)
        assertEquals(0, ScreenOffLockSeam.screenOffHooksRegistered(app), "nothing registered before a vault is open")
        openedFromTheFillWindow()
        assertEquals(1, ScreenOffLockSeam.screenOffHooksRegistered(app), "registered while the vault the fill opened is open")
        // A second fill on the same unlocked screen: the same one hook, never a second.
        ScreenOffLockSeam.fillWindowOpenedTheVault(app)
        assertEquals(1, ScreenOffLockSeam.screenOffHooksRegistered(app), "one hook, however many fills")
        ScreenOffLockSeam.screenGoesOff(app)
        assertLocked("as the screen went off")
        assertEquals(0, ScreenOffLockSeam.screenOffHooksRegistered(app), "unregistered once the vault is locked")
    }

    @Test
    fun theHookIsGoneAfterTheIdleLockToo() {
        at(FakeScene.LOCKED)
        openedFromTheFillWindow()
        assertEquals(1, ScreenOffLockSeam.screenOffHooksRegistered(app), "registered while the vault the fill opened is open")
        now += assertNotNull(m.idleLockDueInMs())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ContentFillSession.HARD_LOCK_MAX_WAIT_MS))
        assertLocked("at the end of the idle window")
        assertEquals(0, ScreenOffLockSeam.screenOffHooksRegistered(app), "unregistered once the vault is locked")
    }

    @Test
    fun theMainAppsLockOnLeavingIsUnchanged() {
        at(FakeScene.LOCKED)
        // The person opens the vault in andvari's own window, then leaves the app.
        InProcessOverlays.noteStarted(isOverlay = false)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        InProcessOverlays.noteStopped(isOverlay = false)
        assertEquals(ProcessStop.LOCK, processStop(excursionConsumed = false, lastStopWasFillWindow = InProcessOverlays.lastStopWasOverlay()))
        m.backgrounded()
        assertLocked("on leaving the app")
        assertEquals(1, api.locks)
    }
}
