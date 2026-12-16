package io.silencelen.andvari.core.app.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Asking before showing or copying, second set: what is checked by reading the sources of every app (JVM only; the repository's root is found
 * as the first set finds it, from the system property `andvari.vectors.dir`).
 *  1. THE FIXED MASK: every run of mask dots any app draws for a hidden secret is exactly eight dots ("\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022"),
 *     whatever the value's length, empty included; the only other run is the two dots before a card's last four
 *     ("\u2022\u20224242"). No mask is made from a value's length ("\u2022".repeat(n), String(repeating: "\u2022", count: n)). Scanned:
 *     Android and desktop (src/main), core (commonMain, the iPhone's shared screens included), the iPhone's Swift app,
 *     the web vault and the extension (product files, no tests). Each app's own mask constant is eight dots.
 *  2. THE ONE ROAD: screens open a secret only through `AskAgainApi.requestSecret`. No screen
 *     file of Android, the desktop or the iPhone's shared model calls `revealSecret(` (an editor that loads a secret
 *     into its field that way is the case the KEPT form ends); only the wrappers that pass the call on are allowed.
 *  3. THE SETTING STAYS ON THE DEVICE: no file of core that is sent, synced or served (the wire model, the account's synced state, the sync,
 *     the server's policy and its clamps) names the ask-again setting, so nothing remote can carry or turn it off.
 *  4. THE ASK KEY: the engine's challenge for a biometric ask is made from the crypto provider's random
 *     bytes, never kotlin.random (the fake's Random is allowed in the fake only).
 * These cases pin required behaviour; change a list, pattern or assertion only with a written security review.
 */
class AskSourceScanTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private fun files(dir: String, ext: Set<String>, skip: (String) -> Boolean = { false }): List<File> {
        val root = repo.resolve(dir)
        assertTrue(root.isDirectory, "the scan found $dir")
        return root.walkTopDown().filter { it.isFile && it.extension in ext && !skip(rel(it)) && !debugOnlySwift(it) }.toList()
    }

    /**
     * A Swift file wrapped WHOLE in one `#if DEBUG` ... `#endif` is compiled only into Debug builds, never into the shipped
     * (Release, TestFlight, App Store) app, so the scan skips it (decided). "Whole" is checked
     * mechanically: the first code line is `#if DEBUG`, the last code line is `#endif`, and there is exactly one `#if` and
     * one `#endif` in the file (no `#else` that could ship code). Anything else is scanned.
     */
    private fun debugOnlySwift(f: File): Boolean {
        if (f.extension != "swift") return false
        val lines = f.readLines().map { code(it).trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return false
        val ifs = lines.count { it.startsWith("#if") }
        val ends = lines.count { it.startsWith("#endif") }
        val elses = lines.count { it.startsWith("#else") || it.startsWith("#elseif") }
        return lines.first() == "#if DEBUG" && lines.last() == "#endif" && ifs == 1 && ends == 1 && elses == 0
    }

    @Test fun theDebugOnlySkip_takesOnlyAFileWrappedWhole() {
        val dir = kotlin.io.path.createTempDirectory("debugonly").toFile()
        try {
            fun f(name: String, text: String) = File(dir, name).apply { writeText(text) }
            assertTrue(debugOnlySwift(f("a.swift", "// header\n#if DEBUG\nlet x = 1\n#endif\n")))
            assertTrue(!debugOnlySwift(f("b.swift", "import X\n#if DEBUG\nlet x = 1\n#endif\n")))
            assertTrue(!debugOnlySwift(f("c.swift", "#if DEBUG\nlet x = 1\n#else\nlet y = 2\n#endif\n")))
            assertTrue(!debugOnlySwift(f("d.swift", "#if DEBUG\nlet x = 1\n#endif\nlet y = 2\n")))
            assertTrue(!debugOnlySwift(f("e.swift", "#if DEBUG\n#if os(iOS)\nlet x = 1\n#endif\n#endif\n")))
        } finally { dir.deleteRecursively() }
    }

    private fun rel(f: File): String = f.relativeTo(repo).invariantSeparatorsPath

    private val isTestPath: (String) -> Boolean = { p ->
        Regex("""(^|/)(test|tests|androidTest|commonTest|jvmTest|testing|e2e|journeys|node_modules|build|dist)(/|$)""").containsMatchIn(p) ||
            Regex("""\.(test|testkit|harness\.test)\.tsx?$|Tests?\.(kt|swift)$|UITests""").containsMatchIn(p)
    }

    /** The code of a line: a line comment cut off, and nothing for a line that is only a comment. */
    private fun code(line: String): String {
        val t = line.trimStart()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        val at = line.indexOf("//").takeIf { it >= 0 && !line.substring(0, it).endsWith(":") } ?: return line
        return line.substring(0, at)
    }

    private fun maskSources(): List<File> =
        files("app-android/src/main", setOf("kt"), isTestPath) +
            files("app-desktop/src/main", setOf("kt"), isTestPath) +
            files("core/src/commonMain", setOf("kt"), isTestPath) +
            files("app-ios", setOf("swift"), isTestPath) +
            files("web/src", setOf("ts", "tsx"), isTestPath) +
            files("extension/src", setOf("ts"), isTestPath)

    // ---- 1. the fixed mask ----

    @Test fun everyRunOfMaskDotsIsEightOrTheTwoBeforeACardsLastFour() {
        val bad = ArrayList<String>()
        val run = Regex("""(?:\u2022|\\u2022){2,}""")
        for (f in maskSources()) {
            f.readLines().forEachIndexed { i, line ->
                for (m in run.findAll(code(line))) {
                    val dots = m.value.replace("\\u2022", "\u2022").length
                    if (dots != 8 && dots != 2) bad += "${rel(f)}:${i + 1}: $dots dots: ${line.trim()}"
                }
            }
        }
        assertEquals(emptyList(), bad, "a hidden secret's mask is exactly eight dots on every app")
    }

    @Test fun noMaskIsMadeFromAValuesLength() {
        val bad = ArrayList<String>()
        val made = listOf(
            Regex("""["'](?:\u2022|\\u2022)["']\s*\.repeat\(\s*(?!8\s*\))"""),
            Regex("""String\(\s*repeating:\s*"(?:\u2022|\\u\{2022\})"\s*,\s*count:\s*(?!8\s*\))"""),
            Regex("""'\u2022'\s*\.toString\(\)\s*\.repeat\(\s*(?!8\s*\))"""),
            Regex("""(?:\u2022|\\u2022)["']?\s*\)?\s*\.repeat\(\s*\w+\.(length|size|count)"""),
            Regex("""\.map\s*\{\s*'\u2022'\s*\}|\.replace\(/\./g,\s*["']\u2022["']\)|\.replace\(Regex\("\."\),\s*"\u2022"\)"""),
        )
        for (f in maskSources()) {
            f.readLines().forEachIndexed { i, line ->
                val c = code(line)
                if (made.any { it.containsMatchIn(c) }) bad += "${rel(f)}:${i + 1}: ${line.trim()}"
            }
        }
        assertEquals(emptyList(), bad, "a mask made from a value tells its length")
    }

    @Test fun eachAppsMaskConstantIsEightDots() {
        val eight = "\u2022".repeat(8)
        val constants = mapOf(
            "app-android/src/main/kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt" to Regex("""internal const val MASK = "([^"]*)""""),
            "app-desktop/src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultItemsScreens.kt" to Regex("""internal const val MASK = "([^"]*)""""),
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone/IphoneItemRows.kt" to Regex("""const val MASK = "([^"]*)""""),
            "extension/src/popup.ts" to Regex("""const HIDDEN_MASK = "([^"]*)";"""),
        )
        for ((path, re) in constants) {
            val text = repo.resolve(path).readText()
            assertEquals(eight, re.find(text)?.groupValues?.get(1), "$path: the mask constant")
        }
        val web = repo.resolve("web/src/ui/Vault.tsx").readText()
        assertTrue("export const HIDDEN_MASK = \"\u2022\".repeat(8);" in web, "web/src/ui/Vault.tsx: the mask constant is eight dots")
    }

    // ---- 2. the one road ----

    @Test fun noScreenOpensASecretOtherThanThroughTheAsk() {
        val screens = files("app-android/src/main", setOf("kt"), isTestPath) +
            files("app-desktop/src/main", setOf("kt"), isTestPath) +
            files("core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone", setOf("kt"), isTestPath)
        val call = Regex("""\brevealSecret\(""")
        val passOn = Regex("""override\s+fun\s+revealSecret\(.*\)\s*:\s*String\?\s*=.*\binner\.revealSecret\(""")
        val bad = ArrayList<String>()
        for (f in screens) {
            f.readLines().forEachIndexed { i, line ->
                val c = code(line)
                if (call.containsMatchIn(c) && !passOn.containsMatchIn(c)) bad += "${rel(f)}:${i + 1}: ${line.trim()}"
            }
        }
        assertEquals(emptyList(), bad, "a screen opens a secret through revealSecret, not through AskAgainApi.requestSecret")
    }

    // ---- 3. the setting is never sent, synced or served ----

    @Test fun noSentSyncedOrServedFileNamesTheSetting() {
        val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core"
        val scanned = files("$core/model", setOf("kt")) +
            files("$core/client/items", setOf("kt")) +
            listOf("client/AccountState.kt", "client/AccountStateSync.kt", "client/SyncEngine.kt", "client/ClientPolicyClamps.kt", "client/AndvariApi.kt")
                .map { repo.resolve("$core/$it") }
                .onEach { assertTrue(it.isFile, "the scan found ${rel(it)}") }
        val names = Regex("""askAgain|ask_again|askagain|AskAgain|ASK_AGAIN|askBefore|ask_before""")
        val naming = scanned.filter { names.containsMatchIn(it.readText()) }.map(::rel)
        assertEquals(emptyList(), naming, "a sent, synced or served file names the ask-again setting")
    }

    // ---- 4. the challenge's randomness (the ask key) ----

    @Test fun theEnginesChallengeComesFromTheCryptoProvidersRandomBytes() {
        val made = files("core/src/commonMain", setOf("kt"), isTestPath)
            .filter { "/fake/" !in rel(it) && Regex("""\bAskChallenge\(""").containsMatchIn(it.readText().lines().joinToString("\n") { l -> code(l) }) }
        assertTrue(made.isNotEmpty(), "no engine file makes an AskChallenge: the biometric ask is not built (the ask key)")
        for (f in made) {
            val text = f.readLines().joinToString("\n") { code(it) }
            assertTrue("randomBytes(" in text, "${rel(f)}: the challenge is not taken from the crypto provider's randomBytes")
            assertTrue("kotlin.random" !in text && !Regex("""\bRandom\.next""").containsMatchIn(text), "${rel(f)}: kotlin.random is not a CSPRNG")
        }
    }
}
