package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.account.Reauth
import io.silencelen.andvari.core.client.account.ReauthKey
import io.silencelen.andvari.core.client.account.ReauthSession
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.net.ProvedCalls
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * An existing device (E) with a real registered account, linking a new device (N) through [DeviceLinkServer] over a
 * [FakeInstance], with one change: E's approval (row 65) is answered as a † route. Every request E sends is recorded
 * in [sent], as it was sent. The approval is passed on to the honest link server only when it carries a proof that
 * [FakeInstance.proofs] verifies as this account's: a nonce the instance issued for this link's approval purpose and
 * not yet spent, the account's sign-in key, the account's userId as subject, this origin, the exact body bytes.
 * Otherwise it is answered `403 reauth_required` (no proof) or `403 reauth_failed`, and the link server never sees it.
 * With [refuseApproval] set, the approval is answered with that code whatever it carries (a server whose stored key
 * changed elsewhere), after its proof was looked at.
 */
class ApproveProofRig {
    val crypto = createCryptoProvider()
    val instance = FakeInstance(crypto)
    val server = DeviceLinkServer(instance)
    val eState = MemoryDeviceState()
    val nState = MemoryDeviceState()
    lateinit var eTrust: CardTrust
    lateinit var e: WireDeviceLinks
    lateinit var userId: String

    /** The account's sign-in key, as the server stores its public half. The rig's [reauth] derives it from [PASSWORD]. */
    val signKeys: KeyPairBytes = crypto.signKeypairFromSeed(ByteArray(32) { (it * 7 + 3).toByte() })

    var refuseApproval: String? = null

    /** One request as E sent it. */
    class Sent(val route: WireRoute, val origin: String, val pathParams: Map<String, String>, val body: String?, val proof: String?)

    val sent = ArrayList<Sent>()

    /** For each approval that came with a proof: the subject the instance found it signed by, or null. */
    val verdicts = ArrayList<String?>()

    private class Sink : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    private val nSink = Sink()
    private lateinit var n: WireDeviceLinks
    private lateinit var shownCode: NewStep.ShowCode

    private inner class Watch(private val inner: WireClient) : WireClient {
        override val origin: String get() = inner.origin

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            answer(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            answer(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> answer(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            sent += Sent(route, origin, pathParams, bodyJson, proof)
            if (route == WireRoute.DEVICE_LINK_APPROVE) {
                if (proof == null) return WireResult.Refused(403, WireError(refuseApproval ?: "reauth_required", "forbidden"))
                val purpose = AuthProof.reauthPurpose(route.method, ProvedCalls.path(route, pathParams))
                val signer = instance.proofs.signer(proof, purpose, bodyJson, listOf(userId to Bytes.toB64(signKeys.publicKey)))
                verdicts += signer
                refuseApproval?.let { return WireResult.Refused(403, WireError(it, "forbidden")) }
                if (signer != userId) return WireResult.Refused(403, WireError("reauth_failed", "forbidden"))
            }
            return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
    }

    suspend fun setUp(): ApproveProofRig {
        eTrust = instance.pinnedTrust(eState)
        val sink = Sink()
        val onboarding = WireOnboarding(instance.origin, server.client(null), eTrust, KnownDevices(eState, crypto), sink, crypto, eState, "desktop", "Laptop",
            { instance.now }, work = Dispatchers.Unconfined)
        onboarding.signupStart(EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(onboarding.signupVerify(EMAIL, "482915"))
        val reg = assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(EMAIL, "Alice", PASSWORD.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
        userId = reg.userId
        // The account's stored sign-in key is the rig's, so the rig's re-authentication proves it.
        instance.accounts[EMAIL]!!.authPub = Bytes.toB64(signKeys.publicKey)
        val session = sink.sessions.single()
        val acct = LinkAccount.of(session, "Alice", StoredAccountState(reg.userId, session.account.uvk, server.client(reg.userId), crypto, eState))
        e = WireDeviceLinks({ Watch(server.client(reg.userId, it)) }, eTrust, eState, crypto, { instance.now }, { acct }, KnownDevices(eState, crypto), sink,
            { _, _ -> }, "Laptop", "desktop")
        instance.pinnedTrust(nState)
        n = WireDeviceLinks({ server.client(null, it) }, instance.trust(nState), nState, crypto, { instance.now }, { null }, KnownDevices(nState, crypto), nSink,
            { _, _ -> }, "Pixel 9", "android")
        return this
    }

    /** Both devices run to the point where E's person has typed N's digits: E may now approve. */
    suspend fun approvable(): ExistingStep.Approvable {
        val shown = assertIs<ExistingStep.Shown>(e.create())
        val claimed = assertIs<NewStep.Claimed>(n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN))
        val fixed = assertIs<ExistingStep.ClaimFixed>(e.advance(shown))
        assertEquals("Pixel 9", fixed.name)
        shownCode = assertIs<NewStep.ShowCode>(n.advance(claimed))
        val type = assertIs<ExistingStep.TypeDigits>(e.advance(fixed))
        return assertIs<ExistingStep.Approvable>(e.typeDigits(type, shownCode.code))
    }

    /** The one link on the server. */
    val linkId: String get() = server.rows.keys.single()

    /** N's next look at the link after E's approval. */
    suspend fun newDeviceLooks(): NewStep = n.advance(shownCode)

    /**
     * The session's re-authentication, as the session keeper gives it: the password gate for this origin and account,
     * then the key for [PASSWORD] (a wrong password sends nothing: [ReauthKey.WrongPassword]).
     */
    fun reauth(): Reauth = Reauth(object : ReauthSession {
        override val origin: String = instance.origin
        override val emailNorm: String = EMAIL
        override suspend fun proveCurrentAuthKey(password: CharArray): ReauthKey =
            if (password.concatToString() == PASSWORD) ReauthKey.Key(signKeys.privateKey.copyOf(), userId) else ReauthKey.WrongPassword
    }) { eTrust.gatePins() }

    /** Everything E keeps on this device, as text. */
    fun eKept(): Map<String, String?> = eState.keys().associateWith { eState.get(it) }

    companion object {
        const val EMAIL = "alice@example.com"
        const val PASSWORD = "correct horse Battery 9 staple"
    }
}
