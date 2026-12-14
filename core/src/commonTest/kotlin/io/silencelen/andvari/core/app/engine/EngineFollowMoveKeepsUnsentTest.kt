package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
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
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.NamespaceMover
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Following a server to its new address (design §4.4) never drops changes the server has not taken yet. A copy kept at
 * rest carries its queue in its file; a copy held in memory only carries its queue with the move: from the open vault
 * into the vault opened at the new address, and from what a lock kept to the next opening at the new address. Only for
 * the same account at the address that moved.
 *
 * Real: the app's engines over a stand-in server that serves one personal vault, reached at both addresses.
 */
class EngineFollowMoveKeepsUnsentTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val moved = "https://moved.example"

    /** Durable cache files by name, renamed as a platform renames them. */
    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()

        /** A file that says it stopped and then cannot be opened: an opening over it throws. */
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
        /** A platform that renames: never over a file that is there. */
        override fun rename(from: String, to: String): Boolean {
            val cache = caches[from] ?: return true
            if (to in caches) return false
            caches[to] = cache
            caches.remove(from)
            return true
        }
    }

    /** The platform's namespace move: fails until [works]. */
    private class Mover : NamespaceMover {
        var works = true
        override fun onMoved(from: String, to: String): Boolean = works
    }

    /** The vault routes over [instance], answered at both of its addresses; every applied push is recorded with its address. */
    private class Server(val instance: FakeInstance) {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        /** While true, a sync and a push get no answer. */
        var down = false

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

    /** A computer on a server reached at its first address and at [moved]; its copy is a file while [keep] says so. */
    private fun world(keep: () -> Boolean, mover: NamespaceMover? = null): World {
        val server = Server(FakeInstance(crypto))
        var self: EngineAppApi? = null
        val caller = { self?.keeper?.session?.userId }
        val home = server.instance.origin
        val transport = BearerTransport(mapOf(home to server.client(home, caller), moved to server.client(moved, caller)))
        val files = Files()
        val app = EngineAppApi(
            AppEngine(AppPlatform.WINDOWS, "Device", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = keep, namespaceMover = mover),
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

    /**
     * Signed up, the copy a file from the second opening on; one item saved; then, out of reach, a new item waits. With
     * [inMemory], the platform's consent to a copy at rest is then switched off: the copy is composed again in memory and
     * the change waits there. Returns the waiting item's id; the server stays out of reach.
     */
    private suspend fun oneChangeWaits(w: World, inMemory: Boolean, keepOff: () -> Unit): String {
        val a = w.app
        open(a)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(a.vault!!.keptAtRest, "the bed: the copy is a file")
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        w.server.down = true
        a.content!!.saveLogin(null, login("n"), null)
        val n = a.vault!!.queued().pending.single().itemId
        if (inMemory) {
            keepOff()
            a.atRestConsentChanged()
            assertFalse(a.vault!!.keptAtRest, "the bed: composed again in memory")
            assertEquals(1, a.waitingInMemory(), "the bed: the change waits in memory")
        }
        return n
    }

    /** The server's operator signs the next card, naming [moved]: the app's check finds the move and shows its card. */
    private suspend fun serverMoves(w: World): InstanceCardState.Moved {
        val s = w.server.instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), moved, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        assertIs<CardStatus.Moved>((w.app.instance as EngineInstance).refresh())
        return assertIs(w.app.snapshot.instance!!.card)
    }

    /** The server answers again; the next sync sends [n] to the new address, and nothing waits any more. */
    private suspend fun sentAtTheNewAddress(w: World, n: String) {
        val a = w.app
        w.server.down = false
        val from = w.server.pushedAt.size
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        val sent = w.server.pushedAt.drop(from)
        assertTrue((moved to n) in sent, "the change is sent to the new address: $sent")
        assertTrue(sent.none { it.first == w.home }, "nothing goes to the old address: $sent")
        assertTrue(n in w.server.items, "the change reaches the server")
        assertEquals(0, a.vault!!.queued().pending.size, "nothing waits any more")
        assertEquals(0, a.waitingInMemory())
    }

    /** [sentAtTheNewAddress], then two more syncs, a lock and an unlock: [n] reached the new address exactly once. */
    private suspend fun sentOnceAtTheNewAddress(w: World, n: String) {
        val a = w.app
        val from = w.server.pushedAt.size
        sentAtTheNewAddress(w, n)
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        a.lock()
        assertEquals(0, a.waitingInMemory(), "nothing is kept at the lock after the send")
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        val sent = w.server.pushedAt.drop(from)
        assertEquals(listOf(moved to n), sent.filter { it.second == n }, "sent once, at the new address: $sent")
        assertEquals(0, a.vault!!.queued().pending.size)
        assertEquals(0, a.waitingInMemory())
    }

    @Test fun aChangeWaitingInAnOpenCopyHeldInMemoryGoesWithTheMoveAndIsSentToTheNewAddress() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaits(w, inMemory = true) { keep = false }
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(moved, a.keeper.session!!.origin)
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertFalse(v.keptAtRest, "still in memory")
        assertEquals(listOf(n), v.queued().pending.map { it.itemId }, "the change still waits in the vault at the new address")
        assertEquals(1, a.waitingInMemory())
        sentOnceAtTheNewAddress(w, n)
    }

    @Test fun aChangeALockKeptOfACopyInMemoryGoesWithAMoveFollowedWhileLockedAndIsSentAfterTheUnlock() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaits(w, inMemory = true) { keep = false }
        a.lock()
        assertEquals(1, a.waitingInMemory(), "the lock keeps it")
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(moved, a.keeper.session!!.origin)
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertEquals(listOf(n), v.queued().pending.map { it.itemId }, "the unlock at the new address takes the kept change")
        sentOnceAtTheNewAddress(w, n)
    }

    @Test fun aChangeWaitingInMemoryWhenTheMoveEndsUnfinishedIsSentAfterTheMoveIsFinishedAndTheUnlock() = runBlocking<Unit> {
        var keep = true
        val mover = Mover()
        val w = world({ keep }, mover)
        val a = w.app
        val n = oneChangeWaits(w, inMemory = true) { keep = false }
        mover.works = false
        assertEquals(MoveResult.NOT_FINISHED, a.instance.followMove(serverMoves(w)))
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        assertEquals(1, a.waitingInMemory(), "the held move keeps the change")
        mover.works = true
        val unfinished = assertNotNull(a.snapshot.instance!!.unfinishedMove)
        assertEquals(MoveResult.DONE, a.instance.finishMove(unfinished))
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertEquals(listOf(n), v.queued().pending.map { it.itemId }, "the unlock at the new address takes the kept change")
        sentOnceAtTheNewAddress(w, n)
    }

    @Test fun aChangeWaitingInACopyKeptAtRestGoesWithTheMoveAndIsSentToTheNewAddress() = runBlocking<Unit> {
        val w = world({ true })
        val a = w.app
        val n = oneChangeWaits(w, inMemory = false) {}
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertTrue(v.keptAtRest, "still a file")
        assertEquals(listOf(n), v.queued().pending.map { it.itemId }, "the change still waits in the file at the new address")
        sentAtTheNewAddress(w, n)
    }

    @Test fun theSignOutsCountAfterTheMoveIncludesTheCarriedChange() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaits(w, inMemory = true) { keep = false }
        assertEquals(1, assertNotNull(a.signOutCheck()).unsentChanges, "the bed: counted before the move")
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(1, assertNotNull(a.signOutCheck()).unsentChanges, "counted after the move")
        assertEquals(1, a.waitingInMemory())
        sentAtTheNewAddress(w, n)
    }

    @Test fun aChangeTakenFromMemoryOutlivesAnOpeningAtTheNewAddressThatThrowsAndIsSentAtTheNextOpening() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaits(w, inMemory = true) { keep = false }
        val card = serverMoves(w)
        w.files.broken = EngineVault.cacheName(a, moved, a.keeper.session!!.userId)
        val r = runCatching { a.instance.followMove(card) }
        assertTrue(r.isFailure, "the opening at the new address throws, and the move says it: $r")
        assertEquals(moved, a.keeper.session!!.origin)
        assertEquals(null, a.vault?.takeIf { !it.closed }, "no vault opened at the new address")
        assertEquals(1, a.waitingInMemory(), "the change still waits after the failed opening")
        w.files.broken = null
        a.lock()
        assertEquals(1, a.waitingInMemory(), "the lock keeps it")
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertEquals(listOf(n), v.queued().pending.map { it.itemId }, "the next opening at the new address takes the change")
        sentOnceAtTheNewAddress(w, n)
    }

    @Test fun aChangeTakenFromMemoryGoesIntoACopyAtRestOpenedAtTheNewAddressAndIsSent() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaits(w, inMemory = true) { keep = false }
        keep = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertTrue(v.keptAtRest, "the bed: the copy at the new address is a file")
        assertEquals(listOf(n), v.queued().pending.map { it.itemId }, "the change waits in the file at the new address")
        sentOnceAtTheNewAddress(w, n)
    }

    @Test fun aMoveWithNothingWaitingKeepsNothingAcrossALock() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        open(a)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        keep = false
        a.atRestConsentChanged()
        assertFalse(a.vault!!.keptAtRest, "the bed: composed again in memory")
        assertEquals(0, a.waitingInMemory(), "the bed: nothing waits")
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(moved, a.vault!!.origin)
        assertEquals(0, a.waitingInMemory())
        a.lock()
        assertEquals(0, a.waitingInMemory(), "nothing is kept across the lock")
        val from = w.server.pushedAt.size
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(0, a.vault!!.queued().pending.size)
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(from, w.server.pushedAt.size, "nothing is sent")
    }

    @Test fun aLockRightAfterTheMoveThenAnUnlockSendsTheChangeOnce() = runBlocking<Unit> {
        var keep = true
        val w = world({ keep })
        val a = w.app
        val n = oneChangeWaits(w, inMemory = true) { keep = false }
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        a.lock()
        assertEquals(1, a.waitingInMemory(), "the lock keeps the carried change, once")
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertEquals(listOf(n), v.queued().pending.map { it.itemId }, "the unlock takes it once")
        assertEquals(1, a.waitingInMemory())
        sentOnceAtTheNewAddress(w, n)
    }
}
