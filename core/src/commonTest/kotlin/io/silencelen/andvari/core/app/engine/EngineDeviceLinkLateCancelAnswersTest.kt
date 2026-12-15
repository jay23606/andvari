package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.DeviceLinkLateCancel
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
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every answer to a late cancel but the server's Ok says that the new device may be approved: a 404 after the approval
 * was taken (a 404 does not prove a pickup), a 401, a 429 and a 5xx alike, and no answer to an approval that may have
 * left as well. A request for the approval's proof that got no answer sent no approval, so a cancel after it says
 * cancelled, never that the device may be approved. A lock that wipes the account's key while the proof is asked for
 * sends no approval, even where no cancel marked the link first.
 */
class EngineDeviceLinkLateCancelAnswersTest {
    private val crypto = createCryptoProvider()
    private val password = "correct horse Battery 9 staple"

    /** The device-link server as the account [caller], as the existing device reaches it: every request it sends is kept, in order. */
    private class Wire(val server: DeviceLinkServer) : WireClient {
        var caller: String? = null
        val sent = ArrayList<WireRoute>()

        /** Run as each request goes, before it is answered. */
        var onSend: (WireRoute) -> Unit = {}

        /** Answers in place of the server's, by route: the request never reaches the server. */
        val instead = HashMap<WireRoute, WireResult<Nothing>>()

        /** Answers in place of the server's, by route, after the server took the request: its own answer is lost. */
        val lost = HashMap<WireRoute, WireResult<Nothing>>()

        override val origin: String get() = server.instance.origin

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            sent += route
            onSend(route)
            instead[route]?.let { return it }
            val r = server.client(caller).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            return lost[route] ?: r
        }
    }

    private class AtApproval(val e: EngineAppApi, val approvable: DeviceLinkHost.Approvable, val wire: Wire, val server: DeviceLinkServer) {
        /** Every snapshot published since the approval was pressed. */
        val seen = ArrayList<AppSnapshot>()
        var cancelled: PlainResult? = null

        /** The cancel's own run: it may wait for the link engine while the approval holds it. */
        var cancelJob: Job? = null

        /** Where [Wire.sent] stood when the cancel came; -1 while it has not come. */
        var cancelAt = -1

        /** Where [seen] stood when the cancel came. */
        var seenAt = -1

        /** How many times "Your devices" was read. */
        fun reads(): Int = wire.sent.count { it == WireRoute.DEVICES }

        /** The link's cancel, sent since the person cancelled. */
        fun cancelsSent(): Int = wire.sent.drop(cancelAt).count { it == WireRoute.DEVICE_LINK_CANCEL }

        /** The person cancels now, as Back or leaving the page does, and goes on as far as the cancel can go at once. */
        fun cancelNow(scope: CoroutineScope) {
            cancelAt = wire.sent.size
            seenAt = seen.size
            cancelJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { cancelled = e.devices.cancelDeviceLink() }
        }

        /** The link on show now. */
        fun host(): DeviceLinkHost? = e.snapshot.account?.deviceLink

        /** Snapshots published since the cancel came. */
        fun seenSinceCancel(): List<AppSnapshot> = seen.drop(seenAt)

        /** The server holds the approval. */
        fun serverHoldsTheApproval(): Boolean = server.rows.values.any { it.state == "approved" }
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /**
     * An existing device with an account of its own, whose link a new device claimed and whose digits were typed: at the
     * step of approval, with "Your devices" open.
     */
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
        assertEquals(PlainResult.DONE, e.devices.openDevices())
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
     * The approval with the master password, the person cancelling at the moment picked: on a snapshot
     * ([onSnapshot]) or as a request goes ([onRoute]). Every snapshot published meanwhile is kept in [AtApproval.seen].
     */
    private suspend fun CoroutineScope.approveWithCancel(
        k: AtApproval,
        onRoute: WireRoute? = null,
        onSnapshot: ((AppSnapshot) -> Boolean)? = null,
    ): ProofResult {
        val scope = this
        val before = k.wire.onSend
        k.wire.onSend = { route ->
            if (k.cancelAt < 0 && route == onRoute) k.cancelNow(scope)
            before(route)
        }
        val watch = k.e.observe { s ->
            k.seen += s
            if (k.cancelAt < 0 && onSnapshot != null && onSnapshot(s)) k.cancelNow(scope)
        }
        val r = k.e.devices.approveWithPassword(k.approvable, password)
        // The cancel ends too, whether it was answered before the approval was or after.
        k.cancelJob?.join()
        watch.close()
        assertTrue(k.cancelAt >= 0, "the cancel came")
        return r
    }

    /** The answer is in (the server holds the approval) and the approval is no longer busy: after the approval left. */
    private fun AtApproval.approvalTaken(s: AppSnapshot): Boolean = !s.busy && serverHoldsTheApproval()

    /** The late cancel said that the new device may be approved: never cancelled, never the approval's next step. */
    private fun AtApproval.assertMayBeApproved(r: ProofResult, readsBefore: Int) {
        assertEquals(1, wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "the approval went once")
        assertEquals(1, cancelsSent(), "the cancel was sent for the link after its approval left")
        assertEquals(PlainResult.DONE, cancelled, "the cancel was taken")
        val approved = assertIs<DeviceLinkHost.Approved>(host(), "never said as cancelled")
        assertEquals(DeviceLinkLateCancel.NOT_CONFIRMED, approved.lateCancel, "it says the new device may be approved")
        assertEquals("Pixel 9", approved.deviceName, "its line names the new device")
        assertEquals(DeviceLinkLateCancel.NOT_CONFIRMED, assertIs<DeviceLinkHost.Approved>(seen.last().account?.deviceLink, "published").lateCancel)
        assertTrue(seenSinceCancel().none { it.account?.deviceLink is DeviceLinkHost.Ended }, "no snapshot said it cancelled")
        assertTrue(seenSinceCancel().none { s -> s.account?.deviceLink.let { it is DeviceLinkHost.Approved && it.lateCancel == null } }, "no snapshot said the approval's next step")
        assertEquals(readsBefore + 1, reads(), "Your devices was read again")
        assertEquals(ProofResult.STALE, r, "the approval is answered as overtaken: the cancel says what happened")
    }

    // ---- every answer to the late cancel but Ok says that the new device may be approved ----

    @Test fun aCancelAfterTheApprovalWasTakenAnswered401SaysItMayBeApproved() = boundedProbe {
        val k = atApproval()
        val reads = k.reads()
        k.wire.instead[WireRoute.DEVICE_LINK_CANCEL] = WireResult.Refused(401, WireError("unauthorized", "unauthorized"))
        val r = approveWithCancel(k, onSnapshot = { k.approvalTaken(it) })
        assertTrue(k.serverHoldsTheApproval(), "the bed: the server still holds the approval")
        k.assertMayBeApproved(r, reads)
    }

    @Test fun aCancelWhileTheApprovalIsOnItsWayAnswered429SaysItMayBeApproved() = boundedProbe {
        val k = atApproval()
        val reads = k.reads()
        k.wire.instead[WireRoute.DEVICE_LINK_CANCEL] = WireResult.Refused(429, WireError("rate_limited", "too many requests"), retryAfterSeconds = 30)
        val r = approveWithCancel(k, onRoute = WireRoute.DEVICE_LINK_APPROVE)
        assertTrue(k.serverHoldsTheApproval(), "the bed: the server still holds the approval")
        k.assertMayBeApproved(r, reads)
    }

    @Test fun aCancelAfterTheApprovalWasTakenAnsweredWithA5xxSaysItMayBeApproved() = boundedProbe {
        val k = atApproval()
        val reads = k.reads()
        k.wire.instead[WireRoute.DEVICE_LINK_CANCEL] = WireResult.Refused(503, WireError("unavailable", "the server is unavailable"))
        val r = approveWithCancel(k, onSnapshot = { k.approvalTaken(it) })
        assertTrue(k.serverHoldsTheApproval(), "the bed: the server still holds the approval")
        k.assertMayBeApproved(r, reads)
    }

    // ---- an approval that got no answer may stand: a late cancel that is not answered Ok says so ----

    @Test fun anApprovalThatGotNoAnswerThenACancelThatGotNoneEitherSaysItMayBeApproved() = boundedProbe {
        val k = atApproval()
        val reads = k.reads()
        k.wire.lost[WireRoute.DEVICE_LINK_APPROVE] = WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
        k.wire.instead[WireRoute.DEVICE_LINK_CANCEL] = WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
        val r = approveWithCancel(k, onRoute = WireRoute.DEVICE_LINK_APPROVE)
        assertTrue(k.serverHoldsTheApproval(), "the bed: the server took the approval, and its answer was lost")
        k.assertMayBeApproved(r, reads)
    }

    // ---- a request for the approval's proof that got no answer sent no approval ----

    @Test fun aProofRequestThatGotNoAnswerThenACancelSaysCancelledNeverThatItMayBeApproved() = boundedProbe {
        val k = atApproval()
        k.wire.instead[WireRoute.ACCOUNT_CHALLENGE] = WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
        k.wire.instead[WireRoute.DEVICE_LINK_CANCEL] = WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
        val r = approveWithCancel(k, onRoute = WireRoute.ACCOUNT_CHALLENGE)
        assertTrue(k.seenSinceCancel().none { (it.account?.deviceLink as? DeviceLinkHost.Approved)?.lateCancel != null }, "no snapshot said it may be approved")
        assertTrue((k.host() as? DeviceLinkHost.Approved)?.lateCancel == null, "nothing says it may be approved")
        assertEquals(0, k.wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "no approval was sent")
        assertTrue(k.server.rows.values.none { it.state == "approved" }, "nothing was approved")
        assertEquals(PlainResult.DONE, k.cancelled, "the cancel was taken")
        assertEquals(ProofResult.STALE, r)
        assertEquals(DeviceLinkHostEnd.CANCELLED, assertIs<DeviceLinkHost.Ended>(k.host(), "said as cancelled").outcome)
    }

    // ---- a lock that wipes the account's key while the proof is asked for, with no cancel marking the link ----

    @Test fun aWipeOfTheAccountsKeyWhileTheProofIsAskedForSendsNoApprovalWithNoCancelFirst() = boundedProbe {
        val k = atApproval()
        var wipedAt = -1
        k.wire.onSend = { route ->
            if (wipedAt < 0 && route == WireRoute.ACCOUNT_CHALLENGE) {
                wipedAt = k.wire.sent.size
                // The keeper's own lock: it wipes the account's key, and the engine's lock, whose cancel marks the link, does not run.
                k.e.keeper.lock()
                assertEquals(AppPhase.UNLOCKED, k.e.snapshot.phase, "the bed: the engine's own lock did not run")
            }
        }
        val r = k.e.devices.approveWithPassword(k.approvable, password)
        assertTrue(wipedAt >= 0, "the wipe came while the proof was asked for")
        assertEquals(0, k.wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "no approval was sent after the wipe")
        assertTrue(k.server.calls.none { it.second == WireRoute.DEVICE_LINK_APPROVE }, "no approval reached the server")
        assertTrue(k.server.rows.values.none { it.state == "approved" }, "nothing was approved")
        assertEquals(ProofResult.STALE, r)
    }
}
