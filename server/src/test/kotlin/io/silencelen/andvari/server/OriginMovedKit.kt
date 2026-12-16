package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The rules these tests hold the server to. Not alignment points: a change here is a change of the rule and needs a
 * written security review.
 */
object OriginMovedSpec {
    /**
     * The address the server had before its move: a device that has not followed the move yet signs every proof for it.
     * The server's canonical origin in every test is the test configuration's (`TestKit.ORIGIN`), the NEW address.
     */
    const val OLD_ORIGIN = "https://andvari.old-name.example"

    /** How many tries for the old address a flood sends at one account, device or session. */
    const val FLOOD = 50

    /** Wrong tries any of the back-offs (address, known device, password proofs) gives before it locks. */
    const val FREE_TRIES = 5
}

/**
 * Helpers for the tests of a proof signed for the server's old address. Every request is built here from existing
 * test fixtures and goes out through [OriginMovedSeam.declare]; nothing here names a new API.
 *
 * Words used throughout: a MOVED TRY is a request whose proof was signed for [OriginMovedSpec.OLD_ORIGIN] and that names
 * that origin as the one it signed for, as a device that has not followed the move sends it; the MOVED ANSWER is the
 * one answer such a try must get. A RIGHT-ORIGIN request is signed for the canonical origin and names it.
 */
object OriginMovedKit {
    private val ipSeq = AtomicInteger(0)

    /** A client address no other request of these tests uses, so no per-address bucket couples two steps. */
    fun nextIp(): String {
        val n = ipSeq.incrementAndGet()
        return "100.${64 + ((n shr 16) and 63)}.${(n shr 8) and 255}.${n and 255}"
    }

    fun canonical(s: Services): String = s.config.canonicalOrigin

    // ---- answers ----------------------------------------------------------------------------------------------------

    /** One answer as a client sees it: everything a caller could tell two answers apart by. */
    data class Answer(
        val status: Int, val body: String, val contentType: String?, val retryAfter: String?, val cacheControl: String?,
        val location: String?,
    )

    suspend fun answer(r: HttpResponse): Answer = Answer(
        r.status.value, r.bodyAsText(), r.headers[HttpHeaders.ContentType], r.headers[HttpHeaders.RetryAfter],
        r.headers[HttpHeaders.CacheControl], r.headers[HttpHeaders.Location],
    )

    /**
     * [r] is the moved answer: [OriginMovedSeam.MOVED_STATUS] with [OriginMovedSeam.MOVED_CODE]; no wait and no
     * redirect named; marked so that no cache keeps it; and nothing in its body or any header names the canonical
     * origin or its host (a device learns the new address from the signed card only), nor any address.
     */
    suspend fun moved(r: HttpResponse, s: Services, what: String): Answer {
        val a = answer(r)
        assertEquals(OriginMovedSeam.MOVED_STATUS, a.status, "$what: the moved answer (${a.body})")
        assertEquals(OriginMovedSeam.MOVED_CODE, r.errorCode(), "$what: its code (${a.body})")
        assertNull(a.retryAfter, "$what: the moved answer names no wait")
        assertNull(a.location, "$what: the moved answer points nowhere")
        assertTrue(a.cacheControl?.contains("no-store") == true, "$what: the moved answer is kept by no cache (Cache-Control: ${a.cacheControl})")
        val origin = canonical(s)
        val host = origin.substringAfter("://")
        val texts = listOf(a.body) + r.headers.entries().flatMap { (k, v) -> v.map { "$k: $it" } }
        for (t in texts) {
            assertFalse(origin in t, "$what: the moved answer names the canonical origin: $t")
            assertFalse(host in t, "$what: the moved answer names the canonical host: $t")
        }
        assertFalse('@' in a.body, "$what: the moved answer names no address: ${a.body}")
        return a
    }

    // ---- costs and traces -------------------------------------------------------------------------------------------

    /** What one request cost the server: Ed25519 proof verifies and Argon2 runs. */
    data class Cost(val verifies: Long, val argon2: Long)

    /** Refused before any credential work. */
    val NOTHING = Cost(0, 0)

    /** One proof check, nothing else. */
    val ONE_CHECK = Cost(1, 0)

    suspend fun <T> measured(block: suspend () -> T): Pair<T, Cost> {
        val v0 = OriginMovedSeam.proofVerifies()
        val a0 = OriginMovedSeam.argon2Runs()
        val out = block()
        return out to Cost(OriginMovedSeam.proofVerifies() - v0, OriginMovedSeam.argon2Runs() - a0)
    }

    /** What a moved try may change on the server: nothing (audit rows, live nonces, device rows, sessions, mails). */
    data class Trace(val lastAuditId: Long, val liveNonces: Int, val devices: Long, val sessions: Long, val mails: Int)

    fun trace(s: Services): Trace {
        val mails = Flow.sink(s).size
        return s.db.read { c ->
            Trace(
                c.queryOne("SELECT COALESCE(MAX(id),0) FROM audit") { it.getLong(1) } ?: 0L,
                OriginMovedSeam.liveNonces(s),
                c.count("SELECT COUNT(*) FROM devices"),
                c.count("SELECT COUNT(*) FROM sessions"),
                mails,
            )
        }
    }

    fun auditTypesAfter(s: Services, id: Long): List<String> =
        s.db.read { c -> c.queryAll("SELECT type FROM audit WHERE id>? ORDER BY id", id) { it.getString(1) } }

    // ---- sending ----------------------------------------------------------------------------------------------------

    /**
     * One request: [proof] in `X-Andvari-Proof` when given, [declared] named through [OriginMovedSeam.declare] when
     * given, from the client address [ip].
     */
    suspend fun send(
        c: HttpClient, method: HttpMethod, path: String, body: String?, proof: String?, declared: String?,
        token: String? = null, ip: String = nextIp(),
    ): HttpResponse = c.call(method, path, body, token, ip = ip) {
        if (proof != null) header(AuthProof.HEADER, proof)
        if (declared != null) OriginMovedSeam.declare(this, declared)
    }

    fun subject(email: String): String = Grammar.emailNorm(email) ?: email

    /** A proof header by [secret] (64 bytes, libsodium's layout) over M of these parts and the exact [body] bytes. */
    fun sign(secret: ByteArray, purpose: String, origin: String, subject: String, nonce: ByteArray, body: String?): String =
        AuthProof.sign(TestKit.crypto, secret, purpose, origin, subject, nonce, (body ?: "").encodeToByteArray())

    /** A prelogin nonce for [email] (and [purpose]), asked as anyone may ask; an unknown address gets one never kept. */
    suspend fun preloginNonce(c: HttpClient, email: String, purpose: String? = null): ByteArray {
        val body = if (purpose == null) "{\"email\":\"$email\"}" else "{\"email\":\"$email\",\"purpose\":\"$purpose\"}"
        return ProofKit.nonceOf(c.call(HttpMethod.Post, "/api/v1/auth/prelogin", body, ip = nextIp()))
    }

    // ---- sign-in (row 10) -------------------------------------------------------------------------------------------

    /** A member enrolled through an enrol link, in the signing form, with its registering device known and signed in. */
    class Member(val me: Me, val deviceId: String, val deviceSecret: String, val token: String) {
        val email: String get() = me.email
        val userId: String get() = me.userId
        val authKey: String get() = me.authKey
    }

    suspend fun member(c: HttpClient, s: Services, email: String): Member {
        val me = Flow.member(c, s, email)
        val deviceId = me.deviceId
        val r = c.signIn(me.loginBody(deviceId = deviceId), s, ip = nextIp())
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "$email: the first sign-in on the registering device: $text")
        val session = WireJson.json.decodeFromString(SessionResponse.serializer(), text)
        assertEquals(deviceId, session.deviceId, "$email: the sign-in landed on the known row")
        return Member(me, deviceId, me.deviceSecret, session.accessToken)
    }

    fun loginBody(email: String, deviceSecret: String = b32(), deviceId: String? = null, totp: String? = null): String =
        "{\"email\":\"$email\",\"device\":{\"platform\":\"linux\",\"name\":\"laptop\",\"deviceSecret\":\"$deviceSecret\"" +
            (deviceId?.let { ",\"deviceId\":\"$it\"" } ?: "") + "}" + (totp?.let { ",\"totp\":\"$it\"" } ?: "") + "}"

    /**
     * One sign-in for [email] whose proof is made by the sign-in key of the test's [key] text (the account's own
     * `authKey` makes the right password, any other text a wrong one), signed for [origin], naming [declared].
     */
    suspend fun login(
        c: HttpClient, email: String, key: String, origin: String, declared: String? = origin,
        deviceId: String? = null, deviceSecret: String = b32(), totp: String? = null, nonce: ByteArray? = null,
    ): HttpResponse {
        val n = nonce ?: preloginNonce(c, email)
        val body = loginBody(email, deviceSecret, deviceId, totp)
        val p = sign(ProofKit.keysOf(key).privateKey, AuthProof.LOGIN, origin, subject(email), n, body)
        return send(c, HttpMethod.Post, "/api/v1/auth/login", body, p, declared)
    }

    /** [login] from [m]'s known device. */
    suspend fun onDevice(
        c: HttpClient, m: Member, origin: String, key: String = m.authKey, declared: String? = origin, totp: String? = null,
        nonce: ByteArray? = null,
    ): HttpResponse = login(c, m.email, key, origin, declared, m.deviceId, m.deviceSecret, totp, nonce)

    /**
     * With the clock frozen: right-origin wrong passwords of a stranger at [email] (no device named) until the first
     * `429`; how many were checked (`401`) before it. [named]: each try names the canonical origin it was signed for;
     * false: it names nothing, as before the fix.
     */
    suspend fun addressWalk(c: HttpClient, s: Services, email: String, named: Boolean = true): Int {
        for (i in 0 until 20) {
            val r = login(c, email, b32(), canonical(s), declared = if (named) canonical(s) else null)
            when (r.status.value) {
                401 -> continue
                429 -> return i
                else -> fail("a stranger's wrong try at $email: ${r.status.value} ${r.bodyAsText()}")
            }
        }
        fail("the address $email never locked")
    }

    /** As [addressWalk], from [m]'s known device. */
    suspend fun deviceWalk(c: HttpClient, s: Services, m: Member): Int {
        for (i in 0 until 20) {
            val r = onDevice(c, m, canonical(s), key = b32())
            when (r.status.value) {
                401 -> continue
                429 -> return i
                else -> fail("a wrong try from the known device of ${m.email}: ${r.status.value} ${r.bodyAsText()}")
            }
        }
        fail("the known device of ${m.email} never locked")
    }

    // ---- session routes on a password proof (the † rows and row 14) -------------------------------------------------

    /** A signing-form account and a session on a device of its own. */
    class Who(val acct: SigninKit.Acct, val device: String, val token: String)

    /** One request to a session route on a proof. */
    class Step(val name: String, val method: HttpMethod, val path: String, val body: String?, val who: Who)

    fun who(s: Services, email: String, role: String = "member"): Who {
        val a = SigninKit.seedSigning(s, email, role)
        val (dev, token) = SigninKit.mintSession(s, a.userId)
        return Who(a, dev, token)
    }

    fun purposeOf(step: Step): String = SigninSpec.reauthPurpose(step.method.value, step.path)

    /** A row-94 nonce on [who]'s session for [purpose]. Clears the rate buckets only, never a back-off. */
    suspend fun challenge(c: HttpClient, s: Services, who: Who, purpose: String): ByteArray {
        s.limiter.clear()
        val r = c.call(HttpMethod.Post, SigninSpec.CHALLENGE, "{\"purpose\":\"$purpose\"}", who.token, ip = nextIp())
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 94 for $purpose: $text")
        return SigninKit.unb64(WireJson.json.parseToJsonElement(text).jsonObject["nonce"]!!.jsonPrimitive.content)
    }

    /** [step] with a proof by [keys] signed for [origin] over [nonce], naming [declared]. Clears the rate buckets only. */
    suspend fun reauth(
        c: HttpClient, s: Services, step: Step, keys: SigninKit.Keys, origin: String, declared: String?, nonce: ByteArray,
    ): HttpResponse {
        val p = SigninKit.proofOver(keys, purposeOf(step), origin, step.who.acct.userId, nonce, step.body)
        s.limiter.clear()
        return send(c, step.method, step.path, step.body, p, declared, step.who.token)
    }

    /** True when [r] was refused by the proof gate (or a wait) rather than reaching the route's own checks. */
    suspend fun gateRefused(r: HttpResponse): Boolean {
        val text = r.bodyAsText()
        return r.status.value == 401 || r.status.value == 429 || r.status.value == OriginMovedSeam.MOVED_STATUS ||
            listOf("\"reauth_failed\"", "\"reauth_required\"", "\"bad_request\"", "\"${OriginMovedSeam.MOVED_CODE}\"").any { it in text }
    }

    /** With the clock frozen: right-origin proofs by a wrong key on [step] until the first `429`; how many were checked. */
    suspend fun proofWalk(c: HttpClient, s: Services, step: Step): Int {
        for (i in 0 until 20) {
            val n = challenge(c, s, step.who, purposeOf(step))
            val r = reauth(c, s, step, SigninKit.newKeys(), canonical(s), canonical(s), n)
            val text = r.bodyAsText()
            when (r.status.value) {
                403 -> assertTrue("\"reauth_failed\"" in text, "${step.name}, a wrong proof: $text")
                429 -> return i
                else -> fail("${step.name}, a wrong proof: ${r.status.value} $text")
            }
        }
        fail("the proofs of ${step.name} never locked")
    }

    // ---- device-link pickup (row 66) --------------------------------------------------------------------------------

    /**
     * A device link created and approved by the device whose session is [token], claimed and revealed by a new device:
     * (linkId, the new device's link proof). The approval is a re-authenticated route, so it carries a right proof by
     * [authKey], the account's sign-in key. The clock does not move.
     */
    suspend fun approvedLink(c: HttpClient, s: Services, clock: MutableClock, token: String, authKey: String): Pair<String, String> {
        val post = HttpMethod.Post
        val linkId = Bytes.toB64(TestKit.crypto.randomBytes(16))
        val base = "/api/v1/device-links/$linkId"
        s.limiter.clear()
        val cr = c.call(post, "/api/v1/device-links", "{\"linkId\":\"$linkId\",\"expiresAt\":${clock.now() + 300_000}}", token)
        assertEquals(201, cr.status.value, "link create: ${cr.bodyAsText()}")
        val proof = b32()
        val claim = "{\"nPub\":\"${b32()}\",\"nKem\":\"${TestKit.nKem}\",\"name\":\"${Grammar.nameOf("Pixel 9")!!}\",\"platform\":\"android\",\"commitN\":\"${"c".repeat(64)}\",\"mac\":\"${b32()}\"}"
        assertEquals(200, c.call(post, "$base/claim", claim, ip = nextIp()).status.value, "link claim")
        assertEquals(200, c.call(post, "$base/nonce", "{\"nonceE\":\"${b32()}\",\"proofHash\":\"${sha256Hex(proof)}\"}", token).status.value, "link nonce")
        assertEquals(200, c.call(post, "$base/reveal", "{\"nonceN\":\"${b32()}\",\"proof\":\"$proof\"}", ip = nextIp()).status.value, "link reveal")
        val ap = c.proved(post, "$base/approve", "{\"currentAuthKey\":\"$authKey\",\"outer\":\"QUFBQUFB\",\"inner\":\"SU5ORVJJ\",\"approveMac\":\"${b32()}\"}", token)
        assertEquals(200, ap.status.value, "link approve: ${ap.bodyAsText()}")
        return linkId to proof
    }

    /** A pickup of [linkId] for [email], the proof by [key]'s sign-in key signed for [origin], naming [declared]. */
    suspend fun pickup(
        c: HttpClient, email: String, linkId: String, linkProof: String, key: String, origin: String,
        declared: String? = origin, nonce: ByteArray? = null,
    ): HttpResponse {
        val purpose = AuthProof.pickupPurpose(linkId)
        val n = nonce ?: preloginNonce(c, email, purpose)
        val body = "{\"proof\":\"$linkProof\",\"device\":{\"deviceSecret\":\"${b32()}\"}}"
        val p = sign(ProofKit.keysOf(key).privateKey, purpose, origin, subject(email), n, body)
        return send(c, HttpMethod.Post, "/api/v1/device-links/$linkId/pickup", body, p, declared)
    }

    // ---- the recovery kit (rows 32 and 33) --------------------------------------------------------------------------

    /** Row 32 for [email] with a proof by the kit key of [kitText], signed for [origin], naming [declared]. */
    suspend fun kitVerify(
        c: HttpClient, email: String, kitText: String, origin: String, declared: String? = origin, nonce: ByteArray? = null,
    ): HttpResponse {
        val n = nonce ?: preloginNonce(c, email, AuthProof.RECOVERY_VERIFY)
        val body = "{\"email\":\"$email\"}"
        val p = sign(kitKeysOf(kitText).privateKey, AuthProof.RECOVERY_VERIFY, origin, subject(email), n, body)
        return send(c, HttpMethod.Post, "/api/v1/recovery/self/verify", body, p, declared)
    }

    /** A kit ticket of [m], from a right-origin row 32. */
    suspend fun kitTicket(c: HttpClient, s: Services, m: Member): String {
        val r = kitVerify(c, m.email, m.me.recoveryAuthKey, canonical(s))
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 32 with the kit's proof: $text")
        return WireJson.json.parseToJsonElement(text).jsonObject["recoveryTicket"]!!.jsonPrimitive.content
    }

    /** Row 33 on [ticket], the proof by the kit key of [kitText] over the ticket's own bytes, signed for [origin]. */
    suspend fun kitCommit(c: HttpClient, email: String, kitText: String, ticket: String, origin: String, declared: String? = origin): HttpResponse {
        val body = "{\"recoveryTicket\":\"$ticket\"," + OriginMovedSeam.kitResetTail(b32(), b32()) + "}"
        val p = sign(kitKeysOf(kitText).privateKey, AuthProof.RECOVERY_COMMIT, origin, subject(email), Bytes.fromB64(ticket), body)
        return send(c, HttpMethod.Post, "/api/v1/recovery/self/commit", body, p, declared)
    }

    // ---- the legacy upgrade's commit (row 96) -----------------------------------------------------------------------

    /** A ticket from row 95 for the legacy-form account [a] (row 95 takes `authKey`, no proof). */
    suspend fun upgradeTicket(c: HttpClient, s: Services, a: SigninKit.Acct): String {
        SigninKit.fresh(s, a.email)
        val r = c.call(HttpMethod.Post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"}", ip = nextIp())
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 95 with the right authKey: $text")
        return WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
    }

    /**
     * Row 96 on [ticket] for [a]: a 0x0C statement by [a]'s identity naming [origin], and a proof by a new sign-in key
     * signed for [origin] over the ticket, naming [declared].
     */
    suspend fun upgradeCommit(
        c: HttpClient, a: SigninKit.Acct, ticket: String, origin: String, now: Long, declared: String? = origin,
    ): HttpResponse {
        val newKeys = SigninKit.newKeys()
        val statement = SigninKit.upgradeStatement(a.userId, origin, newKeys.pubB64, ticket, now)
        val frame = SigninKit.b64(SigninKit.frame(a.identity.sign.publicKey, a.identity.sign.privateKey, SigninSpec.UPGRADE_CODE, statement))
        val device = "\"device\":{\"platform\":\"linux\",\"name\":\"cli\",\"deviceSecret\":\"${b32()}\"}"
        val body = "{\"upgradeTicket\":\"$ticket\",\"newAuthPub\":\"${newKeys.pubB64}\",\"statement\":\"$frame\",$device}"
        val p = SigninKit.proofOver(newKeys, SigninSpec.P_UPGRADE, origin, a.email, SigninKit.unb64(ticket), body)
        return send(c, HttpMethod.Post, SigninSpec.UPGRADE_COMMIT, body, p, declared)
    }
}
