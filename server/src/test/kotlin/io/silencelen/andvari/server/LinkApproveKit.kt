package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The spec's numbers and names these tests rely on (spec 03 §0.1, §2.1, §8, §16). Not alignment points: a change
 * here is a change of the specification and needs a written security review.
 */
object LinkApproveSpec {
    const val CHALLENGE = "/api/v1/account/challenge" // row 94
    const val DEVICE_LINKS = "/api/v1/device-links" // row 59

    /** Row 28, the reference † route: its answers are what every † route answers. */
    const val REQUIRE_LINK = "/api/v1/account/require-link"
    const val REQUIRE_LINK_BODY = "{\"enabled\":false}"
    val REQUIRE_LINK_PURPOSE: String get() = reauthPurpose("PUT", REQUIRE_LINK)

    /** A row-94 nonce lives 120 seconds. */
    const val NONCE_LIFE_MS = 120_000L

    /** Each later state of a device link times out 5 minutes after it began (§16.2). */
    const val LINK_STATE_MS = 5 * 60_000L

    /** Wrong proofs a device gets before the proofs' back-off refuses (the sign-in's threshold, §8). */
    const val FREE_WRONG_PROOFS = 5

    fun reauthPurpose(method: String, path: String) = "reauth|$method|$path"
    fun linkPath(linkId: String) = "$DEVICE_LINKS/$linkId"
    fun approvePath(linkId: String) = "${linkPath(linkId)}/approve"
    fun approvePurpose(linkId: String) = reauthPurpose("POST", approvePath(linkId))
}

/**
 * Beds and readers for the approval tests. Every signature is made with core's signer ([AuthProof.sign]), as the
 * shared test client makes it. Nothing here names a new API; the few names the change may move are in [LinkApproveSeam].
 */
object LinkApproveKit {
    private val post = HttpMethod.Post
    private val get = HttpMethod.Get

    fun b32(): String = Bytes.toB64(TestKit.crypto.randomBytes(32))
    fun id16(): String = Bytes.toB64(TestKit.crypto.randomBytes(16))

    /** A sign-in key that belongs to no account. */
    fun strangerKeys(): KeyPairBytes = TestKit.crypto.signKeypairFromSeed(TestKit.crypto.randomBytes(32))

    /** The sign-in key [me]'s test password stands for (the key its stored verifier names). */
    fun keysOf(me: Me): KeyPairBytes = ProofKit.keysOf(me.authKey)

    /** A member enrolled through an enrol link, its verifier in the signing form under [keysOf]. */
    suspend fun member(c: HttpClient, s: Services, email: String): Me =
        Flow.member(c, s, email).also { ProofKit.adopt(s, it.userId, it.authKey) }

    /** A device link of the account of [token]'s session, made on that session's device. */
    class Link(val id: String, val linkProof: String, val body: String) {
        val path: String get() = LinkApproveSpec.approvePath(id)
        val purpose: String get() = LinkApproveSpec.approvePurpose(id)
    }

    /**
     * A device link created on [token]'s session and walked to `revealed` (or only to `claimed` when [reveal] is false):
     * created, claimed by a new device, E's nonce, N's reveal. [Link.body] is an approval body for it.
     */
    suspend fun link(c: HttpClient, s: Services, clock: MutableClock, token: String, reveal: Boolean = true): Link {
        val linkId = id16()
        val base = LinkApproveSpec.linkPath(linkId)
        s.limiter.clear()
        val created = c.call(post, LinkApproveSpec.DEVICE_LINKS, "{\"linkId\":\"$linkId\",\"expiresAt\":${clock.now() + 3_600_000}}", token)
        assertEquals(201, created.status.value, created.bodyAsText())
        val linkProof = b32()
        val claim = "{\"nPub\":\"${b32()}\",\"nKem\":\"${TestKit.nKem}\",\"name\":\"${Grammar.nameOf("Pixel 9")!!}\",\"platform\":\"android\",\"commitN\":\"${"c".repeat(64)}\",\"mac\":\"${b32()}\"}"
        assertEquals(200, c.call(post, "$base/claim", claim).status.value, "claim")
        assertEquals(200, c.call(post, "$base/nonce", "{\"nonceE\":\"${b32()}\",\"proofHash\":\"${sha256Hex(linkProof)}\"}", token).status.value, "nonce")
        if (reveal) assertEquals(200, c.call(post, "$base/reveal", "{\"nonceN\":\"${b32()}\",\"proof\":\"$linkProof\"}").status.value, "reveal")
        return Link(linkId, linkProof, LinkApproveSeam.approveBody("QUFBQUFB", "SU5ORVJJ", b32()))
    }

    /** A row-94 nonce for [purpose] on [token]'s session. Only the rate buckets are emptied first, never a back-off. */
    suspend fun nonce(c: HttpClient, s: Services, token: String, purpose: String): ByteArray {
        s.limiter.clear()
        val r = c.call(post, LinkApproveSpec.CHALLENGE, "{\"purpose\":${JsonPrimitive(purpose)}}", token)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 94 for $purpose: $text")
        return Bytes.fromB64(WireJson.json.parseToJsonElement(text).jsonObject["nonce"]!!.jsonPrimitive.content)
    }

    /** `X-Andvari-Proof` by [keys] over M of spec 03 §2.1: [purpose], [origin], [subject], [nonce] and [body]'s exact bytes. */
    fun sign(keys: KeyPairBytes, purpose: String, origin: String, subject: String, nonce: ByteArray, body: String?): String =
        AuthProof.sign(TestKit.crypto, keys.privateKey, purpose, origin, subject, nonce, body?.encodeToByteArray() ?: ByteArray(0))

    /** One request with [proof] in its header (none when null). Only the rate buckets are emptied first. */
    suspend fun send(c: HttpClient, s: Services, method: HttpMethod, path: String, body: String?, token: String, proof: String?): HttpResponse {
        s.limiter.clear()
        return SigninKit.send(c, method, path, body, proof, token)
    }

    /** [link]'s approval on [token]'s session with [proof] (none when null) and [body]. */
    suspend fun approveWith(c: HttpClient, s: Services, link: Link, token: String, proof: String?, body: String? = link.body): HttpResponse =
        send(c, s, post, link.path, body, token, proof)

    /** The approval as an honest client sends it: a fresh row-94 nonce on [me]'s session, then [me]'s proof over the body. */
    suspend fun approve(c: HttpClient, s: Services, me: Me, link: Link, token: String = me.token): HttpResponse {
        val n = nonce(c, s, token, link.purpose)
        return approveWith(c, s, link, token, sign(keysOf(me), link.purpose, s.config.canonicalOrigin, me.userId, n, link.body))
    }

    /** A proof by a key of no account over a real row-94 nonce of [token]'s session for [purpose]: a wrong password. */
    suspend fun wrongProof(c: HttpClient, s: Services, me: Me, purpose: String, body: String?, token: String = me.token): String =
        sign(strangerKeys(), purpose, s.config.canonicalOrigin, me.userId, nonce(c, s, token, purpose), body)

    /** Row 28 on [me]'s session with no proof: the answer every † route gives a request that carries none. */
    suspend fun reference403Required(c: HttpClient, s: Services, me: Me): SigninKit.Answer =
        SigninKit.answer(send(c, s, HttpMethod.Put, LinkApproveSpec.REQUIRE_LINK, LinkApproveSpec.REQUIRE_LINK_BODY, me.token, null)).also {
            assertEquals(403, it.status, it.body)
            assertTrue("\"reauth_required\"" in it.body, it.body)
        }

    /**
     * Row 28 on [me]'s session with a wrong proof: the answer every † route gives a refused proof. It counts one wrong
     * proof on [me]'s device and writes one row; the caller clears the back-off when it needs a clean start.
     */
    suspend fun reference403Failed(c: HttpClient, s: Services, me: Me): SigninKit.Answer {
        val body = LinkApproveSpec.REQUIRE_LINK_BODY
        val proof = wrongProof(c, s, me, LinkApproveSpec.REQUIRE_LINK_PURPOSE, body)
        return SigninKit.answer(send(c, s, HttpMethod.Put, LinkApproveSpec.REQUIRE_LINK, body, me.token, proof)).also {
            assertEquals(403, it.status, it.body)
            assertTrue("\"reauth_failed\"" in it.body, it.body)
        }
    }

    // ---- readers ----------------------------------------------------------------------------------------------------

    /** What the approval writes into the link's row. */
    data class LinkRow(val state: String, val outer: String?, val inner: String?, val approveMac: String?, val approvedAt: Long?, val approvedBy: String?)

    fun linkRow(s: Services, linkId: String): LinkRow? = s.db.read { c ->
        c.queryOne("SELECT state,\"outer\",\"inner\",approveMac,approvedAt,approvedBy FROM device_links WHERE linkId=?", linkId) { r ->
            LinkRow(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getLong(5).takeIf { !r.wasNull() }, r.getString(6))
        }
    }

    /** The account's rows a refused approval must leave as they were (audit rows apart, see [audit]). */
    data class Trace(val devices: Long, val sessions: Long, val liveSessions: Long, val links: Long, val mails: Int)

    fun trace(s: Services, userId: String): Trace {
        val rows = s.db.read { c ->
            listOf(
                c.count("SELECT COUNT(*) FROM devices WHERE userId=?", userId),
                c.count("SELECT COUNT(*) FROM sessions WHERE userId=?", userId),
                c.count("SELECT COUNT(*) FROM sessions WHERE userId=? AND revokedAt IS NULL", userId),
                c.count("SELECT COUNT(*) FROM device_links WHERE userId=?", userId),
            )
        }
        return Trace(rows[0], rows[1], rows[2], rows[3], Flow.sink(s).size)
    }

    /** The account's audit rows by type. */
    fun audit(s: Services, userId: String): Map<String, Long> = s.db.read { c ->
        c.queryAll("SELECT type, COUNT(*) FROM audit WHERE userId=? GROUP BY type", userId) { r -> r.getString(1) to r.getLong(2) }.toMap()
    }

    /** [after] minus [before], types whose count did not move left out. */
    fun auditDelta(before: Map<String, Long>, after: Map<String, Long>): Map<String, Long> =
        (before.keys + after.keys).associateWith { (after[it] ?: 0L) - (before[it] ?: 0L) }.filterValues { it != 0L }

    /** True while [token]'s session still answers and its device row is not revoked. */
    suspend fun sessionLives(c: HttpClient, s: Services, me: Me, token: String = me.token): Boolean {
        s.limiter.clear()
        val listed = c.call(get, "/api/v1/account/devices", token = token)
        val revoked = s.db.read { db -> db.count("SELECT COUNT(*) FROM devices WHERE deviceId=? AND revokedAt IS NOT NULL", me.deviceId) }
        return listed.status.value == 200 && revoked == 0L
    }

    /** E's own view of [link] (row 60), as its state. */
    suspend fun viewState(c: HttpClient, s: Services, link: Link, token: String): String? {
        s.limiter.clear()
        val r = c.call(get, LinkApproveSpec.linkPath(link.id), token = token)
        if (r.status.value != 200) return null
        return WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["state"]?.jsonPrimitive?.content
    }

    /** The new device's pickup of [link] with [me]'s password: the end of a link the approval let through. */
    suspend fun pickUp(c: HttpClient, s: Services, me: Me, link: Link): HttpResponse {
        s.limiter.clear()
        return c.pickUp(post, "${LinkApproveSpec.linkPath(link.id)}/pickup", "{\"proof\":\"${link.linkProof}\",\"authKey\":\"${me.authKey}\",\"device\":{\"deviceSecret\":\"${b32()}\"}}")
    }

    /** The verifies and Argon2 runs [block] cost the server. */
    suspend fun <T> measured(block: suspend () -> T): Pair<T, SigninKit.Cost> {
        val v0 = LinkApproveSeam.proofVerifies()
        val a0 = LinkApproveSeam.argon2Runs()
        val out = block()
        return out to SigninKit.Cost(LinkApproveSeam.proofVerifies() - v0, LinkApproveSeam.argon2Runs() - a0)
    }
}
