package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.readAvailable
import io.silencelen.andvari.core.client.net.ProvedCalls
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.TrustGrammar
import io.silencelen.andvari.core.model.AccountKeys
import io.silencelen.andvari.core.model.ApiError
import io.silencelen.andvari.core.model.AttachmentMeta
import io.silencelen.andvari.core.model.ClientPolicy
import io.silencelen.andvari.core.model.CreateVaultRequest
import io.silencelen.andvari.core.model.CreateVaultResponse
import io.silencelen.andvari.core.model.DeletedVaultSummary
import io.silencelen.andvari.core.model.DeletedItem
import io.silencelen.andvari.core.model.DeletedItemsResponse
import io.silencelen.andvari.core.model.EscrowUpload
import io.silencelen.andvari.core.model.ItemRestoreResponse
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.ItemVersion
import io.silencelen.andvari.core.model.UsageResponse
import io.silencelen.andvari.core.model.UsageUpload
import io.silencelen.andvari.core.model.ItemVersionsResponse
import io.silencelen.andvari.core.model.LoginRequest
import io.silencelen.andvari.core.model.TransferAcceptRequest
import io.silencelen.andvari.core.model.TransferOfferRequest
import io.silencelen.andvari.core.model.TransferOfferResponse
import io.silencelen.andvari.core.model.UserLookupRequest
import io.silencelen.andvari.core.model.UserLookupResponse
import io.silencelen.andvari.core.model.VaultDeleteRequest
import io.silencelen.andvari.core.model.VaultDeleteResponse
import io.silencelen.andvari.core.model.VaultMemberAdd
import io.silencelen.andvari.core.model.VaultMemberRemoveRequest
import io.silencelen.andvari.core.model.VaultMemberRole
import io.silencelen.andvari.core.model.VaultMemberSummary
import io.silencelen.andvari.core.model.SelfWrapRequest
import io.silencelen.andvari.core.model.VaultMetaUpdateRequest
import io.silencelen.andvari.core.model.VaultRestoreRequest
import io.silencelen.andvari.core.model.PreloginRequest
import io.silencelen.andvari.core.model.PreloginResponse
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.PushResponse
import io.silencelen.andvari.core.model.RefreshRequest
import io.silencelen.andvari.core.model.RecoveryCommitRequest
import io.silencelen.andvari.core.model.RecoverySelfConfirmRequest
import io.silencelen.andvari.core.model.RecoverySelfSetupRequest
import io.silencelen.andvari.core.model.RecoverySelfSetupResponse
import io.silencelen.andvari.core.model.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.RegisterRequest
import io.silencelen.andvari.core.model.SessionResponse
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.TokenPair
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.TotpCodeRequest
import io.silencelen.andvari.core.model.TotpSetupRequest
import io.silencelen.andvari.core.model.TotpSetupResponse
import io.silencelen.andvari.core.model.TotpStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import io.silencelen.andvari.core.model.WireIds
import kotlinx.serialization.json.Json

open class ApiException(val status: Int, val code: String, message: String) : Exception(message)

/**
 * Typed 426 surface (spec 03 §1): the server's policy pins minVersion above this build.
 * A subclass of [ApiException] so every existing `catch (e: ApiException)` keeps working;
 * UI layers catch this specifically to show a blocking "update required" screen (both
 * natives wire it via their state holders' upgradeRequired surface).
 */
class UpgradeRequiredException(code: String, message: String) : ApiException(426, code, message)

/**
 * `409 account_delete_blocked` (spec 03 §13): the server refused to delete the account, for [blockers] (vaults the
 * account owns that other people hold, or the instance's last admin). Nothing was deleted.
 */
class AccountDeleteBlockedException(val blockers: List<io.silencelen.andvari.core.model.AccountDeleteBlocker>) :
    ApiException(409, "account_delete_blocked", "account deletion is blocked")

private const val ATTACHMENT_SIZE_MISMATCH = "attachment does not match its declared size"

/** At most this many blockers of one refused account deletion are kept (a hostile server's list is bounded). */
private const val MAX_BLOCKERS = 64

data class Tokens(val accessToken: String, val refreshToken: String)

/** The whole-call bound on one token refresh: a few hundred bytes of JSON. */
const val REFRESH_TIMEOUT_MS = 30_000L

/**
 * THE release version — the single Kotlin source of truth. SERVER_VERSION and
 * DESKTOP_VERSION alias this constant, and verify.sh asserts the Gradle-side copies
 * (android versionName, desktop packageVersion) stay equal to it, so a release bump can't
 * skew across artifacts again (0.4.0 shipped with two modules still claiming 0.3.0).
 */
const val ANDVARI_CLIENT_VERSION = "0.30.0"

/**
 * Kotlin API client (sibling of web/src/api/client.ts). Auto-refreshes the access
 * token once on 401 and retries. The HttpClient engine is provided per platform
 * (okhttp on Android, java on JVM) — commonMain stays engine-free.
 *
 * [platform] is the wire platform tag (X-Andvari-Client = "<platform>/<version>") that the
 * server's per-platform minVersion gate keys on. Defaults to "android" — the historical
 * value every fielded client sends; desktop passes "windows"/"linux" so a desktop pin is
 * actually addressable. Client-reported and therefore advisory-only: the 426 gate nudges
 * honest clients toward updating and must never be treated as a security control.
 */
class AndvariApi(
    val baseUrl: String,
    engine: HttpClient,
    private var tokens: Tokens? = null,
    private val onTokens: (Tokens?) -> Unit = {},
    platform: String = "android",
    /**
     * Called when the refresh endpoint refuses this client's session with a definitive verdict
     * (a 401), BEFORE the token drop — [onTokens] then erases the stored session, and the purge
     * (spec 02 §8) needs to know whose session it was. Not called for a 403 (the break-glass
     * origin refusing refresh by design), a transient refresh failure or an ordinary [logout].
     * Must not throw; a purge problem cannot be allowed to keep a dead token pair alive.
     */
    private val onSessionRejected: (AndvariApi) -> Unit = {},
    /** The bound on one refresh ([REFRESH_TIMEOUT_MS]); injectable for tests only. */
    private val refreshTimeoutMs: Long = REFRESH_TIMEOUT_MS,
) {
    private val clientHeader = "$platform/$ANDVARI_CLIENT_VERSION"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * Security review 2026-10 (plugin scan F1, branch A10): every server-supplied id is checked against the UUID
     * grammar here, at the wire boundary ([WireIds]); a row with a malformed id is dropped before any caller sees it
     * and reported here as `(endpoint, refusals)`. The engine surfaces it as a `bad-id` anomaly notice. A session or
     * identity row with a malformed id is refused outright (`bad_wire_id`).
     */
    var onRefusedIds: (endpoint: String, refused: List<WireIds.Refusal>) -> Unit = { _, _ -> }

    private fun <T> WireIds.Sanitized<T>.reported(endpoint: String): T {
        if (refused.isNotEmpty()) onRefusedIds(endpoint, refused)
        return value
    }

    private fun refuseWire(endpoint: String, r: WireIds.Refusal): Nothing {
        onRefusedIds(endpoint, listOf(r))
        throw ApiException(0, "bad_wire_id", "the server sent a malformed ${r.field} on $endpoint")
    }

    private val http = engine.config {
        install(ContentNegotiation) { json(this@AndvariApi.json) }
        install(HttpTimeout) // no default timeouts: only the refresh sets one, per request
    }

    fun currentTokens(): Tokens? = tokens

    /**
     * Every id interpolated into a request path goes through here (security review 2026-10, root
     * cause D). Item and attachment ids arrive from OTHER members — a tombstone's itemId via
     * /items/deleted, an attachment id from a decrypted doc — and request() attaches this device's
     * bearer token, so a planted `../admin/users/<id>/disable#` once turned "Delete forever" into
     * an admin action. A value that is not an id ([ItemDocShape.SAFE_ID]) is refused with an
     * IllegalArgumentException BEFORE any request; an accepted one is percent-encoded on top.
     * The refusal is what matters: `%2e%2e` is still `..` to a WHATWG-style resolver.
     */
    private fun pathSeg(id: String): String {
        require(ItemDocShape.SAFE_ID.matches(id)) { "not an id path segment" }
        return id.encodeURLPathPart()
    }

    fun setTokens(t: Tokens?) {
        tokens = t
        onTokens(t)
    }

    private suspend fun request(
        method: String,
        path: String,
        body: Any? = null,
        auth: Boolean = true,
        retry: Boolean = true,
    ): HttpResponse {
        val resp: HttpResponse = when (method) {
            "GET" -> http.get(baseUrl + path) { common(auth) }
            "POST" -> http.post(baseUrl + path) { common(auth); if (body != null) { contentType(ContentType.Application.Json); setBody(body) } }
            "PUT" -> http.put(baseUrl + path) { common(auth); if (body != null) { contentType(ContentType.Application.Json); setBody(body) } }
            "DELETE" -> http.delete(baseUrl + path) { common(auth); if (body != null) { contentType(ContentType.Application.Json); setBody(body) } }
            else -> error("unsupported method $method")
        }
        if (resp.status == HttpStatusCode.Unauthorized && auth && retry && tokens != null) {
            if (tryRefresh()) return request(method, path, body, auth, retry = false)
        }
        return resp
    }

    private fun io.ktor.client.request.HttpRequestBuilder.common(auth: Boolean) {
        header("X-Andvari-Client", clientHeader)
        if (auth) tokens?.let { header("Authorization", "Bearer ${it.accessToken}") }
    }

    // Serializes refresh: two concurrent 401s must not both POST the same rotating
    // refresh token — the server's reuse detection would revoke the whole device.
    private val refreshMutex = Mutex()

    private suspend fun tryRefresh(): Boolean {
        val observed = tokens ?: return false
        return refreshMutex.withLock {
            val current = tokens ?: return@withLock false // concurrently signed out
            // Another coroutine already rotated while we waited on the lock — the caller
            // just retries with the fresh pair; a second POST would double-spend.
            if (current !== observed) return@withLock true
            // The server rotates the pair as it answers and treats the old refresh token as spent;
            // presenting it again revokes the whole device (refresh_reuse). So once this POST is
            // sent, its answer is stored whatever happens to the caller: a cancelled op (its bound
            // firing, its screen going away) would otherwise drop the only copy of the new pair and
            // leave the spent one to be replayed. The request's own timeout bounds the block, and it
            // runs off the caller's thread because a platform may store the pair synchronously.
            withContext(NonCancellable + Dispatchers.Default) {
                val resp = http.post(baseUrl + "/api/v1/auth/refresh") {
                    header("X-Andvari-Client", clientHeader)
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequest(current.refreshToken))
                    timeout { requestTimeoutMillis = refreshTimeoutMs }
                }
                if (!resp.status.isSuccess()) {
                    // Only a definitive auth verdict kills the pair; a transient 502/503/429
                    // from a proxy must not sign the device out — keep the tokens, fail this try.
                    if (resp.status.value == 401 || resp.status.value == 403) {
                        // Only a 401 says the session is dead. A 403 is the break-glass origin refusing
                        // refresh by design (spec 03 §8): this pair is finished here and the user signs
                        // in again, but nothing about the device was revoked, so its local data stays.
                        if (resp.status.value == 401) runCatching { onSessionRejected(this@AndvariApi) }
                        setTokens(null)
                    }
                    return@withContext false
                }
                val pair = resp.body<TokenPair>()
                setTokens(Tokens(pair.accessToken, pair.refreshToken))
                true
            }
        }
    }

    private suspend inline fun <reified T> call(method: String, path: String, body: Any? = null, auth: Boolean = true): T {
        val resp = request(method, path, body, auth)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
        return resp.body()
    }

    private suspend fun errorFrom(resp: HttpResponse): ApiException {
        val err = try {
            json.decodeFromString(ApiError.serializer(), resp.bodyAsText())
        } catch (e: Exception) {
            ApiError("http_${resp.status.value}", resp.status.description)
        }
        // upgrade_required is the min-version pin firing (spec 03 §1) — surface it typed
        // so callers can distinguish "this build is banned" from transient errors. The
        // BODY code is the contract (the server's pin always sends
        // ApiError("upgrade_required", …) alongside its 426 — App.kt StatusPages), NOT the
        // status: a bare 426 from an intermediary/captive portal with a non-JSON body must
        // fall through to a plain ApiException, never brick the client behind the blocking
        // upgrade screen.
        if (err.error == "upgrade_required") {
            return UpgradeRequiredException(err.error, err.message)
        }
        return ApiException(resp.status.value, err.error, err.message)
    }

    suspend fun clientPolicy(): ClientPolicy {
        // H1 fence (spec 05 T1): a server-chosen enrollment/upgrade KDF policy can never weaken or
        // DoS the master-password KDF. Closes the export/backup (R1) + password-change (R2) reuse paths.
        val p: ClientPolicy = call("GET", "/api/v1/client-policy", auth = false)
        KdfUpgrade.requireServerKdfParams(p.kdfParams)
        return p
    }

    suspend fun recoveryPubkey(): String {
        val resp = request("GET", "/api/v1/recovery-pubkey", auth = false)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
        return resp.bodyAsText().trim()
    }

    /**
     * Upload this account's recovery copy (`PUT /escrow/self`). The copy is the hybrid seal to both parts of the
     * recovery key (spec 04 §3), made where the account's recovery setting is kept, and only to a key whose two parts
     * hash to the pinned card's two-key fingerprint. [Account.resealEscrowFor] makes no copy any more: it only refuses.
     */
    suspend fun escrowSelf(upload: EscrowUpload) {
        val resp = request("PUT", "/api/v1/escrow/self", body = upload)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
    }

    /**
     * The usage ledger (spec 02 §8.2) — one opaque blob per user, sealed under a key derived from
     * the personal VK. `sealedUsage == null` means this account has never written one, which
     * callers MUST read as "no usage recorded", never as "nothing has been used".
     */
    suspend fun usage(): UsageResponse = call("GET", "/api/v1/usage")

    /**
     * Replace the stored ledger. Last-writer-wins by design, so callers merge against the copy
     * they hold FIRST; and callers MUST batch (spec 03 §3) — a PUT per fill would turn the blob's
     * own `updatedAt` into a keystroke-grade activity trace, which is the leak the single-blob
     * shape exists to avoid.
     */
    suspend fun putUsage(sealedUsage: String) {
        val resp = request("PUT", "/api/v1/usage", body = UsageUpload(sealedUsage))
        if (!resp.status.isSuccess()) throw errorFrom(resp)
    }

    // ---- account state + personal wrap + identity lookup (security review 2026-10, root cause A §4, A5) ----

    /** The UVK-sealed account-state blob (contact pins etc.) and the server's CAS counter. */
    suspend fun accountState(): io.silencelen.andvari.core.model.AccountStateResponse = call("GET", "/api/v1/account/state")

    /** Replace the account-state blob; 409 `stale_state` when [put].baseSeq is not the current counter. */
    suspend fun putAccountState(put: io.silencelen.andvari.core.model.AccountStatePut): io.silencelen.andvari.core.model.AccountStateResponse =
        call("PUT", "/api/v1/account/state", put)

    /** Store the personal wrap for the first time: no proof, and no password key in the body. */
    suspend fun putPersonalWrap(put: io.silencelen.andvari.core.model.PersonalWrapPut) {
        require(put.currentAuthKey == null) { "a personal wrap carries no authKey" }
        val resp = request("PUT", "/api/v1/account/personal-wrap", body = put)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
    }

    /**
     * The old road that replaced the personal wrap on a proof. It is closed: it refuses with
     * [UnsupportedOperationException] before it asks for a nonce, signs or sends anything, and leaves [signSecret]
     * (the caller's to wipe) as it was passed.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun putPersonalWrapProved(put: io.silencelen.andvari.core.model.PersonalWrapPut, signSecret: ByteArray, userId: String) {
        throw UnsupportedOperationException("the proved personal-wrap road is closed")
    }

    /** The identity key the server holds for [userId]: UNTRUSTED until a human verifies it. */
    suspend fun userIdentity(userId: String): UserLookupResponse =
        call<UserLookupResponse>("GET", "/api/v1/users/${pathSeg(userId)}/identity").also { u -> WireIds.refusedUser(u)?.let { refuseWire("userIdentity", it) } }

    // ---- per-member self-service recovery (design 2026-07-12 §F.3 + 2026-07-13 piece-binding) ----
    // Shared surface for the native recovery screens + the vault-entry capture gate. Web keeps its own
    // client.ts twins; these mirror them so android/desktop stop hand-rolling raw Ktor calls (which
    // bypass the shared refresh/error path). verify/commit are unauthenticated (the forgot-password
    // entry, pre-session); setup/confirm are authenticated. All four are server-refused on the public
    // break-glass origin + per-IP rate-limited (spec 03 §12).

    /** Phase 2 of forgot-master-password: commit the reset (new verifier/wrappedUvk/kdf, sessions
     *  revoked) against the single-use ticket from [recoverySelfVerify]. Unauthenticated. */
    suspend fun recoverySelfCommit(req: RecoveryCommitRequest) {
        val resp = request("POST", "/api/v1/recovery/self/commit", body = req, auth = false)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
    }

    /** Authenticated migration/rotation of the member-recovery piece (on a fresh signed reauth proof).
     *  Returns the opaque [RecoverySelfSetupResponse.pieceId] of the piece just committed; a pre-
     *  binding server answers the text "ok", which we tolerate as `pieceId = null` (⇒ the caller's
     *  confirm rides the legacy device-scoped path). Never throws on body shape alone at 2xx. */
    suspend fun recoverySelfSetup(req: RecoverySelfSetupRequest, signSecret: ByteArray, userId: String): RecoverySelfSetupResponse {
        require(req.currentAuthKey == null) { "a signed setup carries no authKey" }
        val body = WireJson.json.encodeToString(RecoverySelfSetupRequest.serializer(), req)
        val resp = reauthProved("PUT", "/api/v1/recovery/self-setup", body, signSecret, userId)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
        return try {
            json.decodeFromString(RecoverySelfSetupResponse.serializer(), resp.bodyAsText())
        } catch (_: Exception) {
            RecoverySelfSetupResponse(pieceId = null)
        }
    }

    /** Flip the durable, cross-device `recoveryConfirmed` flag after the user demonstrably typed the
     *  revealed phrase back. Send the [pieceId] you revealed (bound); a mismatch — a concurrent setup
     *  rotated the piece away — throws `ApiException(409, "recovery_piece_stale")`, and the caller
     *  MUST discard the shown phrase and re-run setup + reveal. `null` sends an empty body (the legacy
     *  wire shape; the server device-scopes acceptance). */
    suspend fun recoverySelfConfirm(pieceId: String?) {
        val resp = if (pieceId != null) {
            request("POST", "/api/v1/recovery/self/confirm", body = RecoverySelfConfirmRequest(pieceId))
        } else {
            request("POST", "/api/v1/recovery/self/confirm")
        }
        if (!resp.status.isSuccess()) throw errorFrom(resp)
    }

    /** Feature: item history — the archived ciphertext versions of an item, newest rev first
     *  (server keeps the last 10). Grant-checked; the caller decrypts each blob under the held VK. */
    suspend fun itemVersions(itemId: String): List<ItemVersion> =
        call<ItemVersionsResponse>("GET", "/api/v1/items/${pathSeg(itemId)}/versions").versions

    /** Item undelete (feature): the caller's tombstoned items (grant-scoped server-side). */
    suspend fun deletedItems(): List<DeletedItem> =
        WireIds.sanitizeDeletedItems(call<DeletedItemsResponse>("GET", "/api/v1/items/deleted").items).reported("deletedItems")

    /** Item undelete (feature): restore a tombstoned item from a re-encrypted version; returns the new rev. */
    suspend fun restoreItem(itemId: String, upload: ItemUpload): Long =
        call<ItemRestoreResponse>("POST", "/api/v1/items/${pathSeg(itemId)}/restore", body = upload).rev

    /** Item undelete (F49): "Delete forever" — hard-delete a tombstoned item + its versions. */
    suspend fun purgeItem(itemId: String): Long =
        call<ItemRestoreResponse>("POST", "/api/v1/items/${pathSeg(itemId)}/purge").rev

    suspend fun prelogin(email: String): PreloginResponse {
        // H1 fence (spec 05 T1): the login KDF params the fresh-device client is about to derive
        // under must sit within [64 MiB, 1 GiB] / [t=3, t=10] — a weakened set makes the transmitted
        // authKey offline-crackable once a hostile server captures it.
        val p: PreloginResponse = call("POST", "/api/v1/auth/prelogin", PreloginRequest(email), auth = false)
        KdfUpgrade.requireServerKdfParams(p.kdfParams)
        return p
    }

    suspend fun register(req: RegisterRequest): SessionResponse = session("register", call("POST", "/api/v1/auth/register", req, auth = false))

    suspend fun login(req: LoginRequest): SessionResponse = session("login", call("POST", "/api/v1/auth/login", req, auth = false))

    /**
     * The signed sign-in (spec 03 §2, §2.1): [req] carries no authKey; the exact bytes sent are signed by the password's
     * sign key [signSecret] on the prelogin's [nonce], for the `login` purpose at this client's origin, with the
     * normalised address as subject. A nonce that is not 32 bytes, or an address outside the grammar, stops it before
     * anything is signed or sent.
     */
    suspend fun signedLogin(req: LoginRequest, nonce: String?, signSecret: ByteArray, crypto: CryptoProvider): SessionResponse {
        require(req.authKey == null) { "a signed sign-in carries no authKey" }
        val subject = TrustGrammar.emailNorm(req.email) ?: throw ApiException(0, WireErrors.INVALID_EMAIL, "not an address")
        val body = WireJson.json.encodeToString(LoginRequest.serializer(), req)
        return session("login", proved("/api/v1/auth/login", AuthProof.LOGIN, subject, nonce, signSecret, body, crypto))
    }

    /**
     * A pre-session `POST` on a proof whose nonce the caller holds: signs [bodyJson]'s bytes for [purpose] and [subject]
     * at this client's canonical origin, then sends exactly those bytes with the proof header and no bearer token.
     */
    private suspend inline fun <reified T> proved(
        path: String, purpose: String, subject: String, nonceB64: String?, signSecret: ByteArray, bodyJson: String, crypto: CryptoProvider,
    ): T {
        val nonce = ProvedCalls.nonceOf(nonceB64) ?: throw ApiException(0, ProvedCalls.BAD_NONCE, "the served nonce is not 32 bytes")
        val bytes = bodyJson.encodeToByteArray()
        val origin = OriginCanon.canonicalOrigin(baseUrl)
        val proof = AuthProof.sign(crypto, signSecret, purpose, origin, subject, nonce, bytes)
        val resp = http.post(baseUrl + path) {
            common(auth = false)
            header(AuthProof.HEADER, proof)
            header(AuthProof.ORIGIN_HEADER, origin)
            setBody(ByteArrayContent(bytes, ContentType.Application.Json))
        }
        if (!resp.status.isSuccess()) throw errorFrom(resp)
        return resp.body()
    }

    /**
     * A session route on a proof (spec 03 §2.1): a row-94 nonce for the route's `reauth|<METHOD>|<path>` purpose, then
     * [bodyJson]'s exact bytes signed by [signSecret] with [userId] as subject at this client's canonical origin, sent
     * with the proof header beside the bearer token. Never re-sent after a refresh: its nonce is spent. The sign secret
     * is the caller's to wipe.
     */
    private suspend fun reauthProved(method: String, path: String, bodyJson: String, signSecret: ByteArray, userId: String): HttpResponse {
        val purpose = AuthProof.reauthPurpose(method, path)
        val c: io.silencelen.andvari.core.model.wire.ChallengeResponse =
            call("POST", "/api/v1/account/challenge", io.silencelen.andvari.core.model.wire.ChallengeRequest(purpose))
        val nonce = ProvedCalls.nonceOf(c.nonce) ?: throw ApiException(0, ProvedCalls.BAD_NONCE, "the served nonce is not 32 bytes")
        val bytes = bodyJson.encodeToByteArray()
        val origin = OriginCanon.canonicalOrigin(baseUrl)
        val proof = AuthProof.sign(createCryptoProvider(), signSecret, purpose, origin, userId, nonce, bytes)
        return when (method) {
            "POST" -> http.post(baseUrl + path) { common(auth = true); header(AuthProof.HEADER, proof); header(AuthProof.ORIGIN_HEADER, origin); setBody(ByteArrayContent(bytes, ContentType.Application.Json)) }
            "PUT" -> http.put(baseUrl + path) { common(auth = true); header(AuthProof.HEADER, proof); header(AuthProof.ORIGIN_HEADER, origin); setBody(ByteArrayContent(bytes, ContentType.Application.Json)) }
            else -> error("unsupported method $method")
        }
    }

    /** [use] with the password's sign key, proved in-session by [Account.reauthSignSecret] under the served keys; wiped after. */
    private suspend fun <T> withPasswordSign(password: String, account: Account, use: suspend (ByteArray) -> T): T {
        val secret = account.reauthSignSecret(password, accountKeys())
        try {
            return use(secret)
        } finally {
            secret.fill(0)
        }
    }

    /** The two fences a served session passes BEFORE it is installed: the KDF floor (H1) and the id grammar (A10). */
    private suspend fun session(endpoint: String, s: SessionResponse): SessionResponse {
        KdfUpgrade.requireServerKdfParams(s.accountKeys.kdfParams) // H1: fence BEFORE installing the session
        WireIds.refusedSession(s)?.let { refuseWire(endpoint, it) }
        val keys = WireIds.sanitizeAccountKeys(s.accountKeys).reported(endpoint)
        // As in tryRefresh: a platform may store the pair synchronously, so never on the caller's thread.
        withContext(NonCancellable + Dispatchers.Default) { setTokens(Tokens(s.accessToken, s.refreshToken)) }
        return if (keys === s.accountKeys) s else s.copy(accountKeys = keys)
    }

    suspend fun accountKeys(): AccountKeys {
        // H1 fence (spec 05 T1): re-unlock / KdfReKey / autofill all derive under these stored params.
        val k: AccountKeys = call("GET", "/api/v1/account/keys")
        KdfUpgrade.requireServerKdfParams(k.kdfParams)
        return WireIds.sanitizeAccountKeys(k).reported("accountKeys")
    }

    suspend fun sync(since: Long): SyncResponse = WireIds.sanitizeSync(call("GET", "/api/v1/sync?since=$since")).reported("sync")

    suspend fun push(req: PushRequest): PushResponse = call("POST", "/api/v1/sync/push", req)

    // ---- shared vaults (spec 03 §10) ----

    suspend fun createVault(req: CreateVaultRequest): CreateVaultResponse = call("POST", "/api/v1/vaults", req)

    suspend fun lookupUser(email: String): UserLookupResponse =
        call<UserLookupResponse>("POST", "/api/v1/users/lookup", UserLookupRequest(email)).also { u -> WireIds.refusedUser(u)?.let { refuseWire("lookupUser", it) } }

    suspend fun vaultMembers(vaultId: String): List<VaultMemberSummary> =
        WireIds.sanitizeMembers(call("GET", "/api/v1/vaults/${pathSeg(vaultId)}/members")).reported("members")

    suspend fun addVaultMember(vaultId: String, req: VaultMemberAdd): CreateVaultResponse =
        call("POST", "/api/v1/vaults/${pathSeg(vaultId)}/members", req)

    suspend fun setVaultMemberRole(vaultId: String, userId: String, role: String): CreateVaultResponse =
        call("PUT", "/api/v1/vaults/${pathSeg(vaultId)}/members/${pathSeg(userId)}", VaultMemberRole(role))

    /**
     * [removal] is the removal proof (spec 03 §10/§11): minted by the removing owner's unlocked
     * client. Since branch A7 (security review 2026-10, root cause A §6) it is v2 —
     * `{proofV: 2, nonce = 16 random bytes, issuedAt = now, proof = LifecycleProof.removeV2(...)}`,
     * minted by [SyncEngine.removeVaultMember] — and relayed to the victim via removedGrantsInfo so
     * the victim's devices can attribute the removal and refuse a replay.
     *
     * The body is OPTIONAL on the wire but NOT in practice (audit H06): both sync engines
     * ([SyncEngine.verifyRemoval], web store.ts) classify a removal WITHOUT a proof as an
     * `anomaly` — the victim's every client renders the danger-tone "couldn't be verified as a
     * real owner action … the server may be misbehaving" banner instead of the calm "Your access
     * was removed." A caller that omits it therefore cries wolf on the one signal that exists to
     * catch a forged revocation (spec 05 F16), on every legitimate removal. Any native member
     * management that lands here MUST mint the proof first, exactly as [SyncEngine.deleteSharedVault]
     * mints its delete proof; web's Sharing.tsx is the twin. The `null` default survives only for
     * the server test harness's bare-removal cases.
     */
    suspend fun removeVaultMember(vaultId: String, userId: String, removal: VaultMemberRemoveRequest? = null): CreateVaultResponse =
        call("DELETE", "/api/v1/vaults/${pathSeg(vaultId)}/members/${pathSeg(userId)}", removal?.takeIf { it.proof != null || it.nonce != null })

    // ---- vault lifecycle (spec 03 §11) — refused on the public break-glass origin.
    // Foreground REST only: lifecycle ops are NEVER queued durably offline (design §2).

    suspend fun deleteVault(vaultId: String, req: VaultDeleteRequest): VaultDeleteResponse =
        call("POST", "/api/v1/vaults/${pathSeg(vaultId)}/delete", req)

    suspend fun restoreVault(vaultId: String, req: VaultRestoreRequest): CreateVaultResponse =
        call("POST", "/api/v1/vaults/${pathSeg(vaultId)}/restore", req)

    suspend fun deletedVaults(): List<DeletedVaultSummary> = WireIds.sanitizeDeletedVaults(call("GET", "/api/v1/vaults/deleted")).reported("deletedVaults")

    /** [proof] is the v2 leave proof (root cause A §6.2, branch A7), minted by [SyncEngine.leaveSharedVault]; the
     *  `null` default (empty body) is the pre-A7 shape the server still accepts in the compatibility window. */
    suspend fun leaveVault(vaultId: String, proof: io.silencelen.andvari.core.model.VaultLeaveRequest? = null): CreateVaultResponse =
        if (proof == null) call("POST", "/api/v1/vaults/${pathSeg(vaultId)}/leave")
        else call("POST", "/api/v1/vaults/${pathSeg(vaultId)}/leave", proof)

    suspend fun offerTransfer(vaultId: String, req: TransferOfferRequest): TransferOfferResponse =
        call("POST", "/api/v1/vaults/${pathSeg(vaultId)}/transfer", req)

    /** Owner cancel or target decline. */
    suspend fun cancelTransfer(vaultId: String): CreateVaultResponse =
        call("DELETE", "/api/v1/vaults/${pathSeg(vaultId)}/transfer")

    suspend fun acceptTransfer(vaultId: String, req: TransferAcceptRequest): CreateVaultResponse =
        call("POST", "/api/v1/vaults/${pathSeg(vaultId)}/transfer/accept", req)

    suspend fun updateVaultMeta(vaultId: String, req: VaultMetaUpdateRequest): CreateVaultResponse =
        call("PUT", "/api/v1/vaults/${pathSeg(vaultId)}/meta", req)

    /** Member self-wrap (root cause A §3.2): store our own UVK wrap of the VK on our grant row. */
    suspend fun putGrantSelfWrap(vaultId: String, req: SelfWrapRequest): CreateVaultResponse =
        call("PUT", "/api/v1/vaults/${pathSeg(vaultId)}/grant/self-wrap", req)

    /** Owner re-issue of a member's grant as v2 with the same vault key (root cause A §8.2 step 4). */
    suspend fun reissueGrant(vaultId: String, userId: String, req: io.silencelen.andvari.core.model.GrantReissueRequest): CreateVaultResponse =
        call("PUT", "/api/v1/vaults/${pathSeg(vaultId)}/members/${pathSeg(userId)}/grant", req)

    // ---- attachments (spec 02 §6: body = header || ciphertext chunks) ----

    suspend fun uploadAttachment(attachmentId: String, itemId: String, vaultId: String, body: ByteArray): AttachmentMeta {
        val path = "/api/v1/attachments/${pathSeg(attachmentId)}?vaultId=${pathSeg(vaultId)}&itemId=${pathSeg(itemId)}"
        suspend fun send(): HttpResponse = http.post(baseUrl + path) {
            common(auth = true)
            contentType(ContentType.Application.OctetStream)
            setBody(body)
        }
        var resp = send()
        if (resp.status == HttpStatusCode.Unauthorized && tokens != null && tryRefresh()) resp = send()
        if (!resp.status.isSuccess()) throw errorFrom(resp)
        return resp.body()
    }

    /**
     * Download an attachment's stored bytes, which MUST be exactly [expectedBytes] long
     * ([Attachments.wireLength] of the ref's declared size — security review 2026-10). The size is
     * authored by whoever wrote the item, so it is a claim: the body is STREAMED and the read stops
     * the moment it passes [expectedBytes], so no response — however long — is buffered beyond the
     * claim, and a body of any other length is refused. That is what makes the declared size safe
     * for the backup cap and the desktop transfer bound to rely on.
     */
    suspend fun downloadAttachment(attachmentId: String, expectedBytes: Long): ByteArray {
        val path = "/api/v1/attachments/${pathSeg(attachmentId)}"
        if (expectedBytes <= 0 || expectedBytes > Int.MAX_VALUE - 8) throw CryptoException("attachment size out of range")
        return downloadBounded(path, expectedBytes.toInt(), retry = true)
    }

    private suspend fun downloadBounded(path: String, expected: Int, retry: Boolean): ByteArray {
        var refresh = false
        val bytes = http.prepareGet(baseUrl + path) { common(auth = true) }.execute { resp ->
            if (resp.status == HttpStatusCode.Unauthorized && retry && tokens != null) {
                refresh = true
                null
            } else {
                if (!resp.status.isSuccess()) throw errorFrom(resp)
                readExactly(resp, expected)
            }
        }
        // Same one-shot refresh as request(): a failed refresh re-sends once and surfaces its 401.
        if (refresh) {
            tryRefresh()
            return downloadBounded(path, expected, retry = false)
        }
        return bytes!!
    }

    private suspend fun readExactly(resp: HttpResponse, expected: Int): ByteArray {
        resp.contentLength()?.let { if (it != expected.toLong()) throw CryptoException(ATTACHMENT_SIZE_MISMATCH) }
        val ch = resp.bodyAsChannel()
        // Grow toward the claim instead of allocating it up front: a lie must not cost its size.
        var buf = ByteArray(minOf(expected + 1, 1 shl 16))
        var n = 0
        while (true) {
            if (n == buf.size) buf = buf.copyOf(minOf(buf.size.toLong() * 2, expected + 1L).toInt())
            val r = ch.readAvailable(buf, n, buf.size - n)
            if (r < 0) break
            n += r
            if (n > expected) throw CryptoException(ATTACHMENT_SIZE_MISMATCH)
        }
        if (n != expected) throw CryptoException(ATTACHMENT_SIZE_MISMATCH)
        return if (n == buf.size) buf else buf.copyOf(n)
    }

    /**
     * spec 03 §8 k-anonymity range relay — the ONLY way a client may reach the breach corpus
     * (web's twin is `ApiClient.hibpRange`). [prefix] is the 5 hex characters of a locally
     * computed SHA-1 and NOTHING else; the relay fetches upstream on the client's behalf, so the
     * device's IP never touches the breach API. The response is the raw upstream format
     * ("SUFFIX:COUNT" lines) for [io.silencelen.andvari.core.crypto.Hibp.countInRange] to match
     * LOCALLY — the server is never told which suffix the caller wanted.
     *
     * ITEM passwords only (the Health scan). Never call it with a prefix of the master password
     * or of a backup passphrase: the server holds the Argon2id verifier, and 20 bits of SHA-1
     * cut an offline guess at it by ~2^20 (security review 2026-10; spec 03 §8). The route is
     * session-gated and the relay keeps nothing.
     */
    suspend fun hibpRange(prefix: String): String {
        val resp = request("GET", "/api/v1/hibp/range/${pathSeg(prefix)}")
        if (!resp.status.isSuccess()) throw errorFrom(resp)
        return resp.bodyAsText()
    }

    // ---- server TOTP + password change ----

    suspend fun totpStatus(): TotpStatus = call("GET", "/api/v1/account/totp")
    /** Stage a TOTP secret inside the server's fresh-login window. Outside it a FIRST enrollment needs the
     *  password's proof (spec 03 §2, security review 2026-10) — use [totpSetupWithPassword]. */
    suspend fun totpSetup(): TotpSetupResponse = call("POST", "/api/v1/account/totp/setup")

    /**
     * First-enrollment path for the native clients: derive the login authKey from the typed master
     * password under the account's OWN stored KDF salt/params (the values prelogin serves, so it
     * verifies against the server's login verifier) and send it as the password proof. One argon2id
     * pass — callers run this off the UI thread. Security review 2026-10 (A9, M-1): the derivation is
     * [Account.reauthAuthKey], the one fenced in-session derivation (KDF floor/ceiling, and only the
     * salt THIS session unlocked with), so a served salt or weakened params derive nothing.
     */
    suspend fun totpSetupWithPassword(password: String, account: Account): TotpSetupResponse = withPasswordSign(password, account) { sign ->
        val body = WireJson.json.encodeToString(TotpSetupRequest.serializer(), TotpSetupRequest())
        val resp = reauthProved("POST", "/api/v1/account/totp/setup", body, sign, account.userId)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
        resp.body()
    }
    suspend fun totpConfirm(code: String): TotpStatus = call("POST", "/api/v1/account/totp/confirm", TotpCodeRequest(code))
    /**
     * Since 2026-11-16 a code alone no longer turns two-step sign-in off: the server asks for the master password first.
     * Kept so that no caller breaks: it sends nothing and throws `403 reauth_required`. Use the overload with the password.
     */
    @Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
    suspend fun totpDisable(code: String): TotpStatus =
        throw ApiException(403, "reauth_required", "turning two-step sign-in off needs the master password as well as the code")

    /**
     * Turn two-step sign-in off with a current [code] and the master [password]: its proof is derived as for a first
     * enrollment ([Account.reauthAuthKey], the fenced in-session derivation; one argon2id pass, off the UI thread) and
     * sent beside the code. The server checks the proof first (`403 reauth_failed`, its back-off `429`), then the code.
     */
    suspend fun totpDisable(code: String, password: String, account: Account): TotpStatus = withPasswordSign(password, account) { sign ->
        val req = io.silencelen.andvari.core.model.wire.TotpDisableRequest(code)
        val body = WireJson.json.encodeToString(io.silencelen.andvari.core.model.wire.TotpDisableRequest.serializer(), req)
        val resp = reauthProved("POST", "/api/v1/account/totp/disable", body, sign, account.userId)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
        resp.body()
    }

    /**
     * An admin invites someone (`POST /admin/users`, spec 03 §7): the web app's Administration makes this call, and the
     * iOS UI tests' seed tool does to make a throwaway account. The invite token is for the invitee's enrolment only.
     */
    suspend fun adminInvite(req: io.silencelen.andvari.core.model.InviteRequest): io.silencelen.andvari.core.model.InviteResponse =
        call("POST", "/api/v1/admin/users", req)

    // ---- account deletion (spec 03 §13) ----

    /**
     * What `POST /account/delete` would do now: what refuses it, the vaults deleted with the account, the memberships it
     * drops, and whether it must carry a two-step code. A snapshot: the deletion checks everything again.
     */
    suspend fun accountDeletePreview(): io.silencelen.andvari.core.model.AccountDeletePreview = call("GET", "/api/v1/account/delete/preview")

    /**
     * Delete this account (spec 03 §13). Never sent twice: a 401 here is the server saying the credential or the session
     * changed since the proof was made, not a token to refresh. A refusal for blockers throws
     * [AccountDeleteBlockedException], with them.
     */
    suspend fun deleteAccount(req: io.silencelen.andvari.core.model.AccountDeleteRequest, signSecret: ByteArray, userId: String): io.silencelen.andvari.core.model.AccountDeleteResponse {
        require(req.currentAuthKey == null) { "a signed deletion carries no authKey" }
        val body = WireJson.json.encodeToString(io.silencelen.andvari.core.model.AccountDeleteRequest.serializer(), req)
        val resp = reauthProved("POST", "/api/v1/account/delete", body, signSecret, userId)
        if (resp.status.isSuccess()) return resp.body()
        if (resp.status.value == 409) {
            val blocked = runCatching {
                json.decodeFromString(io.silencelen.andvari.core.model.AccountDeleteBlockedError.serializer(), resp.bodyAsText())
            }.getOrNull()
            if (blocked?.error == "account_delete_blocked") throw AccountDeleteBlockedException(blocked.blockers.take(MAX_BLOCKERS))
        }
        throw errorFrom(resp)
    }

    /**
     * `PUT /account/password` (spec 03 §3) on a proof: [req]'s exact bytes signed by the current password's [signSecret]
     * (the caller's to wipe) with [userId] as subject. The body carries the new public sign key, never a password key.
     */
    suspend fun changePassword(req: io.silencelen.andvari.core.model.wire.PasswordChangeRequest, signSecret: ByteArray, userId: String) {
        require(req.currentAuthKey == null && req.newAuthKey == null) { "a signed password change carries no authKey" }
        val body = WireJson.json.encodeToString(io.silencelen.andvari.core.model.wire.PasswordChangeRequest.serializer(), req)
        val resp = reauthProved("PUT", "/api/v1/account/password", body, signSecret, userId)
        if (!resp.status.isSuccess()) throw errorFrom(resp)
    }

    suspend fun logout() {
        try {
            request("POST", "/api/v1/auth/logout")
        } finally {
            setTokens(null)
        }
    }

    fun close() = http.close()
}

private fun HttpStatusCode.isSuccess(): Boolean = value in 200..299
