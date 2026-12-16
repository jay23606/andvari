package io.silencelen.andvari.server

import io.ktor.server.routing.Route
import io.silencelen.andvari.core.model.wire.DeviceHow
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.UpgradeCommitRequest
import io.silencelen.andvari.core.model.wire.UpgradeVerifyResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WirePlatform
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.AuthKeyUpgrade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/**
 * Row 95's body (spec 03 §2.2), as the server reads it. The shared code holds no such type, so no app can build it; the
 * command-line tool keeps its own, the one sender.
 */
@kotlinx.serialization.Serializable
internal data class UpgradeVerifyRequest(val email: String, val authKey: String)

/** The mail sent once an account's sign-in moved to the signing form (spec 03 §2.2). */
const val SIGN_IN_UPGRADED = "sign_in_upgraded"

/** The [SIGN_IN_UPGRADED] mail's value present only when the commit retired an old-form recovery kit. */
const val KIT_RETIRED = "kitRetired"

/**
 * The legacy upgrade (spec 03 §2.2): the operator's command moves an account whose verifier is in the legacy form to
 * the sign-in key, in two steps. Both go through [api], so the client version floor applies before the body is read.
 */
fun Route.upgradeRoutes(s: Services) {
    /**
     * Row 95 `POST /auth/upgrade/verify {email, authKey}`: the email back-off, then one Argon2 verify against the
     * account's verifier when the account is active and in the legacy form, else against the dummy, so an unknown, an
     * inactive and an upgraded account are answered alike (`401 invalid_credentials`). On success only: a single-use
     * ticket bound to the account and to the verifier that passed, and what the command needs to sign the statement.
     */
    api(WireRoute.AUTH_UPGRADE_VERIFY, s, SharedBuckets.login(s.config)) {
        val req = body<UpgradeVerifyRequest>()
        val email = Grammar.requireEmail(req.email)
        // The place in the hashing queue comes BEFORE the address's back-off is reserved: a full queue refuses at once and
        // arms nothing, so a flood that fills the queue can never put a member's address into its back-off.
        val place = ServerCrypto.enterQueue() ?: hashQueueFull()
        try {
        if (!s.loginBackoff.reserve(email)) {
            recordLoginWait(s, email, null, ip, "upgrade")
            rateLimited(60_000)
        }
        class Row(
            val userId: String, val verifier: String, val status: String, val wrappedUvk: String, val seed: String,
            val identityPub: String, val salt: String, val params: String, val twoStep: Boolean,
        )
        val row = s.db.read { c ->
            c.queryOne(
                "SELECT userId,verifier,status,wrappedUvk,encryptedIdentitySeed,identityPub,kdfSalt,kdfParams,totpSecret FROM users WHERE email=?", email,
            ) {
                Row(
                    it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getString(6), it.getString(7),
                    it.getString(8), it.getString(9) != null,
                )
            }
        }
        val legacy = row != null && row.status == "active" && VerifierForm.of(row.verifier) == VerifierForm.LEGACY
        val ok = withContext(Dispatchers.IO) {
            runCatching { place.verify(if (legacy) row!!.verifier else DUMMY_VERIFIER, req.authKey) }.getOrDefault(false)
        }
        if (!legacy || !ok) {
            // The caller proved nothing: counted per caller and period, naming no account ([FailureRows]).
            s.failureRows.note("login_fail", ip)
            unauthorized()
        }
        val r = row!!
        // With two-step sign-in on, the attempt stays counted until the commit's code verifies, as a sign-in's attempt
        // stays counted until its code does: a right password alone never clears the address's back-off.
        if (!r.twoStep) s.loginBackoff.success(email)
        val ticket = s.upgradeTickets.mint(r.userId, r.verifier)
        respond(UpgradeVerifyResponse(B64Url.encode(ticket), r.userId, r.wrappedUvk, r.seed, r.identityPub, r.salt, decodeParams(r.params)))
        } finally {
            place.close()
        }
    }

    /**
     * Row 96 `POST /auth/upgrade/commit {upgradeTicket, newAuthPub, statement, device, totp?}` with a proof by the NEW key
     * (purpose `auth-key-upgrade`, subject the account's address, nonce = the ticket). The ticket is spent by any attempt.
     * A newAuthPub that fails the shared key check ([StoredKeys]) is `400 bad_auth_pub`, after the device's shape.
     * Before any write: the proof (one verify), the 0x0C statement by the account's STORED identity key, bound to the
     * ticket's account, the server's origin, the body's newAuthPub and the ticket, then two-step sign-in as at any
     * sign-in (a wrong code stays counted on the address's sign-in back-off, which row 95 reserved, and counts on the
     * account's two-step lock, [TwoStepLock], whose lock refuses every code here as at a sign-in). Every failure is
     * the one `401 invalid_credentials`. Then one transaction: the verifier swaps to the signing form only while it is
     * still the one the ticket passed (`401 invalid_credentials` otherwise, audited `credential_changed`); every other
     * session of the account ends; the account's kit tickets are dropped and an old-form kit row is retired (a value
     * that never matches); then the device, as at a sign-in ([knownRowOf]): a `deviceId` that names a known device of
     * the account (its row, not revoked, whose kept secret hash is `SHA-256(deviceSecret)`) keeps that row and the
     * session lands on it, with no new row and no link rule (the row's own earlier sessions ended with every other);
     * for any other device, where the account asks new devices to be linked, the answer is `403 link_required` and no
     * device or session is made, else a new device and its session. A session on a browser's row is a web session (the
     * row's kind decides, as at a sign-in). Audited `proof_upgrade`; mail [SIGN_IN_UPGRADED], which names the device as
     * known or new. Both answers carry `kitRetired: true` when an old-form kit was retired, and leave it out otherwise.
     */
    api(WireRoute.AUTH_UPGRADE_COMMIT, s, SharedBuckets.UPGRADE_COMMIT) {
        val raw = rawBody()
        val tree = jsonOf(raw) as? JsonObject ?: badRequest(WireErrors.BAD_REQUEST)
        // The ticket is taken first, so a refused attempt of any kind spends it.
        val ticket = (tree["upgradeTicket"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { B64Url.decodeExact(it, 32) }
        val entry = ticket?.let { s.upgradeTickets.take(it) }
        val req = try {
            WireJson.json.decodeFromJsonElement(UpgradeCommitRequest.serializer(), tree)
        } catch (_: Throwable) {
            badRequest(WireErrors.BAD_REQUEST)
        }
        Grammar.requirePlatform(req.device.platform)
        Grammar.requireText(req.device.name, "device")
        val secretHash = deviceSecretHash(req.device.deviceSecret) ?: badRequest(WireErrors.badField("device"))
        // The new key passes the shared key check before anything else is looked at (the ticket is already spent).
        if (StoredKeys.signPub(req.newAuthPub) == null) badRequest(WireErrors.BAD_AUTH_PUB)

        class Account(val email: String, val status: String, val totpSecret: String?, val totpLastStep: Long, val identityPub: String)
        val account = entry?.let { e ->
            s.db.read { c ->
                c.queryOne("SELECT email,status,totpSecret,totpLastStep,identityPub FROM users WHERE userId=?", e.userId) {
                    Account(it.getString(1), it.getString(2), it.getString(3), it.getLong(4), it.getString(5))
                }
            }
        }
        val live = account != null && account.status == "active"
        val newPub = VerifierForm.signingKey(VerifierForm.PREFIX + req.newAuthPub)
        val origin = s.config.canonicalOrigin
        val proofOk = SignInProof.check(
            s.proofNonces, now, call.request.headers[SignInProof.HEADER], AuthKeyUpgrade.LITERAL, origin, account?.email ?: "",
            entry?.userId, if (live) newPub else null, null, raw,
            takeNonce = { n -> entry != null && MessageDigest.isEqual(n, ticket) },
        )
        val frame = B64Url.decodeStrict(req.statement)
        val accepted = proofOk && frame != null &&
            UpgradeStatement.check(frame, account!!.identityPub, entry!!.userId, origin, req.newAuthPub, B64Url.encode(ticket!!))
        if (!accepted) {
            // A ticket the server does not know (spent, expired or made up): the caller proved nothing, so the refusal is
            // counted per caller and period, naming no account ([FailureRows]). A known ticket keeps its own row.
            if (entry == null) {
                s.failureRows.note("login_fail", ip)
            } else {
                s.db.tx { c -> s.audit.on(c, "login_fail", entry.userId, null, ip, "upgrade") }
            }
            unauthorized()
        }
        val userId = entry!!.userId
        val a = account!!
        if (a.totpSecret != null) {
            val code = req.totp ?: unauthorized(WireErrors.TOTP_REQUIRED)
            val step = TotpCheck.verify(a.totpSecret, code, a.totpLastStep, now)
            // The sign-in's own two-step lock (§2.3): counted the same way, and while it holds every code is refused here
            // too, a right one included, before anything is written. The lock's read and the consume or the counted
            // refusal are one transaction; the answer comes after it.
            val consumed = s.db.tx { c -> TwoStepLock.decide(s, c, userId, step, "login_fail", ip) }
            if (!consumed) unauthorized()
            s.loginBackoff.success(a.email)
        }
        val clientVersion = call.declaredClientVersion()
        val clientPlatform = headerPlatform ?: req.device.platform
        val result = s.db.tx { c ->
            val swapped = c.exec(
                "UPDATE users SET verifier=? WHERE userId=? AND verifier=? AND status='active'",
                VerifierForm.PREFIX + req.newAuthPub, userId, entry.verifier,
            )
            if (swapped != 1) {
                s.audit.on(c, "login_fail", userId, null, ip, "credential_changed")
                return@tx Result.failure(ApiException(401, WireErrors.INVALID_CREDENTIALS))
            }
            s.sessions.revokeAllOf(c, userId)
            // A kit ticket taken under the old sign-in form is void from here on (its commit also re-checks the verifier).
            s.recoveryTickets.dropAllOf(userId)
            // The old-form kit stops with the old sign-in, for good: its row keeps a value that never matches, so a
            // later write of an old-form sign-in verifier cannot bring it back, and the account no longer reads as having
            // a confirmed kit (the same as no kit). A kit in the signing form stays, confirmed or not as it was.
            val kit = c.queryOne("SELECT recoveryVerifier FROM member_recovery WHERE userId=?", userId) { it.getString(1) }
            val kitRetired = kit != null && VerifierForm.of(kit) == VerifierForm.LEGACY
            if (kitRetired) {
                // Its piece id is replaced by a fresh one nobody was ever given (the column holds no empty value) and its
                // setup device is dropped, so nothing that named the old kit confirms the row again.
                c.exec(
                    "UPDATE member_recovery SET recoveryVerifier=?, pieceId=?, setupDeviceId=NULL WHERE userId=?",
                    VerifierForm.RETIRED, ServerCrypto.newToken(), userId,
                )
                c.exec("UPDATE users SET recoveryConfirmed=0 WHERE userId=?", userId)
            }
            // The mail names the old kit only when this commit retired one.
            val kitVars = if (kitRetired) mapOf(KIT_RETIRED to "1") else emptyMap()
            // The device, as at a sign-in ([knownRowOf]): a known device of the account keeps its row, so no row is made
            // and the link rule does not hold it; its own earlier sessions ended above with every other.
            val knownRow = knownRowOf(c, userId, req.device.deviceId, secretHash)
            val known = knownRow?.first
            // The commit hands out a session, so it keeps the account's rule that new devices are linked, as a sign-in
            // does: for any device that is not a known one, the swap stands, every session has ended, and the answer is
            // the link-required one with no session.
            val linkRequired = known == null && c.queryOne("SELECT requireLink FROM users WHERE userId=?", userId) { it.bool("requireLink") } == true
            if (linkRequired) {
                s.audit.on(c, "proof_upgrade", userId, null, ip)
                s.audit.on(c, "login_fail", userId, null, ip, "link_required")
                notify(s, c, userId, SIGN_IN_UPGRADED, vars = kitVars)
                afterCommit(c) { s.notifier.notifyRevokedUser(userId) }
                return@tx Result.failure(
                    ApiException(403, WireError(WireErrors.LINK_REQUIRED, ApiException.defaultMessage(403), kitRetired = true.takeIf { kitRetired })),
                )
            }
            val deviceId = known ?: s.sessions.createDevice(c, userId, req.device.platform, req.device.name, DeviceHow.PASSWORD, secretHash, clientVersion)
            // The row's kind decides, not the caller's word, as at a sign-in: a browser's row is one made as `web`.
            val browserRow = (knownRow?.second ?: req.device.platform) == WirePlatform.WEB
            val sessionPlatform = if (browserRow) WirePlatform.WEB else clientPlatform
            if (known != null) landOnKnownRow(c, deviceId, now, clientVersion)
            val issued = s.sessions.issue(c, userId, deviceId, sessionPlatform, passwordLogin = true)
            s.audit.on(c, "proof_upgrade", userId, deviceId, ip)
            notify(s, c, userId, SIGN_IN_UPGRADED, MailDevices.of(c, deviceId, isNew = known == null), kitVars)
            afterCommit(c) { s.notifier.notifyRevokedUserExceptSession(userId, issued.sessionId) }
            Result.success(sessionResponse(c, s.config, userId, issued).copy(kitRetired = true.takeIf { kitRetired }))
        }
        respond(SessionResponse.serializer(), result.getOrThrow())
    }
}
