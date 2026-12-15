package io.silencelen.andvari.cli

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.RecoveryKeys

/**
 * An instance recovery key as these tests need it (spec 04 §5): from ONE 32-byte [seed], the X25519 pair as before
 * and the ML-KEM-768 pair of [RecoveryKeys.kemFromSeed], so recovery-cli (which reads the seed) and the instance agree.
 * [fp] is the recovery fingerprint over BOTH keys; [text] is the two-part key `<x25519>.<mlkem>` that
 * `--recovery-pubkey` takes; [setup] is the setup arguments that configure it.
 */
internal class TestRecoveryKey(crypto: CryptoProvider, val seed: ByteArray) {
    val pub: ByteArray = crypto.boxKeypairFromSeed(seed).publicKey
    val kem: KeyPairBytes = RecoveryKeys.kemFromSeed(crypto, seed)
    val fp: String = Escrow.recoveryFingerprint(crypto, pub, kem.publicKey)
    val text: String = Bytes.toB64(pub) + "." + Bytes.toB64(kem.publicKey)
    val setup: List<String> get() = listOf("--recovery-pubkey", text)

    companion object {
        fun random(crypto: CryptoProvider) = TestRecoveryKey(crypto, crypto.randomBytes(32))
    }
}
