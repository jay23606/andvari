package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every bucket kept per caller address has a /48 budget, and every per-caller draw goes through one function, so the
 * routes that the request tests do not walk (reads, polls, refresh) cannot keep only the /64 budget. The budgets are
 * read through [WideLimitsSeam.wideBudget]; the buckets from the server's sources, as the bucket-name test reads them.
 */
class WideBudgetSourceTest {
    private val config = TestKit.config()

    @Test
    fun everyBucketKeptPerCallerAddress_hasASlash48BudgetInItsOwnWindow_withinBounds() {
        val buckets = WideKit.ipBuckets()
        assertTrue(buckets.size >= 15, "the scan found ${buckets.size} per-caller buckets; it no longer reads the sources")
        val problems = ArrayList<String>()
        for (b in buckets) {
            val per64 = WideKit.limitOf(b, config)
            val window = WideKit.windowOf(b.factory)
            val w48 = WideLimitsSeam.wideBudget(config, b.name, 48)
            if (w48 == null) { problems += "${b.file}:${b.line} ${b.name}: no /48 budget"; continue }
            if (w48.windowMs != window) problems += "${b.name}: /48 window ${w48.windowMs} is not the bucket's $window"
            if (w48.limit < per64) problems += "${b.name}: /48 budget ${w48.limit} below one /64's $per64"
            if (w48.limit > WideKit.MAX_WIDE_FACTOR * per64) problems += "${b.name}: /48 budget ${w48.limit} above ${WideKit.MAX_WIDE_FACTOR} x $per64"
            val w56 = WideLimitsSeam.wideBudget(config, b.name, 56) ?: continue
            if (w56.windowMs != window) problems += "${b.name}: /56 window ${w56.windowMs} is not the bucket's $window"
            if (w56.limit < per64 || w56.limit > w48.limit) problems += "${b.name}: /56 budget ${w56.limit} not between $per64 and ${w48.limit}"
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
        // The families the request tests walk are all among them.
        val names = buckets.map { it.name }.toSet()
        val missing = WideKit.FAMILIES.flatMap { it.buckets }.filter { it !in names }
        assertTrue(missing.isEmpty(), "families name buckets the sources do not define: $missing")
    }

    /** No prefix other than /48 and /56 is offered, and a bucket that is not kept per caller address has none. */
    @Test
    fun onlySlash48AndSlash56_andOnlyForPerCallerBuckets() {
        for (b in WideKit.ipBuckets()) for (bits in listOf(32, 40, 60, 64, 128)) {
            assertEquals(null, WideLimitsSeam.wideBudget(config, b.name, bits)?.limit, "${b.name} /$bits")
        }
        for (name in listOf("signup_start_address", "auth_challenge", "sync_push", "totp_verify", "ws_bearer")) {
            assertEquals(null, WideLimitsSeam.wideBudget(config, name, 48)?.limit, "$name is not kept per caller address")
        }
    }

    /**
     * The function that makes a caller's limiter keys is called only in the files named in the seam: a route that
     * built its own key from the /64 (as the end-session route did) would draw no wide budget.
     */
    @Test
    fun theCallerKeyFunction_isCalledOnlyFromTheSharedDraw() {
        val call = Regex("""\b${Regex.escape(WideLimitsSeam.CALLER_KEY_FUNCTION)}\s*\(""")
        val strays = WideKit.mainSources().filter { it.name !in WideLimitsSeam.CALLER_KEY_FILES }.flatMap { f ->
            WideKit.stripComments(f.readText()).withIndex().filter { call.containsMatchIn(it.value) }.map { "${f.name}:${it.index + 1}: ${it.value.trim()}" }
        }
        assertTrue(strays.isEmpty(), "per-caller keys made outside the shared draw:\n" + strays.joinToString("\n"))
        val defined = WideKit.mainSources().filter { it.name in WideLimitsSeam.CALLER_KEY_FILES }
            .any { f -> Regex("""\bfun\s+(\w+\.)?${Regex.escape(WideLimitsSeam.CALLER_KEY_FUNCTION)}\s*\(""").containsMatchIn(f.readText()) }
        assertTrue(defined, "${WideLimitsSeam.CALLER_KEY_FUNCTION} is not defined in ${WideLimitsSeam.CALLER_KEY_FILES}")
    }
}
