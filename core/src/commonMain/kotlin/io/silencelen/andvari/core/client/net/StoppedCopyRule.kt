package io.silencelen.andvari.core.client.net

import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/**
 * The [WireResult.Refused] code (status 0) of a request this device did not send because the copy of the account it
 * belongs to is stopped at a jump of its server's change counter ([StoppedCopyRule]). Nothing left the device.
 */
const val COPY_STOPPED = "copy_stopped"

/** True when this result is the stopped copy's refusal: nothing was sent. */
val WireResult<*>.copyStopped: Boolean get() = this is WireResult.Refused && status == 0 && code == COPY_STOPPED

/**
 * What a copy stopped at a jump of its server's change counter still sends that server:
 * the routes allowed by name, and nothing else, whatever a screen offers. A server that may have been put back from a
 * backup is asked nothing that would change the account or act on its word; the person can still read the copy, make a
 * backup file of it and sign out. The one exception by name is the Cancel of a request for the operator's help
 * ([CANCEL_OVER_STOP]).
 *
 * The list is one exhaustive table over every route, so that a new route does not compile until it is classed here.
 * It is a constant of the code: nothing a server serves and no setting a person changes reaches it.
 */
object StoppedCopyRule {
    /**
     * The Cancel of a request for the operator's help ([WireRoute.RECOVERY_REQUEST_VETO]) over a stopped copy. The
     * Cancel stays, as the one exception by name, on every device. Someone may be
     * asking the operator to reset this account, and only the account's own Cancel stops that; the alert's list is read
     * again after it on a route that is allowed anyway. Every other ask a stopped copy could make stays refused.
     */
    const val CANCEL_OVER_STOP = true

    /** True where [route] may leave a stopped copy, with the Cancel's switch as it ships. */
    fun allows(route: WireRoute): Boolean = allows(route, CANCEL_OVER_STOP)

    /** True where [route] may leave a stopped copy; [cancelOverStop]: the Cancel's switch. */
    fun allows(route: WireRoute, cancelOverStop: Boolean): Boolean = when (route) {
        // Without the keys a copy whose keys are kept at the server cannot be unlocked, and so cannot be read or backed up.
        WireRoute.ACCOUNT_KEYS -> true
        // The alert's warning that someone asked the operator to recover this account.
        WireRoute.ACCOUNT_RECOVERY_REQUESTS -> true
        // The session's tokens are renewed only at a 401 to a request that was itself allowed: a refused request never
        // leaves, so it never meets a 401.
        WireRoute.REFRESH -> true
        // The person's own sign-out, in every form.
        WireRoute.LOGOUT, WireRoute.END_SESSION -> true
        WireRoute.RECOVERY_REQUEST_VETO -> cancelOverStop

        WireRoute.CLIENT_POLICY, WireRoute.INSTANCE, WireRoute.INSTANCE_CARD_PUT, WireRoute.INSTANCE_ROTATION_PUT, WireRoute.RECOVERY_PUBKEY,
        WireRoute.SIGNUP_START, WireRoute.SIGNUP_VERIFY, WireRoute.REGISTER, WireRoute.PRELOGIN, WireRoute.LOGIN,
        WireRoute.ACCOUNT_CHALLENGE, WireRoute.AUTH_UPGRADE_VERIFY, WireRoute.AUTH_UPGRADE_COMMIT,
        WireRoute.TOTP_STATUS, WireRoute.TOTP_SETUP, WireRoute.TOTP_CONFIRM, WireRoute.TOTP_DISABLE,
        WireRoute.ACCOUNT_STATE_GET, WireRoute.ACCOUNT_STATE_PUT, WireRoute.ACCOUNT_IDENTITY_STEP, WireRoute.PASSWORD_CHANGE, WireRoute.ACCOUNT_RECOVERY_PUT, WireRoute.ESCROW_SELF,
        WireRoute.USAGE_GET, WireRoute.USAGE_PUT, WireRoute.DEVICES, WireRoute.DEVICE_REVOKE, WireRoute.REQUIRE_LINK,
        WireRoute.ACCOUNT_DELETE_PREVIEW, WireRoute.ACCOUNT_DELETE,
        WireRoute.RECOVERY_SELF_VERIFY, WireRoute.RECOVERY_SELF_COMMIT, WireRoute.RECOVERY_SELF_SETUP, WireRoute.RECOVERY_SELF_CONFIRM,
        WireRoute.SYNC, WireRoute.PUSH, WireRoute.ITEM_VERSIONS, WireRoute.ITEMS_DELETED, WireRoute.ITEM_RESTORE, WireRoute.ITEM_PURGE,
        WireRoute.ATTACHMENT_UPLOAD, WireRoute.ATTACHMENT_GET, WireRoute.EVENTS_TICKET, WireRoute.EVENTS,
        WireRoute.LOG_APPEND, WireRoute.LOG_FETCH, WireRoute.VAULT_MEMBERS, WireRoute.VAULTS_DELETED, WireRoute.VAULT_META, WireRoute.VAULT_SELF_WRAP,
        WireRoute.LINK_CREATE, WireRoute.LINK_FETCH, WireRoute.LINK_ANSWER, WireRoute.LINK_REVEAL, WireRoute.LINK_ANSWERS, WireRoute.LINK_ACK, WireRoute.LINK_REVOKE,
        WireRoute.DEVICE_LINK_CREATE, WireRoute.DEVICE_LINK_VIEW, WireRoute.DEVICE_LINK_CLAIM, WireRoute.DEVICE_LINK_NONCE, WireRoute.DEVICE_LINK_POLL,
        WireRoute.DEVICE_LINK_REVEAL, WireRoute.DEVICE_LINK_APPROVE, WireRoute.DEVICE_LINK_PICKUP, WireRoute.DEVICE_LINK_CANCEL,
        WireRoute.RECOVERY_REQUEST_CREATE, WireRoute.RECOVERY_REQUEST_VERIFY, WireRoute.RECOVERY_REQUEST_POLL, WireRoute.RECOVERY_REQUEST_COMMIT,
        WireRoute.ADMIN_ACCOUNTS, WireRoute.ADMIN_ACCOUNT_DISABLE, WireRoute.ADMIN_ACCOUNT_ENABLE, WireRoute.ADMIN_ACCOUNT_DELETE, WireRoute.ADMIN_ACCOUNT_DEVICES,
        WireRoute.ADMIN_DEVICE_REVOKE, WireRoute.ADMIN_QUOTA, WireRoute.ADMIN_POLICY_GET, WireRoute.ADMIN_POLICY_PUT, WireRoute.ADMIN_AUDIT, WireRoute.ADMIN_STATUS,
        WireRoute.ADMIN_RECOVERY_REQUESTS, WireRoute.ADMIN_ESCROW, WireRoute.ADMIN_RECOVERY_FULFIL,
        WireRoute.HIBP_RANGE, WireRoute.HEALTHZ, WireRoute.METRICS, WireRoute.ROBOTS, WireRoute.DOWNLOADS_MANIFEST, WireRoute.DOWNLOADS_MANIFEST_SIG,
        WireRoute.DOWNLOADS_FILE, WireRoute.SELFHOST, WireRoute.SELFHOST_FILE,
        -> false
    }

    internal fun refusal(route: WireRoute): WireResult.Refused =
        WireResult.Refused(0, WireError(COPY_STOPPED, "the copy of this account is stopped: ${route.name} is not sent"))
}

/**
 * Set around an intent of the app interface: the guard marks it when it refuses a request of that intent, so that the
 * intent answers the stopped server's own refusal. A mark inside another passes its tick on to the outer one.
 */
class CopyStopMark(private val outer: CopyStopMark?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CopyStopMark>

    /** A request of this intent was refused by [StoppedCopyRule]. */
    var refused: Boolean = false
        private set

    internal fun tick() {
        refused = true
        outer?.tick()
    }
}

/**
 * Set around the check of the server's card that is made before an allowed request carries a credential to a pinned
 * origin ([io.silencelen.andvari.core.client.pin.CardFirst], design §4.4). Inside it, and only there, the read of the
 * card chain ([WireRoute.INSTANCE]: no credential, nothing changed at the server) leaves a stopped copy too: without it
 * the keys' read, the reset requests' list, the Cancel and the sign-out a stopped copy still sends could never go,
 * since none of them goes before the card verified.
 */
class CardCheckRun internal constructor() : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CardCheckRun>
}

/**
 * [inner] behind [StoppedCopyRule]: at every request it asks [holds] (the kept session is this client's server and
 * account, and that copy is stopped, or its stop cannot be read), and where it holds, a route the rule does not allow
 * is refused with [COPY_STOPPED] and never sent, but the card's read inside a [CardCheckRun]. [cancelOverStop] is the
 * Cancel's switch.
 */
internal class CopyStopGuard(
    private val inner: WireClient,
    private val holds: () -> Boolean,
    private val cancelOverStop: () -> Boolean,
) : WireClient {
    override val origin: String get() = inner.origin
    override val stopped: Boolean get() = inner.stopped

    private suspend fun refused(route: WireRoute): WireResult.Refused? {
        if (StoppedCopyRule.allows(route, cancelOverStop()) || !holds()) return null
        if (route == WireRoute.INSTANCE && currentCoroutineContext()[CardCheckRun] != null) return null
        currentCoroutineContext()[CopyStopMark]?.tick()
        return StoppedCopyRule.refusal(route)
    }

    override suspend fun <T> call(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
    ): WireResult<T> = refused(route) ?: inner.call(route, pathParams, query, bodyJson, authenticated, decode)

    override suspend fun <T> callProved(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
        decode: (String) -> T,
    ): WireResult<T> = refused(route) ?: inner.callProved(route, pathParams, query, bodyJson, proof, authenticated, decode)

    override suspend fun <T> callBytes(
        route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T,
    ): WireResult<T> = refused(route) ?: inner.callBytes(route, pathParams, query, body, authenticated, decode)

    override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
        refused(route) ?: inner.fetchBytes(route, pathParams, query, authenticated)

    override suspend fun fetchBytes(
        route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean, maxBytes: Long?,
    ): WireResult<ByteArray> = refused(route) ?: inner.fetchBytes(route, pathParams, query, authenticated, maxBytes)
}
