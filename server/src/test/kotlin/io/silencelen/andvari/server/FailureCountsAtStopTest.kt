package io.silencelen.andvari.server

import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The server writes the failure counts it holds when it stops ([FailureRows]): a server built the way the program builds
 * it (an embedded Netty server running [andvariModule]) and stopped the way its stop signal stops it ([stop], what the
 * engine's shutdown hook calls) leaves every pending count on record. Before, nothing wrote them at a stop, so each
 * restart lost up to a period's counts.
 */
class FailureCountsAtStopTest {
    private fun counted(s: Services, kind: String): Long =
        s.db.read { c -> c.queryAll("SELECT meta FROM audit WHERE type=?", kind) { it.getString(1) } }.sumOf { FailureRows.countOf(it) }

    @Test
    fun aStoppedServer_writesThePendingCounts() {
        val s = TestKit.services(clock = MutableClock())
        val server = embeddedServer(
            Netty,
            configure = {
                connector {
                    host = "127.0.0.1"
                    port = 0
                }
            },
        ) {
            andvariModule(s)
        }.start(wait = false)
        repeat(3) { s.failureRows.note("signup_verify_fail", "203.0.113.50") }
        s.failureRows.note("recovery_request_verify_fail", "2001:db8:5:1::7")
        assertEquals(0L, counted(s, "signup_verify_fail"), "nothing written before the stop")
        server.stop()
        assertEquals(3L, counted(s, "signup_verify_fail"), "the sign-up counts on record after the stop")
        assertEquals(1L, counted(s, "recovery_request_verify_fail"), "the recovery counts on record after the stop")
        assertEquals(0, s.failureRows.size(), "nothing left in memory")
    }
}
