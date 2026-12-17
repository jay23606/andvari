package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.devicelink.DeviceLinkServer
import io.silencelen.andvari.core.client.devicelink.ExistingStep
import io.silencelen.andvari.core.client.devicelink.WireDeviceLinks
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The operator account's identity step on the desktop's own two roads that open an account with no sign-in, a kit
 * recovery's commit and a device link's pickup, for an operator account whose genesis is version 2 (spec 01 §5.7.2). The
 * engine runs as the desktop app runs it ([EngineDesktopAppApi]), and the card this device pinned names the account as
 * operator with the account's own Ed25519 key. Then:
 * 1. with the account's step served, the road opens the account through §5.7.2 and keeps H(step) and the checked pair's
 *    key once, beside the identity record (§5.7.2 step 11): the key is the pinned card's `operatorSignKey`, byte for byte;
 * 2. with no step served, nothing opens (`no_identity_step`, the identity fault), and nothing of the account is kept.
 * On neither road does the device make or send a step: only the command line makes one (§5.7.1).
 *
 * The step reaches the device as a server serves it: `identityStep` beside the account keys of each answer that carries
 * them, written into the answer's JSON. The kept records are read by their names in the device state.
 */
class OperatorStepDesktopRoadsTest {
    private val base = createCryptoProvider()
    private val password = "correct horse Battery 9 staple"
    private val replacement = "a brand new Master password 7"
    private val email = "alice@example.com"

    /** Keeps a copy of every 32-byte seed the X25519 key maker is handed: the registration's identity seed is one of them. */
    private class SeedCatch(private val inner: CryptoProvider) : CryptoProvider by inner {
        val seeds = ArrayList<ByteArray>()

        override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
            if (seed.size == 32) seeds += seed.copyOf()
            return inner.boxKeypairFromSeed(seed)
        }
    }

    /** [inner]'s answers; once [stepB64] is set, every answer that carries account keys carries it beside them. */
    private class StepServing(private val inner: WireClient) : WireClient by inner {
        var stepB64: String? = null

        override suspend fun <T> call(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = inner.call(route, pathParams, query, bodyJson, authenticated) { decode(served(route, it)) }

        override suspend fun <T> callProved(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> = inner.callProved(route, pathParams, query, bodyJson, proof, authenticated) { decode(served(route, it)) }

        /** [body] with `identityStep` beside the keys it carries: the keys themselves, a session's `accountKeys`, or a pickup's. */
        private fun served(route: WireRoute, body: String): String {
            val step = stepB64 ?: return body
            val o = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return body
            fun withStep(keys: JsonObject) = JsonObject(keys + ("identityStep" to JsonPrimitive(step)))
            if (route == WireRoute.ACCOUNT_KEYS) return withStep(o).toString()
            (o["accountKeys"] as? JsonObject)?.let { return JsonObject(o + ("accountKeys" to withStep(it))).toString() }
            val session = o["session"] as? JsonObject ?: return body
            val keys = session["accountKeys"] as? JsonObject ?: return body
            return JsonObject(o + ("session" to JsonObject(session + ("accountKeys" to withStep(keys))))).toString()
        }
    }

    /** What alice's identity seed makes, read back from the seed her registration used. */
    private class Alice(val userId: String, val signing: KeyPairBytes, val identityB64: String, val kemKey: String, val vaultId: String)

    /** The desktop that takes the road: its engine, the transport it sends on, and its device state. */
    private class Desktop(val app: EngineAppApi, val transport: BearerTransport, val state: MemoryDeviceState)

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun x25519Of(seed: ByteArray): String {
        val pair = base.boxKeypairFromSeed(seed.copyOf())
        pair.privateKey.fill(0)
        return Bytes.toB64(pair.publicKey)
    }

    /** Alice as her registration on [server] made her, from her identity seed among [caught]'s. */
    private fun aliceOf(server: FakeInstance, caught: SeedCatch): Alice {
        val acct = server.account(email)
        val seed = assertNotNull(caught.seeds.firstOrNull { x25519Of(it) == acct.identityPub }, "the fixture: the registration's identity seed")
        val kem = AccountKem.fromIdentitySeed(base, seed.copyOf())
        kem.privateKey.fill(0)
        val alice = Alice(acct.userId, base.signKeypairFromSeed(seed.copyOf()), acct.identityPub, Bytes.toHexLower(base.sha256(kem.publicKey)),
            assertNotNull(acct.personalWrap, "the fixture: alice's personal wrap").vaultId)
        seed.fill(0)
        return alice
    }

    /** A signed-statement frame of [statement] under [purpose], signed by [signing], from raw bytes (spec 01 §5.1). */
    private fun frame(signing: KeyPairBytes, statement: String, purpose: Int): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = base.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
    }

    /**
     * Alice becomes the operator account of [s], a version-2 operator as a database from before version 3 holds one: the
     * next card of the chain, signed by the operator key in force, names her with her own Ed25519 key; the server's answers
     * give her the operator role; her genesis is served in its honest version-2 form. Answers that genesis.
     */
    private fun makeVersion2Operator(s: FakeInstance, a: Alice): ByteArray {
        s.cards += InstanceCard.sign(
            base, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(base, s.cards.last()), s.origin, "Home", s.kind,
                a.userId, Bytes.toB64(a.signing.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        s.operatorUserId = a.userId
        val v2 = frame(
            a.signing,
            "{\"v\":2,\"purpose\":\"account-genesis\",\"userId\":\"${a.userId}\",\"identityKey\":\"${a.identityB64}\"," +
                "\"instanceId\":\"${s.instanceId}\",\"personalVaultId\":\"${a.vaultId}\",\"createdAt\":$CREATED}",
            GENESIS_PURPOSE,
        )
        s.account(email).genesis = Bytes.toB64(v2)
        return v2
    }

    /** Alice's honest identity step over [genesis] (the version-3 template of spec 01 §5.1), signed by her own key. */
    private fun step(a: Alice, genesis: ByteArray): ByteArray = frame(
        a.signing,
        "{\"v\":3,\"purpose\":\"identity-step\",\"userId\":\"${a.userId}\",\"identityKey\":\"${a.identityB64}\",\"kemKey\":\"${a.kemKey}\"," +
            "\"pqSig\":\"none\",\"genesisHash\":\"${Bytes.toHexLower(base.sha256(genesis))}\",\"issuedAt\":$ISSUED}",
        STEP_PURPOSE,
    )

    /** A desktop over [serving], as the desktop app runs the engine. */
    private fun desktop(serving: StepServing, now: () -> Long): Desktop {
        val transport = BearerTransport(mapOf(serving.origin to serving))
        val state = MemoryDeviceState()
        val app = EngineDesktopAppApi(
            AppEngine(AppPlatform.LINUX, "Laptop", transport, state, MemoryDeviceState(), base, now, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        )
        app.linkPollMs = Long.MAX_VALUE
        app.start()
        return Desktop(app, transport, state)
    }

    /** The two records of an accepted step this device keeps for [userId] (spec 01 §5.7.2 step 11), by their names. */
    private fun stepRecords(d: Desktop, userId: String): Pair<String?, String?> =
        d.state.get("ovh.identity-step|$userId") to d.state.get("ovh.identity-step-key|$userId")

    /** [d] keeps H([step]) and the pinned card's pair for alice, one record of each, and nothing of another account. */
    private fun keepsTheStepOnce(what: String, d: Desktop, a: Alice, step: ByteArray, origin: String) {
        val (hash, key) = stepRecords(d, a.userId)
        assertEquals(Bytes.toHexLower(base.sha256(step)), hash, "$what: the hash of the step the open accepted is kept")
        val pin = assertNotNull(d.app.trust.pinFor(origin), "$what: the fixture: the card this device pinned")
        assertEquals(a.userId, pin.operator, "$what: the fixture: the pinned card names alice as operator")
        assertContentEquals(Bytes.fromB64(pin.operatorSignKey), Bytes.fromB64(assertNotNull(key, "$what: the pair's key is kept")),
            "$what: the kept pair's key is the pinned card's operatorSignKey, byte for byte")
        assertContentEquals(a.signing.publicKey, Bytes.fromB64(key), "$what: and it is alice's own Ed25519 key")
        val names = d.state.keys().filter { it.startsWith("ovh.identity-step|") || it.startsWith("ovh.identity-step-key|") }.sorted()
        assertEquals(listOf("ovh.identity-step-key|${a.userId}", "ovh.identity-step|${a.userId}"), names, "$what: one record of each, for alice only")
    }

    /** Nothing of alice's account is kept on [d]: no session, no key, no identity record, no record of a step. */
    private fun keepsNothing(what: String, d: Desktop, a: Alice) {
        assertNotEquals(AppPhase.UNLOCKED, d.app.snapshot.phase, "$what: the vault does not open")
        assertNull(d.app.keeper.session, "$what: no session kept")
        assertNull(d.app.keeper.established, "$what: no key of the account kept")
        assertNull(d.app.keeper.knownIdentity(a.userId), "$what: no identity record kept")
        assertEquals(null to null, stepRecords(d, a.userId), "$what: no record of a step kept")
    }

    /** The road never makes or sends a step: no request reaches the step's route. */
    private fun sendsNoStep(what: String, d: Desktop) =
        assertTrue(d.transport.sent.none { it.route.path == STEP_PATH }, "$what: no step is sent: ${d.transport.sent.map { it.route }}")

    /** A lock and an unlock with [pw]: the vault opens again from the kept copy and the kept records stay as written. */
    private suspend fun lockAndUnlockKeepTheRecords(what: String, d: Desktop, a: Alice, pw: String) {
        val before = stepRecords(d, a.userId)
        d.app.lock()
        assertEquals(VaultUnlockResult.DONE, d.app.unlock(assertNotNull(d.app.snapshot.locked, "$what: locked"), pw), "$what: the unlock opens it again")
        assertEquals(before, stepRecords(d, a.userId), "$what: the records stay as the first accepting open wrote them")
    }

    // ---- The kit recovery's commit ----

    private class KitWorld(val server: FakeInstance, val serving: StepServing, val alice: Alice, val v2: ByteArray, val qrPayload: String)

    /** Alice registers on another device, keeping her kit; then she is a version-2 operator of the server. */
    private suspend fun kitWorld(): KitWorld {
        val caught = SeedCatch(base)
        val k = SweepSteps(caught)
        val server = FakeInstance(caught)
        val (_, kit) = k.registerKeepingKit(k.otherDevice(server), "h.example", email)
        val alice = aliceOf(server, caught)
        val v2 = makeVersion2Operator(server, alice)
        return KitWorld(server, StepServing(server), alice, v2, kit.qrPayload)
    }

    /** The kit scanned on [d], through its Trust Gate, confirmed; the replacement password chosen: the commit's answer. */
    private suspend fun recoverWithKit(d: Desktop, qrPayload: String): ReplacePasswordResult {
        val a = d.app
        a.entry.openSignIn(a.at())
        a.entry.openForgot(a.at())
        a.entry.openKitEntry(a.at())
        assertEquals(KitScanResult.DONE, a.entry.submitKit(a.at(), qrPayload, PayloadSource.SCANNED))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(KitRecoverResult.DONE, a.entry.confirmKitRecovery(a.at()), "the kit is taken on a desktop")
        return a.entry.chooseReplacementPassword(a.at(), replacement)
    }

    /**
     * PROVES: a desktop's kit recovery of a version-2 operator account served its step opens the account with that step
     * (the commit, the new kit, the vault) and keeps H(step) and the pinned card's pair, once; it sends no step.
     */
    @Test fun aDesktopKitRecoveryOfAVersion2OperatorOpensWithTheServedStep_andKeepsItsHashAndPairOnce() = runBlocking<Unit> {
        val w = kitWorld()
        val step = step(w.alice, w.v2)
        w.serving.stepB64 = Bytes.toB64(step)
        val d = desktop(w.serving) { w.server.now }
        assertEquals(ReplacePasswordResult.DONE, recoverWithKit(d, w.qrPayload), "the commit opens the account with the served step")
        assertEquals(AppPhase.ENTRY, d.app.snapshot.phase, "the vault opens only once the new kit is saved")
        SweepSteps(base).confirmKit(d.app)
        assertEquals(AppPhase.UNLOCKED, d.app.snapshot.phase, "the vault is open")
        assertEquals(w.alice.userId, assertNotNull(d.app.keeper.session, "the session is kept").userId)
        keepsTheStepOnce("the kit recovery", d, w.alice, step, w.server.origin)
        sendsNoStep("the kit recovery", d)
        lockAndUnlockKeepTheRecords("the kit recovery", d, w.alice, replacement)
        d.app.close()
    }

    /**
     * PROVES: with no step served, the commit stands at the server but the account does not open on the desktop
     * (`no_identity_step`), nothing of it is kept, the commit's session is ended there, and no step is made or sent.
     * A control at a tree without the step: it refuses the same way there (`bad_statement`).
     */
    @Test fun aDesktopKitRecoveryOfAVersion2OperatorWithNoStepServedOpensNothing_andKeepsNothing() = runBlocking<Unit> {
        val w = kitWorld()
        val d = desktop(w.serving) { w.server.now }
        assertEquals(ReplacePasswordResult.COMMITTED_NOT_OPENED, recoverWithKit(d, w.qrPayload), "the commit stands; the account does not open")
        keepsNothing("no step served", d, w.alice)
        sendsNoStep("no step served", d)
        val sent = d.transport.sent
        val commit = sent.indexOfLast { it.route == WireRoute.RECOVERY_SELF_COMMIT }
        assertTrue(commit >= 0, "the fixture: the commit was sent")
        val after = sent.drop(commit + 1)
        assertTrue(after.any { it.route == WireRoute.LOGOUT || it.route == WireRoute.END_SESSION }, "the commit's session is ended: ${after.map { it.route }}")
        d.app.close()
    }

    // ---- The device link's pickup ----

    private class LinkWorld(val instance: FakeInstance, val server: DeviceLinkServer, val e: WireDeviceLinks, val serving: StepServing, val alice: Alice, val v2: ByteArray)

    private class Sink : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    /** Alice registers on an existing device (E) that keeps her account open to link from; then she is a version-2 operator. */
    private suspend fun linkWorld(): LinkWorld {
        val caught = SeedCatch(base)
        val instance = FakeInstance(caught)
        val server = DeviceLinkServer(instance)
        val eState = MemoryDeviceState()
        val eTrust = instance.pinnedTrust(eState)
        val sink = Sink()
        val onboarding = WireOnboarding(instance.origin, server.client(null), eTrust, KnownDevices(eState, caught), sink, caught, eState, "desktop", "Laptop",
            { instance.now }, work = Dispatchers.Unconfined)
        onboarding.signupStart(email, true)
        val ticket = assertIs<SignupVerify.Ticket>(onboarding.signupVerify(email, "482915"))
        val reg = assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(email, "Alice", password.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
        val session = sink.sessions.single()
        val acct = LinkAccount.of(session, "Alice", StoredAccountState(reg.userId, session.account.uvk, server.client(reg.userId), caught, eState))
        val e = WireDeviceLinks({ server.client(reg.userId, it) }, eTrust, eState, caught, { instance.now }, { acct }, KnownDevices(eState, caught), sink,
            { _, _ -> }, "Laptop", "desktop")
        instance.account(email).recoveryConfirmed = true
        val alice = aliceOf(instance, caught)
        val v2 = makeVersion2Operator(instance, alice)
        server.pickupRole = "operator"
        return LinkWorld(instance, server, e, StepServing(server.client(null)), alice, v2)
    }

    /** The link E shows, scanned on [d], through the device-link Trust Gate to the code; E types it and approves. */
    private suspend fun LinkWorld.toPassword(d: Desktop): EntryScreen.LinkDevicePassword {
        val a = d.app
        a.entry.openSignIn(a.at())
        a.entry.openLinkDevice(a.at())
        val shown = assertIs<ExistingStep.Shown>(e.create())
        assertEquals(DeviceLinkScanResult.DONE, a.entry.submitDeviceLink(a.at(), shown.url, PayloadSource.SCANNED))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at<EntryScreen.TrustGate>()))
        val fixed = assertIs<ExistingStep.ClaimFixed>(e.advance(shown))
        assertTrue(a.entryFlow.pollDeviceLink())
        val code = a.at<EntryScreen.LinkDeviceCode>().code
        val type = assertIs<ExistingStep.TypeDigits>(e.advance(fixed))
        val ok = assertIs<ExistingStep.Approvable>(e.typeDigits(type, code))
        assertIs<ExistingStep.Approved>(e.approve(ok))
        assertTrue(!a.entryFlow.pollDeviceLink(), "the poll stops at the password")
        return a.at()
    }

    /**
     * PROVES: a desktop's device-link pickup of a version-2 operator account served its step opens the account with that
     * step and keeps H(step) and the pinned card's pair, once; it sends no step.
     */
    @Test fun aDesktopLinkPickupOfAVersion2OperatorOpensWithTheServedStep_andKeepsItsHashAndPairOnce() = runBlocking<Unit> {
        val w = linkWorld()
        val step = step(w.alice, w.v2)
        w.serving.stepB64 = Bytes.toB64(step)
        val d = desktop(w.serving) { w.instance.now }
        assertEquals(LinkPasswordResult.DONE, d.app.entry.submitLinkPassword(w.toPassword(d), password), "the pickup opens the account with the served step")
        assertEquals(AppPhase.UNLOCKED, d.app.snapshot.phase, "the vault is open")
        assertEquals(w.alice.userId, assertNotNull(d.app.keeper.session, "the session is kept").userId)
        keepsTheStepOnce("the pickup", d, w.alice, step, w.instance.origin)
        sendsNoStep("the pickup", d)
        lockAndUnlockKeepTheRecords("the pickup", d, w.alice, password)
        d.app.close()
    }

    /**
     * PROVES: with no step served, the pickup ends with the identity fault on the desktop (`no_identity_step`), nothing of
     * the account is kept, and no step is made or sent. A control at a tree without the step: it refuses the same way
     * there (`bad_statement`).
     */
    @Test fun aDesktopLinkPickupOfAVersion2OperatorWithNoStepServedOpensNothing_andKeepsNothing() = runBlocking<Unit> {
        val w = linkWorld()
        val d = desktop(w.serving) { w.instance.now }
        assertEquals(LinkPasswordResult.IDENTITY_FAULT, d.app.entry.submitLinkPassword(w.toPassword(d), password), "the identity fault")
        assertEquals(LinkDeviceEnd.IDENTITY_FAULT, d.app.at<EntryScreen.LinkDeviceEnded>().outcome)
        keepsNothing("no step served", d, w.alice)
        sendsNoStep("no step served", d)
        d.app.close()
    }

    private companion object {
        const val GENESIS_PURPOSE = 5
        const val STEP_PURPOSE = 11
        const val CREATED = 1_794_744_000_000L
        const val ISSUED = 1_794_745_000_000L

        /** The identity step's route (spec 03 §0.2, row 97), named by its path so that this test reads the same without it. */
        const val STEP_PATH = "/api/v1/account/identity-step"
    }
}
