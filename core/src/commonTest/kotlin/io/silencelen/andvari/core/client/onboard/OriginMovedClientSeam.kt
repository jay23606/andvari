package io.silencelen.andvari.core.client.onboard

import io.ktor.http.Headers

/**
 * THE ONE PLACE where these tests of the sign-in after a server's move name what the fix adds to the client.
 *
 * Every right-hand side below is a PLACEHOLDER chosen before the code exists; each compiles today, so the set is red by
 * behaviour. Whoever aligns this file changes right-hand sides only. What each entry must MEAN is written above it; a
 * real API that cannot keep that meaning is a question for a written security review, not an edit to a test.
 */
object OriginMovedClientSeam {
    /** The status of the server's one answer to a proof signed for an origin that is not its canonical origin. PLACEHOLDER: 421. */
    const val MOVED_STATUS: Int = 421

    /** The `error` code of that answer. PLACEHOLDER: `origin_moved`. */
    const val MOVED_CODE: String = "origin_moved"

    /**
     * The origin a request names as the one its `X-Andvari-Proof` was signed for, read from the request as the transport
     * sent it; null when it names none.
     *
     * PLACEHOLDER: the request header `X-Andvari-Origin`.
     */
    fun declaredOrigin(headers: Headers): String? = headers["X-Andvari-Origin"]

    /**
     * The sign-in's answer when the server said `origin_moved` AND the instance card chain, fetched and verified from the
     * pinned card (signatures back to the pinned operator key), names another origin: the move this device may follow,
     * which the app offers as the one-tap "moved, signed by its operator" prompt ([io.silencelen.andvari.core.client.pin.InstanceTrust.followMove]).
     * The sign-in itself moves nothing.
     *
     * PLACEHOLDER: `SignIn.Refused` with the code `server_moved`.
     */
    fun moveToFollow(r: SignIn): Boolean = r is SignIn.ServerMoved && r.move?.storeBuildMustUpdate == false

    /**
     * The sign-in's answer when the server said `origin_moved` and no verified card names another origin (the chain
     * still names this one, it does not verify, is empty, or could not be fetched): the "server has moved" stop. Nothing
     * else is sent and nothing moves. The words come later.
     *
     * PLACEHOLDER: `SignIn.Refused` with the code `server_moved_unproven`.
     */
    fun moveNotProven(r: SignIn): Boolean = r is SignIn.ServerMoved && r.move == null
}
