package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.DigitsResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.boundedProbe
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.devicelink.DeviceLinkServer
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Approving a new device from this one while the person leaves the link (a cancel, as Back or leaving the page makes
 * one) or the app locks. A cancel or a lock that lands while the master password's proof for the approval is derived
 * sends no approval, and the answer is STALE. A cancel that comes after an approval left still tells the server to drop
 * the link; its other answers are EngineDeviceLinkLateCancelTest's.
 */
class EngineDeviceLinkLeftDuringApprovalTest {
    private val real = createCryptoProvider()
    private val password = "correct horse Battery 9 staple"

    /** Run once at the end of the [kdfCountdown]-th Argon2id call from now. */
    private var duringKdf: (() -> Unit)? = null
    private var kdfCountdown = 0

    /**
     * The real provider, with a seam at the end of every Argon2id. An approval derives twice: the check on this device,
     * then the proof it sends. The end of the second call is the moment that proof is made.
     */
    private val crypto = object : CryptoProvider by real {
        override fun argon2id(password: ByteArray, salt: ByteArray, outLen: Int, opsLimit: Long, memLimitBytes: Long): ByteArray {
            val out = real.argon2id(password, salt, outLen, opsLimit, memLimitBytes)
            val f = duringKdf
            if (f != null && --kdfCountdown == 0) {
                duringKdf = null
                f()
            }
            return out
        }
    }

    /** [act] runs once, at the end of the next approval's second derivation: while its proof is made. */
    private fun whileTheProofIsDerived(act: () -> Unit) {
        kdfCountdown = 2
        duringKdf = act
    }

    /** The device-link server as the account [caller], as the existing device reaches it: every request it sends is kept, in order. */
    private class Wire(val server: DeviceLinkServer) : WireClient {
        var caller: String? = null
        val sent = ArrayList<WireRoute>()

        override val origin: String get() = server.instance.origin

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            sent += route
            return server.client(caller).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
    }

    private class AtApproval(val e: EngineAppApi, val approvable: DeviceLinkHost.Approvable, val wire: Wire, val server: DeviceLinkServer)

    /** What an approval sends: the link's last look, the nonce of the proof, and the approval itself. */
    private val approvalRequests = setOf(WireRoute.DEVICE_LINK_VIEW, WireRoute.ACCOUNT_CHALLENGE, WireRoute.DEVICE_LINK_APPROVE)

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** An existing device with an account of its own, whose link a new device claimed and whose digits were typed: at the step of approval. */
    private suspend fun atApproval(): AtApproval {
        val instance = FakeInstance(crypto)
        val server = DeviceLinkServer(instance)
        val wire = Wire(server)
        val email = "bob@example.com"
        val e = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Phone", BearerTransport(mapOf(instance.origin to wire)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        e.entry.openOwnServer(e.at())
        assertEquals(ServerResult.DONE, e.entry.submitServerAddress(e.at(), "h.example"))
        assertEquals(ServerResult.DONE, e.entry.confirmTrustGate(e.at()))
        assertEquals(ServerResult.DONE, e.entry.createAccountHere(e.at()))
        assertEquals(SignUpStartResult.DONE, e.entry.startSignUp(e.at(), email, true))
        assertEquals(CodeResult.DONE, e.entry.verifySignUpCode(e.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, e.entry.createAccount(e.at(), NewAccountInput("", "Bob", password, true)))
        val kit = e.at<EntryScreen.Kit>()
        val doc = assertNotNull(e.kit.kitDocument(kit.kit))
        e.kit.proceedToConfirm(kit.kit)
        val confirm = e.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, e.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        wire.caller = e.keeper.session!!.userId
        instance.account(email).recoveryConfirmed = true
        assertEquals(PlainResult.DONE, e.devices.startDeviceLink())
        val url = assertNotNull(e.devices.deviceLinkToShow(assertIs(e.snapshot.account!!.deviceLink)))
        val n = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel 9", BearerTransport(mapOf(instance.origin to server.client(null))), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        n.entry.openSignIn(n.at())
        n.entry.openLinkDevice(n.at())
        assertEquals(DeviceLinkScanResult.DONE, n.entry.submitDeviceLink(n.at(), url, PayloadSource.SCANNED))
        assertEquals(ServerResult.DONE, n.entry.confirmTrustGate(n.at<EntryScreen.TrustGate>()))
        val host = e.devices as EngineDevices
        host.pollDeviceLinkHost()
        assertTrue(n.entryFlow.pollDeviceLink())
        val code = n.at<EntryScreen.LinkDeviceCode>().code
        host.pollDeviceLinkHost()
        assertEquals(DigitsResult.DONE, e.devices.submitDeviceDigits(assertIs(e.snapshot.account!!.deviceLink), code))
        return AtApproval(e, assertIs(e.snapshot.account!!.deviceLink), wire, server)
    }

    /**
     * The person cancels (Back, or leaving the page) while the approval's proof of the master password is derived: no
     * approval is sent, nothing is approved at the server, the answer is STALE, and the cancel stands on the screen.
     */
    @Test fun aCancelWhileTheApprovalsProofIsDerivedSendsNoApprovalAndAnswersStale() = boundedProbe {
        val k = atApproval()
        var sentAt = -1
        var cancelled: PlainResult? = null
        whileTheProofIsDerived {
            sentAt = k.wire.sent.size
            launch(start = CoroutineStart.UNDISPATCHED) { cancelled = k.e.devices.cancelDeviceLink() }
        }
        val r = k.e.devices.approveWithPassword(k.approvable, password)
        assertTrue(sentAt >= 0, "the cancel came while the proof was derived")
        assertEquals(PlainResult.DONE, cancelled, "the cancel was taken")
        val after = k.wire.sent.drop(sentAt)
        assertTrue(after.none { it in approvalRequests }, "nothing of the approval was sent after the cancel: $after")
        assertTrue(WireRoute.DEVICE_LINK_CANCEL in after, "the cancel went: $after")
        assertTrue(k.server.calls.none { it.second == WireRoute.DEVICE_LINK_APPROVE }, "no approval reached the server")
        assertTrue(k.server.rows.values.none { it.state == "approved" }, "nothing was approved")
        assertEquals(ProofResult.STALE, r)
        val ended = assertIs<DeviceLinkHost.Ended>(k.e.snapshot.account!!.deviceLink, "the cancel stands")
        assertEquals(DeviceLinkHostEnd.CANCELLED, ended.outcome)
    }

    /** The app locks while the approval's proof is derived: no approval is sent, nothing is approved, and the answer is STALE. */
    @Test fun aLockWhileTheApprovalsProofIsDerivedSendsNoApprovalAndAnswersStale() = boundedProbe {
        val k = atApproval()
        var sentAt = -1
        whileTheProofIsDerived {
            sentAt = k.wire.sent.size
            k.e.lock()
        }
        val r = k.e.devices.approveWithPassword(k.approvable, password)
        assertTrue(sentAt >= 0, "the lock came while the proof was derived")
        assertEquals(AppPhase.LOCKED, k.e.snapshot.phase)
        val after = k.wire.sent.drop(sentAt)
        assertTrue(after.none { it in approvalRequests }, "nothing of the approval was sent after the lock: $after")
        assertTrue(k.server.calls.none { it.second == WireRoute.DEVICE_LINK_APPROVE }, "no approval reached the server")
        assertTrue(k.server.rows.values.none { it.state == "approved" }, "nothing was approved")
        assertEquals(ProofResult.STALE, r)
    }

    /**
     * The approval left and the server took it; the person cancels as its answer comes in, before the engine has taken
     * it. The cancel is still sent for the link, and the server drops it: nothing is left for the new device to pick up,
     * the approval is answered as overtaken, and the cancel stands on the screen.
     */
    @Test fun anApprovalTheServerTookBeforeACancelIsCancelledAtTheServer() = boundedProbe {
        val k = atApproval()
        var sentAt = -1
        var cancelled: PlainResult? = null
        val seen = ArrayList<AppSnapshot>()
        val watch = k.e.observe { s ->
            seen += s
            // The answer is in (the server holds the approval) and the approval is no longer busy: the person cancels.
            if (sentAt < 0 && !s.busy && k.server.rows.values.any { it.state == "approved" }) {
                sentAt = k.wire.sent.size
                launch(start = CoroutineStart.UNDISPATCHED) { cancelled = k.e.devices.cancelDeviceLink() }
            }
        }
        val r = k.e.devices.approveWithPassword(k.approvable, password)
        watch.close()
        assertTrue(sentAt >= 0, "the cancel came after the approval left and the server took it")
        assertEquals(PlainResult.DONE, cancelled, "the cancel was taken: the link was left")
        assertEquals(1, k.wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "the approval went once")
        assertTrue(WireRoute.DEVICE_LINK_CANCEL in k.wire.sent.drop(sentAt), "the cancel was sent for the link after its approval left")
        assertTrue(k.server.rows.isEmpty(), "the server dropped the link: nothing is left for the new device to pick up")
        assertEquals(ProofResult.STALE, r, "the approval is answered as overtaken: the cancel says what happened")
        assertEquals(DeviceLinkHostEnd.CANCELLED, assertIs<DeviceLinkHost.Ended>(k.e.snapshot.account!!.deviceLink, "the cancel stands").outcome)
        assertIs<DeviceLinkHost.Ended>(seen.last().account?.deviceLink, "and published")
    }
}
