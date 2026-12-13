package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `andvari-cli vault incoming V`, against a real server: the line that names the vault and its sender marks a sender
 * whose comparison codes were not compared on this device's account, and does not mark a compared one. The owner's side
 * still refuses to add an uncompared contact unasked.
 */
class IncomingUncomparedCliTest {
    /**
     * [creator] makes a connect link and [answerer] answers it; only [comparer] (one of the two) types the other's code, so
     * on the other side the contact stays not compared. Answers (the creator's user id as the answerer names it, the
     * answerer's as the creator names it).
     */
    private fun connectOneSide(w: CliWorld, creator: File, answerer: File, comparer: File): Pair<String, String> {
        val url = w.run(creator, "link", "create").ok().lines().last { it.contains("://") }.trim()
        val linkFile = File(w.tmp, "connect-one-side-${creator.name}-${answerer.name}.txt").also { it.writeText(url) }
        val creatorId = Regex("answered: contact ([0-9a-f-]{36})").find(w.run(answerer, "link", "open", "--link-file", linkFile.path).ok())!!.groupValues[1]
        val answers = w.run(creator, "link", "answers").ok()
        val answererId = Regex("connected: ([0-9a-f-]{36})").find(answers)?.groupValues?.get(1) ?: error(answers)
        fun code(home: File, contact: String) = Regex("Your code: ([0-9 ]+?)\\s{2,}").find(w.run(home, "link", "code", contact).ok())!!.groupValues[1]
        if (comparer == creator) {
            assertTrue(w.run(creator, "link", "compare", answererId, "--code", code(answerer, creatorId)).ok().contains("codes match"))
        } else {
            assertTrue(w.run(answerer, "link", "compare", creatorId, "--code", code(creator, answererId)).ok().contains("codes match"))
        }
        return creatorId to answererId
    }

    /** The line `vault incoming` printed that names [name]. */
    private fun lineNaming(out: String, name: String): String = out.lines().firstOrNull { it.contains(name) } ?: error("no line names $name in: $out")

    @Test fun theIncomingLineMarksASenderWhoseCodesWereNotComparedHere() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.com")
            val bob = w.account("bob@example.com")
            // The owner compared codes with bob; bob never did with the owner.
            val (_, bobId) = connectOneSide(w, creator = me, answerer = bob, comparer = me)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            w.run(me, "vault", "add", v, bobId).ok()
            val asked = w.run(bob, "vault", "incoming", v).exits(2, "asked with no answer: the line, then the request for --accept or --decline")
            val line = lineNaming(asked.out, "Family")
            val mark = assertNotNull(IncomingUncomparedCliSeam.MARK, "the tool marks an uncompared sender")
            assertTrue(mark.isNotBlank())
            assertTrue(line.contains(mark), "the line marks it: $line")
        }
    }

    @Test fun controlAComparedSendersIncomingLineCarriesNoMark() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.com")
            val bob = w.account("bob@example.com")
            val (_, bobId) = w.connect(me, bob)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            w.run(me, "vault", "add", v, bobId).ok()
            val asked = w.run(bob, "vault", "incoming", v).exits(2, "asked with no answer")
            val line = lineNaming(asked.out, "Family")
            IncomingUncomparedCliSeam.MARK?.let { assertFalse(line.contains(it), "a compared sender: no mark: $line") }
            w.run(bob, "vault", "incoming", v, "--accept").ok()
        }
    }

    @Test fun controlTheOwnerStillCannotAddAnUncomparedContactUnasked() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.com")
            val bob = w.account("bob@example.com")
            // bob compared codes with the owner; the owner never did with bob.
            val (bobId, _) = connectOneSide(w, creator = bob, answerer = me, comparer = bob)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            val add = w.run(me, "vault", "add", v, bobId)
            assertNotEquals(0, add.code, add.out + add.err)
            assertTrue((add.out + add.err).contains("not_compared"), add.out + add.err)
            assertFalse(w.run(bob, "vault", "list").ok().contains(v), "nothing reached bob")
        }
    }
}
