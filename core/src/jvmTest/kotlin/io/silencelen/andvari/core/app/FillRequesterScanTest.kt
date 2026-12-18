package io.silencelen.andvari.core.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every fill unlock and fill pick in main code names the requester it is for: the app, and the site where there is
 * one, that a fill unlock's one fill is bound to. Main code is core's main sources, the Android app's main Kotlin (its
 * main folder and every folder beside it that is not a test folder) and the iPhone app's Swift (the app, its AutoFill
 * extension and its Safari extension; not their tests, UI tests or scripts). Each file is read with its comments and
 * the insides of its strings set aside, so only code counts.
 *
 * A call is one of [NAMES] followed by an opening bracket, where the word before the name is not `fun` or `func` (a
 * type parameter list or a receiver type may sit between them). Its arguments run from that bracket to the one that
 * closes it, across lines. A trailing lambda is not an argument, and the body of a lambda passed inside the brackets
 * is not read either: only what the call itself passes counts.
 *
 * Rule 1: a call passes when its arguments hold the word `requester`, as a named argument or as a variable or
 * parameter of that name. A call that names no requester is refused, and so is a literal null (nil in Swift) in its
 * arguments, with two exceptions:
 * - the core's own road for a fill unlock that named no requester, by file and code text: in EngineAsk.kt the
 *   two-argument pick that passes null on, and in EngineAppApi.kt the body of the internal two-argument pick;
 * - the constant [NO_FILL_CONSTANT] in place of a requester, only in the two passkey activities, by file.
 *
 * Rule 2: the exceptions hold. Rule 3: the scan finds the product's calls that name their requester. Rule 4: the
 * scanner itself reads calls, declarations, comments and strings as it should.
 */
class FillRequesterScanTest {
    /** One call found: its file, the line of its name, the name, and "ok" or the rule it breaks. */
    private data class Call(val path: String, val line: Int, val name: String, val verdict: String, val noFill: Boolean) {
        val file: String get() = path.substringAfterLast('/')

        override fun toString() = "$path:$line $name $verdict"
    }

    @Test fun rule1_everyFillCallInMainCodeNamesItsRequester() {
        found.forEach { println(it) }
        val refused = found.filter { !it.verdict.startsWith(OK) }
        val perFile = found.groupingBy { it.file }.eachCount().entries.joinToString(", ") { "${it.key} ${it.value}" }
        assertTrue(
            refused.isEmpty(),
            "rule 1: ${refused.size} fill calls in main code do not name their requester:\n" + refused.joinToString("\n") +
                "\ncalls found per file: $perFile",
        )
    }

    @Test fun rule2_eachPlaceOfTheCoreNullRoadIsFoundOnce() {
        val wrong = NULL_ROADS.keys.mapNotNull { f ->
            val n = found.count { it.file == f && it.verdict == OK_NULL_ROAD }
            if (n == 1) null else "$f found $n times"
        }
        assertTrue(wrong.isEmpty(), "rule 2: each place of the core's null road is found exactly once: $wrong")
    }

    @Test fun rule2_theNoFillConstantIsDeclaredOnceInTheAndroidApp() {
        val declared = androidMain().flatMap { f ->
            NO_FILL_DECLARED.findAll(AskKeySourceKit.codeOnly(f.readText())).map { AskKeySourceKit.rel(f) }.toList()
        }
        assertEquals(1, declared.size, "rule 2: $NO_FILL_CONSTANT is declared exactly once in the Android app's main code: $declared")
    }

    @Test fun rule2_theNoFillConstantIsPassedOnlyInTheTwoPasskeyFiles() {
        val elsewhere = found.filter { it.noFill && it.file !in NO_FILL_FILES }
        assertTrue(elsewhere.isEmpty(), "rule 2: $NO_FILL_CONSTANT is passed only in $NO_FILL_FILES:\n" + elsewhere.joinToString("\n"))
    }

    @Test fun rule3_theScanFindsTheProductsCallsThatNameTheirRequester() {
        val missed = POSITIVE.flatMap { (file, names) ->
            names.mapNotNull { (name, want) ->
                val got = found.count { it.file == file && it.name == name && it.verdict == OK }
                if (got == want) null else "$file $name: found $got naming its requester, expected $want"
            }
        }
        assertTrue(missed.isEmpty(), "rule 3: the scan finds the product's calls that name their requester:\n" + missed.joinToString("\n"))
    }

    @Test fun rule4_aDeclarationIsNotACall() {
        val kt = listOf(
            "interface Api { fun fillOnePick(itemId: String, requester: FillRequester, onResult: (FillCredential?) -> Unit) }",
            "override suspend fun unlockForFilling(screen: LockedScreen, pw: CharArray, requester: FillRequester?): VaultUnlockResult = TODO()",
            "internal fun <T> fillUnlocked(itemId: T) = Unit",
            "fun Api.overlayUnlock(a: Int) = Unit",
        ).joinToString("\n")
        assertEquals(emptyList<String>(), verdicts("x/Api.kt", kt))
        assertEquals(emptyList<String>(), verdicts("x/Api.swift", "func quickUnlockForFilling(screen: Screen) -> Bool { true }\nfunc fillOneCardPick<T>(x: T) {}"))
    }

    @Test fun rule4_aCallInACommentOrAStringIsNotACall() {
        val kt = listOf(
            "// api.fillOnePick(a)",
            "/* api.overlayUnlock(a, b, null) */",
            "/** Calls api.fillUnlocked(a). */",
            "val s = \"api.quickUnlockForFilling(a)\"",
            "val t = \"\"\"api.fillOneCardPick(a)\"\"\"",
        ).joinToString("\n")
        assertEquals(emptyList<String>(), verdicts("x/A.kt", kt))
        assertEquals(emptyList<String>(), verdicts("x/A.swift", "// api.fillUnlocked(a, nil)\nlet s = \"api.unlockForFilling(a)\""))
    }

    @Test fun rule4_aCallAcrossTwoLinesIsReadWhole() {
        assertEquals(listOf("1 unlockForFilling $OK"), verdicts("x/A.kt", "val r = api.unlockForFilling(screen, pw,\n    requester = form)"))
        assertEquals(listOf("2 quickUnlockForFilling $NULL_LITERAL"), verdicts("x/A.kt", "\nval r = api.quickUnlockForFilling(screen,\n    null)"))
    }

    @Test fun rule4_aCallWithNoRequesterOrWithANullIsRefused() {
        assertEquals(listOf("1 fillOnePick $NO_REQUESTER"), verdicts("x/A.kt", "x.fillOnePick(a) { }"))
        assertEquals(listOf("1 overlayUnlock $NULL_LITERAL"), verdicts("x/A.kt", "x.overlayUnlock(a, b, null)"))
        assertEquals(listOf("1 fillUnlocked $NULL_LITERAL"), verdicts("x/A.kt", "x.fillUnlocked(a, requester = null)"))
        assertEquals(listOf("1 unlockForFilling $NULL_LITERAL"), verdicts("x/A.swift", "x.unlockForFilling(screen: s, requester: nil)"))
        assertEquals(listOf("1 fillOnePick $NO_REQUESTER"), verdicts("x/A.kt", "x.fillOnePick(a, { use(requester) })"))
    }

    @Test fun rule4_aCallNamingItsRequesterPasses() {
        assertEquals(listOf("1 fillOnePick $OK"), verdicts("x/A.kt", "x.fillOnePick(a, requester = r) { }"))
        assertEquals(listOf("1 fillOneCardPick $OK"), verdicts("x/A.kt", "x.fillOneCardPick(a, requester, { if (it == null) done() })"))
        assertEquals(listOf("1 overlayQuickUnlock $OK"), verdicts("x/A.swift", "x.overlayQuickUnlock(screen: s, requester: r)"))
    }

    @Test fun rule4_theNoFillConstantPassesOnlyInTheTwoPasskeyFiles() {
        val text = "overlayUnlock(a, b, c, PASSKEY_UNLOCK_GRANTS_NO_FILL)"
        for (f in NO_FILL_FILES) assertEquals(listOf("1 overlayUnlock $OK_NO_FILL"), verdicts("app-android/x/$f", text))
        assertEquals(listOf("1 overlayUnlock $NO_FILL_ELSEWHERE"), verdicts("app-android/x/AutofillUnlockActivity.kt", text))
    }

    @Test fun rule4_theCoreNullRoadPassesOnlyByItsFileAndText() {
        val ask = "internal fun fillOnePick(itemId: String, onResult: (FillCredential?) -> Unit) = fillOnePick(itemId, null, onResult)"
        assertEquals(listOf("1 fillOnePick $OK_NULL_ROAD"), verdicts("core/x/EngineAsk.kt", ask))
        assertEquals(listOf("1 fillOnePick $NULL_LITERAL"), verdicts("core/x/EngineAppApi.kt", ask))
        val api = "internal fun fillOnePick(itemId: String, onResult: (FillCredential?) -> Unit) = ask.fillOnePick(itemId, onResult)"
        assertEquals(listOf("1 fillOnePick $OK_NULL_ROAD"), verdicts("core/x/EngineAppApi.kt", api))
        assertEquals(listOf("1 fillOnePick $NO_REQUESTER"), verdicts("core/x/EngineAsk.kt", api))
        assertEquals(listOf("1 fillOnePick $NO_REQUESTER"), verdicts("core/x/EngineAppApi.kt", "fun other() = ask.fillOnePick(itemId, onResult)"))
    }

    private companion object {
        /** The fill unlocks and fill picks: core's, and the Android app's own unlock windows. */
        val NAMES = listOf("unlockForFilling", "quickUnlockForFilling", "fillOnePick", "fillOneCardPick", "fillUnlocked", "overlayUnlock", "overlayQuickUnlock")

        /** The constant a passkey unlock passes in place of a requester: it grants no fill. */
        const val NO_FILL_CONSTANT = "PASSKEY_UNLOCK_GRANTS_NO_FILL"
        val NO_FILL_FILES = setOf("PasskeyCreateActivity.kt", "PasskeyUnlockActivity.kt")

        val IOS_FOLDERS = setOf("Andvari", "AndvariAutoFill", "AndvariSafari")
        val IOS_SKIPPED = setOf("AndvariTests", "AndvariUITests", "uitest", "scripts")

        const val OK = "ok"
        const val OK_NULL_ROAD = "ok, the core's null road"
        const val OK_NO_FILL = "ok, the passkey constant in a passkey file"
        const val NO_REQUESTER = "rule 1: names no requester"
        const val NULL_LITERAL = "rule 1: passes a literal null"
        const val NO_FILL_ELSEWHERE = "rule 1: the passkey constant outside the two passkey files"

        /** Rule 3's positive control, by file and name: how many calls name their requester. */
        val POSITIVE = mapOf(
            "EngineAppApi.kt" to mapOf("fillUnlocked" to 2, "fillOnePick" to 1, "fillOneCardPick" to 1),
            "AutofillUnlockActivity.kt" to mapOf("unlockForFilling" to 1, "quickUnlockForFilling" to 1, "overlayUnlock" to 1, "overlayQuickUnlock" to 1),
        )

        val CALL = Regex("""(?<![\w$])(${NAMES.joinToString("|")})\s*(?:<[^<>(){};=]*>\s*)?\(""")
        val DECLARED = Regex("""(?<![\w$])(?:fun|func)\s*(?:<[^(){};=]*>\s*)?(?:[A-Za-z_][\w.<>?, ]*\.\s*)?$""")
        val REQUESTER = Regex("""(?<![\w$])requester(?![\w$])""")
        val NULL_WORD = Regex("""(?<![\w$])null(?![\w$])""")
        val NULL_OR_NIL = Regex("""(?<![\w$])(?:null|nil)(?![\w$])""")
        val NO_FILL_USE = Regex("""(?<![\w$])$NO_FILL_CONSTANT(?![\w$])""")
        val NO_FILL_DECLARED = Regex("""(?<![\w$])(?:val|var)\s+$NO_FILL_CONSTANT(?![\w$])""")

        /** In EngineAsk.kt: the two-argument pick, which passes null on as its requester. */
        val ASK_NULL_ROAD = Regex(
            """(?<![\w$])fun\s+fillOnePick\s*\(\s*itemId\s*:\s*String\s*,\s*onResult\s*:\s*\(\s*FillCredential\s*\?\s*\)\s*->\s*Unit\s*\)""" +
                """\s*=\s*(fillOnePick)\s*\(\s*itemId\s*,\s*null\s*,\s*onResult\s*\)""",
        )

        /** In EngineAppApi.kt: the internal two-argument pick, whose body is the engine's two-argument pick. */
        val API_NULL_ROAD = Regex(
            """(?<![\w$])internal\s+fun\s+fillOnePick\s*\(\s*itemId\s*:\s*String\s*,\s*onResult\s*:\s*\([^()]*\)\s*->\s*Unit\s*\)""" +
                """\s*(?::\s*Unit\s*)?(?:=|\{)\s*(?:return\s+)?ask\s*\.\s*(fillOnePick)\s*\(\s*itemId\s*,\s*onResult\s*\)""",
        )
        val NULL_ROADS = mapOf("EngineAsk.kt" to ASK_NULL_ROAD, "EngineAppApi.kt" to API_NULL_ROAD)

        /** Every call in main code, file by file. */
        val found: List<Call> by lazy { mainSources().flatMap { scan(AskKeySourceKit.rel(it), it.readText()) } }

        /** Core's main sources, the Android app's main Kotlin and the iPhone app's Swift. */
        fun mainSources(): List<File> = AskKeySourceKit.coreMainSources() + androidMain() + iosApp()

        /** The Android app's main Kotlin: every Kotlin file under app-android/src in a folder that is not a test folder. */
        fun androidMain(): List<File> {
            val src = AskKeySourceKit.repo.resolve("app-android/src")
            val roots = src.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("test") && !it.name.contains("Test") }
            assertTrue(roots.any { it.name == "main" }, "the rig: the Android app's main sources are under $src")
            return roots.flatMap { r -> r.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }.sortedBy { AskKeySourceKit.rel(it) }
        }

        /** The iPhone app's Swift: every Swift file in its app, AutoFill and Safari folders, none in its tests or scripts. */
        fun iosApp(): List<File> {
            val root = AskKeySourceKit.repo.resolve("app-ios")
            val all = root.walkTopDown().toList()
            for (folder in IOS_FOLDERS) assertTrue(all.any { it.isDirectory && it.name == folder }, "the rig: the iPhone app's folder $folder is under $root")
            return all.filter { f ->
                val parts = AskKeySourceKit.rel(f).split('/')
                f.isFile && f.extension == "swift" && parts.any { it in IOS_FOLDERS } && parts.none { it in IOS_SKIPPED }
            }.sortedBy { AskKeySourceKit.rel(it) }
        }

        /** What [scan] finds in [text]: one "line name verdict" per call. */
        fun verdicts(path: String, text: String): List<String> = scan(path, text).map { "${it.line} ${it.name} ${it.verdict}" }

        /** The scanner: the calls in [text], the whole text of the file at [path]; only the file's name decides an exception. */
        fun scan(path: String, text: String): List<Call> {
            val code = AskKeySourceKit.codeOnly(text)
            val file = path.substringAfterLast('/')
            val nullRoad = NULL_ROADS[file]?.findAll(code)?.map { it.groups[1]!!.range.first }?.toSet().orEmpty()
            val nulls = if (file.endsWith(".swift")) NULL_OR_NIL else NULL_WORD
            return CALL.findAll(code).mapNotNull { m ->
                val at = m.range.first
                if (DECLARED.containsMatchIn(code.substring(maxOf(0, at - 300), at))) return@mapNotNull null
                val line = 1 + (0 until at).count { code[it] == '\n' }
                val name = m.groupValues[1]
                val open = m.range.last
                val close = closeOf(code, open)
                check(close > open) { "$path:$line $name: its arguments never close" }
                val args = withoutLambdaBodies(code.substring(open + 1, close))
                val noFill = NO_FILL_USE.containsMatchIn(args)
                val verdict = when {
                    at in nullRoad -> OK_NULL_ROAD
                    nulls.containsMatchIn(args) -> NULL_LITERAL
                    noFill && file in NO_FILL_FILES -> OK_NO_FILL
                    noFill -> NO_FILL_ELSEWHERE
                    REQUESTER.containsMatchIn(args) -> OK
                    else -> NO_REQUESTER
                }
                Call(path, line, name, verdict, noFill)
            }.toList()
        }

        /** The offset of the bracket that closes the round bracket at [open] in [code], or -1. */
        fun closeOf(code: String, open: Int): Int {
            var depth = 0
            for (i in open until code.length) {
                when (code[i]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) return i
                }
            }
            return -1
        }

        /** [args] with the body of every lambda in it blanked, its line breaks kept. */
        fun withoutLambdaBodies(args: String): String {
            var depth = 0
            return buildString {
                for (c in args) {
                    when {
                        c == '{' -> { depth++; append(' ') }
                        c == '}' -> { if (depth > 0) depth--; append(' ') }
                        depth > 0 -> append(if (c == '\n') '\n' else ' ')
                        else -> append(c)
                    }
                }
            }
        }
    }
}
