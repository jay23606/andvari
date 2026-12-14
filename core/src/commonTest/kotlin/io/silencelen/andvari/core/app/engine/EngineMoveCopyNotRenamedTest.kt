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
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.CardStatus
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Following a server to its new address (design §4.4) where the copy at rest cannot be renamed to the new address's
 * name (the name is taken, or the platform refuses the rename): the changes waiting in the old copy are not left
 * behind. They go to the new address, as a copy in memory carries its queue, and reach the server exactly once; the old
 * copy is never deleted on the move's road while it holds them; where it cannot be read, the follow is refused and
 * nothing moves; and a sign-out after the move counts them or says it cannot tell.
 *
 * Real: the app's engines over a stand-in server that serves one personal vault, reached at both addresses.
 */
class EngineMoveCopyNotRenamedTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val moved = "https://moved.example"

    /** The platform keeps a copy at rest (read at every opening, by every start of the app over the same files). */
    private var atRest = true

    /** Durable cache files by name; the rename refuses while [refuse], and never goes over a file that is there. */
    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        var refuse = false

        /** A file that cannot be read: an opening over it throws, and its mark cannot be read. */
        var unreadable: String? = null

        /** Every file name a deletion was asked for. */
        val deleted = ArrayList<String>()

        override fun stopMarked(fileName: String, userId: String): Boolean? =
            if (fileName == unreadable) null else super.stopMarked(fileName, userId)

        /** The file [limited] opens only [opensLeft] times more, then throws (null: no limit). */
        var limited: String? = null
        var opensLeft = 0

        override fun open(fileName: String, userId: String): VaultCache {
            if (fileName == unreadable) throw IllegalStateException("bed")
            if (fileName == limited) {
                if (opensLeft <= 0) throw IllegalStateException("bed")
                opensLeft--
            }
            return caches.getOrPut(fileName) {
                object : VaultCache by InMemoryVaultCache() {
                    override val durable = true
                }
            }
        }

        override fun delete(fileName: String): Boolean {
            deleted += fileName
            caches.remove(fileName)
            return true
        }

        override fun rename(from: String, to: String): Boolean {
            val cache = caches[from] ?: return true
            if (refuse || to in caches) return false
            caches[to] = cache
            caches.remove(from)
            return true
        }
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

        /** While true, a mutation id the server took already is answered as taken again and changes nothing. */
        var byMutationId = false

        /** The mutation id and item id of every row a push carried, a repeated one included. */
        val received = ArrayList<Pair<String, String>>()

        /** While true, the next push is applied and its answer is lost on the way back. */
        var loseAnswer = false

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
                            val again = received.any { it.first == m.mutationId }
                            received += m.mutationId to m.itemId
                            if (byMutationId && again) return@map MutationResult(m.mutationId, "applied", newItemRev = items[m.itemId]?.rev)
                            val r = rev++
                            val body = m.item
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                                body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                            pushedAt += at to m.itemId
                            MutationResult(m.mutationId, "applied", newItemRev = r)
                        }
                        if (loseAnswer) {
                            loseAnswer = false
                            return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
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

    private class World(
        val server: Server,
        val app: EngineAppApi,
        val home: String,
        val files: Files,
        val dev1: MemoryDeviceState,
        val dev2: MemoryDeviceState,
    )

    /** A computer on a server reached at its first address and at [moved]; its copy is a file. */
    private fun world(): World = build(Server(FakeInstance(crypto)), Files(), MemoryDeviceState(), MemoryDeviceState())

    /** The app stops and starts again over the same files and device state: what it kept in memory is gone. */
    private fun restart(w: World): World {
        w.app.close()
        return build(w.server, w.files, w.dev1, w.dev2)
    }

    private fun build(server: Server, files: Files, dev1: MemoryDeviceState, dev2: MemoryDeviceState): World {
        var self: EngineAppApi? = null
        val caller = { self?.keeper?.session?.userId }
        val home = server.instance.origin
        val transport = BearerTransport(mapOf(home to server.client(home, caller), moved to server.client(moved, caller)))
        val app = EngineAppApi(
            AppEngine(AppPlatform.WINDOWS, "Device", transport, dev1, dev2, crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { atRest }),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return World(server, app, home, files, dev1, dev2)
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
     * Signed up, the copy a file from the second opening on; one item saved; then, out of reach, [waiting] new items
     * wait in the file. Returns their ids in order; the server stays out of reach.
     */
    private suspend fun changesWait(w: World, waiting: Int): List<String> {
        val a = w.app
        open(a)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(a.vault!!.keptAtRest, "the bed: the copy is a file")
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        w.server.down = true
        for (i in 1..waiting) a.content!!.saveLogin(null, login("n$i"), null)
        val ids = a.vault!!.queued().pending.map { it.itemId }
        assertEquals(waiting, ids.size, "the bed: the changes wait in the file")
        return ids
    }

    private fun userOf(w: World): String = w.app.keeper.session!!.userId

    private fun oldName(w: World): String = EngineVault.cacheName(w.app, w.home, userOf(w))

    private fun newName(w: World): String = EngineVault.cacheName(w.app, moved, userOf(w))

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

    /**
     * The server answers again; syncs, a lock and an unlock: every one of [ids] reached the new address exactly once,
     * nothing went to the old address, and nothing waits any more.
     */
    private suspend fun eachSentOnceAtTheNewAddress(w: World, ids: List<String>) {
        val a = w.app
        w.server.down = false
        val from = w.server.pushedAt.size
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        val sent = w.server.pushedAt.drop(from)
        for (n in ids) {
            assertEquals(listOf(moved to n), sent.filter { it.second == n }, "sent once, at the new address: $sent")
            assertTrue(n in w.server.items, "the change reaches the server")
        }
        assertTrue(sent.none { it.first == w.home }, "nothing goes to the old address: $sent")
        assertEquals(0, a.vault!!.queued().pending.size, "nothing waits any more")
        assertEquals(0, a.waitingInMemory())
        assertEquals(0, assertNotNull(a.signOutCheck()).unsentChanges, "nothing is counted any more")
    }

    @Test fun aChangeInACopyAtRestThatCannotBeRenamedReachesTheNewAddressOnce() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(moved, a.keeper.session!!.origin)
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertTrue(v.keptAtRest, "still a file")
        assertEquals(ids, v.queued().pending.map { it.itemId }, "the change waits at the new address")
        assertTrue(old in w.files.caches, "the old copy is not deleted by the move")
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted: ${w.files.deleted}")
        eachSentOnceAtTheNewAddress(w, ids)
    }

    @Test fun aChangeInACopyAtRestThatCannotBeRenamedFollowedWhileLockedReachesTheNewAddressOnce() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        a.lock()
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        assertTrue(old in w.files.caches, "the old copy is not deleted by the move")
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertEquals(ids, v.queued().pending.map { it.itemId }, "the unlock at the new address takes the change")
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted: ${w.files.deleted}")
        eachSentOnceAtTheNewAddress(w, ids)
    }

    @Test fun aMoveWhoseCopyCannotBeRenamedNorReadIsRefusedAndTheChangeStaysInTheOldCopy() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        val user = userOf(w)
        a.lock()
        w.files.refuse = true
        w.files.unreadable = old
        assertEquals(MoveResult.FAILED, a.instance.followMove(serverMoves(w)))
        assertEquals(w.home, a.keeper.session!!.origin, "the session stays where it was")
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted: ${w.files.deleted}")
        w.files.unreadable = null
        assertEquals(ids, assertNotNull(w.files.caches[old]).pending().map { it.itemId }, "the change is still in the old copy")
        assertFalse(EngineVault.cacheName(a, moved, user) in w.files.caches, "nothing was made at the new address")
    }

    @Test fun aTakenNameHeldByTheSameAccountsCopyWithItsOwnChangeSendsBothChangesOnce() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 2)
        val old = oldName(w)
        val user = userOf(w)
        a.lock()
        // The second change waits in a copy of the same account at the new address: the new name is taken.
        val oldCache = assertNotNull(w.files.caches[old])
        val theirs = oldCache.pending().single { it.itemId == ids[1] }
        val newCache = w.files.open(newName(w), user)
        newCache.enqueue(theirs)
        oldCache.dequeue(theirs.mutationId)
        assertEquals(listOf(ids[0]), oldCache.pending().map { it.itemId }, "the bed: one change in each copy")
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertTrue(old in w.files.caches && newName(w) in w.files.caches, "neither copy is deleted by the move")
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted: ${w.files.deleted}")
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val v = assertNotNull(a.vault)
        assertEquals(moved, v.origin)
        assertEquals(ids.toSet(), v.queued().pending.map { it.itemId }.toSet(), "both changes wait at the new address")
        assertEquals(2, v.queued().pending.size)
        eachSentOnceAtTheNewAddress(w, ids)
    }

    @Test fun aSignOutAfterTheMoveCountsTheChangeOrCannotTellAndDeletesNothingWithoutTheYes() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        changesWait(w, 1)
        val old = oldName(w)
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        val check = assertNotNull(a.signOutCheck())
        assertTrue(check.unsentChanges == null || check.unsentChanges == 1, "counted or cannot tell: ${check.unsentChanges}")
        assertTrue(check.needsConfirmation)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOut())
        assertTrue(old in w.files.caches, "the old copy stays")
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted without the yes: ${w.files.deleted}")
    }

    @Test fun aSignOutWhileLockedAfterTheMoveCannotTellAndDeletesNothingWithoutTheYes() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        changesWait(w, 1)
        val old = oldName(w)
        a.lock()
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        val check = assertNotNull(a.signOutCheck())
        assertTrue(check.unsentChanges == null || check.unsentChanges == 1, "counted or cannot tell: ${check.unsentChanges}")
        assertTrue(check.needsConfirmation)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOut())
        assertTrue(old in w.files.caches, "the old copy stays")
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted without the yes: ${w.files.deleted}")
    }

    @Test fun aCopyThatIsRenamedMovesAsBefore() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertFalse(old in w.files.caches, "the file went to the new name")
        assertTrue(newName(w) in w.files.caches)
        assertEquals(ids, a.vault!!.queued().pending.map { it.itemId })
        eachSentOnceAtTheNewAddress(w, ids)
    }

    @Test fun nothingWaitingAndARefusedRenameCompletesTheFollowAndCountsNothing() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        open(a)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        assertEquals(0, a.vault!!.queued().pending.size, "the bed: nothing waits")
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(moved, a.vault!!.origin)
        assertEquals(0, a.vault!!.queued().pending.size)
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(0, a.waitingInMemory())
        val check = assertNotNull(a.signOutCheck())
        assertEquals(0, check.unsentChanges, "no stray copy is counted as unsent")
        assertFalse(check.needsConfirmation)
    }

    @Test fun aStoppedCopyThatCannotBeRenamedSendsNothingAndStaysWithItsChange() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        a.lock()
        assertNotNull(w.files.caches[old]).setClientState(ItemStore.RESTORED_STOP, "1")
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        w.server.down = false
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertTrue(w.server.pushedAt.none { it.second == ids[0] }, "a stopped copy's change is not sent: ${w.server.pushedAt}")
        assertEquals(ids, assertNotNull(w.files.caches[old]).pending().map { it.itemId }, "the change stays in the old copy")
        val check = assertNotNull(a.signOutCheck())
        assertNull(check.unsentChanges, "the copy left behind cannot be counted here")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOut())
        assertTrue(old in w.files.caches, "the old copy stays")
    }

    /** The copy left behind at [old] holds nothing to send any more. */
    private fun oldCopyEmpty(w: World, old: String) {
        val cache = assertNotNull(w.files.caches[old], "the old copy is not deleted")
        assertEquals(emptyList(), cache.pending().map { it.itemId }, "the old copy holds no change any more")
        assertEquals(emptyList(), cache.stagedDenied().map { it.itemId })
    }

    @Test fun aLockedFollowThenARestartBeforeTheUnlockSendsTheChangeOnce() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        a.lock()
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        val w2 = restart(w)
        val b = w2.app
        assertEquals(AppPhase.LOCKED, b.snapshot.phase)
        assertEquals(moved, b.keeper.session!!.origin)
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ids, b.vault!!.queued().pending.map { it.itemId }, "the unlock after the restart takes the change")
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted: ${w.files.deleted}")
        eachSentOnceAtTheNewAddress(w2, ids)
        oldCopyEmpty(w2, old)
    }

    @Test fun anUnlockedFollowThenARestartBeforeTheFirstSyncSendsTheChangeOnce() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(moved, a.vault!!.origin)
        val w2 = restart(w)
        val b = w2.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ids, b.vault!!.queued().pending.map { it.itemId }, "the change waits at the new address once")
        eachSentOnceAtTheNewAddress(w2, ids)
        oldCopyEmpty(w2, old)
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted: ${w.files.deleted}")
    }

    @Test fun twoRestartsBeforeTheUnlockStillSendTheChangeOnce() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        a.lock()
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        val w3 = restart(restart(w))
        val b = w3.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ids, b.vault!!.queued().pending.map { it.itemId })
        eachSentOnceAtTheNewAddress(w3, ids)
        oldCopyEmpty(w3, old)
    }

    @Test fun anOldCopyUnreadableAfterTheMoveStaysMarkedAndIsSentOnceWhenReadable() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        a.lock()
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        w.files.unreadable = old
        val w2 = restart(w)
        val b = w2.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        w.server.down = false
        assertEquals(ActionResult.Ok, b.content!!.refresh())
        assertEquals(ActionResult.Ok, b.content!!.refresh())
        assertTrue(w.server.pushedAt.none { it.second == ids[0] }, "nothing is sent from an unreadable copy: ${w.server.pushedAt}")
        val check = assertNotNull(b.signOutCheck())
        assertNull(check.unsentChanges, "the copy left behind cannot be counted")
        assertTrue(check.needsConfirmation)
        assertTrue(w.files.deleted.isEmpty(), "nothing is deleted: ${w.files.deleted}")
        assertEquals(ids, assertNotNull(w.files.caches[old]).pending().map { it.itemId }, "the change stays in the old copy")
        // The copy can be read again: the next opening carries it, once.
        w.files.unreadable = null
        w.server.down = true
        b.lock()
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        eachSentOnceAtTheNewAddress(w2, ids)
        oldCopyEmpty(w2, old)
        assertEquals(listOf(moved to ids[0]), w.server.pushedAt.filter { it.second == ids[0] }, "sent once in all")
    }

    @Test fun anOldCopyThatCannotBeEmptiedAfterTheOpeningTookItsChangeSendsItOnce() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val ids = changesWait(w, 1)
        val old = oldName(w)
        a.lock()
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        // The opening reads the old copy, and then it cannot be opened again to take the rows out of it.
        w.files.limited = old
        w.files.opensLeft = 1
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(ids, a.vault!!.queued().pending.map { it.itemId })
        assertEquals(ids, assertNotNull(w.files.caches[old]).pending().map { it.itemId }, "the bed: the old copy still holds it")
        assertNull(assertNotNull(a.signOutCheck()).unsentChanges, "the copy left behind cannot be counted yet")
        w.server.down = false
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(listOf(moved to ids[0]), w.server.pushedAt.filter { it.second == ids[0] })
        // A restart, an opening while the old copy still cannot be opened, then one where it can: nothing goes twice.
        val w2 = restart(w)
        val b = w2.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, b.content!!.refresh())
        w.files.limited = null
        b.lock()
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, b.content!!.refresh())
        b.lock()
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, b.content!!.refresh())
        assertEquals(listOf(moved to ids[0]), w.server.pushedAt.filter { it.second == ids[0] }, "sent once")
        oldCopyEmpty(w2, old)
        assertEquals(0, assertNotNull(b.signOutCheck()).unsentChanges, "the count is a number again")
    }

    @Test fun aLockedFollowWithNothingWaitingThenARestartCountsNothing() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        changesWait(w, 0)
        a.lock()
        w.files.refuse = true
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        val w2 = restart(w)
        val b = w2.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        w.server.down = false
        assertEquals(ActionResult.Ok, b.content!!.refresh())
        val check = assertNotNull(b.signOutCheck())
        assertEquals(0, check.unsentChanges)
        assertFalse(check.needsConfirmation)
    }

    /** The device's mark of the copy left at the first address, or null where there is none. */
    private fun markOf(w: World): String? = w.app.engine.state.get("ovh.moveLeft|${w.home}|${userOf(w)}")

    /**
     * One change waits in the file; locked, the platform no longer keeps a copy at rest and the rename is refused; the
     * follow, then the unlock: the copy at the new address is in memory and takes the change. Returns its item id.
     */
    private suspend fun intoMemoryAtTheNewAddress(w: World): List<String> {
        val a = w.app
        val ids = changesWait(w, 1)
        a.lock()
        w.files.refuse = true
        atRest = false
        assertEquals(MoveResult.DONE, a.instance.followMove(serverMoves(w)))
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "the bed: the copy at the new address is in memory")
        assertEquals(ids, a.vault!!.queued().pending.map { it.itemId }, "the opening takes the change")
        return ids
    }

    @Test fun aCopyInMemoryAtTheNewAddressThenARestartBeforeTheSendSendsTheChangeOnce() = runBlocking<Unit> {
        val w = world()
        val ids = intoMemoryAtTheNewAddress(w)
        val old = oldName(w)
        assertEquals(ids, assertNotNull(w.files.caches[old]).pending().map { it.itemId }, "the old copy keeps it until it is sent")
        val w2 = restart(w)
        val b = w2.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ids, b.vault!!.queued().pending.map { it.itemId }, "the opening after the restart takes the change again")
        assertNull(assertNotNull(b.signOutCheck()).unsentChanges, "not sent yet: the count cannot tell")
        eachSentOnceAtTheNewAddress(w2, ids)
        oldCopyEmpty(w2, old)
        assertNull(markOf(w2), "the mark is cleared")
        assertFalse(old in w.files.deleted, "the old copy is not deleted: ${w.files.deleted}")
    }

    @Test fun aCopyInMemoryAtTheNewAddressThatSendsBeforeAnyRestartEmptiesTheOldCopy() = runBlocking<Unit> {
        val w = world()
        val ids = intoMemoryAtTheNewAddress(w)
        val old = oldName(w)
        eachSentOnceAtTheNewAddress(w, ids)
        oldCopyEmpty(w, old)
        assertNull(markOf(w), "the mark is cleared")
        // A restart afterwards sends nothing again.
        val w2 = restart(w)
        val b = w2.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(emptyList(), b.vault!!.queued().pending.map { it.itemId })
        assertEquals(ActionResult.Ok, b.content!!.refresh())
        assertEquals(listOf(moved to ids[0]), w.server.pushedAt.filter { it.second == ids[0] }, "sent once in all")
        assertEquals(0, assertNotNull(b.signOutCheck()).unsentChanges)
    }

    @Test fun aCopyInMemoryAtTheNewAddressAcrossTwoRestartsAndAFailedSendSendsTheChangeOnce() = runBlocking<Unit> {
        val w = world()
        val ids = intoMemoryAtTheNewAddress(w)
        val old = oldName(w)
        val w2 = restart(w)
        val b = w2.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ids, b.vault!!.queued().pending.map { it.itemId })
        // The send fails (no answer); a lock and an unlock take nothing twice into the queue.
        b.content!!.refresh()
        b.lock()
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(ids, b.vault!!.queued().pending.map { it.itemId }, "held once in the queue")
        val w3 = restart(w2)
        val c = w3.app
        assertEquals(VaultUnlockResult.DONE, c.unlock(c.snapshot.locked!!, strong))
        assertEquals(ids, c.vault!!.queued().pending.map { it.itemId })
        eachSentOnceAtTheNewAddress(w3, ids)
        assertEquals(listOf(moved to ids[0]), w.server.pushedAt.filter { it.second == ids[0] }, "sent once in all")
        oldCopyEmpty(w3, old)
        assertNull(markOf(w3), "the mark is cleared")
    }

    @Test fun aSendWhoseAnswerIsLostIsTakenAgainByItsIdAndIsOneChangeOnTheServer() = runBlocking<Unit> {
        val w = world()
        w.server.byMutationId = true
        val ids = intoMemoryAtTheNewAddress(w)
        val old = oldName(w)
        val rows = assertNotNull(w.files.caches[old]).pending().map { it.mutationId }
        // The server takes the row and its answer is lost: the device does not learn it, then the app stops.
        w.server.down = false
        w.server.loseAnswer = true
        w.app.content!!.refresh()
        assertEquals(listOf(moved to ids[0]), w.server.pushedAt.filter { it.second == ids[0] }, "the bed: the server took it")
        assertEquals(rows, assertNotNull(w.files.caches[old]).pending().map { it.mutationId }, "the old copy still holds it")
        w.server.down = true
        val w2 = restart(w)
        val b = w2.app
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        assertEquals(rows, b.vault!!.queued().pending.map { it.mutationId }, "taken again, by the same id")
        w.server.down = false
        assertEquals(ActionResult.Ok, b.content!!.refresh())
        assertEquals(listOf(moved to ids[0]), w.server.pushedAt.filter { it.second == ids[0] }, "one change on the server")
        assertEquals(rows, w.server.received.filter { it.second == ids[0] }.map { it.first }.distinct(), "always the same id")
        oldCopyEmpty(w2, old)
        assertNull(markOf(w2), "the mark is cleared")
        assertEquals(0, assertNotNull(b.signOutCheck()).unsentChanges, "the count is a number again")
    }
}
