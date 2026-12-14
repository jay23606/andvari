package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.VaultContent

/**
 * THE SEAM OF THE CORE TESTS of this set: the only core test file that whoever makes the change may edit, and only to
 * align a name (a function, a parameter, a class, a field, a key) with the code the change adds. The tests were written
 * ahead of the change, from a written review; no assertion, fixture value or rig step outside this file
 * changes without that review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. A body
 * holds no rule of its own (no `if` on the kind, no filter, no host test): the rule is the product's. An entry that
 * cannot keep its meaning with the real code is a question for the written review, not an edit.
 */
internal object AutofillSitesSeam {

    /**
     * The three kinds of service identifier the system hands an AutoFill extension (Apple's
     * `ASCredentialServiceIdentifier.IdentifierType`): [DOMAIN] (a domain, from an app's verified associated domains),
     * [URL] (a full web address, from Safari) and [APP] (an App ID, `TEAMID.bundle.id`, which names an app and never a
     * web site, whatever it looks like).
     */
    enum class Kind { DOMAIN, URL, APP }

    /** One service identifier as the system handed it: its [kind] and its [value], exactly as given. */
    class Site(val kind: Kind, val value: String) {
        override fun toString(): String = "$kind $value"
    }

    // ---- which logins a request is offered ----

    /**
     * PLACEHOLDER. MEANING: the logins of the open fill for a list request whose service identifiers are [sites], each
     * marked `matches` when it is a login for one of those sites by core's rule (the "For this site" section). The kind
     * travels into core with each value: an [Kind.APP] value is never read as a web host.
     *
     * TODAY: [ExtensionFill.logins] with the bare values; the kind is dropped (the extension drops it before core).
     * MUST BECOME: the product's call that takes each value with its kind (for example a typed site value), with [sites]
     * mapped one to one.
     */
    fun logins(ext: ExtensionFill, sites: List<Site>): List<FillLogin> = ext.loginsFor(sites.map(::typed))

    /** The test's [Site] as the product's typed site: the same kind by name and the same value. */
    private fun typed(site: Site): FillSite = FillSite(FillSiteKind.valueOf(site.kind.name), site.value)

    /**
     * PLACEHOLDER. MEANING: whether login [itemId] is a login for one of [sites] by core's rule, the kind travelling
     * with each value as in [logins].
     *
     * TODAY: [ExtensionFill.matches] with the bare values. MUST BECOME: the product's typed call.
     */
    fun matches(ext: ExtensionFill, itemId: String, sites: List<Site>): Boolean = ext.matchesFor(itemId, sites.map(::typed))

    // ---- a save the system asks for ----

    /** What becomes of a save whose service identifier is of kind [Kind.APP]. */
    enum class AppIdSave {
        /** Nothing is queued: the extension answers a reason, and the page says it. */
        REFUSED,

        /** Queued and kept under an app-only form that no client ever reads as a web host. */
        KEPT_APART,
    }

    /**
     * THE CHOICE, made explicit: a save from an App ID is REFUSED. Changes only by a written review.
     *
     * Why refused and not kept apart: (1) every client reads any address that is not `androidapp://` as a web address,
     * so an app-only form such as `iosapp://TEAMID.bundle.id` would today be read, on every client, as the web host
     * `teamid.bundle.id`, the very fault this closes; keeping it apart would need a new address grammar on every client
     * first. (2) A refusal writes nothing to the vault, so it cannot be wrong later. (3) An App ID login could only ever
     * be offered back to apps, which iOS does not ask for by App ID on the fill side as far as anyone has shown.
     */
    val APP_ID_SAVE: AppIdSave = AppIdSave.REFUSED

    /**
     * PLACEHOLDER. MEANING: the name of the [SaveNotQueued] entry a save from an App ID is refused with. It is none of
     * the four reasons that exist today: each of their sentences would tell the person something false. Its words are
     * written by the wording owner; until then its copy key waits for them, which holds the release.
     *
     * TODAY: a name no entry has. MUST BECOME: the new entry's name.
     */
    const val APP_ID_SAVE_REASON: String = "APP_ID_NOT_A_SITE"

    /**
     * PLACEHOLDER. MEANING: the extension queues the login of a save request whose service identifier is [site] (kind
     * and value as the system gave them; [displayName] the request's display name, set by the system for an App ID),
     * answering null once queued, else why not. This is the call the extension's save makes.
     *
     * TODAY: [ExtensionFill.queueSaveOrWhy] with the bare value; the kind and the display name are dropped.
     * MUST BECOME: the product's typed call, with [site] and [displayName] passed whole.
     */
    fun queueSave(ext: ExtensionFill, site: Site, displayName: String?, username: String, password: String): SaveNotQueued? =
        ext.queueSaveOrWhy(typed(site), displayName, username, password, "autofill")

    // ---- a pick from the list ----

    /** What a tap on a row of the list leads to. */
    sealed class Pick {
        /** The login (or its code) is released on the tap alone. */
        object OneTap : Pick() {
            override fun toString(): String = "OneTap"
        }

        /**
         * A confirm comes first, drawn from copy keys only: [title] and [line] (with [values] filling its slots in
         * order), then the control that fills ([fill]) and the one that does not ([cancel]). Never words.
         */
        class AsksFirst(val title: String, val line: String, val values: List<String>, val fill: String, val cancel: String) : Pick() {
            override fun toString(): String = "AsksFirst($title, $line, $values, $fill, $cancel)"
        }

        /** The row is not offered for this request at all (allowed for one-time codes only). */
        object NotOffered : Pick() {
            override fun toString(): String = "NotOffered"
        }
    }

    /**
     * PLACEHOLDER (all five). MEANING: the copy keys ([CopyKey] entry names) of the confirm. [KEY_LINE] takes `{0}` the
     * request's site and `{1}` the login's site; [KEY_LINE_NO_SITE] is the line for a request that names no web site
     * (only App IDs, or none) and takes `{0}` the login's site. The words are the wording owner's and wait for them
     * (a key may stand as one awaiting its words); these tests read keys and values, never words.
     *
     * TODAY: names no entry has. MUST BECOME: the entry names the change adds (or existing ones, for the two controls,
     * if the wording owner says so).
     */
    const val KEY_TITLE: String = "FILL_OTHER_SITE_TITLE"
    const val KEY_LINE: String = "FILL_OTHER_SITE_LINE"
    const val KEY_LINE_NO_SITE: String = "FILL_OTHER_SITE_LINE_NO_SITE"
    const val KEY_FILL: String = "FILL_OTHER_SITE_FILL"
    const val KEY_CANCEL: String = "FILL_OTHER_SITE_CANCEL"

    /**
     * PLACEHOLDER (both). MEANING: the copy keys of the confirm's line for a login saved for no web site (none of its
     * addresses is a web address: an Android app's address only, or no address at all), which core tells by the login's
     * addresses, never by its name or other words. [KEY_LINE_NO_LOGIN_SITE] is the line for a request that names a web
     * site and takes `{0}` the request's site; [KEY_LINE_NEITHER_SITE] is the line for a request that names no web site
     * either and takes no value. The title and the two controls stay [KEY_TITLE], [KEY_FILL] and [KEY_CANCEL].
     *
     * TODAY: names no entry has. MUST BECOME: the entry names the change adds.
     */
    const val KEY_LINE_NO_LOGIN_SITE: String = "FILL_OTHER_SITE_LINE_NO_LOGIN_SITE"
    const val KEY_LINE_NEITHER_SITE: String = "FILL_OTHER_SITE_LINE_NEITHER_SITE"

    /**
     * PLACEHOLDER. MEANING: the copy key of the confirm's line for a plain-http page and a login that would be for that
     * page if the page were secure: one of the login's addresses that is not saved as plain `http://` (an `https://`
     * address, or one with no scheme) is for the page's host by core's rule, and none of its plain-http addresses is.
     * Core tells it by the login's addresses only. It takes `{0}` the page with its `http://` scheme (core's host form
     * after it) and `{1}` the host (core's host form) of that address, the first such one in the login's order: never
     * another site's address the same login also holds. The title and the two controls stay [KEY_TITLE], [KEY_FILL] and
     * [KEY_CANCEL].
     *
     * TODAY: a name no entry has. MUST BECOME: the entry name the change adds.
     */
    const val KEY_LINE_NOT_SECURE: String = "FILL_OTHER_SITE_LINE_NOT_SECURE"

    /**
     * PLACEHOLDER. MEANING: what a tap on login [itemId] in the list of a request for [sites] leads to ([oneTimeCode]:
     * the one-time-code list), as core decides it: [Pick.OneTap] for a login that is for one of the request's web sites;
     * otherwise [Pick.AsksFirst] naming the request's site and the login's site (each as core's host form, the A-label;
     * a plain-http page keeps its `http://` scheme), or, for a request that names no web site, the login's site alone.
     * A login saved for no web site is never for the request's site: its confirm names the request's site alone
     * ([KEY_LINE_NO_LOGIN_SITE]), or nothing when the request names no web site either ([KEY_LINE_NEITHER_SITE]). A login
     * that is not for a plain-http page but would be for it if the page were secure asks first with
     * [KEY_LINE_NOT_SECURE], naming the page and the host of that login's address that would be for it. Search results
     * and every section reach this same answer.
     *
     * TODAY: [Pick.OneTap] for every row: a tap on any row calls the release at once. MUST BECOME: the product's call,
     * its answer mapped to [Pick] (keys by their entry names, values in slot order).
     */
    fun pick(ext: ExtensionFill, itemId: String, sites: List<Site>, oneTimeCode: Boolean): Pick =
        ext.pick(itemId, sites.map(::typed), oneTimeCode).let { p ->
            val ask = p.ask
            when {
                !p.offered -> Pick.NotOffered
                ask == null -> Pick.OneTap
                else -> Pick.AsksFirst(ask.title.name, ask.line.name, ask.values, ask.fill.name, ask.cancel.name)
            }
        }

    /**
     * PLACEHOLDER. MEANING: the release the list makes after a tap on login [itemId] for a request of [sites]: its
     * password, or with [oneTimeCode] its current code; null for nothing released. [confirmed] is whether the person
     * said yes on the confirm. Core releases a login that is not for one of the request's web sites only with
     * [confirmed] true; a declined or unanswered confirm releases nothing.
     *
     * TODAY: [ExtensionFill.credential] / [ExtensionFill.oneTimeCode], which release whatever is asked, [sites] and
     * [confirmed] unread. MUST BECOME: the product's gated release, the one the extension calls.
     */
    fun release(ext: ExtensionFill, itemId: String, sites: List<Site>, oneTimeCode: Boolean, confirmed: Boolean): String? =
        ext.release(itemId, sites.map(::typed), oneTimeCode, confirmed)?.secret

    // ---- the system's suggestions above the keyboard ----

    /**
     * MEANING: the identities the app hands the system's suggestion store: one per (login, host) that core lets the
     * system match by itself.
     *
     * TODAY: [VaultContent.credentialIdentities]. MUST BECOME: unchanged, or the call that replaces it.
     */
    fun identities(content: VaultContent): List<CredentialIdentity> = content.credentialIdentities()

    /**
     * PLACEHOLDER. MEANING: whether a suggestion the person chose above the keyboard ([identity]: the chosen identity's
     * service identifier, kind and value) may fill login [itemId] without the list: only when that identity is one the
     * suggestion store may hold for that login now (the same rule as [identities]). The request names no page, so this
     * never compares a page with anything; it asks whether core vouches for the identity. False sends the person to the
     * list, which names no site for this request.
     *
     * TODAY: [ExtensionFill.matches] of the identity's own value against the login it came from, which holds for every
     * identity the login still has. MUST BECOME: the product's call.
     */
    fun quickTypeFillable(ext: ExtensionFill, itemId: String, identity: Site): Boolean = ext.quickTypeFillable(itemId, typed(identity))
}
