package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A call refused by a /48 budget leaves no new window in the limiter ([drawCaller], [RateLimiter.refund]). Before, the
 * /64 draw that the /48 refused was given back but its window stayed, so one /48 that had spent its budget could keep
 * sending refused calls from fresh /64s, fill the limiter past its bound and so push out the oldest windows, which are
 * its own hour and day windows on the /48: its budget then started again from nothing, with no call admitted.
 */
class RefusedDrawLeavesNoWindowTest {
    private val hour = Bucket.ipPerHour("refused_flood_hour", 2)
    private val day = Bucket.ipPerDay("refused_flood_day", 2)

    /** The /64 number [n] (0..65,535) of the one /48 under test. */
    private fun slash64(n: Int) = "2001:db8:1:${Integer.toHexString(n)}::1"

    @Test
    fun refusedCallsFromFreshSlash64s_neitherGrowTheLimiterNorPushOutTheSlash48Windows() {
        var t = 1_800_000_000_000L
        val limiter = RateLimiter { t }

        // The /48 spends both budgets: 32 /64s, two calls each.
        for (b in listOf(hour, day)) {
            val budget = WideBuckets.forBucket(b)!!.limit
            var admitted = 0
            for (n in 0 until 32) repeat(2) { if (limiter.drawCaller(b, slash64(n)).first != null) admitted++ }
            assertEquals(budget, admitted, "${b.name}: the /48 budget admitted")
        }
        t += 1_000
        val before = limiter.size()

        // More fresh /64s of the same /48 than the limiter can hold: every one refused by the /48.
        val bound = RateLimiter.MAX_KEYS + RateLimiter.PRUNE_EVERY
        val perBucket = bound / 2 + 2_000
        assertTrue(100 + perBucket < 65_536, "the flood stays inside one /48")
        var admittedInFlood = 0
        for (n in 100 until 100 + perBucket) {
            for (b in listOf(hour, day)) if (limiter.drawCaller(b, slash64(n)).first != null) admittedInFlood++
        }
        assertEquals(0, admittedInFlood, "calls admitted during the flood of ${2 * perBucket} refused calls")

        // The /48's own windows are still there and still refuse.
        for (b in listOf(hour, day)) {
            val (draw, wait) = limiter.drawCaller(b, slash64(65_000))
            assertEquals(null, draw, "${b.name}: the /48 refuses after the flood")
            assertNotNull(wait)
        }
        assertTrue(limiter.size() <= before, "windows held: ${limiter.size()} after the flood, $before before it")
    }

    /** A refused call on a device bucket, refused by the account's ceiling, leaves no window for the device either. */
    @Test
    fun aDeviceCallRefusedByTheCeiling_leavesNoDeviceWindow() {
        val b = Bucket.devicePerMinute("refused_ceiling", 1)
        val limiter = RateLimiter { 1_800_000_000_000L }
        val ceiling = b.accountCeiling!!
        for (d in 0 until ceiling) assertEquals(null, limiter.drawDevice(b, "u", "d$d"), "device d$d")
        val before = limiter.size()
        for (d in ceiling until ceiling + 50) assertNotNull(limiter.drawDevice(b, "u", "d$d"), "device d$d refused")
        assertEquals(before, limiter.size(), "windows held after 50 refused devices")
    }
}
