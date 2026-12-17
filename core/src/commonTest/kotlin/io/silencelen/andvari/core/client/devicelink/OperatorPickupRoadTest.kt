package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.MemoryDeviceState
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
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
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
import kotlin.test.assertTrue

/**
 * The device-link pickup of the operator account (spec 01 §5.7.2, §5.7.3). On a device where the operator account never
 * opens (its sink refuses first), the pickup is refused before its wrapped keys are opened and its session is ended.
 * On a device that hands the operator pairs (the desktop app, the command line), a version-2 genesis opens with the
 * served step, and without one it is `no_identity_step`: nothing opens.
 */
class OperatorPickupRoadTest {
    private val base = createCryptoProvider()
    private val password = "correct horse Battery 9 staple"
    private val email = "alice@example.com"

    /** Keeps a copy of every 32-byte seed the X25519 key maker is handed: the registration's identity seed is one of them. */
    private class SeedCatch(private val inner: CryptoProvider) : CryptoProvider by inner {
        val seeds = ArrayList<ByteArray>()

        override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
            if (seed.size == 32) seeds += seed.copyOf()
            return inner.boxKeypairFromSeed(seed)
        }
    }

    private val caught = SeedCatch(base)

    /** The new device's sink: [refuseFirst] as a phone's rule for an answer naming the operator role; [pairs] as a desktop hands them. */
    private class Sink(val refuseFirst: Boolean, var pairs: List<Pair<String, ByteArray>> = emptyList()) : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
        override fun refusesOperatorFirst(origin: String, userId: String, role: String?): Boolean = refuseFirst && role == "operator"
        override fun operatorPairs(origin: String, userId: String): List<Pair<String, ByteArray>> = pairs.filter { it.first == userId }
    }

    /** [inner]'s answers; once [stepB64] is set, the pickup's session carries it beside its account keys. */
    private class StepServing(private val inner: WireClient) : WireClient by inner {
        var stepB64: String? = null

        override suspend fun <T> call(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = inner.call(route, pathParams, query, bodyJson, authenticated) { decode(served(it)) }

        override suspend fun <T> callProved(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> = inner.callProved(route, pathParams, query, bodyJson, proof, authenticated) { decode(served(it)) }

        private fun served(body: String): String {
            val step = stepB64 ?: return body
            val o = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return body
            val session = o["session"] as? JsonObject ?: return body
            val keys = session["accountKeys"] as? JsonObject ?: return body
            return JsonObject(o + ("session" to JsonObject(session + ("accountKeys" to JsonObject(keys + ("identityStep" to JsonPrimitive(step))))))).toString()
        }
    }

    private inner class World(refuseFirst: Boolean) {
        val instance = FakeInstance(caught)
        val server = DeviceLinkServer(instance)
        val eState = MemoryDeviceState()
        val nState = MemoryDeviceState()
        val nSink = Sink(refuseFirst)
        val discarded = ArrayList<String>()
        val serving = StepServing(server.client(null))
        lateinit var e: WireDeviceLinks
        lateinit var userId: String
        lateinit var signing: KeyPairBytes

        /** Alice registers on E; her identity seed's Ed25519 pair is kept for the version-2 genesis and the step. */
        suspend fun setUp(): World {
            val eTrust = instance.pinnedTrust(eState)
            val sink = Sink(false)
            val onboarding = WireOnboarding(instance.origin, server.client(null), eTrust, KnownDevices(eState, caught), sink, caught, eState, "desktop", "Laptop",
                { instance.now }, work = Dispatchers.Unconfined)
            onboarding.signupStart(email, true)
            val ticket = assertIs<SignupVerify.Ticket>(onboarding.signupVerify(email, "482915"))
            val reg = assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(ticket),
                RegistrationForm(email, "Alice", password.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
            userId = reg.userId
            val session = sink.sessions.single()
            val acct = LinkAccount.of(session, "Alice", StoredAccountState(reg.userId, session.account.uvk, server.client(reg.userId), caught, eState))
            e = WireDeviceLinks({ server.client(reg.userId, it) }, eTrust, eState, caught, { instance.now }, { acct }, KnownDevices(eState, caught), sink,
                { _, _ -> }, "Laptop", "desktop")
            instance.pinnedTrust(nState)
            val stored = instance.account(email)
            val seed = caught.seeds.first { s -> base.boxKeypairFromSeed(s.copyOf()).let { p -> p.privateKey.fill(0); Bytes.toB64(p.publicKey) == stored.identityPub } }
            signing = base.signKeypairFromSeed(seed.copyOf())
            return this
        }

        fun n() = WireDeviceLinks({ serving }, instance.trust(nState), nState, base, { instance.now }, { null }, KnownDevices(nState, base), nSink,
            { _, token -> discarded += token }, "Pixel 9", "android")

        /** Runs both sides to E's approval; returns N's engine and its PasswordNeeded step. */
        suspend fun approved(n: WireDeviceLinks = n()): Pair<WireDeviceLinks, NewStep.PasswordNeeded> {
            val shown = assertIs<ExistingStep.Shown>(e.create())
            val claimed = assertIs<NewStep.Claimed>(n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN))
            val fixed = assertIs<ExistingStep.ClaimFixed>(e.advance(shown))
            val code = assertIs<NewStep.ShowCode>(n.advance(claimed))
            val type = assertIs<ExistingStep.TypeDigits>(e.advance(fixed))
            val ok = assertIs<ExistingStep.Approvable>(e.typeDigits(type, code.code))
            assertIs<ExistingStep.Approved>(e.approve(ok))
            return n to assertIs<NewStep.PasswordNeeded>(n.advance(code))
        }

        private fun frame(statement: String, purpose: Int): ByteArray {
            val st = statement.encodeToByteArray()
            val sig = base.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
            return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
        }

        /** Alice's account served from now on with its honest version-2 genesis; answers that genesis. */
        fun plantVersion2(): ByteArray {
            val stored = instance.account(email)
            val vaultId = stored.personalWrap!!.vaultId
            val v2 = frame("{\"v\":2,\"purpose\":\"account-genesis\",\"userId\":\"$userId\",\"identityKey\":\"${stored.identityPub}\"," +
                "\"instanceId\":\"${instance.instanceId}\",\"personalVaultId\":\"$vaultId\",\"createdAt\":$CREATED}", GENESIS_PURPOSE)
            stored.genesis = Bytes.toB64(v2)
            return v2
        }

        /** Alice's honest identity step over [genesis] (spec 01 §5.7), signed by her own key. */
        fun step(genesis: ByteArray): ByteArray {
            val stored = instance.account(email)
            val ekHash = io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(base, caught.seeds.first { s ->
                base.boxKeypairFromSeed(s.copyOf()).let { p -> p.privateKey.fill(0); Bytes.toB64(p.publicKey) == stored.identityPub }
            }.copyOf()).let { k -> k.privateKey.fill(0); Bytes.toHexLower(base.sha256(k.publicKey)) }
            return frame("{\"v\":3,\"purpose\":\"identity-step\",\"userId\":\"$userId\",\"identityKey\":\"${stored.identityPub}\",\"kemKey\":\"$ekHash\"," +
                "\"pqSig\":\"none\",\"genesisHash\":\"${Bytes.toHexLower(base.sha256(genesis))}\",\"issuedAt\":$ISSUED}", STEP_PURPOSE)
        }
    }

    /**
     * A phone: the pickup's answer names the operator role. The account's wrapped key is served damaged, so a pickup that
     * opened it first would stop at the identity fault: it stops as the operator account, its session is ended with its own
     * token, and nothing of the account is kept.
     */
    @Test fun onAPhoneThePickupOfTheOperatorAccountIsRefusedBeforeItsWrappedKeysAreOpened_andItsSessionEnded() = runBlocking<Unit> {
        val w = World(refuseFirst = true).setUp()
        w.server.pickupRole = "operator"
        val (n, need) = w.approved()
        val stored = w.instance.account(email)
        val wrap = Bytes.fromB64(stored.wrappedUvk)
        wrap[wrap.size - 1] = (wrap[wrap.size - 1].toInt() xor 1).toByte()
        stored.wrappedUvk = Bytes.toB64(wrap)
        val r = assertIs<NewStep.Stopped>(n.pickup(need, password.toCharArray()))
        assertEquals(DeviceLinkStop.OPERATOR_REFUSED_FIRST, r.reason, "refused as the operator account, before the wrapped key is opened")
        assertEquals(1, w.discarded.size, "the pickup's session is ended with its own token: ${w.discarded}")
        assertTrue(w.discarded.single().startsWith("at-"), "the pickup's own access token: ${w.discarded}")
        assertTrue(w.nSink.sessions.isEmpty(), "nothing of the account is kept")
    }

    /** A desktop with the pinned card's pair: a version-2 genesis opens with the served step, and the open reports H(step). */
    @Test fun onADesktopThePickupOfAVersion2OperatorOpensWithTheServedStep() = runBlocking<Unit> {
        val w = World(refuseFirst = false).setUp()
        w.server.pickupRole = "operator"
        w.nSink.pairs = listOf(w.userId to w.signing.publicKey.copyOf())
        val v2 = w.plantVersion2()
        val step = w.step(v2)
        w.serving.stepB64 = Bytes.toB64(step)
        val (n, need) = w.approved()
        assertIs<NewStep.Linked>(n.pickup(need, password.toCharArray()))
        val s = w.nSink.sessions.single()
        assertEquals(Bytes.toHexLower(base.sha256(step)), s.account.identityStepHash, "opened with the served step, its hash reported for keeping")
        assertContentEquals(w.signing.publicKey, Bytes.fromB64(s.account.signingKeyB64()), "the account's own key, the pair's key the step was checked against")
    }

    /** The same desktop, no step served: `no_identity_step`, so the pickup stops at the identity fault and nothing is kept. */
    @Test fun onADesktopThePickupOfAVersion2OperatorWithNoStepServedOpensNothing() = runBlocking<Unit> {
        val w = World(refuseFirst = false).setUp()
        w.server.pickupRole = "operator"
        w.nSink.pairs = listOf(w.userId to w.signing.publicKey.copyOf())
        w.plantVersion2()
        val (n, need) = w.approved()
        val r = assertIs<NewStep.Stopped>(n.pickup(need, password.toCharArray()))
        assertEquals(DeviceLinkStop.IDENTITY_MISMATCH, r.reason, "the identity fault")
        assertTrue(w.nSink.sessions.isEmpty(), "nothing of the account is kept")
    }

    private companion object {
        const val GENESIS_PURPOSE = 5
        const val STEP_PURPOSE = 11
        const val CREATED = 1_794_744_000_000L
        const val ISSUED = 1_794_745_000_000L
    }
}
