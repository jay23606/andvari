package io.silencelen.andvari.server

/**
 * THE ONE PLACE where these tests of the device-link approval on a fresh password proof (spec 03 row 65 as a †
 * route) name what the change may name differently, and the few server internals they read.
 *
 * Nothing here is a new API: the set compiles on today's server. Whoever aligns this file changes right-hand sides
 * only, and only to keep the meaning written above each entry. A real API that cannot keep that meaning goes back for
 * a written security review, not into an edited test.
 */
object LinkApproveSeam {
    /**
     * The approval's body (row 65, spec 03 §16.6), exactly as the route takes it. The proof travels in the
     * `X-Andvari-Proof` header and adds nothing to the body, as on every other † route.
     */
    fun approveBody(outer: String, inner: String, approveMac: String): String =
        "{\"outer\":\"$outer\",\"inner\":\"$inner\",\"approveMac\":\"$approveMac\"}"

    /**
     * The audit type a refused approval proof is recorded under: one row per refused proof that reached the check,
     * for the session's account. PLACEHOLDER: `"reauth_fail"`, the type of every † route that names none of its own
     * (`proofBody()` with its defaults). If the route names its own type, put it here.
     */
    const val APPROVE_PROOF_FAIL_AUDIT: String = "reauth_fail"

    /** The audit type of a done approval: today's `device_link_approve`, written once per approval. */
    const val APPROVE_AUDIT: String = "device_link_approve"

    /** The audit type the proofs' back-off writes while it refuses (once per device per period): today's `reauth_wait`. */
    const val PROOF_WAIT_AUDIT: String = "reauth_wait"

    /** Process-wide count of proof verifies, refused ones included (one per proof that reaches the check). */
    fun proofVerifies(): Long = ProofVerify.calls.get()

    /** Process-wide count of Argon2 runs. No proof check may add to it. */
    fun argon2Runs(): Long = ServerCrypto.argon2Calls.get()

    /** When the proofs' back-off of [deviceId] lapses (0: it holds nothing). Per device, shared by every † route. */
    fun proofLockedUntil(s: Services, deviceId: String): Long = s.proofBackoff.lockedUntil(s.deviceCounterKey(deviceId))

    /** When the sign-in's back-off on the address [email] lapses (0: none). Armed only by sign-ins and pickups. */
    fun addressLockedUntil(s: Services, email: String): Long = s.loginBackoff.lockedUntil(email)

    /** When the two-step codes' back-off of [deviceId] lapses (0: none). */
    fun codeLockedUntil(s: Services, deviceId: String): Long = s.codeBackoff.lockedUntil(s.deviceCounterKey(deviceId))
}
