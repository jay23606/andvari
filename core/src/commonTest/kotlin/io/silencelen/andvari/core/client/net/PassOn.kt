package io.silencelen.andvari.core.client.net

import io.silencelen.andvari.core.model.wire.WireRoute

/**
 * Hands one request on to [this] client as a test's wrapper received it: through [WireClient.call] when it came
 * without a proof, through [WireClient.callProved] with the same [proof] when it came with one. A wrapper whose
 * `call` and `callProved` both run its own route logic and then hand on with this sends the proof exactly as the
 * product made it, never drops it and never adds one.
 */
suspend fun <T> WireClient.passOn(
    route: WireRoute,
    pathParams: Map<String, String>,
    query: String?,
    bodyJson: String?,
    proof: String?,
    authenticated: Boolean,
    decode: (String) -> T,
): WireResult<T> =
    if (proof == null) call(route, pathParams, query, bodyJson, authenticated, decode)
    else callProved(route, pathParams, query, bodyJson, proof, authenticated, decode)
