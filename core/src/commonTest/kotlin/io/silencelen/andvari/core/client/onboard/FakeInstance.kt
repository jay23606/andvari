package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.pin.TrustCardChainVerifier
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.model.wire.AccountKeys
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.InstanceCardPut
import io.silencelen.andvari.core.model.wire.InstanceCardPutResponse
import io.silencelen.andvari.core.model.wire.InstanceResponse
import io.silencelen.andvari.core.model.wire.LoginRequest
import io.silencelen.andvari.core.model.wire.MemberRecoveryBlock
import io.silencelen.andvari.core.model.wire.PersonalWrap
import io.silencelen.andvari.core.client.net.ProvedCalls
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.model.wire.ChallengeRequest
import io.silencelen.andvari.core.model.wire.ChallengeResponse
import io.silencelen.andvari.core.model.wire.SignInLoginRequest
import io.silencelen.andvari.core.model.wire.PreloginRequest
import io.silencelen.andvari.core.model.wire.PreloginResponse
import io.silencelen.andvari.core.model.wire.RecoveryCommitRequest
import io.silencelen.andvari.core.model.wire.RecoverySelfConfirmRequest
import io.silencelen.andvari.core.model.wire.RecoveryVerifyRequest
import io.silencelen.andvari.core.model.wire.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.wire.RegisterAuth
import io.silencelen.andvari.core.model.wire.RegisterRequest
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SignupStartRequest
import io.silencelen.andvari.core.model.wire.SignupStartResponse
import io.silencelen.andvari.core.model.wire.SignupVerifyRequest
import io.silencelen.andvari.core.model.wire.SignupVerifyResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.InstanceKind
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.core.trust.SignupPow
import io.silencelen.andvari.core.trust.TrustGrammar

/**
 * An in-memory instance for the onboarding and recovery tests: real card frames signed with the shared verifiers' code, and
 * the routes of spec 03 §2, §3 (account state), §12, §14 and §17 as an honest server answers them. Every
 * request is recorded in [calls]; [override] replaces the answer of one route.
 */
class FakeInstance(
    val crypto: CryptoProvider,
    override val origin: String = "https://h.example",
    val instanceId: String = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee",
    val kind: InstanceKind = InstanceKind.PRIVATE,
    val recoveryFp: String? = null,
    withCard: Boolean = true,
    /**
     * A lying server: a signed sign-in opens the account its body names whatever the proof says (a server that answers
     * for another account checks nothing it is sent). Off unless a test builds the liar on purpose.
     */
    val takesAnySignIn: Boolean = false,
) : WireClient {
    val operatorSign: KeyPairBytes = crypto.signKeypairFromSeed(ByteArray(32) { 7 })
    val cards = ArrayList<ByteArray>()
    var now = 1_794_744_000_000L
    var powBits = 0
    var mode = "open"

    /** The KDF cost the client policy asks for. */
    var policyKdf: KdfParams = KdfParams.DEFAULT

    /**
     * The server's own floor (its `ANDVARI_MIN_KDF_*`): a registration, a password change or a kit recovery's commit below
     * it is `400 kdf_too_weak`. Null: none.
     */
    var minKdf: KdfParams? = null

    /** True when [p] is below [minKdf] on either axis. */
    fun belowFloor(p: KdfParams): Boolean = minKdf?.let { p.ops < it.ops || p.memBytes < it.memBytes } ?: false
    var recoveryPub: ByteArray? = null

    /** The recovery ML-KEM key served beside [recoveryPub]: the served text is `<x25519>.<mlkem>` by default. */
    var recoveryKem: ByteArray? = null

    /** True only where a test plays an older server, which serves the one-key text. */
    var servesOneKeyRecoveryText = false

    private fun servedRecoveryText(pub: ByteArray): String = when {
        servesOneKeyRecoveryText -> Bytes.toB64(pub)
        else -> Bytes.toB64(pub) + "." + Bytes.toB64(checkNotNull(recoveryKem) { "set recoveryKem, or servesOneKeyRecoveryText for an older server" })
    }
    val rotations = ArrayList<ByteArray>()
    var setupBlock: io.silencelen.andvari.core.model.wire.InstanceSetup? = null

    class Account(
        val userId: String, var authKey: String, var kdfSalt: String, var kdfParams: KdfParams, var wrappedUvk: String,
        var encryptedIdentitySeed: String, var identityPub: String, var genesis: String?, var personalWrap: PersonalWrap?,
        var memberRecovery: MemberRecoveryBlock, var pieceId: String, var recoveryConfirmed: Boolean = false,
        val devices: MutableMap<String, String> = HashMap(), var requireLink: Boolean = false, var totp: String? = null,
        var sealedState: String? = null, var stateSeq: Long = 0, var escrowFp: String? = null, var posture: String = "private",
        /** The sign-in key's public half (b64) when the account is in the signing form; null: only [authKey] proves it. */
        var authPub: String? = null,
    )

    /** The nonces this server issued and the proofs it was sent. */
    val proofs = FakeProofs(crypto, origin)

    /** The `X-Andvari-Proof` header of the request being answered, or null when it came without one. */
    private var proof: String? = null

    /** The kit tickets of a signed recovery-verify, to the account they open. */
    private val kitTickets = HashMap<String, String>()

    override suspend fun <T> callProved(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String,
        authenticated: Boolean, decode: (String) -> T,
    ): WireResult<T> {
        this.proof = proof
        try {
            return call(route, pathParams, query, bodyJson, authenticated, decode)
        } finally {
            this.proof = null
        }
    }

    /**
     * The account a `†` request proves: with a header, the one whose sign-in key signed this route's purpose over the body
     * with its userId as subject. A request without the header, or a body that still names the old key [legacy], proves
     * nothing, as on the server.
     */
    private fun reauthed(route: WireRoute, pathParams: Map<String, String>, bodyJson: String?, legacy: String?): Account? {
        val p = proof ?: return null
        if (legacy != null) return null
        val purpose = AuthProof.reauthPurpose(route.method, ProvedCalls.path(route, pathParams))
        val uid = proofs.signer(p, purpose, bodyJson, accounts.values.map { it.userId to it.authPub }) ?: return null
        return accounts.values.first { it.userId == uid }
    }

    val accounts = HashMap<String, Account>()
    val calls = ArrayList<WireRoute>()
    val bodies = ArrayList<String>()
    val override = HashMap<WireRoute, WireResult<String>>()
    var codes = HashMap<String, String>()
    private var counter = 0

    init {
        if (withCard) {
            val f0 = InstanceCard.sign(crypto, operatorSign, CardFields(instanceId, 0, TrustGrammar.ZERO_HASH, origin, "Home", kind, "99999999-9999-4999-8999-999999999999",
                Bytes.toB64(operatorSign.publicKey), recoveryFp, now - 10_000))
            cards += f0
        }
    }

    val card0Hash: String get() = SignedFrame.hash(crypto, cards[0])

    private fun uuid(): String { counter++; return "00000000-0000-4000-8000-" + counter.toString().padStart(12, '0') }

    /** A `pieceId` as the server mints it: an opaque `ServerCrypto.newToken`, 32 random bytes in base64url (spec 03 §12). */
    private fun piece(): String { counter++; return Bytes.toB64(ByteArray(32) { (counter + it).toByte() }) }

    private fun refuse(status: Int, code: String): WireResult<Nothing> = WireResult.Refused(status, WireError(code, code))

    private fun <T> ok(text: String, decode: (String) -> T): WireResult<T> = WireResult.Ok(decode(text), 200)

    private fun session(a: Account, deviceId: String, pieceId: String?): String {
        lastSessionDevice = deviceId
        var access = "at-$deviceId"
        var refresh = "rt-$deviceId"
        if (countSessions) {
            sessionsMade++
            access = "at-s$sessionsMade-$deviceId"
            refresh = "rt-s$sessionsMade-$deviceId"
            live[refresh] = Live(a.userId, deviceId, access)
        }
        return WireJson.json.encodeToString(
            SessionResponse.serializer(),
            SessionResponse(a.userId, deviceId, access, refresh, keys(a), if (a.userId == operatorUserId) "operator" else "member", a.totp != null, false, pieceId),
        )
    }

    /**
     * When true, every session this server opens gets tokens of its own (`at-s<n>-<deviceId>`, which still end with the
     * device id) and stays in [live] until it is ended: by `POST /auth/end-session` with its refresh token (that one
     * session), by a sign-out with any of the device's access tokens (every session of that device, as the real server
     * does; the test transport reports it through [loggedOut]), by a sign-in on that known device while
     * [oneSessionPerDevice] (its earlier sessions), or by a recovery's commit (every session of the account).
     */
    var countSessions = false

    /**
     * A device has one live session, kept by the server itself: a sign-in on a known device ends that device's earlier
     * sessions in the same step, as the real server does since it took that rule. Off: a server from before it.
     */
    var oneSessionPerDevice = false

    /** What each sign-in this server took named as the session it replaces (`replacesRefreshToken`, null when none), in order. */
    val namedAtSignIn = ArrayList<String?>()

    /**
     * When true, this server reads `replacesRefreshToken` as the real server does: once the sign-in has succeeded on a known
     * device, a named session that is live, of the same account and on the same row ends with it; anything else named
     * changes nothing. Off: a server from before the field, which ignores it.
     */
    var endsNamedSession = false

    /** A session this server opened and has not ended. */
    class Live(val userId: String, val deviceId: String, val accessToken: String)

    /** The live sessions, by refresh token. */
    val live = LinkedHashMap<String, Live>()
    private var sessionsMade = 0

    /** `POST /auth/logout` with [accessToken]: every session of that device ends. */
    fun loggedOut(accessToken: String?) {
        val device = live.values.firstOrNull { it.accessToken == accessToken }?.deviceId ?: return
        live.values.removeAll { it.deviceId == device }
    }

    /** The device of the newest session this server opened: the caller `current` marks when no bearer is known. */
    private var lastSessionDevice: String? = null

    /**
     * The bearer of the request being answered, when the transport in front says (the test transport sets it): its
     * tokens end with `-<deviceId>`, so the devices list marks the caller's own device `current`, as the server does.
     */
    var bearer: String? = null

    var operatorUserId: String? = null

    fun keys(a: Account) = AccountKeys(a.kdfSalt, a.kdfParams, a.wrappedUvk, a.encryptedIdentitySeed, a.identityPub, a.recoveryConfirmed, a.personalWrap, a.genesis)

    fun account(email: String): Account = accounts.getValue(TrustGrammar.emailNorm(email)!!)

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
        calls += route
        bodies += bodyJson ?: ""
        override[route]?.let { o -> return if (o is WireResult.Ok) WireResult.Ok(decode(o.value), o.status) else o as WireResult<T> }
        return when (route) {
            WireRoute.INSTANCE -> ok(WireJson.json.encodeToString(InstanceResponse.serializer(), InstanceResponse(cards.map { Bytes.toB64(it) }, rotations.map { Bytes.toB64(it) }, if (cards.isEmpty()) setupBlock else null)), decode)
            WireRoute.CLIENT_POLICY -> ok(WireJson.json.encodeToString(ClientPolicy.serializer(), ClientPolicy(emptyMap(), policyKdf, 300, 30, true, 3600, 30, 1, 1, now,
                SignupPolicy(mode, false, true, powBits), false)), decode)
            WireRoute.RECOVERY_PUBKEY -> recoveryPub?.let { pub -> ok(servedRecoveryText(pub), decode) } ?: refuse(404, "not_found")
            WireRoute.SIGNUP_START -> {
                val b = WireJson.json.decodeFromString(SignupStartRequest.serializer(), bodyJson!!)
                val norm = TrustGrammar.emailNorm(b.email) ?: return refuse(400, "invalid_email")
                if (powBits > 0) {
                    val pow = b.pow ?: return refuse(400, "pow_required")
                    val today = WireOnboarding.utcDate(now)
                    val yesterday = WireOnboarding.utcDate(now - 86_400_000L)
                    if (pow.date != today && pow.date != yesterday) return refuse(400, "bad_pow")
                    if (!SignupPow.accepts(crypto, norm, pow.date, pow.nonce, powBits)) return refuse(400, "bad_pow")
                }
                codes[norm] = "482915"
                ok(WireJson.json.encodeToString(SignupStartResponse.serializer(), SignupStartResponse("sent")), decode)
            }
            WireRoute.SIGNUP_VERIFY -> {
                val b = WireJson.json.decodeFromString(SignupVerifyRequest.serializer(), bodyJson!!)
                if (codes[TrustGrammar.emailNorm(b.email)] != b.code) return refuse(400, "bad_code")
                ok(WireJson.json.encodeToString(SignupVerifyResponse.serializer(), SignupVerifyResponse(Bytes.toB64(ByteArray(32) { 4 }), now + 1_800_000)), decode)
            }
            WireRoute.REGISTER -> {
                val b = WireJson.json.decodeFromString(RegisterRequest.serializer(), bodyJson!!)
                val norm = TrustGrammar.emailNorm(b.email)!!
                if (b.auth !is RegisterAuth.Setup && cards.isEmpty()) return refuse(409, "setup_incomplete")
                if (norm in accounts) return refuse(409, "email_taken")
                if (belowFloor(b.kdfParams)) return refuse(400, "kdf_too_weak")
                val pieceId = piece()
                // As the server: an account is made only in the signing form; a body naming an old key is refused.
                if (b.authKey != null || b.authPub == null || b.memberRecovery?.recoveryAuthKey != null) return refuse(400, "bad_auth_pub")
                val a = Account(b.userId, "", b.kdfSalt, b.kdfParams, b.wrappedUvk, b.encryptedIdentitySeed, b.identityPub, b.genesis, b.personalWrap,
                    b.memberRecovery!!, pieceId, authPub = b.authPub)
                if (b.auth is RegisterAuth.Setup) operatorUserId = b.userId
                a.posture = b.recovery.posture
                a.escrowFp = b.recovery.escrow?.fingerprint
                val deviceId = uuid()
                a.devices[deviceId] = b.device.deviceSecret
                accounts[norm] = a
                lastRegister = b
                ok(session(a, deviceId, pieceId), decode)
            }
            WireRoute.PRELOGIN -> {
                val b = WireJson.json.decodeFromString(PreloginRequest.serializer(), bodyJson!!)
                val a = accounts[TrustGrammar.emailNorm(b.email)]
                val purpose = b.purpose ?: AuthProof.LOGIN
                // A nonce is kept only for a known address (and, for a kit's verify, an account with a kit).
                val nonce = if (a != null) proofs.issue(purpose) else proofs.unkept()
                ok(WireJson.json.encodeToString(PreloginResponse.serializer(), PreloginResponse(a?.kdfSalt ?: Bytes.toB64(ByteArray(16) { 1 }), a?.kdfParams ?: KdfParams.DEFAULT,
                    nonce, now + 120_000)), decode)
            }
            WireRoute.ACCOUNT_CHALLENGE -> {
                val b = WireJson.json.decodeFromString(ChallengeRequest.serializer(), bodyJson!!)
                ok(WireJson.json.encodeToString(ChallengeResponse.serializer(), ChallengeResponse(proofs.issue(b.purpose), now + 120_000)), decode)
            }
            WireRoute.LOGIN -> {
                // Only a signed sign-in opens an account: one without the proof is refused, whatever old key it names.
                val p = proof ?: return refuse(401, "invalid_credentials")
                val s = WireJson.json.decodeFromString(SignInLoginRequest.serializer(), bodyJson!!)
                val b = LoginRequest(s.email, "", s.device, s.totp, s.replacesRefreshToken)
                val norm = TrustGrammar.emailNorm(b.email)
                val a = accounts[norm] ?: return refuse(401, "invalid_credentials")
                if (!takesAnySignIn && proofs.signer(p, AuthProof.LOGIN, bodyJson, listOf(norm!! to a.authPub)) == null) return refuse(401, "invalid_credentials")
                if (a.totp != null) {
                    if (b.totp == null) return refuse(401, "totp_required")
                    if (b.totp != a.totp) return refuse(401, "invalid_credentials")
                }
                val known = b.device.deviceId?.let { a.devices[it] == b.device.deviceSecret } ?: false
                if (!known && a.requireLink) return refuse(403, "link_required")
                val deviceId = if (known) b.device.deviceId!! else uuid().also { a.devices[it] = b.device.deviceSecret }
                namedAtSignIn += b.replacesRefreshToken
                if (known && oneSessionPerDevice) live.values.removeAll { it.deviceId == deviceId }
                val named = b.replacesRefreshToken?.let { live[it] }
                if (endsNamedSession && known && named != null && named.userId == a.userId && named.deviceId == deviceId) live.remove(b.replacesRefreshToken)
                ok(session(a, deviceId, null), decode)
            }
            WireRoute.ACCOUNT_STATE_GET -> {
                val a = accounts.values.last()
                ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(a.sealedState, a.stateSeq)), decode)
            }
            WireRoute.ACCOUNT_STATE_PUT -> {
                val a = accounts.values.last()
                val b = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                if (b.baseSeq != a.stateSeq) return refuse(409, "stale_state")
                a.sealedState = b.sealedState
                a.stateSeq++
                ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(a.sealedState, a.stateSeq)), decode)
            }
            WireRoute.ACCOUNT_RECOVERY_PUT -> {
                val b = WireJson.json.decodeFromString(io.silencelen.andvari.core.model.wire.AccountRecoveryPut.serializer(), bodyJson!!)
                // The recovery choice takes the signed proof only: a request without the header is refused like a wrong one.
                val a = (if (proof == null) null else reauthed(route, pathParams, bodyJson, b.currentAuthKey)) ?: return refuse(403, "reauth_failed")
                if (b.posture == "private" && b.escrow != null) return refuse(400, "escrow_not_allowed")
                if (b.posture == "operator" && b.escrow == null) return refuse(400, "bad_escrow")
                if (b.accountState.baseSeq != a.stateSeq) return refuse(409, "stale_state")
                a.sealedState = b.accountState.sealedState
                a.stateSeq++
                a.posture = b.posture
                a.escrowFp = b.escrow?.fingerprint
                ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(a.sealedState, a.stateSeq)), decode)
            }
            WireRoute.ESCROW_SELF -> {
                val b = WireJson.json.decodeFromString(io.silencelen.andvari.core.model.wire.EscrowSelfPut.serializer(), bodyJson!!)
                val a = accounts.values.last()
                val from = a.escrowFp ?: return refuse(409, "escrow_not_due")
                if (io.silencelen.andvari.core.trust.RecoveryRotation.verifyChain(crypto, b.rotations.map { Bytes.fromB64(it) }, instanceId, from, b.fingerprint) != null) {
                    return refuse(409, "escrow_not_due")
                }
                a.escrowFp = b.fingerprint
                ok("{}", decode)
            }
            WireRoute.RECOVERY_SELF_CONFIRM -> {
                val b = WireJson.json.decodeFromString(RecoverySelfConfirmRequest.serializer(), bodyJson!!)
                val a = accounts.values.firstOrNull { it.pieceId == b.pieceId } ?: return refuse(409, "piece_mismatch")
                a.recoveryConfirmed = true
                ok("{}", decode)
            }
            WireRoute.INSTANCE_CARD_PUT -> {
                val b = WireJson.json.decodeFromString(InstanceCardPut.serializer(), bodyJson!!)
                // The card upload takes the signed proof only: a request without the header is refused like a wrong one.
                if (proof == null || reauthed(route, pathParams, bodyJson, b.currentAuthKey) == null) return refuse(403, "reauth_failed")
                val frame = Bytes.fromB64(b.card)
                if (cards.isNotEmpty()) return refuse(409, "card_head_moved")
                val chain = InstanceCard.verifyChain(crypto, listOf(frame))
                if (chain.verdict != null) return refuse(400, "bad_card")
                cards += frame
                ok(WireJson.json.encodeToString(InstanceCardPutResponse.serializer(), InstanceCardPutResponse(0, SignedFrame.hash(crypto, frame))), decode)
            }
            WireRoute.RECOVERY_SELF_VERIFY -> {
                val b = WireJson.json.decodeFromString(RecoveryVerifyRequest.serializer(), bodyJson!!)
                val norm = TrustGrammar.emailNorm(b.email)
                val a = accounts[norm] ?: return refuse(401, "invalid_credentials")
                // Only a signed verify (no recoveryAuthKey) is taken, checked by the kit's public key; its ticket is the
                // commit's nonce. A verify without the proof, or naming the kit's old key, is refused.
                if (proof == null || b.recoveryAuthKey != null) return refuse(401, "invalid_credentials")
                proofs.signer(proof, AuthProof.RECOVERY_VERIFY, bodyJson, listOf(norm!! to a.memberRecovery.recoverySignPub)) ?: return refuse(401, "invalid_credentials")
                val ticket = proofs.issue(AuthProof.RECOVERY_COMMIT).also { kitTickets[it] = a.userId }
                ok(WireJson.json.encodeToString(RecoveryVerifyResponse.serializer(),
                    RecoveryVerifyResponse(a.userId, ticket, a.memberRecovery.recoveryWrappedUvk, a.encryptedIdentitySeed, a.identityPub)), decode)
            }
            WireRoute.RECOVERY_SELF_COMMIT -> {
                val b = WireJson.json.decodeFromString(RecoveryCommitRequest.serializer(), bodyJson!!)
                val signed = kitTickets.remove(b.recoveryTicket) ?: return refuse(401, "invalid_ticket")
                val entry = accounts.entries.firstOrNull { it.value.userId == signed } ?: return refuse(401, "invalid_ticket")
                proofs.signer(proof, AuthProof.RECOVERY_COMMIT, bodyJson, listOf(entry.key to entry.value.memberRecovery.recoverySignPub), nonce = b.recoveryTicket)
                    ?: return refuse(401, "invalid_ticket")
                val a = entry.value
                // As the server: the account comes back only in the signing form; a body naming an old key is refused.
                if (b.newAuthKey != null || b.newAuthPub == null || b.newMemberRecovery?.recoveryAuthKey != null) return refuse(400, "bad_auth_pub")
                if (belowFloor(b.newKdfParams)) return refuse(400, "kdf_too_weak")
                a.authPub = b.newAuthPub
                a.authKey = ""; a.kdfSalt = b.newKdfSalt; a.kdfParams = b.newKdfParams; a.wrappedUvk = b.newWrappedUvk
                a.memberRecovery = b.newMemberRecovery ?: return refuse(400, "recovery_required")
                a.pieceId = piece(); a.recoveryConfirmed = false; a.requireLink = false; a.totp = null
                a.devices.clear()
                live.values.removeAll { it.userId == a.userId }
                val deviceId = uuid()
                a.devices[deviceId] = b.device.deviceSecret
                ok(session(a, deviceId, a.pieceId), decode)
            }
            WireRoute.PASSWORD_CHANGE -> {
                val b = WireJson.json.decodeFromString(io.silencelen.andvari.core.model.wire.PasswordChangeRequest.serializer(), bodyJson!!)
                val a = reauthed(route, pathParams, bodyJson, b.currentAuthKey) ?: return refuse(403, "reauth_failed")
                if (b.newAuthKey != null || b.newAuthPub == null) return refuse(400, "bad_auth_pub")
                if (belowFloor(b.newKdfParams)) return refuse(400, "kdf_too_weak")
                a.authPub = b.newAuthPub
                a.authKey = ""; a.kdfSalt = b.newKdfSalt; a.kdfParams = b.newKdfParams; a.wrappedUvk = b.newWrappedUvk
                ok("{}", decode)
            }
            WireRoute.RECOVERY_SELF_SETUP -> {
                val b = WireJson.json.decodeFromString(io.silencelen.andvari.core.model.wire.RecoverySelfSetupRequest.serializer(), bodyJson!!)
                val a = reauthed(route, pathParams, bodyJson, b.currentAuthKey) ?: return refuse(403, "reauth_failed")
                // As the server: the new kit is stored only in its signing form, so a block without its public sign key is refused.
                val signPub = b.memberRecovery?.recoverySignPub
                if (signPub == null || !io.silencelen.andvari.core.trust.TrustGrammar.isB64_32(signPub)) return refuse(400, "bad_recovery_pub")
                if (b.memberRecovery!!.recoveryAuthKey != null) return refuse(400, "bad_recovery_pub")
                a.memberRecovery = b.memberRecovery!!; a.pieceId = piece(); a.recoveryConfirmed = false
                ok(WireJson.json.encodeToString(io.silencelen.andvari.core.model.wire.RecoverySelfSetupResponse.serializer(),
                    io.silencelen.andvari.core.model.wire.RecoverySelfSetupResponse(a.pieceId)), decode)
            }
            WireRoute.END_SESSION -> {
                val b = WireJson.json.decodeFromString(io.silencelen.andvari.core.model.wire.RefreshRequest.serializer(), bodyJson!!)
                live.remove(b.refreshToken)
                ok("{}", decode)
            }
            WireRoute.ACCOUNT_KEYS -> ok(WireJson.json.encodeToString(AccountKeys.serializer(), keys(accounts.values.last())), decode)
            WireRoute.DEVICES -> {
                val a = accounts.values.last()
                val me = bearer?.let { b -> a.devices.keys.firstOrNull { b.endsWith("-$it") } } ?: lastSessionDevice
                ok(WireJson.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(io.silencelen.andvari.core.model.wire.Device.serializer()),
                    a.devices.keys.map { io.silencelen.andvari.core.model.wire.Device(it, "android", "Pixel", null, now, null, true, "registered", current = it == me) }), decode)
            }
            WireRoute.DEVICE_REVOKE -> {
                val b = WireJson.json.decodeFromString(io.silencelen.andvari.core.model.wire.ReauthRequest.serializer(), bodyJson!!)
                val a = reauthed(route, pathParams, bodyJson, b.currentAuthKey) ?: return refuse(403, "reauth_failed")
                a.devices.remove(pathParams.getValue("deviceId")) ?: return refuse(404, "not_found")
                ok("{}", decode)
            }
            WireRoute.REQUIRE_LINK -> {
                val b = WireJson.json.decodeFromString(io.silencelen.andvari.core.model.wire.RequireLinkPut.serializer(), bodyJson!!)
                val a = reauthed(route, pathParams, bodyJson, b.currentAuthKey) ?: return refuse(403, "reauth_failed")
                a.requireLink = b.enabled
                ok("{}", decode)
            }
            else -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        }
    }

    var lastRegister: RegisterRequest? = null

    /** A CardTrust over this instance, with the origin pinned through the typed-address Trust Gate. */
    suspend fun pinnedTrust(state: DeviceState = MemoryDeviceState()): CardTrust {
        val t = trust(state)
        val gate = t.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS) as FirstPin.NeedsTrustGate
        t.confirmTrustGate(gate.confirm) as FirstPin.Pinned
        return t
    }

    fun trust(state: DeviceState = MemoryDeviceState()) = CardTrust(PinStore(state), TrustCardChainVerifier(crypto), { this }, crypto, null, false)
}
