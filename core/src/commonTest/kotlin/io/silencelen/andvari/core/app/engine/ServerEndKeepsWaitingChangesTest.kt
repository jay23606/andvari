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
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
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
import io.silencelen.andvari.core.app.ADA
import io.silencelen.andvari.core.app.PW
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.on
import io.silencelen.andvari.core.client.items.ItemFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Changes that wait to be sent when the server ends the session (design §4.4: the device is signed out, keeps everything
 * it holds, unsent saves included, and its person signs in again). On a computer whose "Keep me signed in" is off, the
 * copy is held in memory only, and a change waits there when it was queued while the switch was on and the switch then
 * turned off (the composition again in memory carries it, [QueuedCarry]). The server's end keeps what waits, as a lock
 * keeps it, for a sign-in of the same account, whose first sync sends it. Another account never takes it; a sign-out
 * asks before it drops it; closing the app drops it, as any queue held in memory goes at a close.
 *
 * The session ends as the server ends every session of a device: its next contact meets a refused refresh. The
 * "files" are durable stand-ins (an in-memory cache whose `durable` is true), so an offline save is queued as on a real
 * platform file. Real: the app's engines (the item engine, the composition, the keeper), over a stand-in server.
 */
class ServerEndKeepsWaitingChangesTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** Durable cache files by name: the same name opens the same cache until it is deleted. */
    private class Files : VaultCacheFiles {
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

    /**
     * The vault routes of a server over [FakeInstance] for everything else: `/sync` serves the caller's personal vault, the
     * shared vaults it holds a grant of and every item of them; the log routes store and serve each vault's chain; each
     * account's state is kept by caller.
     */
    private inner class Server(val instance: FakeInstance) {
        val logs = LinkedHashMap<String, MutableList<String>>()
        val meta = HashMap<String, String>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        /** While true, a sync and a push get no answer: the device keeps its changes waiting. */
        var down = false

        /** Run once, as the next `/sync` is answered (the server ends the session right after that answer). */
        var afterSync: (() -> Unit)? = null

        /** The caller and item id of every mutation a push applied, in order. */
        val pushed = ArrayList<Pair<String?, String>>()

        /** The mutation id of every mutation a push applied, in the same order as [pushed]. */
        val pushedIds = ArrayList<String>()

        /** While a sync is answered, it waits for this first (a sync holding the item engine's turn). */
        var syncGate: CompletableDeferred<Unit>? = null

        /** Run once, as the next push arrives: an answer here is the push's answer, and nothing of it is applied. */
        var onPush: (() -> WireResult<Nothing>?)? = null

        /** Run once, after the next push was applied: an answer here replaces the push's answer (the answer is lost). */
        var afterApply: (() -> WireResult<Nothing>?)? = null

        /** While true, the server's policy forbids a copy on devices. */
        var forbid = false

        /**
         * While true, the server keeps a journal of what it applied, by device and mutation id, as the real server does: a
         * mutation the same device sends again is answered with the result it had, and is not applied again (a replay).
         * Off, every mutation sent is applied and counted, so a case that says "sent once" sees a second sending.
         */
        var journaled = false
        val journal = HashMap<Pair<String?, String>, MutationResult>()

        /** The mutation id of every mutation answered as a replay, in order. */
        val replays = ArrayList<String>()

        /** The mutation id of every put that the server would answer as a conflict (an item at another revision than its base). */
        val wouldConflict = ArrayList<String>()

        fun pushedItems(from: Int): List<String> = pushed.drop(from).map { it.second }

        private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        fun client(caller: () -> String?, device: () -> String?): WireClient = object : WireClient {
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
                    WireRoute.CLIENT_POLICY -> if (forbid) ok(policy()) else instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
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
                        syncGate?.let { syncGate = null; it.await() }
                        if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        val since = query?.removePrefix("since=")?.toLongOrNull()
                        val mine = grants.values.filter { it.userId == user }
                        val personal = instance.accounts.values.firstOrNull { it.userId == user }?.personalWrap?.vaultId
                        val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty() + mine.mapNotNull { g ->
                            val log = logs[g.vaultId] ?: return@mapNotNull null
                            SyncVault(g.vaultId, "shared", rev, meta[g.vaultId].orEmpty(), 0, SyncLogHead(log.size - 1L, head(log)))
                        }
                        val served = items.values.filter { i -> i.vaultId == personal || mine.any { it.vaultId == i.vaultId } }
                        afterSync?.let { afterSync = null; it() }
                        ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, mine, served, emptyList<String>(), emptyList(), 0, 0)))
                    }
                    WireRoute.PUSH -> {
                        onPush?.let { hook -> onPush = null; hook()?.let { return it } }
                        if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                        val dev = device()
                        val results = req.mutations.map { m ->
                            if (journaled) journal[dev to m.mutationId]?.let { replays += m.mutationId; return@map it }
                            val existing = items[m.itemId]
                            if (m.op == "put" && existing != null && !existing.deleted && existing.rev != m.baseItemRev) wouldConflict += m.mutationId
                            val r = rev++
                            val body = m.item
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                                body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                            pushed += user to m.itemId
                            pushedIds += m.mutationId
                            MutationResult(m.mutationId, "applied", newItemRev = r).also { journal[dev to m.mutationId] = it }
                        }
                        afterApply?.let { hook -> afterApply = null; hook()?.let { return it } }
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
                                is LogEntry.Genesis -> grants[vaultId to user!!] = SyncGrant(vaultId, user, "owner", req.wrappedVk!!, rev)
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

    private class World(val server: Server, val files: Files, val transport: BearerTransport, val app: EngineAppApi)

    /**
     * An app on [server]: its copy is a (durable) file whenever the policy and [keep] (the platform's consent) allow. The
     * device's stores are [state] and [secure], so an app started again over them is the same device.
     */
    private fun appOn(
        server: Server, files: Files, platform: AppPlatform, state: MemoryDeviceState = MemoryDeviceState(),
        secure: MemoryDeviceState = MemoryDeviceState(), keep: () -> Boolean,
    ): World {
        var self: EngineAppApi? = null
        val client = server.client({ self?.keeper?.session?.userId }, { self?.keeper?.session?.deviceId })
        val transport = BearerTransport(mapOf(server.instance.origin to client))
        val app = EngineAppApi(
            AppEngine(platform, "Device", transport, state, secure, crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = keep),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return World(server, files, transport, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Typed address, Trust Gate, sign-up, kit: the vault is open. */
    private suspend fun open(a: EngineAppApi, email: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    /** The server ended every session of the device: its next contact meets a refused refresh. */
    private fun ended(w: World) {
        w.transport.expired += "at-${w.app.keeper.session!!.deviceId}"
        w.transport.refreshAnswer = { WireResult.Refused(401, WireError("refresh_reuse", "x")) }
    }

    /** What the device's queue held at the moment its server refused the refresh: the writes on their way among them. */
    private class Seen {
        var queue: List<Mutation>? = null
        val held: List<Mutation> get() = assertNotNull(queue, "the server's end came")
    }

    /**
     * The server ends every session of the device at its next contact: the request it refuses, and the refresh after it.
     * [seen] records what the device's queue held when the refresh was refused, before the end.
     */
    private fun endsAtTheNextContact(w: World, seen: Seen = Seen()): Seen {
        w.transport.expired += "at-${w.app.keeper.session!!.deviceId}"
        w.transport.refreshAnswer = {
            seen.queue = w.app.vault?.let { v -> runCatching { v.queued().pending }.getOrNull() }.orEmpty()
            WireResult.Refused(401, WireError("refresh_reuse", "x"))
        }
        return seen
    }

    /**
     * Alice, whose account was made on another device, signs in by password on a new device of [platform]: the first
     * opening after that sign-in keeps its copy in memory only (the copy is kept at rest from the opening after the one
     * that read the policy).
     */
    private suspend fun firstOpeningAfterASignIn(server: Server, platform: AppPlatform = AppPlatform.IOS): World {
        open(appOn(server, Files(), AppPlatform.WINDOWS) { true }.app, "alice@example.com")
        val w = appOn(server, Files(), platform) { true }
        val a = w.app
        assertEquals(SignInAnswer.DONE, signIn(w, "alice@example.com"))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertFalse(a.vault!!.keptAtRest, "the bed: the first opening after a sign-in by password keeps its copy in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    /** Alice on a computer whose "Keep me signed in" is off from the start, at its second opening: the copy is in memory. */
    private suspend fun computerKeepOff(server: Server): World {
        val w = appOn(server, Files(), AppPlatform.WINDOWS) { false }
        val a = w.app
        open(a, "alice@example.com")
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "the bed: in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    /**
     * Alice, whose account was made on another device, on an Android phone whose server forbids a copy on devices, at
     * its second opening (not a first opening after a sign-in): the copy is in memory under the policy.
     */
    private suspend fun phoneForbidden(server: Server): World {
        open(appOn(server, Files(), AppPlatform.WINDOWS) { true }.app, "alice@example.com")
        server.forbid = true
        val w = appOn(server, Files(), AppPlatform.ANDROID) { true }
        val a = w.app
        assertEquals(SignInAnswer.DONE, signIn(w, "alice@example.com"))
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "the bed: in memory under the forbidding policy")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    /** The three devices whose copy is in memory, each at a bed ready for a change. */
    private val inMemory: List<Pair<String, suspend (Server) -> World>> = listOf(
        "the iPhone's first opening" to { s -> firstOpeningAfterASignIn(s) },
        "a computer with Keep me signed in off" to { s -> computerKeepOff(s) },
        "a phone whose server forbids a copy" to { s -> phoneForbidden(s) },
    )

    /**
     * What the opening after the sign-in says a lock or an end cut short, then, after its own sync, a lock and an unlock,
     * what the next opening says: (at the sign-in, at the next opening).
     */
    private suspend fun linesOfTheOpenings(w: World): Pair<List<LockCutKind>, List<LockCutKind>> {
        val a = w.app
        val atSignIn = a.content!!.state.lockCut.map { it.kind }
        runCatching { a.content!!.refresh() }
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        runCatching { a.content!!.refresh() }
        return atSignIn to a.content!!.state.lockCut.map { it.kind }
    }

    /** The server ended the session: the lock screen of the account its server signed out. */
    private fun assertEndedByServer(a: EngineAppApi) {
        assertEquals(AppPhase.LOCKED, a.snapshot.phase, "the session ended")
        assertTrue(assertNotNull(a.snapshot.locked).signedOutByServer, "as signed out by the server")
    }

    /**
     * The sign-in form after "Sign in again" on the lock screen of the account its server signed out (or, after a
     * sign-out, from the first screen), at the same server: submitted with [email], answered as the engine answers.
     */
    private suspend fun signIn(w: World, email: String): SignInAnswer {
        val a = w.app
        w.transport.expired.clear()
        w.transport.refreshAnswer = null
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
        return a.entry.submitSignIn(form, email, strong)
    }

    /** Signed in again to the same account: the vault is open and the session is a live one. */
    private suspend fun signInAgain(w: World) {
        assertEquals(SignInAnswer.DONE, signIn(w, "alice@example.com"))
        assertEquals(AppPhase.UNLOCKED, w.app.snapshot.phase)
        assertFalse(w.app.keeper.session!!.endedByServer)
    }

    /** What waited: an edit of an existing item x and a new item, both made while the server was out of reach. */
    private class Waiting(val x: String, val newItem: String, val server: Server) {
        val both get() = listOf(x, newItem)

        /** How many mutations the server had applied when the two changes were made. */
        val pushedWhenMade = server.pushed.size

        /** Nothing was sent since the two changes were made. */
        fun noneSent(): Boolean = server.pushedItems(pushedWhenMade).isEmpty() && newItem !in server.items
    }

    /** Signed in and unlocked with the copy a durable file; x saved; then, out of reach, an edit of x and a new item wait. */
    private suspend fun twoChangesWaitInAFile(w: World, before: suspend () -> Unit = {}): Waiting {
        val a = w.app
        open(a, "alice@example.com")
        // The policy is read by now: the next opening's copy is a file where the consent allows one.
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(a.vault!!.keptAtRest, "the copy is a file")
        before()
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        val x = a.vault!!.items.items().single { it.doc.name == "x" }.itemId
        w.server.down = true
        a.content!!.saveLogin(x, login("x-edited"), null)
        a.content!!.saveLogin(null, login("n"), null)
        val pending = a.vault!!.queued().pending
        assertEquals(2, pending.size, "an edit of x and a new item wait in the file's queue: $pending")
        val n = pending.single { it.itemId != x }.itemId
        // The server stays out of reach: the caller brings it back.
        return Waiting(x, n, w.server)
    }

    /** A computer: the changes waited in its file, and "Keep me signed in" turned off: they wait in memory now. */
    private suspend fun computerHoldsThemInMemory(w: World, keepOff: () -> Unit, count: Int = 2) {
        keepOff()
        w.app.atRestConsentChanged()
        assertFalse(w.app.vault!!.keptAtRest, "composed again in memory: Keep me signed in is off")
        assertEquals(count, w.app.waitingInMemory(), "the changes wait in memory")
    }

    /** The server ends the session; the device's own next sync meets the end. */
    private suspend fun theServerEndsTheSession(w: World) {
        w.server.down = false
        ended(w)
        runCatching { w.app.content?.refresh() }
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "the session ended")
        assertTrue(assertNotNull(w.app.snapshot.locked).signedOutByServer, "as signed out by the server")
    }

    /** Alice on a computer whose "Keep me signed in" is off, two changes waiting in memory, and the server's end. */
    private suspend fun computerAtTheEnd(server: Server): Pair<World, Waiting> {
        var keep = true
        val w = appOn(server, Files(), AppPlatform.WINDOWS) { keep }
        val waiting = twoChangesWaitInAFile(w)
        computerHoldsThemInMemory(w, { keep = false })
        assertTrue(waiting.noneSent(), "not sent before the end")
        theServerEndsTheSession(w)
        return w to waiting
    }

    // ---- the computer without Keep me signed in ----

    /**
     * An edit of x and a new item wait in memory; the server ends the session at the device's next sync. Both are still
     * held and counted after the end; the person signs in again to the same account, and the first sync of that opening
     * sends both, which reach the server.
     */
    @Test fun anEditAndANewItemWaitingInMemoryAreKeptAtTheServersEndAndSentAfterTheSignIn() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val (w, waiting) = computerAtTheEnd(server)
        assertEquals(2, w.app.waitingInMemory(), "after the end both changes are still held and counted")
        val xBefore = server.items.getValue(waiting.x).rev
        val from = server.pushed.size
        signInAgain(w)
        val sent = server.pushedItems(from)
        assertTrue(waiting.x in sent, "the edit of x is sent by the first sync after the sign-in: $sent")
        assertTrue(waiting.newItem in sent, "the new item is sent by the first sync after the sign-in: $sent")
        assertTrue(waiting.newItem in server.items, "the new item reaches the server")
        assertTrue(server.items.getValue(waiting.x).rev > xBefore, "the edit of x reaches the server")
        assertEquals(0, w.app.vault!!.queued().pending.size, "nothing waits any more")
        assertEquals(0, w.app.waitingInMemory())
    }

    /**
     * The same changes held in memory, the computer locked (the lock keeps them for the next opening); the server ends
     * the session meanwhile; the unlock's opening takes them in and its first sync meets the end, which keeps them again;
     * the sign-in's first sync sends them.
     */
    @Test fun changesKeptAtALockAreKeptAgainWhenTheUnlocksFirstSyncMeetsTheEndAndSentAfterTheSignIn() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        var keep = true
        val w = appOn(server, Files(), AppPlatform.WINDOWS) { keep }
        val a = w.app
        val waiting = twoChangesWaitInAFile(w)
        computerHoldsThemInMemory(w, { keep = false })
        a.lock()
        assertEquals(2, a.waitingInMemory(), "the lock keeps them")
        server.down = false
        ended(w)
        runCatching { a.unlock(a.snapshot.locked!!, strong) }
        runCatching { a.content?.refresh() }
        assertEquals(AppPhase.LOCKED, a.snapshot.phase, "the session ended at the opening's contact")
        assertTrue(assertNotNull(a.snapshot.locked).signedOutByServer)
        assertTrue(waiting.noneSent(), "not sent before the sign-in")
        assertEquals(2, a.waitingInMemory(), "kept at the end")
        val from = server.pushed.size
        signInAgain(w)
        val sent = server.pushedItems(from)
        assertTrue(waiting.both.all { it in sent }, "both are sent after the sign-in: $sent")
        assertEquals(0, a.vault!!.queued().pending.size)
    }

    /**
     * After the end the person opens the copy its server signed out, read-only, with the master password, and locks it
     * again: what was kept is still kept (a read-only opening sends nothing, and its lock keeps it), counted while that
     * opening is open (the sign-out's check counts it too), and the sign-in afterwards sends it.
     */
    @Test fun aReadOnlyOpeningAndItsLockAfterTheEndKeepTheChangesForTheSignIn() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val (w, waiting) = computerAtTheEnd(server)
        val a = w.app
        val from = server.pushed.size
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertTrue(a.vault!!.signedOutByServer, "the copy is open read-only")
        assertEquals(2, a.waitingInMemory(), "counted while the read-only opening is open")
        assertEquals(2, assertNotNull(a.signOutCheck()).unsentChanges, "the sign-out's check counts them")
        a.lock()
        assertEquals(2, a.waitingInMemory(), "its lock keeps them")
        assertEquals(emptyList(), server.pushedItems(from), "nothing is sent by the read-only opening")
        signInAgain(w)
        val sent = server.pushedItems(from)
        assertTrue(waiting.both.all { it in sent }, "both are sent after the sign-in: $sent")
    }

    // ---- a shared vault, and the other ways a change can wait in memory ----

    /**
     * The same for a change to a shared vault of the account's own: kept at the end and sent after the sign-in, by the
     * sync after the one that verified the vault again.
     */
    @Test fun aChangeToASharedVaultWaitingInMemoryIsKeptAtTheEndAndSentAfterTheSignIn() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        var keep = true
        val w = appOn(server, Files(), AppPlatform.WINDOWS) { keep }
        val a = w.app
        var family = ""
        val waiting = twoChangesWaitInAFile(w) {
            assertEquals(VaultActionResult.DONE, a.vaults.createVault("Family"))
            family = a.snapshot.account!!.vaults.single { !it.deleted && it.name == "Family" }.vaultId
        }
        a.content!!.saveLogin(null, login("shared"), family)
        val shared = a.vault!!.queued().pending.single { it.vaultId == family }.itemId
        computerHoldsThemInMemory(w, { keep = false }, count = 3)
        theServerEndsTheSession(w)
        assertEquals(3, a.waitingInMemory(), "kept and counted at the end")
        val from = server.pushed.size
        signInAgain(w)
        val first = server.pushedItems(from)
        assertTrue(waiting.both.all { it in first }, "the personal vault's two are sent by the first sync: $first")
        assertTrue(a.vault!!.queued().pending.any { it.itemId == shared }, "the shared vault's change is held, not lost: ${a.vault!!.queued().pending}")
        // A new opening in memory starts with no rows of its vaults: a write to a shared vault is held back until its pull
        // has verified that vault, so it goes at the next sync (as after any composition again in memory).
        a.content!!.refresh()
        val sent = server.pushedItems(from)
        assertTrue(shared in sent, "the shared vault's change is sent by the next sync: $sent")
        assertEquals(family, server.items.getValue(shared).vaultId, "into the shared vault")
        assertEquals(0, a.vault!!.queued().pending.size, "nothing waits any more")
    }

    /**
     * A change the server refused that waits for a pull to decide it, and an edit parked with a held shared vault, waiting
     * in memory with the two others: all of them are kept at the end and taken by the sign-in's opening, counted there.
     * The server's sync is out of reach at that opening, so what it took is read before any pull decides it. (Each is put
     * into the file's cache as the carry's own tests put a change there; a real refusal and a real removal from a shared
     * vault reach the same rows of the cache, which are what the carry reads.)
     */
    @Test fun aRefusedChangeAndAnEditParkedWithAHeldVaultAreKeptAtTheEndForTheSignIn() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        var keep = true
        val w = appOn(server, Files(), AppPlatform.WINDOWS) { keep }
        val a = w.app
        twoChangesWaitInAFile(w)
        val file = w.files.caches.values.single()
        val personal = a.vault!!.personalVaultId
        val held = "55555555-5555-4555-8555-555555555555"
        file.enqueue(Mutation("m-refused", "delete", "66666666-6666-4666-8666-666666666666", personal, 3))
        file.markStagedDenied("m-refused")
        file.putHeld(HeldVaultRecord(WireVault(held, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null,
            listOf(Mutation("m-parked", "delete", "77777777-7777-4777-8777-777777777777", held, 3)), Long.MAX_VALUE))
        val inFile = a.vault!!.queued()
        assertTrue(inFile.staged.any { it.mutationId == "m-refused" } && inFile.held.single().parked.single().mutationId == "m-parked", "both wait in the file")
        computerHoldsThemInMemory(w, { keep = false }, count = 4)
        theServerEndsTheSession(w)
        assertEquals(4, a.waitingInMemory(), "all four are kept and counted at the end")
        server.down = true
        signInAgain(w)
        val taken = a.vault!!.queued()
        assertFalse(a.vault!!.keptAtRest)
        assertTrue(taken.staged.any { it.mutationId == "m-refused" }, "the refused change is taken by the sign-in's opening: ${taken.staged}")
        assertEquals(listOf("m-parked"), taken.held.single { it.vault.vaultId == held }.parked.map { it.mutationId }, "the parked edit is taken with its held vault")
        assertEquals(4, a.waitingInMemory(), "counted in the new opening")
    }

    // ---- a save, a delete or an import on its way when the server ends the session ----

    /**
     * A save on its way in the first opening after a sign-in by password, whose copy is in memory only (the iPhone's
     * first opening; a computer's and a phone's alike): the server refuses its sending and the refresh, and the session
     * ends. Nothing tells the person that it was not saved (the save answers "not done" with no line, and the app is at
     * the lock screen of the account its server signed out), so it is kept, as a copy at rest keeps it: counted after the
     * end, and sent once after the same account signs in again, under its own mutation id; the server holds its value.
     * Since it is kept and sent, no line says it was not saved: neither the opening after the sign-in nor the next one.
     */
    @Test fun aSaveOnItsWayInTheFirstOpeningIsKeptAtTheServersEndAndSentOnceAfterTheSignIn() = aSaveOnItsWayAtTheEnd(0)

    /** The same on a computer whose "Keep me signed in" is off. */
    @Test fun aSaveOnItsWayOnAComputerWithKeepSignedInOffIsKeptAtTheEndSentOnceAndNoLineSaysOtherwise() = aSaveOnItsWayAtTheEnd(1)

    /** The same on an Android phone whose server forbids a copy on devices. */
    @Test fun aSaveOnItsWayOnAPhoneWhoseServerForbidsACopyIsKeptAtTheEndSentOnceAndNoLineSaysOtherwise() = aSaveOnItsWayAtTheEnd(2)

    private fun aSaveOnItsWayAtTheEnd(device: Int) = runBlocking<Unit> {
        val (bed, make) = inMemory[device]
        val server = Server(FakeInstance(crypto))
        val w = make(server)
        val a = w.app
        val seen = endsAtTheNextContact(w)
        val answer = a.content!!.saveLogin(null, login("bank"), null)
        assertEndedByServer(a)
        val m = seen.held.single()
        assertEquals(ActionResult.NotDone(null), answer, "$bed: the save's answer at the end: not done, with no line")
        assertEquals(1, a.waitingInMemory(), "$bed: after the end the save is among what waits")
        val check = assertNotNull(a.signOutCheck())
        assertNull(check.unsentChanges, "$bed: the sign-out's question cannot tell the number while the account is locked")
        assertTrue(check.needsConfirmation, "$bed: so a sign-out asks first")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "$bed: sent once after the sign-in, under its own mutation id")
        val held = server.items.getValue(m.itemId)
        assertFalse(held.deleted, "$bed: the server holds the item")
        assertEquals(m.item?.blob, held.blob, "$bed: the server holds the value that was saved")
        assertEquals("bank", a.vault!!.items.items().single { it.itemId == m.itemId }.doc.name)
        assertEquals(0, a.vault!!.queued().pending.size, "$bed: nothing waits any more")
        val (atSignIn, next) = linesOfTheOpenings(w)
        assertEquals(emptyList(), atSignIn, "$bed: no line says it was not saved at the opening after the sign-in (never both)")
        assertEquals(emptyList(), next, "$bed: nor at the next opening")
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "$bed: still sent once")
    }

    /**
     * The same for a delete on its way: kept, counted after the end, and sent once after the sign-in. The opening after
     * the sign-in says that the delete was cut short and the item may still be there (the line a lock gives a delete
     * that may or may not have landed): it does not say that the delete was not made.
     */
    @Test fun aDeleteOnItsWayInTheFirstOpeningIsKeptAtTheServersEndAndSentOnceAfterTheSignIn() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server)
        val a = w.app
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("old"), null))
        val id = a.vault!!.items.items().single { it.doc.name == "old" }.itemId
        val seen = endsAtTheNextContact(w)
        val answer = a.content!!.deleteItem(id)
        assertEndedByServer(a)
        val m = seen.held.single()
        assertEquals(id to "delete", m.itemId to m.op, "the delete was on its way")
        assertEquals(ActionResult.NotDone(null), answer, "the delete's answer at the end: not done, with no line")
        assertEquals(1, a.waitingInMemory(), "after the end the delete is among what waits")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "sent once after the sign-in, under its own mutation id")
        assertTrue(server.items.getValue(id).deleted, "the server holds the delete")
        val said = a.content!!.state
        assertEquals(listOf(LockCutKind.ITEM_DELETE), said.lockCut.map { it.kind }, "what the opening after the sign-in says: ${said.notice}")
    }

    /**
     * An import on its way in a copy held in memory: its own sync is answered, and the server ends the session at its
     * push, refusing it and the refresh. The import answers "not done" with no line; its items are kept, counted after
     * the end, and sent once after the sign-in, each under its own mutation id.
     */
    @Test fun anImportOnItsWayIsKeptAtTheServersEndAndSentOnceAfterTheSignIn() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server)
        val a = w.app
        val csv = "name,url,username,password,note\nGH,https://gh.test,jordan,pw,hi\nNT,https://n.test,ana,pw2,\n".encodeToByteArray()
        assertEquals(ActionResult.Ok, a.content!!.importCsv(csv), "the file is read for the import")
        val seen = Seen()
        server.afterSync = { endsAtTheNextContact(w, seen) }
        val answer = a.content!!.confirmImport()
        assertEndedByServer(a)
        val rows = seen.held
        assertEquals(2, rows.size, "the import's two items were on their way: $rows")
        assertEquals(ActionResult.NotDone(null), answer, "the import's answer at the end: not done, with no line")
        assertEquals(2, a.waitingInMemory(), "after the end the import's items are among what waits")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(rows.map { it.mutationId }.sorted(), server.pushedIds.drop(from).sorted(), "each sent once after the sign-in")
        assertTrue(rows.all { it.itemId in server.items }, "the server holds both")
        assertEquals(emptyList(), a.content!!.state.lockCut, "nothing says the import was not done")
    }

    // ---- an import larger than one batch, cut short ----

    /** A file of 201 rows: one batch of 200 and one of 1. */
    private val twoHundredAndOne = buildString {
        append("name,url,username,password,note\n")
        for (i in 1..201) append("I$i,https://i$i.test,u$i,pw$i,\n")
    }.encodeToByteArray()

    /**
     * What the opening after the cut says of the import ([LockCutKind.CSV_IMPORT]): its saved count and its total, and
     * every other line's kind.
     */
    private fun importLines(a: EngineAppApi): List<String> = a.content!!.state.lockCut.map { if (it.kind == LockCutKind.CSV_IMPORT) "import ${it.done}/${it.total}" else "${it.kind}" }

    /**
     * An import of 201 items over a copy in memory whose first batch is on its way when the server ends the session
     * (refusing its push and the refresh). The batch was sealed and is kept; the last item was never sealed. The import
     * answers "not done" with no line; the opening after the sign-in says how many were saved and how many were not,
     * as a copy at rest says it, once; the 200 are sent once each, and nothing more.
     */
    private fun aLargeImportTheEndCuts(device: Int) = runBlocking<Unit> {
        val (bed, make) = inMemory[device]
        val server = Server(FakeInstance(crypto))
        val w = make(server)
        val a = w.app
        assertEquals(ActionResult.Ok, a.content!!.importCsv(twoHundredAndOne), "$bed: the file is read for the import")
        val seen = Seen()
        server.afterSync = { endsAtTheNextContact(w, seen) }
        val answer = a.content!!.confirmImport()
        assertEndedByServer(a)
        val batch = seen.held
        assertEquals(200, batch.size, "$bed: the first batch was on its way")
        assertEquals(ActionResult.NotDone(null), answer, "$bed: the import's answer at the end: not done, with no line")
        assertEquals(200, a.waitingInMemory(), "$bed: the batch on its way is kept")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(listOf("import 200/201"), importLines(a), "$bed: the opening after the sign-in says 200 were saved and 1 was not")
        val (_, next) = linesOfTheOpenings(w)
        val sent = server.pushedIds.drop(from)
        assertEquals(batch.map { it.mutationId }.sorted(), sent.sorted(), "$bed: the 200 are sent once each, and nothing else")
        assertEquals(emptyList(), next, "$bed: told once: the next opening says nothing more")
        assertEquals(200, a.vault!!.items.items().count { it.doc.name.startsWith("I") }, "$bed: 200 items, the last one not among them")
    }

    @Test fun aLargeImportTheServersEndCutsInTheIphonesFirstOpeningIsToldWithItsCountAndSendsWhatWasSealedOnce() = aLargeImportTheEndCuts(0)

    @Test fun aLargeImportTheServersEndCutsOnAComputerWithKeepSignedInOffIsToldWithItsCountAndSendsWhatWasSealedOnce() = aLargeImportTheEndCuts(1)

    @Test fun aLargeImportTheServersEndCutsOnAPhoneWhoseServerForbidsACopyIsToldWithItsCountAndSendsWhatWasSealedOnce() = aLargeImportTheEndCuts(2)

    /**
     * The same import cut by a lock, while its first batch is on its way, over a copy in memory ([device]): the lock keeps
     * the batch, the next unlock says how many were saved and how many were not, once, and sends the 200 once.
     */
    private fun aLargeImportALockCuts(device: Int) = runBlocking<Unit> {
        val (bed, make) = inMemory[device]
        val server = Server(FakeInstance(crypto))
        val w = make(server)
        val a = w.app
        assertEquals(ActionResult.Ok, a.content!!.importCsv(twoHundredAndOne))
        var atLock: List<Mutation> = emptyList()
        server.onPush = {
            atLock = a.vault!!.queued().pending
            a.lock()
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        }
        val answer = a.content!!.confirmImport()
        assertEquals(AppPhase.LOCKED, a.snapshot.phase, "$bed: locked")
        assertEquals(200, atLock.size, "$bed: the first batch was on its way")
        assertEquals(ActionResult.NotDone(null), answer, "$bed: the import's answer at the lock: not done, with no line")
        assertEquals(200, a.waitingInMemory(), "$bed: the lock keeps the batch")
        val from = server.pushedIds.size
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(listOf("import 200/201"), importLines(a), "$bed: the next unlock says 200 were saved and 1 was not")
        val (_, next) = linesOfTheOpenings(w)
        assertEquals(atLock.map { it.mutationId }.sorted(), server.pushedIds.drop(from).sorted(), "$bed: the 200 are sent once each")
        assertEquals(emptyList(), next, "$bed: told once")
    }

    @Test fun aLargeImportALockCutsInTheIphonesFirstOpeningIsToldWithItsCountAndSendsWhatWasSealedOnce() = aLargeImportALockCuts(0)

    @Test fun aLargeImportALockCutsOnAComputerWithKeepSignedInOffIsToldWithItsCountAndSendsWhatWasSealedOnce() = aLargeImportALockCuts(1)

    @Test fun aLargeImportALockCutsOnAPhoneWhoseServerForbidsACopyIsToldWithItsCountAndSendsWhatWasSealedOnce() = aLargeImportALockCuts(2)

    /**
     * Another account's sign-in after the end of a large import: refused while the account its server signed out is kept
     * here; it sees no vault, no account and no line, and nothing is sent. The account's own sign-in then says the count
     * and sends the 200 once.
     */
    @Test fun anotherAccountSeesNothingOfALargeImportTheEndCutAndItsOwnAccountIsTold() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        open(appOn(server, Files(), AppPlatform.WINDOWS) { true }.app, "bob@example.com")
        val w = firstOpeningAfterASignIn(server)
        val a = w.app
        assertEquals(ActionResult.Ok, a.content!!.importCsv(twoHundredAndOne))
        val seen = Seen()
        server.afterSync = { endsAtTheNextContact(w, seen) }
        assertEquals(ActionResult.NotDone(null), a.content!!.confirmImport())
        assertEndedByServer(a)
        val from = server.pushedIds.size
        assertEquals(SignInAnswer.ANOTHER_ACCOUNT_KEPT, signIn(w, "bob@example.com"))
        assertNull(a.vault, "no vault for the other account")
        assertNull(a.snapshot.account, "no account shown")
        assertNull(a.content, "no content, so no line")
        assertEquals(emptyList(), server.pushedIds.drop(from), "nothing is sent")
        assertTrue(seen.held.none { it.itemId in server.items }, "none of the items reached the server")
        signInAgain(w)
        assertEquals(listOf("import 200/201"), importLines(a), "the account's own opening says the count")
        assertEquals(seen.held.map { it.mutationId }.sorted(), server.pushedIds.drop(from).sorted(), "and sends the 200 once each")
    }

    /**
     * No doubling: on a computer whose "Keep me signed in" is off, a save of x on its way folds the edit of x that waited
     * in memory (spec 03 §5). The end keeps the save, which carries x's final state, with the new item that waited; the
     * sign-in sends each once, and the edit the save folded is never sent as well.
     */
    @Test fun aSaveOnItsWayThatFoldedAWaitingEditIsKeptAndSentOnceWithTheFinalState() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        var keep = true
        val w = appOn(server, Files(), AppPlatform.WINDOWS) { keep }
        val a = w.app
        val waiting = twoChangesWaitInAFile(w)
        computerHoldsThemInMemory(w, { keep = false })
        val before = a.vault!!.queued().pending
        val folded = before.single { it.itemId == waiting.x }.mutationId
        val newItem = before.single { it.itemId == waiting.newItem }.mutationId
        server.down = false
        val seen = endsAtTheNextContact(w)
        val answer = a.content!!.saveLogin(waiting.x, login("x-again"), null)
        assertEndedByServer(a)
        assertEquals(ActionResult.NotDone(null), answer, "the save's answer at the end: not done, with no line")
        assertTrue(waiting.noneSent(), "nothing was sent before the sign-in")
        val atEnd = seen.held
        val save = atEnd.single { it.itemId == waiting.x }
        assertTrue(folded !in atEnd.map { it.mutationId }, "the save folded the edit that waited: $atEnd")
        assertEquals(2, a.waitingInMemory(), "the save and the new item wait, and nothing else")
        val from = server.pushedIds.size
        signInAgain(w)
        val sent = server.pushedIds.drop(from)
        assertEquals(listOf(save.mutationId, newItem).sorted(), sent.sorted(), "each sent once: $sent")
        assertTrue(folded !in sent, "the folded edit is not sent as well")
        assertEquals(save.item?.blob, server.items.getValue(waiting.x).blob, "the server holds x's final state")
        assertEquals("x-again", a.vault!!.items.items().single { it.itemId == waiting.x }.doc.name)
        val (atSignIn, next) = linesOfTheOpenings(w)
        assertEquals(emptyList(), atSignIn, "no line says it was not saved at the opening after the sign-in (never both)")
        assertEquals(emptyList(), next, "nor at the next opening")
    }

    /**
     * The same on an Android phone whose server forbids a copy on devices: an edit of x waits in memory there when a
     * lock kept it on its way and the next opening could not send it. A save of x then folds it; the server's end meets
     * that save on its way, keeps it, and the sign-in sends it once with x's final state; the folded edit is never sent,
     * and no line says anything was not saved. (The iPhone keeps its copy at rest from the opening after the first, so
     * no change waits in its memory there for a save to fold.)
     */
    @Test fun aSaveOnItsWayOnAPhoneWhoseServerForbidsACopyThatFoldedAWaitingEditIsSentOnceWithTheFinalState() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = phoneForbidden(server)
        val a = w.app
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        val x = a.vault!!.items.items().single { it.doc.name == "x" }.itemId
        server.onPush = {
            a.lock()
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        }
        assertEquals(ActionResult.NotDone(null), a.content!!.saveLogin(x, login("x-edited"), null), "the lock met the edit on its way")
        server.down = true
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "in memory")
        runCatching { a.content!!.refresh() }
        val folded = a.vault!!.queued().pending.single().also { assertEquals(x, it.itemId, "the edit of x waits in memory") }.mutationId
        server.down = false
        val from = server.pushedIds.size
        val seen = endsAtTheNextContact(w)
        val answer = a.content!!.saveLogin(x, login("x-again"), null)
        assertEndedByServer(a)
        assertEquals(ActionResult.NotDone(null), answer, "the save's answer at the end: not done, with no line")
        val save = seen.held.single()
        assertTrue(folded != save.mutationId && save.itemId == x, "the save folded the edit that waited: ${seen.held}")
        assertEquals(1, a.waitingInMemory(), "the save waits, and nothing else")
        signInAgain(w)
        assertEquals(listOf(save.mutationId), server.pushedIds.drop(from), "sent once, the folded edit never")
        assertEquals(save.item?.blob, server.items.getValue(x).blob, "the server holds x's final state")
        assertEquals("x-again", a.vault!!.items.items().single { it.itemId == x }.doc.name)
        val (atSignIn, next) = linesOfTheOpenings(w)
        assertEquals(emptyList(), atSignIn, "no line says it was not saved at the opening after the sign-in (never both)")
        assertEquals(emptyList(), next, "nor at the next opening")
        assertEquals(listOf(save.mutationId), server.pushedIds.drop(from), "still sent once")
    }

    /** Another account cannot take the save that was on its way at the end, as it cannot take what waited. */
    @Test fun anotherAccountsSignInAfterTheEndCannotTakeTheSaveThatWasOnItsWay() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val bob = appOn(server, Files(), AppPlatform.WINDOWS) { true }
        open(bob.app, "bob@example.com")
        val bobId = bob.app.keeper.session!!.userId
        val w = firstOpeningAfterASignIn(server)
        val a = w.app
        val seen = endsAtTheNextContact(w)
        a.content!!.saveLogin(null, login("bank"), null)
        assertEndedByServer(a)
        val m = seen.held.single()
        val from = server.pushed.size
        assertEquals(SignInAnswer.ANOTHER_ACCOUNT_KEPT, signIn(w, "bob@example.com"))
        assertNull(a.vault, "no composition for the other account")
        assertTrue(server.pushed.drop(from).none { it.first == bobId }, "nothing is sent under the other account's session")
        assertEquals(emptyList(), server.pushedIds.drop(from), "nothing of the kept save is sent")
        assertEquals(1, a.waitingInMemory(), "still kept for its own account")
        signInAgain(w)
        assertEquals(listOf(a.keeper.session!!.userId to m.itemId), server.pushed.drop(from), "sent once, under its own account's session")
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from))
    }

    /**
     * The one road on which a line tells the person: a save the server's end overtook before it was kept (it waited for
     * a sync to finish, and the session ended meanwhile, as at the event bell's "revoked"). The opening after the sign-in
     * says it was not saved, so it is not kept: nothing of it waits, and nothing of it is sent.
     */
    @Test fun aSaveTheEndOvertakesBeforeItIsKeptIsSaidAsNotSavedAndIsNotKept() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server)
        val a = w.app
        val content = a.content!!
        val gate = CompletableDeferred<Unit>()
        server.syncGate = gate
        val sync = launch(start = CoroutineStart.UNDISPATCHED) { runCatching { content.refresh() } }
        val save = async(start = CoroutineStart.UNDISPATCHED) { content.saveLogin(null, login("late"), null) }
        assertFalse(save.isCompleted, "the save waits for the sync")
        a.keeper.endedByServer(server.instance.origin)
        server.down = true
        gate.complete(Unit)
        sync.join()
        val answer = save.await()
        assertEndedByServer(a)
        assertEquals(ActionResult.NotDone(null), answer, "the save's answer at the end")
        assertEquals(0, a.waitingInMemory(), "nothing of it is kept")
        server.down = false
        val from = server.pushedIds.size
        signInAgain(w)
        val said = a.content!!.state
        assertEquals(listOf(LockCutKind.SAVE to "late"), said.lockCut.map { it.kind to it.name }, "the opening after the sign-in says it was not saved: ${said.notice}")
        runCatching { a.content!!.refresh() }
        assertEquals(emptyList(), server.pushedIds.drop(from), "nothing of it is sent")
        assertTrue(a.vault!!.items.items().none { it.doc.name == "late" })
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        runCatching { a.content!!.refresh() }
        assertEquals(emptyList(), a.content!!.state.lockCut, "told once: the next opening says nothing of it")
        assertEquals(emptyList(), server.pushedIds.drop(from), "and nothing of it is sent then either")
    }

    /**
     * The other side of that border: the same end (the event bell's "revoked") comes while the save's push is on its
     * way, after the save was sealed and queued. It is kept, no line says it was not saved, and it is sent once after the
     * sign-in with the value that was saved.
     */
    @Test fun aSaveTheBellsEndMeetsDuringItsPushIsKeptSentOnceAndNoLineSaysOtherwise() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server)
        val a = w.app
        var atEnd: List<Mutation> = emptyList()
        server.onPush = {
            atEnd = a.vault!!.queued().pending
            a.keeper.endedByServer(server.instance.origin)
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        }
        val answer = a.content!!.saveLogin(null, login("bank"), null)
        assertEndedByServer(a)
        val m = atEnd.single()
        assertEquals(ActionResult.NotDone(null), answer, "the save's answer at the end: not done, with no line")
        assertEquals(1, a.waitingInMemory(), "kept")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "sent once after the sign-in")
        assertEquals(m.item?.blob, server.items.getValue(m.itemId).blob, "the server holds the value that was saved")
        val (atSignIn, next) = linesOfTheOpenings(w)
        assertEquals(emptyList(), atSignIn, "no line says it was not saved (never both)")
        assertEquals(emptyList(), next, "nor at the next opening")
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "still sent once")
    }

    // ---- a save the server took, whose answer the end swallowed ----

    /**
     * The server applies the save's push, and then the end (the event bell's "revoked") swallows its answer: [edit] an
     * edit of an existing item, else a new item. The save is kept, and the sign-in (same device) sends it again under
     * the same mutation id, which the server's journal answers as a replay: one version on the server, no conflict, no
     * conflict copy here, and no line.
     */
    private fun theServerTookTheSaveBeforeTheEnd(edit: Boolean) = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        server.journaled = true
        val w = firstOpeningAfterASignIn(server)
        val a = w.app
        var itemId: String? = null
        if (edit) {
            assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
            itemId = a.vault!!.items.items().single { it.doc.name == "x" }.itemId
        }
        val device = a.keeper.session!!.deviceId
        val appliedBefore = server.pushedIds.size
        var atEnd: List<Mutation> = emptyList()
        server.afterApply = {
            atEnd = a.vault!!.queued().pending
            a.keeper.endedByServer(server.instance.origin)
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        }
        val answer = a.content!!.saveLogin(itemId, login(if (edit) "x2" else "bank"), null)
        assertEndedByServer(a)
        val m = atEnd.single()
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(appliedBefore), "the bed: the server applied it once")
        assertEquals(ActionResult.NotDone(null), answer, "the save's answer at the end: not done, with no line")
        val kept = a.waitingInMemory()
        signInAgain(w)
        assertEquals(device, a.keeper.session!!.deviceId, "the same device after the sign-in")
        val (atSignIn, next) = linesOfTheOpenings(w)
        assertEquals(listOf(m.mutationId), server.replays, "sent again under the same mutation id, answered as a replay")
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(appliedBefore), "applied once: one version on the server")
        assertEquals(emptyList(), server.wouldConflict, "no conflict")
        val names = a.vault!!.items.items().map { it.doc.name }
        assertEquals(listOf(if (edit) "x2" else "bank"), names, "one item, no conflict copy")
        assertEquals(emptyList(), atSignIn, "no line at the opening after the sign-in")
        assertEquals(emptyList(), next, "nor at the next opening")
        assertEquals(0, a.vault!!.queued().pending.size, "nothing waits any more")
        assertEquals(1, kept, "it was kept across the end")
    }

    @Test fun aNewItemTheServerTookBeforeTheEndSwallowedItsAnswerIsSentAgainAsAReplayAndHeldOnce() = theServerTookTheSaveBeforeTheEnd(edit = false)

    @Test fun anEditTheServerTookBeforeTheEndSwallowedItsAnswerIsSentAgainAsAReplayAndHeldOnce() = theServerTookTheSaveBeforeTheEnd(edit = true)

    // ---- a lock while a save is on its way ----

    /**
     * A lock while a save is on its way over a copy in memory (its push then gets no answer): the lock keeps it, as it
     * keeps what waits; nothing tells the person that it was not saved; the next opening sends it once.
     */
    @Test fun aLockWhileASaveIsOnItsWayKeepsItAndTheNextOpeningSendsItOnce() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = appOn(server, Files(), AppPlatform.WINDOWS) { false }
        val a = w.app
        open(a, "alice@example.com")
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        var atLock: List<Mutation> = emptyList()
        server.onPush = {
            atLock = a.vault!!.queued().pending
            a.lock()
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        }
        val answer = a.content!!.saveLogin(null, login("bank"), null)
        assertEquals(AppPhase.LOCKED, a.snapshot.phase, "locked")
        val m = atLock.single()
        assertEquals(ActionResult.NotDone(null), answer, "the save's answer at the lock: not done, with no line")
        assertEquals(1, a.waitingInMemory(), "the lock keeps it")
        val from = server.pushedIds.size
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        runCatching { a.content!!.refresh() }
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "sent once by the next opening")
        assertEquals(emptyList(), a.content!!.state.lockCut, "nothing says it was not saved: ${a.content!!.state.notice}")
    }

    // ---- the stand-in the apps' tests use ----

    /**
     * The stand-in plays the same course: the server ends the session while a save is on its way. The save answers
     * "not done" with no line, the sign-out asks first, and the sign-in again sends the change, which the pretend
     * server then holds.
     */
    @Test fun theStandInKeepsASaveOnItsWayAtTheServersEndAndSendsItAfterTheSignIn() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        val c = assertNotNull(app.fakeContent)
        c.endSessionAtNextSend { app.script.sessionEndedByServer() }
        val answer = await { c.saveLogin(null, login("bank"), null) }
        assertEquals(ActionResult.NotDone(null), answer, "the save's answer at the end: not done, with no line")
        assertTrue(assertNotNull(app.snapshot.locked).signedOutByServer, "as signed out by the server")
        assertTrue(assertNotNull(app.signOutCheck()).needsConfirmation, "a sign-out asks first")
        app.signInAgain(assertNotNull(app.snapshot.locked))
        app.entry.openSignIn(app.on())
        app.entry.openPasswordSignIn(app.on())
        assertEquals(ServerResult.DONE, await { app.entry.choosePublicInstance(app.on()) })
        assertEquals(SignInAnswer.DONE, await { app.entry.submitSignIn(app.on(), ADA, PW) })
        val again = assertNotNull(app.fakeContent)
        assertEquals(ActionResult.Ok, await { again.syncQuietly() })
        val bank = again.state.items.single { it.name == "bank" }
        assertFalse(bank.pendingSync, "sent")
        assertNotNull(again.serverDoc(bank.itemId), "the pretend server holds it")
        assertEquals(0, again.state.queued)
    }

    /** The stand-in's app at VAULTS, signed in again after the server ended its session: its new content. */
    private fun standInSignedInAgain(app: io.silencelen.andvari.core.app.fake.FakeAppApi): io.silencelen.andvari.core.app.content.FakeVaultContent {
        assertTrue(assertNotNull(app.snapshot.locked).signedOutByServer, "as signed out by the server")
        app.signInAgain(assertNotNull(app.snapshot.locked))
        app.entry.openSignIn(app.on())
        app.entry.openPasswordSignIn(app.on())
        assertEquals(ServerResult.DONE, await { app.entry.choosePublicInstance(app.on()) })
        assertEquals(SignInAnswer.DONE, await { app.entry.submitSignIn(app.on(), ADA, PW) })
        return assertNotNull(app.fakeContent)
    }

    /**
     * A delete on its way at the server's end, on the stand-in, answers as the engine's copy in memory answers it
     * ([aDeleteOnItsWayInTheFirstOpeningIsKeptAtTheServersEndAndSentOnceAfterTheSignIn]): "not done" with no line, kept,
     * the opening after the sign-in gives the line a lock gives a delete that may not have landed, and the sign-in's sync
     * sends it.
     */
    @Test fun theStandInAnswersADeleteOnItsWayAtTheServersEndAsTheEngineDoes() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        val c = assertNotNull(app.fakeContent)
        assertEquals(ActionResult.Ok, await { c.saveLogin(null, login("doomed"), null) })
        val id = c.state.items.single { it.name == "doomed" }.itemId
        assertEquals(ActionResult.Ok, await { c.syncQuietly() })
        assertNotNull(c.serverDoc(id), "the bed: the pretend server holds it")
        c.endSessionAtNextSend { app.script.sessionEndedByServer() }
        val answer = await { c.deleteItem(id) }
        assertEquals(ActionResult.NotDone(null), answer, "the delete's answer at the end: not done, with no line")
        val again = standInSignedInAgain(app)
        assertEquals(listOf(LockCutKind.ITEM_DELETE), again.state.lockCut.map { it.kind }, "the line of a delete that may still be there")
        assertEquals(ActionResult.Ok, await { again.syncQuietly() })
        assertNull(again.serverDoc(id), "the delete is sent after the sign-in")
        assertEquals(0, again.state.queued)
    }

    /**
     * An import of 201 items on the stand-in, whose first batch is on its way at the server's end, answers as the
     * engine's copy in memory answers it ([aLargeImportTheEndCuts]): "not done" with no line; the opening after the
     * sign-in says 200 were saved and 1 was not; its sync sends the 200, and the last one is never sent.
     */
    @Test fun theStandInAnswersALargeImportTheServersEndCutsAsTheEngineDoes() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        val c = assertNotNull(app.fakeContent)
        val before = c.state.items.size
        assertEquals(ActionResult.Ok, await { c.importCsv(twoHundredAndOne) })
        c.endSessionAtNextSend { app.script.sessionEndedByServer() }
        val answer = await { c.confirmImport() }
        assertEquals(ActionResult.NotDone(null), answer, "the import's answer at the end: not done, with no line")
        val again = standInSignedInAgain(app)
        assertEquals(listOf("import 200/201"), again.state.lockCut.map { if (it.kind == LockCutKind.CSV_IMPORT) "import ${it.done}/${it.total}" else "${it.kind}" })
        assertEquals(ActionResult.Ok, await { again.syncQuietly() })
        val imported = again.state.items.filter { it.name.startsWith("I") && it.name.drop(1).toIntOrNull() != null }
        assertEquals(200, imported.size, "the 200 are kept and sent")
        assertTrue(imported.all { again.serverDoc(it.itemId) != null }, "the pretend server holds them")
        assertTrue(imported.none { it.name == "I201" }, "the last one was never sealed")
        assertEquals(before + 200, again.state.items.size)
        assertEquals(0, again.state.queued)
    }

    // ---- the sign-out, another account, the close ----

    /**
     * After the end and before any sign-in, a sign-out asks first (the check for waiting changes counts them, so it
     * needs the person's second confirmation); the sign-out that goes through drops them, and a later sign-in of the
     * same account sends nothing of them.
     */
    @Test fun aSignOutAfterTheEndAsksBeforeItDropsTheKeptChangesAndThenDropsThem() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val (w, waiting) = computerAtTheEnd(server)
        val a = w.app
        assertEquals(2, a.waitingInMemory(), "kept and counted at the end")
        val check = assertNotNull(a.signOutCheck())
        assertTrue(check.needsConfirmation, "the sign-out asks first: $check")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOut(), "nothing goes without the confirmation")
        assertEquals(2, a.waitingInMemory(), "still kept")
        assertEquals(PlainResult.DONE, a.signOutConfirmed(check))
        assertEquals(AppPhase.ENTRY, a.snapshot.phase)
        assertEquals(0, a.waitingInMemory(), "the sign-out dropped them")
        val from = server.pushed.size
        assertEquals(SignInAnswer.DONE, signIn(w, "alice@example.com"))
        runCatching { a.content?.refresh() }
        val sent = server.pushedItems(from)
        assertTrue(waiting.both.none { it in sent }, "nothing of them is sent after the sign-out: $sent")
        assertEquals(0, a.vault?.queued()?.pending?.size ?: 0)
    }

    /**
     * Another account signs in on the app after the end: the sign-in is refused while the account its server signed out
     * is kept here (it is signed out first, by the person). Nothing of the kept changes is sent meanwhile, nothing opens
     * for the other account, and the changes stay kept for their own account, whose sign-in afterwards sends them.
     */
    @Test fun anotherAccountsSignInAfterTheEndTakesNothingAndTheChangesStayForTheirOwnAccount() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val bob = appOn(server, Files(), AppPlatform.WINDOWS) { true }
        open(bob.app, "bob@example.com")
        val bobId = bob.app.keeper.session!!.userId
        val (w, waiting) = computerAtTheEnd(server)
        val a = w.app
        val from = server.pushed.size
        assertEquals(SignInAnswer.ANOTHER_ACCOUNT_KEPT, signIn(w, "bob@example.com"))
        assertFalse(a.snapshot.phase == AppPhase.UNLOCKED, "nothing opens for the other account")
        assertNull(a.vault, "no composition for the other account")
        assertNull(a.snapshot.account, "nothing is shown for it")
        assertTrue(server.pushed.drop(from).none { it.first == bobId }, "nothing is sent under the other account's session")
        assertEquals(emptyList(), server.pushedItems(from), "nothing of the kept changes is sent")
        assertEquals(2, a.waitingInMemory(), "still kept for their own account")
        signInAgain(w)
        val sent = server.pushed.drop(from)
        assertTrue(waiting.both.all { id -> sent.any { it.second == id && it.first == a.keeper.session!!.userId } }, "sent under their own account's session: $sent")
    }

    /** The app is closed after the end: the kept changes go with it, as any queue held in memory goes at a close. */
    @Test fun closingTheAppAfterTheEndDropsTheKeptChanges() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        var keep = true
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val files = Files()
        val w = appOn(server, files, AppPlatform.WINDOWS, state, secure) { keep }
        val waiting = twoChangesWaitInAFile(w)
        computerHoldsThemInMemory(w, { keep = false })
        theServerEndsTheSession(w)
        w.app.close()
        assertEquals(0, w.app.waitingInMemory(), "nothing is held by a closed app")
        val again = appOn(server, files, AppPlatform.WINDOWS, state, secure) { false }
        assertTrue(assertNotNull(again.app.snapshot.locked).signedOutByServer, "the next start shows the account its server signed out")
        assertEquals(0, again.app.waitingInMemory())
        val from = server.pushed.size
        signInAgain(again)
        runCatching { again.app.content!!.refresh() }
        assertTrue(waiting.both.none { it in server.pushedItems(from) }, "nothing of them is sent after a new start")
        assertEquals(0, again.app.vault!!.queued().pending.size)
    }

    // ---- the controls ----

    /**
     * A computer that never kept a copy (Keep me signed in off from the start): a save made out of reach is refused and
     * the person is told so in the editor, and nothing of it is kept. A save whose sending meets the server's end of the
     * session is told nothing (the session ended first), so it is kept and sent once after the sign-in.
     */
    @Test fun aComputerThatNeverKeptACopyTellsAnOfflineSaveAndKeepsASaveTheEndMeets() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = appOn(server, Files(), AppPlatform.WINDOWS) { false }
        val a = w.app
        open(a, "alice@example.com")
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "in memory")
        server.down = true
        val offline = a.content!!.saveLogin(null, login("offline"), null)
        assertEquals(ActionResult.Failed(ContentCopy.forFailure(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT), ContentCopy.During.SAVE)), offline, "an offline save is refused, and its line says so")
        assertEquals(0, a.waitingInMemory(), "nothing waits")
        server.down = false
        val seen = endsAtTheNextContact(w)
        val atEnd = a.content!!.saveLogin(null, login("at-end"), null)
        assertEndedByServer(a)
        val m = seen.held.single()
        assertEquals(ActionResult.NotDone(null), atEnd, "a save meeting the end answers not done, with no line")
        assertEquals(1, a.waitingInMemory(), "so it is kept")
        val from = server.pushed.size
        signInAgain(w)
        runCatching { a.content!!.refresh() }
        assertEquals(listOf(m.itemId), server.pushedItems(from), "the save the end met is sent once, the offline one never")
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from))
    }

    private fun keptInAFileAcrossTheEnd(platform: AppPlatform) = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = appOn(server, Files(), platform) { true }
        val a = w.app
        val waiting = twoChangesWaitInAFile(w)
        assertTrue(waiting.noneSent(), "not sent before the end")
        theServerEndsTheSession(w)
        val from = server.pushed.size
        signInAgain(w)
        runCatching { a.content!!.refresh() }
        val sent = server.pushedItems(from)
        assertTrue(a.vault!!.keptAtRest)
        assertTrue(waiting.x in sent, "the edit of x is sent after the sign-in: $sent")
        assertTrue(waiting.newItem in sent, "the new item is sent after the sign-in: $sent")
        assertEquals(0, a.vault!!.queued().pending.size, "nothing waits any more")
    }

    /** A computer with Keep me signed in on: its file keeps the changes across the end, and the sign-in sends them. */
    @Test fun aComputerWithKeepSignedInKeepsAndSendsTheWaitingChangesAfterTheSignIn() = keptInAFileAcrossTheEnd(AppPlatform.WINDOWS)

    /** An Android phone (its copy is always at rest under an allowing policy): the same. */
    @Test fun anAndroidPhoneKeepsAndSendsTheWaitingChangesAfterTheSignIn() = keptInAFileAcrossTheEnd(AppPlatform.ANDROID)
}
