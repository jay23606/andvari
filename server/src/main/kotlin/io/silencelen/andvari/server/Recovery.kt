package io.silencelen.andvari.server

import io.ktor.server.routing.Route
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.model.wire.AccountRecoveryPut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.DeviceHow
import io.silencelen.andvari.core.model.wire.EscrowSelfPut
import io.silencelen.andvari.core.model.wire.EscrowUpload
import io.silencelen.andvari.core.model.wire.MemberRecoveryBlock
import io.silencelen.andvari.core.model.wire.NewDevice
import io.silencelen.andvari.core.model.wire.PasswordChangeRequest
import io.silencelen.andvari.core.model.wire.RecoveryCommitRequest
import io.silencelen.andvari.core.model.wire.RecoveryPosture
import io.silencelen.andvari.core.model.wire.RecoverySelfConfirmRequest
import io.silencelen.andvari.core.model.wire.RecoverySelfSetupRequest
import io.silencelen.andvari.core.model.wire.RecoverySelfSetupResponse
import io.silencelen.andvari.core.model.wire.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.sql.Connection
import java.util.concurrent.ConcurrentHashMap

/**
 * The single-use, user-bound recovery tickets of spec 03 §12, in memory only (5 minutes). A ticket is bound to the
 * kit's verifier AND the account's sign-in verifier as they were when it was minted: the commit refuses it unless
 * both are unchanged.
 */
class RecoveryTickets(private val clock: Clock, private val ttlMs: Long = 5 * 60_000L) {
    data class Redeemed(val userId: String, val recoveryVerifier: String, val accountVerifier: String)

    private class Entry(val redeemed: Redeemed, val expiresAt: Long)
    private val map = ConcurrentHashMap<String, Entry>()

    fun mint(userId: String, recoveryVerifier: String, accountVerifier: String): String {
        val t = clock.now()
        map.entries.removeIf { it.value.expiresAt <= t }
        val token = ServerCrypto.newToken()
        map[ServerCrypto.hashToken(token)] = Entry(Redeemed(userId, recoveryVerifier, accountVerifier), t + ttlMs)
        return token
    }

    /** Consume [token]: what it was minted against, or null. */
    fun redeem(token: String): Redeemed? {
        val e = map.remove(ServerCrypto.hashToken(token)) ?: return null
        // Expiry is exclusive (spec 03 §0.1): valid while now < expiresAt.
        return if (clock.now() < e.expiresAt) e.redeemed else null
    }

    /** Drops every live ticket of [userId] (the account's sign-in moved to another form). */
    fun dropAllOf(userId: String) {
        map.entries.removeIf { it.value.redeemed.userId == userId }
    }
}

private val DUMMY_RECOVERY: String by lazy { ServerCrypto.DUMMY_RECOVERY_VERIFIER }

/**
 * The credential reset both recovery commits share (spec 03 §12, §18.5), inside [c]: the new verifier,
 * salt, params and `wrappedUvk`; the member-recovery row REPLACED (new `pieceId`, `recoveryConfirmed = 0`),
 * so the old kit stops working at once; every session revoked; **the `deviceSecret` hash of every earlier
 * device of the account cleared**, deliberately: after a recovery no earlier device is a known device
 * (§16.8), so each must sign in as new (and pass `requireLink` if it is turned on again); every pending
 * assisted-recovery request cancelled; `requireLink` and two-step sign-in cleared, and the two-step lock lifted (an
 * unlock event, [TwoStepLock.unlock]; [ip] is the caller's, for its row); the new device
 * (`how = recovered`) and its session. Emails `recovery_applied`, and `two_step_off` /
 * `require_link_cleared` where they apply. Returns the session answer with the new piece id. The new sign-in key and the
 * new kit key are stored in the signing form only ([ResetBody.verifier], [ResetBody.kitVerifier]), never a legacy verifier.
 */
fun commitRecovery(
    s: Services, c: Connection, userId: String, reset: ResetBody, salt: String, params: io.silencelen.andvari.core.crypto.KdfParams,
    wrappedUvk: String, device: NewDevice, clientPlatform: String, clientVersion: String?,
    how: String, ip: String?,
): SessionResponse {
    val nowMs = s.clock.now()
    // Inside the commit's own transaction: a disable that lands between a route's pre-check and
    // here still refuses the commit, for the kit commit and the assisted commit alike.
    val status = c.queryOne("SELECT status FROM users WHERE userId=?", userId) { it.getString(1) }
    if (status != "active") badRequest(WireErrors.RECOVERY_ACCOUNT_NOT_ACTIVE)
    val (totpWasOn, linkWasOn) = c.queryOne("SELECT totpSecret,requireLink FROM users WHERE userId=?", userId) { (it.getString(1) != null) to it.bool("requireLink") }!!
    c.exec(
        """UPDATE users SET verifier=?, kdfSalt=?, kdfParams=?, wrappedUvk=?, recoveryConfirmed=0, requireLink=0,
             totpSecret=NULL, totpPendingSecret=NULL, totpEnrolledAt=NULL, totpLastStep=0 WHERE userId=?""",
        reset.verifier, salt, encodeParams(params), wrappedUvk, userId,
    )
    s.sessions.revokeAllOf(c, userId)
    // Both recovery commits are unlock events of the two-step lock (§2.3); the waiting secret was cleared above.
    TwoStepLock.unlock(s, c, userId, null, ip, "recovery")
    afterCommit(c) { s.totpPending.clear(userId) }
    // Intended, not an accident: a recovery makes every earlier device unknown (spec 03 §16.8), so a device
    // that was signed in before it must pass "New devices must be linked" and the new_device notice again.
    c.exec("UPDATE devices SET deviceSecretHash=NULL WHERE userId=?", userId)
    // Every request still pending is void after a recovery (and the assisted commit deletes its own after this).
    Assisted.cancelPending(c, userId, nowMs)
    // The recovery completed, so the address's mailbox values have done their work (spec 03 §18.1).
    Assisted.forgetMailboxValuesOf(c, s.config, userId)
    val deviceId = s.sessions.createDevice(c, userId, device.platform, device.name, DeviceHow.RECOVERED, reset.secretHash, clientVersion)
    val pieceId = ServerCrypto.newToken()
    c.exec(
        """INSERT INTO member_recovery(userId,recoveryWrappedUvk,recoveryVerifier,pieceId,setupDeviceId,updatedAt) VALUES(?,?,?,?,?,?)
           ON CONFLICT(userId) DO UPDATE SET recoveryWrappedUvk=excluded.recoveryWrappedUvk, recoveryVerifier=excluded.recoveryVerifier,
             pieceId=excluded.pieceId, setupDeviceId=excluded.setupDeviceId, updatedAt=excluded.updatedAt""",
        userId, reset.kit.recoveryWrappedUvk, reset.kitVerifier, pieceId, deviceId, nowMs,
    )
    val issued = s.sessions.issue(c, userId, deviceId, clientPlatform, passwordLogin = true)
    // The recovering device by the server's own words for it and its name in the narrow form a mail shows (MailDevices).
    notify(s, c, userId, "recovery_applied", MailDevices.of(c, deviceId, isNew = true), mapOf("how" to how))
    // `how` tells the mail rule which commit sent them (MailTemplates.carriesAccountId); neither template prints it.
    if (totpWasOn) notify(s, c, userId, "two_step_off", vars = mapOf("why" to "Your account was recovered, which turns two-step sign-in off.", "how" to how))
    if (linkWasOn) notify(s, c, userId, "require_link_cleared", vars = mapOf("how" to how))
    afterCommit(c) { s.notifier.notifyRevokedUserExcept(userId, deviceId) }
    return sessionResponse(c, s.config, userId, issued, pieceId)
}

/**
 * A checked credential reset: the stored signing forms of the new sign-in key ([verifier]) and of the new kit key
 * ([kitVerifier]), the kit block, and the new device's secret hash.
 */
class ResetBody(val verifier: String, val kit: MemberRecoveryBlock, val kitVerifier: String, val secretHash: String)

/**
 * Shape checks of a credential reset's body (spec 03 §12, §18.5), in order: KDF floor and shape, salt, the kit block's
 * wrap (`400 recovery_required`), the new sign-in key `newAuthPub` (`400 bad_auth_pub`), the new kit key
 * `recoverySignPub` (`400 bad_recovery_pub`), the wrap and the device. A body that names only the old keys
 * (`newAuthKey`, `recoveryAuthKey`) is refused at the key it lacks.
 */
fun checkResetBody(s: Services, newAuthPub: String?, salt: String, params: io.silencelen.andvari.core.crypto.KdfParams, wrappedUvk: String, mr: MemberRecoveryBlock?, device: NewDevice): ResetBody {
    s.policy.requireWrapKdf(params)
    s.policy.requireKdfSalt(salt)
    if (!kitWrapOk(mr)) badRequest(WireErrors.RECOVERY_REQUIRED)
    val verifier = StoredKeys.signingForm(newAuthPub ?: "") ?: badRequest(WireErrors.BAD_AUTH_PUB)
    val (kit, kitVerifier) = requireSigningKit(mr)
    Grammar.requireB64(wrappedUvk, "newWrappedUvk", Caps.KEY_ENVELOPE)
    Grammar.requirePlatform(device.platform)
    Grammar.requireText(device.name, "device")
    val secretHash = deviceSecretHash(device.deviceSecret) ?: badRequest(WireErrors.badField("device"))
    return ResetBody(verifier, kit, kitVerifier, secretHash)
}

fun Route.recoveryRoutes(s: Services) {
    /**
     * `PUT /account/password` (spec 03 §3), session†: the verify-then-write is a compare-and-swap on the
     * credential (`401 credential_changed` when it changed in between, decided before the account's status and the
     * session; an account disabled or deleted in between, or this session ended in between, answers
     * `401 invalid_credentials`, spec 03 section 0.1); every other session is revoked;
     * a waiting two-step secret is cleared; it is an unlock event of the two-step lock ([TwoStepLock]);
     * `password_changed` is sent. The UVK is unchanged, so the escrow and the kit stay valid.
     */
    api(WireRoute.PASSWORD_CHANGE, s, Bucket.devicePerMinute("password_change", 5)) {
        val proved = proofBody(auditType = "password_change_fail")
        // After the proof, before the body is read: an old sign-in key named anywhere is refused, nothing stored.
        refuseOldSignInKeys(jsonOf(proved.body))
        val req = decodeOf<PasswordChangeRequest>(proved.body)
        val verifier = proved.verifier
        s.policy.requireWrapKdf(req.newKdfParams)
        s.policy.requireKdfSalt(req.newKdfSalt)
        // The new sign-in key in the signing form only (spec 03 §2.2): a body with only the old newAuthKey is refused.
        val newVerifier = StoredKeys.signingForm(req.newAuthPub ?: "") ?: badRequest(WireErrors.BAD_AUTH_PUB)
        Grammar.requireB64(req.newWrappedUvk, "newWrappedUvk", Caps.KEY_ENVELOPE)
        val principal = p
        s.raceHook?.invoke("password.afterGate")
        val r = s.db.tx { c ->
            // The stored credential first: a password change or a recovery committed in between ends this session too,
            // and it is answered as the change it is.
            val (still, status) = c.queryOne("SELECT verifier,status FROM users WHERE userId=?", principal.userId) { it.getString(1) to it.getString(2) } ?: (null to null)
            if (still != null && still != verifier) return@tx false
            // Then the account: one disabled or deleted in between, which ends every session too, is answered as at the
            // start of every request (spec 03 section 0.1), with nothing written.
            if (status != "active") unauthorized()
            // Then the session: one ended since the check, in any way (for example this device removed, or the account
            // signed out everywhere), answers 401 invalid_credentials, the answer at the start of every request (spec
            // 03 section 0.1), with nothing written.
            if (!s.sessions.sessionLive(c, principal.sessionId)) unauthorized()
            val n = c.exec(
                "UPDATE users SET verifier=?, kdfSalt=?, kdfParams=?, wrappedUvk=? WHERE userId=? AND verifier=? AND status='active'",
                newVerifier, req.newKdfSalt, encodeParams(req.newKdfParams), req.newWrappedUvk, principal.userId, verifier,
            )
            if (n != 1) return@tx false
            s.sessions.revokeAllOf(c, principal.userId, exceptSessionId = principal.sessionId)
            Assisted.cancelPending(c, principal.userId, now)
            // A waiting two-step secret is cleared, and the change is an unlock event of the two-step lock (§2.3).
            c.exec("UPDATE users SET totpPendingSecret=NULL WHERE userId=?", principal.userId)
            TwoStepLock.unlock(s, c, principal.userId, principal.deviceId, ip, "password_change")
            s.audit.on(c, "password_change", principal.userId, principal.deviceId, ip)
            notify(s, c, principal.userId, "password_changed", MailDevices.of(c, principal.deviceId))
            // The notice follows the revocation, session by session: every other session's sockets, on this device too.
            afterCommit(c) { s.notifier.notifyRevokedUserExceptSession(principal.userId, principal.sessionId) }
            true
        }
        if (!r) unauthorized(WireErrors.CREDENTIAL_CHANGED)
        s.totpPending.clear(principal.userId)
        // Spec 04 §3: the committed UPDATE replaced the password wrap of the account key (and the change dropped the sealed
        // answer of any request it voided), so the write-ahead file is flushed and truncated before the answer. A refusal
        // above wrote nothing, so it needs none.
        s.db.checkpointTruncate()
        ok()
    }

    /**
     * `PUT /account/recovery` (spec 03 §3.1), session†. Checks, in order: the password proof; the posture
     * (`escrow_not_allowed`, `operator_recovery_unavailable`, `bad_escrow`); the account state's
     * compare-and-set (`409 stale_state`). Then one transaction: the escrow change (`private` deletes it,
     * `operator` stores or replaces it), the mirror, and the sealed state; after every change, the WAL truncate of
     * spec 04 §3. `recovery_changed`; audited.
     */
    api(WireRoute.ACCOUNT_RECOVERY_PUT, s) {
        val req = decodeOf<AccountRecoveryPut>(proofBody().body)
        checkSealedState(req.accountState.sealedState)
        val principal = p
        val resp: AccountStateResponse = s.db.tx { c ->
            val (old, role, email) = c.queryOne("SELECT recovery,role,email FROM users WHERE userId=?", principal.userId) {
                Triple(it.getString(1), it.getString(2), it.getString(3))
            }!!
            // No recovery copy for an account recovery-cli cannot anchor: a stored genesis that is not version 3 (spec 03 §3.1).
            val genesisV2 = !storedGenesisIsVersion3(c.queryOne("SELECT genesis FROM users WHERE userId=?", principal.userId) { it.getString(1) })
            checkPosture(s, c, req.posture, req.escrow, isOperatorAccount = role == "operator", emailNorm = email, storedGenesisV2 = genesisV2)
            val st = putAccountState(c, principal.userId, req.accountState, now)
            if (req.posture == RecoveryPosture.PRIVATE) {
                c.exec("DELETE FROM escrow WHERE userId=?", principal.userId)
                Assisted.cancelPending(c, principal.userId, now)
                // The address's mailbox values open requests the operator can take, and in this posture there are none
                // (spec 03 §18.1): they are forgotten. A password change keeps them (they open nothing but one more request).
                Assisted.forgetMailboxValuesOf(c, s.config, principal.userId)
            } else {
                val e = req.escrow!!
                c.exec(
                    "INSERT INTO escrow(userId,sealed,fingerprint,updatedAt) VALUES(?,?,?,?) ON CONFLICT(userId) DO UPDATE SET sealed=excluded.sealed, fingerprint=excluded.fingerprint, updatedAt=excluded.updatedAt",
                    principal.userId, e.sealed, e.fingerprint, now,
                )
            }
            c.exec("UPDATE users SET recovery=? WHERE userId=?", req.posture, principal.userId)
            s.audit.on(c, "account_recovery_change", principal.userId, principal.deviceId, ip, "posture=${req.posture}")
            notify(s, c, principal.userId, "recovery_changed", MailDevices.of(c, principal.deviceId), mapOf("old" to old, "new" to req.posture))
            st
        }
        // Spec 04 §3: every change is followed by the write-ahead truncate, so that neither a replaced or deleted recovery
        // copy nor a sealed answer that a switch to private dropped stays in the write-ahead file.
        s.db.checkpointTruncate()
        respond(resp)
    }

    /**
     * `PUT /escrow/self` (spec 03 §3.2), **R**: a re-seal after rotation statements signed offline by the
     * outgoing recovery seed. The posture mirror is `operator` (`400 escrow_not_allowed`); the blob's shape
     * (`400 bad_escrow`); the chain from the current escrow's fingerprint to the new one (`409 escrow_not_due`,
     * also for an empty list). The new blob replaces the old one. Audited `escrow_self_reseal`.
     */
    api(WireRoute.ESCROW_SELF, s, Bucket.devicePerMinute("escrow_self", 10)) {
        val req = body<EscrowSelfPut>()
        val principal = p
        s.db.tx { c ->
            val (posture, email) = c.queryOne("SELECT recovery,email FROM users WHERE userId=?", principal.userId) { it.getString(1) to it.getString(2) }!!
            if (posture != RecoveryPosture.OPERATOR) badRequest(WireErrors.ESCROW_NOT_ALLOWED)
            val upload = EscrowUpload(req.sealed, req.fingerprint)
            if (!escrowShapeOk(upload)) badRequest(WireErrors.BAD_ESCROW)
            // A re-seal is the new form too, so a new copy is never replaced by an old one (spec 04 §3).
            EscrowCopy.requireCurrentForm(upload, email)
            // Only now the rotations (§3.2's order): more than 64, an empty list, a frame that does not even
            // decode and a chain that does not link are all the same 409.
            if (req.rotations.isEmpty() || req.rotations.size > 64) conflict(WireErrors.ESCROW_NOT_DUE)
            val frames = req.rotations.map { frameBytesOrNull(it) ?: conflict(WireErrors.ESCROW_NOT_DUE) }
            val currentFp = c.queryOne("SELECT fingerprint FROM escrow WHERE userId=?", principal.userId) { it.getString(1) } ?: conflict(WireErrors.ESCROW_NOT_DUE)
            if (!s.trust.verifyRotationChain(frames, s.instance.instanceId(c), currentFp, req.fingerprint)) conflict(WireErrors.ESCROW_NOT_DUE)
            c.exec("UPDATE escrow SET sealed=?, fingerprint=?, updatedAt=? WHERE userId=?", req.sealed, req.fingerprint, now, principal.userId)
            s.audit.on(c, "escrow_self_reseal", principal.userId, principal.deviceId, ip)
        }
        s.db.checkpointTruncate()
        ok()
    }

    /**
     * `POST /recovery/self/verify` (spec 03 §12), phase 1: per-IP only, and NOTHING else (no email backoff:
     * a per-account counter on the last-resort path would lock the victim out). An unknown address, a known
     * one with no kit row, and a wrong key all run a full verify and answer the uniform `401`.
     *
     * A kit row in the signing form opens only with a proof (spec 03 §12): the body is `{email}`, the `X-Andvari-Proof`
     * header carries a prelogin nonce of purpose `recovery-verify`, the subject is the address, and the one strict verify
     * runs against the kit's stored key (the dummy key for every other case). A body that sends `recoveryAuthKey` takes
     * the old road, which opens only a legacy kit row of a legacy account; it never opens a kit in the signing form.
     */
    api(WireRoute.RECOVERY_SELF_VERIFY, s, SharedBuckets.RECOVERY_VERIFY) {
        val raw = rawBody()
        val tree = jsonOf(raw) as? JsonObject ?: badRequest(WireErrors.BAD_REQUEST)
        val typed = (tree["email"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: badRequest(WireErrors.BAD_REQUEST)
        val oldKey = when (val v = tree["recoveryAuthKey"]) {
            null -> null
            is JsonPrimitive -> v.takeIf { it.isString }?.content ?: badRequest(WireErrors.BAD_REQUEST)
            else -> badRequest(WireErrors.BAD_REQUEST)
        }
        val email = Grammar.emailOrNull(typed)
        val row = email?.let { e ->
            s.db.read { c ->
                c.queryOne(
                    """SELECT u.userId,u.encryptedIdentitySeed,u.identityPub,m.recoveryWrappedUvk,m.recoveryVerifier,u.verifier,u.role
                       FROM users u JOIN member_recovery m ON m.userId=u.userId WHERE u.email=?""",
                    e,
                ) { listOf(it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getString(6), it.getString(7)) }
            }
        }
        // A kit's recoveryAuthKey opens only while BOTH the kit row and the account's verifier are in the legacy form:
        // once the account signs with a key, its old kit stops; a kit row in the signing form never takes the key.
        val ok = if (oldKey != null) {
            val legacyKit = row != null && VerifierForm.of(row[4]) == VerifierForm.LEGACY && VerifierForm.of(row[5]) == VerifierForm.LEGACY
            // A place in the hashing queue, or the same refusal for every address while the queue is full.
            val place = ServerCrypto.enterQueue() ?: hashQueueFull()
            val opened = try {
                withContext(Dispatchers.IO) {
                    runCatching { place.verify(if (legacyKit) row!![4] else DUMMY_RECOVERY, oldKey) }.getOrDefault(false)
                }
            } finally {
                place.close()
            }
            legacyKit && opened
        } else {
            val pub = row?.let { VerifierForm.signingKey(it[4]) }
            SignInProof.check(
                s.proofNonces, s.clock.now(), call.request.headers[SignInProof.HEADER], PreloginPurpose.RECOVERY_VERIFY,
                s.config.canonicalOrigin, email ?: typed, row?.get(0), pub, null, raw,
            )
        }
        if (row == null || !ok) {
            s.failureRows.note("recovery_self_verify_fail", ip)
            unauthorized()
        }
        val ticket = s.recoveryTickets.mint(row[0], row[4], row[5])
        // The account's role from the row read above (spec 03 §12): where the operator account never opens, the client
        // refuses it here, before the kit opens anything.
        respond(RecoveryVerifyResponse(row[0], ticket, row[3], row[1], row[2], role = row[6]))
    }

    /**
     * `POST /recovery/self/commit` (spec 03 §12), phase 2: the ticket (consumed; `401 invalid_ticket`), an
     * active account (`400 recovery_account_not_active`), the KDF and kit checks, then [commitRecovery].
     * Audited `recovery_self_commit`.
     *
     * A ticket a kit in the signing form was given needs that kit's proof (spec 03 §12): purpose `recovery-commit`, the
     * subject the account's address, and as its nonce the ticket's own 32 bytes, so a ticket seen on its way cannot be
     * spent without the kit. A wrong or missing proof is the same `401 invalid_ticket` (the ticket is spent). A ticket of
     * a legacy kit commits on the ticket alone. Either way the new sign-in key and the new kit are stored in the signing
     * form ([checkResetBody]).
     */
    api(WireRoute.RECOVERY_SELF_COMMIT, s, SharedBuckets.RECOVERY_COMMIT) {
        val raw = rawBody()
        // Before the ticket is spent: an old sign-in key named anywhere in the body is refused, nothing stored.
        refuseOldSignInKeys(jsonOf(raw))
        val req = decodeOf(RecoveryCommitRequest.serializer(), raw)
        val redeemed = s.recoveryTickets.redeem(req.recoveryTicket) ?: unauthorized(WireErrors.INVALID_TICKET)
        val userId = redeemed.userId
        val kitPub = VerifierForm.signingKey(redeemed.recoveryVerifier)
        if (kitPub != null) {
            val ticketBytes = B64Url.decodeExact(req.recoveryTicket, 32)
            val email = s.db.read { c -> c.queryOne("SELECT email FROM users WHERE userId=?", userId) { it.getString(1) } } ?: ""
            val proved = SignInProof.check(
                s.proofNonces, s.clock.now(), call.request.headers[SignInProof.HEADER], AuthProof.RECOVERY_COMMIT,
                s.config.canonicalOrigin, email, userId, kitPub, null, raw,
                takeNonce = { n -> ticketBytes != null && n.contentEquals(ticketBytes) },
            )
            if (!proved) unauthorized(WireErrors.INVALID_TICKET)
        }
        val active = s.db.read { c -> c.queryOne("SELECT status FROM users WHERE userId=?", userId) { it.getString(1) } } == "active"
        if (!active) badRequest(WireErrors.RECOVERY_ACCOUNT_NOT_ACTIVE)
        val reset = checkResetBody(s, req.newAuthPub, req.newKdfSalt, req.newKdfParams, req.newWrappedUvk, req.newMemberRecovery, req.device)
        val clientVersion = call.declaredClientVersion()
        val resp = s.db.tx { c ->
            // The kit the ticket was minted against must still be the account's (a concurrent commit replaced it otherwise),
            // and so must the account's sign-in verifier (a password change or an upgrade in between voids the ticket).
            val still = c.queryOne("SELECT recoveryVerifier FROM member_recovery WHERE userId=?", userId) { it.getString(1) }
            val account = c.queryOne("SELECT verifier FROM users WHERE userId=?", userId) { it.getString(1) }
            if (still != redeemed.recoveryVerifier || account != redeemed.accountVerifier) unauthorized(WireErrors.INVALID_TICKET)
            val r = commitRecovery(s, c, userId, reset, req.newKdfSalt, req.newKdfParams, req.newWrappedUvk, req.device,
                headerPlatform ?: req.device.platform, clientVersion, "with your recovery kit", ip)
            s.audit.on(c, "recovery_self_commit", userId, r.deviceId, ip)
            r
        }
        // Spec 04 §3: the commit replaced the password wrap and the kit's wrap of the account key (and dropped the sealed
        // answer of any request it voided), so the write-ahead file is flushed and truncated before the answer.
        s.db.checkpointTruncate()
        respond(SessionResponse.serializer(), resp)
    }

    /**
     * `PUT /recovery/self-setup` (spec 03 §12), session†, bucket `recovery_setup` 5/min per device: rotate the kit. A fresh `pieceId`, the committing
     * device, and `recoveryConfirmed` back to 0. Audited `recovery_self_setup`. The kit is stored in the signing form from
     * `memberRecovery.recoverySignPub` (`400 bad_recovery_pub` when it is missing or malformed), so a kit made right after
     * an upgrade opens at row 32 with its proof. A body that names an old sign-in key anywhere is `400 old_sign_in_key`.
     */
    api(WireRoute.RECOVERY_SELF_SETUP, s, Bucket.devicePerMinute("recovery_setup", 5)) {
        val proved = proofBody(auditType = "recovery_self_setup_fail")
        // After the proof, before the body is read: an old sign-in key named anywhere is refused, nothing stored.
        refuseOldSignInKeys(jsonOf(proved.body))
        val req = decodeOf<RecoverySelfSetupRequest>(proved.body)
        val (kit, recoveryVerifier) = requireSigningKit(req.memberRecovery)
        val principal = p
        val pieceId = ServerCrypto.newToken()
        s.db.tx { c ->
            c.exec(
                """INSERT INTO member_recovery(userId,recoveryWrappedUvk,recoveryVerifier,pieceId,setupDeviceId,updatedAt) VALUES(?,?,?,?,?,?)
                   ON CONFLICT(userId) DO UPDATE SET recoveryWrappedUvk=excluded.recoveryWrappedUvk, recoveryVerifier=excluded.recoveryVerifier,
                     pieceId=excluded.pieceId, setupDeviceId=excluded.setupDeviceId, updatedAt=excluded.updatedAt""",
                principal.userId, kit.recoveryWrappedUvk, recoveryVerifier, pieceId, principal.deviceId, now,
            )
            c.exec("UPDATE users SET recoveryConfirmed=0 WHERE userId=?", principal.userId)
            s.audit.on(c, "recovery_self_setup", principal.userId, principal.deviceId, ip)
        }
        // Spec 04 §3: the new kit replaced the old kit's wrap of the account key, so the write-ahead file is flushed and
        // truncated before the answer.
        s.db.checkpointTruncate()
        respond(RecoverySelfSetupResponse(pieceId))
    }

    /**
     * `POST /recovery/self/confirm` (spec 03 §12), bucket `recovery_confirm` 5/min per device: flips `recoveryConfirmed` once the person typed the kit
     * back. Only a kit row in the signing form is confirmed (any other row, a retired one included, is `409 recovery_piece_stale`).
     * With a `pieceId` it must name the CURRENT piece (`409 recovery_piece_stale`); without one, only
     * the device that committed the piece may confirm.
     */
    api(WireRoute.RECOVERY_SELF_CONFIRM, s, Bucket.devicePerMinute("recovery_confirm", 5)) {
        val req = runCatching { body<RecoverySelfConfirmRequest>() }.getOrElse { RecoverySelfConfirmRequest(null) }
        val principal = p
        val r = s.db.tx { c ->
            val row = c.queryOne("SELECT recoveryVerifier,pieceId,setupDeviceId FROM member_recovery WHERE userId=?", principal.userId) {
                Triple(it.getString(1), it.getString(2), it.getString(3))
            }
            // Only a kit in the signing form is ever confirmed: a retired or old-form row never is, by any piece id or none.
            val signing = row != null && VerifierForm.of(row.first) == VerifierForm.SIGNING
            val pieceId = row?.second
            val setupDevice = row?.third
            val accepted = signing &&
                if (req.pieceId != null) pieceId != null && req.pieceId == pieceId else setupDevice != null && setupDevice == principal.deviceId
            if (!accepted) {
                s.audit.on(c, "recovery_self_confirm_stale", principal.userId, principal.deviceId, ip)
                return@tx false
            }
            c.exec("UPDATE users SET recoveryConfirmed=1 WHERE userId=?", principal.userId)
            s.audit.on(c, if (req.pieceId != null) "recovery_self_confirm" else "recovery_self_confirm_unbound", principal.userId, principal.deviceId, ip)
            true
        }
        if (!r) conflict(WireErrors.RECOVERY_PIECE_STALE)
        ok()
    }
}
