package io.silencelen.andvari.core.crypto

/**
 * What a hybrid seal is for (spec 01 §6.8, "Purposes"). The table is closed: a purpose that arrives as text comes
 * through [fromAscii], which takes exactly one of the four strings and nothing else.
 */
enum class HybridPurpose(val ascii: String) {
    GRANT("grant"),
    RECOVERY_COPY("recovery-copy"),
    RECOVERY_ANSWER("recovery-answer"),
    DEVICE_LINK_OUTER("device-link-outer");

    companion object {
        /** The purpose whose ASCII is exactly [text], or null: no trimming, no case folding, no other form. */
        fun fromAscii(text: String): HybridPurpose? = entries.firstOrNull { it.ascii == text }
    }
}

/** The recipient's ML-KEM key does not hash to the SHA-256 its anchor covers, or there is none: a security fault. */
class HybridKeyNotAnchoredException internal constructor() :
    CryptoException("the recipient's ML-KEM key does not match the key its anchor covers")

/** The recipient's X25519 key is not one a seal may go to: a wrong length, a point of small order, an all-zero `ssX`. */
class HybridRecipientKeyRefusedException internal constructor() :
    CryptoException("the recipient's X25519 key cannot be sealed to")

/** A blob of a hybrid purpose in the older X25519-only form (id 0x01): kept as found and never opened (spec 01 §6.7). */
class SealedOldFormException internal constructor() :
    CryptoException("sealed in the older X25519-only form, which is kept and not opened")

/**
 * The one verdict for a hybrid seal that does not open, whatever failed after its id byte: the same type and the same
 * message for every cause, so a reader cannot be used to tell which half failed (spec 01 §6.8, "Open").
 */
class HybridUnopenableException internal constructor() : CryptoException("the hybrid seal does not open")

/**
 * The hybrid seal, id 0x02: X25519 + ML-KEM-768, combined as spec 01 §6.8 says.
 *
 * `blob = 0x02 ‖ eph (32) ‖ ct (1,088) ‖ XChaCha20-Poly1305(key, nonce, 0x02 ‖ purpose, plaintext)`, where `key` and
 * `nonce` come from `HKDF-SHA-256(ssK ‖ ssX, salt = empty, info, 56)` and the info binds the label, `ct`, `eph`,
 * `SHA-256(ek)`, `pkX` and the purpose as raw bytes.
 *
 * Every ML-KEM input is checked through [MlKem768], never by an engine. Every secret this code makes or is handed
 * (`ssK`, `ssX`, `ikm`, `okm`, the AEAD key, the ephemeral X25519 secret and the ML-KEM message) is wiped on every
 * path, a refusal included.
 */
object HybridSeal {
    const val ID: Int = 0x02
    const val INFO_LABEL: String = "andvari/v2|seal|x25519mlkem768"

    private const val EPH_BYTES = 32
    private const val TAG_BYTES = 16
    private const val KEY_BYTES = 32
    private const val NONCE_BYTES = 24
    private const val X25519_BYTES = 32
    private const val SHA256_BYTES = 32

    /** The bytes a seal adds to its plaintext: id 1, `eph` 32, `ct` 1,088, tag 16. No nonce is stored. */
    const val OVERHEAD: Int = 1 + EPH_BYTES + MlKem768.CT_BYTES + TAG_BYTES

    /** The shortest blob that can open (an empty plaintext); anything shorter is unopenable before any key is used. */
    const val MIN_BLOB_BYTES: Int = OVERHEAD

    private const val CT_AT = 1 + EPH_BYTES
    private const val AEAD_AT = CT_AT + MlKem768.CT_BYTES

    /** X25519's base point, u = 9 (RFC 7748). */
    private val BASE_POINT = ByteArray(X25519_BYTES).also { it[0] = 9 }

    /**
     * Seals [plaintext] for [purpose] to the recipient's X25519 key [pkX] and ML-KEM key [ek]. [anchorEkSha256] is the
     * SHA-256 of `ek` that the purpose's anchor covers; a key that does not hash to it, or no key, stops the seal
     * ([HybridKeyNotAnchoredException]) and nothing falls back to X25519 alone. An `ek` that fails the FIPS 203 input
     * checks is [MlKemRefusedException]; a recipient X25519 key a seal may not go to is
     * [HybridRecipientKeyRefusedException]. The ephemeral X25519 secret and the ML-KEM message are drawn here and
     * wiped; no caller can give them.
     */
    fun seal(
        crypto: CryptoProvider, purpose: HybridPurpose, pkX: ByteArray, ek: ByteArray, anchorEkSha256: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        val ephPriv = crypto.randomBytes(X25519_BYTES)
        try {
            return sealSteps(crypto, purpose, pkX, ek, anchorEkSha256, plaintext, ephPriv) { checkedEk ->
                MlKem768.encaps(crypto, checkedEk)
            }
        } finally {
            ephPriv.fill(0)
        }
    }

    /**
     * A fresh ML-KEM-768 pair for a recipient that keeps it only for one exchange (a new device's link): made from a
     * 64-byte seed drawn from the platform's random source, the seed wiped when this returns or throws. The pair's
     * private half is the caller's to zero. Keys are made here, in core crypto, so no other code calls the key maker.
     */
    fun freshRecipientPair(crypto: CryptoProvider): KeyPairBytes {
        val seed = crypto.randomBytes(MlKem768.SEED_BYTES)
        try {
            return MlKem768.keypairFromSeed(crypto, seed)
        } finally {
            seed.fill(0)
        }
    }

    /**
     * For the vectors only: [seal] with the ephemeral X25519 secret [ephPriv] and the ML-KEM message [m] given. A pair
     * used twice gives the same key and nonce twice, so no product code calls this. Every check of [seal] is made, and
     * [ephPriv] and [m] are wiped when it returns or throws.
     */
    internal fun sealWithFixedEphAndMessage(
        crypto: CryptoProvider, purpose: HybridPurpose, pkX: ByteArray, ek: ByteArray, anchorEkSha256: ByteArray,
        plaintext: ByteArray, ephPriv: ByteArray, m: ByteArray,
    ): ByteArray {
        try {
            require(ephPriv.size == X25519_BYTES) { "the ephemeral X25519 secret must be $X25519_BYTES bytes" }
            return sealSteps(crypto, purpose, pkX, ek, anchorEkSha256, plaintext, ephPriv) { checkedEk ->
                MlKem768.encapsWithMessage(crypto, checkedEk, m)
            }
        } finally {
            ephPriv.fill(0)
            m.fill(0)
        }
    }

    private inline fun sealSteps(
        crypto: CryptoProvider, purpose: HybridPurpose, pkX: ByteArray, ek: ByteArray, anchorEkSha256: ByteArray,
        plaintext: ByteArray, ephPriv: ByteArray, encapsulate: (ByteArray) -> KemEncapsulation,
    ): ByteArray {
        // Step 1: the ek is copied once, and that copy is the one checked, hashed against its anchor and encapsulated to.
        val key = ek.copyOf()
        if (!MlKem768.ekPasses(key)) throw MlKemRefusedException()
        val ekHash = crypto.sha256(key)
        if (anchorEkSha256.size != SHA256_BYTES || !Bytes.ctEquals(ekHash, anchorEkSha256)) {
            throw HybridKeyNotAnchoredException()
        }
        val recipient = pkX.copyOf()
        if (!X25519.isUsablePublicKey(recipient)) throw HybridRecipientKeyRefusedException()

        var ssK: ByteArray? = null
        var ssX: ByteArray? = null
        var ikm: ByteArray? = null
        var okm: ByteArray? = null
        var aeadKey: ByteArray? = null
        try {
            // Step 2: the ML-KEM half.
            val encapsulation = encapsulate(key)
            ssK = encapsulation.sharedSecret
            // Step 3: the X25519 half; an all-zero or refused ssX stops the seal.
            val eph = crypto.x25519(ephPriv, BASE_POINT)
            ssX = sharedX25519(crypto, ephPriv, recipient) ?: throw HybridRecipientKeyRefusedException()
            // Steps 4 to 6: the combiner and the AEAD.
            ikm = ssK + ssX
            okm = Hkdf.sha256(crypto, ikm, ByteArray(0), info(purpose, encapsulation.ciphertext, eph, ekHash, recipient), KEY_BYTES + NONCE_BYTES)
            aeadKey = okm.copyOfRange(0, KEY_BYTES)
            val nonce = okm.copyOfRange(KEY_BYTES, KEY_BYTES + NONCE_BYTES)
            val aead = crypto.aeadEncrypt(aeadKey, nonce, plaintext, ad(purpose))
            // Step 7: the blob.
            val out = ByteArray(1 + EPH_BYTES + MlKem768.CT_BYTES + aead.size)
            out[0] = ID.toByte()
            eph.copyInto(out, 1)
            encapsulation.ciphertext.copyInto(out, CT_AT)
            aead.copyInto(out, AEAD_AT)
            return out
        } finally {
            ssK?.fill(0)
            ssX?.fill(0)
            ikm?.fill(0)
            okm?.fill(0)
            aeadKey?.fill(0)
        }
    }

    /**
     * Opens a hybrid seal of [purpose] with the reader's own keys: X25519 [skX] and [pkX], ML-KEM [dk] and [ek].
     *
     * The id byte decides first, before any key is used: 0x01 is [SealedOldFormException] (kept as found, never
     * opened), any other id and an empty blob are [SealedAlgorithmUnknownException]. After the id, every failure is
     * the one [HybridUnopenableException]: a blob shorter than [MIN_BLOB_BYTES], a [dk] the FIPS 203 checks refuse (no
     * engine is called), an engine fault, an all-zero or refused `ssX`, and the AEAD. Apart from those verdicts, a
     * platform that has no ML-KEM engine at all throws its not-available [CryptoException] for every 0x02 blob before
     * any part of it is read, so that answer never depends on the blob.
     */
    fun open(
        crypto: CryptoProvider, purpose: HybridPurpose, skX: ByteArray, pkX: ByteArray, dk: ByteArray, ek: ByteArray,
        blob: ByteArray,
    ): ByteArray {
        when (val first = Sealed.algorithmOf(blob)) {
            ID -> Unit
            Sealed.X25519_SEALED_BOX -> throw SealedOldFormException()
            else -> throw SealedAlgorithmUnknownException(first)
        }
        if (blob.size < MIN_BLOB_BYTES) throw HybridUnopenableException()
        val eph = blob.copyOfRange(1, CT_AT)
        val ct = blob.copyOfRange(CT_AT, AEAD_AT)
        val aead = blob.copyOfRange(AEAD_AT, blob.size)

        var ssK: ByteArray? = null
        var ssX: ByteArray? = null
        var ikm: ByteArray? = null
        var okm: ByteArray? = null
        var aeadKey: ByteArray? = null
        try {
            ssK = try {
                MlKem768.decaps(crypto, dk, ct)
            } catch (e: MlKemRefusedException) {
                throw HybridUnopenableException()
            }
            ssX = sharedX25519(crypto, skX, eph) ?: throw HybridUnopenableException()
            ikm = ssK + ssX
            okm = Hkdf.sha256(crypto, ikm, ByteArray(0), info(purpose, ct, eph, crypto.sha256(ek), pkX), KEY_BYTES + NONCE_BYTES)
            aeadKey = okm.copyOfRange(0, KEY_BYTES)
            val nonce = okm.copyOfRange(KEY_BYTES, KEY_BYTES + NONCE_BYTES)
            return try {
                crypto.aeadDecrypt(aeadKey, nonce, aead, ad(purpose))
            } catch (e: CryptoException) {
                throw HybridUnopenableException()
            }
        } finally {
            ssK?.fill(0)
            ssX?.fill(0)
            ikm?.fill(0)
            okm?.fill(0)
            aeadKey?.fill(0)
        }
    }

    /**
     * `X25519(secret, public)`, or null when the provider refuses it or the result is not 32 bytes or is all zero (a
     * point of small order). A refused result is wiped before null is returned.
     */
    private fun sharedX25519(crypto: CryptoProvider, secret: ByteArray, point: ByteArray): ByteArray? {
        val out = try {
            crypto.x25519(secret, point)
        } catch (e: CryptoException) {
            return null
        }
        var any = 0
        for (b in out) any = any or b.toInt()
        if (out.size != X25519_BYTES || any == 0) {
            out.fill(0)
            return null
        }
        return out
    }

    /** `label ‖ 0x00 ‖ ct ‖ eph ‖ SHA-256(ek) ‖ pkX ‖ ASCII(purpose)`, as raw bytes. */
    private fun info(purpose: HybridPurpose, ct: ByteArray, eph: ByteArray, ekHash: ByteArray, pkX: ByteArray): ByteArray =
        INFO_LABEL.encodeToByteArray() + byteArrayOf(0) + ct + eph + ekHash + pkX + purpose.ascii.encodeToByteArray()

    /** `0x02 ‖ ASCII(purpose)`. */
    private fun ad(purpose: HybridPurpose): ByteArray = byteArrayOf(ID.toByte()) + purpose.ascii.encodeToByteArray()
}

/**
 * The sizes the hybrid seal gives each purpose's blob (spec 01 §6.9). Chars are unpadded base64url characters,
 * `ceil(4n / 3)`; `E = ceil(4n / 3)` for an address of `n` octets.
 */
object HybridSizes {
    private const val GRANT_PLAINTEXT_MAX_BYTES = 1_526
    private const val OUTER_PLAINTEXT_MAX_BYTES = 1_001
    private const val RECOVERY_COPY_PLAINTEXT_BYTES_WITHOUT_ADDRESS = 407
    private const val ANSWER_PLAINTEXT_BYTES_WITHOUT_ADDRESS = 477

    const val GRANT_SEALED_MAX_BYTES: Int = GRANT_PLAINTEXT_MAX_BYTES + HybridSeal.OVERHEAD
    const val GRANT_SEALED_MAX_CHARS: Int = (4 * GRANT_SEALED_MAX_BYTES + 2) / 3
    const val OUTER_MAX_BYTES: Int = OUTER_PLAINTEXT_MAX_BYTES + HybridSeal.OVERHEAD
    const val OUTER_MAX_CHARS: Int = (4 * OUTER_MAX_BYTES + 2) / 3

    /** The recovery copy, with its id byte, before the address's share: 407 + 1,137. */
    const val RECOVERY_COPY_BYTES_WITHOUT_ADDRESS: Int = RECOVERY_COPY_PLAINTEXT_BYTES_WITHOUT_ADDRESS + HybridSeal.OVERHEAD

    /** The sealed answer as stored, without its id byte (its token version names the form): 477 + 1,137 - 1. */
    const val ANSWER_SEALED_BYTES_WITHOUT_ADDRESS: Int = ANSWER_PLAINTEXT_BYTES_WITHOUT_ADDRESS + HybridSeal.OVERHEAD - 1

    /** The exact recovery copy size for an address of [addressOctets] octets. */
    fun recoveryCopyBytes(addressOctets: Int): Int = RECOVERY_COPY_BYTES_WITHOUT_ADDRESS + base64Chars(addressOctets)

    /** The exact stored sealed-answer size for an address of [addressOctets] octets. */
    fun answerSealedBytes(addressOctets: Int): Int = ANSWER_SEALED_BYTES_WITHOUT_ADDRESS + base64Chars(addressOctets)

    private fun base64Chars(octets: Int): Int {
        require(octets >= 0) { "an address has no negative length" }
        return (4 * octets + 2) / 3
    }
}
