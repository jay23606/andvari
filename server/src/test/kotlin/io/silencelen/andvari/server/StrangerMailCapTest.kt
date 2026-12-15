package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A request with no proof can make the server mail an address its sender only typed ([WideKit.STRANGER_MAILS]). The
 * per-recipient caps bound what one address receives, not what the server sends: from many caller addresses an open
 * instance sent hundreds of thousands of code mails an hour through the operator's mail account, until the provider
 * suspended it and every mail failed. The server now keeps server-wide hourly caps on those mails. Over a cap the route
 * answers exactly as under it (a stranger learns nothing), sends nothing, and the operator is told once; a member's own
 * security mails, and the mailbox value's way out, are never held back by strangers.
 *
 * The cap is set small here through [WideLimitsSeam.withStrangerMailCap]; every request comes from an address of its own,
 * so no per-caller budget is involved.
 */
class StrangerMailCapTest {
    private val post = HttpMethod.Post
    private val cap = 10

    private fun start(email: String) = """{"email":"$email","ageConfirmed":true}"""
    private fun request(email: String, value: String? = null) =
        """{"email":"$email","rPub":"${b32()}","rKem":"${TestKit.rKem()}","pollHash":"${sha256Hex(TestKit.crypto.randomBytes(32))}","platform":"android"${value?.let { ",\"mailboxValue\":\"$it\"" } ?: ""}}"""

    @Test
    fun theDefaultCap_isFarBelowTheFlood() {
        val d = WideLimitsSeam.defaultStrangerMailCap()
        assertTrue(d in 1..WideKit.STRANGER_MAIL_CAP_MAX, "a default stranger-mail cap of $d an hour")
    }

    @Test
    fun signUpCodes_overTheCap_areAnsweredAlike_sendNothing_andTellTheOperatorOnce() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(WideLimitsSeam.withStrangerMailCap(TestKit.config(mode = "open"), cap), clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val member = Flow.member(c, s, "member@example.com")
        val before = WideKit.sentOf(s, "signup_code")
        val dropsBefore = WideKit.rows(s, "email_dropped")
        val emails = (0 until 3 * cap).map { "new$it@example.com" }
        val answers = emails.mapIndexed { i, e -> c.call(post, "/api/v1/signup/start", start(e), ip = WideKit.v4(i)) }
        val first = WideKit.shape(answers.first())
        for ((i, r) in answers.withIndex()) {
            assertEquals(202, r.status.value, "start $i: ${r.bodyAsText()}")
            assertEquals(first, WideKit.shape(r), "start $i is answered as the first")
        }
        assertEquals(cap.toLong(), WideKit.queued(s), "mails queued in the hour: nothing over the cap waits in the outbox")
        assertEquals(cap, WideKit.sentOf(s, "signup_code") - before, "sign-up codes sent in the hour")
        // Over the cap, an existing account's address is answered as a new one.
        val existing = c.call(post, "/api/v1/signup/start", start(member.email), ip = WideKit.v4(900))
        val fresh = c.call(post, "/api/v1/signup/start", start("another-new@example.com"), ip = WideKit.v4(901))
        assertEquals(WideKit.shape(fresh), WideKit.shape(existing), "a member's address and a new one, over the cap")
        // The operator is told once for the hour, not once per mail left unsent, and the record names nobody.
        val traceKinds = setOf(WideLimitsSeam.MAIL_CAP_TRACE_KIND, "email_dropped")
        val traces = traceKinds.sumOf { WideKit.rows(s, it) } - dropsBefore
        assertEquals(1L, traces, "records of the cap for one hour of flood")
        val trace = s.db.read { db ->
            db.queryOne("SELECT userId,meta FROM audit WHERE type=? ORDER BY id DESC LIMIT 1", WideLimitsSeam.MAIL_CAP_TRACE_KIND) { it.getString(1) to it.getString(2) }
        }!!
        assertNull(trace.first, "the record names no account")
        for (e in emails) {
            assertFalse(trace.second?.contains(e) == true, "the record names an address")
            assertFalse(trace.second?.contains(s.config.addressHash(e).take(8)) == true, "the record names an address's hash")
        }
        // An hour on, the cap has room again.
        clock.advance(Clock.HOUR_MS)
        assertEquals(202, c.call(post, "/api/v1/signup/start", start("next-hour@example.com"), ip = WideKit.v4(902)).status.value)
        assertEquals(cap + 1, WideKit.sentOf(s, "signup_code") - before, "a code goes out in the next hour")
    }

    @Test
    fun noticesToExistingAccounts_areCappedToo() = testApplication {
        val s = TestKit.services(WideLimitsSeam.withStrangerMailCap(TestKit.config(mode = "open"), cap), MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val members = (0 until cap + 5).map { Flow.member(c, s, "m$it@example.com") }
        val before = WideKit.sentOf(s, "signup_existing")
        val answers = members.mapIndexed { i, m -> c.call(post, "/api/v1/signup/start", start(m.email), ip = WideKit.v4(i)) }
        assertTrue(answers.all { it.status.value == 202 })
        assertEquals(1, answers.map { WideKit.shape(it) }.toSet().size, "every start answered alike")
        assertEquals(cap, WideKit.sentOf(s, "signup_existing") - before)
    }

    /**
     * Recovery requests: the code mails of plain requests and the notices to private-posture accounts are capped; the code
     * mail of a request taken by the member's mailbox value is not, since only a reader of that mailbox has the value.
     */
    @Test
    fun recoveryRequestMails_areCapped_butTheMailboxValuesWayOutIsNot() = testApplication {
        val key = TestKit.Identity().curvePub
        val s = TestKit.services(WideLimitsSeam.withStrangerMailCap(TestKit.config(recoveryKey = key), cap), MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val ops = (0 until 3).map { i -> Me("op$i@example.com").also { Flow.register(c, s, it, Flow.enrolAuth(s), "operator", Flow.escrow(it, s.config.recoveryFingerprint)) } }
        val codesBefore = WideKit.sentOf(s, "recovery_request_code")
        var n = 0
        // Five plain requests each for three operator-posture accounts: fifteen code mails asked for.
        val answers = ops.flatMap { op -> (0 until 5).map { c.call(post, "/api/v1/recovery/requests", request(op.email), ip = WideKit.v4(n++)) } }
        assertTrue(answers.all { it.status.value == 202 && it.bodyAsText().contains("requestId") }, "every request answered alike")
        assertEquals(cap, WideKit.sentOf(s, "recovery_request_code") - codesBefore, "plain recovery codes sent in the hour")
        // The first account's own way out: past its five, a request naming the value its last code mail carried.
        val mails = WideKit.sent(s).filter { it.first == "recovery_request_code" && it.second == ops[0].email }
        assertEquals(5, mails.size, "the first account's five code mails went out before the cap filled")
        val value = valueLine.findAll(mails.last().third).last().groupValues[1]
        val out = c.call(post, "/api/v1/recovery/requests", request(ops[0].email, value), ip = WideKit.v4(n++))
        assertEquals(202, out.status.value, out.bodyAsText())
        assertEquals(6, WideKit.sent(s).count { it.first == "recovery_request_code" && it.second == ops[0].email }, "the way out's code mail went out")
    }

    @Test
    fun noticesToPrivatePostureAccounts_areCapped() = testApplication {
        val s = TestKit.services(WideLimitsSeam.withStrangerMailCap(TestKit.config(), cap), MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val privs = (0 until cap + 5).map { Flow.member(c, s, "priv$it@example.com") }
        val before = WideKit.sentOf(s, "recovery_request_private")
        val answers = privs.mapIndexed { i, p -> c.call(post, "/api/v1/recovery/requests", request(p.email), ip = WideKit.v4(i)) }
        assertTrue(answers.all { it.status.value == 202 && it.bodyAsText().contains("requestId") }, "every request answered alike")
        assertEquals(cap, WideKit.sentOf(s, "recovery_request_private") - before, "private-posture notices sent in the hour")
    }

    /** With every stranger-mail cap spent, a member's own security mails still go out. */
    @Test
    fun aMembersOwnSecurityMails_areNotHeldBackByStrangers() = testApplication {
        val s = TestKit.services(WideLimitsSeam.withStrangerMailCap(TestKit.config(mode = "open"), cap), MutableClock())
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        repeat(3 * cap) { i -> assertEquals(202, c.call(post, "/api/v1/signup/start", start("flood$i@example.com"), ip = WideKit.v4(i)).status.value) }
        val before = WideKit.sent(s).size
        assertEquals(200, c.signIn(me.loginBody(secret = b32()), s, ip = WideKit.v4(5_000)).status.value)
        val pw = ProofKit.withPubs(
            """{"currentAuthKey":"${me.authKey}","newAuthKey":"${b32()}","newKdfSalt":"${Bytes.toB64(ByteArray(16) { 5 })}",""" +
                """"newKdfParams":{"v":1,"alg":"argon2id13","ops":1,"memBytes":8388608},"newWrappedUvk":"AAAA"}""",
        )
        assertEquals(200, c.proved(HttpMethod.Put, "/api/v1/account/password", pw, me.token).status.value)
        val after = WideKit.sent(s).drop(before).filter { it.second == me.email }.map { it.first }
        assertTrue(after.containsAll(listOf("new_device", "password_changed")), "the member's own mails: $after")
    }

    private val valueLine = Regex("""^ {4}([A-Z2-9]{4} [A-Z2-9]{4} [A-Z2-9]{4} [A-Z2-9]{4})$""", RegexOption.MULTILINE)
}
