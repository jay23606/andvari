package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.iphone.IphoneVaultRows
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone's rows whose words are, or hold, the account's email break over lines only where the break adds no
 * character (`IdRows` in RowIdWords.swift). Left to itself, the system breaks a word wider than a line with a hyphen of
 * its own, which a reader can take for a character of the address and type with it. Checked here from the Swift
 * sources, as the iPhone's own tests run only on the Mac:
 *
 * 1. Every row the shared code draws with the account's email as its words, and the rows that name the account and its
 *    server, are in the set of account lines.
 * 2. Each id this set adds is still a row of the shared code, so a row renamed there cannot leave the set naming
 *    nothing.
 * 3. A small title in that set, a section's header, is drawn with the same breaking, not as the plain header.
 */
class IphoneAccountLinesTest {
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "app-ios/project.yml").isFile && File(dir, "core/src").isDirectory) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/project.yml with core/src above ${File("").absolutePath}")
    }

    private fun source(path: String): String = File(root, path).also { assertTrue(it.isFile, "$it") }.readText()

    /** The ids of `IdRows.accountLines`, read from its set's literal. */
    private fun accountLines(): Set<String> {
        val text = source(ID_WORDS)
        val start = text.indexOf(SET_START)
        if (start < 0) fail("$ID_WORDS has no `$SET_START`")
        val end = text.indexOf(']', start + SET_START.length)
        if (end < 0) fail("$ID_WORDS: the set of account lines is not closed")
        val literal = text.substring(start + SET_START.length, end)
        return Regex("\"([^\"]*)\"").findAll(literal).map { it.groupValues[1] }.toSet()
    }

    /**
     * Attack: a row that draws the account's email left out of the set, so that the system may break the address with a
     * hyphen of its own.
     */
    @Test
    fun everyRowThatNamesTheAccountIsAnAccountLine() {
        val lines = accountLines()
        for (id in EMAIL_ROWS + ACCOUNT_ROWS) assertTrue(id in lines, "$id is not one of the account lines: $lines")
    }

    /** Attack: a row renamed in the shared code while the set keeps its old id, which then names no row. */
    @Test
    fun eachIdTheSetAddsIsStillARowOfTheSharedCode() {
        val files = File(root, SHARED).walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
        assertTrue(files.isNotEmpty(), "the bed: the shared code's iPhone rows under $SHARED")
        val shared = files.joinToString("\n") { it.readText() }
        for (id in WRITTEN_OUT) assertTrue("\"$id\"" in shared, "no row \"$id\" in the shared code under $SHARED")
    }

    /**
     * Attack: a small title in the set drawn as the plain header, whose words the system breaks with a hyphen of its
     * own.
     */
    @Test
    fun aHeaderThatIsAnAccountLineIsDrawnWithTheBreaksOfAnId() {
        val text = source(WORD_VIEWS)
        val start = text.indexOf("struct RowTitleView")
        val end = text.indexOf("struct RowLineView", start + 1)
        if (start < 0 || end < 0) fail("$WORD_VIEWS has no RowTitleView before RowLineView")
        val title = text.substring(start, end)
        val branch = title.indexOf(SMALL_ACCOUNT_LINE)
        assertTrue(branch >= 0, "RowTitleView draws a small title that is an account line as the plain header")
        val drawn = title.indexOf("RowIdWords(", branch)
        val next = title.indexOf("} else", branch)
        assertTrue(drawn in branch until next, "RowTitleView's branch for a small account line draws through RowIdWords")
        val upper = title.indexOf("upper: true", drawn)
        assertTrue(upper in drawn until next, "a header that is an account line keeps the header's upper case")
    }

    private companion object {
        const val ID_WORDS = "app-ios/Andvari/Views/Rows/RowIdWords.swift"
        const val WORD_VIEWS = "app-ios/Andvari/Views/Rows/RowWordViews.swift"
        const val SHARED = "core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone"
        const val SET_START = "static let accountLines: Set<String> = ["
        const val SMALL_ACCOUNT_LINE = "if row.small && IdRows.isAccountLine(row)"

        /** The rows the shared code draws with the account's email as their words. */
        val EMAIL_ROWS = listOf(
            IphoneVaultRows.SETTINGS_EMAIL, "signUpCode.email", "operatorHelp.email", "replacePassword.title",
            "frame.kitWiped.account", "vault.kit.email",
        )

        /** The lock screen's title and the kit page's line of the account a new kit is for: each names the account. */
        val ACCOUNT_ROWS = listOf("lock.title", "vault.kit.account")

        /** The ids the set adds that the shared code writes out whole. */
        val WRITTEN_OUT = listOf(
            "signUpCode.email", "operatorHelp.email", "replacePassword.title", "frame.kitWiped.account",
        )
    }
}
