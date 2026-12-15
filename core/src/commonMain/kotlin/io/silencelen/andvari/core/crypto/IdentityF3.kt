package io.silencelen.andvari.core.crypto

/**
 * The account's ML-KEM-768 key (spec 01 §5.6): derived from the identity seed under its own label, never stored, and
 * never taken from anything a server serves.
 */
object AccountKem {
    const val INFO = "andvari/v2|account-mlkem768"
    const val IDENTITY_SEED_BYTES = 32

    /** The length of an account's encapsulation key `ek`. */
    const val EK_BYTES = MlKem768.EK_BYTES

    /** Whether FIPS 203's input check passes on [ek]; a key of the wrong length never does. */
    fun ekPasses(ek: ByteArray): Boolean = MlKem768.ekPasses(ek)

    /**
     * The key pair (`ek` 1,184 bytes, `dk` 2,400 bytes) of [identitySeed]. The 64-byte ML-KEM seed `d ‖ z` is wiped as
     * soon as the pair is made; [identitySeed] stays the caller's to wipe, so the caller derives this in the same step
     * as the identity's other keys, before the seed is wiped.
     */
    fun fromIdentitySeed(crypto: CryptoProvider, identitySeed: ByteArray): KeyPairBytes {
        if (identitySeed.size != IDENTITY_SEED_BYTES) throw CryptoException("identity seed must be $IDENTITY_SEED_BYTES bytes")
        val kemSeed = Hkdf.sha256(crypto, identitySeed, ByteArray(0), INFO.encodeToByteArray(), MlKem768.SEED_BYTES)
        try {
            return MlKem768.keypairFromSeed(crypto, kemSeed)
        } finally {
            kemSeed.fill(0)
        }
    }
}

/**
 * The instance recovery ML-KEM-768 key (spec 04 section 1): derived from the recovery sheet's 32-byte seed under its own
 * label, beside the X25519 pair the same seed gives. Never stored and never taken from a server on its own.
 */
object RecoveryKeys {
    const val INFO = "andvari/v2|recovery-mlkem768"
    const val SEED_BYTES = 32

    /** The size of a recovery key's ML-KEM-768 part, and of a request's (spec 01 §6.8): 1,184 bytes. */
    const val EK_BYTES: Int = MlKem768.EK_BYTES

    /** True when [ek] is a usable ML-KEM-768 part of a recovery or request key: [EK_BYTES] long and passing the FIPS 203 check. */
    fun ekPasses(ek: ByteArray): Boolean = MlKem768.ekPasses(ek)

    /**
     * The ML-KEM-768 pair of a sheet's [seed]. The 64-byte ML-KEM seed is wiped as soon as the pair is made; [seed]
     * stays the caller's to wipe.
     */
    fun kemFromSeed(crypto: CryptoProvider, seed: ByteArray): KeyPairBytes {
        if (seed.size != SEED_BYTES) throw CryptoException("recovery seed must be $SEED_BYTES bytes")
        val kemSeed = Hkdf.sha256(crypto, seed, ByteArray(0), INFO.encodeToByteArray(), MlKem768.SEED_BYTES)
        try {
            return MlKem768.keypairFromSeed(crypto, kemSeed)
        } finally {
            kemSeed.fill(0)
        }
    }

    /**
     * A fresh ML-KEM-768 pair for one assisted-recovery request (spec 04 section 7 step 1): the device's own key that
     * the answer is sealed to, beside `rPub`. Made from a random seed that is wiped as soon as the pair is made.
     */
    fun requestKemPair(crypto: CryptoProvider): KeyPairBytes {
        val kemSeed = crypto.randomBytes(MlKem768.SEED_BYTES)
        try {
            return MlKem768.keypairFromSeed(crypto, kemSeed)
        } finally {
            kemSeed.fill(0)
        }
    }
}

/** What F3 is for a given set of keys and post-quantum signature place. */
sealed interface F3Verdict {
    /** The 32-byte F3. */
    class Value internal constructor(val f3: ByteArray) : F3Verdict

    /** The place names a post-quantum signature key: a later version reads it; this one never hashes it as empty. */
    data object NeedsNewerAndvari : F3Verdict

    /**
     * A key of the wrong length, an ML-KEM key that FIPS 203 refuses (a coefficient not below q), or a place whose
     * bytes do not match its own length or that is `alg 0` with a value.
     */
    data object Malformed : F3Verdict
}

/**
 * F3, the identity fingerprint (spec 01 §5.6):
 * `SHA-256("andvari/v2|identity-f3" ‖ 0x00 ‖ identityPub (32) ‖ SHA-256(ek) (32) ‖ pqSigPlace)`, where the place is
 * `alg (1) ‖ len (2, big-endian) ‖ value (len)` and is empty (`00 00 00`) for every account today.
 */
object IdentityF3 {
    const val LABEL = "andvari/v2|identity-f3"
    const val IDENTITY_PUB_BYTES = 32

    /** The empty place: alg 0, length 0, no value. */
    val EMPTY_PLACE: ByteArray get() = byteArrayOf(0, 0, 0)

    /**
     * F3 of [identityPub] and [ek] with the post-quantum signature place [place] as its bytes stand. An [ek] that fails
     * [MlKem768.ekPasses] (its length, or a coefficient not below q) is [F3Verdict.Malformed]: no F3 is ever made of
     * a key no engine may encapsulate to. The key is copied first, and the copy is checked and hashed.
     */
    fun compute(crypto: CryptoProvider, identityPub: ByteArray, ek: ByteArray, place: ByteArray): F3Verdict {
        val key = ek.copyOf()
        if (identityPub.size != IDENTITY_PUB_BYTES || !MlKem768.ekPasses(key)) return F3Verdict.Malformed
        return fromEkHash(crypto, identityPub, crypto.sha256(key), place)
    }

    /** F3 from the hash of the ML-KEM key, as a signed statement names it (`kemKey`). */
    fun fromEkHash(crypto: CryptoProvider, identityPub: ByteArray, ekSha256: ByteArray, place: ByteArray): F3Verdict {
        if (identityPub.size != IDENTITY_PUB_BYTES || ekSha256.size != 32) return F3Verdict.Malformed
        if (place.size < 3) return F3Verdict.Malformed
        val alg = place[0].toInt() and 0xff
        val len = ((place[1].toInt() and 0xff) shl 8) or (place[2].toInt() and 0xff)
        if (place.size != 3 + len) return F3Verdict.Malformed
        if (alg == 0 && len != 0) return F3Verdict.Malformed
        if (alg != 0) return F3Verdict.NeedsNewerAndvari
        val label = LABEL.encodeToByteArray()
        val input = ByteArray(label.size + 1 + IDENTITY_PUB_BYTES + 32 + place.size)
        var at = 0
        label.copyInto(input, at); at += label.size
        input[at] = 0; at += 1
        identityPub.copyInto(input, at); at += IDENTITY_PUB_BYTES
        ekSha256.copyInto(input, at); at += 32
        place.copyInto(input, at)
        return F3Verdict.Value(crypto.sha256(input))
    }

    /** F3 with the empty place, for keys whose sizes the caller already holds to: an account's own, or a pin's. */
    fun ofEmptyPlace(crypto: CryptoProvider, identityPub: ByteArray, ek: ByteArray): ByteArray =
        when (val v = compute(crypto, identityPub, ek, EMPTY_PLACE)) {
            is F3Verdict.Value -> v.f3
            else -> throw CryptoException("identity key or ML-KEM key of the wrong size")
        }

    /** The short form: the first 32 hex characters of F3 (spec 01 §5). */
    fun shortForm(f3: ByteArray): String = Fingerprint.shortForm(Bytes.toHexLower(f3))

    /** The link's `F`: base64url of F3's first 16 bytes (spec 01 §5.5). */
    fun linkF(f3: ByteArray): String = Bytes.toB64(f3.copyOfRange(0, 16))
}
