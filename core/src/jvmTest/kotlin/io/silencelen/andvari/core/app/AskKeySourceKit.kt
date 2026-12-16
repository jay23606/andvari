package io.silencelen.andvari.core.app

import java.io.File
import kotlin.test.assertTrue

/**
 * Reading Kotlin sources for the fingerprint ask key's source checks: the code of a file with its comments and the
 * insides of its string and character literals set aside (every character kept in place, so offsets and lines stay
 * true), the functions in it with their bodies, the uses of a biometric answer's key, and whether the bytes a use
 * returns reach a call of the signature check. It pins required behaviour; it changes only on purpose, with a reason.
 */
internal object AskKeySourceKit {
    /** The repository's root: from the vectors folder the build names, else the first folder up that holds core. */
    val repo: File by lazy {
        val vectors = System.getProperty("andvari.vectors.dir")
        val root = if (vectors != null) {
            File(vectors).resolve("../..").canonicalFile
        } else {
            generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").isFile && File(it, "core/src").isDirectory }
        }
        assertTrue(root != null && File(root, "core/src/commonMain").isDirectory, "the rig: the repository's root is found ($vectors)")
        root!!
    }

    /** [f]'s path from the repository's root. */
    fun rel(f: File): String = f.relativeTo(repo).invariantSeparatorsPath

    /** Core's main source files, Kotlin only: every source folder of core but the tests' (names ending in Main, and jvmShared). */
    fun coreMainSources(): List<File> {
        val src = repo.resolve("core/src")
        val roots = src.listFiles().orEmpty().filter { it.isDirectory && (it.name.endsWith("Main") || it.name == "jvmShared") }
        assertTrue(roots.any { it.name == "commonMain" }, "the rig: core's main sources are under $src")
        return roots.flatMap { r -> r.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }.sortedBy { rel(it) }
    }

    /** The package [f] declares. */
    fun packageOf(f: File): String = Regex("""(?m)^\s*package\s+([\w.]+)""").find(codeOnly(f.readText()))?.groupValues?.get(1) ?: ""

    /**
     * [src] with every comment (line, block, nested block) and the inside of every string, raw string and character
     * literal replaced by spaces, the quotes and line breaks kept, and the code of string templates kept as code.
     */
    fun codeOnly(src: String): String {
        val out = StringBuilder(src.length)
        // The open contexts, innermost last: 'c' code, 's' string, 'r' raw string. A 'c' above the first is a template,
        // which a '}' at its own depth 0 closes.
        val modes = ArrayList<Char>().apply { add('c') }
        val depth = ArrayList<Int>().apply { add(0) }
        fun blank(c: Char) = if (c == '\n') '\n' else ' '
        var i = 0
        while (i < src.length) {
            val c = src[i]
            when (modes.last()) {
                'c' -> when {
                    src.startsWith("//", i) -> {
                        while (i < src.length && src[i] != '\n') { out.append(' '); i++ }
                    }
                    src.startsWith("/*", i) -> {
                        var open = 0
                        do {
                            when {
                                src.startsWith("/*", i) -> { open++; out.append("  "); i += 2 }
                                src.startsWith("*/", i) -> { open--; out.append("  "); i += 2 }
                                else -> { out.append(blank(src[i])); i++ }
                            }
                        } while (open > 0 && i < src.length)
                    }
                    src.startsWith("\"\"\"", i) -> { out.append("\"\"\""); i += 3; modes.add('r'); depth.add(0) }
                    c == '"' -> { out.append('"'); i++; modes.add('s'); depth.add(0) }
                    c == '\'' -> {
                        var j = i + 1
                        if (j < src.length && src[j] == '\\') j += 2 else j += 1
                        while (j < src.length && src[j] != '\'' && src[j] != '\n') j++
                        out.append('\'')
                        for (k in i + 1 until minOf(j, src.length)) out.append(blank(src[k]))
                        if (j < src.length) out.append(src[j])
                        i = j + 1
                    }
                    c == '{' -> { depth[depth.size - 1]++; out.append(c); i++ }
                    c == '}' && modes.size > 1 && depth.last() == 0 -> { modes.removeAt(modes.size - 1); depth.removeAt(depth.size - 1); out.append(' '); i++ }
                    c == '}' -> { depth[depth.size - 1]--; out.append(c); i++ }
                    else -> { out.append(c); i++ }
                }
                's' -> when {
                    c == '\\' -> { out.append(' '); i++; if (i < src.length) { out.append(blank(src[i])); i++ } }
                    c == '"' -> { out.append('"'); i++; modes.removeAt(modes.size - 1); depth.removeAt(depth.size - 1) }
                    src.startsWith("\${", i) -> { out.append("  "); i += 2; modes.add('c'); depth.add(0) }
                    else -> { out.append(blank(c)); i++ }
                }
                else -> when {
                    src.startsWith("\"\"\"", i) -> {
                        var j = i
                        while (src.startsWith("\"\"\"\"", j)) j++
                        for (k in i until j) out.append(' ')
                        out.append("\"\"\"")
                        i = j + 3
                        modes.removeAt(modes.size - 1)
                        depth.removeAt(depth.size - 1)
                    }
                    src.startsWith("\${", i) -> { out.append("  "); i += 2; modes.add('c'); depth.add(0) }
                    else -> { out.append(blank(c)); i++ }
                }
            }
        }
        return out.toString()
    }

    /** The offset of the bracket that closes the one at [open] ('(', '[' or '{') in [code], or null. */
    fun closing(code: String, open: Int): Int? {
        val o = code[open]
        val c = when (o) { '(' -> ')'; '[' -> ']'; '{' -> '}'; else -> return null }
        var n = 0
        for (k in open until code.length) {
            if (code[k] == o) n++ else if (code[k] == c) { n--; if (n == 0) return k }
        }
        return null
    }

    /** Whether every round, square and curly bracket of [code] is closed in order. */
    fun balanced(code: String): Boolean {
        val stack = ArrayList<Char>()
        for (ch in code) {
            when (ch) {
                '(', '[', '{' -> stack.add(ch)
                ')', ']', '}' -> {
                    val want = when (ch) { ')' -> '('; ']' -> '['; else -> '{' }
                    if (stack.isEmpty() || stack.removeAt(stack.size - 1) != want) return false
                }
            }
        }
        return stack.isEmpty()
    }

    /** The 1-based line of [at] in [code]. */
    fun lineOf(code: String, at: Int): Int = code.substring(0, at.coerceIn(0, code.length)).count { it == '\n' } + 1

    /** A function: its name, where its declaration starts, where its body starts ('{' or '=') and ends. */
    class Fun(val name: String, val start: Int, val body: Int, val end: Int)

    private val funDecl = Regex("""(?<![\w$])fun\s+(?:<[^{}()]*?>\s*)?(?:[\w.<>?, *]+?\.)?`?([A-Za-z_]\w*)`?\s*\(""")

    /** Every function of [code] (as [codeOnly] gives it) that has a body. */
    fun functionsOf(code: String): List<Fun> {
        val found = ArrayList<Fun>()
        for (m in funDecl.findAll(code)) {
            val close = closing(code, m.range.last) ?: continue
            var k = close + 1
            var nest = 0
            var body = -1
            var expression = false
            while (k < code.length) {
                val ch = code[k]
                if (ch == '(' || ch == '[') {
                    nest++
                } else if (ch == ')' || ch == ']') {
                    nest--
                } else if (nest == 0) {
                    if (ch == '{') { body = k; break }
                    if (ch == '=' && code.getOrNull(k + 1) != '=' && code.getOrNull(k - 1)?.let { it !in "!<>=" } != false) { body = k; expression = true; break }
                    if (ch == '}' || ch == ';') break
                    if (ch == '\n') {
                        val next = code.substring(k + 1).trimStart()
                        if (!(next.startsWith("{") || next.startsWith("=") || next.startsWith(":") || next.startsWith("where") || next.startsWith("->") || next.startsWith("."))) break
                    }
                }
                k++
            }
            if (body < 0) continue
            val end = if (expression) expressionEnd(code, body) else closing(code, body) ?: (code.length - 1)
            found += Fun(m.groupValues[1], m.range.first, body, end)
        }
        return found
    }

    /** Where the expression body that starts after the '=' at [eq] ends. */
    private fun expressionEnd(code: String, eq: Int): Int {
        var nest = 0
        var k = eq + 1
        while (k < code.length) {
            when (code[k]) {
                '(', '[', '{' -> nest++
                ')', ']', '}' -> { if (nest == 0) return k - 1; nest-- }
                '\n' -> if (nest == 0) {
                    val line = code.substring(code.lastIndexOf('\n', k - 1) + 1, k).trimEnd()
                    val next = code.substring(k + 1).trimStart()
                    val onFromHere = line.isBlank() || line.endsWith("=") || line.endsWith("(") || line.endsWith(",") || line.endsWith(".") ||
                        line.endsWith("?:") || line.endsWith("&&") || line.endsWith("||") || line.endsWith("+") || line.endsWith("-") || line.endsWith("->")
                    val goesOn = next.startsWith(".") || next.startsWith("?.") || next.startsWith("?:") || next.startsWith("&&") || next.startsWith("||") ||
                        next.startsWith("as ") || next.startsWith("as?")
                    if (!onFromHere && !goesOn) return k
                }
            }
            k++
        }
        return code.length - 1
    }

    /** The innermost function of [funs] whose declaration holds [at], or null. */
    fun enclosing(funs: List<Fun>, at: Int): Fun? = funs.filter { at in it.start..it.end }.maxByOrNull { it.start }

    /** A use of the key: a call (its name's offset and its opening bracket's) or a reference (`::useKey`). */
    class Use(val at: Int, val open: Int, val reference: Boolean)

    private const val KEY = "useKey"

    /** Every use of [BiometricAnswer.useKey] in [code]: its calls (not its declarations) and its references. */
    fun keyUses(code: String): List<Use> {
        val uses = ArrayList<Use>()
        for (m in Regex("""(?<![\w$])$KEY\s*\(""").findAll(code)) {
            val before = code.substring(maxOf(0, m.range.first - 200), m.range.first)
            if (Regex("""(?<![\w$])fun\s+(?:<[^{}()]*?>\s*)?(?:[\w.<>?, *]+?\.)?$""").containsMatchIn(before)) continue
            uses += Use(m.range.first, m.range.last, false)
        }
        for (m in Regex("""::\s*$KEY(?![\w$])""").findAll(code)) uses += Use(m.range.first, -1, true)
        return uses.sortedBy { it.at }
    }

    /** The calls of [check] in the body of [f]: each its opening and closing bracket. */
    private fun checkCalls(code: String, f: Fun, check: String): List<IntRange> =
        Regex("""(?<![\w$])${Regex.escape(check)}\s*\(""").findAll(code).filter { it.range.first > f.body && it.range.first <= f.end }
            .mapNotNull { m -> closing(code, m.range.last)?.let { m.range.last..it } }.toList()

    /** The name the bytes of the key call at [use] are given: `val x = ...useKey(` on its line, or on the line that opens its block. */
    private fun assignedName(code: String, f: Fun, use: Use): String? {
        val assign = Regex("""(?:(?<![\w$])(?:val|var)\s+)?([A-Za-z_]\w*)\s*(?::[^=]*)?=(?!=)""")
        val lineStart = code.lastIndexOf('\n', use.at - 1) + 1
        assign.findAll(code.substring(lineStart, use.at)).lastOrNull()?.let { return it.groupValues[1] }
        var open = 0
        var k = use.at - 1
        while (k > f.body) {
            if (code[k] == '}') open++ else if (code[k] == '{') { if (open == 0) break; open-- }
            k--
        }
        if (k <= f.body) return null
        val ls = code.lastIndexOf('\n', k - 1) + 1
        return Regex("""^\s*(?:val|var)\s+([A-Za-z_]\w*)\s*(?::[^=]*)?=(?!=)""").find(code.substring(ls, k))?.groupValues?.get(1)
    }

    /** The scope-function block straight after the key call at [use] (`.let { ... }`, `?.also { x -> ... }`): its range and the name its argument has there. */
    private fun scopeBlock(code: String, use: Use): Pair<IntRange, String>? {
        val close = closing(code, use.open) ?: return null
        val m = Regex("""^\s*\??\.\s*(?:let|also|run|takeIf|takeUnless)\s*\{""").find(code.substring(close + 1)) ?: return null
        val open = close + 1 + m.range.last
        val end = closing(code, open) ?: return null
        val name = Regex("""^\s*([A-Za-z_]\w*)\s*->""").find(code.substring(open + 1, end))?.groupValues?.get(1) ?: "it"
        return (open..end) to name
    }

    /** Whether the bytes the key call at [use] returns reach a call of [check] in [f]'s body. */
    fun bytesReachCheck(code: String, f: Fun, use: Use, check: String): Boolean {
        val calls = checkCalls(code, f, check)
        if (calls.any { use.at in it }) return true
        fun named(name: String, inside: (IntRange) -> Boolean): Boolean {
            val word = Regex("""(?<![\w$])${Regex.escape(name)}(?![\w$])""")
            return calls.any { inside(it) && word.containsMatchIn(code.substring(it.first + 1, it.last)) }
        }
        scopeBlock(code, use)?.let { (block, name) -> if (named(name) { it.first in block }) return true }
        val name = assignedName(code, f, use) ?: return false
        return named(name) { it.first > use.at }
    }

    /**
     * What breaks the verify-site rule in one file: [path] (its path from the repository's root), [text] (its source),
     * [sites] (the names of this file's functions named as verify sites) and [check] (the signature check's name). Every
     * use of the key is a call inside a named site; every named site exists, calls the key, and hands the bytes of each
     * of its key calls to [check]. Empty when nothing breaks it.
     */
    fun faults(path: String, text: String, sites: Set<String>, check: String): List<String> {
        val code = codeOnly(text)
        val funs = functionsOf(code)
        val uses = keyUses(code)
        val out = ArrayList<String>()
        if ((uses.isNotEmpty() || sites.isNotEmpty()) && !balanced(code)) out += "$path: the reader could not follow its brackets"
        for (u in uses) {
            val f = enclosing(funs, u.at)
            when {
                u.reference -> out += "$path:${lineOf(code, u.at)}: a reference to $KEY lets the key be used away from a verify site"
                f == null || f.name !in sites -> out += "$path:${lineOf(code, u.at)}: $KEY is called in ${f?.name ?: "no function"}, which is not a named verify site"
            }
        }
        for (name in sites) {
            val named = funs.filter { it.name == name }
            if (named.isEmpty()) {
                out += "$path: no function $name for the named verify site"
                continue
            }
            val calls = named.flatMap { f -> uses.filter { !it.reference && it.at in f.body..f.end && enclosing(funs, it.at) === f }.map { f to it } }
            if (calls.isEmpty()) out += "$path: the verify site $name never calls $KEY"
            for ((f, u) in calls) {
                if (!bytesReachCheck(code, f, u, check)) out += "$path:${lineOf(code, u.at)}: in $name the bytes $KEY returns are not handed to $check("
            }
        }
        return out
    }
}
