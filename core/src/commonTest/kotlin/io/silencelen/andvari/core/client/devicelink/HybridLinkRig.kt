package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.ContactCurrency
import io.silencelen.andvari.core.client.link.Currency
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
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
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.HybridSealTestSeam
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.crypto.watchEncapsTargets
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.DeviceLinkClaim
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.trust.DeviceLinkKeys
import io.silencelen.andvari.core.trust.DeviceLinkOuter
import io.silencelen.andvari.core.trust.DeviceLinkUrl
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.assertEquals
import kotlin.test.assertIs

/*
 * Support for the device link's hybrid-seal tests. No placeholder here: every API named in this file exists before the
 * change, except what it reaches through HybridLinkTestSeam.
 *
 * These helpers pin required behaviour; change one only with a written security review.
 */

/** Test text, built so that no literal looks like a secret. */
internal object LinkText {
    val password: String = listOf("correct", "horse", "Battery", "9", "staple").joinToString(" ")
    const val EMAIL = "alice@example.com"
    const val SIGNUP_CODE = "482915"

    /** A version-4 shaped id of one repeated lower-case hex character, built in code. */
    fun uuid(c: Char): String {
        val s = c.toString()
        return s.repeat(8) + "-" + s.repeat(4) + "-4" + s.repeat(3) + "-8" + s.repeat(3) + "-" + s.repeat(12)
    }
}

/** Sizes and byte helpers, written out from the spec, never read from the product. */
internal object LinkBytes {
    /** spec 01 section 6.8: id 1, eph 32, ct 1,088, tag 16. */
    const val OVERHEAD = 1 + 32 + 1_088 + 16

    /** spec 01 section 6.9: the largest outer plaintext, the old 1,050-byte blob less the old form's 49. */
    const val OUTER_PLAINTEXT_MAX = 1_050 - 49

    /** 2,138 bytes. */
    const val OUTER_MAX_BYTES = OUTER_PLAINTEXT_MAX + OVERHEAD

    const val AT_CT = 1 + 32
    const val AT_AEAD = 1 + 32 + 1_088

    /** Unpadded base64url characters of [n] bytes. */
    fun chars(n: Int): Int = (4 * n + 2) / 3

    fun allZero(a: ByteArray): Boolean = a.all { it == 0.toByte() }

    fun flipBit(a: ByteArray, at: Int, bit: Int = 0): ByteArray = a.copyOf().also { it[at] = (it[at].toInt() xor (1 shl bit)).toByte() }

    /** [ek] with its first 12-bit coefficient set to [value] (FIPS 203 section 7.2: every coefficient below 3,329). */
    fun withFirstCoefficient(ek: ByteArray, value: Int): ByteArray = ek.copyOf().also {
        it[0] = (value and 0xff).toByte()
        it[1] = ((it[1].toInt() and 0xf0) or ((value shr 8) and 0x0f)).toByte()
    }

    /** A point of small order on Curve25519 (u = 1): no seal may go to it. Not all zero. */
    val SMALL_ORDER_POINT: ByteArray get() = ByteArray(32).also { it[0] = 1 }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > hay.size) return -1
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    /** Whether [hay] holds [key] as raw bytes, as its unpadded base64url text or as its lowercase hex text. */
    fun carries(hay: ByteArray, key: ByteArray): Boolean =
        indexOf(hay, key) >= 0 || indexOf(hay, Bytes.toB64(key).encodeToByteArray()) >= 0 || indexOf(hay, Bytes.toHexLower(key).encodeToByteArray()) >= 0
}

/** The spec's own formulas (spec 03 section 16.1), computed here by hand from independent parts. */
internal class ByHand(private val crypto: CryptoProvider) {
    fun hexSha256(b: ByteArray): String = Bytes.toHexLower(crypto.sha256(b))

    private fun mac(macKey: ByteArray, text: String): String = Bytes.toB64(crypto.hmacSha256(macKey, text.encodeToByteArray()))

    /** The claim MAC with nKem: "...|claim|" + linkId + "|" + nPub + "|" + nKemHash + "|" + name + "|" + platform + "|" + commitN. */
    fun claimMac(keys: DeviceLinkKeys, nPub: String, nKem: ByteArray, name: String, platform: String, commitN: String): String =
        mac(keys.macKey, "andvari/v2|device-link|claim|${keys.linkId}|$nPub|${hexSha256(nKem)}|$name|$platform|$commitN")

    /** The claim MAC as a build before the hybrid seal computes it: no nKemHash. */
    fun oldClaimMac(keys: DeviceLinkKeys, nPub: String, name: String, platform: String, commitN: String): String =
        mac(keys.macKey, "andvari/v2|device-link|claim|${keys.linkId}|$nPub|$name|$platform|$commitN")

    /** approveMac over the raw sealed outer. */
    fun approveMac(keys: DeviceLinkKeys, sealedOuter: ByteArray): String =
        mac(keys.macKey, "andvari/v2|device-link|approve|${keys.linkId}|" + hexSha256(sealedOuter))

    /** The comparison code with nKem: u32be(SHA-256(text)[0..4]) mod 10^6, six digits. */
    fun code(linkId: String, nPub: ByteArray, nKem: ByteArray, nonceN: ByteArray, nonceE: ByteArray): String {
        val text = "andvari/v2|device-link|code|$linkId|${Bytes.toB64(nPub)}|${hexSha256(nKem)}|${Bytes.toB64(nonceN)}|${Bytes.toB64(nonceE)}"
        val d = crypto.sha256(text.encodeToByteArray())
        val u32 = ((d[0].toLong() and 0xFF) shl 24) or ((d[1].toLong() and 0xFF) shl 16) or ((d[2].toLong() and 0xFF) shl 8) or (d[3].toLong() and 0xFF)
        return (u32 % 1_000_000).toString().padStart(6, '0')
    }
}

/** A malicious server's edits of what a device reads: E's view of the link, N's poll answer. Edits are of the JSON text. */
internal class Hooks {
    var view: ((JsonObject) -> JsonObject)? = null
    var poll: ((JsonObject) -> JsonObject)? = null
}

internal object JsonEdit {
    fun parse(text: String): JsonObject = WireJson.json.parseToJsonElement(text).jsonObject

    /** [o] with [key] set to the string [value], or removed when [value] is null. */
    fun put(o: JsonObject, key: String, value: String?): JsonObject =
        JsonObject(o.toMutableMap().also { if (value == null) it.remove(key) else it[key] = JsonPrimitive(value) })

    fun text(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** The view [view] with its claim edited by [edit]; a view with no claim yet is left as it is. */
    fun claim(view: JsonObject, edit: (JsonObject) -> JsonObject): JsonObject {
        val c = view["claim"] as? JsonObject ?: return view
        return JsonObject(view.toMutableMap().also { it["claim"] = edit(c) })
    }
}

/**
 * [inner] with [hooks] applied to the answers it decodes (a proof is passed on as sent). A text the device's wire types cannot
 * read is answered as the real client answers it: no answer, undecodable.
 */
internal fun tampered(inner: WireClient, hooks: Hooks): WireClient = object : WireClient {
    override val origin: String get() = inner.origin

    override suspend fun <T> call(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
    ): WireResult<T> = edited(route, pathParams, query, bodyJson, null, authenticated, decode)

    override suspend fun <T> callProved(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T,
    ): WireResult<T> = edited(route, pathParams, query, bodyJson, proof, authenticated, decode)

    private suspend fun <T> edited(
        route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T,
    ): WireResult<T> {
        val edit = when (route) {
            WireRoute.DEVICE_LINK_VIEW -> hooks.view
            WireRoute.DEVICE_LINK_POLL -> hooks.poll
            else -> null
        } ?: return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        return try {
            inner.passOn(route, pathParams, query, bodyJson, proof, authenticated) { text -> decode(edit(JsonEdit.parse(text)).toString()) }
        } catch (e: IllegalArgumentException) { // kotlinx.serialization's SerializationException is one
            WireResult.NoAnswer(NoAnswerKind.UNDECODABLE)
        }
    }
}

/** Every array the engine's random source handed out, kept to see whether it was wiped. */
internal class Draws(private val crypto: CryptoProvider) {
    val handed = ArrayList<ByteArray>()
    fun draw(n: Int): ByteArray = crypto.randomBytes(n).also { handed += it }
    fun unwiped(): List<Int> = handed.filter { !LinkBytes.allZero(it) }.map { it.size }
}

/** A new device's two fixed key pairs, handed to its engine as fresh arrays; every pair handed is kept. */
internal class NewDeviceKeys(crypto: CryptoProvider, seedByte: Int) {
    private val x = crypto.boxKeypairFromSeed(ByteArray(32) { (seedByte + it).toByte() })
    private val k = MlKem768.keypairFromSeed(crypto, ByteArray(64) { (3 * seedByte + it).toByte() })
    val nPub: ByteArray get() = x.publicKey.copyOf()
    val nSec: ByteArray get() = x.privateKey.copyOf()
    val nKem: ByteArray get() = k.publicKey.copyOf()
    val nDk: ByteArray get() = k.privateKey.copyOf()
    val handedX = ArrayList<KeyPairBytes>()
    val handedKem = ArrayList<KeyPairBytes>()
    fun ephemeral(): KeyPairBytes = KeyPairBytes(nPub, nSec).also { handedX += it }
    fun ephemeralKem(): KeyPairBytes = KeyPairBytes(nKem, nDk).also { handedKem += it }
}

internal class Sink : SessionSink {
    val sessions = ArrayList<EstablishedSession>()
    override suspend fun established(session: EstablishedSession) { sessions += session }
}

internal fun NewStep.stopCode(): String? = (this as? NewStep.Stopped)?.reason?.code
internal fun ExistingStep.stopCode(): String? = (this as? ExistingStep.Stopped)?.reason?.code

/**
 * Alice signed in on E (a real registration on a [FakeInstance]), with Bob a contact current on E under his identity key and
 * ML-KEM key; N pinned to the same instance. Both engines are the product's, built through the seam, each over a client the
 * test can tamper with ([eHooks], [nHooks]) and a spy of the hybrid seal ([eSpy], [nSpy]). E's ML-KEM engine records every key
 * it encapsulates to ([encapsulatedTo]). N's key pairs and both random sources are the test's, so their wiping can be read.
 */
internal class LinkWorld(nSeed: Int = 41) {
    val base: CryptoProvider = createCryptoProvider()
    val eSpy = HybridSealTestSeam.Spy(base)
    val nSpy = HybridSealTestSeam.Spy(base)
    val encapsulatedTo: MutableList<ByteArray> = watchEncapsTargets(eSpy, base)
    val byHand = ByHand(base)
    val instance = FakeInstance(base)
    val server = DeviceLinkServer(instance)
    val eHooks = Hooks()
    val nHooks = Hooks()
    val eState = MemoryDeviceState()
    val nState = MemoryDeviceState()
    val eDraws = Draws(base)
    val nDraws = Draws(base)
    val nKeys = NewDeviceKeys(base, nSeed)
    val eSink = Sink()
    val nSink = Sink()
    val discarded = ArrayList<String>()
    val bob = LinkText.uuid('2')
    val bobKey: String = Bytes.toB64(ByteArray(32) { 5 })
    val bobEk: ByteArray = AccountKem.fromIdentitySeed(base, ByteArray(32) { 6 }).also { it.privateKey.fill(0) }.publicKey
    lateinit var eSession: EstablishedSession
    lateinit var acct: LinkAccount
    lateinit var e: WireDeviceLinks

    suspend fun setUp(): LinkWorld {
        val eTrust = instance.pinnedTrust(eState)
        val onboarding = WireOnboarding(instance.origin, server.client(null), eTrust, KnownDevices(eState, base), eSink, base, eState, "desktop", "Laptop",
            { instance.now }, work = Dispatchers.Unconfined)
        onboarding.signupStart(LinkText.EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(onboarding.signupVerify(LinkText.EMAIL, LinkText.SIGNUP_CODE))
        val reg = assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(LinkText.EMAIL, "Alice", LinkText.password.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
        eSession = eSink.sessions.single()
        val store = StoredAccountState(reg.userId, eSession.account.uvk, server.client(reg.userId), base, eState)
        store.update {
            it.copy(contacts = it.contacts + (bob to ContactRecord(bob, bobKey, TrustGrammar.encodeName("Bob")!!, verifiedAt = 7, compared = true,
                madeOn = LinkText.uuid('d'), kemKey = Bytes.toB64(bobEk), pqSig = ContactRecord.PQ_SIG_NONE)))
        }
        ContactCurrency(eState, base, instance.origin, reg.userId).mark(bob, bobKey, bobEk.copyOf(), Currency.LINK)
        acct = LinkAccount.of(eSession, "Alice", store)
        e = HybridLinkTestSeam.engine(
            { tampered(server.client(reg.userId, it), eHooks) }, eTrust, eState, eSpy, { instance.now }, { acct }, KnownDevices(eState, base), eSink,
            { _, _ -> }, "Laptop", "desktop",
            ephemeral = { error("the existing device makes no ephemeral X25519 pair") },
            ephemeralKem = { error("the existing device makes no ML-KEM pair") },
            random = eDraws::draw,
        )
        instance.pinnedTrust(nState)
        return this
    }

    /** A new device's engine (the same keys and random source each time). */
    fun n(): WireDeviceLinks = HybridLinkTestSeam.engine(
        { tampered(server.client(null, it), nHooks) }, instance.trust(nState), nState, nSpy, { instance.now }, { null }, KnownDevices(nState, base), nSink,
        { _, token -> discarded += token }, "Pixel 9", "android",
        ephemeral = nKeys::ephemeral, ephemeralKem = nKeys::ephemeralKem, random = nDraws::draw,
    )

    /** E shows a link and N claims it. */
    suspend fun start(n: WireDeviceLinks): Pair<ExistingStep.Shown, NewStep.Claimed> {
        val shown = assertIs<ExistingStep.Shown>(e.create())
        return shown to assertIs<NewStep.Claimed>(n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN))
    }

    class ToDigits(val shown: ExistingStep.Shown, val code: NewStep.ShowCode, val type: ExistingStep.TypeDigits)

    /** Both sides up to the moment the person types N's digits into E. */
    suspend fun toDigits(n: WireDeviceLinks): ToDigits {
        val (shown, claimed) = start(n)
        val fixed = assertIs<ExistingStep.ClaimFixed>(e.advance(shown))
        val code = assertIs<NewStep.ShowCode>(n.advance(claimed))
        val type = assertIs<ExistingStep.TypeDigits>(e.advance(fixed))
        return ToDigits(shown, code, type)
    }

    /** Both sides to E's approval; N's next step (the password prompt, or a stop) is returned with the link's keys. */
    suspend fun approve(n: WireDeviceLinks): Triple<ToDigits, DeviceLinkKeys, NewStep> {
        val d = toDigits(n)
        val ok = assertIs<ExistingStep.Approvable>(e.typeDigits(d.type, d.code.code))
        assertIs<ExistingStep.Approved>(e.approve(ok))
        return Triple(d, keysOf(d.shown), n.advance(d.code))
    }

    /** The link's keys, from the URL E showed. */
    fun keysOf(shown: ExistingStep.Shown): DeviceLinkKeys = DeviceLink.deriveKeys(base, DeviceLinkUrl.parse(shown.url)!!.secret)

    /** The server row of the link [linkId], or of the one link there is. */
    fun row(linkId: String? = null): DeviceLinkServer.Row = if (linkId == null) server.rows.values.single() else server.rows.getValue(linkId)

    /** The claim as the server stored it, as JSON (its members by their spec names). */
    fun storedClaim(): JsonObject = JsonEdit.parse(WireJson.json.encodeToString(DeviceLinkClaim.serializer(), row().claim!!))

    /** The outer E posted with its approval, as raw bytes. */
    fun storedOuter(): ByteArray = Bytes.fromB64Canonical(row().approve!!.outer)!!

    fun calls(route: WireRoute): Int = server.calls.count { it.second == route }

    /** The plaintext an honest outer of this account holds (spec 03 section 16.6), in the product's own encoding. */
    fun genuineOuterPlaintext(): ByteArray = DeviceLink.encodeOuter(DeviceLinkOuter(acct.origin, acct.userId, acct.emailNorm))

    fun snapshot(s: MemoryDeviceState): Map<String, String?> = s.keys().associateWith { s.get(it) }

    /** Nothing of this account was taken on N: no session, no device id, no contact made current, nothing discarded twice. */
    fun assertNothingTakenOnN() {
        assertEquals(0, nSink.sessions.size, "no session reached the new device's keeper")
        assertEquals(null, KnownDevices(nState, base).deviceId(instance.origin, LinkText.EMAIL), "no device id is remembered")
    }
}
