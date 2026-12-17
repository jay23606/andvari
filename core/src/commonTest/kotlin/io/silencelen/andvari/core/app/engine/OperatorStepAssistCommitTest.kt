package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.copyOut
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.recovery.AssistedStep
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.AccountKem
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
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.InstanceKind
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
 * Spec 01 §5.7.2 on the operator's help (design §9.3): [io.silencelen.andvari.core.client.recovery.WireAssistedRecovery.commit]
 * opens the recovered account through `SessionOpener.open`, the open every road funnels into, so the operator account's
 * version-2 genesis opens there only with a served identity step that passes §5.7.2. The command line's `recover assist`
 * runs this class with its own sink; here it runs as the desktop app runs it, the engine's own instance with the engine's
 * own sink, which hands the open the pinned card's pair.
 *
 * The world: alice registers on another device; the server's next card names her as its operator under a key that is not
 * her own; her genesis is served in its version-2 form, signed by her own key. The operator's answer is made here as
 * `recovery-cli assist` makes it (no escrow row is planted). The commit's answer serves an identity step that is honest in
 * every field and signed by alice's own key, so the step's key is not the card's (§5.7.2 step 7). Then the commit is
 * refused, its session is ended at the server with nothing else sent on it, no step is sent, and nothing of the account is
 * kept. The verdict is named by its text, so that this file reads the same on a tree without the step.
 */
class OperatorStepAssistCommitTest {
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

    /** The §18 routes as an honest server answers them, over [inner]; the test plays the operator through [fulfil]. */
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

        /** Once set, the commit's answer carries it as `identityStep` beside its account keys, as a server serves a step. */
        var stepB64: String? = null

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
                    val role = if (a.userId == inner.operatorUserId) "operator" else "member"
                    ok(withStep(WireJson.json.encodeToString(SessionResponse.serializer(),
                        SessionResponse(a.userId, deviceId, "at-$deviceId", "rt-$deviceId", inner.keys(a), role, false, false, a.pieceId))))
                }
                else -> inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }

        /** [body] with `identityStep` beside the account keys it carries. */
        private fun withStep(body: String): String {
            val step = stepB64 ?: return body
            val o = Json.parseToJsonElement(body) as JsonObject
            val keys = o["accountKeys"] as JsonObject
            return JsonObject(o + ("accountKeys" to JsonObject(keys + ("identityStep" to JsonPrimitive(step))))).toString()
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

    /** What alice's registration made: her user id, her account key (for the operator's answer) and her own keys. */
    private class Alice(val userId: String, val uvk: ByteArray, val signing: KeyPairBytes, val identityB64: String, val kemKey: String, val vaultId: String)

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun x25519Of(seed: ByteArray): String {
        val pair = base.boxKeypairFromSeed(seed.copyOf())
        pair.privateKey.fill(0)
        return Bytes.toB64(pair.publicKey)
    }

    /** Alice's account, registered on another device (a phone) with her kit confirmed. */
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
        val kem = AccountKem.fromIdentitySeed(base, seed.copyOf())
        kem.privateKey.fill(0)
        val alice = Alice(acct.userId, uvk, base.signKeypairFromSeed(seed.copyOf()), acct.identityPub, Bytes.toHexLower(base.sha256(kem.publicKey)),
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

    @Test fun anAssistedRecoveryCommitOfAVersion2OperatorServedAStepWhoseKeyIsNotTheCardsIsRefused_keepsNothing_andEndsTheSession() = runBlocking<Unit> {
        val server = Assist(FakeInstance(base, kind = InstanceKind.PRIVATE, recoveryFp = recoveryFp), base)
        val s = server.inner
        val a = alice(server)

        // The next card of the chain, signed by the operator key in force, names alice as operator under ANOTHER key.
        val cardKey = base.signKeypairFromSeed(ByteArray(32) { 5 })
        cardKey.privateKey.fill(0)
        assertFalse(cardKey.publicKey.contentEquals(a.signing.publicKey), "the fixture: the card's key is not alice's")
        s.cards += InstanceCard.sign(
            base, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(base, s.cards.last()), s.origin, "Home", s.kind,
                a.userId, Bytes.toB64(cardKey.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        s.operatorUserId = a.userId
        // Her genesis in its honest version-2 form, signed by her own key, as a database from before version 3 holds it.
        val v2 = frame(
            a.signing,
            "{\"v\":2,\"purpose\":\"account-genesis\",\"userId\":\"${a.userId}\",\"identityKey\":\"${a.identityB64}\"," +
                "\"instanceId\":\"${s.instanceId}\",\"personalVaultId\":\"${a.vaultId}\",\"createdAt\":$CREATED}",
            GENESIS_PURPOSE,
        )
        s.account(email).genesis = Bytes.toB64(v2)
        // The step the commit's answer serves: the version-3 template over that genesis, honest in every field, signed by
        // alice's own key, which is not the key the card names.
        server.stepB64 = Bytes.toB64(frame(
            a.signing,
            "{\"v\":3,\"purpose\":\"identity-step\",\"userId\":\"${a.userId}\",\"identityKey\":\"${a.identityB64}\",\"kemKey\":\"${a.kemKey}\"," +
                "\"pqSig\":\"none\",\"genesisHash\":\"${Bytes.toHexLower(base.sha256(v2))}\",\"issuedAt\":$ISSUED}",
            STEP_PURPOSE,
        ))
        a.signing.privateKey.fill(0)

        // The desktop, as the desktop app runs the engine: its own WireAssistedRecovery and its own sink.
        val transport = BearerTransport(mapOf(server.origin to server))
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val d = EngineDesktopAppApi(
            AppEngine(AppPlatform.LINUX, "Laptop", transport, state, secure, base, { s.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        val r = d.assisted
        val target = assertIs<AssistedStep.ConfirmTarget>(r.start(email, server.origin))
        val requested = assertIs<AssistedStep.Requested>(r.request(target))
        val pin = assertNotNull(d.trust.pinFor(server.origin), "the fixture: the request pinned the server")
        assertEquals(a.userId, pin.operator, "the fixture: the pinned card names alice as operator")
        assertEquals(Bytes.toB64(cardKey.publicKey), pin.operatorSignKey, "the fixture: under the card's key")
        val waiting = assertIs<AssistedStep.Waiting>(r.verifyCode(requested, server.code))
        s.now += 7 * 86_400_000L
        server.fulfil(server.reqs.keys.single(), a.uvk, recoverySigner)
        a.uvk.fill(0)
        val check = assertIs<AssistedStep.CheckAccount>(r.poll(waiting))
        val choose = assertIs<AssistedStep.ChoosePassword>(r.confirmAccount(check, true))
        val pw = newPw.toCharArray()
        val stopped = assertIs<AssistedStep.Stopped>(r.commit(choose, pw), "the commit is refused")
        assertTrue(pw.all { it == '\u0000' }, "the new password is wiped")

        // The commit went to the server, and the session its answer opened is ended there, with nothing else sent on it.
        val sent = transport.sent
        val commit = sent.indexOfLast { it.route == WireRoute.RECOVERY_REQUEST_COMMIT }
        assertTrue(commit >= 0, "the fixture: the commit was sent")
        val after = sent.drop(commit + 1)
        assertTrue(after.any { it.route == WireRoute.LOGOUT || it.route == WireRoute.END_SESSION }, "the commit's session is ended: ${after.map { it.route }}")
        assertEquals(emptyList(), after.filter { it.bearer != null && it.route != WireRoute.LOGOUT }.map { it.route }, "nothing else is sent with the session")
        assertTrue(sent.none { it.route.path == STEP_PATH }, "no step is sent: ${sent.map { it.route }}")

        // Nothing of the account is kept.
        assertNotEquals(AppPhase.UNLOCKED, d.snapshot.phase, "the vault does not open")
        assertNull(d.keeper.session, "no session kept")
        assertNull(d.keeper.established, "no key of the account kept")
        assertNull(d.keeper.knownIdentity(a.userId), "no identity record kept")
        assertEquals(emptyList(), stepRecords(state) + stepRecords(secure), "no record of a step kept")
        assertTrue(r.keptOrigins().isEmpty(), "the request is gone with the commit")
        assertFalse(r.holdsOpened(server.origin), "nothing opened of the answer is held")

        // The refusal is §5.7.2's: the step's key is not the pinned card's.
        assertEquals("signer_not_pinned_key", stopped.reason, "refused by §5.7.2 step 7")
        d.close()
    }

    /** The names of the records of an accepted step (spec 01 §5.7.2 step 11) in [store]. */
    private fun stepRecords(store: DeviceState): List<String> =
        (store.keys() ?: emptySet()).filter { it.startsWith("ovh.identity-step") }.sorted()

    private companion object {
        const val GENESIS_PURPOSE = 5
        const val STEP_PURPOSE = 11
        const val CREATED = 1_794_744_000_000L
        const val ISSUED = 1_794_745_000_000L

        /** The identity step's route (spec 03 §0.2, row 97), named by its path so that this test reads the same without it. */
        const val STEP_PATH = "/api/v1/account/identity-step"
    }
}
