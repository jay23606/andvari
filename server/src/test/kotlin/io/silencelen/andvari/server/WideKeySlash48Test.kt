package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Spec 03 §8 keys an IPv6 caller on its /64, so one routed /48 (common at hosting providers) is 65,536 separate budgets.
 * Beside each per-caller bucket the server keeps a budget per /48 (and per /56 if it chooses), per route family; a
 * different /48 is never touched, and IPv4 keeps its rule per address. These tests send real requests through the
 * routes, on a stopped clock, so every request of a test falls in one window.
 */
class WideKeySlash48Test {
    private fun server() = TestKit.services(clock = MutableClock())

    /**
     * One request from each of 1,000 /64s of one /48 (spread over its /56s, so no /56 budget can be what refuses): the
     * /48 budget is admitted exactly, every later request is refused with `429` and a `Retry-After`, and the next /48
     * is served at once. Sign-in and prelogin, the two routes a sign-in stall and a mail-free probe go through.
     */
    @Test
    fun aClientRotatingThroughAThousandSlash64sOfOneSlash48_isRefusedAfterTheSlash48Budget() = testApplication {
        val s = server()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        for ((n, label) in listOf("prelogin", "login").withIndex()) {
            val f = WideKit.family(label)
            val net = 0x0100 + n
            val budget = WideKit.familyBudget(s, f)
            val window = WideKit.familyWindow(s, f)
            assertTrue(budget < 1_000, "$label: a /48 budget of $budget is not a limit on 1,000 /64s")
            val answers = (0 until 1_000).map { i -> f.send(c, WideKit.spread64(net, i), 10_000 * n + i) }
            val firstRefused = answers.indexOfFirst { it.status.value == 429 }
            assertEquals(budget, firstRefused, "$label: requests admitted from one /48 before the first refusal")
            for ((i, r) in answers.withIndex().drop(budget)) WideKit.assertRefusedByBudget(r, window, "$label request $i of the /48")
            assertNotEquals(429, f.send(c, WideKit.spread64(net + 0x10, 0), 10_000 * n + 5_000).status.value, "$label: another /48 is not touched")
        }
    }

    /**
     * Every costly route family is kept per /48: one request from each fresh /64 of one /48 is admitted exactly the
     * family's /48 budget (its tightest bucket's), then refused; a fresh /48 is served at once.
     */
    @Test
    fun everyCostlyRouteFamily_hasASlash48Budget() = testApplication {
        val s = server()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        for ((n, f) in WideKit.FAMILIES.withIndex()) {
            val net = 0x0200 + n
            val budget = WideKit.familyBudget(s, f)
            val (admitted, refusal) = WideKit.admittedUntilRefused(c, f, budget + 1, 100_000 * n) { k -> WideKit.spread64(net, k) }
            assertEquals(budget, admitted, "${f.label}: admitted from fresh /64s of one /48")
            WideKit.assertRefusedByBudget(refusal!!, WideKit.familyWindow(s, f), "${f.label}: past the /48 budget")
            assertNotEquals(429, f.send(c, WideKit.spread64(net + 0x100, 0), 100_000 * n + 99_999).status.value, "${f.label}: another /48")
        }
    }

    /** Budgets are per route family: spending the prelogin budget of a /48 leaves that /48's sign-in budget whole. */
    @Test
    fun aSlash48sBudgets_arePerRouteFamily() = testApplication {
        val s = server()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val pre = WideKit.family("prelogin")
        val login = WideKit.family("login")
        val net = 0x0300
        val (spent, _) = WideKit.admittedUntilRefused(c, pre, WideKit.familyBudget(s, pre) + 1) { k -> WideKit.spread64(net, k) }
        assertEquals(WideKit.familyBudget(s, pre), spent)
        val (signIns, _) = WideKit.admittedUntilRefused(c, login, WideKit.familyBudget(s, login) + 1, 500) { k -> WideKit.spread64(net, 2_000 + k) }
        assertEquals(WideKit.familyBudget(s, login), signIns, "the sign-in budget of the same /48 is its own")
    }

    /**
     * Inside one /56, a /56 budget (when the server keeps one) refuses first; the next /56 of the same /48 gets what is
     * left of the /48 budget. A server that keeps no /56 budget treats a single /56 like the whole /48. Every /64 here
     * sends exactly its own /64 limit, never more, so no refusal can come from a /64 budget.
     */
    @Test
    fun insideOneSlash48_aSlash56BudgetIfAny_comesBeforeTheSlash48s() = testApplication {
        val s = server()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val f = WideKit.family("login")
        val per64 = s.config.loginRatePerMin
        val b48 = WideKit.budget(s, "login", 48).limit
        val b56 = WideLimitsSeam.wideBudget(s.config, "login", 56)?.limit
        if (b56 != null) {
            assertTrue(b56 in per64..b48, "a /56 budget of $b56 lies between the /64 limit $per64 and the /48 budget $b48")
            assertEquals(WideKit.budget(s, "login", 48).windowMs, WideLimitsSeam.wideBudget(s.config, "login", 56)!!.windowMs)
        }
        val net = 0x0400
        var i = 0
        suspend fun fill56(n56: Int): Int {
            var admitted = 0
            for (j in 0 until 256) for (k in 0 until per64) {
                val r = f.send(c, WideKit.in56(net, n56, j), 200_000 + i++)
                if (r.status.value == 429) return admitted
                admitted++
            }
            return admitted
        }
        val first = fill56(1)
        val second = fill56(2)
        val expectFirst = minOf(b56 ?: b48, b48)
        assertEquals(expectFirst, first, "admitted inside the first /56")
        assertEquals(minOf(b56 ?: b48, b48 - expectFirst), second, "admitted inside the second /56 of the same /48")
    }

    /**
     * IPv4 keeps its rule per address: fifty addresses of one /24 each get their full prelogin budget, and IPv4-mapped
     * IPv6 addresses (which all share their first 48 bits) never share a /48 budget.
     */
    @Test
    fun ipv4_keepsItsBudgetPerAddress_andMappedAddressesShareNoSlash48() = testApplication {
        val s = server()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val f = WideKit.family("prelogin")
        var n = 0
        for (a in 0 until 50) {
            val ip = "198.51.100.${a + 1}"
            repeat(10) { assertEquals(200, f.send(c, ip, n++).status.value, "$ip request ${it + 1}") }
        }
        WideKit.assertRefusedByBudget(f.send(c, "198.51.100.1", n++), Clock.MINUTE_MS, "the 11th from one IPv4 address")
        val mapped = WideKit.familyBudget(s, f) + 50
        for (i in 0 until mapped) assertEquals(200, f.send(c, WideKit.mapped4(i), n++).status.value, "mapped address $i")
    }

    /**
     * A refusal by a /48 budget comes before anything that knows the address: a member's address and an unknown one get
     * the same bytes, and the refused tries are not counted on the address's sign-in back-off, so the member then signs
     * in at once from another /48.
     */
    @Test
    fun aSlash48Refusal_saysNothingAboutTheAddress_andCountsNothingOnIt() = testApplication {
        val s = server()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "member@example.com")
        val f = WideKit.family("login")
        val net = 0x0500
        val (spent, _) = WideKit.admittedUntilRefused(c, f, WideKit.familyBudget(s, f) + 1) { k -> WideKit.spread64(net, k) }
        assertEquals(WideKit.familyBudget(s, f), spent)
        val known = (0 until 20).map { k -> c.call(io.ktor.http.HttpMethod.Post, "/api/v1/auth/login", WideKit.loginNoProof(me.email), ip = WideKit.spread64(net, 3_000 + k)) }
        val unknown = (0 until 20).map { k -> c.call(io.ktor.http.HttpMethod.Post, "/api/v1/auth/login", WideKit.loginNoProof("nobody@example.com"), ip = WideKit.spread64(net, 4_000 + k)) }
        for (r in known + unknown) WideKit.assertRefusedByBudget(r, WideKit.familyWindow(s, f), "past the /48 budget")
        assertEquals(WideKit.shape(known.first()), WideKit.shape(unknown.first()), "a member's address and an unknown one")
        assertEquals(0L, s.loginBackoff.lockedUntil(me.email), "no refused try was counted on the address")
        val signIn = c.signIn(me.loginBody(), s, ip = WideKit.distinct48(77))
        assertEquals(200, signIn.status.value, signIn.bodyAsText())
        assertNull(signIn.headers["Retry-After"])
    }
}
