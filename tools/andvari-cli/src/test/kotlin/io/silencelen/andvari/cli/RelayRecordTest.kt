package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Relay
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The test server's relay keeps a record of what it answered: for each of the latest requests its method, its path
 * without the query, the status or the way the connection ended without one, and how long it took; and how many reads
 * each path had in the last minute. A failed run of the tool shows that record after its output. No body and no header
 * is kept.
 */
class RelayRecordTest {
    private val loopback: InetAddress = InetAddress.getLoopbackAddress()

    @Test fun aFailedRunNamesEachPathItAskedForWithItsStatus() {
        val crypto = createCryptoProvider()
        TestServer(extraSetup = TestRecoveryKey.random(crypto).setup).use { s ->
            val w = CliWorld(s)
            val a = w.account("asked@example.org")
            // Without --i-understand the tool shows the offer and stops short of a choice: not a success.
            val run = w.onceTheOfferComes(a, "recovery", "operator")
            val message = assertFailsWith<AssertionError> { run.ok() }.message.orEmpty()
            val lines = recordLines(message)
            assertTrue(lines.contains("GET /api/v1/instance -> 200"), message)
            assertTrue(lines.contains("GET /api/v1/recovery-pubkey -> 200"), message)
            val tool = run.out + run.err
            assertTrue(message.contains(tool) && message.indexOf(tool) < message.indexOf(RECORD_HEAD), message)
        }
    }

    @Test fun aRequestTheRelayCouldNotPassOnIsRecordedAsSuchAndNotAsAStatus() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val a = w.account("cut@example.org")
            s.interpose(0)
            val run = w.run(a, "recovery", "operator", "--i-understand")
            val message = assertFailsWith<AssertionError> { run.ok() }.message.orEmpty()
            val lines = recordLines(message)
            assertTrue(lines.isNotEmpty(), message)
            assertTrue(lines.all { it.contains(" -> no answer") }, message)
            assertFalse(lines.any { Regex(" -> \\d{3}").containsMatchIn(it) }, message)
        }
    }

    @Test fun aSlowClientOfAConnectionTheRelayCannotPassOnIsDroppedWithinSeconds() {
        // A relay with nothing to relay to: every connection is one it cannot pass on.
        Relay().use { relay ->
            Socket(loopback, relay.port).use { s ->
                s.soTimeout = 300
                val started = System.nanoTime()
                var dropped = false
                // One byte about every 300 ms, never a line end: each single read of the relay comes back in time.
                while (!dropped && System.nanoTime() - started < 20_000_000_000L) {
                    dropped = try {
                        s.getOutputStream().write('G'.code)
                        s.getOutputStream().flush()
                        s.getInputStream().read() < 0
                    } catch (e: java.net.SocketTimeoutException) { false } catch (e: IOException) { true }
                }
                assertTrue(dropped, "the relay still held a slow client after ${(System.nanoTime() - started) / 1_000_000L} ms")
            }
        }
    }

    @Test fun theRecordKeepsNoBodyNoHeaderAndNoQuery() {
        val word = Steps.PASSWORD
        answering().use { server ->
            Relay(server.localPort).use { relay ->
                val body = "{\"w\":\"$word\"}"
                val statuses = exchange(relay.port, listOf(
                    "POST /api/v1/login?w=${word.replace(' ', '+')} HTTP/1.1\r\nHost: a\r\nAuthorization: Bearer ${word.replace(' ', '-')}\r\n" +
                        "Content-Length: ${body.toByteArray().size}\r\n\r\n$body",
                ))
                assertEquals(listOf("HTTP/1.1 200 OK"), statuses)
                val text = relay.record.text()
                assertTrue(text.contains("POST /api/v1/login -> 200"), text)
                for (part in word.split(' ').filter { it.length >= 4 }) assertFalse(text.contains(part), text)
                assertFalse(text.contains("Bearer") || text.contains("Authorization") || text.contains("w="), text)
            }
        }
    }

    @Test fun theRecordIsBounded() {
        answering().use { server ->
            Relay(server.localPort).use { relay ->
                exchange(relay.port, (0 until 100).map { "GET /r$it?n=$it HTTP/1.1\r\nHost: a\r\n\r\n" })
                val latest = relay.record.latest()
                assertEquals(60, latest.size)
                assertEquals((40 until 100).map { "/r$it" }, latest.map { it.path })
                assertTrue(latest.all { it.status == 200 && it.method == "GET" }, latest.toString())
            }
        }
    }

    @Test fun theCountPerPathOfTheLastMinuteIsRight() {
        answering().use { server ->
            Relay(server.localPort).use { relay ->
                val asked = (0 until 7).map { "GET /api/v1/instance?i=$it HTTP/1.1\r\nHost: a\r\n\r\n" } +
                    (0 until 3).map { "GET /api/v1/recovery-pubkey HTTP/1.1\r\nHost: a\r\n\r\n" }
                // Two connections, one after the other: the count is per path, not per connection.
                exchange(relay.port, asked.take(4))
                exchange(relay.port, asked.drop(4))
                assertEquals(mapOf("/api/v1/instance" to 7, "/api/v1/recovery-pubkey" to 3), relay.record.lastMinute())
            }
        }
    }

    /** The record's lines in a failure message, each as `METHOD /path -> outcome` without its time. */
    private fun recordLines(message: String): List<String> =
        message.substringAfter(RECORD_HEAD, "").substringBefore(COUNT_HEAD).lines()
            .filter { it.startsWith("  ") && it.contains(" -> ") }
            .map { it.trim().substringBefore(" in ") }

    /** A listener on the loopback that answers every request with an empty 200, on as many requests per connection as asked. */
    private fun answering(): ServerSocket {
        val server = ServerSocket(0, 50, loopback)
        Thread({
            while (!server.isClosed) {
                val c = try { server.accept() } catch (e: IOException) { break }
                Thread({ c.use { serve(it) } }, "answering-conn").apply { isDaemon = true; start() }
            }
        }, "answering").apply { isDaemon = true; start() }
        return server
    }

    private fun serve(c: Socket) {
        c.soTimeout = 10_000
        val input = c.getInputStream()
        val output = c.getOutputStream()
        repeat(1_000) {
            val head = try { readHead(input) } catch (e: IOException) { return } ?: return
            var left = contentLength(head)
            var reads = 0
            while (left > 0 && reads++ < 10_000) {
                val n = input.read(ByteArray(minOf(left, 4096)))
                if (n < 0) return
                left -= n
            }
            output.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
            output.flush()
        }
    }

    /** Sends [requests] one after the other on one connection to [port]; the status line of each answer. */
    private fun exchange(port: Int, requests: List<String>): List<String> = Socket(loopback, port).use { s ->
        s.soTimeout = 10_000
        requests.map { r ->
            s.getOutputStream().apply { write(r.toByteArray()); flush() }
            val head = readHead(s.getInputStream()) ?: error("no answer to ${r.lineSequence().first()}")
            check(contentLength(head) == 0) { head }
            head.lineSequence().first()
        }
    }

    /** One message head, up to its empty line; null when the stream ended first. At most 64 KiB. */
    private fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (buf.size() < 65_536) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            val bytes = buf.toByteArray()
            val n = bytes.size
            if (n >= 4 && bytes[n - 4] == '\r'.code.toByte() && bytes[n - 3] == '\n'.code.toByte() && bytes[n - 2] == '\r'.code.toByte() && bytes[n - 1] == '\n'.code.toByte()) {
                return String(bytes, Charsets.ISO_8859_1)
            }
        }
        error("a head longer than 64 KiB")
    }

    private fun contentLength(head: String): Int =
        head.lines().firstOrNull { it.lowercase().startsWith("content-length:") }?.substringAfter(':')?.trim()?.toInt() ?: 0

    private companion object {
        const val RECORD_HEAD = "--- the test server's record of this run"
        const val COUNT_HEAD = "--- requests per path in the last minute"
    }
}
