package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.HeldVaultRow
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.RemovedGrantInfo
import io.silencelen.andvari.core.model.wire.SelfWrapPut
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncLogHead
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.VaultMemberSummary
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// What the tests of held copies under a server's policy share: a server that keeps each vault's log, the items pushed and
// the rules it answers (allowing or forbidding the offline copy), and can stop serving a vault (a purge after a deletion,
// or a vault it withholds); cache files in memory by name; one device over them, restarted at will; and the steps that
// make a held copy by the real road. This file is rig: a change to what it does needs a written security review.

/** Cache files in memory by name, answering as durable; every deletion asked for is recorded. */
internal class HeldWipeFiles : VaultCacheFiles {
    val opened = ArrayList<String>()
    val deleted = ArrayList<String>()
    val caches = HashMap<String, VaultCache>()

    /** Whether a file of that name is there now. */
    fun has(fileName: String): Boolean = fileName in caches

    override fun open(fileName: String, userId: String): VaultCache {
        opened += fileName
        return caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
    }

    override fun delete(fileName: String): Boolean {
        deleted += fileName
        caches.remove(fileName)
        return true
    }

    override fun rename(from: String, to: String): Boolean {
        if (to in caches) return false
        caches.remove(from)?.let { caches[to] = it }
        return true
    }
}

/**
 * A server over [instance] that answers the item and vault routes itself: each vault's log (appends verified as an honest
 * server verifies them), the grants a genesis makes, the items pushed (each change taken once by its id), and the rules
 * ([forbid]). [down]: no answer to a sync or a push; [upAfterPolicy]: the network comes back with the next read of the
 * rules; [offline]: no answer to anything. [gone]: vaults it no longer serves at all, by why (`deleted` after a purge, `removed` for one it withholds or
 * claims the person was removed from): neither the vault, its grant nor its items are served, and each is named in every
 * sync answer's removed grants.
 */
internal class HeldWipeServer(private val crypto: CryptoProvider, val instance: FakeInstance) {
    val logs = LinkedHashMap<String, MutableList<String>>()
    val meta = HashMap<String, String>()
    val grants = HashMap<Pair<String, String>, SyncGrant>()
    val items = LinkedHashMap<String, SyncItem>()
    val gone = LinkedHashMap<String, String>()
    var rev = 1L
    var forbid = false
    var down = false
    var upAfterPolicy = false

    /** No route is answered at all (the device has no connection): an unlock can only use what is kept on the device. */
    var offline = false

    /** Each read of the rules, in order: true where it was answered with a rule that forbids the copy. */
    val policyAnswers = ArrayList<Boolean>()

    /** Every change pushed, as (vault, mutation id, answer), in the order received. */
    val pushed = ArrayList<Triple<String, String, String>>()

    /** The changes it took, by id (a change it already holds is taken once). */
    val taken = LinkedHashSet<String>()

    private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

    fun deleted(vaultId: String): Boolean =
        logs[vaultId]?.lastOrNull()?.let { VaultLog.parse(crypto, Bytes.fromB64(it)).valueOrNull()?.entry is LogEntry.Delete } == true

    private fun personalOf(user: String?): String? = instance.accounts.values.firstOrNull { it.userId == user }?.personalWrap?.vaultId
        ?: instance.accounts.values.lastOrNull()?.personalWrap?.vaultId

    fun policy(forbids: Boolean): String = WireJson.json.encodeToString(
        ClientPolicy.serializer(),
        ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbids, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
    )

    /** The wire of one device, whose signed-in account [caller] names. */
    fun client(caller: () -> String?): WireClient = object : WireClient by instance {
        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (offline) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val user = caller()
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                WireRoute.CLIENT_POLICY -> {
                    val forbids = forbid
                    policyAnswers += forbids
                    if (upAfterPolicy) down = false
                    ok(policy(forbids))
                }
                WireRoute.SYNC -> if (down) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else {
                    val mine = grants.values.filter { it.userId == user && it.vaultId !in gone }
                    val vaults = mine.mapNotNull { g ->
                        val log = logs[g.vaultId] ?: return@mapNotNull null
                        SyncVault(g.vaultId, "shared", rev, meta[g.vaultId].orEmpty(), 0, SyncLogHead(log.size - 1L, head(log)))
                    }
                    val pv = personalOf(user)
                    val served = items.values.filter { i -> i.vaultId == pv || mine.any { it.vaultId == i.vaultId } }
                    val all = vaults + listOfNotNull(pv?.let { SyncVault(it, "personal", 1, "", instance.now) })
                    val removed = gone.keys.filter { v -> grants.keys.any { it.first == v && it.second == user } }
                    val info = removed.map { RemovedGrantInfo(it, gone.getValue(it)) }
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, false, all, mine, served, removed, info, 0, 0)))
                }
                WireRoute.PUSH -> if (down) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else {
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = req.mutations.map { m ->
                        if (m.vaultId in gone || deleted(m.vaultId)) {
                            pushed += Triple(m.vaultId, m.mutationId, "denied")
                            return@map MutationResult(m.mutationId, "denied")
                        }
                        if (!taken.add(m.mutationId)) {
                            pushed += Triple(m.vaultId, m.mutationId, "applied")
                            return@map MutationResult(m.mutationId, "applied", newItemRev = rev)
                        }
                        val r = rev++
                        val body = m.item
                        items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                            body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                        pushed += Triple(m.vaultId, m.mutationId, "applied")
                        MutationResult(m.mutationId, "applied", newItemRev = r)
                    }
                    ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                }
                WireRoute.LOG_FETCH -> {
                    val log = logs[pathParams.getValue("vaultId")] ?: return WireResult.Refused(403, WireError("no_grant", "m"))
                    val from = ((query?.removePrefix("after=")?.toLong() ?: -1) + 1).toInt()
                    val page = if (from < log.size) log.subList(from, log.size).toList() else emptyList()
                    ok(WireJson.json.encodeToString(LogPage.serializer(), LogPage(page, LogHead(log.size - 1L, head(log), 0))))
                }
                WireRoute.VAULT_MEMBERS -> {
                    val vaultId = pathParams.getValue("vaultId")
                    val rows = grants.keys.filter { it.first == vaultId }.map { (_, u) ->
                        VaultMemberSummary(u, "$u@example.com", "", grants.getValue(vaultId to u).role, Bytes.toB64(ByteArray(32)), 0)
                    }
                    ok(WireJson.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(VaultMemberSummary.serializer()), rows))
                }
                WireRoute.LOG_APPEND -> {
                    val vaultId = pathParams.getValue("vaultId")
                    val log = logs.getOrPut(vaultId) { ArrayList() }
                    val req = WireJson.json.decodeFromString(LogAppendRequest.serializer(), bodyJson!!)
                    if (req.entry !in log) {
                        val frame = Bytes.fromB64(req.entry)
                        val prior = if (log.isEmpty()) null else VaultLog.replay(crypto, vaultId, log.map { Bytes.fromB64(it) }, from = null, known = KnownHashes.NONE_HELD).state
                        if (VaultLog.verify(crypto, vaultId, prior, frame, KnownHashes.NONE_HELD) !is io.silencelen.andvari.core.trust.Checked.Ok) {
                            return WireResult.Refused(400, WireError("bad_entry", "m"))
                        }
                        log += req.entry
                        val entry = VaultLog.parse(crypto, frame).valueOrNull()?.entry
                        if (entry is LogEntry.Genesis) grants[vaultId to user!!] = SyncGrant(vaultId, user, "owner", req.wrappedVk!!, rev)
                        req.metaBlob?.let { meta[vaultId] = it }
                    }
                    ok(WireJson.json.encodeToString(LogAppendResponse.serializer(), LogAppendResponse(rev++, LogHead(log.size - 1L, head(log), 0))))
                }
                WireRoute.VAULT_SELF_WRAP -> {
                    val vaultId = pathParams.getValue("vaultId")
                    val w = WireJson.json.decodeFromString(SelfWrapPut.serializer(), bodyJson!!)
                    grants[vaultId to user!!] = grants.getValue(vaultId to user).copy(wrappedVk = w.wrappedVk)
                    ok("{\"rev\":${rev++}}")
                }
                WireRoute.VAULTS_DELETED -> ok("[]")
                WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }
}

/** One device (its two stores and its cache files) and the servers it may reach. [app] is the process running now. */
internal class HeldWipeDevice(val servers: List<HeldWipeServer>) {
    val files = HeldWipeFiles()
    val state = MemoryDeviceState()
    val secure = MemoryDeviceState()
    lateinit var app: EngineAppApi

    /** The first server: the one every test's own account lives at. */
    val home: HeldWipeServer get() = servers.first()
}

/** The vault made and then held by the real road: its id, its one item's name, and the day the device keeps it until. */
internal class HeldFamily(val vaultId: String, val itemName: String, val expungeAtMs: Long)

/** The steps the tests of held copies under a server's policy take over the real engine. */
internal class HeldWipeSteps(val crypto: CryptoProvider) {
    val strong = "correct horse Battery 9 staple"
    val alice = "alice@example.com"
    val bob = "bob@example.com"

    /** A server at [origin] (h.example by default) over a fake instance of its own. */
    fun server(origin: String = "https://h.example", instanceId: String = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"): HeldWipeServer =
        HeldWipeServer(crypto, FakeInstance(crypto, origin = origin, instanceId = instanceId))

    /** A device that reaches [servers], started. */
    fun device(vararg servers: HeldWipeServer): HeldWipeDevice = HeldWipeDevice(servers.toList()).also { start(it) }

    /** A process over [d]'s stores and files: the first one, or one after a restart. */
    fun start(d: HeldWipeDevice) {
        val caller = { runCatching { d.app.keeper.session?.userId }.getOrNull() }
        val wires = d.servers.associate { it.instance.origin to it.client(caller) }
        EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(wires), d.state, d.secure, crypto, { d.home.instance.now }, baked = null,
                storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = d.files,
                keepsAtRest = { true }),
        ).also {
            d.app = it
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
    }

    /** The app stops (the process ends) and starts again over the same stores and files. */
    fun restart(d: HeldWipeDevice) {
        d.app.close()
        start(d)
    }

    /** Another device of its own, at [server] only, keeping nothing at rest. */
    fun otherDevice(server: HeldWipeServer): EngineAppApi {
        var self: EngineAppApi? = null
        return EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.instance.origin to server.client { runCatching { self?.keeper?.session?.userId }.getOrNull() })),
                MemoryDeviceState(), MemoryDeviceState(), crypto, { server.instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            self = it
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
    }

    inline fun <reified T : EntryScreen> at(a: EngineAppApi): T = assertIs<T>(a.snapshot.entry, "on ${a.snapshot.entry}")

    /** A new account [email] at [address], made on [a] and opened there. */
    suspend fun signUp(a: EngineAppApi, address: String = "h.example", email: String = alice) {
        a.entry.openOwnServer(at(a))
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(at(a), address))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(at(a)))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(at(a), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(at(a), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(at(a), NewAccountInput("", "Alice", strong, true)))
        val kit = at<EntryScreen.Kit>(a)
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = at<EntryScreen.Kit>(a).kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    suspend fun unlock(d: HeldWipeDevice) = assertEquals(VaultUnlockResult.DONE, d.app.unlock(assertNotNull(d.app.snapshot.locked), strong))

    /** The policy's run, if one is under way, has ended. */
    suspend fun runEnds(d: HeldWipeDevice) {
        d.app.policyWipe.running?.join()
    }

    /** The account open now: (origin, user id). */
    fun account(d: HeldWipeDevice): Pair<String, String> = assertNotNull(d.app.keeper.session).let { it.origin to it.userId }

    /** The account's copy's file name on the device. */
    fun copyName(d: HeldWipeDevice, origin: String, userId: String): String = EngineVault.cacheName(d.app, origin, userId)

    /** Signed up at the home server and opened again under the allowing rule: the copy is the account's file at rest. */
    suspend fun signedUpAtRest(d: HeldWipeDevice) {
        signUp(d.app)
        d.app.lock()
        unlock(d)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "the copy is at rest")
    }

    /**
     * The real road to a held copy: a shared vault "Family" made here with one login in it, deleted by its owner (this
     * account), and then purged by the server, which serves nothing of it any more; the device holds its copy, readable,
     * with the day it keeps it until. Unlocked at the end.
     */
    suspend fun heldFamily(d: HeldWipeDevice, itemName: String = "inside"): HeldFamily {
        val a = d.app
        assertEquals(VaultActionResult.DONE, a.vaults.createVault("Family"))
        val vaultId = d.home.logs.keys.last()
        val c = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login(itemName), vaultId))
        assertEquals(VaultActionResult.DONE, a.vaults.deleteVault(assertNotNull(a.snapshot.account).vaults.single { it.vaultId == vaultId }))
        assertTrue(d.home.deleted(vaultId), "the server holds the deletion")
        assertEquals(ActionResult.Ok, c.syncQuietly())
        // The server purges it: from now on the held copy on the device is the only place its item is.
        d.home.gone[vaultId] = "deleted"
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val row = heldRow(d, vaultId)
        assertTrue(row.readable, "the held copy is read")
        assertEquals(listOf(itemName), c.heldItems(vaultId).map { it.name }, "its item is there")
        return HeldFamily(vaultId, itemName, row.expungeAtMs)
    }

    /** The open vault's row in the holding area for [vaultId]. */
    fun heldRow(d: HeldWipeDevice, vaultId: String): HeldVaultRow =
        assertNotNull(assertNotNull(d.app.content, "the vault is open").state.held.firstOrNull { it.vaultId == vaultId }, "$vaultId is held")

    /** [n] logins saved into the personal vault while no push reaches the server (each waits in the copy). */
    suspend fun waitingOffline(d: HeldWipeDevice, n: Int, prefix: String = "Site") {
        val c = assertNotNull(d.app.content)
        d.home.down = true
        for (i in 1..n) assertEquals(ActionResult.Ok, c.saveLogin(null, login("$prefix$i"), null))
        assertEquals(n, assertNotNull(d.app.vault).queued().pending.size, "$n changes wait")
    }

    /** The server forbids the copy from its next read of the rules, and the network is back from that read on. */
    fun forbidFromNextRead(server: HeldWipeServer) {
        server.forbid = true
        server.upAfterPolicy = true
    }

    /** Locked, the server's rule turns to forbid, opened again: the policy's run has ended. */
    suspend fun removalByRule(d: HeldWipeDevice, server: HeldWipeServer = d.home) {
        if (d.app.snapshot.phase == AppPhase.UNLOCKED) d.app.lock()
        forbidFromNextRead(server)
        unlock(d)
        runEnds(d)
    }

    /** The platform lost the kept session's record (the copy stays on the device), and the app starts again. */
    fun loseSession(d: HeldWipeDevice) {
        d.app.lock()
        d.app.close()
        d.secure.set(SessionKeeper.KEY, null)
        start(d)
    }
}
