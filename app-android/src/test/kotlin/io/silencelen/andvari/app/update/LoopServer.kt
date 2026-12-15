package io.silencelen.andvari.app.update

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A raw HTTP server on a loopback socket, for the fetch's tests. [route] answers each request by its path with the
 * whole reply to write, or null to hold the connection open and never answer. The head of every request it reads
 * (its request line and headers) is kept, in order.
 */
internal class LoopServer(private val route: (path: String, server: LoopServer) -> ByteArray?) : AutoCloseable {
    private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port: Int = socket.localPort
    val base: String = "http://127.0.0.1:$port"
    val heads = CopyOnWriteArrayList<String>()

    @Volatile
    private var open = true

    init {
        thread(isDaemon = true, name = "loop-server-$port") {
            while (open) {
                val s = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                thread(isDaemon = true) { answer(s) }
            }
        }
    }

    /** The path of every request read, in order. */
    val paths: List<String> get() = heads.map { pathOf(it) }

    private fun pathOf(head: String): String = head.lineSequence().first().split(' ').getOrElse(1) { "" }

    private fun answer(s: Socket) {
        s.use {
            val head = try {
                readHead(s.getInputStream())
            } catch (e: IOException) {
                return
            }
            if (head.isBlank()) return
            heads += head
            val reply = route(pathOf(head), this)
            if (reply == null) {
                while (open) Thread.sleep(50)
                return
            }
            try {
                s.getOutputStream().write(reply)
                s.getOutputStream().flush()
            } catch (e: IOException) {
                // The client went away: nothing to answer.
            }
        }
    }

    private fun readHead(input: InputStream): String {
        val b = ByteArrayOutputStream()
        while (b.size() < 64 * 1024) {
            val c = input.read()
            if (c < 0) break
            b.write(c)
            if (b.size() >= 4 && b.toString(Charsets.ISO_8859_1.name()).endsWith("\r\n\r\n")) break
        }
        return b.toString(Charsets.ISO_8859_1.name())
    }

    override fun close() {
        open = false
        socket.close()
    }

    companion object {
        private fun head(status: String, headers: String): ByteArray = "HTTP/1.1 $status\r\n${headers}Connection: close\r\n\r\n".toByteArray()

        /** 200 with the body's length declared. */
        fun ok(body: ByteArray): ByteArray = head("200 OK", "Content-Length: ${body.size}\r\n") + body

        /** 200 with no length declared: the body ends when the connection closes. */
        fun unsized(body: ByteArray): ByteArray = head("200 OK", "") + body

        /** 200 sent in one chunk. */
        fun chunked(body: ByteArray): ByteArray =
            head("200 OK", "Transfer-Encoding: chunked\r\n") + "${Integer.toHexString(body.size)}\r\n".toByteArray() + body + "\r\n0\r\n\r\n".toByteArray()

        /** A redirect of [code] to [location]. */
        fun redirect(code: Int, location: String): ByteArray = head("$code Redirect", "Location: $location\r\nContent-Length: 0\r\n")

        /** A bare status, no body. */
        fun status(code: Int, reason: String): ByteArray = head("$code $reason", "Content-Length: 0\r\n")

        /** A port on the loopback that nothing listens on. */
        fun closedPort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }
}
