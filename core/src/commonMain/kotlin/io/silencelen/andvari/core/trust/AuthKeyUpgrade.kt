package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes

/**
 * The `auth-key-upgrade` statement (purpose 0x0C, spec 01 §5.1; spec 03 §2.2): signed once by the account's joint
 * identity key when the operator's command moves a legacy account to the sign-in key. The one implementation: the
 * command signs with [sign], the server checks with [check].
 *
 * The code is not a [TrustPurpose]: the generic split ([SignedFrame.split]) refuses a 0x0C frame as `bad_frame`, so an
 * upgrade statement never passes as any other purpose. It is read by the same code as every statement all the same:
 * [SignedFrame.splitCode] makes the frame checks of [SignedFrame.split] ([SignedFrame.shapeVerdict]), and
 * [StatementCodec.parseUpgrade] the statement checks of [StatementCodec.parse] (printable ASCII, the template's exact
 * canonical rendering, every value in its grammar, `v` 2, the literal). The statement is
 * `{"v":2,"purpose":"auth-key-upgrade","userId":…,"origin":…,"newAuthPub":…,"nonce":…,"issuedAt":…}`.
 */
object AuthKeyUpgrade {
    const val CODE = 0x0C
    const val LITERAL = "auth-key-upgrade"

    /** The statement text for these values, keys in the template's order. */
    fun statement(userId: String, origin: String, newAuthPubB64: String, nonceB64: String, issuedAt: Long): String =
        encode(userId, origin, newAuthPubB64, nonceB64, issuedAt).decodeToString()

    private fun encode(userId: String, origin: String, newAuthPubB64: String, nonceB64: String, issuedAt: Long): ByteArray =
        StatementCodec.encodeUpgrade(
            mapOf("userId" to userId, "origin" to origin, "newAuthPub" to newAuthPubB64, "nonce" to nonceB64, "issuedAt" to issuedAt.toString()),
        )

    /** Signs the statement with [signer], the account's joint Ed25519 key, and answers the frame. */
    fun sign(
        crypto: CryptoProvider, signer: KeyPairBytes, userId: String, origin: String, newAuthPub: ByteArray, ticket: ByteArray, issuedAt: Long,
    ): ByteArray {
        require(newAuthPub.size == 32 && ticket.size == 32) { "32-byte key and ticket" }
        return SignedFrame.signCode(crypto, signer, CODE, encode(userId, origin, Bytes.toB64(newAuthPub), Bytes.toB64(ticket), issuedAt))
    }

    /**
     * The server's check: the frame and the statement by the shared strict parse, the signer's X25519 image equal to
     * [storedIdentityPub] (the key the server keeps for the account), the signature, and `userId`, `origin`,
     * `newAuthPub` and `nonce` equal to the expected values. False for anything else, never a throw.
     */
    fun check(
        crypto: CryptoProvider, frame: ByteArray, storedIdentityPub: ByteArray, userId: String, origin: String,
        newAuthPubB64: String, ticketB64: String,
    ): Boolean {
        val parts = SignedFrame.splitCode(frame, CODE).valueOrNull() ?: return false
        val raw = StatementCodec.parseUpgrade(parts.statement).valueOrNull() ?: return false
        if (raw.str("userId") != userId || raw.str("origin") != origin || raw.str("newAuthPub") != newAuthPubB64 || raw.str("nonce") != ticketB64) {
            return false
        }
        if (!SignedFrame.signerMapsTo(crypto, parts, storedIdentityPub)) return false
        return runCatching { SignedFrame.signatureValid(crypto, CODE, parts) }.getOrDefault(false)
    }
}
