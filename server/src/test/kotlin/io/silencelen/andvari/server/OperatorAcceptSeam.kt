package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod

/**
 * The one place where the server's operator acceptance tests meet names the change adds (spec 01 section 5.8: a
 * handover card is stored only with the incoming account's signed acceptance, purpose 0x0D; spec 03 section 17.2). The
 * tests in `OperatorAccept*Test.kt` and the support in `OperatorAcceptWorld.kt` call only what is here and the existing
 * test kit, so a server that stores the acceptance differently changes this file alone.
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds: replace its right-hand side with the real value or
 * call, and keep what its comment says it MEANS. Entries marked SPEC are named by the specification and are not guesses.
 *
 * Rules for this file: an entry hands a value over or makes one call; it never filters, retries or repairs anything.
 * Changing what an entry means needs a written security review.
 */
internal object OperatorAcceptSeam {
    /** SPEC. The purpose code of an operator acceptance (spec 01 section 5.1, the purpose table). */
    const val PURPOSE: Int = 0x0D

    /** SPEC. The statement's `purpose` literal. */
    const val LITERAL: String = "operator-accept"

    /** SPEC. The template version. */
    const val VERSION: Int = 3

    /** SPEC. The longest window an acceptance may name: `expiresAt - issuedAt` at most 7 days, in milliseconds. */
    const val WINDOW_MAX_MS: Long = 604_800_000L

    /** How far ahead of the server's clock an acceptance's issuedAt may be (clock skew). */
    const val SKEW_MS: Long = 300_000L

    /** SPEC. The route that stores a card (spec 03 section 17.2), unchanged by the change. */
    const val PATH: String = "/api/v1/instance/card"

    /** SPEC. The body's name for the acceptance frame (spec 03 section 17.2: `{card, currentAuthKey, accept?}`). */
    const val ACCEPT_FIELD: String = "accept"

    /**
     * SPEC. The body of `PUT /instance/card`: the card, the password proof and, when [acceptB64] is not null, the
     * acceptance (unpadded base64url of the whole frame). With [acceptB64] null the key is absent, not null.
     */
    fun body(cardB64: String, currentAuthKey: String, acceptB64: String?): String =
        if (acceptB64 == null) {
            """{"card":"$cardB64","currentAuthKey":"$currentAuthKey"}"""
        } else {
            """{"card":"$cardB64","currentAuthKey":"$currentAuthKey","$ACCEPT_FIELD":"$acceptB64"}"""
        }

    /**
     * PLACEHOLDER. Sends [body] (made by [body] above) to `PUT /instance/card` on [token]'s session, as one call. Today
     * the password proof travels in the body. Where the signing sign-in is merged (the proof in its header, the body's
     * `currentAuthKey` taken out and signed), this entry becomes
     * `c.proved(HttpMethod.Put, PATH, body, token, s = s)`, and nothing else.
     */
    suspend fun send(c: HttpClient, s: Services, token: String, body: String): HttpResponse =
        c.proved(HttpMethod.Put, PATH, body, token, s = s)

    /** SPEC. The refusal of a request whose acceptance is missing, malformed or not good for this card. */
    const val BAD_ACCEPT: String = "bad_accept"
    const val BAD_ACCEPT_STATUS: Int = 400

    /** SPEC. The existing refusal of a handover target that may not be the operator; checked before the acceptance. */
    const val TARGET_INVALID: String = "handover_target_invalid"
    const val TARGET_INVALID_STATUS: Int = 409

    /** SPEC. The audit kind of every stored card, a handover included. */
    const val AUDIT_TYPE: String = "instance_card_update"

    /** SPEC. The audit meta of a stored handover (spec 03 section 17.2, "Telling the new operator"). */
    fun handoverMeta(seq: Long, fromUserId: String, toUserId: String): String = "seq=$seq handover from=$fromUserId to=$toUserId"

    /** SPEC. The audit meta of any other stored card, as today. */
    fun cardMeta(seq: Long): String = "seq=$seq"

    /** SPEC. The template of the mail the new operator is sent at once. */
    const val MAIL_TEMPLATE: String = "operator_handover"

    /**
     * PLACEHOLDER. The acceptance the server keeps with the stored card at [seq], as the base64url text it was sent as,
     * or null when it keeps none for that card. The specification says the acceptance "is stored with the card" and is
     * not served; where it is kept is the builder's (a column of `instance_cards` is the guess here). Whatever the real
     * storage, this entry reads it back for the card at [seq] and nothing else.
     */
    fun storedAccept(s: Services, seq: Long): String? =
        s.db.read { db -> db.queryOne("SELECT acceptFrame FROM instance_card_accepts WHERE seq=?", seq) { it.getString(1) } }
}
