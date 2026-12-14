package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.client.autofill.UriMatch

/**
 * The kind of a site a fill request names, as the system hands it to an AutoFill extension (Apple's
 * `ASCredentialServiceIdentifier.IdentifierType`): [DOMAIN] (a domain, from an app's verified associated domains),
 * [URL] (a full web address, from Safari) and [APP] (an App ID, `TEAMID.bundle.id`).
 */
enum class FillSiteKind { DOMAIN, URL, APP }

/**
 * One site a fill request names: its [kind] and its [value], exactly as the system gave them. An [FillSiteKind.APP]
 * value names an app and never a web site, whatever its labels look like: a team id is a valid DNS label and a bundle id
 * often ends in a real top-level domain, so `ABCDE12345.com.acme.bank` read as a host would land under `acme.bank`. Core
 * reads only a [FillSiteKind.DOMAIN] or [FillSiteKind.URL] value as a web address ([web]).
 */
class FillSite(val kind: FillSiteKind, val value: String) {
    /** The value core's host rules may read: a domain or a web address; null for an App ID. */
    internal val web: String? get() = value.takeIf { kind != FillSiteKind.APP }

    override fun toString(): String = "$kind $value"

    companion object {
        /** A site the system named by a domain. */
        fun domain(value: String): FillSite = FillSite(FillSiteKind.DOMAIN, value)

        /** A site the system named by a full web address. */
        fun url(value: String): FillSite = FillSite(FillSiteKind.URL, value)

        /** An app the system named by its App ID: never a web site. */
        fun app(value: String): FillSite = FillSite(FillSiteKind.APP, value)

        /** The values of [sites] core's host rules may read, in order: every domain and web address, no App ID. */
        internal fun webValues(sites: List<FillSite>): List<String> = sites.mapNotNull { it.web }

        /**
         * The site a request of [sites] names, as a confirm shows it: core's host form (the A-label, `www.` taken off)
         * of its first domain or web address; null when it names none (only App IDs, or nothing). A plain-http web
         * address keeps its scheme (`http://example.com`): a login saved for the secure site of the same host is not for
         * that page, and the confirm must not name one host twice as if they were two sites.
         */
        internal fun requestSite(sites: List<FillSite>): String? = sites.firstNotNullOfOrNull { s ->
            val web = s.web ?: return@firstNotNullOfOrNull null
            val host = UriMatch.normalizeHost(web) ?: return@firstNotNullOfOrNull null
            if (!web.trim().startsWith("http://", ignoreCase = true)) return@firstNotNullOfOrNull host
            // An IPv6 literal is written in brackets wherever a scheme stands before it, as in an address.
            if (host.contains(':')) "http://[$host]" else "http://$host"
        }
    }
}

/**
 * The confirm the extension's list shows before it releases a login that is not for the request's web site
 * ([FillPick.ask]), drawn from keys of the shared copy only: [title], then [line] with [values] filling its slots in
 * order, then the control that fills ([fill]) and the one that does not ([cancel]). It carries no words.
 */
class FillPickAsk internal constructor(
    val title: CopyKey,
    val line: CopyKey,
    val values: List<String>,
    val fill: CopyKey,
    val cancel: CopyKey,
) {
    override fun toString(): String = "FillPickAsk(${title.name}, ${line.name}, $values, ${fill.name}, ${cancel.name})"
}

/**
 * What a tap on a row of the extension's list leads to ([ExtensionFill.pick]). [offered] false: nothing is released
 * for that row (the fill is not open, or the row is not a login it holds). Otherwise [ask] is the confirm to show first,
 * or null when the login is for one of the request's web sites and the tap alone releases it.
 */
class FillPick internal constructor(val offered: Boolean, val ask: FillPickAsk?) {
    override fun toString(): String = when {
        !offered -> "FillPick(not offered)"
        ask == null -> "FillPick(one tap)"
        else -> "FillPick($ask)"
    }
}

/** The answer for a row that releases nothing. */
internal val FILL_NOT_OFFERED: FillPick = FillPick(false, null)

/** The answer for a login of the request's site: the tap alone releases it. */
internal val FILL_ONE_TAP: FillPick = FillPick(true, null)

/**
 * What the list's gated release gives ([ExtensionFill.release]): the login's [username] and [secret], which is its
 * password, or its current one-time code when a code was asked for.
 */
class FillRelease internal constructor(val username: String, val secret: String) {
    override fun toString(): String = "FillRelease(not shown)"
}
