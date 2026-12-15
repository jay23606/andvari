package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.EscrowUpload
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.AnswerToken
import io.silencelen.andvari.core.trust.AssistedRecovery
import java.io.File
import kotlin.test.assertEquals

/**
 * One text a test plants through a route: a name for the failure messages, and the exact text its column stores. Every
 * column these tests plant into is TEXT and every planted text is unpadded base64url, so its stored bytes are the
 * text's ASCII bytes, in a page of the database file or in a page image of its write-ahead file.
 */
class KeyChangeWalText(val name: String, val text: String)

/** An account of a test, with the sign-in key, the kit key and the account-state count it holds now (each change moves them). */
class KeyChangeWalAccount(val me: Me) {
    var signInKey: String = me.authKey
    var kitKey: String = me.recoveryAuthKey
    var stateSeq: Long = 0
    var lastState: String? = null
}

/** A recovery request opened for an account's address and verified with the code its mail carried. */
class KeyChangeWalRequest(val id: String, val pollSecret: String, val requestKey: String)

/** The cost labels of every new wrap here: the test policy's cost (the instance never runs the hash). */
private const val KDF = """{"v":1,"alg":"argon2id13","ops":1,"memBytes":8388608}"""

/**
 * One instance for one test: set up by its operator with a recovery key, on a clock the test holds, driven through its
 * real routes with the shared test kit's signed requests ([proved], [kitProved]). Nothing here checkpoints the database
 * or opens a connection of its own to it: [found] reads the two live files as the routes left them.
 */
class KeyChangeWalWorld(val s: Services, val clock: MutableClock, val c: HttpClient, val recovery: TestKit.Identity, val op: Me) {
    /**
     * The instance's own recovery fingerprint, which every recovery copy names: the one registration and the posture
     * change check a copy against (over both parts of the recovery key where the key has two).
     */
    val fp: String = s.config.recoveryFingerprint

    /** Fresh random text of [bytes] bytes, as unpadded base64url. */
    fun fresh(bytes: Int = 48): String = Bytes.toB64(TestKit.crypto.randomBytes(bytes))

    /** A wrap of the account key as a client sends one: fresh random text. */
    fun wrap(name: String) = KeyChangeWalText(name, fresh())

    /**
     * Fresh text of a recovery copy of the one size stored for [email]'s address, as unpadded base64url: the hybrid
     * seal's id byte, which the instance reads first, then random bytes, since the instance cannot open a copy.
     */
    fun freshCopy(email: String): String =
        Bytes.toB64(TestKit.crypto.randomBytes(EscrowCopy.sealedBytes(Grammar.emailNorm(email)!!)).also { it[0] = io.silencelen.andvari.core.crypto.HybridSeal.ID.toByte() })

    /** A recovery copy of the one size stored for [a]'s address ([freshCopy]). */
    fun copy(a: KeyChangeWalAccount, name: String) = KeyChangeWalText(name, freshCopy(a.me.email))

    /** A sealed answer of the one size for [a]'s address: random bytes, since the instance cannot open one. */
    fun answer(a: KeyChangeWalAccount, name: String) = KeyChangeWalText(name, fresh(AnswerToken.sealedBytes(Grammar.emailNorm(a.me.email)!!)))

    /** A member enrolled through a host link, in the private posture. */
    suspend fun member(email: String) = KeyChangeWalAccount(Flow.member(c, s, email))

    /** A member that chose operator recovery at registration, with a recovery copy of its own. */
    suspend fun memberWithOperatorRecovery(email: String): KeyChangeWalAccount {
        val me = Me(email)
        Flow.register(c, s, me, Flow.enrolAuth(s), "operator", EscrowUpload(freshCopy(email), fp))
        Flow.sink(s)
        return KeyChangeWalAccount(me)
    }

    /** A new access token on [me]'s device, for a step after the clock has passed the life of the first one. */
    fun tokenOf(me: Me): String = s.db.tx { db -> s.sessions.issue(db, me.userId, me.deviceId, "linux", passwordLogin = true).accessToken }

    /** Asserts that [r] answered 200. */
    suspend fun ok(r: HttpResponse, what: String) = assertEquals(200, r.status.value, "$what: ${r.bodyAsText()}")

    /** `PUT /account/password` by [a]: a fresh sign-in key and salt, and [wrap] as the new password wrap of the account key. */
    suspend fun changePassword(a: KeyChangeWalAccount, wrap: String, token: String = a.me.token): HttpResponse {
        val newKey = fresh(32)
        val body = """{"currentAuthKey":"${a.signInKey}",""" +
            ProofKit.withPubs(""""newAuthKey":"$newKey","newKdfSalt":"${fresh(16)}","newKdfParams":$KDF,"newWrappedUvk":"$wrap"""") + "}"
        val r = c.proved(HttpMethod.Put, "/api/v1/account/password", body, token)
        if (r.status.value == 200) a.signInKey = newKey
        return r
    }

    /** `PUT /recovery/self-setup` by [a]: a fresh kit key, with [wrap] as the kit's wrap of the account key. */
    suspend fun rotateKit(a: KeyChangeWalAccount, wrap: String): HttpResponse {
        val kit = fresh(32)
        val body = ProofKit.withPubs("""{"currentAuthKey":"${a.signInKey}","memberRecovery":{"recoveryWrappedUvk":"$wrap","recoveryAuthKey":"$kit"}}""")
        val r = c.proved(HttpMethod.Put, "/api/v1/recovery/self-setup", body, a.me.token)
        if (r.status.value == 200) a.kitKey = kit
        return r
    }

    /**
     * The kit's two phases for [a], each signed with the kit key [a] holds: the verify, then a commit that sets a fresh
     * sign-in key with [wrap] and a fresh kit with [kitWrap]. Returns the commit's answer.
     */
    suspend fun recoverWithKit(a: KeyChangeWalAccount, wrap: String, kitWrap: String): HttpResponse {
        val v = c.kitProved(HttpMethod.Post, "/api/v1/recovery/self/verify", """{"email":"${a.me.email}","recoveryAuthKey":"${a.kitKey}"}""")
        assertEquals(200, v.status.value, "the kit's verify: ${v.bodyAsText()}")
        val ticket = WireJson.json.decodeFromString(RecoveryVerifyResponse.serializer(), v.bodyAsText()).recoveryTicket
        val newKey = fresh(32)
        val newKit = fresh(32)
        val body = ProofKit.withPubs(
            """{"recoveryTicket":"$ticket","newAuthKey":"$newKey","newKdfSalt":"${fresh(16)}","newKdfParams":$KDF,"newWrappedUvk":"$wrap",""" +
                """"newMemberRecovery":{"recoveryWrappedUvk":"$kitWrap","recoveryAuthKey":"$newKit"},""" +
                """"device":{"platform":"ios","name":"new phone","deviceSecret":"${fresh(32)}"}}""",
        )
        val r = c.kitProved(HttpMethod.Post, "/api/v1/recovery/self/commit", body)
        if (r.status.value == 200) {
            a.signInKey = newKey
            a.kitKey = newKit
        }
        return r
    }

    /** `PUT /account/recovery` by [a]: the operator posture with [copy] as its recovery copy (stored, or replacing the stored one). */
    suspend fun putCopy(a: KeyChangeWalAccount, copy: String) = putPosture(a, "operator", ""","escrow":{"sealed":"$copy","fingerprint":"$fp"}""")

    /** `PUT /account/recovery` by [a]: the private posture, which deletes the stored recovery copy. */
    suspend fun goPrivate(a: KeyChangeWalAccount) = putPosture(a, "private", "")

    private suspend fun putPosture(a: KeyChangeWalAccount, posture: String, escrow: String): HttpResponse {
        val state = fresh(32)
        val body = """{"posture":"$posture"$escrow,"currentAuthKey":"${a.signInKey}","accountState":{"sealedState":"$state","baseSeq":${a.stateSeq}}}"""
        val r = c.proved(HttpMethod.Put, "/api/v1/account/recovery", body, a.me.token)
        if (r.status.value == 200) {
            a.stateSeq++
            a.lastState = state
        }
        return r
    }

    /**
     * `PUT /escrow/self` by [a]: [copy] made for a next recovery key, with the rotation statement the current recovery key
     * signed from the stored copy's fingerprint to the next one.
     */
    suspend fun reseal(a: KeyChangeWalAccount, copy: String): HttpResponse {
        val nextFp = TestKit.recoveryFp(TestKit.Identity().curvePub)
        val instanceId = s.db.read { s.instance.instanceId(it) }
        val rotation = recovery.frame(8, TestKit.rotationStatement(instanceId, fp, nextFp))
        return c.call(HttpMethod.Put, "/api/v1/escrow/self", """{"sealed":"$copy","fingerprint":"$nextFp","rotations":["${Bytes.toB64(rotation)}"]}""", a.me.token)
    }

    /** A recovery request for [a]'s address, opened and verified with the code its mail carried. */
    suspend fun openRequest(a: KeyChangeWalAccount): KeyChangeWalRequest {
        val poll = TestKit.crypto.randomBytes(32)
        val requestKey = fresh(32)
        val r = c.call(HttpMethod.Post, "/api/v1/recovery/requests", """{"email":"${a.me.email}","rPub":"$requestKey","rKem":"${TestKit.rKem()}","pollHash":"${sha256Hex(poll)}","platform":"android"}""")
        assertEquals(202, r.status.value, "the request: ${r.bodyAsText()}")
        val id = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), r.bodyAsText()).requestId
        val code = Flow.codeIn(Flow.sink(s).last { it.first == "recovery_request_code" }.third)
        val v = c.call(HttpMethod.Post, "/api/v1/recovery/requests/$id/verify", """{"code":"$code"}""")
        assertEquals(200, v.status.value, "the request's code: ${v.bodyAsText()}")
        return KeyChangeWalRequest(id, Bytes.toB64(poll), requestKey)
    }

    /** The hold passes, and the operator uploads [answer] as the sealed answer for [r], with the hash of [commit]. */
    suspend fun fulfil(r: KeyChangeWalRequest, answer: String, commit: ByteArray) {
        clock.advance(Assisted.HOLD_MS)
        val hash = AssistedRecovery.commitHash(TestKit.crypto, commit)
        val body = """{"sealed":"$answer","requestKey":"${r.requestKey}","commitHash":"$hash","currentAuthKey":"${op.authKey}"}"""
        val resp = c.proved(HttpMethod.Post, "/api/v1/admin/recovery-requests/${r.id}/fulfil", body, tokenOf(op))
        assertEquals(200, resp.status.value, "the operator's answer: ${resp.bodyAsText()}")
    }

    /** The requesting device commits [r] with [commit]: a fresh sign-in key with [wrap] and a fresh kit with [kitWrap]. */
    suspend fun commitRequest(r: KeyChangeWalRequest, commit: ByteArray, wrap: String, kitWrap: String): HttpResponse {
        val body = ProofKit.withPubs(
            """{"pollSecret":"${r.pollSecret}","commit":"${Bytes.toB64(commit)}","newAuthKey":"${fresh(32)}","newKdfSalt":"${fresh(16)}",""" +
                """"newKdfParams":$KDF,"newWrappedUvk":"$wrap","newMemberRecovery":{"recoveryWrappedUvk":"$kitWrap","recoveryAuthKey":"${fresh(32)}"},""" +
                """"device":{"platform":"ios","name":"new phone","deviceSecret":"${fresh(32)}"}}""",
        )
        return c.call(HttpMethod.Post, "/api/v1/recovery/requests/${r.id}/commit", body)
    }

    /** A signed-in device of [a] stops [r] with the veto statement the account's identity key signed. */
    suspend fun veto(a: KeyChangeWalAccount, r: KeyChangeWalRequest, token: String): HttpResponse {
        val statement = """{"v":2,"purpose":"recovery-veto","requestId":"${r.id}","userId":"${a.me.userId}","issuedAt":1800000000000}"""
        return c.call(HttpMethod.Post, "/api/v1/recovery/requests/${r.id}/veto", """{"statement":"${Bytes.toB64(a.me.identity.frame(10, statement))}"}""", token)
    }

    /** The live database file and, when there is one, its write-ahead file. */
    fun liveFiles(): List<File> = listOf(File(s.config.dbPath), File(s.config.dbPath + "-wal")).filter { it.exists() }

    /**
     * The names of those [texts] whose exact bytes either live file holds, in the order given. Each file is read whole
     * as it stands; one byte per character (ISO 8859-1), so the search for an ASCII text is a search for its bytes.
     */
    fun found(vararg texts: KeyChangeWalText): List<String> {
        val files = liveFiles().map { String(it.readBytes(), Charsets.ISO_8859_1) }
        return texts.filter { t -> files.any { it.contains(t.text) } }.map { it.name }
    }

    /** For a failure message: each of [texts] that is found, with the file or files that hold it; "none" when none is. */
    fun whereFound(vararg texts: KeyChangeWalText): String {
        val files = liveFiles().map { it.name to String(it.readBytes(), Charsets.ISO_8859_1) }
        return texts.mapNotNull { t ->
            val holders = files.filter { it.second.contains(t.text) }.map { it.first }
            if (holders.isEmpty()) null else "${t.name} in ${holders.joinToString(" and ")}"
        }.joinToString("; ").ifEmpty { "none" }
    }
}

/** One test on a fresh instance with a recovery key, set up by its operator, on a clock at a fixed start. */
fun keyChangeWalTest(body: suspend KeyChangeWalWorld.() -> Unit) = testApplication {
    val clock = MutableClock(1_800_000_000_000L)
    val recovery = TestKit.Identity()
    val s = TestKit.services(TestKit.config(recoveryKey = recovery.curvePub), clock)
    application { andvariModule(s) }
    val op = Flow.finishSetup(client, s)
    KeyChangeWalWorld(s, clock, client, recovery, op).body()
}
