package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.Answer
import io.silencelen.andvari.app.update.UpdateLists.LIST_CAP
import io.silencelen.andvari.app.update.UpdateLists.SIG_CAP
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The fetch the app's check uses, against a raw HTTP server on a loopback socket. A file is read only within its cap
 * (a declared length over it, a chunked body over it and a body of no declared length over it are each Refused, never
 * read whole). A redirect is followed only to the same host and port; to another host or another port it is Refused,
 * and nothing is asked there. The request is a plain GET that carries nothing of the vault or the account: no
 * credentials, no cookie, no header of the app's own, no body. A 404 or a 500 is Missing; a closed port and a server
 * that never answers are Failed, the latter within the desktop's timeouts.
 */
class UpdateFetchTest {
    private val list = "{\"seq\":1}".toByteArray()
    private val big = ByteArray(2000) { 'x'.code.toByte() }

    @Test
    fun aBodyWithinItsCapIsReadAndOneOverItIsRefused() {
        LoopServer { path, _ ->
            when (path) {
                "/list" -> LoopServer.ok(list)
                "/exact" -> LoopServer.ok(ByteArray(SIG_CAP) { 'y'.code.toByte() })
                "/declared" -> LoopServer.ok(big)
                "/chunked" -> LoopServer.chunked(big)
                "/unsized" -> LoopServer.unsized(big)
                else -> LoopServer.status(404, "Not Found")
            }
        }.use { s ->
            val got = AndroidUpdatesSeam.fetchFile("${s.base}/list", LIST_CAP)
            assertContentEquals(list, assertIs<Answer.Body>(got, "a list within its cap is read: $got").bytes, "and read whole, byte for byte")
            assertEquals(SIG_CAP, assertIs<Answer.Body>(AndroidUpdatesSeam.fetchFile("${s.base}/exact", SIG_CAP), "a body exactly at its cap is read").bytes.size)
            for (path in listOf("/declared", "/chunked", "/unsized")) {
                assertEquals(Answer.Refused, AndroidUpdatesSeam.fetchFile("${s.base}$path", SIG_CAP), "$path: a body of 2000 bytes under a cap of $SIG_CAP is Refused")
            }
        }
    }

    @Test
    fun aRedirectIsFollowedOnlyToTheSameHostAndPort() {
        LoopServer { _, _ -> LoopServer.ok(list) }.use { elsewhere ->
            LoopServer { path, me ->
                when {
                    path == "/list" -> LoopServer.ok(list)
                    path == "/hop" -> LoopServer.redirect(302, "/list")
                    path.startsWith("/away-") -> LoopServer.redirect(path.removePrefix("/away-").toInt(), "http://localhost:${me.port}/landed")
                    path == "/port" -> LoopServer.redirect(302, "${elsewhere.base}/landed")
                    else -> LoopServer.status(404, "Not Found")
                }
            }.use { s ->
                val hop = AndroidUpdatesSeam.fetchFile("${s.base}/hop", LIST_CAP)
                assertContentEquals(list, assertIs<Answer.Body>(hop, "a redirect to the same host and port is followed: $hop").bytes)
                for (code in listOf(301, 302, 303, 307, 308)) {
                    assertEquals(Answer.Refused, AndroidUpdatesSeam.fetchFile("${s.base}/away-$code", LIST_CAP), "$code to another host name: Refused")
                }
                assertFalse("/landed" in s.paths, "nothing was asked where a refused redirect pointed: ${s.paths}")
                assertEquals(Answer.Refused, AndroidUpdatesSeam.fetchFile("${s.base}/port", LIST_CAP), "a redirect to another port of the same host: Refused")
                assertEquals(emptyList(), elsewhere.heads.toList(), "nothing was asked of the other port")
            }
        }
    }

    @Test
    fun aPlainGetIsAllItSendsAndNoAnswerIsFailed() {
        LoopServer { path, _ ->
            when (path) {
                "/list" -> LoopServer.ok(list)
                "/error" -> LoopServer.status(500, "Server Error")
                "/hang" -> null
                else -> LoopServer.status(404, "Not Found")
            }
        }.use { s ->
            AndroidUpdatesSeam.fetchFile("${s.base}/list", LIST_CAP)
            assertEquals(1, s.heads.size, "the fetch asked the server for the list, once: ${s.heads}")
            val head = s.heads.single()
            val lines = head.trimEnd().lines()
            assertEquals("GET /list HTTP/1.1", lines.first(), "a plain GET of the list")
            val names = lines.drop(1).map { it.substringBefore(':').trim().lowercase() }
            for (n in names) {
                assertFalse(n in setOf("authorization", "proxy-authorization", "cookie"), "the request carries no credentials or cookie: $head")
                assertFalse(n.startsWith("x-"), "the request carries no header of the app's own ($n): $head")
            }
            val length = lines.drop(1).firstOrNull { it.lowercase().startsWith("content-length:") }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
            assertTrue(length == 0L && "transfer-encoding" !in names, "the request has no body: $head")

            assertEquals(Answer.Missing, AndroidUpdatesSeam.fetchFile("${s.base}/none", LIST_CAP), "404: Missing")
            assertEquals(Answer.Missing, AndroidUpdatesSeam.fetchFile("${s.base}/error", LIST_CAP), "500: Missing")
            assertEquals(Answer.Failed, AndroidUpdatesSeam.fetchFile("http://127.0.0.1:${LoopServer.closedPort()}/list", LIST_CAP), "a closed port: Failed")

            var hung: Answer? = null
            val t = thread(isDaemon = true) { hung = AndroidUpdatesSeam.fetchFile("${s.base}/hang", LIST_CAP) }
            t.join(30_000)
            assertFalse(t.isAlive, "a server that never answers is given up on within 30 s (the desktop's timeouts are 4 s to connect, 8 s to answer)")
            assertEquals(Answer.Failed, hung, "a server that never answers: Failed")
        }
    }
}
