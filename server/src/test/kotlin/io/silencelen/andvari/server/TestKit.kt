package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import com.goterl.lazysodium.LazySodiumJava
import com.goterl.lazysodium.SodiumJava
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.Keys
import io.silencelen.andvari.core.crypto.MemberRecovery
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files

/** Shared fixtures for the server tests. Nothing here is used by production code. */
object TestKit {
    val crypto = createCryptoProvider()

    /** A fresh recovery request's `rKem` (spec 03 section 18.1): a real ML-KEM-768 encapsulation key, unpadded base64url. */
    fun rKem(): String = Bytes.toB64(io.silencelen.andvari.core.crypto.MlKem768.keypairFromSeed(crypto, crypto.randomBytes(64)).publicKey)

    /** Fast Argon2 parameters for test accounts (the floor is off in [config]). */
    val FAST_KDF = KdfParams(ops = 1, memBytes = 8 * 1024 * 1024)

    /** The canonical origin of every test server's [config]. */
    const val ORIGIN = "http://127.0.0.1:8080"

    fun tempDir(prefix: String = "andvari-l3"): File = Files.createTempDirectory(prefix).toFile().also { it.deleteOnExit() }

    /**
     * The ML-KEM-768 half of a test server's recovery key when a test names only the X25519 half ([config]'s
     * `recoveryKey`): one fixed key, so such a server is configured as the two-part key requires (spec 04 §1).
     */
    val DEFAULT_RECOVERY_KEM: ByteArray by lazy {
        io.silencelen.andvari.core.crypto.MlKem768.keypairFromSeed(crypto, ByteArray(64) { 5 }).publicKey
    }

    /** The recovery fingerprint over both keys (core's, spec 04 §1) of [pub] and [kem]: what `andvari setup` writes. */
    fun recoveryFp(pub: ByteArray, kem: ByteArray = DEFAULT_RECOVERY_KEM): String =
        io.silencelen.andvari.core.crypto.Escrow.recoveryFingerprint(crypto, pub, kem)

    /** The hex SHA-256 of [DEFAULT_RECOVERY_KEM]: a rotation's `fromKem` when the outgoing key is a test server's. */
    val DEFAULT_RECOVERY_KEM_HASH: String by lazy { sha256Hex(DEFAULT_RECOVERY_KEM) }

    /**
     * A canonical v3 recovery-rotation statement (spec 04 §5), the only form a rotation is signed in:
     * [fromKem] is the hex SHA-256 of the OUTGOING key's ML-KEM half, `fromPqSig` is `none`.
     */
    fun rotationStatement(instanceId: String, fromFp: String, toFp: String, fromKem: String = DEFAULT_RECOVERY_KEM_HASH, issuedAt: Long = 1_800_000_000_000): String =
        "{\"v\":3,\"purpose\":\"recovery-rotation\",\"instanceId\":\"$instanceId\",\"fromFp\":\"$fromFp\",\"fromKem\":\"$fromKem\"," +
            "\"fromPqSig\":\"none\",\"toFp\":\"$toFp\",\"issuedAt\":$issuedAt}"

    fun config(
        dir: File = tempDir(),
        kind: String = "private",
        mode: String = "links",
        recoveryKey: ByteArray? = null,
        recoveryKem: ByteArray? = null,
        totpRequired: Boolean = false,
        requireAgeConfirm: Boolean = false,
        signupCap: Long = 200,
        powBits: Int = 0,
        blocklist: Set<String> = emptySet(),
        registerLinks: String? = null,
        signupDailyMax: Long = 25,
        itemMaxBytes: Long = 2L * 1024 * 1024,
        uploadMaxConcurrentPerUser: Int = 4,
        downloadsDir: String? = null,
        webDir: String? = null,
        minKdfOps: Long = 0,
        minKdfMemBytes: Long = 0,
    ): Config = Config(
        minKdfOps = minKdfOps,
        minKdfMemBytes = minKdfMemBytes,
        webDir = webDir,
        itemMaxBytes = itemMaxBytes,
        uploadMaxConcurrentPerUser = uploadMaxConcurrentPerUser,
        downloadsDir = downloadsDir,
        dbPath = File(dir, "andvari.db").path,
        blobDir = File(dir, "blobs").path,
        canonicalOrigin = ORIGIN,
        instanceKind = kind,
        recoveryPublicKey = recoveryKey ?: ByteArray(0),
        recoveryFingerprint = recoveryKey?.let { io.silencelen.andvari.core.crypto.Escrow.recoveryFingerprintOrNull(crypto, it, recoveryKem ?: DEFAULT_RECOVERY_KEM) ?: sha256Hex(it) } ?: "",
        recoveryKem = recoveryKey?.let { recoveryKem ?: DEFAULT_RECOVERY_KEM } ?: ByteArray(0),
        enumSecret = ByteArray(32) { 7 },
        signupSecret = ByteArray(32) { 9 },
        signupMode = mode,
        signupCap = signupCap,
        signupDailyMax = signupDailyMax,
        signupPowBits = powBits,
        signupBlocklist = blocklist,
        requireAgeConfirm = requireAgeConfirm,
        registerLinks = registerLinks,
        totpRequired = totpRequired,
        testMode = true,
        mailSinkDir = File(dir, "mail").path,
    )

    /**
     * A server for one test. Unless [policyKdf] is null, a policy is stored whose hashing cost is [FAST_KDF] (when none is
     * stored yet), so that the test accounts' fast cost meets the cost the server serves: a new wrap is held to that cost
     * on each figure ([PolicyStore.requireWrapKdf]). The server never runs the hash, so the figures only label the wrap.
     */
    fun services(
        config: Config = config(), clock: Clock = MutableClock(), trust: TrustVerifiers = CoreTrust(), policyKdf: KdfParams? = FAST_KDF,
        serverVersion: String = SERVER_VERSION,
    ): Services =
        Services(config, clock, Db(config.dbPath, durable = false), trust, serverVersion = serverVersion).also { s ->
            ProofKit.track(s)
            s.backgroundWorkers = false
            if (policyKdf != null) s.db.tx { c ->
                if (c.queryOne("SELECT 1 FROM policies WHERE id=1") { 1 } == null) s.policy.storeOn(c, s.policy.defaults().copy(kdfParams = policyKdf))
            }
        }

    /** A well-formed device-link `nKem`: unpadded base64url of a real ML-KEM-768 key from a fixed seed. */
    val nKem: String by lazy {
        val ek = io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(crypto, ByteArray(32) { (0x4b + it).toByte() }).let { it.privateKey.fill(0); it.publicKey }
        Bytes.toB64(ek)
    }

    /** An Ed25519 identity whose X25519 image is the account's `identityPub` (spec 01 §5). */
    class Identity(seed: ByteArray = crypto.randomBytes(32)) {
        private val kemSeed = seed.copyOf()

        /** The genesis `kemKey`: hex of SHA-256 of the ML-KEM key the same seed derives (spec 01 §5.4). */
        val kemKey: String by lazy {
            val ek = io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(crypto, kemSeed.copyOf()).let { it.privateKey.fill(0); it.publicKey }
            Bytes.toHexLower(crypto.sha256(ek))
        }
        val sign = crypto.signKeypairFromSeed(seed)
        val edPub: ByteArray get() = sign.publicKey
        val curvePub: ByteArray = crypto.ed25519PkToCurve25519(sign.publicKey)
        val identityPubB64: String = Bytes.toB64(curvePub)

        /** A v2 signed-statement frame (spec 01 §5.1) over [statement]. */
        fun frame(purpose: Int, statement: String): ByteArray {
            val header = byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte())
            val st = statement.encodeToByteArray()
            val m = "andvari/v2|signed-statement".encodeToByteArray() + byteArrayOf(0) + header + sign.publicKey + st
            val sig = crypto.signDetached(sign.privateKey, m)
            return header + sign.publicKey + sig + st
        }
    }

    /** A seeded account: its id, email, auth key and identity. */
    class Account(val userId: String, val email: String, val authKey: String, val identity: Identity, val personalVaultId: String)

    /** Insert an account straight into the database (the register route lands in slice 2). */
    fun seedAccount(s: Services, email: String, role: String = "member", identity: Identity = Identity()): Account {
        val userId = uuid()
        val authKey = Bytes.toB64(crypto.randomBytes(32))
        val pv = uuid()
        s.db.tx { c ->
            // A real genesis frame signed by the identity: the card checks compare against its signer key (spec 03 §17.2).
            val genesis = Bytes.toB64(
                identity.frame(
                    5,
                    "{\"v\":3,\"purpose\":\"account-genesis\",\"userId\":\"$userId\",\"identityKey\":\"${identity.identityPubB64}\"," +
                        "\"kemKey\":\"${identity.kemKey}\",\"pqSig\":\"none\"," +
                        "\"instanceId\":\"${s.instance.instanceId(c)}\",\"personalVaultId\":\"$pv\",\"createdAt\":1800000000000}",
                ),
            )
            c.exec(
                """INSERT INTO users(userId,email,displayName,kdfSalt,kdfParams,verifier,wrappedUvk,identityPub,encryptedIdentitySeed,genesis,personalVaultId,role,createdAt,registeredVia)
                   VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                userId, email, "Test", Bytes.toB64(ByteArray(16)), encodeParams(FAST_KDF), ServerCrypto.hashVerifier(authKey),
                "AAAA", identity.identityPubB64, "AAAA", genesis, pv, role, s.clock.now(), if (role == "operator") "setup" else "enrol",
            )
        }
        ProofKit.knowKey(authKey, s, userId)
        return Account(userId, email, authKey, identity, pv)
    }

    /** Mint a session for [a] on a fresh device, as a native client unless [platform] says otherwise. */
    fun session(s: Services, a: Account, platform: String = "linux"): String = s.db.tx { c ->
        val dev = s.sessions.createDevice(c, a.userId, platform, "test device", "registered", null, "1.0.0")
        s.sessions.issue(c, a.userId, dev, platform, passwordLogin = true).accessToken
    }

    fun cardStatement(
        instanceId: String, seq: Long, prev: String, origin: String, nameB64: String, kind: String,
        operator: String, operatorSignKey: ByteArray, recoveryFp: String, issuedAt: Long,
    ): String =
        "{\"v\":2,\"purpose\":\"instance-card\",\"instanceId\":\"$instanceId\",\"seq\":$seq,\"prev\":\"$prev\",\"origin\":\"$origin\"," +
            "\"name\":\"$nameB64\",\"kind\":\"$kind\",\"operator\":\"$operator\",\"operatorSignKey\":\"${Bytes.toB64(operatorSignKey)}\"," +
            "\"recoveryFp\":\"$recoveryFp\",\"issuedAt\":$issuedAt}"

    val ZERO64 = "0".repeat(64)

    /**
     * The honest acceptance of the operator role (spec 01 section 5.8, purpose 0x0D) by the account [userId] with
     * [identity], for the handover card at ([seq], [prev]), good for a day from the server's clock: base64url of the frame,
     * as `PUT /instance/card` takes it beside the card.
     */
    fun acceptance(s: Services, identity: Identity, userId: String, seq: Long, prev: String): String {
        val now = s.clock.now()
        val instanceId = s.db.read { s.instance.instanceId(it) }
        return Bytes.toB64(
            identity.frame(
                0x0D,
                "{\"v\":3,\"purpose\":\"operator-accept\",\"instanceId\":\"$instanceId\",\"seq\":$seq,\"prev\":\"$prev\"," +
                    "\"operator\":\"$userId\",\"operatorSignKey\":\"${Bytes.toB64(identity.edPub)}\",\"issuedAt\":$now,\"expiresAt\":${now + 86_400_000L}}",
            ),
        )
    }
}

/** One JSON request with the client header. */
suspend fun HttpClient.call(
    method: HttpMethod, path: String, body: String? = null, token: String? = null,
    client: String = "linux/1.0.0", ip: String = randomIp(), extra: HttpRequestBuilder.() -> Unit = {},
): HttpResponse = request(path) {
    this.method = method
    header("X-Andvari-Client", client)
    header("X-Forwarded-For", ip)
    token?.let { header("Authorization", "Bearer $it") }
    if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
    extra()
}

/**
 * The client side of the signed sign-in for the server tests (spec 03 §2.1). A test still names the key it signs in
 * with as the bodies before the signed proofs did: `authKey` in a sign-in body, `currentAuthKey` in the body of a
 * re-authenticated route. [signIn] and [proved] take that field out of the body, derive the sign-in key from it with
 * core's derivation, fetch a nonce from the server, sign the exact bytes they send with core's signer and send the
 * proof in its header. A wrong key in the body therefore signs with a wrong sign-in key and is refused as one.
 *
 * Accounts are made in the legacy form (a seeded account, the register route), so an account whose stored legacy
 * verifier the named key opens is first moved to the signing form under the derived key, as a finished upgrade leaves
 * it. An account already in the signing form, or a key its verifier does not open, is left as it is.
 */
object ProofKit {
    private const val PREFIX = "ed25519:v1:"
    private val sodium = LazySodiumJava(SodiumJava())
    private val live = java.util.Collections.synchronizedList(ArrayList<java.lang.ref.WeakReference<Services>>())

    /** Remembers [s], so a session token names its server without the test passing it along. */
    fun track(s: Services) {
        live += java.lang.ref.WeakReference(s)
    }

    /** The sign-in key a test's [authKey] stands for: core's derivation, with the key's text as the master key. */
    fun keysOf(authKey: String): KeyPairBytes = Keys.authSignKeypair(TestKit.crypto, authKey.encodeToByteArray())

    /** The stored verifier of the signing form for [authKey]. */
    fun verifierOf(authKey: String): String = PREFIX + Bytes.toB64(keysOf(authKey).publicKey)

    /** The key text each public sign-in key [authPubOf] gave stands for, so a body that names only the public key still tells it. */
    private val keyOfPub = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The public sign-in key a body sends for a test's [authKey] (`authPub`, `newAuthPub`): [keysOf]'s public key. */
    fun authPubOf(authKey: String): String = Bytes.toB64(keysOf(authKey).publicKey).also { keyOfPub[it] = authKey }

    /** The test's key text that [authPubOf] turned into [pub], when it did. */
    fun keyOfAuthPub(pub: String): String? = keyOfPub[pub]

    /** The kit's public sign key a body sends for a test's [recoveryAuthKey] (`recoverySignPub`): core's derivation, with the key's text as the kit's secret. */
    fun kitPubOf(recoveryAuthKey: String): String =
        Bytes.toB64(MemberRecovery.signKeypair(TestKit.crypto, recoveryAuthKey.encodeToByteArray()).publicKey)

    private val PUBS = listOf(
        Triple("authKey", "authPub", ::authPubOf),
        Triple("newAuthKey", "newAuthPub", ::authPubOf),
        Triple("recoveryAuthKey", "recoverySignPub", ::kitPubOf),
    )

    /**
     * [body] with each old key the test names in it replaced by its public key, in its place: `authKey` by `authPub`,
     * `newAuthKey` by `newAuthPub`, `recoveryAuthKey` by `recoverySignPub`, derived by [authPubOf] and [kitPubOf]. The
     * old key itself is never sent (the server refuses a body that names one). Where the body already names that public
     * key, the old member is only taken out. Every other byte stays as the test wrote it.
     */
    fun withPubs(body: String): String = PUBS.fold(body) { text, (key, pub, derive) ->
        if (keyIn(text, pub) != null) {
            var t = text
            for (i in 0 until 8) t = if (keyIn(t, key) != null) strip(t, key).second else break
            t
        } else {
            Regex("\"$key\"\\s*:\\s*\"([^\"\\\\]*)\"").replace(text) { m -> "\"$pub\":\"${derive(m.groupValues[1])}\"" }
        }
    }

    /** Moves [userId] to the signing form under [authKey] while its verifier is still the legacy one [authKey] opens. */
    fun adopt(s: Services, userId: String, authKey: String) {
        val v = s.db.read { c -> c.queryOne("SELECT verifier FROM users WHERE userId=?", userId) { it.getString(1) } } ?: return
        if (v.startsWith(PREFIX)) return
        if (!sodium.cryptoPwHashStrVerify(v, authKey)) return
        s.db.tx { it.exec("UPDATE users SET verifier=? WHERE userId=? AND verifier=?", verifierOf(authKey), userId, v) }
    }

    /** [adopt] for the account of [email] on [s], when there is one. */
    fun adoptByEmail(s: Services, email: String, authKey: String) {
        val norm = Grammar.emailNorm(email) ?: return
        s.db.read { c -> c.queryOne("SELECT userId FROM users WHERE email=?", norm) { it.getString(1) } }?.let { adopt(s, it, authKey) }
    }

    /** The server and the userId that hold the session of [token] (sessions that ended included). */
    fun owner(token: String, s: Services? = null): Pair<Services, String> {
        val h = ServerCrypto.hashToken(token)
        val candidates = if (s != null) listOf(s) else synchronized(live) { live.mapNotNull { it.get() } }
        for (x in candidates) {
            val u = runCatching { x.db.read { c -> c.queryOne("SELECT userId FROM sessions WHERE accessHash=?", h) { it.getString(1) } } }.getOrNull()
            if (u != null) return x to u
        }
        error("no server of this test holds that session: pass its Services")
    }

    /**
     * The text of [field] in [body] and [body] without that member (and one comma beside it), every other byte as the
     * test wrote it: a test that sends odd text in another field sends exactly that text.
     */
    fun strip(body: String, field: String): Pair<String, String> {
        val m = keyIn(body, field) ?: error("the body names no $field to sign with: $body")
        val after = body.substring(m.range.last + 1)
        val before = body.substring(0, m.range.first)
        val sent = when {
            after.trimStart().startsWith(",") -> before + after.trimStart().removePrefix(",")
            before.trimEnd().endsWith(",") -> before.trimEnd().removeSuffix(",") + after
            else -> before + after
        }
        return m.groupValues[1] to sent
    }

    /** Where [body] names [field] as a text member. */
    fun keyIn(body: String, field: String): MatchResult? = Regex("\"$field\"\\s*:\\s*\"([^\"\\\\]*)\"").find(body)

    /** The text of the `email` member of a sign-in body, as written. */
    fun emailOf(body: String): String = Regex("\"email\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1) ?: ""

    private val keyHolders = java.util.concurrent.ConcurrentHashMap<String, Pair<java.lang.ref.WeakReference<Services>, String>>()

    /** Remembers that [userId] on [s] signs in with [authKey], so a sign-in that names it needs no server passed. */
    fun knowKey(authKey: String, s: Services, userId: String) {
        keyHolders[authKey] = java.lang.ref.WeakReference(s) to userId
    }

    fun serverOfKey(authKey: String): Services? = keyHolders[authKey]?.first?.get()

    /** The address of the account that [authKey] was made for, as stored. */
    fun emailOfKey(authKey: String): String? {
        val (ref, userId) = keyHolders[authKey] ?: return null
        val s = ref.get() ?: return null
        return s.db.read { c -> c.queryOne("SELECT email FROM users WHERE userId=?", userId) { it.getString(1) } }
    }

    /** The nonce of a prelogin or challenge answer; any refusal gives a nonce the server never issued. */
    suspend fun nonceOf(r: HttpResponse): ByteArray {
        check(r.status.value != 429) { "the nonce request was rate limited: ${r.bodyAsText()}" }
        if (r.status.value != 200) return TestKit.crypto.randomBytes(AuthProof.NONCE_BYTES)
        return Bytes.fromB64(WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["nonce"]!!.jsonPrimitive.content)
    }
}

/**
 * A sign-in (row 10) with a proof: [body] is a sign-in body that names its `authKey` (see [ProofKit]). [s], when given,
 * is the server whose legacy account of that address is moved to the signing form first.
 */
suspend fun HttpClient.signIn(
    body: String, s: Services? = null, client: String = "linux/1.0.0", ip: String = randomIp(), extra: HttpRequestBuilder.() -> Unit = {},
): HttpResponse {
    val (key, sent) = ProofKit.strip(body, "authKey")
    val email = ProofKit.emailOf(sent)
    val srv = s ?: ProofKit.serverOfKey(key)
    if (srv != null) ProofKit.adoptByEmail(srv, email, key)
    val nonce = ProofKit.nonceOf(call(HttpMethod.Post, "/api/v1/auth/prelogin", "{\"email\":\"$email\"}", client = client))
    val origin = srv?.config?.canonicalOrigin ?: TestKit.ORIGIN
    val proof = AuthProof.sign(
        TestKit.crypto, ProofKit.keysOf(key).privateKey, AuthProof.LOGIN, origin, Grammar.emailNorm(email) ?: email, nonce, sent.encodeToByteArray(),
    )
    return call(HttpMethod.Post, "/api/v1/auth/login", sent, client = client, ip = ip) {
        header(AuthProof.HEADER, proof)
        extra()
    }
}

/**
 * A device-link pickup (row 66) with a proof: [body] names the `authKey` of the account the link was made for (see
 * [ProofKit]). The purpose is `device-link-pickup|<linkId>` of [path], the subject that account's address. A body that
 * names no key is sent as it stands.
 */
suspend fun HttpClient.pickUp(
    method: HttpMethod, path: String, body: String?, token: String? = null,
    client: String = "linux/1.0.0", ip: String = randomIp(), extra: HttpRequestBuilder.() -> Unit = {},
): HttpResponse {
    if (body == null || ProofKit.keyIn(body, "authKey") == null) return call(method, path, body, token, client, ip, extra)
    val (key, sent) = ProofKit.strip(body, "authKey")
    val srv = ProofKit.serverOfKey(key)
    val email = ProofKit.emailOfKey(key) ?: ""
    if (srv != null) ProofKit.adoptByEmail(srv, email, key)
    val purpose = AuthProof.pickupPurpose(path.substringBefore('?').removeSuffix("/pickup").substringAfterLast('/'))
    val nonce = ProofKit.nonceOf(call(HttpMethod.Post, "/api/v1/auth/prelogin", "{\"email\":\"$email\",\"purpose\":\"$purpose\"}", client = client))
    val proof = AuthProof.sign(
        TestKit.crypto, ProofKit.keysOf(key).privateKey, purpose, srv?.config?.canonicalOrigin ?: TestKit.ORIGIN, email, nonce, sent.encodeToByteArray(),
    )
    return call(method, path, sent, token, client, ip) {
        header(AuthProof.HEADER, proof)
        extra()
    }
}

/**
 * A request to a re-authenticated route with a proof: [body] names its `currentAuthKey` (see [ProofKit]). The nonce
 * comes from row 94 on [token]'s session, for this route's purpose; the subject is that session's account.
 */
suspend fun HttpClient.proved(
    method: HttpMethod, path: String, body: String? = null, token: String? = null,
    client: String = "linux/1.0.0", ip: String = randomIp(), s: Services? = null, extra: HttpRequestBuilder.() -> Unit = {},
): HttpResponse {
    // No session or no key named: sent as it stands, with no proof, as a client without the key would send it.
    if (token == null || body == null || ProofKit.keyIn(body, "currentAuthKey") == null) return call(method, path, body, token, client, ip, extra)
    // A token no server of the test issued: sent as it stands, since no session can fetch a nonce for it.
    val (srv, userId) = runCatching { ProofKit.owner(token, s) }.getOrNull() ?: return call(method, path, body, token, client, ip, extra)
    val (key, sent) = ProofKit.strip(body, "currentAuthKey")
    ProofKit.adopt(srv, userId, key)
    val purpose = AuthProof.reauthPurpose(method.value, path.substringBefore('?'))
    val nonce = ProofKit.nonceOf(call(HttpMethod.Post, "/api/v1/account/challenge", "{\"purpose\":${JsonPrimitive(purpose)}}", token, client))
    val proof = AuthProof.sign(TestKit.crypto, ProofKit.keysOf(key).privateKey, purpose, srv.config.canonicalOrigin, userId, nonce, sent.encodeToByteArray())
    val r = call(method, path, sent, token, client, ip) {
        header(AuthProof.HEADER, proof)
        extra()
    }
    // A key this request set (a password change) is then known for a later sign-in with it.
    if (r.status.value == 200) {
        ProofKit.keyIn(sent, "newAuthPub")?.let { ProofKit.keyOfAuthPub(it.groupValues[1]) }?.let { ProofKit.knowKey(it, srv, userId) }
    }
    return r
}

/** The kit's sign key a test's kit key text stands for (the same derivation as [ProofKit.kitPubOf]). */
fun kitKeysOf(kitText: String): KeyPairBytes = MemberRecovery.signKeypair(TestKit.crypto, kitText.encodeToByteArray())

/** Each kit ticket a signed verify was given: the kit key text it was taken with and the address it names. */
private val kitTickets = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()

private const val KIT_VERIFY_PATH = "/api/v1/recovery/self/verify"
private const val KIT_COMMIT_PATH = "/api/v1/recovery/self/commit"

/**
 * The kit's two phases (rows 32 and 33) with the kit's proof (spec 03 §12). A verify body names the test's kit key as
 * `recoveryAuthKey` (the text [ProofKit.kitPubOf] derives the kit's sign key from): that member is taken out, a
 * `recovery-verify` nonce is fetched from prelogin, and the proof signs the exact bytes sent. The ticket of a 200 is
 * remembered with its kit key, so a commit body that names that `recoveryTicket` is signed by the same kit key over the
 * ticket's own 32 bytes (purpose `recovery-commit`). Anything else is sent as it stands, with no proof.
 */
suspend fun HttpClient.kitProved(
    method: HttpMethod, path: String, body: String?, token: String? = null,
    client: String = "linux/1.0.0", ip: String = randomIp(), s: Services? = null, extra: HttpRequestBuilder.() -> Unit = {},
): HttpResponse {
    val origin = s?.config?.canonicalOrigin ?: TestKit.ORIGIN
    if (body != null && path == KIT_VERIFY_PATH && ProofKit.keyIn(body, "recoveryAuthKey") != null) {
        val (kitText, sent) = ProofKit.strip(body, "recoveryAuthKey")
        val email = ProofKit.emailOf(sent)
        val subject = Grammar.emailNorm(email) ?: email
        val purposeBody = "{\"email\":\"$email\",\"purpose\":\"${AuthProof.RECOVERY_VERIFY}\"}"
        val nonce = ProofKit.nonceOf(call(HttpMethod.Post, "/api/v1/auth/prelogin", purposeBody, client = client))
        val proof = AuthProof.sign(TestKit.crypto, kitKeysOf(kitText).privateKey, AuthProof.RECOVERY_VERIFY, origin, subject, nonce, sent.encodeToByteArray())
        val r = call(method, path, sent, token, client, ip) {
            header(AuthProof.HEADER, proof)
            extra()
        }
        if (r.status.value == 200) {
            val ticket = WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["recoveryTicket"]!!.jsonPrimitive.content
            kitTickets[ticket] = kitText to subject
        }
        return r
    }
    val ticket = if (body != null && path == KIT_COMMIT_PATH) ProofKit.keyIn(body, "recoveryTicket")?.groupValues?.get(1) else null
    val held = ticket?.let { kitTickets[it] } ?: return call(method, path, body, token, client, ip, extra)
    val (kitText, subject) = held
    val proof = AuthProof.sign(
        TestKit.crypto, kitKeysOf(kitText).privateKey, AuthProof.RECOVERY_COMMIT, origin, subject, Bytes.fromB64(ticket), body!!.encodeToByteArray(),
    )
    return call(method, path, body, token, client, ip) {
        header(AuthProof.HEADER, proof)
        extra()
    }
}

/** A fresh client address per request, so per-IP buckets do not couple unrelated test steps. */
fun randomIp(): String = "10.${(0..255).random()}.${(0..255).random()}.${(1..254).random()}"

suspend fun HttpResponse.errorCode(): String? =
    runCatching { WireJson.json.parseToJsonElement(bodyAsText()).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
