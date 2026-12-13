package io.silencelen.andvari.core.iphone

/**
 * Test machinery, no rule: a reader for the part of YAML the iPhone's project file (`app-ios/project.yml`, read by
 * XcodeGen) uses: block maps and lists by indent, plain and quoted scalars, flow lists and maps of scalars, comments,
 * and literal or folded blocks (kept as text, never read as keys). Anything else (tabs, anchors, aliases, tags, merge
 * keys, a line it cannot place) is refused with [NotUnderstood], so a file it does not understand fails a check instead
 * of passing it.
 */
internal object IphoneProjectYml {
    sealed class Node

    /** A scalar as written: [quoted] tells `NO` (YAML's false) from `"NO"` (the text). */
    class Scalar(val text: String, val quoted: Boolean) : Node()

    class Mapping(val entries: LinkedHashMap<String, Node>) : Node() {
        operator fun get(key: String): Node? = entries[key]
    }

    class Sequence(val items: List<Node>) : Node()

    class NotUnderstood(message: String) : Exception(message)

    private class Line(val number: Int, val indent: Int, val text: String, val block: String? = null)

    fun parse(text: String): Mapping {
        val lines = lines(text).toMutableList()
        if (lines.isEmpty()) return Mapping(LinkedHashMap())
        if (lines[0].indent != 0) throw NotUnderstood("line ${lines[0].number}: the file does not start at the left edge")
        val (node, next) = block(lines, 0, 0)
        if (next < lines.size) throw NotUnderstood("line ${lines[next].number}: not placed")
        return node as? Mapping ?: throw NotUnderstood("the file is not a mapping")
    }

    private val blockStart = Regex("""(^|:\s|^-\s)\s*[|>][+-]?[1-9]?$""")

    /** The file's meaningful lines: comments and blank lines dropped, literal and folded blocks attached to their key. */
    private fun lines(text: String): List<Line> {
        val raw = text.replace("\r\n", "\n").split('\n')
        val out = ArrayList<Line>()
        var i = 0
        while (i < raw.size) {
            val line = raw[i]
            val number = i + 1
            i++
            if (line.isBlank()) continue
            val indentText = line.takeWhile { it == ' ' || it == '\t' }
            if ('\t' in indentText) throw NotUnderstood("line $number: a tab in the indent")
            val body = uncommented(line.substring(indentText.length), number).trimEnd()
            if (body.isEmpty()) continue
            if (body == "---" || body == "...") throw NotUnderstood("line $number: more than one document")
            val indent = indentText.length
            if (blockStart.containsMatchIn(body)) {
                // The block belongs to the key, which on a "- key: |" line stands after the dash.
                val keyIndent = if (body.startsWith("- ")) indent + body.length - body.removePrefix("-").trimStart().length else indent
                val content = StringBuilder()
                while (i < raw.size && (raw[i].isBlank() || raw[i].takeWhile { it == ' ' }.length > keyIndent)) {
                    content.append(raw[i].trim()).append('\n')
                    i++
                }
                out += Line(number, indent, body, content.toString())
            } else {
                out += Line(number, indent, body)
            }
        }
        return out
    }

    /** [s] without its comment: a `#` at the start or after a space, outside a quoted scalar. */
    private fun uncommented(s: String, number: Int): String {
        var quote: Char? = null
        var k = 0
        while (k < s.length) {
            val c = s[k]
            if (quote == null) {
                if (c == '#' && (k == 0 || s[k - 1] == ' ')) return s.substring(0, k)
                // A quote opens a quoted scalar only where a scalar can start: an apostrophe inside a word is text.
                if ((c == '"' || c == '\'') && (k == 0 || s[k - 1] in " [{,:-")) quote = c
            } else if (c == quote) {
                if (c == '\'' && k + 1 < s.length && s[k + 1] == '\'') {
                    k++
                } else {
                    quote = null
                }
            } else if (c == '\\' && quote == '"') {
                k++
            }
            k++
        }
        if (quote != null) throw NotUnderstood("line $number: a quoted scalar does not close")
        return s
    }

    private fun isItem(line: Line): Boolean = line.text == "-" || line.text.startsWith("- ")

    /** The node that starts at [at] with indent [indent], and the index after it. */
    private fun block(lines: MutableList<Line>, at: Int, indent: Int): Pair<Node, Int> =
        if (isItem(lines[at])) sequence(lines, at, indent) else mapping(lines, at, indent)

    private fun mapping(lines: MutableList<Line>, at: Int, indent: Int): Pair<Node, Int> {
        val entries = LinkedHashMap<String, Node>()
        var i = at
        while (i < lines.size) {
            val line = lines[i]
            if (line.indent < indent) break
            if (line.indent > indent) throw NotUnderstood("line ${line.number}: indented under nothing")
            if (isItem(line)) break
            val (key, rest) = keyAndRest(line)
            if (key == "<<") throw NotUnderstood("line ${line.number}: a merge key")
            if (key in entries) throw NotUnderstood("line ${line.number}: the key $key twice")
            i++
            entries[key] = when {
                rest.isNotEmpty() -> inline(rest, line)
                i < lines.size && lines[i].indent > indent -> block(lines, i, lines[i].indent).also { i = it.second }.first
                i < lines.size && lines[i].indent == indent && isItem(lines[i]) -> sequence(lines, i, indent).also { i = it.second }.first
                else -> Scalar("", quoted = false)
            }
        }
        return Mapping(entries) to i
    }

    private fun sequence(lines: MutableList<Line>, at: Int, indent: Int): Pair<Node, Int> {
        val items = ArrayList<Node>()
        var i = at
        while (i < lines.size) {
            val line = lines[i]
            if (line.indent < indent || (line.indent == indent && !isItem(line))) break
            if (line.indent > indent) throw NotUnderstood("line ${line.number}: indented under nothing")
            val content = line.text.removePrefix("-").trimStart()
            if (content.isEmpty()) {
                i++
                if (i < lines.size && lines[i].indent > indent) {
                    val (node, next) = block(lines, i, lines[i].indent)
                    items += node
                    i = next
                } else {
                    items += Scalar("", quoted = false)
                }
                continue
            }
            val offset = line.text.length - content.length
            if (looksLikeEntry(content)) {
                // "- key: value" opens a mapping whose keys stand where "key" stands.
                lines[i] = Line(line.number, indent + offset, content, line.block)
                val (node, next) = mapping(lines, i, indent + offset)
                items += node
                i = next
            } else {
                items += inline(content, Line(line.number, indent + offset, content, line.block))
                i++
            }
        }
        return Sequence(items) to i
    }

    private fun looksLikeEntry(s: String): Boolean {
        if (s.startsWith("\"") || s.startsWith("'")) {
            val close = s.indexOf(s[0], 1)
            return close > 0 && s.substring(close + 1).trimStart().startsWith(":")
        }
        if (s.startsWith("[") || s.startsWith("{")) return false
        return s.endsWith(":") || s.contains(": ")
    }

    private fun keyAndRest(line: Line): Pair<String, String> {
        val s = line.text
        if (s.startsWith("\"") || s.startsWith("'")) {
            val close = s.indexOf(s[0], 1)
            if (close < 0) throw NotUnderstood("line ${line.number}: a quoted key does not close")
            val after = s.substring(close + 1).trimStart()
            if (!after.startsWith(":")) throw NotUnderstood("line ${line.number}: a quoted key with no colon")
            return s.substring(1, close) to after.substring(1).trim()
        }
        val colon = s.indexOf(": ").let { if (it >= 0) it else if (s.endsWith(":")) s.length - 1 else -1 }
        if (colon <= 0) throw NotUnderstood("line ${line.number}: not a key and value: $s")
        return s.substring(0, colon).trim() to s.substring(colon + 1).trim()
    }

    private fun inline(value: String, line: Line): Node {
        val v = value.trim()
        if (v.isEmpty()) return Scalar("", quoted = false)
        if (v[0] in "&*!%@`") throw NotUnderstood("line ${line.number}: anchors, aliases, tags and reserved marks are not read here")
        if (Regex("""^[|>][+-]?[1-9]?$""").matches(v)) return Scalar(line.block ?: "", quoted = true)
        if (v.startsWith("[")) {
            if (!v.endsWith("]")) throw NotUnderstood("line ${line.number}: a flow list that does not close on its line")
            return Sequence(splitFlow(v.substring(1, v.length - 1), line).map { scalar(it, line) })
        }
        if (v.startsWith("{")) {
            if (!v.endsWith("}")) throw NotUnderstood("line ${line.number}: a flow map that does not close on its line")
            val entries = LinkedHashMap<String, Node>()
            for (part in splitFlow(v.substring(1, v.length - 1), line)) {
                val colon = part.indexOf(':')
                if (colon <= 0) throw NotUnderstood("line ${line.number}: a flow map entry with no key: $part")
                entries[unquote(part.substring(0, colon).trim(), line).text] = scalar(part.substring(colon + 1), line)
            }
            return Mapping(entries)
        }
        return scalar(v, line)
    }

    private fun splitFlow(s: String, line: Line): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        for (c in s) {
            when {
                quote != null -> {
                    cur.append(c)
                    if (c == quote) quote = null
                }
                c == '"' || c == '\'' -> {
                    quote = c
                    cur.append(c)
                }
                c == '[' || c == '{' -> throw NotUnderstood("line ${line.number}: a nested flow collection")
                c == ',' -> {
                    out += cur.toString()
                    cur.clear()
                }
                else -> cur.append(c)
            }
        }
        out += cur.toString()
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun scalar(s: String, line: Line): Scalar {
        val v = s.trim()
        if (v.isNotEmpty() && v[0] in "&*!%@`|>[{") throw NotUnderstood("line ${line.number}: not a plain scalar: $v")
        return unquote(v, line)
    }

    private fun unquote(v: String, line: Line): Scalar {
        if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            val inner = v.substring(1, v.length - 1)
            val out = StringBuilder()
            var k = 0
            while (k < inner.length) {
                val c = inner[k]
                if (c == '\\' && k + 1 < inner.length) {
                    val n = inner[k + 1]
                    out.append(
                        when (n) {
                            'n' -> '\n'
                            't' -> '\t'
                            '"', '\\', '/' -> n
                            else -> throw NotUnderstood("line ${line.number}: an escape this reader does not take")
                        },
                    )
                    k += 2
                } else {
                    out.append(c)
                    k++
                }
            }
            return Scalar(out.toString(), quoted = true)
        }
        if (v.length >= 2 && v.startsWith("'") && v.endsWith("'")) return Scalar(v.substring(1, v.length - 1).replace("''", "'"), quoted = true)
        if (v.startsWith("\"") || v.startsWith("'")) throw NotUnderstood("line ${line.number}: a quoted scalar with text after it: $v")
        return Scalar(v, quoted = false)
    }
}
