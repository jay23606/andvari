package io.silencelen.andvari.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.wire.WireJson
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A register, password-change, kit-commit, kit-setup or assisted-commit body that still names an old sign-in key
 * (`authKey`, `newAuthKey` or `recoveryAuthKey`), whatever its value and null included, is refused with one fixed
 * `400 old_sign_in_key`, and nothing is stored: no account or kit row changes, no session, device, ticket or request is
 * spent, and no audit row or log line carries the value. The same body without that member then goes through, so the
 * member alone is what refuses.
 */
class OldSignInKeyBodiesRefusedTest {
    private val code = "old_sign_in_key"
    private val names = listOf("authKey", "newAuthKey", "recoveryAuthKey")
    private fun b32() = Bytes.toB64(TestKit.crypto.randomBytes(32))
    private val kdf = """"newKdfSalt":"${Bytes.toB64(ByteArray(16) { 5 })}","newKdfParams":{"v":1,"alg":"argon2id13","ops":1,"memBytes":8388608},"newWrappedUvk":"AAAA""""

    /** One old member to put into a body: its name, its JSON value, and the text a log or audit row must not hold. */
    private class Old(val name: String, val json: String, val value: String?, val nested: Boolean)

    /** Each old name with a text value and with null at the top of the body; the kit key also inside the kit block. */
    private fun olds(withKitBlock: Boolean): List<Old> = names.flatMap { n ->
        val v = b32()
        listOf(Old(n, "\"$v\"", v, false), Old(n, "null", null, false))
    } + if (withKitBlock) {
        val v = b32()
        listOf(Old("recoveryAuthKey", "\"$v\"", v, true), Old("recoveryAuthKey", "null", null, true))
    } else {
        emptyList()
    }

    private fun put(body: String, old: Old): String =
        if (old.nested) {
            assertTrue("\"recoverySignPub\":" in body, body)
            body.replaceFirst("\"recoverySignPub\":", "\"${old.name}\":${old.json},\"recoverySignPub\":")
        } else {
            "{\"${old.name}\":${old.json}," + body.trim().removePrefix("{")
        }

    private fun audits(s: Services): List<String> =
        s.db.read { c -> c.queryAll("SELECT type, meta FROM audit ORDER BY id") { "${it.getString(1)} ${it.getString(2)}" } }

    private fun assertBodiesNameNoOldKey(body: String) {
        for (n in names) assertTrue("\"$n\"" !in body, "the test helpers send no $n: $body")
    }

    /** Runs [block] with every log line of the server kept, and checks none of them, and no audit row, holds [values]. */
    private suspend fun noTrace(s: Services, values: () -> List<String>, block: suspend () -> Unit) {
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        val lines = ListAppender<ILoggingEvent>().also { it.start() }
        root.addAppender(lines)
        try {
            block()
        } finally {
            root.detachAppender(lines)
        }
        val logged = lines.list.map { e -> e.formattedMessage + " " + (e.throwableProxy?.message ?: "") }
        val rows = audits(s)
        for (v in values()) {
            assertTrue(logged.none { v in it }, "a log line holds the old key's value")
            assertTrue(rows.none { v in it }, "an audit row holds the old key's value")
        }
    }

    private suspend fun assertRefused(r: HttpResponse, what: String) {
        val text = r.bodyAsText()
        assertEquals(400, r.status.value, "$what: $text")
        assertEquals(code, r.errorCode(), "$what: $text")
    }

    @Test
    fun register_withAnOldSignInKey_isRefusedAndNothingIsStored() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Me("joiner@example.com")
        val good = me.register(s, Flow.enrolAuth(s))
        assertBodiesNameNoOldKey(good)
        val olds = olds(withKitBlock = true)
        val users = s.db.read { it.count("SELECT COUNT(*) FROM users") }
        val auditRows = audits(s).size
        noTrace(s, { olds.mapNotNull { it.value } }) {
            for (old in olds) {
                val what = "register with ${old.name}=${old.json} ${if (old.nested) "in the kit block" else "at the top"}"
                SigninKit.fresh(s)
                assertRefused(c.call(HttpMethod.Post, "/api/v1/auth/register", put(good, old)), what)
                assertEquals(users, s.db.read { it.count("SELECT COUNT(*) FROM users") }, "$what: no account row")
                assertEquals(0L, s.db.read { it.count("SELECT COUNT(*) FROM users WHERE userId=?", me.userId) }, what)
                assertEquals(auditRows, audits(s).size, "$what: no audit row")
            }
        }
        SigninKit.fresh(s)
        val ok = c.call(HttpMethod.Post, "/api/v1/auth/register", good)
        assertEquals(200, ok.status.value, "the same body without the old member: ${ok.bodyAsText()}")
    }

    @Test
    fun passwordChange_withAnOldSignInKey_isRefusedAndNothingIsStored() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val other = c.signIn(me.loginBody())
        assertEquals(200, other.status.value, other.bodyAsText())
        val change = ProofKit.withPubs(""""newAuthKey":"${b32()}",$kdf""")
        assertBodiesNameNoOldKey(change)
        val good = """{"currentAuthKey":"${me.authKey}",$change}"""
        val row = { s.db.read { db -> db.queryOne("SELECT verifier, kdfSalt, kdfParams, wrappedUvk FROM users WHERE userId=?", me.userId) { (1..4).map { i -> it.getString(i) } } } }
        val before = row()
        val snap = SigninKit.snapshot(s, me.userId)
        val olds = olds(withKitBlock = false)
        noTrace(s, { olds.mapNotNull { it.value } }) {
            for (old in olds) {
                val what = "password change with ${old.name}=${old.json}"
                SigninKit.fresh(s, deviceId = me.deviceId)
                assertRefused(c.proved(HttpMethod.Put, "/api/v1/account/password", put(good, old), me.token, s = s), what)
                assertEquals(before, row(), "$what: the sign-in key, salt, cost and wrap stay")
                assertEquals(snap, SigninKit.snapshot(s, me.userId), "$what: sessions and devices stay")
            }
        }
        SigninKit.fresh(s, deviceId = me.deviceId)
        val ok = c.proved(HttpMethod.Put, "/api/v1/account/password", good, me.token, s = s)
        assertEquals(200, ok.status.value, "the same body without the old member: ${ok.bodyAsText()}")
    }

    @Test
    fun kitCommit_withAnOldSignInKey_isRefusedAndNothingIsStored() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val verify = c.kitProved(HttpMethod.Post, "/api/v1/recovery/self/verify", """{"email":"${me.email}","recoveryAuthKey":"${me.recoveryAuthKey}"}""", s = s)
        assertEquals(200, verify.status.value, verify.bodyAsText())
        val ticket = WireJson.json.decodeFromString(RecoveryVerifyResponse.serializer(), verify.bodyAsText()).recoveryTicket
        val good = ProofKit.withPubs(
            """{"recoveryTicket":"$ticket","newAuthKey":"${b32()}",$kdf,"newMemberRecovery":{"recoveryWrappedUvk":"AAAA","recoveryAuthKey":"${b32()}"},"device":{"platform":"ios","name":"new phone","deviceSecret":"${b32()}"}}""",
        )
        assertBodiesNameNoOldKey(good)
        val row = { s.db.read { db -> db.queryOne("SELECT verifier, kdfSalt, kdfParams, wrappedUvk FROM users WHERE userId=?", me.userId) { (1..4).map { i -> it.getString(i) } } } }
        val before = row()
        val snap = SigninKit.snapshot(s, me.userId)
        val olds = olds(withKitBlock = true)
        noTrace(s, { olds.mapNotNull { it.value } }) {
            for (old in olds) {
                val what = "kit commit with ${old.name}=${old.json} ${if (old.nested) "in the kit block" else "at the top"}"
                SigninKit.fresh(s)
                assertRefused(c.kitProved(HttpMethod.Post, "/api/v1/recovery/self/commit", put(good, old), s = s), what)
                assertEquals(before, row(), "$what: the sign-in key, salt, cost and wrap stay")
                assertEquals(snap, SigninKit.snapshot(s, me.userId), "$what: the kit, sessions and devices stay")
            }
        }
        SigninKit.fresh(s)
        val ok = c.kitProved(HttpMethod.Post, "/api/v1/recovery/self/commit", good, s = s)
        assertEquals(200, ok.status.value, "the same body and ticket without the old member: ${ok.bodyAsText()}")
    }

    @Test
    fun kitSetup_withAnOldSignInKey_isRefusedAndNothingIsStored() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val setup = ProofKit.withPubs("""{"memberRecovery":{"recoveryWrappedUvk":"AAAA","recoveryAuthKey":"${b32()}"}}""")
        assertBodiesNameNoOldKey(setup)
        val good = """{"currentAuthKey":"${me.authKey}",${setup.trim().removePrefix("{")}"""
        val kitRow = {
            s.db.read { db ->
                db.queryOne(
                    "SELECT m.recoveryWrappedUvk, m.recoveryVerifier, m.pieceId, m.setupDeviceId, m.updatedAt, u.recoveryConfirmed FROM member_recovery m JOIN users u ON u.userId=m.userId WHERE m.userId=?",
                    me.userId,
                ) { (1..6).map { i -> it.getString(i) } }
            }
        }
        val setups = { s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE type='recovery_self_setup'") } }
        val before = kitRow()
        val setupsBefore = setups()
        val snap = SigninKit.snapshot(s, me.userId)
        val olds = olds(withKitBlock = true)
        noTrace(s, { olds.mapNotNull { it.value } }) {
            for (old in olds) {
                val what = "kit setup with ${old.name}=${old.json} ${if (old.nested) "in the kit block" else "at the top"}"
                SigninKit.fresh(s, deviceId = me.deviceId)
                assertRefused(c.proved(HttpMethod.Put, "/api/v1/recovery/self-setup", put(good, old), me.token, s = s), what)
                assertEquals(before, kitRow(), "$what: the kit row and its confirmation stay")
                assertEquals(setupsBefore, setups(), "$what: no kit setup is recorded")
                assertEquals(snap, SigninKit.snapshot(s, me.userId), "$what: sessions and devices stay")
            }
        }
        SigninKit.fresh(s, deviceId = me.deviceId)
        val ok = c.proved(HttpMethod.Put, "/api/v1/recovery/self-setup", good, me.token, s = s)
        assertEquals(200, ok.status.value, "the same body without the old member: ${ok.bodyAsText()}")
    }

    @Test
    fun assistedCommit_withAnOldSignInKey_isRefusedAndNothingIsStored() = testApplication {
        val clock = MutableClock()
        val recoveryKey = TestKit.Identity().curvePub
        val s = TestKit.services(TestKit.config(recoveryKey = recoveryKey), clock)
        application { andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val me = Me("me@example.com")
        Flow.register(c, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, TestKit.recoveryFp(recoveryKey)))
        Flow.sink(s)
        // A request opened, verified, past its hold, and answered by the operator; the commit value is the answer's.
        val poll = TestKit.crypto.randomBytes(32)
        val opened = """{"email":"${me.email}","rPub":"${b32()}","rKem":"${TestKit.rKem()}","pollHash":"${sha256Hex(poll)}","platform":"android"}"""
        val reqId = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), c.proved(HttpMethod.Post, "/api/v1/recovery/requests", opened).bodyAsText()).requestId
        val mailed = Flow.codeIn(Flow.sink(s).last { it.first == "recovery_request_code" }.third)
        assertEquals(200, c.call(HttpMethod.Post, "/api/v1/recovery/requests/$reqId/verify", """{"code":"$mailed"}""").status.value)
        clock.advance(Assisted.HOLD_MS)
        val rPub = s.db.read { db -> db.queryOne("SELECT rPub FROM recovery_requests WHERE requestId=?", reqId) { it.getString(1) } }!!
        val commit = TestKit.crypto.randomBytes(32)
        val sealed = Bytes.toB64(TestKit.crypto.randomBytes(io.silencelen.andvari.core.trust.AnswerToken.sealedBytes(me.email)))
        val commitHash = io.silencelen.andvari.core.trust.AssistedRecovery.commitHash(TestKit.crypto, commit)
        val opToken = s.db.tx { db -> s.sessions.issue(db, op.userId, op.deviceId, "linux", passwordLogin = true).accessToken }
        val fulfil = c.proved(
            HttpMethod.Post, "/api/v1/admin/recovery-requests/$reqId/fulfil",
            """{"sealed":"$sealed","requestKey":"$rPub","commitHash":"$commitHash","currentAuthKey":"${op.authKey}"}""", opToken,
        )
        assertEquals(200, fulfil.status.value, fulfil.bodyAsText())
        val path = "/api/v1/recovery/requests/$reqId/commit"
        val good = """{"pollSecret":"${Bytes.toB64(poll)}","commit":"${Bytes.toB64(commit)}",${KitBodies.resetTail(b32(), b32())}}"""
        assertBodiesNameNoOldKey(good)
        val requestRow = { s.db.read { db -> db.queryOne("SELECT state, commitHash, sealed FROM recovery_requests WHERE requestId=?", reqId) { (1..3).map { i -> it.getString(i) } } } }
        val wrapRow = { s.db.read { db -> db.queryOne("SELECT kdfSalt, kdfParams, wrappedUvk FROM users WHERE userId=?", me.userId) { (1..3).map { i -> it.getString(i) } } } }
        val requestBefore = requestRow()
        val wrapBefore = wrapRow()
        val snap = SigninKit.snapshot(s, me.userId)
        val auditRows = audits(s).size
        val olds = olds(withKitBlock = true)
        noTrace(s, { olds.mapNotNull { it.value } }) {
            for (old in olds) {
                val what = "assisted commit with ${old.name}=${old.json} ${if (old.nested) "in the kit block" else "at the top"}"
                SigninKit.fresh(s)
                assertRefused(c.call(HttpMethod.Post, path, put(good, old)), what)
                assertEquals(requestBefore, requestRow(), "$what: the request and its answer stay")
                assertEquals(wrapBefore, wrapRow(), "$what: the salt, cost and wrap stay")
                assertEquals(snap, SigninKit.snapshot(s, me.userId), "$what: the sign-in key, the kit, sessions and devices stay")
                assertEquals(auditRows, audits(s).size, "$what: no audit row")
            }
        }
        SigninKit.fresh(s)
        val ok = c.call(HttpMethod.Post, path, good)
        assertEquals(200, ok.status.value, "the same body without the old member: ${ok.bodyAsText()}")
    }
}
