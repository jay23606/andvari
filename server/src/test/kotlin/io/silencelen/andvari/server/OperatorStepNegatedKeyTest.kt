package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.SignedFrame
import java.math.BigInteger
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A step validly signed under the NEGATED Ed25519 key of the operator is refused `400 bad_step`, and nothing is stored
 * (spec 01 section 5.7.4): the server compares the step's signer byte for byte with the `operatorSignKey` of a card
 * naming the account, besides comparing the signer's X25519 image with the stored `identityPub`.
 *
 * Why it matters: the negated key -A has the same X25519 image as A (the image reads the y coordinate alone), so an image
 * check by itself takes such a step. A stored step can never be replaced, and every device of the operator refuses this
 * one (its signer is not the card's key), so the operator would be locked out for good.
 *
 * The negated key and its signature are made here from the operator's own seed with the curve's arithmetic written out
 * below (RFC 8032, section 5.1), never through product code: the seed's scalar a, its negation L - a, and a signature by
 * that scalar, which the provider's own Ed25519 verify takes under -A. Change an assertion only with a written security
 * review.
 */
class OperatorStepNegatedKeyTest {

    /**
     * PROVES: the operator's honest step fields signed under -A (a valid signature, the stored identityPub as its X25519
     * image) are refused `400 bad_step`, nothing stored; the same fields signed by A are then stored (control).
     * RED TODAY: yes, at the post (no route: 404, not 400).
     */
    @Test fun aStepSignedUnderTheNegatedKeyIsRefused_andNothingIsStored_thenTheHonestStepIsTaken() = operatorStepTest {
        val seed = TestKit.crypto.randomBytes(32)
        val op = StepPerson("operator@example.com", seed.copyOf())
        Flow.register(c, s, op.me, Flow.setupAuth(s))
        Flow.finishSetupCardOnly(c, s, op.me)
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)

        val negated = NegatedEd25519(seed)
        seed.fill(0)
        assertContentEquals(op.identity.edPub, negated.ownPublicKey, "the arithmetic below gives the provider's own key for the seed")
        val minus = negated.publicKey
        assertFalse(minus.contentEquals(op.identity.edPub), "the negated key is another key")
        assertContentEquals(op.identity.curvePub, TestKit.crypto.ed25519PkToCurve25519(minus), "the negated key's X25519 image is the stored identityPub")

        val statement = stepFields(op, v2).render().encodeToByteArray()
        val message = SignedFrame.signedMessage(OperatorStepWorld.STEP_PURPOSE, minus, statement)
        val signature = negated.sign(message)
        assertTrue(TestKit.crypto.signVerifyDetached(minus, signature, message), "the signature verifies under the negated key")
        val step = Bytes.toB64(SignedFrame.MAGIC + byteArrayOf(OperatorStepWorld.STEP_PURPOSE.toByte()) + minus + signature + statement)

        val r = post(op, step)
        assertEquals(OperatorStepSeam.BAD_STEP_STATUS, r.status.value, "a step signed under the negated key: ${r.bodyAsText()}")
        assertEquals(OperatorStepSeam.BAD_STEP, r.errorCode(), "a step signed under the negated key")
        assertEquals(v2, storedColumn(op), "nothing stored: the genesis column holds the genesis alone, byte for byte")
        assertNull(stepIn(keys(op)), "nothing stored: no step is served")

        // Control: the same fields signed by the operator's own key are taken.
        val honest = honestStep(op, v2)
        assertEquals(OperatorStepSeam.STORED, post(op, honest).status.value, "the honest step after the refused one")
        assertEquals(honest, stepIn(keys(op)))
    }
}

/**
 * Ed25519 written out with big integers (RFC 8032, section 5.1), only to sign under the NEGATION of a seed's key: the
 * scalar a comes from the seed as the standard derives it, the signing scalar is L - a, and the public key is its
 * multiple of the base point, -A. [ownPublicKey] is aB, which a test compares with the provider's key for the seed.
 */
private class NegatedEd25519(seed: ByteArray) {
    private val h = sha512(seed)
    private val a: BigInteger = h.copyOfRange(0, 32).let { k ->
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = (k[31].toInt() and 127).toByte()
        k[31] = (k[31].toInt() or 64).toByte()
        leInt(k)
    }
    private val prefix = h.copyOfRange(32, 64)
    private val minusA: BigInteger = L.subtract(a.mod(L)).mod(L)

    val ownPublicKey: ByteArray = encode(mul(a, BASE))
    val publicKey: ByteArray = encode(mul(minusA, BASE))

    /** A signature of [message] by the scalar L - a under [publicKey]. */
    fun sign(message: ByteArray): ByteArray {
        val r = leInt(sha512(prefix + message)).mod(L)
        val bigR = encode(mul(r, BASE))
        val k = leInt(sha512(bigR + publicKey + message)).mod(L)
        return bigR + le32(r.add(k.multiply(minusA)).mod(L))
    }

    private class Point(val x: BigInteger, val y: BigInteger)

    private companion object {
        val P: BigInteger = BigInteger.TWO.pow(255).subtract(BigInteger.valueOf(19))
        val L: BigInteger = BigInteger.TWO.pow(252).add(BigInteger("27742317777372353535851937790883648493"))
        val D: BigInteger = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
        val SQRT_M1: BigInteger = BigInteger.TWO.modPow(P.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), P)
        val BASE: Point = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P).let { y -> Point(evenX(y), y) }

        /** The even x of the curve point with [y]. */
        fun evenX(y: BigInteger): BigInteger {
            val xx = y.multiply(y).subtract(BigInteger.ONE).multiply(D.multiply(y).multiply(y).add(BigInteger.ONE).modInverse(P)).mod(P)
            var x = xx.modPow(P.add(BigInteger.valueOf(3)).divide(BigInteger.valueOf(8)), P)
            if (x.multiply(x).subtract(xx).mod(P).signum() != 0) x = x.multiply(SQRT_M1).mod(P)
            check(x.multiply(x).subtract(xx).mod(P).signum() == 0) { "no square root" }
            return if (x.testBit(0)) P.subtract(x) else x
        }

        /** The twisted Edwards sum (a = -1), complete for this curve, so it doubles too. */
        fun add(p: Point, q: Point): Point {
            val t = D.multiply(p.x).multiply(q.x).multiply(p.y).multiply(q.y).mod(P)
            val x = p.x.multiply(q.y).add(p.y.multiply(q.x)).multiply(BigInteger.ONE.add(t).mod(P).modInverse(P)).mod(P)
            val y = p.y.multiply(q.y).add(p.x.multiply(q.x)).multiply(BigInteger.ONE.subtract(t).mod(P).modInverse(P)).mod(P)
            return Point(x, y)
        }

        fun mul(k: BigInteger, p: Point): Point {
            var r = Point(BigInteger.ZERO, BigInteger.ONE)
            var q = p
            var n = k
            while (n.signum() > 0) {
                if (n.testBit(0)) r = add(r, q)
                q = add(q, q)
                n = n.shiftRight(1)
            }
            return r
        }

        fun encode(p: Point): ByteArray = le32(p.y).also { if (p.x.testBit(0)) it[31] = (it[31].toInt() or 0x80).toByte() }

        fun le32(n: BigInteger): ByteArray {
            val be = n.toByteArray()
            return ByteArray(32) { i -> if (be.size - 1 - i >= 0) be[be.size - 1 - i] else 0 }
        }

        fun leInt(b: ByteArray): BigInteger = BigInteger(1, b.reversedArray())

        fun sha512(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(b)
    }
}
