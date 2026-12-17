package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptUnlock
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
import io.silencelen.andvari.core.app.engine.OperatorStepPlatformSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The operator account on a phone, once the identity step exists, for every genesis form the operator account can have:
 * version 2 with no step, version 2 with its step served, version 3. The engine runs as a phone (Android, iOS) exactly as
 * the apps run it: an [EngineAppApi] that is not the desktop one.
 *
 * The phone apps never open the operator account (the onboarding and trust design, 2026-11-15, section 9.1 "On a phone"
 * and section 12.2 rule 7: operator views are desktop and command line only). So on a phone:
 *
 * 1. The operator account signing in on a phone that holds nothing of it is refused as the operator account FIRST (the
 *    operator line, the session ended, nothing of the account kept, nothing else sent with it: no step posted, nothing
 *    read), before its genesis is weighed, in every form. The identity step's exception (a version-2 genesis that opens
 *    with its step, or before its step on the account's own device) never applies there.
 * 2. An account kept on the phone that a newer verified card names as operator (a handover) is held: the phone stops
 *    using it at once, sends nothing more with it (not even a sign-out), keeps its copy locked, and nothing opens it
 *    again, whatever genesis the server now serves.
 * 3. A phone that keeps the account's copy and signs in again when the server says the account is the operator is
 *    refused the same way, first, and keeps the copy locked.
 *
 * Desktop and command line are the identity step's own tests' business; the one control here is that they are the
 * platforms the exception may apply to ([OperatorStepPlatformSeam.exceptionMayApply], the only name not built yet).
 * The step reaches the phone as a server serves it: the field `identityStep` (the specification's name) beside the
 * account keys, written into the answers' JSON, so no other name is guessed.
 *
 * Change an assertion only with a written security review.
 */
class OperatorStepPhoneTest {
    private val base = createCryptoProvider()
    private val password = "correct horse Battery 9 staple"
    private val email = "alice@example.com"
    private val phones = listOf(AppPlatform.ANDROID, AppPlatform.IOS)

    private enum class Form(val shown: String) { V2_NO_STEP("version 2, no step"), V2_WITH_STEP("version 2 with its step"), V3("version 3") }

    /** The fake instance, answering through this: once [stepB64] is set, every answer carrying account keys carries it too. */
    private class StepServing(val inner: FakeInstance) : WireClient by inner {
        var stepB64: String? = null

        override suspend fun <T> call(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = inner.call(route, pathParams, query, bodyJson, authenticated) { decode(served(route, it)) }

        override suspend fun <T> callProved(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> = inner.callProved(route, pathParams, query, bodyJson, proof, authenticated) { decode(served(route, it)) }

        /** [body] with `identityStep` beside the account keys it carries (the keys themselves, or a session's `accountKeys`). */
        private fun served(route: WireRoute, body: String): String {
            val step = stepB64 ?: return body
            val o = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return body
            if (route == WireRoute.ACCOUNT_KEYS) return JsonObject(o + ("identityStep" to JsonPrimitive(step))).toString()
            val keys = o["accountKeys"] as? JsonObject ?: return body
            return JsonObject(o + ("accountKeys" to JsonObject(keys + ("identityStep" to JsonPrimitive(step))))).toString()
        }
    }

    /** Keeps a copy of every 32-byte seed the X25519 key maker is handed: the registration's identity seed is one of them. */
    private class SeedCatch(private val base: CryptoProvider) : CryptoProvider by base {
        val seeds = ArrayList<ByteArray>()

        override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
            if (seed.size == 32) seeds += seed.copyOf()
            return base.boxKeypairFromSeed(seed)
        }
    }

    private class Device(val app: EngineAppApi, val transport: BearerTransport, val state: MemoryDeviceState, val secure: MemoryDeviceState)

    /** What alice's identity seed makes, read back from the seed her registration used. */
    private class Alice(val userId: String, val signing: KeyPairBytes, val identityB64: String, val kemKey: String, val vaultId: String)

    private class World(val server: FakeInstance, val serving: StepServing, val first: Device, val alice: Alice)

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun device(
        platform: AppPlatform, serving: StepServing, crypto: CryptoProvider = base, state: MemoryDeviceState = MemoryDeviceState(),
        secure: MemoryDeviceState = MemoryDeviceState(), transport: BearerTransport = BearerTransport(mapOf(serving.origin to serving)),
    ): Device {
        val app = EngineAppApi(
            AppEngine(platform, "phone", transport, state, secure, crypto, { serving.inner.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        )
        app.linkPollMs = Long.MAX_VALUE
        app.start()
        return Device(app, transport, state, secure)
    }

    /** Alice registers on a phone running as [platform] and saves her kit: her vault is open there. */
    private suspend fun register(a: EngineAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", password, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the fixture: alice's vault is open on her first phone")
    }

    private fun x25519Of(seed: ByteArray): String {
        val pair = base.boxKeypairFromSeed(seed.copyOf())
        pair.privateKey.fill(0)
        return Bytes.toB64(pair.publicKey)
    }

    /** The server, and alice registered on a first phone running as [platform], with what her identity seed makes. */
    private suspend fun world(platform: AppPlatform): World {
        val server = FakeInstance(base)
        val serving = StepServing(server)
        val caught = SeedCatch(base)
        val first = device(platform, serving, caught)
        register(first.app)
        val acct = server.account(email)
        val seed = assertNotNull(caught.seeds.firstOrNull { x25519Of(it) == acct.identityPub }, "the fixture: the registration's identity seed")
        val kem = AccountKem.fromIdentitySeed(base, seed.copyOf())
        kem.privateKey.fill(0)
        val alice = Alice(acct.userId, base.signKeypairFromSeed(seed.copyOf()), acct.identityPub, Bytes.toHexLower(base.sha256(kem.publicKey)),
            assertNotNull(acct.personalWrap, "the fixture: alice's personal wrap").vaultId)
        seed.fill(0)
        return World(server, serving, first, alice)
    }

    /** A signed-statement frame of [statement] under [purpose], signed by [signing], from raw bytes (spec 01 section 5.1). */
    private fun frame(signing: KeyPairBytes, statement: String, purpose: Int): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = base.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
    }

    /** Alice's honest version-2 genesis (the template every genesis had before version 3), signed by her own key. */
    private fun v2Genesis(a: Alice, instanceId: String): ByteArray = frame(
        a.signing,
        "{\"v\":2,\"purpose\":\"account-genesis\",\"userId\":\"${a.userId}\",\"identityKey\":\"${a.identityB64}\"," +
            "\"instanceId\":\"$instanceId\",\"personalVaultId\":\"${a.vaultId}\",\"createdAt\":$CREATED}",
        GENESIS_PURPOSE,
    )

    /** Alice's honest identity step over [genesis] (the version-3 template of spec 01 section 5.1), signed by her own key. */
    private fun step(a: Alice, genesis: ByteArray): ByteArray = frame(
        a.signing,
        "{\"v\":3,\"purpose\":\"identity-step\",\"userId\":\"${a.userId}\",\"identityKey\":\"${a.identityB64}\",\"kemKey\":\"${a.kemKey}\"," +
            "\"pqSig\":\"none\",\"genesisHash\":\"${Bytes.toHexLower(base.sha256(genesis))}\",\"issuedAt\":$ISSUED}",
        STEP_PURPOSE,
    )

    /**
     * Alice becomes the operator account: the next card of the chain, signed by the operator key in force, names her with
     * her own Ed25519 key (unless [byCard] is false: a server that says operator at a sign-in, its chain unchanged), and
     * the server's answers give her the operator role. From then on the server serves her genesis in [form] (a version-2
     * genesis is her own honest one, as a database from before version 3 holds it).
     */
    private fun makeOperator(w: World, form: Form, byCard: Boolean = true) {
        val s = w.server
        if (byCard) {
            s.cards += InstanceCard.sign(
                base, s.operatorSign,
                CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(base, s.cards.last()), s.origin, "Home", s.kind,
                    w.alice.userId, Bytes.toB64(w.alice.signing.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
            )
        }
        s.operatorUserId = w.alice.userId
        if (form == Form.V3) return
        val v2 = v2Genesis(w.alice, s.instanceId)
        s.account(email).genesis = Bytes.toB64(v2)
        if (form == Form.V2_WITH_STEP) w.serving.stepB64 = Bytes.toB64(step(w.alice, v2))
    }

    /** A password sign-in of alice on [a], a phone that holds nothing yet: the address typed, the Trust Gate confirmed. */
    private suspend fun signIn(a: EngineAppApi, origin: String): SignInAnswer {
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), origin))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        return a.entry.submitSignIn(a.at(), email, password)
    }

    /** The session the last sign-in on [transport] opened is ended at the server, and nothing else is sent with it: no step, no read. */
    private fun sessionEndedAndNothingElseSent(what: String, transport: BearerTransport) {
        val sent = transport.sent
        val login = sent.indexOfLast { it.route == WireRoute.LOGIN }
        assertTrue(login >= 0, "$what: the fixture: the sign-in was sent")
        val after = sent.drop(login + 1)
        val withSession = after.filter { it.bearer != null }.map { it.route }
        // Ended with the session's own token (sign-out), or by its refresh token (the end-session route takes no bearer).
        assertTrue(WireRoute.LOGOUT in withSession || after.any { it.route == WireRoute.END_SESSION }, "$what: the session is ended at the server: ${after.map { it.route }}")
        assertEquals(emptyList(), withSession.filter { it != WireRoute.LOGOUT }, "$what: nothing else is sent with the session")
    }

    /** Part 1 for one form, on each phone platform. */
    private suspend fun signingInOnAPhone(form: Form) {
        for (platform in phones) {
            val what = "$platform, ${form.shown}"
            val w = world(AppPlatform.ANDROID)
            makeOperator(w, form)
            w.first.app.close()
            val b = device(platform, w.serving)
            val answer = signIn(b.app, w.server.origin)

            assertFalse(Seam.exceptionMayApply(platform), "$what: the identity step's exception never applies on a phone")
            // The vault never opens, and no key of the account is kept.
            assertNotEquals(AppPhase.UNLOCKED, b.app.snapshot.phase, "$what: the vault does not open")
            assertNull(b.app.content, "$what: no vault")
            assertNull(b.app.keeper.established, "$what: no key of the account is kept")
            // The operator refusal, before the genesis is weighed: never the identity fault of a version-2 genesis.
            assertEquals(SignInAnswer.OPERATOR_NEEDS_COMPUTER, answer, "$what: refused as the operator account")
            // Nothing of the account kept, across a restart too.
            assertNull(b.app.keeper.session, "$what: nothing of the account is kept on the phone")
            sessionEndedAndNothingElseSent(what, b.transport)
            b.app.close()
            val again = device(platform, w.serving, state = b.state, secure = b.secure, transport = b.transport)
            assertNull(again.app.keeper.session, "$what: nothing of the account after a restart")
            assertNotEquals(AppPhase.UNLOCKED, again.app.snapshot.phase, "$what: nothing opens after a restart")
            again.app.close()
        }
    }

    /** Part 2 for one form, on each phone platform. */
    private suspend fun heldOnAPhone(form: Form) {
        for (platform in phones) {
            val what = "$platform, ${form.shown}"
            val w = world(platform)
            val a = w.first
            makeOperator(w, form)
            // The handover is found by the next sync's chain check, with the vault open.
            assertNotNull(a.app.content, "$what: the fixture: the vault is open").syncQuietly()

            assertFalse(Seam.exceptionMayApply(platform), "$what: the identity step's exception never applies on a phone")
            // The phone stops using the account at once: the vault closes and its keys are wiped.
            assertEquals(AppPhase.ENTRY, a.app.snapshot.phase, "$what: the vault closed")
            assertNull(a.app.content, "$what: no vault")
            assertNull(a.app.keeper.established, "$what: the keys are wiped")
            assertTrue(assertNotNull(a.app.keeper.session, "$what: the record stays").heldAsOperator, "$what: held as the operator account")
            val first = a.app.at<EntryScreen.FirstRun>()
            assertEquals(FirstRunNotice.OPERATOR_NEEDS_COMPUTER, first.notice, "$what: the first screen says why")
            assertNotNull(first.heldAsOperator, "$what: the held account is shown, for the person to remove")
            val listed = "${w.server.origin}|${w.alice.userId}"
            assertTrue(a.state.get(EngineAppApi.HELD_KEY).orEmpty().contains(listed), "$what: the copy stays on the phone")

            // Nothing opens it and nothing is sent with it: not the password, not the app coming back, not the network.
            val before = a.transport.sent.size
            a.app.returnedToForeground()
            a.app.networkReturned()
            assertEquals(KeptUnlock.HeldAsOperator, a.app.keeper.unlock(password.toCharArray()), "$what: the password opens nothing")
            assertNull(a.app.keeper.established, "$what: no key after the password")
            assertEquals(before, a.transport.sent.size, "$what: nothing sent: ${a.transport.sent.drop(before).map { it.route }}")

            // Across a restart: still held, the copy still kept, nothing opens it, nothing goes out with it.
            a.app.close()
            val again = device(platform, w.serving, state = a.state, secure = a.secure, transport = a.transport)
            assertTrue(assertNotNull(again.app.keeper.session, "$what: after a restart").heldAsOperator, "$what: still held after a restart")
            assertEquals(KeptUnlock.HeldAsOperator, again.app.keeper.unlock(password.toCharArray()), "$what: nothing opens it after a restart")
            assertNull(again.app.keeper.established, "$what: no key after a restart")
            assertTrue(again.state.get(EngineAppApi.HELD_KEY).orEmpty().contains(listed), "$what: the copy stays after a restart")
            val after = again.transport.sent.drop(before)
            assertEquals(emptyList(), after.filter { it.bearer != null }.map { it.route }, "$what: nothing is sent with the account after a restart")
            assertEquals(0, again.transport.bearersFor(WireRoute.LOGOUT).size, "$what: not even a sign-out")
            again.app.close()
        }
    }

    /** Part 3 for one form, on each phone platform. */
    private suspend fun signingInAgainOnAPhoneThatKeepsTheCopy(form: Form) {
        for (platform in phones) {
            val what = "$platform, ${form.shown}"
            val w = world(platform)
            val a = w.first
            val origin = w.server.origin
            a.app.keeper.endedByServer(origin)
            assertEquals(AppPhase.LOCKED, a.app.snapshot.phase, "$what: the fixture: the session ended by the server, the copy kept locked")
            a.app.signInAgain(assertNotNull(a.app.snapshot.locked, "$what: the fixture: the locked screen"))
            makeOperator(w, form, byCard = false)
            val answer = signIn(a.app, origin)

            assertFalse(Seam.exceptionMayApply(platform), "$what: the identity step's exception never applies on a phone")
            assertNotEquals(AppPhase.UNLOCKED, a.app.snapshot.phase, "$what: the vault does not open")
            assertNull(a.app.content, "$what: no vault")
            assertNull(a.app.keeper.established, "$what: no key of the account is kept open")
            // The operator refusal, before the genesis is weighed: never the identity fault of a version-2 genesis.
            assertEquals(SignInAnswer.OPERATOR_NEEDS_COMPUTER, answer, "$what: refused as the operator account")
            val listed = "$origin|${w.alice.userId}"
            assertTrue(a.state.get(EngineAppApi.HELD_KEY).orEmpty().contains(listed), "$what: the copy stays on the phone, locked")
            sessionEndedAndNothingElseSent(what, a.transport)
            a.app.close()
            val again = device(platform, w.serving, state = a.state, secure = a.secure, transport = a.transport)
            assertTrue(again.state.get(EngineAppApi.HELD_KEY).orEmpty().contains(listed), "$what: the copy stays after a restart")
            assertNotEquals(AppPhase.UNLOCKED, again.app.snapshot.phase, "$what: nothing opens after a restart")
            assertNull(again.app.keeper.established, "$what: no key after a restart")
            again.app.close()
        }
    }

    /**
     * PROVES: on Android and on iOS, the operator account (named by the newest verified card, given the operator role)
     * whose genesis is version 2 and that has taken no step is refused at sign-in as the operator account
     * (`OPERATOR_NEEDS_COMPUTER`), its session ended and nothing else sent with it, nothing of it kept, the vault never
     * open; the step's exception does not apply on a phone (the phone does not open the account and posts no step).
     * RED TODAY: yes, at the answer: the account's open runs before the operator check, so a version-2 genesis is the
     * identity fault (`IDENTITY_FAULT`), not the operator refusal.
     * GREEN WITH: the change, which refuses the operator account on a phone before its genesis is weighed.
     */
    @Test fun theOperatorAccountSigningInOnAPhoneIsRefusedAsTheOperatorFirst_version2GenesisWithoutAStep() = runBlocking<Unit> {
        signingInOnAPhone(Form.V2_NO_STEP)
    }

    /**
     * PROVES: as above, with the account's honest identity step served beside its version-2 genesis.
     * RED TODAY: yes, at the answer (`IDENTITY_FAULT`: today the step is not read, and the version-2 genesis is refused
     * by the open before the operator check).
     * GREEN WITH: the change: the operator refusal first on a phone, and the step's exception kept off phones.
     */
    @Test fun theOperatorAccountSigningInOnAPhoneIsRefusedAsTheOperatorFirst_version2GenesisWithItsStep() = runBlocking<Unit> {
        signingInOnAPhone(Form.V2_WITH_STEP)
    }

    /**
     * PROVES: as above, for an operator account with a version-3 genesis (an account a handover made the operator).
     * RED TODAY: no. Green at base, guard: the version-3 genesis opens, and the role check then refuses the session.
     * GREEN WITH: the change, which must keep it.
     */
    @Test fun theOperatorAccountSigningInOnAPhoneIsRefusedAsTheOperatorFirst_version3Genesis() = runBlocking<Unit> {
        signingInOnAPhone(Form.V3)
    }

    /**
     * PROVES: on Android and on iOS, an account kept on the phone, its vault open, that a newer verified card names as
     * operator while the server now serves its genesis as version 2 with no step, is held: the vault closes, the keys are
     * wiped, the first screen says why, the copy stays locked on the phone, the password opens nothing, nothing is sent
     * with it (not even a sign-out), and all of that holds across a restart.
     * RED TODAY: no. Green at base, guard: the phone holds it at the card check, before anything is read again.
     * GREEN WITH: the change, which must keep it.
     */
    @Test fun anAccountANewerCardNamesAsOperatorIsHeldOnThePhone_version2GenesisWithoutAStep() = runBlocking<Unit> {
        heldOnAPhone(Form.V2_NO_STEP)
    }

    /**
     * PROVES: as above, with the account's honest identity step served beside its version-2 genesis.
     * RED TODAY: no. Green at base, guard.
     * GREEN WITH: the change, which must keep it.
     */
    @Test fun anAccountANewerCardNamesAsOperatorIsHeldOnThePhone_version2GenesisWithItsStep() = runBlocking<Unit> {
        heldOnAPhone(Form.V2_WITH_STEP)
    }

    /**
     * PROVES: as above, the server serving the account's version-3 genesis unchanged.
     * RED TODAY: no. Green at base, guard (the existing rule of the engine).
     * GREEN WITH: the change, which must keep it.
     */
    @Test fun anAccountANewerCardNamesAsOperatorIsHeldOnThePhone_version3Genesis() = runBlocking<Unit> {
        heldOnAPhone(Form.V3)
    }

    /**
     * PROVES: on Android and on iOS, a phone that keeps the account's copy (its session ended by the server, the copy
     * locked) signs in again while the server now says the account is the operator and serves its genesis as version 2
     * with no step: refused as the operator account (`OPERATOR_NEEDS_COMPUTER`), the vault never open, the copy kept
     * locked on the phone (across a restart too), the sign-in's session ended and nothing else sent with it.
     * RED TODAY: yes, at the answer (`IDENTITY_FAULT`: the account's open runs before the operator check).
     * GREEN WITH: the change, which refuses the operator account on a phone before its genesis is weighed.
     */
    @Test fun aPhoneThatKeepsTheCopySigningInAgainIsRefusedAsTheOperatorFirst_version2GenesisWithoutAStep() = runBlocking<Unit> {
        signingInAgainOnAPhoneThatKeepsTheCopy(Form.V2_NO_STEP)
    }

    /**
     * PROVES: as above, with the account's honest identity step served beside its version-2 genesis.
     * RED TODAY: yes, at the answer (`IDENTITY_FAULT`).
     * GREEN WITH: the change: the operator refusal first on a phone, and the step's exception kept off phones.
     */
    @Test fun aPhoneThatKeepsTheCopySigningInAgainIsRefusedAsTheOperatorFirst_version2GenesisWithItsStep() = runBlocking<Unit> {
        signingInAgainOnAPhoneThatKeepsTheCopy(Form.V2_WITH_STEP)
    }

    /**
     * PROVES: as above, the server serving the account's version-3 genesis unchanged.
     * RED TODAY: no. Green at base, guard (the existing rule of the engine).
     * GREEN WITH: the change, which must keep it.
     */
    @Test fun aPhoneThatKeepsTheCopySigningInAgainIsRefusedAsTheOperatorFirst_version3Genesis() = runBlocking<Unit> {
        signingInAgainOnAPhoneThatKeepsTheCopy(Form.V3)
    }

    /**
     * PROVES (control): the desktop app's platforms (Windows, macOS, Linux) and the command line are where the identity
     * step's exception may apply, as the product answers it; no other platform is (Android, iOS, the web vault, the
     * browser extension, a platform this build does not know).
     * RED TODAY: yes, at Windows: the seam entry is a placeholder that answers false for every platform.
     * GREEN WITH: the seam entry naming the product's own answer, the one its open consults.
     */
    @Test fun theDesktopAppAndTheCommandLineAreThePlatformsTheExceptionMayApplyTo_control() {
        val where = listOf(AppPlatform.WINDOWS, AppPlatform.MACOS, AppPlatform.LINUX, AppPlatform.CLI)
        for (p in where) assertTrue(Seam.exceptionMayApply(p), "$p: the exception may apply")
        for (p in AppPlatform.entries.filter { it !in where }) assertFalse(Seam.exceptionMayApply(p), "$p: the exception never applies")
    }

    private companion object {
        const val GENESIS_PURPOSE = 5

        /** The identity step's purpose code (spec 01 section 5.1, the purpose table). */
        const val STEP_PURPOSE = 11
        const val CREATED = 1_794_744_000_000L
        const val ISSUED = 1_794_745_000_000L
    }
}
