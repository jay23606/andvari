package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.items.ItemEngine.WaitingCopy
import io.silencelen.andvari.core.client.items.ItemNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The end-of-command lines for conflict copies still unsent, chosen by road (a push answer's copy, a flagged row's):
 * each road for its own, the held-newer road too, both said when both apply, and nothing for no copy. Each expected
 * line is written out in full.
 */
class UnsentCopyLinesTest {
    private val v1 = "00000000-0000-4000-8000-0000000000a1"
    private val v2 = "00000000-0000-4000-8000-0000000000a2"
    private val names = mapOf(v1 to "Family", v2 to "Work")

    private fun lines(vararg copies: WaitingCopy) = unsentCopyLines(copies.toList()) { names[it] }

    private val push = ItemNotice.ROAD_PUSH
    private val flagged = ItemNotice.ROAD_FLAGGED

    @Test
    fun thePushRoad_saysTheOtherChangeIsInHistory_byCount() {
        assertEquals(
            listOf("“Router” in “Family” was also changed elsewhere. Your change is saved, but andvari-cli couldn't save the other change as a copy before this command ended. The other change is still in “Router”'s history in the web vault and the andvari apps."),
            lines(WaitingCopy(v1, push, "Router")),
        )
        assertEquals(
            listOf("An item in “Family” was also changed elsewhere. Your change is saved, but andvari-cli couldn't save the other change as a copy before this command ended. The other change is still in the item's history in the web vault and the andvari apps."),
            lines(WaitingCopy(v1, push, null)),
        )
        assertEquals(
            listOf("2 items in “Family” were also changed elsewhere. Your changes are saved, but andvari-cli couldn't save the other changes as copies before this command ended. The other changes are still in the items' history in the web vault and the andvari apps."),
            lines(WaitingCopy(v1, push, "Router"), WaitingCopy(v1, push, "Mail")),
        )
    }

    @Test
    fun theFlaggedRoad_saysNothingIsLost_byCount() {
        assertEquals(
            listOf("“Router” in “Family” was changed in two places, but andvari-cli couldn't save a copy of it before this command ended. Nothing is lost: the copy would only have repeated a version of “Router” you can still see in the web vault and the andvari apps."),
            lines(WaitingCopy(v1, flagged, "Router")),
        )
        assertEquals(
            listOf("An item in “Family” was changed in two places, but andvari-cli couldn't save a copy of it before this command ended. Nothing is lost: the copy would only have repeated a version of that item you can still see in the web vault and the andvari apps."),
            lines(WaitingCopy(v1, flagged, "")),
        )
        assertEquals(
            listOf("3 items in “Family” were changed in two places, but andvari-cli couldn't save copies of them before this command ended. Nothing is lost: each copy would only have repeated a version of its item you can still see in the web vault and the andvari apps."),
            lines(WaitingCopy(v1, flagged, "a"), WaitingCopy(v1, flagged, "b"), WaitingCopy(v1, flagged, "c")),
        )
    }

    @Test
    fun bothRoadsInOneRun_eachSaysItsOwn_once() {
        val said = lines(WaitingCopy(v1, push, "Router"), WaitingCopy(v1, flagged, "Mail"), WaitingCopy(v2, push, null))
        assertEquals(3, said.size, "$said")
        assertTrue(said[0].startsWith("“Router” in “Family” was also changed elsewhere."), said[0])
        assertTrue(said[1].startsWith("“Mail” in “Family” was changed in two places,"), said[1])
        assertTrue(said[2].startsWith("An item in “Work” was also changed elsewhere."), said[2])
    }

    @Test
    fun theHeldNewerRoad_saysItsOwnLine_andNoCopy_saysNothing() {
        assertEquals(emptyList(), lines())
        assertEquals(listOf("“Router” in “Family” now shows a change made on another device to an older version. andvari-cli couldn't save this device's newer version as a copy before this command ended, so that version was removed from this device. It may still be in “Router”'s history in the web vault and the andvari apps."), lines(WaitingCopy(v1, ItemNotice.ROAD_HELD_NEWER, "Router")))
    }

    @Test
    fun aVaultWithNoNameHere_isAVault_unquoted() {
        assertEquals(
            listOf("An item in a vault was also changed elsewhere. Your change is saved, but andvari-cli couldn't save the other change as a copy before this command ended. The other change is still in the item's history in the web vault and the andvari apps."),
            unsentCopyLines(listOf(WaitingCopy(v1, push, null))) { null },
        )
    }
}
