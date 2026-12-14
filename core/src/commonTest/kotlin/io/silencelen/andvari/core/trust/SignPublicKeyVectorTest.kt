package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.SignPublicKey
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared check of a public key about to be stored as a sign-in or kit key: every key of `auth-proof.json` passes,
 * its small-order key rows are refused, every entry of the small-order table is refused (with the sign bit set too),
 * and a non-canonical encoding is refused.
 */
class SignPublicKeyVectorTest {
    private val crypto = createCryptoProvider()
    private val v = vector("auth-proof.json")

    private fun hex(h: String) = hexBytes(h)
    private fun withSignBit(k: ByteArray) = k.copyOf().also { it[31] = (it[31].toInt() or 0x80).toByte() }

    /** The small-order encodings, each with its order, written out here so a change to the table fails this test. */
    private val pinned = listOf(
        "0000000000000000000000000000000000000000000000000000000000000000" to 4,
        "0100000000000000000000000000000000000000000000000000000000000000" to 1,
        "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05" to 8,
        "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a" to 8,
        "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f" to 2,
        "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f" to 4,
        "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f" to 1,
    )

    @Test fun everyKeyOfTheVectorsIsAccepted() {
        val keys = v.o("keys")
        val pubs = buildList {
            add("chain" to keys.o("chain").s("authSignPubB64"))
            keys.rows("mk").forEach { add(it.s("name") to it.s("authSignPubB64")) }
            add("kit" to keys.o("kit").s("recoverySignPubB64"))
            add("identity" to keys.o("identity").s("signPubB64"))
        }
        gradeEvery("keys", pubs) { (name, b64) ->
            val k = Bytes.fromB64(b64)
            assertTrue(SignPublicKey.isCanonical(k), "$name is canonical")
            assertFalse(SignPublicKey.hasSmallOrder(k), "$name is not of small order")
            assertTrue(SignPublicKey.accepts(crypto, k), "$name is accepted")
        }
    }

    @Test fun theSmallOrderKeyRowsOfTheVectorsAreRefused() {
        val refuse = v.o("refuse").rows("rows").filter { "small-order public key" in it.s("name") }
        gradeEvery("refuse small-order keys", refuse) { r ->
            val k = Bytes.fromB64(r.s("publicKeyB64"))
            assertTrue(SignPublicKey.hasSmallOrder(k), r.s("name"))
            assertFalse(SignPublicKey.accepts(crypto, k), r.s("name"))
        }
        val stored = v.o("verifierForm").rows("rows").filter { "not a valid point" in it.s("name") }
        gradeEvery("verifierForm invalid points", stored) { r ->
            val k = Bytes.fromB64(r.s("verifier").removePrefix("ed25519:v1:"))
            assertFalse(SignPublicKey.accepts(crypto, k), r.s("name"))
        }
    }

    @Test fun theTableIsLibsodiumsListAndEveryEntryIsRefused() {
        assertEquals(pinned.map { it.first }, SignPublicKey.SMALL_ORDER.map { Bytes.toHexLower(it) }, "the fixed table")
        gradeEvery("small-order table", pinned) { (h, order) ->
            val k = hex(h)
            assertTrue(SignPublicKey.hasSmallOrder(k), "order $order: $h")
            assertFalse(SignPublicKey.accepts(crypto, k), "order $order: $h")
            assertTrue(SignPublicKey.hasSmallOrder(withSignBit(k)), "order $order with the sign bit: $h")
            assertFalse(SignPublicKey.accepts(crypto, withSignBit(k)), "order $order with the sign bit: $h")
        }
    }

    @Test fun aNonCanonicalEncodingIsRefused() {
        // y = p + 3, p + 1 and p (y >= p), and 2^255 - 1 with the sign bit.
        val above = listOf(
            "f0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
        )
        gradeEvery("y >= p", above) { h ->
            assertFalse(SignPublicKey.isCanonical(hex(h)), h)
            assertFalse(SignPublicKey.accepts(crypto, hex(h)), h)
        }
        // The sign bit on y = 1 and on y = p - 1, whose only x is 0.
        val signOnZeroX = listOf(
            "0100000000000000000000000000000000000000000000000000000000000080",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
        )
        gradeEvery("sign bit where x = 0", signOnZeroX) { h ->
            assertFalse(SignPublicKey.isCanonical(hex(h)), h)
            assertFalse(SignPublicKey.accepts(crypto, hex(h)), h)
        }
        // Controls: y = p - 1 and y = 1 without the sign bit are canonical (and refused only as small order).
        assertTrue(SignPublicKey.isCanonical(hex("ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f")))
        assertTrue(SignPublicKey.isCanonical(hex("0100000000000000000000000000000000000000000000000000000000000000")))
    }

    @Test fun aKeyOfAnyOtherLengthIsRefused() {
        val good = Bytes.fromB64(v.o("keys").o("chain").s("authSignPubB64"))
        assertFalse(SignPublicKey.accepts(crypto, good.copyOf(31)))
        assertFalse(SignPublicKey.accepts(crypto, good.copyOf(33)))
        assertFalse(SignPublicKey.accepts(crypto, ByteArray(0)))
    }
}
