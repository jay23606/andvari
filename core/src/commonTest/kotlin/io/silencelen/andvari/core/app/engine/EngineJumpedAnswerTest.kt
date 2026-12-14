package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.BellLink
import io.silencelen.andvari.core.client.items.BellSocket
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.EventFrame
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Nothing of a `/sync` answer that stops the device at a jump of the server's change counter is recorded by the app's
 * session: not its count of recovery requests (which would read the list and raise an alert), and not its number (the
 * bar the event bell's rings are measured against). Both are recorded for every answer that passed the test for a jump,
 * as before, on both roads: a delta, and the full list after a `410`. Over the real engine, a copy kept at rest, a server
 * that answers as told and a scripted bell.
 */
class EngineJumpedAnswerTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /** A bell socket that hands up each frame the test sends, when it sends it, and holds the socket open meanwhile. */
    private class StagedBell(private val frames: Channel<String>) : BellSocket {
        override suspend fun <T> open(origin: String, ticket: String, block: suspend (BellLink) -> T): T? = block(object : BellLink {
            override suspend fun send(text: String): Boolean = true
            override suspend fun receive(): String? = frames.receive()
        })
    }

    /**
     * [instance] with an honest item plane that keeps what is pushed. Every `/sync` answer carries [recovery] as its
     * count of recovery requests, whose list is always empty; [gone]: a delta is answered `410`, so the device asks for
     * the full list.
     */
    private class Server(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L

        /** The number of the server's last jump, served on every `/sync` answer once set: null, none served. */
        var lastJumpRev: Long? = null
        var recovery = 0
        var gone = false
        val items = ArrayList<io.silencelen.andvari.core.model.wire.SyncItem>()
        val seen = ArrayList<WireRoute>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            seen += route
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.LINK_ACK -> WireResult.Ok(decode("{}"), 200)
                WireRoute.ACCOUNT_RECOVERY_REQUESTS -> WireResult.Ok(decode("[]"), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    if (gone && since > 0) return WireResult.Refused(410, WireError(WireErrors.RESYNC_REQUIRED, "m"))
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, recovery, lastJumpRev = lastJumpRev)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += io.silencelen.andvari.core.model.wire.SyncItem(
                            m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == io.silencelen.andvari.core.model.wire.MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob,
                        )
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }
    }

    private class Env(val server: Server, val frames: Channel<String>, val app: EngineAppApi, val files: Files)

    private fun env(): Env {
        val files = Files()
        val instance = FakeInstance(crypto)
        instance.override[WireRoute.EVENTS_TICKET] = WireResult.Ok("""{"ticket":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","expiresInSeconds":30}""", 200)
        val server = Server(instance)
        val frames = Channel<String>(Channel.UNLIMITED)
        val transport = BearerTransport(mapOf(instance.origin to server)).also { it.bell = StagedBell(frames) }
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, Records(), InMemorySaveQueue())),
        ).also { it.start() }
        return Env(server, frames, app, files)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun open(a: EngineAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    private fun EngineAppApi.alert(): AccountPrompt.RecoveryRequest? =
        snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull()

    private fun Env.syncs() = server.seen.count { it == WireRoute.SYNC }

    private fun rev(r: Long) = """{"type":"rev","rev":$r}"""

    /**
     * A copy at rest with one saved item, synced at a count of no recovery requests, its bell registered (its pull
     * settled). Returns the content of that opening; the server's number then is the bar.
     */
    private suspend fun Env.withACopy(): VaultContent {
        val a = app
        open(a)
        // The first opening after the sign-up composes before the policy is read, so its copy is in memory; the next
        // opening keeps it at rest.
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(assertNotNull(a.vault).keptAtRest, "the copy is kept at rest")
        val c = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val before = syncs()
        frames.send(EventFrame.PONG)
        assertNotNull(withTimeoutOrNull(10_000) { while (syncs() <= before) delay(5) }, "the registered bell pulls")
        delay(100)
        assertFalse(assertNotNull(a.vault).items.halted)
        assertEquals(0, assertNotNull(a.vault).recoveryRequestsCounted, "the count of an answer that passed is recorded")
        assertNull(a.alert())
        return c
    }

    /** The sync that meets the jump, served [recovery] in its answer: the device stops, and what it sent from then on. */
    private suspend fun Env.stopAtAJump(c: VaultContent, recovery: Int): List<WireRoute> {
        server.rev += 1_000_000_000L
        server.lastJumpRev = server.rev
        server.recovery = recovery
        val mark = server.seen.size
        c.syncQuietly()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "the device stopped at the jump")
        delay(100)
        return server.seen.drop(mark)
    }

    private fun Env.assertNothingOfTheCountTaken(sent: List<WireRoute>) {
        val v = assertNotNull(app.vault)
        assertEquals(0, v.recoveryRequestsCounted, "the session holds the count it held before the jumped answer")
        assertTrue(WireRoute.ACCOUNT_RECOVERY_REQUESTS !in sent, "no request for the list of recovery requests at or after the stopping sync: $sent")
        assertNull(app.alert(), "no alert from the jumped answer's count")
    }

    @Test fun aDeltaThatJumpsLeavesTheCountOfRecoveryRequestsAsItWasAndAsksForNoList() = runBlocking<Unit> {
        val e = env()
        val c = e.withACopy()
        val sent = e.stopAtAJump(c, recovery = 2)
        assertEquals(listOf(WireRoute.SYNC), sent.filter { it == WireRoute.SYNC }, "one pull, the delta")
        e.assertNothingOfTheCountTaken(sent)
    }

    @Test fun onThe410RoadAFullListThatJumpsLeavesTheCountOfRecoveryRequestsAsItWasAndAsksForNoList() = runBlocking<Unit> {
        val e = env()
        val c = e.withACopy()
        e.server.gone = true
        val sent = e.stopAtAJump(c, recovery = 2)
        assertEquals(listOf(WireRoute.SYNC, WireRoute.SYNC), sent.filter { it == WireRoute.SYNC }, "the delta answered 410, then the full list")
        e.assertNothingOfTheCountTaken(sent)
    }

    /**
     * The bell is closed when the stop arrives: after it no ring asks for a sync, at the bar from before the jumped answer
     * or above it, and the stopped device sends nothing for them. The number from before the jumped answer stays what the
     * copy holds as its cursor: the jumped number was not taken.
     */
    @Test fun afterAStopNoRingAsksForASyncAndTheCopyKeepsTheNumberFromBeforeTheJumpedAnswer() = runBlocking<Unit> {
        val e = env()
        val c = e.withACopy()
        val bar = e.server.rev
        e.stopAtAJump(c, recovery = 0)
        val revision = c.state.revision
        val mark = e.server.seen.size
        e.frames.send(rev(bar))
        delay(200)
        assertEquals(revision, c.state.revision, "a ring at the bar from before the jump asks for no sync")
        e.frames.send(rev(bar + 1))
        delay(300)
        assertEquals(revision, c.state.revision, "a ring above the bar asks for no sync either: the bell is closed at the stop")
        val sent = e.server.seen.drop(mark)
        assertTrue(sent.none { it == WireRoute.SYNC || it == WireRoute.PUSH || it == WireRoute.ACCOUNT_RECOVERY_REQUESTS }, "the stopped device sent nothing for it: $sent")
        assertEquals(listOf(bar), e.files.caches.values.map { it.cursor() }, "the copy's cursor is the number from before the jumped answer")
    }

    /**
     * What stays as it was: a `410` whose full list does not jump is taken, its count is recorded (the list is read, and
     * a count the empty list contradicts raises the alert as unreadable), and its number is the bar: a ring at it asks
     * for no pull, one above it pulls.
     */
    @Test fun onThe410RoadAFullListThatDoesNotJumpIsRecordedAsBefore() = runBlocking<Unit> {
        val e = env()
        val c = e.withACopy()
        e.server.gone = true
        e.server.rev += 3
        e.server.recovery = 2
        val mark = e.server.seen.size
        assertEquals(ActionResult.Ok, c.syncQuietly())
        delay(100)
        val sent = e.server.seen.drop(mark)
        val v = assertNotNull(e.app.vault)
        assertFalse(v.items.halted || v.items.stoppedAtJump, "no stop")
        assertEquals(listOf(WireRoute.SYNC, WireRoute.SYNC), sent.filter { it == WireRoute.SYNC }, "the delta answered 410, then the full list")
        assertEquals(2, v.recoveryRequestsCounted, "the full list's count is recorded")
        assertTrue(WireRoute.ACCOUNT_RECOVERY_REQUESTS in sent, "and the list is read: $sent")
        assertTrue(assertNotNull(e.app.alert(), "a count the list contradicts raises the alert").unreadable)

        e.server.gone = false
        val bar = e.server.rev
        val pulls = e.syncs()
        e.frames.send(rev(bar))
        delay(200)
        assertEquals(pulls, e.syncs(), "a ring at the full list's number pulls nothing")
        e.frames.send(rev(bar + 1))
        assertNotNull(withTimeoutOrNull(10_000) { while (e.syncs() == pulls) delay(5) }, "a ring above it pulls")
    }
}
