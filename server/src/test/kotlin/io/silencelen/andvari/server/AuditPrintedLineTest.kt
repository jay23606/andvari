package io.silencelen.andvari.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.joran.JoranConfigurator
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.OutputStreamAppender
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * What the server prints of each audit record: the `andvari.audit` lines that go to the journal, and from there to
 * wherever the journal is sent. By default a printed line is only `{"audit":true,"type":...}`, for every kind of record:
 * it leaves out the account id, the device id, the address the request came from and `meta`, while the record's row in
 * the database keeps all of them. With `ANDVARI_AUDIT_LOG_IDS` set to `1` or `true` the line is printed whole, as it
 * always was. The way an error line starts in the journal, and the rows of mails that were dropped or failed, stay as
 * they are.
 */
class AuditPrintedLineTest {
    private val setting = "ANDVARI_AUDIT_LOG_IDS"
    private val post = HttpMethod.Post

    /** One audit row as the database keeps it. */
    private class Row(val type: String, val userId: String?, val deviceId: String?, val ip: String?, val meta: String?)

    private fun rows(s: Services): List<Row> = s.db.read { c ->
        c.queryAll("SELECT type,userId,deviceId,ip,meta FROM audit ORDER BY id") {
            Row(it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5))
        }
    }

    /** Every line printed under `andvari.audit` while [block] runs, in order. */
    private inline fun printedDuring(block: () -> Unit): List<String> {
        val journal = LoggerFactory.getLogger("andvari.audit") as Logger
        val lines = ListAppender<ILoggingEvent>().also { it.start() }
        journal.addAppender(lines)
        try {
            block()
        } finally {
            journal.detachAppender(lines)
        }
        return lines.list.map { it.formattedMessage }
    }

    private fun typeOf(line: String): String? = WireJson.json.parseToJsonElement(line).jsonObject["type"]?.jsonPrimitive?.content

    /** A test server's settings as the environment gives them, with [extra] set as well. */
    private fun fromEnv(vararg extra: Pair<String, String>): Config {
        val dir = TestKit.tempDir()
        val env = mapOf(
            "ANDVARI_CANONICAL_ORIGIN" to TestKit.ORIGIN,
            // Real bytes, not zeros: an address hash keyed with all zeros trips the test run's zero-key watch.
            "ANDVARI_ENUM_SECRET" to Bytes.toB64(ByteArray(32) { 7 }),
            "ANDVARI_DB" to File(dir, "andvari.db").path,
            "ANDVARI_BLOB_DIR" to File(dir, "blobs").path,
            "ANDVARI_TEST_MODE" to "1",
            "ANDVARI_MAIL_SINK" to File(dir, "mail").path,
            "ANDVARI_MIN_KDF_OPS" to "0",
            "ANDVARI_MIN_KDF_MEM" to "0",
        ) + extra
        return Config.fromEnv({ env[it] }, {})
    }

    /** The lines [s] prints for one sign-in record with every id set, written straight through its audit. */
    private fun printedSignIn(s: Services, userId: String, deviceId: String, ip: String): List<String> =
        printedDuring { s.db.tx { c -> s.audit.on(c, "login", userId, deviceId, ip, "new_device") } }.filter { typeOf(it) == "login" }

    /**
     * Unset, blank, `0` or `false`, and a server made in code as the tests make theirs: the printed line holds `audit` and
     * `type` only, while the record's row still holds the account id, the device id, the address and `meta`.
     */
    @Test
    fun byDefault_thePrintedLineKeepsTheTypeOnly_whileTheRowKeepsEverything() {
        val servers = listOf(
            "unset" to { fromEnv() },
            "blank" to { fromEnv(setting to " ") },
            "0" to { fromEnv(setting to "0") },
            "false" to { fromEnv(setting to "false") },
            "made in code" to { TestKit.config() },
        )
        for ((what, config) in servers) {
            val s = TestKit.services(config())
            val a = TestKit.seedAccount(s, "default@example.com")
            val device = uuid()
            val ip = randomIp()
            assertEquals(listOf("""{"audit":true,"type":"login"}"""), printedSignIn(s, a.userId, device, ip), what)
            val row = rows(s).single { it.type == "login" }
            assertEquals(listOf(a.userId, device, ip, "new_device"), listOf(row.userId, row.deviceId, row.ip, row.meta), "$what: the row")
            s.close()
        }
    }

    /**
     * By default no line printed during a whole run holds an account id, a device id, an address a request came from, an
     * email address, or the start of an email address hash, plain or keyed. The run: the instance is set up, a sign-up's
     * first steps are taken, a member signs in on a second device and removes the first device from it, and the member's
     * account is disabled from the admin routes. The rows in the database still hold the ids.
     */
    @Test
    fun byDefault_noPrintedLineOfAWholeRun_holdsAnIdAnAddressOrAnAddressHash() = testApplication {
        val s = TestKit.services(TestKit.config(mode = "open"))
        application { andvariModule(s) }
        val c = client
        val newcomer = "newcomer@example.com"
        lateinit var op: Me
        lateinit var me: Me
        lateinit var second: SessionResponse
        val printed = printedDuring {
            op = Flow.finishSetup(c, s)
            assertEquals(202, c.call(post, "/api/v1/signup/start", """{"email":"$newcomer","ageConfirmed":true}""").status.value)
            assertEquals("bad_code", c.call(post, "/api/v1/signup/verify", """{"email":"$newcomer","code":"000001"}""").errorCode())
            me = Flow.member(c, s, "member@example.com")
            second = c.login(me)
            val removed = c.proved(post, "/api/v1/account/devices/${me.deviceId}/revoke", """{"currentAuthKey":"${me.authKey}"}""", second.accessToken, s = s)
            assertEquals(200, removed.status.value, removed.bodyAsText())
            val disabled = c.proved(post, "/api/v1/admin/accounts/${me.userId}/disable", """{"reason":"other","currentAuthKey":"${op.authKey}"}""", op.token, s = s)
            assertEquals(200, disabled.status.value, disabled.bodyAsText())
        }
        val all = rows(s)
        // Every record of the run was printed, so the checks below look at real lines.
        val printedTypes = printed.mapNotNull { typeOf(it) }.toSet()
        assertTrue(printedTypes.containsAll(all.map { it.type }), "rows ${all.map { it.type }}, printed $printedTypes")
        // The rows keep the ids: the sign-in and the removal name the account, the device and the address.
        for (type in listOf("login", "account_device_revoke")) {
            val row = all.single { it.type == type }
            assertEquals(listOf(me.userId, second.deviceId), listOf(row.userId, row.deviceId), "$type: the row")
            assertTrue(row.ip != null, "$type: the row keeps the address")
        }
        val ids = s.db.read { db -> db.queryAll("SELECT userId FROM users") { it.getString(1) } + db.queryAll("SELECT deviceId FROM devices") { it.getString(1) } }
            .toSet() + all.flatMap { listOfNotNull(it.userId, it.deviceId) }
        val ips = all.mapNotNull { it.ip }.toSet()
        val addresses = listOf(op.email, me.email, newcomer)
        val hashes = addresses.map { Grammar.emailNorm(it)!! }.flatMap { listOf(sha256Hex(it), s.config.addressHash(it)) }.map { it.take(8) }.toSet()
        val leaks = printed.flatMap { line ->
            val o = WireJson.json.parseToJsonElement(line).jsonObject
            val type = o["type"]?.jsonPrimitive?.content
            listOf("userId", "deviceId", "ip").filter { it in o }.map { "$type prints the field $it" } +
                listOfNotNull(
                    "$type prints an account or device id".takeIf { ids.any { id -> id in line } },
                    "$type prints an address a request came from".takeIf { ips.any { ip -> ip in line } },
                    "$type prints an email address".takeIf { addresses.any { a -> line.contains(a, ignoreCase = true) } },
                    "$type prints the start of an email address hash".takeIf { hashes.any { h -> h in line } },
                )
        }.distinct()
        assertEquals(emptyList(), leaks, leaks.joinToString("\n"))
    }

    /** `1` or `true` (any case, spaces around ignored): the line is printed whole, exactly as before. */
    @Test
    fun withTheSettingOn_theLineIsPrintedWhole_asBefore() {
        for (value in listOf("1", "true", " TRUE ")) {
            val s = TestKit.services(fromEnv(setting to value))
            val a = TestKit.seedAccount(s, "whole@example.com")
            val device = uuid()
            val ip = randomIp()
            val whole = buildJsonObject {
                put("audit", true)
                put("type", "login")
                put("userId", a.userId)
                put("deviceId", device)
                put("ip", ip)
                put("meta", "new_device")
            }.toString()
            assertEquals(listOf(whole), printedSignIn(s, a.userId, device, ip), "set to '$value'")
            s.close()
        }
    }

    /**
     * With the setting on, the lines of a sign-up's first steps are printed whole, and each line's `meta` is its row's:
     * the keyed value of a start's row or the count of a wrong code's row, never the start of the address's plain hash.
     */
    @Test
    fun withTheSettingOn_aSignUpsLines_carryTheirRowsMeta_neverThePlainHash() = testApplication {
        val s = TestKit.services(fromEnv(setting to "1", "ANDVARI_SIGNUP_MODE" to "open", "ANDVARI_SIGNUP_SECRET" to Bytes.toB64(ByteArray(32) { 9 })))
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val addresses = listOf("first@example.com", "second@example.com")
        val printed = printedDuring {
            for (a in addresses) {
                assertEquals(202, c.call(post, "/api/v1/signup/start", """{"email":"$a","ageConfirmed":true}""").status.value)
                assertEquals("bad_code", c.call(post, "/api/v1/signup/verify", """{"email":"$a","code":"000001"}""").errorCode())
            }
            // A wrong code is counted per caller (each request here comes from a caller of its own), and its row is
            // written, and printed, at the flush.
            s.failureRows.flush()
        }
        val plain = addresses.map { sha256Hex(Grammar.emailNorm(it)!!).take(8) }
        for (type in listOf("signup_start", "signup_verify_fail")) {
            val metas = printed.map { WireJson.json.parseToJsonElement(it).jsonObject }
                .filter { it["type"]?.jsonPrimitive?.content == type }
                .map { it["meta"]?.jsonPrimitive?.content }
            val stored = rows(s).filter { it.type == type }.map { it.meta }
            assertEquals(addresses.size, stored.size, "$type: one row per address")
            assertEquals(stored, metas, "$type: each printed line's meta is its row's")
            for (m in metas) assertTrue(plain.none { p -> p in m.orEmpty() }, "$type: '$m' holds the start of a plain hash")
        }
    }

    /**
     * A failure of a caller who proved nothing is counted, and its row is written at the flush through the same printer as
     * every other row. Two wrong sign-up codes from one caller, then the flush: with the setting off the line is the type
     * alone; with it on, the line carries the address and the `meta` (`count=2`) of its row.
     */
    @Test
    fun aCountedFailureRow_printedAtTheFlush_isTheTypeAloneByDefault_andCarriesItsRowsIpAndMetaWithTheSettingOn() {
        val signUpEnv = "ANDVARI_SIGNUP_SECRET" to Bytes.toB64(ByteArray(32) { 9 })
        for (on in listOf(false, true)) testApplication {
            val s = TestKit.services(if (on) fromEnv(setting to "1", signUpEnv) else fromEnv(signUpEnv))
            application { andvariModule(s) }
            val c = client
            Flow.finishSetup(c, s)
            val caller = randomIp()
            val printed = printedDuring {
                repeat(2) {
                    val wrong = c.call(post, "/api/v1/signup/verify", """{"email":"counted@example.com","code":"000001"}""", ip = caller)
                    assertEquals("bad_code", wrong.errorCode())
                }
                s.failureRows.flush()
            }.filter { typeOf(it) == "signup_verify_fail" }
            val row = rows(s).single { it.type == "signup_verify_fail" }
            assertEquals("count=2", row.meta, "on=$on: the two wrong codes are one counted row")
            assertTrue(row.ip != null, "on=$on: the counted row keeps the caller's address")
            val expected = if (!on) {
                """{"audit":true,"type":"signup_verify_fail"}"""
            } else {
                buildJsonObject {
                    put("audit", true)
                    put("type", "signup_verify_fail")
                    put("ip", row.ip)
                    put("meta", row.meta)
                }.toString()
            }
            assertEquals(listOf(expected), printed, "on=$on: the printed lines of the counted row")
        }
    }

    /** The env check knows the setting as a switch, and a value that is neither on nor off stops the start, as for every switch. */
    @Test
    fun theSetting_isKnownToTheEnvCheck_andAValueNeitherOnNorOff_stopsTheStart() {
        assertTrue(setting in Config.KNOWN_ENV, "$setting is not among the settings the env check knows")
        assertTrue(setting in Config.BOOL_ENV, "$setting is not checked as a switch")
        for (good in listOf("1", "true", "0", "false")) assertEquals(emptyList(), Config.envLint(mapOf(setting to good)), good)
        assertTrue(Config.envLint(mapOf(setting to "yes")).any { it.startsWith("invalid $setting") }, "the env check takes 'yes'")
        val refused = assertFailsWith<ConfigError> { fromEnv(setting to "yes") }.message!!
        assertTrue("$setting='yes'" in refused && "neither on nor off" in refused, refused)
    }

    /** An error line in the journal still starts with the date, the time to the millisecond and ERROR, as the shipped settings print it. */
    @Test
    fun anErrorLineInTheJournal_stillStartsWithTheTimeAndError() {
        val context = LoggerContext()
        try {
            JoranConfigurator().also { it.context = context }.doConfigure(javaClass.classLoader.getResource("logback.xml")!!)
            val root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
            @Suppress("UNCHECKED_CAST")
            val console = root.getAppender("STDOUT") as OutputStreamAppender<ILoggingEvent>
            val line = console.encoder.encode(LoggingEvent(Logger::class.java.name, root, Level.ERROR, "unhandled", null, null)).decodeToString()
            assertTrue(Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} ERROR ").containsMatchIn(line), line)
        } finally {
            context.stop()
        }
    }

    /** A mail over its address's cap still leaves an `email_dropped` row, and a mail refused or past its time an `email_failed` row. */
    @Test
    fun droppedAndFailedMails_stillLeaveTheirRows() {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        s.mailTransport = MailTransport { SendResult.Permanent("rejected") }
        fun count(type: String, meta: String) = s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE type=? AND meta=?", type, meta) }
        var queued = 0
        while (queued < 100 && s.db.tx { c -> s.mail.enqueue(c, "account_deleted", "capped@example.com", Mail.Ctx(null, clock.now())) }) queued++
        assertTrue(queued in 1..99, "queued $queued before the cap")
        assertEquals(1L, count("email_dropped", "template=account_deleted"))
        s.mail.drain()
        assertEquals(queued.toLong(), count("email_failed", "template=account_deleted class=rejected"))
        s.db.tx { c -> s.mail.enqueue(c, "account_deleted", "late@example.com", Mail.Ctx(null, clock.now())) }
        clock.advance(2 * Clock.DAY_MS)
        s.mail.drain()
        assertEquals(1L, count("email_failed", "template=account_deleted reason=expired"))
        s.close()
    }
}
