package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A guard over the desktop tests that keep a window open across a change: the server-end and lock family (the files
 * whose names hold ServerEnd, Lock, Quiet, SignOut or Ended) and the picture tests that press or step a window and draw
 * it again ([PICTURES]). A window that stays open across a change made outside it (the model's snapshot, a script call,
 * a press, a step run through the model) must wait for the change to be drawn before the test reads the window again.
 * A change written outside the scene reaches it through Compose's global snapshot manager, which hands it on from the
 * window's thread, so under load a drawing made at once may still show the screen before the change: the gate once read
 * the open item where the lock screen should have stood.
 *
 * The scan reads each test file line by line, with its comments and the words inside its strings blanked first, so a
 * wait named in a comment or a message is never taken for a wait. A change marks the file; a wait (settle,
 * Settle.screen, Settle.windowThread, renderUntil, waitForIdle, awaitIdle, invokeAndWait) or a fresh window (a new
 * scene composes from the state as it is) clears the mark; a read of a window (draw, nodes) while the mark stands is a
 * fault, named by file and line. In the family a read is a call on a window (w.draw, d.nodes), as some of its files
 * name a helper draw that builds a fresh scene; in the picture tests the files' own bare draw and nodes read too. RestoreTestKit's Drawn waits within its own lines(), so its reads need no wait before
 * them; the guard holds it to that.
 */
class DrawAfterChangeWaitsTest {
    private val dir = File("src/test/kotlin/io/silencelen/andvari/desktop/trust")

    private val family = Regex("ServerEnd|Lock|Quiet|SignOut|Ended")

    private val change = Regex(
        """\.onSnapshot\s*\(|\.script\.|\.press\s*\(|\bunlockOnScreen\s*\(|\.run\s*\(|\.lockNow\s*\(|\.type\s*\(|\.act\s*[({]|\.done\s*[({]|\.invoke\s*\(""",
    )
    private val wait = Regex(
        """\bsettle\s*\(|\bSettle\.(screen|windowThread)\s*\(|\brenderUntil\s*\(|\bwaitForIdle\s*\(|\bawaitIdle\s*\(|\binvokeAndWait\b""",
    )
    private val fresh = Regex("""\b(Window|ImageComposeScene|CanvasLayersComposeScene|Drawn)\s*[({]|\bwindow\s*\(|\.drawn\(\)|\bdrawn\s*[({]""")
    /** A read of a window: draw( or nodes( called on one; in the picture tests also their own bare draw( and nodes(. */
    private val read = Regex("""\.(draw|nodes)\s*\(""")
    private val pictureRead = Regex("""(?<!fun )\b(draw|nodes)\s*\(""")
    private val function = Regex("""^\s*((private|internal|public|protected|override|inline|suspend|operator|infix)\s+)*fun\b""")

    private enum class Kind { CHANGE, WAIT, FRESH, READ }

    /** Each read of a window that follows a change with no wait between them, as "name:line", and the reads seen. */
    private fun unwaited(name: String, text: String, picture: Boolean): Pair<List<String>, Int> {
        val readHere = if (picture) pictureRead else read
        val faults = ArrayList<String>()
        var reads = 0
        var changedAt: Int? = null
        for ((i, line) in codeOnly(text).lines().withIndex()) {
            if (function.containsMatchIn(line)) changedAt = null
            val events = listOf(change to Kind.CHANGE, wait to Kind.WAIT, fresh to Kind.FRESH, readHere to Kind.READ)
                .flatMap { (re, kind) -> re.findAll(line).map { it.range.first to kind }.toList() }
                .sortedBy { it.first }
            for ((_, kind) in events) when (kind) {
                Kind.CHANGE -> changedAt = i + 1
                Kind.WAIT, Kind.FRESH -> changedAt = null
                Kind.READ -> {
                    reads++
                    changedAt?.let { faults += "$name:${i + 1} reads the window after the change at line $it with no wait between" }
                }
            }
        }
        return faults to reads
    }

    @Test
    fun everyWindowInTheServerEndLockAndPictureTestsWaitsForAChangeToBeDrawnBeforeItIsRead() {
        val files = dir.listFiles().orEmpty()
            .filter { it.name.endsWith("Test.kt") && (family.containsMatchIn(it.name) || it.name in PICTURES) && it.name != "DrawAfterChangeWaitsTest.kt" }
            .sortedBy { it.name }
        for (must in PICTURES + "ServerEndQuietTest.kt") assertTrue(files.any { it.name == must }, "the scan finds $must: ${files.map { it.name }}")
        val results = files.map { unwaited(it.name, it.readText(), picture = it.name in PICTURES) }
        assertTrue(results.sumOf { it.second } > 0, "the scan finds windows read")
        assertEquals(emptyList<String>(), results.flatMap { it.first }, "reads of a window after a change, with no wait between")
    }

    @Test
    fun theScanSeesThroughCommentsAndStringsAndTakesEveryKindOfPressAsAChange() {
        fun faults(vararg lines: String) = unwaited("t", lines.joinToString("\n"), picture = true).first
        // A wait named only in a comment or in a string waits for nothing.
        assertEquals(1, faults("m.onSnapshot(s)", "// w.settle(\"x\") { true }", "w.draw(\"a\")").size)
        assertEquals(1, faults("m.onSnapshot(s)", "val x = 1 /* settle(\"x\") */ + 2", "w.draw(\"a\")").size)
        assertEquals(1, faults("m.onSnapshot(s)", "log(\"settle( and invokeAndWait here\")", "w.draw(\"a\")").size)
        assertEquals(1, faults("m.onSnapshot(s)", "log(\"\"\"Settle.screen(\"\"\")", "w.draw(\"a\")").size)
        assertEquals(1, faults("m.onSnapshot(s)", "val c = '\"'", "log(\"//\")", "w.draw(\"a\")").size)
        // A model step and a raw press are changes.
        assertEquals(1, faults("m.act { kit.go(k) }", "draw(\"a\")").size)
        assertEquals(1, faults("m.done { unlock(x) }", "draw(\"a\")").size)
        assertEquals(1, faults("assertNotNull(n.config[SemanticsActions.OnClick].action).invoke()", "d.draw(\"a\")").size)
        assertEquals(1, faults("row.action?.invoke()", "nodes(merged = true)").size)
        // A real wait, the code inside a string's template, and a fresh window are seen.
        assertEquals(0, faults("m.onSnapshot(s)", "w.settle(\"\${what}\") { true }", "w.draw(\"a\")").size)
        assertEquals(0, faults("m.act { kit.go(k) }", "Settle.windowThread(\"x\")", "draw(\"a\")").size)
        assertEquals(1, faults("log(\"\${m.onSnapshot(s)}\")", "draw(\"a\")").size)
        assertEquals(0, faults("m.onSnapshot(s)", "val d = window(mode, \"n\") { App(m) }", "d.nodes()").size)
    }

    @Test
    fun restoreTestKitsDrawnWaitsForTheWindowsThreadBeforeItReads() {
        val kit = codeOnly(File(dir, "RestoreTestKit.kt").readText())
        val anchor = "fun lines(): List<String> {"
        assertTrue(anchor in kit, "RestoreTestKit's Drawn has lines()")
        val lines = kit.substringAfter(anchor).substringBefore("scene.render(")
        assertTrue(Regex("""\bSettle\.windowThread\s*\(""").containsMatchIn(lines), "Drawn.lines waits until the window's thread has done all it was given")
        val settle = codeOnly(File(dir, "Settle.kt").readText())
        val thread = settle.substringAfter("fun windowThread(").substringBefore("fun screen(")
        assertTrue("EventQueue.invokeLater" in thread && Regex("""\.await\s*\(\s*SETTLE_MS""").containsMatchIn(thread), "Settle.windowThread waits on the window's thread, bounded")
        val screen = settle.substringAfter("fun screen(")
        assertTrue(screen.indexOf("windowThread(").let { it >= 0 && it < screen.indexOf("render()") }, "Settle.screen waits on the window's thread before it draws")
    }

    private companion object {
        /** The picture tests that press or step one window and draw it again. */
        val PICTURES = listOf("DemoVaultPicturesTest.kt", "KitCheckPicturesTest.kt", "LookPicturesTest.kt", "PeopleListAndRemovePicturesTest.kt")

        /**
         * [text] with every comment and the inside of every string and character blanked to spaces, line breaks kept, so
         * a word in them is never read as code; the code of a string's `${...}` stays.
         */
        fun codeOnly(text: String): String {
            val out = StringBuilder(text.length)
            // Open code, strings and raw strings, innermost last; the number is a code level's open braces.
            val modes = ArrayList<IntArray>().apply { add(intArrayOf(CODE, 0)) }
            fun blank(c: Char) = out.append(if (c == '\n') '\n' else ' ')
            var i = 0
            while (i < text.length) {
                val c = text[i]
                val top = modes.last()
                when (top[0]) {
                    CODE -> when {
                        text.startsWith("//", i) -> while (i < text.length && text[i] != '\n') blank(text[i++])
                        text.startsWith("/*", i) -> {
                            var depth = 0
                            do {
                                when {
                                    text.startsWith("/*", i) -> { depth++; blank(text[i++]); blank(text[i++]) }
                                    text.startsWith("*/", i) -> { depth--; blank(text[i++]); blank(text[i++]) }
                                    else -> blank(text[i++])
                                }
                            } while (depth > 0 && i < text.length)
                        }
                        text.startsWith("\"\"\"", i) -> { out.append("\"\"\""); i += 3; modes += intArrayOf(RAW, 0) }
                        c == '"' -> { out.append(c); i++; modes += intArrayOf(STRING, 0) }
                        c == '\'' -> {
                            out.append(c); i++
                            while (i < text.length && text[i] != '\'' && text[i] != '\n') {
                                if (text[i] == '\\' && i + 1 < text.length) blank(text[i++])
                                blank(text[i++])
                            }
                            if (i < text.length && text[i] == '\'') { out.append('\''); i++ }
                        }
                        c == '{' -> { top[1]++; out.append(c); i++ }
                        c == '}' && top[1] == 0 && modes.size > 1 -> { modes.removeAt(modes.size - 1); out.append(c); i++ }
                        c == '}' -> { top[1]--; out.append(c); i++ }
                        else -> { out.append(c); i++ }
                    }
                    else -> when {
                        top[0] == STRING && c == '\\' && i + 1 < text.length -> { blank(text[i++]); blank(text[i++]) }
                        text.startsWith("\${", i) -> { out.append("\${"); i += 2; modes += intArrayOf(CODE, 0) }
                        top[0] == STRING && (c == '"' || c == '\n') -> { out.append(c); i++; modes.removeAt(modes.size - 1) }
                        top[0] == RAW && text.startsWith("\"\"\"", i) -> {
                            while (text.startsWith("\"\"\"\"", i)) blank(text[i++])
                            out.append("\"\"\""); i += 3; modes.removeAt(modes.size - 1)
                        }
                        else -> blank(text[i++])
                    }
                }
            }
            return out.toString()
        }

        const val CODE = 0
        const val STRING = 1
        const val RAW = 2
    }
}
