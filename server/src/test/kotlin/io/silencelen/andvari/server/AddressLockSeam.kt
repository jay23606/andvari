package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.crypto.AuthProof

/**
 * THE ONE PLACE where these tests of the sign-in under an address lock name the request shape and the few server
 * internals they read. Every test goes through this object; nothing else in the set differs between request shapes.
 *
 * A sign-in and a device-link pickup come in two shapes:
 *
 * - SIGNED PROOF (the shape these tests are written for): the body carries no password-derived value; the client takes
 *   a nonce from `POST /auth/prelogin` and sends a signature by its sign-in key in the `X-Andvari-Proof` header. The
 *   server runs exactly one Ed25519 verify per checked attempt and no Argon2.
 * - PASSWORD PROOF (a server before the signed sign-in): the body carries `authKey`, and the server checks it with
 *   one Argon2 run against the stored verifier.
 *
 * The tests write every body in one form: it names the account's `authKey` as the test's stand-in for the password,
 * as the shared test client does. The functions below turn that body into a request of the shape the server takes. To
 * run the set against the password shape, replace each right-hand side with the commented line under it and change
 * nothing else.
 *
 * Whoever aligns this file changes right-hand sides only. What each function must MEAN is written above it; a real API
 * that cannot keep that meaning is a question for review, not an edit to a test.
 */
object AddressLockSeam {
    /**
     * One sign-in (`POST /api/v1/auth/login`) from the client address [ip]. [body] names an `authKey`: the account's
     * own makes the right credential, any other key a wrong one (a signature by the wrong sign-in key, or a wrong
     * `authKey`), which is how these tests make a wrong try. The device object of [body] is sent as written.
     */
    suspend fun signIn(c: HttpClient, s: Services, body: String, ip: String): HttpResponse =
        c.signIn(body, s, ip = ip)
    // PASSWORD PROOF: c.call(HttpMethod.Post, "/api/v1/auth/login", body, ip = ip)

    /**
     * One device-link pickup (`POST /api/v1/device-links/{linkId}/pickup`) from [ip]. [body] names an `authKey`, as for
     * [signIn]; the purpose of the signed shape is `device-link-pickup|<linkId>`.
     */
    suspend fun pickUp(c: HttpClient, linkId: String, body: String, ip: String): HttpResponse =
        c.pickUp(HttpMethod.Post, "/api/v1/device-links/$linkId/pickup", body, ip = ip)
    // PASSWORD PROOF: c.call(HttpMethod.Post, "/api/v1/device-links/$linkId/pickup", body, ip = ip)

    /**
     * Lets a wrong key that a pickup body names be signed over a real nonce of [userId]'s address, as a person who
     * mistyped the password would send it (the signed shape's test client needs the account a key belongs to).
     */
    fun wrongKeyFor(s: Services, userId: String, wrongKey: String) =
        ProofKit.knowKey(wrongKey, s, userId)
    // PASSWORD PROOF: Unit

    /**
     * How many credential checks the server has run in this process so far, the refused ones included: one per
     * attempt that reaches the check. Process-wide; the tests read differences.
     */
    fun credentialChecks(): Long = ProofVerify.calls.get()
    // PASSWORD PROOF: ServerCrypto.argon2Calls.get()

    /** Any other expensive hashing of the server in this process so far, which no sign-in may add to. */
    fun otherHashing(): Long = ServerCrypto.argon2Calls.get()
    // PASSWORD PROOF: 0L

    /**
     * When the lock that the ADDRESS back-off (the one keyed on the typed address, armed by unproven callers) holds on
     * [email] lapses, in the server clock's milliseconds; 0 when there is none. Today's test hook.
     */
    fun addressLockedUntil(s: Services, email: String): Long = s.loginBackoff.lockedUntil(email)

    /** Clears the address back-off of [email], as a verified sign-in of a new device does. Set-up only. */
    fun addressReset(s: Services, email: String) = s.loginBackoff.success(email)

    // ---- nonces: the signed shape only ----------------------------------------------------------------------------
    // The password shape has no nonces, so KnownDeviceNonceFloodTest.kt does not apply to it and is left out of a
    // password-shape run. These two exist so a test can put time (and a stranger's prelogin flood) between taking a
    // nonce and using it, which [signIn] does in one go.

    /**
     * A sign-in nonce for [email] from `POST /api/v1/auth/prelogin` asked from [ip], as anyone who types the address
     * may ask (32 bytes; a refusal other than 429 gives bytes the server never issued).
     */
    suspend fun loginNonce(c: HttpClient, email: String, ip: String): ByteArray =
        ProofKit.nonceOf(c.call(HttpMethod.Post, "/api/v1/auth/prelogin", "{\"email\":\"$email\"}", ip = ip))

    /**
     * [signIn], but the proof is made over the given [nonce] (taken earlier, or never issued) instead of a nonce
     * fetched just now: the body's `authKey` is taken out, the sign-in key derived from it signs purpose `login`, the
     * server's origin, the normalised address and the exact bytes sent.
     */
    suspend fun signInOverNonce(c: HttpClient, s: Services, body: String, nonce: ByteArray, ip: String): HttpResponse {
        val (key, sent) = ProofKit.strip(body, "authKey")
        val email = ProofKit.emailOf(sent)
        val proof = AuthProof.sign(
            TestKit.crypto, ProofKit.keysOf(key).privateKey, AuthProof.LOGIN, s.config.canonicalOrigin,
            Grammar.emailNorm(email) ?: email, nonce, sent.encodeToByteArray(),
        )
        return c.call(HttpMethod.Post, "/api/v1/auth/login", sent, ip = ip) { header(AuthProof.HEADER, proof) }
    }
}
