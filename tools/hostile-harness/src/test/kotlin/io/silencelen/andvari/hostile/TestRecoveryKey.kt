package io.silencelen.andvari.hostile

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.RecoveryKeys

/**
 * An instance recovery key as the scenarios need it (spec 04 §5): from ONE 32-byte [seed], the X25519 pair as
 * before and the ML-KEM-768 pair of [RecoveryKeys.kemFromSeed], so both parts come from the sheet the operator keeps
 * offline. [fp] is the recovery fingerprint over BOTH keys ([Escrow.recoveryFingerprint]); [text] is the two-part key
 * `<x25519>.<mlkem>` that `--recovery-pubkey` takes and `GET /recovery-pubkey` serves; [fromKem] is the hex SHA-256 of
 * the ML-KEM key a rotation signed by this key names.
 */
internal class TestRecoveryKey(crypto: CryptoProvider, val seed: ByteArray) {
    val pub: ByteArray = crypto.boxKeypairFromSeed(seed).publicKey
    val kem: KeyPairBytes = RecoveryKeys.kemFromSeed(crypto, seed)
    val ek: ByteArray get() = kem.publicKey
    val fp: String = Escrow.recoveryFingerprint(crypto, pub, kem.publicKey)
    val fromKem: String = Bytes.toHexLower(crypto.sha256(kem.publicKey))
    val text: String = Bytes.toB64(pub) + "." + Bytes.toB64(kem.publicKey)

    /** The setup arguments that configure this key on the instance. */
    val setup: List<String> get() = listOf("--recovery-pubkey", text)

    companion object {
        fun random(crypto: CryptoProvider) = TestRecoveryKey(crypto, crypto.randomBytes(32))
    }
}
