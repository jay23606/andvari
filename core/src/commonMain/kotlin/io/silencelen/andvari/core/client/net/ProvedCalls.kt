package io.silencelen.andvari.core.client.net

import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.ChallengeRequest
import io.silencelen.andvari.core.model.wire.ChallengeResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute

/**
 * The client side of the signed proofs of spec 03 §2.1: the engine derives and signs; only the server verifies. Each
 * function serialises nothing itself: it signs the exact bytes of the body string it is given and sends that string.
 */
object ProvedCalls {
    /** [WireResult.Refused]'s code (status 0) when a served nonce is not 32 bytes of base64: nothing was signed or sent. */
    const val BAD_NONCE = "bad_nonce"

    /** The route's path as both sides build a purpose from it: its template with [pathParams] as they are sent. */
    fun path(route: WireRoute, pathParams: Map<String, String>): String {
        var p = route.path
        for ((k, v) in pathParams) p = p.replace("{$k}", v)
        return p
    }

    /** The 32 bytes of a served nonce, or null when it is not one. */
    fun nonceOf(b64: String?): ByteArray? = b64?.let { Bytes.fromB64Canonical(it) }?.takeIf { it.size == AuthProof.NONCE_BYTES }

    private fun badNonce(): WireResult.Refused = WireResult.Refused(0, WireError(BAD_NONCE, "the served nonce is not 32 bytes"))

    /**
     * A `†` route (or row 14) on a proof: a row-94 nonce for this route's `reauth|<METHOD>|<path>` purpose, then the
     * proof by [signSecret] over [bodyJson] with the session's [userId] as subject, then the request. A refusal of the
     * nonce is the answer as it came; nothing is signed for it.
     */
    suspend fun <T> reauth(
        client: WireClient,
        crypto: CryptoProvider,
        signSecret: ByteArray,
        userId: String,
        route: WireRoute,
        pathParams: Map<String, String> = emptyMap(),
        bodyJson: String?,
        decode: (String) -> T,
    ): WireResult<T> = proved(client, crypto, signSecret, userId, route, pathParams, bodyJson, { true }, nonceUnansweredNeverLeft = false, decode)

    /** [WireResult.Refused]'s code (status 0) when [reauthIf]'s [ready] said no once the nonce came: nothing was signed or sent. */
    const val NOT_SENT = "not_sent"

    /** [r] is [reauthIf]'s answer for a request it did not send. */
    fun notSent(r: WireResult<*>): Boolean = r is WireResult.Refused && r.status == 0 && r.code == NOT_SENT

    /**
     * [reauth], with [ready] asked once more after the nonce came back and right before the request is signed and sent:
     * the nonce's round trip is a wait, in which the caller's reason to send may go. False signs and sends nothing, and
     * the answer is [NOT_SENT] (status 0). A nonce that got no answer is answered as no answer that never left
     * ([WireResult.NoAnswer.neverLeft]): the request itself was not sent, so nothing of it was made.
     */
    suspend fun <T> reauthIf(
        client: WireClient,
        crypto: CryptoProvider,
        signSecret: ByteArray,
        userId: String,
        route: WireRoute,
        pathParams: Map<String, String>,
        bodyJson: String?,
        ready: () -> Boolean,
        decode: (String) -> T,
    ): WireResult<T> = proved(client, crypto, signSecret, userId, route, pathParams, bodyJson, ready, nonceUnansweredNeverLeft = true, decode)

    /**
     * [reauth] and [reauthIf]: [nonceUnansweredNeverLeft] answers a nonce that got no answer as never left; otherwise it
     * is the nonce's answer as it came.
     */
    private suspend fun <T> proved(
        client: WireClient,
        crypto: CryptoProvider,
        signSecret: ByteArray,
        userId: String,
        route: WireRoute,
        pathParams: Map<String, String>,
        bodyJson: String?,
        ready: () -> Boolean,
        nonceUnansweredNeverLeft: Boolean,
        decode: (String) -> T,
    ): WireResult<T> {
        val purpose = AuthProof.reauthPurpose(route.method, path(route, pathParams))
        val challenge = client.call(
            WireRoute.ACCOUNT_CHALLENGE,
            bodyJson = WireJson.json.encodeToString(ChallengeRequest.serializer(), ChallengeRequest(purpose)),
            decode = { WireJson.json.decodeFromString(ChallengeResponse.serializer(), it) },
        )
        val nonce = when (challenge) {
            is WireResult.Ok -> nonceOf(challenge.value.nonce) ?: return badNonce()
            is WireResult.Refused -> return challenge
            is WireResult.NoAnswer ->
                return if (nonceUnansweredNeverLeft) WireResult.NoAnswer(challenge.kind, true, challenge.heldForCard) else challenge
        }
        if (!ready()) return WireResult.Refused(0, WireError(NOT_SENT, "the request was no longer wanted"))
        val proof = AuthProof.sign(crypto, signSecret, purpose, client.origin, userId, nonce, bodyJson?.encodeToByteArray() ?: ByteArray(0))
        return client.callProved(route, pathParams, null, bodyJson, proof, decode = decode)
    }

    /**
     * A pre-session route on a proof whose nonce the caller already holds (a prelogin's, or a ticket's): [purpose] and
     * [subject] (`emailNorm`) as spec 03 §2.1 names them for that route.
     */
    suspend fun <T> withNonce(
        client: WireClient,
        crypto: CryptoProvider,
        signSecret: ByteArray,
        purpose: String,
        subject: String,
        nonce: ByteArray,
        route: WireRoute,
        pathParams: Map<String, String> = emptyMap(),
        bodyJson: String?,
        decode: (String) -> T,
    ): WireResult<T> {
        if (nonce.size != AuthProof.NONCE_BYTES) return badNonce()
        val proof = AuthProof.sign(crypto, signSecret, purpose, client.origin, subject, nonce, bodyJson?.encodeToByteArray() ?: ByteArray(0))
        return client.callProved(route, pathParams, null, bodyJson, proof, decode = decode)
    }
}
