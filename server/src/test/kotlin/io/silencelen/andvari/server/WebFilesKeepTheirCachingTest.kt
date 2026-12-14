package io.silencelen.andvari.server

import io.ktor.client.request.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Control, green before and after the change for API answers. That change covers `/api/` only: the web app's own
 * files keep the caching rules the static route gives them (which only the web change may move, and then the seam
 * follows the constants), and the health check, metrics, robots, the self-hosting page and the downloads keep no
 * `Cache-Control` of their own, as today.
 */
class WebFilesKeepTheirCachingTest {
    @Test
    fun theWebAppsFiles_keepTheStaticRoutesRules() = testApplication {
        val w = noStoreWorld()
        val c = w.c
        val wrong = ArrayList<String>()
        fun check(what: String, got: List<String>?, want: List<String>?) {
            if (got != want) wrong += "$what: Cache-Control $got, expected $want"
        }
        for (p in listOf("/", "/index.html", "/vault/some/deep/link", "/theme-boot.js")) {
            val r = c.request(p)
            assertEquals(200, r.status.value, p)
            check(p, r.headers.getAll(HttpHeaders.CacheControl), listOf(NoStoreSeam.pageCache))
        }
        val asset = c.request("/assets/index.abcd.js")
        assertEquals(200, asset.status.value)
        check("a hashed file", asset.headers.getAll(HttpHeaders.CacheControl), listOf(NoStoreSeam.hashedFileCache))
        val missing = c.request("/assets/missing.abcd.js")
        assertEquals(404, missing.status.value)
        check("a missing hashed file", missing.headers.getAll(HttpHeaders.CacheControl), listOf(NoStoreSeam.missingFileCache))
        // HEAD answers as GET does (spec 03, below the index): the same rule.
        val head = c.request("/index.html") { method = HttpMethod.Head }
        check("HEAD of the page", head.headers.getAll(HttpHeaders.CacheControl), listOf(NoStoreSeam.pageCache))
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
    }

    @Test
    fun theHealthCheckAndTheOtherRootRoutes_areUnchanged() = testApplication {
        val w = noStoreWorld()
        val c = w.c
        val wrong = ArrayList<String>()
        for (p in listOf("/healthz", "/metrics", "/robots.txt", "/selfhost", "/downloads/manifest.json")) {
            val r = c.request(p)
            if (r.status.value != 200) wrong += "$p answered ${r.status.value}"
            val cc = r.headers.getAll(HttpHeaders.CacheControl)
            if (cc != null) wrong += "$p: Cache-Control $cc, expected none"
            if (NoStoreWorld.clearSiteTypes(r).isNotEmpty()) wrong += "$p: ${NoStoreSeam.CLEAR_SITE_DATA} ${NoStoreWorld.clearSiteTypes(r)}"
        }
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
    }
}
