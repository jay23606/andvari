package io.silencelen.andvari.app.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * When the notice asks: once per run of the app, after a server is attached, and not within a day of the last check
 * whose list verified. Only a verified list is kept (the floor, raised only, and the time of the check).
 */
class UpdateCheckOncePerDayTest {
    private class Store(override var lastCheckMs: Long?, override var floor: Long = 0) : AndroidUpdateStore {
        val writes = ArrayList<String>()

        override fun keepFloor(seq: Long) {
            floor = seq
            writes += "floor $seq"
        }

        override fun keepLastCheck(atMs: Long) {
            lastCheckMs = atMs
            writes += "last $atMs"
        }
    }

    private val now = 1_800_000_000_000L
    private val hour = 60L * 60 * 1000

    private fun notice(store: Store, runs: MutableList<String>, answer: () -> AndroidUpdateState = { AndroidUpdateState.UpToDate("t") }) =
        AndroidUpdateNotice(store, { origin -> runs += origin; answer() }, { true }, { now })

    @Test
    fun noServerAsksNothing() {
        val runs = ArrayList<String>()
        val n = notice(Store(null), runs)
        assertFalse(n.checkIfDue(null), "no server attached: no check")
        assertEquals(emptyList(), runs)
        assertEquals(AndroidUpdateState.NotAsked, n.state.value)
    }

    @Test
    fun aListVerifiedWithinADayIsNotAskedForAgain() {
        val runs = ArrayList<String>()
        val recent = notice(Store(now - hour), runs)
        assertFalse(recent.checkIfDue("https://vault.example"), "a list verified an hour ago: no check")
        assertEquals(emptyList(), runs)
        assertEquals(AndroidUpdateState.NotAsked, recent.state.value)

        val old = notice(Store(now - 25 * hour), runs)
        assertTrue(old.checkIfDue("https://vault.example"), "a list verified 25 hours ago: the check runs")
        assertEquals(listOf("https://vault.example"), runs)
        assertEquals(AndroidUpdateState.UpToDate("t"), old.state.value)
    }

    @Test
    fun aRunOfTheAppChecksOnce() {
        val runs = ArrayList<String>()
        val n = notice(Store(null), runs)
        assertTrue(n.checkIfDue("https://vault.example"))
        assertFalse(n.checkIfDue("https://vault.example"), "the second unlock of the same run asks nothing")
        assertEquals(1, runs.size)
    }

    @Test
    fun aLastCheckAheadOfTheClockDoesNotHoldTheCheck() {
        val runs = ArrayList<String>()
        assertTrue(notice(Store(now + hour), runs).checkIfDue("https://vault.example"), "a clock set back never stops the check for good")
        assertEquals(1, runs.size)
    }

    @Test
    fun aFaultOfTheCheckOffersNothing() {
        val n = notice(Store(null), ArrayList()) { error("no answer") }
        assertTrue(n.checkIfDue("https://vault.example"))
        assertEquals(AndroidUpdateState.Unreachable, n.state.value, "a fault is said as could not check")
        assertFalse(n.openDownload(), "and opens nothing")
    }

    @Test
    fun onlyAVerifiedListIsKeptAndTheFloorOnlyRises() {
        val store = Store(null, floor = 9)
        keepAfterCheck(AndroidUpdateCheck(AndroidUpdateState.Unverified, null), store, now)
        assertEquals(emptyList(), store.writes, "nothing is kept from a check that verified no list")
        assertNull(store.lastCheckMs)

        keepAfterCheck(AndroidUpdateCheck(AndroidUpdateState.UpToDate("t"), 9), store, now)
        assertEquals(listOf("last $now"), store.writes, "the same seq keeps the floor and counts as the last check")

        keepAfterCheck(AndroidUpdateCheck(AndroidUpdateState.UpToDate("t"), 12), store, now + 1)
        assertEquals(12L, store.floor)
        assertEquals(listOf("last $now", "floor 12", "last ${now + 1}"), store.writes)
    }
}
