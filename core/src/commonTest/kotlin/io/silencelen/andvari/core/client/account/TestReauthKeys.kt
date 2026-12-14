package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.PasswordKeys
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.PreloginRequest
import io.silencelen.andvari.core.model.wire.PreloginResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute

/** The keys a test's own [ReauthSession] answers with, for sessions that hold no wrap of the device's own. */
object TestReauthKeys {
    /**
     * The account's keys under the salt and cost its prelogin serves: the sign-in key whose public half the fixture stored as `authPub` at registration, with [userId] as the proof's subject. [ReauthKey.Unreachable]
     * when no key could be derived. [password] is read, not wiped (the caller's [Reauth] wipes it).
     */
    suspend fun served(client: WireClient, crypto: CryptoProvider, emailNorm: String, userId: () -> String, password: CharArray): ReauthKey {
        val p = (client.call(WireRoute.PRELOGIN, bodyJson = WireJson.json.encodeToString(PreloginRequest.serializer(), PreloginRequest(emailNorm)),
            decode = { WireJson.json.decodeFromString(PreloginResponse.serializer(), it) }) as WireResult.Ok).value
        val k = PasswordKeys.derive(crypto, password.copyOf(), Bytes.fromB64(p.kdfSalt), p.kdfParams, served = true) ?: return ReauthKey.Unreachable
        return try {
            ReauthKey.Key(k.authSignSecret.copyOf(), userId())
        } finally {
            k.wipe()
        }
    }

    /**
     * The public half (b64) of [key]'s sign-in key, read from libsodium's 64-byte secret layout: what the server stores
     * as the account's `authPub`, so a test can tell which password the key was derived from.
     */
    fun publicHalf(key: ReauthKey): String = Bytes.toB64((key as ReauthKey.Key).signSecret.copyOfRange(32, 64))

    /** A key for a stand-in server that checks no signed proof: its sign-in key is all zeroes. */
    fun unchecked(userId: String = "user-unchecked"): ReauthKey.Key =
        ReauthKey.Key(ByteArray(64), userId)
}
