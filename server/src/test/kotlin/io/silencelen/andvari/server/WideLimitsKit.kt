package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Helpers for the tests of the wide rate limits, the hashing queue, the stranger-mail caps, the counted failure rows and
 * the limiter's memory. Nothing here names a new API: those live in [WideLimitsSeam] only. The constants here are
 * decisions these tests hold the code to, not alignment points.
 */
object WideKit {
    private val post = HttpMethod.Post

    // ---- Decisions ------------------------------------------------------------------------------------------------

    /**
     * The answer to a request that needs a hash while the hashing queue is full: `429 rate_limited` with `Retry-After`.
     * Spec 03 §0.1 gives every route `429 rate_limited` with `Retry-After`, and every client already waits and retries
     * on it; `503` is spec 03's answer for a stalled mail outbox (`mail_unavailable`) on two routes only, and a client
     * would read it as that.
     */
    const val BUSY_STATUS = 429
    const val BUSY_ERROR = "rate_limited"

    /** The longest `Retry-After` a full hashing queue may name, in seconds: it lasts as long as a few hashes, not minutes. */
    const val BUSY_RETRY_AFTER_MAX_S = 60L

    /**
     * The mails a request with no proof can cause, to an address its sender only typed: the sign-up code and the notice
     * to an existing account (`POST /signup/start`), a recovery request's code and the notice to a private-posture
     * account (`POST /recovery/requests`). They share the server-wide hourly caps. Every other mail (a new device, a
     * changed password, a recovery applied, two-step sign-in changes, a removed device, an account disabled or
     * deleted, a request opened or cancelled, the sign-in upgrade) follows something the member or the operator did,
     * and none of these caps touches it. The code mail of a recovery request taken by a mailbox value is not one of
     * them either: only a reader of the mailbox has the value.
     */
    val STRANGER_MAILS = setOf("signup_code", "signup_existing", "recovery_request_code", "recovery_request_private")

    /**
     * Audit kinds written only for a caller who proved nothing. Each is counted (one record per caller per period, with
     * a count), so no route writes one of them straight, once per request.
     */
    val ONLY_UNAUTH_FAILURE_KINDS = listOf("signup_verify_fail", "recovery_self_verify_fail", "recovery_request_verify_fail")

    /** A /48 is worth at most this many /64s of any bucket: its budget is at most this times the /64 one. */
    const val MAX_WIDE_FACTOR = 64

    /** The hashing queue's bound must fit far inside the server's blocking threads (64 by default) and still let real work wait. */
    const val QUEUE_BOUND_MAX = 32

    /** The default stranger-mail cap per hour may be at most this (the open-instance flood was about 200,000 an hour). */
    const val STRANGER_MAIL_CAP_MAX = 1_000

    /** The limiter and the failure counting may hold at most this many entries: the tests' flood must overrun it. */
    const val MEMORY_BOUND_MAX = 150_000

    /**
     * The limiter must hold at least this many windows: a busy server keeps windows per device and route, and a bound
     * far below its honest use would evict live budgets every minute, which is a limit given away.
     */
    const val LIMITER_BOUND_MIN = 20_000

    /** The failure counting must hold at least this many callers before it evicts. */
    const val FAILURE_ENTRIES_MIN = 1_000

    /** Counted failure rows: the longest period (an operator must see a flood within the hour). */
    const val FAILURE_PERIOD_MAX_MS = Clock.HOUR_MS

    // ---- Addresses ------------------------------------------------------------------------------------------------

    private fun h(n: Int) = Integer.toHexString(n and 0xffff)

    /** An IPv6 address in `2001:db8:<net48>::/48`, in the /64 whose fourth group is [sub] ([sub]'s high byte is its /56). */
    fun v6(net48: Int, sub: Int, host: Int = 1): String = "2001:db8:${h(net48)}:${h(sub)}::${h(host)}"

    /** The /64 number [i] (0 to 65,535) of the /48 [net48], spread so that consecutive numbers fall in different /56s. */
    fun spread64(net48: Int, i: Int): String = v6(net48, ((i % 256) shl 8) or (i / 256))

    /** The /64 number [j] (0 to 255) inside /56 number [n56] (0 to 255) of the /48 [net48]. */
    fun in56(net48: Int, n56: Int, j: Int): String = v6(net48, (n56 shl 8) or j)

    /** An address in a /48 of its own for each [i]. */
    fun distinct48(i: Int): String = v6(0x4000 + i, 1)

    /** A distinct IPv4 address for each [i] (up to about 15 million). */
    fun v4(i: Int): String = "10.${(i / 62_500) % 250 + 1}.${(i / 250) % 250 + 1}.${i % 250 + 1}"

    /** The IPv4-mapped IPv6 form of [v4] ([i]). */
    fun mapped4(i: Int): String = "::ffff:" + v4(i)

    // ---- Answers --------------------------------------------------------------------------------------------------

    /** Status, headers (without the date) and body: everything a caller can compare. */
    suspend fun shape(r: HttpResponse): String =
        "${r.status.value} ${r.headers.entries().filter { it.key != "Date" }.sortedBy { it.key }} ${r.bodyAsText()}"

    fun retryAfter(r: HttpResponse): Long? = r.headers["Retry-After"]?.toLongOrNull()

    /** A refusal by a rate budget of [windowMs]: `429 rate_limited` naming a wait of 1 second up to the window. */
    suspend fun assertRefusedByBudget(r: HttpResponse, windowMs: Long, what: String) {
        assertEquals(429, r.status.value, "$what: ${r.bodyAsText()}")
        assertEquals("rate_limited", r.errorCode(), what)
        val wait = retryAfter(r)
        assertNotNull(wait, "$what: no Retry-After")
        assertTrue(wait in 1..((windowMs + 999) / 1000), "$what: Retry-After $wait for a window of $windowMs ms")
    }

    /** The full hashing queue's answer (see [BUSY_STATUS]). */
    suspend fun assertBusy(r: HttpResponse, what: String) {
        assertEquals(BUSY_STATUS, r.status.value, "$what: ${r.bodyAsText()}")
        assertEquals(BUSY_ERROR, r.errorCode(), what)
        val wait = retryAfter(r)
        assertNotNull(wait, "$what: no Retry-After")
        assertTrue(wait in 1..BUSY_RETRY_AFTER_MAX_S, "$what: Retry-After $wait")
    }

    /** Waits on real time (never the test's virtual time) until [cond] holds, failing after [timeoutMs]. */
    suspend fun waitUntil(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        val ok = withContext(Dispatchers.Default) {
            runCatching { withTimeout(timeoutMs) { while (!cond()) delay(10) } }.isSuccess
        }
        if (!ok) fail("timed out waiting for: $what")
    }

    // ---- Requests -------------------------------------------------------------------------------------------------

    /** A sign-in body with no proof header: refused `401` after one cheap check, for any address. */
    fun loginNoProof(email: String) =
        """{"email":"$email","device":{"platform":"linux","name":"test laptop","deviceSecret":"${b32()}"}}"""

    /**
     * A route family: the per-caller buckets named [buckets] that one request of [send] draws, all of them, before it
     * does anything an address could tell apart. [send] makes request number [i] from [ip]; under budget its answer is
     * never `429`.
     */
    class Family(val label: String, val buckets: List<String>, val send: suspend (HttpClient, String, Int) -> HttpResponse)

    val AAAA16 = "AAAAAAAAAAAAAAAAAAAAAA"

    /** The routes without a session whose work costs the server something: a hash, a verify, a row or a mail. */
    val FAMILIES: List<Family> = listOf(
        Family("prelogin", listOf("prelogin")) { c, ip, i -> c.call(post, "/api/v1/auth/prelogin", """{"email":"p$i@example.com"}""", ip = ip) },
        Family("login", listOf("login")) { c, ip, i -> c.call(post, "/api/v1/auth/login", loginNoProof("l$i@example.com"), ip = ip) },
        Family("recovery_verify", listOf("recovery_verify")) { c, ip, i -> c.call(post, "/api/v1/recovery/self/verify", """{"email":"r$i@example.com"}""", ip = ip) },
        Family("recovery_commit", listOf("recovery_commit")) { c, ip, _ -> c.call(post, "/api/v1/recovery/self/commit", "{}", ip = ip) },
        Family("device_link_claim", listOf("device_link_claim")) { c, ip, _ -> c.call(post, "/api/v1/device-links/$AAAA16/claim", "{}", ip = ip) },
        Family("register", listOf("register")) { c, ip, _ -> c.call(post, "/api/v1/auth/register", "{}", ip = ip) },
        Family("signup_start", listOf("signup_start_ceiling", "signup_start", "signup_start_day")) { c, ip, i ->
            c.call(post, "/api/v1/signup/start", """{"email":"s$i@example.com","ageConfirmed":true}""", ip = ip)
        },
        Family("signup_verify", listOf("signup_verify")) { c, ip, i -> c.call(post, "/api/v1/signup/verify", """{"email":"v$i@example.com","code":"000000"}""", ip = ip) },
        Family("recovery_request", listOf("recovery_request")) { c, ip, _ -> c.call(post, "/api/v1/recovery/requests", "{}", ip = ip) },
        Family("recovery_request_verify", listOf("recovery_request_verify")) { c, ip, _ ->
            c.call(post, "/api/v1/recovery/requests/$AAAA16/verify", "{}", ip = ip)
        },
        Family("end_session", listOf("end_session")) { c, ip, _ -> c.call(post, "/api/v1/auth/end-session", "{}", ip = ip) },
    )

    fun family(label: String): Family = FAMILIES.single { it.label == label }

    /** The /[bits] budget of [name] on [s]'s server, failing when there is none. */
    fun budget(s: Services, name: String, bits: Int = 48): WideBudget =
        WideLimitsSeam.wideBudget(s.config, name, bits) ?: fail("no /$bits budget for the bucket $name")

    /** The smallest /[bits] budget among [f]'s buckets: what one wide prefix can send of [f] in one window. */
    fun familyBudget(s: Services, f: Family, bits: Int = 48): Int = f.buckets.minOf { budget(s, it, bits).limit }

    /** The longest window among [f]'s buckets: no refusal of [f] can name a longer wait. */
    fun familyWindow(s: Services, f: Family): Long = f.buckets.maxOf { budget(s, it).windowMs }

    /**
     * Sends [f] once from each address [ipOf] gives, numbering requests from [start], until the first `429` or [max]
     * requests; returns how many were answered without a `429` and the refusal (null if none came).
     */
    suspend fun admittedUntilRefused(
        c: HttpClient, f: Family, max: Int, start: Int = 0, ipOf: (Int) -> String,
    ): Pair<Int, HttpResponse?> {
        for (k in 0 until max) {
            val r = f.send(c, ipOf(k), start + k)
            if (r.status.value == 429) return k to r
        }
        return max to null
    }

    // ---- Audit ----------------------------------------------------------------------------------------------------

    fun rows(s: Services, kind: String): Long = s.db.read { c -> c.count("SELECT COUNT(*) FROM audit WHERE type=?", kind) }

    fun rowsOf(s: Services, kind: String, userId: String): Long =
        s.db.read { c -> c.count("SELECT COUNT(*) FROM audit WHERE type=? AND userId=?", kind, userId) }

    fun metas(s: Services, kind: String): List<String?> =
        s.db.read { c -> c.queryAll("SELECT meta FROM audit WHERE type=? ORDER BY id", kind) { it.getString(1) } }

    /** The failures of [kind] on record: the sum of what each of its rows stands for. */
    fun failuresOnRecord(s: Services, kind: String): Long = metas(s, kind).sumOf { WideLimitsSeam.failuresOnRow(it) }

    // ---- Mail -----------------------------------------------------------------------------------------------------

    /** Every message the server has sent so far (the sink, after draining the whole outbox): (template, recipient, text). */
    fun sent(s: Services): List<Triple<String, String, String>> {
        while (s.mail.drain() > 0) { /* one pass sends at most a batch */ }
        return Flow.sink(s)
    }

    fun sentOf(s: Services, template: String): Int = sent(s).count { it.first == template }

    fun queued(s: Services): Long = s.db.read { c -> c.count("SELECT COUNT(*) FROM mail_outbox") }

    // ---- Sources --------------------------------------------------------------------------------------------------

    fun mainSources(): List<File> {
        val dir = listOf(File("src/main/kotlin"), File("server/src/main/kotlin")).firstOrNull { it.isDirectory }
            ?: fail("server/src/main/kotlin not found from ${File(".").absolutePath}")
        return dir.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
    }

    /** [text] without its comments (line and block), kept line for line so line numbers still match. */
    fun stripComments(text: String): List<String> {
        val out = StringBuilder()
        var i = 0
        var inBlock = false
        var inString = false
        while (i < text.length) {
            val ch = text[i]
            val next = if (i + 1 < text.length) text[i + 1] else ' '
            when {
                inBlock -> {
                    if (ch == '*' && next == '/') { inBlock = false; i += 2; continue }
                    if (ch == '\n') out.append('\n')
                }
                inString -> {
                    out.append(ch)
                    if (ch == '\\') { if (i + 1 < text.length) out.append(next); i += 2; continue }
                    if (ch == '"' || ch == '\n') inString = false
                }
                ch == '/' && next == '*' -> { inBlock = true; i += 2; continue }
                ch == '/' && next == '/' -> { while (i < text.length && text[i] != '\n') i++; continue }
                ch == '\'' -> {
                    // A character literal ('x' or an escape such as '\n'), copied as it is so its quote starts no string.
                    val end = text.indexOf('\'', i + if (next == '\\') 3 else 2)
                    if (end in (i + 1)..(i + 8)) { out.append(text, i, end + 1); i = end + 1; continue }
                    out.append(ch)
                }
                ch == '"' -> { inString = true; out.append(ch) }
                else -> out.append(ch)
            }
            i++
        }
        return out.toString().split('\n')
    }

    /** A bucket kept per caller address, as defined in the server's sources. */
    class IpBucket(val file: String, val line: Int, val name: String, val factory: String, val limitText: String)

    private val IP_FACTORY = Regex("""\bBucket\.(ipPerMinute|ipPerHour|ipPerDay)\(\s*"([a-z0-9_]+)"\s*,\s*([^)]*?)\s*\)""")

    fun ipBuckets(): List<IpBucket> = mainSources().flatMap { f ->
        stripComments(f.readText()).flatMapIndexed { i, line ->
            IP_FACTORY.findAll(line).map { m -> IpBucket(f.name, i + 1, m.groupValues[2], m.groupValues[1], m.groupValues[3]) }.toList()
        }
    }

    fun windowOf(factory: String): Long = when (factory) {
        "ipPerMinute" -> Clock.MINUTE_MS
        "ipPerHour" -> Clock.HOUR_MS
        "ipPerDay" -> Clock.DAY_MS
        else -> fail("unknown factory $factory")
    }

    /** The /64 limit a definition names: an integer, or the sign-in rate the configuration holds. */
    fun limitOf(b: IpBucket, config: Config): Int =
        b.limitText.toIntOrNull()
            ?: if (b.limitText.endsWith("loginRatePerMin")) config.loginRatePerMin
            else fail("${b.file}:${b.line}: a limit this test cannot read: ${b.limitText}")
}
