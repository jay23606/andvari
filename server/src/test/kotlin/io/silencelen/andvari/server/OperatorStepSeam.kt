package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod

/**
 * The one place where the server's identity step tests meet names the change adds (spec 01 section 5.7: the operator
 * account's one step to the fingerprint over both keys, stored by the server and served with the account keys). The
 * tests in `OperatorStep*Test.kt` and the support in `OperatorStepWorld.kt` call only what is here and the existing test
 * kit, so a server that names its route differently changes this file alone.
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds: replace its right-hand side with the real value or
 * call, and keep what its comment says it MEANS. Entries marked SPEC are named by the specification and are not guesses.
 *
 * Rules for this file: an entry hands a value over or makes one call; it never filters, retries or repairs anything.
 * Changing what an entry means needs a written security review.
 */
internal object OperatorStepSeam {
    /**
     * PLACEHOLDER. The method of the route that stores an account's identity step. The specification names the route's
     * refusals but no path yet (spec 01 section 5.7, section 6.9 item 8).
     */
    val method: HttpMethod = HttpMethod.Put

    /** PLACEHOLDER. The path of that route. Today no such route exists: every request to it is answered 404. */
    const val PATH: String = "/api/v1/account/identity-step"

    /** PLACEHOLDER. The JSON body that carries one step frame, [stepB64] (base64url of the whole frame, as every frame). */
    fun body(stepB64: String): String = """{"step":"$stepB64"}"""

    /**
     * PLACEHOLDER. Sends [stepB64] on [me]'s session. If the route turns out to need a fresh proof (a re-authenticated
     * route), this entry becomes `c.proved(method, PATH, <body naming currentAuthKey>, me.token)`, and nothing else.
     */
    suspend fun send(c: HttpClient, me: Me, stepB64: String): HttpResponse = c.call(method, PATH, body(stepB64), me.token)

    /** PLACEHOLDER. The status of an answer that stored the step. */
    const val STORED: Int = 200

    /** SPEC. The refusal of a step sent by an account that no card of the chain names as `operator`. */
    const val NOT_OPERATOR: String = "not_operator"
    const val NOT_OPERATOR_STATUS: Int = 403

    /** SPEC. The refusal of any step once the account's chain holds one. */
    const val STEP_TAKEN: String = "step_taken"
    const val STEP_TAKEN_STATUS: Int = 409

    /** SPEC. The refusal of a step that is not a good step of this account. */
    const val BAD_STEP: String = "bad_step"
    const val BAD_STEP_STATUS: Int = 400

    /** SPEC. The JSON name under which the account keys carry the stored step (`AccountKeys.identityStep`). */
    const val SERVED_FIELD: String = "identityStep"
}
