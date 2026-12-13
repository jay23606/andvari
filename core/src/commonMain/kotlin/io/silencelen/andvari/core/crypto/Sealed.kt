package io.silencelen.andvari.core.crypto

/**
 * A blob sealed to a public key names its algorithm in its first byte (spec 01 §6.7): `id ‖ seal`.
 *
 * - `0x01`: `crypto_box_seal` (X25519, XSalsa20-Poly1305), the only algorithm this object writes or opens. Grants no
 *   longer use this object.
 * - `0x02`: the hybrid seal, X25519 + ML-KEM-768 (spec 01 §6.8), which this object refuses. Grants are sealed and
 *   opened with it by [HybridSeal] under purpose [HybridPurpose.GRANT].
 *
 * A reader reads the first byte before anything else and opens only an id it knows. Any other first byte, and a
 * blob with no byte at all, is [SealedAlgorithmUnknownException]: a form that needs a newer andvari. Such a blob is
 * never retried as another id and never read as a bare seal, so data written without the byte is refused the same
 * way; nothing here guesses whether a blob has one.
 */
object Sealed {
    /** `crypto_box_seal`. */
    const val X25519_SEALED_BOX: Int = 0x01

    /** The hybrid seal's id ([HybridSeal.ID]); never written or opened by this object. */
    const val RESERVED_HYBRID: Int = 0x02

    /** Seal [plaintext] to [recipientPublicKey] with the one algorithm this build writes: `0x01 ‖ crypto_box_seal`. */
    fun seal(crypto: CryptoProvider, recipientPublicKey: ByteArray, plaintext: ByteArray): ByteArray {
        val box = crypto.sealTo(recipientPublicKey, plaintext)
        val out = ByteArray(box.size + 1)
        out[0] = X25519_SEALED_BOX.toByte()
        box.copyInto(out, 1)
        return out
    }

    /** The algorithm id [blob] names (0..255), or null for an empty blob. */
    fun algorithmOf(blob: ByteArray): Int? = if (blob.isEmpty()) null else blob[0].toInt() and 0xff

    /** True only when [blob] names an algorithm this build opens. */
    fun isKnown(blob: ByteArray): Boolean = algorithmOf(blob) == X25519_SEALED_BOX

    /**
     * Open [blob] with ([publicKey], [privateKey]). Throws [SealedAlgorithmUnknownException] when the first byte is
     * not an id this build opens (checked first, before any key is used), and [CryptoException] when a known form
     * does not open.
     */
    fun open(crypto: CryptoProvider, publicKey: ByteArray, privateKey: ByteArray, blob: ByteArray): ByteArray {
        if (!isKnown(blob)) throw SealedAlgorithmUnknownException(algorithmOf(blob))
        return crypto.sealOpen(publicKey, privateKey, blob.copyOfRange(1, blob.size))
    }
}

/**
 * A sealed blob whose first byte names no algorithm this build opens ([Sealed]); [algorithm] is that byte, or null
 * for an empty blob. It is a [CryptoException], so a caller that only knows "did not open" still refuses it; a
 * caller with named verdicts answers `needs_newer_andvari` for it.
 */
class SealedAlgorithmUnknownException(val algorithm: Int?) :
    CryptoException("sealed with an algorithm this andvari does not open (${algorithm ?: "none"}): it needs a newer andvari")
