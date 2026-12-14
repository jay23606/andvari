package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The known-device check comes before the address back-off, and it is cheap.
 *
 * It must not make a stranger's request dearer than today: a stranger refused by the address lock costs no credential
 * check and no other hashing, whatever device it names, and a checked try costs exactly one check. The member's
 * known-device sign-in costs one check, and a known device refused by its own lock costs none. Nor may it write more
 * rows: a burst of refused stranger tries leaves at most one record of the wait, a known-device sign-in under the lock
 * writes only the sign-in's own rows, and a known device's wrong tries write one row each plus at most one for all of
 * its refusals.
 */
class KnownDeviceCheckCostTest {
    private val k = AddressLockKit

    @Test
    fun theKnownDeviceCheck_addsNoCredentialCheckAndNoHashing() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        k.armAddressLock(c, s, clock, m.email)

        // Strangers refused by the lock cost nothing, whatever device they name.
        val strangers = listOf<Pair<String, String?>>(
            "no device" to null,
            "a made-up device id" to uuid(),
            "the member's device id with a wrong secret" to m.first.deviceId,
        )
        for ((name, deviceId) in strangers) {
            val (a, cost) = k.measured { k.answer(k.strangerTry(c, s, m.email, deviceId = deviceId)) }
            assertEquals(429, a.status, "$name: ${a.body}")
            assertEquals(AddressLockSpec.UNPROVEN_RETRY_AFTER, a.retryAfter, name)
            assertEquals(AddressLockKit.NOT_CHECKED, cost, "$name: refused before any check")
        }

        // The member's known device under the lock: one check, nothing else.
        val (inside, insideCost) = k.measured { k.answer(k.onDevice(c, s, m, m.first)) }
        assertEquals(200, inside.status, inside.body)
        assertEquals(AddressLockKit.CHECKED, insideCost, "the known device's sign-in")

        // A wrong password from the known device under the lock: checked once and answered 401.
        val (wrong, wrongCost) = k.measured { k.answer(k.onDevice(c, s, m, m.first, authKey = k.b32())) }
        assertEquals(401, wrong.status, wrong.body)
        assertTrue("\"invalid_credentials\"" in wrong.body, wrong.body)
        assertEquals(AddressLockKit.CHECKED, wrongCost, "the known device's wrong try")

        // Once the device's own lock holds, its refusals cost nothing.
        var refused: AddressLockKit.Answer? = null
        for (i in 1..20) {
            val a = k.answer(k.onDevice(c, s, m, m.first, authKey = k.b32()))
            if (a.status != 401) { refused = a; break }
        }
        assertEquals(429, refused?.status, "the known device reached its own lock")
        val (again, againCost) = k.measured { k.answer(k.onDevice(c, s, m, m.first, authKey = k.b32())) }
        assertEquals(429, again.status, again.body)
        assertEquals(AddressLockKit.NOT_CHECKED, againCost, "a known device refused by its own lock")
    }

    @Test
    fun theKnownDeviceCheck_addsNoAuditRows() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        val other = k.member(c, s, "other@example.com")
        k.armAddressLock(c, s, clock, m.email)
        // A later period of the wait's record (one per address per fifteen minutes), so the burst below starts with its
        // one record still due.
        clock.advance(15 * 60_000L + 1_000)
        k.ensureLocked(c, s, clock, m.email)

        // Forty refused tries at one moment, every way a stranger can name a device: at most one row, the wait's record.
        val id0 = k.lastAuditId(s)
        for (i in 0 until 40) {
            val r = when (i % 4) {
                0 -> k.strangerTry(c, s, m.email)
                1 -> k.strangerTry(c, s, m.email, deviceId = uuid())
                2 -> k.strangerTry(c, s, m.email, deviceId = m.first.deviceId)
                else -> k.strangerTry(c, s, m.email, deviceId = other.first.deviceId, deviceSecret = other.first.secret)
            }
            assertEquals(429, r.status.value, "refused try $i")
        }
        val burstRows = k.auditTypesAfter(s, id0)
        assertTrue(burstRows.size <= 1, "rows written by forty refused tries: $burstRows")

        // The member's sign-in on its known device under the lock: the sign-in's own rows only.
        val id1 = k.lastAuditId(s)
        k.assertInWithNoWait(k.onDevice(c, s, m, m.first), "the known device under the lock")
        val signInRows = k.auditTypesAfter(s, id1)
        assertTrue("login" in signInRows, "the sign-in's record: $signInRows")
        assertTrue(signInRows.all { it == "login" || it == "session_end" }, "only the sign-in's own rows: $signInRows")

        // Wrong passwords from the known device at one moment: one row per checked try, at most one more for its refusals.
        val id2 = k.lastAuditId(s)
        var checked = 0
        repeat(30) { i ->
            val st = k.onDevice(c, s, m, m.first, authKey = k.b32()).status.value
            assertTrue(st == 401 || st == 429, "the device's wrong try $i: $st")
            if (st == 401) checked++
        }
        val deviceRows = k.auditTypesAfter(s, id2)
        assertTrue(checked in 1..AddressLockSpec.ADDRESS_FREE_TRIES, "checked wrong tries of the device: $checked")
        assertTrue(deviceRows.size <= checked + 1, "rows written by 30 wrong tries of a known device ($checked checked): $deviceRows")
    }
}
