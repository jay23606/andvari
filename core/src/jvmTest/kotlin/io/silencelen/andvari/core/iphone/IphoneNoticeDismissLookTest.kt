package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone app draws a quiet press by its id (`RowPressKind.linkPatterns` in `app-ios/Andvari/Views/Rows/`): a press
 * whose id one of the patterns names is a centred link that stands alone, any other quiet press a row with a forward
 * chevron, as if it opened a page. The dismisses of the notices above every screen are links, as the phone's other app
 * draws them. Swift cannot be compiled here, so this reads the patterns from the source.
 */
class IphoneNoticeDismissLookTest {
    private val pressKind: String = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 40) {
            val file = File(dir, "app-ios/Andvari/Views/Rows/RowPressKind.swift")
            if (file.isFile) return@run file.readText()
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/Andvari/Views/Rows/RowPressKind.swift above ${File("").absolutePath}")
    }

    /** The text of the `linkPatterns` list, from its opening to its closing bracket, without its commented-out lines. */
    private val linkPatterns: String by lazy {
        val start = pressKind.indexOf("static let linkPatterns = [")
        assertTrue(start >= 0, "the link patterns are declared")
        val end = pressKind.indexOf("\n    ]", start)
        assertTrue(end > start, "the link patterns end")
        pressKind.substring(start, end).lines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n")
    }

    /** Attack: a notice's dismiss drawn as a row with a chevron, as if it opened a page. */
    @Test
    fun theFrameNoticesDismissesAreDrawnAsLinks() {
        for (head in listOf("frame.kitWiped.dismiss.", "frame.policyWipe.dismiss.", "frame.wentWrong.dismiss.")) {
            assertTrue("RowPressIdPattern(head: \"$head\")" in linkPatterns, "$head is drawn as a link")
        }
    }
}
