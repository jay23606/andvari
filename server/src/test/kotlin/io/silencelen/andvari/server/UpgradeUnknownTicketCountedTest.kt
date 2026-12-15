package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A refused commit of the key upgrade (spec 03 §2.2) on a ticket the server does not know (spent, expired or made up)
 * comes from a caller who proved nothing, so it is counted as a sign-in without a proof is ([FailureRows]): no row at
 * once, and after a flush one `login_fail` row per caller and period with the count, naming no account and keeping the
 * caller's widest key (an IPv4 address, an IPv6 caller's /48). A refusal on a ticket the server knows still writes its
 * own `login_fail` row at once, naming the account, meta `upgrade`. The answer is the same `401` in every case.
 */
class UpgradeUnknownTicketCountedTest {
    private val post = HttpMethod.Post

    private data class Row(val userId: String?, val deviceId: String?, val ip: String?, val meta: String?)

    /** Every `login_fail` row on record, oldest first. */
    private fun loginFails(s: Services): List<Row> = s.db.read { c ->
        c.queryAll("SELECT userId,deviceId,ip,meta FROM audit WHERE type='login_fail' ORDER BY id") {
            Row(it.getString(1), it.getString(2), it.getString(3), it.getString(4))
        }
    }

    /** Every audit row of any kind that names [userId]. */
    private fun rowsNaming(s: Services, userId: String): Long = s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE userId=?", userId) }

    /** Row 95 with the right authKey: a ticket the server knows. */
    private suspend fun ticketOf(c: HttpClient, s: Services, a: SigninKit.Acct): String {
        SigninKit.fresh(s, a.email)
        val r = c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"}")
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 95 with the right authKey: $text")
        return WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
    }

    /** A ticket the server never handed out. */
    private fun madeUp(): String = SigninKit.b64(SigninKit.random(32))

    /**
     * Row 96 for [a] on the ticket [t], sent from [ip]: the statement by the account's identity key and the body well
     * formed; the proof by the new key unless [proofKeys] is given. [newAuthPub] replaces the body's new key when given.
     */
    private suspend fun commit(
        c: HttpClient, s: Services, a: SigninKit.Acct, t: String, ip: String,
        proofKeys: SigninKit.Keys? = null, newAuthPub: String? = null,
    ): HttpResponse {
        val keys = SigninKit.newKeys()
        val origin = s.config.canonicalOrigin
        val frame = SigninKit.b64(
            SigninKit.frame(
                a.identity.sign.publicKey, a.identity.sign.privateKey, SigninSpec.UPGRADE_CODE,
                SigninKit.upgradeStatement(a.userId, origin, keys.pubB64, t, s.clock.now()),
            ),
        )
        val device = "\"device\":{\"platform\":\"linux\",\"name\":\"cli\",\"deviceSecret\":\"${SigninKit.b64(SigninKit.random(32))}\"}"
        val body = "{\"upgradeTicket\":\"$t\",\"newAuthPub\":\"${newAuthPub ?: keys.pubB64}\",\"statement\":\"$frame\",$device}"
        val proof = SigninKit.proofOver(proofKeys ?: keys, SigninSpec.P_UPGRADE, origin, a.email, SigninKit.unb64(t), body)
        SigninKit.fresh(s)
        return c.call(post, SigninSpec.UPGRADE_COMMIT, body, ip = ip) { header(SigninSpec.HEADER, proof) }
    }

    private suspend fun assertRefused(r: HttpResponse, what: String) {
        val text = r.bodyAsText()
        assertEquals(401, r.status.value, "$what: $text")
        assertTrue("\"invalid_credentials\"" in text, "$what: $text")
    }

    /** A burst of refusals on unknown tickets writes no row at once; after a flush, one counted row with count=N. */
    @Test
    fun aBurstOfRefusalsOnUnknownTickets_writesNoRowAtOnce_andOneCountedRowAfterAFlush() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "member@example.org")
        val ip = "203.0.113.71"
        val before = loginFails(s)
        val n = 6
        repeat(n) { i -> assertRefused(commit(c, s, a, madeUp(), ip), "made-up ticket $i") }
        assertEquals(before, loginFails(s), "no row is written at once")
        WideLimitsSeam.flushFailureRows(s)
        val added = loginFails(s).drop(before.size)
        assertEquals(1, added.size, "one counted row after the flush: $added")
        assertEquals("count=$n", added.single().meta, "the row carries the count: $added")
    }

    /** The counted row names no account, and its address is the caller's widest key: an IPv4 address, an IPv6 caller's /48. */
    @Test
    fun theCountedRow_namesNoAccount_andKeepsTheCallersWidestKey() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "member@example.org")
        val before = loginFails(s)
        val v4 = "203.0.113.72"
        repeat(3) { i -> assertRefused(commit(c, s, a, madeUp(), v4), "IPv4 caller, try $i") }
        // Three /64s of one /48.
        val v6 = listOf(WideKit.v6(0x72, 0x0001, 5), WideKit.v6(0x72, 0x0002, 6), WideKit.v6(0x72, 0x0300, 7))
        for ((i, ip) in v6.withIndex()) assertRefused(commit(c, s, a, madeUp(), ip), "IPv6 caller, try $i")
        WideLimitsSeam.flushFailureRows(s)
        val added = loginFails(s).drop(before.size)
        assertEquals(2, added.size, "one counted row per caller: $added")
        for (r in added) {
            assertEquals(null, r.userId, "the counted row names no account: $r")
            assertEquals(null, r.deviceId, "the counted row names no device: $r")
            assertEquals("count=3", r.meta, "the counted row carries the count: $r")
        }
        assertEquals(setOf(v4, "2001:db8:72:0::/48"), added.map { it.ip }.toSet(), "the IPv4 address and the IPv6 caller's /48: $added")
    }

    /** A refusal on a ticket the server knows keeps its own row at once: login_fail, naming the account, meta upgrade. */
    @Test
    fun aRefusalOnAKnownTicket_keepsItsNamedRow_metaUpgrade() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "member@example.org")
        val ip = "203.0.113.73"
        val t = ticketOf(c, s, a)
        val before = loginFails(s)
        assertRefused(commit(c, s, a, t, ip, proofKeys = SigninKit.newKeys()), "a proof by another key on a known ticket")
        assertEquals(listOf(Row(a.userId, null, ip, "upgrade")), loginFails(s).drop(before.size), "its own row, written at once")
        WideLimitsSeam.flushFailureRows(s)
        assertEquals(listOf(Row(a.userId, null, ip, "upgrade")), loginFails(s).drop(before.size), "nothing counted besides it")
    }

    /**
     * Nothing named is written for an unknown ticket: neither for a ticket spent by an earlier attempt nor for a made-up
     * one is there a row of its own (meta upgrade) or a row naming the account; only the counted row.
     */
    @Test
    fun anUnknownTicket_writesNothingNamed() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "member@example.org")
        val ip = "203.0.113.74"
        // A known ticket, spent by an attempt refused for its new key (a 400 that writes no row).
        val spent = ticketOf(c, s, a)
        val spend = commit(c, s, a, spent, ip, newAuthPub = "AAAA")
        assertEquals(400, spend.status.value, "an attempt with a bad new key spends the ticket: ${spend.bodyAsText()}")
        val before = loginFails(s)
        val namingBefore = rowsNaming(s, a.userId)
        assertRefused(commit(c, s, a, spent, ip), "the spent ticket")
        assertRefused(commit(c, s, a, madeUp(), ip), "a made-up ticket")
        assertEquals(before, loginFails(s), "no row of its own at once")
        WideLimitsSeam.flushFailureRows(s)
        val added = loginFails(s).drop(before.size)
        assertTrue(added.none { it.meta == "upgrade" }, "no row of its own (meta upgrade): $added")
        assertEquals(listOf(Row(null, null, ip, "count=2")), added, "only the counted row")
        assertEquals(namingBefore, rowsNaming(s, a.userId), "no row names the account")
    }
}
