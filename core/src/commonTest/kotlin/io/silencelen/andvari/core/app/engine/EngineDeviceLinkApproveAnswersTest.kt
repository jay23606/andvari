package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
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
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.devicelink.DeviceLinkServer
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.iphone.IphoneDeviceLinkRows
import io.silencelen.andvari.core.iphone.IphoneOutcomeWords
import io.silencelen.andvari.core.iphone.IphoneSentences
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Approving a new device from this one on the engine, at the step of approval: what the fingerprint or face road
 * answers, what a refused proof of the master password answers and how its link ends, and that a refusal as too many
 * requests keeps its own line. The server takes an approval only on a fresh proof of the master password (spec 03 row 65).
 */
class EngineDeviceLinkApproveAnswersTest {
    private val crypto = createCryptoProvider()
    private val password = "correct horse Battery 9 staple"

    /** The device-link server as the account [caller], as the existing device reaches it: every request it sends is kept. */
    private class Wire(val server: DeviceLinkServer) : WireClient {
        var caller: String? = null

        /** The server's answer to the approval in place of its own: a refused proof, or the proofs' back-off. */
        var approvalAnswer: WireResult<Nothing>? = null

        /** Every request the existing device sent, by route; [proved] holds those that carried a proof. */
        val sent = ArrayList<WireRoute>()
        val proved = ArrayList<WireRoute>()

        override val origin: String get() = server.instance.origin

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            sent += route
            if (proof != null) proved += route
            if (route == WireRoute.DEVICE_LINK_APPROVE) approvalAnswer?.let { answer ->
                server.calls += origin to route
                return answer
            }
            return server.client(caller).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
    }

    private class AtApproval(
        val e: EngineAppApi, val approvable: DeviceLinkHost.Approvable, val wire: Wire, val server: DeviceLinkServer, val wrap: TestKeyWrap,
    )

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /**
     * An existing device with an account of its own and quick unlock on, whose link a new device claimed and whose
     * digits were typed: at the step of approval.
     */
    private suspend fun atApproval(): AtApproval {
        val instance = FakeInstance(crypto)
        val server = DeviceLinkServer(instance)
        val wire = Wire(server)
        val wrap = TestKeyWrap()
        val email = "bob@example.com"
        val e = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Phone", BearerTransport(mapOf(instance.origin to wire)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                keyWrap = wrap, clocks = TestClocks(wall = instance.now)),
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
        assertEquals(QuickEnrolResult.DONE, e.settings.turnOnQuickUnlock(e.snapshot.account!!.quickUnlock))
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
        return AtApproval(e, assertIs(e.snapshot.account!!.deviceLink), wire, server, wrap)
    }

    /**
     * The fingerprint or face road asks for the master password at once: no prompt, nothing sent, the link waits as it
     * was, and quick unlock stays as it was, even where its key would no longer open (a check would have switched it
     * off). The master password then approves the same link.
     */
    @Test fun theFingerprintOrFaceApprovalAsksForTheMasterPasswordAndLeavesEverythingAsItWas() = runBlocking<Unit> {
        val k = atApproval()
        assertTrue(k.approvable.biometricsOffered, "quick unlock is on here")
        val before = k.e.snapshot.account!!.quickUnlock
        assertEquals(QuickUnlockState.ON, before.state)
        val sent = k.wire.sent.size
        val calls = k.server.calls.size
        val opens = k.wrap.prompts
        val confirms = k.wrap.confirmPrompts
        val destroyed = k.wrap.destroyed.toList()
        k.wrap.next = TestKeyWrap.Next.INVALIDATED
        assertEquals(ProofResult.BIOMETRICS_NOT_USED, k.e.devices.approveWithBiometrics(k.approvable, "Add Pixel 9 (android)?"))
        assertEquals(sent, k.wire.sent.size, "nothing was sent: ${k.wire.sent.drop(sent)}")
        assertEquals(calls, k.server.calls.size, "no request reached the server")
        assertEquals(opens, k.wrap.prompts, "no prompt")
        assertEquals(confirms, k.wrap.confirmPrompts, "no confirmation prompt")
        assertEquals(TestKeyWrap.Next.INVALIDATED, k.wrap.next, "the key was never asked to open")
        assertEquals(destroyed, k.wrap.destroyed, "no key was destroyed")
        assertSame(k.approvable, k.e.snapshot.account!!.deviceLink, "the link waits, as it was")
        val after = k.e.snapshot.account!!.quickUnlock
        assertEquals(before.state, after.state, "quick unlock as it was")
        assertEquals(before.offerNow, after.offerNow)
        assertEquals(before.askInFront, after.askInFront)
        k.wrap.next = TestKeyWrap.Next.OK
        assertEquals(ProofResult.DONE, k.e.devices.approveWithPassword(k.approvable, password))
        assertIs<DeviceLinkHost.Approved>(k.e.snapshot.account!!.deviceLink)
    }

    /**
     * The server refuses the approval's proof of the master password (`403 reauth_failed`, or `403 reauth_required`),
     * after the password passed the check on this device: the answer says so on its own, with no words of the shared
     * code, and the link ends with its own line, never the end that blames the new device. The approval went once, with
     * its proof, and is never sent again; nothing was approved.
     */
    @Test fun aRefusedApprovalProofEndsTheLinkWithItsOwnLineNeverTheNewDevicesCheck() = runBlocking<Unit> {
        for (code in listOf(WireErrors.REAUTH_FAILED, WireErrors.REAUTH_REQUIRED)) {
            val k = atApproval()
            k.wire.approvalAnswer = WireResult.Refused(403, WireError(code, code))
            val r = k.e.devices.approveWithPassword(k.approvable, password)
            assertEquals(ProofResult.PROOF_REFUSED_LINK_ENDED, r, code)
            assertNull(r.sentence, "the shared code adds no words: $code")
            assertEquals(1, k.wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "the approval went once: $code")
            assertEquals(1, k.wire.proved.count { it == WireRoute.DEVICE_LINK_APPROVE }, "with its proof: $code")
            val ended = assertIs<DeviceLinkHost.Ended>(k.e.snapshot.account!!.deviceLink, "the link has ended: $code")
            assertEquals(DeviceLinkHostEnd.PROOF_REFUSED, ended.outcome, code)
            assertNotEquals(DeviceLinkHostEnd.DID_NOT_CHECK_OUT, ended.outcome, "never the new device's check: $code")
            assertNull(ended.lineNow(), "no line in place of the end's own: $code")
            assertEquals(CopyKey.DEVICE_LINK_PROOF_REFUSED, ended.outcome.sentence, code)
            val iphone = IphoneDeviceLinkRows.endedLines(ended, k.e.retryAfterSeconds()).map { it.shown() }
            assertEquals(listOf(IphoneSentences.key(CopyKey.DEVICE_LINK_PROOF_REFUSED).shown()), iphone, "the iPhone's end: $code")
            assertTrue(k.server.rows.values.none { it.state == "approved" }, "nothing was approved: $code")
            assertEquals(ProofResult.STALE, k.e.devices.approveWithPassword(k.approvable, password), "nothing is left to approve: $code")
            assertEquals(1, k.wire.sent.count { it == WireRoute.DEVICE_LINK_APPROVE }, "nothing more was sent: $code")
        }
    }

    /**
     * The proofs' back-off refuses the approval as too many requests (`429` with its wait): the link ends with the
     * too-many line and the wait, as any step refused as too many does, never with the refused proof's line. Only a
     * `403` is a refused proof, whatever code a `429` names.
     */
    @Test fun anApprovalRefusedAsTooManyKeepsTheTooManyLineNeverTheRefusedProofsLine() = runBlocking<Unit> {
        for (code in listOf(WireErrors.RATE_LIMITED, WireErrors.REAUTH_FAILED)) {
            val k = atApproval()
            k.wire.approvalAnswer = WireResult.Refused(429, WireError(code, code), retryAfterSeconds = 30)
            assertEquals(ProofResult.RATE_LIMITED, k.e.devices.approveWithPassword(k.approvable, password), code)
            val ended = assertIs<DeviceLinkHost.Ended>(k.e.snapshot.account!!.deviceLink, "the link has ended: $code")
            assertEquals(CopyKey.DEVICE_LINK_HOST_TOO_MANY, ended.line, code)
            assertEquals(CopyKey.DEVICE_LINK_HOST_TOO_MANY, ended.lineNow(), "the wait still runs: $code")
            assertNotEquals(DeviceLinkHostEnd.PROOF_REFUSED, ended.outcome, code)
            val wait = k.e.retryAfterSeconds()
            assertTrue(wait > 0, "the wait it named is kept: $code")
            val iphone = IphoneDeviceLinkRows.endedLines(ended, wait).map { it.shown() }
            assertEquals(listOfNotNull(IphoneOutcomeWords.tooManyLine(CopyKey.DEVICE_LINK_HOST_TOO_MANY, true, wait)).map { it.shown() }, iphone, code)
            assertTrue(IphoneSentences.key(CopyKey.DEVICE_LINK_PROOF_REFUSED).shown() !in iphone, "never the refused proof's line: $code")
        }
    }
}
