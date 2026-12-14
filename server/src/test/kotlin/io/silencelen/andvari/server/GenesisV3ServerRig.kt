package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.core.model.wire.EscrowUpload
import io.silencelen.andvari.core.model.wire.MemberRecoveryBlock
import io.silencelen.andvari.core.model.wire.NewDevice
import io.silencelen.andvari.core.model.wire.PersonalVaultUpload
import io.silencelen.andvari.core.model.wire.PersonalWrap
import io.silencelen.andvari.core.model.wire.RecoveryChoice
import io.silencelen.andvari.core.model.wire.RegisterAuth
import io.silencelen.andvari.core.model.wire.RegisterRequest
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/*
 * Support for the server's version-3 genesis tests. No placeholder: every name here exists (GenesisV3ServerTestSeam holds
 * the rest). It builds register bodies itself, from the wire types, so that it does not depend on how `Me` (TestClient.kt)
 * makes its genesis, and it writes every genesis statement byte for byte.
 */

/** One seed row of spec/test-vectors/f3.json (Bouncy Castle and Python, not this engine). */
internal class F3SeedRow(val name: String, val seed: ByteArray, val identityPub: ByteArray, val ekSha256: ByteArray, val f3: ByteArray, val shortForm: String)

internal object G3Server {
    val crypto = TestKit.crypto
    const val CREATED = 1_800_000_000_000L

    /** The repository root, from the server module's directory (where its tests run) or from the root itself. */
    val repo: File = listOf(File(".."), File(".")).map { it.canonicalFile }.first { it.resolve("server/src/main").isDirectory && it.resolve("spec").isDirectory }

    fun vector(name: String): String = repo.resolve("spec/test-vectors/$name").readText()

    fun f3Rows(): List<F3SeedRow> {
        val cases = Json.parseToJsonElement(vector("f3.json")).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, cases.size)
        fun hex(o: kotlinx.serialization.json.JsonObject, k: String) = assertNotNull(Bytes.fromHexLower(o[k]!!.jsonPrimitive.content), k)
        return cases.map {
            F3SeedRow(it["name"]!!.jsonPrimitive.content, hex(it, "identitySeed"), hex(it, "identityPub"), hex(it, "ekSha256"), hex(it, "f3"),
                it["shortForm"]!!.jsonPrimitive.content)
        }
    }

    fun q(text: String) = "\"$text\""

    /** Fields in order, each with its raw JSON value text; rendered with no white space. */
    fun render(fields: List<Pair<String, String>>): String = fields.joinToString(",", "{", "}") { "\"${it.first}\":${it.second}" }

    fun v3Fields(userId: String, identityKey: String, kemKey: String, instanceId: String, pv: String, pqSig: String = "none", v: String = "3") = listOf(
        "v" to v, "purpose" to q("account-genesis"), "userId" to q(userId), "identityKey" to q(identityKey), "kemKey" to q(kemKey),
        "pqSig" to q(pqSig), "instanceId" to q(instanceId), "personalVaultId" to q(pv), "createdAt" to CREATED.toString(),
    )

    fun v2Fields(userId: String, identityKey: String, instanceId: String, pv: String, v: String = "2") = listOf(
        "v" to v, "purpose" to q("account-genesis"), "userId" to q(userId), "identityKey" to q(identityKey),
        "instanceId" to q(instanceId), "personalVaultId" to q(pv), "createdAt" to CREATED.toString(),
    )

    fun instanceId(s: Services): String = s.db.read { s.instance.instanceId(it) }

    /** The 32-hex old form, SHA-256(identityPub) cut: what no account ID may be any more. */
    fun oldForm(identityPub: ByteArray): String = sha256Hex(identityPub).take(32)

    /** Rows counted before and after a refused registration: nothing may be stored. */
    fun counts(s: Services): Map<String, Long> = s.db.read { c ->
        listOf("users", "vaults", "grants", "personal_wrap", "devices", "member_recovery", "escrow").associateWith { t -> c.count("SELECT COUNT(*) FROM $t") }
    }
}

/** A would-be account whose identity seed the test holds, so that its ML-KEM key, F3 and account ID are known. */
internal class V3Account(
    val email: String,
    seed: ByteArray = TestKit.crypto.randomBytes(32),
    val userId: String = uuid(),
    val personalVaultId: String = uuid(),
) {
    val seed: ByteArray = seed.copyOf()
    val identity = TestKit.Identity(seed.copyOf())
    val identityPub: ByteArray = TestKit.crypto.boxKeypairFromSeed(seed.copyOf()).let { it.privateKey.fill(0); it.publicKey }
    val identityPubB64: String = Bytes.toB64(identityPub)
    val ek: ByteArray = AccountKem.fromIdentitySeed(TestKit.crypto, seed.copyOf()).let { it.privateKey.fill(0); it.publicKey }
    val ekSha256: ByteArray = TestKit.crypto.sha256(ek)
    val kemKey: String = Bytes.toHexLower(ekSha256)
    val authKey: String = Bytes.toB64(TestKit.crypto.randomBytes(32))
    val deviceSecret: String = Bytes.toB64(TestKit.crypto.randomBytes(32))
    val recoveryAuthKey: String = Bytes.toB64(TestKit.crypto.randomBytes(32))
    var session: SessionResponse? = null
    val token: String get() = session!!.accessToken

    init {
        // The joint key (spec 01 §5): the Ed25519 key's X25519 image is the box key of the same seed.
        assertEquals(identityPubB64, identity.identityPubB64)
    }

    /** The account ID its own devices show: the short form of F3 over the seed's keys with the empty place (core). */
    val clientAccountId: String get() = IdentityF3.shortForm(IdentityF3.ofEmptyPlace(TestKit.crypto, identityPub, ek))

    /** The base64url frame of [statement], signed by [signer] (this account's identity unless another is given). */
    fun genesisOf(statement: String, signer: TestKit.Identity = identity): String = Bytes.toB64(signer.frame(5, statement))

    fun v3Statement(instanceId: String, pqSig: String = "none"): String =
        G3Server.render(G3Server.v3Fields(userId, identityPubB64, kemKey, instanceId, personalVaultId, pqSig))

    fun v3Genesis(instanceId: String): String = genesisOf(v3Statement(instanceId))

    fun v2Genesis(instanceId: String, signer: TestKit.Identity = identity): String =
        genesisOf(G3Server.render(G3Server.v2Fields(userId, identityPubB64, instanceId, personalVaultId)), signer)

    fun registerBody(auth: RegisterAuth, genesisB64: String, posture: String = "private", escrow: EscrowUpload? = null): String = ProofKit.withPubs(
        WireJson.json.encodeToString(
            RegisterRequest.serializer(),
            RegisterRequest(
                auth = auth, email = email, displayName = "Me", userId = userId,
                kdfSalt = Bytes.toB64(ByteArray(16) { 3 }), kdfParams = TestKit.FAST_KDF, authKey = authKey,
                wrappedUvk = "AAAAAAAAAAAAAAAA", identityPub = identityPubB64, encryptedIdentitySeed = "AAAAAAAAAAAAAAAA",
                genesis = genesisB64,
                personalVault = PersonalVaultUpload(personalVaultId, "AAAAAAAAAAAAAAAA", "AAAAAAAAAAAAAAAA"),
                personalWrap = PersonalWrap(personalVaultId, "AAAAAAAAAAAAAAAA"),
                memberRecovery = MemberRecoveryBlock("AAAAAAAAAAAAAAAA", recoveryAuthKey), recovery = RecoveryChoice(posture, escrow),
                ageConfirmed = true, device = NewDevice("linux", "my laptop", deviceSecret),
            ),
        ),
    )

    fun loginBody(): String =
        """{"email":"$email","authKey":"$authKey","device":{"platform":"linux","name":"other laptop","deviceSecret":"${Bytes.toB64(TestKit.crypto.randomBytes(32))}"}}"""
}

internal object G3Flow {
    suspend fun register(c: HttpClient, body: String): HttpResponse = c.call(HttpMethod.Post, "/api/v1/auth/register", body)

    /** Register [a] with its honest version-3 genesis through [auth]; the response must be 200. */
    suspend fun registered(c: HttpClient, s: Services, a: V3Account, auth: RegisterAuth, posture: String = "private", escrow: EscrowUpload? = null): V3Account {
        ProofKit.knowKey(a.authKey, s, a.userId)
        val r =register(c, a.registerBody(auth, a.v3Genesis(G3Server.instanceId(s)), posture, escrow))
        assertEquals(200, r.status.value, r.bodyAsText())
        a.session = WireJson.json.decodeFromString(SessionResponse.serializer(), r.bodyAsText())
        return a
    }

    /** The card frame of [seq] signed by [op], naming [op] as the operator with its own Ed25519 key. */
    fun card(s: Services, op: V3Account, seq: Long, prev: String): ByteArray {
        val setup = s.db.read { s.instance.setupOn(it)!! }
        return op.identity.frame(
            4,
            TestKit.cardStatement(setup.instanceId, seq, prev, s.config.canonicalOrigin, setup.name, s.config.instanceKind, op.userId, op.identity.edPub,
                s.config.recoveryFpOrNone, CREATED_CARD + seq),
        )
    }

    private const val CREATED_CARD = 1_800_000_000_000L

    suspend fun putCard(c: HttpClient, op: V3Account, frame: ByteArray): HttpResponse =
        c.proved(HttpMethod.Put, "/api/v1/instance/card", """{"card":"${Bytes.toB64(frame)}","currentAuthKey":"${op.authKey}"}""", op.token)

    /** The stored hash of card [seq]. */
    fun cardHash(s: Services, seq: Long): String = s.db.read { db -> db.queryOne("SELECT hash FROM instance_cards WHERE seq=?", seq) { it.getString(1) }!! }

    /** The operator registered through the setup link with its version-3 genesis, and card 0 signed: the instance is ready. */
    suspend fun setup(c: HttpClient, s: Services, op: V3Account = V3Account("operator@example.com")): V3Account {
        registered(c, s, op, Flow.setupAuth(s))
        val r = putCard(c, op, card(s, op, 0, TestKit.ZERO64))
        assertEquals(200, r.status.value, r.bodyAsText())
        return op
    }

    /** A member enrolled through a host enrol link with its version-3 genesis. */
    suspend fun member(c: HttpClient, s: Services, a: V3Account, posture: String = "private", escrow: EscrowUpload? = null): V3Account =
        registered(c, s, a, Flow.enrolAuth(s), posture, escrow)

    /** Replace [a]'s stored genesis with [genesisB64], as a database a development build made would hold it. */
    fun storeGenesis(s: Services, a: V3Account, genesisB64: String) {
        assertEquals(1, s.db.tx { it.exec("UPDATE users SET genesis=? WHERE userId=?", genesisB64, a.userId) })
    }

    fun storedGenesis(s: Services, a: V3Account): String? =
        s.db.read { db -> db.queryOne("SELECT genesis FROM users WHERE userId=?", a.userId) { it.getString(1) } }

    /** The mails in the sink to [to] of [template], oldest first. */
    fun mails(s: Services, template: String, to: String): List<String> = Flow.sink(s).filter { it.first == template && it.second == to }.map { it.third }

    /** The value of the "Your account ID:" line of a mail, or null when it has none. */
    fun accountIdLine(text: String): String? = Regex("(?m)^Your account ID: (.*)$").find(text)?.groupValues?.get(1)?.trim()
}
