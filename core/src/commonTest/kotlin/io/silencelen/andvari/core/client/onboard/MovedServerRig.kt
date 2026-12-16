package io.silencelen.andvari.core.client.onboard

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
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** One request as the device sent it: the origin it dialed, the route, and whether it carried a proof. */
data class MovedSent(val origin: String, val route: WireRoute, val proved: Boolean)

/**
 * A server in the middle of a move, as both of its names answer: [fake] is the instance (its card chain, accounts and
 * proofs at its old origin). Once [moved], its canonical origin is another one, so every request on a proof (each
 * signed for the old origin) gets the moved answer, [movedError]; [afterRefusal] then runs once, so a test can change
 * what the card chain looks like from that moment on. Everything else is the instance's own answer. Every request is
 * recorded in [log].
 */
class MovedServer(val fake: FakeInstance, private val log: MutableList<MovedSent>) : WireClient by fake {
    var moved = false
    var movedError = WireError(OriginMovedClientSeam.MOVED_CODE, "this server has moved")
    var afterRefusal: (() -> Unit)? = null

    override val origin: String get() = fake.origin

    override suspend fun <T> call(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
    ): WireResult<T> {
        log += MovedSent(origin, route, false)
        return fake.call(route, pathParams, query, bodyJson, authenticated, decode)
    }

    override suspend fun <T> callProved(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
        decode: (String) -> T,
    ): WireResult<T> {
        log += MovedSent(origin, route, true)
        if (!moved) return fake.callProved(route, pathParams, query, bodyJson, proof, authenticated, decode)
        afterRefusal?.let { afterRefusal = null; it() }
        return WireResult.Refused(OriginMovedClientSeam.MOVED_STATUS, movedError)
    }
}

/** Any origin the device must not dial: every request is recorded and gets no answer. */
class MovedElsewhere(override val origin: String, private val log: MutableList<MovedSent>) : WireClient {
    override suspend fun <T> call(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
    ): WireResult<T> {
        log += MovedSent(origin, route, false)
        return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
    }

    override suspend fun <T> callProved(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
        decode: (String) -> T,
    ): WireResult<T> {
        log += MovedSent(origin, route, true)
        return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
    }
}

/**
 * A device that registered at [MovedRig.OLD] (pinned through the Trust Gate, the account in the signing form, its device
 * known), before the server moved. [dial] is what the device's card trust reaches per origin; an origin not in it is a
 * [MovedElsewhere].
 */
class MovedEnv(
    val crypto: CryptoProvider,
    val fake: FakeInstance,
    val server: MovedServer,
    val log: MutableList<MovedSent>,
    val dial: MutableMap<String, WireClient>,
    val state: MemoryDeviceState,
    val trust: CardTrust,
    val onboarding: WireOnboarding,
    val sessions: MutableList<EstablishedSession>,
) {
    /**
     * A card frame after the chain's newest, naming [origin], signed by [signer] (the operator key of the pinned card
     * unless given); its other fields are the pinned card's. A test changes [seq], [prev] or [operatorSignKey] to forge.
     */
    fun card(
        origin: String,
        signer: KeyPairBytes = fake.operatorSign,
        seq: Long = fake.cards.size.toLong(),
        prev: String = SignedFrame.hash(crypto, fake.cards.last()),
        operatorSignKey: String = Bytes.toB64(fake.operatorSign.publicKey),
    ): ByteArray {
        val pin = trust.pinFor(MovedRig.OLD) ?: error("the device holds no pin for ${MovedRig.OLD}")
        return InstanceCard.sign(
            crypto, signer,
            CardFields(fake.instanceId, seq, prev, origin, pin.name, fake.kind, pin.operator, operatorSignKey, fake.recoveryFp, fake.now),
        )
    }
}

object MovedRig {
    const val OLD = "https://h.example"
    const val NEW = "https://vault.new-name.example"

    /** An address the server's refusal may name, which no verified card names. */
    const val ELSEWHERE = "https://elsewhere.example"
    const val EMAIL = "alice@example.com"
    const val PASSWORD = "correct horse Battery 9 staple"

    fun onboarding(
        crypto: CryptoProvider, origin: String, client: WireClient, trust: CardTrust, state: MemoryDeviceState,
        sessions: MutableList<EstablishedSession>, fake: FakeInstance,
    ): WireOnboarding = WireOnboarding(
        origin, client, trust, KnownDevices(state, crypto), SessionSink { sessions += it }, crypto, state, "android", "Pixel", { fake.now },
        work = Dispatchers.Unconfined,
    )

    suspend fun env(crypto: CryptoProvider): MovedEnv {
        val log = ArrayList<MovedSent>()
        val fake = FakeInstance(crypto, origin = OLD)
        val server = MovedServer(fake, log)
        val dial = HashMap<String, WireClient>()
        dial[OLD] = server
        val state = MemoryDeviceState()
        val trust = CardTrust(PinStore(state), TrustCardChainVerifier(crypto), { o -> dial[o] ?: MovedElsewhere(o, log) }, crypto, null, false)
        val gate = assertIs<FirstPin.NeedsTrustGate>(trust.beginTrustGate(OLD, TrustGateWording.TYPED_ADDRESS))
        assertIs<FirstPin.Pinned>(trust.confirmTrustGate(gate.confirm))
        val sessions = ArrayList<EstablishedSession>()
        val o = onboarding(crypto, OLD, server, trust, state, sessions, fake)
        assertEquals(SignupStart.Sent, o.signupStart(EMAIL, true))
        val ticket = assertIs<SignupVerify.Ticket>(o.signupVerify(EMAIL, "482915"))
        val form = RegistrationForm(EMAIL, "Alice", PASSWORD.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android", null, false)
        assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(ticket), form))
        log.clear()
        return MovedEnv(crypto, fake, server, log, dial, state, trust, o, sessions)
    }

    /**
     * What the device sent in a sign-in that met the moved answer with no move to follow: everything went to [OLD]; one
     * request carried a proof, the sign-in; after it the device only read the card chain, at least once.
     */
    fun assertProofThenOnlyCardReads(sent: List<MovedSent>, what: String) {
        assertTrue(sent.all { it.origin == OLD }, "$what: nothing went to another origin: $sent")
        val proofs = sent.withIndex().filter { it.value.proved }
        assertEquals(listOf(WireRoute.LOGIN), proofs.map { it.value.route }, "$what: one request carried a proof, the sign-in: $sent")
        val after = sent.drop(proofs.single().index + 1)
        assertTrue(after.isNotEmpty(), "$what: after the moved answer the device read the card chain: $sent")
        assertTrue(after.all { it.route == WireRoute.INSTANCE && !it.proved }, "$what: after the moved answer it read the card chain and sent nothing else: $sent")
    }

    /**
     * What the device sent in a sign-in that ended with a verified move to follow: everything went to [OLD]; at most one
     * request carried a proof, the sign-in, and after it (or, with none, after the prelogin) the device only read the
     * card chain, at least once.
     */
    fun assertNothingButCardReadsAfterTheLastProof(sent: List<MovedSent>, what: String) {
        assertTrue(sent.all { it.origin == OLD }, "$what: nothing went to another origin: $sent")
        val proofs = sent.withIndex().filter { it.value.proved }
        assertTrue(proofs.size <= 1 && proofs.all { it.value.route == WireRoute.LOGIN }, "$what: one proof at most, the sign-in's: $sent")
        val cut = proofs.singleOrNull()?.index ?: sent.indexOfLast { it.route != WireRoute.INSTANCE }
        val after = sent.drop(cut + 1)
        assertTrue(after.isNotEmpty() && after.all { it.route == WireRoute.INSTANCE && !it.proved }, "$what: it ended reading the card chain: $sent")
        if (proofs.isEmpty()) assertTrue(sent.all { it.route == WireRoute.PRELOGIN || it.route == WireRoute.INSTANCE }, "$what: with no proof sent, only a prelogin and card reads: $sent")
    }
}
