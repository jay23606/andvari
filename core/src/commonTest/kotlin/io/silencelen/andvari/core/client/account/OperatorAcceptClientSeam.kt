package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.client.onboard.PasswordKeys
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.client.pin.InstanceTrust
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.PreloginRequest
import io.silencelen.andvari.core.model.wire.PreloginResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute

/*
 * THE SEAM OF THE OPERATOR ACCEPTANCE TESTS ON THE CLIENT: the one file of these tests that names an API before it
 * exists (spec 01 section 5.8: the incoming account makes its 0x0D acceptance on its own device, from the head it
 * verified forward from its pin; spec 03 section 17.2: the operator's handover card is sent with that acceptance).
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must MEAN;
 * a real API that cannot keep that meaning is a question for a written security review, not an edit. Entries marked SPEC
 * are named by the specification and are not guesses.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here copies, re-derives, trims or re-checks a key or a frame before it reaches the product or the test.
 */
internal object OperatorAcceptClientSeam {
    /** SPEC. The purpose code of an operator acceptance (spec 01 section 5.1). */
    const val PURPOSE: Int = 0x0D

    /** SPEC. The statement's `purpose` literal. */
    const val LITERAL: String = "operator-accept"

    /** SPEC. The template version. */
    const val VERSION: Int = 3

    /** SPEC. The version-3 template's keys, in their order (spec 01 section 5.1, the version-3 operator-accept template). */
    val TEMPLATE_KEYS: List<String> = listOf("v", "purpose", "instanceId", "seq", "prev", "operator", "operatorSignKey", "issuedAt", "expiresAt")

    /** SPEC. The longest window: `expiresAt - issuedAt` at most 7 days, in milliseconds. */
    const val WINDOW_MAX_MS: Long = 604_800_000L

    /** SPEC. The name of the acceptance in the body of `PUT /instance/card` (spec 03 section 17.2). */
    const val ACCEPT_FIELD: String = "accept"

    /**
     * PLACEHOLDER. The accept step in the shared engine, run on the incoming account's own device: it refreshes [trust]
     * for [origin] (the served chain verified forward from this device's pin) and, only when that refresh is ok, makes
     * the 0x0D frame for the card after the verified head, signed with [account]'s own Ed25519 key, at the time [clock]
     * gives. Returns the whole frame, or null when the step made nothing (any refresh that is not ok, or any refusal of
     * the step's own).
     */
    suspend fun makeAcceptance(crypto: CryptoProvider, account: OpenedAccount, trust: InstanceTrust, origin: String, clock: () -> Long): ByteArray? =
        (OperatorAcceptStep.make(crypto, account, trust, origin, clock) as? OperatorAcceptResult.Made)?.frame

    /**
     * PLACEHOLDER. The operator's hand-over call (today `WireOperatorCards.handOver`), handed the incoming account's
     * acceptance [accept] (the whole 0x0D frame as it was passed on) beside what it takes today.
     */
    suspend fun handOver(
        cards: WireOperatorCards, operatorUserId: String, operatorSignKey: String, identityPub: String?, accept: ByteArray, password: CharArray,
    ): CardChangeResult = cards.handOver(operatorUserId, operatorSignKey, identityPub, accept, password)

    /**
     * PLACEHOLDER. True when [result] is the hand-over call's own refusal of the acceptance, made on this device before
     * anything was sent (the acceptance does not name the card the call is about to sign). Never a server's answer.
     */
    fun refusedAcceptHere(result: CardChangeResult): Boolean = result == CardChangeResult.Invalid(WireOperatorCards.BAD_ACCEPT)

    /**
     * PLACEHOLDER (it follows the signing sign-in, not this change). The operator's one re-authentication path, built as
     * the existing card tests build it at this revision: the password proven against [server]'s prelogin for
     * [email]. Where the signing sign-in is merged, the right-hand side becomes the existing card tests' form there
     * (`proveCurrentAuthKey` through `TestReauthKeys.served(server, crypto, emailNorm, { instance.account(emailNorm).userId },
     * password)`), and nothing else.
     */
    fun operatorReauth(crypto: CryptoProvider, server: WireClient, instance: FakeInstance, trust: CardTrust, email: String): Reauth =
        Reauth(object : ReauthSession {
            override val origin = instance.origin
            override val emailNorm = email
            override suspend fun deriveCurrentAuthKey(password: CharArray): String? {
                val p = (server.call(WireRoute.PRELOGIN, bodyJson = WireJson.json.encodeToString(PreloginRequest.serializer(), PreloginRequest(emailNorm)),
                    decode = { WireJson.json.decodeFromString(PreloginResponse.serializer(), it) }) as WireResult.Ok).value
                val k = PasswordKeys.derive(crypto, password.copyOf(), Bytes.fromB64(p.kdfSalt), p.kdfParams, served = true) ?: return null
                return k.authKeyB64.also { k.wipe() }
            }
        }) { trust.gatePins() }
}

/**
 * PLACEHOLDER (a class; it follows the signing sign-in, not this change). Records the raw body of every card and rotation
 * upload on its way to [inner], and forwards every call unchanged. Where the signing sign-in is merged and `WireClient`
 * has `callProved`, this class gains the same override for it: record the body exactly as here, then forward the call
 * with its proof unchanged (`inner.callProved(route, pathParams, query, bodyJson, proof, authenticated, decode)`).
 * Nothing else is added or changed.
 */
internal class CardPutSpy(private val inner: WireClient) : WireClient {
    override val origin: String get() = inner.origin
    override val stopped: Boolean get() = inner.stopped
    val cardPuts = ArrayList<String>()
    val rotationPuts = ArrayList<String>()

    override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
        if (route == WireRoute.INSTANCE_CARD_PUT) cardPuts += bodyJson ?: ""
        if (route == WireRoute.INSTANCE_ROTATION_PUT) rotationPuts += bodyJson ?: ""
        return inner.call(route, pathParams, query, bodyJson, authenticated, decode)
    }
}
