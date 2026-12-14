package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `andvari-cli vault list`, against a real server: where a co-member who owns a shared vault named it to look like one
 * of the person's own ("F" + U+0430 + "mily", a Cyrillic a, beside the person's own "Family"), the line of each vault
 * tells them apart by the owner, named by the label this account keeps for them.
 *
 * Bob, who goes by "Robert Example" in the link he made, connects with Alice; both compare codes. Bob creates the
 * look-alike and adds Alice as a writer; she accepts. Alice creates her own "Family" and adds Bob to it.
 *
 * PROVES: on Alice's `vault list`, (1) the look-alike's line carries "Robert Example", the label her account keeps for
 *   the owner its verified log names; (2) the line of her own "Family" (where Bob is a member) and of her personal vault
 *   carry no "Robert Example", and the tool's words for her own vault where it has them; (3) the look-alike's line does
 *   not carry those words.
 * RED TODAY: the line names an owner only by user id (Commands.kt:1341 `"shared, owner ${st.state.owner}, ..."`), so the
 *   look-alike's line is "<id>  F\u0430mily  shared, owner <bob's user id>, 2 members, seq 1", with no "Robert Example".
 * GREEN WITH: the owner's label from this account's current contact for the log's owner key on each shared vault's line
 *   (the fixed words for someone who is not a contact where there is none), and the tool's own words, or nothing, for
 *   the person's own vaults.
 */
class SharedVaultOwnerCliTest {
    /** [creator] makes a connect link as [creatorName]; [answerer] answers as [answererName]; both compare codes. Answers (creator's id, answerer's id). */
    private fun connect(w: CliWorld, creator: File, creatorName: String, answerer: File, answererName: String): Pair<String, String> {
        val url = w.run(creator, "link", "create", "--name", creatorName).ok().lines().last { it.contains("://") }.trim()
        val linkFile = File(w.tmp, "connect-owner-${creator.name}-${answerer.name}.txt").also { it.writeText(url) }
        val creatorId = Regex("answered: contact ([0-9a-f-]{36})").find(w.run(answerer, "link", "open", "--link-file", linkFile.path, "--name", answererName).ok())!!.groupValues[1]
        val answers = w.run(creator, "link", "answers").ok()
        val answererId = Regex("connected: ([0-9a-f-]{36})").find(answers)?.groupValues?.get(1) ?: error(answers)
        fun code(home: File, contact: String) = Regex("Your code: ([0-9 ]+?)\\s{2,}").find(w.run(home, "link", "code", contact).ok())!!.groupValues[1]
        val creatorCode = code(creator, answererId)
        val answererCode = code(answerer, creatorId)
        assertTrue(w.run(creator, "link", "compare", answererId, "--code", answererCode).ok().contains("codes match"))
        assertTrue(w.run(answerer, "link", "compare", creatorId, "--code", creatorCode).ok().contains("codes match"))
        return creatorId to answererId
    }

    @Test fun vaultListTellsTheLookAlikeFromThePersonsOwnByItsOwnersLabel() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val alice = w.account("aliceowner@example.com")
            val bob = w.account("bobowner@example.com")
            val (bobId, aliceId) = connect(w, bob, LABEL, alice, "Alice Example")
            val contacts = w.run(alice, "contacts").ok()
            assertTrue(contacts.lines().any { it.contains(bobId) && it.contains(LABEL) }, "the rig: Alice's account keeps Bob as $LABEL: $contacts")
            val theirs = CliWorld.vaultId(w.run(bob, "vault", "create", LOOKALIKE).ok())
            w.run(bob, "vault", "add", theirs, aliceId).ok()
            w.run(alice, "vault", "incoming", theirs, "--accept").ok()
            val own = CliWorld.vaultId(w.run(alice, "vault", "create", "Family").ok())
            w.run(alice, "vault", "add", own, bobId).ok()
            val list = w.run(alice, "vault", "list").ok()
            fun line(id: String) = list.lines().singleOrNull { it.trimStart().startsWith(id) } ?: error("no line for $id in: $list")
            val theirsLine = line(theirs)
            val ownLine = line(own)
            val personalLine = list.lines().singleOrNull { it.contains("personal") } ?: error("no personal line in: $list")
            assertTrue(theirsLine.contains(LOOKALIKE) && ownLine.contains("Family"), "the rig: each vault is listed by its name: $list")
            val yours = SharedVaultOwnerCliSeam.YOURS
            val found = mapOf(
                "the look-alike's line names its owner by Alice's label" to theirsLine.contains(LABEL),
                "Alice's own lines carry no one's name" to listOf(ownLine, personalLine).none { it.contains(LABEL) },
                "Alice's own lines carry the words for her own" to listOf(ownLine, personalLine).all { yours == null || it.contains(yours) },
                "the look-alike's line is not called hers" to (yours == null || !theirsLine.contains(yours)),
            )
            assertEquals(found.mapValues { true }, found, list)
        }
    }

    private companion object {
        const val LABEL = "Robert Example"
        const val LOOKALIKE = "F\u0430mily"
    }
}
