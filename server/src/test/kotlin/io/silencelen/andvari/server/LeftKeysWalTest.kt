package io.silencelen.andvari.server

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Once a member's removal or leave has answered, neither the live database file nor its write-ahead file holds that
 * member's old copy of the vault key or their signed grant, anywhere in its bytes: the exit blanks both texts in the
 * row, and the write-ahead file is flushed and truncated after it (spec 04 §3), so the old bytes cannot be carved from
 * either file. The files are read only after the request has answered, and these tests make no checkpoint of their own.
 * Each control finds the member's texts before the exit, and the texts of someone who stays after it.
 */
class LeftKeysWalTest {

    @Test fun afterARemoveNeitherTheDatabaseFileNorItsWriteAheadFileHoldsTheMembersOldTexts() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val o = vault(owner)
        val aliceKeys = join(o, alice)
        assertEquals(listOf("alice's wrap", "alice's grant"), textsFound(aliceKeys, "alice"), "control: before the remove the files hold alice's texts")
        remove(o, alice)
        assertEquals(emptyList(), textsFound(aliceKeys, "alice"), "after the remove")
        assertTrue(liveFilesHold(o.ownerWrap), "control: the owner's wrap is still found")
    }

    @Test fun afterALeaveNeitherTheDatabaseFileNorItsWriteAheadFileHoldsTheMembersOldTexts() = leftKeysTest {
        val owner = member("owner@example.com")
        val bob = member("bob@example.com")
        val o = vault(owner)
        val bobKeys = join(o, bob)
        assertEquals(listOf("bob's wrap", "bob's grant"), textsFound(bobKeys, "bob"), "control: before the leave the files hold bob's texts")
        leave(o, bob)
        assertEquals(emptyList(), textsFound(bobKeys, "bob"), "after the leave")
        assertTrue(liveFilesHold(o.ownerWrap), "control: the owner's wrap is still found")
    }

    @Test fun afterALeaveInTheDeletionGraceNeitherTheDatabaseFileNorItsWriteAheadFileHoldsTheMembersOldTexts() = leftKeysTest {
        val owner = member("owner@example.com")
        val carol = member("carol@example.com")
        val o = vault(owner)
        val carolKeys = join(o, carol)
        delete(o)
        // The delete revokes every grant and keeps every key text, since a restore needs them.
        assertEquals(listOf("carol's wrap", "carol's grant"), textsFound(carolKeys, "carol"), "control: in the grace the files hold carol's texts")
        leave(o, carol)
        assertEquals(emptyList(), textsFound(carolKeys, "carol"), "after the leave in the grace")
        assertTrue(liveFilesHold(o.ownerWrap), "control: the owner's wrap, kept for a restore, is still found")
    }
}

/** The server's live database file and, when there is one, its write-ahead file. */
private fun LeftKeysWorld.liveFiles(): List<File> =
    listOf(File(s.config.dbPath), File(s.config.dbPath + "-wal")).filter { it.exists() }

/** Whether the exact bytes of [text] are in either live file. */
private fun LeftKeysWorld.liveFilesHold(text: String): Boolean = liveFiles().any { fileHolds(it, text) }

/** Which of [who]'s two texts, the wrap and the signed grant, either live file holds. */
private fun LeftKeysWorld.textsFound(keys: MemberKeys, who: String): List<String> =
    listOf("$who's wrap" to keys.wrap, "$who's grant" to keys.grant).filter { (_, text) -> liveFilesHold(text) }.map { it.first }
