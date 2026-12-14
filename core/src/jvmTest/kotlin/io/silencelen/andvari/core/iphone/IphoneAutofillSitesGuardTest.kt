package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.OldPathGuard
import io.silencelen.andvari.core.app.SourceText
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import io.silencelen.andvari.core.iphone.IphoneAutofillSitesSwiftSeam as S

/**
 * Source guards over the iPhone's AutoFill extension (Swift, which no Linux test can run) and the shared code's iPhone
 * entry it calls, read as a Release build compiles them: comments and quoted text are not read, and a `#if DEBUG` block
 * is not shipped. The names they look for are in [IphoneAutofillSitesSwiftSeam]. Every rule is first proven on fixed
 * sample texts (a shape like today's code fails with a stated count, the fixed shape passes), then run on the tree.
 *
 *  - App IDs: no code of the controller reads a service identifier's value except one function, which reads its kind
 *    too and names the App ID kind; every request goes through it; the shared entry takes no site as a bare string.
 *  - Another site's pick: the row tap asks the shared code what the pick leads to and can show a confirm; every release
 *    call says whether the person said yes, and only the confirm's yes says yes; the confirm has a cancel and does not
 *    make the fill its preferred action.
 *  - The suggestion path: the list's sites are never taken from the chosen identity; the chosen identity is checked by
 *    the shared code's own call, not by comparing it with the login it came from.
 *  - Controls that stay green: no Release code logs a service identifier, its kind or its display name; the suggestion
 *    store writes domain identities.
 */
class IphoneAutofillSitesGuardTest {

    /** The names a rule looks for; the tree's come from the seam, a sample may use today's request functions. */
    internal class Names(
        val sitesFunction: String = S.SITES_FUNCTION,
        val requestHeaders: List<String> = S.REQUEST_HEADERS,
        val iosSiteFunctions: List<String> = S.IOS_SITE_FUNCTIONS,
        val rowTapHeader: String = S.ROW_TAP_HEADER,
        val pickCall: String = S.PICK_CALL,
        val releaseCalls: List<String> = S.RELEASE_CALLS,
        val ungatedReleaseCalls: List<String> = S.UNGATED_RELEASE_CALLS,
        val confirmLabel: String = S.CONFIRM_LABEL,
        val presenter: String = S.CONFIRM_PRESENTER,
        val accept: String = S.CONFIRM_ACCEPT,
        val listSitesVar: String = S.LIST_SITES_VAR,
        val quickTypeCall: String = S.QUICKTYPE_CALL,
    )

    internal object Scan {
        /** Swift [raw] as a Release build reads it: comments and strings blanked, DEBUG blocks blanked. */
        fun swift(raw: String, problems: MutableList<String>): String {
            val code = SourceText.code(raw, swift = true, blankStrings = true)
            return SourceText.releaseOnly(code, code) { line, why -> problems += "line $line: $why" }
        }

        fun kotlin(raw: String): String = SourceText.code(raw, swift = false, blankStrings = true)

        fun lineOf(text: String, index: Int): Int = text.substring(0, index).count { it == '\n' } + 1

        /** The ranges, `{` to its `}`, of the bodies of every `func` whose header (from `func` to its `{`) matches [header]. */
        fun bodies(code: String, header: Regex): List<IntRange> {
            val out = ArrayList<IntRange>()
            for (m in Regex("""\bfunc\b""").findAll(code)) {
                var i = m.range.last + 1
                var parens = 0
                var brace = -1
                while (i < code.length) {
                    val c = code[i]
                    if (c == '(') parens++
                    if (c == ')') parens--
                    if (parens == 0 && c == '{') { brace = i; break }
                    if (parens == 0 && (c == '}' || code.startsWith("func", i) && i > m.range.last + 1)) break
                    i++
                }
                if (brace < 0 || !header.containsMatchIn(code.substring(m.range.first, brace))) continue
                val close = closing(code, brace, '{', '}')
                if (close > brace) out += brace..close
            }
            return out
        }

        fun bodiesNamed(code: String, name: String): List<IntRange> = bodies(code, Regex("""^func\s+""" + Regex.escape(name) + """\s*[(<]"""))

        /** The index of the closer matching the opener at [at], or -1. */
        fun closing(code: String, at: Int, open: Char, close: Char): Int {
            var depth = 0
            for (i in at until code.length) {
                if (code[i] == open) depth++
                if (code[i] == close) { depth--; if (depth == 0) return i }
            }
            return -1
        }

        /** A call written as `receiver.member(`, with optional spaces and `?`. */
        fun callRegex(prefix: String): Regex {
            val parts = prefix.removeSuffix("(").split('.')
            return Regex("""\b""" + parts.joinToString("""\s*\??\s*\.\s*""") { Regex.escape(it) } + """\s*\(""")
        }

        /** The argument text of the call whose `(` ends at [match]. */
        fun args(code: String, match: MatchResult): String {
            val open = match.range.last
            val close = closing(code, open, '(', ')')
            return if (close < 0) code.substring(open) else code.substring(open, close + 1)
        }

        fun inside(index: Int, ranges: List<IntRange>): Boolean = ranges.any { index in it }

        fun text(ranges: List<IntRange>, code: String): String = ranges.joinToString("\n") { code.substring(it.first, it.last + 1) }
    }

    internal object Rules {
        private val keyPath = Regex("""\\[A-Za-z_][\w.]*?\.identifier\b|\\\.identifier\b""")
        private val member = Regex("""\.identifier\b""")

        /** An App ID is never read as a host: [code] is the controller's Release code. */
        fun appId(code: String, n: Names): List<String> {
            val f = ArrayList<String>()
            val paths = keyPath.findAll(code).map { it.range }.toList()
            for (p in paths) f += "line ${Scan.lineOf(code, p.first)}: a key path flattens service identifiers to their values"
            val sites = Scan.bodiesNamed(code, n.sitesFunction)
            for (m in member.findAll(code)) {
                if (paths.any { m.range.first in it }) continue
                if (!Scan.inside(m.range.first, sites)) f += "line ${Scan.lineOf(code, m.range.first)}: a service identifier's value is read outside ${n.sitesFunction}"
            }
            if (sites.isEmpty()) {
                f += "no function ${n.sitesFunction}: nothing reads a service identifier's kind"
            } else {
                val body = Scan.text(sites, code)
                if (!Regex("""\.type\b""").containsMatchIn(body)) f += "${n.sitesFunction} never reads a service identifier's kind (.type)"
                if (!Regex("""\.app\b""").containsMatchIn(body)) f += "${n.sitesFunction} never names the App ID kind (.app)"
            }
            val call = Regex("""\b""" + Regex.escape(n.sitesFunction) + """\s*\(""")
            for (h in n.requestHeaders) {
                val found = Scan.bodies(code, Regex(h))
                if (found.isEmpty()) f += "no function matches $h"
                for (b in found) if (!call.containsMatchIn(code.substring(b.first, b.last + 1))) {
                    f += "line ${Scan.lineOf(code, b.first)}: a request's identifiers do not go through ${n.sitesFunction}"
                }
            }
            return f
        }

        private val bareSite = Regex("""\b(hosts|identifiers|identifier|site|sites)\s*:\s*(?:List<String>|String\b)""")

        /** The shared entry takes no site as a bare string: [code] is the entry's Kotlin code. */
        fun iosEntry(code: String, n: Names): List<String> {
            val f = ArrayList<String>()
            for (name in n.iosSiteFunctions) {
                val heads = Regex("""\bfun\s+""" + Regex.escape(name) + """\s*\(""").findAll(code).toList()
                if (heads.isEmpty()) f += "no fun $name in the entry"
                for (h in heads) {
                    val params = Scan.args(code, h)
                    bareSite.find(params)?.let { f += "line ${Scan.lineOf(code, h.range.first)}: $name takes a site as a bare string (${it.value})" }
                }
            }
            return f
        }

        /** Another site's pick asks first: [code] is the controller's Release code. */
        fun pick(code: String, n: Names): List<String> {
            val f = ArrayList<String>()
            val presenterCall = Regex("""\b""" + Regex.escape(n.presenter) + """\s*\(""")
            val taps = Scan.bodies(code, Regex(n.rowTapHeader))
            if (taps.isEmpty()) f += "no row tap matches ${n.rowTapHeader}"
            for (t in taps) {
                val body = code.substring(t.first, t.last + 1)
                if (!Scan.callRegex(n.pickCall).containsMatchIn(body)) f += "line ${Scan.lineOf(code, t.first)}: the row tap never asks the shared code (${n.pickCall})"
                if (!presenterCall.containsMatchIn(body)) f += "line ${Scan.lineOf(code, t.first)}: the row tap can never show the confirm (${n.presenter})"
            }
            val label = Regex("""\b""" + Regex.escape(n.confirmLabel) + """\s*:""")
            var gated = 0
            for (prefix in (n.releaseCalls + n.ungatedReleaseCalls).distinct()) {
                for (m in Scan.callRegex(prefix).findAll(code)) {
                    if (prefix in n.releaseCalls) gated++
                    if (!label.containsMatchIn(Scan.args(code, m))) f += "line ${Scan.lineOf(code, m.range.first)}: a release ($prefix) that does not say whether the person said yes"
                }
            }
            if (gated == 0) f += "no gated release call (${n.releaseCalls})"
            val accepts = Scan.bodiesNamed(code, n.accept)
            val yes = Regex("""\b""" + Regex.escape(n.confirmLabel) + """\s*:\s*true\b""").findAll(code).toList()
            if (yes.isEmpty()) f += "no release ever says yes: another site's login can never be filled after a yes"
            for (y in yes) if (!Scan.inside(y.range.first, accepts)) f += "line ${Scan.lineOf(code, y.range.first)}: a release says yes outside ${n.accept}"
            val presenters = Scan.bodiesNamed(code, n.presenter)
            if (accepts.isEmpty()) f += "no function ${n.accept}"
            val declared = Regex("""\bfunc\s+""" + Regex.escape(n.accept) + """\b""")
            for (r in Regex("""\b""" + Regex.escape(n.accept) + """\b""").findAll(code)) {
                val at = r.range.first
                val isDeclaration = declared.findAll(code).any { at in it.range }
                if (!isDeclaration && !Scan.inside(at, presenters)) f += "line ${Scan.lineOf(code, at)}: ${n.accept} is reached from outside the confirm"
            }
            if (presenters.isEmpty()) {
                f += "no function ${n.presenter}"
            } else {
                val body = Scan.text(presenters, code)
                if (!Regex("""\.cancel\b""").containsMatchIn(body)) f += "${n.presenter} has no cancel"
                if (Regex("""\bpreferredAction\b""").containsMatchIn(body)) f += "${n.presenter} sets a preferred action"
            }
            return f
        }

        /** The suggestion path names no site: [code] is the controller's Release code, [raw] its text. */
        fun quickType(code: String, raw: String, n: Names): List<String> {
            val f = ArrayList<String>()
            val assign = Regex("""\b""" + Regex.escape(n.listSitesVar) + """\s*=(?!=)""")
            for (b in Scan.bodies(code, Regex("""func\s+prepareInterfaceToProvideCredential\s*\("""))) {
                for (a in assign.findAll(code.substring(b.first, b.last + 1))) {
                    val at = b.first + a.range.first
                    val rest = code.substring(b.first + a.range.last + 1)
                    if (!Regex("""^\s*\[\s*\]""").containsMatchIn(rest)) f += "line ${Scan.lineOf(code, at)}: the list's sites are taken from the chosen identity"
                }
            }
            Scan.callRegex("vault.matches(").findAll(code).forEach { f += "line ${Scan.lineOf(code, it.range.first)}: a chosen identity is compared with the login it came from" }
            if (!Scan.callRegex(n.quickTypeCall).containsMatchIn(code)) f += "the shared code's check of a chosen suggestion is never called (${n.quickTypeCall})"
            Regex("""site iOS is filling for""", RegexOption.IGNORE_CASE).findAll(raw).forEach {
                f += "line ${Scan.lineOf(raw, it.range.first)}: the text says the request names the page"
            }
            return f
        }

        private val logCall = Regex("""\b(?:log|logger|Logger)\s*\.\s*(?:debug|info|notice|error|fault|warning|trace|critical|log)\s*\(|\bprint\s*\(|\bdebugPrint\s*\(|\bdump\s*\(|\bNSLog\s*\(|\bos_log\s*\(""")
        private val identifierWords = Regex("""identifier|Identifier|rawValue|displayName""")

        /** No Release code logs a service identifier, its kind or its display name: [code] is Release code. */
        fun log(code: String): List<String> {
            val f = ArrayList<String>()
            for (m in logCall.findAll(code)) {
                if (identifierWords.containsMatchIn(Scan.args(code, m))) f += "line ${Scan.lineOf(code, m.range.first)}: a Release build logs a service identifier"
            }
            Regex("""\.type\s*\.\s*rawValue\b""").findAll(code).forEach { f += "line ${Scan.lineOf(code, it.range.first)}: a kind's raw value in a Release build" }
            return f
        }

        /** The suggestion store writes domain identities only: [code] is CredentialIdentities.swift's Release code. */
        fun store(code: String): List<String> {
            val f = ArrayList<String>()
            val service = Scan.bodiesNamed(code, "service")
            if (service.isEmpty()) f += "no func service"
            val body = Scan.text(service, code)
            if (!Regex("""type\s*:\s*\.domain\b""").containsMatchIn(body)) f += "the store's identities are not domain identities"
            if (Regex("""type\s*:\s*\.(?:app|URL)\b""").containsMatchIn(code)) f += "the store writes an identity of another kind"
            return f
        }
    }

    // ---- the tree ----

    private val root: File by lazy { OldPathGuard.repoRoot() }

    private fun read(path: String): String {
        val file = File(root, path)
        assertTrue(file.isFile, "missing $path")
        return file.readText()
    }

    private fun release(path: String): Pair<String, String> {
        val raw = read(path)
        val problems = ArrayList<String>()
        val code = Scan.swift(raw, problems)
        assertEquals(emptyList(), problems, "$path: its #if blocks")
        return raw to code
    }

    @Test
    fun anAppIdIsNeverReadAsAHostInTheExtension() {
        val (_, code) = release(S.CONTROLLER)
        assertEquals(emptyList(), Rules.appId(code, Names()), "the extension reads service identifiers without their kind")
    }

    @Test
    fun theSharedEntryTakesNoSiteAsABareString() {
        assertEquals(emptyList(), Rules.iosEntry(Scan.kotlin(read(S.IOS_ENTRY)), Names()), "the shared entry takes sites as bare strings")
    }

    @Test
    fun aPickFromAnotherSiteGoesThroughTheSharedCodeAndAConfirm() {
        val (_, code) = release(S.CONTROLLER)
        assertEquals(emptyList(), Rules.pick(code, Names()), "a pick from another site is released on the tap alone")
    }

    @Test
    fun theSuggestionPathNamesNoSiteAndAsksTheSharedCode() {
        val (raw, code) = release(S.CONTROLLER)
        assertEquals(emptyList(), Rules.quickType(code, raw, Names()), "the suggestion path compares the identity with itself")
    }

    @Test
    fun controlNoReleaseBuildLogsAServiceIdentifier() {
        val (_, code) = release(S.CONTROLLER)
        assertEquals(emptyList(), Rules.log(code), "a Release build logs what the system handed")
    }

    @Test
    fun controlTheSuggestionStoreWritesDomainIdentities() {
        val (_, code) = release(S.IDENTITY_STORE)
        assertEquals(emptyList(), Rules.store(code), "the suggestion store")
    }

    // ---- the rules on fixed sample texts ----

    private val todaysHeaders = listOf(
        """func\s+prepareCredentialList\s*\(""",
        """func\s+prepareOneTimeCodeCredentialList\s*\(""",
        """func\s+prepareInterfaceToProvideCredential\s*\(""",
        """func\s+queueOrWhy\s*\(""",
    )

    private val sampleNames = Names(requestHeaders = todaysHeaders, rowTapHeader = """func\s+tableView\s*\([^{]*didSelectRowAt""", listSitesVar = "hosts")

    /** The shape of today's controller, cut down. */
    private val todaysShape = """
        final class Sample {
            private var hosts: [String] = []
            override func prepareCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier]) {
                hosts = serviceIdentifiers.map(\.identifier)
            }
            override func prepareCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier], requestParameters: ASPasskeyCredentialRequestParameters) {
                hosts = serviceIdentifiers.map(\.identifier)
            }
            override func prepareOneTimeCodeCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier]) {
                hosts = serviceIdentifiers.map(\.identifier)
            }
            override func prepareInterfaceToProvideCredential(for credentialRequest: any ASCredentialRequest) {
                // The site iOS is filling for: the record is completed only if it is still a login for that site.
                hosts = [credentialRequest.credentialIdentity.serviceIdentifier.identifier]
            }
            private static func queueOrWhy(_ request: ASSavePasswordRequest, into vault: IosExtensionFill?) -> SaveNotQueued? {
                guard let vault else { return SaveNotQueued.fault }
                return vault.queueSaveOrWhy(site: request.serviceIdentifier.identifier, username: request.credential.user, password: request.credential.password)
            }
            private func unlocked() {
                if vault.matches(itemId: record, identifiers: hosts) { complete(itemId: record, oneTimeCode: false) }
            }
            private func complete(itemId: String, oneTimeCode: Bool) {
                if oneTimeCode {
                    guard let code = vault.oneTimeCode(itemId: itemId) else { return }
                }
                guard let credential = vault.credential(itemId: itemId) else { return }
                Self.log.debug("save request \(sessionID, privacy: .public): queued")
            }
            func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
                complete(itemId: login.itemId, oneTimeCode: false)
            }
        }
    """.trimIndent()

    private val release0 = S.RELEASE_CALLS.first()

    /** The fixed shape, with the seam's names. */
    private val fixedShape = """
        final class Sample {
            private var ${S.LIST_SITES_VAR}: [FillSite] = []
            private var chosen: FillSite?
            // hosts = serviceIdentifiers.map(\.identifier) was the old way; a comment is never read.
            private static let note = "a quoted x.identifier is never read"
            /// Each identifier with its kind: an App ID is never a web site.
            private static func ${S.SITES_FUNCTION}(_ ids: [ASCredentialServiceIdentifier]) -> [FillSite] {
                ids.map { id in
                    switch id.type {
                    case .app: return FillSite.companion.app(value: id.identifier)
                    case .URL: return FillSite.companion.url(value: id.identifier)
                    default: return FillSite.companion.domain(value: id.identifier)
                    }
                }
            }
            override func prepareCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier]) {
                ${S.LIST_SITES_VAR} = Self.${S.SITES_FUNCTION}(serviceIdentifiers)
            }
            override func prepareCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier], requestParameters: ASPasskeyCredentialRequestParameters) {
                ${S.LIST_SITES_VAR} = Self.${S.SITES_FUNCTION}(serviceIdentifiers)
            }
            override func prepareOneTimeCodeCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier]) {
                ${S.LIST_SITES_VAR} = Self.${S.SITES_FUNCTION}(serviceIdentifiers)
            }
            override func prepareInterfaceToProvideCredential(for credentialRequest: any ASCredentialRequest) {
                // The request names no page: the shared code checks the chosen identity, and the list names no site.
                ${S.LIST_SITES_VAR} = []
                chosen = Self.${S.SITES_FUNCTION}([credentialRequest.credentialIdentity.serviceIdentifier]).first
            }
            private static func queueOrWhy(_ request: ASSavePasswordRequest, into vault: IosExtensionFill?) -> SaveNotQueued? {
                guard let vault, let site = ${S.SITES_FUNCTION}([request.serviceIdentifier]).first else { return SaveNotQueued.fault }
                return vault.queueSaveOrWhy(site: site, displayName: request.serviceIdentifier.displayName, username: request.credential.user, password: request.credential.password)
            }
            private func unlocked() {
                if let chosen, ${S.QUICKTYPE_CALL}itemId: record, identity: chosen) { give(itemId: record) }
            }
            private func give(itemId: String) {
                guard let value = ${release0}itemId: itemId, sites: ${S.LIST_SITES_VAR}, oneTimeCode: false, ${S.CONFIRM_LABEL}: false) else { return }
                Self.log.debug("filled \(sessionID, privacy: .public)")
            }
            private func ${S.CONFIRM_PRESENTER}(_ login: FillLogin, _ ask: FillPickAsk) {
                let alert = UIAlertController(title: nil, message: nil, preferredStyle: .alert)
                alert.addAction(UIAlertAction(title: "No", style: .cancel) { _ in })
                alert.addAction(UIAlertAction(title: "Yes", style: .default) { [weak self] _ in self?.${S.CONFIRM_ACCEPT}(login) })
                present(alert, animated: true)
            }
            private func ${S.CONFIRM_ACCEPT}(_ login: FillLogin) {
                guard let value = ${release0}itemId: login.itemId, sites: ${S.LIST_SITES_VAR}, oneTimeCode: false, ${S.CONFIRM_LABEL}: true) else { return }
            }
            func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
                let pick = ${S.PICK_CALL}itemId: login.itemId, sites: ${S.LIST_SITES_VAR}, oneTimeCode: false)
                if let ask = pick.ask { ${S.CONFIRM_PRESENTER}(login, ask) } else { give(itemId: login.itemId) }
            }
            #if DEBUG
            private func logKinds(_ ids: [ASCredentialServiceIdentifier]) {
                for id in ids { Self.log.debug("kind \(id.type.rawValue, privacy: .public) \(id.identifier, privacy: .public)") }
            }
            #endif
        }
    """.trimIndent()

    private fun sample(text: String): String {
        val problems = ArrayList<String>()
        val code = Scan.swift(text, problems)
        assertEquals(emptyList(), problems, "sample: its #if blocks")
        return code
    }

    @Test
    fun sampleTodaysShapeFailsEveryRuleAsCounted() {
        val code = sample(todaysShape)
        val appId = Rules.appId(code, sampleNames)
        assertEquals(11, appId.size, "App ID rule on today's shape: 3 key paths, 2 reads, no sites function, 5 requests: $appId")
        val pick = Rules.pick(code, sampleNames)
        assertEquals(8, pick.size, "pick rule on today's shape: 2 at the row tap, 2 ungated releases, no gated one, no yes, no accept, no presenter: $pick")
        val quick = Rules.quickType(code, todaysShape, sampleNames)
        assertEquals(4, quick.size, "suggestion rule on today's shape: sites from the identity, the self-compare, no shared check, the comment: $quick")
        assertEquals(emptyList(), Rules.log(code), "today's shape logs only a session id")
    }

    @Test
    fun sampleTheFixedShapePassesEveryRule() {
        val code = sample(fixedShape)
        assertEquals(emptyList(), Rules.appId(code, sampleNames), "App ID rule on the fixed shape")
        assertEquals(emptyList(), Rules.pick(code, sampleNames), "pick rule on the fixed shape")
        assertEquals(emptyList(), Rules.quickType(code, fixedShape, sampleNames), "suggestion rule on the fixed shape")
        assertEquals(emptyList(), Rules.log(code), "the DEBUG log is not shipped")
    }

    @Test
    fun sampleASitesFunctionThatNeverNamesTheAppIdKindFails() {
        val text = fixedShape.replace("case .app: return FillSite.companion.app(value: id.identifier)\n", "")
        val f = Rules.appId(sample(text), sampleNames)
        assertEquals(1, f.size, "a sites function with no .app: $f")
    }

    @Test
    fun sampleARequestThatSkipsTheSitesFunctionFails() {
        val text = fixedShape.replaceFirst("${S.LIST_SITES_VAR} = Self.${S.SITES_FUNCTION}(serviceIdentifiers)", "${S.LIST_SITES_VAR} = []")
        assertEquals(1, Rules.appId(sample(text), sampleNames).size, "a request whose identifiers skip the sites function")
    }

    @Test
    fun sampleAYesOutsideTheConfirmFails() {
        val text = fixedShape.replace(
            "} else { give(itemId: login.itemId) }",
            "} else { _ = ${release0}itemId: login.itemId, sites: ${S.LIST_SITES_VAR}, oneTimeCode: false, ${S.CONFIRM_LABEL}: true) }",
        )
        assertEquals(1, Rules.pick(sample(text), sampleNames).size, "a release that says yes at the row tap")
    }

    @Test
    fun sampleAReleaseWithNoAnswerFails() {
        val text = fixedShape.replace("oneTimeCode: false, ${S.CONFIRM_LABEL}: false)", "oneTimeCode: false)")
        assertEquals(1, Rules.pick(sample(text), sampleNames).size, "a gated release that does not say whether the person said yes")
    }

    @Test
    fun sampleAConfirmThatPrefersTheFillOrHasNoCancelFails() {
        val prefers = fixedShape.replace("present(alert, animated: true)", "alert.preferredAction = alert.actions.last\n        present(alert, animated: true)")
        assertEquals(1, Rules.pick(sample(prefers), sampleNames).size, "a confirm whose preferred action fills")
        val noCancel = fixedShape.replace("style: .cancel", "style: .default")
        assertEquals(1, Rules.pick(sample(noCancel), sampleNames).size, "a confirm with no cancel")
    }

    @Test
    fun sampleTheAcceptReachedFromOutsideTheConfirmFails() {
        val text = fixedShape.replace("} else { give(itemId: login.itemId) }", "} else { ${S.CONFIRM_ACCEPT}(login) }")
        assertEquals(1, Rules.pick(sample(text), sampleNames).size, "the yes's function called at the row tap")
    }

    @Test
    fun sampleSitesFromTheChosenIdentityFail() {
        val text = fixedShape.replace("${S.LIST_SITES_VAR} = []\n", "${S.LIST_SITES_VAR} = Self.${S.SITES_FUNCTION}([credentialRequest.credentialIdentity.serviceIdentifier])\n")
        assertEquals(1, Rules.quickType(sample(text), text, sampleNames).size, "the list's sites taken from the chosen identity")
    }

    @Test
    fun sampleALogOfAKindInAReleaseBuildFails() {
        val text = fixedShape.replace("#if DEBUG\n", "").replace("#endif\n", "")
        val f = Rules.log(sample(text))
        assertEquals(2, f.size, "a shipped log of a kind and a value: $f")
        assertTrue(Rules.appId(sample(text), sampleNames).isNotEmpty(), "and its read of a value outside the sites function")
    }

    @Test
    fun sampleTheSharedEntryRule() {
        val today = """
            class IosExtensionFill internal constructor(private val fill: ExtensionFill) {
                fun logins(hosts: List<String>): List<FillLogin> = fill.logins(hosts)
                fun matches(itemId: String, identifiers: List<String>): Boolean = fill.matches(itemId, identifiers)
                fun queueSave(site: String, username: String, password: String): SaveQueued = fill.queueSave(site, username, password, SOURCE)
                fun queueSaveOrWhy(site: String, username: String, password: String): SaveNotQueued? = fill.queueSaveOrWhy(site, username, password, SOURCE)
            }
        """.trimIndent()
        assertEquals(4, Rules.iosEntry(Scan.kotlin(today), sampleNames).size, "today's entry takes four bare sites")
        val fixed = """
            class IosExtensionFill internal constructor(private val fill: ExtensionFill) {
                // fun logins(hosts: List<String>) was the old entry.
                fun logins(sites: List<FillSite>): List<FillLogin> = fill.logins(sites)
                fun matches(itemId: String, sites: List<FillSite>): Boolean = fill.matches(itemId, sites)
                fun queueSave(site: FillSite, displayName: String?, username: String, password: String): SaveQueued = fill.queueSave(site, displayName, username, password, SOURCE)
                fun queueSaveOrWhy(site: FillSite, displayName: String?, username: String, password: String): SaveNotQueued? = fill.queueSaveOrWhy(site, displayName, username, password, SOURCE)
            }
        """.trimIndent()
        assertEquals(emptyList(), Rules.iosEntry(Scan.kotlin(fixed), sampleNames), "the typed entry")
        val encoded = fixed.replace("fun logins(sites: List<FillSite>)", "fun logins(sites: List<String>)")
        assertEquals(1, Rules.iosEntry(Scan.kotlin(encoded), sampleNames).size, "sites carried as strings")
        val dropped = fixed.replace("fun matches(", "fun matchesAny(")
        assertEquals(1, Rules.iosEntry(Scan.kotlin(dropped), sampleNames).size, "a function the seam names is gone")
    }

    @Test
    fun sampleTheStoreRule() {
        val today = """
            enum CredentialIdentities {
                private static func service(_ host: String) -> ASCredentialServiceIdentifier {
                    ASCredentialServiceIdentifier(identifier: host, type: .domain)
                }
            }
        """.trimIndent()
        assertEquals(emptyList(), Rules.store(sample(today)), "today's store")
        assertEquals(2, Rules.store(sample(today.replace(".domain", ".URL"))).size, "an identity of another kind, and none of the domain kind")
    }
}
