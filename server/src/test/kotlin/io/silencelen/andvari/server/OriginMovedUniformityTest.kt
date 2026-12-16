package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A sign-in whose proof was signed for the server's old address gets one answer, whoever sends it.
 *
 * After a move the server's canonical origin is the new address, and a device that has not followed yet signs for the
 * old one. The server compares the origin the request names with its canonical origin BEFORE anything else: before it
 * looks up the account or the device, reserves an attempt on the address or the known-device counter, takes the nonce,
 * checks the proof or a two-step code. So the answer is the same, byte for byte, for a member's known device with the
 * right password and with a wrong one, a new device, a stranger, an unknown address, an account with two-step sign-in
 * (with and without its code), one whose new devices must be linked, a disabled account, an account in the old password
 * form, an address under its lock and a known device under its own lock. It costs no proof check and no hashing,
 * writes no row, keeps no nonce, makes no device or session and sends no mail. A request signed for the new address
 * but naming any other string (the old address, a trailing slash, upper case) gets the same answer: the comparison is
 * byte for byte and the proof is never checked against the origin a request names.
 */
class OriginMovedUniformityTest {
    private val k = OriginMovedKit
    private val old = OriginMovedSpec.OLD_ORIGIN

    /** One way to send a moved try: the address whose prelogin nonce it is sent over, and the request over that nonce. */
    private class Subject(val name: String, val nonceFor: String, val send: suspend (ByteArray) -> HttpResponse)

    private data class Seen(val answer: OriginMovedKit.Answer, val cost: OriginMovedKit.Cost, val before: OriginMovedKit.Trace, val after: OriginMovedKit.Trace)

    @Test
    fun aProofForTheOldAddress_getsOneAnswer_beforeAnyAccountDeviceCounterNonceOrCheck() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val canonical = k.canonical(s)
        val a = k.member(c, s, "a@example.com")
        val twoStep = k.member(c, s, "two-step@example.com")
        val linked = k.member(c, s, "linked@example.com")
        val disabled = k.member(c, s, "disabled@example.com")
        val armed = k.member(c, s, "armed@example.com")
        val deviceLocked = k.member(c, s, "device-locked@example.com")
        val legacy = SigninKit.seedLegacy(s, "legacy@example.com")
        val secret = "JBSWY3DPEHPK3PXP"
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", secret, twoStep.userId) }
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", linked.userId) }
        s.db.tx { it.exec("UPDATE users SET status='disabled' WHERE userId=?", disabled.userId) }
        // The clock stays where it is from here on: one member's address lock armed, another's known device locked by
        // its own counter.
        assertEquals(OriginMovedSpec.FREE_TRIES, k.addressWalk(c, s, armed.email), "the address lock armed")
        assertTrue(k.deviceWalk(c, s, deviceLocked) in 1..OriginMovedSpec.FREE_TRIES, "the known device's own lock armed")
        val addressLock = OriginMovedSeam.addressLockedUntil(s, armed.email)
        val deviceLock = OriginMovedSeam.knownDeviceLockedUntil(s, deviceLocked.deviceId)
        assertTrue(addressLock > clock.now() && deviceLock > clock.now(), "both locks hold")
        val code = Flow.totp(secret, clock.now())

        val subjects = listOf(
            Subject("a member's known device, the right password", a.email) { n -> k.onDevice(c, a, old, nonce = n) },
            Subject("a member's known device, a wrong password", a.email) { n -> k.onDevice(c, a, old, key = b32(), nonce = n) },
            Subject("a member's address, a new device, the right password", a.email) { n -> k.login(c, a.email, a.authKey, old, nonce = n) },
            Subject("a member's address, a stranger naming no device", a.email) { n -> k.login(c, a.email, b32(), old, nonce = n) },
            Subject("an unknown address", "nobody@example.com") { n -> k.login(c, "nobody@example.com", b32(), old, nonce = n) },
            Subject("two-step sign-in on, the right password, no code", twoStep.email) { n -> k.onDevice(c, twoStep, old, nonce = n) },
            Subject("two-step sign-in on, the right password and code", twoStep.email) { n -> k.onDevice(c, twoStep, old, totp = code, nonce = n) },
            Subject("new devices must be linked, a new device, the right password", linked.email) { n -> k.login(c, linked.email, linked.authKey, old, nonce = n) },
            Subject("a disabled account's known device, the right password", disabled.email) { n -> k.onDevice(c, disabled, old, nonce = n) },
            Subject("an account in the old password form", legacy.email) { n -> k.login(c, legacy.email, legacy.authKey, old, nonce = n) },
            Subject("an address under its lock, the right password", armed.email) { n -> k.login(c, armed.email, armed.authKey, old, nonce = n) },
            Subject("a known device under its own lock, the right password", deviceLocked.email) { n -> k.onDevice(c, deviceLocked, old, nonce = n) },
            Subject("signed for the new address, naming the old one", a.email) { n -> k.onDevice(c, a, canonical, declared = old, nonce = n) },
            Subject("signed for the new address, naming it with a trailing slash", a.email) { n -> k.onDevice(c, a, canonical, declared = "$canonical/", nonce = n) },
            Subject("signed for the new address, naming it in upper case", a.email) { n -> k.onDevice(c, a, canonical, declared = canonical.uppercase(), nonce = n) },
        )

        // Every subject's nonce is asked for first, as its device would, and kept: none of them may be taken.
        val nonces = subjects.map { k.preloginNonce(c, it.nonceFor) }
        val seen = ArrayList<Seen>()
        for ((i, subject) in subjects.withIndex()) {
            val before = k.trace(s)
            val (r, cost) = k.measured { subject.send(nonces[i]) }
            seen += Seen(k.moved(r, s, subject.name), cost, before, k.trace(s))
        }

        val ref = seen[0].answer
        for ((i, x) in seen.withIndex()) {
            val name = subjects[i].name
            assertEquals(ref, x.answer, "$name: the same answer, byte for byte, as ${subjects[0].name}")
            assertEquals(OriginMovedKit.NOTHING, x.cost, "$name: no proof check and no hashing")
            assertEquals(x.before, x.after, "$name: no audit row, no nonce kept or taken, no device, no session, no mail")
        }

        // Nothing was counted, reserved or extended.
        assertEquals(addressLock, OriginMovedSeam.addressLockedUntil(s, armed.email), "the armed address lock is exactly as it was")
        assertEquals(deviceLock, OriginMovedSeam.knownDeviceLockedUntil(s, deviceLocked.deviceId), "the device's own lock is exactly as it was")
        for (m in listOf(a, twoStep, linked, disabled)) {
            assertEquals(0L, OriginMovedSeam.addressLockedUntil(s, m.email), "${m.email}: no address lock")
            assertEquals(0L, OriginMovedSeam.knownDeviceLockedUntil(s, m.deviceId), "${m.email}: no device lock")
        }
        // The nonces were not taken and the two-step code's step was not spent: the member's own right-origin sign-ins
        // over the very same nonce and code get in.
        val again = k.onDevice(c, a, canonical, nonce = nonces[0])
        assertEquals(200, again.status.value, "the right-origin sign-in over the nonce a moved try was sent over: ${again.bodyAsText()}")
        val coded = k.onDevice(c, twoStep, canonical, totp = code, nonce = nonces[6])
        assertEquals(200, coded.status.value, "the right-origin sign-in with the code a moved try carried: ${coded.bodyAsText()}")
    }
}
