package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals

/*
 * Support for the server's identity step tests. No placeholder: every name here exists today (OperatorStepSeam holds the
 * rest). Every statement is written here byte for byte, never through product code, so a frame a test sends is exactly
 * the bytes it wrote.
 */

/** A statement's fields in their order, each with its value as raw JSON text (a string with its quotes, a number bare). */
class StepFields(val list: List<Pair<String, String>>) {
    fun render(): String = list.joinToString(",", "{", "}") { "\"${it.first}\":${it.second}" }

    fun with(name: String, raw: String): StepFields {
        require(list.any { it.first == name })
        return StepFields(list.map { if (it.first == name) name to raw else it })
    }

    fun without(name: String): StepFields {
        require(list.any { it.first == name })
        return StepFields(list.filter { it.first != name })
    }

    /** [name] taken out and put back right after [after]. */
    fun moved(name: String, after: String): StepFields {
        val f = list.first { it.first == name }
        val rest = list.filter { it.first != name }
        val at = rest.indexOfFirst { it.first == after }
        require(at >= 0)
        return StepFields(rest.subList(0, at + 1) + f + rest.subList(at + 1, rest.size))
    }
}

/** An account whose identity seed the test holds, so that its ML-KEM key and its account ID are known. */
class StepPerson(email: String, seed: ByteArray = TestKit.crypto.randomBytes(32)) {
    val identity = TestKit.Identity(seed.copyOf())
    val me = Me(email, identity = identity)
    val ek: ByteArray = AccountKem.fromIdentitySeed(TestKit.crypto, seed.copyOf()).let { it.privateKey.fill(0); it.publicKey }

    /** `hexLower(SHA-256(ek))`, what a step names as `kemKey`. */
    val kemKey: String = Bytes.toHexLower(TestKit.crypto.sha256(ek))

    /** The short form of the fingerprint over both keys with the empty place: the account ID its devices show. */
    val accountId: String get() = IdentityF3.shortForm(IdentityF3.ofEmptyPlace(TestKit.crypto, identity.curvePub, ek))

    init {
        seed.fill(0)
        assertEquals(identity.kemKey, kemKey, "the test kit's identity and this account derive the same ML-KEM key")
    }
}

class OperatorStepWorld(val s: Services, val clock: MutableClock, val c: HttpClient) {
    val instanceId: String get() = s.db.read { s.instance.instanceId(it) }

    /** The operator: registered through the setup link (with a version-3 genesis, as every registration now is), card 0 signed. */
    suspend fun operator(): StepPerson {
        val p = StepPerson("operator@example.com")
        Flow.register(c, s, p.me, Flow.setupAuth(s))
        Flow.finishSetupCardOnly(c, s, p.me)
        return p
    }

    /** A member enrolled through a host enrol link, with a version-3 genesis. */
    suspend fun member(email: String): StepPerson {
        val p = StepPerson(email)
        Flow.register(c, s, p.me, Flow.enrolAuth(s))
        return p
    }

    /** [p]'s honest version-2 genesis frame (spec 01 section 5.1, the template every genesis had before version 3), base64url. */
    fun v2Genesis(p: StepPerson): String = Bytes.toB64(
        p.identity.frame(
            GENESIS_PURPOSE,
            StepFields(
                listOf(
                    "v" to "2", "purpose" to q("account-genesis"), "userId" to q(p.me.userId), "identityKey" to q(p.identity.identityPubB64),
                    "instanceId" to q(instanceId), "personalVaultId" to q(p.me.personalVaultId), "createdAt" to CREATED.toString(),
                ),
            ).render(),
        ),
    )

    /** Replace [p]'s stored genesis with [genesisB64], as the database of an instance set up before version 3 holds it. */
    fun storeGenesis(p: StepPerson, genesisB64: String) {
        assertEquals(1, s.db.tx { it.exec("UPDATE users SET genesis=? WHERE userId=?", genesisB64, p.me.userId) })
    }

    /** What the `genesis` column holds for [p]. */
    fun storedColumn(p: StepPerson): String = s.db.read { db -> db.queryOne("SELECT genesis FROM users WHERE userId=?", p.me.userId) { it.getString(1) }!! }

    /** `H(frame)`: lowercase hex SHA-256 of the whole frame (spec 01 section 5.1). */
    fun hashOf(frameB64: String): String = sha256Hex(Bytes.fromB64(frameB64))

    /** The identity step's version-3 fields for [p] over the genesis [genesisB64], in the template's order (spec 01 section 5.1). */
    fun stepFields(p: StepPerson, genesisB64: String, issuedAt: Long = ISSUED): StepFields = StepFields(
        listOf(
            "v" to "3", "purpose" to q("identity-step"), "userId" to q(p.me.userId), "identityKey" to q(p.identity.identityPubB64),
            "kemKey" to q(p.kemKey), "pqSig" to q("none"), "genesisHash" to q(hashOf(genesisB64)), "issuedAt" to issuedAt.toString(),
        ),
    )

    /** A frame of [fields] under [purpose], signed by [signer], base64url. */
    fun frame(fields: StepFields, signer: TestKit.Identity, purpose: Int = STEP_PURPOSE): String = Bytes.toB64(signer.frame(purpose, fields.render()))

    /** [p]'s honest step over its stored genesis [genesisB64], signed by its own key. */
    fun honestStep(p: StepPerson, genesisB64: String, issuedAt: Long = ISSUED): String = frame(stepFields(p, genesisB64, issuedAt), p.identity)

    /** [frameB64] with one bit of its signature flipped. */
    fun flipSignature(frameB64: String): String {
        val f = Bytes.fromB64(frameB64)
        f[5 + 32] = (f[5 + 32].toInt() xor 1).toByte()
        return Bytes.toB64(f)
    }

    suspend fun post(p: StepPerson, stepB64: String): HttpResponse = OperatorStepSeam.send(c, p.me, stepB64)

    /** `GET /account/keys` on [p]'s session, parsed. */
    suspend fun keys(p: StepPerson): JsonObject {
        val r = c.call(HttpMethod.Get, "/api/v1/account/keys", token = p.me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject
    }

    /** The account keys of a fresh password sign-in of [p] on a new device, parsed. */
    suspend fun signInKeys(p: StepPerson): JsonObject {
        val r = c.signIn(p.me.loginBody(secret = b32()), s)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["accountKeys"]!!.jsonObject
    }

    /** The step [keys] serve, or null when they serve none (the field absent or null). */
    fun stepIn(keys: JsonObject): String? = keys[OperatorStepSeam.SERVED_FIELD]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    fun genesisIn(keys: JsonObject): String = keys["genesis"]!!.jsonPrimitive.content

    /** Every column of [p]'s users row, by name. */
    fun usersRow(p: StepPerson): Map<String, Any?> = s.db.read { db ->
        db.queryOne("SELECT * FROM users WHERE userId=?", p.me.userId) { rs ->
            val md = rs.metaData
            (1..md.columnCount).associate { md.getColumnName(it) to rs.getObject(it) }
        }!!
    }

    /** The column names of the users table, in order. */
    fun usersColumns(): List<String> = s.db.read { db -> db.queryAll("PRAGMA table_info(users)") { it.getString("name") } }

    /** The server's own account ID for [p] (the short form it puts in mails and the operator's lists), or null. */
    fun serverAccountId(p: StepPerson): String? = s.db.read { db -> accountIdOf(db, p.me.userId) }

    /**
     * Card [seq], naming [operator] with its own Ed25519 key, signed by [by] and put by [by] with a fresh proof: the raw
     * answer. A card that hands the instance over to another account carries that account's own signed acceptance of
     * exactly this card (the test kit's honest acceptance), as the card route takes a handover only with one.
     */
    suspend fun putCard(by: StepPerson, seq: Long, operator: StepPerson): HttpResponse {
        val setup = s.db.read { s.instance.setupOn(it)!! }
        val prev = s.db.read { db -> db.queryOne("SELECT hash FROM instance_cards WHERE seq=?", seq - 1) { it.getString(1) }!! }
        val card = by.identity.frame(
            CARD_PURPOSE,
            TestKit.cardStatement(
                setup.instanceId, seq, prev, s.config.canonicalOrigin, setup.name, s.config.instanceKind, operator.me.userId, operator.identity.edPub,
                s.config.recoveryFpOrNone, 1_800_000_000_000L + seq,
            ),
        )
        val accept = if (operator.me.userId == by.me.userId) "" else ",\"accept\":\"" + TestKit.acceptance(s, operator.identity, operator.me.userId, seq, prev) + "\""
        return c.proved(HttpMethod.Put, "/api/v1/instance/card", """{"card":"${Bytes.toB64(card)}","currentAuthKey":"${by.me.authKey}"$accept}""", by.me.token, s = s)
    }

    companion object {
        const val GENESIS_PURPOSE = 5
        const val CARD_PURPOSE = 4

        /** The identity step's purpose code (spec 01 section 5.1, the purpose table). */
        const val STEP_PURPOSE = 11
        const val ISSUED = 1_800_000_100_000L
        const val CREATED = 1_800_000_000_000L

        fun q(text: String) = "\"$text\""
    }
}

/** One test on a fresh server, not yet set up, on a clock the test holds. */
fun operatorStepTest(body: suspend OperatorStepWorld.() -> Unit) = testApplication {
    val clock = MutableClock(1_800_000_000_000L)
    val s = TestKit.services(clock = clock)
    application { andvariModule(s) }
    OperatorStepWorld(s, clock, client).body()
}
