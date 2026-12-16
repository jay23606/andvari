package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The fingerprint ask's system prompt on Android, checked by reading the app's main sources: the prompt carries the
 * ask key's CryptoObject (so the key can sign only behind it), allows a strong biometric only (never the screen lock's
 * PIN, pattern or password, never a weak biometric), and the biometric answer reaches the engine only from the ask's
 * prompt files ([AskKeyAndroidTestSeam.askPromptFiles]).
 *
 * Only the ask is in scope: quick unlock, the passkey person check and the key wrap show the same system prompt for
 * other designs and are not read here. Plain JVM, run from the module's folder (the repository's root is found from
 * it). Each case pins required behaviour; a list, pattern or assertion changes only on purpose, with a reason.
 */
class AskKeyPromptSourceTest {
    private val repo: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").isFile && File(it, "app-android/src/main").isDirectory }
        ?: error("the rig: the repository's root is not found up from ${File("").absolutePath}")

    private class Source(val path: String, val code: String)

    /** The ask's prompt files the seam names, read as code. An empty list fails here. */
    private fun named(): List<Source> {
        val files = AskKeyAndroidTestSeam.askPromptFiles()
        assertTrue(files.isNotEmpty(), "the ask's prompt files are named")
        return files.distinct().map { p ->
            assertTrue(p.startsWith("app-android/src/main/") && p.endsWith(".kt"), "a prompt file is a Kotlin file of the app's main sources: $p")
            val f = File(repo, p)
            assertTrue(f.isFile, "the prompt file exists: $p")
            Source(p, KotlinReader.codeOnly(f.readText()))
        }
    }

    private fun word(w: String) = Regex("""(?<![\w$])${Regex.escape(w)}(?![\w$])""")

    /**
     * The prompt's authenticate calls in [code]: each its line and its count of arguments. A call by a dot is always
     * counted; a bare one too, unless the file declares its own function of that name (a helper that wraps the
     * prompt, whose own dotted call is then counted). Declarations are not calls.
     */
    private fun promptCalls(code: String): List<Pair<Int, Int>> {
        val declaration = Regex("""(?<![\w$])fun\s+(?:<[^{}()]*?>\s*)?(?:[\w.<>?, *]+?\.)?$""")
        val ownHelper = Regex("""(?<![\w$])fun\s+(?:<[^{}()]*?>\s*)?(?:[\w.<>?, *]+?\.)?authenticate\s*\(""").containsMatchIn(code)
        val found = ArrayList<Pair<Int, Int>>()
        for (m in Regex("""(?<![\w$])authenticate\s*\(""").findAll(code)) {
            if (declaration.containsMatchIn(code.substring(maxOf(0, m.range.first - 200), m.range.first))) continue
            val dotted = code.substring(0, m.range.first).trimEnd().endsWith(".")
            if (!dotted && ownHelper) continue
            val close = KotlinReader.closing(code, m.range.last) ?: continue
            found += KotlinReader.lineOf(code, m.range.first) to KotlinReader.arguments(code.substring(m.range.last + 1, close))
        }
        return found
    }

    /** The allowed-authenticators calls in [code]: each its line and its argument, spaces and the usual qualifiers taken out. */
    private fun allowedCalls(code: String): List<Pair<Int, String>> =
        Regex("""(?<![\w$])setAllowedAuthenticators\s*\(""").findAll(code).mapNotNull { m ->
            KotlinReader.closing(code, m.range.last)?.let { close ->
                KotlinReader.lineOf(code, m.range.first) to code.substring(m.range.last + 1, close).replace(Regex("""\s"""), "")
                    .replace("androidx.biometric.", "").replace("BiometricManager.", "").replace("Authenticators.", "")
            }
        }.toList()

    /** What lets more than a strong biometric through: the screen lock, a weak biometric, the old switch for the screen lock. */
    private val weaker = listOf("DEVICE_CREDENTIAL", "BIOMETRIC_WEAK", "setDeviceCredentialAllowed")

    private fun samplePrompt(call: String) = """
        class Ask {
            fun show(activity: FragmentActivity, signature: Signature) {
                val prompt = BiometricPrompt(activity, activity.mainExecutor, callback)
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setNegativeButtonText(negative)
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .build()
                // prompt.authenticate(info) in a comment is not a call
                prompt.authenticate(info, BiometricPrompt.CryptoObject(signature))
            }

            fun answered(answer: BiometricAnswer) = gate.$call(answer)
        }
    """.trimIndent()

    private val sampleOwnHelper = """
        private fun authenticate(a: FragmentActivity, s: Signature, t: String) {
            prompt.authenticate(info, BiometricPrompt.CryptoObject(s))
        }
        fun go() = authenticate(activity, signature, title)
    """.trimIndent()

    /**
     * PROVES: in the ask's prompt files every authenticate call of the system prompt passes a CryptoObject (the
     *   two-argument form, which carries the ask key's Signature), and the files hold at least one such call. The
     *   reader is first shown to count a written sample right (the two-argument call, a one-argument call by a dot, a
     *   bare one-argument call inside `with(prompt)`, a helper of the file's own that wraps the prompt).
     * FAILS WHEN: the seam names no prompt file ("the ask's prompt files are named" fails), or a prompt there is shown
     *   without the key's CryptoObject.
     * GREEN WITH: the ask's prompt shows the system prompt only with the ask key's CryptoObject, and its files are named.
     */
    @Test
    fun everyPromptOfTheAskCarriesTheKeysCryptoObject() {
        val call = AskKeyAndroidTestSeam.askAnswerCall()
        assertEquals(listOf(2), promptCalls(KotlinReader.codeOnly(samplePrompt(call))).map { it.second }, "the reader counts the written two-argument call")
        assertEquals(listOf(1), promptCalls(KotlinReader.codeOnly("fun f() { prompt.authenticate(info) }")).map { it.second }, "the reader counts a one-argument call")
        assertEquals(listOf(1), promptCalls(KotlinReader.codeOnly("fun f() { with(prompt) { authenticate(info) } }")).map { it.second }, "the reader counts a bare call")
        assertEquals(listOf(2), promptCalls(KotlinReader.codeOnly(sampleOwnHelper)).map { it.second }, "the reader reads through a helper of the file's own")

        val files = named()
        val calls = files.flatMap { s -> promptCalls(s.code).map { (line, n) -> Triple(s.path, line, n) } }
        assertTrue(calls.isNotEmpty(), "the ask's prompt files show the system prompt (an authenticate call): ${files.map { it.path }}")
        assertEquals(
            emptyList(),
            calls.filter { it.third != 2 }.map { "${it.first}:${it.second}: authenticate( with ${it.third} argument(s)" },
            "every prompt of the ask passes the key's CryptoObject (the two-argument authenticate)",
        )
    }

    /**
     * PROVES: the ask's prompt files name the authenticators the prompt allows, every setAllowedAuthenticators call
     *   there names BIOMETRIC_STRONG and nothing else, and none of the files names DEVICE_CREDENTIAL, BIOMETRIC_WEAK or
     *   setDeviceCredentialAllowed. The reader is first shown to pass the written strong-only sample and to catch a
     *   strong-or-screen-lock argument, a value from elsewhere, a weak biometric and the old screen-lock switch.
     * FAILS WHEN: the seam names no prompt file ("the ask's prompt files are named" fails), or a prompt there allows
     *   more than a strong biometric.
     * GREEN WITH: the ask's prompt allows a strong biometric only.
     */
    @Test
    fun theAsksPromptAllowsAStrongBiometricOnly() {
        fun faults(code: String): List<String> =
            allowedCalls(code).filter { it.second != "BIOMETRIC_STRONG" }.map { "line ${it.first}: setAllowedAuthenticators(${it.second})" } +
                weaker.filter { word(it).containsMatchIn(code) }.map { "names $it" }
        val call = AskKeyAndroidTestSeam.askAnswerCall()
        assertEquals(emptyList(), faults(KotlinReader.codeOnly(samplePrompt(call))), "the reader passes the written strong-only sample")
        for (bad in listOf(
            ".setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)",
            ".setAllowedAuthenticators(ALLOWED)",
            ".setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK)",
            ".setDeviceCredentialAllowed(true)",
        )) {
            assertTrue(faults(KotlinReader.codeOnly("val info = builder$bad.build()")).isNotEmpty(), "the reader catches the written sample $bad")
        }

        val files = named()
        val allowed = files.flatMap { s -> allowedCalls(s.code).map { s.path to it } }
        assertTrue(allowed.isNotEmpty(), "the ask's prompt names the authenticators it allows (setAllowedAuthenticators): ${files.map { it.path }}")
        val bad = files.flatMap { s -> faults(s.code).map { "${s.path}: $it" } }
        assertEquals(emptyList(), bad, "the ask's prompt allows a strong biometric only")
    }

    /**
     * PROVES: the engine call that hands over the biometric answer ([AskKeyAndroidTestSeam.askAnswerCall]) is made in
     *   the ask's prompt files and appears in no other source file of the app's main sources, so no other screen can
     *   answer the ask by fingerprint. The reader is first shown to find the call in a written sample and not in a
     *   comment.
     * FAILS WHEN: the seam names no prompt file ("the ask's prompt files are named" fails), or another main source
     *   file makes the answer call.
     * GREEN WITH: the ask's prompt files are named and hold the only answer call.
     */
    @Test
    fun theBiometricAnswerReachesTheEngineOnlyFromTheAsksPrompt() {
        val call = AskKeyAndroidTestSeam.askAnswerCall()
        assertTrue(Regex("""[A-Za-z_]\w*""").matches(call), "the answer call is named by a function name: $call")
        val w = word(call)
        assertTrue(w.containsMatchIn(KotlinReader.codeOnly(samplePrompt(call))), "the reader finds the answer call in the written sample")
        assertFalse(w.containsMatchIn(KotlinReader.codeOnly("// gate.$call(answer)\nval s = \"gate.$call(answer)\"")), "the reader does not take a comment or a string for the call")

        val files = named()
        assertTrue(files.any { w.containsMatchIn(it.code) }, "the ask's prompt files hand the answer to the engine ($call): ${files.map { it.path }}")
        val mine = files.map { it.path }.toSet()
        val elsewhere = File(repo, "app-android/src/main").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }
            .map { it.relativeTo(repo).invariantSeparatorsPath }
            .filter { it !in mine && w.containsMatchIn(KotlinReader.codeOnly(File(repo, it).readText())) }
            .toList()
        assertEquals(emptyList(), elsewhere, "the biometric answer is handed to the engine only from the ask's prompt files")
    }
}

/**
 * Reading Kotlin source as code: comments and the insides of string and character literals set aside, every character
 * kept in place so offsets and lines stay true, the code of string templates kept as code.
 */
private object KotlinReader {
    fun codeOnly(src: String): String {
        val out = StringBuilder(src.length)
        val modes = ArrayList<Char>().apply { add('c') }
        val depth = ArrayList<Int>().apply { add(0) }
        fun blank(c: Char) = if (c == '\n') '\n' else ' '
        var i = 0
        while (i < src.length) {
            val c = src[i]
            when (modes.last()) {
                'c' -> when {
                    src.startsWith("//", i) -> {
                        while (i < src.length && src[i] != '\n') { out.append(' '); i++ }
                    }
                    src.startsWith("/*", i) -> {
                        var open = 0
                        do {
                            when {
                                src.startsWith("/*", i) -> { open++; out.append("  "); i += 2 }
                                src.startsWith("*/", i) -> { open--; out.append("  "); i += 2 }
                                else -> { out.append(blank(src[i])); i++ }
                            }
                        } while (open > 0 && i < src.length)
                    }
                    src.startsWith("\"\"\"", i) -> { out.append("\"\"\""); i += 3; modes.add('r'); depth.add(0) }
                    c == '"' -> { out.append('"'); i++; modes.add('s'); depth.add(0) }
                    c == '\'' -> {
                        var j = i + 1
                        if (j < src.length && src[j] == '\\') j += 2 else j += 1
                        while (j < src.length && src[j] != '\'' && src[j] != '\n') j++
                        out.append('\'')
                        for (k in i + 1 until minOf(j, src.length)) out.append(blank(src[k]))
                        if (j < src.length) out.append(src[j])
                        i = j + 1
                    }
                    c == '{' -> { depth[depth.size - 1]++; out.append(c); i++ }
                    c == '}' && modes.size > 1 && depth.last() == 0 -> { modes.removeAt(modes.size - 1); depth.removeAt(depth.size - 1); out.append(' '); i++ }
                    c == '}' -> { depth[depth.size - 1]--; out.append(c); i++ }
                    else -> { out.append(c); i++ }
                }
                's' -> when {
                    c == '\\' -> { out.append(' '); i++; if (i < src.length) { out.append(blank(src[i])); i++ } }
                    c == '"' -> { out.append('"'); i++; modes.removeAt(modes.size - 1); depth.removeAt(depth.size - 1) }
                    src.startsWith("\${", i) -> { out.append("  "); i += 2; modes.add('c'); depth.add(0) }
                    else -> { out.append(blank(c)); i++ }
                }
                else -> when {
                    src.startsWith("\"\"\"", i) -> {
                        var j = i
                        while (src.startsWith("\"\"\"\"", j)) j++
                        for (k in i until j) out.append(' ')
                        out.append("\"\"\"")
                        i = j + 3
                        modes.removeAt(modes.size - 1)
                        depth.removeAt(depth.size - 1)
                    }
                    src.startsWith("\${", i) -> { out.append("  "); i += 2; modes.add('c'); depth.add(0) }
                    else -> { out.append(blank(c)); i++ }
                }
            }
        }
        return out.toString()
    }

    fun closing(code: String, open: Int): Int? {
        val o = code[open]
        val c = when (o) { '(' -> ')'; '[' -> ']'; '{' -> '}'; else -> return null }
        var n = 0
        for (k in open until code.length) {
            if (code[k] == o) n++ else if (code[k] == c) { n--; if (n == 0) return k }
        }
        return null
    }

    fun lineOf(code: String, at: Int): Int = code.substring(0, at.coerceIn(0, code.length)).count { it == '\n' } + 1

    /** How many arguments the text inside a call's brackets holds (top-level commas; a trailing comma adds none). */
    fun arguments(inside: String): Int {
        if (inside.isBlank()) return 0
        var nest = 0
        var n = 1
        for (ch in inside) {
            when (ch) {
                '(', '[', '{' -> nest++
                ')', ']', '}' -> nest--
                ',' -> if (nest == 0) n++
            }
        }
        if (inside.trimEnd().endsWith(",")) n--
        return n
    }
}
