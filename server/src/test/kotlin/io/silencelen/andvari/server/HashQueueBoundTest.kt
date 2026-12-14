package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The server runs at most [ServerCrypto.ARGON2_PERMITS] Argon2id hashes at once and lets at most
 * [WideLimitsSeam.hashQueueBound] more wait, over every route and caller together. A request that needs a hash while the
 * queue is full is refused at once (`429 rate_limited` with `Retry-After`, [WideKit.BUSY_STATUS]) and runs no hash,
 * instead of parking a thread behind a stranger's work; a request that needs no hash is served as usual. The hashes are
 * held at their slots by the seam's hook, so the test does not depend on how fast the host is.
 */
class HashQueueBoundTest {
    @Test
    fun theBound_isSmallAndPositive() {
        assertEquals(4, ServerCrypto.ARGON2_PERMITS, "the slots stay four")
        val q = WideLimitsSeam.hashQueueBound()
        assertTrue(q in 1..WideKit.QUEUE_BOUND_MAX, "a queue bound of $q")
    }

    @Test
    fun aFullQueue_refusesTheNextHashAtOnce_forAnyAddressAndAnyCaller_andLeavesOtherWorkAlone() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "member@example.com")
        // One hash first, before the hold, so anything the route makes once is made.
        assertEquals(401, WideLimitsSeam.hashingRequest(c, "warm@example.com", WideKit.distinct48(1_000)).status.value)
        val slots = ServerCrypto.ARGON2_PERMITS
        val queue = WideLimitsSeam.hashQueueBound()
        val hashesBefore = ServerCrypto.argon2Calls.get()
        val gate = CountDownLatch(1)
        WideLimitsSeam.holdHashes(gate)
        try {
            coroutineScope {
                // Each from a /48 of its own and for an address of its own: no per-caller or per-address limit is involved.
                val held = (0 until slots + queue).map { i ->
                    async(Dispatchers.Default) { WideLimitsSeam.hashingRequest(c, "held$i@example.com", WideKit.distinct48(i)) }
                }
                try {
                    WideKit.waitUntil("$slots hashes at their slots and $queue waiting") {
                        WideLimitsSeam.hashesRunning() == slots && WideLimitsSeam.hashesWaiting() == queue
                    }
                    // The next one, from yet another /48, for an unknown address and for the member's: refused at once, alike.
                    val t0 = System.nanoTime()
                    val unknown = withContext(Dispatchers.Default) {
                        withTimeout(5_000) { WideLimitsSeam.hashingRequest(c, "next@example.com", WideKit.distinct48(2_000)) }
                    }
                    val known = withContext(Dispatchers.Default) {
                        withTimeout(5_000) { WideLimitsSeam.hashingRequest(c, me.email, WideKit.distinct48(2_001)) }
                    }
                    val tookMs = (System.nanoTime() - t0) / 1_000_000
                    WideKit.assertBusy(unknown, "an unknown address with the queue full")
                    WideKit.assertBusy(known, "a member's address with the queue full")
                    assertEquals(WideKit.shape(unknown), WideKit.shape(known), "the refusal says nothing about the address")
                    assertTrue(tookMs < 5_000, "refused at once, not after waiting ($tookMs ms)")
                    assertEquals(slots, WideLimitsSeam.hashesRunning(), "the refused requests took no slot")
                    assertEquals(queue, WideLimitsSeam.hashesWaiting(), "the refused requests joined no queue")
                    // Work that needs no hash is served while the queue is full: a prelogin, the instance card, and a
                    // sign-in by signature.
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000) {
                            assertEquals(200, c.call(HttpMethod.Post, "/api/v1/auth/prelogin", """{"email":"${me.email}"}""", ip = WideKit.distinct48(3_000)).status.value)
                            assertEquals(200, c.call(HttpMethod.Get, "/api/v1/instance", ip = WideKit.distinct48(3_001)).status.value)
                            val signIn = c.signIn(me.loginBody(), s, ip = WideKit.distinct48(3_002))
                            assertEquals(200, signIn.status.value, signIn.bodyAsText())
                        }
                    }
                } finally {
                    gate.countDown()
                }
                // Released: every held request gets its usual answer, none a refusal or an error.
                val answers = held.awaitAll()
                assertEquals(List(slots + queue) { 401 }, answers.map { it.status.value }, "the held requests' answers")
            }
        } finally {
            gate.countDown()
            WideLimitsSeam.stopHoldingHashes()
        }
        // Exactly the held requests hashed: the refused ones ran none.
        assertEquals((slots + queue).toLong(), ServerCrypto.argon2Calls.get() - hashesBefore, "hashes run while the queue was full")
        // The queue drained, and the route serves again.
        assertEquals(0, WideLimitsSeam.hashesRunning())
        assertEquals(0, WideLimitsSeam.hashesWaiting())
        assertEquals(401, WideLimitsSeam.hashingRequest(c, "after@example.com", WideKit.distinct48(4_000)).status.value)
    }

    /** Below the bound nothing is refused: a full set of slots plus a queue one short of the bound all get their answer. */
    @Test
    fun belowTheBound_everyHashWaitsItsTurn() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        assertEquals(401, WideLimitsSeam.hashingRequest(c, "warm@example.com", WideKit.distinct48(1_000)).status.value)
        val slots = ServerCrypto.ARGON2_PERMITS
        val queue = WideLimitsSeam.hashQueueBound()
        val gate = CountDownLatch(1)
        WideLimitsSeam.holdHashes(gate)
        try {
            coroutineScope {
                val held = (0 until slots + queue - 1).map { i ->
                    async(Dispatchers.Default) { WideLimitsSeam.hashingRequest(c, "held$i@example.com", WideKit.distinct48(i)) }
                }
                try {
                    WideKit.waitUntil("$slots running and ${queue - 1} waiting") {
                        WideLimitsSeam.hashesRunning() == slots && WideLimitsSeam.hashesWaiting() == queue - 1
                    }
                    // The last place in the queue is taken, not refused.
                    val last = async(Dispatchers.Default) { WideLimitsSeam.hashingRequest(c, "last@example.com", WideKit.distinct48(500)) }
                    WideKit.waitUntil("the last place taken") { WideLimitsSeam.hashesWaiting() == queue }
                    gate.countDown()
                    assertEquals(401, last.await().status.value)
                } finally {
                    gate.countDown()
                }
                assertTrue(held.awaitAll().all { it.status.value == 401 })
            }
        } finally {
            gate.countDown()
            WideLimitsSeam.stopHoldingHashes()
        }
    }
}
