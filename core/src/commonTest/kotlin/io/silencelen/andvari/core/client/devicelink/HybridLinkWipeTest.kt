package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Secrets are zeroed at every hand-over point of a device link (spec 01 section 6.8 steps 3 and 6, spec 03 section 16.4 "N makes
 * the key pair fresh for the link and drops it with the link"):
 *
 * - the new device's X25519 secret key, its ML-KEM decapsulation key and every value its random source handed the link (the
 *   committed nonce among them) are zero when the link ends: linked, refused at the outer, refused after the pickup, or
 *   cancelled by the person;
 * - the existing device's link secret and its nonce are zero after the approval and after a stop;
 * - the existing device's seal leaves no shared secret, combiner input or AEAD key unwiped, and neither does the new
 *   device's open.
 *
 * Each check first reads that the array it looks at was really handed over (a positive signal), so an engine that never
 * took the array cannot pass by leaving it untouched.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridLinkWipeTest {

    private fun assertNewDeviceWiped(w: LinkWorld, how: String) {
        assertEquals(1, w.nKeys.handedX.size, "$how: one X25519 pair was handed to the link")
        assertEquals(1, w.nKeys.handedKem.size, "$how: one ML-KEM pair was handed to the link")
        assertTrue(LinkBytes.allZero(w.nKeys.handedX.single().privateKey), "$how: the X25519 secret key is wiped")
        assertTrue(LinkBytes.allZero(w.nKeys.handedKem.single().privateKey), "$how: the ML-KEM decapsulation key is wiped")
        assertTrue(w.nDraws.handed.isNotEmpty(), "$how: the link drew from its random source")
        assertEquals(emptyList(), w.nDraws.unwiped(), "$how: every value the new device's random source handed the link is wiped (sizes listed)")
    }

    @Test
    fun theNewDevicesKeysAndNonce_areWipedWhenTheLinkSucceeds() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val (_, _, next) = w.approve(n)
        assertIs<NewStep.Linked>(n.pickup(assertIs<NewStep.PasswordNeeded>(next), LinkText.password.toCharArray()))
        assertNewDeviceWiped(w, "linked")
    }

    @Test
    fun theNewDevicesKeysAndNonce_areWipedWhenTheLinkStops() = runBlocking<Unit> {
        // Refused at the outer.
        run {
            val w = LinkWorld().setUp()
            val n = w.n()
            val d = w.toDigits(n)
            val keys = w.keysOf(d.shown)
            w.nHooks.poll = { p ->
                val o = JsonEdit.text(p, "outer")
                if (o == null) p else {
                    val bad = LinkBytes.flipBit(Bytes.fromB64Canonical(o)!!, 700)
                    JsonEdit.put(JsonEdit.put(p, "outer", Bytes.toB64(bad)), "approveMac", w.byHand.approveMac(keys, bad))
                }
            }
            assertIs<ExistingStep.Approved>(w.e.approve(assertIs<ExistingStep.Approvable>(w.e.typeDigits(d.type, d.code.code))))
            assertEquals("outer_unopenable", n.advance(d.code).stopCode())
            assertNewDeviceWiped(w, "refused at the outer")
        }
        // Refused after the pickup.
        run {
            val w = LinkWorld().setUp()
            val n = w.n()
            val (_, _, next) = w.approve(n)
            w.server.swapInner = Bytes.toB64(ByteArray(200) { 1 })
            assertEquals("bundle_unopenable", n.pickup(assertIs<NewStep.PasswordNeeded>(next), LinkText.password.toCharArray()).stopCode())
            assertNewDeviceWiped(w, "refused after the pickup")
        }
        // Cancelled by the person while the code shows.
        run {
            val w = LinkWorld().setUp()
            val n = w.n()
            val d = w.toDigits(n)
            n.cancel(d.code.token)
            assertNewDeviceWiped(w, "cancelled")
        }
    }

    @Test
    fun theExistingDevicesLinkSecretAndNonce_areWiped() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        w.approve(n)
        assertTrue(w.eDraws.handed.size >= 2, "the link secret and the nonce came from the existing device's random source")
        assertEquals(emptyList(), w.eDraws.unwiped(), "after the approval")

        val v = LinkWorld().setUp()
        val m = v.n()
        val d = v.toDigits(m)
        val wrong = ((d.code.code.toInt() + 1) % 1_000_000).toString().padStart(6, '0')
        assertEquals("code_mismatch", v.e.typeDigits(d.type, wrong).stopCode())
        assertTrue(v.eDraws.handed.size >= 2)
        assertEquals(emptyList(), v.eDraws.unwiped(), "after a stop")
    }

    @Test
    fun theSealAndTheOpen_leaveNoSecretTheyDerivedUnwiped() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val d = w.toDigits(n)
        val ok = assertIs<ExistingStep.Approvable>(w.e.typeDigits(d.type, d.code.code))
        w.eSpy.reset()
        assertIs<ExistingStep.Approved>(w.e.approve(ok))
        val sealSecrets = setOf("ML-KEM ssK (encaps)", "X25519 output", "HKDF ikm", "AEAD key (seal)")
        assertTrue(w.eSpy.secrets.any { it.first == "ML-KEM ssK (encaps)" }, "the spy saw the seal's shared secret")
        assertEquals(emptyList(), w.eSpy.unwiped().filter { it in sealSecrets }, "the existing device's seal wiped what it derived")

        w.nSpy.reset()
        assertIs<NewStep.PasswordNeeded>(n.advance(d.code))
        val openSecrets = setOf("ML-KEM ssK (decaps)", "X25519 output", "HKDF ikm", "AEAD key (open)")
        assertTrue(w.nSpy.secrets.any { it.first == "ML-KEM ssK (decaps)" }, "the spy saw the open's shared secret")
        assertEquals(emptyList(), w.nSpy.unwiped().filter { it in openSecrets }, "the new device's open wiped what it derived")
    }
}
