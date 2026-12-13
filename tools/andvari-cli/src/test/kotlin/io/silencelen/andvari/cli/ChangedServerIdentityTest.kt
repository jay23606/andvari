package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.pin.PinStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Another server answers at the address this device pinned (design §4.4). The tool checks the server's identity card
 * against the pin before the saved session's tokens go anywhere: nothing of the session reaches the other server, and
 * the session stays, since it belongs to the server that issued it.
 */
class ChangedServerIdentityTest {
    /** A server with a card chain of its own: a fork. Nothing is sent to that address from then on, by any command. */
    @Test fun aServerAnsweringWithAnotherIdentityStopsAllContact() {
        TestServer().use { s ->
            TestServer().use { other ->
                val w = CliWorld(s)
                // The other server has an operator of its own, so it serves a card chain of its own.
                CliWorld(other)
                val me = w.account("me@example.org")
                w.run(me, "item", "put", "personal", stdin = CliRun.lines("""{"type":"login","name":"GitHub","login":{"username":"me","password":"pw"}}""")).ok()
                val stop = "SECURITY: this device stopped using ${s.origin}: its identity card no longer follows the one pinned here (a fork)"

                val first = w.run(me, "sign-in", "--trust-card", w.card0, dial = other.listenAddress)
                assertEquals(1, first.code, first.out + first.err)
                assertTrue(first.err.contains(stop), first.err)
                assertTrue(!first.err.contains("ended this device's previous session"), first.err)
                assertIs<PinState.Forked>(PinStore(CliHome(me).deviceState()).state(s.origin))
                assertTrue(SavedSessions(CliRun.home(me).secureState()).has(s.origin, "me@example.org"), "the session is kept")

                ConnectionCounter().use { counter ->
                    for (cmd in listOf(listOf("sync"), listOf("item", "list", "personal"), listOf("sign-in", "--trust-card", w.card0))) {
                        val r = w.run(me, *cmd.toTypedArray(), dial = counter.address)
                        assertEquals(1, r.code, "$cmd: ${r.out}${r.err}")
                        assertTrue(r.err.contains(stop), "$cmd: ${r.err}")
                    }
                    assertEquals(0, counter.settled(), "nothing is sent to a server whose identity changed")
                }
            }
        }
    }

    /**
     * A server that serves no card at the pinned address: the card does not verify, so the session's tokens are not sent
     * and not dropped; the pin stays (an empty chain is withheld), and the real server takes the session again.
     */
    @Test fun aServerServingNoCardGetsNoSessionAndTheRealOneStillDoes() {
        TestServer().use { s ->
            TestServer().use { other ->
                val w = CliWorld(s)
                val me = w.account("me@example.org")
                val r = w.run(me, "sync", dial = other.listenAddress)
                assertEquals(1, r.code, r.out + r.err)
                assertTrue(r.err.contains(fill(ToolPageWords.of("SavedSession.kt CARD_NOT_SERVED"), s.origin)), r.err)
                assertIs<PinState.Pinned>(PinStore(CliHome(me).deviceState()).state(s.origin))
                assertTrue(SavedSessions(CliRun.home(me).secureState()).has(s.origin, "me@example.org"), "the session is kept")

                w.run(me, "sync").ok()
            }
        }
    }

    /**
     * The read of the card made in front of a run's first credential stands for the run's next read of it, so a run
     * that syncs asks the server for its card no more often than it did before that check: the server allows only so
     * many reads a minute from one address, and past that limit a run could send nothing.
     */
    @Test fun theCardReadInFrontOfTheFirstCredentialStandsForTheRunsNextRead() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = w.account("me@example.org")
                val mark = p.seen.size
                w.run(me, "vault", "list", dial = p.address).ok()
                val sent = p.seen.drop(mark).map { it.substringBefore('?') }
                assertEquals("GET /api/v1/instance", sent.first(), "the card first: $sent")
                assertEquals(false, p.carried[mark], "the card's read carries no bearer and no body")
                assertEquals(listOf("GET /api/v1/instance", "GET /api/v1/account/keys", "GET /api/v1/client-policy", "GET /api/v1/account/state",
                    "GET /api/v1/instance", "GET /api/v1/sync"), sent, "one read stands for two")
            }
        }
    }
}
