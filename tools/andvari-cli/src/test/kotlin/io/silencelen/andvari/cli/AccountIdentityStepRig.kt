package io.silencelen.andvari.cli

import com.sun.net.httpserver.HttpServer
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.onboard.PasswordKeys
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.server.ServerCrypto
import io.silencelen.andvari.server.decodeParams
import io.silencelen.andvari.server.exec
import io.silencelen.andvari.server.queryOne
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/*
 * Support for the identity step command's tests. No placeholder: every name here exists today (AccountIdentityStepSeam
 * holds the rest). Genesis frames and steps are written here byte for byte with the account's own seed and core's public
 * parts, never through product code, so a frame a test stores or checks is exactly the bytes it wrote.
 */

/** An account's keys as its identity seed makes them (spec 01 sections 5 and 5.6). */
internal class SeedKeys(private val crypto: CryptoProvider, seed: ByteArray) {
    val signing: KeyPairBytes = crypto.signKeypairFromSeed(seed.copyOf())
    val identityPub: ByteArray = crypto.boxKeypairFromSeed(seed.copyOf()).let { it.privateKey.fill(0); it.publicKey }

    /** `hexLower(SHA-256(ek))`, the seed's ML-KEM key as a step names it. */
    val kemKey: String = AccountKem.fromIdentitySeed(crypto, seed.copyOf()).let { it.privateKey.fill(0); Bytes.toHexLower(crypto.sha256(it.publicKey)) }
    val identityKey: String get() = Bytes.toB64(identityPub)

    /** A frame of [statement] under [purpose], signed by this seed's Ed25519 key. */
    fun frame(purpose: Int, statement: String): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = crypto.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return SignedFrame.MAGIC + byteArrayOf(purpose.toByte()) + signing.publicKey + sig + st
    }
}

/** One account as the server stores it. */
internal class StoredAccount(val userId: String, val genesisB64: String, val identityPubB64: String)

/** The world of the command's tests: [w] (the operator set up through the command line, card 0 signed) on [s]. */
internal class IdentityStepWorld(val s: TestServer) {
    val w = CliWorld(s)
    val crypto: CryptoProvider = createCryptoProvider()

    /** The operator's address, as the server stores it (the account card 0 names, set up through the command line). */
    val opEmail: String get() = s.services.db.read { c -> c.queryOne("SELECT email FROM users WHERE role='operator'") { it.getString(1) } }!!

    fun stored(email: String): StoredAccount = s.services.db.read { c ->
        c.queryOne("SELECT userId,genesis,identityPub FROM users WHERE email=?", email) { StoredAccount(it.getString(1), it.getString(2), it.getString(3)) }
    }!!

    /**
     * The identity seed of the account of [email], as the tool opens it at a sign-in on [home]: every 32-byte seed the run
     * turns into an Ed25519 pair is copied on its way, and the one whose public key signed the stored genesis is the
     * account's. Then the device signs out, so it keeps its pin and its identity record and holds no session, as the
     * operator's device does before its step.
     */
    fun seedOf(home: File, email: String): SeedKeys {
        val signer = Bytes.fromB64(stored(email).genesisB64).copyOfRange(SignedFrame.HEADER_BYTES, SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES)
        val seen = Collections.synchronizedList(ArrayList<Pair<ByteArray, ByteArray>>())
        val view = { inner: CryptoProvider ->
            object : CryptoProvider by inner {
                override fun signKeypairFromSeed(seed: ByteArray): KeyPairBytes {
                    val copy = seed.copyOf()
                    val pair = inner.signKeypairFromSeed(seed)
                    if (copy.size == 32) seen += copy to pair.publicKey.copyOf()
                    return pair
                }
            } as CryptoProvider
        }
        s.advance(61_000)
        val code = Cli.runWith(
            listOf("--home", home.path, "--origin", s.origin, "sign-in", "--trust-card", w.card0), PrintStream(ByteArrayOutputStream(), true),
            CliRun.withKeyPlace { if (it == "ANDVARI_PASSWORD") Steps.PASSWORD else null }, { null }, s::now, null, view,
        )
        assertEquals(0, code, "the sign-in that opens the account of $email on its own device")
        val seed = assertNotNull(synchronized(seen) { seen.firstOrNull { it.second.contentEquals(signer) }?.first }, "the sign-in opened the seed that signed the stored genesis of $email")
        val keys = SeedKeys(crypto, seed)
        seen.forEach { it.first.fill(0) }
        assertEquals(stored(email).identityPubB64, keys.identityKey, "the seed is the account's: its X25519 key is the stored identityPub")
        s.advance(61_000)
        w.run(home, "sign-out").ok()
        return keys
    }

    /**
     * Replaces the stored genesis of [email] with its honest version-2 form, signed by [k]: the template every genesis had
     * before version 3, for the same account, keys, instance, personal vault and time. Answers the frame, base64url.
     */
    fun plantVersion2(email: String, k: SeedKeys): String {
        val st = stored(email)
        val v3 = statementOf(Bytes.fromB64(st.genesisB64))
        val v2 = "{\"v\":2,\"purpose\":\"account-genesis\",\"userId\":\"${st.userId}\",\"identityKey\":\"${k.identityKey}\"," +
            "\"instanceId\":\"${v3.text("instanceId")}\",\"personalVaultId\":\"${v3.text("personalVaultId")}\",\"createdAt\":${v3.text("createdAt")}}"
        val b64 = Bytes.toB64(k.frame(GENESIS_PURPOSE, v2))
        assertEquals(1, s.services.db.tx { it.exec("UPDATE users SET genesis=? WHERE userId=?", b64, st.userId) }, "the genesis of $email replaced")
        return b64
    }

    /** The account of [email] back on the old sign-in form, as a server from before the signing sign-in stored it. */
    fun makeLegacy(email: String) {
        val (salt, params) = s.services.db.read { c ->
            c.queryOne("SELECT kdfSalt,kdfParams FROM users WHERE email=?", email) { it.getString(1) to it.getString(2) }
        }!!
        val keys = PasswordKeys.derive(crypto, Steps.PASSWORD.toCharArray(), Bytes.fromB64(salt), decodeParams(params), served = false)!!
        val legacy = try { ServerCrypto.hashVerifier(keys.authKeyB64) } finally { keys.wipe() }
        assertEquals(1, s.services.db.tx { it.exec("UPDATE users SET verifier=? WHERE email=?", legacy, email) })
    }

    /** The identity step's version-3 statement for [userId] over [genesisB64], in the template's order (spec 01 section 5.7). */
    fun stepStatement(userId: String, k: SeedKeys, genesisB64: String, issuedAt: Long): String =
        "{\"v\":3,\"purpose\":\"identity-step\",\"userId\":\"$userId\",\"identityKey\":\"${k.identityKey}\",\"kemKey\":\"${k.kemKey}\"," +
            "\"pqSig\":\"none\",\"genesisHash\":\"${hashOf(genesisB64)}\",\"issuedAt\":$issuedAt}"

    /** The account's honest step over [genesisB64], signed by its own key: base64url of the frame. */
    fun honestStep(userId: String, k: SeedKeys, genesisB64: String, issuedAt: Long): String =
        Bytes.toB64(k.frame(STEP_PURPOSE, stepStatement(userId, k, genesisB64, issuedAt)))

    /** `H(frame)`: lowercase hex SHA-256 of the whole frame. */
    fun hashOf(frameB64: String): String = SignedFrame.hash(crypto, Bytes.fromB64(frameB64))

    /** A fresh session of [userId] on a new native device, minted by the server's own session store. */
    fun sessionOf(userId: String): String = s.services.db.tx { c ->
        val dev = s.services.sessions.createDevice(c, userId, "linux", "test device", "registered", null, "1.0.0")
        s.services.sessions.issue(c, userId, dev, "linux", passwordLogin = true).accessToken
    }

    private val http = HttpClient.newHttpClient()

    /** One request straight to the server (not through any listener of a run): its status and body. */
    fun send(method: String, path: String, token: String, body: String?): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI.create(s.origin + path)).header("Authorization", "Bearer $token").header("X-Andvari-Client", "linux/1.0.0")
        if (body != null) b.header("Content-Type", "application/json")
        b.method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    /** The step the server serves with the account keys of [userId], or null when it serves none (absent or null). */
    fun servedStep(userId: String): String? {
        val (status, body) = send("GET", "/api/v1/account/keys", sessionOf(userId), null)
        assertEquals(200, status, "the account keys: $body")
        val v = Json.parseToJsonElement(body).jsonObject[AccountIdentityStepSeam.SERVED_FIELD]
        return (v as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    /** [stepB64] sent to the step's route on a session of [userId]'s own, as another device of the account would send it. */
    fun storeThroughTheRoute(userId: String, stepB64: String): Pair<Int, String> =
        send(AccountIdentityStepSeam.METHOD, AccountIdentityStepSeam.PATH, sessionOf(userId), AccountIdentityStepSeam.body(stepB64))

    /** The command for the account of [email] on [home], every request through [p]. */
    fun command(home: File, email: String, p: StepProxy): CliRun = w.run(home, *AccountIdentityStepSeam.command(email), dial = p.address)

    /** Card 0's `operatorSignKey`, as the server stores the card. */
    fun card0OperatorKey(): ByteArray {
        val frame = s.services.db.read { c -> c.queryOne("SELECT frame FROM instance_cards WHERE seq=0") { it.getString(1) } }!!
        return Bytes.fromB64(statementOf(Bytes.fromB64(frame)).text("operatorSignKey"))
    }

    /**
     * [stepB64] passes the checks every device of the account runs on a step (spec 01 section 5.7.2, steps 6 to 9), made
     * here with core's public parts: one frame of purpose 0x0B; its signer byte for byte the seed's Ed25519 key and card
     * 0's `operatorSignKey`; its signature valid over M; its statement exactly the version-3 template filled with the
     * account's own `userId`, `identityKey` and `kemKey`, `pqSig` "none", `genesisHash` = H(the stored genesis
     * [genesisB64]), and an integer `issuedAt`.
     */
    fun assertTakenByItsDevices(stepB64: String, userId: String, k: SeedKeys, genesisB64: String) {
        val f = Bytes.fromB64(stepB64)
        assertTrue(f.size in SignedFrame.STATEMENT_OFFSET + SignedFrame.MIN_STATEMENT_BYTES..SignedFrame.MAX_FRAME_BYTES, "a frame's length: ${f.size}")
        assertContentEquals(SignedFrame.MAGIC, f.copyOfRange(0, 4), "the frame magic")
        assertEquals(STEP_PURPOSE, f[4].toInt() and 0xFF, "the identity step's purpose")
        val signer = f.copyOfRange(SignedFrame.HEADER_BYTES, SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES)
        val signature = f.copyOfRange(SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES, SignedFrame.STATEMENT_OFFSET)
        val statement = f.copyOfRange(SignedFrame.STATEMENT_OFFSET, f.size)
        assertContentEquals(k.signing.publicKey, signer, "the signer is the account's own Ed25519 key")
        assertContentEquals(card0OperatorKey(), signer, "the signer is the operatorSignKey of the card naming the account")
        assertTrue(crypto.signVerifyDetached(signer, signature, SignedFrame.signedMessage(STEP_PURPOSE, signer, statement)), "the signature verifies over M")
        val text = statement.decodeToString()
        val issuedAt = assertNotNull(runCatching { Json.parseToJsonElement(text).jsonObject["issuedAt"]?.jsonPrimitive?.content?.toLongOrNull() }.getOrNull(), "an integer issuedAt: $text")
        assertEquals(stepStatement(userId, k, genesisB64, issuedAt), text, "the statement is the template filled with the account's own values")
    }

    /** Nothing of the step on either side: the server serves none for [userId], and [home] keeps no step hash. */
    fun assertNothingStoredOrKept(home: File, userId: String, what: String) {
        assertEquals(null, servedStep(userId), "$what: the server serves no step")
        assertEquals(null, AccountIdentityStepSeam.keptStepHash(home, s.origin, userId), "$what: the device keeps no step hash")
    }

    /** [r] said neither the taken line nor the already-taken line for [email]. */
    fun assertNotOpenedWithAStep(r: CliRun, email: String, what: String) {
        assertFalse((r.out + r.err).contains(AccountIdentityStepSeam.taken(email)), "$what: ${r.out}${r.err}")
        assertFalse((r.out + r.err).contains(AccountIdentityStepSeam.alreadyTaken(email)), "$what: ${r.out}${r.err}")
    }

    companion object {
        const val GENESIS_PURPOSE = 5

        /** The identity step's purpose code (spec 01 section 5.1, the purpose table). */
        const val STEP_PURPOSE = 11

        fun statementOf(frame: ByteArray): JsonObject = Json.parseToJsonElement(frame.copyOfRange(SignedFrame.STATEMENT_OFFSET, frame.size).decodeToString()).jsonObject

        fun JsonObject.text(name: String): String = this[name]!!.jsonPrimitive.content
    }
}

/**
 * A listener in front of [s] that passes every request of a run on unchanged and counts the requests to the step's route
 * ([steps]). [onStep], when set, answers those itself: it gets the request's body and a call that passes it on to the
 * real server (the server's status and body), and gives the status and body to answer.
 */
internal class StepProxy(private val s: TestServer) : AutoCloseable {
    @Volatile var onStep: ((ByteArray, () -> Pair<Int, ByteArray>) -> Pair<Int, ByteArray>)? = null
    val steps = AtomicInteger()
    private val http = HttpClient.newHttpClient()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 50).apply {
        createContext("/") { ex ->
            try {
                val sent = ex.requestBody.readBytes()
                val req = HttpRequest.newBuilder(URI.create(s.origin + ex.requestURI.toString())).method(ex.requestMethod, HttpRequest.BodyPublishers.ofByteArray(sent))
                for ((k, vs) in ex.requestHeaders) if (k.lowercase() !in RESTRICTED) vs.forEach { req.header(k, it) }
                val passOn = { http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray()).let { it.statusCode() to it.body() } }
                val isStep = ex.requestMethod == AccountIdentityStepSeam.METHOD && ex.requestURI.rawPath == AccountIdentityStepSeam.PATH
                if (isStep) steps.incrementAndGet()
                val own = if (isStep) onStep else null
                if (own != null) {
                    val (status, bytes) = own(sent, passOn)
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                    if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
                } else {
                    val r = http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray())
                    for ((k, vs) in r.headers().map()) if (k.lowercase() !in RESTRICTED && k != ":status") vs.forEach { ex.responseHeaders.add(k, it) }
                    val bytes = r.body()
                    ex.sendResponseHeaders(r.statusCode(), if (bytes.isEmpty()) -1 else bytes.size.toLong())
                    if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
                }
            } finally {
                ex.close()
            }
        }
        start()
    }
    val address = "http://127.0.0.1:${server.address.port}"

    override fun close() = server.stop(0)

    private companion object {
        val RESTRICTED = setOf("host", "content-length", "connection", "transfer-encoding", "upgrade", "expect", "keep-alive")
    }
}
