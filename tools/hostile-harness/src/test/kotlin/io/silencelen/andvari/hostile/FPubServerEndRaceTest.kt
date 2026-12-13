package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Gate
import io.silencelen.andvari.hostile.proxy.hold
import io.silencelen.andvari.hostile.proxy.refuse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The server's end of a session reaching the lock screen, cases 1 and 2 (written before the fix; red first). The server ends the
 * session while the engine's work thread waits for an answer: a request on that thread meets a 401, the inline refresh
 * is refused (the device was revoked), and the keeper ends the session on that same thread. Its onEnded runs
 * sessionEnded there today (EngineAppApi `keeper.onEnded = { reason -> sessionEnded(reason) }`): the phase turns LOCKED
 * and a snapshot is set off the main thread, racing the main thread's own publish, which can set an older snapshot
 * after it.
 *
 * Every case runs in a desk-main world: every step and the engine's main on one thread, as the shipped apps run it.
 * The race is not left to the machine's load: [raceTheServersEnd] holds desk-main inside a publish's build until the
 * end has come back to the keeper, every time.
 *
 * Fix parts: (a) one bridge, keeper.onEnded posts sessionEnded to the engine's main scope; (b) a main
 * check on AppEngine and a lock-generation stamp. These cases need no new API and compile on today's code.
 */
class FPubServerEndRaceTest {
    private val email = "alice@example.org"

    /**
     * The refresh the 401 asks waits at [gate]; then the server refuses it as a revoked device's (any 401 to a refresh
     * ends the session; SessionEndTest holds that rule).
     */
    private fun World.refreshRefusedAfter(gate: Gate, tag: String) {
        onClose { gate.release() }
        proxy.on(WireRoute.REFRESH, tag, name = "refresh held, then refused@$tag", times = 1, handler = hold(gate, then = refuse(401, "session_revoked")))
    }

    /**
     * CASE 1, ROAD B: the quiet re-key after an unlock (EngineAppApi.unlockWith, `withContext(engine.work) {
     * keeper.reKeyAfterOpening(...) }`). The vault is open, the policy asks a higher KDF cost, so the re-key sends its
     * password change on the work thread; the server answers it 401, and refuses the refresh.
     *
     * PROVES: after the server ended the session, the lock screen that says so is on show and stays: phase LOCKED, no
     * account, `locked.signedOutByServer`, no vault or content, the keeper holds nothing open; after a later publish on
     * desk-main too. From the first snapshot that showed the end, no snapshot handed out shows the open vault again. Every
     * listener call and every new snapshot ran on desk-main.
     *
     * RED TODAY: the end runs sessionEnded on the work thread, which sets LOCKED there (a listener call off desk-main);
     * desk-main's snapshot, built with the vault open, is set after it (the open vault after the end, and the account
     * on show). Deterministic: desk-main is held in its build until the keeper's end has come back.
     *
     * GREEN WITH: (a), the bridge: the end only queues sessionEnded on desk-main, desk-main's snapshot is still true when
     * it is set, and the queued end then shows the lock screen on desk-main. (b)'s stamp alone would mend the screen but
     * not the threads.
     */
    @Test fun roadBTheServersEndDuringTheQuietReKeyAfterAnUnlockLeavesTheLockScreen() = deskMainWorld { desk ->
        operator()
        member("alice")
        val stall = StallingState()
        val app = signedInDesk(desk, "desk", email, stall)
        val flight = countAll("desk")
        // The sign-in's own opening reads are answered before the policy changes (a record during the later unlock answers STALE).
        withContext(Dispatchers.IO) { flight.awaitNone() }
        desk.settle()
        fpubPolicyAsks(flight, "desk", 4, 64 * MIB)
        val gate = Gate()
        onClose { stall.releaseAll() }
        proxy.on(WireRoute.PASSWORD_CHANGE, "desk", name = "re-key answered 401@desk", times = 1, handler = flight.counted(refuse(401, "invalid_credentials")))
        refreshRefusedAfter(gate, "desk")
        app.lock()
        val faults = Faults("server's end, case 1, road B (quiet re-key after an unlock)")
        raceTheServersEnd(desk, app, stall, gate, flight, "desk", "road B", heldBuildIsOfTheOpenVault = true, faults) {
            app.unlock(assertNotNull(app.snapshot.locked, "the lock screen"), Steps.PASSWORD)
        }
        assertEquals(1, proxy.requests(WireRoute.PASSWORD_CHANGE, "desk").size, "the bed: the quiet re-key sent its password change")
        faults.assertNone()
    }

    /**
     * CASE 1, ROAD C: the quiet re-key after a password sign-in (EngineEntry.signedIn, `app.opened(); withContext(
     * app.engine.work) { app.keeper.reKeyAfterOpening(password) ... }`). The same lie and the same refusal as road B, on
     * a desktop that signs in for the first time while the policy asks a higher cost.
     *
     * PROVES, RED TODAY, GREEN WITH: as road B.
     */
    @Test fun roadCTheServersEndDuringTheQuietReKeyAfterASignInLeavesTheLockScreen() = deskMainWorld { desk ->
        operator()
        member("alice")
        val flight = countAll("desk")
        fpubPolicyAsks(flight, "desk", 4, 64 * MIB)
        val stall = StallingState()
        val app = deskApp(desk, deskEngine(desk, "desk", stall))
        val gate = Gate()
        onClose { stall.releaseAll() }
        proxy.on(WireRoute.PASSWORD_CHANGE, "desk", name = "re-key answered 401@desk", times = 1, handler = flight.counted(refuse(401, "invalid_credentials")))
        refreshRefusedAfter(gate, "desk")
        toPasswordSignIn(app)
        val faults = Faults("server's end, case 1, road C (quiet re-key after a sign-in)")
        raceTheServersEnd(desk, app, stall, gate, flight, "desk", "road C", heldBuildIsOfTheOpenVault = true, faults) {
            app.entry.submitSignIn(app.deskAt(), email, Steps.PASSWORD)
        }
        assertEquals(1, proxy.requests(WireRoute.PASSWORD_CHANGE, "desk").size, "the bed: the quiet re-key sent its password change")
        faults.assertNone()
    }

    /**
     * CASE 2, ROAD A: the unlock of an account whose keys are kept at the server (the server's policy forbids a copy on
     * the device), whose read of the account's keys runs on the work thread (`working { withContext(engine.work) {
     * keeper.unlockAsking(chars) } }`, SessionKeeper.unlockAtServer). The read is answered 401 and the refresh refused.
     *
     * PROVES: the unlock answers the server's end (KEYS_AT_SERVER_ENDED); the lock screen that says the end is on show,
     * never the open vault, no account, after settling and after a later publish on desk-main. From the first snapshot that
     * showed the end, no lock screen without it is handed out again. Every listener call and every new snapshot ran on
     * desk-main.
     *
     * RED TODAY: the end sets its lock screen off desk-main (a listener call on the work thread), and desk-main's lock
     * screen built before the end is set after it (a lock screen that has forgotten the server's end). The unlock's own
     * publish then mends the screen, so the state after settling is right today: the red lines are the sequence and the
     * threads, both deterministic (desk-main is held in its build until the keeper's end has come back).
     *
     * GREEN WITH: (a), the bridge.
     */
    @Test fun roadATheServersEndDuringAnUnlockThatAsksTheServerLeavesTheLockScreen() = deskMainWorld { desk ->
        operator()
        member("alice")
        val stall = StallingState()
        val app = signedInDesk(desk, "desk", email, stall)
        val flight = countAll("desk")
        assertEquals(VaultUnlockResult.DONE, app.deskRelock(), "the bed: the vault opens again")
        // That opening's own reads (its policy and keys reads, launched at the opening and not awaited by the unlock) are answered
        // before the policy changes: none may record the new policy while the next unlock runs (a record then answers STALE).
        withContext(Dispatchers.IO) { flight.awaitNone() }
        desk.settle()
        // The policy now forbids a copy here: the run takes the copy and, at the lock, the account's keys (EngineKeysAtServerLinesTest's bed).
        fpubPolicyForbidsACopy(flight, "desk")
        assertEquals(VaultUnlockResult.DONE, app.deskRelock(), "the bed: the vault opens under the policy that forbids a copy")
        app.policyWipe.running?.join()
        withContext(Dispatchers.IO) { flight.awaitNone() }
        desk.settle()
        app.lock()
        assertNotNull(app.snapshot.locked?.keysAtServerLine, "the bed: the account's keys are kept at the server only")
        withContext(Dispatchers.IO) { flight.awaitNone() }
        desk.settle()
        // Only a read of the account's keys sent from now on (the unlock's own) is answered 401.
        val mark = proxy.mark()
        val gate = Gate()
        onClose { stall.releaseAll() }
        proxy.on(WireRoute.ACCOUNT_KEYS, "desk", name = "keys read answered 401@desk", times = 1, where = { it.seq > mark },
            handler = flight.counted(refuse(401, "invalid_credentials")))
        refreshRefusedAfter(gate, "desk")
        val faults = Faults("server's end, case 2, road A (unlock with the keys at the server)")
        val answer = raceTheServersEnd(desk, app, stall, gate, flight, "desk", "road A", heldBuildIsOfTheOpenVault = false, faults) {
            app.unlock(assertNotNull(app.snapshot.locked, "the lock screen"), Steps.PASSWORD)
        }
        faults.expect(answer.getOrNull() == VaultUnlockResult.KEYS_AT_SERVER_ENDED) { "road A: the unlock answered $answer, not KEYS_AT_SERVER_ENDED" }
        faults.expect(app.snapshot.locked?.keysAtServerLine != null) { "road A: the lock screen no longer says the keys are at the server" }
        faults.assertNone()
    }
}
