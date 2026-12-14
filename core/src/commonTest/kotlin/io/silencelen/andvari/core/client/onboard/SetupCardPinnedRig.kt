package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.account.Reauth
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.link.OfferView
import io.silencelen.andvari.core.client.link.RecipientStep
import io.silencelen.andvari.core.client.link.RecipientToken
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.client.pin.PinRoot
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.InstanceCardPut
import io.silencelen.andvari.core.model.wire.InstanceCardPutResponse
import io.silencelen.andvari.core.model.wire.InstanceResponse
import io.silencelen.andvari.core.model.wire.InstanceSetup
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.core.trust.TrustGrammar
import io.silencelen.andvari.core.trust.TrustPurpose
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/*
 * Support for the "Finish setting up this server" pin tests. No names to align here: every name below exists today.
 * The one place names are aligned is SetupCardPinnedSeam.
 */

/** The operator's master password, made at run time. */
internal val pinnedStrong: String = listOf("correct", "horse", "Battery", "9", "staple").joinToString(" ")

/** The operator's address. */
internal const val PINNED_EMAIL: String = "op@example.com"

/** A uuid of one repeated hex digit [c] (version 4, variant 8), made at run time. */
internal fun uuidOf(c: Char): String = "${c.toString().repeat(8)}-${c.toString().repeat(4)}-4${c.toString().repeat(3)}-8${c.toString().repeat(3)}-${c.toString().repeat(12)}"

/** True when every char of [pw] was wiped to zero. */
internal fun wiped(pw: CharArray): Boolean = pw.all { it.code == 0 }

/** The name a withholding server writes into its setup block. */
internal const val RIVAL_NAME: String = "Rival"

/**
 * The setup block a server serves to a device it withholds its cards from: for the session's own [origin] (so today's
 * checks take it), with an instanceId, a name and a recovery key fingerprint of the server's choosing.
 */
internal fun rivalBlock(origin: String): InstanceSetup =
    InstanceSetup(uuidOf('d'), origin, TrustGrammar.encodeName(RIVAL_NAME)!!, "private", "c".repeat(64))

/** `GET /instance` as a server answers that withholds every card and serves [block]. */
internal fun withheldInstanceJson(block: InstanceSetup?): String =
    WireJson.json.encodeToString(InstanceResponse.serializer(), InstanceResponse(emptyList(), emptyList(), block))

/** `PUT /instance/card` as that server answers it: "stored at seq 0" with the hash of the card it was sent. */
internal fun acceptedPutJson(crypto: CryptoProvider, bodyJson: String): String {
    val card = WireJson.json.decodeFromString(InstanceCardPut.serializer(), bodyJson).card
    return WireJson.json.encodeToString(InstanceCardPutResponse.serializer(), InstanceCardPutResponse(0, SignedFrame.hash(crypto, Bytes.fromB64(card))))
}

/** Every pin record of [state] (each origin's record and the index), as stored. Equal before and after = no pin changed. */
internal fun pinRecords(state: MemoryDeviceState): Map<String, String?> =
    state.keys().filter { it.startsWith(PinStore.KEY_PREFIX) || it == PinStore.KEY_INDEX }.sorted().associateWith { state.get(it) }

/**
 * A crypto provider that records a copy of every message given to `signDetached` (taken at the call: the frame code
 * wipes its message after signing) and then signs it as the real one does.
 */
internal class CardSignSpy(private val real: CryptoProvider) : CryptoProvider by real {
    val signed = ArrayList<ByteArray>()

    override fun signDetached(secretKey: ByteArray, message: ByteArray): ByteArray {
        signed += message.copyOf()
        return real.signDetached(secretKey, message)
    }

    /** The signed-message prefix of every instance card, whoever signs it: the domain, the magic and purpose 0x04. */
    private val cardPrefix: ByteArray = SignedFrame.signedMessage(TrustPurpose.INSTANCE_CARD.code, ByteArray(0), ByteArray(0))

    fun mark(): Int = signed.size

    /** The instance-card messages signed since [mark]. */
    fun cardsSignedSince(mark: Int): List<ByteArray> = signed.drop(mark).filter { m ->
        m.size >= cardPrefix.size && m.copyOfRange(0, cardPrefix.size).contentEquals(cardPrefix)
    }

    /** True when a message signed since [mark], of any purpose, carries [text] (its UTF-8 bytes) anywhere. */
    fun carriedSince(mark: Int, text: String): Boolean {
        val needle = text.encodeToByteArray()
        return signed.drop(mark).any { m -> (0..m.size - needle.size).any { i -> m.copyOfRange(i, i + needle.size).contentEquals(needle) } }
    }
}

/**
 * A server in front of [inner] that, while [withhold] is set, serves no card and [block] to `GET /instance`, and takes
 * any `PUT /instance/card` as stored (recorded in [puts], answered with the sent card's hash) without passing it on.
 * Every other request goes to [inner].
 */
internal class Withholding(private val crypto: CryptoProvider, private val inner: FakeInstance, var block: InstanceSetup?) : WireClient {
    override val origin: String get() = inner.origin
    var withhold = true
    val puts = ArrayList<String>()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
        if (withhold && route == WireRoute.INSTANCE) return WireResult.Ok(decode(withheldInstanceJson(block)), 200)
        if (withhold && route == WireRoute.INSTANCE_CARD_PUT) {
            puts += bodyJson!!
            return WireResult.Ok(decode(acceptedPutJson(crypto, bodyJson)), 200)
        }
        return inner.call(route, pathParams, query, bodyJson, authenticated, decode)
    }
}

/** A connection to [inner] that loses the answer of every `PUT /instance/card` after the server stored it (a proof is passed on as sent). */
internal class LostCardAnswer(private val inner: FakeInstance) : WireClient {
    override val origin: String get() = inner.origin

    override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
        lose(route, pathParams, query, bodyJson, null, authenticated, decode)

    override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
        lose(route, pathParams, query, bodyJson, proof, authenticated, decode)

    private suspend fun <T> lose(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
        val r = inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        return if (route == WireRoute.INSTANCE_CARD_PUT) WireResult.NoAnswer(NoAnswerKind.TIMEOUT) else r
    }
}

/** The operator's device after a setup whose card 0 upload had no answer, as SetupResumeTest builds it. */
internal class PinnedEnv(
    val crypto: CryptoProvider, val server: FakeInstance, val state: MemoryDeviceState, val trust: CardTrust, val session: EstablishedSession, val reauth: Reauth,
) {
    val origin: String get() = server.origin

    /** A SetupResume for this device over [client], signing with [signer]. */
    fun resume(client: WireClient = server, signer: CryptoProvider = crypto): SetupResume =
        SetupCardPinnedSeam.resume(session, client, signer, state, trust, reauth) { server.now }

    /** Today's honest finish: card 0 signed, stored and pinned through the setup root. A fixture step. */
    suspend fun finishHonestly() {
        assertIs<Reauthed.Done<String>>(resume().finish(pinnedStrong.toCharArray()), "fixture: the honest finish")
        assertEquals(PinRoot.SETUP, trust.pinFor(origin)?.root, "fixture: card 0 is pinned here")
        assertEquals(1, server.cards.size, "fixture: the server holds card 0")
    }

    fun putsSent(): Int = server.calls.count { it == WireRoute.INSTANCE_CARD_PUT }
}

/** The operator registered through the setup link, and the card 0 upload had no answer (SetupResumeTest's `interrupted`). */
internal suspend fun interruptedSetup(crypto: CryptoProvider): PinnedEnv {
    val server = FakeInstance(crypto, withCard = false)
    val state = MemoryDeviceState()
    val trust = server.trust(state)
    val setup = LinkRegistration.Setup(server.origin, server.instanceId, "Family", "private", "none", Bytes.toB64(ByteArray(16) { 5 }), Bytes.toB64(ByteArray(32) { 6 }))
    SetupOffers(state).put(KeptSetup(server.origin, server.instanceId, "Family", "private", "none"))
    val links = object : LinkRegistrations {
        override fun resolve(step: RecipientStep.Confirm) = setup
        override suspend fun registered(registration: LinkRegistration, session: EstablishedSession) {}
    }
    val sessions = ArrayList<EstablishedSession>()
    val o = WireOnboarding(server.origin, server, trust, KnownDevices(state, crypto), SessionSink { sessions += it }, crypto, state, "desktop", "Laptop",
        { server.now }, links = links, work = Dispatchers.Unconfined)
    server.override[WireRoute.INSTANCE_CARD_PUT] = WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
    val step = RecipientStep.Confirm(OfferView("setup", server.origin, "Family", null, null, 0, null), true, false, RecipientToken("t"))
    val reg = assertIs<Registration.Registered>(o.register(RegistrationAuth.SetupLink(step),
        RegistrationForm(PINNED_EMAIL, "Op", pinnedStrong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
    assertTrue(reg.cardPending, "fixture: the card 0 upload had no answer")
    server.override.remove(WireRoute.INSTANCE_CARD_PUT)
    val session = sessions.single()
    return PinnedEnv(crypto, server, state, trust, session, SetupCardPinnedSeam.reauthFor(crypto, server, PINNED_EMAIL))
}

