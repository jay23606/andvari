package io.silencelen.andvari.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.route
import io.silencelen.andvari.core.model.wire.Caller
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireOk
import io.silencelen.andvari.core.model.wire.WirePlatform
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer

/** What a bucket's budget belongs to (spec 03 §0.2). */
enum class BucketKey {
    /** The caller's address (an IPv6 client by its /64): the routes that need no session. */
    IP,

    /**
     * The session's device (`devices.deviceId`, which a refresh keeps), with a second budget per account of
     * [Bucket.ACCOUNT_CEILING_TIMES] times the device's: every route that needs a session.
     */
    DEVICE,

    /** A key the route gives itself (a hash of the typed address), drawn with `take(bucket, keySuffix)`. */
    GIVEN,
}

/**
 * A rate bucket (spec 03 §0.1, §0.2): [limit] calls per [windowMs] under [key]. [name] is the bucket's name in the
 * index; routes that share a name share the budget.
 *
 * A bucket of a route that needs a session is kept per device: a session spends only its own device's budget, so a
 * session in the wrong hands cannot keep the account's owner from a route on any other device. (Until 2026-11-17 these
 * buckets were kept per account, and five requests an hour from a held session kept the owner from deleting the
 * account on every device.) Beside it, every such bucket keeps a ceiling per account, [accountCeiling], because a
 * device is made by every sign-in with the password and the server holds no cap on an account's devices: without it,
 * whoever has the password could multiply any budget, the password checks (Argon2id, four at a time server-wide)
 * among them. The ceiling is drawn only by calls the device's own budget admitted, so a device refused by its own
 * budget spends nothing of the account's, and a call the ceiling refuses is given back to the device. One device can put at most twice its limit into one window of the ceiling
 * (the windows are fixed, and a burst at the end of one device window and the start of the next lands in one ceiling
 * window), so at four times the limit a held session leaves the other devices at least two devices' budgets.
 */
data class Bucket(val name: String, val limit: Int, val windowMs: Long, val key: BucketKey) {
    /** The second budget per account of a [BucketKey.DEVICE] bucket, in the same window; null for the others. */
    val accountCeiling: Int? get() = if (key == BucketKey.DEVICE) limit * ACCOUNT_CEILING_TIMES else null

    companion object {
        /** A device bucket's ceiling per account, as a multiple of its limit per device (see [Bucket]). */
        const val ACCOUNT_CEILING_TIMES = 4

        fun ipPerMinute(name: String, n: Int) = Bucket(name, n, Clock.MINUTE_MS, BucketKey.IP)
        fun ipPerHour(name: String, n: Int) = Bucket(name, n, Clock.HOUR_MS, BucketKey.IP)
        fun ipPerDay(name: String, n: Int) = Bucket(name, n, Clock.DAY_MS, BucketKey.IP)
        fun devicePerMinute(name: String, n: Int) = Bucket(name, n, Clock.MINUTE_MS, BucketKey.DEVICE)
        fun devicePerHour(name: String, n: Int) = Bucket(name, n, Clock.HOUR_MS, BucketKey.DEVICE)
        fun devicePerDay(name: String, n: Int) = Bucket(name, n, Clock.DAY_MS, BucketKey.DEVICE)
        fun givenPerDay(name: String, n: Int) = Bucket(name, n, Clock.DAY_MS, BucketKey.GIVEN)

        /** The limiter key of [b]'s budget for one device, and the one of its ceiling for the device's account. */
        fun deviceKey(b: Bucket, deviceId: String) = "${b.name}:device:$deviceId"
        fun accountKey(b: Bucket, userId: String) = "${b.name}:account:$userId"
    }
}

/**
 * The budgets per wide IPv6 prefix (spec 03 §8). An IPv6 caller is kept per /64, and one routed /48 (common at hosting
 * providers) holds 65,536 of those, so beside every bucket kept per caller address ([BucketKey.IP]) the server keeps a
 * budget per /48: [TIMES] times the bucket's limit, in the bucket's own window, under the bucket's own name. A request
 * from an IPv6 caller draws its /64 budget and then its /48 budget ([drawCaller]); different /48s never share one. An
 * IPv4 caller, an IPv4-mapped IPv6 address included, draws only its budget per address, as before. No /56 budget is kept.
 */
object WideBuckets {
    /** The one wide prefix the server keeps a budget for. */
    const val PREFIX_BITS = 48

    /** A /48's budget as a multiple of one /64's: thirty-two subscribers' worth of any bucket. */
    const val TIMES = 32

    /** [limit] calls per [windowMs] for one wide prefix. */
    class Budget(val limit: Int, val windowMs: Long)

    /** The /[prefixBits] budget beside the bucket [b], or null when it has none (a bucket not kept per caller address). */
    fun forBucket(b: Bucket, prefixBits: Int = PREFIX_BITS): Budget? =
        if (b.key != BucketKey.IP || prefixBits != PREFIX_BITS) null else Budget(b.limit * TIMES, b.windowMs)

    /** The /[prefixBits] budget beside the per-caller bucket named [name] on a server configured by [config], or null. */
    fun of(config: Config, name: String, prefixBits: Int): Budget? =
        SharedBuckets.perCaller(config).firstOrNull { it.name == name }?.let { forBucket(it, prefixBits) }
}

/** A caller's widest rate key: the /48 of an IPv6 caller ([WideBuckets.PREFIX_BITS]), else its key per address. */
internal fun widestCallerKey(ip: String): String = rateKeyOf(ip, WideBuckets.PREFIX_BITS) ?: rateKeyOf(ip)

/**
 * One call admitted on a bucket kept per caller address: its draw on the caller's own key and on its wide prefix, given
 * back together ([giveBack]) when the route refuses before anything was sent.
 */
class CallerDraw internal constructor(private val limiter: RateLimiter, private val drawn: List<RateLimiter.Admitted>) {
    fun giveBack() = drawn.forEach { limiter.refund(it) }
}

/**
 * The one draw on a bucket kept per caller address, [b], for the caller [ip]: its own budget (an IPv6 caller by its /64,
 * [rateKeyOf]) first, then its /48 budget ([WideBuckets]). A call either budget refuses spends nothing on the other: a
 * /64 that spent its own budget never reaches the /48's, and a call the /48 refuses is given back to the /64, whose window
 * goes too when this call started it and it holds no other call ([RateLimiter.refund]): refused calls from fresh /64s add
 * no window to the limiter. Returns the admitted call, or the milliseconds until the refusing budget's window resets.
 */
internal fun RateLimiter.drawCaller(b: Bucket, ip: String): Pair<CallerDraw?, Long?> {
    require(b.key == BucketKey.IP) { "bucket ${b.name} is not kept per address" }
    val own = draw("${b.name}:${rateKeyOf(ip)}", b.limit, b.windowMs)
    val ownAdmitted = own.admitted ?: return null to own.waitMs
    val wide = WideBuckets.forBucket(b)
    val wideKey = rateKeyOf(ip, WideBuckets.PREFIX_BITS)
    if (wide == null || wideKey == null) return CallerDraw(this, listOf(ownAdmitted)) to null
    val w = draw("${b.name}:$wideKey", wide.limit, wide.windowMs)
    val wideAdmitted = w.admitted ?: run {
        refund(ownAdmitted)
        return null to w.waitMs
    }
    return CallerDraw(this, listOf(ownAdmitted, wideAdmitted)) to null
}

/**
 * Draw once on the [BucketKey.DEVICE] bucket [b] for [deviceId] of [userId]: the device's own budget first, and the
 * account's ceiling only when the device's admitted the call; when the ceiling refuses it, the device's is given back,
 * so a refused call spends nothing. Null when admitted, else the milliseconds to wait.
 *
 * The wait is never shorter than the real one: when the device's budget refuses while the account's ceiling is full as
 * well and lasts longer (the two windows start at different times), the wait is the ceiling's. Naming the device's alone
 * sent a client back while the ceiling would still refuse it.
 */
fun RateLimiter.drawDevice(b: Bucket, userId: String, deviceId: String): Long? = drawDeviceHeld(b, userId, deviceId).waitMs

/**
 * What one draw on a device bucket did ([drawDeviceHeld]): refused with [waitMs], or admitted in both the device's window
 * and the account's ceiling. [giveBack] returns it to the device's window only, once.
 */
class DeviceDraw internal constructor(
    private val limiter: RateLimiter, val waitMs: Long?,
    private val device: RateLimiter.Admitted?,
) {
    /**
     * The call is given back to the device's budget it was counted in, for a refusal that decided nothing about the caller
     * (an account deletion refused because a vault's log moved on). Good for one use, as [RateLimiter.refund] is.
     *
     * **The account's ceiling keeps the call, whatever the refusal**. A refusal that decided nothing
     * can still be one the caller produces at will (a deletion that leaves a leaf out is refused for a moved log), and the
     * work in front of it can be expensive (the password's hash, of which the server runs four at a time). So something
     * that is never given back always stands in front of that work: once the ceiling is spent, the next call is refused
     * before any of it runs. The ceiling is four times the device's budget, so an honest person's retries still pass.
     */
    fun giveBack() {
        device?.let { limiter.refund(it) }
    }
}

/** [drawDevice], keeping the admitted call so that a route can give it back ([DeviceDraw.giveBack]). */
fun RateLimiter.drawDeviceHeld(b: Bucket, userId: String, deviceId: String): DeviceDraw {
    require(b.key == BucketKey.DEVICE) { "bucket ${b.name} is not kept per device" }
    val device = Bucket.deviceKey(b, deviceId)
    val account = Bucket.accountKey(b, userId)
    val drawn = draw(device, b.limit, b.windowMs)
    val admitted = drawn.admitted ?: return DeviceDraw(this, maxOf(drawn.waitMs!!, waitIfFull(account, b.accountCeiling!!) ?: 0L), null)
    val ceiling = draw(account, b.accountCeiling!!, b.windowMs)
    // A call the ceiling refuses goes back to the device window it was counted in, not to whichever is current then.
    if (ceiling.admitted == null) { refund(admitted); return DeviceDraw(this, ceiling.waitMs!!, null) }
    return DeviceDraw(this, null, admitted)
}

/** No bucket at all: the non-API routes (rows 88–92) and the WebSocket upgrade. */
val NO_BUCKET: Bucket? = null

/**
 * One API request in flight. Built by [api], which has already applied every generic rule of spec 03
 * §0.1 that the index marks for the route, in this order:
 *
 *  1. **R** (§18.6): on a public instance the route answers `404 not_found` before anything else.
 *  2. **V** (§1): a caller that declares no version, or one below [builtInFloor] or the policy's
 *     `minVersion[platform]`, gets `426 upgrade_required`.
 *  3. **Who may call** (§0.1): `401 missing_token` / `401 invalid_credentials`; a restricted session
 *     gets `403 totp_enrollment_required` except on TOTP setup, confirm and logout; an operator route
 *     answers `403 not_operator` to any other account and `403 operator_web_refused` to a web session.
 *  4. **The rate bucket** (§0.2): the route's own, or the default (reads 60/min, writes 60/h, † routes
 *     5/min, all per device and per route, each with its ceiling per account).
 *
 * The † password proof is checked by the handler through [reauth] once it has the body, so the route's
 * own check order stays where the spec puts it.
 */
class Req(val call: ApplicationCall, val s: Services, val route: WireRoute) {
    val ip: String by lazy { call.clientIp(s.config) }
    internal var principalOrNull: Principal? = null

    /** The session's principal; only on session and operator routes. */
    val p: Principal get() = principalOrNull ?: error("route ${route.name} has no session")

    val now: Long get() = s.clock.now()

    /** The platform of `X-Andvari-Client` when it is on the closed list, else null. */
    val headerPlatform: String? get() = call.clientId().platform.takeIf { it in WirePlatform.ALL }

    fun param(name: String): String = call.parameters[name] ?: badRequest(WireErrors.BAD_REQUEST)

    fun query(name: String): String? = call.request.queryParameters[name]

    /**
     * Draw on [b] now (the caller decides where in its check order): by the caller's address, by the session's device
     * and its account's ceiling, or by [keySuffix], which only a [BucketKey.GIVEN] bucket takes and must.
     */
    fun take(b: Bucket, keySuffix: String? = null) {
        require((b.key == BucketKey.GIVEN) == (keySuffix != null)) { "bucket ${b.name}: a key of its own is for given buckets only" }
        val wait = when (b.key) {
            BucketKey.IP -> s.limiter.drawCaller(b, ip).second
            BucketKey.GIVEN -> s.limiter.retryAfterMs("${b.name}:$keySuffix", b.limit, b.windowMs)
            BucketKey.DEVICE -> p.let { pr -> s.limiter.drawDevice(b, pr.userId, pr.deviceId) }
        }
        wait?.let { rateLimited(it) }
    }

    /**
     * [take] for a [BucketKey.IP] bucket, returning the admitted call so that the route can give it back
     * ([CallerDraw.giveBack]) when it refuses before anything was sent.
     */
    fun takeHeldAddress(b: Bucket): CallerDraw {
        val (d, wait) = s.limiter.drawCaller(b, ip)
        return d ?: rateLimited(wait!!)
    }

    /** [take] for a [BucketKey.DEVICE] bucket, keeping the admitted call so that the route can give it back. */
    fun takeHeld(b: Bucket): DeviceDraw {
        val pr = p
        val d = s.limiter.drawDeviceHeld(b, pr.userId, pr.deviceId)
        d.waitMs?.let { rateLimited(it) }
        return d
    }

    /** The JSON body, decoded leniently (§0.1); anything that is not the route's shape is `400 bad_request`. */
    suspend fun <T> body(ser: KSerializer<T>): T {
        val text = call.receiveText()
        return try {
            WireJson.json.decodeFromString(ser, text)
        } catch (_: Throwable) {
            badRequest(WireErrors.BAD_REQUEST)
        }
    }

    suspend inline fun <reified T> body(): T = body(serializer<T>())

    /**
     * The body's exact bytes, read once (spec 03 §2.1): a route that checks a sign-in proof hashes these bytes and
     * parses exactly these bytes, never a second read or a re-serialisation. No body is the empty array.
     */
    suspend fun rawBody(): ByteArray = call.receive<ByteArray>()

    /** The JSON tree of bytes already read by [rawBody]; anything that is not JSON is `400 bad_request`. */
    fun jsonOf(bytes: ByteArray): JsonElement =
        try { WireJson.json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) } catch (_: Throwable) { badRequest(WireErrors.BAD_REQUEST) }

    /** [bytes] already read by [rawBody], decoded as [body] decodes a body; anything else is `400 bad_request`. */
    fun <T> decodeOf(ser: KSerializer<T>, bytes: ByteArray): T =
        try {
            WireJson.json.decodeFromString(ser, bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: Throwable) {
            badRequest(WireErrors.BAD_REQUEST)
        }

    inline fun <reified T> decodeOf(bytes: ByteArray): T = decodeOf(serializer<T>(), bytes)

    /** True for a body that still names `currentAuthKey`, or a body that is there but is not a JSON object. */
    fun carriesAuthKey(raw: ByteArray): Boolean =
        raw.isNotEmpty() && (runCatching { jsonOf(raw) }.getOrNull() as? JsonObject)?.containsKey("currentAuthKey") != false

    /**
     * `400 old_sign_in_key` when the JSON [tree] names an old sign-in key (`authKey`, `newAuthKey`, `recoveryAuthKey`)
     * at any depth, whatever its value (null included). Nothing of the value is read, stored or logged.
     */
    fun refuseOldSignInKeys(tree: JsonElement) {
        if (namesOldSignInKey(tree)) badRequest(WireErrors.OLD_SIGN_IN_KEY)
    }

    /** A † route's body, read once, and the stored verifier its proof was checked against. */
    class Proved(val body: ByteArray, val verifier: String)

    /**
     * The body of a † route, read once, and its proof checked FIRST (spec 03 §0.1): right after the session, before
     * the body's shape and before anything stored about the request's targets is looked up, so the shape and the
     * existence of a target are told only to a request whose proof verified. A request with no proof at all is
     * `403 reauth_required` (the clients then ask for the master password; nothing is counted or spent). A wrong,
     * used or non-canonical proof, or a body that still carries `currentAuthKey`, is [reauthProof]'s
     * `403 reauth_failed` (the nonce is spent, the refusal counted and audited). A verified proof's nonce is spent
     * whatever the route answers after it. The route then parses exactly these bytes.
     */
    suspend fun proofBody(auditType: String = "reauth_fail", auditMeta: String? = "route=${route.row}"): Proved {
        val raw = rawBody()
        if (call.request.headers[SignInProof.HEADER] == null) forbidden(WireErrors.REAUTH_REQUIRED)
        val verifier = reauthProof(raw, refuse = carriesAuthKey(raw), auditType = auditType, auditMeta = auditMeta)
        return Proved(raw, verifier)
    }

    /** The raw JSON tree of the body (for routes that must tell a missing key from a null). */
    suspend fun jsonBody(): JsonElement {
        val text = call.receiveText()
        return try { WireJson.json.parseToJsonElement(text) } catch (_: Throwable) { badRequest(WireErrors.BAD_REQUEST) }
    }

    /**
     * The † proof (spec 03 §0.1, §8). The proof has a back-off of its own (spec 03 §8): per device ([Services.deviceCounterKey] of the session's
     * device), with the sign-in back-off's curve, and counted only by proofs made on that device's sessions, so the
     * wrong proofs of one device never refuse another device's right one. Every proof
     * is counted before the verify, so a wrong one stays counted and arms the lock at the sign-in's threshold; while
     * it is locked the proof is refused before any verifier work with `429 rate_limited` and a `Retry-After` that names
     * the lock's real remaining wait (since 2026-11-17; it said 60 seconds while the lock could last 15 minutes): the
     * session learns only how long its own device must wait, which it can count for itself. A right one clears it, as
     * a right sign-in clears the sign-in's. The sign-in back-off is
     * neither read nor counted here, so no number of wrong sign-ins by someone without a session refuses this proof,
     * and no number of wrong proofs refuses a sign-in. The † routes together still give a session no more guesses
     * than a sign-in gets.
     *
     * The † proof on a signature (spec 03 §2.1): the `X-Andvari-Proof` header over `reauth|<METHOD>|<path>`, the path
     * built from this route's template with the request's parameters in canonical form, the session's userId as the
     * subject and [body], the exact bytes read once. The nonce must come from row 94 for this purpose and this session's
     * device. [refuse] marks a body that still carries `currentAuthKey`: refused in the
     * same shape after the same one verify. A failure is `403 reauth_failed`. Returns the verifier the key came from.
     */
    private suspend fun reauthProof(body: ByteArray, refuse: Boolean = false, auditType: String = "reauth_fail", auditMeta: String? = "route=${route.row}"): String {
        val principal = p
        class Row(val verifier: String, val status: String)
        val row = s.db.read { c -> c.queryOne("SELECT verifier,status FROM users WHERE userId=?", principal.userId) { Row(it.getString(1), it.getString(2)) } }
            ?: unauthorized()
        val counter = s.deviceCounterKey(principal.deviceId)
        s.proofBackoff.reserveOrWait(counter)?.let { wait ->
            if (s.refusalTraceDue("reauth_wait", counter, RefusalTrace.BACKOFF_PERIOD_MS)) {
                s.db.tx { c -> s.audit.on(c, "reauth_wait", principal.userId, principal.deviceId, ip, "route=${route.row}") }
            }
            rateLimited(wait)
        }
        // A parameter that is not in its canonical form gives a path no proof over a template's purpose can match.
        val params = PARAM.findAll(route.path).map { m -> m.groupValues[1] }.map { n -> n to (call.parameters[n] ?: "") }.toList()
        // An id in the URL that is not in its canonical form (an upper-case uuid, say) is checked against the dummy key:
        // it never yields the template's purpose, and it is refused in the same shape as any wrong proof.
        val canonical = params.all { (n, v) -> ChallengePurpose.canonicalParam(n, v) }
        val purpose = io.silencelen.andvari.core.crypto.AuthProof.reauthPurpose(route.method, route.pathWith(*params.toTypedArray()))
        val pub = if (!refuse && canonical && row.status == "active") VerifierForm.signingKey(row.verifier) else null
        val ok = SignInProof.check(
            s.proofNonces, now, call.request.headers[SignInProof.HEADER], purpose, s.config.canonicalOrigin, principal.userId,
            principal.userId, pub, principal.deviceId, body,
        )
        if (!ok) {
            s.db.tx { c -> s.audit.on(c, auditType, principal.userId, principal.deviceId, ip, auditMeta) }
            forbidden(WireErrors.REAUTH_FAILED)
        }
        s.proofBackoff.success(counter)
        return row.verifier
    }

    private companion object {
        val PARAM = Regex("\\{([A-Za-z]+)}")
    }

    /**
     * One two-step code sent on this session (TOTP setup, confirm and disable; the account deletion's code), checked
     * on the codes' own back-off: per device ([Services.deviceCounterKey]), with the sign-in back-off's curve, counted
     * only by codes checked on that device's sessions. The code is counted before [check] looks at it, so a wrong one stays counted;
     * while the back-off is in force the code is refused before it is looked at with `429 rate_limited` and a
     * `Retry-After` that names the lock's real remaining wait, exactly as a proof is; a right one clears it. A wrong one is audited `totp_verify_fail` with
     * [where] and answered `400 bad_totp_code`. [check] returns the step that verified (and was consumed, where the
     * route consumes it), or null. Neither the sign-in's back-off nor the proofs' is read or counted here, and this
     * one refuses nothing but the checking of a code.
     */
    suspend fun checkSessionCode(where: String, check: suspend () -> Long?): Long {
        val principal = p
        val counter = s.deviceCounterKey(principal.deviceId)
        s.codeBackoff.reserveOrWait(counter)?.let { wait ->
            // Traced once per device per period, never per refused code.
            if (s.refusalTraceDue("totp_verify_wait", counter, RefusalTrace.BACKOFF_PERIOD_MS)) {
                s.db.tx { c -> s.audit.on(c, "totp_verify_wait", principal.userId, principal.deviceId, ip, where) }
            }
            rateLimited(wait)
        }
        val step = check() ?: run {
            s.db.tx { c -> s.audit.on(c, "totp_verify_fail", principal.userId, principal.deviceId, ip, where) }
            badRequest(WireErrors.BAD_TOTP_CODE)
        }
        s.codeBackoff.success(counter)
        return step
    }

    suspend fun <T> respond(ser: KSerializer<T>, value: T, status: Int = route.success) {
        call.respondText(WireJson.json.encodeToString(ser, value), ContentType.Application.Json, HttpStatusCode.fromValue(status))
    }

    suspend inline fun <reified T> respond(value: T, status: Int = route.success) = respond(serializer<T>(), value, status)

    suspend fun <T> respondList(ser: KSerializer<T>, values: List<T>) =
        call.respondText(WireJson.json.encodeToString(ListSerializer(ser), values), ContentType.Application.Json, HttpStatusCode.fromValue(route.success))

    suspend fun respondJsonText(text: String, status: Int = route.success) =
        call.respondText(text, ContentType.Application.Json, HttpStatusCode.fromValue(status))

    /** The plain-text `ok` (§0.1). */
    suspend fun ok() = call.respondText(WireOk.BODY, ContentType.Text.Plain, HttpStatusCode.fromValue(route.success))
}

/**
 * Routes a restricted session may still reach (spec 03 §2). Row 94 issues it a nonce only for two-step sign-in's
 * setup, whose proof needs one, and refuses it every other purpose with `403 totp_enrollment_required`.
 */
private val RESTRICTED_ALLOWED = setOf(WireRoute.TOTP_SETUP, WireRoute.TOTP_CONFIRM, WireRoute.LOGOUT, WireRoute.ACCOUNT_CHALLENGE)

/**
 * The routes that take a sign-in proof (spec 03 section 2.1): the sign-in, the device-link pickup, the kit's verify and
 * commit, the legacy upgrade's commit, two-step sign-in's setup, and every re-authenticated route.
 */
val WireRoute.onAProof: Boolean
    get() = reauth || this == WireRoute.LOGIN || this == WireRoute.DEVICE_LINK_PICKUP || this == WireRoute.RECOVERY_SELF_VERIFY ||
        this == WireRoute.RECOVERY_SELF_COMMIT || this == WireRoute.AUTH_UPGRADE_COMMIT || this == WireRoute.TOTP_SETUP

/**
 * The routes whose requests name the origin they were made for and get the moved answer for any other (spec 03 section
 * 2.1, "The named origin"): every route that takes a sign-in proof ([onAProof]), and the legacy upgrade's verify (row 95),
 * which carries the old password and no proof, so that a moved server checks no password there either.
 */
val WireRoute.namesItsOrigin: Boolean
    get() = onAProof || this == WireRoute.AUTH_UPGRADE_VERIFY

/**
 * The origin a request names ([io.silencelen.andvari.core.crypto.AuthProof.ORIGIN_HEADER]): on a proof, the one its proof
 * was signed for; at row 95, the one it was sent to. Compared byte for byte with [canonical]: any other string, a
 * trailing slash or upper case included, is [originMoved].
 * It reads nothing stored, takes no nonce or ticket, counts on nothing and records nothing. A request that names nothing
 * is checked as before, and the proof's M is always built from [canonical], never from what a request names.
 */
fun refuseOtherOrigin(call: ApplicationCall, canonical: String) {
    val named = call.request.headers.getAll(io.silencelen.andvari.core.crypto.AuthProof.ORIGIN_HEADER) ?: return
    if (named.size != 1 || named[0] != canonical) originMoved()
}

/** The default bucket of an authenticated route that names none (spec 03 §0.1). */
fun defaultBucket(r: WireRoute): Bucket = when {
    r.reauth -> Bucket.devicePerMinute("reauth_${r.name.lowercase()}", 5)
    r.method == "GET" -> Bucket.devicePerMinute("read_${r.name.lowercase()}", 60)
    else -> Bucket.devicePerHour("write_${r.name.lowercase()}", 60)
}

/**
 * Register [r] with its generic rules (see [Req]). [bucket] is the route's bucket, drawn after the caller
 * is known; null draws nothing here (the handler draws its own, in its own check order, or the route has
 * none). Every API route goes through this, so none can skip a generic rule.
 */
fun Route.api(r: WireRoute, s: Services, bucket: Bucket? = if (r.caller == Caller.NONE) null else defaultBucket(r), handler: suspend Req.() -> Unit) {
    route(r.path, HttpMethod(r.method)) {
        handle {
            val req = Req(call, s, r)
            if (r.refusedOnPublic && s.config.isPublic) notFound(WireErrors.NOT_FOUND)
            enforceMinVersion(s, call, r.versionChecked)
            when (r.caller) {
                Caller.SESSION, Caller.SESSION_REAUTH, Caller.OPERATOR, Caller.OPERATOR_REAUTH -> {
                    val token = call.request.header(HttpHeaders.Authorization)?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
                        ?.takeIf { it.isNotEmpty() } ?: unauthorized(WireErrors.MISSING_TOKEN)
                    if (token.length > 128) unauthorized()
                    val principal = s.db.read { c -> s.sessions.authenticate(c, token) } ?: unauthorized()
                    if (principal.restricted && r !in RESTRICTED_ALLOWED) forbidden(WireErrors.TOTP_ENROLLMENT_REQUIRED)
                    if (r.caller == Caller.OPERATOR || r.caller == Caller.OPERATOR_REAUTH) {
                        if (!principal.isOperator) forbidden(WireErrors.NOT_OPERATOR)
                        if (principal.webSession) forbidden(WireErrors.OPERATOR_WEB_REFUSED)
                    }
                    req.principalOrNull = principal
                }
                else -> {}
            }
            // A request on a proof, or at row 95, that names another origin than this server's gets the one moved answer
            // here, before the bucket and before anything the route itself does (spec 03 section 2.1).
            if (r.namesItsOrigin) refuseOtherOrigin(call, s.config.canonicalOrigin)
            bucket?.let { req.take(it) }
            req.handler()
        }
    }
}

/**
 * The lowest client version this server serves on any API route, whatever the policy says: its own major version
 * with `.0.0` ("1.0.0" for every 1.x server). [serverVersion] is [SERVER_VERSION], the release's own version, so a
 * release moves the floor with it. A 2.0 server must revisit this rule: as written it would refuse every 1.x client.
 *
 * It fails closed: a version that is missing, or whose major (the part before the first dot) is not a plain whole
 * number written in the digits 0 to 9 ("", "dev", " 1.0.0", "1x.0", "-1.0.0"), has no floor, and this throws. Such a
 * version is never read as "0.0.0", which would serve every client.
 */
fun builtInFloor(serverVersion: String?): String =
    builtInFloorOrNull(serverVersion)
        ?: throw IllegalArgumentException("no client-version floor: this server's own version ${shownVersion(serverVersion)} cannot be read")

/** [builtInFloor], or null where the version has none. */
fun builtInFloorOrNull(serverVersion: String?): String? {
    val major = serverVersion?.substringBefore('.') ?: return null
    if (major.isEmpty() || major.any { it !in '0'..'9' }) return null
    return major.toIntOrNull()?.let { "$it.0.0" }
}

/**
 * The one plain line a server whose own version has no [builtInFloor] refuses to start with, or null when it has one.
 * Checked once as the server starts, before any route is served ([andvariModule], and `andvari server` before it opens
 * the database).
 */
internal fun serverVersionRefusal(serverVersion: String?): String? = when {
    builtInFloorOrNull(serverVersion) != null -> null
    serverVersion == null -> VERSION_MISSING_LINE
    else -> VERSION_UNREADABLE_LINE.replace("{0}", oneLine(serverVersion))
}

/** The start-up line for a version that is set but has no floor; `{0}` is the version as given, on one line. */
private const val VERSION_UNREADABLE_LINE = "[andvari] not starting: this server's version \"{0}\" doesn't start with a whole number (like 1.0.0), so it can't tell which app versions to accept. Use a release build, or fix the version you set."

/** The start-up line for a version that is not set at all. */
private const val VERSION_MISSING_LINE = "[andvari] not starting: this server has no version set, so it can't tell which app versions to accept. Use a release build, or set a version like 1.0.0."

/** A version on one line: each control character shown as `?`. */
private fun oneLine(v: String): String = v.map { if (it.isISOControl()) '?' else it }.joinToString("")

/** A version as a log line shows it: quoted, on one line, or "missing". */
private fun shownVersion(v: String?): String =
    if (v == null) "missing" else "\"" + oneLine(v) + "\""

/**
 * spec 03 §1: `426 upgrade_required` with `message = "min <platform> <minVersion>"`, before the body is read.
 * Every API route refuses a request that declares no plausible version, and one below [builtInFloor]; a route marked
 * [WireRoute.versionChecked] also applies the policy's `minVersion`, which can only raise that floor. Where the
 * server's own version has no floor (a server that should never have started), every request gets `503 internal`
 * instead: the server is broken, and no client is told to update for it.
 */
internal fun enforceMinVersion(s: Services, call: ApplicationCall, policyPin: Boolean) {
    val floor = builtInFloorOrNull(s.serverVersion) ?: unavailable(WireErrors.INTERNAL)
    val client = call.clientId()
    if (call.declaredClientVersion() == null || compareVersions(client.version, floor) < 0) {
        throw ApiException(426, WireErrors.UPGRADE_REQUIRED, "min ${client.platform} $floor")
    }
    if (!policyPin) return
    val min = s.policy.get().minVersion[client.platform] ?: return
    if (compareVersions(client.version, min) < 0) {
        throw ApiException(426, WireErrors.UPGRADE_REQUIRED, "min ${client.platform} $min")
    }
}

/** The old sign-in keys no register, password-change or kit-commit body may name any more. */
private val OLD_SIGN_IN_KEYS = setOf("authKey", "newAuthKey", "recoveryAuthKey")

/** True when [e] names one of [OLD_SIGN_IN_KEYS] as a member, at any depth, whatever the member's value. */
fun namesOldSignInKey(e: JsonElement): Boolean = when (e) {
    is JsonObject -> e.keys.any { it in OLD_SIGN_IN_KEYS } || e.values.any { namesOldSignInKey(it) }
    is kotlinx.serialization.json.JsonArray -> e.any { namesOldSignInKey(it) }
    else -> false
}
