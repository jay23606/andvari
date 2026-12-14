package io.silencelen.andvari.app

import io.silencelen.andvari.core.client.session.*
import io.silencelen.andvari.core.model.ClientPolicy
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Security review 2026-10, branch A12 (Android): the invite re-point restore point (q06, the twin of
 * desktop row 39) and the quick-unlock 30-day gate under a stepped-back wall clock (row 74).
 */
class A12ClockAndOriginTest {
    private val day = 24L * 60 * 60 * 1000
    private val window = QuickUnlockRules.WINDOW_MS
    private val stamp = 1_700_000_000_000L

    // ---- row 74: the monotonic check is never skipped because the wall clock moved ----

    /** Same boot, 40 days of real uptime since the stamp, and the holder wound the wall clock back
     *  to stamp+1d. The phone sat dormant, so the high-water mark never advanced past stamp+1d, and
     *  the app reached the server once, a day after the stamp (a real, honest anchor). */
    private fun steppedBackSameBoot() = QuickUnlockRules.FreshnessInputs(
        nowMs = stamp + day,
        elapsedNowMs = 45 * day,
        stampWallMs = stamp,
        stampElapsedMs = 5 * day,
        stampBootRefMs = stamp - 5 * day,
        highWaterWallMs = stamp + day,
        serverFloorMs = stamp + day,
    )

    @Test
    fun aSteppedBackWallClockCannotReopenTheWindowWithinOneBoot() {
        assertFalse(
            QuickUnlockRules.isFreshPure(steppedBackSameBoot()),
            "40 days of monotonic uptime is stale whatever the wall clock says",
        )
    }

    @Test
    fun theBootCountIdentifiesTheBootNotTheClock() {
        val i = steppedBackSameBoot().copy(bootIdNow = "7", stampBootId = "7")
        assertFalse(QuickUnlockRules.isFreshPure(i), "same boot count = same boot, so the monotonic delta governs")
        // And within the window, the same boot with a stepped clock is fresh on monotonic evidence.
        val short = i.copy(elapsedNowMs = 6 * day)
        assertTrue(QuickUnlockRules.isFreshPure(short))
        // Monotonic regression within one boot (by count) distrusts.
        assertFalse(QuickUnlockRules.isFreshPure(short.copy(elapsedNowMs = 4 * day)))
    }

    @Test
    fun aRealRebootStillNeedsTheServerAnchor() {
        val crossBoot = QuickUnlockRules.FreshnessInputs(
            nowMs = stamp + day,
            elapsedNowMs = 60_000,
            stampWallMs = stamp,
            stampElapsedMs = 5 * day,
            stampBootRefMs = stamp - 5 * day,
            highWaterWallMs = stamp + day,
            serverFloorMs = 0L,
            bootIdNow = "8",
            stampBootId = "7",
        )
        assertFalse(QuickUnlockRules.isFreshPure(crossBoot), "no anchor after a reboot: password")
        assertTrue(QuickUnlockRules.isFreshPure(crossBoot.copy(serverFloorMs = stamp + day)))
        assertFalse(QuickUnlockRules.isFreshPure(crossBoot.copy(serverFloorMs = stamp + window)))
    }

    @Test
    fun aWallClockEarlierThanTheStampFailsClosed() {
        val justBefore = QuickUnlockRules.FreshnessInputs(
            nowMs = stamp - 20_000, // 20 s before the enrolment stamp, inside the old 5-minute skew allowance
            elapsedNowMs = 5 * day + 10_000, // and inside the boot-reference tolerance, so it read as "same boot"
            stampWallMs = stamp,
            stampElapsedMs = 5 * day,
            stampBootRefMs = stamp - 5 * day,
            highWaterWallMs = stamp,
            serverFloorMs = 0L,
        )
        assertFalse(QuickUnlockRules.isFreshPure(justBefore), "a clock earlier than the stamp is a rollback: password")
    }

    @Test
    fun anHonestSteadyDeviceIsUnaffected() {
        val honest = QuickUnlockRules.FreshnessInputs(
            nowMs = stamp + day,
            elapsedNowMs = 6 * day,
            stampWallMs = stamp,
            stampElapsedMs = 5 * day,
            stampBootRefMs = stamp - 5 * day,
            highWaterWallMs = stamp + day,
            serverFloorMs = 0L,
            bootIdNow = "3",
            stampBootId = "3",
        )
        assertTrue(QuickUnlockRules.isFreshPure(honest))
    }

    // ---- q06: the restore point never moves to a pending origin ----

    @Test
    fun aSecondRepointKeepsTheFirstRestorePoint() {
        val home = "https://home.example"
        val first = PendingServer(origin = "https://hostile.example", previousOrigin = home, email = null, ts = 1)
        // store.baseUrl already points at the first, unverified origin while it is pending.
        assertEquals(home, pendingSwitchRestorePoint(existing = first, currentDefault = "https://hostile.example"))
        assertEquals(home, pendingSwitchRestorePoint(existing = null, currentDefault = home), "no pending switch: the current default IS the restore point")
        // After cancel, resolvedDefaultOrigin lands on the same restore point.
        val second = PendingServer(origin = "https://other.example", previousOrigin = pendingSwitchRestorePoint(first, "https://hostile.example"), email = null, ts = 2)
        assertEquals(home, resolvedDefaultOrigin(second, enrollSucceeded = false))
    }

    // ---- A12 review LOW-1: recover verify / reset honour the pending-switch lockout ----

    private val vm = File("src/main/kotlin/io/silencelen/andvari/app/AndvariViewModel.kt").readText()

    /** The body of `fun <name>(` up to the next top-level member, for source pins. */
    private fun body(name: String): String = vm.substringAfter("    fun $name(").substringBefore("\n    fun ")

    @Test
    fun recoveryIsLockedOutWhileASwitchIsPending() {
        val pending = PendingServer(origin = "https://hostile.example", previousOrigin = "https://home.example", email = null, ts = 1)
        assertEquals(RECOVERY_LOCKED_OUT, recoveryLockout(pending))
        assertNull(recoveryLockout(null), "no pending switch: recovery proceeds")
    }

    @Test
    fun recoverVerifyAndResetCheckTheLockoutBeforeAnyRequest() {
        for (fn in listOf("recoverVerify", "recoverCommit")) {
            val b = vm.substringAfter("    fun $fn(").substringBefore("\n    }\n")
            val guard = b.indexOf("recoveryLockout(store.pendingServer)")
            assertTrue(guard >= 0, "$fn must check the pending-switch lockout")
            // The old kit road is closed: it builds no client at all, so nothing is sent, before or after the lockout.
            for (step in listOf("newApi()", "parseSecret(", "deriveAuthKey(", "Account.recover(", "recoverySelf")) {
                assertFalse(step in b, "$fn reads, derives and sends nothing: $step")
            }
        }
    }

    // ---- A12 review LOW-2: a reset whose origin moved mid-flow aborts ----

    @Test
    fun aStalePolicyAbortsTheReset() {
        val p = ClientPolicy()
        assertEquals(p, requireCurrentPolicy(p, applied = true))
        assertFailsWith<kotlinx.io.IOException> { requireCurrentPolicy(p, applied = false) }
    }

    @Test
    fun theResetFallbackFetchIsFenced() {
        val b = vm.substringAfter("    fun recoverCommit(").substringBefore("\n    }\n")
        // The old kit road is closed: its reset fetches no policy at all, so none can go unfenced.
        assertFalse(b.contains("boundedPolicy(") || b.contains("clientPolicy("), "the closed reset fetches no policy")
        assertFalse(b.contains("a.clientPolicy().also { applyPolicy(it, policyTag) }"), "an unchecked applyPolicy result is the LOW-2 regression")
    }
}
