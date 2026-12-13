package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.HybridSealTestSeam
import io.silencelen.andvari.core.crypto.KeyPairBytes

/*
 * Support for the grants' tests: no placeholder here. Every API named here exists before the grants change.
 */

/** A test account ([Party], which the trust tests already use) with the account's ML-KEM pair from its seed (spec 01 section 5.6). */
internal class KemParty(crypto: CryptoProvider, val userId: String, seedByte: Int) {
    val party = Party(crypto, userId, seedByte)
    val sign: KeyPairBytes get() = party.sign
    val box: KeyPairBytes get() = party.box

    /** The identity key as `b64_32` text. */
    val key: String get() = party.key
    private val kem: KeyPairBytes = AccountKem.fromIdentitySeed(crypto, party.seed)
    val ek: ByteArray get() = kem.publicKey.copyOf()
    val dk: ByteArray get() = kem.privateKey.copyOf()
    val ekSha256: ByteArray = crypto.sha256(kem.publicKey)

    /** This account's own keys, as its reader holds them. */
    fun reader(): ReaderKeys = ReaderKeys(userId, box, KeyPairBytes(ek, dk))

    /** This account's identity, with ANOTHER account's ML-KEM pair: a reader holding one wrong half. */
    fun readerWithKemOf(other: KemParty): ReaderKeys = ReaderKeys(userId, box, KeyPairBytes(other.ek, other.dk))

    /** ANOTHER account's X25519 pair with this account's ML-KEM pair: the other wrong half. */
    fun readerWithBoxOf(other: KemParty): ReaderKeys = ReaderKeys(userId, other.box, KeyPairBytes(ek, dk))
}

/**
 * The hybrid seal's spy ([HybridSealTestSeam.Spy]: engine calls, X25519 calls, AEAD calls, sealed-box calls, and every
 * secret it handed out or was handed as a key), plus what the AEAD was given to seal and what it gave back opened. Each
 * entry is kept as the very array (to see whether it was wiped) and a copy taken at the call (to tell what it was).
 */
class GrantSpy(base: CryptoProvider, val h: HybridSealTestSeam.Spy = HybridSealTestSeam.Spy(base)) : CryptoProvider by h {
    class Seen(val array: ByteArray, val atCall: ByteArray)

    val sealedPlaintexts = ArrayList<Seen>()
    val openedPlaintexts = ArrayList<Seen>()

    override fun aeadEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, ad: ByteArray): ByteArray {
        sealedPlaintexts += Seen(plaintext, plaintext.copyOf())
        return h.aeadEncrypt(key, nonce, plaintext, ad)
    }

    override fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray =
        h.aeadDecrypt(key, nonce, ciphertext, ad).also { openedPlaintexts += Seen(it, it.copyOf()) }

    fun reset() {
        h.reset()
        sealedPlaintexts.clear()
        openedPlaintexts.clear()
    }
}

internal object GrantBytes {
    /** spec 01 section 6.8: id 1, eph 32, ct 1,088, tag 16. Written out here, not read from the product. */
    const val OVERHEAD = 1 + 32 + 1_088 + 16

    /** spec 01 section 6.9 row 1: the largest grant plaintext, 1,526 bytes (the old 1,575-byte blob less the 0x01 form's 49). */
    const val PLAINTEXT_MAX = 1_575 - 49

    /** spec 01 section 6.9 row 1: 2,663 bytes. */
    const val SEALED_MAX = PLAINTEXT_MAX + OVERHEAD

    /** Unpadded base64url characters of [n] bytes. */
    fun chars(n: Int): Int = (4 * n + 2) / 3

    fun allZero(a: ByteArray) = a.all { it == 0.toByte() }

    /** A signed frame of purpose 0x01 (the grant): magic "avs", version 2, purpose code 1 (spec 01 section 5.1). */
    fun isGrantFrame(a: ByteArray) =
        a.size > 5 && a[0] == 'a'.code.toByte() && a[1] == 'v'.code.toByte() && a[2] == 's'.code.toByte() && a[3] == 2.toByte() && a[4] == 1.toByte()

    fun flipBit(a: ByteArray, at: Int, bit: Int = 0): ByteArray = a.copyOf().also { it[at] = (it[at].toInt() xor (1 shl bit)).toByte() }

    /** [ek] with its first 12-bit coefficient set to [value] (FIPS 203 section 7.2 modulus check: every coefficient below 3,329). */
    fun withFirstCoefficient(ek: ByteArray, value: Int): ByteArray = ek.copyOf().also {
        it[0] = (value and 0xff).toByte()
        it[1] = ((it[1].toInt() and 0xf0) or ((value shr 8) and 0x0f)).toByte()
    }

    /** The 0x01 form of a grant: `0x01 || crypto_box_seal(memberKey, frame)`, made at the provider as the old writer made it. */
    fun oldForm(crypto: CryptoProvider, memberKey: ByteArray, frame: ByteArray): ByteArray = byteArrayOf(1) + crypto.sealTo(memberKey, frame)

    /** A point of small order on Curve25519 (u = 1): no seal may go to it. Not all zero (the zero-key tripwire). */
    val SMALL_ORDER_POINT: ByteArray get() = ByteArray(32).also { it[0] = 1 }
}
