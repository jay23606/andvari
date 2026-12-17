package io.silencelen.andvari.cli

import io.silencelen.andvari.server.Services

/**
 * The seam of [OldCliStateReleaseDayTest]: only what the operator account's identity step (spec 01 §5.7) names once it
 * is built. Each entry is one call, and its comment says what it MEANS. Today every right-hand side is a PLACEHOLDER
 * (no step exists yet); whoever builds the step replaces a right-hand side with one call that keeps that meaning,
 * and changes nothing else in these files.
 *
 * The command line `account identity-step` is fixed and is not an entry here.
 */
object OldCliStateSeam {
    /**
     * How many identity steps the server stores for the account [userId]: 0 or 1 (a stored step is never replaced).
     * PLACEHOLDER: the server keeps no step yet.
     */
    fun storedSteps(s: Services, userId: String): Int = s.db.read { c -> io.silencelen.andvari.server.storedStepCount(c, userId) }

    /**
     * The identity step the server stores for the account [userId], exactly as it stores and serves it (the whole step
     * frame in canonical unpadded base64url), or null when it stores none.
     * PLACEHOLDER: none.
     */
    fun storedStep(s: Services, userId: String): String? = s.db.read { c -> io.silencelen.andvari.server.storedStep(c, userId) }

    /**
     * The keys of the records in which the command line keeps, for the account [userId] at [origin], the hash of the step
     * it accepted and the operator pair it checked: the step's own records on this computer, kept beside the account's
     * self-identity record in the device state.
     * PLACEHOLDER: none.
     */
    fun keptStepRecords(origin: String, userId: String): Set<String> = Host.keptStepRecords(origin, userId)

    /**
     * The step hash the command line keeps for the account [userId] at [origin] (lowercase hex of SHA-256 over the whole
     * step frame), read from this computer's records: [deviceState] (the device state file) and [secureStore] (the opened
     * secure store). Null when it keeps none.
     * PLACEHOLDER: none.
     */
    fun keptStepHash(deviceState: Map<String, String>, secureStore: Map<String, String>, origin: String, userId: String): String? = Host.keptStepHashIn(deviceState, origin, userId)
}
