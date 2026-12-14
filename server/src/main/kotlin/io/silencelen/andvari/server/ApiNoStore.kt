package io.silencelen.andvari.server

import io.ktor.http.HttpHeaders
import io.ktor.http.decodeURLPart
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.request.path

/** The first segment of every API path; the web app's files, health, metrics, robots and downloads have another. */
private const val API_SEGMENT = "api"

/**
 * Whether [path] is under the API, read as routing reads it: empty segments skipped and the first one decoded. So
 * `//api/...` (a client whose base address ends in a slash) and `/%61pi/...`, which routing serves as `/api/...`, count
 * too; `/apifoo` and a path that cannot be decoded do not.
 */
internal fun isApiPath(path: String): Boolean {
    val first = path.split('/').firstOrNull { it.isNotEmpty() } ?: return false
    return runCatching { first.decodeURLPart() }.getOrNull() == API_SEGMENT
}

/**
 * The one rule for API answers: before any route, body cap or refusal runs, every call under `/api/` is marked
 * `Cache-Control: no-store`, so neither the browser nor a proxy keeps a copy of a success, a refusal, a limit's answer
 * or a 404. An API answer can carry the account's wrapped keys, its encrypted vault data or the number of the last
 * restore jump, and a kept copy would outlive the sign-out on a shared computer. Other paths are left as they are.
 */
internal fun Application.installApiNoStore() {
    intercept(ApplicationCallPipeline.Plugins) {
        if (isApiPath(context.request.path())) {
            context.response.headers.append(HttpHeaders.CacheControl, "no-store", false)
        }
    }
}

/**
 * Tells the browser that made this call to empty its HTTP cache for this origin (`Clear-Site-Data: "cache"`), for
 * answers it kept before every API answer was no-store. Only the cache: local storage and IndexedDB hold the server's
 * pin, the self-identity records and the device record, which outlive a sign-out on purpose, and on a shared browser
 * the other accounts' offline copies. Sent by the sign-out and the account deletion, on success only.
 */
internal fun ApplicationCall.clearBrowserCache() {
    response.headers.append("Clear-Site-Data", "\"cache\"", false)
}
