package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.INSTALLED
import io.silencelen.andvari.app.update.UpdateLists.NEWER
import io.silencelen.andvari.app.update.UpdateLists.RELEASES_PAGE
import io.silencelen.andvari.app.update.UpdateLists.SERVER
import io.silencelen.andvari.app.update.UpdateLists.STALE_AFTER_DAYS
import io.silencelen.andvari.app.update.UpdateLists.daysAgo
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Freshness, with the desktop's window of 45 days: a verified list with nothing newer for this phone, signed longer ago
 * than that or with no readable signed date, cannot prove the channel is fresh. It is Stale, never "up to date". One
 * signed within the window is up to date. A stale list whose android entry is strictly newer is still Available, as on
 * the desktop: offering a signed newer version is harmless.
 */
class StaleListTest {
    /** The state for a genuine list, nothing newer for this phone, whose signed date is [signedAt] (null: none). */
    private fun stateFor(signedAt: String?): State {
        val raw = list(seq = 9, android = entry(INSTALLED), signedAt = signedAt)
        return UpdateBed(answers = serve(SERVER, raw, sign(raw))).check()
    }

    @Test
    fun aListSignedMoreThan45DaysAgoIsStaleNeverUpToDate() {
        for (days in listOf(STALE_AFTER_DAYS + 1, 400L)) {
            val at = daysAgo(days)
            assertEquals(State.Stale(at), stateFor(at), "signed $days days ago: Stale (the channel cannot prove it is fresh), never up to date")
        }
    }

    @Test
    fun aListWithNoReadableSignedDateIsStale() {
        assertEquals(State.Stale(""), stateFor(null), "a list with no signed date: Stale, never up to date")
        for (at in listOf("", "not-a-date", "yesterday", "99999999999")) {
            assertEquals(State.Stale(at), stateFor(at), "the signed date \"$at\" cannot be read: Stale, never up to date")
        }
    }

    @Test
    fun aStaleListWithAStrictlyNewerAndroidEntryIsAvailable() {
        val at = daysAgo(STALE_AFTER_DAYS + 1)
        val raw = list(seq = 9, android = entry(NEWER), signedAt = at)
        val state = UpdateBed(answers = serve(SERVER, raw, sign(raw))).check()
        assertEquals(State.Available(NEWER, RELEASES_PAGE, at), state, "a verified list signed $STALE_AFTER_DAYS+ days ago whose android entry is strictly newer is Available, with its own signed date: Stale is only for a list with nothing newer")
    }

    @Test
    fun aListSignedWithinTheWindowIsUpToDate() {
        for (days in listOf(0L, 1L, STALE_AFTER_DAYS - 1)) {
            val at = daysAgo(days)
            assertEquals(State.UpToDate(at), stateFor(at), "signed $days days ago, within the window: up to date")
        }
    }
}
