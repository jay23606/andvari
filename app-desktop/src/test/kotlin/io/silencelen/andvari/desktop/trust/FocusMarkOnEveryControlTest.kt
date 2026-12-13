package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every control of the desktop app a keyboard can reach shows the focus mark ([focusMark]) while the focus is on it:
 * every button, text button, icon button, menu entry, clickable card and clickable row, the buttons of every dialog
 * among them. Read from the source, as the dialogs are windows of their own that a headless scene cannot walk. A tick box
 * or a radio button is never a control of its own: its row is the one control (a toggle or a radio with its role), the
 * box drawn inside it, so its words are read with it as one stop.
 */
class FocusMarkOnEveryControlTest {
    private val root = File("src/main/kotlin")

    private val controls = listOf(
        "Button", "TextButton", "OutlinedButton", "IconButton", "FilledTonalButton", "ElevatedButton", "FilledIconButton",
        "Checkbox", "TriStateCheckbox", "RadioButton", "Switch", "DropdownMenuItem", "Card",
    )
    private val call = Regex("""(?<![\w.])(?:androidx\.compose\.material3\.)?(""" + controls.joinToString("|") + """)\(""")
    private val pointerModifiers = Regex("""\.(clickable|toggleable|selectable|focusable|combinedClickable)\(""")

    /** One control as written: its file and line, what it is, and the text of its arguments. */
    private class Site(val file: String, val line: Int, val kind: String, val args: String) {
        override fun toString() = "$file:$line $kind"
    }

    /** The text from [open] (just after an opening parenthesis) to its matching close, skipping string literals. */
    private fun argsFrom(text: String, open: Int): String {
        var depth = 1
        var i = open
        var quoted = false
        while (i < text.length && depth > 0) {
            val ch = text[i]
            if (quoted) {
                if (ch == '\\') i++ else if (ch == '"') quoted = false
            } else when (ch) {
                '"' -> quoted = true
                '(' -> depth++
                ')' -> depth--
            }
            i++
        }
        return text.substring(open, (i - 1).coerceAtLeast(open))
    }

    private fun sources(): List<File> = root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()

    private fun sites(): List<Site> = sources().flatMap { f ->
        val text = f.readText()
        val name = f.name
        call.findAll(text).mapNotNull { m ->
            val lineStart = text.lastIndexOf('\n', m.range.first) + 1
            val lineText = text.substring(lineStart, text.indexOf('\n', m.range.first).let { if (it < 0) text.length else it })
            // A declaration, a comment or an import is no call.
            if (lineText.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("import ") }) return@mapNotNull null
            if (text.substring(lineStart, m.range.first).contains(Regex("""\bfun\s+$"""))) return@mapNotNull null
            if (text.substring((m.range.first - 6).coerceAtLeast(0), m.range.first).contains("class ")) return@mapNotNull null
            val kind = m.groupValues[1]
            val args = argsFrom(text, m.range.last + 1)
            val line = text.substring(0, m.range.first).count { it == '\n' } + 1
            Site(name, line, kind, args)
        }.toList()
    }

    /** A control the keyboard reaches by itself: a box drawn inside its row (no handler of its own) and a plain card are not. */
    private fun focusable(s: Site): Boolean = when (s.kind) {
        "Checkbox", "TriStateCheckbox", "Switch" -> !Regex("""onCheckedChange\s*=\s*null|^\s*\w[\w.]*\s*,\s*null\b|onClick\s*=\s*null""").containsMatchIn(s.args)
        "RadioButton" -> !Regex("""onClick\s*=\s*null|^\s*[^,]+,\s*null\b""").containsMatchIn(s.args)
        "Card" -> s.args.contains("onClick")
        else -> true
    }

    /** The arguments hand the control a focus mark: [focusMark]'s modifier, named `mark` or `<something>Mark`. */
    private fun marked(args: String) = Regex("""\b(mark|[a-z]\w*Mark)\b""").containsMatchIn(args)

    /** Every clickable, toggleable, selectable or focusable modifier written outside a control's call, and its line. */
    private fun pointerRows(): List<Pair<String, String>> = sources().flatMap { f ->
        f.readLines().mapIndexedNotNull { i, line ->
            val t = line.trimStart()
            if (t.startsWith("import ") || t.startsWith("//") || t.startsWith("*")) null
            else if (pointerModifiers.containsMatchIn(line)) "${f.name}:${i + 1}" to line else null
        }
    }

    @Test
    fun everyControlTheKeyboardReachesCarriesTheFocusMark() {
        val all = sites().filter(::focusable)
        val unmarked = all.filter { !marked(it.args) }.map { it.toString() }
        val rows = pointerRows().filter { (_, line) -> !marked(line) }.map { it.first + " row" }
        val missing = unmarked + rows
        println("controls the keyboard reaches: ${all.size + pointerRows().size}; without the focus mark: ${missing.size}")
        missing.forEach { println("  without the focus mark: $it") }
        // The scan sees the controls: the path's own helpers among them (the main action's button, a dialog's text button).
        assertTrue(all.any { it.file == "TrustUi.kt" && it.kind == "Button" } && all.any { it.file == "TrustUi.kt" && it.kind == "TextButton" } && all.size >= 20, "the scan sees the app's controls: $all")
        assertEquals(emptyList(), missing, "${missing.size} controls show no focus mark")
    }

    @Test
    fun aTickBoxOrARadioButtonIsDrawnInsideItsRowNeverAControlOfItsOwn() {
        val own = sites().filter { it.kind in setOf("Checkbox", "TriStateCheckbox", "RadioButton") && focusable(it) }.map { it.toString() }
        assertEquals(emptyList(), own, "each tick box and radio button takes no press of its own; its row does, with its role")
        // The rows that draw them are a toggle or a radio with the role, so a screen reader hears one control with its words.
        for (f in sources()) {
            for ((i, line) in f.readLines().withIndex()) {
                if (Regex("""\.toggleable\(""").containsMatchIn(line)) assertTrue("role = Role.Checkbox" in line || "role = Role.Switch" in line, "${f.name}:${i + 1} names its role")
                if (Regex("""\.selectable\(""").containsMatchIn(line)) assertTrue("role = Role.RadioButton" in line, "${f.name}:${i + 1} names its role")
            }
        }
    }
}
