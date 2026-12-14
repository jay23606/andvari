package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.net.ProvedCalls
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.client.pin.GateDecision
import io.silencelen.andvari.core.client.pin.GateInput
import io.silencelen.andvari.core.client.pin.GatePin
import io.silencelen.andvari.core.client.pin.GatePurpose
import io.silencelen.andvari.core.client.pin.GateSession
import io.silencelen.andvari.core.client.pin.PasswordGate

/**
 * The signed-in session a re-authentication runs in, as the session keeper holds it: the origin the session
 * talks to, its account's `emailNorm`, and the derivation of the reauth sign key. The engine's session
 * ([io.silencelen.andvari.core.client.session.SessionKeeper]) derives it on this device, under the session's own
 * kept salt and cost, in the same pass that proves the password against the device's own wrap ([proveCurrentAuthKey]):
 * no prelogin is sent, and a wrong password sends no request at all (spec 01 §7). [proveCurrentAuthKey] is called
 * only after [PasswordGate] said `proceed`.
 */
interface ReauthSession {
    val origin: String
    val emailNorm: String

    /**
     * Spec 01 §7 ("In-session password proofs"): the password proven on this device first, and the
     * sign-in key derived in that same pass, under the session's own salt and cost. A session that holds the device's own
     * wrap ([io.silencelen.andvari.core.client.session.SessionKeeper]) answers [ReauthKey.WrongPassword] for a password
     * that does not open it, having sent nothing; [ReauthKey.Unreachable] when no key could be derived.
     */
    suspend fun proveCurrentAuthKey(password: CharArray): ReauthKey
}

/** What a re-authentication came to before anything was sent to a `†` route. */
sealed class ReauthKey {
    /**
     * The sign-in key's secret half (libsodium's 64-byte layout) with the account's [userId], the subject of a signed
     * proof (spec 03 §2.1). The key owns [signSecret], a copy made before the derivation's own keys were wiped: [wipe] it
     * once the proof is signed.
     */
    class Key internal constructor(
        internal val signSecret: ByteArray,
        internal val userId: String,
    ) : ReauthKey() {
        /** Zeroes the sign-in key's secret half; the key signs nothing after it. */
        fun wipe() = signSecret.fill(0)

        /**
         * A `†` request to [client], the session's origin, on this key's signed proof ([ProvedCalls.reauth]): a nonce for
         * the route's purpose, then the request with the proof over [bodyJson] exactly. The sign-in key never leaves the key.
         */
        suspend fun <T> proved(client: WireClient, crypto: CryptoProvider, route: WireRoute, bodyJson: String?, decode: (String) -> T): WireResult<T> =
            ProvedCalls.reauth(client, crypto, signSecret, userId, route, emptyMap(), bodyJson, decode)
    }

    /** The gate refused at the entry (no session for the account at the origin, or the origin is forked or damaged): nothing derived or sent. */
    data object Refused : ReauthKey()

    /**
     * No reauth key could be derived: nothing was sent. The
     * engine's own session never answers it (its proof is local); a session of another host that still derives the key
     * from a server's answer answers it when that answer was not usable.
     */
    data object Unreachable : ReauthKey()

    /**
     * The password does not open this device's own wrap of the account's key (spec 01 §7): nothing was sent, and the
     * action behind the re-authentication signs and sends nothing either.
     */
    data object WrongPassword : ReauthKey()
}

/**
 * The one re-authentication path of every `†` action in the engine (design §4.4 password rule, purpose
 * `reauth`): [PasswordGate] with this session's origin and account and this device's [pins], and only on
 * `proceed` the derivation. A forked or damaged pin of the session's origin refuses here too.
 */
class Reauth(private val session: ReauthSession, private val pins: () -> List<GatePin>) {
    /** The account this re-authentication is for: its normalised address. */
    internal val emailNorm: String get() = session.emailNorm

    /**
     * The gate alone, for a value that is not derived from the password but is still one of the account's secrets (a
     * TOTP code, design §4.4 password rule): true only when it may go to this session's origin.
     */
    internal fun proceeds(): Boolean = PasswordGate.decide(
        GateInput(
            purpose = GatePurpose.REAUTH, entry = null, payload = null, origin = session.origin,
            account = session.emailNorm, pins = pins(), session = GateSession(session.origin, session.emailNorm),
        ),
    ) == GateDecision.PROCEED

    /**
     * No old key alone: the [ReauthKey.Key] answered has its sign-in key already wiped, so it can sign nothing.
     * [password] is wiped, whatever the answer.
     */
    suspend fun currentAuthKey(password: CharArray): ReauthKey = proven(password) { it }

    /**
     * The whole key for a signed proof: [use] gets the [ReauthKey] (a [ReauthKey.Key] with its sign-in key), and the
     * sign-in key is wiped when [use] returns or throws. [password] is wiped, whatever the answer.
     */
    suspend fun <R> proven(password: CharArray, use: suspend (ReauthKey) -> R): R {
        if (!proceeds()) {
            password.fill('\u0000')
            return use(ReauthKey.Refused)
        }
        val key = try {
            session.proveCurrentAuthKey(password)
        } finally {
            password.fill('\u0000')
        }
        return try {
            use(key)
        } finally {
            (key as? ReauthKey.Key)?.wipe()
        }
    }
}
