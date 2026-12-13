package io.silencelen.andvari.app.trust

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A tick box or a radio button and its words are one control: the whole row is the toggle or the radio, with its role,
 * and the box is drawn inside it. So TalkBack meets one stop that says what it is, whether it is on, and its words,
 * never "checkbox, not checked" and then the words as a second stop.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RowsReadAsOneControlTest {
    private val boxes = Regex("""(?<![\w.])(?:androidx\.compose\.material3\.)?(Checkbox|RadioButton|TriStateCheckbox)\(""")

    /** The text of a call's arguments, from just after its opening parenthesis to the matching close. */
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

    @Test
    fun noTickBoxOrRadioButtonOfTheAppTakesAPressOfItsOwn() {
        val own = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.flatMap { f ->
            val text = f.readText()
            boxes.findAll(text).mapNotNull { m ->
                val lineStart = text.lastIndexOf('\n', m.range.first) + 1
                if (text.substring(lineStart, m.range.first).trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("import ") }) return@mapNotNull null
                val args = argsFrom(text, m.range.last + 1)
                val drawnInside = Regex("""onCheckedChange\s*=\s*null|onClick\s*=\s*null|^\s*[^,]+,\s*null\b""").containsMatchIn(args)
                if (drawnInside) null else "${f.name}:${text.substring(0, m.range.first).count { it == '\n' } + 1}"
            }
        }.toList()
        println("tick boxes and radio buttons with a press of their own: ${own.size} $own")
        assertEquals(emptyList(), own, "each is drawn inside its row, which is the one toggle or radio")
        // Each row that draws one is the toggle or the radio, with its role.
        for (f in File("src/main/kotlin/io/silencelen/andvari/app/trust").listFiles()!!.filter { it.name.endsWith(".kt") }) {
            for ((i, line) in f.readLines().withIndex()) {
                if (".toggleable(" in line) assertTrue("role = Role.Checkbox" in line || "role = Role.Switch" in line, "${f.name}:${i + 1} names its role")
                if (".selectable(" in line) assertTrue("role = Role.RadioButton" in line, "${f.name}:${i + 1} names its role")
            }
        }
    }

    @Test
    fun theImportsVaultChoicesAreEachOneRadioReadWithItsName() {
        val c = FakeVaultContent()
        val choices = listOf(VaultChoiceView("v1", "Personal", true), VaultChoiceView("v2", "Family", false))
        val view = CsvImportView(
            source = "Chrome or another Chromium browser", vaultId = "v1", vaultName = "Personal", vaultChoices = choices,
            toImport = 3, counts = emptyList(), buckets = emptyList(), errors = emptyList(), note = null, progress = null,
            busy = false, error = null, retryable = false, done = null, kept = false,
        )
        val drawn = DrawnForReading(1f) { ImportView(c, c.state, view) }
        val radios = drawn.nodes(merged = true).filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
        val read = radios.map { DrawnForReading.textOf(it) }
        assertEquals(listOf("Personal", "Family"), read, "each radio is read with its vault's name, as one stop: $read")
        assertEquals(listOf(true, false), radios.map { it.config.getOrNull(SemanticsProperties.Selected) }, "and whether it is chosen")
        // One press for each choice: the row. Nothing else takes a click there.
        val presses = drawn.nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        assertEquals(2, presses.size, "one press for each choice: ${presses.map { DrawnForReading.textOf(it) }}")
    }
}
