package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod
import java.util.concurrent.CountDownLatch

/**
 * THE ONE PLACE where the tests of the wide rate limits, the hashing queue, the mail caps for strangers, the counted
 * failure rows and the limiter's memory bound name an API that the code under test adds.
 *
 * Every right-hand side below marked PLACEHOLDER was chosen before the code existed. Whoever builds it replaces each one
 * with the real call or value and changes nothing else in these tests: no assertion, no constant, no input. What each
 * entry must MEAN is written above it; a real API that cannot keep that meaning is a question for a written security
 * review, not an edit here. The exact numbers are the builder's to choose; the tests check their shape and their bounds.
 *
 * Until the code lands, this file is the only reason the test set does not compile.
 */
object WideLimitsSeam {
    // ---- 1. Budgets per wide IPv6 prefix ---------------------------------------------------------------------------

    /**
     * The budget kept per IPv6 /[prefixBits] (48, or 56 when the server keeps one) beside the per-caller budget of the
     * bucket named [bucketName] (a bucket kept per caller address, `Bucket.ipPer*`), on the server configured by
     * [config]; null when the server keeps no budget at that prefix for that bucket.
     *
     * A request from an IPv6 caller draws the bucket's /64 budget AND its /48 budget (and its /56 budget when there is
     * one); it is refused `429 rate_limited` with `Retry-After` when any of them is spent, before anything else of the
     * request is looked at. Different /48s never share a budget. An IPv4 caller (an IPv4-mapped IPv6 address included)
     * draws only its per-address budget, as before. The window is the bucket's own window.
     *
     * PLACEHOLDER: `WideBuckets.of(config, bucketName, prefixBits)?.let { WideBudget(it.limit, it.windowMs) }`.
     */
    fun wideBudget(config: Config, bucketName: String, prefixBits: Int): WideBudget? =
        WideBuckets.of(config, bucketName, prefixBits)?.let { WideBudget(it.limit, it.windowMs) }

    /**
     * The name of the ONE function that turns a caller's address into the limiter keys of its per-caller budgets (the
     * /64 and the wide prefixes together), and the source files of `server/src/main` allowed to call it. Every route
     * that draws a per-caller budget goes through those files, so no route can draw the /64 budget and skip the wide
     * ones. List only the file that defines the function and the file(s) holding the one shared draw.
     *
     * PLACEHOLDERS: `"rateKeyOf"` and `setOf("Net.kt", "Api.kt")`.
     */
    const val CALLER_KEY_FUNCTION: String = "rateKeyOf"
    val CALLER_KEY_FILES: Set<String> = setOf("Net.kt", "Api.kt")

    // ---- 2. The hashing queue ---------------------------------------------------------------------------------------

    /**
     * One request with no session that runs exactly ONE Argon2id hash on the server for any address, known or not, and
     * whose usual answer to these inputs (a made-up key) is `401`. [email] is the address it names, [ip] the caller's
     * address (`X-Forwarded-For`).
     *
     * PLACEHOLDER: the kit's old road, `POST /api/v1/recovery/self/verify {email, recoveryAuthKey}`. If that road is gone
     * at the code under test, name the route that still hashes for a stranger (the legacy upgrade's verify, row 95).
     */
    suspend fun hashingRequest(c: HttpClient, email: String, ip: String): HttpResponse =
        c.call(HttpMethod.Post, "/api/v1/recovery/self/verify", """{"email":"$email","recoveryAuthKey":"${b32()}"}""", ip = ip)

    /**
     * From now on every Argon2id operation of the server, once it holds one of the [ServerCrypto.ARGON2_PERMITS] slots,
     * waits until [gate] is counted down before it hashes (and then hashes as usual). Operations waiting for a slot
     * wait as they always do. Test-only; never set in production.
     *
     * PLACEHOLDER: `ServerCrypto.holdForTests = gate`.
     */
    fun holdHashes(gate: CountDownLatch) {
        ServerCrypto.holdForTests = gate
    }

    /** Ends [holdHashes]: operations started afterwards hash at once. PLACEHOLDER: `ServerCrypto.holdForTests = null`. */
    fun stopHoldingHashes() {
        ServerCrypto.holdForTests = null
    }

    /** Argon2id operations holding a slot right now. PLACEHOLDER: `ServerCrypto.runningNow()`. */
    fun hashesRunning(): Int = ServerCrypto.runningNow()

    /** Argon2id operations waiting for a slot right now (not counting those holding one). PLACEHOLDER: `ServerCrypto.waitingNow()`. */
    fun hashesWaiting(): Int = ServerCrypto.waitingNow()

    /**
     * The most Argon2id operations the server lets WAIT for a slot, over every route and caller together. A request that
     * needs a hash while this many already wait is refused at once (see `WideKit.BUSY_STATUS`) and runs no hash.
     *
     * PLACEHOLDER: `ServerCrypto.ARGON2_QUEUE_MAX`.
     */
    fun hashQueueBound(): Int = ServerCrypto.ARGON2_QUEUE_MAX

    // ---- 3. Mail caps for mails a stranger can cause ----------------------------------------------------------------

    /**
     * [base] with every server-wide hourly cap on the mails a request with no proof can cause (`WideKit.STRANGER_MAILS`)
     * set to [perHour] mails per hour (per template, or for all of them together: the tests hold either).
     *
     * PLACEHOLDER: `base.withStrangerMailPerHour(perHour)`.
     */
    fun withStrangerMailCap(base: Config, perHour: Int): Config = base.withStrangerMailPerHour(perHour)

    /** The cap a server gets when the operator sets nothing. PLACEHOLDER: `TestKit.config().strangerMailPerHour`. */
    fun defaultStrangerMailCap(): Int = TestKit.config().strangerMailPerHour

    /**
     * The audit kind of the record that tells the operator a stranger-mail cap was reached: written at most once per cap
     * per hour, never once per mail left unsent. It names no account and no address. (If the code reuses
     * `email_dropped` for it, write that here.)
     *
     * PLACEHOLDER: `"mail_cap_reached"`.
     */
    const val MAIL_CAP_TRACE_KIND: String = "mail_cap_reached"

    // ---- 4. Counted failure rows -----------------------------------------------------------------------------------

    /**
     * The period over which unauthenticated failures of one kind from one caller are counted into one record. The
     * caller is keyed by its WIDEST per-caller key (the /48 of an IPv6 caller, the address of an IPv4 one), so a caller
     * cannot multiply the records by moving between the /64s of its /48.
     *
     * PLACEHOLDER: `FailureRows.PERIOD_MS`.
     */
    val FAILURE_PERIOD_MS: Long = FailureRows.PERIOD_MS

    /**
     * Writes every count not yet on record to the audit table. This must be the same function the server's own
     * background work calls, so what the tests see is what an operator gets.
     *
     * PLACEHOLDER: `s.failureRows.flush()`.
     */
    fun flushFailureRows(s: Services) {
        s.failureRows.flush()
    }

    /**
     * How many failures one audit row of a counted kind stands for, read from its `meta` (a row written for a single
     * failure stands for 1).
     *
     * PLACEHOLDER: `FailureRows.countOf(meta)`.
     */
    fun failuresOnRow(meta: String?): Long = FailureRows.countOf(meta)

    /**
     * Records one unauthenticated failure of [kind] from the caller [ip], exactly as a route records one (whatever
     * transaction the route would use). Used only to measure the memory the counting holds.
     *
     * PLACEHOLDER: `s.failureRows.note(kind, ip)`.
     */
    fun noteFailure(s: Services, kind: String, ip: String) {
        s.failureRows.note(kind, ip)
    }

    /** Entries the counting holds in memory right now. PLACEHOLDER: `s.failureRows.size()`. */
    fun failureEntriesHeld(s: Services): Int = s.failureRows.size()

    /** The most entries the counting can hold at any moment. PLACEHOLDER: `FailureRows.MAX_KEYS`. */
    val FAILURE_ENTRIES_BOUND: Int = FailureRows.MAX_KEYS

    // ---- 5. The limiter's memory -----------------------------------------------------------------------------------

    /**
     * The most windows one [RateLimiter] can hold at any moment, its amortised sweep's slack included (for example a cap
     * plus the number of draws between two sweeps).
     *
     * PLACEHOLDER: `RateLimiter.MAX_KEYS + RateLimiter.PRUNE_EVERY`.
     */
    val LIMITER_BOUND: Int = RateLimiter.MAX_KEYS + RateLimiter.PRUNE_EVERY
}

/** A budget: [limit] calls per [windowMs]. */
class WideBudget(val limit: Int, val windowMs: Long)
