package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.account.WireAccountSettings
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.MemberRecovery
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.RecoverySelfSetupRequest
import io.silencelen.andvari.core.model.wire.RecoverySelfSetupResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The bed of the new-kit tests, no placeholder in it: the app over [RestoredStopRig] signed up with its kit confirmed,
 * a crypto provider that records the 32-byte arrays drawn while a test watches (the new kit's secret is one of them,
 * told apart by the wrap it opens), and a server that takes the kit a request carries and then answers as the test says.
 */
internal object NewKitKeptBed {
    val real: CryptoProvider = createCryptoProvider()

    /** A drawn array as it is now ([live]) and a copy of its bytes when it was drawn ([at]). */
    class Drawn(val live: ByteArray, val at: ByteArray)

    /**
     * Every primitive is the real one. While [watching], each array of [MemberRecovery.SECRET_BYTES] that [randomBytes]
     * hands out is kept by reference with a copy of its bytes. While [hashFails], [sha256] throws: a fault in drawing up
     * the answer (the account ID is the one hash the rotation makes after its answer).
     */
    class Recording(private val d: CryptoProvider) : CryptoProvider by d {
        var watching = false
        var hashFails = false
        val drawn = ArrayList<Drawn>()

        override fun randomBytes(n: Int): ByteArray =
            d.randomBytes(n).also { if (watching && n == MemberRecovery.SECRET_BYTES) drawn += Drawn(it, it.copyOf()) }

        override fun sha256(data: ByteArray): ByteArray {
            if (hashFails) throw IllegalStateException("a fault while the answer is drawn up")
            return d.sha256(data)
        }
    }

    /** Signed up through the screens, kit confirmed, vault open, the recovery screen open. */
    suspend fun opened(crypto: CryptoProvider = real): RestoredStopRig.Env {
        val e = RestoredStopRig.env(crypto)
        e.signUp()
        assertEquals(PlainResult.DONE, e.app.recovery.openRecovery())
        assertTrue(assertNotNull(e.app.keeper.session).recoveryConfirmed, "the first kit is confirmed")
        return e
    }

    /** The account as the server holds it. */
    fun RestoredStopRig.Env.held() = instance.accounts.values.last()

    /** The signed-in account's user id. */
    fun RestoredStopRig.Env.userId(): String = assertNotNull(app.keeper.established).userId

    /** The wrap of the new kit in the last kit request that reached the server, or null when none did. */
    fun RestoredStopRig.Env.sentKitWrap(): String? =
        server.sent.lastOrNull { it.route == WireRoute.RECOVERY_SELF_SETUP }?.body?.let {
            WireJson.json.decodeFromString(RecoverySelfSetupRequest.serializer(), it).memberRecovery?.recoveryWrappedUvk
        }

    /** How many kit requests reached the server. */
    fun RestoredStopRig.Env.kitRequests(): Int = server.sent.count { it.route == WireRoute.RECOVERY_SELF_SETUP }

    /**
     * At the next kit request, the server takes the kit it carries, as its own route does (the old kit is replaced, the
     * new one is held not confirmed, under a fresh id), and then answers with [answer] of that id instead of its own.
     */
    fun RestoredStopRig.Env.serverTakesTheSentKit(answer: (String) -> WireResult<String>) {
        server.during[WireRoute.RECOVERY_SELF_SETUP] = {
            val body = assertNotNull(server.sent.last { it.route == WireRoute.RECOVERY_SELF_SETUP }.body)
            val sent = WireJson.json.decodeFromString(RecoverySelfSetupRequest.serializer(), body)
            val a = held()
            a.memberRecovery = assertNotNull(sent.memberRecovery)
            val id = Bytes.toB64(real.randomBytes(32))
            a.pieceId = id
            a.recoveryConfirmed = false
            server.override[WireRoute.RECOVERY_SELF_SETUP] = answer(id)
        }
    }

    /** The server's success answer naming [id]. */
    fun idAnswer(id: String): WireResult<String> =
        WireResult.Ok(WireJson.json.encodeToString(RecoverySelfSetupResponse.serializer(), RecoverySelfSetupResponse(id)), 200)

    /** Ids a success answer may carry that are not the 32-byte form: empty, short, one byte long, padded. */
    val malformedIds: List<String> = listOf(
        "",
        "no",
        Bytes.toB64(ByteArray(33) { 1 }),
        Bytes.toB64(ByteArray(32) { 1 }) + "=",
    )

    /** [secret] opens [wrap], the account's key under a kit for [userId]. */
    fun opensWrap(secret: ByteArray, wrap: String, userId: String): Boolean =
        runCatching { MemberRecovery.openUvk(real, secret, wrap, userId).fill(0) }.isSuccess

    /** The one drawn array that is the secret of the kit whose wrap is [wrap]. */
    fun Recording.kitSecret(wrap: String, userId: String): Drawn {
        val found = drawn.filter { opensWrap(it.at, wrap, userId) }
        assertEquals(1, found.size, "exactly one drawn array is the new kit's secret (rig check)")
        return found.single()
    }

    fun ByteArray.isZero(): Boolean = all { it == 0.toByte() }

    /** [d] held bytes when drawn and is all zero now. */
    fun assertZeroed(d: Drawn, what: String) {
        assertTrue(!d.at.isZero(), "$what: all zero when drawn, nothing to prove (rig check)")
        assertTrue(d.live.isZero(), "$what is not zeroed")
    }

    /**
     * The rotation of the signed-in account as the app builds it for its kit screen, over [crypto]; [card0Hash] is the
     * pinned card's hash as handed in (the test may hand in a wrong form of it).
     */
    fun RestoredStopRig.Env.rotation(crypto: CryptoProvider, card0Hash: (String) -> String = { it }): WireAccountSettings {
        val open = assertNotNull(app.keeper.established)
        val pin = assertNotNull(app.trust.pinFor(open.origin))
        return WireAccountSettings(open.origin, open.emailNorm, card0Hash(pin.card0Hash), open.account, app.clientFor(open.origin), crypto,
            assertNotNull(app.keeper.reauth()), app.keeper.accountKdfParams() ?: KdfParams.DEFAULT, thisDevice = open.deviceId)
    }
}
