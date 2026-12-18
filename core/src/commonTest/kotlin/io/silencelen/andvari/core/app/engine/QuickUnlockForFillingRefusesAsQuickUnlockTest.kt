package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.UnlockForFilling
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The quick unlock of the surface that only fills ([UnlockForFilling.quickUnlockForFilling]) refuses what the app's
 * quick unlock refuses: for every answer that is not an opening, the same state on two devices, one asked through each,
 * gives the same answer, opens nothing, prompts as often, sends as much and keeps or wipes the same keys.
 */
class QuickUnlockForFillingRefusesAsQuickUnlockTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class Env(val server: FakeInstance, val transport: BearerTransport, val state: MemoryDeviceState, val wrap: TestKeyWrap, val clocks: TestClocks, val app: EngineAppApi)

    private fun env(withQuickUnlock: Boolean): Env {
        val server = FakeInstance(crypto)
        val transport = BearerTransport(mapOf(server.origin to server))
        val state = MemoryDeviceState()
        val wrap = TestKeyWrap()
        val clocks = TestClocks(wall = server.now)
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", transport, state, MemoryDeviceState(), crypto, { server.now }, baked = null, storeBuild = false,
                stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                keyWrap = if (withQuickUnlock) wrap else null, clocks = if (withQuickUnlock) clocks else null),
        ).also { it.start() }
        return Env(server, transport, state, wrap, clocks, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Sign-up and kit: the vault is open; quick unlock is turned on when [enrol], and the vault locked. */
    private suspend fun lockedDevice(withQuickUnlock: Boolean = true, enrol: Boolean = true): Env {
        val e = env(withQuickUnlock)
        val a = e.app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        if (enrol) assertEquals(QuickEnrolResult.DONE, a.settings.turnOnQuickUnlock(assertNotNull(a.snapshot.account).quickUnlock), "bed: quick unlock on")
        a.lock()
        return e
    }

    /** What a device is left with: everything a refusal could have changed. */
    private data class Left(
        val answers: List<QuickUnlockResult>, val phase: AppPhase, val offered: Boolean?, val prompts: Int, val keys: Int,
        val destroyed: Int, val sent: List<String>, val afterwards: QuickUnlockResult?,
    )

    private val app: suspend (EngineAppApi, LockedScreen) -> QuickUnlockResult = { a, s -> a.quickUnlock(s) }
    private val filling: suspend (EngineAppApi, LockedScreen) -> QuickUnlockResult = { a, s -> (a as UnlockForFilling).quickUnlockForFilling(s, null) }

    /**
     * One device per member, each made by [device] and set by [setUp]; [tries] asks the member that often on the screen
     * [screen] picks. Then the app's own quick unlock is asked once more on each, with the biometric consenting, to show
     * that the refusal left the two devices alike.
     */
    private fun pair(
        device: suspend () -> Env,
        setUp: suspend Env.() -> Unit = {},
        tries: Int = 1,
        screen: Env.() -> LockedScreen = { assertNotNull(app.snapshot.locked) },
        ask: (suspend Env.(suspend (EngineAppApi, LockedScreen) -> QuickUnlockResult) -> QuickUnlockResult)? = null,
    ): Pair<Left, Left> = runBlocking {
        suspend fun through(member: suspend (EngineAppApi, LockedScreen) -> QuickUnlockResult): Left {
            val e = device()
            e.setUp()
            val sentBefore = e.transport.sent.size
            val prompts = e.wrap.prompts
            val answers = (1..tries).map { if (ask != null) e.ask(member) else member(e.app, e.screen()) }
            val left = Left(
                answers, e.app.snapshot.phase, e.app.snapshot.locked?.quickUnlock, e.wrap.prompts - prompts, e.wrap.keys.size,
                e.wrap.destroyed.size, e.transport.sent.drop(sentBefore).map { it.route.name }, null,
            )
            val afterwards = e.app.snapshot.locked?.let { e.app.quickUnlock(it) }
            return left.copy(afterwards = afterwards)
        }
        through(app) to through(filling)
    }

    /** The pair's two sides are alike, the answer is [expected] at every try, and nothing opened. */
    private fun assertRefusedAlike(expected: QuickUnlockResult, sides: Pair<Left, Left>) {
        val (old, new) = sides
        assertEquals(old, new, "the quick unlock for filling refuses as the app's quick unlock does")
        assertEquals(List(old.answers.size) { expected }, old.answers)
        assertEquals(AppPhase.LOCKED, old.phase, "nothing opened")
    }

    /**
     * The engine hands back the same lock screen after an unlock and a lock, so a screen taken before them is still the
     * one on show: both members open the vault with it and leave the two devices alike.
     */
    @Test fun aScreenTakenBeforeAnUnlockAndALockIsStillOnShowThroughBoth() {
        var old: LockedScreen? = null
        val (viaApp, viaFilling) = pair(
            { lockedDevice() },
            setUp = {
                old = app.snapshot.locked
                assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(old), strong))
                app.lock()
            },
            screen = { assertNotNull(old) },
        )
        assertEquals(viaApp, viaFilling, "the quick unlock for filling answers as the app's quick unlock does")
        assertEquals(listOf(QuickUnlockResult.DONE), viaApp.answers)
        assertEquals(AppPhase.UNLOCKED, viaApp.phase, "the old screen opened the vault")
    }

    @Test fun aDeviceWithoutAPlatformKeyAnswersUsePasswordThroughBoth() =
        assertRefusedAlike(QuickUnlockResult.USE_PASSWORD, pair({ lockedDevice(withQuickUnlock = false, enrol = false) }))

    @Test fun noQuickKeyKeptAnswersUsePasswordThroughBoth() =
        assertRefusedAlike(QuickUnlockResult.USE_PASSWORD, pair({ lockedDevice(enrol = false) }))

    @Test fun noStrongBiometricNowAnswersUsePasswordThroughBoth() =
        assertRefusedAlike(QuickUnlockResult.USE_PASSWORD, pair({ lockedDevice() }, setUp = { wrap.biometric = false }))

    @Test fun aKeyThePlatformInvalidatedTurnsItOffThroughBoth() {
        val sides = pair({ lockedDevice() }, setUp = { wrap.next = TestKeyWrap.Next.INVALIDATED })
        assertRefusedAlike(QuickUnlockResult.TURNED_OFF, sides)
        assertEquals(1, sides.first.destroyed, "bed: the key went")
    }

    @Test fun aKeyThatOpensTheWrongAccountKeyIsAnIdentityFaultThroughBoth() {
        val sides = pair({ lockedDevice() }, setUp = { wrap.keys.keys.forEach { slot -> wrap.keys[slot] = ByteArray(32) { 0x5a } } })
        assertRefusedAlike(QuickUnlockResult.IDENTITY_FAULT, sides)
    }

    @Test fun aCancelledPromptIsCancelledThroughBoth() =
        assertRefusedAlike(QuickUnlockResult.CANCELLED, pair({ lockedDevice() }, setUp = { wrap.next = TestKeyWrap.Next.CANCEL }))

    /**
     * The engine keeps no count of failed tries: the platform does, and its lockout is a refusal of the prompt. Three
     * refusals in a row answer "use the password" each time and keep the key; the next prompt that consents opens.
     */
    @Test fun failedTriesAndTheLockoutThatFollowsThemAnswerAlikeThroughBoth() {
        val sides = pair(
            { lockedDevice() },
            tries = 3,
            ask = { member ->
                wrap.next = TestKeyWrap.Next.REFUSE
                member(app, assertNotNull(app.snapshot.locked))
            },
        )
        assertRefusedAlike(QuickUnlockResult.USE_PASSWORD, sides)
        assertEquals(3, sides.first.prompts)
        assertEquals(0, sides.first.destroyed, "the key is kept")
        assertEquals(QuickUnlockResult.DONE, sides.first.afterwards, "the next consenting prompt opens")
    }

    @Test fun thePeriodicMasterPasswordDueAnswersUsePasswordThroughBoth() = assertRefusedAlike(
        QuickUnlockResult.USE_PASSWORD,
        pair({ lockedDevice() }, setUp = { clocks.wall += 31L * 86_400_000L; clocks.mono += 31L * 86_400_000L }),
    )

    @Test fun aRebootWithNoServerTimeSinceThePasswordAnswersUsePasswordThroughBoth() = assertRefusedAlike(
        QuickUnlockResult.USE_PASSWORD,
        pair({ lockedDevice() }, setUp = { clocks.boot = "boot-2"; clocks.mono = 1_000L; clocks.wall += 86_400_000L }),
    )

    @Test fun aPolicyNotReadForAWeekAnswersUsePasswordThroughBoth() = assertRefusedAlike(
        QuickUnlockResult.USE_PASSWORD,
        pair({ lockedDevice() }, setUp = { clocks.wall += 8L * 86_400_000L; clocks.mono += 8L * 86_400_000L }),
    )

    @Test fun aDamagedPinIsRefusedBeforeAnyPromptThroughBoth() {
        val sides = pair({ lockedDevice() }, setUp = { state.set(PinStore.KEY_PREFIX + server.origin, "not a pin record") })
        assertRefusedAlike(QuickUnlockResult.SERVER_BLOCKED, sides)
        assertEquals(0, sides.first.prompts, "no prompt")
    }

    /** A sign-out while the prompt is up: the key opened is for a session that is gone, and nothing opens. */
    @Test fun aSignOutWhileThePromptIsUpOpensNothingThroughBoth() {
        val sides = pair(
            { lockedDevice() },
            ask = { member ->
                val up = CompletableDeferred<Unit>()
                wrap.openUp = up
                val asked = kotlinx.coroutines.coroutineScope {
                    val r = async(start = CoroutineStart.UNDISPATCHED) { member(app, assertNotNull(app.snapshot.locked)) }
                    app.signOutCheck()?.let { app.signOutConfirmed(it) } ?: app.signOut()
                    up.complete(Unit)
                    r.await()
                }
                asked
            },
        )
        val (old, new) = sides
        assertEquals(old, new, "the quick unlock for filling refuses as the app's quick unlock does")
        assertEquals(QuickUnlockResult.STALE, old.answers.single())
    }
}
