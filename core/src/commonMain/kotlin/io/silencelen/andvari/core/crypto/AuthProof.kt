package io.silencelen.andvari.core.crypto

/**
 * The sign-in proof of spec 03 §2.1, the signing side every engine shares (the server verifies).
 *
 * `M = "andvari/v2|auth-proof" 0x00 purpose 0x00 origin 0x00 subject 0x00 ‖ nonce (32) ‖ SHA-256(body) (32)`, signed
 * with Ed25519 by the sign-in key ([Keys.authSignKeypair]) or, for the two kit purposes, the kit key. The proof travels
 * only in the [HEADER] header as `<b64url(nonce), 43>.<b64url(signature), 86>`. The body is the exact bytes sent: a
 * caller serialises once, signs over those bytes and sends those bytes.
 */
object AuthProof {
    const val HEADER = "X-Andvari-Proof"

    /**
     * The header beside [HEADER] that names the origin the proof was signed for, the exact string in M (spec 03 section 2.1);
     * at the legacy upgrade's verify (row 95), which carries no proof, it names the origin the request is sent to. A
     * server compares it with its canonical origin before anything else (on a † route, after the session's own token
     * check); it is never authenticated and never builds M.
     */
    const val ORIGIN_HEADER = "X-Andvari-Origin"
    const val LABEL = "andvari/v2|auth-proof"
    const val NONCE_BYTES = 32

    /** Row 10. */
    const val LOGIN = "login"

    /** Row 32, signed by the kit key. */
    const val RECOVERY_VERIFY = "recovery-verify"

    /** Row 33, signed by the kit key. */
    const val RECOVERY_COMMIT = "recovery-commit"

    /** Row 96, signed by the new sign-in key. */
    const val AUTH_KEY_UPGRADE = "auth-key-upgrade"

    private const val PICKUP = "device-link-pickup|"
    private const val REAUTH = "reauth|"

    /** Row 66: `device-link-pickup|<linkId>`, the id in its canonical b64_16 form. */
    fun pickupPurpose(linkId: String): String = PICKUP + linkId

    /** A † route or row 14: `reauth|<METHOD>|<path>`, the path built from the route's template with canonical parameters. */
    fun reauthPurpose(method: String, path: String): String = "$REAUTH$method|$path"

    /** The message M, exactly as spec 03 §2.1 lays it out. Every text part is ASCII without 0x00. */
    fun message(crypto: CryptoProvider, purpose: String, origin: String, subject: String, nonce: ByteArray, body: ByteArray): ByteArray {
        require(nonce.size == NONCE_BYTES) { "a proof nonce is $NONCE_BYTES bytes" }
        val parts = listOf(LABEL, purpose, origin, subject)
        for (p in parts) require(p.all { it.code in 1..0x7E }) { "a proof part is ASCII without NUL" }
        var out = ByteArray(0)
        for (p in parts) out += p.encodeToByteArray() + byteArrayOf(0)
        return out + nonce + crypto.sha256(body)
    }

    /** The header value for [nonce] and [signature]. */
    fun header(nonce: ByteArray, signature: ByteArray): String {
        require(nonce.size == NONCE_BYTES && signature.size == 64) { "a proof is a 32-byte nonce and a 64-byte signature" }
        return Bytes.toB64(nonce) + "." + Bytes.toB64(signature)
    }

    /** Signs M with [signSecret] (64 bytes, libsodium's layout) and answers the header value. */
    fun sign(
        crypto: CryptoProvider, signSecret: ByteArray, purpose: String, origin: String, subject: String,
        nonce: ByteArray, body: ByteArray,
    ): String = header(nonce, crypto.signDetached(signSecret, message(crypto, purpose, origin, subject, nonce, body)))

    /**
     * The local self-check of spec 01 §2: before a request that stores a new public key, the new secret signs a fixed
     * local message and this engine verifies it; false stops the request before anything is sent.
     */
    fun selfCheck(crypto: CryptoProvider, keys: KeyPairBytes): Boolean {
        val probe = "andvari/v2|auth-sign self-check".encodeToByteArray()
        return runCatching { crypto.signVerifyDetached(keys.publicKey, crypto.signDetached(keys.privateKey, probe), probe) }.getOrDefault(false)
    }
}
