package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.AskKeySourceKit.codeOnly
import io.silencelen.andvari.core.app.AskKeySourceKit.coreMainSources
import io.silencelen.andvari.core.app.AskKeySourceKit.faults
import io.silencelen.andvari.core.app.AskKeySourceKit.packageOf
import io.silencelen.andvari.core.app.AskKeySourceKit.rel
import io.silencelen.andvari.core.app.AskKeySourceKit.repo
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The fingerprint ask key's yes, checked by reflection and by reading core's sources: a biometric answer reaches the
 * engine only as a [BiometricAnswer] (never a yes-or-no handed in), and the engine uses the answer's key only where it
 * verifies the signature the key gave. No product name is written here beyond the contract's ([AskAgainApi],
 * [BiometricAnswer] and its key's use); the engine's names come from [AskKeyTestSeam]. Each case pins required
 * behaviour; a list, word, pattern or assertion changes only on purpose, with a reason, never just to pass.
 */
class AskKeySourceGuardTest {
    // ---- the entries that take an answer ----

    private val answerWords = setOf(
        "answer", "answered", "answers", "yes", "ok", "okay", "success", "succeed", "succeeded", "successful", "confirm",
        "confirmed", "approve", "approved", "grant", "granted", "verified", "authenticated", "passed", "accept",
        "accepted", "result", "done",
    )
    private val biometricWords = setOf("biometric", "biometrics", "fingerprint", "finger", "face", "touch", "bio")

    /** The words of a method's name, lowercase: camel case, capitals and underscores split. */
    private fun words(name: String): Set<String> =
        Regex("""[A-Z]+(?![a-z])|[A-Z]?[a-z]+|[0-9]+""").findAll(name).map { it.value.lowercase() }.toSet()

    /** A method's parameters as a caller passes them (a suspend function's continuation left out). */
    private fun params(m: Method): List<Class<*>> =
        m.parameterTypes.toList().let { p -> if (p.lastOrNull()?.name == "kotlin.coroutines.Continuation") p.dropLast(1) else p }

    /** What breaks the rule among [c]'s public methods (its own and inherited ones, the JVM's Object's left out). */
    private fun entryFaults(c: Class<*>): List<String> {
        val out = ArrayList<String>()
        for (m in c.methods) {
            if (m.isSynthetic || m.isBridge || '$' in m.name || m.declaringClass == Any::class.java || !Modifier.isPublic(m.modifiers)) continue
            val w = words(m.name)
            val answer = w.any { it in answerWords }
            val biometric = w.any { it in biometricWords }
            val p = params(m)
            val shown = "${c.name}.${m.name}(${p.joinToString { it.simpleName }})"
            if (answer && (biometric || "ask" in w)) {
                val byKey = p == listOf(BiometricAnswer::class.java)
                val byPassword = "password" in w && p == listOf(CharArray::class.java)
                if (!byKey && !byPassword) out += "$shown: an answer to the ask takes one BiometricAnswer (or, for the master password, one CharArray)"
            }
            val takesBoolean = p.any { it == java.lang.Boolean.TYPE || it == java.lang.Boolean::class.java }
            if (biometric && takesBoolean && !(m.name.startsWith("set") && !answer)) out += "$shown: a biometric entry takes a Boolean"
        }
        return out
    }

    private interface SampleYesOrNo {
        fun answerAskWithBiometric(ok: Boolean)
    }

    private interface SampleNoArgYes {
        fun biometricSucceeded()
    }

    private interface SampleBareBytes {
        fun answerAskWithSignature(signature: ByteArray)
    }

    private interface SampleOkProperty {
        var fingerprintOk: Boolean
    }

    private interface SampleStatus {
        fun onBiometricResult(code: Int)
    }

    private interface SampleKept {
        fun answerAskWithBiometric(result: BiometricAnswer)
        fun answerAskWithPassword(password: CharArray)
        fun setAskAgain(on: Boolean)
        fun setFingerprintAsk(on: Boolean)
        fun useMasterPasswordForAsk()
        fun askChallenge(): AskChallenge?
    }

    /** Every class of core's compiled main code that implements [AskAgainApi] (the interface itself left out). */
    private fun compiledImplementers(): List<Class<*>> {
        val ask = AskAgainApi::class.java
        val where = File(ask.protectionDomain.codeSource.location.toURI())
        val names = if (where.isDirectory) {
            where.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.map { it.relativeTo(where).invariantSeparatorsPath }.toList()
        } else {
            JarFile(where).use { jar -> jar.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toList() }
        }
        val failed = ArrayList<String>()
        val classes = names.map { it.removeSuffix(".class").replace('/', '.') }
            .filterNot { it.endsWith("module-info") || it.endsWith("package-info") || it.startsWith("META-INF") }
            .mapNotNull { n ->
                try {
                    Class.forName(n, false, ask.classLoader)
                } catch (e: Throwable) {
                    failed += "$n: ${e::class.simpleName}"
                    null
                }
            }
        assertEquals(emptyList<String>(), failed, "the rig: every class of core's compiled main code loads for the check")
        assertTrue(classes.size > 100, "the rig: the walk found core's compiled main code at $where (${classes.size} classes)")
        return classes.filter { it != ask && ask.isAssignableFrom(it) }
    }

    /**
     * PROVES: every public method of [AskAgainApi], of the engine types the seam names, and of every class of core's
     *   compiled main code that implements [AskAgainApi], whose name makes it an answer to the ask or a biometric
     *   answer (an answer word such as answer, yes, ok, success, confirm, approve, verified, authenticated, passed or
     *   result, with "ask" or a biometric word such as biometric, fingerprint, face or touch) takes exactly one
     *   parameter: a [BiometricAnswer], or a CharArray for the master-password answer (its name says "password"). None
     *   takes a Boolean, a status value, the signature's bytes or nothing as a yes; no public method with a biometric
     *   word takes a Boolean unless it is a setter with no answer word (a setting, never a yes); [BiometricAnswer]
     *   carries no Boolean and its key's use takes bytes and gives bytes; and [AskAgainApi] has its biometric entry.
     *   The rule is first shown to catch written samples (a yes-or-no, a call with no answer, bare signature bytes, an
     *   "ok" property, a status code) and to pass a sample that keeps it.
     * HOLDS NOW: answerAskWithBiometric takes a BiometricAnswer and answerAskWithPassword a
     *   CharArray, and the only implementer today (the fake) keeps the rule.
     * GREEN WITH: stays green; an engine entry that takes a yes-or-no, an overload that takes the signature bytes, or a
     *   Boolean on the answer turns it red.
     */
    @Test
    fun everyBiometricAnswerEntryTakesABiometricAnswer() {
        for (bad in listOf(SampleYesOrNo::class.java, SampleNoArgYes::class.java, SampleBareBytes::class.java, SampleOkProperty::class.java, SampleStatus::class.java)) {
            assertTrue(entryFaults(bad).isNotEmpty(), "the rule catches the written sample ${bad.simpleName}")
        }
        assertEquals(emptyList(), entryFaults(SampleKept::class.java), "the rule passes the written sample that keeps it")

        val named = AskKeyTestSeam.askEngineTypes()
        for (t in named) assertTrue(AskAgainApi::class.java.isAssignableFrom(t), "a named engine type implements AskAgainApi: ${t.name}")
        val checked = (listOf<Class<*>>(AskAgainApi::class.java) + named + compiledImplementers()).distinct()
        val bad = checked.flatMap { entryFaults(it) }.distinct()
        assertEquals(emptyList(), bad, "checked: ${checked.map { it.name }}")

        val answerMethods = BiometricAnswer::class.java.methods.filter { !it.isSynthetic && it.declaringClass != Any::class.java }
        assertEquals(
            emptyList(),
            answerMethods.filter { it.returnType == java.lang.Boolean.TYPE || it.returnType == java.lang.Boolean::class.java }.map { it.name },
            "a BiometricAnswer carries no yes-or-no",
        )
        assertTrue(
            answerMethods.any { it.name == "useKey" && params(it) == listOf(ByteArray::class.java) && it.returnType == ByteArray::class.java },
            "a BiometricAnswer's key use takes the bytes to sign and gives the key's output",
        )
        assertTrue(
            AskAgainApi::class.java.methods.any { params(it) == listOf(BiometricAnswer::class.java) },
            "AskAgainApi takes a biometric answer as a BiometricAnswer",
        )
    }

    // ---- where the key is used ----

    private val goodNested = """
        class A {
            fun yes(answer: BiometricAnswer, kept: Key, challenge: ByteArray): Boolean =
                kept.verify(challenge, answer.useKey(challenge))
        }
    """.trimIndent()

    private val goodNamed = """
        class B {
            override fun useKey(input: ByteArray): ByteArray = sign(input)

            fun check(answer: BiometricAnswer, kept: Key, sent: ByteArray): Boolean {
                val sig = try {
                    answer.useKey(sent)
                } catch (e: Exception) {
                    return false
                }
                // answer.useKey(other) in a comment is not a call, nor "answer.useKey(other)" in a string
                val shown = "{" + 'x' + "}"
                return kept.verify(sent, sig)
            }
        }
    """.trimIndent()

    private val goodScoped = """
        fun check(a: BiometricAnswer, k: Key, b: ByteArray): Boolean = a.useKey(b).let { s -> k.verify(b, s) }
    """.trimIndent()

    private val badFormOnly = """
        fun check(a: BiometricAnswer, b: ByteArray): Boolean {
            val out = a.useKey(b)
            return out.size in 8..72 && out[0] == 0x30.toByte()
        }
    """.trimIndent()

    private val badOtherBytes = """
        fun check(a: BiometricAnswer, k: Key, b: ByteArray): Boolean {
            val out = a.useKey(b)
            return out.isNotEmpty() && k.verify(b, b)
        }
    """.trimIndent()

    private val badReference = """
        fun check(a: BiometricAnswer, k: Key, b: ByteArray): Boolean {
            val use = a::useKey
            return k.verify(b, use(b))
        }
    """.trimIndent()

    private val badElsewhere = """
        fun check(a: BiometricAnswer, k: Key, b: ByteArray): Boolean = k.verify(b, a.useKey(b))
        fun other(a: BiometricAnswer) { a.useKey(ByteArray(32)) }
    """.trimIndent()

    /**
     * PROVES: in core's main sources (every source folder of core but the tests', less the stand-in folders the seam
     *   names, which never reach a release), [BiometricAnswer.useKey] is called only inside the functions the seam
     *   names as verify sites (never referenced as `::useKey`, never called anywhere else), and each named site exists,
     *   calls it, and hands the bytes each of its calls returns to the signature check the seam names: the call nested
     *   in the check's arguments, or its bytes named and that name among the check's arguments, or passed on by a
     *   `.let`-style block to the check. The reader is first shown to pass written samples that keep the rule and to
     *   catch samples that break it (a form check only, a check of other bytes, a reference, a call outside the site).
     * HOLDS NOW: outside the stand-in no core main source uses the key (its declaration in
     *   the contract is not a use); the fake's form check stands in for a verification only in the fake.
     * GREEN WITH: stays green when the engine's verify sites are named; a key use outside them, or a site that does not
     *   hand the key's bytes to the check, turns it red.
     */
    @Test
    fun useKeyIsCalledOnlyAtTheNamedVerifySites_whichVerifyTheBytesItReturned() {
        val check = AskKeyTestSeam.askSignatureCheck()
        assertTrue(Regex("""[A-Za-z_]\w*""").matches(check), "the signature check is named by a function name: $check")
        val samples = mapOf(
            "goodNested" to (goodNested to setOf("yes")),
            "goodNamed" to (goodNamed to setOf("check")),
            "goodScoped" to (goodScoped to setOf("check")),
        )
        for ((n, s) in samples) assertEquals(emptyList(), faults(n, s.first, s.second, "verify"), "the reader passes the written sample $n")
        val broken = mapOf(
            "badFormOnly" to badFormOnly,
            "badOtherBytes" to badOtherBytes,
            "badReference" to badReference,
            "badElsewhere" to badElsewhere,
        )
        for ((n, s) in broken) assertTrue(faults(n, s, setOf("check"), "verify").isNotEmpty(), "the reader catches the written sample $n")

        val sites = AskKeyTestSeam.askVerifySites()
        val standIns = AskKeyTestSeam.standInSources()
        val bad = ArrayList<String>()
        for (s in sites) {
            if (standIns.any { s.file.startsWith(it) }) bad += "${s.file}: a named verify site is in a skipped stand-in folder"
        }
        val sources = coreMainSources().filter { f -> standIns.none { rel(f).startsWith(it) } }
        val byPath = sources.associateBy { rel(it) }
        for (s in sites) {
            if (s.file !in byPath) bad += "${s.file}: a named verify site is not a core main source"
        }
        for (f in sources) {
            val path = rel(f)
            val text = f.readText()
            val mine = sites.filter { it.file == path }.map { it.function }.toSet()
            if (mine.isEmpty() && "useKey" !in text) continue
            bad += faults(path, text, mine, check)
        }
        assertEquals(emptyList(), bad, "named sites: $sites; check: $check")
    }

    /**
     * PROVES: the stand-in folders the verify-site check skips never reach a release: each is a folder of core's main
     *   sources; no release source of the Android or desktop app (src/main, src/release) names a package declared
     *   there; no core main source outside them that names [BiometricAnswer] names such a package; and no engine type
     *   the seam names is declared in one. So skipping them cannot hide the engine's own use of the key.
     * HOLDS NOW: the fake's folder is the only stand-in, and only previews, screen tests
     *   and debug builds name it.
     * GREEN WITH: stays green; a folder named a stand-in that a release reaches, or that the engine's ask code names,
     *   turns it red.
     */
    @Test
    fun theFoldersTheVerifySiteCheckSkipsAreNeverInARelease() {
        val standIns = AskKeyTestSeam.standInSources()
        val mains = coreMainSources()
        val packages = LinkedHashSet<String>()
        for (s in standIns) {
            assertTrue(s.startsWith("core/src/") && s.endsWith("/"), "a skipped folder is a folder of core's sources: $s")
            val inside = mains.filter { rel(it).startsWith(s) }
            assertTrue(inside.isNotEmpty(), "a skipped folder holds core main sources: $s")
            inside.forEach { packages += packageOf(it) }
        }
        val words = packages.filter { it.isNotEmpty() }.map { Regex("""(?<![\w.])${Regex.escape(it)}(?!\w)""") }
        fun names(f: File): Boolean = codeOnly(f.readText()).let { t -> words.any { it.containsMatchIn(t) } }

        val release = listOf("app-android/src/main", "app-android/src/release", "app-desktop/src/main").map(repo::resolve).filter { it.isDirectory }
        assertTrue(release.size >= 2, "the rig: the apps' release sources are found")
        val fromRelease = release.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
            .filter { names(it) }.map { rel(it) }
        assertEquals(emptyList(), fromRelease, "a release source of an app names a skipped stand-in folder's package")

        val answerWord = Regex("""(?<![\w$])BiometricAnswer(?![\w$])""")
        val fromAsk = mains.filter { f -> standIns.none { rel(f).startsWith(it) } }
            .filter { f -> answerWord.containsMatchIn(codeOnly(f.readText())) && names(f) }.map { rel(it) }
        assertEquals(emptyList(), fromAsk, "a core main source that takes the biometric answer names a skipped stand-in folder's package")

        val inStandIns = AskKeyTestSeam.askEngineTypes().filter { t -> t.name.substringBeforeLast('.', "") in packages }.map { it.name }
        assertEquals(emptyList(), inStandIns, "a named engine type is declared in a skipped stand-in folder's package")
    }
}
