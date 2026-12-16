package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.AuthProof
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tries for the server's old address count on no counter.
 *
 * A device that has not followed a move may retry many times, and anyone can send such tries for any address or
 * device. Fifty of them, with the clock frozen, at one address (from its known device with the right and a wrong
 * password, and naming no device), at one session's password proofs, and at one approved device link's pickup: every
 * one is the moved answer, and afterwards the address, the known device, the session device's proofs and the link's
 * approving device each still have exactly as many wrong tries before their lock as a twin that never saw a moved try.
 * A moved try sent while a lock holds is still the moved answer and leaves the lock exactly as it was (neither the
 * refusal of a lock nor its extension). None of the fifty writes an audit row (the rule chosen: a moved try is
 * recorded nowhere), keeps or takes a nonce, makes a device or session, or sends a mail; and the one nonce all fifty
 * were sent over is still good for the member's own right-origin request afterwards.
 */
class OriginMovedCountsNowhereTest {
    private val k = OriginMovedKit
    private val old = OriginMovedSpec.OLD_ORIGIN
    private val flood = OriginMovedSpec.FLOOD

    @Test
    fun fiftySignInsForTheOldAddress_countNeitherOnTheAddressNorOnTheKnownDevice() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "flooded@example.com")
        val twin = k.member(c, s, "twin@example.com")
        val n = k.preloginNonce(c, m.email)

        val t0 = k.trace(s)
        var ref: OriginMovedKit.Answer? = null
        for (i in 0 until flood) {
            val (r, cost) = k.measured {
                when (i % 4) {
                    0 -> k.onDevice(c, m, old, nonce = n)
                    1 -> k.onDevice(c, m, old, key = b32(), nonce = n)
                    2 -> k.login(c, m.email, m.authKey, old, nonce = n)
                    else -> k.login(c, m.email, b32(), old, nonce = n)
                }
            }
            val a = k.moved(r, s, "moved sign-in $i")
            assertEquals(OriginMovedKit.NOTHING, cost, "moved sign-in $i: no proof check and no hashing")
            if (ref == null) ref = a else assertEquals(ref, a, "moved sign-in $i: the one answer")
        }
        assertEquals(t0, k.trace(s), "$flood moved sign-ins: no audit row, no nonce, no device, no session, no mail")
        assertEquals(0L, OriginMovedSeam.addressLockedUntil(s, m.email), "the address is not locked")
        assertEquals(0L, OriginMovedSeam.knownDeviceLockedUntil(s, m.deviceId), "the known device is not locked")

        // The address: exactly the wrong tries of an address that never saw a moved try.
        val twinAddress = k.addressWalk(c, s, twin.email)
        assertEquals(OriginMovedSpec.FREE_TRIES, twinAddress, "the twin address's wrong tries before its lock")
        assertEquals(twinAddress, k.addressWalk(c, s, m.email), "the flooded address's wrong tries before its lock")
        // Under that lock a moved try is still the moved answer, and the lock is neither met nor moved by it.
        val addressLock = OriginMovedSeam.addressLockedUntil(s, m.email)
        assertTrue(addressLock > clock.now(), "the address lock holds")
        assertEquals(ref, k.moved(k.login(c, m.email, m.authKey, old), s, "a moved sign-in under the address lock"))
        assertEquals(addressLock, OriginMovedSeam.addressLockedUntil(s, m.email), "the address lock is exactly as it was")

        // The known device: exactly the wrong tries of a known device that never saw a moved try.
        val twinDevice = k.deviceWalk(c, s, twin)
        assertTrue(twinDevice in 1..OriginMovedSpec.FREE_TRIES, "the twin device's wrong tries before its lock: $twinDevice")
        assertEquals(twinDevice, k.deviceWalk(c, s, m), "the flooded device's wrong tries before its lock")
        val deviceLock = OriginMovedSeam.knownDeviceLockedUntil(s, m.deviceId)
        assertTrue(deviceLock > clock.now(), "the known device's lock holds")
        assertEquals(ref, k.moved(k.onDevice(c, m, old), s, "a moved sign-in from the known device under its lock"))
        assertEquals(deviceLock, OriginMovedSeam.knownDeviceLockedUntil(s, m.deviceId), "the device's lock is exactly as it was")
    }

    @Test
    fun fiftySignInsForTheOldAddress_takeNotTheNonceTheyWereSentOver() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "nonce@example.com")
        val n = k.preloginNonce(c, m.email)
        repeat(flood) { i ->
            val r = if (i % 2 == 0) k.onDevice(c, m, old, nonce = n) else k.login(c, m.email, b32(), old, nonce = n)
            k.moved(r, s, "moved sign-in $i")
        }
        val ok = k.onDevice(c, m, k.canonical(s), nonce = n)
        assertEquals(200, ok.status.value, "the member's right-origin sign-in over that same nonce: ${ok.bodyAsText()}")
    }

    @Test
    fun fiftyPasswordProofsForTheOldAddress_countNotOnTheSessionDevicesProofs() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val who = k.who(s, "flooded@example.org")
        val twin = k.who(s, "twin@example.org")
        fun step(w: OriginMovedKit.Who) = OriginMovedKit.Step("row 28", HttpMethod.Put, "/api/v1/account/require-link", "{\"enabled\":false}", w)
        val ref = k.moved(k.login(c, "nobody@example.org", b32(), old), s, "a moved sign-in, the reference")
        val n = k.challenge(c, s, who, k.purposeOf(step(who)))

        val t0 = k.trace(s)
        for (i in 0 until flood) {
            val keys = if (i % 2 == 0) who.acct.keys!! else SigninKit.newKeys()
            val (r, cost) = k.measured { k.reauth(c, s, step(who), keys, old, old, n) }
            assertEquals(ref, k.moved(r, s, "moved proof $i"), "moved proof $i: the one answer")
            assertEquals(OriginMovedKit.NOTHING, cost, "moved proof $i: no proof check and no hashing")
        }
        assertEquals(t0, k.trace(s), "$flood moved proofs: no audit row, no nonce kept or taken, no device, no session, no mail")
        assertEquals(0L, OriginMovedSeam.proofLockedUntil(s, who.device), "the session device's proofs are not locked")

        val twinProofs = k.proofWalk(c, s, step(twin))
        assertEquals(OriginMovedSpec.FREE_TRIES, twinProofs, "the twin session's wrong proofs before its lock")
        assertEquals(twinProofs, k.proofWalk(c, s, step(who)), "the flooded session's wrong proofs before its lock")
        val lock = OriginMovedSeam.proofLockedUntil(s, who.device)
        assertTrue(lock > clock.now(), "the proofs' lock holds")
        val again = k.challenge(c, s, who, k.purposeOf(step(who)))
        assertEquals(ref, k.moved(k.reauth(c, s, step(who), who.acct.keys!!, old, old, again), s, "a moved proof under the proofs' lock"))
        assertEquals(lock, OriginMovedSeam.proofLockedUntil(s, who.device), "the proofs' lock is exactly as it was")
    }

    @Test
    fun fiftyPickupsForTheOldAddress_countOnNoCounter_andTakeNotTheirNonce() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "linker@example.com")
        val (linkId, linkProof) = k.approvedLink(c, s, clock, m.token, m.authKey)
        val ref = k.moved(k.login(c, "nobody@example.com", b32(), old), s, "a moved sign-in, the reference")
        val n = k.preloginNonce(c, m.email, AuthProof.pickupPurpose(linkId))

        val t0 = k.trace(s)
        for (i in 0 until flood) {
            val (r, cost) = k.measured {
                when (i % 3) {
                    0 -> k.pickup(c, m.email, linkId, linkProof, m.authKey, old, nonce = n)
                    1 -> k.pickup(c, m.email, linkId, linkProof, b32(), old, nonce = n)
                    else -> k.pickup(c, m.email, linkId, b32(), m.authKey, old, nonce = n)
                }
            }
            assertEquals(ref, k.moved(r, s, "moved pickup $i"), "moved pickup $i: the one answer")
            assertEquals(OriginMovedKit.NOTHING, cost, "moved pickup $i: no proof check and no hashing")
        }
        assertEquals(t0, k.trace(s), "$flood moved pickups: no audit row, no nonce, no device, no session, no mail")
        assertEquals(0L, OriginMovedSeam.approverLockedUntil(s, m.deviceId), "the approving device's pickup counter is not locked")
        assertEquals(0L, OriginMovedSeam.addressLockedUntil(s, m.email), "the address is not locked")

        // The link is still approved and the nonce still held: the new device's own right-origin pickup gets in.
        val ok = k.pickup(c, m.email, linkId, linkProof, m.authKey, k.canonical(s), nonce = n)
        assertEquals(200, ok.status.value, "the right-origin pickup over that same nonce: ${ok.bodyAsText()}")
    }
}
