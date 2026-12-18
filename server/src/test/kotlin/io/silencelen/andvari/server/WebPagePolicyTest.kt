package io.silencelen.andvari.server

import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The web app's page allows styles from its own origin only: style-src is 'self', with no 'unsafe-inline'. The boot
 * shell's first-paint CSS is a same-origin file, /boot-shell.css, so the page needs no inline style, and a style
 * block or style attribute that reaches the page is not applied by the browser. The whole policy is pinned, so a
 * change to any other part of it shows here too.
 */
class WebPagePolicyTest {
    private val policy = "default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; connect-src 'self'; " +
        "img-src 'self' data:; base-uri 'none'; frame-ancestors 'none'; object-src 'none'; form-action 'none'"

    @Test
    fun theWebAppsPage_allowsStylesFromItsOwnOriginOnly() = testApplication {
        val dir = TestKit.tempDir()
        val web = File(dir, "web").also { it.mkdirs() }
        File(web, "index.html").writeText("<!doctype html><title>andvari</title><link rel=\"stylesheet\" href=\"/boot-shell.css\" />")
        File(web, "boot-shell.css").writeText("html { background: #14120e; }")
        val s = TestKit.services(TestKit.config(dir = dir, webDir = web.path))
        application { andvariModule(s) }
        val c = createClient { followRedirects = false }
        for (path in listOf("/", "/vault/some/deep/link")) {
            val page = c.get(path)
            assertEquals(200, page.status.value, path)
            assertTrue(page.headers[HttpHeaders.ContentType]!!.startsWith("text/html"), path)
            val csp = page.headers["Content-Security-Policy"]
            assertEquals(policy, csp, "$path: the web app's whole policy")
            val styles = csp!!.split(";").map { it.trim() }.filter { it.startsWith("style-src") }
            assertEquals(listOf("style-src 'self'"), styles, "$path: styles from the page's own origin only")
        }
        // The stylesheet the page links is served from the top of the web folder, as CSS, under the same policy.
        val css = c.get("/boot-shell.css")
        assertEquals(200, css.status.value)
        assertTrue(css.headers[HttpHeaders.ContentType]!!.startsWith("text/css"), css.headers[HttpHeaders.ContentType])
        assertEquals(policy, css.headers["Content-Security-Policy"])
    }
}
