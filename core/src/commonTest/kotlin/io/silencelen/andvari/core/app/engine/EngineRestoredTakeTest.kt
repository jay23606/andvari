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
import io.silencelen.andvari.core.client.items.AfterRestore
import io.silencelen.andvari.core.client.items.ItemStore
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
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An app built to take what the server holds after a restore ([AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS]): a sync after
 * the server was put back from a backup takes the server's items, and through a lock, an unlock and a restart of the app
 * the vault opens writable with them, with no line of the stop. Over the real engine, a copy kept at rest and a server
 * that answers as told; the same rig as [EngineRestoredStopTest].
 */
class EngineRestoredTakeTest {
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

    /** [instance] with an honest item plane that keeps what is pushed. */
    private class Server(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L

        /** The number of the server's last jump, served on every `/sync` answer once set: null, none served. */
        var lastJumpRev: Long? = null
        val items = ArrayList<SyncItem>()
        val seen = ArrayList<WireRoute>()
        val pullsSince = ArrayList<Long>()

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
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    pullsSince += since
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
                        items += SyncItem(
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

    /** A process over [from]'s server, files and stores (a restart), or a first one; its host's setting is [afterRestore]. */
    private fun env(afterRestore: AfterRestore, from: Env? = null): Env {
        val instance = from?.instance ?: FakeInstance(crypto)
        val server = from?.server ?: Server(instance)
        val files = from?.files ?: Files()
        val state = from?.state ?: MemoryDeviceState()
        val secure = from?.secure ?: MemoryDeviceState()
        val records = from?.records ?: Records()
        val queue = from?.queue ?: InMemorySaveQueue()
        val app = EngineAppApi(
            AppEngine(AppPlatform.IOS, "iPhone", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue), afterRestore = afterRestore),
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

    /** The vault open now is writable and not stopped, lists [names], and no line of the stop is shown. */
    private fun EngineAppApi.assertTaken(names: List<String>, what: String) {
        val v = assertNotNull(vault, what)
        assertFalse(v.items.halted || v.items.stoppedAtJump, "$what: not halted")
        val st = assertNotNull(content, what).state
        assertFalse(st.serverStopped, "$what: it can be saved")
        assertEquals(names, st.items.map { it.name }.sorted(), "$what: the server's items")
        assertEquals(emptyList(), assertNotNull(snapshot.account, what).restoredStop, "$what: no line of the stop")
        assertFalse(signOutCheck()?.restoredStop == true, "$what: the sign-out asks nothing about a stop")
    }

    @Test fun afterARestoreTheVaultOpensWritableWithTheServersItemsThroughALockAnUnlockAndARestart() = runBlocking<Unit> {
        val e = env(AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS)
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
        // The operator's backup is taken here; the next save reaches the server after it.
        val backup = ArrayList(e.server.items)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Only here"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(listOf("Bank", "Only here"), c.state.items.map { it.name }.sorted())

        // The server is put back from the backup by the restore command: its counter jumps and its number is served.
        e.server.items.clear()
        e.server.items.addAll(backup)
        e.server.rev += 1_000_000_000L
        e.server.lastJumpRev = e.server.rev
        val pulls = e.server.pullsSince.size
        assertEquals(ActionResult.Ok, c.syncQuietly(), "the sync that met the restore")
        assertEquals(0L, e.server.pullsSince.drop(pulls).last(), "the full list was asked for")
        val names = listOf("Bank")
        a.assertTaken(names, "at the restore")
        assertTrue(e.files.caches.isNotEmpty(), "the copy at rest")
        for (copy in e.files.caches.values) assertNull(copy.clientState(ItemStore.RESTORED_STOP), "no mark in the copy")

        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlockWith())
        a.assertTaken(names, "after a lock and an unlock")
        val after = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, after.saveLogin(null, login("After"), null), "a save after the unlock")
        assertEquals(ActionResult.Ok, after.syncQuietly())
        a.assertTaken(listOf("After", "Bank"), "after a save")

        // A restart of the app over the same copy.
        val again = env(AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS, e)
        assertEquals(VaultUnlockResult.DONE, again.app.unlockWith())
        again.app.assertTaken(listOf("After", "Bank"), "after a restart")
        val pushes = e.server.seen.count { it == WireRoute.PUSH }
        assertEquals(ActionResult.Ok, assertNotNull(again.app.content).saveLogin(null, login("After the restart"), null))
        assertEquals(ActionResult.Ok, assertNotNull(again.app.content).syncQuietly())
        assertTrue(e.server.seen.count { it == WireRoute.PUSH } > pushes, "the save was sent")
        again.app.assertTaken(listOf("After", "After the restart", "Bank"), "after a save after the restart")
    }
}
