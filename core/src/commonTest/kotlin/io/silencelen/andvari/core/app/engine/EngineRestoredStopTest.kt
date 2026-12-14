package io.silencelen.andvari.core.app.engine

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
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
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
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An app's copy that stopped at a jump of the server's change counter stays stopped through a lock and an unlock, an
 * "update required" that comes and clears, and a restart of the app: each composes a new item engine over the same copy,
 * and the copy's mark halts it from its start. Over the real engine, a copy kept at rest and a server that answers as
 * told.
 */
class EngineRestoredStopTest {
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

    /**
     * [instance] with an honest item plane that keeps what is pushed; [tooOld]: a sync, and the read of the account's keys
     * (a route a stopped copy still sends), are answered "update required".
     */
    private class Server(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L

        /** The number of the server's last jump, served on every `/sync` answer once set: null, none served. */
        var lastJumpRev: Long? = null
        var tooOld = false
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
            if (tooOld && route == WireRoute.ACCOUNT_KEYS) return WireResult.Refused(426, WireError(WireErrors.UPGRADE_REQUIRED, "m"))
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.LINK_ACK -> WireResult.Ok(decode("{}"), 200)
                WireRoute.SYNC -> {
                    if (tooOld) return WireResult.Refused(426, WireError(WireErrors.UPGRADE_REQUIRED, "m"))
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = lastJumpRev)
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

    private class Env(val instance: FakeInstance, val server: Server, val files: Files, val state: MemoryDeviceState, val secure: MemoryDeviceState, val records: Records, val queue: InMemorySaveQueue, val app: EngineAppApi)

    /** A process over [from]'s server, files and stores (a restart), or a first one. */
    private fun env(from: Env? = null): Env {
        val instance = from?.instance ?: FakeInstance(crypto)
        val server = from?.server ?: Server(instance)
        val files = from?.files ?: Files()
        val state = from?.state ?: MemoryDeviceState()
        val secure = from?.secure ?: MemoryDeviceState()
        val records = from?.records ?: Records()
        val queue = from?.queue ?: InMemorySaveQueue()
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue)),
        ).also { it.start() }
        return Env(instance, server, files, state, secure, records, queue, app)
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

    private suspend fun EngineAppApi.unlockWith(password: String = strong) = unlock(snapshot.locked!!, password)

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    /** The vault open now is stopped at a jump: its engine halted by the mark, its content read-only, [names] listed. */
    private fun EngineAppApi.assertStopped(names: List<String>, what: String) {
        val v = assertNotNull(vault, what)
        assertTrue(v.items.halted && v.items.stoppedAtJump, "$what: halted by the copy's mark")
        val st = assertNotNull(content, what).state
        assertTrue(st.serverStopped, "$what: nothing can be saved")
        assertEquals(names, st.items.map { it.name }.sorted(), "$what: the copy reads as before")
    }

    @Test fun aStoppedCopyStaysStoppedThroughALockAnUnlockAnUpdateRequiredAndARestart() = runBlocking<Unit> {
        val e = env()
        val a = e.app
        open(a)
        // The first opening after the sign-up composes before the policy is read, so its copy is in memory; the next
        // opening keeps it at rest.
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlockWith())
        assertTrue(assertNotNull(a.vault).keptAtRest, "the copy is kept at rest")
        val c = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertFalse(assertNotNull(a.vault).items.halted)

        e.server.rev += 1_000_000_000L
        e.server.lastJumpRev = e.server.rev
        val said = c.syncQuietly()
        println("the sync that met the jump answered: $said")
        val names = listOf("Bank")
        a.assertStopped(names, "at the jump")

        a.lock()
        val sent = e.server.seen.size
        assertEquals(VaultUnlockResult.DONE, a.unlockWith())
        a.assertStopped(names, "after a lock and an unlock")
        assertTrue(e.server.seen.drop(sent).none { it == WireRoute.SYNC || it == WireRoute.PUSH }, "the opening pulled and pushed nothing: ${e.server.seen.drop(sent)}")

        // "Update required" comes, on a route a stopped copy still sends: it composes the vault again over the same copy.
        // No route a stopped copy sends is one the server checks the build on, so nothing it sends can clear it: it stays
        // until the app starts again (a state for a screen, in memory; the stop stays whatever it does).
        val origin = e.instance.origin
        e.server.tooOld = true
        a.keeper.clientFor(origin).call(WireRoute.ACCOUNT_KEYS, authenticated = true) { it }
        assertTrue(assertNotNull(a.vault).haltedForUpdate, "learned on an allowed route")
        a.assertStopped(names, "while an update is required")
        e.server.tooOld = false
        a.keeper.clientFor(origin).call(WireRoute.ACCOUNT_KEYS, authenticated = true) { it }
        assertTrue(assertNotNull(a.vault).haltedForUpdate, "an answer on a route the build is not checked on does not clear it")
        a.assertStopped(names, "after an answer that is not update required")
        val refused = e.server.seen.size
        a.keeper.clientFor(origin).call(WireRoute.LINK_ACK, authenticated = true) { it }
        assertEquals(refused, e.server.seen.size, "a route the build is checked on is not sent over a stopped copy")
        assertTrue(assertNotNull(a.vault).haltedForUpdate, "so it stays")
        a.assertStopped(names, "while it stays")

        // A restart of the app over the same copy.
        val again = env(e)
        val before = e.server.seen.size
        assertEquals(VaultUnlockResult.DONE, again.app.unlockWith())
        assertFalse(assertNotNull(again.app.vault).haltedForUpdate, "a start begins clear")
        again.app.assertStopped(names, "after a restart")
        assertTrue(e.server.seen.drop(before).none { it == WireRoute.SYNC || it == WireRoute.PUSH }, "the restarted opening pulled and pushed nothing")
    }
}
