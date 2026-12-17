package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `account identity-step` for a member: an account this home records at the address, which no operator pair this device
 * holds names (its pinned card names another account as operator). The command decides from this device's own records
 * alone, before anything is sent, and says its own line, not the identity fault, whatever the member's genesis version.
 * Built on the command tests' world ([IdentityStepWorld]).
 */
class IdentityStepMemberTest {

    /** A member with a version-3 genesis: the member's line, a non-zero exit, not one request, nothing stored or kept. */
    @Test fun aVersion3Member_getsItsOwnLine_nonZero_andNothingIsSent() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val carol = "carol@example.com"
            val home = t.w.account(carol)
            val userId = t.stored(carol).userId
            assertMember(t, home, userId)
            assertRefusedAsMember(t, home, carol, userId)
        }
    }

    /** A member whose stored genesis is version 2: the same line and exit, not the identity fault, and not one request. */
    @Test fun aVersion2Member_getsTheSameLine_notTheIdentityFault_andNothingIsSent() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val bob = "bob@example.com"
            val home = t.w.account(bob)
            val k = t.seedOf(home, bob)
            t.plantVersion2(bob, k)
            val userId = t.stored(bob).userId
            assertMember(t, home, userId)
            assertRefusedAsMember(t, home, bob, userId)
        }
    }

    /** The home records the address's account, and its pinned card names another account as operator. */
    private fun assertMember(t: IdentityStepWorld, home: java.io.File, userId: String) {
        val state = CliRun.home(home).deviceState()
        val pin = Json.parseToJsonElement(assertNotNull(state.get("ovh.pin|${t.s.origin}"), "the home holds a pinned card")).jsonObject
        val operator = pin["operator"]!!.jsonPrimitive.content
        assertNotEquals(userId, operator, "the pinned card names another account as operator")
        assertTrue(Host.keptStepRecords(t.s.origin, userId).none { state.get(it) != null }, "the home keeps no step for the member")
    }

    /**
     * The command for [email] in [home], dialled to a listener that counts every request and answers none: nothing at all
     * is sent, so no server value takes part in the decision; the member's line, never the identity fault; a non-zero
     * exit; the server stores no step and the home keeps none.
     */
    private fun assertRefusedAsMember(t: IdentityStepWorld, home: java.io.File, email: String, userId: String) {
        CountingListener().use { l ->
            t.s.advance(61_000)
            val r = t.w.run(home, *AccountIdentityStepSeam.command(email), dial = l.address)
            assertNotEquals(0, r.code, "a non-zero exit: ${r.out}${r.err}")
            assertTrue((r.out + r.err).contains(IDENTITY_STEP_NOT_OPERATOR), "the member's own line: ${r.out}${r.err}")
            assertFalse((r.out + r.err).contains(IDENTITY_STEP_FAULT.substringBefore("{verdict}")), "not the identity fault: ${r.out}${r.err}")
            assertEquals(0, l.requests.get(), "not one request reached the server")
        }
        t.assertNothingStoredOrKept(home, userId, "a member")
    }

    /** A listener that counts every request it gets and answers each with 503. */
    private class CountingListener : AutoCloseable {
        val requests = AtomicInteger()
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 10).apply {
            createContext("/") { ex ->
                requests.incrementAndGet()
                ex.sendResponseHeaders(503, -1)
                ex.close()
            }
            start()
        }
        val address = "http://127.0.0.1:${server.address.port}"

        override fun close() = server.stop(0)
    }
}
