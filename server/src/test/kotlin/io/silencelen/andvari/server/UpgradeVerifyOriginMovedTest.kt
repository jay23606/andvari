package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The legacy upgrade's verify (row 95) carries the old password and no proof, and andvari-cli names on it the origin it
 * sends to (spec 03 section 2.1, "The named origin"; section 2.2). A request there that names any other string than the
 * server's canonical origin (another host, a trailing slash, upper case, or the header twice) gets the one moved answer,
 * the same bytes as a proof route's, before the password is checked: no hashing, no audit row (a failure row included),
 * nothing counted on the address's back-off or drawn from the route's bucket, and no ticket. A request that names the
 * canonical origin, or names nothing, is answered exactly as before.
 */
class UpgradeVerifyOriginMovedTest {
    private val k = OriginMovedKit
    private val old = OriginMovedSpec.OLD_ORIGIN
    private val post = HttpMethod.Post

    /** Row 95 for [email] with [authKey], naming each of [named] in its own header line, from [ip]. */
    private suspend fun verify(
        c: HttpClient, email: String, authKey: String, named: List<String>, ip: String = OriginMovedKit.nextIp(), totp: String? = null,
    ): HttpResponse {
        val code = totp?.let { ",\"totp\":\"$it\"" } ?: ""
        return c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"$email\",\"authKey\":\"$authKey\"$code}", ip = ip) {
            for (o in named) OriginMovedSeam.declare(this, o)
        }
    }

    /** The tickets row 95 holds now, all accounts (read from the store: nothing in its interface counts them). */
    private fun ticketsHeld(s: Services): Int {
        val f = UpgradeTickets::class.java.getDeclaredField("byTicket").also { it.isAccessible = true }
        return (f.get(s.upgradeTickets) as Map<*, *>).size
    }

    /** What a moved try may change: the audit rows once every counted failure is written, and the tickets held. */
    private fun trace(s: Services): Pair<OriginMovedKit.Trace, Int> {
        s.failureRows.flush()
        return k.trace(s) to ticketsHeld(s)
    }

    @Test
    fun row95NamingAnotherOrigin_getsTheMovedAnswer_beforeThePasswordIsChecked() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val canonical = k.canonical(s)
        val legacy = SigninKit.seedLegacy(s, "legacy@example.com")
        val twoStep = SigninKit.seedLegacy(s, "legacy-two-step@example.com")
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", "JBSWY3DPEHPK3PXP", twoStep.userId) }
        val ref = k.moved(k.login(c, "nobody@example.com", b32(), old), s, "a moved sign-in, the reference")

        val tries = listOf<Pair<String, suspend () -> HttpResponse>>(
            "the old address, the right password" to { verify(c, legacy.email, legacy.authKey, listOf(old)) },
            "the old address, a wrong password" to { verify(c, legacy.email, b32(), listOf(old)) },
            "the old address, an unknown account" to { verify(c, "nobody@example.com", b32(), listOf(old)) },
            "the old address, two-step on, no code" to { verify(c, twoStep.email, twoStep.authKey, listOf(old)) },
            "the old address, two-step on, the right code" to {
                verify(c, twoStep.email, twoStep.authKey, listOf(old), totp = Flow.totp("JBSWY3DPEHPK3PXP", clock.now()))
            },
            "the canonical origin with a trailing slash" to { verify(c, legacy.email, legacy.authKey, listOf("$canonical/")) },
            "the canonical origin in upper case" to { verify(c, legacy.email, legacy.authKey, listOf(canonical.uppercase())) },
            "the canonical origin named twice" to { verify(c, legacy.email, legacy.authKey, listOf(canonical, canonical)) },
        )
        for ((name, send) in tries) {
            val before = trace(s)
            val (r, cost) = k.measured { send() }
            assertEquals(ref, k.moved(r, s, "row 95, $name"), "row 95, $name: the same answer, byte for byte, as a moved sign-in")
            assertEquals(OriginMovedKit.NOTHING, cost, "row 95, $name: no hashing")
            assertEquals(before, trace(s), "row 95, $name: no audit or failure row, no device, no session, no mail, no ticket")
        }
        assertEquals(0, ticketsHeld(s), "no ticket was minted")

        // The address's back-off: ten moved tries with a wrong password, each from its own address, count nothing.
        repeat(10) { i ->
            k.moved(verify(c, legacy.email, b32(), listOf(old)), s, "a moved wrong password $i")
        }
        assertEquals(0L, OriginMovedSeam.addressLockedUntil(s, legacy.email), "nothing counted on the address")

        // The route's bucket: ten moved tries from ONE address draw nothing from it, so the member's own right-origin
        // request from that address still goes through.
        val ip = OriginMovedKit.nextIp()
        repeat(10) { i ->
            k.moved(verify(c, legacy.email, legacy.authKey, listOf(old), ip = ip), s, "a moved try $i from one address")
        }
        val own = verify(c, legacy.email, legacy.authKey, listOf(canonical), ip = ip)
        val text = own.bodyAsText()
        assertEquals(200, own.status.value, "the right-origin row 95 from the same address, after the moved tries: $text")
        assertTrue("\"upgradeTicket\"" in text, text)
    }

    @Test
    fun row95NamingTheCanonicalOrigin_orNothing_isAnsweredAsBefore() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val canonical = k.canonical(s)
        val legacy = SigninKit.seedLegacy(s, "legacy@example.com")

        val wrong = ArrayList<OriginMovedKit.Answer>()
        for ((what, named) in listOf("naming the canonical origin" to listOf(canonical), "naming nothing" to emptyList())) {
            SigninKit.fresh(s, legacy.email)
            val (ok, okCost) = k.measured { verify(c, legacy.email, legacy.authKey, named) }
            val text = ok.bodyAsText()
            assertEquals(200, ok.status.value, "the right password, $what: $text")
            assertTrue("\"upgradeTicket\"" in text, "$what: $text")
            assertEquals(1L, okCost.argon2, "the right password, $what: one hashing")

            SigninKit.fresh(s, legacy.email)
            val before = k.trace(s).lastAuditId
            val (r, cost) = k.measured { k.answer(verify(c, legacy.email, b32(), named)) }
            assertEquals(401, r.status, "a wrong password, $what: ${r.body}")
            assertTrue("\"invalid_credentials\"" in r.body, "a wrong password, $what: ${r.body}")
            assertEquals(1L, cost.argon2, "a wrong password, $what: one hashing")
            s.failureRows.flush()
            assertEquals(listOf("login_fail"), k.auditTypesAfter(s, before), "a wrong password, $what: counted as before")
            wrong += r
        }
        assertEquals(wrong[0], wrong[1], "a wrong password, named or not: the same refusal")
        assertEquals(2, ticketsHeld(s), "the two right-password tries each got a ticket")
    }
}
