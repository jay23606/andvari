package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskOperatorResult
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.RecoveryRoute
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.copyOut
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.RecoveryKeys
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.RecoveryPollRequest
import io.silencelen.andvari.core.model.wire.RecoveryPollResponse
import io.silencelen.andvari.core.model.wire.RecoveryRequestCommit
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreate
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.RecoveryRequestVerified
import io.silencelen.andvari.core.model.wire.RecoveryRequestVerify
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import io.silencelen.andvari.core.trust.InstanceKind
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.silencelen.andvari.core.trust.AssistedRecovery as AssistedRecoveryTrust

/**
 * Spec 01 §5.7.3 on the operator's help (design §9.3) on a phone: the commit lands at the server for the server's operator
 * account, and the session the commit's answer opened is refused through `SessionOpener.open` before anything of the account
 * is opened, so the journey answers [ReplacePasswordResult.OPERATOR_NEEDS_COMPUTER] after the commit: the new password is in
 * force and the old kit no longer works.
 *
 * Only the commit's answer names the account as operator (its role): no card this phone verified names it, and no answer of
 * the operator's help before the commit carries a role, so the request, its code, the operator's answer and the commit go as
 * for a member. The account's genesis is its honest version-2 form with no identity step: an open run first would end in the
 * identity fault, so the answer shows that none ran. The session the commit opened is ended at the server with nothing else
 * sent on it, nothing of the account is kept, and the new kit the commit made is neither kept nor shown.
 *
 * The answer is asserted last, so a tree without the refusal before the open still shows every assertion before it.
 */
class OperatorHelpCommitPhoneTest {
    private val base = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val newPw = "a whole new Passphrase 42 here"
    private val email = "alice@example.com"

    // The operator's recovery sheet: one seed gives the X25519 key, the ML-KEM key and the answer's signing key.
    private val recoverySigner: KeyPairBytes = base.signKeypairFromSeed(ByteArray(32) { 2 })
    private val recoveryFp = Escrow.recoveryFingerprint(base, base.boxKeypairFromSeed(ByteArray(32) { 2 }).publicKey,
        RecoveryKeys.kemFromSeed(base, ByteArray(32) { 2 }).publicKey)

    /** Keeps a copy of every 32-byte seed the X25519 key maker is handed: the registration's identity seed is one of them. */
    private class SeedCatch(private val inner: CryptoProvider) : CryptoProvider by inner {
        val seeds = ArrayList<ByteArray>()

        override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
            if (seed.size == 32) seeds += seed.copyOf()
            return inner.boxKeypairFromSeed(seed)
        }
    }

    /**
     * The §18 routes as an honest server answers them, over [inner]; the test plays the operator through [fulfil]. The commit's
     * answer gives the account the role the server holds for it ([FakeInstance.operatorUserId]).
     */
    private class Assist(val inner: FakeInstance, val crypto: CryptoProvider) : WireClient {
        override val origin: String get() = inner.origin

        class Req(val rPub: String, val rKem: String?, val pollHash: String, val userId: String) {
            var state = "unverified"
            var holdEndsAt: Long? = null
            var sealed: String? = null
        }

        val reqs = LinkedHashMap<String, Req>()
        val code = "314159"
        private var n = 0

        /** The commits the server took. */
        var commits = 0

        init {
            // `GET /recovery-pubkey`: `<x25519>.<mlkem>` of the recovery sheet's seed (spec 03 §17.4).
            inner.override[WireRoute.RECOVERY_PUBKEY] = WireResult.Ok(
                "${Bytes.toB64(crypto.boxKeypairFromSeed(ByteArray(32) { 2 }).publicKey)}.${Bytes.toB64(RecoveryKeys.kemFromSeed(crypto, ByteArray(32) { 2 }).publicKey)}",
                200,
            )
        }

        private fun refuse(status: Int, code: String): WireResult<Nothing> = WireResult.Refused(status, WireError(code, code))

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            answer(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            answer(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> answer(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            val id = pathParams["requestId"]
            fun byPoll(secret: String) = reqs[id]?.takeIf { Bytes.toHexLower(crypto.sha256(Bytes.fromB64(secret))) == it.pollHash }
            return when (route) {
                WireRoute.RECOVERY_REQUEST_CREATE -> {
                    val b = WireJson.json.decodeFromString(RecoveryRequestCreate.serializer(), bodyJson!!)
                    n++
                    val requestId = Bytes.toB64(ByteArray(16) { (it + n).toByte() })
                    inner.accounts[io.silencelen.andvari.core.trust.TrustGrammar.emailNorm(b.email)]?.let { reqs[requestId] = Req(b.rPub, b.rKem, b.pollHash, it.userId) }
                    WireResult.Ok(decode(WireJson.json.encodeToString(RecoveryRequestCreated.serializer(), RecoveryRequestCreated(requestId))), 202)
                }
                WireRoute.RECOVERY_REQUEST_VERIFY -> {
                    val b = WireJson.json.decodeFromString(RecoveryRequestVerify.serializer(), bodyJson!!)
                    val r = reqs[id]?.takeIf { it.state == "unverified" && b.code == code } ?: return refuse(400, "bad_code")
                    r.state = "holding"
                    r.holdEndsAt = inner.now + 7 * 86_400_000L
                    ok(WireJson.json.encodeToString(RecoveryRequestVerified.serializer(), RecoveryRequestVerified("holding", r.holdEndsAt!!)))
                }
                WireRoute.RECOVERY_REQUEST_POLL -> {
                    val b = WireJson.json.decodeFromString(RecoveryPollRequest.serializer(), bodyJson!!)
                    val r = byPoll(b.pollSecret) ?: return refuse(404, "request_unknown")
                    val a = inner.accounts.values.first { it.userId == r.userId }
                    val resp = when {
                        r.sealed != null -> RecoveryPollResponse("ready", null, r.sealed, a.encryptedIdentitySeed, a.identityPub)
                        r.state == "holding" && inner.now >= r.holdEndsAt!! -> RecoveryPollResponse("awaiting_operator", r.holdEndsAt)
                        else -> RecoveryPollResponse(r.state, r.holdEndsAt)
                    }
                    ok(WireJson.json.encodeToString(RecoveryPollResponse.serializer(), resp))
                }
                WireRoute.RECOVERY_REQUEST_COMMIT -> {
                    val b = WireJson.json.decodeFromString(RecoveryRequestCommit.serializer(), bodyJson!!)
                    val r = byPoll(b.pollSecret) ?: return refuse(404, "request_unknown")
                    if (r.sealed == null) return refuse(409, "request_state")
                    val a = inner.accounts.values.first { it.userId == r.userId }
                    if (b.newAuthKey != null || b.newAuthPub == null || b.newMemberRecovery?.recoveryAuthKey != null) return refuse(400, "bad_auth_pub")
                    a.authPub = b.newAuthPub
                    a.authKey = ""; a.kdfSalt = b.newKdfSalt; a.kdfParams = b.newKdfParams; a.wrappedUvk = b.newWrappedUvk
                    a.memberRecovery = b.newMemberRecovery ?: return refuse(400, "recovery_required")
                    a.pieceId = Bytes.toB64(ByteArray(32) { (90 + n).toByte() }); a.recoveryConfirmed = false; a.requireLink = false; a.totp = null
                    a.devices.clear()
                    val deviceId = "00000000-0000-4000-8000-0000000008${n.toString().padStart(2, '0')}"
                    a.devices[deviceId] = b.device.deviceSecret
                    reqs.remove(id)
                    commits++
                    val role = if (a.userId == inner.operatorUserId) "operator" else "member"
                    ok(WireJson.json.encodeToString(SessionResponse.serializer(),
                        SessionResponse(a.userId, deviceId, "at-$deviceId", "rt-$deviceId", inner.keys(a), role, false, false, a.pieceId)))
                }
                else -> inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }

        /** The operator's `recovery-cli assist` and `fulfil`: the version-3 answer for the request's account, signed by [signer]. */
        fun fulfil(requestId: String, uvk: ByteArray, signer: KeyPairBytes) {
            val r = reqs.getValue(requestId)
            val email = inner.accounts.entries.first { it.value.userId == r.userId }.key
            val frame = AssistedRecoveryTrust.sign(crypto, signer, AssistedRecoveryFields(inner.instanceId, r.userId, requestId, r.rPub, uvk, inner.now,
                email = email, commit = crypto.randomBytes(32)))
            r.sealed = Bytes.toB64(AssistedRecoveryTrust.seal(crypto, Bytes.fromB64(r.rPub), Bytes.fromB64(r.rKem!!), frame))
        }
    }

    /** What alice's registration made: her user id, her account key (for the operator's answer), her signing key and the rest. */
    private class Alice(val userId: String, val uvk: ByteArray, val signing: KeyPairBytes, val identityB64: String, val vaultId: String)

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun x25519Of(seed: ByteArray): String {
        val pair = base.boxKeypairFromSeed(seed.copyOf())
        pair.privateKey.fill(0)
        return Bytes.toB64(pair.publicKey)
    }

    /** Alice's account, registered on another phone with her kit confirmed. */
    private suspend fun alice(server: Assist): Alice {
        val caught = SeedCatch(base)
        val a = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), MemoryDeviceState(), MemoryDeviceState(), caught,
                { server.inner.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), server.origin))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the fixture: alice's vault is open on her phone")
        val uvk = a.keeper.established!!.account.uvk.copyOut()
        a.close()
        val acct = server.inner.account(email)
        val seed = assertNotNull(caught.seeds.firstOrNull { x25519Of(it) == acct.identityPub }, "the fixture: the registration's identity seed")
        val alice = Alice(acct.userId, uvk, base.signKeypairFromSeed(seed.copyOf()), acct.identityPub,
            assertNotNull(acct.personalWrap, "the fixture: alice's personal wrap").vaultId)
        seed.fill(0)
        caught.seeds.forEach { it.fill(0) }
        return alice
    }

    /** A signed-statement frame of [statement] under [purpose], signed by [signing], from raw bytes (spec 01 §5.1). */
    private fun frame(signing: KeyPairBytes, statement: String, purpose: Int): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = base.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
    }

    /** The records of a recovery kit kept or shown on this device, in [store]. */
    private fun kitRecords(store: DeviceState): List<String> =
        (store.keys() ?: emptySet()).filter { it.startsWith("ovh.kit.") || it.startsWith("ovh.newkit|") }.sorted()

    @Test fun anOperatorHelpCommitOfTheOperatorAccountOnAPhoneLandsThenItsSessionIsRefusedBeforeAnyOpen_nothingKept_noKitShown() = runBlocking<Unit> {
        for (platform in listOf(AppPlatform.ANDROID, AppPlatform.IOS)) {
            val server = Assist(FakeInstance(base, kind = InstanceKind.PRIVATE, recoveryFp = recoveryFp), base)
            val s = server.inner
            val a = alice(server)
            // The server's answers give alice the operator role; no card of the chain names her.
            s.operatorUserId = a.userId
            // Her genesis in its honest version-2 form, signed by her own key, with no identity step served.
            s.account(email).genesis = Bytes.toB64(frame(
                a.signing,
                "{\"v\":2,\"purpose\":\"account-genesis\",\"userId\":\"${a.userId}\",\"identityKey\":\"${a.identityB64}\"," +
                    "\"instanceId\":\"${s.instanceId}\",\"personalVaultId\":\"${a.vaultId}\",\"createdAt\":$CREATED}",
                GENESIS_PURPOSE,
            ))
            a.signing.privateKey.fill(0)

            // The phone: "I lost my master password and my recovery kit", the server behind its gate, the request and its code.
            val transport = BearerTransport(mapOf(server.origin to server))
            val state = MemoryDeviceState()
            val secure = MemoryDeviceState()
            val b = EngineAppApi(
                AppEngine(platform, "phone", transport, state, secure, base, { s.now }, baked = null, storeBuild = false, stores = null,
                    main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, requestStore = MemoryDeviceState()),
            ).also {
                it.linkPollMs = Long.MAX_VALUE
                it.linksFlow.answersPollMs = Long.MAX_VALUE
                it.start()
            }
            b.entry.openSignIn(b.at())
            b.entry.openForgot(b.at())
            b.entry.openAskOperator(b.at())
            assertEquals(ServerResult.DONE, b.entry.chooseOwnServer(b.at(), server.origin), "$platform")
            assertEquals(ServerResult.DONE, b.entry.confirmTrustGate(b.at<EntryScreen.TrustGate>()), "$platform")
            assertNotEquals(a.userId, b.trust.pinFor(server.origin)?.operator, "$platform: the fixture: no card names alice as operator")
            assertEquals(AskOperatorResult.DONE, b.entry.requestOperatorHelp(b.at(), email), "$platform")
            assertEquals(CodeResult.DONE, b.entry.verifyOperatorHelp(b.at(), server.code), "$platform")
            val holding = b.at<EntryScreen.OperatorHelp>()
            s.now += 7 * 86_400_000L
            server.fulfil(server.reqs.keys.single(), a.uvk, recoverySigner)
            a.uvk.fill(0)
            assertEquals(ServerResult.DONE, b.entry.refreshOperatorHelp(holding), "$platform")
            // "It is the same", in its two steps.
            b.entry.acceptRecoveredAccount(b.at<EntryScreen.CheckAccount>())
            b.entry.acceptRecoveredAccount(b.at<EntryScreen.CheckAccount>())
            val choose = b.at<EntryScreen.ReplacePassword>()
            assertEquals(RecoveryRoute.OPERATOR_HELP, choose.after, "$platform")
            val authBefore = s.account(email).authPub
            val answer = b.entry.chooseReplacementPassword(choose, newPw)

            // The commit landed: the new password is in force at the server, and the request is used up.
            assertEquals(1, server.commits, "$platform: the commit was taken")
            assertNotEquals(authBefore, s.account(email).authPub, "$platform: the new password is in force")
            assertTrue(server.reqs.isEmpty(), "$platform: the request is used up")

            // The commit's session is ended with its own token, or by its refresh token; nothing else goes with it.
            val sent = transport.sent
            val commit = sent.indexOfLast { it.route == WireRoute.RECOVERY_REQUEST_COMMIT }
            assertTrue(commit >= 0, "$platform: the fixture: the commit was sent")
            val after = sent.drop(commit + 1)
            val withSession = after.filter { it.bearer != null }.map { it.route }
            assertTrue(WireRoute.LOGOUT in withSession || after.any { it.route == WireRoute.END_SESSION }, "$platform: the session is ended: ${after.map { it.route }}")
            assertEquals(emptyList(), withSession.filter { it != WireRoute.LOGOUT }, "$platform: nothing else is sent with the session")

            // Nothing of the account is kept.
            assertNotEquals(AppPhase.UNLOCKED, b.snapshot.phase, "$platform: the vault does not open")
            assertNull(b.content, "$platform: no vault")
            assertNull(b.keeper.session, "$platform: no session kept")
            assertNull(b.keeper.established, "$platform: no key of the account kept")
            assertNull(b.keeper.knownIdentity(a.userId), "$platform: no identity record kept")
            assertTrue(b.assisted.keptOrigins().isEmpty(), "$platform: the request is gone with the commit")
            assertFalse(b.assisted.holdsOpened(server.origin), "$platform: nothing opened of the answer is held")

            // The new kit is neither kept nor shown.
            assertFalse(b.snapshot.entry is EntryScreen.Kit, "$platform: no kit on screen: ${b.snapshot.entry}")
            assertFalse(b.kitFlow.notKeptOnShow, "$platform: no kit on show with a refusal")
            assertNull(b.snapshot.kitWiped, "$platform: no kit was on show, so none is said to be wiped")
            assertEquals(emptyList(), kitRecords(state) + kitRecords(secure), "$platform: no record of a kit")

            // Last: refused as the operator account before any open, never the identity fault.
            assertEquals(ReplacePasswordResult.OPERATOR_NEEDS_COMPUTER, answer, "$platform: the operator account, after the commit landed")
            b.close()
        }
    }

    private companion object {
        const val GENESIS_PURPOSE = 5
        const val CREATED = 1_794_744_000_000L
    }
}
