package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.assertEquals

/*
 * Support for the server's operator acceptance tests. No placeholder: every name here exists today (OperatorAcceptSeam
 * holds the rest). Every card and every acceptance is written here byte for byte and signed at test time with keys the
 * test kit makes from fresh random seeds, never through product code, so a frame a test sends is exactly the bytes it
 * wrote.
 */

/** A statement's fields in their order, each with its value as raw JSON text (a string with its quotes, a number bare). */
class AcceptFields(val list: List<Pair<String, String>>) {
    fun render(): String = list.joinToString(",", "{", "}") { "\"${it.first}\":${it.second}" }

    fun with(name: String, raw: String): AcceptFields {
        require(list.any { it.first == name })
        return AcceptFields(list.map { if (it.first == name) name to raw else it })
    }

    fun without(name: String): AcceptFields {
        require(list.any { it.first == name })
        return AcceptFields(list.filter { it.first != name })
    }

    fun plus(name: String, raw: String): AcceptFields {
        require(list.none { it.first == name })
        return AcceptFields(list + (name to raw))
    }

    /** [name] taken out and put back right after [after]. */
    fun moved(name: String, after: String): AcceptFields {
        val f = list.first { it.first == name }
        val rest = list.filter { it.first != name }
        val at = rest.indexOfFirst { it.first == after }
        require(at >= 0)
        return AcceptFields(rest.subList(0, at + 1) + f + rest.subList(at + 1, rest.size))
    }
}

/** What a refused request must leave as it found it. */
data class AcceptSnapshot(
    val head: Pair<Long, String>?,
    val cards: Long,
    val roles: Map<String, String>,
    val cardAudits: Long,
    val handoverMails: Int,
)

class OperatorAcceptWorld(val s: Services, val clock: MutableClock, val c: HttpClient) {
    val instanceId: String get() = s.db.read { s.instance.instanceId(it) }

    /** The setup name (base64url, as a card carries it). */
    val setupName: String get() = s.db.read { s.instance.setupOn(it)!! }.name

    /** An account seeded straight into the database with a genesis its own identity signed (fresh random seed). */
    fun account(email: String, role: String = "member"): TestKit.Account = TestKit.seedAccount(s, email, role = role)

    /** A fresh session of [a] on a new native device. */
    fun token(a: TestKit.Account): String = TestKit.session(s, a)

    /** The stored chain head as (seq, hash), or null before card 0. */
    fun head(): Pair<Long, String>? = s.db.read { db -> s.instance.head(db)?.let { it.seq to it.hash } }

    fun roleOf(a: TestKit.Account): String =
        s.db.read { db -> db.queryOne("SELECT role FROM users WHERE userId=?", a.userId) { it.getString(1) }!! }

    /** The meta of every `instance_card_update` audit row, oldest first. */
    fun cardAuditMetas(): List<String?> = s.db.read { db ->
        db.queryAll("SELECT meta FROM audit WHERE type=? ORDER BY id", OperatorAcceptSeam.AUDIT_TYPE) { it.getString(1) }
    }

    /** Every `operator_handover` mail in the sink, oldest first, as (to, text). */
    fun handoverMails(): List<Pair<String, String>> =
        Flow.sink(s).filter { it.first == OperatorAcceptSeam.MAIL_TEMPLATE }.map { it.second to it.third }

    fun snapshot(): AcceptSnapshot = AcceptSnapshot(
        head = head(),
        cards = s.db.read { it.count("SELECT COUNT(*) FROM instance_cards") },
        roles = s.db.read { db -> db.queryAll("SELECT userId, role FROM users ORDER BY userId") { it.getString(1) to it.getString(2) }.toMap() },
        cardAudits = s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE type=?", OperatorAcceptSeam.AUDIT_TYPE) },
        handoverMails = handoverMails().size,
    )

    /** Card [seq] after [prev], naming [operator] with [operatorKey], signed by [by]: base64url of the frame. */
    fun card(
        by: TestKit.Account, seq: Long, prev: String, operator: TestKit.Account,
        operatorKey: ByteArray = operator.identity.edPub, nameB64: String = setupName,
    ): String = Bytes.toB64(
        by.identity.frame(
            CARD_PURPOSE,
            TestKit.cardStatement(instanceId, seq, prev, s.config.canonicalOrigin, nameB64, s.config.instanceKind, operator.userId, operatorKey, "none", CARD_ISSUED + seq),
        ),
    )

    /** The card after the stored head, naming [operator], signed by [by]. */
    fun nextCard(by: TestKit.Account, operator: TestKit.Account, nameB64: String = setupName): String {
        val (seq, hash) = head()!!
        return card(by, seq + 1, hash, operator, nameB64 = nameB64)
    }

    /** A name for a rename card: another valid `name` than the setup name. */
    fun otherName(text: String): String = Grammar.nameOf(text)!!

    /**
     * The acceptance's version-3 fields in the template's order (spec 01 section 5.1): [target] accepting the operator
     * role at position ([seq], [prev]) under its own Ed25519 key.
     */
    fun acceptFields(
        target: TestKit.Account, seq: Long, prev: String, issuedAt: Long = clock.ms, expiresAt: Long = issuedAt + DAY_MS,
        instance: String = instanceId,
    ): AcceptFields = AcceptFields(
        listOf(
            "v" to OperatorAcceptSeam.VERSION.toString(), "purpose" to q(OperatorAcceptSeam.LITERAL), "instanceId" to q(instance),
            "seq" to seq.toString(), "prev" to q(prev), "operator" to q(target.userId), "operatorSignKey" to q(Bytes.toB64(target.identity.edPub)),
            "issuedAt" to issuedAt.toString(), "expiresAt" to expiresAt.toString(),
        ),
    )

    /** [target]'s fields at the position after the stored head. */
    fun nextFields(target: TestKit.Account, issuedAt: Long = clock.ms, expiresAt: Long = issuedAt + DAY_MS): AcceptFields {
        val (seq, hash) = head()!!
        return acceptFields(target, seq + 1, hash, issuedAt, expiresAt)
    }

    /** A frame of [fields] under [purpose], signed by [signer], base64url. */
    fun frame(fields: AcceptFields, signer: TestKit.Identity, purpose: Int = OperatorAcceptSeam.PURPOSE): String =
        Bytes.toB64(signer.frame(purpose, fields.render()))

    /** [target]'s honest acceptance of the card after the stored head, signed by its own key. */
    fun honestAccept(target: TestKit.Account, issuedAt: Long = clock.ms, expiresAt: Long = issuedAt + DAY_MS): String =
        frame(nextFields(target, issuedAt, expiresAt), target.identity)

    /** [frameB64] with one bit of its signature flipped. */
    fun flipSignature(frameB64: String): String {
        val f = Bytes.fromB64(frameB64)
        f[5 + 32] = (f[5 + 32].toInt() xor 1).toByte()
        return Bytes.toB64(f)
    }

    /** [frameB64] with its version byte (the fourth magic byte) changed. */
    fun otherMagic(frameB64: String): String {
        val f = Bytes.fromB64(frameB64)
        f[3] = 0x03
        return Bytes.toB64(f)
    }

    /** `PUT /instance/card` by [by] on [token], with [acceptB64] when not null: the raw answer. */
    suspend fun put(by: TestKit.Account, token: String, cardB64: String, acceptB64: String?): HttpResponse {
        s.limiter.clear()
        return OperatorAcceptSeam.send(c, s, token, OperatorAcceptSeam.body(cardB64, by.authKey, acceptB64))
    }

    /** Card 0, naming [op], stored by [op] (no acceptance: card 0 names the caller). */
    suspend fun card0(op: TestKit.Account, token: String) {
        val r = put(op, token, card(op, 0, TestKit.ZERO64, op), null)
        assertEquals(200, r.status.value, "card 0: ${r.bodyAsText()}")
    }

    /** `GET /instance`'s body. */
    suspend fun servedChain(): String {
        val r = c.call(HttpMethod.Get, "/api/v1/instance")
        assertEquals(200, r.status.value, r.bodyAsText())
        return r.bodyAsText()
    }

    companion object {
        const val CARD_PURPOSE = 4
        const val CARD_ISSUED = 1_800_000_000_000L
        const val DAY_MS = 86_400_000L

        fun q(text: String) = "\"$text\""
    }
}

/** One test on a fresh server, not yet set up, on a clock the test holds. */
fun operatorAcceptTest(body: suspend OperatorAcceptWorld.() -> Unit) = testApplication {
    val clock = MutableClock(1_800_000_000_000L)
    val s = TestKit.services(clock = clock)
    application { andvariModule(s) }
    OperatorAcceptWorld(s, clock, client).body()
}
