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
import io.silencelen.andvari.core.app.content.LockCutKind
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
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
 * What a lock or the server's end cut short is told once, at the next opening (a save not kept, a delete that may not
 * have finished, the rest of a large import). An opening that takes those lines to say and is closed again before the
 * app reported their notice shown ([io.silencelen.andvari.core.app.content.VaultContent.noticeShown]) gives them back:
 * reading the content, the return of the step that opened it and the time it stays open mark nothing. The next opening
 * that stays says them again with true counts, until a report marks them. Over the three kinds of device that keep the vault's copy
 * in memory only: the iPhone's first opening after a sign-in, a computer with "keep signed in" off, and a phone whose
 * server forbids a copy. The bed is that of [ServerEndKeepsWaitingChangesTest] (its helpers are private there).
 */
class UnseenOpeningKeepsTheLineTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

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

    private inner class Server(val instance: FakeInstance) {
        val logs = LinkedHashMap<String, MutableList<String>>()
        val meta = HashMap<String, String>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L
        var afterSync: (() -> Unit)? = null
        val pushedIds = ArrayList<String>()
        var onPush: (() -> WireResult<Nothing>?)? = null
        var afterApply: (() -> WireResult<Nothing>?)? = null
        var forbid = false

        /** The next request on this route waits for [hold] before anything else is done with it. */
        var holdAt: WireRoute? = null
        val hold = CompletableDeferred<Unit>()
        var held = false

        private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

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
                if (holdAt != null && route == holdAt) {
                    holdAt = null
                    held = true
                    hold.await()
                }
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
                        val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                        val results = req.mutations.map { m ->
                            val r = rev++
                            val body = m.item
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                                body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                            pushedIds += m.mutationId
                            MutationResult(m.mutationId, "applied", newItemRev = r)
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

    private class World(val server: Server, val transport: BearerTransport, val app: EngineAppApi)

    private fun appOn(server: Server, platform: AppPlatform, keep: () -> Boolean): World {
        var self: EngineAppApi? = null
        val client = server.client { self?.keeper?.session?.userId }
        val transport = BearerTransport(mapOf(server.instance.origin to client))
        val app = EngineAppApi(
            AppEngine(platform, "Device", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = Files(), keepsAtRest = keep),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return World(server, transport, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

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

    /** The server ends every session of the device at its next authenticated contact. */
    private fun endsAtTheNextContact(w: World) {
        w.transport.expired += "at-${w.app.keeper.session!!.deviceId}"
        w.transport.refreshAnswer = { WireResult.Refused(401, WireError("refresh_reuse", "x")) }
    }

    private suspend fun firstOpeningAfterASignIn(server: Server): World {
        open(appOn(server, AppPlatform.WINDOWS) { true }.app, alice)
        val w = appOn(server, AppPlatform.IOS) { true }
        assertEquals(SignInAnswer.DONE, signIn(w, alice))
        assertFalse(w.app.vault!!.keptAtRest, "bed: in memory")
        assertEquals(ActionResult.Ok, w.app.content!!.refresh())
        return w
    }

    private suspend fun computerKeepOff(server: Server): World {
        val w = appOn(server, AppPlatform.WINDOWS) { false }
        val a = w.app
        open(a, alice)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "bed: in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    private suspend fun phoneForbidden(server: Server): World {
        open(appOn(server, AppPlatform.WINDOWS) { true }.app, alice)
        server.forbid = true
        val w = appOn(server, AppPlatform.ANDROID) { true }
        val a = w.app
        assertEquals(SignInAnswer.DONE, signIn(w, alice))
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "bed: in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    private val inMemory: List<Pair<String, suspend (Server) -> World>> = listOf(
        "iphone" to { s -> firstOpeningAfterASignIn(s) },
        "computer" to { s -> computerKeepOff(s) },
        "phone" to { s -> phoneForbidden(s) },
    )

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

    private suspend fun signInAgain(w: World) {
        assertEquals(SignInAnswer.DONE, signIn(w, alice))
        assertEquals(AppPhase.UNLOCKED, w.app.snapshot.phase)
        assertFalse(w.app.keeper.session!!.endedByServer)
    }

    private fun csv(n: Int, prefix: String) = buildString {
        append("name,url,username,password,note\n")
        for (i in 1..n) append("$prefix$i,https://$prefix$i.test,u$i,pw$i,\n")
    }.encodeToByteArray()

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    /** Every line the content the app is handed holds: an import as "import done/total", a save by its name, the rest by kind. */
    private fun lines(a: EngineAppApi): List<String> = linesOf(a.content?.state)

    private fun linesOf(s: io.silencelen.andvari.core.app.content.ContentState?): List<String> = s?.lockCut.orEmpty().map {
        when (it.kind) {
            LockCutKind.CSV_IMPORT -> "import ${it.done}/${it.total}"
            LockCutKind.SAVE -> "save ${it.name}"
            else -> "${it.kind}"
        }
    }

    /** [lines], and the app's report that the notice they are in stood on its screen (as the app sends it after its time). */
    private fun told(a: EngineAppApi): List<String> {
        val c = a.content ?: return emptyList()
        val s = c.state
        s.noticeToken?.let { c.noticeShown(it) }
        return linesOf(s)
    }

    /** A refresh, a lock and an unlock: what the opening after that says ([told]: reported shown). */
    private suspend fun nextOpening(w: World): List<String> {
        val a = w.app
        runCatching { a.content!!.refresh() }
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val l = told(a)
        runCatching { a.content!!.refresh() }
        return l
    }

    /** A refresh, a lock and an unlock: what the opening after that says, with no report of it. */
    private suspend fun nextOpeningUnreported(w: World): List<String> {
        val a = w.app
        runCatching { a.content!!.refresh() }
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        return lines(a)
    }

    private fun items(a: EngineAppApi, prefix: String) = a.vault!!.items.items().count { it.doc.name.startsWith(prefix) && it.doc.name.drop(prefix.length).toIntOrNull() != null }

    private fun dupes(s: Server, from: Int): Map<String, Int> = s.pushedIds.drop(from).groupingBy { it }.eachCount().filterValues { it > 1 }

    /** 201 rows over the copy in memory of [device], the server's end at the first batch: ended, 200 kept, 1 not saved. */
    private suspend fun endedWith201(device: Int, server: Server, before: suspend (World) -> Unit = {}): World {
        val w = inMemory[device].second(server)
        val a = w.app
        before(w)
        assertEquals(ActionResult.Ok, a.content!!.importCsv(csv(201, "I")))
        server.afterSync = { endsAtTheNextContact(w) }
        assertEquals(ActionResult.NotDone(null), a.content!!.confirmImport())
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        assertEquals(200, a.waitingInMemory(), "kept")
        return w
    }

    /**
     * The sign-in's own opening meets a second end before the sign-in returns: at the contact after its first sync
     * ([atPush] false), or its push of what was kept gets no answer and the end comes at the next contact ([atPush]).
     */
    private suspend fun anUnseenSignIn(w: World, atPush: Boolean = false) {
        if (atPush) w.server.onPush = { endsAtTheNextContact(w); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
        else w.server.afterSync = { endsAtTheNextContact(w) }
        signIn(w, alice)
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "bed: the second end closed the sign-in's opening")
        assertNull(w.app.content, "bed: the app was never handed that opening")
    }

    // ---- 1: the second end at the sign-in, on each device ----

    private fun aSecondEndAtTheSignIn(device: Int, atPush: Boolean) = runBlocking<Unit> {
        val bed = inMemory[device].first
        val server = Server(FakeInstance(crypto))
        val w = endedWith201(device, server)
        val a = w.app
        val start = server.pushedIds.size
        anUnseenSignIn(w, atPush)
        signInAgain(w)
        assertEquals(listOf("import 200/201"), told(a), "$bed: the next opening that stays tells it, with true counts")
        assertEquals(emptyList(), nextOpening(w), "$bed: told once")
        assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
        assertEquals(200, server.pushedIds.size - start, "$bed: the 200 kept are sent, once")
        assertEquals(200, items(a, "I"), "$bed: and held")
    }

    @Test fun aSecondEndAfterTheSignInsFirstSyncLeavesTheImportsLineForTheNextOpeningOnTheIphone() = aSecondEndAtTheSignIn(0, atPush = false)
    @Test fun aSecondEndAfterTheSignInsFirstSyncLeavesTheImportsLineForTheNextOpeningOnAComputer() = aSecondEndAtTheSignIn(1, atPush = false)
    @Test fun aSecondEndAfterTheSignInsFirstSyncLeavesTheImportsLineForTheNextOpeningOnAPhone() = aSecondEndAtTheSignIn(2, atPush = false)
    @Test fun aSecondEndAtTheSignInsPushLeavesTheLineAndSendsTheKeptOnceLaterOnTheIphone() = aSecondEndAtTheSignIn(0, atPush = true)
    @Test fun aSecondEndAtTheSignInsPushLeavesTheLineAndSendsTheKeptOnceLaterOnAComputer() = aSecondEndAtTheSignIn(1, atPush = true)
    @Test fun aSecondEndAtTheSignInsPushLeavesTheLineAndSendsTheKeptOnceLaterOnAPhone() = aSecondEndAtTheSignIn(2, atPush = true)

    /** The engine's own read of the content (a shared vault's row in the snapshot) hands nothing to the app. */
    @Test fun anAccountWithASharedVaultStillHasTheLineToldAfterAnUnseenOpening() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = endedWith201(0, server) { assertEquals(VaultActionResult.DONE, it.app.vaults.createVault("Family")) }
        val a = w.app
        anUnseenSignIn(w)
        signInAgain(w)
        assertTrue(a.snapshot.account!!.vaults.any { it.name == "Family" }, "bed: the shared vault is listed")
        assertEquals(listOf("import 200/201"), told(a))
        assertEquals(emptyList(), nextOpening(w), "told once")
    }

    // ---- 2: told once ----

    @Test fun anOpeningWhoseNoticeTheAppReportedShownAndThenALockDoesNotTellTheLineAgain() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            signInAgain(w)
            assertEquals(listOf("import 200/201"), told(w.app), "$bed: told")
            assertEquals(emptyList(), nextOpening(w), "$bed: not told again")
        }
    }

    /** The app follows the states of the content it was handed: a line it shows later, and reports, is not said again. */
    @Test fun aLineTheAppReportsFromTheStatesOfAContentItHoldsIsNotToldAgain() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val w = inMemory[device].second(Server(FakeInstance(crypto)))
            val a = w.app
            val old = a.content!!
            a.lock()
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            val held = a.content!!
            assertEquals(ActionResult.NotDone(null), old.saveLogin(null, login("late"), null), "$bed: the closed content's save")
            // A new state with no notice of its own (a refresh would put "Synced." in place of the line).
            held.setQuery("")
            assertEquals(listOf(LockCutKind.SAVE to "late"), held.state.lockCut.map { it.kind to it.name }, "$bed: told in the states the app follows")
            held.noticeShown(assertNotNull(held.state.noticeToken))
            assertEquals(emptyList(), nextOpening(w), "$bed: not told again")
        }
    }

    // ---- 3: a save and a delete that were not kept ----

    @Test fun aSaveNotKeptIsToldOnceAfterAnUnseenOpening() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            var before: io.silencelen.andvari.core.app.content.VaultContent? = null
            val w = endedWith201(device, server) { before = it.app.content }
            val a = w.app
            assertEquals(ActionResult.NotDone(null), before!!.saveLogin(null, login("late"), null), "$bed: a save after the end")
            anUnseenSignIn(w)
            signInAgain(w)
            assertEquals(listOf("save late", "import 200/201").sorted(), told(a).sorted(), "$bed: both told")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
            assertTrue(a.vault!!.items.items().none { it.doc.name == "late" }, "$bed: and not saved")
        }
    }

    @Test fun aDeleteCutShortIsToldOnceAfterAnUnseenOpeningAndSentOnce() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = inMemory[device].second(server)
            val a = w.app
            assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("old"), null))
            val id = a.vault!!.items.items().single { it.doc.name == "old" }.itemId
            endsAtTheNextContact(w)
            assertEquals(ActionResult.NotDone(null), a.content!!.deleteItem(id), "$bed: the delete at the end")
            assertEquals(1, a.waitingInMemory(), "$bed: kept")
            val start = server.pushedIds.size
            anUnseenSignIn(w, atPush = true)
            signInAgain(w)
            assertEquals(listOf("${LockCutKind.ITEM_DELETE}"), told(a), "$bed: told")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
            assertEquals(1, server.pushedIds.size - start, "$bed: the delete sent once")
            assertTrue(server.items.getValue(id).deleted, "$bed: and held by the server")
        }
    }

    // ---- 4: a lock in place of the second end ----

    @Test fun aLockDuringTheSignInsOpeningLeavesTheLineForTheUnlock() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            val start = server.pushedIds.size
            server.onPush = { a.lock(); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
            signIn(w, alice)
            assertEquals(AppPhase.LOCKED, a.snapshot.phase, "$bed: bed: locked during the opening")
            assertNull(a.content, "$bed: bed: never handed")
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            assertEquals(listOf("import 200/201"), told(a), "$bed: told at the unlock")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
            assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
            assertEquals(200, server.pushedIds.size - start, "$bed: the 200 sent")
        }
    }

    // ---- 5: three ends in a row ----

    @Test fun threeEndsInARowTellOneLineWithItsTrueCounts() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            val start = server.pushedIds.size
            anUnseenSignIn(w, atPush = true)
            anUnseenSignIn(w, atPush = true)
            signInAgain(w)
            assertEquals(listOf("import 200/201"), told(a), "$bed: one line, nothing summed twice")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
            assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
            assertEquals(200, server.pushedIds.size - start, "$bed: the 200 sent")
        }
    }

    // ---- 6: another account; a sign-out ----

    /** The iPhone and the computer: the phone's bed cannot hold a second account (its unlock answers a wrong password). */
    @Test fun anotherAccountSeesNoLineAndTheLineWaitsForItsOwnAccount() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex().take(2)) {
            val server = Server(FakeInstance(crypto))
            open(appOn(server, AppPlatform.WINDOWS) { true }.app, "bob@example.com")
            val w = endedWith201(device, server)
            val a = w.app
            anUnseenSignIn(w)
            assertEquals(SignInAnswer.ANOTHER_ACCOUNT_KEPT, signIn(w, "bob@example.com"), "$bed: the other account")
            assertEquals(emptyList(), lines(a), "$bed: sees no line")
            signInAgain(w)
            assertEquals(listOf("import 200/201"), told(a), "$bed: its own account is told")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
        }
    }

    /** The line outlasts a confirmed sign-out: the next sign-in of the same account tells it. */
    @Test fun aConfirmedSignOutAfterAnUnseenOpeningKeepsTheLineForTheNextSignIn() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            anUnseenSignIn(w, atPush = true)
            val start = server.pushedIds.size
            val check = assertNotNull(a.signOutCheck())
            assertTrue(check.needsConfirmation, "$bed: asks first")
            assertNull(check.unsentChanges, "$bed: and cannot count them")
            assertEquals(PlainResult.DONE, a.signOutConfirmed(check))
            assertEquals(SignInAnswer.DONE, signIn(w, alice))
            assertEquals(listOf("import 200/201"), lines(a), "$bed: the line outlasts the sign-out")
            runCatching { a.content?.refresh() }
            assertEquals(0, server.pushedIds.size - start, "$bed: nothing of them is sent")
        }
    }

    // ---- 7: a second cut after the unseen opening ----

    @Test fun aSecondImportCutAfterTheUnseenOpeningHasItsOwnTrueLine() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            val start = server.pushedIds.size
            anUnseenSignIn(w)
            signInAgain(w)
            assertEquals(listOf("import 200/201"), told(a), "$bed: the first")
            runCatching { a.content!!.refresh() }
            assertEquals(ActionResult.Ok, a.content!!.importCsv(csv(201, "J")))
            server.onPush = { a.lock(); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
            a.content!!.confirmImport()
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            assertEquals(listOf("import 200/201"), told(a), "$bed: the second, its own counts")
            assertEquals(emptyList(), nextOpening(w), "$bed: each once")
            assertEquals(emptyMap(), dupes(server, start), "$bed: no row sent twice")
            assertEquals(400, server.pushedIds.size - start, "$bed: none missing")
            assertEquals(200, items(a, "I"))
            assertEquals(200, items(a, "J"))
        }
    }

    // ---- 8: a copy at rest ----

    @Test fun aCopyAtRestTellsNoLineAcrossALockAndASignIn() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = appOn(server, AppPlatform.WINDOWS) { true }
        val a = w.app
        open(a, alice)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(a.vault!!.keptAtRest, "bed: at rest")
        assertEquals(ActionResult.Ok, a.content!!.importCsv(csv(201, "I")))
        assertEquals(ActionResult.Ok, a.content!!.confirmImport())
        assertEquals(emptyList(), nextOpening(w), "no line at the unlock")
        endsAtTheNextContact(w)
        runCatching { a.content!!.refresh() }
        signInAgain(w)
        assertEquals(emptyList(), lines(a), "no line after the sign-in")
        assertEquals(201, items(a, "I"))
    }

    // ---- 9: the three cases the earlier round lacked ----

    /**
     * A lock while the first batch's answer is on its way (the server applied it): the batch is sent again at the unlock
     * (a real server answers it as a replay of the same mutation ids), and the count line is true.
     */
    @Test fun aLockWhileABatchsAnswerIsOnItsWaySendsThatBatchAgainAndTellsTrueCounts() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = inMemory[device].second(server)
            val a = w.app
            assertEquals(ActionResult.Ok, a.content!!.importCsv(csv(201, "I")))
            val start = server.pushedIds.size
            server.afterApply = { a.lock(); null }
            a.content!!.confirmImport()
            assertEquals(AppPhase.LOCKED, a.snapshot.phase)
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            assertEquals(listOf("import 200/201"), told(a), "$bed: the count line")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
            val twice = dupes(server, start)
            assertEquals(200, twice.size, "$bed: the answered batch is sent again, under the same ids")
            assertTrue(twice.values.all { it == 2 }, "$bed: twice, not more")
            assertEquals(400, server.pushedIds.size - start)
            assertEquals(200, items(a, "I"), "$bed: held once")
        }
    }

    @Test fun anImportOf401CutAtTheSecondBatchTellsItsTrueCountsAndSendsTheSealedOnce() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = inMemory[device].second(server)
            val a = w.app
            assertEquals(ActionResult.Ok, a.content!!.importCsv(csv(401, "I")))
            val start = server.pushedIds.size
            server.afterApply = { endsAtTheNextContact(w); null }
            assertEquals(ActionResult.NotDone(null), a.content!!.confirmImport())
            assertEquals(AppPhase.LOCKED, a.snapshot.phase)
            assertEquals(200, server.pushedIds.size - start, "$bed: the first batch landed")
            signInAgain(w)
            assertEquals(listOf("import 400/401"), told(a), "$bed: true counts")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
            assertEquals(emptyMap(), dupes(server, start))
            assertEquals(400, server.pushedIds.size - start)
            assertEquals(400, items(a, "I"))
        }
    }

    /** After an end with an import cut, the sign-out asks first but cannot count; once confirmed, the next sign-in tells the line. */
    @Test fun aSignOutAfterAnEndWithAnImportCutAsksFirstAndTheLineOutlastsIt() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            val start = server.pushedIds.size
            val check = assertNotNull(a.signOutCheck())
            assertTrue(check.needsConfirmation, "$bed: asks first")
            assertNull(check.unsentChanges, "$bed: cannot be counted")
            assertEquals(PlainResult.DONE, a.signOutConfirmed(check))
            assertEquals(SignInAnswer.DONE, signIn(w, alice))
            assertEquals(listOf("import 200/201"), lines(a), "$bed: the line outlasts the sign-out")
            runCatching { a.content?.refresh() }
            assertEquals(0, server.pushedIds.size - start, "$bed: nothing sent")
        }
    }

    // ---- 10: a reading marks nothing; neither does the return of the step that composed the content ----

    /** What the app's reader of [EngineAppApi.content] saw. */
    private class Reader {
        var reads = 0
        var lines: List<String> = emptyList()
    }

    private fun Reader.read(a: EngineAppApi) {
        if (a.snapshot.phase != AppPhase.UNLOCKED) return
        if (a.content == null) return
        reads++
        lines = lines(a)
    }

    /** The app's snapshot collector, at once on an immediate dispatcher, reading the content on every UNLOCKED snapshot. */
    private fun CoroutineScope.aCollectorThatReads(a: EngineAppApi, r: Reader): Job =
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { a.snapshots.collect { r.read(a) } }

    /**
     * The sign-in whose own opening a second end closes (after its first sync, or at its push), while the app reads the
     * content: at the second end's own request ([collector] false), or from a collector of every snapshot.
     */
    private fun readerRoad(atPush: Boolean, collector: Boolean) = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            val start = server.pushedIds.size
            val r = Reader()
            val job = if (collector) aCollectorThatReads(a, r) else null
            val atRequest: () -> Unit = { if (!collector) r.read(a) }
            if (atPush) server.onPush = { atRequest(); endsAtTheNextContact(w); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
            else server.afterSync = { atRequest(); endsAtTheNextContact(w) }
            signIn(w, alice)
            assertEquals(AppPhase.LOCKED, a.snapshot.phase, "$bed: bed: the second end closed the sign-in's opening")
            if (!collector) assertTrue(r.reads > 0, "$bed: bed: the app read the unseen opening")
            val during = r.reads
            signInAgain(w)
            val said = told(a)
            job?.cancel()
            assertEquals(listOf("import 200/201"), said, "$bed: told at the next opening that stays ($during reads of the unseen one)")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
            assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
            assertEquals(200, server.pushedIds.size - start, "$bed: the 200 kept are sent, once")
        }
    }

    @Test fun aReadAtTheSecondEndsRequestAfterTheSyncMarksNothingOnEveryDevice() = readerRoad(atPush = false, collector = false)
    @Test fun aReadAtTheSecondEndsRequestAtThePushMarksNothingOnEveryDevice() = readerRoad(atPush = true, collector = false)
    @Test fun aCollectorReadingEverySnapshotMarksNothingWhenTheEndComesAfterTheSync() = readerRoad(atPush = false, collector = true)
    @Test fun aCollectorReadingEverySnapshotMarksNothingWhenTheEndComesAtThePush() = readerRoad(atPush = true, collector = true)

    /** A line taken by the open content, no reading after it, then a lock: told again until a report marks it. */
    @Test fun aTakeInTheOpenContentIsToldAgainAfterALockUntilItsNoticeIsReported() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val w = inMemory[device].second(Server(FakeInstance(crypto)))
            val a = w.app
            val old = a.content!!
            a.lock()
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            assertEquals(ActionResult.NotDone(null), old.saveLogin(null, login("late"), null), "$bed: the closed content's save")
            // The open content takes it in its next state; nothing reads AppApi.content in between.
            val held = a.vault!!.content
            held.setQuery("")
            assertEquals(listOf(LockCutKind.SAVE to "late"), held.state.lockCut.map { it.kind to it.name }, "$bed: told in the states the app follows")
            a.lock()
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            assertEquals(listOf("save late"), told(a), "$bed: told again: the first notice was never reported")
            assertEquals(emptyList(), nextOpening(w), "$bed: reported: not told again")
        }
    }

    /** A lock that falls inside the unlock that composes, while the app reads every snapshot: the take goes back. */
    @Test fun aLockInsideTheUnlockThatComposesGivesTheLineBackForTheNextUnlock() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = inMemory[device].second(server)
            val a = w.app
            assertEquals(ActionResult.Ok, a.content!!.importCsv(csv(201, "I")))
            server.onPush = { a.lock(); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
            a.content!!.confirmImport()
            assertEquals(AppPhase.LOCKED, a.snapshot.phase, "$bed: bed: the import cut by a lock")
            val start = server.pushedIds.size
            val r = Reader()
            val job = aCollectorThatReads(a, r)
            // The app reads the content at the unlock's own push, and the lock falls there.
            server.onPush = { r.read(a); a.lock(); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
            a.unlock(a.snapshot.locked!!, strong)
            assertEquals(AppPhase.LOCKED, a.snapshot.phase, "$bed: bed: the lock fell inside the unlock")
            assertTrue(r.reads > 0, "$bed: bed: the app read the content during that unlock")
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            val said = told(a)
            job.cancel()
            assertEquals(listOf("import 200/201"), said, "$bed: told at the unlock that stays")
            assertEquals(emptyList(), nextOpening(w), "$bed: once")
            assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
            assertEquals(200, server.pushedIds.size - start, "$bed: the 200 sent")
        }
    }

    /** A vault composed again when "keep me signed in" goes off: its line is told again until a report marks it. */
    @Test fun aVaultComposedAgainWhenKeepingGoesOffTellsItsLineUntilItIsReported() = runBlocking<Unit> {
        var keep = true
        val w = appOn(Server(FakeInstance(crypto)), AppPlatform.WINDOWS) { keep }
        val a = w.app
        open(a, alice)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(a.vault!!.keptAtRest, "bed: at rest")
        val first = a.content!!
        keep = false
        a.atRestConsentChanged()
        val again = a.vault!!
        assertFalse(again.keptAtRest, "bed: composed again in memory")
        assertEquals(ActionResult.NotDone(null), first.saveLogin(null, login("late"), null), "bed: the replaced content's save")
        again.content.setQuery("")
        assertEquals(listOf("save late"), lines(a), "told in the content composed again")
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(listOf("save late"), told(a), "not reported: told again")
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(emptyList(), lines(a), "reported: not told again")
    }

    /** No unlock marks what its content tells: after each returned done, its line is told again at the next opening. */
    @Test fun noUnlockMarksWhatItsContentTells() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val w = appOn(server, AppPlatform.WINDOWS) { false }
        val a = w.app
        open(a, alice)
        val unlocks: List<Pair<String, suspend () -> VaultUnlockResult>> = listOf(
            "unlock" to { a.unlock(a.snapshot.locked!!, strong) },
            "unlock putting off the re-key" to { a.unlockPuttingOffReKey(a.snapshot.locked!!, strong) },
        )
        for ((i, pair) in unlocks.withIndex()) {
            val (name, step) = pair
            val old = a.content!!
            a.lock()
            assertEquals(VaultUnlockResult.DONE, step())
            assertEquals(ActionResult.NotDone(null), old.saveLogin(null, login("late$i"), null), "$name: bed: the closed content's save")
            a.content!!.setQuery("")
            assertEquals(listOf("save late$i"), lines(a), "$name: told")
            a.lock()
            assertEquals(VaultUnlockResult.DONE, step())
            assertEquals(listOf("save late$i"), told(a), "$name: told again after the step returned done")
            a.lock()
            assertEquals(VaultUnlockResult.DONE, step())
            assertEquals(emptyList(), lines(a), "$name: reported: not again")
        }
    }

    // ---- 11: only the app's report marks a line ----

    /**
     * The real apps' order: the sign-in's own first sync is still on the network when the step returns done with the
     * line on show; the server's end comes with that sync's answer. The next opening that stays tells it again.
     */
    private fun heldPastTheStep(device: Int) = runBlocking<Unit> {
        val bed = inMemory[device].first
        val server = Server(FakeInstance(crypto))
        val w = endedWith201(device, server)
        val a = w.app
        val start = server.pushedIds.size
        server.holdAt = WireRoute.SYNC
        val answer = withTimeoutOrNull(20_000) { signIn(w, alice) }
        assertEquals(SignInAnswer.DONE, answer, "$bed: bed: the step returned done")
        assertTrue(server.held, "$bed: bed: the opening's sync was out when the step returned")
        assertEquals(listOf("import 200/201"), lines(a), "$bed: bed: on show at the return")
        server.afterSync = { endsAtTheNextContact(w) }
        server.hold.complete(Unit)
        // The phase the engine publishes once it leaves the unlocked vault (a bound only for a test that never does).
        val left = withTimeoutOrNull(20_000) { a.snapshots.first { it.phase != AppPhase.UNLOCKED } }
        assertEquals(AppPhase.LOCKED, left?.phase, "$bed: bed: the end came after the step")
        assertEquals(AppPhase.LOCKED, a.snapshot.phase, "$bed: bed: the end came after the step")
        signInAgain(w)
        assertEquals(listOf("import 200/201"), told(a), "$bed: told again at the next opening that stays")
        assertEquals(emptyList(), nextOpening(w), "$bed: reported there: not again")
        assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
        assertEquals(200, server.pushedIds.size - start, "$bed: the 200 sent once")
    }

    @Test fun anEndWithTheSignInsSyncAnswerAfterTheStepReturnedLeavesTheLineOnTheIphone() = heldPastTheStep(0)
    @Test fun anEndWithTheSignInsSyncAnswerAfterTheStepReturnedLeavesTheLineOnAComputer() = heldPastTheStep(1)
    @Test fun anEndWithTheSignInsSyncAnswerAfterTheStepReturnedLeavesTheLineOnAPhone() = heldPastTheStep(2)

    /** An opening that stays an hour, syncs, pushes and is locked, with no report: the next opening tells the line again. */
    @Test fun anHourOpenWithSyncsAndPushesMarksNothingWithoutTheReport() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            val start = server.pushedIds.size
            signInAgain(w)
            assertEquals(listOf("import 200/201"), lines(a), "$bed: told")
            server.instance.now += 3_600_000L
            assertEquals(ActionResult.Ok, a.content!!.refresh(), "$bed: a sync an hour later")
            assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("hour"), null), "$bed: a push")
            a.lock()
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            assertEquals(listOf("import 200/201"), told(a), "$bed: told again, with the same counts")
            assertEquals(emptyList(), nextOpening(w), "$bed: reported: not again")
            assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
            assertEquals(201, server.pushedIds.size - start, "$bed: the 200 and the save, once each")
        }
    }

    /** The report marks the line: not told after a lock and an unlock, nor after a session's end and a sign-in. */
    @Test fun theReportMarksTheLineAcrossALockAnEndAndASignIn() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            val start = server.pushedIds.size
            signInAgain(w)
            assertEquals(listOf("import 200/201"), told(a), "$bed: told and reported")
            a.lock()
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            assertEquals(emptyList(), lines(a), "$bed: not after a lock")
            endsAtTheNextContact(w)
            runCatching { a.content!!.refresh() }
            assertEquals(AppPhase.LOCKED, a.snapshot.phase, "$bed: bed: the session ended")
            signInAgain(w)
            assertEquals(emptyList(), lines(a), "$bed: not after an end and a sign-in")
            assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
            assertEquals(200, server.pushedIds.size - start, "$bed: the 200 sent once")
        }
    }

    /**
     * Line A on show; before its report, a second change is cut short (line B). In between the notice holds B alone, with
     * a token of its own; A left the screen unmarked. A's report then marks A only: B is told at the next opening.
     */
    @Test fun anEarlierNoticesReportDoesNotMarkALaterLine() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            var before: io.silencelen.andvari.core.app.content.VaultContent? = null
            val w = endedWith201(device, server) { before = it.app.content }
            val a = w.app
            signInAgain(w)
            val c = a.content!!
            val first = c.state
            assertEquals(listOf("import 200/201"), linesOf(first), "$bed: line A")
            val tokenA = assertNotNull(first.noticeToken)
            assertEquals(ActionResult.NotDone(null), before!!.saveLogin(null, login("late"), null), "$bed: a second change cut short")
            c.setQuery("")
            val between = c.state
            assertEquals(listOf("save late"), linesOf(between), "$bed: in between, the notice holds line B alone")
            assertTrue(assertNotNull(between.noticeToken) != tokenA, "$bed: B's own token")
            c.noticeShown(tokenA)
            assertEquals(listOf("save late"), nextOpening(w), "$bed: B told at the next opening, A not")
            assertEquals(emptyList(), nextOpening(w), "$bed: B reported there: not again")
        }
    }

    /** A report twice, after a lock, on a closed content, of an earlier opening or never given: nothing throws or is marked unshown. */
    @Test fun aReportAtAWrongMomentThrowsNothingAndMarksNothingUnshown() = runBlocking<Unit> {
        for ((device, bed) in inMemory.map { it.first }.withIndex()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server)
            val a = w.app
            val start = server.pushedIds.size
            signInAgain(w)
            val c = a.content!!
            val token = assertNotNull(c.state.noticeToken)
            assertEquals(listOf("import 200/201"), lines(a), "$bed: told")
            c.noticeShown(Long.MAX_VALUE)
            c.noticeShown(0L)
            c.noticeShown(-1L)
            a.lock()
            c.noticeShown(token)
            assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
            assertEquals(listOf("import 200/201"), lines(a), "$bed: tokens never given and a report after the lock marked nothing")
            c.noticeShown(token)
            a.content!!.noticeShown(token)
            assertEquals(listOf("import 200/201"), nextOpeningUnreported(w), "$bed: a closed content's and an earlier opening's token mark nothing")
            val now = a.content!!
            val t = assertNotNull(now.state.noticeToken)
            now.noticeShown(t)
            now.noticeShown(t)
            assertEquals(emptyList(), nextOpening(w), "$bed: reported twice: marked once, not told again")
            assertEquals(emptyMap(), dupes(server, start), "$bed: nothing sent twice")
            assertEquals(200, server.pushedIds.size - start, "$bed: the 200 sent once")
        }
    }
}
