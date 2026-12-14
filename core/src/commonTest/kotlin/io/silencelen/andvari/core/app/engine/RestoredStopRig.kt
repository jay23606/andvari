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
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.Clocks
import io.silencelen.andvari.core.client.session.PlatformKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AttachmentMeta
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationOp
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
import kotlinx.coroutines.withTimeout
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rig of the tests of a copy stopped at a jump of the server's change counter and of the ends of that stop: the real
 * app interface over a fake server whose item plane keeps what is pushed and answers pulls at a number the test sets,
 * cache files kept in memory by name (durable, as the SQLite file is), and stores a restart takes over.
 */
internal object RestoredStopRig {
    const val STRONG = "correct horse Battery 9 staple"
    const val EMAIL = "alice@example.com"

    /** How far above the cursor a test's server answers to stop a copy: far above the engine's own bar. */
    const val JUMP = 1_000_000_000L

    /**
     * Cache files in memory, by name, recorded: what was opened and what was deleted. [failOpen]: an open throws.
     * [memoryOnly]: the platform hands an opening a cache in memory, and no file (as the computer does under a settings
     * file it cannot read). A mark is read as the real stores read it, without opening or making a file.
     */
    class Files : VaultCacheFiles {
        val opened = ArrayList<String>()
        val deleted = ArrayList<String>()
        val caches = HashMap<String, VaultCache>()
        var failOpen = false
        var memoryOnly = false

        /** The files, by name, that cannot be opened nor have their mark read now, as [failOpen] does for every file. */
        val unreadable = HashSet<String>()

        /** The cursor kept in every file cannot be read (a value that is not a whole number). */
        var cursorUnreadable = false

        /** Every file's opening throws while its mark is still read ([stopMarked] answers as before). */
        var openFails = false

        /** Every file opens, but the opened copy's own reading of the mark throws, while [stopMarked] still reads it. */
        var rereadFails = false

        /** The files, by name, whose mark cannot be read ([stopMarked] answers null) while they still open as before. */
        val markUnreadable = HashSet<String>()

        /** Runs at the start of every opening of a file, before it fails or opens (a cancellation in the middle of it). */
        var duringOpen: (() -> Unit)? = null
        override fun open(fileName: String, userId: String): VaultCache {
            duringOpen?.invoke()
            if (failOpen || openFails || fileName in unreadable) throw IllegalStateException("this cache file cannot be opened now")
            if (memoryOnly) return InMemoryVaultCache()
            opened += fileName
            val cache = caches.getOrPut(fileName) {
                object : VaultCache by InMemoryVaultCache() {
                    override val durable: Boolean get() = true
                    override fun cursorRead(): Long? = if (cursorUnreadable) null else cursor()
                }
            }
            if (!rereadFails) return cache
            return object : VaultCache by cache {
                override fun clientState(key: String): String? = throw IllegalStateException("this cache file cannot be read now")
            }
        }
        override fun stopMarked(fileName: String, userId: String): Boolean? {
            if (failOpen || fileName in unreadable || fileName in markUnreadable) return null
            return caches[fileName]?.let { it.clientState(ItemStore.RESTORED_STOP) != null } ?: false
        }
        /** What waits in a file, read as the real stores read it: without opening or making a file. */
        override fun holdsUnsent(fileName: String, userId: String): Boolean? {
            if (failOpen || openFails || fileName in unreadable) return null
            val c = caches[fileName] ?: return false
            return c.queueInOrder().isNotEmpty() || c.heldVaults().any { it.parked.isNotEmpty() }
        }

        /** The next deletions fail: the file stays, and [delete] answers false. */
        var failDelete = false
        override fun delete(fileName: String): Boolean {
            if (failDelete) return false
            deleted += fileName
            caches.remove(fileName)
            return true
        }
    }

    class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore {
            val base = records.getOrPut(name) { InMemoryFillSnapshots() }
            return object : FillSnapshotStore by base {
                override fun delete() {
                    base.delete()
                    if (rest.remove(name) != null) done()
                }
            }
        }

        override fun blobs(name: String): BlobStore {
            val base = blobs.getOrPut(name) { InMemoryBlobs() }
            return object : BlobStore by base {
                override fun delete(id: String) {
                    base.delete(id)
                    val r = restBlobs[name] ?: return
                    r.remove(id)
                    if (r.isEmpty()) {
                        restBlobs.remove(name)
                        done()
                    }
                }
                override fun clear() {
                    base.clear()
                    if (restBlobs.remove(name) != null) done()
                }
            }
        }

        /**
         * The records and files taken into the run that stay at rest until each is done, as the desktop keeps them with its
         * switch off, by name: what the run writes or puts is its own memory only; a file at rest changes only through
         * [heldFile], and goes with its deletion or with the last of the files.
         */
        val rest = HashMap<String, ByteArray>()
        val restBlobs = HashMap<String, HashMap<String, ByteArray>>()
        private val whenDone = ArrayList<Pair<String, () -> Unit>>()

        private fun done() {
            val due = whenDone.filter { (p, _) -> !heldAtRest(p) }
            whenDone.removeAll(due)
            due.forEach { it.second() }
        }

        override fun heldFile(name: String): FillSnapshotStore? {
            if (name !in rest) return null
            return object : FillSnapshotStore {
                override fun write(bytes: ByteArray): Boolean {
                    if (name !in rest) return false
                    rest[name] = bytes.copyOf()
                    return true
                }
                override fun read(): ByteArray? = rest[name]?.copyOf()
                override fun delete() {
                    if (rest.remove(name) != null) done()
                }
            }
        }

        override fun heldAtRest(prefix: String): Boolean =
            rest.keys.any { it.startsWith(prefix) } || restBlobs.keys.any { it.startsWith(prefix) } || unreadAtRest(prefix)

        override fun whenNoneHeld(prefix: String, then: () -> Unit) {
            if (heldAtRest(prefix)) whenDone += prefix to then else then()
        }

        /**
         * Records set at rest where the run does not read them, as a platform whose own consent to keep them is off holds
         * them (the desktop's records with "Keep me signed in" off): by name, out of [records] and [blobs].
         */
        val unread = HashMap<String, ByteArray>()
        val unreadBlobs = HashMap<String, Map<String, ByteArray>>()

        /** The next carries fail: what lies at rest stays there. */
        var carryFails = false

        /** Called at each carry, before anything moves. */
        var onCarry: (() -> Unit)? = null

        /** Every record and file set of [prefix] goes to rest, unread by the run. */
        fun setAside(prefix: String) {
            records.keys.filter { it.startsWith(prefix) }.forEach { n -> records.remove(n)?.read()?.let { unread[n] = it } }
            blobs.keys.filter { it.startsWith(prefix) }.forEach { n -> blobs.remove(n)?.let { b -> unreadBlobs[n] = b.ids().associateWith { id -> b.get(id)!! } } }
        }

        override fun carryIntoRun(prefix: String): Boolean {
            if (!unreadAtRest(prefix)) return true
            onCarry?.invoke()
            if (carryFails) return false
            // A kept save, its files and a move stay at rest until each is done.
            fun untilDone(n: String) = listOf(ContentStores.KEPT_SAVES, ContentStores.FILES, ContentStores.MOVES).any { n.endsWith(it) }
            unread.keys.filter { it.startsWith(prefix) }.forEach { n ->
                val b = unread.remove(n)!!
                record(n).write(b)
                if (untilDone(n)) rest[n] = b.copyOf()
            }
            unreadBlobs.keys.filter { it.startsWith(prefix) }.forEach { n ->
                val m = unreadBlobs.remove(n)!!
                m.forEach { (id, b) -> blobs(n).put(id, b) }
                if (untilDone(n) && m.isNotEmpty()) restBlobs[n] = HashMap(m)
            }
            return true
        }

        override fun unreadAtRest(prefix: String): Boolean = unread.keys.any { it.startsWith(prefix) } || unreadBlobs.keys.any { it.startsWith(prefix) }
    }

    /**
     * [instance] with an honest item plane that keeps what is pushed, answering every pull at [rev]; [down]: no answer to a
     * pull or a push; [offlineCache]: whether its policy allows a copy at rest.
     */
    class Server(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L

        /** The number of the server's last jump, served on every `/sync` answer and with the rules once set: null, none served. */
        var lastJumpRev: Long? = null

        /** Whether the rules' answer carries [lastJumpRev]; false: a server older than that field serves it on `/sync` only. */
        var rulesCarryJump = true
        var down = false
        var offlineCache = true
        val items = ArrayList<SyncItem>()
        val seen = ArrayList<WireRoute>()

        /** The cursors this device pulled from, in order. */
        val pulledSince = ArrayList<Long>()

        /** The policy's largest file, and the most an item's files may hold together (bytes). */
        var fileMaxBytes = 1L

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, offlineCache, 3600, 30, fileMaxBytes, fileMaxBytes, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
                lastJumpRev = lastJumpRev.takeIf { rulesCarryJump }),
        )

        /** The rules' answer as this server serves it now, with [extra] written into its object as raw JSON members. */
        fun policyWith(extra: String): String = policy().trimEnd().removeSuffix("}") + "," + extra + "}"

        /** An answer the test sets for a route, in place of the instance's: a body to decode, or a refusal or no answer. */
        val override = HashMap<WireRoute, WireResult<String>>()

        /** Files are kept as they go up, and served as kept; false (the default): no answer to either. */
        var filesAnswer = false

        /** The files kept, by id, as they went up (encrypted). */
        val files = HashMap<String, ByteArray>()

        /** The id of every change pushed while the server answered, in the order they came, each time it came. */
        val pushedIds = ArrayList<String>()

        /** The id of every change the server took, once each: a change sent again is answered from [journal]. */
        val takenIds = ArrayList<String>()

        /** The answer to each change taken, by its id. */
        val journal = HashMap<String, MutationResult>()

        /** Every pushed change is denied (kept by the device as a refused change set aside for a later pull to judge). */
        var denyPushes = false

        /**
         * The next push is taken as usual but answered as a conflict whose displaced value the server left out, so the
         * device reads the item's history before it settles the row; once, then false again.
         */
        var omitDisplacedOnce = false

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            seen += route
            if (!filesAnswer || route != WireRoute.ATTACHMENT_UPLOAD) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val id = pathParams.getValue("attachmentId")
            files[id] = body.copyOf()
            val q = query.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
            val sha = Bytes.toHexLower(createCryptoProvider().sha256(body))
            val meta = AttachmentMeta(id, q["itemId"].orEmpty(), q["vaultId"].orEmpty(), body.size.toLong(), sha, instance.now)
            return WireResult.Ok(decode(WireJson.json.encodeToString(AttachmentMeta.serializer(), meta)), 200)
        }

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> {
            seen += route
            if (!filesAnswer) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val kept = files[pathParams["attachmentId"]] ?: return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            return WireResult.Ok(kept.copyOf(), 200)
        }

        /**
         * Something that happens on this device while the server holds a request of that route, before it answers: run
         * once, at the route's next request.
         */
        val during = HashMap<WireRoute, suspend () -> Unit>()

        /** Every request as it reached this server since the last start of a process over it: route, bearer or not, body. */
        class Sent(val route: WireRoute, val authenticated: Boolean, val body: String?)

        val sent = ArrayList<Sent>()

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            seen += route
            sent += Sent(route, authenticated, bodyJson)
            during.remove(route)?.invoke()
            override[route]?.let { r ->
                return when (r) {
                    is WireResult.Ok -> WireResult.Ok(decode(r.value), 200)
                    is WireResult.Refused -> r
                    is WireResult.NoAnswer -> r
                }
            }
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.LINK_ACK -> WireResult.Ok(decode("{}"), 200)
                WireRoute.SYNC -> {
                    if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    pulledSince += since
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = lastJumpRev)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    pushedIds += b.mutations.map { it.mutationId }
                    val omit = omitDisplacedOnce.also { omitDisplacedOnce = false }
                    val results = b.mutations.map { m ->
                        if (denyPushes) return@map MutationResult(m.mutationId, MutationStatus.DENIED)
                        // A change sent again under its id is answered from the journal, as the server does: taken once.
                        journal[m.mutationId]?.let { return@map it }
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        takenIds += m.mutationId
                        (if (omit) MutationResult(m.mutationId, MutationStatus.CONFLICT, rev, serverItemOmitted = true)
                        else MutationResult(m.mutationId, MutationStatus.APPLIED, rev)).also { journal[m.mutationId] = it }
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }
    }

    /** The platform's own consent to keep a copy at rest, as the test switches it. */
    class Consent(var on: Boolean = true)

    /**
     * A stop of the process at one write to either device store, as a process that ends there: [at] names the write that is
     * not made, [after] the write that is made last; every write after the stop throws, so nothing after it lands. Each
     * process has its own (a restart has none).
     */
    class Stop {
        var at: ((String, String?) -> Boolean)? = null
        var after: ((String, String?) -> Boolean)? = null
        var stopped = false
            private set

        fun write(key: String, value: String?, made: () -> Unit) {
            if (stopped) throw IllegalStateException("the process stopped before $key")
            if (at?.invoke(key, value) == true) {
                stopped = true
                throw IllegalStateException("the process stopped at $key")
            }
            made()
            if (after?.invoke(key, value) == true) stopped = true
        }
    }

    /** [inner] as the engine writes it, through [stop]. */
    class Stoppable(private val inner: MemoryDeviceState, private val stop: Stop) : DeviceState {
        override fun get(key: String): String? = inner.get(key)
        override fun keys(): Set<String> = inner.keys()
        override fun set(key: String, value: String?) = stop.write(key, value) { inner.set(key, value) }
    }

    class Env(
        val instance: FakeInstance,
        val server: Server,
        val files: Files,
        val state: MemoryDeviceState,
        val secure: MemoryDeviceState,
        val records: Records,
        val queue: InMemorySaveQueue,
        val consent: Consent,
        val app: EngineAppApi,
        /** This process's stop at a write ([Stop]); none set, nothing stops. A process made outside [env] has one that stops nothing. */
        val stop: Stop = Stop(),
    )

    /**
     * A process over [from]'s server, files and stores (a restart), or a first one; a computer's app where [desktop]; over
     * [from]'s server only, with stores of its own, where [otherDevice]; with the platform's key wrap [keyWrap] and the
     * clocks [clocks] where given (a quick unlock can be turned on then); the engine's own scope on [main] (by default
     * unconfined: a launch runs at once, inside its caller).
     */
    fun env(
        crypto: CryptoProvider, from: Env? = null, desktop: Boolean = false, otherDevice: Boolean = false,
        keyWrap: PlatformKeyWrap? = null, clocks: Clocks? = null, main: kotlin.coroutines.CoroutineContext = Dispatchers.Unconfined,
    ): Env {
        val instance = from?.instance ?: FakeInstance(crypto)
        val server = from?.server ?: Server(instance)
        server.sent.clear()
        val same = from?.takeIf { !otherDevice }
        val files = same?.files ?: Files()
        val state = same?.state ?: MemoryDeviceState()
        val secure = same?.secure ?: MemoryDeviceState()
        val records = same?.records ?: Records()
        val queue = same?.queue ?: InMemorySaveQueue()
        val consent = same?.consent ?: Consent()
        val stop = Stop()
        val engine = AppEngine(if (desktop) AppPlatform.LINUX else AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            Stoppable(state, stop), Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = main, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue), keyWrap = keyWrap, clocks = clocks)
        val app = (if (desktop) EngineDesktopAppApi(engine) else EngineAppApi(engine)).also { it.start() }
        return Env(instance, server, files, state, secure, records, queue, consent, app, stop)
    }

    /**
     * [routes] as the first requests of a new start send them (design §4.4): the server's card is read, with no
     * credential, before the first of them that carries one.
     */
    fun cardReadFirst(routes: List<WireRoute>): List<WireRoute> {
        val i = routes.indexOfFirst { !it.credentialFree }
        return if (i < 0) routes else routes.take(i) + WireRoute.INSTANCE + routes.drop(i)
    }

    /** Since this process started, the card's read went before every request that carries a credential, with no bearer and no body. */
    fun Env.cardReadCarriedNothing() {
        val all = server.sent
        val card = all.indexOfFirst { it.route == WireRoute.INSTANCE }
        val credentialed = all.indexOfFirst { it.authenticated || !it.route.credentialFree }
        assertTrue(card >= 0 && (credentialed < 0 || card < credentialed), "the card is read before any credential goes: ${all.map { it.route }}")
        assertFalse(all[card].authenticated, "the card's read carries no bearer")
        assertNull(all[card].body, "the card's read carries no body")
    }

    inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    /** Sign up through the screens and confirm the kit: the vault is open. */
    suspend fun Env.signUp() {
        val a = app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", STRONG, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    suspend fun Env.unlock() = assertEquals(VaultUnlockResult.DONE, app.unlock(app.snapshot.locked!!, STRONG))

    /**
     * Signed up, and opened again so that the copy is kept at rest (the first opening composes before the policy is read),
     * with "Bank" saved and synced: the vault is open, and not stopped.
     */
    suspend fun Env.copyAtRest() {
        signUp()
        app.lock()
        unlock()
        assertTrue(assertNotNull(app.vault).keptAtRest, "the copy is kept at rest")
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertTrue(cursor() > 0, "the copy has a cursor")
    }

    /** The account kept now, as (origin, user id). */
    fun Env.account(): Pair<String, String> = assertNotNull(app.keeper.session).let { it.origin to it.userId }

    fun Env.cacheName(): String = account().let { (o, u) -> EngineVault.cacheName(app, o, u) }

    /** The account's cache file as it is now; null once it is deleted. */
    fun Env.cache(): VaultCache? = files.caches[cacheName()]

    /** The copy's mark of a stop, read from its file (null: not stopped, or no file). */
    fun Env.mark(): String? = cache()?.clientState(ItemStore.RESTORED_STOP)

    fun Env.cursor(): Long = assertNotNull(cache()).cursor()

    /**
     * The stop written into the copy at rest while no item engine is open over it (locked): the copy's cursor and a number
     * served far above it, as the item engine writes them.
     */
    fun Env.writeMark() {
        assertEquals(AppPhase.LOCKED, app.snapshot.phase, "written while no item engine is open over the copy")
        val cache = assertNotNull(cache())
        val cursor = cache.cursor()
        ItemStore(cache).setRestoredStop(cursor, cursor + JUMP)
    }

    /** A copy at rest, locked, stopped by its mark written then; unlocked again with the master password. */
    suspend fun Env.stoppedByMark() {
        copyAtRest()
        app.lock()
        writeMark()
        unlock()
    }

    /** A copy at rest stopped through the stop's own course: a pull answered far above the cursor while the vault is open. */
    suspend fun Env.stoppedThroughCourse() {
        copyAtRest()
        jumpNow()
    }

    /** The open copy at rest meets the jump at its next pull: it stops, and carries the mark. */
    suspend fun Env.jumpNow() {
        assertTrue(mark() == null, "not stopped before the jump")
        server.rev += JUMP
        server.lastJumpRev = server.rev
        assertNotNull(app.content).syncQuietly()
        val v = assertNotNull(app.vault)
        assertTrue(v.items.stoppedAtJump && v.items.halted, "stopped at the jump")
        assertNotNull(mark(), "the copy carries the mark")
    }

    /**
     * The open copy at rest meets the jump at a pull of its own while the server holds a request of [route] (the request
     * left before the stop): the copy stops and carries its mark before that request is answered.
     */
    fun Env.jumpWhileHeld(route: WireRoute) {
        server.during[route] = {
            withTimeout(10_000) { jumpNow() }
        }
    }

    /** From the first screen to the password screen of a sign-in at this server, then the sign-in. */
    suspend fun Env.signInAgain(): SignInAnswer {
        val a = app
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), server.origin))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        return a.entry.submitSignIn(a.at(), EMAIL, STRONG)
    }

    /** The device state's keys that begin with [prefix]. */
    fun Env.keysStarting(prefix: String): List<String> = state.keys().filter { it.startsWith(prefix) }
}
