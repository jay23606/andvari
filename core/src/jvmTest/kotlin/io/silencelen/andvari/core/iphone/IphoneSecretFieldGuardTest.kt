package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.OldPathGuard
import io.silencelen.andvari.core.app.SourceText
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A secret is typed on the iPhone only into the app's hardened field (SecretFields.swift), hidden or shown with the
 * eye. SwiftUI's TextField and SecureField can turn off autocorrection only: smart quotes, smart dashes, spell checking
 * and inline predictions stay on, so `it's--ok` typed into one is saved with a curly apostrophe and a dash in place of
 * the two hyphens, and the keyboard may learn it. Swift cannot be compiled here, so this reads the iPhone app's Swift as
 * a Release build compiles it (the app and both extensions, outside the blocks only a DEBUG build compiles, comments
 * and quoted text blanked) and holds:
 *
 * 1. No SwiftUI SecureField anywhere: a hidden secret is the hardened field's secure entry.
 * 2. In the files that draw the rows' inputs (those naming `IphoneRow.Input`, `IphoneInputKind` or `RowKeys`), every
 *    SwiftUI TextField or TextEditor stands where no secret kind reaches it: inside `if` whose condition has
 *    `!RowNames.isSecret(...)` as a term of `&&` (or of `,`), or that compares the kind with a kind accessor of RowNames
 *    that is no secret; or in a later branch (`else if`, `else`) of a chain where an earlier condition has
 *    `RowNames.isSecret(...)` alone as a term of `||`; or after `guard !RowNames.isSecret(...) else` in the same block.
 *    Anything else (a `switch`, a flag that only stands for the kind) is read as reachable by a secret.
 * 3. Those files draw the app's hardened one-line field (a UIViewRepresentable whose makeUIView returns a UITextField
 *    and calls `harden`, or a view whose body draws one and no SwiftUI field).
 * 4. `harden` turns off, for a UITextField and for a UITextView: autocorrection, spell checking, smart quotes, smart
 *    dashes, smart insert and delete, capitals, inline predictions and Writing Tools.
 * 5. `RowNames.isSecret` names exactly the kinds the shared code marks secret.
 * 6. The Mac's tests of the secret fields (app-ios/AndvariTests) reach the row view's own field: the seam's
 *    `oneLineField` draws no SwiftUI field itself and calls a view or function of the app that RowInputView calls too.
 * 7. The item editor's secret fields (a login's password and two-step secret, a card's number and security code) are
 *    of a secret kind, and its other fields are not.
 *
 * Each rule is shown to catch, and to pass, on fixed sample texts. A change to what these rules accept needs a written
 * security review.
 */
internal object SecretFieldGuard {
    const val ROW_INPUT = "app-ios/Andvari/Views/Rows/RowInputView.swift"
    const val ROW_NAMES = "app-ios/Andvari/Views/Rows/RowNames.swift"
    const val SEAM = "app-ios/AndvariTests/SecretFieldSeam.swift"

    /** The kind accessors of RowNames: those `isSecret` names, the rest, and the Swift cases the secret ones return. */
    class Kinds(val secret: Set<String>, val notSecret: Set<String>, val secretCases: Set<String>)

    /** A SwiftUI secure field: `SecureField(`, `SwiftUI.SecureField(`, `SecureField<...>(`. */
    val SWIFTUI_SECURE = Regex("""(?<!\w)SecureField\s*[(<]""")

    /** A SwiftUI text field or text editor; `UITextField(` and `SecretTextField(` are other words. */
    val SWIFTUI_PLAIN = Regex("""(?<!\w)(TextField|TextEditor)\s*[(<]""")

    /** What marks a file that draws the rows' inputs. */
    private val ROW_SCOPE = Regex("""(?<!\w)IphoneRow\s*\.\s*Input(?!\w)|(?<!\w)IphoneInputKind(?!\w)|(?<!\w)RowKeys(?!\w)""")

    private val HEAD = Regex("""(?<![\w.#])(else\s+if|if|else)(?!\w)""")
    private val GUARD = Regex("""(?<![\w.])guard(?!\w)([^{}]*?)(?<!\w)else\s*\{""")
    private val CALL = Regex("""(?<!\w)([A-Za-z_]\w*)\s*[(<]""")
    private val SECRET_CALL = Regex("""^(?:RowNames\s*\.\s*)?isSecret\s*\(""")
    private val KIND_EQ_LEFT = Regex("""^.+?\s*==\s*RowNames\s*\.\s*(\w+)$""", RegexOption.DOT_MATCHES_ALL)
    private val KIND_EQ_RIGHT = Regex("""^RowNames\s*\.\s*(\w+)\s*==\s*.+$""", RegexOption.DOT_MATCHES_ALL)

    /** What `harden` must set, for a UITextField and a UITextView alike. */
    val HARDENED = listOf(
        "autocorrectionType" to "no",
        "spellCheckingType" to "no",
        "smartQuotesType" to "no",
        "smartDashesType" to "no",
        "smartInsertDeleteType" to "no",
        "autocapitalizationType" to "none",
        "inlinePredictionType" to "no",
        "writingToolsBehavior" to "none",
    )

    /** Every Swift file of the app and its extensions, by its path from the tree's root, with its text. */
    fun appSwift(root: File): Map<String, String> {
        val files = sortedMapOf<String, String>()
        for (target in listOf("Andvari", "AndvariAutoFill", "AndvariSafari")) {
            val dir = File(root, "app-ios/$target")
            if (!dir.isDirectory) continue
            dir.walkTopDown()
                .onEnter { it.name !in setOf("build", "node_modules") }
                .filter { it.isFile && it.name.endsWith(".swift") }
                .forEach { files[it.relativeTo(root).invariantSeparatorsPath] = it.readText() }
        }
        return files
    }

    /** [text] as a Release build compiles it, with its comments and quoted text blanked; same length and line breaks. */
    fun release(path: String, text: String): String {
        val problems = mutableListOf<String>()
        val blank = SourceText.code(text, swift = true, blankStrings = true)
        val out = SourceText.releaseOnly(blank, blank) { line, why -> problems += "$path:$line: $why" }
        if (problems.isNotEmpty()) fail(problems.joinToString("\n"))
        return out
    }

    fun lineOf(code: String, at: Int): Int = code.substring(0, at).count { it == '\n' } + 1

    /** Each `{` of [code] with the index of the `}` that closes it; a brace never closed is left out. */
    private fun braces(code: String): Map<Int, Int> {
        val pairs = HashMap<Int, Int>()
        val open = ArrayDeque<Int>()
        for (i in code.indices) {
            when (code[i]) {
                '{' -> open.addLast(i)
                '}' -> open.removeLastOrNull()?.let { pairs[it] = i }
            }
        }
        return pairs
    }

    /** The index of the `)` that closes the `(` at [open] in [s]; -1 when none does. */
    private fun closingParen(s: String, open: Int): Int {
        var depth = 0
        for (i in open until s.length) {
            when (s[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun stripped(term: String): String {
        var s = term.trim()
        while (s.startsWith("(") && closingParen(s, 0) == s.length - 1) s = s.substring(1, s.length - 1).trim()
        return s
    }

    /** [cond] split at [ops] where no bracket is open. */
    private fun split(cond: String, ops: List<String>): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var last = 0
        var i = 0
        while (i < cond.length) {
            val c = cond[i]
            if (c == '(' || c == '[') depth++
            if (c == ')' || c == ']') depth--
            val op = if (depth == 0) ops.firstOrNull { cond.startsWith(it, i) } else null
            if (op != null) {
                parts += cond.substring(last, i)
                i += op.length
                last = i
            } else {
                i++
            }
        }
        parts += cond.substring(last)
        return parts.map { stripped(it) }
    }

    /** `isSecret(...)` or `RowNames.isSecret(...)`, and nothing else around it. */
    private fun isSecretCall(term: String): Boolean {
        val m = SECRET_CALL.find(term) ?: return false
        return closingParen(term, m.range.last) == term.length - 1
    }

    /** No secret kind passes [cond]: a term of `&&` (or `,`) is `!isSecret(...)` or compares the kind with a kind that is no secret. */
    private fun excludesSecrets(cond: String, kinds: Kinds): Boolean = split(cond, listOf("&&", ",")).any { t ->
        (t.startsWith("!") && isSecretCall(stripped(t.substring(1)))) ||
            (KIND_EQ_LEFT.matchEntire(t) ?: KIND_EQ_RIGHT.matchEntire(t))?.groupValues?.get(1)?.let { it in kinds.notSecret } == true
    }

    /** Every secret kind passes [cond]: a term of `||` is `isSecret(...)` alone. */
    private fun routesSecrets(cond: String): Boolean = split(cond, listOf("||")).any { isSecretCall(it) }

    private enum class Head { IF, ELSE_IF, ELSE, OTHER }

    /** How the block opened at [open] is entered: [cond] for `if` and `else if`; [before] is the `}` of the branch before, for `else`. */
    private class Branch(val head: Head, val cond: String, val before: Int)

    private fun branchOf(code: String, open: Int): Branch {
        var start = open - 1
        while (start >= 0 && code[start] != '{' && code[start] != '}' && code[start] != ';') start--
        val header = code.substring(start + 1, open)
        val m = HEAD.findAll(header).lastOrNull() ?: return Branch(Head.OTHER, "", -1)
        val word = m.groupValues[1].replace(Regex("""\s+"""), " ")
        val cond = header.substring(m.range.last + 1).trim()
        val afterBrace = start >= 0 && code[start] == '}' && header.substring(0, m.range.first).isBlank()
        return when {
            word == "if" && cond.isNotEmpty() -> Branch(Head.IF, cond, -1)
            word == "else if" && cond.isNotEmpty() && afterBrace -> Branch(Head.ELSE_IF, cond, start)
            word == "else" && cond.isEmpty() && afterBrace -> Branch(Head.ELSE, "", start)
            else -> Branch(Head.OTHER, "", -1)
        }
    }

    /** The conditions of the branches before [branch] in its chain, nearest first. */
    private fun earlier(code: String, branch: Branch, opens: Map<Int, Int>): List<String> {
        val conds = mutableListOf<String>()
        var at = branch
        var steps = 0
        while ((at.head == Head.ELSE || at.head == Head.ELSE_IF) && steps < 200) {
            val open = opens[at.before] ?: break
            val prev = branchOf(code, open)
            if (prev.head != Head.IF && prev.head != Head.ELSE_IF) break
            conds += prev.cond
            at = prev
            steps++
        }
        return conds
    }

    /** Whether the SwiftUI field at [site] stands where no secret kind reaches it (rule 2). */
    private fun provenNotSecret(code: String, site: Int, pairs: Map<Int, Int>, kinds: Kinds): Boolean {
        val opens = pairs.entries.associate { (o, c) -> c to o }
        val enclosing = pairs.filter { (o, c) -> o < site && c > site }.keys.sortedDescending()
        fun innermost(at: Int): Int? = pairs.filter { (o, c) -> o < at && c > at }.keys.maxOrNull()
        for (open in enclosing) {
            val branch = branchOf(code, open)
            if ((branch.head == Head.IF || branch.head == Head.ELSE_IF) && excludesSecrets(branch.cond, kinds)) return true
            if ((branch.head == Head.ELSE || branch.head == Head.ELSE_IF) && earlier(code, branch, opens).any { routesSecrets(it) }) return true
            val inside = code.substring(open + 1, site)
            for (g in GUARD.findAll(inside)) {
                if (innermost(open + 1 + g.range.first) == open && excludesSecrets(g.groupValues[1], kinds)) return true
            }
        }
        return false
    }

    /** Rules 1 and 2 over [files] (raw Swift by path), as `path:line: what`. */
    fun findings(files: Map<String, String>, kinds: Kinds): List<String> {
        val found = mutableListOf<String>()
        for ((path, text) in files.toSortedMap()) {
            val code = release(path, text)
            for (m in SWIFTUI_SECURE.findAll(code)) {
                found += "$path:${lineOf(code, m.range.first)}: a SwiftUI SecureField; a secret is drawn with the app's hardened field, hidden or shown"
            }
            if (!ROW_SCOPE.containsMatchIn(code)) continue
            val pairs = braces(code)
            for (m in SWIFTUI_PLAIN.findAll(code)) {
                if (!provenNotSecret(code, m.range.first, pairs, kinds)) {
                    found += "$path:${lineOf(code, m.range.first)}: a SwiftUI ${m.groupValues[1]} that a secret kind may reach"
                }
            }
        }
        return found
    }

    private class Struct(val name: String, val conformances: String, val body: String)

    private fun structs(code: String): List<Struct> {
        val pairs = braces(code)
        return Regex("""(?<![\w.])struct\s+(\w+)\s*(?:<[^>{]*>)?\s*:\s*([^{]*)\{""").findAll(code).mapNotNull { m ->
            val open = m.range.last
            val close = pairs[open] ?: return@mapNotNull null
            Struct(m.groupValues[1], m.groupValues[2], code.substring(open, close + 1))
        }.toList()
    }

    private fun constructs(body: String, names: Set<String>): Boolean =
        CALL.findAll(body).any { it.groupValues[1] in names && (it.range.first == 0 || body[it.range.first - 1] != '.') }

    /** The hardened one-line fields of [shipped] code by path, and the views that draw one and no SwiftUI field. */
    fun hardenedOneLine(shipped: Map<String, String>): Set<String> {
        val all = shipped.values.flatMap { structs(it) }
        val representable = Regex("""(?<!\w)UIViewRepresentable(?!\w)""")
        val hardened = all.filter { s ->
            representable.containsMatchIn(s.conformances) &&
                Regex("""(?<![\w.])harden\s*\(""").containsMatchIn(s.body) &&
                Regex("""func\s+makeUIView\s*\([^)]*\)\s*->\s*UITextField(?!\w)""").containsMatchIn(s.body)
        }.map { it.name }.toMutableSet()
        var grew = true
        while (grew) {
            grew = false
            for (s in all) {
                if (s.name in hardened || representable.containsMatchIn(s.conformances)) continue
                if (!Regex("""(?<!\w)View(?!\w)""").containsMatchIn(s.conformances)) continue
                if (constructs(s.body, hardened) && !SWIFTUI_SECURE.containsMatchIn(s.body) && !SWIFTUI_PLAIN.containsMatchIn(s.body)) {
                    hardened += s.name
                    grew = true
                }
            }
        }
        return hardened
    }

    /** Rule 3: the files that draw the rows' inputs draw a hardened one-line field. */
    fun rowsDrawAHardenedOneLineField(files: Map<String, String>): Boolean {
        val shipped = files.mapValues { (path, text) -> release(path, text) }
        val hardened = hardenedOneLine(shipped)
        return shipped.values.any { ROW_SCOPE.containsMatchIn(it) && constructs(it, hardened) }
    }

    /** Rule 4: what `harden` leaves on, for each of a UITextField and a UITextView. */
    fun hardenGaps(files: Map<String, String>): List<String> {
        val shipped = files.mapValues { (path, text) -> release(path, text) }
        val gaps = mutableListOf<String>()
        for (type in listOf("UITextField", "UITextView")) {
            val head = Regex("""func\s+harden\s*\(\s*_\s+\w+\s*:\s*$type\s*\)\s*\{""")
            val found = shipped.values.flatMap { code -> head.findAll(code).map { code to it.range.last }.toList() }
            if (found.size != 1) {
                gaps += "harden for a $type is declared ${found.size} times"
                continue
            }
            val (code, open) = found.single()
            val close = braces(code)[open] ?: fail("harden for a $type has no closing brace")
            val body = code.substring(open, close)
            for ((trait, value) in HARDENED) {
                if (!Regex("""\.$trait\s*=\s*\.$value(?!\w)""").containsMatchIn(body)) gaps += "harden for a $type does not set $trait to .$value"
            }
        }
        return gaps
    }

    /** RowNames' kind accessors, read from its Release code. */
    fun kinds(rowNames: String): Kinds {
        val code = release(ROW_NAMES, rowNames)
        val accessors = Regex("""static\s+var\s+(kind\w+)\s*:\s*IphoneInputKind\s*\{\s*IphoneInputKind\s*\.\s*(\w+)\s*\}""")
            .findAll(code).associate { it.groupValues[1] to it.groupValues[2] }
        val head = Regex("""static\s+func\s+isSecret\s*\([^)]*\)\s*->\s*Bool\s*\{""").find(code) ?: fail("RowNames has no isSecret")
        val close = braces(code)[head.range.last] ?: fail("RowNames.isSecret has no closing brace")
        val named = Regex("""(?<![\w])kind[A-Z]\w*""").findAll(code.substring(head.range.last, close)).map { it.value }.toSet()
        return Kinds(named, accessors.keys - named, named.mapNotNull { accessors[it] }.toSet())
    }

    /** The Swift case Kotlin/Native gives an entry of an enum: lower camel case, and `the` before a name that begins with `new`. */
    fun swiftCase(kotlinName: String): String {
        val parts = kotlinName.lowercase().split('_')
        val camel = parts.first() + parts.drop(1).joinToString("") { p -> p.replaceFirstChar { it.uppercase() } }
        return if (camel.startsWith("new")) "the" + camel.replaceFirstChar { it.uppercase() } else camel
    }

    /** Rule 6: what keeps the seam's `oneLineField` from being the row view's own field. */
    fun seamGaps(seam: String, files: Map<String, String>): List<String> {
        val seamCode = release(SEAM, seam)
        val shipped = files.mapValues { (path, text) -> release(path, text) }
        val rowInput = shipped[ROW_INPUT] ?: return listOf("$ROW_INPUT is not there")
        val head = Regex("""static\s+func\s+oneLineField\s*\(""").find(seamCode) ?: return listOf("the seam has no oneLineField")
        val open = seamCode.indexOf('{', head.range.last)
        val close = braces(seamCode)[open] ?: return listOf("the seam's oneLineField has no body")
        val body = seamCode.substring(open, close + 1)
        val gaps = mutableListOf<String>()
        if (SWIFTUI_SECURE.containsMatchIn(body) || SWIFTUI_PLAIN.containsMatchIn(body)) {
            gaps += "the seam's oneLineField draws a SwiftUI field itself"
        }
        val declared = shipped.values.flatMap { code ->
            Regex("""(?<![\w.])(?:struct|func)\s+(\w+)""").findAll(code).map { it.groupValues[1] }.toList()
        }.toSet()
        val excluded = hardenedOneLine(shipped) + setOf("SecretTextEditor", "RowKeys", "isHidden", "isSecret")
        val calledHere = CALL.findAll(body).map { it.groupValues[1] }.toSet()
        val calledByRow = CALL.findAll(rowInput).map { it.groupValues[1] }.toSet()
        val shared = (calledHere intersect calledByRow intersect declared) - excluded
        if (shared.isEmpty()) gaps += "the seam's oneLineField calls no view or function of the app that RowInputView calls too"
        return gaps
    }
}

class IphoneSecretFieldGuardTest {
    companion object {
        private val root: File by lazy { OldPathGuard.repoRoot() }
        private val app: Map<String, String> by lazy { SecretFieldGuard.appSwift(root) }
        private val kinds: SecretFieldGuard.Kinds by lazy {
            SecretFieldGuard.kinds(app[SecretFieldGuard.ROW_NAMES] ?: fail("no ${SecretFieldGuard.ROW_NAMES}"))
        }

        /** Fixed kinds for the sample texts, as RowNames names them. */
        private val SAMPLE_KINDS = SecretFieldGuard.Kinds(
            secret = setOf("kindOneTimeCode", "kindPassword", "kindNewPassword", "kindNoLearn"),
            notSecret = setOf("kindName", "kindEmail", "kindUsername", "kindAddress", "kindNumber", "kindSearch"),
            secretCases = setOf("oneTimeCode", "password", "theNewPassword", "noLearn"),
        )

        /** A hardened one-line field as SecretFields.swift draws one, cut short. */
        private val HARDENED_FIELD = """
            import SwiftUI
            import UIKit

            @MainActor
            private func harden(_ field: UITextField) {
                field.autocorrectionType = .no
                field.spellCheckingType = .no
                field.smartQuotesType = .no
                field.smartDashesType = .no
                field.smartInsertDeleteType = .no
                field.autocapitalizationType = .none
                field.inlinePredictionType = .no
                if #available(iOS 18.0, *) {
                    field.writingToolsBehavior = .none
                }
            }

            @MainActor
            private func harden(_ view: UITextView) {
                view.autocorrectionType = .no
                view.spellCheckingType = .no
                view.smartQuotesType = .no
                view.smartDashesType = .no
                view.smartInsertDeleteType = .no
                view.autocapitalizationType = .none
                view.inlinePredictionType = .no
                if #available(iOS 18.0, *) {
                    view.writingToolsBehavior = .none
                }
            }

            struct SecretTextField: UIViewRepresentable {
                let text: Binding<String>
                var secure: Bool

                func makeUIView(context: Context) -> UITextField {
                    let field = UITextField()
                    harden(field)
                    return field
                }

                func updateUIView(_ field: UITextField, context: Context) {
                    field.isSecureTextEntry = secure
                }
            }
        """.trimIndent()

        private const val FIELDS = "app-ios/Andvari/Support/SecretFields.swift"

        /** The row view with [field] as the body of its field. */
        private fun rowView(field: String): String = """
            |import SwiftUI
            |
            |struct RowInputView: View {
            |    let row: IphoneRow.Input
            |    let hidden: Bool
            |    let text: Binding<String>
            |
            |    var body: some View {
            |        field()
            |    }
            |
            |    @ViewBuilder
            |    private func field() -> some View {
            |${field.trimIndent().prependIndent("        ")}
            |    }
            |}
        """.trimMargin()

        private fun sample(rowInput: String): Map<String, String> = mapOf(FIELDS to HARDENED_FIELD, SecretFieldGuard.ROW_INPUT to rowInput)

        /** The line of [text] that holds [needle], counted from 1. */
        private fun lineIn(text: String, needle: String): Int {
            val at = text.indexOf(needle)
            if (at < 0) fail("the sample has no $needle")
            return text.substring(0, at).count { it == '\n' } + 1
        }

        /** What the iPhone's row view draws today for one line: a hidden secret in a SecureField, a shown one in a TextField. */
        private val TODAY = rowView(
            """
            if row.lines {
                SecretTextEditor(text: text)
            } else if hidden {
                SecureField("", text: text)
            } else {
                TextField("", text: text)
            }
            """,
        )

        /** Every secret kind, hidden or shown, in the hardened field; only the kinds that are no secret in a TextField. */
        private val HARDENED = rowView(
            """
            if row.lines {
                SecretTextEditor(text: text)
            } else if RowNames.isSecret(row.kind) || hidden {
                SecretTextField(text: text, secure: hidden)
            } else {
                TextField("", text: text)
            }
            """,
        )
    }

    // ---- The tree as it is ----

    @Test
    fun theAppsSwiftIsFound() {
        assertTrue(app.keys.count { it.startsWith("app-ios/Andvari/") } > 20, "the iPhone app's Swift: ${app.size} files")
        assertTrue(SecretFieldGuard.ROW_INPUT in app, "no ${SecretFieldGuard.ROW_INPUT}")
        assertTrue(SecretFieldGuard.ROW_NAMES in app, "no ${SecretFieldGuard.ROW_NAMES}")
    }

    @Test
    fun noSecretIsTypedIntoASwiftUIField() {
        assertEquals(emptyList(), SecretFieldGuard.findings(app, kinds))
    }

    @Test
    fun theRowsDrawTheHardenedOneLineField() {
        assertTrue(SecretFieldGuard.rowsDrawAHardenedOneLineField(app), "no file that draws the rows' inputs draws the hardened one-line field")
    }

    @Test
    fun hardenTurnsOffEveryTraitThatRewritesOrLearns() {
        assertEquals(emptyList(), SecretFieldGuard.hardenGaps(app))
    }

    @Test
    fun rowNamesIsSecretNamesEveryKindTheSharedCodeMarksSecret() {
        val shared = IphoneInputKind.entries.filter { it.secret }.map { SecretFieldGuard.swiftCase(it.name) }.toSet()
        assertEquals(
            setOf("oneTimeCode", "password", "theNewPassword", "noLearn", "masterPassword", "theNewMasterPassword"),
            shared,
            "the shared code's secret kinds",
        )
        assertEquals(shared, kinds.secretCases, "the kinds RowNames.isSecret names")
        assertTrue(kinds.notSecret.isNotEmpty(), "RowNames names no kind that is no secret")
    }

    @Test
    fun theMacsTestsReachTheRowViewsOwnField() {
        val seam = File(root, SecretFieldGuard.SEAM)
        assertTrue(seam.isFile, "no ${SecretFieldGuard.SEAM}")
        assertEquals(emptyList(), SecretFieldGuard.seamGaps(seam.readText(), app))
    }

    @Test
    fun theItemEditorsSecretFieldsAreOfASecretKind() {
        val login = IphoneItemEditRows.ownFields("login").associate { it.first to it.second.third }
        val card = IphoneItemEditRows.ownFields("card").associate { it.first to it.second.third }
        val secret = listOf(
            "a login's password" to login[IphoneTrustModel.EditField.PASSWORD],
            "a login's two-step secret" to login[IphoneTrustModel.EditField.TOTP],
            "a card's number" to card[IphoneTrustModel.EditField.CARD_NUMBER],
            "a card's security code" to card[IphoneTrustModel.EditField.CARD_CODE],
        )
        for ((what, kind) in secret) {
            assertTrue(kind?.secret == true, "$what is of kind $kind")
        }
        val plain = listOf(
            "a login's username" to login[IphoneTrustModel.EditField.USERNAME],
            "a login's address" to login[IphoneTrustModel.EditField.ADDRESS],
            "a card's holder" to card[IphoneTrustModel.EditField.CARDHOLDER],
            "a card's expiry month" to card[IphoneTrustModel.EditField.EXP_MONTH],
            "a card's expiry year" to card[IphoneTrustModel.EditField.EXP_YEAR],
            "a card's postal code" to card[IphoneTrustModel.EditField.POSTAL_CODE],
        )
        for ((what, kind) in plain) {
            assertTrue(kind != null && !kind.secret, "$what is of kind $kind")
        }
    }

    // ---- The rules on fixed sample texts ----

    @Test
    fun aTextFieldForAPasswordKindFails() {
        val text = rowView(
            """
            if row.kind == RowNames.kindPassword {
                TextField("", text: text)
            }
            """,
        )
        assertEquals(
            listOf("${SecretFieldGuard.ROW_INPUT}:${lineIn(text, "TextField(")}: a SwiftUI TextField that a secret kind may reach"),
            SecretFieldGuard.findings(sample(text), SAMPLE_KINDS),
        )
    }

    @Test
    fun todaysRowFieldFailsTwice() {
        assertEquals(
            listOf(
                "${SecretFieldGuard.ROW_INPUT}:${lineIn(TODAY, "SecureField(")}: a SwiftUI SecureField; a secret is drawn with the app's hardened field, hidden or shown",
                "${SecretFieldGuard.ROW_INPUT}:${lineIn(TODAY, "    TextField(")}: a SwiftUI TextField that a secret kind may reach",
            ),
            SecretFieldGuard.findings(sample(TODAY), SAMPLE_KINDS),
        )
        assertFalse(SecretFieldGuard.rowsDrawAHardenedOneLineField(sample(TODAY)), "today's row field draws no hardened one-line field")
    }

    @Test
    fun theHardenedFieldPasses() {
        assertEquals(emptyList(), SecretFieldGuard.findings(sample(HARDENED), SAMPLE_KINDS))
        assertTrue(SecretFieldGuard.rowsDrawAHardenedOneLineField(sample(HARDENED)))
        assertEquals(emptyList(), SecretFieldGuard.hardenGaps(sample(HARDENED)))
    }

    @Test
    fun aTextFieldForAnItemsNamePasses() {
        val text = rowView(
            """
            if row.kind == RowNames.kindName {
                TextField("", text: text)
            } else {
                SecretTextField(text: text, secure: hidden)
            }
            """,
        )
        assertEquals(emptyList(), SecretFieldGuard.findings(sample(text), SAMPLE_KINDS))
    }

    @Test
    fun aTextFieldAfterAGuardThatSendsEverySecretAwayPasses() {
        val text = """
            import SwiftUI

            struct RowInputView: View {
                let row: IphoneRow.Input
                let text: Binding<String>

                var body: some View {
                    plain()
                }

                private func plain() -> AnyView {
                    guard !RowNames.isSecret(row.kind) else {
                        return AnyView(SecretTextField(text: text, secure: false))
                    }
                    return AnyView(TextField("", text: text))
                }
            }
        """.trimIndent()
        assertEquals(emptyList(), SecretFieldGuard.findings(sample(text), SAMPLE_KINDS))
    }

    @Test
    fun aTextFieldInTheBranchAfterANegatedTestFails() {
        val text = rowView(
            """
            if !RowNames.isSecret(row.kind) {
                SecretTextField(text: text, secure: hidden)
            } else {
                TextField("", text: text)
            }
            """,
        )
        assertEquals(1, SecretFieldGuard.findings(sample(text), SAMPLE_KINDS).size)
    }

    @Test
    fun aTextFieldAfterABranchThatTakesOnlySomeSecretsFails() {
        val text = rowView(
            """
            if hidden && RowNames.isSecret(row.kind) {
                SecretTextField(text: text, secure: true)
            } else {
                TextField("", text: text)
            }
            """,
        )
        assertEquals(1, SecretFieldGuard.findings(sample(text), SAMPLE_KINDS).size)
    }

    @Test
    fun aTextFieldInsideTheBranchOfASecretKindFails() {
        val text = rowView(
            """
            if RowNames.isSecret(row.kind) {
                TextField("", text: text)
            } else {
                TextField("", text: text)
            }
            """,
        )
        assertEquals(1, SecretFieldGuard.findings(sample(text), SAMPLE_KINDS).size)
    }

    @Test
    fun aGuardInsideAnotherBlockProvesNothing() {
        val text = """
            import SwiftUI

            struct RowInputView: View {
                let row: IphoneRow.Input
                let text: Binding<String>

                var body: some View {
                    plain()
                }

                private func plain() -> AnyView {
                    if row.lines {
                        guard !RowNames.isSecret(row.kind) else {
                            return AnyView(EmptyView())
                        }
                    }
                    return AnyView(TextField("", text: text))
                }
            }
        """.trimIndent()
        assertEquals(1, SecretFieldGuard.findings(sample(text), SAMPLE_KINDS).size)
    }

    @Test
    fun aDebugBlockACommentAndQuotedTextAreNotRead() {
        val text = """
            import SwiftUI

            struct RowInputView: View {
                let row: IphoneRow.Input
                let hidden: Bool
                let text: Binding<String>
                static let words = "SecureField( and TextField( are words here"

                var body: some View {
                    // SecureField("", text: text) stood here once.
                    #if DEBUG
                    TextField("", text: text)
                    #endif
                    SecretTextField(text: text, secure: hidden)
                }
            }
        """.trimIndent()
        assertEquals(emptyList(), SecretFieldGuard.findings(sample(text), SAMPLE_KINDS))
    }

    @Test
    fun aSecureFieldOutsideTheRowsFailsAndAPlainTextFieldThereDoesNot() {
        val path = "app-ios/Andvari/Support/Boxes.swift"
        val text = """
            import SwiftUI

            struct PasswordBox: View {
                let text: Binding<String>

                var body: some View {
                    SecureField("Password", text: text)
                }
            }

            struct NameBox: View {
                let text: Binding<String>

                var body: some View {
                    TextField("Name", text: text)
                }
            }
        """.trimIndent()
        assertEquals(
            listOf("$path:${lineIn(text, "SecureField(")}: a SwiftUI SecureField; a secret is drawn with the app's hardened field, hidden or shown"),
            SecretFieldGuard.findings(mapOf(path to text), SAMPLE_KINDS),
        )
    }

    @Test
    fun aViewThatDrawsOnlyTheHardenedFieldCountsAsOne() {
        val line = """
            import SwiftUI

            struct RowSecretLine: View {
                let text: Binding<String>
                let hidden: Bool

                var body: some View {
                    SecretTextField(text: text, secure: hidden)
                }
            }
        """.trimIndent()
        val rows = rowView(
            """
            if RowNames.isSecret(row.kind) {
                RowSecretLine(text: text, hidden: hidden)
            }
            """,
        )
        val files = sample(rows) + ("app-ios/Andvari/Views/Rows/RowSecretLine.swift" to line)
        assertTrue(SecretFieldGuard.rowsDrawAHardenedOneLineField(files))
    }

    @Test
    fun aHardenThatLeavesSmartQuotesOnFails() {
        val loose = HARDENED_FIELD.replace("field.smartQuotesType = .no\n", "")
        assertEquals(
            listOf("harden for a UITextField does not set smartQuotesType to .no"),
            SecretFieldGuard.hardenGaps(mapOf(FIELDS to loose)),
        )
    }

    @Test
    fun rowNamesKindsAreReadFromIsSecret() {
        val text = """
            import AndvariCore

            enum RowNames {
                static var kindName: IphoneInputKind {
                    IphoneInputKind.name
                    // Other likely spelling: IphoneInputKind.name_
                }
                static var kindPassword: IphoneInputKind { IphoneInputKind.password }
                static var kindNoLearn: IphoneInputKind { IphoneInputKind.noLearn }

                static func isSecret(_ kind: IphoneInputKind) -> Bool {
                    kind == kindPassword || kind == kindNoLearn
                }
            }
        """.trimIndent()
        val read = SecretFieldGuard.kinds(text)
        assertEquals(setOf("kindPassword", "kindNoLearn"), read.secret)
        assertEquals(setOf("kindName"), read.notSecret)
        assertEquals(setOf("password", "noLearn"), read.secretCases)
        assertEquals("theNewPassword", SecretFieldGuard.swiftCase("NEW_PASSWORD"))
        assertEquals("oneTimeCode", SecretFieldGuard.swiftCase("ONE_TIME_CODE"))
    }

    @Test
    fun aSeamThatDrawsItsOwnFieldFailsAndOneThatCallsTheRowViewsFieldPasses() {
        val copied = """
            import SwiftUI

            enum SecretFieldSeam {
                static func oneLineField(kind: IphoneInputKind, eye: Bool, revealed: Bool, text: Binding<String>) -> AnyView {
                    let keys = RowKeys(kind)
                    if eye && !revealed {
                        return AnyView(SecureField("", text: text).keyboardType(keys.keyboard))
                    }
                    return AnyView(TextField("", text: text).keyboardType(keys.keyboard))
                }
            }
        """.trimIndent()
        val rowWithLine = rowView(
            """
            if row.lines {
                SecretTextEditor(text: text)
            } else {
                RowLineField(kind: row.kind, eye: row.eye, hidden: hidden, text: text)
            }
            """,
        )
        val lineField = """
            import SwiftUI

            struct RowLineField: View {
                let kind: IphoneInputKind
                let eye: Bool
                let hidden: Bool
                let text: Binding<String>

                var body: some View {
                    if RowNames.isSecret(kind) || hidden {
                        SecretTextField(text: text, secure: hidden)
                    } else {
                        TextField("", text: text)
                    }
                }
            }
        """.trimIndent()
        val aligned = """
            import SwiftUI

            enum SecretFieldSeam {
                static func oneLineField(kind: IphoneInputKind, eye: Bool, revealed: Bool, text: Binding<String>) -> AnyView {
                    AnyView(RowLineField(kind: kind, eye: eye, hidden: (eye || RowKeys.isHidden(kind)) && !revealed, text: text))
                }
            }
        """.trimIndent()
        val files = sample(rowWithLine) + ("app-ios/Andvari/Views/Rows/RowLineField.swift" to lineField)
        assertEquals(
            listOf(
                "the seam's oneLineField draws a SwiftUI field itself",
                "the seam's oneLineField calls no view or function of the app that RowInputView calls too",
            ),
            SecretFieldGuard.seamGaps(copied, files),
        )
        assertEquals(emptyList(), SecretFieldGuard.seamGaps(aligned, files))
        assertEquals(emptyList(), SecretFieldGuard.findings(files, SAMPLE_KINDS))
    }
}
