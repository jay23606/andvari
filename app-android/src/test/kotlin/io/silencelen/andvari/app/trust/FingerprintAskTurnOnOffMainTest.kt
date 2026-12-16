package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * "Turn on" under the offer makes the new key off the main thread, since a StrongBox key can take a second, and hands
 * its public key over back on the main thread. The yes is checked first, and a lock, a sign-out or an account change
 * while the key is made keeps nothing: the made key is deleted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FingerprintAskTurnOnOffMainTest {
    /** The app's main thread as a queue that the test's own thread runs by hand. */
    private class MainQueue {
        private val tasks = LinkedBlockingQueue<Runnable>()
        val scope = CoroutineScope(Executor { tasks.put(it) }.asCoroutineDispatcher())

        /** Runs every task queued now, and the ones they queue. */
        fun drain() {
            while (true) (tasks.poll() ?: return).run()
        }

        /** Runs what comes back to the main thread until [done], for at most five seconds. */
        fun runUntil(done: () -> Boolean) {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                drain()
                if (done()) return
                if (System.nanoTime() > end) fail("the work never came back to the main thread")
                tasks.poll(50, TimeUnit.MILLISECONDS)?.run()
            }
        }
    }

    /** The turn-on is over: its last step on the main thread has the switch read again. */
    private fun MainQueue.untilTheTurnOnEnds(r: FingerprintAskRig, readsBefore: Int) =
        runUntil { r.road.state.value.switchReads > readsBefore }

    /** A key store whose making waits until [release], and says which thread it ran on. */
    private class SlowSigner(val inner: StandInAskSigner) : AskSigner by inner {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        @Volatile var madeOn: Thread? = null

        override fun makeKey(alias: String): ByteArray {
            madeOn = Thread.currentThread()
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "the slow key was never let go" }
            return inner.makeKey(alias)
        }
    }

    private class Phone(val main: MainQueue, val r: FingerprintAskRig, val slow: SlowSigner, val work: ExecutorCoroutineDispatcher)

    /** The ask whose key is gone, answered by the right master password, over a slow key store: the offer stands. */
    private fun offerOverASlowKeyStore(): Phone {
        val main = MainQueue()
        val r = FingerprintAskRig(scope = main.scope)
        val slow = SlowSigner(r.signer)
        val work = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        r.road.attach(r.owner, FingerprintAsk(slow, r.prompt.show, work), r.switch)
        main.drain()
        r.askWithTheKeyGone()
        main.drain()
        assertTrue(r.road.state.value.keyGone, "the key-gone line stands")
        r.answer(FakeScenes.PASSWORD)
        main.drain()
        assertTrue(r.road.state.value.offer, "the offer follows the yes")
        return Phone(main, r, slow, work)
    }

    @Test
    fun theKeyIsMadeOffTheMainThread_andKeptBackOnIt() {
        val p = offerOverASlowKeyStore()
        try {
            val mainThread = Thread.currentThread()
            assertFalse(p.r.road.turnOnWith(AskKeyYes(p.r.accountId)), "a yes the road did not offer is refused first")
            assertEquals(1L, p.slow.started.count, "and nothing is begun for it")
            val yes = assertNotNull(p.r.road.offeredYes())
            val reads = p.r.road.state.value.switchReads
            assertTrue(p.r.road.turnOnWith(yes), "the yes on offer begins the making")
            p.main.drain()
            assertTrue(p.slow.started.await(5, TimeUnit.SECONDS), "the key is being made")
            assertNotSame(mainThread, p.slow.madeOn, "not on the main thread")
            assertFalse(p.r.road.state.value.offer, "the offer is gone at once")
            assertNull(p.r.api.kept, "nothing is kept while the key is made")
            p.r.see()
            p.main.drain()
            p.slow.release.countDown()
            p.main.untilTheTurnOnEnds(p.r, reads)
            assertNotNull(p.r.api.kept, "its public key is kept once the making is done")
            assertSame(mainThread, p.r.api.keptOn, "handed over on the main thread")
            assertEquals(1, p.r.keysMade, "one key made")
            assertTrue(p.r.signer.keys.containsKey(p.r.alias))
            assertFalse(p.r.road.turnOnWith(yes), "the yes is spent")
        } finally {
            p.slow.release.countDown()
            p.work.close()
        }
    }

    @Test
    fun aLockWhileTheKeyIsMadeKeepsNothing_evenWhenTheVaultOpensAgain() {
        for (unlockAgain in listOf(false, true)) {
            val p = offerOverASlowKeyStore()
            try {
                val alias = p.r.alias
                val reads = p.r.road.state.value.switchReads
                assertTrue(p.r.road.turnOnWith(assertNotNull(p.r.road.offeredYes())))
                p.main.drain()
                assertTrue(p.slow.started.await(5, TimeUnit.SECONDS))
                p.r.lock()
                if (unlockAgain) p.r.unlock()
                p.main.drain()
                p.slow.release.countDown()
                p.main.untilTheTurnOnEnds(p.r, reads)
                assertNull(p.r.api.kept, "unlockAgain=$unlockAgain: nothing is kept")
                assertEquals(emptyList(), p.r.api.calls.filter { it == "keepAskPublicKey" }, "unlockAgain=$unlockAgain: no public key is handed over")
                assertFalse(p.r.signer.keys.containsKey(alias), "unlockAgain=$unlockAgain: the made key is deleted")
            } finally {
                p.slow.release.countDown()
                p.work.close()
            }
        }
    }

    @Test
    fun aSignOutWhileTheKeyIsMadeKeepsNothing() {
        val p = offerOverASlowKeyStore()
        try {
            val alias = p.r.alias
            val reads = p.r.road.state.value.switchReads
            assertTrue(p.r.road.turnOnWith(assertNotNull(p.r.road.offeredYes())))
            p.main.drain()
            assertTrue(p.slow.started.await(5, TimeUnit.SECONDS))
            p.r.signOut()
            p.main.drain()
            p.slow.release.countDown()
            p.main.untilTheTurnOnEnds(p.r, reads)
            assertNull(p.r.api.kept, "nothing is kept")
            assertEquals(emptyList(), p.r.api.calls.filter { it == "keepAskPublicKey" }, "no public key is handed over")
            assertFalse(p.r.signer.keys.containsKey(alias), "the made key is deleted")
        } finally {
            p.slow.release.countDown()
            p.work.close()
        }
    }

    @Test
    fun aKeyThatCannotBeMadeKeepsNothing_andLeavesNoKey() {
        val main = MainQueue()
        val r = FingerprintAskRig(scope = main.scope)
        val failing = object : AskSigner by r.signer {
            override fun makeKey(alias: String): ByteArray {
                r.signer.makeKey(alias)
                throw IllegalStateException("the key store failed after making the key")
            }
        }
        val work = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            r.road.attach(r.owner, FingerprintAsk(failing, r.prompt.show, work), r.switch)
            main.drain()
            r.askWithTheKeyGone()
            main.drain()
            r.answer(FakeScenes.PASSWORD)
            main.drain()
            val reads = r.road.state.value.switchReads
            assertTrue(r.road.turnOnWith(assertNotNull(r.road.offeredYes())))
            main.untilTheTurnOnEnds(r, reads)
            assertNull(r.api.kept, "nothing is kept")
            assertEquals(emptyList(), r.api.calls.filter { it == "keepAskPublicKey" })
            assertFalse(r.signer.keys.containsKey(r.alias), "the key it made is deleted")
            assertFalse(r.road.state.value.offer, "the one yes is spent")
        } finally {
            work.close()
        }
    }
}
