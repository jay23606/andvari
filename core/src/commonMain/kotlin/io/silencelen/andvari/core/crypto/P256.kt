package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.crypto.passkey.EcdsaSignature
import io.silencelen.andvari.core.crypto.passkey.P256Pkcs8

/**
 * ECDSA on P-256 with SHA-256 (ES256), the passkey signature, done by each platform's own code: JCA on the JVM and
 * Android, the Security framework on the iPhone ([P256Platform]). Keys travel as PKCS#8 ([P256Pkcs8]) and public
 * keys as their coordinates x and y.
 *
 * The scalar d is held in a buffer of our own that [P256PrivateKey.wipe] zeroes. The platforms' own copies (a JCA
 * key object and its BigInteger, an NSData handed to the Security framework) cannot be wiped by us.
 */
object P256 {
    /** A new random key pair. */
    fun generate(): P256PrivateKey {
        val parts = P256Platform.generate()
        return P256PrivateKey(parts[0], P256PublicKey(parts[1], parts[2]))
    }

    /**
     * The key [pkcs8] holds, or null: not the shape [P256Pkcs8] reads, d out of range, or a public key that is not
     * d's own (checked by signing a fixed message with d and verifying it with x and y).
     */
    fun fromPkcs8(pkcs8: ByteArray): P256PrivateKey? {
        val parts = P256Pkcs8.decode(pkcs8) ?: return null
        val key = P256PrivateKey(parts.d, P256PublicKey(parts.x, parts.y))
        val matches = runCatching { key.publicKey.verify(PAIR_CHECK, key.sign(PAIR_CHECK)) }.getOrDefault(false)
        if (!matches) {
            key.wipe()
            return null
        }
        return key
    }

    /**
     * [der] when it is a strict DER ES256 signature; otherwise throws [IllegalStateException]. A platform's signer
     * answer goes through this before it leaves, so a malformed one is never handed to a relying party.
     */
    internal fun checkedSignature(der: ByteArray): ByteArray {
        check(EcdsaSignature.derToRaw(der) != null) { "the platform's signature is not strict DER" }
        return der
    }

    private val PAIR_CHECK = "andvari/v1|p256 pair check".encodeToByteArray()
}

/** A P-256 public key by its affine coordinates, 32 bytes each, big-endian. */
class P256PublicKey(x: ByteArray, y: ByteArray) {
    private val xs: ByteArray = x.copyOf()
    private val ys: ByteArray = y.copyOf()

    init {
        require(x.size == 32 && y.size == 32) { "x and y are 32 bytes each" }
    }

    val x: ByteArray get() = xs.copyOf()
    val y: ByteArray get() = ys.copyOf()

    /**
     * True when [derSignature] is a strict DER ES256 signature of [message] by this key. A signature that is not
     * strict DER, or a point that is not on the curve, is false.
     */
    fun verify(message: ByteArray, derSignature: ByteArray): Boolean {
        if (EcdsaSignature.derToRaw(derSignature) == null) return false
        return P256Platform.verify(xs, ys, message, derSignature)
    }

    override fun equals(other: Any?): Boolean = other is P256PublicKey && xs.contentEquals(other.xs) && ys.contentEquals(other.ys)

    override fun hashCode(): Int = 31 * xs.contentHashCode() + ys.contentHashCode()
}

/** A P-256 private key with its public half. [wipe] it once it is no longer needed; it then refuses to sign. */
class P256PrivateKey internal constructor(private val d: ByteArray, val publicKey: P256PublicKey) {
    private var wiped = false

    init {
        require(d.size == 32) { "d is 32 bytes" }
    }

    /** An ES256 signature of [message] (SHA-256 is applied here), in DER. */
    fun sign(message: ByteArray): ByteArray {
        check(!wiped) { "the key was wiped" }
        return P256.checkedSignature(P256Platform.sign(d, publicKey.x, publicKey.y, message))
    }

    /** The key as PKCS#8 DER ([P256Pkcs8]); the caller wipes the result once it has sealed it. */
    fun pkcs8(): ByteArray {
        check(!wiped) { "the key was wiped" }
        return P256Pkcs8.encode(d, publicKey.x, publicKey.y)
    }

    fun wipe() {
        d.fill(0)
        wiped = true
    }
}

/**
 * The X.509 SubjectPublicKeyInfo DER of a P-256 public key, in its one strict shape: the fixed id-ecPublicKey/prime256v1
 * header, then the uncompressed point 04 || x || y (91 bytes in all).
 */
internal object P256Spki {
    private val HEADER: ByteArray = Bytes.fromHexLower("3059301306072a8648ce3d020106082a8648ce3d030107034200")!!
    private const val UNCOMPRESSED: Byte = 4
    private const val SIZE = 91

    fun write(key: P256PublicKey): ByteArray = HEADER + byteArrayOf(UNCOMPRESSED) + key.x + key.y

    /**
     * The key [spki] holds when it is exactly what [write] makes of a point on the curve; null for anything else: another
     * length (trailing bytes among them), another algorithm or curve, a compressed or hybrid point, a coordinate not
     * below the field's prime, or a point off the curve.
     */
    fun read(spki: ByteArray): P256PublicKey? {
        if (spki.size != SIZE) return null
        for (i in HEADER.indices) if (spki[i] != HEADER[i]) return null
        if (spki[HEADER.size] != UNCOMPRESSED) return null
        val x = spki.copyOfRange(HEADER.size + 1, HEADER.size + 33)
        val y = spki.copyOfRange(HEADER.size + 33, SIZE)
        if (!P256Curve.onCurve(x, y)) return null
        return P256PublicKey(x, y)
    }
}

/**
 * P-256's curve equation y^2 = x^3 - 3x + b (mod p), checked in common code for a public key handed in as bytes (the
 * platforms' own verify checks it again). Public values only, so not in constant time. Numbers are 16-bit limbs in a
 * [LongArray], the least significant first, so that no product or carry comes near a Long's range.
 */
internal object P256Curve {
    private const val LIMBS = 16
    private const val MASK = 0xFFFFL

    private val P = limbs("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff")
    private val A = limbs("ffffffff00000001000000000000000000000000fffffffffffffffffffffffc")
    private val B = limbs("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b")

    /** True when [x] and [y], 32 big-endian bytes each and both below p, are a point on the curve. */
    fun onCurve(x: ByteArray, y: ByteArray): Boolean {
        if (x.size != 32 || y.size != 32) return false
        val px = limbs(x)
        val py = limbs(y)
        if (!below(px, P) || !below(py, P)) return false
        val left = mulMod(py, py)
        val right = addMod(addMod(mulMod(mulMod(px, px), px), mulMod(A, px)), B)
        return left.contentEquals(right)
    }

    private fun limbs(bytes: ByteArray): LongArray = LongArray(LIMBS) { i ->
        ((bytes[30 - 2 * i].toLong() and 0xFF) shl 8) or (bytes[31 - 2 * i].toLong() and 0xFF)
    }

    private fun limbs(hex: String): LongArray = limbs(Bytes.fromHexLower(hex)!!)

    /** [a] below [b], both of the same number of limbs. */
    private fun below(a: LongArray, b: LongArray): Boolean {
        for (i in a.indices.reversed()) if (a[i] != b[i]) return a[i] < b[i]
        return false
    }

    private fun addMod(a: LongArray, b: LongArray): LongArray {
        val sum = LongArray(LIMBS + 1)
        var carry = 0L
        for (i in 0 until LIMBS) {
            val v = a[i] + b[i] + carry
            sum[i] = v and MASK
            carry = v shr 16
        }
        sum[LIMBS] = carry
        return mod(sum)
    }

    private fun mulMod(a: LongArray, b: LongArray): LongArray {
        val t = LongArray(2 * LIMBS)
        for (i in 0 until LIMBS) {
            var carry = 0L
            for (j in 0 until LIMBS) {
                val v = t[i + j] + a[i] * b[j] + carry
                t[i + j] = v and MASK
                carry = v shr 16
            }
            t[i + LIMBS] = carry
        }
        return mod(t)
    }

    /** [t] mod p, bit by bit from the top: the remainder is doubled, takes the next bit, and stays below p. */
    private fun mod(t: LongArray): LongArray {
        val p = P.copyOf(LIMBS + 1)
        val r = LongArray(LIMBS + 1)
        for (bit in t.size * 16 - 1 downTo 0) {
            var carry = (t[bit / 16] shr (bit % 16)) and 1L
            for (i in r.indices) {
                val v = (r[i] shl 1) or carry
                r[i] = v and MASK
                carry = v shr 16
            }
            if (!below(r, p)) {
                var borrow = 0L
                for (i in r.indices) {
                    val v = r[i] - p[i] - borrow
                    borrow = if (v < 0) 1L else 0L
                    r[i] = v and MASK
                }
            }
        }
        return r.copyOf(LIMBS)
    }
}

/**
 * The platform's P-256 code. Raw values are 32 bytes each, big-endian; signatures are DER. [generate] answers
 * `[d, x, y]`.
 */
internal expect object P256Platform {
    fun generate(): Array<ByteArray>

    fun sign(d: ByteArray, x: ByteArray, y: ByteArray, message: ByteArray): ByteArray

    fun verify(x: ByteArray, y: ByteArray, message: ByteArray, derSignature: ByteArray): Boolean
}
