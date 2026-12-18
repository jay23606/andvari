package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.os.PowerManager
import io.silencelen.andvari.app.InProcessOverlays
import io.silencelen.andvari.app.MainActivity
import io.silencelen.andvari.app.passkey.PasskeyCreateActivity
import io.silencelen.andvari.app.passkey.PasskeyGetActivity
import io.silencelen.andvari.app.passkey.PasskeyUnlockActivity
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
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The screen-off lock of a vault a fill window opened also holds when a passkey window comes into it: a passkey window
 * is never andvari's own window, so its start leaves the vault the fill's (or the passkey unlock's) and the watch for
 * the screen going off stays. A screen that is already off when the watch would begin locks the vault at once, and so
 * does a screen going off just as the watch registers its receiver, and the vault is locked once. One list
 * names every window that is not andvari's own, and it matches what the manifest declares.
 *
 * Each window's start and stop is noted as the activity callbacks note it ([InProcessOverlays.install]: the real window
 * class through [InProcessOverlays.isOverlay]); the arms are the ones each window makes when it answers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class ScreenOffPasskeyWindowsTest {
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

    /** Also runs what the case left on the main thread, inside the case, as [ScreenOffLockTest.clear] does and for its reason. */
    @After
    fun clear() {
        ScreenOffLockSeam.processModel(null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The unlock a fill or passkey window makes with the password: the vault is open, nothing noted yet. */
    private fun unlockedInAWindow() {
        assertEquals(VaultUnlockResult.DONE, runBlocking { overlayUnlock(fake, assertNotNull(fake.snapshot.locked), FakeScenes.PASSWORD, null) })
        m.touched()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the rig: open")
    }

    private fun starts(window: Activity) = InProcessOverlays.noteStarted(InProcessOverlays.isOverlay(window))

    private fun stops(window: Activity) = InProcessOverlays.noteStopped(InProcessOverlays.isOverlay(window))

    /** A passkey window that signs in or creates on the open vault: it starts, answers (and arms), and closes. */
    private fun passkeyWindowAnswers(window: Activity) {
        starts(window)
        ContentFillSession.HardLock.arm(app)
        stops(window)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the rig: the vault still open after the passkey window")
    }

    private fun hooks(): Int = ScreenOffLockSeam.screenOffHooksRegistered(app)

    private fun assertLocked(at: String) {
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "$at: locked")
        assertNotNull(api.snapshot.locked, "$at: the unlock screen")
        assertNull(api.snapshot.account, "$at: nothing of the vault")
        assertNull(m.contentNow(), "$at: no content open")
    }

    @Test
    fun unlockedFromThePasskeySheetThenSignedInTheScreenOffLocks() {
        at(FakeScene.LOCKED)
        val unlock = PasskeyUnlockActivity()
        // The sheet's unlock row: the passkey unlock window opens the vault, notes it and arms.
        starts(unlock)
        unlockedInAWindow()
        InProcessOverlays.noteVaultOpenedByFillWindow()
        ContentFillSession.HardLock.arm(app)
        stops(unlock)
        // The sheet then shows the passkeys and the person picks one.
        passkeyWindowAnswers(PasskeyGetActivity())
        ScreenOffLockSeam.screenGoesOff(app)
        assertLocked("as the screen went off")
        assertEquals(1, api.locks, "through the model's own lock, once")
        assertEquals(0, hooks(), "nothing left registered")
    }

    @Test
    fun openedByTheAutofillWindowThenAPasskeySignInTheScreenOffLocks() {
        at(FakeScene.LOCKED)
        unlockedInAWindow()
        ScreenOffLockSeam.fillWindowOpenedTheVault(app)
        passkeyWindowAnswers(PasskeyGetActivity())
        ScreenOffLockSeam.screenGoesOff(app)
        assertLocked("as the screen went off")
        assertEquals(1, api.locks)
        assertEquals(0, hooks())
    }

    @Test
    fun aPasskeyCreatedOnAVaultTheAutofillWindowOpenedTheScreenOffLocks() {
        at(FakeScene.LOCKED)
        unlockedInAWindow()
        ScreenOffLockSeam.fillWindowOpenedTheVault(app)
        passkeyWindowAnswers(PasskeyCreateActivity())
        ScreenOffLockSeam.screenGoesOff(app)
        assertLocked("as the screen went off")
        assertEquals(1, api.locks)
        assertEquals(0, hooks())
    }

    @Test
    fun andvarisOwnWindowStillTakesTheVaultOverAndTheWatchEndsAtTheNextArm() {
        at(FakeScene.LOCKED)
        unlockedInAWindow()
        ScreenOffLockSeam.fillWindowOpenedTheVault(app)
        assertTrue(InProcessOverlays.vaultOpenedByFillWindow())
        assertEquals(1, hooks())
        starts(MainActivity())
        assertFalse(InProcessOverlays.vaultOpenedByFillWindow(), "the open vault is the person's now")
        ContentFillSession.HardLock.arm(app)
        assertEquals(0, hooks(), "no watch on a vault that is the person's")
        ScreenOffLockSeam.screenGoesOff(app)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the main app's own lock on leaving decides, not the watch")
        assertEquals(0, api.locks)
    }

    @Test
    fun leavingAVaultOpenedInAndvarisOwnWindowStillLocksWhenAPasskeyWindowCloses() {
        at(FakeScene.LOCKED)
        val main = MainActivity()
        starts(main)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        stops(main)
        passkeyWindowAnswers(PasskeyGetActivity())
        assertFalse(InProcessOverlays.lastStopWasOverlay(), "the passkey window opened nothing")
        assertEquals(ProcessStop.LOCK, processStop(excursionConsumed = false, lastStopWasFillWindow = InProcessOverlays.lastStopWasOverlay()))
        assertEquals(0, hooks(), "no watch on a vault opened in andvari's own window")
    }

    @Test
    fun aScreenAlreadyOffWhenTheWatchWouldBeginLocksAtOnce() {
        at(FakeScene.LOCKED)
        unlockedInAWindow()
        // Power pressed while the unlock was still working: the screen is off before anything listens for it.
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        ScreenOffLockSeam.fillWindowOpenedTheVault(app)
        assertLocked("the screen was off when the watch would begin")
        assertEquals(1, api.locks, "through the model's own lock, once")
        assertEquals(0, hooks(), "nothing left registered")
    }

    /**
     * The application as the screen-off watch sees it, with the screen going off at the very moment the watch registers
     * its receiver: just before the system holds the receiver ([offBeforeHeld], so that broadcast never reaches it), or
     * just after (the broadcast reaches it, and the screen reads off too).
     */
    private class ScreenGoesOffAsTheWatchRegisters(private val base: Application, private val offBeforeHeld: Boolean) : ContextWrapper(base) {
        var registrations = 0

        override fun getApplicationContext(): Context = this

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent? =
            around { super.registerReceiver(receiver, filter) }

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter, flags: Int): Intent? =
            around { super.registerReceiver(receiver, filter, flags) }

        private fun around(register: () -> Intent?): Intent? {
            registrations++
            if (offBeforeHeld) screenGoesOff()
            val sticky = register()
            if (!offBeforeHeld) screenGoesOff()
            return sticky
        }

        private fun screenGoesOff() {
            shadowOf(base.getSystemService(PowerManager::class.java)).setIsInteractive(false)
            base.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        }
    }

    /** The unlock window's own steps once it opened the vault: its start, the note that it opened the vault, the arm. */
    private fun aFillWindowOpenedTheVaultAndArms(on: Context) {
        InProcessOverlays.noteStarted(isOverlay = true)
        InProcessOverlays.noteVaultOpenedByFillWindow()
        ContentFillSession.HardLock.arm(on)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aScreenGoingOffJustBeforeTheReceiverIsHeldStillLocks() {
        at(FakeScene.LOCKED)
        unlockedInAWindow()
        val system = ScreenGoesOffAsTheWatchRegisters(app, offBeforeHeld = true)
        aFillWindowOpenedTheVaultAndArms(system)
        assertEquals(1, system.registrations, "the rig: the watch registered its receiver")
        assertLocked("the screen went off as the receiver was registered")
        assertEquals(1, api.locks, "through the model's own lock, once")
        assertEquals(0, hooks(), "nothing left registered")
    }

    @Test
    fun aScreenGoingOffJustAfterTheReceiverIsHeldLocksOnceAndNothingFails() {
        at(FakeScene.LOCKED)
        unlockedInAWindow()
        val system = ScreenGoesOffAsTheWatchRegisters(app, offBeforeHeld = false)
        aFillWindowOpenedTheVaultAndArms(system)
        assertEquals(1, system.registrations, "the rig: the watch registered its receiver")
        assertLocked("the screen went off once the receiver was registered")
        assertEquals(1, api.locks, "the broadcast and the read of the screen together lock once")
        assertEquals(0, hooks(), "nothing left registered")
    }

    @Test
    fun everyFillAndPasskeyWindowTheManifestDeclaresIsInTheOneList() {
        val manifest = sourceFile("src/main/AndroidManifest.xml").readText()
        val declared = Regex("""<activity\b[^>]*?android:name="([\w.]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        val own = "io.silencelen.andvari.app.MainActivity"
        assertTrue(own in declared, "the rig: andvari's own window is declared")
        val windows = declared.filter { it.startsWith("io.silencelen.andvari.app.autofill.") || it.startsWith("io.silencelen.andvari.app.passkey.") }.toSet()
        assertTrue(windows.any { ".autofill." in it } && windows.any { ".passkey." in it }, "the rig: fill and passkey windows found")
        val list = InProcessOverlays.OVERLAY_ACTIVITIES
        assertEquals(emptySet(), windows - list, "fill or passkey windows the list misses")
        assertEquals(emptySet(), list - declared, "names in the list the manifest does not declare")
        assertEquals(setOf(own), declared - list, "every window but andvari's own is in the list")
    }

    private fun sourceFile(relative: String): File =
        listOf(File(relative), File("app-android/$relative")).firstOrNull { it.isFile }
            ?: error("could not locate $relative from ${File(".").absolutePath}")
}
