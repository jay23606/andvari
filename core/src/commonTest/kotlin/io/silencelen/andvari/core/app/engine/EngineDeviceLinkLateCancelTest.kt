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
import io.silencelen.andvari.core.app.VaultUnlockResult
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The person cancels a device link (or leaves it, which cancels it) after its approval left this device. The cancel is
 * still sent for the link, and its own answer decides what the person is told: dropped by the server, the link is
 * cancelled and nothing can be picked up; any other answer (no longer known to the server, or none), the new device may
 * be approved. Then the device is never said as cancelled, never with the approval's own next step, and "Your devices"
 * is read again. A cancel that comes while the
 * approval's proof is asked for sends no approval at all, and a lock, an unlock or another link that comes while the
 * late cancel is on its way shows nothing of it.
 */
class EngineDeviceLinkLateCancelTest {
    private val crypto = createCryptoProvider()
    private val password = "correct horse Battery 9 staple"

    /** The device-link server as the account [caller], as the existing device reaches it: every request it sends is kept, in order. */
    private class Wire(val server: DeviceLinkServer) : WireClient {
        var caller: String? = null
        val sent = ArrayList<WireRoute>()

        /** Run as each request goes, before it is answered. */
        var onSend: (WireRoute) -> Unit = {}

        /** The answer to the link's cancel in place of the server's own (null: the server's). */
        var cancelAnswer: WireResult<Nothing>? = null

        override val origin: String get() = server.instance.origin

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            sent += route
            onSend(route)
            if (route == WireRoute.DEVICE_LINK_CANCEL) cancelAnswer?.let { return it }
            return server.client(caller).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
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
     * The approval with the master password, the person cancelling at the moment [cancelWhen] picks: on a snapshot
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
    private fun AtApproval.approvalTaken(s: AppSnapshot): Boolean = !s.busy && server.rows.values.any { it.state == "approved" }

    /** As the new device's pickup does when the cancel reaches the server: the link is deleted, so the server no longer knows it. */
    private fun AtApproval.pickedUpBeforeTheCancel() {
        val before = wire.onSend
        wire.onSend = { route ->
            if (route == WireRoute.DEVICE_LINK_CANCEL) server.rows.clear()
            before(route)
        }
    }

    private fun AtApproval.assertCancelledAndDropped(r: ProofResult) {
        assertEquals(1, wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "the approval went once")
        assertEquals(1, cancelsSent(), "the cancel was sent for the link after its approval left")
        assertTrue(server.rows.isEmpty(), "the server dropped the link: nothing is left for the new device to pick up")
        assertEquals(PlainResult.DONE, cancelled, "the cancel was taken")
        assertEquals(ProofResult.STALE, r, "the approval is answered as overtaken: the cancel says what happened")
        val ended = assertIs<DeviceLinkHost.Ended>(host(), "said as cancelled")
        assertEquals(DeviceLinkHostEnd.CANCELLED, ended.outcome)
        assertIs<DeviceLinkHost.Ended>(seen.last().account?.deviceLink, "and published")
    }

    private fun AtApproval.assertLate(r: ProofResult, late: DeviceLinkLateCancel, readsBefore: Int) {
        assertEquals(1, wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "the approval went once")
        assertEquals(1, cancelsSent(), "the cancel was sent for the link after its approval left")
        assertEquals(PlainResult.DONE, cancelled, "the cancel was taken")
        val approved = assertIs<DeviceLinkHost.Approved>(host(), "never said as cancelled")
        assertEquals(late, approved.lateCancel, "its line is the late cancel's own, never the approval's next step")
        assertEquals("Pixel 9", approved.deviceName, "its line names the new device")
        assertEquals(late, assertIs<DeviceLinkHost.Approved>(seen.last().account?.deviceLink, "published").lateCancel)
        assertTrue(seenSinceCancel().none { it.account?.deviceLink is DeviceLinkHost.Ended }, "no snapshot said it cancelled")
        assertTrue(seenSinceCancel().none { s -> s.account?.deviceLink.let { it is DeviceLinkHost.Approved && it.lateCancel == null } }, "no snapshot said the approval's next step")
        assertEquals(readsBefore + 1, reads(), "Your devices was read again")
        assertEquals(ProofResult.STALE, r, "the approval is answered as overtaken: the cancel says what happened")
    }

    // ---- a cancel after the approval was answered, before the engine took the answer ----

    @Test fun aCancelAfterTheApprovalWasAnsweredStillCancelsAndTheServerDroppingItIsSaidAsCancelled() = boundedProbe {
        val k = atApproval()
        val r = approveWithCancel(k, onSnapshot = { k.approvalTaken(it) })
        k.assertCancelledAndDropped(r)
    }

    @Test fun aCancelAfterTheApprovalWasAnsweredThatTheServerNoLongerKnowsSaysItMayBeApprovedAndReadsYourDevicesAgain() = boundedProbe {
        val k = atApproval()
        val reads = k.reads()
        k.pickedUpBeforeTheCancel()
        val r = approveWithCancel(k, onSnapshot = { k.approvalTaken(it) })
        k.assertLate(r, DeviceLinkLateCancel.NOT_CONFIRMED, reads)
    }

    @Test fun aCancelAfterTheApprovalWasAnsweredThatGetsNoAnswerSaysItMayBeApprovedAndReadsYourDevicesAgain() = boundedProbe {
        val k = atApproval()
        val reads = k.reads()
        k.wire.cancelAnswer = WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
        val r = approveWithCancel(k, onSnapshot = { k.approvalTaken(it) })
        assertTrue(k.server.rows.values.any { it.state == "approved" }, "the bed: the server still holds the approval")
        k.assertLate(r, DeviceLinkLateCancel.NOT_CONFIRMED, reads)
    }

    // ---- a cancel while the approval request is on its way: the link engine sends the cancel after it ----

    @Test fun aCancelWhileTheApprovalIsOnItsWayThatTheServerDropsIsSaidAsCancelled() = boundedProbe {
        val k = atApproval()
        val r = approveWithCancel(k, onRoute = WireRoute.DEVICE_LINK_APPROVE)
        k.assertCancelledAndDropped(r)
    }

    @Test fun aCancelWhileTheApprovalIsOnItsWayThatTheServerNoLongerKnowsSaysItMayBeApprovedAndReadsYourDevicesAgain() = boundedProbe {
        val k = atApproval()
        val reads = k.reads()
        k.pickedUpBeforeTheCancel()
        val r = approveWithCancel(k, onRoute = WireRoute.DEVICE_LINK_APPROVE)
        k.assertLate(r, DeviceLinkLateCancel.NOT_CONFIRMED, reads)
    }

    @Test fun aCancelWhileTheApprovalIsOnItsWayThatGetsNoAnswerSaysItMayBeApprovedAndReadsYourDevicesAgain() = boundedProbe {
        val k = atApproval()
        val reads = k.reads()
        k.wire.cancelAnswer = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        val r = approveWithCancel(k, onRoute = WireRoute.DEVICE_LINK_APPROVE)
        assertTrue(k.server.rows.values.any { it.state == "approved" }, "the bed: the server still holds the approval")
        k.assertLate(r, DeviceLinkLateCancel.NOT_CONFIRMED, reads)
    }

    // ---- a cancel or a lock while the approval's proof is asked for: no approval is sent ----

    @Test fun aCancelWhileTheApprovalsProofIsAskedForSendsNoApproval() = boundedProbe {
        val k = atApproval()
        val r = approveWithCancel(k, onRoute = WireRoute.ACCOUNT_CHALLENGE)
        assertEquals(0, k.wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "no approval was sent after the cancel")
        assertTrue(k.server.calls.none { it.second == WireRoute.DEVICE_LINK_APPROVE }, "no approval reached the server")
        assertTrue(k.server.rows.values.none { it.state == "approved" }, "nothing was approved")
        assertTrue(WireRoute.DEVICE_LINK_CANCEL in k.wire.sent.drop(k.cancelAt), "the server was told to drop the link")
        assertEquals(PlainResult.DONE, k.cancelled, "the cancel was taken")
        assertEquals(ProofResult.STALE, r)
        assertEquals(DeviceLinkHostEnd.CANCELLED, assertIs<DeviceLinkHost.Ended>(k.host(), "said as cancelled").outcome)
    }

    @Test fun aLockWhileTheApprovalsProofIsAskedForSendsNoApproval() = boundedProbe {
        val k = atApproval()
        var lockedAt = -1
        k.wire.onSend = { route ->
            if (lockedAt < 0 && route == WireRoute.ACCOUNT_CHALLENGE) {
                lockedAt = k.wire.sent.size
                k.e.lock()
            }
        }
        val r = k.e.devices.approveWithPassword(k.approvable, password)
        assertTrue(lockedAt >= 0, "the lock came while the proof was asked for")
        assertEquals(AppPhase.LOCKED, k.e.snapshot.phase)
        assertEquals(0, k.wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "no approval was sent after the lock")
        assertTrue(k.server.calls.none { it.second == WireRoute.DEVICE_LINK_APPROVE }, "no approval reached the server")
        assertTrue(k.server.rows.values.none { it.state == "approved" }, "nothing was approved")
        assertEquals(ProofResult.STALE, r)
    }

    // ---- what comes while the late cancel is on its way: nothing of it is shown ----

    /** The late cancel that the server answers as no longer known, with [meanwhile] run as it goes. */
    private suspend fun CoroutineScope.lateCancelWith(k: AtApproval, meanwhile: () -> Unit): ProofResult {
        var ran = false
        k.wire.onSend = { route ->
            if (!ran && route == WireRoute.DEVICE_LINK_CANCEL && k.cancelAt >= 0) {
                ran = true
                k.server.rows.clear()
                meanwhile()
            }
        }
        val r = approveWithCancel(k, onSnapshot = { k.approvalTaken(it) })
        assertTrue(ran, "it came while the late cancel was on its way")
        assertEquals(1, k.cancelsSent(), "the cancel was sent for the link after its approval left")
        return r
    }

    private fun AtApproval.assertNothingOfTheLateCancelShown() {
        assertTrue(seenSinceCancel().none { (it.account?.deviceLink as? DeviceLinkHost.Approved)?.lateCancel != null }, "no snapshot showed the late cancel")
        assertNull((host() as? DeviceLinkHost.Approved)?.lateCancel, "nothing of it is shown")
    }

    @Test fun aLockWhileTheLateCancelIsOnItsWayShowsNothingOfItAtTheNextUnlock() = boundedProbe {
        val k = atApproval()
        val r = lateCancelWith(k) { k.e.lock() }
        assertEquals(AppPhase.LOCKED, k.e.snapshot.phase)
        assertEquals(ProofResult.STALE, r)
        assertEquals(VaultUnlockResult.DONE, k.e.unlock(assertNotNull(k.e.snapshot.locked), password))
        assertNull(k.host(), "the next unlock shows no link")
        k.assertNothingOfTheLateCancelShown()
    }

    @Test fun aLockAndAnUnlockWhileTheLateCancelIsOnItsWayShowNothingOfItOnTheNewOpening() = boundedProbe {
        val k = atApproval()
        val scope = this
        var unlocked: VaultUnlockResult? = null
        var unlocking: Job? = null
        val opened = k.e.keeper.established
        val r = lateCancelWith(k) {
            k.e.lock()
            unlocking = scope.launch(start = CoroutineStart.UNDISPATCHED) { unlocked = k.e.unlock(k.e.snapshot.locked!!, password) }
        }
        unlocking?.join()
        assertEquals(VaultUnlockResult.DONE, unlocked, "the bed: unlocked again while the cancel was on its way")
        assertTrue(k.e.keeper.established !== opened, "the bed: another opening of the account")
        assertEquals(AppPhase.UNLOCKED, k.e.snapshot.phase)
        assertEquals(ProofResult.STALE, r)
        k.assertNothingOfTheLateCancelShown()
        assertNull(k.host(), "the new opening shows no link")
    }

    @Test fun anotherLinkStartedWhileTheLateCancelIsOnItsWayKeepsItsOwnScreen() = boundedProbe {
        val k = atApproval()
        val scope = this
        var started: PlainResult? = null
        var starting: Job? = null
        val r = lateCancelWith(k) {
            starting = scope.launch(start = CoroutineStart.UNDISPATCHED) { started = k.e.devices.startDeviceLink() }
        }
        starting?.join()
        assertEquals(PlainResult.DONE, started, "the bed: the other link started")
        assertEquals(ProofResult.STALE, r)
        k.assertNothingOfTheLateCancelShown()
        assertIs<DeviceLinkHost.Shown>(k.host(), "the other link's screen stays")
    }
}
