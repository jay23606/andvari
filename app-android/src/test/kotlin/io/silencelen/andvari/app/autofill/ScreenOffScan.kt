package io.silencelen.andvari.app.autofill

/**
 * Kotlin source read as text: comments blanked ([Blanked.code]), and string contents blanked too ([Blanked.bare]).
 * Both keep every offset and line break of the source, so a place found in one is the same place in the other.
 */
internal object ScreenOffText {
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
}

/**
 * The screen-off guard: some hook hears the screen go off (a receiver for ACTION_SCREEN_OFF, or a read of the keyguard's
 * state), and from that hook a chain of calls reaches the model's own lock, the one every lock of the app goes through,
 * without passing through the idle clock (whose lock waits for the idle window). A receiver is registered and
 * unregistered with the system.
 *
 * Calls are followed by name over every function of the code read: a call `x(` (or a reference `::x`) leads into the
 * body of every function named `x`. Comments are never read, and a name inside a string is not a call.
 */
internal object ScreenOffScan {
    class Verdict(val hooks: List<String>, val reaching: List<String>, val problems: List<String>)

    private val SCREEN_OFF = Regex("""\bACTION_SCREEN_OFF\b""")
    private const val SCREEN_OFF_TEXT = "\"android.intent.action.SCREEN_OFF\""
    private val KEYGUARD = Regex("""\b(?:isDeviceLocked|isKeyguardLocked)\b""")
    private val CALL = Regex("""(?<!\w)([A-Za-z_]\w*)\s*\(""")
    private val REFERENCE = Regex("""::([A-Za-z_]\w*)""")
    private val CLASS = Regex("""\b(?:class|object)\s+([A-Za-z_]\w*)""")
    private val REGISTER = Regex("""(?<!\w)registerReceiver\s*\(""")
    private val UNREGISTER = Regex("""(?<!\w)unregisterReceiver\s*\(""")
    private val NOT_CALLS = setOf("if", "when", "for", "while", "catch", "return", "fun", "super", "this", "throw")

    private class Source(val name: String, val t: ScreenOffText.Blanked, val fns: List<ScreenOffText.Fn>)

    fun scan(sources: Map<String, String>, modelLock: String, conditional: Set<String>): Verdict {
        val all = sources.map { (n, s) -> ScreenOffText.blank(s).let { Source(n, it, ScreenOffText.functions(it.bare)) } }
        val hookFiles = all.filter { SCREEN_OFF.containsMatchIn(it.t.bare) || it.t.code.contains(SCREEN_OFF_TEXT) }
        // A receiver class declared in another file and named in a hook file is part of that hook.
        val named = hookFiles.flatMap { h -> Regex("""[A-Za-z_]\w*""").findAll(h.t.bare).map { it.value }.toList() }.toSet()
        val receiverFiles = all.filter { s -> s in hookFiles || CLASS.findAll(s.t.bare).any { it.groupValues[1] in named && s !in hookFiles } }
        val entries = ArrayList<Pair<String, String>>()
        for (s in receiverFiles) for (f in s.fns) if (f.name == "onReceive") entries += "${s.name}: onReceive" to s.t.bare.substring(f.bodyStart, f.end)
        for (s in all) for (m in KEYGUARD.findAll(s.t.bare)) {
            val f = ScreenOffText.innermost(s.fns, m.range.first) ?: continue
            entries += "${s.name}: ${f.name} (keyguard)" to s.t.bare.substring(f.bodyStart, f.end)
        }
        val bodies = HashMap<String, MutableList<String>>()
        for (s in all) for (f in s.fns) bodies.getOrPut(f.name) { ArrayList() } += s.t.bare.substring(f.bodyStart, f.end)

        val hooks = entries.map { it.first }.distinct()
        val reaching = entries.filter { reaches(it.second, bodies, modelLock, conditional) }.map { it.first }.distinct()
        val problems = ArrayList<String>()
        if (hooks.isEmpty()) problems += "no screen-off hook: nothing hears ACTION_SCREEN_OFF or reads the keyguard's state"
        if (hooks.isNotEmpty() && reaching.isEmpty()) problems += "no screen-off hook reaches $modelLock, except through the idle clock"
        if (hookFiles.isNotEmpty() || receiverFiles.isNotEmpty()) {
            val text = receiverFiles.joinToString("\n") { it.t.bare }
            if (!REGISTER.containsMatchIn(text)) problems += "the screen-off receiver is never registered"
            else if (!UNREGISTER.containsMatchIn(text)) problems += "the screen-off receiver is registered and never unregistered"
        }
        return Verdict(hooks, reaching, problems)
    }

    private fun callsIn(body: String): Set<String> =
        (CALL.findAll(body).map { it.groupValues[1] } + REFERENCE.findAll(body).map { it.groupValues[1] }).filterNot { it in NOT_CALLS }.toSet()

    private fun reaches(body: String, bodies: Map<String, List<String>>, target: String, conditional: Set<String>): Boolean {
        val seen = HashSet<String>()
        val queue = ArrayDeque(callsIn(body))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n in conditional || !seen.add(n)) continue
            if (n == target) return true
            for (b in bodies[n].orEmpty()) queue.addAll(callsIn(b))
        }
        return false
    }
}
