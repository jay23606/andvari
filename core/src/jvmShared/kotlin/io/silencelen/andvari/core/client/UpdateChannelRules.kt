package io.silencelen.andvari.core.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.time.Duration
import java.time.Instant

/**
 * The signed download list the release publishes (`manifest.json`), as the phone reads it once [UpdateVerify] has
 * accepted its exact bytes. It is never read before that. `seq` is the rollback counter and `signedAt` the signing time
 * the freshness rule reads; both default so that the decode is total, and a genuine list carries both.
 */
@Serializable
data class UpdateList(
    val windows: UpdateListEntry? = null,
    val linux: UpdateListEntry? = null,
    val linuxArch: UpdateListEntry? = null,
    val android: UpdateListEntry? = null,
    val seq: Long = 0,
    val signedAt: String = "",
)

/**
 * One platform's entry of the list. `version` is what an app compares itself against, and `url` is where its notice may
 * point (only through [UpdateChannelRules.bannerAddress]). No app downloads the package itself, so the platform's own
 * signature check on install stays the guard of the package.
 */
@Serializable
data class UpdateListEntry(val version: String = "", val url: String = "", val sha256: String = "")

/**
 * The rules of the update check that the desktop and the phone share: where the signed list is asked, which addresses a
 * request and a redirect may reach, where a notice may point, how versions compare and when a verified list is too old
 * to prove the channel fresh. Whatever the source, the list is verified with [UpdateVerify] over its exact bytes before
 * anything is read from it, with the rollback floor: a source can withhold an update, it cannot forge one.
 */
object UpdateChannelRules {
    /**
     * The one switch: whether GitHub may be asked before any server is chosen. Off: before a server is attached,
     * nothing is asked.
     */
    const val ASK_GITHUB_BEFORE_A_SERVER: Boolean = false

    const val GITHUB_REPOSITORY = "silencelen/andvari"

    /**
     * GitHub's address for an asset of the latest release (`/releases/latest/download/<name>`): it answers with a
     * redirect to the asset's storage. "Latest" is the newest release that is neither a draft nor a pre-release.
     */
    const val GITHUB_MANIFEST_URL = "https://github.com/$GITHUB_REPOSITORY/releases/latest/download/manifest.json"

    const val GITHUB_RELEASES_PAGE = "https://github.com/$GITHUB_REPOSITORY/releases/latest"

    /** The pre-cut-over address. It is never asked, as a source or as a redirect's target. */
    const val RETIRED_HOST = "andvari.monahanhosting.com"

    /** The signed list is a few KiB; 256 KiB leaves room for growth and still cannot exhaust a heap. */
    const val MANIFEST_MAX_BYTES = 256 * 1024

    /** The detached signature is 64 bytes, that is 86 base64url characters and a newline. */
    const val SIGNATURE_MAX_BYTES = 1024

    /** A verified list signed longer ago than this cannot prove that the channel is fresh. */
    const val STALE_AFTER_DAYS = 45L

    private val json = Json { ignoreUnknownKeys = true }

    /** The list's address on a server whose origin is [origin] (no trailing slash). */
    fun serverManifestUrl(origin: String): String = "$origin/downloads/manifest.json"

    /** The detached signature beside the list at [manifestUrl]. */
    fun signatureUrl(manifestUrl: String): String = "$manifestUrl.sig"

    /**
     * The lists' addresses, in the order they are asked: the attached server's (unless it is the retired address or not
     * an http(s) origin), then GitHub's. With no server attached: none, unless [askGitHubBeforeAServer].
     */
    fun manifestUrls(attachedOrigin: String?, askGitHubBeforeAServer: Boolean = ASK_GITHUB_BEFORE_A_SERVER): List<String> {
        if (attachedOrigin == null) return if (askGitHubBeforeAServer) listOf(GITHUB_MANIFEST_URL) else emptyList()
        return listOfNotNull(serverOrigin(attachedOrigin)?.let(::serverManifestUrl), GITHUB_MANIFEST_URL)
    }

    /** [origin] as a source's base (no trailing slash), or null when it may not be asked. */
    fun serverOrigin(origin: String): String? {
        val o = origin.trim().trimEnd('/')
        val uri = runCatching { URI(o) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("https", "http")) return null
        if (uri.rawUserInfo != null || uri.host.isNullOrEmpty()) return null
        // An origin only: a path, query or fragment would make the list's address another
        // than the server's own two files.
        if (!uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null) return null
        if (!mayAsk(uri)) return null
        return o
    }

    /**
     * Whether a request may go to [uri]: https, or http to the attached server's own origin when that is http (the
     * list is verified either way); never the retired host or a name under it.
     */
    fun mayAsk(uri: URI): Boolean {
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host == RETIRED_HOST || host.endsWith(".$RETIRED_HOST")) return false
        return uri.scheme?.lowercase() in setOf("https", "http")
    }

    /**
     * GitHub's own hosts a release asset's address redirects to (`/releases/latest/download/…` answers with the asset's
     * storage). Nothing else is followed from GitHub.
     */
    val GITHUB_ASSET_HOSTS: Set<String> = setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")

    /**
     * The update fetch follows no redirect to another host. A source's request that started at [start] may be
     * redirected only to the same host at the same port; one that started at github.com, only within GitHub's own asset
     * hosts ([GITHUB_ASSET_HOSTS]), which its latest-release address needs. So an attached server cannot make a device
     * ask an address of its choosing.
     */
    fun mayRedirect(start: URI, to: URI): Boolean {
        val from = start.host?.lowercase()?.trimEnd('.') ?: return false
        val host = to.host?.lowercase()?.trimEnd('.') ?: return false
        // The same host at the same port (another port of the same name is another service).
        if (host == from) return portOf(start) == portOf(to)
        return from == "github.com" && host in GITHUB_ASSET_HOSTS && portOf(to) == 443
    }

    private fun portOf(u: URI): Int = if (u.port != -1) u.port else if (u.scheme.equals("http", ignoreCase = true)) 80 else 443

    /** The publisher's hosts a download may be named on: the project's GitHub releases, and `andvaripass.com`. */
    const val PUBLISHER_HOST = "andvaripass.com"

    /**
     * The notice's address. It is the download address the **signed list itself** carries for the platform, only when
     * that is an absolute https address with no user name or port of its own, on the publisher's hosts: the project's
     * GitHub releases or `andvaripass.com`. Anything else, a relative address included (which would read as the relaying
     * server's own), gives the project's GitHub releases page. Never an address made from the relaying server's origin.
     */
    fun bannerAddress(listUrl: String?): String {
        val uri = listUrl?.trim()?.let { runCatching { URI(it) }.getOrNull() } ?: return GITHUB_RELEASES_PAGE
        val host = uri.host?.lowercase() ?: return GITHUB_RELEASES_PAGE
        // A browser resolves dot segments (`/releases/../../another/repo`), plain or percent-encoded, and an
        // encoded slash; none passes, so the path checked is the path opened.
        val path = uri.rawPath.orEmpty()
        if (uri.normalize().rawPath != path || path.contains("%2e", ignoreCase = true) || path.contains("%2f", ignoreCase = true) || path.contains("%5c", ignoreCase = true)) {
            return GITHUB_RELEASES_PAGE
        }
        val ok = uri.isAbsolute && uri.scheme.equals("https", ignoreCase = true) && uri.rawUserInfo == null && uri.port == -1 &&
            (host == PUBLISHER_HOST || (host == "github.com" && (uri.rawPath ?: "").startsWith("/$GITHUB_REPOSITORY/releases/")))
        return if (ok) uri.toString() else GITHUB_RELEASES_PAGE
    }

    /**
     * The list read from bytes [UpdateVerify] has accepted; null when they are not a list of this shape (an entry or a
     * seq of another type included). Fields this app does not know are ignored: a list may gain fields.
     */
    fun readList(verified: ByteArray): UpdateList? = try {
        json.decodeFromString(UpdateList.serializer(), verified.decodeToString())
    } catch (_: Exception) {
        null
    }

    /**
     * True when [signedAt] is missing or unreadable, or older than [STALE_AFTER_DAYS] before [now]: a verified but old
     * list is safe to be quietly suspicious about, never loud.
     */
    fun isStale(signedAt: String, now: Instant = Instant.now()): Boolean = try {
        Instant.parse(signedAt).isBefore(now.minus(Duration.ofDays(STALE_AFTER_DAYS)))
    } catch (_: Exception) {
        true
    }

    /** Versions compared number by number (a part that is not a number counts as 0; a `-suffix` is left out). */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
}
