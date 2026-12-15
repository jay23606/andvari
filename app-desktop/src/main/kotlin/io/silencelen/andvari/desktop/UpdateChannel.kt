package io.silencelen.andvari.desktop

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.client.UpdateChannelRules
import java.net.URI

/**
 * Where the update check asks for the signed update list: the andvari server the person attaches to sets the update
 * channel for the desktop, and the default is the GitHub releases.
 *
 * Whatever the source, the list is verified against the key this build pins ([io.silencelen.andvari.core.client.UpdateVerify])
 * before anything is read from it, with the rollback floor: a source can withhold an update, it cannot forge one.
 */
sealed class UpdateSource {
    /** The signed list; its detached signature is at [signatureUrl]. */
    abstract val manifestUrl: String

    val signatureUrl: String get() = "$manifestUrl.sig"

    /** How About names the source. The banner never names a source: it names the list's own address ([UpdateChannel.bannerAddress]). */
    abstract val shown: String

    /** The server the person attached, at the routes it serves today. */
    data class Server(val origin: String) : UpdateSource() {
        override val manifestUrl: String get() = "$origin/downloads/manifest.json"
        override val shown: String get() = origin
    }

    /** The andvari repository's latest GitHub release, the default channel. */
    data object GitHubReleases : UpdateSource() {
        override val manifestUrl: String get() = UpdateChannel.GITHUB_MANIFEST_URL
        override val shown: String get() = UpdateChannel.GITHUB_RELEASES_PAGE
    }
}

/** The update banner's words (a marked placeholder): the version and where to download it ([UpdateCheck.Available.downloadUrl]). */
fun updateBanner(a: UpdateCheck.Available): io.silencelen.andvari.desktop.trust.UiText =
    io.silencelen.andvari.desktop.trust.UiText.ph(io.silencelen.andvari.desktop.trust.Placeholder.UPDATE_AVAILABLE_BANNER, a.version, a.downloadUrl)

/**
 * The server this computer is attached to is one it holds an
 * account on, a kept or open session: the lock screen, the open vault, or the journey of an account its server signed
 * out ([AppSnapshot.keptSignedOut]). A server only on show (an invite link opened, an address typed, a Trust Gate not yet
 * answered) is not attached, and before there is an account nothing is asked of anyone.
 */
fun attachedOrigin(s: AppSnapshot?): String? = when (s?.phase) {
    AppPhase.LOCKED, AppPhase.UNLOCKED -> s.locked?.prompt?.instance?.origin ?: s.instance?.label?.origin
    AppPhase.ENTRY -> s.keptSignedOut?.instance?.origin
    else -> null
}

/**
 * What a check leaves behind: only a verified list ratchets the rollback floor (signed updates §D#5) and is recorded
 * as the last check, with its source.
 */
internal fun recordUpdateReport(prefs: DesktopSessionStore, r: UpdateReport) {
    if (!r.verified) return
    r.seq?.let { if (it > prefs.lastAcceptedSeq) prefs.lastAcceptedSeq = it }
    r.from?.let { prefs.recordUpdateCheck(r.atMs, it.shown, r.signedAt) }
}

/**
 * The desktop's face of the update rules it shares with the phone ([UpdateChannelRules], in the shared code): the same
 * names as before, each one the shared rule.
 */
object UpdateChannel {
    /**
     * The one switch: whether GitHub may be asked before any server is chosen. Off: before a server is attached,
     * nothing is asked (whether GitHub may be asked from first launch is still open).
     */
    const val ASK_GITHUB_BEFORE_A_SERVER: Boolean = UpdateChannelRules.ASK_GITHUB_BEFORE_A_SERVER

    const val GITHUB_REPOSITORY = UpdateChannelRules.GITHUB_REPOSITORY

    /**
     * GitHub's address for an asset of the latest release (`/releases/latest/download/<name>`): it answers with a
     * redirect to the asset's storage. "Latest" is the newest release that is neither a draft nor a pre-release.
     */
    const val GITHUB_MANIFEST_URL = UpdateChannelRules.GITHUB_MANIFEST_URL

    const val GITHUB_RELEASES_PAGE = UpdateChannelRules.GITHUB_RELEASES_PAGE

    /** The pre-cut-over address. It is never asked, as a source or as a redirect's target. */
    const val RETIRED_HOST = UpdateChannelRules.RETIRED_HOST

    /**
     * The sources, in the order they are asked: the attached server (unless it is the retired address or not an
     * http(s) origin), then GitHub. With no server attached: nothing, unless [askGitHubBeforeAServer].
     */
    fun sources(attachedOrigin: String?, askGitHubBeforeAServer: Boolean = ASK_GITHUB_BEFORE_A_SERVER): List<UpdateSource> {
        if (attachedOrigin == null) return if (askGitHubBeforeAServer) listOf(UpdateSource.GitHubReleases) else emptyList()
        return listOfNotNull(serverOrigin(attachedOrigin)?.let { UpdateSource.Server(it) }, UpdateSource.GitHubReleases)
    }

    /** [origin] as a source's base (no trailing slash), or null when it may not be asked. */
    internal fun serverOrigin(origin: String): String? = UpdateChannelRules.serverOrigin(origin)

    /**
     * Whether a request may go to [uri]: https, or http to the attached server's own origin when that is http (the
     * list is verified either way); never the retired host or a name under it.
     */
    fun mayAsk(uri: URI): Boolean = UpdateChannelRules.mayAsk(uri)

    /**
     * GitHub's own hosts a release asset's address redirects to (`/releases/latest/download/…` answers with the asset's
     * storage). Nothing else is followed from GitHub.
     */
    val GITHUB_ASSET_HOSTS: Set<String> get() = UpdateChannelRules.GITHUB_ASSET_HOSTS

    /**
     * The update fetch follows no redirect to another host. A source's request that
     * started at [start] may be redirected only to the same host; one that started at github.com, only within GitHub's
     * own asset hosts ([GITHUB_ASSET_HOSTS]), which its latest-release address needs. So an attached server cannot make
     * this computer ask an address of its choosing.
     */
    fun mayRedirect(start: URI, to: URI): Boolean = UpdateChannelRules.mayRedirect(start, to)

    /** The publisher's hosts a download may be named on: the project's GitHub releases, and `andvaripass.com`. */
    const val PUBLISHER_HOST = UpdateChannelRules.PUBLISHER_HOST

    /**
     * The banner's address. It is the download address the **signed list itself** carries
     * for this platform, only when that is an absolute https address with no user name or port of its own, on the
     * publisher's hosts: the project's GitHub releases (`https://github.com/silencelen/andvari/releases/…`) or
     * `andvaripass.com`. Anything else, a relative address included (which would read as the relaying server's own),
     * gives the project's GitHub releases page. Never an address made from the relaying server's origin.
     */
    fun bannerAddress(listUrl: String?): String = UpdateChannelRules.bannerAddress(listUrl)
}
