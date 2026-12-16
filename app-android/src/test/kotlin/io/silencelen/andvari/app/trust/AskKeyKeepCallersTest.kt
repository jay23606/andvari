package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Who may keep a fingerprint ask key without a pass. [io.silencelen.andvari.core.app.AskKeyApi.keepAskPublicKey] keeps a
 * key with no proof that the master password was just asked for: in 1.0 it has no pass. So its callers in the app are
 * held to one road, [FingerprintAsk.turnOn] (never passed on as a function reference), and `turnOn` itself is called
 * or referenced, in any form, only from the places listed in
 * [TURN_ON_CALLERS], each of which runs it straight after the master-password yes of an ask that was shown. Turning the
 * fingerprint ask on from Settings goes through [FingerprintAsk.askThenTurnOn], which spends a pass instead.
 */
class AskKeyKeepCallersTest {
    private val main = File("src/main/kotlin")

    /** One call in the app's main code: its file (from the main source root) and the function it is written in. */
    internal data class Site(val file: String, val function: String)

    private fun sources(): Map<String, String> =
        main.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
            .associate { it.relativeTo(main).invariantSeparatorsPath to codeOnly(it.readText()) }

    /**
     * Every match of [call] in [code] that [counts], with the innermost function whose body holds it ("" outside any
     * function).
     */
    private fun sitesIn(file: String, code: String, call: Regex, counts: (MatchResult) -> Boolean = { true }): List<Site> {
        val bodies = FUN.findAll(code).mapNotNull { m ->
            val open = code.indexOf('{', m.range.last).takeIf { it >= 0 } ?: return@mapNotNull null
            val close = closing(code, open) ?: return@mapNotNull null
            Triple(m.range.first, open..close, m.groupValues[1])
        }.toList()
        return call.findAll(code).filter(counts).map { hit ->
            val inside = bodies.filter { hit.range.first in it.second }.maxByOrNull { it.first }
            Site(file, inside?.third ?: "")
        }.toList()
    }

    private fun sites(call: Regex): List<Site> = sources().flatMap { (file, code) -> sitesIn(file, code, call) }

    /**
     * A bare `turnOn(` in [code] that calls a function: not after a dot or `::` (the other rules count those), and not
     * the name of a function being declared.
     */
    private fun bareTurnOns(file: String, code: String): List<Site> = sitesIn(file, code, BARE_TURN_ON) { hit ->
        val before = code.substring(0, hit.range.first).trimEnd()
        !before.endsWith('.') && !before.endsWith(':') && !DECLARED.containsMatchIn(before)
    }

    /**
     * Every way [file]'s [code] reaches `turnOn` or the keep without a pass: a call after a dot anywhere, and outside
     * [FINGERPRINT_ASK] also a function reference (`::turnOn`, `::keepAskPublicKey`) or a bare `turnOn(` (inside
     * `with(fingerprintAsk) { }` or `apply { }`, say).
     */
    private fun turnOnFormsIn(file: String, code: String): List<Site> {
        val dotted = sitesIn(file, code, TURN_ON)
        if (file == FINGERPRINT_ASK) return dotted
        return dotted + sitesIn(file, code, TURN_ON_REF) + sitesIn(file, code, KEEP_REF) + bareTurnOns(file, code)
    }

    @Test fun theReaderFindsACallAndItsFunction() {
        val sample = codeOnly(
            """
            class A {
                fun alias(x: String) = "k.${'$'}x"
                // keepAskPublicKey(spki) in a comment
                fun turnOn(keys: Keys) {
                    val s = "keepAskPublicKey(spki)"
                    if (keys.keepAskPublicKey(spki)) return
                }
                fun other() { ask.turnOn(keys, id) }
            }
            """.trimIndent(),
        )
        assertEquals(listOf(Site("s", "turnOn")), sitesIn("s", sample, KEEP), "the call, not the comment or the text")
        assertEquals(listOf(Site("s", "other")), sitesIn("s", sample, TURN_ON))
    }

    @Test fun theReaderFindsReferencesAndBareCalls_outsideFingerprintAsk() {
        val sample = codeOnly(
            """
            class B {
                fun turnOn(keys: Keys) { }
                fun <T> turnOn(t: T) { }
                fun viaWith() { with(ask) { turnOn(keys, id) } }
                fun viaApply() { ask.apply { turnOn (keys, id) } }
                fun viaRef() { val f = ask::turnOn }
                fun viaKeepRef() { run(keys :: keepAskPublicKey) }
                fun dotted() { ask . turnOn(keys, id) }
                fun notThese() {
                    askThenTurnOn(keys, id)
                    turnOnQuickUnlock()
                    val f = ask::turnOnLater
                    val s = "turnOn(x) ::turnOn ::keepAskPublicKey"
                    // turnOn(keys, id) and ask::turnOn in a comment
                }
            }
            """.trimIndent(),
        )
        assertEquals(
            listOf(Site("s", "viaWith"), Site("s", "viaApply")), bareTurnOns("s", sample),
            "bare calls, not a declaration, a dotted call, a longer name, a text or a comment",
        )
        assertEquals(listOf(Site("s", "viaRef")), sitesIn("s", sample, TURN_ON_REF), "a reference to turnOn")
        assertEquals(listOf(Site("s", "viaKeepRef")), sitesIn("s", sample, KEEP_REF), "a reference to the keep without a pass")
        assertEquals(
            setOf(Site("s", "viaWith"), Site("s", "viaApply"), Site("s", "viaRef"), Site("s", "viaKeepRef"), Site("s", "dotted")),
            turnOnFormsIn("s", sample).toSet(), "every form counts outside FingerprintAsk.kt",
        )
        assertEquals(listOf(Site(FINGERPRINT_ASK, "dotted")), turnOnFormsIn(FINGERPRINT_ASK, sample), "inside it, a dotted call still counts")
    }

    @Test fun theKeepWithoutAPassIsCalledOnlyInsideTurnOn() {
        val found = sites(KEEP) + sites(KEEP_REF)
        assertTrue(found.isNotEmpty(), "the reader finds the one call in the app's main sources")
        assertEquals(
            listOf(Site(FINGERPRINT_ASK, "turnOn")), found,
            "keepAskPublicKey is called only inside FingerprintAsk.turnOn, and never passed on as a reference",
        )
    }

    @Test fun turnOnIsCalledOnlyFromTheListedPlaces() {
        assertEquals(
            TURN_ON_CALLERS, sources().flatMap { (file, code) -> turnOnFormsIn(file, code) }.toSet(),
            "every main-code call or reference of turnOn is listed, and every listed one is there",
        )
    }

    private companion object {
        const val FINGERPRINT_ASK = "io/silencelen/andvari/app/trust/FingerprintAsk.kt"

        /**
         * The places in the app's main code that call or pass on [FingerprintAsk.turnOn], in any form (a dotted call, a
         * bare call, a function reference). One entry only may go in: the place that offers to turn the fingerprint ask
         * on again after its key is gone ([FingerprintAskResult.KEY_GONE]), and only inside the master-password yes of a
         * fingerprint ask that was shown. It is added here on purpose, with a reason, for that one place only.
         */
        val TURN_ON_CALLERS: Set<Site> = setOf(Site("io/silencelen/andvari/app/trust/FingerprintAskRoad.kt", "turnOnWith"))

        val KEEP = Regex("""(?<![\w$])keepAskPublicKey\s*\(""")
        val KEEP_REF = Regex("""::\s*keepAskPublicKey(?![\w$])""")
        val TURN_ON = Regex("""\.\s*turnOn\s*\(""")
        val TURN_ON_REF = Regex("""::\s*turnOn(?![\w$])""")
        val BARE_TURN_ON = Regex("""(?<![\w$])turnOn\s*\(""")

        /** Text that ends with `fun` (and type parameters): what follows is a function being declared. */
        val DECLARED = Regex("""(?<![\w$])fun(?:\s*<[^>]*>)?$""")
        val FUN = Regex("""(?<![\w$])fun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""")

        /** The end of the block that opens at [open]; null when it does not close. */
        fun closing(code: String, open: Int): Int? {
            var depth = 0
            for (i in open until code.length) {
                when (code[i]) {
                    '{' -> depth++
                    '}' -> if (--depth == 0) return i
                }
            }
            return null
        }

        /** [src] with every comment, string and character literal blanked (line breaks kept). */
        fun codeOnly(src: String): String {
            val out = StringBuilder(src.length)
            fun blank(c: Char) = if (c == '\n') '\n' else ' '
            var i = 0
            while (i < src.length) {
                val rest = src.length - i
                when {
                    src.startsWith("//", i) -> while (i < src.length && src[i] != '\n') out.append(blank(src[i++]))
                    src.startsWith("/*", i) -> {
                        val end = src.indexOf("*/", i + 2).let { if (it < 0) src.length else it + 2 }
                        while (i < end) out.append(blank(src[i++]))
                    }
                    rest >= 3 && src.startsWith("\"\"\"", i) -> {
                        val end = src.indexOf("\"\"\"", i + 3).let { if (it < 0) src.length else it + 3 }
                        while (i < end) out.append(blank(src[i++]))
                    }
                    src[i] == '"' || src[i] == '\'' -> {
                        val q = src[i]
                        out.append(' ')
                        i++
                        while (i < src.length && src[i] != q && src[i] != '\n') {
                            if (src[i] == '\\' && i + 1 < src.length) {
                                out.append(' ')
                                i++
                            }
                            out.append(blank(src[i++]))
                        }
                        if (i < src.length && src[i] == q) {
                            out.append(' ')
                            i++
                        }
                    }
                    else -> out.append(src[i++])
                }
            }
            return out.toString()
        }
    }
}
