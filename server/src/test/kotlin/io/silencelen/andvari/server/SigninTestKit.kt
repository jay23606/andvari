package io.silencelen.andvari.server

import com.goterl.lazysodium.LazySodiumJava
import com.goterl.lazysodium.SodiumJava
import com.sun.jna.NativeLibrary
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The spec's own constants for the signing sign-in (spec 03 §2, §2.1, §2.2 and the route index; spec 01 §3, §5.1). These are not
 * alignment points: a change here is a change of the specification and needs a written security review.
 */
object SigninSpec {
    const val HEADER = "X-Andvari-Proof"
    const val LABEL = "andvari/v2|auth-proof"
    const val NONCE_LIFE_MS = 120_000L
    const val NONCES_PER_PAIR = 8
    const val VERIFIER_PREFIX = "ed25519:v1:"
    const val UPGRADE_CODE = 0x0C

    const val PRELOGIN = "/api/v1/auth/prelogin" // row 9
    const val LOGIN = "/api/v1/auth/login" // row 10
    const val RECOVERY_VERIFY = "/api/v1/recovery/self/verify" // row 32
    const val CHALLENGE = "/api/v1/account/challenge" // row 94
    const val UPGRADE_VERIFY = "/api/v1/auth/upgrade/verify" // row 95
    const val UPGRADE_COMMIT = "/api/v1/auth/upgrade/commit" // row 96

    const val P_LOGIN = "login"
    const val P_RECOVERY_VERIFY = "recovery-verify"
    const val P_UPGRADE = "auth-key-upgrade"

    fun adminRevokePath(deviceId: String) = "/api/v1/admin/devices/$deviceId/revoke" // row 78, a † row
    fun reauthPurpose(method: String, path: String) = "reauth|$method|$path"

    /** The libsodium the server is pinned to (lazysodium-java 5.1.4). A different loaded version fails the vector test. */
    const val PINNED_LIBSODIUM = "1.0.18"
}

/**
 * Helpers for the signing sign-in tests. Every signature is made here with lazysodium (the library the server verifies
 * with) or taken from the vector file; nothing here verifies an Ed25519 signature. Nothing here names a new API: those
 * live in [SigninTestSeam] only.
 */
object SigninKit {
    private val sodium = LazySodiumJava(SodiumJava())
    private val rng = SecureRandom()

    fun random(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }
    fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    /** SHA-256 of the exact body bytes; no body hashes as SHA-256 of the empty string. */
    fun bodyHash(body: String?): ByteArray = sha256((body ?: "").toByteArray(Charsets.UTF_8))

    class Keys(val pub: ByteArray, val secret: ByteArray) {
        val pubB64: String get() = b64(pub)
    }

    fun keysFromSeed(seed: ByteArray): Keys {
        val pk = ByteArray(32)
        val sk = ByteArray(64)
        check(sodium.cryptoSignSeedKeypair(pk, sk, seed)) { "crypto_sign_seed_keypair failed" }
        return Keys(pk, sk)
    }

    fun newKeys(): Keys = keysFromSeed(random(32))

    fun sign(secret: ByteArray, m: ByteArray): ByteArray {
        val sig = ByteArray(64)
        check(sodium.cryptoSignDetached(sig, m, m.size.toLong(), secret)) { "crypto_sign_detached failed" }
        return sig
    }

    /** M of spec 03 §2.1, built by the test from the spec text (checked against the vector file's `messageB64`). */
    fun message(purpose: String, origin: String, subject: String, nonce: ByteArray, bodyHash: ByteArray): ByteArray {
        require(nonce.size == 32 && bodyHash.size == 32)
        val out = ByteArrayOutputStream()
        for (part in listOf(SigninSpec.LABEL, purpose, origin, subject)) {
            out.write(part.toByteArray(Charsets.US_ASCII))
            out.write(0)
        }
        out.write(nonce)
        out.write(bodyHash)
        return out.toByteArray()
    }

    /** `X-Andvari-Proof: <b64url(nonce), 43>.<b64url(signature), 86>`. */
    fun header(nonce: ByteArray, signature: ByteArray): String = "${b64(nonce)}.${b64(signature)}"

    /** A header whose signature is made by [keys] over M of the given parts and [signedBodyHash]. */
    fun proof(keys: Keys, purpose: String, origin: String, subject: String, nonce: ByteArray, signedBodyHash: ByteArray, headerNonce: ByteArray = nonce): String =
        header(headerNonce, sign(keys.secret, message(purpose, origin, subject, nonce, signedBodyHash)))

    fun proofOver(keys: Keys, purpose: String, origin: String, subject: String, nonce: ByteArray, body: String?): String =
        proof(keys, purpose, origin, subject, nonce, bodyHash(body))

    /** A v2 signed-statement frame (spec 01 §5.1), signed here with lazysodium by ([signerPub], [signerSecret]). */
    fun frame(signerPub: ByteArray, signerSecret: ByteArray, code: Int, statement: String): ByteArray {
        val head = byteArrayOf(0x61, 0x76, 0x73, 0x02, code.toByte())
        val st = statement.toByteArray(Charsets.US_ASCII)
        val m = "andvari/v2|signed-statement".toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + head + signerPub + st
        return head + signerPub + sign(signerSecret, m) + st
    }

    /** The 0x0C template of spec 01 §5.1, keys in the template's order. */
    fun upgradeStatement(userId: String, origin: String, newAuthPubB64: String, nonceB64: String, issuedAt: Long): String =
        "{\"v\":2,\"purpose\":\"auth-key-upgrade\",\"userId\":\"$userId\",\"origin\":\"$origin\",\"newAuthPub\":\"$newAuthPubB64\"," +
            "\"nonce\":\"$nonceB64\",\"issuedAt\":$issuedAt}"

    // ---- accounts -----------------------------------------------------------------------------------------------

    /**
     * A seeded account. [keys] is its sign-in key while its verifier is in the signing form. [authKey] is the legacy
     * authKey its first verifier was made from; it is kept after a switch to the signing form, as an edge that captured
     * it before the upgrade keeps it.
     */
    class Acct(val base: TestKit.Account, var keys: Keys?) {
        val userId: String get() = base.userId
        val email: String get() = base.email
        val authKey: String get() = base.authKey
        val identity: TestKit.Identity get() = base.identity
    }

    /** A legacy-form account (hex `crypto_pwhash_str` of [Acct.authKey]), as every account before 1.0.0. */
    fun seedLegacy(s: Services, email: String, role: String = "member"): Acct = Acct(TestKit.seedAccount(s, email, role), null)

    /** An account in the signing form: `ed25519:v1:` + b64url(authSignPub). */
    fun seedSigning(s: Services, email: String, role: String = "member"): Acct =
        seedLegacy(s, email, role).also { a -> toSigning(s, a, newKeys()) }

    /** Move [a] to the signing form under [k], straight in the database (as a finished upgrade leaves it). */
    fun toSigning(s: Services, a: Acct, k: Keys) {
        setVerifier(s, a.userId, SigninSpec.VERIFIER_PREFIX + k.pubB64)
        a.keys = k
    }

    fun setVerifier(s: Services, userId: String, v: String) {
        s.db.tx { it.exec("UPDATE users SET verifier=? WHERE userId=?", v, userId) }
    }

    fun verifierOf(s: Services, userId: String): String =
        s.db.read { c -> c.queryOne("SELECT verifier FROM users WHERE userId=?", userId) { it.getString(1) } }!!

    private fun kitRow(s: Services, userId: String, recoveryVerifier: String) {
        s.db.tx { c ->
            c.exec(
                "INSERT INTO member_recovery(userId,recoveryWrappedUvk,recoveryVerifier,pieceId,setupDeviceId,updatedAt) VALUES(?,?,?,?,?,?)",
                userId, "AAAAAAAAAAAAAAAA", recoveryVerifier, ServerCrypto.newToken(), null, s.clock.now(),
            )
        }
    }

    /** A legacy kit row (hex `crypto_pwhash_str(recoveryAuthKey)`); returns the recoveryAuthKey. */
    fun legacyKit(s: Services, userId: String): String {
        val rak = b64(random(32))
        kitRow(s, userId, ServerCrypto.hashVerifier(rak))
        return rak
    }

    /** A kit row in the signing form; returns the kit's sign key. */
    fun signingKit(s: Services, userId: String): Keys {
        val k = newKeys()
        kitRow(s, userId, SigninSpec.VERIFIER_PREFIX + k.pubB64)
        return k
    }

    /** A device row and a native session on it for [userId]: (deviceId, accessToken). */
    fun mintSession(s: Services, userId: String, platform: String = "linux"): Pair<String, String> = s.db.tx { c ->
        val dev = s.sessions.createDevice(c, userId, platform, "test device", "registered", null, "1.0.0")
        dev to s.sessions.issue(c, userId, dev, platform, passwordLogin = true).accessToken
    }

    /** What a refused request may change: the verifier, the kit row, sessions and devices of the account. */
    data class Snapshot(val verifier: String, val kitVerifier: String?, val sessions: Long, val liveSessions: Long, val devices: Long)

    fun snapshot(s: Services, userId: String): Snapshot = s.db.read { c ->
        Snapshot(
            c.queryOne("SELECT verifier FROM users WHERE userId=?", userId) { it.getString(1) }!!,
            c.queryOne("SELECT recoveryVerifier FROM member_recovery WHERE userId=?", userId) { it.getString(1) },
            c.count("SELECT COUNT(*) FROM sessions WHERE userId=?", userId),
            c.count("SELECT COUNT(*) FROM sessions WHERE userId=? AND revokedAt IS NULL", userId),
            c.count("SELECT COUNT(*) FROM devices WHERE userId=?", userId),
        )
    }

    // ---- requests -----------------------------------------------------------------------------------------------

    /** Clears the per-IP and per-device buckets and the back-offs of [email] and [deviceId], so a walk of refusals is answered as its first step would be. */
    fun fresh(s: Services, email: String? = null, deviceId: String? = null) {
        s.limiter.clear()
        email?.let { s.loginBackoff.success(it) }
        deviceId?.let { s.proofBackoff.success(s.deviceCounterKey(it)) }
    }

    fun loginBody(email: String, deviceSecret: String = b64(random(32)), deviceId: String? = null): String =
        "{\"email\":\"$email\",\"device\":{\"platform\":\"linux\",\"name\":\"laptop\",\"deviceSecret\":\"$deviceSecret\"" +
            (deviceId?.let { ",\"deviceId\":\"$it\"" } ?: "") + "}}"

    /** The old (legacy) login body: the same, with `authKey`. */
    fun oldLoginBody(email: String, authKey: String, deviceSecret: String = b64(random(32))): String =
        "{\"email\":\"$email\",\"authKey\":\"$authKey\",\"device\":{\"platform\":\"linux\",\"name\":\"laptop\",\"deviceSecret\":\"$deviceSecret\"}}"

    suspend fun send(c: HttpClient, method: HttpMethod, path: String, body: String?, proof: String?, token: String? = null): HttpResponse =
        c.call(method, path, body, token) { if (proof != null) header(SigninSpec.HEADER, proof) }

    suspend fun prelogin(c: HttpClient, email: String, purpose: String? = null): HttpResponse =
        c.call(
            HttpMethod.Post, SigninSpec.PRELOGIN,
            if (purpose == null) "{\"email\":\"$email\"}" else "{\"email\":\"$email\",\"purpose\":\"$purpose\"}",
        )

    class Issued(val json: JsonObject) {
        val nonceB64: String get() = json["nonce"]!!.jsonPrimitive.content
        val nonce: ByteArray get() = unb64(nonceB64)
        val expiresAt: Long get() = json["expiresAt"]!!.jsonPrimitive.long
    }

    /** A prelogin that must answer 200; its nonce is checked for shape (43 characters, 32 bytes). */
    suspend fun issue(c: HttpClient, s: Services, email: String, purpose: String? = null): Issued {
        s.limiter.clear()
        val r = prelogin(c, email, purpose)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "prelogin($email, $purpose): $text")
        val i = Issued(WireJson.json.parseToJsonElement(text).jsonObject)
        assertEquals(43, i.nonceB64.length, "a nonce is b64url of 32 bytes: $text")
        assertEquals(32, i.nonce.size)
        return i
    }

    /** A login with a proof by [keys] over the canonical parts and [body]. */
    suspend fun login(c: HttpClient, s: Services, email: String, keys: Keys, nonce: ByteArray, body: String = loginBody(email)): HttpResponse {
        fresh(s, email)
        return send(c, HttpMethod.Post, SigninSpec.LOGIN, body, proofOver(keys, SigninSpec.P_LOGIN, s.config.canonicalOrigin, email, nonce, body))
    }

    /** One answer, as a client sees it. */
    data class Answer(val status: Int, val body: String, val contentType: String?, val retryAfter: String?)

    suspend fun answer(r: HttpResponse): Answer = Answer(r.status.value, r.bodyAsText(), r.headers["Content-Type"], r.headers["Retry-After"])

    /** [got] is the same refusal as [expected]: status, body byte for byte, content type, and no Retry-After. */
    fun assertSameRefusal(expected: Answer, got: Answer, what: String) {
        assertEquals(expected.status, got.status, "$what: status (${got.body})")
        assertEquals(expected.body, got.body, "$what: the refusal body differs, byte for byte")
        assertEquals(expected.contentType, got.contentType, "$what: content type")
        assertNull(got.retryAfter, "$what: a Retry-After tells this refusal apart")
    }

    /** The verifies and Argon2 runs one request cost the server. */
    data class Cost(val verifies: Long, val argon2: Long)

    suspend fun <T> measured(block: suspend () -> T): Pair<T, Cost> {
        val v0 = SigninTestSeam.proofVerifyCalls()
        val a0 = ServerCrypto.argon2Calls.get()
        val out = block()
        return out to Cost(SigninTestSeam.proofVerifyCalls() - v0, ServerCrypto.argon2Calls.get() - a0)
    }

    // ---- the native library -------------------------------------------------------------------------------------

    /**
     * `sodium_version_string()` of every libsodium mapped into this process (Linux: read from /proc/self/maps), and of
     * the one the process resolves globally. lazysodium-java 5.1.4 binds no `sodium_version_string`, so it is called
     * through JNA on the very file that is mapped. A value is null where the library could not be asked (a mapped file
     * already deleted from disk, say); at least one must answer.
     */
    fun loadedSodiumVersions(): Map<String, String?> {
        fun versionOf(lib: NativeLibrary): String = lib.getFunction("sodium_version_string").invokeString(arrayOfNulls<Any>(0), false)
        val out = LinkedHashMap<String, String?>()
        val maps = File("/proc/self/maps")
        if (maps.isFile) {
            val paths = maps.readLines()
                .mapNotNull { line -> line.trim().split(Regex("\\s+")).drop(5).joinToString(" ").takeIf { it.isNotEmpty() } }
                .filter { "libsodium" in it.substringAfterLast('/') }
                .toSortedSet()
            for (p in paths) {
                val file = File(p)
                out[p] = if (file.isFile) runCatching { versionOf(NativeLibrary.getInstance(file.path)) }.getOrNull() else null
            }
        }
        runCatching { versionOf(NativeLibrary.getProcess()) }.onSuccess { out["(resolved globally in this process)"] = it }
        if (out.values.all { it == null }) runCatching { versionOf(NativeLibrary.getInstance("sodium")) }.onSuccess { out["(by name: sodium)"] = it }
        assertTrue(out.values.any { it != null }, "no loaded libsodium could be asked for its version: $out")
        return out
    }
}
