package io.silencelen.andvari.cli

import java.io.File

/*
 * THE SEAM OF THE IDENTITY STEP COMMAND'S TESTS: the one file of `AccountIdentityStepTest` that names what the change adds
 * to the command line (spec 01 section 5.7.1: `andvari-cli account identity-step`, the one command that makes and sends
 * the operator account's identity step, on a device whose pinned card names the account as operator).
 *
 * Every entry marked PLACEHOLDER is a guess at a name or a line the change adds. Whoever builds it replaces the
 * RIGHT-HAND SIDE of a placeholder with the real value or call and changes nothing else, in this file or any other. Each
 * entry says what it must MEAN; a real command that cannot keep that meaning is a question for a written security
 * review, not an edit. Entries marked SPEC are named by the specification and are not guesses.
 *
 * The lines a person reads are worded later: each line entry holds a placeholder until then, and only this file changes
 * when they are worded. A test never holds a line of its own.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here filters, retries, trims or repairs anything.
 */
internal object AccountIdentityStepSeam {

    /**
     * PLACEHOLDER. The arguments that run the identity step for the account of [email] on the device of the home a test
     * runs it in, the master password coming from the environment as for every command.
     */
    fun command(email: String): Array<String> = arrayOf("account", "identity-step", "--email", email)

    /** PLACEHOLDER. The method of the route that stores an account's identity step (the server tests name the same route). */
    const val METHOD: String = "PUT"

    /** PLACEHOLDER. The path of that route. Today no such route exists: every request to it is answered 404. */
    const val PATH: String = "/api/v1/account/identity-step"

    /** PLACEHOLDER. The JSON body that carries one step frame, [stepB64] (base64url of the whole frame, as every frame). */
    fun body(stepB64: String): String = """{"step":"$stepB64"}"""

    /** PLACEHOLDER. The status of an answer that stored the step. */
    const val STORED: Int = 200

    /** SPEC. The JSON name under which the account keys carry the stored step (`AccountKeys.identityStep`). */
    const val SERVED_FIELD: String = "identityStep"

    /**
     * PLACEHOLDER. The step hash the home [home] keeps for the account [userId] at [origin], beside the account's identity
     * record: lowercase hex SHA-256 of the whole step frame the device accepted, or null when it keeps none. Read from the
     * home as a test reads it, never through a command.
     */
    fun keptStepHash(home: File, origin: String, userId: String): String? =
        CliRun.home(home).deviceState().get("cli.identity-step|$origin|$userId")

    /** PLACEHOLDER. What the command says when it stored the account's step and then opened the account with it. */
    fun taken(email: String): String = identityStepTaken(email)

    /**
     * PLACEHOLDER. What the command says when a step was already stored for the account (served before it sent one, or
     * its own answered `409 step_taken`), so it took none and opened the account with the stored one.
     */
    fun alreadyTaken(email: String): String = identityStepAlreadyTaken(email)

    /** PLACEHOLDER. What the command says for an account whose genesis is version 3: no step is needed, nothing was sent. */
    fun notNeeded(email: String): String = identityStepNotNeeded(email)

    /**
     * PLACEHOLDER. What the command says when the operator account does not open at the genesis checks (the identity
     * fault), given the verdict (spec 01 section 5.7.2), nothing sent. A member is never told it: see [member].
     */
    fun fault(verdict: String): String = identityStepFault(verdict)

    /**
     * PLACEHOLDER. What the command says to a member, the account [email] that no card this device holds names as the
     * operator, whatever its genesis version: the command is only for the server's operator account, and nothing was
     * sent. It is the member's own line, never the identity fault's.
     */
    fun member(email: String): String = IDENTITY_STEP_NOT_OPERATOR
}
