package io.silencelen.andvari.core.client.onboard

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source guard: "Finish setting up this server" checks this device's pin for the origin before anything that signs or
 * sends card 0 from the values branch (a kept offer or a served setup block). Read from source with patterns, a net
 * for the commonest slips and not a proof; the behaviour tests carry the meaning.
 *
 * It holds when either:
 * - in finish, outside the stored-card branch, a pin check comes before the first `InstanceCard.sign(` and before the
 *   first `INSTANCE_CARD_PUT`; or
 * - in values, a pin check comes before the first `Values(` it makes, and finish calls values before it signs or sends.
 *
 * A pin check is `pinState(origin)` (or `pinState(session.origin)`) compared with `PinState.None` by `==`, `!=`, `is`
 * or `!is`, either way round. `pinFor(...)` is not one: it answers null for a forked or damaged record.
 *
 * The scanner is first run on planted files, so a scanner that finds nothing because it is broken goes red. The
 * patterns pin a required boundary; change one only with a written security review.
 */
class SetupCardPinnedSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    /** [text] without comments: a check in a comment is not a check. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    /** The index just past the brace that closes the one opening at [open], skipping string and char literals; -1 if none. */
    private fun closing(c: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < c.length) {
            val ch = c[i]
            when {
                c.startsWith("\"\"\"", i) -> {
                    val end = c.indexOf("\"\"\"", i + 3)
                    if (end < 0) return -1
                    i = end + 3
                    continue
                }
                ch == '"' || ch == '\'' -> {
                    var j = i + 1
                    while (j < c.length && c[j] != ch) j += if (c[j] == '\\') 2 else 1
                    i = j + 1
                    continue
                }
                ch == '{' -> depth++
                ch == '}' -> {
                    depth--
                    if (depth == 0) return i + 1
                }
            }
            i++
        }
        return -1
    }

    /** The body of the function whose declaration starts with [signature] (its outer braces included); null if absent. */
    private fun body(c: String, signature: String): String? {
        val at = c.indexOf(signature)
        if (at < 0) return null
        val open = c.indexOf('{', at)
        if (open < 0) return null
        val end = closing(c, open)
        return if (end < 0) null else c.substring(open, end)
    }

    /** [b] with the stored-card branch (`is StoredCard0 -> { ... }`) cut out. */
    private fun withoutStoredCardBranch(b: String): String {
        val m = Regex("""\bis\s+StoredCard0\s*->\s*\{""").find(b) ?: return b
        val open = m.range.last
        val end = closing(b, open)
        return if (end < 0) b else b.substring(0, m.range.first) + b.substring(end)
    }

    private val pinCheck = Regex(
        """\bpinState\s*\(\s*(?:session\s*\.\s*)?origin\s*\)\s*(?:==|!=|!is|is)\s*(?:[\w.]*\.)?PinState\s*\.\s*None\b""" +
            """|(?:[\w.]*\.)?PinState\s*\.\s*None\s*(?:==|!=)\s*(?:[\w.]*\.)?pinState\s*\(\s*(?:session\s*\.\s*)?origin\s*\)""",
    )
    private val signs = Regex("""\bInstanceCard\s*\.\s*sign\s*\(""")
    private val sends = Regex("""\bINSTANCE_CARD_PUT\b""")
    private val makesValues = Regex("""(?<![\w.])Values\s*\(""")
    private val callsValues = Regex("""(?<![\w.])values\s*\(\s*\)""")

    /** Null when [source] checks the pin before the values branch signs or sends; else why not. */
    private fun verdict(source: String): String? {
        val c = code(source)
        val finish = body(c, SetupCardPinnedSeam.FINISH) ?: return "no finish"
        val firstAct = listOfNotNull(signs.find(finish)?.range?.first, sends.find(finish)?.range?.first).minOrNull()
            ?: return "finish neither signs nor sends inline: revise this guard under a written security review"
        val beforeAct = withoutStoredCardBranch(finish.substring(0, firstAct))
        if (pinCheck.containsMatchIn(beforeAct)) return null
        val values = body(c, SetupCardPinnedSeam.VALUES) ?: return "no pin check before the values branch signs or sends"
        val firstValues = makesValues.find(values)?.range?.first ?: return "values makes no Values"
        val valuesCalled = callsValues.find(finish)?.range?.first?.let { it < firstAct } ?: false
        if (valuesCalled && pinCheck.containsMatchIn(values.substring(0, firstValues))) return null
        return "no pin check before the values branch signs or sends"
    }

    // ---------------------------------------------------------------------------------------------- planted files

    /** The shape of finish and values today, abridged: the pin is checked only on the stored-card branch. */
    private val today = """
        class SetupResume {
            private suspend fun values(): Any {
                if (session.role != "operator") return SetupDue.No
                val served = read() ?: return SetupDue.Unreachable
                if (served.cards.isNotEmpty()) return StoredCard0(served.cards.first())
                SetupOffers(state).get(origin)?.let { k -> return Values(k.instanceId, k.name, k.kind, k.recoveryFp, kept = true) }
                val s = served.setup ?: return SetupDue.No
                return Values(s.instanceId, s.name, s.kind, s.recoveryFp, kept = false)
            }
            suspend fun finish(password: CharArray): Reauthed<String> {
                val current = key(password)
                val v = when (val x = values()) {
                    is SetupDue -> return Reauthed.Refused(SETUP_DONE)
                    is StoredCard0 -> {
                        if (trust.pinState(origin) != io.silencelen.andvari.core.client.pin.PinState.None) return Reauthed.Refused(SETUP_DONE)
                        return Reauthed.Done("h")
                    }
                    else -> x as Values
                }
                val frame = account.signing.use { InstanceCard.sign(crypto, it, card) }
                val r = client.call(WireRoute.INSTANCE_CARD_PUT, bodyJson = body)
                return Reauthed.Done("h")
            }
        }
    """

    private fun planted(old: String, new: String): String {
        assertTrue(old in today, "planted: the text to replace is in the abridged file")
        return today.replace(old, new)
    }

    /** The fix in finish: the pin checked on the values branch, before the signature. */
    private val fixedInFinish = planted("                    else -> x as Values\n",
        "                    else -> {\n                        if (trust.pinState(origin) !is PinState.None) return Reauthed.Refused(SETUP_DONE)\n                        x as Values\n                    }\n")

    /** The fix in values: the pin checked before any Values is made. */
    private val fixedInValues = planted("                if (served.cards.isNotEmpty()) return StoredCard0(served.cards.first())\n",
        "                if (served.cards.isNotEmpty()) return StoredCard0(served.cards.first())\n                if (PinState.None != trust.pinState(session.origin)) return SetupDue.No\n")

    /** The fix in finish before the values read: the whole act refused under a pin. */
    private val fixedBeforeTheRead = planted("                val current = key(password)\n",
        "                if (trust.pinState(origin) != PinState.None) return Reauthed.Refused(SETUP_DONE)\n                val current = key(password)\n")

    /** The check placed after the signature. */
    private val checkAfterSign = planted("                val r = client.call(WireRoute.INSTANCE_CARD_PUT, bodyJson = body)\n",
        "                if (trust.pinState(origin) != PinState.None) return Reauthed.Refused(SETUP_DONE)\n                val r = client.call(WireRoute.INSTANCE_CARD_PUT, bodyJson = body)\n")

    /** The check only in comments. */
    private val checkInComments = planted("                    else -> x as Values\n",
        "                    // if (trust.pinState(origin) != PinState.None) return Reauthed.Refused(SETUP_DONE)\n" +
            "                    /* trust.pinState(origin) != PinState.None */\n                    else -> x as Values\n")

    /** pinFor stands in for the check: it misses a forked or damaged record. */
    private val pinForInstead = planted("                    else -> x as Values\n",
        "                    else -> {\n                        if (trust.pinFor(origin) != null) return Reauthed.Refused(SETUP_DONE)\n                        x as Values\n                    }\n")

    /** In values, the check after the kept offer's Values: a kept offer still signs. */
    private val valuesCheckTooLate = planted("                val s = served.setup ?: return SetupDue.No\n",
        "                val s = served.setup ?: return SetupDue.No\n                if (trust.pinState(origin) != PinState.None) return SetupDue.No\n")

    @Test
    fun theScannerTellsPlantedFixesFromPlantedSlips() {
        assertEquals(null, verdict(fixedInFinish), "fixed in finish")
        assertEquals(null, verdict(fixedInValues), "fixed in values")
        assertEquals(null, verdict(fixedBeforeTheRead), "fixed before the read")
        for ((name, text) in listOf(
            "today" to today, "after the signature" to checkAfterSign, "in comments only" to checkInComments,
            "pinFor instead" to pinForInstead, "values, after the kept offer" to valuesCheckTooLate,
        )) {
            assertTrue(verdict(text) != null, "$name: taken for a fix")
        }
    }

    @Test
    fun setupResumeChecksThePinBeforeTheValuesBranchSignsOrSends() {
        val file = repo.resolve(SetupCardPinnedSeam.SOURCE)
        assertTrue(file.isFile, "the source is at ${SetupCardPinnedSeam.SOURCE}")
        assertEquals(null, verdict(file.readText()), SetupCardPinnedSeam.SOURCE)
    }
}
