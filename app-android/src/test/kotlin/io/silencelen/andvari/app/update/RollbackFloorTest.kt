package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.FRESH
import io.silencelen.andvari.app.update.UpdateLists.INSTALLED
import io.silencelen.andvari.app.update.UpdateLists.NEWER
import io.silencelen.andvari.app.update.UpdateLists.RELEASES_PAGE
import io.silencelen.andvari.app.update.UpdateLists.SERVER
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.forger
import io.silencelen.andvari.app.update.UpdateLists.github
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import io.silencelen.andvari.core.client.UpdateVerify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The rollback floor: the highest seq of a verified list is kept, and written only after core's verifier said yes. A
 * genuine list below the kept floor is a replay: Unverified, nothing offered, nothing kept. A list at the floor is the
 * one already accepted and still verifies. A fresh install holds lists to core's own floor (`UpdateVerify.MIN_SEQ`).
 * A source can hold a list back; it can never move the floor with a list that did not verify.
 */
class RollbackFloorTest {
    /** A phone whose attached server serves [raw], genuinely signed; GitHub has none. */
    private fun served(raw: ByteArray, floor: Long): UpdateBed = UpdateBed(answers = serve(SERVER, raw, sign(raw)), floor = floor)

    @Test
    fun aListBelowTheKeptFloorIsUnverifiedAndTheFloorStays() {
        val replay = served(list(seq = 9, android = entry("99.0.0")), floor = 10)
        assertEquals(State.Unverified, replay.check(), "a genuine list below the kept floor is a replay: Unverified, no update offered")
        assertEquals(10L, replay.kept.floor, "the floor stays where it was")
        assertEquals(emptyList(), replay.kept.writes.toList(), "nothing is kept from a replayed list")
        val same = served(list(seq = 10, android = entry(INSTALLED)), floor = 10)
        assertEquals(State.UpToDate(FRESH), same.check(), "a list at the floor is the one already accepted: it verifies (up to date), never 'couldn't verify'")
        assertEquals(10L, same.kept.floor, "and the floor stays")
    }

    @Test
    fun aFreshInstallHoldsListsToCoresFloor() {
        val min = UpdateVerify.MIN_SEQ
        val below = served(list(seq = min - 1, android = entry(NEWER)), floor = 0)
        assertEquals(State.Unverified, below.check(), "a fresh install's floor is core's MIN_SEQ ($min): a list below it is Unverified")
        assertEquals(emptyList(), below.kept.writes.toList(), "nothing is kept from it")
        val at = served(list(seq = min, android = entry(NEWER)), floor = 0)
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), at.check(), "a list at core's floor is offered on a fresh install")
        assertTrue(at.kept.floor >= min, "and the kept floor is at least core's floor after it (${at.kept.floor})")
    }

    @Test
    fun aVerifiedListWithAHigherSeqRaisesTheFloorOnlyAfterItVerified() {
        val bed = served(list(seq = 7, android = entry(NEWER)), floor = 5)
        val state = bed.check()
        assertEquals(7L, bed.kept.floor, "a verified list with a higher seq raises the kept floor to its seq")
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), state, "and its newer android entry is offered")
        val yes = bed.events.indexOf("verify yes")
        val keep = bed.events.indexOf("keep floor 7")
        assertTrue(yes >= 0 && keep > yes, "the floor is written only after core's verifier said yes to that list: ${bed.events}")
        // The next start reads the floor kept: a list below it, from the same server, is now a replay.
        val next = served(list(seq = 6, android = entry("99.0.0")), floor = bed.kept.floor)
        assertEquals(State.Unverified, next.check(), "after the floor rose to 7, a genuine list of seq 6 is Unverified")
    }

    @Test
    fun theFloorTakesNoSeqFromAListThatDidNotVerify() {
        val forged = list(seq = 50, android = entry("99.9.9"))
        val genuine = list(seq = 9, android = entry(NEWER))
        val bed = UpdateBed(answers = serve(SERVER, forged, sign(forged, by = forger)) + github(genuine, sign(genuine)), floor = 5)
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), bed.check(), "a source can withhold, never forge: the server's forged list is not believed, GitHub's verified one is")
        assertEquals(9L, bed.kept.floor, "the floor takes the verified list's seq, never the forged one's")
        assertEquals(listOf("floor 9"), bed.kept.writes.filter { it.startsWith("floor ") }, "the floor is written once, with the verified seq; the forged seq is never written")
        // GitHub's later genuine list (seq 20) still verifies: the forged seq 50 never became the floor.
        val later = list(seq = 20, android = entry("1.0.2"))
        val next = UpdateBed(answers = github(later, sign(later)), floor = bed.kept.floor)
        assertEquals(State.Available("1.0.2", RELEASES_PAGE, FRESH), next.check(), "a genuine list of seq 20 is offered after the forged seq 50 was refused")
    }
}
