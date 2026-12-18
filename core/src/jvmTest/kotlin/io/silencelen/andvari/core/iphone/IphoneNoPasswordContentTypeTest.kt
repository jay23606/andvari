package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.OldPathGuard
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * No field of the iPhone app, of its AutoFill extension or of its Safari extension carries a password's or a
 * username's content type. iOS offers to keep what is typed into such a field in the system's password store, and
 * fills or suggests a stored password there; nothing a person types into the app is offered to that store.
 *
 * Every Swift file under app-ios/Andvari, app-ios/AndvariAutoFill and app-ios/AndvariSafari is read whole. A content
 * type of `password`, `newPassword` or `username` set in any of these forms fails the test, named by its file and line:
 * `.textContentType(.x)`, `textContentType = .x`, `contentType: .x`, `content = .x` and `UITextContentType.x`, with
 * any spaces or line breaks between the parts of a form.
 */
class IphoneNoPasswordContentTypeTest {
    @Test
    fun noFieldOfTheAppOrItsExtensionsCarriesAPasswordOrUsernameContentType() {
        val root = OldPathGuard.repoRoot()
        val found = ArrayList<String>()
        for (folder in SWIFT_FOLDERS) {
            val files = File(root, folder).walkTopDown().filter { it.isFile && it.name.endsWith(".swift") }.sortedBy { it.path }.toList()
            assertTrue(files.isNotEmpty(), "$folder holds no Swift file")
            for (file in files) {
                val path = file.relativeTo(root).invariantSeparatorsPath
                for (line in PasswordContentTypes.lines(file.readText())) found += "$path:$line"
            }
        }
        assertEquals(emptyList<String>(), found, "fields that carry a password's or a username's content type")
    }

    @Test
    fun theScanFindsEachFormOnItsLineAndLeavesOtherTypesAlone() {
        val each = listOf(
            ".textContentType(.password)",
            "    .textContentType( .newPassword )",
            "field.textContentType = .username",
            "contentType: .password,",
            "content = .newPassword",
            ".textContentType(UITextContentType.username)",
            "textContentType = UITextContentType.password",
        )
        for (text in each) assertEquals(listOf(1), PasswordContentTypes.lines(text), text)

        val lines = """
            let first = 1
            .textContentType(.password)
            let second = 2
            content = .username
        """.trimIndent()
        assertEquals(listOf(2, 4), PasswordContentTypes.lines(lines), "each on its own line")

        val broken = """
            InputField(
                contentType:
                    .newPassword,
            )
        """.trimIndent()
        assertEquals(listOf(3), PasswordContentTypes.lines(broken), "a form across lines, on the line of its type")

        val none = listOf(
            ".textContentType(.oneTimeCode)",
            "contentType: .emailAddress,",
            "content = .URL",
            ".textContentType(UITextContentType.URL)",
            "field.textContentType = contentType",
            "if field.textContentType == .password {",
            "focus = .password",
            "field: .password,",
            "copySecret(.password)",
            "next.username = detail.username",
        )
        for (text in none) assertEquals(emptyList<Int>(), PasswordContentTypes.lines(text), text)
    }
}

private val SWIFT_FOLDERS = listOf("app-ios/Andvari", "app-ios/AndvariAutoFill", "app-ios/AndvariSafari")

/** Where a Swift text sets a password's or a username's content type. */
private object PasswordContentTypes {
    private const val TYPES = """(password|newPassword|username)\b"""

    private val FORMS = listOf(
        // .textContentType(.x), textContentType = .x and contentType: .x
        Regex("""[cC]ontentType\s*[(:=]\s*\.\s*$TYPES"""),
        // content = .x
        Regex("""\bcontent\s*=\s*\.\s*$TYPES"""),
        // UITextContentType.x
        Regex("""UITextContentType\s*\.\s*$TYPES"""),
    )

    /** The lines, counted from 1 and in order, on which [text] names one of the three types in one of the forms. */
    fun lines(text: String): List<Int> =
        FORMS.flatMap { form -> form.findAll(text).map { lineOf(text, it.groups[1]!!.range.first) }.toList() }.distinct().sorted()

    private fun lineOf(text: String, at: Int): Int = text.substring(0, at).lines().size
}
