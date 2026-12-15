package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A known device is not a way around the back-off: it has a counter of its own.
 *
 * Wrong passwords sent from a known device (its id and its right secret) are counted on that device and locked out on
 * the address back-off's curve, so a stolen device without the password cannot guess without limit, and gets no more
 * guesses than an address does. That counter is the device's alone: the member's other known devices are untouched, and
 * nobody can spend it without the device's secret (a real device id with a wrong secret is a stranger, counted on the
 * address). A device-link pickup the member's device approved has a bound of its own too, and it is not one per link.
 */
class KnownDeviceOwnCounterTest {
    private val k = AddressLockKit

    @Test
    fun wrongPasswordsFromAKnownDevice_lockThatDeviceAlone() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        val second = k.newDevice(c, s, m)

        // The clock stands still: wrong passwords from the first device until it is refused.
        val answers = ArrayList<AddressLockKit.Answer>()
        for (i in 1..20) {
            val a = k.answer(k.onDevice(c, s, m, m.first, authKey = k.b32()))
            answers += a
            if (a.status != 401) break
        }
        val checked = answers.count { it.status == 401 }
        assertTrue(checked in 1..AddressLockSpec.ADDRESS_FREE_TRIES, "wrong tries answered before the device's lock: $checked (${answers.map { it.status }})")
        assertEquals(429, answers.last().status, "the device's own lock refuses: ${answers.last().body}")
        assertTrue("\"rate_limited\"" in answers.last().body, answers.last().body)

        // The right password on that device at the same moment waits too: a lock that let a right guess through would
        // bound nothing.
        assertEquals(429, k.onDevice(c, s, m, m.first).status.value, "the locked device with the right password")

        // The member's other known device is untouched by the first device's lock.
        k.assertInWithNoWait(k.onDevice(c, s, m, second), "the member's second known device while the first is locked")

        // The first device's lock is not a stranger's: with the address clear, a stranger naming that device id with a
        // wrong secret is answered as any stranger is (checked, 401), never by the device's lock.
        AddressLockSeam.addressReset(s, m.email)
        val (named, namedCost) = k.measured { k.answer(k.strangerTry(c, s, m.email, deviceId = m.first.deviceId)) }
        assertEquals(401, named.status, "a stranger naming the locked device: ${named.body}")
        assertEquals(AddressLockKit.CHECKED, namedCost)
        assertEquals(401, k.strangerTry(c, s, m.email).status.value, "a stranger naming no device")

        // Once the device's lock lapses, its right password gets in.
        clock.advance(AddressLockSpec.ADDRESS_LOCK_CAP_MS + 1_000)
        k.assertInWithNoWait(k.onDevice(c, s, m, m.first), "the first device after its lock lapsed")
    }

    @Test
    fun aKnownDevice_getsNoMoreWrongTriesThanAnAddressDoes() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        val nobody = "nobody@example.com"

        // Four hours, one wrong try a minute from each: the member's known device, and a stranger at an unrelated address.
        var device401 = 0
        var device429 = 0
        var address401 = 0
        for (minute in 1..240) {
            clock.advance(60_000)
            val d = k.onDevice(c, s, m, m.first, authKey = k.b32()).status.value
            val a = k.strangerTry(c, s, nobody).status.value
            assertTrue(d == 401 || d == 429, "minute $minute: the device's wrong try: $d")
            assertTrue(a == 401 || a == 429, "minute $minute: the stranger's wrong try: $a")
            if (d == 401) device401++ else device429++
            if (a == 401) address401++
        }
        assertTrue(device429 > 0, "the device was locked at some point")
        assertTrue(device401 in 1..address401, "wrong tries a known device got checked ($device401) <= an address's ($address401)")
    }

    @Test
    fun aRealDeviceIdWithAWrongSecret_cannotSpendThatDevicesTries() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")

        // Twenty stranger tries naming the member's device with a wrong secret, a minute apart: the stranger path.
        repeat(20) { i ->
            val r = k.strangerTry(c, s, m.email, deviceId = m.first.deviceId)
            val st = r.status.value
            assertTrue(st == 401 || st == 429, "try $i: $st")
            if (st == 429) assertEquals(AddressLockSpec.UNPROVEN_RETRY_AFTER, r.headers["Retry-After"], "try $i: the fixed wait")
            clock.advance(61_000)
        }
        k.ensureLocked(c, s, clock, m.email)

        // The device's own tries are all still there, and the address lock is not its lock: a wrong password from the
        // device is checked and answered 401, and the right one gets in.
        val (a, cost) = k.measured { k.answer(k.onDevice(c, s, m, m.first, authKey = k.b32())) }
        assertEquals(401, a.status, "the known device's first wrong try after the stranger's: ${a.body}")
        assertEquals(AddressLockKit.CHECKED, cost)
        k.assertInWithNoWait(k.onDevice(c, s, m, m.first), "the known device with the right password")
    }

    @Test
    fun wrongPickupsOnLinksTheMembersDeviceApproved_areBounded_andNotPerLink() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        val wrongKey = k.b32()
        AddressLockSeam.wrongKeyFor(s, m.userId, wrongKey)

        // The clock stands still. Wrong passwords at the pickup of one link, then of a second link the same device
        // approved (a new link replaces the first): the link proof is right each time, only the password is wrong.
        val statuses = ArrayList<Int>()
        for (link in 1..2) {
            val (linkId, linkProof) = k.approvedLink(c, clock, m.token, m.authKey)
            for (i in 1..8) {
                val st = AddressLockSeam.pickUp(c, linkId, k.pickupBody(linkProof, wrongKey), k.nextIp()).status.value
                statuses += st
                if (st != 401) break
            }
            if (link == 2) {
                // The right password on the second link at the same moment is refused as well: the bound holds for a
                // right guess too.
                val right = AddressLockSeam.pickUp(c, linkId, k.pickupBody(linkProof, m.authKey), k.nextIp())
                assertTrue(right.status.value != 200, "the right password after the bound was reached: ${right.status.value}")
            }
        }
        val checked = statuses.count { it == 401 }
        assertTrue(checked in 1..AddressLockSpec.ADDRESS_FREE_TRIES, "wrong pickups checked over two links of one approving device: $checked ($statuses)")
    }
}
