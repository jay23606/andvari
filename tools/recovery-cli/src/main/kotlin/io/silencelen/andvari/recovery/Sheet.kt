package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.RecoveryKeys

/**
 * A recovery sheet's two key pairs (spec 04 section 1): the X25519 pair from the seed, and the ML-KEM-768 pair core
 * derives from the same seed. [fp] is the recovery fingerprint over BOTH public keys; every sheet pick compares it.
 * The caller wipes the private halves with [wipe].
 */
internal class Sheet private constructor(val box: KeyPairBytes, val kem: KeyPairBytes, val fp: String) {
    fun wipe() {
        box.privateKey.fill(0)
        kem.privateKey.fill(0)
    }

    /** The public text the server's ANDVARI_RECOVERY_PUBKEY holds: `<x25519>.<mlkem>`, each base64url. */
    fun publicText(): String = Bytes.toB64(box.publicKey) + "." + Bytes.toB64(kem.publicKey)

    companion object {
        fun of(crypto: CryptoProvider, seed: ByteArray): Sheet {
            val box = crypto.boxKeypairFromSeed(seed)
            val kem = try {
                RecoveryKeys.kemFromSeed(crypto, seed)
            } catch (e: Throwable) {
                box.privateKey.fill(0)
                throw e
            }
            return Sheet(box, kem, Escrow.recoveryFingerprint(crypto, box.publicKey, kem.publicKey))
        }

        /** The fingerprint of the sheet of [seed]; its private keys are wiped before this returns. */
        fun fpOf(crypto: CryptoProvider, seed: ByteArray): String {
            val s = of(crypto, seed)
            try {
                return s.fp
            } finally {
                s.wipe()
            }
        }
    }
}

/**
 * The two-key public text `<x25519>.<mlkem>` (what `pubkey --out` writes and the server's env holds): exactly one '.',
 * 32 then 1,184 bytes, each canonical unpadded base64url, the ML-KEM key passing the FIPS 203 checks. Null otherwise.
 */
internal fun readRecoveryKeyText(text: String): Pair<ByteArray, ByteArray>? {
    val parts = text.split('.')
    if (parts.size != 2) return null
    val pub = Bytes.fromB64Exact(parts[0], 32) ?: return null
    val ek = Bytes.fromB64Exact(parts[1], RecoveryKeys.EK_BYTES) ?: return null
    if (!RecoveryKeys.ekPasses(ek.copyOf())) return null
    return pub to ek
}

/** A file of the two-key text: its one line ending (LF or CR LF) is removed, then [readRecoveryKeyText]. */
internal fun readRecoveryKeyFile(bytes: ByteArray): Pair<ByteArray, ByteArray>? {
    val text = try {
        EscrowVerify.strictText(bytes)
    } catch (e: Exception) {
        return null
    }
    return readRecoveryKeyText(if (text.endsWith("\r\n")) text.dropLast(2) else text.removeSuffix("\n"))
}
