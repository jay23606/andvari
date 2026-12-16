package io.silencelen.andvari.cli

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.client.items.ItemEngine.WaitingCopy
import io.silencelen.andvari.core.client.items.ItemNotice
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The end of a command that held a newer version of an item it could not save as a copy: the copy still unsent is said
 * in the held-newer road's own words, by count, never another road's; a copy given up during the command is said as the
 * apps say its notice, once per copy; and either makes the command's exit code [EXIT_VERSION_REMOVED], never 0. Each
 * expected line is the approved text with its slots filled.
 */
class HeldNewerConflictCopyLinesTest {
    private val v1 = "00000000-0000-4000-8000-0000000000a1"
    private val names = mapOf(v1 to "Family")
    private val held = ItemNotice.ROAD_HELD_NEWER

    private fun lines(vararg copies: WaitingCopy) = unsentCopyLines(copies.toList()) { names[it] }

    @Test
    fun aHeldNewerCopyUnsentAtTheEnd_isSaidByCount_inItsOwnWords() {
        assertEquals(listOf(fill(COPY_UNSENT_HELD_NEWER_ONE, "Router", "Family")), lines(WaitingCopy(v1, held, "Router")))
        assertEquals(listOf(fill(COPY_UNSENT_HELD_NEWER_UNNAMED, "Family")), lines(WaitingCopy(v1, held, null)))
        assertEquals(listOf(fill(COPY_UNSENT_HELD_NEWER_UNNAMED, "Family")), lines(WaitingCopy(v1, held, "")))
        assertEquals(listOf(fill(COPY_UNSENT_HELD_NEWER_MANY, "2", "Family")), lines(WaitingCopy(v1, held, "Router"), WaitingCopy(v1, held, "Mail")))
    }

    @Test
    fun aHeldNewerCopyBesideAPushCopy_eachSaysItsOwn_andAVaultWithNoNameIsAVault() {
        assertEquals(
            listOf(fill(COPY_UNSENT_HELD_NEWER_ONE, "Router", "Family"), fill(COPY_UNSENT_ONE, "Mail", "Family")),
            lines(WaitingCopy(v1, held, "Router"), WaitingCopy(v1, ItemNotice.ROAD_PUSH, "Mail")),
        )
        val quoted = "" + Char(0x201C) + "{0}" + Char(0x201D)
        assertEquals(listOf(COPY_UNSENT_HELD_NEWER_UNNAMED.replace(quoted, "a vault")), unsentCopyLines(listOf(WaitingCopy(v1, held, null))) { null })
    }

    @Test
    fun aHeldNewerCopyGivenUpDuringTheCommand_isSaidAsTheAppsSayIt_oncePerCopy_andNoOtherNoticeIs() {
        val reader = ItemNotice("n1", v1, "Family", ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = ItemNotice.GIVEN_UP_READER, itemName = "Router", road = held, copyId = "c1")
        val gone = reader.copy(id = "n2", reason = ItemNotice.GIVEN_UP_GONE, itemName = null, copyId = "c2")
        val sameCopy = reader.copy(id = "n3")
        val pushRoad = reader.copy(id = "n4", road = ItemNotice.ROAD_PUSH, copyId = "c4")
        val waits = reader.copy(id = "n5", kind = ItemNotice.CONFLICT_COPY_WAITS, copyId = "c5")
        assertEquals(
            listOf(
                CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER.english.replace("{0}", "Router"),
                CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE_UNKNOWN.english,
            ),
            givenUpHeldNewerLines(listOf(reader, gone, sameCopy, pushRoad, waits)),
        )
        assertEquals(emptyList(), givenUpHeldNewerLines(listOf(pushRoad, waits)))
    }

    @Test
    fun aCommandThatRemovedAHeldNewerVersion_exitsWithItsOwnCode_neverZero() {
        assertEquals(9, EXIT_VERSION_REMOVED)
        assertEquals(EXIT_VERSION_REMOVED, exitAfterHeldCopies(0, versionRemoved = true))
        assertEquals(0, exitAfterHeldCopies(0, versionRemoved = false))
        assertEquals(EXIT_SERVER_ANSWER, exitAfterHeldCopies(EXIT_SERVER_ANSWER, versionRemoved = true), "a command that failed keeps its own code")
        val taken = setOf(1, 2, EXIT_SERVER_ANSWER, EXIT_SHORT_OF_SPACE, EXIT_TOO_MANY_PASSWORDS, EXIT_KEYS_NOT_KNOWN, EXIT_PROOF_REFUSED, EXIT_HOME_BUSY)
        assertEquals(false, EXIT_VERSION_REMOVED in taken, "a code of its own")
    }
}
