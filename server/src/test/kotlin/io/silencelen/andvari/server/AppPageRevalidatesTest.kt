package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The web app's page is served for revalidation, never kept as it is: a browser asks the server for it again at every
 * load (a `304` when it did not change), so a fixed build reaches every browser at its next load, and the integrity
 * values the page names for the app's files are always the server's current ones. The page and the app's files are
 * served byte for byte as built, so those values match. The hashed files may stay long-cached because the page checks
 * them (app-files-integrity tests on the web side).
 */
class AppPageRevalidatesTest {
    /** The `Cache-Control` directives of [r], lower case, by name. */
    private fun directives(r: HttpResponse): Set<String> =
        r.headers.getAll(HttpHeaders.CacheControl).orEmpty().flatMap { it.split(',') }.map { it.trim().substringBefore('=').lowercase() }.filter { it.isNotEmpty() }.toSet()

    /** The `max-age` and `s-maxage` values of [r] in seconds (0 when absent). */
    private fun ages(r: HttpResponse): List<Long> =
        r.headers.getAll(HttpHeaders.CacheControl).orEmpty().flatMap { it.split(',') }.map { it.trim().lowercase() }
            .filter { it.startsWith("max-age=") || it.startsWith("s-maxage=") }.map { it.substringAfter('=').trim().toLongOrNull() ?: Long.MAX_VALUE }

    private fun sha384(b: ByteArray): String = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-384").digest(b))

    /** A built web app: a page that names its module entry with its integrity, and that entry. */
    private fun builtWeb(): Pair<File, ByteArray> {
        val web = File(TestKit.tempDir(), "web").also { it.mkdirs() }
        File(web, "assets").mkdirs()
        val entry = "console.log(\"app\")".encodeToByteArray()
        File(web, "assets/index.abcd.js").writeBytes(entry)
        File(web, "index.html").writeText(
            "<!doctype html><title>andvari</title>" +
                "<script type=\"module\" crossorigin src=\"/assets/index.abcd.js\" integrity=\"sha384-${sha384(entry)}\"></script>",
        )
        return web to entry
    }

    private suspend fun HttpClient.page(path: String) = request(path)

    @Test
    fun thePage_isRevalidatedAtEveryLoad_neverKeptAsItIs() = testApplication {
        val (web, _) = builtWeb()
        val s = TestKit.services(TestKit.config(webDir = web.path))
        application { andvariModule(s) }
        val wrong = ArrayList<String>()
        for (p in listOf("/", "/index.html", "/vault/some/deep/link")) {
            val r = client.page(p)
            assertEquals(200, r.status.value, p)
            val d = directives(r)
            if ("no-cache" !in d && "no-store" !in d) wrong += "$p: Cache-Control ${r.headers.getAll(HttpHeaders.CacheControl)} lets a browser use it without asking"
            if ("immutable" in d) wrong += "$p: immutable"
            if ("no-cache" !in d && "no-store" !in d && ages(r).any { it > 0 }) wrong += "$p: kept for ${ages(r)} seconds"
        }
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
    }

    @Test
    fun aRevalidatedPage_thatDidNotChange_isA304() = testApplication {
        val (web, _) = builtWeb()
        val s = TestKit.services(TestKit.config(webDir = web.path))
        application { andvariModule(s) }
        val first = client.page("/index.html")
        val stamp = first.headers[HttpHeaders.LastModified]
        val tag = first.headers[HttpHeaders.ETag]
        assertTrue(stamp != null || tag != null, "the page carries a validator: ${first.headers}")
        val again = client.request("/index.html") {
            if (tag != null) header(HttpHeaders.IfNoneMatch, tag) else header(HttpHeaders.IfModifiedSince, stamp!!)
        }
        assertEquals(304, again.status.value)
    }

    @Test
    fun thePageAndTheAppsFiles_areServedByteForByteAsBuilt() = testApplication {
        val (web, entry) = builtWeb()
        val s = TestKit.services(TestKit.config(webDir = web.path))
        application { andvariModule(s) }
        val page = client.page("/index.html")
        assertContentEquals(File(web, "index.html").readBytes(), page.bodyAsBytes(), "the page, its integrity values with it")
        val root = client.page("/")
        assertContentEquals(File(web, "index.html").readBytes(), root.bodyAsBytes(), "the page at the root")
        val js = client.page("/assets/index.abcd.js")
        assertEquals(200, js.status.value)
        assertContentEquals(entry, js.bodyAsBytes(), "the app file the page names")
        assertNotNull(js.headers[HttpHeaders.CacheControl], "a hashed file keeps its rule")
    }
}
