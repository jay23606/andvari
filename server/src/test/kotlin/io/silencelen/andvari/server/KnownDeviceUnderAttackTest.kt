package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.DeviceLinkPickupResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Someone who knows only a member's address must not be able to keep that member out.
 *
 * The address back-off counts wrong sign-ins by the typed address. A stranger who sends one wrong sign-in about once a
 * minute keeps that address locked for fifteen minutes out of every sixteen, from one client address and well under
 * the per-address budget, for as long as the script runs. These tests run that script (and a faster one from many
 * client addresses, naming made-up and borrowed devices) and require that the member, signing in on a device the
 * server already knows (its device id, its device secret, the right password), gets in every time with no wait, and
 * that a device-link pickup the member's own device approved does too.
 *
 * The address lock itself stays for every caller that proved nothing: the right password on a NEW device still waits
 * the fixed 60 seconds while the address is locked.
 */
class KnownDeviceUnderAttackTest {
    private val k = AddressLockKit

    @Test
    fun oneWrongTryAMinute_fromOneAddress_forThreeHours_neverKeepsTheMembersKnownDeviceOut() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        val mailsBefore = k.mailsTo(s, m.email, "new_device")
        val strangerIp = "198.51.100.23"
        k.armAddressLock(c, s, clock, m.email)

        var counted = 0
        var memberSignIns = 0
        for (minute in 1..180) {
            clock.advance(60_000)
            val st = k.strangerTry(c, s, m.email, ip = strangerIp).status.value
            assertTrue(st == 401 || st == 429, "minute $minute: the stranger's try: $st")
            if (st == 401) counted++
            if (minute % 5 == 0) {
                k.ensureLocked(c, s, clock, m.email)
                val r = k.onDevice(c, s, m, m.first)
                k.assertInWithNoWait(r, "minute $minute: the member on the known device while the address is locked")
                assertEquals(m.first.deviceId, k.session(r.bodyAsText()).deviceId, "minute $minute: the session is on the known row")
                memberSignIns++
            }
        }
        assertEquals(36, memberSignIns)
        assertTrue(counted >= 8, "the stranger's script kept re-arming the lock from one address (counted tries: $counted)")

        // The lock still holds for anyone who proved nothing, the member's right password on a NEW device included.
        k.ensureLocked(c, s, clock, m.email)
        k.assertUnprovenWait(k.signIn(c, s, k.loginBody(m.email, m.authKey)), "the right password on a new device, the address locked")
        assertEquals(mailsBefore, k.mailsTo(s, m.email, "new_device"), "no new device was made for anyone")
    }

    /** One way a stranger can word a wrong sign-in. */
    private class Variant(val name: String, val send: suspend () -> HttpResponse)

    @Test
    fun aFloodFromManyAddresses_namingMadeUpAndBorrowedDevices_neverKeepsTheMembersKnownDevicesOut() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        val second = k.newDevice(c, s, m)
        val other = k.member(c, s, "other@example.com")
        // The member asks for new devices to be linked, as a member who fears a stranger would; known devices still get in.
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", m.userId) }
        val rowsBefore = k.deviceRows(s, m.userId)
        val mailsBefore = k.mailsTo(s, m.email, "new_device")
        k.armAddressLock(c, s, clock, m.email)

        val variants = listOf(
            Variant("no device") { k.strangerTry(c, s, m.email) },
            Variant("a made-up device id") { k.strangerTry(c, s, m.email, deviceId = uuid()) },
            Variant("the member's first device id with a wrong secret") { k.strangerTry(c, s, m.email, deviceId = m.first.deviceId) },
            Variant("the member's second device id with a wrong secret") { k.strangerTry(c, s, m.email, deviceId = second.deviceId) },
            Variant("another account's device with its own secret") {
                k.strangerTry(c, s, m.email, deviceId = other.first.deviceId, deviceSecret = other.first.secret)
            },
        )
        var n = 0
        for (minute in 1..20) {
            // Twelve wrong tries a minute, each from its own client address: above the per-address budget, never limited by it.
            repeat(12) {
                val v = variants[n++ % variants.size]
                val r = v.send()
                val st = r.status.value
                assertTrue(st == 401 || st == 429, "minute $minute, ${v.name}: $st ${r.bodyAsText()}")
                if (st == 429) assertEquals(AddressLockSpec.UNPROVEN_RETRY_AFTER, r.headers["Retry-After"], "${v.name}: the fixed wait")
                clock.advance(5_000)
            }
            if (minute % 2 == 0) {
                k.ensureLocked(c, s, clock, m.email)
                for (d in listOf(m.first, second)) {
                    val r = k.onDevice(c, s, m, d)
                    k.assertInWithNoWait(r, "minute $minute: the member on known device ${d.deviceId}")
                    assertEquals(d.deviceId, k.session(r.bodyAsText()).deviceId, "minute $minute: on its own known row")
                }
            }
        }
        assertEquals(rowsBefore, k.deviceRows(s, m.userId), "no device row was made for any stranger")
        assertEquals(mailsBefore, k.mailsTo(s, m.email, "new_device"), "no new-device mail went out")
    }

    @Test
    fun theMembersKnownDeviceSignIn_leavesTheAddressLockForStrangersAsItWas() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        k.armAddressLock(c, s, clock, m.email)
        val until = AddressLockSeam.addressLockedUntil(s, m.email)

        k.assertInWithNoWait(k.onDevice(c, s, m, m.first), "the member on the known device")
        // Proving a device says nothing about the strangers at the address: their lock neither lifts nor grows, so the
        // member's own sign-ins never hand a stranger a fresh set of tries.
        assertEquals(until, AddressLockSeam.addressLockedUntil(s, m.email), "the address lock after the member's sign-in")
        k.assertUnprovenWait(k.strangerTry(c, s, m.email), "a stranger right after the member's sign-in")
    }

    @Test
    fun aLinkPickup_approvedByTheMembersOwnDevice_isNotHeldByTheAddressLock() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        // The lock first: arming it moves the clock by many minutes, longer than a link lives.
        k.armAddressLock(c, s, clock, m.email)
        val (linkId, linkProof) = k.approvedLink(c, clock, m.token, m.authKey)
        assertTrue(k.locked(s, clock, m.email), "the address lock is armed at the pickup")
        val until = AddressLockSeam.addressLockedUntil(s, m.email)

        // The new device holds the link's proof, the member's own known device approved the link, and the password is right.
        val r = AddressLockSeam.pickUp(c, linkId, k.pickupBody(linkProof, m.authKey), k.nextIp())
        k.assertInWithNoWait(r, "the pickup of a link the member's known device approved, the address locked")
        val got = WireJson.json.decodeFromString(DeviceLinkPickupResponse.serializer(), r.bodyAsText())
        assertEquals(m.userId, got.session.userId)
        assertTrue(got.session.deviceId != m.first.deviceId, "the pickup made the new device")

        assertEquals(until, AddressLockSeam.addressLockedUntil(s, m.email), "the address lock after the pickup")
        k.assertUnprovenWait(k.strangerTry(c, s, m.email), "a stranger right after the pickup")
    }
}
