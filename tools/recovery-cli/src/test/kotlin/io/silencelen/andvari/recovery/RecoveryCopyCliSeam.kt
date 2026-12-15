package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.IdentityCheck
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.RecoveryKeys
import io.silencelen.andvari.core.crypto.Sealed
import io.silencelen.andvari.core.crypto.SignedStatement
import io.silencelen.andvari.core.crypto.Statement
import io.silencelen.andvari.core.model.AdminEscrowDownload
import io.silencelen.andvari.core.trust.AccountGenesis
import io.silencelen.andvari.core.trust.AssistedRecovery
import io.silencelen.andvari.core.trust.GenesisFields
import java.time.LocalDate

/*
 * THE RECOVERY COPIES' TEST SEAM (offline recovery tool): the ONE file of the tool's tests that names an API of the
 * recovery copies sealed with the hybrid seal before it exists (spec 04 sections 1, 3, 4 and 7).
 *
 * Every entry marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of
 * a placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must
 * MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit. Entries
 * marked EXISTS TODAY name an API that exists at the commit these tests were written against.
 *
 * Nothing here may check a copy, a key, a code or a token: those checks are what the tests test.
 */
internal object RecoveryCopyCliSeam {

    /** PLACEHOLDER (recovery ML-KEM key): the sheet's ML-KEM pair, KeyGen_internal over HKDF(seed, "andvari/v2|recovery-mlkem768", 64). */
    fun recoveryKemOf(crypto: CryptoProvider, seed: ByteArray): KeyPairBytes = RecoveryKeys.kemFromSeed(crypto, seed)

    /** PLACEHOLDER (fingerprint): the recovery fingerprint over both keys, lowercase hex. */
    fun recoveryFpOf(crypto: CryptoProvider, pub: ByteArray, ek: ByteArray): String = Escrow.recoveryFingerprint(crypto, pub, ek)

    /** PLACEHOLDER (seal): the product's current copy (the hybrid seal under recovery-copy), as the clients seal it. */
    fun sealCopy(
        crypto: CryptoProvider, pub: ByteArray, ek: ByteArray, fp: String, userId: String, emailNorm: String, identityPub: ByteArray,
        signer: KeyPairBytes, uvk: ByteArray, issuedAt: Long,
    ): ByteArray = Escrow.sealUvkV3(crypto, pub, ek, fp, userId, emailNorm, identityPub, signer, uvk, issuedAt)

    /** EXISTS TODAY: the copy of the form before the hybrid seal (0x01, X25519 only), as clients sealed it until now. */
    fun sealOldFormCopy(
        crypto: CryptoProvider, pub: ByteArray, userId: String, emailNorm: String, identityPub: ByteArray, signer: KeyPairBytes, uvk: ByteArray, issuedAt: Long,
    ): ByteArray = Sealed.seal(crypto, pub, SignedStatement.build(crypto, signer, Statement.EscrowUvk(userId, identityPub, Escrow.fingerprint(crypto, pub), issuedAt, uvk, emailNorm)))

    /** PLACEHOLDER (request code): the code a request shows, over both request keys. */
    fun requestCodeOf(crypto: CryptoProvider, rPub: ByteArray, rKem: ByteArray): String = AssistedRecovery.requestCode(crypto, rPub, rKem)

    /**
     * EXISTS TODAY: the request code of the form before the change, over the X25519 request key alone. If the change
     * removes it, the right-hand side becomes the old construction written out from spec 04 as it stood before.
     */
    fun oneKeyRequestCodeOf(crypto: CryptoProvider, rPub: ByteArray): String =
        Bytes.toHexLower(crypto.sha256(("andvari/v2|recovery-request|code|" + Bytes.toB64(rPub)).encodeToByteArray())).substring(0, 24)

    /** PLACEHOLDER (request key text): how `--request-key` carries both request keys: `<rPub>.<rKem>`, each base64url. */
    fun requestKeyText(rPub: ByteArray, rKem: ByteArray): String = Bytes.toB64(rPub) + "." + Bytes.toB64(rKem)

    /** EXISTS TODAY: the printable sheet `keygen` writes for [seed]. */
    fun sheetText(seed: ByteArray): String = keygenSheet(seed, LocalDate.of(2026, 12, 11))
}

/**
 * An account as the clients will seal its recovery copy once the change lands, and the operator's escrow download of
 * it. [oldForm] true: the copy of the form before the hybrid seal, to the same X25519 key.
 */
internal class HybridMember(crypto: CryptoProvider, pub: ByteArray, ek: ByteArray, val email: String, oldForm: Boolean = false) {
    private val seed = crypto.randomBytes(32)
    val userId: String = Bytes.uuidV4FromBytes(crypto.randomBytes(16))
    val uvk: ByteArray = crypto.randomBytes(32)
    val identityPub: ByteArray = crypto.boxKeypairFromSeed(seed).publicKey
    private val accountEk: ByteArray = AccountKem.fromIdentitySeed(crypto, seed).publicKey
    val identityFp: String = Bytes.toHexLower(IdentityF3.ofEmptyPlace(crypto, identityPub, accountEk))
    val genesis: String = Bytes.toB64(
        AccountGenesis.sign(
            crypto, crypto.signKeypairFromSeed(seed),
            GenesisFields(userId, Bytes.toB64(identityPub), AccountGenesis.kemKeyOf(crypto, accountEk), Bytes.uuidV4FromBytes(crypto.randomBytes(16)), Bytes.uuidV4FromBytes(crypto.randomBytes(16)), 1_791_590_400_000L),
        ),
    )
    val sealedBytes: ByteArray = if (oldForm) {
        RecoveryCopyCliSeam.sealOldFormCopy(crypto, pub, userId, email, identityPub, crypto.signKeypairFromSeed(seed), uvk, 1_791_590_400_000L)
    } else {
        RecoveryCopyCliSeam.sealCopy(crypto, pub, ek, RecoveryCopyCliSeam.recoveryFpOf(crypto, pub, ek), userId, email, identityPub, crypto.signKeypairFromSeed(seed), uvk, 1_791_590_400_000L)
    }
    val download = AdminEscrowDownload(userId, Bytes.toB64(sealedBytes), Envelope.sealB64(crypto, uvk, seed, Ad.idkey(userId)), Bytes.toB64(identityPub), genesis = genesis)
    val check get() = IdentityCheck(download.encryptedIdentitySeed, download.identityPub, download.genesis)
}
