package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.FILL_NOT_OFFERED
import io.silencelen.andvari.core.app.FILL_ONE_TAP
import io.silencelen.andvari.core.app.FillCard
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillLogin
import io.silencelen.andvari.core.app.FillPick
import io.silencelen.andvari.core.app.FillPickAsk
import io.silencelen.andvari.core.app.FillSite
import io.silencelen.andvari.core.client.CardDisplay
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.FillTarget
import io.silencelen.andvari.core.client.autofill.Psl
import io.silencelen.andvari.core.client.autofill.PslResult
import io.silencelen.andvari.core.client.autofill.SavedUri
import io.silencelen.andvari.core.client.autofill.UriMatch

/**
 * The AutoFill answers over a working set of decrypted items, shared by the app's content ([ContentController]) and
 * the extension's snapshot reader ([FillSnapshotVault]), so both offer and match exactly alike (the old
 * `AutofillVault` rules). Which items are in the working set is the caller's rule.
 */
internal object FillRules {
    /**
     * The most addresses of one login a fill reads: the first ones, in the item's order. An item's writer may be a
     * hostile co-member, and every address costs a host normalization (IDNA, the public suffix list) on every fill
     * request; past this an address is never matched, offered or put into the system's identity store.
     */
    const val MAX_FILL_ADDRESSES = 100

    /**
     * The longest site a confirm names, which no site core accepts reaches, so none is ever cut: a host of at most
     * [UriMatch.MAX_HOST_OCTETS] octets, with `http://` and an IPv6 literal's brackets ([FillSite.requestSite]).
     */
    const val SITE_MAX_CHARS = UriMatch.MAX_HOST_OCTETS + 9

    /** The addresses of [login] a fill reads ([MAX_FILL_ADDRESSES]). */
    fun addresses(login: LoginData): List<String> = login.uris.take(MAX_FILL_ADDRESSES)

    /** The shared host rule, and a plain-http page matches only an address saved as http. */
    fun matchesAny(uris: List<String>, identifiers: List<String>): Boolean = identifiers.any { identifier ->
        val host = UriMatch.normalizeHost(identifier) ?: return@any false
        val capped = uris.take(MAX_FILL_ADDRESSES)
        val offered = if (identifier.trim().startsWith("http://", ignoreCase = true)) capped.filter { it.trim().startsWith("http://", ignoreCase = true) } else capped
        UriMatch.matchLogins(offered, FillTarget(host, ""))
    }

    /**
     * The logins of [items], those matching one of [hosts] first, then by name. The name, username and host are shown
     * in a suggestion list, so each is a label ([ItemText.label]); what a fill hands out comes from [credential].
     */
    fun logins(items: List<VaultItem>, hosts: List<String>): List<FillLogin> = items
        .filter { it.doc.type == "login" && it.doc.login != null }
        .map { item ->
            val login = item.doc.login!!
            val addresses = addresses(login)
            FillLogin(
                itemId = item.itemId, name = ItemText.label(item.doc.name), username = ItemText.label(login.username.orEmpty()),
                host = addresses.firstOrNull()?.let { UriMatch.normalizeHostUnicode(it) ?: UriMatch.normalizeHost(it) }?.let { ItemText.label(it) },
                matches = matchesAny(addresses, hosts), hasTotp = io.silencelen.andvari.core.client.ItemClosed.hasTotp(item.doc),
                uris = addresses.filter { UriMatch.parseSavedUri(it) is SavedUri.Web },
                // App addresses in their own field: never in [uris], where a web rule would read them.
                appUris = addresses.filter { UriMatch.parseSavedUri(it) is SavedUri.AndroidApp }.map { it.trim() },
            )
        }
        .sortedWith(compareByDescending<FillLogin> { it.matches }.thenBy { it.name.lowercase() })

    fun matches(item: VaultItem?, identifiers: List<String>): Boolean = item?.doc?.login?.let { matchesAny(it.uris, identifiers) } == true

    // ---- sites with their kind: the iPhone's AutoFill extension ----

    /** [logins] for a request of [sites]: only a domain or a web address of them marks a login; an App ID marks none. */
    fun loginsFor(items: List<VaultItem>, sites: List<FillSite>): List<FillLogin> = logins(items, FillSite.webValues(sites))

    /** [matches] for a request of [sites]: an App ID ([io.silencelen.andvari.core.app.FillSiteKind.APP]) matches nothing. */
    fun matchesFor(item: VaultItem?, sites: List<FillSite>): Boolean = matches(item, FillSite.webValues(sites))

    /** The web site of [login] as a confirm names it: the host (A-label) of its first web address; null when it has none. */
    fun loginSite(login: LoginData): String? = addresses(login).firstNotNullOfOrNull { (UriMatch.parseSavedUri(it) as? SavedUri.Web)?.host }

    /**
     * What a tap on [item] in the list of a request for [sites] leads to. A login for one of the request's web sites
     * ([matchesFor]) is released on the tap alone. Every other login asks first:
     *  - a plain-http page and a login that would be for it if the page were secure: the page with its scheme and the
     *    host of that address ([CopyKey.FILL_OTHER_SITE_LINE_NOT_SECURE], [notSecureHost]);
     *  - a login of another site: the line naming the request's site and the login's ([CopyKey.FILL_OTHER_SITE_LINE]);
     *  - a request that names no web site (only App IDs, or none): the login's site alone ([CopyKey.FILL_OTHER_SITE_LINE_NO_SITE]);
     *  - a login saved for no web site (an Android app's address only, or none): the request's site alone
     *    ([CopyKey.FILL_OTHER_SITE_LINE_NO_LOGIN_SITE]), or nothing when the request names none either
     *    ([CopyKey.FILL_OTHER_SITE_LINE_NEITHER_SITE]).
     * Which line is told by the login's addresses only ([loginSite]), never by its name. With [oneTimeCode] (the list of
     * one-time codes) a login with no code is not offered; any other row that is not a login is never offered.
     */
    fun pick(item: VaultItem?, sites: List<FillSite>, oneTimeCode: Boolean): FillPick {
        val doc = item?.doc?.takeIf { it.type == "login" } ?: return FILL_NOT_OFFERED
        val login = doc.login ?: return FILL_NOT_OFFERED
        if (oneTimeCode && !ItemClosed.hasTotp(doc)) return FILL_NOT_OFFERED
        if (matchesAny(login.uris, FillSite.webValues(sites))) return FILL_ONE_TAP
        // Each site goes into the line as a label ([ItemText.label]), as the list shows a host: a login's address is
        // written by whoever saved it, and no line break or run of space of its own reaches the confirm. Never cut: the
        // end of a host is the domain that owns it, so a long look-alike must show its end ([SITE_MAX_CHARS]).
        val request = FillSite.requestSite(sites)?.let { ItemText.label(it, SITE_MAX_CHARS) }
        // A plain-http page and a login that would be for it if the page were secure: the risk is the connection, not
        // another site, so the line is its own, naming the page and the host of that very address ([notSecureHost]).
        val secureHost = notSecureHost(login, sites)
        if (request != null && secureHost != null) {
            val values = listOf(request, ItemText.label(secureHost, SITE_MAX_CHARS))
            return FillPick(true, FillPickAsk(CopyKey.FILL_OTHER_SITE_TITLE, CopyKey.FILL_OTHER_SITE_LINE_NOT_SECURE, values, CopyKey.FILL_OTHER_SITE_FILL, CopyKey.FILL_OTHER_SITE_CANCEL))
        }
        val own = loginSite(login)?.let { ItemText.label(it, SITE_MAX_CHARS) }
        val (line, values) = if (own == null) {
            if (request == null) CopyKey.FILL_OTHER_SITE_LINE_NEITHER_SITE to emptyList() else CopyKey.FILL_OTHER_SITE_LINE_NO_LOGIN_SITE to listOf(request)
        } else {
            if (request == null) CopyKey.FILL_OTHER_SITE_LINE_NO_SITE to listOf(own) else CopyKey.FILL_OTHER_SITE_LINE to listOf(request, own)
        }
        return FillPick(true, FillPickAsk(CopyKey.FILL_OTHER_SITE_TITLE, line, values, CopyKey.FILL_OTHER_SITE_FILL, CopyKey.FILL_OTHER_SITE_CANCEL))
    }

    /**
     * The host of [login]'s first address, in the login's order, that is not saved as plain `http://` and would be for
     * the request's page if that page were secure, when the page (the first domain or web address of [sites]) is a
     * plain-http web address; null otherwise. "Would be for" is core's own rule ([matchesAny]) against the page with
     * `https://` in place of `http://`. Never the login's first address when that one is another site's.
     */
    fun notSecureHost(login: LoginData, sites: List<FillSite>): String? {
        val page = sites.firstNotNullOfOrNull { it.web }?.trim() ?: return null
        if (!page.startsWith("http://", ignoreCase = true)) return null
        val secure = "https://" + page.substring("http://".length)
        return addresses(login).firstNotNullOfOrNull { address ->
            if (address.trim().startsWith("http://", ignoreCase = true)) return@firstNotNullOfOrNull null
            val host = (UriMatch.parseSavedUri(address) as? SavedUri.Web)?.host ?: return@firstNotNullOfOrNull null
            host.takeIf { matchesAny(listOf(address), listOf(secure)) }
        }
    }

    /**
     * The hosts of [login] the system's suggestion store may hold: the system matches a suggestion to a page by itself,
     * so only hosts whose core rule it applies alike. Left out: a host from an address saved as plain `http://` (the
     * store holds only addresses saved for a secure page), an IP literal (core fills it only on itself), a host that is
     * itself a public suffix, and a host under a suffix of the list's private section such as `github.io` (core fills
     * such a tenant on itself and its own subdomains, never on a sibling tenant). Those logins still fill from the list,
     * where core sees the page. Web addresses only, each host once; none for a login with no user name, which the store
     * never holds.
     */
    fun storeHosts(login: LoginData): List<String> {
        if (login.username.isNullOrEmpty()) return emptyList()
        return addresses(login).mapNotNull { address ->
            val host = (UriMatch.parseSavedUri(address) as? SavedUri.Web)?.host ?: return@mapNotNull null
            host.takeIf { !address.trim().startsWith("http://", ignoreCase = true) && storeMayHold(it) }
        }.distinct()
    }

    private fun storeMayHold(host: String): Boolean =
        !UriMatch.isIpLiteral(host) && Psl.resolve(host) != PslResult.PublicSuffix && !Psl.underPrivateSuffix(host)

    /**
     * Whether a suggestion the person chose above the keyboard, [identity], may fill [item] without the list: only when
     * it names a host the suggestion store may hold for that login now ([storeHosts]). The request names no page, so
     * nothing is compared with a page: an App ID, an identity an earlier store held, or any other host goes to the list.
     */
    fun quickTypeFillable(item: VaultItem?, identity: FillSite): Boolean {
        val login = item?.takeIf { it.doc.type == "login" }?.doc?.login ?: return false
        val host = identity.web?.let { UriMatch.normalizeHost(it) } ?: return false
        return host in storeHosts(login)
    }

    fun credential(item: VaultItem?): FillCredential? {
        val login = item?.takeIf { it.doc.type == "login" }?.doc?.login ?: return null
        return FillCredential(login.username.orEmpty(), login.password.orEmpty())
    }

    /** The payment cards of [items], by name. Nothing secret: [cardField] releases one field at a time. */
    fun cards(items: List<VaultItem>): List<FillCard> = items.filter { it.doc.type == "card" && it.doc.card != null }.map { item ->
        // Whether each field is set, from the whole card or its closed form ([io.silencelen.andvari.core.client.ItemClosed]).
        val d = item.doc
        FillCard(
            itemId = item.itemId, name = ItemText.label(d.name), subtitle = ItemText.label(CardDisplay.subtitle(d)),
            hasNumber = io.silencelen.andvari.core.client.ItemClosed.hasCardNumber(d), hasExpiry = io.silencelen.andvari.core.client.ItemClosed.hasCardExpiry(d),
            hasCvv = io.silencelen.andvari.core.client.ItemClosed.hasCardCode(d), hasName = io.silencelen.andvari.core.client.ItemClosed.hasCardHolder(d),
        )
    }.sortedBy { it.name.lowercase() }

    /** One stored field of a card: "number", "expMonth", "expYear", "cvv", "name" or "postal"; null for anything else. */
    fun cardField(item: VaultItem?, field: String): String? {
        val card = item?.doc?.takeIf { it.type == "card" }?.card ?: return null
        return when (field) {
            "number" -> card.number
            "expMonth" -> card.expMonth
            "expYear" -> card.expYear
            "cvv" -> card.securityCode
            "name" -> card.cardholderName
            "postal" -> card.postalCode
            else -> null
        }?.ifEmpty { null }
    }
}
