package io.silencelen.andvari.server

import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header

/**
 * THE ONE PLACE where these tests of a proof signed for a server's old address name what the fix adds and the few server
 * internals they read. Every test goes through this object.
 *
 * Two names here are PLACEHOLDERS chosen before the code exists: [MOVED_STATUS] with [MOVED_CODE] (the one answer), and
 * [declare] (how a request names the origin its proof was signed for). Everything else is an existing API, so the set
 * compiles on today's server and is red by behaviour, not by compilation.
 *
 * Whoever aligns this file changes right-hand sides only. What each entry must MEAN is written above it; a real API that
 * cannot keep that meaning is a question for a written security review, not an edit to a test.
 */
object OriginMovedSeam {
    /**
     * The status of the one answer to a proof signed for an origin that is not the server's canonical origin.
     *
     * PLACEHOLDER: 421 (Misdirected Request).
     */
    const val MOVED_STATUS: Int = 421

    /**
     * The `error` code of that answer, in the usual error envelope.
     *
     * PLACEHOLDER: `origin_moved`.
     */
    const val MOVED_CODE: String = "origin_moved"

    /**
     * Makes [b] name [origin] as the origin its `X-Andvari-Proof` was signed for: the exact string the client put in the
     * proof's message M, which the server compares byte for byte with `ANDVARI_CANONICAL_ORIGIN` before it looks at
     * anything else. A request that names nothing is checked as today.
     *
     * PLACEHOLDER: the request header `X-Andvari-Origin: <origin>`.
     */
    fun declare(b: HttpRequestBuilder, origin: String) {
        b.header("X-Andvari-Origin", origin)
    }

    /** Ed25519 verifies the proof check has run in this process so far, refused ones included (process-wide). */
    fun proofVerifies(): Long = ProofVerify.calls.get()

    /** Argon2 runs of the server in this process so far (process-wide). */
    fun argon2Runs(): Long = ServerCrypto.argon2Calls.get()

    /** How many sign-in and challenge nonces [s]'s in-memory store holds now. */
    fun liveNonces(s: Services): Int = s.proofNonces.size()

    /** When the ADDRESS back-off's lock on [email] lapses (0: none). The back-off keyed on the typed address. */
    fun addressLockedUntil(s: Services, email: String): Long = s.loginBackoff.lockedUntil(email)

    /** When the known-device counter of [deviceId] (a sign-in that proved that device) lapses (0: none). */
    fun knownDeviceLockedUntil(s: Services, deviceId: String): Long = s.knownDeviceBackoff.lockedUntil(s.deviceCounterKey(deviceId))

    /** When the counter of the pickups of links that the device [deviceId] approved lapses (0: none). */
    fun approverLockedUntil(s: Services, deviceId: String): Long = s.knownDeviceBackoff.lockedUntil(s.linkApproverKey(deviceId))

    /** When the password proofs' own back-off of the session device [deviceId] lapses (0: none). */
    fun proofLockedUntil(s: Services, deviceId: String): Long = s.proofBackoff.lockedUntil(s.deviceCounterKey(deviceId))

    /**
     * The tail of a kit commit body after its ticket (row 33): a new sign-in key from the test's [newKey] text, the KDF, the
     * wrap, a new kit from [newKit] and a device, each public key beside its test text, as the commit takes them today.
     */
    fun kitResetTail(newKey: String, newKit: String): String = KitBodies.resetTail(newKey, newKit)

    /**
     * The session routes that take a password proof (the † rows and row 14), each with a body that passes the route's own
     * checks once a right proof lets it through. The list and bodies are the ones the existing sweep of every such route
     * sends; when a route is added, removed or its body changes, this list follows that sweep.
     */
    fun reauthRoutes(op: OriginMovedKit.Who, me: OriginMovedKit.Who, target: String, otherDevice: String, requestId: String, policy: String): List<OriginMovedKit.Step> {
        val post = io.ktor.http.HttpMethod.Post
        val put = io.ktor.http.HttpMethod.Put
        return listOf(
            OriginMovedKit.Step("row 74", post, "/api/v1/admin/accounts/$target/disable", "{\"reason\":\"abuse\"}", op),
            OriginMovedKit.Step("row 75", post, "/api/v1/admin/accounts/$target/enable", null, op),
            OriginMovedKit.Step("row 76", post, "/api/v1/admin/accounts/$target/delete", "{}", op),
            OriginMovedKit.Step("row 79", put, "/api/v1/admin/accounts/$target/quota", "{\"accountBytes\":null,\"items\":null,\"ownedSharedVaults\":null,\"openLinks\":null}", op),
            OriginMovedKit.Step("row 81", put, "/api/v1/admin/policy", policy, op),
            OriginMovedKit.Step("row 85", post, "/api/v1/admin/accounts/$target/escrow", null, op),
            OriginMovedKit.Step("row 86", post, "/api/v1/admin/recovery-requests/$requestId/fulfil", "{\"sealed\":\"AAAA\"}", op),
            OriginMovedKit.Step("row 3", put, "/api/v1/instance/card", "{\"card\":\"AAAA\"}", op),
            OriginMovedKit.Step("row 4", put, "/api/v1/instance/rotation", "{\"statement\":\"AAAA\"}", op),
            OriginMovedKit.Step("row 21", put, "/api/v1/account/password", ProofKit.withPubs("{\"newAuthKey\":\"AAAA\",\"newKdfSalt\":\"AAAA\",\"newKdfParams\":{},\"newWrappedUvk\":\"AAAA\"}"), me),
            OriginMovedKit.Step("row 22", put, "/api/v1/account/recovery", "{\"posture\":\"private\",\"accountState\":{\"sealedState\":\"AAAA\",\"baseSeq\":0}}", me),
            OriginMovedKit.Step("row 34", put, "/api/v1/recovery/self-setup", "{}", me),
            OriginMovedKit.Step("row 27", post, "/api/v1/account/devices/$otherDevice/revoke", null, me),
            OriginMovedKit.Step("row 28", put, "/api/v1/account/require-link", "{\"enabled\":false}", me),
            OriginMovedKit.Step("row 14", post, "/api/v1/account/totp/setup", "{}", me),
            OriginMovedKit.Step("row 16", post, "/api/v1/account/totp/disable", "{\"code\":\"000000\"}", me),
            OriginMovedKit.Step("row 31", post, "/api/v1/account/delete", "{\"confirmEmail\":\"${me.acct.email}\",\"leaves\":[]}", me),
            // Device-link approval: a re-authenticated route since the proof was added to it. The link id does not exist,
            // so a right proof reaches the route's own refusal; the moved answer must come before either.
            OriginMovedKit.Step("row 65", post, "/api/v1/device-links/${SigninKit.b64(SigninKit.random(16))}/approve", "{\"outer\":\"QUFBQUFB\",\"inner\":\"SU5ORVJJ\",\"approveMac\":\"${SigninKit.b64(SigninKit.random(32))}\"}", me),
        )
    }
}
