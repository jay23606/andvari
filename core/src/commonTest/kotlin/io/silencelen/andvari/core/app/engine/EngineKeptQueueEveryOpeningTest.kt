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
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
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
 * What a lock keeps of a copy held in memory (the changes the server has not taken yet) is let go only by an opening that
 * took it into the vault it opened. An opening that owes the policy's wipe over a copy that cannot be opened, and whose
 * stop mark reads, is composed in memory and halted: it takes nothing, so what was kept stays kept for the next opening,
 * which sends it once.
 *
 * Real: the app's engines over a stand-in server that serves one personal vault and its client policy.
 */
class EngineKeptQueueEveryOpeningTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** Durable cache files by name. */
    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()

        /** A file that says it stopped and then cannot be opened. */
        var broken: String? = null

        override fun stopMarked(fileName: String, userId: String): Boolean? =
            if (fileName == broken) true else super.stopMarked(fileName, userId)

        override fun open(fileName: String, userId: String): VaultCache = if (fileName == broken) throw IllegalStateException("bed") else caches.getOrPut(fileName) {
            object : VaultCache by InMemoryVaultCache() {
                override val durable = true
            }
        }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
        override fun rename(from: String, to: String): Boolean {
            val cache = caches[from] ?: return true
            if (to in caches) return false
            caches[to] = cache
            caches.remove(from)
            return true
        }
    }

    /** The vault routes over [instance]; every applied push is recorded with its address. */
    private class Server(val instance: FakeInstance) {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        /** While true, a sync and a push get no answer. */
        var down = false

        /** While true, the client policy forbids an offline copy. */
        var forbid = false

        /** The address and item id of every mutation a push applied. */
        val pushedAt = ArrayList<Pair<String, String>>()

        fun client(at: String, caller: () -> String?): WireClient = object : WireClient {
            override val origin: String = at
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
                    WireRoute.CLIENT_POLICY -> {
                        val served = instance.passOn(route, pathParams, query, bodyJson, proof, authenticated) { it }
                        if (served !is WireResult.Ok) return instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                        val p = WireJson.json.decodeFromString(ClientPolicy.serializer(), served.value)
                        ok(WireJson.json.encodeToString(ClientPolicy.serializer(), p.copy(offlineCacheAllowed = !forbid)))
                    }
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
                        if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        val since = query?.removePrefix("since=")?.toLongOrNull()
                        val personal = instance.accounts.values.firstOrNull { it.userId == user }?.personalWrap?.vaultId
                        val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                        val served = items.values.filter { it.vaultId == personal }
                        ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                    }
                    WireRoute.PUSH -> {
                        if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                        val results = req.mutations.map { m ->
                            val r = rev++
                            val body = m.item
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                                body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                            pushedAt += at to m.itemId
                            MutationResult(m.mutationId, "applied", newItemRev = r)
                        }
                        ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                    }
                    WireRoute.LOG_FETCH -> WireResult.Refused(403, WireError("no_grant", "m"))
                    WireRoute.VAULTS_DELETED -> ok("[]")
                    WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                }
            }
        }
    }

    private class World(val server: Server, val app: EngineAppApi, val home: String, val files: Files)

    /** A computer on one server; its copy is a file while [keep] says so. */
    private fun world(keep: () -> Boolean): World {
        val server = Server(FakeInstance(crypto))
        var self: EngineAppApi? = null
        val caller = { self?.keeper?.session?.userId }
        val home = server.instance.origin
        val transport = BearerTransport(mapOf(home to server.client(home, caller)))
        val files = Files()
        val app = EngineAppApi(
            AppEngine(AppPlatform.WINDOWS, "Device", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = keep),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return World(server, app, home, files)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Typed address, Trust Gate, sign-up, kit: the vault is open. */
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

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    private suspend fun unlock(a: EngineAppApi) = assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))

    /**
     * Signed up, the copy a file from the second opening on; one item saved; then, out of reach, a new item waits; then the
     * platform's consent to a copy at rest is switched off ([keepOff]): the copy is composed again in memory and the change
     * waits there. Returns the waiting item's id; the server stays out of reach.
     */
    private suspend fun oneChangeWaitsInMemory(w: World, keepOff: () -> Unit): String {
        val a = w.app
        open(a)
        a.lock()
        unlock(a)
        assertTrue(a.vault!!.keptAtRest, "the bed: the copy is a file")
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        w.server.down = true
        a.content!!.saveLogin(null, login("n"), null)
        val n = a.vault!!.queued().pending.single().itemId
        keepOff()
        a.atRestConsentChanged()
        assertFalse(a.vault!!.keptAtRest, "the bed: composed again in memory")
        assertEquals(1, a.waitingInMemory(), "the bed: the change waits in memory")
        return n
    }

    /** The server's rules now forbid an offline copy, read by the app: the wipe of the account's copy is owed. */
    private suspend fun wipeOwed(w: World) {
        val a = w.app
        val s = a.keeper.session!!
        w.server.forbid = true
        a.policies.fetch(a.clientFor(s.origin), w.server.instance.now)
        assertTrue(a.policyWipe.owed(s.origin, s.userId), "the bed: the wipe is owed")
    }

    /** The server's rules allow an offline copy again, read by the app. */
    private suspend fun ruleLifted(w: World) {
        val a = w.app
        w.server.forbid = false
        a.policies.fetch(a.clientFor(a.keeper.session!!.origin), w.server.instance.now)
        assertFalse(a.policyWipe.owed(a.keeper.session!!.origin, a.keeper.session!!.userId), "the bed: nothing is owed")
    }

    /** The server answers; three syncs, a lock, an unlock and a sync: [n] reached the server exactly once. */
    private suspend fun sentOnce(w: World, n: String) {
        val a = w.app
        w.server.down = false
        val from = w.server.pushedAt.size
        repeat(3) { assertEquals(ActionResult.Ok, a.content!!.refresh()) }
        a.lock()
        assertEquals(0, a.waitingInMemory(), "nothing is kept at the lock after the send")
        unlock(a)
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        val sent = w.server.pushedAt.drop(from)
        assertEquals(listOf(w.home to n), sent.filter { it.second == n }, "sent once: $sent")
        assertTrue(n in w.server.items, "the change reaches the server")
        assertEquals(0, a.vault!!.queued().pending.size)
        assertEquals(0, a.waitingInMemory())
    }

    /**
     * A change kept at a lock; the server's rules then forbid a copy, so the wipe is owed; the copy cannot be opened while
     * its stop mark reads. The unlock composes in memory, halted, and takes nothing: the change stays kept.
     */
    @Test fun aChangeKeptAtALockOutlivesAnOpeningOwingAWipeOverACopyThatCannotBeOpenedAndIsSentOnce() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaitsInMemory(w) { keep = false }
        a.lock()
        assertEquals(1, a.waitingInMemory(), "the bed: the lock keeps it")
        keep = true
        wipeOwed(w)
        w.files.broken = EngineVault.cacheName(a, w.home, a.keeper.session!!.userId)
        unlock(a)
        val v = assertNotNull(a.vault?.takeIf { !it.closed }, "the owed opening opened")
        assertFalse(v.keptAtRest, "the bed: the owed opening is in memory")
        assertEquals(1, a.waitingInMemory(), "the change still waits after the owed opening")
        a.lock()
        assertEquals(1, a.waitingInMemory(), "the change is still kept after the lock of the owed opening")
        w.files.broken = null
        ruleLifted(w)
        unlock(a)
        assertEquals(listOf(n), a.vault!!.queued().pending.map { it.itemId }, "the next opening takes it")
        sentOnce(w, n)
    }

    @Test fun aChangeKeptAtALockOutlivesAnOwedOpeningAndAFailedOneAndIsSentOnce() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaitsInMemory(w) { keep = false }
        a.lock()
        keep = true
        wipeOwed(w)
        w.files.broken = EngineVault.cacheName(a, w.home, a.keeper.session!!.userId)
        unlock(a)
        assertEquals(1, a.waitingInMemory(), "the change still waits after the owed opening")
        a.lock()
        // The rule lifted while the copy still cannot be opened: the next opening is at rest over it and throws.
        ruleLifted(w)
        assertTrue(runCatching { a.unlock(a.snapshot.locked!!, strong) }.let { it.isFailure || it.getOrNull() != VaultUnlockResult.DONE }, "the bed: this opening fails")
        assertEquals(null, a.vault?.takeIf { !it.closed }, "the failed opening opened nothing")
        assertEquals(1, a.waitingInMemory(), "still kept after the failed opening")
        w.files.broken = null
        if (a.snapshot.phase == AppPhase.UNLOCKED) a.lock()
        unlock(a)
        assertEquals(listOf(n), a.vault!!.queued().pending.map { it.itemId }, "the good opening takes it")
        sentOnce(w, n)
    }

    @Test fun nothingWaitingLockedAndUnlockedKeepsAndSendsNothing() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        open(a)
        a.lock()
        unlock(a)
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        keep = false
        a.atRestConsentChanged()
        assertFalse(a.vault!!.keptAtRest, "the bed: composed again in memory")
        a.lock()
        assertEquals(0, a.waitingInMemory(), "nothing is kept")
        val from = w.server.pushedAt.size
        unlock(a)
        assertEquals(0, a.vault!!.queued().pending.size)
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(from, w.server.pushedAt.size, "nothing is sent")
    }

    @Test fun anOrdinaryLockAndUnlockWithOneChangeSendsItOnce() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaitsInMemory(w) { keep = false }
        a.lock()
        assertEquals(1, a.waitingInMemory(), "the lock keeps it")
        unlock(a)
        assertEquals(listOf(n), a.vault!!.queued().pending.map { it.itemId }, "the unlock takes it once")
        assertEquals(1, a.waitingInMemory())
        sentOnce(w, n)
    }

    @Test fun theSignOutCountWithAChangeKeptAndNoVaultOpenIsNeverZero() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaitsInMemory(w) { keep = false }
        a.lock()
        val count = assertNotNull(a.signOutCheck(), "a sign-out check").unsentChanges
        assertTrue(count == null || count >= 1, "the sign-out counts the kept change or cannot tell: $count")
        unlock(a)
        sentOnce(w, n)
    }
}
