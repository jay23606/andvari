package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.DigitsResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.client.CoreLog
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
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * This phone at the approval of a new device, over the shared code's REAL engine and its own test servers: an account
 * registered here, a device link shown, opened by a new device (an engine of its own) and its digits typed here, each
 * step run through the phone's model ([model]) as the screens run it. Every request this phone sends is kept
 * ([Wire.sent]); the server's answer to the approval can be set in place of its own ([Wire.approvalAnswer]). A device
 * link moves on its engines' own polls (every two seconds), so the walk waits for them.
 */
internal class LinkAtApprovalOnEngine private constructor(
    val server: FakeInstance,
    val links: DeviceLinkServer,
    val wire: Wire,
    val wrap: TestKeyWrap,
    val api: EngineAppApi,
    val model: TrustModel,
    private val newDevice: EngineAppApi,
) : AutoCloseable {
    /** The link server as this phone's account reaches it. */
    class Wire(val links: DeviceLinkServer) : WireClient {
        var caller: String? = null

        /** The server's answer to the approval in place of its own (a refused proof, say); null: its own. */
        @Volatile var approvalAnswer: WireResult<Nothing>? = null

        /** Called as each request goes, before it is answered. */
        @Volatile var onSend: (WireRoute) -> Unit = {}

        private val sentRoutes = ArrayList<WireRoute>()

        /** Every request this phone has sent, by route, in order. */
        val sent: List<WireRoute> get() = synchronized(sentRoutes) { sentRoutes.toList() }

        override val origin: String get() = links.instance.origin

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            synchronized(sentRoutes) { sentRoutes += route }
            onSend(route)
            if (route == WireRoute.DEVICE_LINK_APPROVE) approvalAnswer?.let { return it }
            return links.client(caller).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
    }

    /** The link as this phone shows it now. */
    val host: DeviceLinkHost? get() = api.snapshot.account?.deviceLink

    /** How many requests of [route] this phone has sent. */
    fun sentOf(route: WireRoute): Int = wire.sent.count { it == route }

    /** One intent through the model, as a screen runs it, to its end: its result. */
    fun <R : IntentResult> done(intent: suspend AppApi.() -> R): R {
        var result: R? = null
        runBlocking { model.run(intent) { result = it }.join() }
        model.onSnapshot(api.snapshot)
        return checkNotNull(result) { "the intent ended without a result" }
    }

    /** Waits (up to 30 s) until [ready] holds: a device link moves on its engines' own polls. */
    fun waitFor(what: String, ready: () -> Boolean) = waitUntil(what, ready)

    /** The new device's engine is closed (its polls stop); this phone's stays, for what is drawn of it. */
    fun closeNewDevice() {
        runCatching { newDevice.close() }
    }

    override fun close() {
        closeNewDevice()
        runCatching { api.close() }
    }

    companion object {
        const val STRONG = "correct horse Battery 9 staple"
        const val EMAIL = "bob@example.com"
        const val NEW_DEVICE = "Pixel 9"

        private fun waitUntil(what: String, ready: () -> Boolean) {
            val until = System.currentTimeMillis() + 30_000
            while (!ready()) {
                check(System.currentTimeMillis() < until) { "waited 30 s for $what" }
                Thread.sleep(25)
            }
        }

        private inline fun <reified T : EntryScreen> AppApi.onScreen(): T =
            checkNotNull(snapshot.entry as? T) { "on ${snapshot.phase} ${snapshot.entry}" }

        /**
         * The walk: an account registered with [password] (and, with [quickUnlock], quick unlock turned on with a test
         * key store that counts its prompts), a link started from Settings, opened by the new device, and the digits it
         * shows typed here. Ends at the approval. [diagnostics], when given, hears the engine's diagnostics from its start.
         */
        fun walk(password: String = STRONG, quickUnlock: Boolean = false, diagnostics: CoreLog? = null): LinkAtApprovalOnEngine {
            val crypto = createCryptoProvider()
            val server = FakeInstance(crypto)
            val links = DeviceLinkServer(server)
            val wire = Wire(links)
            val wrap = TestKeyWrap()
            val api = EngineAppApi(
                AppEngine(
                    AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to wire)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                    { server.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                    keyWrap = wrap, clocks = TestClocks(wall = server.now),
                ),
            )
            diagnostics?.let { api.diagnostics = it }
            val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
                it.start()
                it.onSnapshot(api.snapshot)
            }
            val newDevice = EngineAppApi(
                AppEngine(
                    AppPlatform.ANDROID, NEW_DEVICE, BearerTransport(mapOf(server.origin to links.client(null))), MemoryDeviceState(), MemoryDeviceState(), crypto,
                    { server.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                ),
            )
            val walked = LinkAtApprovalOnEngine(server, links, wire, wrap, api, model, newDevice)
            try {
                // Registration through the screens' calls, then the first kit typed back: the vault is open.
                model.act { entry.openOwnServer(onScreen()) }
                check(walked.done { entry.submitServerAddress(onScreen(), "h.example") } == ServerResult.DONE)
                (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> check(walked.done { entry.confirmTrustGate(gate) } == ServerResult.DONE) }
                check(walked.done { entry.createAccountHere(onScreen()) } == ServerResult.DONE)
                check(walked.done { entry.startSignUp(onScreen(), EMAIL, true) } == SignUpStartResult.DONE)
                check(walked.done { entry.verifySignUpCode(onScreen(), server.codes.getValue(EMAIL)) } == CodeResult.DONE)
                check(walked.done { entry.createAccount(onScreen(), NewAccountInput("", "Bob", password, true)) } == CreateAccountResult.DONE)
                val reveal = api.onScreen<EntryScreen.Kit>().kit
                val doc = checkNotNull(api.kit.kitDocument(reveal))
                model.act { kit.proceedToConfirm(reveal) }
                val confirm = api.onScreen<EntryScreen.Kit>().kit
                check(walked.done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) } == KitConfirmResult.DONE)
                check(api.snapshot.phase == AppPhase.UNLOCKED) { "the vault is open" }
                wire.caller = server.account(EMAIL).userId
                if (quickUnlock) {
                    server.account(EMAIL).recoveryConfirmed = true
                    check(walked.done { settings.turnOnQuickUnlock(checkNotNull(snapshot.account).quickUnlock) } == QuickEnrolResult.DONE)
                }
                // The link, from Settings; the new device opens it, and the digits it shows are typed here.
                check(walked.done { devices.startDeviceLink() } == PlainResult.DONE)
                val shown = checkNotNull(walked.host as? DeviceLinkHost.Shown) { "the link on show" }
                val url = checkNotNull(api.devices.deviceLinkToShow(shown))
                newDevice.start()
                runBlocking {
                    newDevice.entry.openSignIn(newDevice.onScreen())
                    newDevice.entry.openLinkDevice(newDevice.onScreen())
                    check(newDevice.entry.submitDeviceLink(newDevice.onScreen(), url, PayloadSource.SCANNED) == DeviceLinkScanResult.DONE)
                    (newDevice.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> check(newDevice.entry.confirmTrustGate(gate) == ServerResult.DONE) }
                }
                waitUntil("the digits on the new device and asked for here") {
                    newDevice.snapshot.entry is EntryScreen.LinkDeviceCode && walked.host is DeviceLinkHost.TypeDigits
                }
                val code = newDevice.onScreen<EntryScreen.LinkDeviceCode>().code
                val typing = checkNotNull(walked.host as? DeviceLinkHost.TypeDigits)
                check(walked.done { devices.submitDeviceDigits(typing, code) } == DigitsResult.DONE)
                checkNotNull(walked.host as? DeviceLinkHost.Approvable) { "at the approval: ${walked.host}" }
                return walked
            } catch (t: Throwable) {
                walked.close()
                throw t
            }
        }
    }
}
