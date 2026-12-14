package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExtensionFill
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.FillUnlockRecord
import io.silencelen.andvari.core.app.FillUnlockStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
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
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The bed of the cases about the record the app hands its extensions: the real engine over a stand-in server with an
 * item plane, a stand-in platform key ([TestKeyWrap], which also plays the key the extensions reach) and clocks a test
 * moves by hand, with the App Group's stores in memory. A new process ([FillUnlockRig.restart]) keeps every store.
 */
internal class FillUnlockRig(val crypto: CryptoProvider, alsoAt: List<String> = emptyList()) {
    val strong = "correct horse Battery 9 staple"
    val instance = FakeInstance(crypto)
    val server = ItemPlane(instance)
    val transport = BearerTransport(mapOf(instance.origin to server) + alsoAt.associateWith { server })
    val state = MemoryDeviceState()
    val secure = MemoryDeviceState()
    val wrap = TestKeyWrap()
    val clocks = TestClocks(wall = instance.now)
    val record = WatchedStore()
    val fill = InMemoryFillSnapshots()
    val queue = InMemorySaveQueue()

    /** The queue of uses the extension writes beside the queue of saves. */
    val uses = InMemorySaveQueue()
    private val disk = Records()
    private val files = Files()
    var app: EngineAppApi = process()
        private set

    private fun process(): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.IOS, "iPhone", transport, state, secure, crypto, { instance.now }, baked = null, storeBuild = false, stores = null,
            main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, keyWrap = wrap, clocks = clocks, cacheFiles = files,
            contentStores = ContentStores(crypto, disk, queue, fill, uses), keepsAtRest = { true }, fillUnlock = record),
    ).also { it.start() }

    /** The app stops and starts again over the same stores. */
    fun restart() {
        app.close()
        app = process()
    }

    /** The extension's fill, over the App Group's stores and the same platform key and clocks. */
    fun extension(recordStore: FillUnlockStore = record.forExtension): ExtensionFill = ExtensionFill(crypto, recordStore, fill, queue, wrap, clocks, uses)

    /** Move both clocks on by [ms] (the server's, the device's wall and monotonic clocks). */
    fun advance(ms: Long) {
        instance.now += ms
        clocks.wall += ms
        clocks.mono += ms
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Sign-up of [email] at the stand-in server, through the kit: the vault is open. */
    suspend fun signUp(email: String = "alice@example.com") {
        val a = app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    /** Signed up, the policy read, quick unlock turned on: the vault is open. */
    suspend fun enrolled(email: String = "alice@example.com") {
        signUp(email)
        assertEquals(QuickEnrolResult.DONE, app.settings.turnOnQuickUnlock(assertNotNull(app.snapshot.account).quickUnlock))
    }

    /** The record as the App Group holds it now, decoded; null when none is there (or it is not one). */
    fun shared(): FillUnlockRecord? = record.bytes?.let(FillUnlockRecord::decode)

    /**
     * The App Group item the record lives in, as the app is handed it: the test sees every read the app makes of it
     * ([reads]; the extensions read through [forExtension], counted apart), every write and every removal, and can make
     * the next removals fail ([failDeletes]: each failing one leaves the record and answers false) or throw
     * ([throwDeletes]: each throwing one leaves the record).
     */
    class WatchedStore : FillUnlockStore {
        var bytes: ByteArray? = null
        var reads = 0
        var extensionReads = 0
        var writes = 0
        var deletes = 0
        var failDeletes = 0
        var throwDeletes = 0

        override fun write(bytes: ByteArray): Boolean {
            this.bytes = bytes.copyOf()
            writes++
            return true
        }

        override fun read(): ByteArray? {
            reads++
            return bytes?.copyOf()
        }

        override fun delete(): Boolean {
            deletes++
            if (throwDeletes > 0) {
                throwDeletes--
                throw IllegalStateException("the store's removal threw")
            }
            if (failDeletes > 0) {
                failDeletes--
                return false
            }
            bytes = null
            return true
        }

        /** The same item as the extensions see it: their reads are not the app's. */
        val forExtension: FillUnlockStore = object : FillUnlockStore {
            override fun write(bytes: ByteArray): Boolean = this@WatchedStore.write(bytes)
            override fun read(): ByteArray? {
                extensionReads++
                return bytes?.copyOf()
            }
            override fun delete(): Boolean = this@WatchedStore.delete()
        }

        /** What something else in the shared storage puts there, unseen by [writes]. */
        fun plant(bytes: ByteArray?) {
            this.bytes = bytes
        }
    }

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
     * [instance] with an item plane that keeps what it is sent and serves it back: every stored row at a sync from the
     * start, the rows changed since otherwise. Every other route is [instance]'s own (its overrides included).
     */
    class ItemPlane(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = LinkedHashMap<String, SyncItem>()

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route in instance.override) return instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            return when (route) {
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.substringBefore('&')?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val rows = items.values.filter { since == 0L || it.rev > since }
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), rows, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items[m.itemId] = SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            m.item?.formatVersion ?: 1, m.item?.attachmentIds.orEmpty(), m.item?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }
    }
}
