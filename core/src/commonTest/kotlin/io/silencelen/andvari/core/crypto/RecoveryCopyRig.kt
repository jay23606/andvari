package io.silencelen.andvari.core.crypto

/*
 * Support for the recovery copies' tests: no placeholder here. Every value a test compares against is computed in this
 * file from the specification's own words (spec 04 sections 1, 3 and 7; spec 01 sections 6.8 and 6.9), never read back
 * from the product. Every API named here exists before the change.
 */

/** The specification's numbers and constructions, written out. */
internal object RecoverySpec {
    /** spec 01 section 6.8: id 1, eph 32, ct 1,088, tag 16. */
    const val OVERHEAD = 1 + 32 + 1_088 + 16

    /** The recovery copy before the hybrid seal: 456 + E bytes with its 0x01 id (the bare seal was 455 + E). */
    const val OLD_COPY_WITHOUT_ADDRESS = 456

    /** spec 01 section 6.9: the recovery copy is exactly 1,544 + E bytes. */
    const val COPY_WITHOUT_ADDRESS = 1_544

    /** spec 01 section 6.9: the answer's sealed part (the seal without its id byte) is exactly 1,613 + E bytes. */
    const val ANSWER_PART_WITHOUT_ADDRESS = 1_613

    /** The answer's sealed part before the hybrid seal: 525 + E bytes. */
    const val OLD_ANSWER_PART_WITHOUT_ADDRESS = 525

    /** E: the characters of the unpadded base64url of an address of [octets] octets, ceil(4n / 3). */
    fun e(octets: Int): Int = (4 * octets + 2) / 3

    fun copyBytes(emailNorm: String): Int = COPY_WITHOUT_ADDRESS + e(emailNorm.encodeToByteArray().size)
    fun oldCopyBytes(emailNorm: String): Int = OLD_COPY_WITHOUT_ADDRESS + e(emailNorm.encodeToByteArray().size)
    fun answerPartBytes(emailNorm: String): Int = ANSWER_PART_WITHOUT_ADDRESS + e(emailNorm.encodeToByteArray().size)
    fun oldAnswerPartBytes(emailNorm: String): Int = OLD_ANSWER_PART_WITHOUT_ADDRESS + e(emailNorm.encodeToByteArray().size)

    /** spec 04 section 1: the 64-byte ML-KEM seed of a sheet's seed. */
    fun kemSeedOf(crypto: CryptoProvider, seed: ByteArray): ByteArray =
        Hkdf.sha256(crypto, seed, ByteArray(0), "andvari/v2|recovery-mlkem768".encodeToByteArray(), 64)

    /**
     * spec 04 section 1: `SHA-256(ASCII("andvari/v2|recovery-f3") || 0x00 || recoveryPub (32) || SHA-256(recoveryKem) (32) || 00 00 00)`,
     * lowercase hex.
     */
    fun recoveryFp(crypto: CryptoProvider, pub: ByteArray, ek: ByteArray): String =
        Bytes.toHexLower(crypto.sha256("andvari/v2|recovery-f3".encodeToByteArray() + byteArrayOf(0) + pub + crypto.sha256(ek) + byteArrayOf(0, 0, 0)))

    /** The form before this one: `SHA-256(recoveryPub)` alone. It matches no served key. */
    fun oldFormFp(crypto: CryptoProvider, pub: ByteArray): String = Bytes.toHexLower(crypto.sha256(pub))

    /** spec 04 section 7 step 1: the request code over both request keys, 24 lowercase hex. */
    fun requestCode(crypto: CryptoProvider, rPub: ByteArray, rKem: ByteArray): String =
        Bytes.toHexLower(crypto.sha256(("andvari/v2|recovery-request|code|" + Bytes.toB64(rPub) + "|" + Bytes.toHexLower(crypto.sha256(rKem))).encodeToByteArray()))
            .substring(0, 24)

    /** spec 03 section 17.4: `GET /recovery-pubkey` answers `<x25519>.<mlkem>`. */
    fun servedText(pub: ByteArray, ek: ByteArray): String = Bytes.toB64(pub) + "." + Bytes.toB64(ek)

    fun flip(a: ByteArray, at: Int, bit: Int = 0): ByteArray = a.copyOf().also { it[at] = (it[at].toInt() xor (1 shl bit)).toByte() }

    fun withFirstByte(a: ByteArray, b: Int): ByteArray = a.copyOf().also { it[0] = b.toByte() }

    fun allZero(a: ByteArray): Boolean = a.all { it == 0.toByte() }

    /** True when [needle] occurs in [hay]. */
    fun contains(hay: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > hay.size) return false
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }
}

/** An offline sheet: one seed gives the X25519 pair, the ML-KEM pair, the signing key and the fingerprint (spec 04 section 1). */
internal class Sheet(crypto: CryptoProvider, val seed: ByteArray = crypto.randomBytes(32)) {
    val box: KeyPairBytes = crypto.boxKeypairFromSeed(seed.copyOf())
    val kem: KeyPairBytes = MlKem768.keypairFromSeed(crypto, RecoverySpec.kemSeedOf(crypto, seed))
    val pub: ByteArray get() = box.publicKey.copyOf()
    val ek: ByteArray get() = kem.publicKey.copyOf()
    val ekSha256: ByteArray = crypto.sha256(kem.publicKey)
    val fp: String = RecoverySpec.recoveryFp(crypto, box.publicKey, kem.publicKey)
    val oldFp: String = RecoverySpec.oldFormFp(crypto, box.publicKey)
    val signer: KeyPairBytes get() = signerOf.let { KeyPairBytes(it.publicKey.copyOf(), it.privateKey.copyOf()) }
    private val signerOf = crypto.signKeypairFromSeed(seed.copyOf())

    fun keys(): RecoverySheetKeys = RecoverySheetKeys(box, kem)

    /** This sheet's X25519 pair with ANOTHER sheet's ML-KEM pair: a reader holding one wrong half. */
    fun keysWithKemOf(other: Sheet): RecoverySheetKeys = RecoverySheetKeys(box, other.kem)

    /** ANOTHER sheet's X25519 pair with this sheet's ML-KEM pair: the other wrong half. */
    fun keysWithBoxOf(other: Sheet): RecoverySheetKeys = RecoverySheetKeys(other.box, kem)
}

/** An account as the server keeps it, with everything an offline opener is handed beside its copy. */
internal class CopyAccount(crypto: CryptoProvider, val emailNorm: String) {
    private val seed = crypto.randomBytes(32)
    val userId: String = Bytes.uuidV4FromBytes(crypto.randomBytes(16))
    val uvk: ByteArray = crypto.randomBytes(32)
    val identityPub: ByteArray = crypto.boxKeypairFromSeed(seed.copyOf()).publicKey
    private val signerOf = crypto.signKeypairFromSeed(seed.copyOf())
    val signer: KeyPairBytes get() = KeyPairBytes(signerOf.publicKey.copyOf(), signerOf.privateKey.copyOf())
    val encryptedIdentitySeedB64: String = Envelope.sealB64(crypto, uvk, seed, Ad.idkey(userId))
    val identity: IdentityCheck = EscrowAnchorRig.check(crypto, seed, userId, encryptedIdentitySeedB64)

    /** The account ID's first 32 hex, as the person reads it from the kit. */
    val anchor: String = EscrowAnchorRig.accountF3(crypto, seed).take(32)

    /** The version-3 statement of this account's copy for [fp], signed by its own key: the frame a copy seals. */
    fun frame(crypto: CryptoProvider, fp: String, issuedAt: Long = 1_794_000_000_000L, email: String? = emailNorm, key: ByteArray = uvk): ByteArray =
        SignedStatement.build(crypto, signerOf, Statement.EscrowUvk(userId, identityPub, fp, issuedAt, key, email))
}

/**
 * The hybrid seal's spy ([HybridSealTestSeam.Spy]: engine calls, X25519 calls, AEAD calls, sealed-box calls and every
 * secret it handed out or was handed as a key), plus every plaintext the AEAD was given to seal and every plaintext it
 * gave back opened, each kept as the very array (to see whether it was wiped) and as a copy taken at the call.
 */
internal class CopySpy(base: CryptoProvider, val h: HybridSealTestSeam.Spy = HybridSealTestSeam.Spy(base)) : CryptoProvider by h {
    class Seen(val array: ByteArray, val atCall: ByteArray)

    val sealedPlaintexts = ArrayList<Seen>()
    val openedPlaintexts = ArrayList<Seen>()

    override fun aeadEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, ad: ByteArray): ByteArray {
        sealedPlaintexts += Seen(plaintext, plaintext.copyOf())
        return h.aeadEncrypt(key, nonce, plaintext, ad)
    }

    override fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray =
        h.aeadDecrypt(key, nonce, ciphertext, ad).also { openedPlaintexts += Seen(it, it.copyOf()) }

    /** Nothing a seal or an open used was sent to the old sealed box. */
    fun noSealedBox(): Boolean = h.sealTos == 0 && h.sealOpens == 0

    /** Every plaintext the AEAD saw, sealed or opened, is zero now. */
    fun plaintextsWiped(): Boolean = (sealedPlaintexts + openedPlaintexts).all { RecoverySpec.allZero(it.array) }

    fun reset() {
        h.reset()
        sealedPlaintexts.clear()
        openedPlaintexts.clear()
    }
}

/** Wrong inputs a malicious server hands a client or a tool, made with the shared primitives only. */
internal object CopyBytes {
    /** The form before the hybrid seal: `0x01 || crypto_box_seal(recoveryPub, frame)`, made at the provider. */
    fun oldForm(crypto: CryptoProvider, recoveryPub: ByteArray, frame: ByteArray): ByteArray = byteArrayOf(1) + crypto.sealTo(recoveryPub, frame)

    /** A hybrid seal of [frame] for [purpose] to [pub] and [ek], made with the shared hybrid sealer (graded by its own vectors). */
    fun hybrid(crypto: CryptoProvider, purpose: HybridPurpose, pub: ByteArray, ek: ByteArray, frame: ByteArray): ByteArray =
        HybridSeal.seal(crypto, purpose, pub, ek, crypto.sha256(ek), frame)
}
