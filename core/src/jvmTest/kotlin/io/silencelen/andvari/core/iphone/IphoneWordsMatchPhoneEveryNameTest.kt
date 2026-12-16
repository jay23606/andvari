package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Every line the iPhone shares by name with the Android app says what the Android app says, letter for letter. */
class IphoneWordsMatchPhoneEveryNameTest {
    /**
     * Names whose two texts differ because the two phones do different things there.
     * ITEM_COPIED_NOTE and its one-second form: the Android app clears the copied text itself while it is open and
     * its system hides the text from other apps; the iPhone lets the copy expire from the clipboard and keeps it
     * out of the clipboard shared with the person's other devices.
     * ASK_SETTING_ROW and ASK_SETTING_LINE_MASTER: On the iPhone, AutoFill always asks for Face ID in its own
     * extension, so the iPhone's setting covers only showing and copying.
     */
    private val DIFFER_ON_PURPOSE = setOf(
        "ITEM_COPIED_NOTE",
        "ITEM_COPIED_NOTE_ONE",
        "ASK_SETTING_ROW",
        "ASK_SETTING_LINE_MASTER",
    )

    private fun fileOfRepository(relative: String): String {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, relative) }.firstOrNull { it.isFile }
        return assertNotNull(file, relative).readText()
    }

    /** Every name with the texts the file gives it: `NAME("gloss", words = "...")` or `const val NAME = "..."`. */
    private fun wordsByName(source: String): Map<String, List<String>> {
        val inEnum = Regex("""(?m)^\s*([A-Z][A-Z0-9_]*)\(\s*"(?:[^"\\]|\\.)*"\s*,\s*words\s*=\s*"((?:[^"\\]|\\.)*)"""")
        val asConstant = Regex("""(?m)^\s*(?:internal\s+|private\s+)?const val ([A-Z][A-Z0-9_]*)\s*=\s*"((?:[^"\\]|\\.)*)"""")
        val found = LinkedHashMap<String, MutableList<String>>()
        for (m in inEnum.findAll(source) + asConstant.findAll(source)) {
            found.getOrPut(m.groupValues[1]) { ArrayList() }.add(m.groupValues[2])
        }
        return found
    }

    private fun shared(): Map<String, Pair<List<String>, List<String>>> {
        val phone = wordsByName(fileOfRepository("app-android/src/main/kotlin/io/silencelen/andvari/app/trust/UiText.kt"))
        val iphone = wordsByName(fileOfRepository("core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone/IphoneSentences.kt"))
        val both = LinkedHashMap<String, Pair<List<String>, List<String>>>()
        for ((name, theirs) in iphone) {
            val ours = phone[name] ?: continue
            both[name] = theirs to ours
        }
        return both
    }

    private fun differs(texts: Pair<List<String>, List<String>>): Boolean = texts.first.none { it in texts.second }

    @Test
    fun everySharedNameSaysTheSameAsTheAndroidApp() {
        val wrong = shared().filter { (name, texts) -> name !in DIFFER_ON_PURPOSE && differs(texts) }
        assertTrue(
            wrong.isEmpty(),
            "these names differ from the Android app's words:\n" + wrong.entries.joinToString("\n") { (name, texts) ->
                "$name\n  iPhone: ${texts.first}\n  Android: ${texts.second}"
            },
        )
    }

    @Test
    fun theListOfNamesThatDifferOnPurposeHoldsOnlyNamesThatStillDiffer() {
        val both = shared()
        for (name in DIFFER_ON_PURPOSE) {
            val texts = both[name]
            assertNotNull(texts, "$name is a name both files give words to")
            assertTrue(differs(texts), "$name now says the same in both files: take it off the list")
        }
        assertEquals(DIFFER_ON_PURPOSE.size, DIFFER_ON_PURPOSE.toSet().size)
    }

    @Test
    fun theReadingFindsManySharedNames() {
        val count = shared().size
        assertTrue(count > 300, "only $count shared names were read")
    }
}
