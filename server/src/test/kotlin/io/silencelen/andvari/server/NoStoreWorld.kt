package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.PathSegmentParameterRouteSelector
import io.ktor.server.routing.PathSegmentTailcardRouteSelector
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.getAllRoutes
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import java.io.File

/** One route the server answers under `/api/`, as its routing tree holds it: the method and the path with its `{names}`. */
data class ApiLeaf(val method: String, val path: String) {
    override fun toString(): String = "$method $path"
}

/**
 * One server for one test, with the web app's files and a downloads folder in place, and an HIBP relay over a scripted
 * upstream (no test reaches the real HIBP). [root] is the server's own routing tree, read after the module installed
 * it: the walk over `/api/` reads the routes from there, so a route added later in any way is walked too.
 */
class NoStoreWorld(val s: Services, val c: HttpClient, private val root: RoutingNode, val web: File) {
    /** Every route under `/api/` the routing tree answers, each once, in the tree's order. */
    fun apiLeaves(): List<ApiLeaf> = root.getAllRoutes().mapNotNull { leaf ->
        var method: String? = null
        val segments = ArrayList<String>()
        var n: RoutingNode? = leaf
        while (n != null) {
            when (val sel = n.selector) {
                is HttpMethodRouteSelector -> if (method == null) method = sel.method.value
                is PathSegmentConstantRouteSelector -> segments += sel.value
                is PathSegmentParameterRouteSelector -> segments += "{${sel.name}}"
                is PathSegmentTailcardRouteSelector -> segments += "{${sel.name}...}"
                else -> {}
            }
            n = n.parent
        }
        val path = "/" + segments.reversed().joinToString("/")
        if (method == null || !path.startsWith("/api/")) null else ApiLeaf(method, path)
    }.distinct()

    companion object {
        /** A name in a path, filled: a range prefix for the HIBP relay, a path under `/api/` no route owns, else an id. */
        fun pathOf(leaf: ApiLeaf): String =
            leaf.path.replace("{prefix}", "ABCDE")
                .replace(Regex("\\{[A-Za-z]+\\.\\.\\.\\}"), "v1/nothing-here")
                .replace(Regex("\\{[A-Za-z]+\\}")) { uuid() }

        /** The `Cache-Control` directives of [r], lower case, by name (`max-age=0` reads `max-age`), every value of the header. */
        fun cacheDirectives(r: HttpResponse): Set<String> =
            r.headers.getAll(HttpHeaders.CacheControl).orEmpty()
                .flatMap { it.split(',') }
                .map { it.trim().substringBefore('=').lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()

        /** The types named by every [NoStoreSeam.CLEAR_SITE_DATA] value of [r], as sent (quoted). Empty when there is none. */
        fun clearSiteTypes(r: HttpResponse): Set<String> =
            r.headers.getAll(NoStoreSeam.CLEAR_SITE_DATA).orEmpty()
                .flatMap { it.split(',') }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()

        /** One line naming an answer for a failure list: method, path, status and the start of its body. */
        suspend fun line(what: String, r: HttpResponse): String =
            "$what answered ${r.status.value} ${r.bodyAsText().take(80).replace('\n', ' ')}; Cache-Control=${r.headers.getAll(HttpHeaders.CacheControl)}"
    }
}

/**
 * Set up [NoStoreWorld] on this test application: the web app's page, a hashed file and a public file; a downloads
 * folder with the update list; the scripted HIBP upstream. The application is started before the walk.
 */
suspend fun ApplicationTestBuilder.noStoreWorld(): NoStoreWorld {
    val dir = TestKit.tempDir()
    val web = File(dir, "web").also { it.mkdirs() }
    File(web, "index.html").writeText("<!doctype html><title>andvari</title>")
    File(web, "theme-boot.js").writeText("void 0;")
    File(web, "assets").mkdirs()
    File(web, "assets/index.abcd.js").writeText("console.log(1)")
    val dl = File(dir, "dl").also { it.mkdirs() }
    File(dl, "manifest.json").writeText("""{"v":1}""")
    val s = TestKit.services(TestKit.config(dir = dir, webDir = web.path, downloadsDir = dl.path))
    s.hibp = HibpRelay(HttpClient(MockEngine { respond("0:1") }), timeoutMs = 2_000)
    var root: RoutingNode? = null
    application {
        andvariModule(s)
        root = routing { }
    }
    startApplication()
    return NoStoreWorld(s, client, root ?: error("the module installed no routing"), web)
}
