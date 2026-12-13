package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.OfferView
import io.silencelen.andvari.core.client.link.RecipientStep
import io.silencelen.andvari.core.client.link.RecipientToken
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KeptSetup
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.LinkRegistration
import io.silencelen.andvari.core.client.onboard.LinkRegistrations
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.onboard.SetupOffers
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.pin.TrustCardChainVerifier
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.AccountGenesis
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.InstanceKind
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.core.trust.GenesisFields
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * Support for the operator acceptance tests on the client. No placeholder: every name here exists today
 * (OperatorAcceptClientSeam holds the rest, with the upload spy and the operator's re-authentication, the two parts the
 * signing sign-in changes). Acceptances are written here byte for byte and signed at test time with keys made from fresh
 * random seeds, never through the product's acceptance code, so a frame a test hands in is exactly the bytes it wrote.
 * The operator's instance is a FakeInstance behind the existing CardServer, set up through its setup link as the
 * existing card tests set it up.
 */

/** An account whose identity seed the test holds (fresh random): its user id, its Ed25519 pair and its X25519 image. */
internal class AcceptPerson(private val crypto: CryptoProvider, val userId: String) {
    private val seed: ByteArray = crypto.randomBytes(32)
    val signing: KeyPairBytes = crypto.signKeypairFromSeed(seed.copyOf())
    val signKeyB64: String get() = Bytes.toB64(signing.publicKey)
    val identityPubB64: String get() = Bytes.toB64(crypto.ed25519PkToCurve25519(signing.publicKey))

    /** The Ed25519 public key the seed derives, made again from the seed (what "the account's own key" must be). */
    fun seedSignKey(): ByteArray = crypto.signKeypairFromSeed(seed.copyOf()).let { it.privateKey.fill(0); it.publicKey }

    /** The account as an unlock opens it from this seed (the keys every open derives); the caller wipes it. */
    fun opened(instanceId: String): OpenedAccount {
        val identity = crypto.boxKeypairFromSeed(seed.copyOf())
        val sign = crypto.signKeypairFromSeed(seed.copyOf())
        val kem = AccountKem.fromIdentitySeed(crypto, seed.copyOf())
        val genesis = VerifiedGenesis(
            GenesisFields(userId, Bytes.toB64(identity.publicKey), AccountGenesis.kemKeyOf(crypto, kem.publicKey), instanceId, AcceptRig.VAULT, 0),
            "00".repeat(32),
        )
        return OpenedAccount(userId, crypto.randomBytes(32), identity, sign, kem, genesis, AcceptRig.VAULT, crypto.randomBytes(32))
    }
}

/** A statement's fields in their order, each with its value as raw JSON text. */
internal class AcceptStatement(val list: List<Pair<String, String>>) {
    fun render(): String = list.joinToString(",", "{", "}") { "\"${it.first}\":${it.second}" }

    fun with(name: String, raw: String): AcceptStatement {
        require(list.any { it.first == name })
        return AcceptStatement(list.map { if (it.first == name) name to raw else it })
    }
}

/** The four parts of a frame, cut at the spec's offsets (spec 01 section 5.1), nothing verified. */
internal class CutFrame(val header: ByteArray, val signer: ByteArray, val signature: ByteArray, val statement: ByteArray)

/** The operator's side: its instance, the card server, its device's trust and its card changes (through [spy]). */
internal class AcceptEnv(
    val instance: FakeInstance, val server: CardServer, val spy: CardPutSpy, val trust: CardTrust, val session: EstablishedSession,
    val cards: WireOperatorCards, private val password: String,
) {
    fun pw(): CharArray = password.toCharArray()
}

internal object AcceptRig {
    /** A uuid in the grammar's lowercase form, every hex digit [c] but the version and variant digits. */
    private fun uuidOf(c: Char): String {
        fun r(n: Int) = c.toString().repeat(n)
        return "${r(8)}-${r(4)}-4${r(3)}-8${r(3)}-${r(12)}"
    }

    val VAULT = uuidOf('3')
    val HEIR = uuidOf('7')
    val OTHER = uuidOf('8')
    val ANOTHER_INSTANCE = uuidOf('d')
    const val DAY_MS = 86_400_000L

    fun q(text: String): String = "\"$text\""

    /** The acceptance's version-3 fields, in the template's order (spec 01 section 5.1). */
    fun statement(instanceId: String, seq: Long, prev: String, operator: String, operatorSignKey: String, issuedAt: Long, expiresAt: Long): AcceptStatement =
        AcceptStatement(
            listOf(
                "v" to "3", "purpose" to q(OperatorAcceptClientSeam.LITERAL), "instanceId" to q(instanceId), "seq" to seq.toString(),
                "prev" to q(prev), "operator" to q(operator), "operatorSignKey" to q(operatorSignKey),
                "issuedAt" to issuedAt.toString(), "expiresAt" to expiresAt.toString(),
            ),
        )

    /** A signed-statement frame of [statement] under [purpose], signed by [signing], from raw bytes. */
    fun frame(crypto: CryptoProvider, signing: KeyPairBytes, statement: String, purpose: Int = OperatorAcceptClientSeam.PURPOSE): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = crypto.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
    }

    fun cut(frame: ByteArray): CutFrame {
        assertTrue(frame.size > SignedFrame.STATEMENT_OFFSET, "a frame longer than its fixed parts")
        return CutFrame(
            frame.copyOfRange(0, SignedFrame.HEADER_BYTES),
            frame.copyOfRange(SignedFrame.HEADER_BYTES, SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES),
            frame.copyOfRange(SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES, SignedFrame.STATEMENT_OFFSET),
            frame.copyOfRange(SignedFrame.STATEMENT_OFFSET, frame.size),
        )
    }

    /**
     * The statement of [frame] as an ordered list of (key, raw JSON value), read from the text itself; asserts it is
     * printable ASCII, one flat object, and byte-identical to its fields re-encoded in the order they came (canonical).
     */
    fun canonicalFields(statement: ByteArray): List<Pair<String, String>> {
        assertTrue(statement.all { it.toInt() in 0x20..0x7E }, "every statement byte is printable ASCII")
        val text = statement.decodeToString()
        val obj: JsonObject = WireJson.json.parseToJsonElement(text).jsonObject
        val fields = obj.entries.map { (k, v) ->
            val p = assertIs<JsonPrimitive>(v, "$k is a plain value: the statement is one flat object")
            k to (if (p.isString) q(p.content) else p.content)
        }
        assertEquals(text, fields.joinToString(",", "{", "}") { "\"${it.first}\":${it.second}" }, "the statement is its fields re-encoded, byte for byte")
        return fields
    }

    /** A random password, made at test time. */
    fun password(crypto: CryptoProvider): String = "Pw-" + Bytes.toB64(crypto.randomBytes(18))

    /**
     * An instance set up through its setup link: the operator registered, signed card 0 and pinned it, as the existing
     * card tests set it up; its card changes go through [CardPutSpy] to the existing [CardServer].
     */
    suspend fun operator(crypto: CryptoProvider, kind: InstanceKind = InstanceKind.PRIVATE): AcceptEnv {
        val strong = password(crypto)
        val instance = FakeInstance(crypto, withCard = false, kind = kind)
        val server = CardServer(crypto, instance)
        val spy = CardPutSpy(server)
        val state = MemoryDeviceState()
        val trust = CardTrust(PinStore(state), TrustCardChainVerifier(crypto), { server }, crypto, null, false)
        val setup = LinkRegistration.Setup(instance.origin, instance.instanceId, "Family", kind.literal, "none", Bytes.toB64(crypto.randomBytes(16)), Bytes.toB64(crypto.randomBytes(32)))
        SetupOffers(state).put(KeptSetup(instance.origin, instance.instanceId, "Family", kind.literal, "none"))
        val links = object : LinkRegistrations {
            override fun resolve(step: RecipientStep.Confirm) = setup
            override suspend fun registered(registration: LinkRegistration, session: EstablishedSession) {}
        }
        val sessions = ArrayList<EstablishedSession>()
        val o = WireOnboarding(instance.origin, server, trust, KnownDevices(state, crypto), SessionSink { sessions += it }, crypto, state, "desktop", "Laptop",
            { instance.now }, links = links, work = Dispatchers.Unconfined)
        val step = RecipientStep.Confirm(OfferView("setup", instance.origin, "Family", null, null, 0, null), true, false, RecipientToken("t"))
        val reg = assertIs<Registration.Registered>(o.register(RegistrationAuth.SetupLink(step),
            RegistrationForm("op@example.com", "Op", strong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
        assertTrue(!reg.cardPending, "card 0 is stored")
        val session = sessions.single()
        val reauth = OperatorAcceptClientSeam.operatorReauth(crypto, server, instance, trust, "op@example.com")
        return AcceptEnv(instance, server, spy, trust, session, WireOperatorCards(session, spy, crypto, trust, reauth, { instance.now }), strong)
    }

    /** The served chain verified from card 0 by the shared verifiers: its newest card's fields. */
    fun newest(crypto: CryptoProvider, e: AcceptEnv): CardFields {
        val r = InstanceCard.verifyChain(crypto, e.instance.cards)
        assertNull(r.verdict, "the served chain verifies")
        return r.chain.cards.last().fields
    }

    /** Card [fields] signed by the operator account's own key (as its card changes sign them). */
    fun signedByOperator(crypto: CryptoProvider, e: AcceptEnv, fields: CardFields): ByteArray =
        e.session.account.signing.use { InstanceCard.sign(crypto, it, fields) }
}
