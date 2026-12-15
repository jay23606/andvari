package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.FRESH
import io.silencelen.andvari.app.update.UpdateLists.RELEASES_PAGE
import io.silencelen.andvari.app.update.UpdateLists.SERVER
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.github
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import io.silencelen.andvari.core.client.UpdateVerify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A build that pins only core's test key cannot verify a genuine release, so the whole check is off: Disabled, and
 * nothing is asked of anyone. Which key sets are off is core's rule (`UpdateVerify.updatesEnabled`): a real key beside
 * the test key keeps the check on.
 */
class TestKeyOnlyTurnsTheCheckOffTest {
    private val raw = list(seq = 9, android = entry("99.0.0"))
    private val answers = serve(SERVER, raw, sign(raw)) + github(raw, sign(raw))

    @Test
    fun onlyTheTestKeyPinnedIsDisabledAndAsksNothing() {
        val off = UpdateBed(answers = answers, pinned = listOf(UpdateVerify.TEST_PUBKEY))
        assertFalse(UpdateVerify.updatesEnabled(off.pinned), "rig: core reads a set of the test key alone as off")
        assertEquals(State.Disabled, off.check(), "only the test key pinned: the check is off (Disabled), never Unverified or Unreachable")
        assertEquals(emptyList(), off.net.urls, "an update check that is off asks nothing of anyone")
        assertEquals(emptyList(), off.kept.writes.toList(), "and keeps nothing")
        assertEquals(State.Available("99.0.0", RELEASES_PAGE, FRESH), UpdateBed(answers = answers).check(), "the same phone with the tests' key pinned is offered the update, so Disabled above is the test key's doing")
    }

    @Test
    fun aRealKeyBesideTheTestKeyKeepsTheCheckOn() {
        val both = UpdateBed(answers = answers, pinned = listOf(UpdateVerify.TEST_PUBKEY) + UpdateLists.pinned)
        assertTrue(UpdateVerify.updatesEnabled(both.pinned), "rig: core reads a set with a real key in it as on")
        assertEquals(State.Available("99.0.0", RELEASES_PAGE, FRESH), both.check(), "a real key beside the test key: the check runs, by core's rule, and the genuine list is offered")
    }
}
