package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The limiter keeps a window per key, and many keys are chosen by whoever sends the request (a caller address, a typed
 * address's hash): a day-long budget stayed in memory for its whole day, so one flood left millions of entries in the
 * heap. The limiter now holds at most [WideLimitsSeam.LIMITER_BOUND] windows: expired windows go first, then the oldest
 * live ones, never the newest. The counting of failure rows holds at most [WideLimitsSeam.FAILURE_ENTRIES_BOUND]
 * entries the same way.
 */
class LimiterMemoryBoundTest {
    private val flood = 200_000

    @Test
    fun theBounds_areBelowTheFlood() {
        assertTrue(WideLimitsSeam.LIMITER_BOUND in WideKit.LIMITER_BOUND_MIN..WideKit.MEMORY_BOUND_MAX, "a limiter bound of ${WideLimitsSeam.LIMITER_BOUND}")
        assertTrue(WideLimitsSeam.FAILURE_ENTRIES_BOUND in WideKit.FAILURE_ENTRIES_MIN..WideKit.MEMORY_BOUND_MAX, "a failure-count bound of ${WideLimitsSeam.FAILURE_ENTRIES_BOUND}")
    }

    /**
     * 200,000 distinct day-long keys (more than the bound), drawn into the server's own limiter one millisecond apart:
     * the map never holds more than the bound, and the newest windows are still there and still full.
     */
    @Test
    fun aFloodOfDistinctKeys_staysUnderTheBound_andKeepsTheNewest() {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        val total = flood + WideLimitsSeam.LIMITER_BOUND
        var most = 0
        for (i in 0 until total) {
            assertTrue(s.limiter.draw("signup_start_address:$i", 1, Clock.DAY_MS).admitted != null, "key $i is new")
            clock.advance(1)
            if (i % 1_000 == 0) most = maxOf(most, s.limiter.size())
        }
        most = maxOf(most, s.limiter.size())
        assertTrue(most <= WideLimitsSeam.LIMITER_BOUND, "the limiter held $most windows")
        for (i in total - 1_000 until total) {
            assertEquals(null, s.limiter.draw("signup_start_address:$i", 1, Clock.DAY_MS).admitted, "the newest window $i was lost")
        }
        s.close()
    }

    /** Under the bound nothing live is evicted, however many expired windows there were: expired ones go first. */
    @Test
    fun expiredWindowsGoFirst_andUnderTheBoundEveryLiveWindowStays() {
        val clock = MutableClock()
        val limiter = RateLimiter { clock.ms }
        repeat(flood) { i -> limiter.draw("prelogin:old$i", 1, Clock.MINUTE_MS) }
        clock.advance(2 * Clock.MINUTE_MS)
        val live = WideLimitsSeam.LIMITER_BOUND / 2
        for (i in 0 until live) {
            limiter.draw("signup_start_address:live$i", 1, Clock.DAY_MS)
            clock.advance(1)
        }
        assertTrue(limiter.size() <= WideLimitsSeam.LIMITER_BOUND, "the limiter held ${limiter.size()} windows")
        for (i in 0 until live) {
            assertEquals(null, limiter.draw("signup_start_address:live$i", 1, Clock.DAY_MS).admitted, "live window $i was lost")
        }
    }

    /** The failure counting under a flood of distinct callers stays under its bound. */
    @Test
    fun theFailureCounting_staysUnderItsBound() {
        val s = TestKit.services(clock = MutableClock())
        val total = WideLimitsSeam.FAILURE_ENTRIES_BOUND + 50_000
        var most = 0
        for (i in 0 until total) {
            WideLimitsSeam.noteFailure(s, "signup_verify_fail", WideKit.v4(i))
            if (i % 1_000 == 0) most = maxOf(most, WideLimitsSeam.failureEntriesHeld(s))
        }
        most = maxOf(most, WideLimitsSeam.failureEntriesHeld(s))
        assertTrue(most <= WideLimitsSeam.FAILURE_ENTRIES_BOUND, "the failure counting held $most entries")
        s.close()
    }
}
