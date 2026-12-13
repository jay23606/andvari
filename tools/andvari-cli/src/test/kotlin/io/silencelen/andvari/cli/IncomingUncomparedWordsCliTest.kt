package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The words of `andvari-cli vault incoming V` for a sender whose comparison codes were not compared on this account: the
 * mark after the line that names the vault and its sender, and the refusal of `--accept` without `--uncompared`, which
 * accepts nothing.
 */
class IncomingUncomparedWordsCliTest {
    private val mark = "codes not compared: compare them before you accept"
    private val refusal = "codes not compared with this person: compare them first (andvari-cli link compare CONTACT), " +
        "or add --uncompared to accept anyway. Nothing was accepted."
    private val helpNote = "    --uncompared: add, or accept a vault from, a person whose codes you haven't compared. " +
        "Compare them first: link compare CONTACT"

    @Test fun theHelpExplainsTheUncomparedSwitchOnALineOfItsOwn() {
        val help = ByteArrayOutputStream().also { assertEquals(0, Cli.run(listOf("--help"), PrintStream(it))) }.toString()
        assertEquals(1, help.lines().count { it == helpNote }, help)
        assertTrue(help.lines().any { it.contains("add V CONTACT [--role writer|reader] [--uncompared]") }, help)
        assertTrue(help.lines().any { it.contains("incoming V --accept [--uncompared]|--decline") }, help)
    }

    /** The vault's name in typographic double quotes, as the tool prints it, then " from ". */
    private fun namedFrom(name: String) = "${Char(0x201C)}$name${Char(0x201D)} from "

    /**
     * [creator] makes a connect link and [answerer] answers it; only [creator] types the other's code, so on [answerer]'s
     * side the contact stays not compared. Answers the answerer's user id as the creator names it.
     */
    private fun connectCreatorComparesOnly(w: CliWorld, creator: File, answerer: File): String {
        val url = w.run(creator, "link", "create").ok().lines().last { it.contains("://") }.trim()
        val linkFile = File(w.tmp, "words-one-side-${creator.name}-${answerer.name}.txt").also { it.writeText(url) }
        val creatorId = Regex("answered: contact ([0-9a-f-]{36})").find(w.run(answerer, "link", "open", "--link-file", linkFile.path).ok())!!.groupValues[1]
        val answers = w.run(creator, "link", "answers").ok()
        val answererId = Regex("connected: ([0-9a-f-]{36})").find(answers)?.groupValues?.get(1) ?: error(answers)
        val theirCode = Regex("Your code: ([0-9 ]+?)\\s{2,}").find(w.run(answerer, "link", "code", creatorId).ok())!!.groupValues[1]
        assertTrue(w.run(creator, "link", "compare", answererId, "--code", theirCode).ok().contains("codes match"))
        return answererId
    }

    /** The one line of [out] that names [name]. */
    private fun lineNaming(out: String, name: String): String {
        val lines = out.lines().filter { it.contains(name) }
        assertEquals(1, lines.size, "one line names $name in: $out")
        return lines.single()
    }

    @Test fun anUncomparedSendersLineEndsWithTheMarkInItsWords() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.com")
            val bob = w.account("bob@example.com")
            val bobId = connectCreatorComparesOnly(w, creator = me, answerer = bob)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            w.run(me, "vault", "add", v, bobId).ok()
            val asked = w.run(bob, "vault", "incoming", v).exits(2, "asked with no answer")
            val line = lineNaming(asked.out, "Family")
            assertTrue(line.startsWith(namedFrom("Family")), line)
            assertTrue(line.endsWith("  $mark"), line)
            val sender = line.removePrefix(namedFrom("Family")).removeSuffix("  $mark")
            assertTrue(sender.isNotBlank(), "the sender is named: $line")
            assertFalse(sender.contains(mark), line)
            assertEquals(1, asked.out.lines().count { it.contains(mark) }, "only the vault's line carries the mark: ${asked.out}")
            assertFalse((asked.out + asked.err).contains("not_compared"), "no raw code is shown: ${asked.out}${asked.err}")
        }
    }

    @Test fun aComparedSendersLineCarriesNoMark() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.com")
            val bob = w.account("bob@example.com")
            val (_, bobId) = w.connect(me, bob)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            w.run(me, "vault", "add", v, bobId).ok()
            val asked = w.run(bob, "vault", "incoming", v).exits(2, "asked with no answer")
            val line = lineNaming(asked.out, "Family")
            assertTrue(line.startsWith(namedFrom("Family")), line)
            assertFalse((asked.out + asked.err).contains(mark), "a compared sender: no mark: ${asked.out}${asked.err}")
            assertFalse((asked.out + asked.err).contains("not compared"), "a compared sender: no mark: ${asked.out}${asked.err}")
        }
    }

    @Test fun acceptingWithoutUncomparedIsRefusedInItsWordsAndAcceptsNothing() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.com")
            val bob = w.account("bob@example.com")
            val bobId = connectCreatorComparesOnly(w, creator = me, answerer = bob)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            w.run(me, "vault", "add", v, bobId).ok()
            val refused = w.run(bob, "vault", "incoming", v, "--accept")
            assertNotEquals(0, refused.code, refused.out + refused.err)
            assertEquals(listOf("andvari-cli: $refusal"), refused.err.lines().filter { it.isNotEmpty() }, refused.err)
            // The offered vault is listed before it is taken in, but its name is not open on this device until then.
            fun listed(): String = w.run(bob, "vault", "list").ok().lines().single { it.contains(v) }
            assertFalse(listed().contains("Family"), "nothing was accepted: ${listed()}")
            // The offer still stands, and the switch the words name takes it in.
            w.run(bob, "vault", "incoming", v).exits(2, "the offer still asks")
            w.run(bob, "vault", "incoming", v, "--accept", "--uncompared").ok()
            assertTrue(listed().contains("Family"), "accepted with --uncompared: ${listed()}")
        }
    }
}
