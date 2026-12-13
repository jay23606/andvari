package io.silencelen.andvari.desktop.trust

/**
 * Kotlin source read as text: comments blanked ([Blanked.code]), and string contents blanked too ([Blanked.bare]).
 * Both keep every offset and line break of the source, so a place found in one is the same place in the other.
 */
internal object SourceText {
    class Blanked(val code: String, val bare: String)

    /** A function: its name, where its `fun` is, where its body begins (after `{` or `=`) and where it ends. */
    class Fn(val name: String, val start: Int, val bodyStart: Int, val end: Int)

    fun blank(src: String): Blanked {
        val code = src.toCharArray()
        val bare = src.toCharArray()
        var i = 0
        while (i < src.length) {
            when {
                src.startsWith("//", i) -> {
                    val e = src.indexOf('\n', i).let { if (it < 0) src.length else it }
                    clear(code, i, e)
                    clear(bare, i, e)
                    i = e
                }
                src.startsWith("/*", i) -> {
                    val e = endOfComment(src, i)
                    clear(code, i, e)
                    clear(bare, i, e)
                    i = e
                }
                src.startsWith("\"\"\"", i) -> {
                    val e = endOfRaw(src, i)
                    clear(bare, i + 3, maxOf(i + 3, e - 3))
                    i = e
                }
                src[i] == '"' -> {
                    val e = endOfString(src, i)
                    clear(bare, i + 1, maxOf(i + 1, e - 1))
                    i = e
                }
                src[i] == '\'' -> {
                    val e = endOfChar(src, i)
                    clear(bare, i + 1, maxOf(i + 1, e - 1))
                    i = e
                }
                else -> i++
            }
        }
        return Blanked(String(code), String(bare))
    }

    private fun clear(chars: CharArray, from: Int, to: Int) {
        for (k in from until minOf(to, chars.size)) if (chars[k] != '\n') chars[k] = ' '
    }

    private fun endOfComment(s: String, i: Int): Int {
        var depth = 0
        var j = i
        while (j < s.length) {
            if (s.startsWith("/*", j)) {
                depth++
                j += 2
            } else if (s.startsWith("*/", j)) {
                depth--
                j += 2
                if (depth == 0) return j
            } else {
                j++
            }
        }
        return s.length
    }

    private fun endOfString(s: String, start: Int): Int {
        var j = start + 1
        while (j < s.length) {
            when {
                s[j] == '\\' -> j += 2
                s[j] == '"' -> return j + 1
                s.startsWith("\${", j) -> j = endOfTemplate(s, j + 2)
                s[j] == '\n' -> return j
                else -> j++
            }
        }
        return s.length
    }

    private fun endOfRaw(s: String, start: Int): Int {
        var j = start + 3
        while (j < s.length) {
            if (s.startsWith("\"\"\"", j)) {
                var k = j + 3
                while (k < s.length && s[k] == '"') k++
                return k
            }
            if (s.startsWith("\${", j)) {
                j = endOfTemplate(s, j + 2)
                continue
            }
            j++
        }
        return s.length
    }

    private fun endOfTemplate(s: String, start: Int): Int {
        var depth = 1
        var j = start
        while (j < s.length) {
            when {
                s.startsWith("\"\"\"", j) -> j = endOfRaw(s, j)
                s[j] == '"' -> j = endOfString(s, j)
                s[j] == '{' -> {
                    depth++
                    j++
                }
                s[j] == '}' -> {
                    depth--
                    j++
                    if (depth == 0) return j
                }
                else -> j++
            }
        }
        return s.length
    }

    private fun endOfChar(s: String, i: Int): Int {
        val close = s.indexOf('\'', if (i + 1 < s.length && s[i + 1] == '\\') i + 3 else i + 2)
        return if (close < 0 || close - i > 8) i + 1 else close + 1
    }

    fun identChar(c: Char?): Boolean = c != null && (c.isLetterOrDigit() || c == '_')

    /** The index of the bracket that closes the one at [open], or -1. */
    fun matching(bare: String, open: Int, o: Char, c: Char): Int {
        var depth = 0
        for (i in open until bare.length) {
            if (bare[i] == o) depth++
            if (bare[i] == c) {
                depth--
                if (depth == 0) return i
            }
        }
        return -1
    }

    /** A line break at depth 0 at [nl] that the next line continues (it starts with an operator or a dot). */
    private fun continues(bare: String, nl: Int): Boolean {
        var j = nl + 1
        while (j < bare.length && bare[j].isWhitespace()) j++
        return j < bare.length && bare[j] in ".?:|&+-*/="
    }

    /** Where an expression that starts at [from] ends: a closing bracket, comma or semicolon of its own level, or a line break the next line does not continue. */
    fun exprEnd(bare: String, from: Int): Int {
        var i = from
        while (i < bare.length && bare[i].isWhitespace()) i++
        var depth = 0
        while (i < bare.length) {
            when (bare[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> {
                    if (depth == 0) return i
                    depth--
                }
                ',', ';' -> if (depth == 0) return i
                '\n' -> if (depth == 0 && !continues(bare, i)) return i
            }
            i++
        }
        return bare.length
    }

    private val FUN = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[A-Za-z_][\w<>?, ]*\.)?([A-Za-z_]\w*)\s*\(""")

    fun functions(bare: String): List<Fn> {
        val out = ArrayList<Fn>()
        for (m in FUN.findAll(bare)) {
            val close = matching(bare, m.range.last, '(', ')')
            if (close < 0) continue
            val (bodyStart, end) = bodyAfter(bare, close + 1)
            out += Fn(m.groupValues[1], m.range.first, bodyStart, end)
        }
        return out
    }

    private fun bodyAfter(bare: String, from: Int): Pair<Int, Int> {
        var depth = 0
        var i = from
        while (i < bare.length) {
            val c = bare[i]
            when {
                c == '(' -> depth++
                c == ')' -> depth--
                depth != 0 -> {}
                c == '{' -> {
                    val e = matching(bare, i, '{', '}')
                    return (i + 1) to (if (e < 0) bare.length else e + 1)
                }
                c == '=' && bare.getOrNull(i + 1) != '=' && bare.getOrNull(i - 1)?.let { it in "=!<>" } != true ->
                    return (i + 1) to exprEnd(bare, i + 1)
                c == '}' || c == ';' -> return i to i
                c == '\n' && !continues(bare, i) -> return i to i
            }
            i++
        }
        return bare.length to bare.length
    }

    fun innermost(fns: List<Fn>, p: Int): Fn? = fns.filter { p >= it.start && p < it.end }.minByOrNull { it.end - it.start }

    /** The `(` of the innermost call whose argument list holds [p]; -1 where [p] is in a block or a bracket first. */
    fun enclosingOpen(bare: String, p: Int): Int {
        var depth = 0
        var i = p - 1
        while (i >= 0) {
            when (bare[i]) {
                ')', ']', '}' -> depth++
                '(', '[', '{' -> {
                    if (depth == 0) return if (bare[i] == '(') i else -1
                    depth--
                }
            }
            i--
        }
        return -1
    }

    /** The name called at the `(` at [open] (the last part of a dotted name). */
    fun callName(bare: String, open: Int): String {
        var j = open - 1
        while (j >= 0 && bare[j] == ' ') j--
        val end = j + 1
        while (j >= 0 && identChar(bare[j])) j--
        return bare.substring(j + 1, end)
    }

    /** The spans of the arguments of the call whose `(` is at [open]. */
    fun args(bare: String, open: Int): List<IntRange> {
        val out = ArrayList<IntRange>()
        var depth = 0
        var start = open + 1
        var i = open + 1
        while (i < bare.length) {
            when (bare[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> {
                    if (depth == 0) {
                        if (bare.substring(start, i).isNotBlank()) out += start until i
                        return out
                    }
                    depth--
                }
                ',' -> if (depth == 0) {
                    out += start until i
                    start = i + 1
                }
            }
            i++
        }
        return out
    }

    /** The word just before [p], spaces skipped. */
    fun wordBefore(bare: String, p: Int): String {
        var j = p - 1
        while (j >= 0 && bare[j].isWhitespace()) j--
        val end = j + 1
        while (j >= 0 && identChar(bare[j])) j--
        return bare.substring(j + 1, end)
    }

    /** The initializer of the declaration whose name ends at [from] (after `=` or `by`), or null where it has none. */
    fun initializer(bare: String, code: String, from: Int): String? {
        var i = from
        var angle = 0
        while (i < bare.length) {
            val c = bare[i]
            when {
                c == '<' -> angle++
                c == '>' -> angle--
                angle > 0 -> {}
                c == '=' && bare.getOrNull(i + 1) != '=' -> return code.substring(i + 1, exprEnd(bare, i + 1))
                bare.startsWith("by", i) && !identChar(bare.getOrNull(i - 1)) && !identChar(bare.getOrNull(i + 2)) ->
                    return code.substring(i + 2, exprEnd(bare, i + 2))
                c == ',' || c == ')' || c == ';' || c == '{' || c == '}' || c == '\n' -> return null
            }
            i++
        }
        return null
    }
}

/**
 * The folder guard: every place the code makes a store that writes a secret takes its folder from the local helper.
 *
 * A store is named by a [Marker]. For a file name (a string literal), each use must be the name argument of a
 * `File(folder, name)` call; for a call, its folder argument is read directly. The folder must be one of the local folder
 * names, a call of a local helper, or `File(<one of those>, ...)`, optionally followed by `!!`; nothing else (an elvis to
 * another folder, a function's result, a roaming folder). Each local folder name, wherever it is declared, must be made
 * by a local helper. Comments are never read; strings are read only as the literal names they are.
 */
internal object StorePlaceScan {
    /**
     * [needle]: a string literal with its quotes (the store's file name), or a call ending with `(`. [folderArg]: which
     * argument is the folder (for a file name, of the `File(...)` around it). [passThrough]: functions in which the
     * folder may be a parameter, because each of their calls is itself a listed needle.
     */
    class Marker(val label: String, val needle: String, val folderArg: Int, val passThrough: Set<String> = emptySet())

    class Finding(val file: String, val function: String?, val label: String, val why: String) {
        override fun toString(): String = "$file: ${function ?: "(outside a function)"}: $label: $why"
    }

    class Result(val findings: List<Finding>, val seen: Map<String, Int>)

    private val DECLARING = setOf("class", "fun", "object", "interface")

    fun scan(
        sources: Map<String, String>,
        markers: List<Marker>,
        localNames: Set<String>,
        helperCalls: Set<String>,
        movers: Set<String>,
    ): Result {
        val findings = ArrayList<Finding>()
        val seen = markers.associate { it.label to 0 }.toMutableMap()
        val texts = sources.mapValues { SourceText.blank(it.value) }
        for ((name, t) in texts) {
            val fns = SourceText.functions(t.bare)
            for (m in markers) {
                val literal = m.needle.startsWith("\"")
                val hay = if (literal) t.code else t.bare
                var from = 0
                while (true) {
                    val p = hay.indexOf(m.needle, from)
                    if (p < 0) break
                    from = p + m.needle.length
                    if (literal) {
                        // Only a literal of its own: its quotes are the string's, not text inside another string.
                        if (t.bare[p] != '"' || t.bare[p + m.needle.length - 1] != '"') continue
                    } else {
                        if (SourceText.identChar(t.bare.getOrNull(p - 1))) continue
                        if (SourceText.wordBefore(t.bare, p) in DECLARING) continue
                    }
                    seen[m.label] = seen.getValue(m.label) + 1
                    val fn = SourceText.innermost(fns, p)?.name
                    if (fn != null && (fn in movers || fn in m.passThrough)) continue
                    val folder: String? = if (literal) {
                        val open = SourceText.enclosingOpen(t.bare, p)
                        if (open < 0 || SourceText.callName(t.bare, open) != "File") {
                            null
                        } else {
                            val args = SourceText.args(t.bare, open)
                            val at = args.indexOfFirst { p in it }
                            if (at != m.folderArg + 1) null else t.code.substring(args[m.folderArg])
                        }
                    } else {
                        SourceText.args(t.bare, p + m.needle.length - 1).getOrNull(m.folderArg)?.let { t.code.substring(it) }
                    }
                    when {
                        folder == null -> findings += Finding(name, fn, m.label, "named outside a File(folder, name) call")
                        !isLocal(folder, localNames, helperCalls) -> findings += Finding(name, fn, m.label, "its folder `${folder.trim()}` is not made by a local helper")
                    }
                }
            }
        }
        for (n in localNames) {
            var declared = 0
            for ((name, t) in texts) {
                val fns = SourceText.functions(t.bare)
                for (d in Regex("""\b(?:val|var)\s+""" + Regex.escape(n) + """\b""").findAll(t.bare)) {
                    declared++
                    val init = SourceText.initializer(t.bare, t.code, d.range.last + 1)
                    if (init == null || helperCalls.none { it in init }) {
                        findings += Finding(name, SourceText.innermost(fns, d.range.first)?.name, n, "a local folder name declared without a local helper")
                    }
                }
            }
            if (declared == 0) findings += Finding("(every file)", null, n, "named as a local folder but declared nowhere")
        }
        return Result(findings, seen)
    }

    /** [expr] is a local folder: a local name, a local helper's call, or `File(<local>, ...)`, each optionally with `!!`. */
    fun isLocal(expr: String, localNames: Set<String>, helperCalls: Set<String>): Boolean {
        val e = expr.trim().removePrefix("this.").trim()
        val b = SourceText.blank(e).bare
        fun restAfter(open: Int): String? {
            val close = SourceText.matching(b, open, '(', ')')
            return if (close < 0) null else e.substring(close + 1).trim()
        }
        fun bare(rest: String?) = rest == "" || rest == "!!"
        for (h in helperCalls) if (e.startsWith(h)) return bare(restAfter(h.length - 1))
        if (e.startsWith("File(")) {
            val first = SourceText.args(b, 4).firstOrNull() ?: return false
            return bare(restAfter(4)) && isLocal(e.substring(first), localNames, helperCalls)
        }
        val id = Regex("""^[A-Za-z_]\w*""").find(e)?.value ?: return false
        return id in localNames && bare(e.substring(id.length).trim())
    }
}
