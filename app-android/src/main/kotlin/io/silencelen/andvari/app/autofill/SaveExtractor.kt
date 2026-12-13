package io.silencelen.andvari.app.autofill

import android.app.assist.AssistStructure
import android.view.autofill.AutofillId
import io.silencelen.andvari.core.client.autofill.BrowserCertPins
import io.silencelen.andvari.core.client.autofill.CardNormalize
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FieldSignal

/**
 * Card fields a user typed into a submitted checkout, already CANONICAL (spec 02 CardData
 * forms) via [CardNormalize]: [number] digits-only and Luhn-valid (a [SavedCard] does not
 * exist otherwise), [expMonth] "01".."12", [expYear] 4-digit, [securityCode] digits-only.
 * A field the form didn't carry — or that failed to parse — is null: partial capture beats
 * wrong capture. [webDomain] is the CC_NUMBER field's frame domain (informational only —
 * cards are deliberately not URI-bound).
 */
data class SavedCard(
    val number: String,
    val cardholderName: String?,
    val expMonth: String?,
    val expYear: String?,
    val securityCode: String?,
    val webDomain: String?,
    val appPackage: String,
)

/**
 * Credentials a user typed into a submitted form, for "Save to andvari?". [webDomain] is the
 * password field's frame domain (null for a native app); [appPackage] is the requesting app.
 * [card] (0.7.0, additive) is the checkout's Luhn-valid card capture, when there is one.
 * [webScheme] (H124, additive) is the same frame's `ViewNode.getWebScheme()` — "http" / "https"
 * as the browser reports it, null when the browser or a native app gives none.
 */
data class SavedCredentials(
    val username: String?,
    val password: String?,
    val webDomain: String?,
    val appPackage: String,
    val card: SavedCard? = null,
    val webScheme: String? = null,
    /**
     * A typed field of the form belongs to a web page: it carries a web domain, or it is an HTML
     * field. Unlike [webDomain] this survives [launderUntrustedCapture]: in an app that is not a verified browser such
     * a capture is never filed as the app's own login ([AutofillSave.captureSite] refuses it).
     */
    val webPage: Boolean = false,
) {
    /** A login is only worth saving if it has a password. */
    val savable: Boolean get() = !password.isNullOrEmpty()

    /**
     * The URI to store on the new login so it matches next time (spec: web host, else app package).
     *
     * H124 (2026-09-13 audit): the scheme is the one the browser CAPTURED. This always wrote
     * `https://<host>`, so a login saved on a plain-http page — a Pi-hole, a router, a loopback dev
     * server, the F27-sanctioned intranet posture — got a site uri naming an origin that does not
     * exist; matching ignores the scheme so the fill worked, but every "open site" surface pointed
     * at a dead https origin. Only a positively reported `http` flips it: an absent or unknown
     * scheme keeps https, because a browser that omits `webScheme` is far likelier to be on https
     * than not, and a wrong `http://` on a real site would downgrade the link the user clicks.
     * A native app never has a web scheme (and never a domain) — unaffected.
     */
    fun uri(): String = webDomain?.let { "${if (webScheme == "http") "http" else "https"}://$it" } ?: "androidapp://$appPackage"

    /**
     * The `login.uris` a NEW item stores. Security review 2026-10: a browser save with no web domain
     * (a browser-chrome dialog, or a domain the launder dropped) used to store `androidapp://<browser>`,
     * an app identity for a window onto every web origin. `UriMatch` never matches one now, so it would
     * be a dead entry: store no URI instead, and let the user give the item its site.
     */
    fun storedUris(): List<String> =
        if (webDomain == null && appPackage in BrowserCertPins.TABLE) emptyList() else listOf(uri())

    /** A human title for the saved item: the site host, else a readable app name. */
    fun title(): String = webDomain ?: appPackage.substringAfterLast('.').replaceFirstChar { it.uppercase() }
}

/** One field a save reads: its classifier signal, its text, and the frame it sits in. */
internal class SaveField(val signal: FieldSignal, val value: String?, val domain: String?, val scheme: String?, val isNewPassword: Boolean, val html: Boolean = false)

/**
 * Reads the typed values out of a submitted form's AssistStructure — the ONE place the
 * autofill service reads field VALUES (the fill path is value-blind by design). Fields are
 * classified through the exact same path as the fill side ([StructureParser.signalOf] +
 * ONE form-level [StructureParser.refine]) so save can never disagree with fill about what a
 * field IS; a field is a password only by its type, input type or autofill hint.
 * NEVER logs a value; the result is handed straight to the confirm UI + client-side item
 * encryption. Takes the FIRST value it finds per kind (login forms have one of each) — with
 * ONE exception, the password (audit 2026-09-13 H04): a change-password form's "new password"
 * is NOT its first PASSWORD field. Real change-password forms put the CURRENT password first,
 * so first-wins captured the old password and the vault silently kept it after every change.
 * The capture now follows [NewPasswordSignal.capturePassword]: the first field hinted as the
 * new password, else the second of a hintless three-password form, else the first.
 *
 * Card capture (0.7.0): CC_* values canonicalize via [CardNormalize] and the capture is
 * REAL only when the number passes the Luhn gate — else it is discarded silently (a phone
 * number or member id must never become a save prompt). PRECEDENCE (design): a Luhn-valid
 * card WINS and the login capture is DISCARDED when the captured password is the captured
 * CSC — a checkout CVV must never overwrite (or save as) a merchant password; otherwise
 * both captures may be returned.
 */
object SaveExtractor {
    private const val MAX_DEPTH = 25

    /** What a save captures from [nodes], the form's fields in the walk's order. */
    internal fun extract(nodes: List<SaveField>, appPackage: String): SavedCredentials {
        // ONE form-level classification — the same classifier path as the fill side.
        val kinds = StructureParser.refine(nodes.map { it.signal }).kinds

        var username: String? = null
        var password: String? = null
        var domain: String? = null
        var scheme: String? = null
        // Raw card captures — first value per kind wins, like the login capture. The ONE
        // exception is CC_NUMBER below: membership/rewards-style inputs can still classify
        // CC_NUMBER (the [T10] gift guard suppresses gift/egift/voucher/loyalty/coupon NAMES,
        // but the vocabulary is deliberately narrow and autocomplete-hint claims are always
        // honored) and such inputs typically sit ABOVE the payment block, so a plain
        // first-wins would let a filled non-payment code displace — or, via the Luhn gate,
        // entirely discard — the real PAN.
        var ccNumber: String? = null
        var ccName: String? = null
        var ccExpMonth: String? = null
        var ccExpYear: String? = null
        var ccExp: String? = null
        var ccCsc: String? = null
        var ccDomain: String? = null

        // H04: the password capture is decided over the form's VALUED password fields as a set,
        // not first-wins — the new-password field of a change-password form (see the KDoc). The
        // domain still follows whichever field was captured, exactly as before.
        val passwordNode = NewPasswordSignal.capturePassword(
            nodes.filterIndexed { i, n -> kinds[i] == FieldKind.PASSWORD && n.value != null },
        ) { it.isNewPassword }
        if (passwordNode != null) { password = passwordNode.value; domain = passwordNode.domain; scheme = passwordNode.scheme }

        for ((i, n) in nodes.withIndex()) {
            val value = n.value ?: continue
            when (kinds[i]) {
                FieldKind.PASSWORD -> {} // decided above
                FieldKind.USERNAME -> if (username == null) { username = value; if (domain == null) { domain = n.domain; scheme = n.scheme } }
                // Prefer the first LUHN-VALID number: a non-Luhn gift code never displaces a
                // real PAN captured later. Residual (accepted, documented): two Luhn-valid
                // PANs on one form keep first-wins — no value-blind way to rank them.
                FieldKind.CC_NUMBER -> if (ccNumber == null || (!CardNormalize.luhnValid(ccNumber!!) && CardNormalize.luhnValid(value))) { ccNumber = value; ccDomain = n.domain }
                FieldKind.CC_NAME -> if (ccName == null) ccName = value
                FieldKind.CC_EXP_MONTH -> if (ccExpMonth == null) ccExpMonth = value
                FieldKind.CC_EXP_YEAR -> if (ccExpYear == null) ccExpYear = value
                FieldKind.CC_EXP -> if (ccExp == null) ccExp = value
                FieldKind.CC_CSC -> if (ccCsc == null) ccCsc = value
                else -> {}
            }
        }

        // Luhn gate: 12-19 digits, digit-group separators tolerated — anything else means
        // NO card capture at all. Dedicated expiry fields canonicalize via the adapters
        // (digitsOnly first, so spinner labels like "December (12)" / " 2027" normalize
        // too — mirroring CardFill's numeric option matching); a combined CC_EXP value
        // parses via parseExpiry and only backfills what the dedicated fields didn't give.
        val card = ccNumber?.takeIf { CardNormalize.luhnValid(it) }?.let { raw ->
            val combined = ccExp?.let { CardNormalize.parseExpiry(it) }
            SavedCard(
                number = CardNormalize.digitsOnly(raw),
                cardholderName = ccName?.trim()?.takeIf { it.isNotEmpty() },
                expMonth = ccExpMonth?.let { CardNormalize.padMonth(CardNormalize.digitsOnly(it)) } ?: combined?.expMonth,
                expYear = ccExpYear?.let { CardNormalize.yearTo4(CardNormalize.digitsOnly(it)) } ?: combined?.expYear,
                securityCode = ccCsc?.let { CardNormalize.digitsOnly(it) }?.takeIf { it.isNotEmpty() },
                webDomain = ccDomain,
                appPackage = appPackage,
            )
        }

        // CVV precedence (design): the "password" on a checkout whose value IS the card's
        // security code is the CVV mis-signaled, not a merchant password — drop the login
        // capture rather than offer to save/overwrite a stored password with a CVV.
        if (card != null && password != null && (password == ccCsc || password == card.securityCode)) {
            username = null
            password = null
        }
        // A2: any typed field of the form that belongs to a web page (a domain, or an HTML field) makes it a page's capture.
        val webPage = nodes.any { it.value != null && (it.domain != null || it.html) }
        return SavedCredentials(username, password, domain, appPackage, card, webScheme = scheme, webPage = webPage)
    }

    fun extract(structure: AssistStructure): SavedCredentials {
        val appPackage = structure.activityComponent?.packageName ?: ""
        val roots = (0 until structure.windowNodeCount).map { PlatformNode(structure.getWindowNodeAt(it).rootViewNode) }
        // The same walk as the fill side, so the frame's domain and scheme (H124: the scheme rides with the domain,
        // from the same node, so the stored uri can keep an http capture http) are inherited the same way.
        // Value-less fields are collected too: refine() clusters the WHOLE form by frame, and a CC_NUMBER sibling
        // matters even when this walk sees no text in it.
        val nodes = readable<PlatformNode, AutofillId>(roots, StructureParser.screenDensity()).map { k ->
            val node = k.node.node
            SaveField(StructureParser.signalOf(node, k.domain), textValue(node), k.domain, k.scheme, StructureParser.isNewPassword(node), node.htmlInfo != null)
        }
        return extract(nodes, appPackage)
    }

    /**
     * The fields a save reads: the nodes of the fill side's walk the person can see ([Kept.shown]), by the same rule
     * as a fill. A field a page hid, shrank or put out of view is never read, so a page cannot plant a value into a save.
     */
    internal fun <N : WalkNode<N, I>, I> readable(roots: List<N>, density: Float): List<Kept<N, I>> =
        StructureParser.walkTree<N, I>(roots, browser = false, maxDepth = MAX_DEPTH, density = density).kept.filter { it.shown }

    /** The field's current text: the typed AutofillValue if present, else the node's own text. */
    private fun textValue(node: AssistStructure.ViewNode): String? {
        val v = node.autofillValue
        val text = if (v != null && v.isText) v.textValue?.toString() else node.text?.toString()
        return text?.takeIf { it.isNotEmpty() }
    }
}
