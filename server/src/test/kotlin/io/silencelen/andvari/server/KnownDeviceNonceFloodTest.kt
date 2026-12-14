package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A stranger cannot use the nonce store to lock a known device instead.
 *
 * Prelogin hands a sign-in nonce to anyone who types an address and keeps at most 8 live nonces per account and
 * purpose, dropping the oldest. A stranger who floods prelogin for the member's address (from many client addresses)
 * evicts the nonce the member just took, so the member's sign-in over it is refused. If that refusal counted on the
 * known device's own counter, the stranger would lock the member's device after all.
 *
 * The server cannot tell an evicted nonce from one it never issued or one already spent: the store drops an evicted
 * or used entry, and a lookup of any of them finds nothing. So the rule pinned here is: a sign-in from a known device
 * whose nonce the store does not hold is refused exactly as any failed check is (the same bytes, one check), and it is
 * counted NOWHERE, neither on the device nor on the address. That gives nobody a free guess: a try over a nonce that
 * is not held can never succeed. A wrong password over a LIVE nonce still counts on the device, as before.
 */
class KnownDeviceNonceFloodTest {
    private val k = AddressLockKit

    /** One way of signing in over a nonce the store does not hold. */
    private class Case(val name: String, val send: suspend () -> AddressLockKit.Answer)

    /** Live nonces prelogin keeps per account and purpose (spec 03 section 2.1): this many new ones evict any older one. */
    private val noncesKept = 8

    /** The stranger's flood: [noncesKept] prelogins for [email], each from its own client address. */
    private suspend fun flood(c: HttpClient, email: String) {
        repeat(noncesKept) { AddressLockSeam.loginNonce(c, email, k.nextIp()) }
    }

    /** The member takes a nonce, the stranger floods, the member signs in on [d] over the evicted nonce with [authKey]. */
    private suspend fun overEvicted(
        c: HttpClient, s: Services, m: AddressLockKit.Member, d: AddressLockKit.Device, authKey: String = m.authKey,
    ): AddressLockKit.Answer {
        val nonce = AddressLockSeam.loginNonce(c, m.email, k.nextIp())
        flood(c, m.email)
        return k.answer(AddressLockSeam.signInOverNonce(c, s, k.loginBody(m.email, authKey, d.secret, d.deviceId), nonce, k.nextIp()))
    }

    /** Wrong passwords over LIVE nonces from [d], the clock frozen, until refused: how many were checked and answered 401. */
    private suspend fun liveWrongTriesBeforeLock(c: HttpClient, s: Services, m: AddressLockKit.Member, d: AddressLockKit.Device): Int {
        var checked = 0
        for (i in 1..20) {
            val st = k.onDevice(c, s, m, d, authKey = k.b32()).status.value
            if (st == 401) checked++ else {
                assertEquals(429, st, "the device's wrong try $i over a live nonce")
                return checked
            }
        }
        fail("wrong passwords over live nonces from a known device were never locked")
    }

    @Test
    fun anEvictedNonce_isRefused_countsNowhere_andAFreshNonceGetsInAtOnce() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        // The one refusal every failed check gets.
        val reference = k.answer(k.strangerTry(c, s, "nobody@example.com"))
        assertEquals(401, reference.status, reference.body)

        // The clock stands still: twelve times the member's nonce is evicted before the member uses it.
        repeat(12) { i ->
            val (a, cost) = k.measured { overEvicted(c, s, m, m.first) }
            assertEquals(reference, a, "evicted nonce $i: the uniform refusal (a 200 here means the flood did not evict it)")
            assertEquals(AddressLockKit.CHECKED, cost, "evicted nonce $i: one check, as every check")
        }
        assertFalse(k.locked(s, clock, m.email), "the refusals were not counted on the address")

        // Taking a fresh nonce, the member gets in at once.
        val r = k.onDevice(c, s, m, m.first)
        k.assertInWithNoWait(r, "the known device over a fresh nonce after twelve evicted ones")
        assertEquals(m.first.deviceId, k.session(r.bodyAsText()).deviceId)
    }

    @Test
    fun refusalsOverANonceTheStoreDoesNotHold_neverCount_butWrongPasswordsOverALiveNonceDo() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        val tried = k.newDevice(c, s, m)
        val control = k.newDevice(c, s, m)
        val reference = k.answer(k.strangerTry(c, s, "nobody@example.com"))
        assertEquals(401, reference.status, reference.body)

        // A nonce spent by the member's own successful sign-in on the first device.
        val spent = AddressLockSeam.loginNonce(c, m.email, k.nextIp())
        k.assertInWithNoWait(
            AddressLockSeam.signInOverNonce(c, s, k.loginBody(m.email, m.authKey, m.first.secret, m.first.deviceId), spent, k.nextIp()),
            "the first use of a nonce",
        )

        // From the second device, the clock frozen: sixteen tries over a nonce the store does not hold.
        val cases = listOf(
            Case("an evicted nonce, the right password") { overEvicted(c, s, m, tried) },
            Case("a nonce never issued, the right password") {
                k.answer(AddressLockSeam.signInOverNonce(c, s, k.loginBody(m.email, m.authKey, tried.secret, tried.deviceId), k.randomNonce(), k.nextIp()))
            },
            Case("a spent nonce, the right password") {
                k.answer(AddressLockSeam.signInOverNonce(c, s, k.loginBody(m.email, m.authKey, tried.secret, tried.deviceId), spent, k.nextIp()))
            },
            Case("a nonce never issued, a wrong password") {
                k.answer(AddressLockSeam.signInOverNonce(c, s, k.loginBody(m.email, k.b32(), tried.secret, tried.deviceId), k.randomNonce(), k.nextIp()))
            },
        )
        for (round in 1..4) {
            for (x in cases) {
                val (a, cost) = k.measured { x.send() }
                assertEquals(reference, a, "round $round, ${x.name}: the uniform refusal")
                assertEquals(AddressLockKit.CHECKED, cost, "round $round, ${x.name}: one check")
            }
        }
        assertFalse(k.locked(s, clock, m.email), "none of the sixteen was counted on the address")

        // The device's own tries are all still there: over live nonces it gets exactly as many wrong passwords checked
        // as a device that never failed, and then it is locked.
        val afterUnknown = liveWrongTriesBeforeLock(c, s, m, tried)
        val fresh = liveWrongTriesBeforeLock(c, s, m, control)
        assertTrue(fresh in 1..AddressLockSpec.ADDRESS_FREE_TRIES, "a fresh known device's checked wrong tries: $fresh")
        assertEquals(fresh, afterUnknown, "the sixteen refusals over nonces not held took none of the device's tries")
    }
}
