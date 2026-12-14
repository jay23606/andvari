// A release refuses while any line a person reads still waits for its approved words.
//
// Such a line carries a placeholder in the source until the wording tool writes the approved words in:
//   * the shared code (core): an entry of an enum that declares `awaitingOwner: Boolean` (CopyKey) whose value for it is
//     anything but `false` (given by name, by place or by the declared default; the flag decides, also where words
//     already stand beside a gloss);
//   * the shared code, Android and the desktop: an entry of an enum that declares `words: String?` (each app's
//     Placeholder, the iPhone's IphonePlaceholder) that gives no words, gives `null`, or gives only white space;
//   * the web (web/src, web/public), the extension (extension/src and the scripts its build copies), the command-line
//     tool (tools/andvari-cli) and the server image (server, tools/recovery-cli): a string literal, a template or a
//     page's text whose words hold the mark U+27E6, escapes read;
//   * every client: a line of a text file that ships (a page, a style sheet, a resource, a manifest, a note: the web's
//     index.html, the pages and manifests the extension's build copies, the self-host guide and deploy files the server
//     image serves or runs) that holds the mark.
// Shipped sources only: a Kotlin module's source sets but its test, fixture, stand-in, tripwire and debug ones; in the
// web and the extension every file but a test file (`*.test.*`, `*.spec.*`, `*.testkit.*`, `*.testserver.*`) or one
// under a `testing`, `journeys`, `e2e`, `test`, `tests` or `test-pages` folder. Comments of code are never read.
//
// `checkReleaseWording` (applied at the root) is the refusal: a text scan of the tree, no compiled code. The release
// tasks depend on it: Android's preReleaseBuild, the desktop's installers and distributables, the command-line tool's
// jar and distribution archives; scripts/publish-image.sh runs it before it builds the server image, which carries the
// web app, inside the image build: the Dockerfile's `wording` stage (docker buildx build --target wording) runs it over
// the whole build context with this tree's settings, exporting nothing, so the image's build host needs only docker.
// The server's own jar task is not guarded: only publish-image.sh ships it, and the drills and test suites build it.
// Ordinary builds and tests never run it, as the tree carries placeholders until the words come.
// `checkReleaseWordingScan` proves the scan on a tree of its own making first, every time the refusal runs.

import java.io.File
import java.nio.file.Files

val wordingMark: Char = Char(0x27E6)

/** One token of a source file: 'i' a name, 's' a string's own text (escapes read, `${…}` left out), 'p' one character. */
class WordingToken(val kind: Char, var text: String, val line: Int) {
    fun isP(s: String) = kind == 'p' && text == s
    fun isName(s: String) = kind == 'i' && text == s
}

/** Kotlin's tokens. Comments (nested block comments too) are skipped; a string's `${…}` is read as code after it. */
class KotlinWordingLexer(private val src: String) {
    private val tokens = ArrayList<WordingToken>()
    private var i = 0
    private var line = 1

    fun run(): List<WordingToken> {
        code(inTemplate = false)
        return tokens
    }

    private fun code(inTemplate: Boolean) {
        var depth = 0
        while (i < src.length) {
            val c = src[i]
            when {
                c == '\n' -> { line++; i++ }
                c.isWhitespace() -> i++
                src.startsWith("//", i) -> while (i < src.length && src[i] != '\n') i++
                src.startsWith("/*", i) -> blockComment()
                src.startsWith("\"\"\"", i) -> string(raw = true)
                c == '"' -> string(raw = false)
                c == '\'' -> charLiteral()
                c == '`' -> {
                    val end = src.indexOf('`', i + 1).let { if (it < 0) src.length else it }
                    tokens.add(WordingToken('i', src.substring(i + 1, end), line))
                    i = end + 1
                }
                c.isLetter() || c == '_' -> {
                    val s = i
                    while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                    tokens.add(WordingToken('i', src.substring(s, i), line))
                }
                c.isDigit() -> {
                    val s = i
                    while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_' || (src[i] == '.' && i + 1 < src.length && src[i + 1].isDigit()))) i++
                    tokens.add(WordingToken('n', src.substring(s, i), line))
                }
                else -> {
                    if (inTemplate && c == '{') depth++
                    if (inTemplate && c == '}') {
                        if (depth == 0) { i++; return }
                        depth--
                    }
                    tokens.add(WordingToken('p', c.toString(), line))
                    i++
                }
            }
        }
    }

    private fun blockComment() {
        var d = 0
        while (i < src.length) {
            when {
                src.startsWith("/*", i) -> { d++; i += 2 }
                src.startsWith("*/", i) -> { d--; i += 2; if (d == 0) return }
                else -> { if (src[i] == '\n') line++; i++ }
            }
        }
    }

    private fun charLiteral() {
        val at = line
        i++
        while (i < src.length && src[i] != '\'' && src[i] != '\n') { if (src[i] == '\\') i++; i++ }
        if (i < src.length && src[i] == '\'') i++
        tokens.add(WordingToken('n', "", at))
    }

    private fun string(raw: Boolean) {
        val tok = WordingToken('s', "", line)
        tokens.add(tok)
        val sb = StringBuilder()
        i += if (raw) 3 else 1
        while (i < src.length) {
            val c = src[i]
            if (raw && src.startsWith("\"\"\"", i)) {
                i += 3
                while (i < src.length && src[i] == '"') { sb.append('"'); i++ }
                break
            }
            if (!raw && c == '"') { i++; break }
            if (!raw && c == '\n') break
            if (!raw && c == '\\' && i + 1 < src.length) {
                if (src[i + 1] == 'u' && i + 6 <= src.length) {
                    sb.append(src.substring(i + 2, i + 6).toIntOrNull(16)?.toChar() ?: '?')
                    i += 6
                } else {
                    sb.append(src[i + 1])
                    i += 2
                }
                continue
            }
            if (c == '$' && i + 1 < src.length && src[i + 1] == '{') { i += 2; code(inTemplate = true); continue }
            if (c == '\n') line++
            sb.append(c)
            i++
        }
        tok.text = sb.toString()
    }
}

/**
 * TypeScript's and JavaScript's tokens. Comments are skipped; a template's `${…}` is read as code after it; a pattern
 * (`/…/`) is one token, never a string; a quote with no end on its line is a page's apostrophe, one character of code.
 */
class ScriptWordingLexer(private val src: String) {
    private val tokens = ArrayList<WordingToken>()
    private var last: WordingToken? = null
    private var i = 0
    private var line = 1
    private val patternAfterWords = setOf("return", "typeof", "instanceof", "in", "of", "new", "delete", "void", "throw", "case", "do", "else", "yield", "await")
    private val patternAfterChars = "(,=:[!&|?{};+-*%<>~^"

    fun run(): List<WordingToken> {
        code(inTemplate = false)
        return tokens
    }

    private fun add(t: WordingToken) {
        tokens.add(t)
        last = t
    }

    private fun patternAllowed(): Boolean {
        val t = last ?: return true
        return when (t.kind) {
            'i' -> t.text in patternAfterWords
            'p' -> t.text.length == 1 && t.text[0] in patternAfterChars
            else -> false
        }
    }

    private fun code(inTemplate: Boolean) {
        var depth = 0
        while (i < src.length) {
            val c = src[i]
            when {
                c == '\n' -> { line++; i++ }
                c.isWhitespace() -> i++
                src.startsWith("//", i) -> while (i < src.length && src[i] != '\n') i++
                src.startsWith("/*", i) -> {
                    val end = src.indexOf("*/", i + 2).let { if (it < 0) src.length else it + 2 }
                    for (k in i until end) if (src[k] == '\n') line++
                    i = end
                }
                c == '"' || c == '\'' -> quoted(c)
                c == '`' -> template()
                c == '/' && patternAllowed() && pattern() -> Unit
                c.isLetter() || c == '_' || c == '$' -> {
                    val s = i
                    while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '$')) i++
                    add(WordingToken('i', src.substring(s, i), line))
                }
                c.isDigit() -> {
                    val s = i
                    while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '.')) i++
                    add(WordingToken('n', src.substring(s, i), line))
                }
                else -> {
                    if (inTemplate && c == '{') depth++
                    if (inTemplate && c == '}') {
                        if (depth == 0) { i++; return }
                        depth--
                    }
                    add(WordingToken('p', c.toString(), line))
                    i++
                }
            }
        }
    }

    /** Reads the escape at [j] (a backslash) into [sb]; returns where the text goes on. */
    private fun escape(j: Int, sb: StringBuilder): Int {
        val n = src[j + 1]
        if (n == 'u') {
            if (j + 2 < src.length && src[j + 2] == '{') {
                val end = src.indexOf('}', j + 3)
                if (end > 0) {
                    src.substring(j + 3, end).toIntOrNull(16)?.let { cp -> runCatching { sb.appendCodePoint(cp) } }
                    return end + 1
                }
            } else if (j + 6 <= src.length) {
                src.substring(j + 2, j + 6).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                return j + 6
            }
        }
        if (n == '\n') line++
        sb.append(n)
        return j + 2
    }

    private fun quoted(q: Char) {
        val sb = StringBuilder()
        var j = i + 1
        while (j < src.length) {
            val c = src[j]
            if (c == q) {
                add(WordingToken('s', sb.toString(), line))
                i = j + 1
                return
            }
            if (c == '\n') break
            if (c == '\\' && j + 1 < src.length) { j = escape(j, sb); continue }
            sb.append(c)
            j++
        }
        add(WordingToken('p', q.toString(), line))
        i++
    }

    private fun template() {
        val tok = WordingToken('s', "", line)
        add(tok)
        val sb = StringBuilder()
        i++
        while (i < src.length) {
            val c = src[i]
            if (c == '`') { i++; break }
            if (c == '\\' && i + 1 < src.length) { i = escape(i, sb); continue }
            if (c == '$' && i + 1 < src.length && src[i + 1] == '{') { i += 2; code(inTemplate = true); continue }
            if (c == '\n') line++
            sb.append(c)
            i++
        }
        tok.text = sb.toString()
        last = tok
    }

    private fun pattern(): Boolean {
        var j = i + 1
        var inClass = false
        while (j < src.length) {
            val c = src[j]
            when {
                c == '\n' -> return false
                c == '\\' -> j += 2
                c == '[' -> { inClass = true; j++ }
                c == ']' -> { inClass = false; j++ }
                c == '/' && !inClass -> {
                    j++
                    while (j < src.length && src[j].isLetter()) j++
                    add(WordingToken('r', "", line))
                    i = j
                    return true
                }
                else -> j++
            }
        }
        return false
    }
}

/** A line a person reads that waits for its approved words: [path] from the tree's root, its [line] and its [name]. */
data class WordingPlaceholder(val client: String, val path: String, val line: Int, val name: String) {
    override fun toString() = "$path:$line $name"
}

/** The arguments of the group that opens at [open] ("("), split at its own commas, and where the text goes on after it. */
fun wordingGroup(tokens: List<WordingToken>, open: Int): Pair<List<List<WordingToken>>, Int> {
    val args = ArrayList<List<WordingToken>>()
    var cur = ArrayList<WordingToken>()
    var depth = 0
    var k = open
    while (k < tokens.size) {
        val t = tokens[k]
        if (t.kind == 'p' && t.text in listOf("(", "[", "{")) {
            depth++
            if (depth > 1) cur.add(t)
        } else if (t.kind == 'p' && t.text in listOf(")", "]", "}")) {
            depth--
            if (depth == 0) {
                if (cur.isNotEmpty()) args.add(cur)
                return args to k + 1
            }
            cur.add(t)
        } else if (depth == 1 && t.isP(",")) {
            if (cur.isNotEmpty()) args.add(cur)
            cur = ArrayList()
        } else {
            cur.add(t)
        }
        k++
    }
    if (cur.isNotEmpty()) args.add(cur)
    return args to tokens.size
}

/**
 * The entries of every enum that declares `awaitingOwner: Boolean` or `words: String?` whose value for it says the
 * entry still waits for its words, as (the entry's token, "Enum.ENTRY").
 */
fun wordingEnumPlaceholders(tokens: List<WordingToken>): List<Pair<WordingToken, String>> {
    class Param(val name: String, val waits: (List<WordingToken>?) -> Boolean, val index: Int, val default: List<WordingToken>?)
    val out = ArrayList<Pair<WordingToken, String>>()
    var k = 0
    while (k + 2 < tokens.size) {
        if (!(tokens[k].isName("enum") && tokens[k + 1].isName("class"))) { k++; continue }
        val enumName = tokens[k + 2].text
        var j = k + 3
        while (j < tokens.size && !tokens[j].isP("(") && !tokens[j].isP("{")) j++
        if (j >= tokens.size || !tokens[j].isP("(")) { k = j; continue }
        val (params, afterParams) = wordingGroup(tokens, j)
        val watched = params.withIndex().mapNotNull { (n, p) ->
            var depth = 0
            var colon = -1
            var eq = -1
            for ((m, t) in p.withIndex()) {
                if (t.kind == 'p' && t.text in listOf("(", "[", "{", "<")) depth++
                if (t.kind == 'p' && t.text in listOf(")", "]", "}", ">")) depth--
                if (depth == 0 && colon < 0 && t.isP(":")) colon = m
                if (depth == 0 && colon >= 0 && eq < 0 && t.isP("=")) eq = m
            }
            if (colon < 1) return@mapNotNull null
            val name = p.subList(0, colon).lastOrNull { it.kind == 'i' }?.text
            val type = p.subList(colon + 1, if (eq < 0) p.size else eq).joinToString("") { it.text }
            val default = if (eq < 0) null else p.subList(eq + 1, p.size)
            when {
                name == "awaitingOwner" && type == "Boolean" ->
                    Param(name, { v -> v != null && !(v.size == 1 && v[0].isName("false")) }, n, default)
                // No words, `null`, or a text of nothing but white space: a blank line tells a person nothing.
                name == "words" && type == "String?" ->
                    Param(name, { v -> v == null || (v.size == 1 && (v[0].isName("null") || (v[0].kind == 's' && v[0].text.isBlank()))) }, n, default)
                else -> null
            }
        }
        var b = afterParams
        while (b < tokens.size && !tokens[b].isP("{")) b++
        k = b + 1
        if (watched.isEmpty()) continue
        var e = b + 1
        while (e < tokens.size) {
            while (e < tokens.size && tokens[e].isP("@")) {
                e++
                if (e < tokens.size && tokens[e].kind == 'i') e++
                while (e + 1 < tokens.size && (tokens[e].isP(".") || tokens[e].isP(":")) && tokens[e + 1].kind == 'i') e += 2
                if (e < tokens.size && tokens[e].isP("(")) e = wordingGroup(tokens, e).second
            }
            if (e >= tokens.size || tokens[e].kind != 'i') break
            val entry = tokens[e]
            e++
            var args: List<List<WordingToken>> = emptyList()
            if (e < tokens.size && tokens[e].isP("(")) {
                val g = wordingGroup(tokens, e)
                args = g.first
                e = g.second
            }
            if (e < tokens.size && tokens[e].isP("{")) e = wordingGroup(tokens, e).second
            val named = HashMap<String, List<WordingToken>>()
            val positional = ArrayList<List<WordingToken>>()
            for (a in args) {
                if (a.size >= 2 && a[0].kind == 'i' && a[1].isP("=") && !(a.size > 2 && a[2].isP("="))) named[a[0].text] = a.subList(2, a.size)
                else positional.add(a)
            }
            if (watched.any { p -> p.waits(named[p.name] ?: positional.getOrNull(p.index) ?: p.default) }) {
                out.add(entry to "$enumName.${entry.text}")
            }
            if (e < tokens.size && tokens[e].isP(",")) { e++; continue }
            break
        }
        k = maxOf(k, e)
    }
    return out
}

/**
 * Every string literal, template and stray character of code whose words hold the mark, as (its token, the name of the
 * innermost declaration that holds it, or "-"). [declarations] are the words that declare a name.
 */
fun wordingMarkedLiterals(tokens: List<WordingToken>, declarations: Set<String>): List<Pair<WordingToken, String>> {
    val out = ArrayList<Pair<WordingToken, String>>()
    val names = ArrayList<Pair<String, Int>>()
    var depth = 0
    for ((k, t) in tokens.withIndex()) {
        when {
            t.isP("{") -> depth++
            t.isP("}") -> { depth--; names.removeAll { it.second > depth } }
            t.kind == 'i' && t.text in declarations -> {
                var name: String? = null
                var m = k + 1
                while (m < tokens.size && m <= k + 24) {
                    val u = tokens[m]
                    if (u.kind == 'i') name = u.text
                    if (t.text != "fun" && t.text != "function" && name != null) break
                    if (u.isP("(") || u.isP("=") || u.isP("{")) break
                    m++
                }
                if (name != null) {
                    names.removeAll { it.second >= depth }
                    names.add(name to depth)
                }
            }
            (t.kind == 's' && wordingMark in t.text) || t.isP(wordingMark.toString()) -> out.add(t to (names.lastOrNull()?.first ?: "-"))
        }
    }
    return out
}

/**
 * The clients, each with where its shipped sources lie and how its placeholders are found. The server image carries the
 * server, recovery-cli, the web app and the self-host guide and deploy files that the server serves under /selfhost.
 */
val wordingKotlinModules = listOf(
    "core" to "shared code", "app-android" to "Android", "app-desktop" to "desktop", "tools/andvari-cli" to "tool",
    "server" to "server", "tools/recovery-cli" to "server",
)
/** The Kotlin clients whose string literals are their lines: a literal that holds the mark is a placeholder. */
val wordingLiteralClients = setOf("tool", "server")
val wordingScriptFolders = listOf("web/src" to "web", "web/public" to "web", "extension/src" to "extension")
/** Single files that ship as they are: the web's page, and what the server image serves or prints. */
val wordingShippedFiles = listOf(
    "web/index.html" to "web",
    "docs/self-hosting.md" to "server",
    "deploy/docker-compose.yml" to "server",
    "deploy/docker-compose.caddy.yml" to "server",
    "deploy/andvari.env.template" to "server",
    "deploy/docker-entrypoint.sh" to "server",
)
/** The files directly in the extension's folder that its build copies into every package (build.mjs). */
val wordingExtensionRootFile = Regex("""\.(html|css|js|txt)$|^manifest[a-z.]*\.json$""")
val wordingClientOrder = listOf("shared code", "Android", "desktop", "web", "extension", "tool", "server")
val wordingScriptTestFolders = setOf("testing", "journeys", "e2e", "__tests__", "test", "tests", "test-pages", "node_modules")
val wordingScriptTestName = Regex("""\.(test|spec|testkit|testserver)\.""")
val wordingScriptFile = Regex("""\.(ts|tsx|js|jsx|mjs|cjs|mts|cts)$""")
/** A page, a style sheet, a resource or a note: a line of it that holds the mark is a placeholder. */
val wordingTextFile = Regex("""\.(html|htm|css|txt|json|webmanifest|xml|svg|properties|yml|yaml)$""")

/** The numbers of the lines of a shipped text file that hold the mark. */
fun wordingMarkedLines(text: String): List<Int> = text.split('\n').withIndex().filter { wordingMark in it.value }.map { it.index + 1 }

/** A Kotlin source set that ships: none of its tests, test fixtures, stand-ins, tripwire or the debug build's. */
fun wordingShippedSourceSet(name: String): Boolean = listOf("test", "fixture", "standin", "tripwire", "debug").none { it in name.lowercase() }

fun wordingFiles(dir: File): List<File> = if (!dir.isDirectory) emptyList() else dir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList()

/** Every placeholder in the shipped sources of the tree at [tree]. */
fun releaseWordingScan(tree: File): List<WordingPlaceholder> {
    val found = ArrayList<WordingPlaceholder>()
    fun rel(f: File) = f.relativeTo(tree).invariantSeparatorsPath
    fun text(f: File, client: String) = wordingMarkedLines(f.readText()).forEach { found.add(WordingPlaceholder(client, rel(f), it, "text")) }
    fun script(f: File, client: String) =
        wordingMarkedLiterals(ScriptWordingLexer(f.readText()).run(), setOf("const", "let", "var", "function", "class"))
            .forEach { (t, name) -> found.add(WordingPlaceholder(client, rel(f), t.line, name)) }
    fun scriptOrText(f: File, client: String) = when {
        wordingScriptFile.containsMatchIn(f.name) -> script(f, client)
        wordingTextFile.containsMatchIn(f.name) -> text(f, client)
        else -> Unit
    }
    for ((module, client) in wordingKotlinModules) {
        val sets = File(tree, "$module/src").listFiles()?.filter { it.isDirectory && wordingShippedSourceSet(it.name) }?.sortedBy { it.name } ?: emptyList()
        for (f in sets.flatMap { wordingFiles(it) }) {
            if (!f.name.endsWith(".kt")) {
                if (wordingTextFile.containsMatchIn(f.name)) text(f, client)
                continue
            }
            val tokens = KotlinWordingLexer(f.readText()).run()
            val hits = wordingEnumPlaceholders(tokens) +
                if (client in wordingLiteralClients) wordingMarkedLiterals(tokens, setOf("val", "var", "fun", "class", "object")) else emptyList()
            hits.forEach { (t, name) -> found.add(WordingPlaceholder(client, rel(f), t.line, name)) }
        }
    }
    for ((folder, client) in wordingScriptFolders) {
        val root = File(tree, folder)
        for (f in wordingFiles(root)) {
            val parts = f.relativeTo(root).invariantSeparatorsPath.split("/")
            if (parts.dropLast(1).any { it in wordingScriptTestFolders } || wordingScriptTestName.containsMatchIn(parts.last())) continue
            scriptOrText(f, client)
        }
    }
    File(tree, "extension").listFiles()?.filter { it.isFile && wordingExtensionRootFile.containsMatchIn(it.name) }?.forEach { scriptOrText(it, "extension") }
    for ((path, client) in wordingShippedFiles) File(tree, path).takeIf { it.isFile }?.let { text(it, client) }
    return found.sortedWith(compareBy({ wordingClientOrder.indexOf(it.client) }, { it.path }, { it.line }))
}

fun releaseWordingCounts(found: List<WordingPlaceholder>): String =
    wordingClientOrder.joinToString(", ") { c -> "$c ${found.count { it.client == c }}" }

/** Why a release must not be made from these sources, naming the first 50 placeholders, or null. */
fun releaseWordingRefusal(found: List<WordingPlaceholder>): String? {
    if (found.isEmpty()) return null
    val more = if (found.size > 50) "\n  ... and ${found.size - 50} more, ${found.size} in all" else ""
    return "${found.size} line(s) a person reads still wait for their approved words (${releaseWordingCounts(found)}): " +
        "no release may be made while the source holds one, and the wording tool writes the approved words in:\n" +
        found.take(50).joinToString("\n") { "  $it" } + more
}

/** A small tree with every form the scan must find, and every place it must leave alone. */
val wordingFixture: Map<String, String> = mapOf(
    "core/src/commonMain/kotlin/f/Copy.kt" to """
        package f
        // A comment that names ⟦ and awaitingOwner = true is no entry.
        enum class CopyKey(
            val english: String,
            /** awaitingOwner = true, in a comment. */
            val awaitingOwner: Boolean = false,
        ) {
            DONE("Words."),
            @Suppress("unused")
            MARKED("⟦gloss⟧", awaitingOwner = true),
            TIGHT("⟦gloss, with (brackets)⟧", awaitingOwner=true),
            SPREAD(
                "⟦gloss over lines⟧",
                awaitingOwner = true,
            ),
            BY_PLACE("Words with ⟦a clause⟧", true),
            FLAG_OFF("⟦a gloss whose flag is off⟧", awaitingOwner = false),
            TEMPLATED("${'$'}{"a"} words"),
            ;
            val shown: String get() = if (awaitingOwner) "⟦" + english + "⟧" else english
        }
    """.trimIndent(),
    "core/src/iosMain/kotlin/f/Phone.kt" to """
        package f
        enum class IphonePlaceholder(val gloss: String, val words: String? = null) { WAITS("g"), HAS("g", words = "W") }
    """.trimIndent(),
    "core/src/commonTest/kotlin/f/CopyTest.kt" to """
        package f
        enum class TestKey(val english: String, val awaitingOwner: Boolean = false) { IN_TEST("⟦t⟧", awaitingOwner = true) }
    """.trimIndent(),
    "core/src/jvmTripwire/kotlin/f/Trip.kt" to """
        package f
        enum class TripKey(val english: String, val awaitingOwner: Boolean = false) { IN_TRIPWIRE("⟦t⟧", awaitingOwner = true) }
    """.trimIndent(),
    "app-android/src/main/kotlin/f/UiText.kt" to """
        package f
        enum class Placeholder(val gloss: String, val words: String? = null) {
            NO_WORDS("gloss"),
            NULL_WORDS("gloss", words = null),
            SPREAD_NO_WORDS(
                "gloss over lines",
            ),
            WORDED("gloss", words = "Words"),
            WORDED_BY_PLACE("gloss", "Words"),
            WORDED_SPREAD(
                "gloss",
                words = "Words, (with) brackets",
            ),
            EMPTY_WORDS("gloss", words = ""),
            BLANK_WORDS("gloss", words = "  "),
            EMPTY_BY_PLACE("gloss", ""),
            WORDED_BY_TEMPLATE("gloss", words = "${'$'}{"x"}"),
        }
        fun draw(p: Placeholder): String = if (p.words == null) "⟦" + p.gloss + "⟧" else p.words
    """.trimIndent(),
    "app-android/src/debug/kotlin/f/Debug.kt" to """
        package f
        enum class Placeholder(val gloss: String, val words: String? = null) { IN_DEBUG("g") }
    """.trimIndent(),
    "app-android/src/test/kotlin/f/UiTextTest.kt" to """
        package f
        enum class Placeholder(val gloss: String, val words: String? = null) { IN_TEST("g") }
    """.trimIndent(),
    "app-desktop/src/main/kotlin/f/UiText.kt" to """
        package f
        enum class Placeholder(val gloss: String, val words: String? = null) { DESK("g") }
        internal enum class RequestState(val words: Placeholder) { STATE(Placeholder.DESK) }
    """.trimIndent(),
    "app-desktop/src/test/kotlin/f/UiTextTest.kt" to """
        package f
        enum class Placeholder(val gloss: String, val words: String? = null) { IN_TEST("g") }
    """.trimIndent(),
    "web/src/ui/copy.ts" to """
        /** A doc comment that holds ⟦ is no line. */
        export const DONE = "Words.";
        export const MARKED = "⟦gloss⟧";
        export const SPREAD =
          "⟦gloss over lines⟧";
        export const TEMPLATED = `⟦gloss for ${'$'}{"{0}"}⟧`;
        export const SINGLE = '⟦gloss⟧';
        const QUOTES = /["'`]/g; // a pattern with quotes in it
        export const AFTER_PATTERN = "⟦after a pattern⟧";
        export function strip(s: string): string { return s.replace(/⟦|⟧/g, "").replace(QUOTES, ""); }
    """.trimIndent(),
    "web/src/ui/View.tsx" to """
        export const View = () => <p>Don't ⟦say this⟧</p>;
    """.trimIndent(),
    "web/src/ui/copy.test.ts" to """
        export const IN_TEST = "⟦t⟧";
    """.trimIndent(),
    "web/src/ui/view.testkit.ts" to """
        export const IN_KIT = "⟦t⟧";
    """.trimIndent(),
    "web/src/journeys/harness.ts" to """
        export const IN_JOURNEY = "⟦t⟧";
    """.trimIndent(),
    "extension/src/errors.ts" to """
        export const EXT = "\${""}u27E6by its escape\${""}u27E7";
    """.trimIndent(),
    "extension/src/testing/kit.ts" to """
        export const IN_KIT = "⟦t⟧";
    """.trimIndent(),
    "tools/andvari-cli/src/main/kotlin/f/Restore.kt" to """
        package f
        object Lines {
            const val REFUSED = "⟦gloss⟧"
            fun left(n: Int): String = "  ⟦Left out: ${'$'}n items⟧"
            fun named(ids: List<String>) = "${'$'}{ids.joinToString(", ") { "“${'$'}it”" }} ⟦names no vault⟧"
            // ⟦ in a comment is no line
            const val PLAIN = "Words."
            val escaped = "\${""}u27E6by its escape\${""}u27E7"
        }
    """.trimIndent(),
    "tools/andvari-cli/src/test/kotlin/f/RestoreTest.kt" to """
        package f
        const val IN_TEST = "⟦t⟧"
    """.trimIndent(),
    "tools/andvari-cli/src/testFixtures/kotlin/f/Fixture.kt" to """
        package f
        const val IN_FIXTURE = "⟦t⟧"
    """.trimIndent(),
    "app-android/src/main/res/values/strings.xml" to """
        <resources><string name="shown">⟦gloss⟧</string></resources>
    """.trimIndent(),
    "app-android/src/debug/res/values/strings.xml" to """
        <resources><string name="in_debug">⟦t⟧</string></resources>
    """.trimIndent(),
    "server/src/main/kotlin/f/Mail.kt" to """
        package f
        object Mail {
            /** ⟦ in a doc comment is no line. */
            const val PARAGRAPH =
                "⟦Says: someone asked for help⟧ " +
                    "and more words."
            const val PLAIN = "Words."
        }
    """.trimIndent(),
    "server/src/main/resources/mail/notice.html" to """
        <p>⟦a template's gloss⟧</p>
    """.trimIndent(),
    "server/src/test/kotlin/f/MailTest.kt" to """
        package f
        const val IN_TEST = "⟦t⟧"
    """.trimIndent(),
    "server/src/test/resources/page.html" to """
        <p>⟦t⟧</p>
    """.trimIndent(),
    "tools/recovery-cli/src/main/kotlin/f/Keygen.kt" to """
        package f
        const val SHEET = "⟦gloss⟧"
    """.trimIndent(),
    "tools/recovery-cli/src/test/kotlin/f/KeygenTest.kt" to """
        package f
        const val IN_TEST = "⟦t⟧"
    """.trimIndent(),
    "deploy/docker-entrypoint.sh" to """
        echo "⟦gloss⟧" >&2
    """.trimIndent(),
    "docs/self-hosting.md" to """
        ⟦gloss of a step⟧
    """.trimIndent(),
    "docs/design/notes.md" to """
        ⟦not packed⟧
    """.trimIndent(),
    "extension/popup.html" to """
        <!doctype html>
        <p>⟦gloss⟧</p>
    """.trimIndent(),
    "extension/INSTALL.txt" to """
        ⟦gloss⟧
    """.trimIndent(),
    "extension/manifest.firefox.json" to """
        { "description": "⟦gloss⟧" }
    """.trimIndent(),
    "extension/theme-boot.js" to """
        // ⟦ in a comment is no line
        const THEME = "dark";
    """.trimIndent(),
    "extension/README.md" to """
        ⟦not packed⟧
    """.trimIndent(),
    "extension/package.json" to """
        { "description": "⟦not packed⟧" }
    """.trimIndent(),
    "extension/test-pages/login.html" to """
        <p>⟦t⟧</p>
    """.trimIndent(),
    "extension/src/testing/page.html" to """
        <p>⟦t⟧</p>
    """.trimIndent(),
    "web/index.html" to """
        <!doctype html>
        <noscript>⟦gloss⟧</noscript>
    """.trimIndent(),
    "web/public/manifest.webmanifest" to """
        { "description": "⟦gloss⟧" }
    """.trimIndent(),
    "web/public/theme-boot.js" to """
        const NOTE = "⟦gloss⟧";
    """.trimIndent(),
    "web/src/ui/styles.css" to """
        .gap::after { content: "⟦gloss⟧"; }
    """.trimIndent(),
    "web/src/ui/view.test.html" to """
        <p>⟦t⟧</p>
    """.trimIndent(),
    "web/src/journeys/page.html" to """
        <p>⟦t⟧</p>
    """.trimIndent(),
)

/** What the scan must find in [wordingFixture], as "client path name", and nothing else. */
val wordingFixtureFinds: List<String> = listOf(
    "shared code core/src/commonMain/kotlin/f/Copy.kt CopyKey.MARKED",
    "shared code core/src/commonMain/kotlin/f/Copy.kt CopyKey.TIGHT",
    "shared code core/src/commonMain/kotlin/f/Copy.kt CopyKey.SPREAD",
    "shared code core/src/commonMain/kotlin/f/Copy.kt CopyKey.BY_PLACE",
    "shared code core/src/iosMain/kotlin/f/Phone.kt IphonePlaceholder.WAITS",
    "Android app-android/src/main/kotlin/f/UiText.kt Placeholder.NO_WORDS",
    "Android app-android/src/main/kotlin/f/UiText.kt Placeholder.NULL_WORDS",
    "Android app-android/src/main/kotlin/f/UiText.kt Placeholder.SPREAD_NO_WORDS",
    "Android app-android/src/main/kotlin/f/UiText.kt Placeholder.EMPTY_WORDS",
    "Android app-android/src/main/kotlin/f/UiText.kt Placeholder.BLANK_WORDS",
    "Android app-android/src/main/kotlin/f/UiText.kt Placeholder.EMPTY_BY_PLACE",
    "Android app-android/src/main/res/values/strings.xml text",
    "desktop app-desktop/src/main/kotlin/f/UiText.kt Placeholder.DESK",
    "web web/index.html text",
    "web web/public/manifest.webmanifest text",
    "web web/public/theme-boot.js NOTE",
    "web web/src/ui/View.tsx View",
    "web web/src/ui/copy.ts MARKED",
    "web web/src/ui/copy.ts SPREAD",
    "web web/src/ui/copy.ts TEMPLATED",
    "web web/src/ui/copy.ts SINGLE",
    "web web/src/ui/copy.ts AFTER_PATTERN",
    "web web/src/ui/styles.css text",
    "extension extension/INSTALL.txt text",
    "extension extension/manifest.firefox.json text",
    "extension extension/popup.html text",
    "extension extension/src/errors.ts EXT",
    "tool tools/andvari-cli/src/main/kotlin/f/Restore.kt REFUSED",
    "tool tools/andvari-cli/src/main/kotlin/f/Restore.kt left",
    "tool tools/andvari-cli/src/main/kotlin/f/Restore.kt named",
    "tool tools/andvari-cli/src/main/kotlin/f/Restore.kt escaped",
    "server deploy/docker-entrypoint.sh text",
    "server docs/self-hosting.md text",
    "server server/src/main/kotlin/f/Mail.kt PARAGRAPH",
    "server server/src/main/resources/mail/notice.html text",
    "server tools/recovery-cli/src/main/kotlin/f/Keygen.kt SHEET",
)

val wordingScanFixtureRoot: File = layout.buildDirectory.dir("release-wording-fixture").get().asFile
val wordingTree: File = rootDir

val checkReleaseWordingScan = tasks.register("checkReleaseWordingScan") {
    group = "verification"
    description = "Proves the release wording scan on a small tree of its own: every placeholder form found, no test file counted."
    doLast {
        wordingScanFixtureRoot.mkdirs()
        val tree = Files.createTempDirectory(wordingScanFixtureRoot.toPath(), "tree").toFile()
        for ((path, text) in wordingFixture) File(tree, path).apply { parentFile.mkdirs() }.writeText(text + "\n")
        val found = releaseWordingScan(tree).map { "${it.client} ${it.path} ${it.name}" }
        val missed = wordingFixtureFinds.filter { it !in found }
        val extra = found.filter { it !in wordingFixtureFinds }
        if (missed.isNotEmpty() || extra.isNotEmpty() || found.size != wordingFixtureFinds.size) {
            throw GradleException(
                "The release wording scan does not read its own test tree ($tree) right:\n" +
                    "  missed: $missed\n  found where nothing waits: $extra\n  found ${found.size}, expected ${wordingFixtureFinds.size}",
            )
        }
        logger.lifecycle("checkReleaseWordingScan: the scan found the ${found.size} placeholders of its test tree and nothing else")
    }
}

tasks.register("checkReleaseWording") {
    group = "verification"
    description = "Refuses while any line a person reads in the shipped sources still waits for its approved words."
    dependsOn(checkReleaseWordingScan)
    doLast {
        val found = releaseWordingScan(wordingTree)
        logger.lifecycle("checkReleaseWording: ${found.size} placeholder(s) in the shipped sources (${releaseWordingCounts(found)})")
        releaseWordingRefusal(found)?.let { throw GradleException(it) }
    }
}
