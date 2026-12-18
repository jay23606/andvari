package io.silencelen.andvari.app.passkey

import io.silencelen.andvari.core.app.FillRequester

/**
 * What a passkey window's unlock passes as the requester of the unlock's one fill: none. A passkey sign-in is not a
 * fill, so a passkey unlock grants no fill, and every pick after it asks.
 */
internal val PASSKEY_UNLOCK_GRANTS_NO_FILL: FillRequester? = null
