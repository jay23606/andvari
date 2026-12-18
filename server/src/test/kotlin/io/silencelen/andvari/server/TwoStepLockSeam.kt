package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.LoginDevice
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.wire.UpgradeCommitRequest
import io.silencelen.andvari.core.model.wire.WireJson
import kotlin.test.assertEquals

/**
 * THE ONLY ALIGNMENT POINT of the two-step lock tests (TwoStepLock*Test, TwoStepPendingSecretTest,
 * TwoStepEndsOtherSessionsTest). Every name the change introduces, and every request shape the tests send, is written
 * here once.
 *
 * Rules for this file:
 * - Change only the right-hand side of an entry, and only so that it keeps the MEANING written above it.
 * - An entry never retries, filters, waits, repairs or skips anything. It sends each of its requests once, or reads one
 *   value.
 * - An entry whose meaning a real API cannot keep goes back for a written review; it is never bent to pass.
 * - The numbers of the rule itself (10 codes, 30 days) are not here: they are in [TwoStepLockKit.Spec] and change only
 *   with a written review.
 *
 * "Today" in each comment means the server this set was last fitted to, where the sign-in is signed: no body carries the
 * password stand-in, and a request that needs the password carries a proof header made from the sign-in key instead.
 * The server's own test client makes every such proof (`HttpClient.signIn` at the sign-in, `HttpClient.pickUp` at the
 * device-link pickup, `HttpClient.proved` on a session, `HttpClient.kitProved` for the kit). The `authKey` of a [Me]
 * stays the tests' stand-in for the password: the sign-in key is derived from it ([ProofKit.keysOf]), and a body
 * written here still names it where the old body did, for that client to take out and sign with.
 */
object TwoStepLockSeam {

    // ---- Names the change introduces ---------------------------------------------------------------------------------

    /**
     * The mail template sent at the first wrong or replayed code that follows a right password ("someone used your
     * password but not your code"). TODAY: no such template exists; no mail is sent. Must become the real template name.
     */
    const val MAIL_WRONG_CODE = "two_step_wrong_code"

    /**
     * The mail template sent once when the account's two-step sign-in locks. TODAY: no such template. Must become the
     * real template name.
     */
    const val MAIL_LOCKED = "two_step_locked"

    /**
     * The mail template sent when the operator's command lifts the lock. TODAY: no such template. Must become the real
     * template name.
     */
    const val MAIL_UNLOCKED = "two_step_unlocked"

    /**
     * The wrong-code mail is sent at most once in this window (the first wrong code in it sends one; the rest send
     * none). TODAY: no mail at all. The agreed design says one per 24 hours.
     */
    const val WRONG_CODE_MAIL_WINDOW_MS: Long = Clock.DAY_MS

    /**
     * How long a two-step setup's waiting secret can be confirmed after the setup that handed it out. TODAY: none; a
     * waiting secret never expires. The agreed design says 10 minutes. Must stay well under the session's access
     * lifetime (1 hour by default), since the test confirms on the setup's own access token after this time.
     */
    const val PENDING_TTL_MS: Long = 10 * Clock.MINUTE_MS

    /**
     * The answer to a confirm of a waiting secret that this session may not confirm (another session's, or one past
     * [PENDING_TTL_MS], or one a password change cleared): the status and the error code. TODAY: such a confirm is
     * served (200). The closest existing answer is the one for "nothing waiting", which the tests expect unless a
     * written review names another.
     */
    const val PENDING_REFUSED_STATUS = 400
    const val PENDING_REFUSED_ERROR = "no_pending_totp"

    /**
     * The operator's host command that lifts the two-step lock of the account at an address, as argv after
     * `andvari admin`. TODAY: no such command; [AdminCommands.run] throws [HostCli.Usage] ("unknown admin command").
     * Must become the real command and its arguments (audited and mailed, per the agreed design).
     */
    fun operatorUnlockArgv(email: String): List<String> = listOf("two-step-unlock", email)

    /**
     * Runs [operatorUnlockArgv] in-process, as the host runs it: a second [Services] over the same database (another
     * process, as the existing admin-command tests do it) with the same clock. TODAY: throws [HostCli.Usage].
     */
    fun operatorUnlock(s: Services, email: String) {
        val argv = operatorUnlockArgv(email)
        val host = TestKit.services(s.config, clock = s.clock)
        AdminCommands(host, java.io.File(TestKit.tempDir(), "andvari.env"), java.io.PrintStream(java.io.ByteArrayOutputStream()))
            .run(argv.first(), HostCli.Args(argv))
    }

    // ---- Server internals the tests read ------------------------------------------------------------------------------

    /**
     * When the ADDRESS back-off's lock on [email] lapses (0: none). The tests wait it out by moving the clock, as a
     * patient guesser waits, so that it never hides the account's own count. TODAY: `s.loginBackoff.lockedUntil`, the
     * back-off of the callers that proved nothing before the check (a sign-in that names a known device with its secret,
     * and a pickup of a link a known device approved, are held by that device's own back-off instead). If the change
     * splits or renames the address back-off, this must stay the address one, never the account's lock.
     */
    fun addressLockedUntil(s: Services, email: String): Long = s.loginBackoff.lockedUntil(email)

    // ---- Request shapes ---------------------------------------------------------------------------------------------

    /**
     * One sign-in of [me]'s account at the server [s] from client address [ip]: the password [authKey] (the stand-in),
     * the code [totp] (null: none sent), on the known device row [deviceId] with [secret] (null id: a new device). Sent
     * once. TODAY: `POST /api/v1/auth/prelogin {email}` for a sign-in nonce, then `POST /api/v1/auth/login` with the body
     * `{email, device, totp?}` and the proof header over purpose `login` made from the sign-in key [authKey] stands
     * for, as the server's own test client sends it (`HttpClient.signIn`). [s] is the server that answers: after a
     * restart, the new one.
     */
    suspend fun signIn(
        c: HttpClient, s: Services, me: Me, totp: String?, authKey: String = me.authKey, deviceId: String? = null,
        secret: String = me.deviceSecret, ip: String = randomIp(),
    ): HttpResponse =
        c.signIn(me.loginBody(deviceId = deviceId, secret = secret, totp = totp, authKey = authKey), s = s, ip = ip)

    /** A device link of [me]'s account that a signed-in device approved: what a new device holds to pick it up. */
    class Link(val linkId: String, val proof: String)

    /**
     * Makes a device link of [me]'s account and approves it from the session [token], so that the next step is the new
     * device's pickup with the password and the code. TODAY: create, claim (with the new device's `nKem`), nonce, reveal,
     * approve, as the existing device-link tests do; approving takes no password proof. If approving comes to need the
     * password proof, add it here; nothing else changes.
     */
    suspend fun approvedLink(c: HttpClient, s: Services, me: Me, token: String): Link {
        val post = HttpMethod.Post
        val linkId = Bytes.toB64(TestKit.crypto.randomBytes(16))
        val proof = b32()
        val name = Grammar.nameOf("Pixel 9")!!
        val made = c.call(post, "/api/v1/device-links", """{"linkId":"$linkId","expiresAt":${s.clock.now() + Clock.HOUR_MS}}""", token)
        assertEquals(201, made.status.value, made.bodyAsText())
        val claim = """{"nPub":"${b32()}","nKem":"${TestKit.nKem}","name":"$name","platform":"android","commitN":"${"c".repeat(64)}","mac":"${b32()}"}"""
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/claim", claim).status.value)
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/nonce", """{"nonceE":"${b32()}","proofHash":"${sha256Hex(proof)}"}""", token).status.value)
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/reveal", """{"nonceN":"${b32()}","proof":"$proof"}""").status.value)
        val outer = Bytes.toB64(ByteArray(6) { 65 })
        val inner = Bytes.toB64(ByteArray(6) { 73 })
        val ok = c.proved(post, "/api/v1/device-links/$linkId/approve", """{"currentAuthKey":"${me.authKey}","outer":"$outer","inner":"$inner","approveMac":"${b32()}"}""", token)
        assertEquals(200, ok.status.value, ok.bodyAsText())
        return Link(linkId, proof)
    }

    /**
     * One pickup of [link] by a new device, with the password [authKey] and the code [totp], from [ip]. Sent once.
     * TODAY: `POST /api/v1/auth/prelogin {email, purpose}` for a pickup nonce, then
     * `POST /api/v1/device-links/{id}/pickup {proof, totp?, device}` with the proof header over purpose
     * `device-link-pickup|<linkId>` made from the sign-in key [authKey] stands for (`HttpClient.pickUp`).
     */
    suspend fun pickUp(c: HttpClient, link: Link, totp: String?, authKey: String, ip: String = randomIp()): HttpResponse =
        c.pickUp(
            HttpMethod.Post, "/api/v1/device-links/${link.linkId}/pickup",
            """{"proof":"${link.proof}","authKey":"$authKey"${totp?.let { ",\"totp\":\"$it\"" } ?: ""},"device":{"deviceSecret":"${b32()}"}}""",
            ip = ip,
        )

    /**
     * Starts a two-step setup on the session [token] of [me]'s account with the password proof made from [authKey]
     * (and the current [code] when two-step sign-in is already on). TODAY: `POST /api/v1/account/challenge` on [token]
     * for a nonce, then `POST /api/v1/account/totp/setup {code?}` with the proof header over that route's purpose
     * (`HttpClient.proved`).
     */
    suspend fun startSetup(c: HttpClient, me: Me, token: String, code: String? = null, authKey: String = me.authKey): HttpResponse =
        c.proved(
            HttpMethod.Post, "/api/v1/account/totp/setup",
            listOfNotNull(code?.let { "\"code\":\"$it\"" }, "\"currentAuthKey\":\"$authKey\"").joinToString(",", "{", "}"),
            token,
        )

    /**
     * A master password change on the session [token] (a still signed-in device) of [me]'s account, from the password
     * [currentAuthKey] to [newAuthKey]. TODAY: `POST /api/v1/account/challenge` on [token] for a nonce, then
     * `PUT /api/v1/account/password {newAuthPub, newKdfSalt, newKdfParams, newWrappedUvk}`, `newAuthPub` the public
     * sign-in key [newAuthKey] stands for, with the proof made from [currentAuthKey] (`HttpClient.proved`).
     */
    suspend fun changePassword(c: HttpClient, me: Me, token: String, newAuthKey: String, currentAuthKey: String = me.authKey): HttpResponse =
        c.proved(
            HttpMethod.Put, "/api/v1/account/password",
            ProofKit.withPubs("""{"currentAuthKey":"$currentAuthKey","newAuthKey":"$newAuthKey",${newWrapFields()}}"""),
            token,
        )

    /**
     * A recovery with [me]'s recovery kit to the new password [newAuthKey], on a new device: the verify, then the commit.
     * Returns the commit's answer. TODAY: `POST /api/v1/recovery/self/verify {email}` with the kit's proof over purpose
     * `recovery-verify` (a prelogin nonce), then `POST /api/v1/recovery/self/commit {recoveryTicket, newAuthPub, ...,
     * newMemberRecovery {recoveryWrappedUvk, recoverySignPub}, device}` with the kit's proof over `recovery-commit`, the
     * ticket as its nonce (`HttpClient.kitProved`).
     */
    suspend fun kitRecover(c: HttpClient, me: Me, newAuthKey: String): HttpResponse {
        val post = HttpMethod.Post
        val v = c.kitProved(post, "/api/v1/recovery/self/verify", """{"email":"${me.email}","recoveryAuthKey":"${me.recoveryAuthKey}"}""")
        assertEquals(200, v.status.value, v.bodyAsText())
        val ticket = WireJson.json.decodeFromString(RecoveryVerifyResponse.serializer(), v.bodyAsText()).recoveryTicket
        return c.kitProved(
            post, "/api/v1/recovery/self/commit",
            ProofKit.withPubs(
                """{"recoveryTicket":"$ticket","newAuthKey":"$newAuthKey",${newWrapFields()},""" +
                    """"newMemberRecovery":{"recoveryWrappedUvk":"AAAA","recoveryAuthKey":"${b32()}"},""" +
                    """"device":{"platform":"linux","name":"recovered laptop","deviceSecret":"${b32()}"}}""",
            ),
        )
    }

    /** A recovery request with the operator's help, as the device that opened it holds it. */
    class AssistedRequest(val requestId: String, val pollSecret: String, val requestKey: String)

    /**
     * A recovery request with the operator's help for [me]'s address, opened from a new device and verified with the
     * code the request mailed to that address, so that its hold starts. TODAY: `POST /api/v1/recovery/requests
     * {email, rPub, rKem, pollHash, platform}` (202), the code read from the newest `recovery_request_code` mail to the address
     * in the test outbox, then `POST /api/v1/recovery/requests/{id}/verify {code}`, as the server's own
     * assisted-recovery tests open one.
     */
    suspend fun openAssistedRequest(c: HttpClient, s: Services, me: Me): AssistedRequest {
        val post = HttpMethod.Post
        val poll = TestKit.crypto.randomBytes(32)
        val rPub = b32()
        val made = c.call(post, "/api/v1/recovery/requests", """{"email":"${me.email}","rPub":"$rPub","rKem":"${TestKit.rKem()}","pollHash":"${sha256Hex(poll)}","platform":"android"}""")
        assertEquals(202, made.status.value, made.bodyAsText())
        val requestId = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), made.bodyAsText()).requestId
        val code = Flow.codeIn(Flow.sink(s).last { it.first == "recovery_request_code" && it.second == me.email }.third)
        val verified = c.call(post, "/api/v1/recovery/requests/$requestId/verify", """{"code":"$code"}""")
        assertEquals(200, verified.status.value, verified.bodyAsText())
        return AssistedRequest(requestId, Bytes.toB64(poll), rPub)
    }

    /**
     * The operator [op]'s answer to [request], uploaded from the operator's signed-in session [token] with the
     * operator's password proof: a sealed answer of the one size for [me]'s address, the request's own key, and the hash
     * of a fresh commit value. Returns that commit value, which only the device that opens the answer holds. TODAY:
     * `POST /api/v1/account/challenge` on [token], then `POST /api/v1/admin/recovery-requests/{id}/fulfil
     * {sealed, requestKey, commitHash}` with the proof made from the operator's password (`HttpClient.proved`), as the
     * server's own assisted-recovery tests upload it.
     */
    suspend fun operatorAnswers(c: HttpClient, op: Me, token: String, me: Me, request: AssistedRequest): ByteArray {
        val commit = TestKit.crypto.randomBytes(32)
        val sealed = Bytes.toB64(TestKit.crypto.randomBytes(io.silencelen.andvari.core.trust.AnswerToken.sealedBytes(me.email)))
        val commitHash = io.silencelen.andvari.core.trust.AssistedRecovery.commitHash(TestKit.crypto, commit)
        val r = c.proved(
            HttpMethod.Post, "/api/v1/admin/recovery-requests/${request.requestId}/fulfil",
            """{"sealed":"$sealed","requestKey":"${request.requestKey}","commitHash":"$commitHash","currentAuthKey":"${op.authKey}"}""",
            token,
        )
        assertEquals(200, r.status.value, r.bodyAsText())
        return commit
    }

    /**
     * The commit of [request] by the device that opened its answer, which holds [commit], to the new password
     * [newAuthKey] on a new device. Sent once. TODAY: `POST /api/v1/recovery/requests/{id}/commit {pollSecret, commit,
     * newAuthPub, newKdfSalt, newKdfParams, newWrappedUvk, newMemberRecovery {recoveryWrappedUvk, recoverySignPub},
     * device}`; the poll secret and the commit value are its proofs. It goes through the same credential reset as the
     * kit's commit.
     */
    suspend fun assistedCommit(c: HttpClient, request: AssistedRequest, commit: ByteArray, newAuthKey: String): HttpResponse =
        c.call(
            HttpMethod.Post, "/api/v1/recovery/requests/${request.requestId}/commit",
            ProofKit.withPubs(
                """{"pollSecret":"${request.pollSecret}","commit":"${Bytes.toB64(commit)}","newAuthKey":"$newAuthKey",${newWrapFields()},""" +
                    """"newMemberRecovery":{"recoveryWrappedUvk":"AAAA","recoveryAuthKey":"${b32()}"},""" +
                    """"device":{"platform":"ios","name":"recovered phone","deviceSecret":"${b32()}"}}""",
            ),
        )

    /**
     * Row 95 of the legacy upgrade, for [me]'s account whose sign-in is still in the old form: the old password [authKey]
     * opens it, and its answer holds the single-use ticket that row 96 spends. Sent once. TODAY:
     * `POST /api/v1/auth/upgrade/verify {email, authKey, totp?}`, the one route that still takes the password stand-in itself.
     */
    suspend fun upgradeTicket(c: HttpClient, me: Me, authKey: String = me.authKey, totp: String? = null): HttpResponse =
        c.call(HttpMethod.Post, "/api/v1/auth/upgrade/verify",
            """{"email":"${me.email}","authKey":"$authKey"${totp?.let { ",\"totp\":\"$it\"" } ?: ""}}""")

    /**
     * Row 96 of the legacy upgrade: [me]'s account, spending [ticket], moves to the sign-in key that [authKey] stands for
     * (so that it then signs in with the same stand-in), on a new device, with the code [totp] (null: none sent). Sent
     * once. TODAY: `POST /api/v1/auth/upgrade/commit {upgradeTicket, newAuthPub, statement, device}`: the upgrade
     * statement signed by the account's identity key over the account, the server's origin, the new public key and the
     * ticket; the proof header over purpose `auth-key-upgrade` signed by the new sign-in key, with the ticket as its
     * nonce; as the server's own upgrade tests send it.
     */
    suspend fun upgradeCommit(c: HttpClient, s: Services, me: Me, ticket: String, totp: String?, authKey: String = me.authKey): HttpResponse {
        val origin = s.config.canonicalOrigin
        val newAuthPub = ProofKit.authPubOf(authKey)
        val statement = SigninKit.b64(
            SigninKit.frame(
                me.identity.sign.publicKey, me.identity.sign.privateKey, SigninSpec.UPGRADE_CODE,
                SigninKit.upgradeStatement(me.userId, origin, newAuthPub, ticket, s.clock.now()),
            ),
        )
        val device = LoginDevice("linux", "upgraded laptop", b32())
        val body = WireJson.json.encodeToString(UpgradeCommitRequest.serializer(), UpgradeCommitRequest(ticket, newAuthPub, statement, device, totp))
        val proof = AuthProof.sign(
            TestKit.crypto, ProofKit.keysOf(authKey).privateKey, AuthProof.AUTH_KEY_UPGRADE, origin, me.email, SigninKit.unb64(ticket),
            body.encodeToByteArray(),
        )
        return c.call(HttpMethod.Post, "/api/v1/auth/upgrade/commit", body) { header(AuthProof.HEADER, proof) }
    }

    // ---- Local helpers of this file (not entries) ---------------------------------------------------------------------

    private fun b32(): String = Bytes.toB64(TestKit.crypto.randomBytes(32))

    /** The new wrap's salt, cost and envelope, at the tests' fast cost (the stored policy's). */
    private fun newWrapFields(): String =
        "\"newKdfSalt\":\"${Bytes.toB64(ByteArray(16) { 5 })}\"," +
            "\"newKdfParams\":${WireJson.json.encodeToString(KdfParams.serializer(), TestKit.FAST_KDF)}," +
            "\"newWrappedUvk\":\"AAAA\""
}
