package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.AccountKeys
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireErrors

/**
 * The two requests of the identity step's road (spec 01 §5.7.1), on the session its sign-in just opened, which no
 * session layer holds yet: the one host that takes the step (the command line) sends them with that session's
 * [accessToken]. What the road came to is left in [done] and [refused].
 */
interface IdentityStepRoute {
    /** `PUT /account/identity-step` with [stepB64] (spec 03 §3); its answer. */
    suspend fun put(accessToken: String, stepB64: String): WireResult<Unit>

    /** `GET /account/keys`; its answer. */
    suspend fun keys(accessToken: String): WireResult<AccountKeys>

    /** Set by the road: what it did before the account opened. */
    var done: IdentityStepDone?

    /** Set by the road when the step's route gave any answer but `200` or `409 step_taken`: that answer. */
    var refused: WireResult<Unit>?
}

/** What the identity step's road did before the account opened. */
enum class IdentityStepDone {
    /** Its own step was stored (`200`) and is the step the account opened with. */
    TAKEN,

    /** A step was already stored: served at the sign-in, or its own step was answered `409 step_taken`. */
    ALREADY_TAKEN,

    /** A version-3 genesis: no step is needed, and nothing was sent. */
    NOT_NEEDED,
}

/**
 * Spec 01 §5.7.1 steps 1 to 7, between the sign-in's answer and the open: the keys the account then opens with, or the
 * sign-in's answer that stops the road (the session is then ended where the sign-in ends any refused session).
 */
internal object IdentityStepRoad {
    sealed class Result {
        class Open(val keys: AccountKeys) : Result()
        class Stop(val answer: SignIn) : Result()
    }

    /** The answer of a refused step, as the sign-in's refusal: the route's own code where it gave one. */
    const val STEP_REFUSED = "step_refused"

    suspend fun take(
        crypto: CryptoProvider,
        resp: SessionResponse,
        uvk: ByteArray,
        pinnedInstanceId: String,
        knownIdentityPub: ByteArray?,
        pairs: List<Pair<String, ByteArray>>,
        route: IdentityStepRoute,
        now: Long,
    ): Result {
        val served = resp.accountKeys
        // Step 1: a served step is taken as served; the open checks it (§5.7.2).
        if (served.identityStep != null) {
            route.done = IdentityStepDone.ALREADY_TAKEN
            return Result.Open(served)
        }
        // Steps 2 to 4: made from a copy of the account key, which the open that follows still needs.
        val step = when (val m = AccountOpen.makeIdentityStep(crypto, resp.userId, uvk.copyOf(), served, pinnedInstanceId, knownIdentityPub, pairs, now)) {
            IdentityStepMade.NotNeeded -> {
                route.done = IdentityStepDone.NOT_NEEDED
                return Result.Open(served)
            }
            is IdentityStepMade.IdentityFault -> return Result.Stop(SignIn.IdentityFault(m.reason))
            is IdentityStepMade.Made -> Bytes.toB64(m.frame)
        }
        // Step 6: 200 stored; 409 step_taken a step is already stored; any other answer stops the road: a refusal as
        // [STEP_REFUSED], a server error or no answer as the step 7 read's (whether it was stored is then not known).
        val put = route.put(resp.accessToken, step)
        route.done = when {
            put is WireResult.Ok -> IdentityStepDone.TAKEN
            put is WireResult.Refused && put.status == 409 && put.code == WireErrors.STEP_TAKEN -> IdentityStepDone.ALREADY_TAKEN
            else -> {
                route.refused = put
                return Result.Stop(if (put is WireResult.Refused && put.status < 500) SignIn.Refused(STEP_REFUSED) else SignIn.Unreachable)
            }
        }
        // Step 7: the keys again, and the open with the step they serve.
        return when (val again = route.keys(resp.accessToken)) {
            is WireResult.Ok -> Result.Open(again.value)
            is WireResult.Refused -> Result.Stop(if (again.status >= 500) SignIn.Unreachable else SignIn.Refused(again.code, again.retryAfterSeconds))
            is WireResult.NoAnswer -> Result.Stop(SignIn.Unreachable)
        }
    }
}
