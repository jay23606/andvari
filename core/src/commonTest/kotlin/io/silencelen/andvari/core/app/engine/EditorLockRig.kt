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
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncLogHead
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The beds of this set (rig, NOT a seam; no placeholder here).
 *
 * A [Device] is what one phone keeps between runs of the app: its device state, its cache files and the platform's
 * files of the content's kept records ([Disk]). A [World] is one run of the app ([EngineAppApi]) on a device, over a
 * pretend [Server] that answers sync and push as a real one does (every change applied), so saves reach the server and
 * the next unlock reads them back. A new [World] over the same [Device] is the app started again after the system ended
 * it.
 *
 * Accounts are made by the person's own sign-up on a device, as the app makes them; every made-up value is short.
 */
internal object EditorLockRig {
    val crypto: CryptoProvider = createCryptoProvider()
    const val STRONG = "correct horse Battery 9 staple"
    const val ALICE = "alice@example.com"
    const val BOB = "bob@example.com"

    /** The vault's cache files of a device: durable, in memory. */
    class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache = caches.getOrPut(fileName) {
            object : VaultCache by InMemoryVaultCache() {
                override val durable = true
            }
        }

        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    /** The platform's files of the content's kept records, shared by every run of the app on one device. */
    class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    /** One device: what a new run of the app on it finds again. */
    class Device(val platform: AppPlatform = AppPlatform.ANDROID) {
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val files = Files()
        val disk = Disk()
    }

    /** A pretend server: the instance's own routes, and sync, push and the vault logs as a server answers them. */
    class Server(val instance: FakeInstance = FakeInstance(crypto)) {
        val logs = LinkedHashMap<String, MutableList<String>>()
        val meta = HashMap<String, String>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

        fun client(caller: () -> String?): WireClient = object : WireClient {
            override val origin: String = instance.origin
            override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                instance.callBytes(route, pathParams, query, body, authenticated, decode)

            override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
                instance.fetchBytes(route, pathParams, query, authenticated)

            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                val user = caller()
                fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
                return when (route) {
                    WireRoute.ACCOUNT_STATE_GET -> {
                        val (sealed, seq) = states[user] ?: (null to 0L)
                        ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                    }
                    WireRoute.ACCOUNT_STATE_PUT -> {
                        val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                        val seq = states[user]?.second ?: 0L
                        if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                        states[user!!] = put.sealedState to seq + 1
                        ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1)))
                    }
                    WireRoute.SYNC -> {
                        val since = query?.removePrefix("since=")?.toLongOrNull()
                        val mine = grants.values.filter { it.userId == user }
                        val personal = instance.accounts.values.firstOrNull { it.userId == user }?.personalWrap?.vaultId
                        val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty() + mine.mapNotNull { g ->
                            val log = logs[g.vaultId] ?: return@mapNotNull null
                            SyncVault(g.vaultId, "shared", rev, meta[g.vaultId].orEmpty(), 0, SyncLogHead(log.size - 1L, head(log)))
                        }
                        val served = items.values.filter { i -> i.vaultId == personal || mine.any { it.vaultId == i.vaultId } }
                        ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, mine, served, emptyList<String>(), emptyList(), 0, 0)))
                    }
                    WireRoute.PUSH -> {
                        val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                        val results = req.mutations.map { m ->
                            val r = rev++
                            val body = m.item
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                                body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                            MutationResult(m.mutationId, "applied", newItemRev = r)
                        }
                        ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                    }
                    WireRoute.LOG_FETCH -> {
                        val log = logs[pathParams.getValue("vaultId")] ?: return WireResult.Refused(403, WireError("no_grant", "m"))
                        val from = ((query?.removePrefix("after=")?.toLong() ?: -1) + 1).toInt()
                        val page = if (from < log.size) log.subList(from, log.size).toList() else emptyList()
                        ok(WireJson.json.encodeToString(LogPage.serializer(), LogPage(page, LogHead(log.size - 1L, head(log), 0), deleted = null)))
                    }
                    WireRoute.LOG_APPEND -> {
                        val vaultId = pathParams.getValue("vaultId")
                        val log = logs.getOrPut(vaultId) { ArrayList() }
                        val req = WireJson.json.decodeFromString(LogAppendRequest.serializer(), bodyJson!!)
                        if (req.entry !in log) {
                            val frame = Bytes.fromB64(req.entry)
                            val prior = if (log.isEmpty()) null else VaultLog.replay(crypto, vaultId, log.map { Bytes.fromB64(it) }, from = null, known = KnownHashes.NONE_HELD).state
                            if (VaultLog.verify(crypto, vaultId, prior, frame, KnownHashes.NONE_HELD) !is Checked.Ok) return WireResult.Refused(400, WireError("bad_entry", "m"))
                            log += req.entry
                            when (val entry = VaultLog.parse(crypto, frame).valueOrNull()?.entry) {
                                is LogEntry.Genesis -> grants[vaultId to user!!] = SyncGrant(vaultId, user, VaultAccess.ROLE_OWNER, req.wrappedVk!!, rev)
                                is LogEntry.Add -> grants[vaultId to entry.member] = SyncGrant(vaultId, entry.member, entry.role.literal, "", rev, req.grant)
                                is LogEntry.Remove -> grants.remove(vaultId to entry.member)
                                else -> {}
                            }
                            req.metaBlob?.let { meta[vaultId] = it }
                        }
                        ok(WireJson.json.encodeToString(LogAppendResponse.serializer(), LogAppendResponse(rev++, LogHead(log.size - 1L, head(log), 0), null)))
                    }
                    WireRoute.VAULTS_DELETED -> ok("[]")
                    WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                }
            }
        }
    }

    /** One run of the app on [device] against [server]. */
    class World(val server: Server, val device: Device, val transport: BearerTransport, val app: EngineAppApi) {
        /** The content of the unlock on show. */
        val content: VaultContent get() = assertNotNull(app.content, "the vault is open")

        /** The user id of the account signed in now. */
        val userId: String get() = assertNotNull(app.keeper.session, "an account is signed in").userId
    }

    /** A run of the app on [device]: a new [EngineAppApi] over what the device keeps. */
    fun process(server: Server, device: Device): World {
        var self: EngineAppApi? = null
        val client = server.client { self?.keeper?.session?.userId }
        val transport = BearerTransport(mapOf(server.instance.origin to client))
        val app = EngineAppApi(
            AppEngine(device.platform, "Device", transport, device.state, device.secure, crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = device.files, keepsAtRest = { true }, contentStores = ContentStores(crypto, device.disk)),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return World(server, device, transport, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** The person's sign-up as [email] on [a]: the vault is open. */
    suspend fun signUp(a: EngineAppApi, email: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", STRONG, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "rig: signed up")
    }

    /** The person's sign-in as [email] on [w], from the first screens or from a lock screen. */
    suspend fun signIn(w: World, email: String) {
        val a = w.app
        val form = when (val now = a.snapshot.entry) {
            is EntryScreen.SignIn -> now
            else -> {
                if (a.snapshot.phase == AppPhase.LOCKED) a.signInAgain(assertNotNull(a.snapshot.locked))
                a.entry.openSignIn(a.at())
                a.entry.openPasswordSignIn(a.at())
                assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), w.server.instance.origin))
                val gate = a.snapshot.entry
                if (gate is EntryScreen.TrustGate) {
                    assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(gate))
                    a.at<EntryScreen.SignIn>()
                } else assertIs<EntryScreen.SignIn>(gate)
            }
        }
        assertEquals(SignInAnswer.DONE, a.entry.submitSignIn(form, email, STRONG), "rig: $email signs in")
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "rig: $email's vault is open")
    }

    /**
     * The unlock with the password, from the lock screen. Nothing is asked of the content after it: a Refresh would say
     * its own notice in place of the one the unlock opened with.
     */
    suspend fun unlock(w: World) {
        assertEquals(VaultUnlockResult.DONE, w.app.unlock(assertNotNull(w.app.snapshot.locked, "rig: a lock screen"), STRONG), "rig: unlocked")
        assertNotNull(w.app.content, "rig: the vault is open")
    }

    /** The person's sign-out, confirmed where the app asks. */
    suspend fun signOut(w: World) {
        val a = w.app
        val check = assertNotNull(a.signOutCheck(), "rig: a check")
        assertEquals(PlainResult.DONE, if (check.needsConfirmation) a.signOutConfirmed(check) else a.signOut(), "rig: signed out")
    }

    /** "Forget this server", from its card on the first screens. */
    suspend fun forgetTheServer(w: World) {
        val a = w.app
        val card = a.snapshot.instance ?: run {
            a.entry.openSignIn(a.at())
            a.entry.openPasswordSignIn(a.at())
            assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), w.server.instance.origin))
            (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
            assertNotNull(a.snapshot.instance, "rig: a card to forget, on ${a.snapshot.entry}")
        }
        assertEquals(PlainResult.DONE, a.instance.forgetServer(card), "rig: forgotten")
    }

    /**
     * Alice's phone: she signs up on it, the app is locked and unlocked once (so the server's policy has been read, as
     * it has on every later day), and her vault is read.
     */
    suspend fun alicesPhone(server: Server = Server()): World {
        val w = process(server, Device())
        signUp(w.app, ALICE)
        w.app.lock()
        unlock(w)
        assertEquals(ActionResult.Ok, w.content.refresh(), "rig: the vault read")
        return w
    }

    /** A login saved through the content as an editor saves one; its id. */
    suspend fun saved(w: World, name: String, password: String): String {
        val c = w.content
        assertEquals(ActionResult.Ok, c.saveLogin(null, login(name, password), null), "rig: $name saved")
        return c.state.items.single { it.name == name }.itemId
    }

    fun login(name: String, password: String) = LoginInput(name, "ann", password, listOf("https://bank.example"), "", "", false)

    /** The record at rest of what a lock cut short of [userId] at [w]'s server; null: none. */
    fun record(w: World, userId: String): ByteArray? =
        w.device.disk.records[ItemCacheNames.keptPrefix(crypto, w.server.instance.origin, userId) + EditorLockSeam.RECORD]?.read()

    /** Everything the device holds at rest besides the vault's own cache: every kept record and file, every device state value. */
    fun atRest(w: World): List<Pair<String, ByteArray>> {
        val out = ArrayList<Pair<String, ByteArray>>()
        for ((name, r) in w.device.disk.records) r.read()?.let { out += name to it }
        for ((name, set) in w.device.disk.blobSets) for (id in set.ids()) set.get(id)?.let { out += "$name/$id" to it }
        for (s in listOf(w.device.state, w.device.secure)) for (k in s.keys()) s.get(k)?.let { out += "state:$k" to it.encodeToByteArray() }
        return out
    }

    /** The forms a text could take in stored bytes: as it is, two bytes a character, hex, and Base64 of either alphabet. */
    fun forms(text: String): List<ByteArray> {
        val utf8 = text.encodeToByteArray()
        val utf16 = ByteArray(text.length * 2).also { b -> text.forEachIndexed { i, ch -> b[2 * i] = (ch.code and 0xff).toByte(); b[2 * i + 1] = (ch.code shr 8).toByte() } }
        val b64 = Bytes.toB64(utf8).trimEnd('=')
        return listOf(utf8, utf16, Bytes.toHexLower(utf8).encodeToByteArray(), b64.encodeToByteArray(), b64.replace('+', '-').replace('/', '_').encodeToByteArray())
    }

    /** Whether [hay] holds [needle] anywhere. */
    fun contains(hay: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > hay.size) return false
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(180_000) { body() } }
}
