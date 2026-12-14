package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.TotpSetupResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Turning two-step sign-in on, and confirming a new authenticator while it is on, each email the account once
 * (`two_step_on`, `two_step_replaced`), as turning it off does: someone holding a signed-in session can no longer add
 * or swap the second factor without the account's address hearing of it. The mail goes out with the confirm that
 * stores the new factor, never at the setup's start, on a wrong code or for a setup left unconfirmed, and it never
 * carries the factor's seed, a code or the authenticator's link; neither does the audit.
 */
class TwoStepChangeMailsTest {
    private val post = HttpMethod.Post

    private companion object {
        const val SETUP = "/api/v1/account/totp/setup"
        const val CONFIRM = "/api/v1/account/totp/confirm"
        const val INST = "Home (https://vault.example)"
        const val ON_SUBJECT = "Two-step sign-in was turned on"
        const val ON_LINE = "Two-step sign-in was turned on for your account on \$inst."
        const val REPLACED_SUBJECT = "Two-step sign-in now uses a new authenticator"
        const val REPLACED_LINE = "The authenticator for two-step sign-in on your account on \$inst was replaced. Codes from the old one no longer work."
    }

    private fun body(code: String?, key: String?) =
        listOfNotNull(code?.let { "\"code\":\"$it\"" }, key?.let { "\"currentAuthKey\":\"$it\"" }).joinToString(",", "{", "}")

    private fun wrong(seed: String, clock: Clock): String {
        val near = (-1..1).map { Flow.totp(seed, clock.now() + it * 30_000L) }.toSet()
        return (0..9).map { "$it".repeat(6) }.first { it !in near }
    }

    /** Starts a setup (with the current code when two-step sign-in is on) and returns the seed it handed out. */
    private suspend fun start(c: HttpClient, s: Services, me: Me, code: String? = null): String {
        s.limiter.clear()
        val r = c.proved(post, SETUP, body(code, me.authKey), me.token, s = s)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(TotpSetupResponse.serializer(), r.bodyAsText()).secretBase32
    }

    /** The mail files the sink holds, by name, after the outbox is drained. */
    private fun files(s: Services): Map<String, File> {
        Flow.sink(s)
        return (File(s.config.mailSinkDir!!).listFiles()?.toList() ?: emptyList()).associateBy { it.name }
    }

    private fun templatesOf(fs: Collection<File>): List<String> =
        fs.sortedBy { it.name }.map { WireJson.json.parseToJsonElement(it.readText()).let { o -> (o as JsonObject)["template"]!!.let { t -> (t as JsonPrimitive).content } } }

    private fun strings(e: JsonElement): List<String> = when (e) {
        is JsonObject -> e.values.flatMap { strings(it) }
        is JsonArray -> e.flatMap { strings(it) }
        is JsonPrimitive -> listOf(e.content)
        else -> emptyList()
    }

    private fun codeIn(code: String, text: String) = Regex("(?<![0-9A-Fa-f])$code(?![0-9A-Fa-f])").containsMatchIn(text)

    /** No mail file of [fs] and no audit row holds [seed], the authenticator's link or any of [codes]. */
    private fun nothingLeaks(s: Services, fs: Collection<File>, seed: String, codes: Collection<String>) {
        for (f in fs) {
            val raw = f.readText()
            assertFalse(seed in raw, "${f.name} holds the seed")
            assertFalse("otpauth" in raw, "${f.name} holds the authenticator's link")
            for (v in strings(WireJson.json.parseToJsonElement(raw))) for (code in codes) assertFalse(codeIn(code, v), "${f.name} holds a code: $v")
        }
        val audit = s.db.read { c ->
            c.queryAll("SELECT * FROM audit") { r -> (1..r.metaData.columnCount).joinToString("|") { r.getString(it) ?: "" } }
        }
        for (row in audit) {
            assertFalse(seed in row || "otpauth" in row, "the audit holds the seed or the link: $row")
            for (code in codes) assertFalse(codeIn(code, row), "the audit holds a code: $row")
        }
    }

    /** Whether [text] has a line that is [line] with any instance in place of its `$inst`. */
    private fun says(text: String, line: String): Boolean =
        text.lines().any { it.startsWith(line.substringBefore("\$inst")) && it.endsWith(line.substringAfter("\$inst")) && it.length > line.length - 5 }

    private fun text(f: File): String = (WireJson.json.parseToJsonElement(f.readText()) as JsonObject)["text"]!!.let { (it as JsonPrimitive).content }

    private fun subject(f: File): String = (WireJson.json.parseToJsonElement(f.readText()) as JsonObject)["subject"]!!.let { (it as JsonPrimitive).content }

    @Test
    fun turningTwoStepOn_mailsTwoStepOnOnce_afterTheConfirm_withoutSeedCodeOrLink() = testApplication {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val before = files(s)
        val seed = start(c, s, me)
        assertEquals(emptyList(), templatesOf(files(s).filterKeys { it !in before }.values), "a setup's start sends nothing")
        val code = Flow.totp(seed, clock.now())
        assertEquals(200, c.call(post, CONFIRM, """{"code":"$code"}""", me.token).status.value)
        val stored = s.db.read { it.queryOne("SELECT totpSecret FROM users WHERE userId=?", me.userId) { r -> r.getString(1) } }
        assertEquals(seed, stored, "the factor is stored")
        val sent = files(s).filterKeys { it !in before }.values
        assertEquals(listOf("two_step_on"), templatesOf(sent))
        val m = sent.single()
        assertEquals(ON_SUBJECT, subject(m))
        assertTrue(says(text(m), ON_LINE), text(m))
        assertTrue(text(m).lines().any { it.startsWith("Device: ") }, text(m))
        assertTrue("If this wasn't you" in text(m), text(m))
        nothingLeaks(s, sent, seed, listOf(code))
    }

    @Test
    fun aNewAuthenticatorWhileOn_mailsTwoStepReplacedOnce_withoutSeedCodeOrLink() = testApplication {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val first = start(c, s, me)
        val firstCode = Flow.totp(first, clock.now())
        assertEquals(200, c.call(post, CONFIRM, """{"code":"$firstCode"}""", me.token).status.value)
        clock.advance(30_000)
        val before = files(s)
        val currentCode = Flow.totp(first, clock.now())
        val next = start(c, s, me, code = currentCode)
        assertEquals(emptyList(), templatesOf(files(s).filterKeys { it !in before }.values), "a setup's start sends nothing")
        val nextCode = Flow.totp(next, clock.now())
        s.limiter.clear()
        assertEquals(200, c.call(post, CONFIRM, """{"code":"$nextCode"}""", me.token).status.value)
        val stored = s.db.read { it.queryOne("SELECT totpSecret FROM users WHERE userId=?", me.userId) { r -> r.getString(1) } }
        assertEquals(next, stored, "the new factor is stored")
        val sent = files(s).filterKeys { it !in before }.values
        assertEquals(listOf("two_step_replaced"), templatesOf(sent))
        val m = sent.single()
        assertEquals(REPLACED_SUBJECT, subject(m))
        assertTrue(says(text(m), REPLACED_LINE), text(m))
        assertTrue(text(m).lines().any { it.startsWith("Device: ") }, text(m))
        assertTrue("If this wasn't you" in text(m), text(m))
        nothingLeaks(s, sent, next, listOf(currentCode, nextCode))
        nothingLeaks(s, sent, first, listOf(firstCode))
    }

    @Test
    fun aWrongCodeOrASetupLeftUnconfirmed_sendsNothing_offOrOn() = testApplication {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val before = files(s)
        // Off: a setup started and confirmed with a wrong code, then one started and left.
        val a = start(c, s, me)
        s.limiter.clear()
        assertEquals("bad_totp_code", c.call(post, CONFIRM, """{"code":"${wrong(a, clock)}"}""", me.token).errorCode())
        start(c, s, me)
        clock.advance(30_000)
        assertEquals(emptyList(), templatesOf(files(s).filterKeys { it !in before }.values))
        assertEquals(null, s.db.read { it.queryOne("SELECT totpSecret FROM users WHERE userId=?", me.userId) { r -> r.getString(1) } })
        // On: the same with a second authenticator.
        val on = start(c, s, me)
        s.limiter.clear()
        assertEquals(200, c.call(post, CONFIRM, """{"code":"${Flow.totp(on, clock.now())}"}""", me.token).status.value)
        clock.advance(30_000)
        val afterOn = files(s)
        assertEquals(listOf("two_step_on"), templatesOf(afterOn.filterKeys { it !in before }.values))
        val b = start(c, s, me, code = Flow.totp(on, clock.now()))
        s.limiter.clear()
        assertEquals("bad_totp_code", c.call(post, CONFIRM, """{"code":"${wrong(b, clock)}"}""", me.token).errorCode())
        clock.advance(30_000)
        start(c, s, me, code = Flow.totp(on, clock.now()))
        assertEquals(emptyList(), templatesOf(files(s).filterKeys { it !in afterOn }.values))
        assertEquals(on, s.db.read { it.queryOne("SELECT totpSecret FROM users WHERE userId=?", me.userId) { r -> r.getString(1) } })
    }

    private fun auditCount(s: Services, userId: String, type: String): Int =
        s.db.read { c -> c.queryOne("SELECT COUNT(*) FROM audit WHERE userId=? AND type=?", userId, type) { it.getInt(1) } } ?: 0

    private fun factorOf(s: Services, userId: String): Pair<String?, String?> =
        s.db.read { c -> c.queryOne("SELECT totpSecret,totpPendingSecret FROM users WHERE userId=?", userId) { it.getString(1) to it.getString(2) } }!!

    /**
     * The same confirm sent again after the first one went through finds no setup waiting: the factor is stored once,
     * one mail goes out and one audit row is written, both when two-step sign-in was off and when it was on.
     */
    @Test
    fun theSameConfirmSentTwice_storesOnce_mailsOnce_offOrOn() = testApplication {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val before = files(s)
        val on = start(c, s, me)
        val onCode = Flow.totp(on, clock.now())
        s.limiter.clear()
        assertEquals(200, c.call(post, CONFIRM, """{"code":"$onCode"}""", me.token).status.value)
        assertEquals("no_pending_totp", c.call(post, CONFIRM, """{"code":"$onCode"}""", me.token).errorCode())
        assertEquals(listOf("two_step_on"), templatesOf(files(s).filterKeys { it !in before }.values))
        assertEquals(1, auditCount(s, me.userId, "totp_enroll"))
        assertEquals(on to null, factorOf(s, me.userId))
        clock.advance(30_000)
        val afterOn = files(s)
        val next = start(c, s, me, code = Flow.totp(on, clock.now()))
        val nextCode = Flow.totp(next, clock.now())
        s.limiter.clear()
        assertEquals(200, c.call(post, CONFIRM, """{"code":"$nextCode"}""", me.token).status.value)
        assertEquals("no_pending_totp", c.call(post, CONFIRM, """{"code":"$nextCode"}""", me.token).errorCode())
        assertEquals(listOf("two_step_replaced"), templatesOf(files(s).filterKeys { it !in afterOn }.values))
        assertEquals(1, auditCount(s, me.userId, "totp_rotate"))
        assertEquals(next to null, factorOf(s, me.userId))
    }

    /**
     * A confirm whose transaction fails after the factor was written (here: its mail cannot be queued) leaves
     * everything as it was: no factor stored, the setup still waiting, no mail and no audit row. The same setup then
     * confirms normally and mails once.
     */
    @Test
    fun aConfirmThatRollsBackAfterTheWrite_storesNothing_mailsNothing() = testApplication {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val before = files(s)
        val seed = start(c, s, me)
        val code = Flow.totp(seed, clock.now())
        s.db.tx { it.exec("CREATE TEMP TRIGGER hold_two_step_mail BEFORE INSERT ON mail_outbox BEGIN SELECT RAISE(ABORT, 'held'); END") }
        s.limiter.clear()
        val held = c.call(post, CONFIRM, """{"code":"$code"}""", me.token)
        s.db.tx { it.exec("DROP TRIGGER hold_two_step_mail") }
        assertTrue(held.status.value >= 500, "the failed confirm is not answered as done: ${held.status.value}")
        assertEquals(emptyList(), templatesOf(files(s).filterKeys { it !in before }.values))
        assertEquals(null to seed, factorOf(s, me.userId), "the factor is not stored and the setup still waits")
        assertEquals(0, auditCount(s, me.userId, "totp_enroll"))
        s.limiter.clear()
        assertEquals(200, c.call(post, CONFIRM, """{"code":"$code"}""", me.token).status.value)
        assertEquals(listOf("two_step_on"), templatesOf(files(s).filterKeys { it !in before }.values))
        assertEquals(1, auditCount(s, me.userId, "totp_enroll"))
        assertEquals(seed to null, factorOf(s, me.userId))
    }

    /**
     * Two confirms of one setup sent at the same moment both check their code against the same waiting secret before
     * either transaction runs. The write that stores it is guarded on that secret inside the transaction, so only the
     * first stores it; the second finds nothing waiting and the confirm ends with no mail and no audit row. Whether
     * two-step sign-in was already on is read in the same transaction, and a confirm checked against a setup that a
     * newer one replaced stores nothing either.
     */
    @Test
    fun twoConfirmsOfOneSetup_onlyTheFirstStores_andOnOrReplacedIsReadInTheTransaction() = testApplication {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val seed = start(c, s, me)
        val step = clock.now() / 30_000L
        assertEquals(false, s.db.tx { storeConfirmedTotp(it, me.userId, seed, clock.now(), step) }, "it was off")
        assertEquals(null, s.db.tx { storeConfirmedTotp(it, me.userId, seed, clock.now(), step) }, "the second finds nothing waiting")
        assertEquals(seed to null, factorOf(s, me.userId))
        clock.advance(30_000)
        val older = start(c, s, me, code = Flow.totp(seed, clock.now()))
        clock.advance(30_000)
        val newer = start(c, s, me, code = Flow.totp(seed, clock.now()))
        assertEquals(null, s.db.tx { storeConfirmedTotp(it, me.userId, older, clock.now(), step + 2) }, "a replaced setup stores nothing")
        assertEquals(seed to newer, factorOf(s, me.userId))
        assertEquals(true, s.db.tx { storeConfirmedTotp(it, me.userId, newer, clock.now(), step + 2) }, "it was on")
        assertEquals(null, s.db.tx { storeConfirmedTotp(it, me.userId, newer, clock.now(), step + 2) })
        assertEquals(newer to null, factorOf(s, me.userId))
    }

    /** Both mails say their approved words, and go by the same cap and help page as the mail of turning it off. */
    @Test
    fun bothMails_sayTheirWords_andGoLikeTheOffMail() {
        val s = TestKit.services()
        val ctx = Mail.Ctx("0123456789abcdef0123456789abcdef", 1_800_000_000_000L, mapOf("device" to "a device"))
        for ((t, words) in listOf("two_step_on" to (ON_SUBJECT to ON_LINE), "two_step_replaced" to (REPLACED_SUBJECT to REPLACED_LINE))) {
            assertTrue(t in MailTemplates.ALL, t)
            val m = MailTemplates.render(t, "me@example.com", "Home", "https://vault.example", "help@family.example", ctx)
            assertEquals(words.first, m.subject, t)
            assertTrue(words.second.replace("\$inst", INST) in m.text.lines(), m.text)
            assertEquals(s.mail.capClassOf("two_step_off", false), s.mail.capClassOf(t, false), t)
            assertEquals(MailTemplates.HELP_PAGE["two_step_off"], MailTemplates.HELP_PAGE[t], t)
        }
    }
}
