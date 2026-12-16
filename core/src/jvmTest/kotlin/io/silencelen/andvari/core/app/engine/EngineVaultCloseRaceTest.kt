package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.boundedProbe
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.waitFor
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.UsageLedger
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Closing a vault ([EngineVault.close]) always ends and always wipes the vault keys held in memory: also while work of
 * that vault ends on other threads, while work of it is started, and when one step of the close throws. Each race
 * repeats in rounds bounded by a count and by a time, every wait in it is bounded, and a round that goes wrong fails
 * with its number.
 *
 * The vaults under test are composed over the open session beside the app's own one, as an unlock composes it; the
 * work of a vault runs in the app's scope (unconfined here) and ends on the pool's threads, as a sync's does.
 */
class EngineVaultCloseRaceTest {
    private val crypto = createCryptoProvider()

    /** The platform's consent to keep a copy at rest throws when it is read (a settings file that cannot be read). */
    @Volatile
    private var consentThrows = false

    /** The rig's cache files, whose opened caches can be made to throw at their close. */
    private class ClosingFiles(private val inner: RestoredStopRig.Files) : VaultCacheFiles by inner {
        @Volatile
        var closeThrows = false

        override fun open(fileName: String, userId: String): VaultCache {
            val cache = inner.open(fileName, userId)
            return object : VaultCache by cache {
                override fun close() {
                    if (closeThrows) throw IllegalStateException(CACHE_FAULT)
                    cache.close()
                }
            }
        }
    }

    private fun env(): Pair<RestoredStopRig.Env, ClosingFiles> {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val closing = ClosingFiles(files)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = closing, keepsAtRest = { if (consentThrows) throw IllegalStateException(CONSENT_FAULT) else consent.on },
            contentStores = ContentStores(crypto, records, queue))
        val app = EngineAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files, state, secure, records, queue, consent, app) to closing
    }

    /** A vault composed over the open session beside the app's own: at rest like it, or in memory. */
    private fun openBeside(e: RestoredStopRig.Env, inMemory: Boolean = false): EngineVault =
        EngineVault.compose(e.app, assertNotNull(e.app.keeper.established, "a session is open"), inMemory = inMemory)

    /**
     * A shared vault made in [v] whose first entry the server never answers: its key is held in [v]'s memory until a
     * wipe. Answers the vault's id.
     */
    private suspend fun keyIn(e: RestoredStopRig.Env, v: EngineVault): String {
        e.server.override[WireRoute.LOG_APPEND] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        val id = Bytes.uuidV4FromBytes(crypto.randomBytes(16))
        val out = v.logs.append(null, LogAction.Create("Family", id))
        assertTrue(keyHeld(v, id), "the shared vault's key is held in memory before the close ($out)")
        return id
    }

    /** Whether [v]'s log engine still holds the key of [vaultId] in memory; a wiped account holds none. */
    private fun keyHeld(v: EngineVault, vaultId: String): Boolean = try {
        v.logs.copyOutAllowed(vaultId)
    } catch (e: KeysGoneException) {
        false
    }

    /** An open content hands a new listener its state at once; a closed one hands nothing. */
    private fun contentOpen(v: EngineVault): Boolean {
        var told = false
        v.content.observe { told = true }.close()
        return told
    }

    /** A closed item engine refuses every seal as gone; an open one answers the malformed id with a refusal. */
    private fun itemsClosed(v: EngineVault): Boolean = try {
        v.items.sealedPut("probe", "not-an-id", ItemDoc(type = "note", name = "probe"), v.personalVaultId, 0, true)
        false
    } catch (e: KeysGoneException) {
        true
    }

    private fun spinUntil(ms: Long, done: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!done() && System.nanoTime() < end) Thread.onSpinWait()
    }

    /** Up to [most] rounds of [round], and none begun after [ms]: the number of rounds that ran. */
    private inline fun rounds(most: Int, ms: Long, round: (Int) -> Unit): Int {
        val end = System.nanoTime() + ms * 1_000_000
        var n = 0
        while (n < most && System.nanoTime() < end) {
            n++
            round(n)
        }
        return n
    }

    /**
     * [count] short jobs of [v], each held on the pool's threads until the answer is let go: they then end there, each
     * taking itself out of the vault's running work. The answer lets them go and returns once about half have ended.
     */
    private fun endingWork(v: EngineVault, count: Int): () -> Unit {
        val gate = CompletableDeferred<Unit>()
        val ended = AtomicInteger()
        repeat(count) {
            v.launch {
                withContext(Dispatchers.Default) { gate.await() }
                ended.incrementAndGet()
            }
        }
        return {
            gate.complete(Unit)
            spinUntil(SPIN_MS) { ended.get() >= count / 2 }
        }
    }

    /**
     * Many short jobs of one vault end on the pool's threads while the vault closes: the close never throws, and after
     * every round the vault's keys are wiped and its content and its items are closed.
     */
    @Test fun manyJobsEndingWhileTheVaultClosesNeverMakeTheCloseThrowAndTheKeysAreAlwaysWiped() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.signUp() }
        val ran = rounds(ROUNDS, RACE_MS) { round ->
            val w = openBeside(e, inMemory = true)
            val id = keyIn(e, w)
            assertTrue(contentOpen(w), "round $round: the content is open before the close")
            assertFalse(itemsClosed(w), "round $round: the items are open before the close")
            val letGo = endingWork(w, JOBS)
            letGo()
            try {
                w.close()
            } catch (t: Throwable) {
                fail("round $round: the close threw $t", t)
            }
            assertFalse(keyHeld(w, id), "round $round: the vault's keys are wiped")
            assertFalse(contentOpen(w), "round $round: the content is closed")
            assertTrue(itemsClosed(w), "round $round: the items are closed")
        }
        assertTrue(ran >= MIN_ROUNDS, "only $ran rounds ran within the bound")
    }

    /**
     * Keeping the uses at a lock throws (the platform's consent cannot be read): the steps after it still run, the
     * content and the items are closed, the vault's keys are wiped, and the caller gets that throw, once.
     */
    @Test fun aStepOfTheCloseThatThrowsStillClosesTheContentAndTheItemsAndWipesTheKeys() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val w = openBeside(e)
        assertTrue(w.keptAtRest, "the opening keeps its copy at rest")
        assertEquals(ActionResult.Ok, w.content.syncQuietly())
        val bank = w.content.state.items.single { it.name == "Bank" }.itemId
        e.app.pickForAFillForSetup(bank, RestoredStopRig.STRONG)
        assertNotNull(w.content.fillCredential(bank), "a use is recorded")
        val id = keyIn(e, w)
        consentThrows = true
        try {
            val thrown = assertFailsWith<IllegalStateException> { w.close(keepUses = true) }
            assertEquals(CONSENT_FAULT, thrown.message)
            assertFalse(keyHeld(w, id), "the vault's keys are wiped")
            assertFalse(contentOpen(w), "the content is closed")
            assertTrue(itemsClosed(w), "the items are closed")
            // Once: a later close has nothing left to do and throws nothing.
            w.close(keepUses = true)
        } finally {
            consentThrows = false
        }
    }

    /** The item cache's close throws, the last step before the wipe: the vault's keys are wiped all the same. */
    @Test fun anItemCacheWhoseCloseThrowsStillLeavesTheVaultsKeysWiped() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val w = openBeside(e)
        val id = keyIn(e, w)
        files.closeThrows = true
        try {
            val thrown = assertFailsWith<IllegalStateException> { w.close() }
            assertEquals(CACHE_FAULT, thrown.message)
        } finally {
            files.closeThrows = false
        }
        assertFalse(keyHeld(w, id), "the vault's keys are wiped")
        assertFalse(contentOpen(w), "the content is closed")
        assertTrue(itemsClosed(w), "the items are closed")
        w.close()
    }

    /** Work launched in a closed vault never runs, and nothing of it is kept as running. */
    @Test fun workLaunchedAfterTheCloseNeverRunsAndIsNotKept() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.signUp() }
        val w = openBeside(e, inMemory = true)
        w.close()
        var ran = false
        w.launch { ran = true }
        w.launch { withContext(Dispatchers.Default) { ran = true } }
        delay(50)
        assertFalse(ran, "the body never runs")
        assertEquals(0, w.runningWork, "nothing is kept as running")
    }

    /**
     * Work is launched from the pool's threads while the vault closes: once the close returned and the launches ended,
     * every job of that vault that started was ended by the close, and none is kept as running.
     */
    @Test fun aLaunchRacingTheCloseLeavesNoWorkRunningThatTheCloseDidNotEnd() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.signUp() }
        val ran = rounds(ROUNDS, RACE_MS) { round ->
            val w = openBeside(e, inMemory = true)
            val started = AtomicInteger()
            val ended = AtomicInteger()
            val calls = AtomicInteger()
            val launchers = List(LAUNCHERS) {
                launch(Dispatchers.Default) {
                    repeat(PER_LAUNCHER) {
                        calls.incrementAndGet()
                        w.launch {
                            started.incrementAndGet()
                            try {
                                awaitCancellation()
                            } finally {
                                ended.incrementAndGet()
                            }
                        }
                    }
                }
            }
            spinUntil(SPIN_MS) { calls.get() >= LAUNCHERS * PER_LAUNCHER / 2 }
            w.close()
            waitFor("round $round: the launches to end") { launchers.joinAll() }
            spinUntil(SPIN_MS) { ended.get() == started.get() }
            assertEquals(started.get(), ended.get(), "round $round: every job that started was ended by the close")
            assertEquals(0, w.runningWork, "round $round: nothing is kept as running")
        }
        assertTrue(ran >= MIN_ROUNDS, "only $ran rounds ran within the bound")
    }

    /** A second close does nothing (it keeps nothing again, it reads nothing) and throws nothing. */
    @Test fun aSecondCloseDoesNothingAndDoesNotThrow() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val (origin, userId) = with(RestoredStopRig) { e.account() }
        val key = EngineVault.keptUsesKey(origin, userId)
        val w = openBeside(e)
        assertEquals(ActionResult.Ok, w.content.syncQuietly())
        val bank = w.content.state.items.single { it.name == "Bank" }.itemId
        e.app.pickForAFillForSetup(bank, RestoredStopRig.STRONG)
        assertNotNull(w.content.fillCredential(bank))
        w.close(keepUses = true)
        val kept = assertNotNull(e.state.get(key), "the first close kept the use")
        // A second close that read the consent would throw here.
        consentThrows = true
        try {
            w.close(keepUses = true)
            w.close()
        } finally {
            consentThrows = false
        }
        assertEquals(kept, e.state.get(key), "nothing is kept again")
        assertTrue(w.closed)
        assertEquals(0, w.runningWork)
    }

    /**
     * The app's own lock while work of its vault ends on the pool's threads: the lock completes, the phase is locked,
     * and the vault is closed with its keys gone.
     */
    @Test fun theAppsLockWhileWorkOfTheVaultEndsLocksAndTheVaultsKeysAreGone() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val ran = rounds(LOCK_ROUNDS, LOCK_MS) { round ->
            val v = assertNotNull(e.app.vault, "round $round: the vault is open")
            val id = keyIn(e, v)
            val letGo = endingWork(v, JOBS)
            letGo()
            try {
                e.app.lock()
            } catch (t: Throwable) {
                fail("round $round: the lock threw $t", t)
            }
            assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "round $round: locked")
            assertTrue(v.closed, "round $round: the vault is closed")
            assertFalse(keyHeld(v, id), "round $round: the vault's keys are gone")
            assertFalse(contentOpen(v), "round $round: the content is closed")
            with(RestoredStopRig) { e.unlock() }
        }
        assertTrue(ran >= 2, "only $ran rounds ran within the bound")
    }

    /**
     * A close that keeps the uses races a second such close while work of the vault ends: the use recorded is kept
     * once, sealed, and a later close keeps nothing more.
     */
    @Test fun aCloseThatKeepsTheUsesKeepsThemOnceAlsoWhenTheCloseRaced() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val (origin, userId) = with(RestoredStopRig) { e.account() }
        val key = EngineVault.keptUsesKey(origin, userId)
        val ran = rounds(KEEP_ROUNDS, RACE_MS) { round ->
            e.state.set(key, null)
            val w = openBeside(e)
            assertEquals(ActionResult.Ok, w.content.syncQuietly(), "round $round: the sync")
            val bank = w.content.state.items.single { it.name == "Bank" }.itemId
            e.app.pickForAFillForSetup(bank, RestoredStopRig.STRONG)
            assertNotNull(w.content.fillCredential(bank), "round $round: a use is recorded")
            val letGo = endingWork(w, JOBS)
            val other = CompletableDeferred<Throwable?>()
            val second = launch(Dispatchers.Default) { other.complete(runCatching { w.close(keepUses = true) }.exceptionOrNull()) }
            letGo()
            try {
                w.close(keepUses = true)
            } catch (t: Throwable) {
                fail("round $round: the close threw $t", t)
            }
            waitFor("round $round: the second close to return") { second.join() }
            assertNull(other.await(), "round $round: the second close threw nothing")
            val sealed = assertNotNull(e.state.get(key), "round $round: the use is kept")
            val ledger = UsageLedger.parse(w.openUsage(sealed).decodeToString())
            assertEquals(1L, ledger[bank]?.useCount, "round $round: kept once")
            w.close(keepUses = true)
            assertEquals(sealed, e.state.get(key), "round $round: a later close keeps nothing more")
        }
        assertTrue(ran >= MIN_ROUNDS, "only $ran rounds ran within the bound")
    }

    private companion object {
        const val CONSENT_FAULT = "the consent to keep a copy cannot be read now"
        const val CACHE_FAULT = "the cache file cannot be closed now"

        /** Jobs per round, and the bounds of a race: rounds, the time no round begins after, and the spin of one wait. */
        const val JOBS = 64
        const val ROUNDS = 150
        const val RACE_MS = 15_000L
        const val MIN_ROUNDS = 5
        const val SPIN_MS = 2_000L
        const val LAUNCHERS = 4
        const val PER_LAUNCHER = 32

        /** A lock round unlocks again (a key derivation each): fewer of them. */
        const val LOCK_ROUNDS = 5
        const val LOCK_MS = 40_000L
        const val KEEP_ROUNDS = 40
    }
}
