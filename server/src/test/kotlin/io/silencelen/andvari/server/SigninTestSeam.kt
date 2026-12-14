package io.silencelen.andvari.server

/**
 * THE ONE PLACE where these tests of the signing sign-in (server side) name an API that the code under test adds.
 *
 * Every name on the right-hand side below is a PLACEHOLDER chosen before the code existed. Whoever builds it replaces each
 * right-hand side with the real call and changes nothing else in these tests: no assertion, no constant, no
 * input. What each function must MEAN is written above it; a real API that cannot keep that meaning is a question for
 * a written security review, not an edit here.
 *
 * Until the code lands, this file is the only reason the test set does not compile.
 */
object SigninTestSeam {
    /**
     * The server's own proof check (spec 03 §2.1, strict libsodium verification): libsodium `crypto_sign_verify_detached`, strict, over
     * exactly [message] with the 32-byte key [pub] and the 64-byte [signature]. Returns false (never throws) for a key
     * or a signature of any other length, a non-canonical S, a small-order R or a small-order key.
     *
     * PLACEHOLDER: `ProofVerify.verify(pub, message, signature)`.
     */
    fun verifyProof(pub: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
        ProofVerify.verify(pub, message, signature)

    /**
     * How many Ed25519 verifications the server's proof check has run in this process so far (a test counter, like
     * `ServerCrypto.argon2Calls`). Every proof check, the refused ones included, runs exactly one.
     *
     * PLACEHOLDER: `ProofVerify.calls.get()`.
     */
    fun proofVerifyCalls(): Long = ProofVerify.calls.get()

    /**
     * How many nonces [s]'s in-memory store holds right now, over every account and purpose (spec 03 §2.1). The tests
     * read it twice at the same test-clock time, so whether expired entries still count until pruned does not matter.
     *
     * PLACEHOLDER: `s.proofNonces.size()`.
     */
    fun liveNonceCount(s: Services): Int = s.proofNonces.size()

    /**
     * The server's check of a 0x0C `auth-key-upgrade` frame (spec 01 §5.1, spec 03 §2.2) on its own, without the
     * route: strict parse; the purpose byte is 0x0C and the literal is `auth-key-upgrade`; the signer maps to
     * [storedIdentityPubB64] (the account's STORED X25519 `identityPub`) through `crypto_sign_ed25519_pk_to_curve25519`;
     * the signature verifies (libsodium, strict); `userId`, `origin`, `newAuthPub` and `nonce` equal the arguments.
     * True only when all of these hold.
     *
     * PLACEHOLDER: `UpgradeStatement.check(frame, storedIdentityPubB64, userId, origin, newAuthPubB64, ticketB64)`.
     */
    fun upgradeStatementAccepted(
        frame: ByteArray, storedIdentityPubB64: String, userId: String, origin: String, newAuthPubB64: String, ticketB64: String,
    ): Boolean = UpgradeStatement.check(frame, storedIdentityPubB64, userId, origin, newAuthPubB64, ticketB64)

    /**
     * The form the server reads in a stored `users.verifier` (or `member_recovery.recoveryVerifier`) string (spec 01
     * §3): exactly `"signing"`, `"legacy"` or `"never"`.
     *
     * PLACEHOLDER: `VerifierForm.of(stored).name.lowercase()`.
     */
    fun verifierForm(stored: String): String = VerifierForm.of(stored).name.lowercase()

    /**
     * The request body of the operator † route `POST /admin/devices/{deviceId}/revoke` (row 78) once `currentAuthKey`
     * leaves it. The vector file signs this route with an EMPTY body (its hash is SHA-256 of nothing), so "" here means
     * "no body is sent". If the code gives the route another body, put that exact text here.
     */
    const val ADMIN_REVOKE_BODY: String = ""
}
