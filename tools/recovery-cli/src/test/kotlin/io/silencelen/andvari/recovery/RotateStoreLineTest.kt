package io.silencelen.andvari.recovery

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * This tool holds the seed and sends nothing: the line before the printed rotation statement names the operator command
 * that stores it, and no longer a request body with the old sign-in key, which the server refuses.
 */
class RotateStoreLineTest {
    private val main = File("src/main/kotlin/io/silencelen/andvari/recovery/Main.kt")

    @Test
    fun theRotationLineNamesTheOperatorCommandAndNoOldKey() {
        assertTrue(main.isFile, "the tool's main file is ${main.absolutePath}")
        val text = main.readText()
        assertFalse("currentAuthKey" in text, "the tool still names the old sign-in key in its output")
        val lines = text.lines().filter { "andvari-cli card rotation --file <that file>" in it }
        assertEquals(1, lines.size, "the line naming the operator command, once")
        assertTrue(lines.single().trim().startsWith("println(\"Save this whole output to a file and run "), lines.single())
        assertTrue(lines.single().trim().endsWith("recoveryFp = \${fields.toFp}:\")"), lines.single())
    }
}
