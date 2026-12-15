package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The rules of spec 03 sections 2 and 8 these tests hold the sign-in to. Not alignment points: a change here is a change
 * of the specification.
 */
object AddressLockSpec {
    /** Wrong tries an address gets before its back-off locks it. */
    const val ADDRESS_FREE_TRIES = 5

    /** The longest lock of the address back-off: fifteen minutes. */
    const val ADDRESS_LOCK_CAP_MS = 15 * 60_000L

    /** The Retry-After every caller that proved nothing is told while an address is locked: a fixed 60 seconds. */
    const val UNPROVEN_RETRY_AFTER = "60"
}

/**
 * Helpers for the tests of the sign-in under an address lock. Every request goes through [AddressLockSeam]; nothing here
 * names a new API.
 *
 * Words used throughout: a STRANGER knows the member's address and nothing else (no password, no device secret); a
 * KNOWN DEVICE is a device row of the account that is not revoked, whose stored secret hash is SHA-256 of the
 * `deviceSecret` sent, on an active account; the ADDRESS LOCK is the back-off keyed on the typed address.
 */
object AddressLockKit {
    private val ipSeq = AtomicInteger(0)

    fun b32(): String = Bytes.toB64(TestKit.crypto.randomBytes(32))

    /** 32 bytes the server never issued as a nonce. */
    fun randomNonce(): ByteArray = TestKit.crypto.randomBytes(32)

    fun newLinkId(): String = Bytes.toB64(TestKit.crypto.randomBytes(16))

    /** A client address no other request of these tests uses, so no per-address budget couples two steps. */
    fun nextIp(): String {
        val n = ipSeq.incrementAndGet()
        return "172.${16 + ((n shr 16) and 15)}.${(n shr 8) and 255}.${n and 255}"
    }

    /** A sign-in body: the address, the key standing for the password, and the device object as a client sends it. */
    fun loginBody(email: String, authKey: String, deviceSecret: String = b32(), deviceId: String? = null): String =
        "{\"email\":\"$email\",\"authKey\":\"$authKey\",\"device\":{\"platform\":\"linux\",\"name\":\"other laptop\"," +
            "\"deviceSecret\":\"$deviceSecret\"" + (deviceId?.let { ",\"deviceId\":\"$it\"" } ?: "") + "}}"

    /** A pickup body: the link's proof (only the new device knows it), the key standing for the password, a new secret. */
    fun pickupBody(linkProof: String, authKey: String, deviceSecret: String = b32()): String =
        "{\"proof\":\"$linkProof\",\"authKey\":\"$authKey\",\"device\":{\"deviceSecret\":\"$deviceSecret\"}}"

    /** One answer as a client sees it. */
    data class Answer(val status: Int, val body: String, val contentType: String?, val retryAfter: String?)

    suspend fun answer(r: HttpResponse): Answer = Answer(r.status.value, r.bodyAsText(), r.headers["Content-Type"], r.headers["Retry-After"])

    /** What one request cost the server: credential checks and any other expensive hashing. */
    data class Cost(val checks: Long, val otherHashing: Long)

    /** An attempt that reached the credential check: exactly one check, nothing else. */
    val CHECKED = Cost(1, 0)

    /** An attempt refused before the check: nothing. */
    val NOT_CHECKED = Cost(0, 0)

    suspend fun <T> measured(block: suspend () -> T): Pair<T, Cost> {
        val k0 = AddressLockSeam.credentialChecks()
        val h0 = AddressLockSeam.otherHashing()
        val out = block()
        return out to Cost(AddressLockSeam.credentialChecks() - k0, AddressLockSeam.otherHashing() - h0)
    }

    /** A device row of an account and the secret its client holds. */
    data class Device(val deviceId: String, val secret: String)

    /** An enrolled member, its registering device ([first]) known, and the access token of [first]'s live session. */
    class Member(val me: Me, val first: Device) {
        val email: String get() = me.email
        val userId: String get() = me.userId
        val authKey: String get() = me.authKey
        lateinit var token: String
    }

    fun session(text: String): SessionResponse = WireJson.json.decodeFromString(SessionResponse.serializer(), text)

    suspend fun signIn(c: HttpClient, s: Services, body: String, ip: String = nextIp()): HttpResponse =
        AddressLockSeam.signIn(c, s, body, ip)

    /**
     * A sign-in of [m] on the device [d] (its id and its secret) with [authKey] (the right one unless given). A
     * successful sign-in on [m]'s first device keeps [Member.token] current, since a sign-in ends that row's earlier
     * sessions.
     */
    suspend fun onDevice(c: HttpClient, s: Services, m: Member, d: Device, authKey: String = m.authKey): HttpResponse {
        val r = signIn(c, s, loginBody(m.email, authKey, d.secret, d.deviceId))
        if (r.status.value == 200 && d.deviceId == m.first.deviceId) m.token = session(r.bodyAsText()).accessToken
        return r
    }

    /** A member enrolled through an enrol link and signed in once on its registering device (which also moves it to the signing form). */
    suspend fun member(c: HttpClient, s: Services, email: String): Member {
        val me = Flow.member(c, s, email)
        val m = Member(me, Device(me.deviceId, me.deviceSecret))
        val r = onDevice(c, s, m, m.first)
        assertEquals(200, r.status.value, "$email: the first sign-in on the registering device: ${r.bodyAsText()}")
        assertEquals(m.first.deviceId, session(r.bodyAsText()).deviceId, "$email: the sign-in landed on the known row")
        return m
    }

    /** Another known device of [m]: a new-device sign-in with the right password, made while the address is not locked. */
    suspend fun newDevice(c: HttpClient, s: Services, m: Member): Device {
        val secret = b32()
        val r = signIn(c, s, loginBody(m.email, m.authKey, secret))
        assertEquals(200, r.status.value, "a new device of ${m.email}: ${r.bodyAsText()}")
        val id = session(r.bodyAsText()).deviceId
        assertNotEquals(m.first.deviceId, id)
        return Device(id, secret)
    }

    /** A stranger's wrong sign-in for [email]: a made-up password, and whatever device the stranger names. */
    suspend fun strangerTry(
        c: HttpClient, s: Services, email: String, deviceId: String? = null, deviceSecret: String = b32(), ip: String = nextIp(),
    ): HttpResponse = signIn(c, s, loginBody(email, b32(), deviceSecret, deviceId), ip)

    fun locked(s: Services, clock: MutableClock, email: String): Boolean = AddressLockSeam.addressLockedUntil(s, email) > clock.now()

    /**
     * Arms the address lock of [email] at its longest: stranger tries, waiting out each lock, until a counted try
     * locks the address for the full fifteen minutes. Moves the clock forward by the locks it waits out.
     */
    suspend fun armAddressLock(c: HttpClient, s: Services, clock: MutableClock, email: String) {
        repeat(64) {
            val until = AddressLockSeam.addressLockedUntil(s, email)
            if (until - clock.now() >= AddressLockSpec.ADDRESS_LOCK_CAP_MS) return
            if (until > clock.now()) clock.ms = until
            val st = strangerTry(c, s, email).status.value
            assertTrue(st == 401 || st == 429, "a stranger's wrong try is 401 or 429, got $st")
        }
        fail("the address lock of $email never reached its longest")
    }

    /** Makes sure the address lock of [email] is armed now: one stranger try when it lapsed, else a full [armAddressLock]. */
    suspend fun ensureLocked(c: HttpClient, s: Services, clock: MutableClock, email: String) {
        if (locked(s, clock, email)) return
        strangerTry(c, s, email)
        if (!locked(s, clock, email)) armAddressLock(c, s, clock, email)
        assertTrue(locked(s, clock, email), "the address lock of $email is armed")
    }

    /** [r] is a session with no wait: 200 and no Retry-After. */
    suspend fun assertInWithNoWait(r: HttpResponse, what: String) {
        assertEquals(200, r.status.value, "$what: ${r.bodyAsText()}")
        assertNull(r.headers["Retry-After"], "$what: a sign-in that gets in names no wait")
    }

    /** [r] is the unproven caller's wait: 429 `rate_limited` with the fixed Retry-After of 60 seconds. */
    suspend fun assertUnprovenWait(r: HttpResponse, what: String) {
        assertEquals(429, r.status.value, "$what: ${r.bodyAsText()}")
        assertEquals(AddressLockSpec.UNPROVEN_RETRY_AFTER, r.headers["Retry-After"], "$what: the fixed wait, never the lock's real one")
        assertEquals("rate_limited", r.errorCode(), what)
    }

    /**
     * A device link created and approved by the device whose session is [eToken], claimed and revealed by a new device:
     * (linkId, the new device's link proof). The clock does not move.
     */
    suspend fun approvedLink(c: HttpClient, clock: MutableClock, eToken: String, eAuthKey: String): Pair<String, String> {
        val post = HttpMethod.Post
        val linkId = newLinkId()
        val cr = c.call(post, "/api/v1/device-links", "{\"linkId\":\"$linkId\",\"expiresAt\":${clock.now() + 300_000}}", eToken)
        assertEquals(201, cr.status.value, "link create: ${cr.bodyAsText()}")
        val proof = b32()
        val claim = "{\"nPub\":\"${b32()}\",\"nKem\":\"${TestKit.nKem}\",\"name\":\"${Grammar.nameOf("Pixel 9")!!}\",\"platform\":\"android\",\"commitN\":\"${"c".repeat(64)}\",\"mac\":\"${b32()}\"}"
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/claim", claim, ip = nextIp()).status.value, "link claim")
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/nonce", "{\"nonceE\":\"${b32()}\",\"proofHash\":\"${sha256Hex(proof)}\"}", eToken).status.value, "link nonce")
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/reveal", "{\"nonceN\":\"${b32()}\",\"proof\":\"$proof\"}", ip = nextIp()).status.value, "link reveal")
        val ap = c.proved(post, "/api/v1/device-links/$linkId/approve", "{\"currentAuthKey\":\"$eAuthKey\",\"outer\":\"QUFBQUFB\",\"inner\":\"SU5ORVJJ\",\"approveMac\":\"${b32()}\"}", eToken)
        assertEquals(200, ap.status.value, "link approve: ${ap.bodyAsText()}")
        return linkId to proof
    }

    fun lastAuditId(s: Services): Long = s.db.read { c -> c.queryOne("SELECT COALESCE(MAX(id),0) FROM audit") { it.getLong(1) } } ?: 0L

    fun auditTypesAfter(s: Services, id: Long): List<String> =
        s.db.read { c -> c.queryAll("SELECT type FROM audit WHERE id>? ORDER BY id", id) { it.getString(1) } }

    fun mailsTo(s: Services, email: String, template: String): Int = Flow.sink(s).count { it.first == template && it.second == email }

    fun deviceRows(s: Services, userId: String): Long = s.db.read { c -> c.count("SELECT COUNT(*) FROM devices WHERE userId=?", userId) }
}
