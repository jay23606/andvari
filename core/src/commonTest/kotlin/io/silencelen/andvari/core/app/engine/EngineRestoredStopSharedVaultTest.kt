package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.StoppedCopyRule
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.crypto.Bytes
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
import io.silencelen.andvari.core.model.wire.SelfWrapPut
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncLogHead
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.VaultMemberSummary
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.trust.TrustGrammar
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The shared vaults' asks that are answered before any request is tried (an incoming vault's accept and decline, and the
 * signed acts on a vault), over a copy that stopped. Bob shares "Family" with Alice; while the invitation shows, Alice's
 * copy at rest stops. At a jump of the server's change counter each ask answers the result's SERVER_STOPPED member, whose
 * sentence says it can be done after signing out and in; at a fork it answers as before (signing in again does not help
 * there). Nothing is sent, nothing is deleted, and the invitation stays.
 */
class EngineRestoredStopSharedVaultTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val jump = 1_000_000_000L

    private inner class Server(val instance: FakeInstance) {
        val logs = LinkedHashMap<String, MutableList<String>>()
        val meta = HashMap<String, String>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L
        var lastJumpRev: Long? = null
        val removedFor = HashMap<String, MutableList<String>>()
        val seen = ArrayList<Pair<String?, WireRoute>>()

        /** Run once at the next request of the user it names, before the request is answered. */
        var atNextRequestOf: Pair<String, () -> Unit>? = null

        private fun saw(user: String?, route: WireRoute) {
            seen += user to route
            val (who, then) = atNextRequestOf ?: return
            if (who != user) return
            atNextRequestOf = null
            then()
        }

        private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

        fun client(caller: () -> String?): WireClient = object : WireClient {
            override val origin: String = instance.origin
            override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                saw(caller(), route)
                return instance.callBytes(route, pathParams, query, body, authenticated, decode)
            }

            override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> {
                saw(caller(), route)
                return instance.fetchBytes(route, pathParams, query, authenticated)
            }

            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                val user = caller()
                saw(user, route)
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
                        val removed = removedFor.remove(user).orEmpty()
                        ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, mine, served, removed, emptyList(), 0, 0, lastJumpRev = lastJumpRev)))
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
                                is LogEntry.Genesis -> grants[vaultId to user!!] = SyncGrant(vaultId, user, "owner", req.wrappedVk!!, rev)
                                is LogEntry.Add -> grants[vaultId to entry.member] = SyncGrant(vaultId, entry.member, entry.role.literal, "", rev, req.grant)
                                is LogEntry.Remove -> {
                                    grants.remove(vaultId to entry.member)
                                    removedFor.getOrPut(entry.member) { ArrayList() } += vaultId
                                }
                                else -> {}
                            }
                            req.metaBlob?.let { meta[vaultId] = it }
                        }
                        ok(WireJson.json.encodeToString(LogAppendResponse.serializer(), LogAppendResponse(rev++, LogHead(log.size - 1L, head(log), 0), null)))
                    }
                    WireRoute.VAULT_MEMBERS -> {
                        val vaultId = pathParams.getValue("vaultId")
                        val rows = grants.keys.filter { it.first == vaultId }.map { (_, u) ->
                            VaultMemberSummary(u, "$u@example.com", "", grants.getValue(vaultId to u).role, Bytes.toB64(ByteArray(32)), 0)
                        }
                        ok(WireJson.json.encodeToString(ListSerializer(VaultMemberSummary.serializer()), rows))
                    }
                    WireRoute.VAULT_SELF_WRAP -> {
                        val vaultId = pathParams.getValue("vaultId")
                        val w = WireJson.json.decodeFromString(SelfWrapPut.serializer(), bodyJson!!)
                        grants[vaultId to user!!] = grants.getValue(vaultId to user).copy(wrappedVk = w.wrappedVk)
                        ok("{\"rev\":${rev++}}")
                    }
                    WireRoute.VAULTS_DELETED -> ok("[]")
                    else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                }
            }
        }
    }

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        val deleted = ArrayList<String>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            deleted += fileName
            caches.remove(fileName)
            return true
        }
    }

    private fun appOn(server: Server, files: Files? = null, trust: MemoryDeviceState = MemoryDeviceState()): EngineAppApi {
        var self: EngineAppApi? = null
        val client = server.client { self?.keeper?.session?.userId }
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.instance.origin to client)), trust, MemoryDeviceState(), crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return app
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

    private fun EngineAppApi.me(): Triple<String, String, String> = keeper.established!!.let {
        Triple(it.userId, Bytes.toB64(it.account.identity.publicKey), Bytes.toB64(it.account.kemPublicKeyCopy()))
    }

    private suspend fun knows(a: EngineAppApi, server: Server, userId: String, key: String, ek: String, label: String): ContactRow {
        a.vault!!.store.update { doc ->
            doc.copy(contacts = doc.contacts + (userId to ContactRecord(userId, key, TrustGrammar.encodeName(label)!!, verifiedAt = server.instance.now, compared = true,
                madeOn = "44444444-4444-4444-8444-444444444444",
                kemKey = ek, pqSig = ContactRecord.PQ_SIG_NONE)))
        }
        assertEquals(PlainResult.DONE, a.contacts.openContacts())
        assertEquals(PlainResult.DONE, a.contacts.confirmOnThisDevice(a.snapshot.account!!.contacts!!.contacts.single { it.userId == userId }))
        return a.snapshot.account!!.contacts!!.contacts.single { it.userId == userId }.also { a.contacts.closeContacts() }
    }

    private fun EngineAppApi.family() = snapshot.account!!.vaults.singleOrNull { !it.deleted && it.name == "Family" }

    private fun EngineAppApi.invitation(vaultId: String) =
        snapshot.account!!.prompts.singleOrNull { it is AccountPrompt.IncomingVault && it.vaultId == vaultId } as AccountPrompt.IncomingVault?

    private fun EngineAppApi.named(name: String) = snapshot.account!!.vaults.singleOrNull { !it.deleted && it.name == name }

    /** [other] and [mine] are the vaults of a richer bed: a second invitation, and a vault Alice owns with Bob a member. */
    private class Course(
        val server: Server, val alice: EngineAppApi, val aliceId: String, val vaultId: String, val files: Files, val trust: MemoryDeviceState,
        val bobId: String = "", val other: String? = null, val mine: String? = null,
    )

    /** Bob shares "Family" with Alice, whose copy is a file; the invitation shows on her device. */
    private suspend fun withAnInvitation(): Course = bed(rich = false)

    /**
     * [withAnInvitation]; with [rich]: Alice accepts Family, Bob shares "Other" too (its invitation stays), and Alice
     * makes "Mine" and adds Bob to it, with its members screen open.
     */
    private suspend fun bed(rich: Boolean): Course {
        val server = Server(FakeInstance(crypto))
        val bob = appOn(server)
        open(bob, "bob@example.com")
        val files = Files()
        val trust = MemoryDeviceState()
        val alice = appOn(server, files, trust)
        open(alice, "alice@example.com")
        alice.lock()
        assertEquals(VaultUnlockResult.DONE, alice.unlock(alice.snapshot.locked!!, strong))
        assertTrue(alice.vault!!.keptAtRest, "the copy is a file")
        val (aliceId, aliceKey, aliceEk) = alice.me()
        val (bobId, bobKey, bobEk) = bob.me()
        val aliceRow = knows(bob, server, aliceId, aliceKey, aliceEk, "Alice")
        val bobRow = knows(alice, server, bobId, bobKey, bobEk, "Bob")
        suspend fun share(name: String): String {
            assertEquals(VaultActionResult.DONE, bob.vaults.createVault(name))
            val vaultId = assertNotNull(bob.named(name)).vaultId
            server.instance.now += 1000
            assertEquals(VaultActionResult.DONE, bob.vaults.openMembers(bob.named(name)!!))
            assertEquals(VaultActionResult.DONE, bob.vaults.addMember(bob.snapshot.account!!.members!!, aliceRow, MemberRole.READER))
            bob.vaults.closeMembers()
            return vaultId
        }
        val v = share("Family")
        alice.content!!.refresh()
        assertNotNull(alice.invitation(v), "the invitation shows before the stop")
        if (!rich) return Course(server, alice, aliceId, v, files, trust)
        assertEquals(VaultActionResult.DONE, alice.vaults.acceptIncoming(alice.invitation(v)!!))
        val other = share("Other")
        alice.content!!.refresh()
        assertNotNull(alice.invitation(other), "the second invitation shows")
        assertEquals(VaultActionResult.DONE, alice.vaults.createVault("Mine"))
        val mine = assertNotNull(alice.named("Mine")).vaultId
        server.instance.now += 1000
        assertEquals(VaultActionResult.DONE, alice.vaults.openMembers(alice.named("Mine")!!))
        assertEquals(VaultActionResult.DONE, alice.vaults.addMember(alice.snapshot.account!!.members!!, bobRow, MemberRole.READER))
        alice.content!!.refresh()
        assertNotNull(alice.named("Family"), "Family adopted")
        return Course(server, alice, aliceId, v, files, trust, bobId, other, mine)
    }

    /** The copy at rest meets a jump of the server's counter at a pull and stops. */
    private suspend fun stoppedAtAJump(): Course = withAnInvitation().atAJump()

    private suspend fun Course.atAJump(): Course = also { c ->
        c.server.rev += jump
        c.server.lastJumpRev = c.server.rev
        c.alice.content!!.refresh()
        assertEquals(CopyKey.RESTORED_STOPPED, c.alice.snapshot.account!!.restoredStop.firstOrNull()?.key, "the copy is stopped at the jump")
        assertTrue(c.alice.content!!.state.serverStopped)
        assertTrue(c.alice.vault!!.items.stoppedAtJump)
    }

    /** The server's card chain forks: the origin's pin is marked forked, and the open copy stops with no jump. */
    private suspend fun stoppedAtAFork(): Course = withAnInvitation().also { c ->
        val pins = PinStore(c.trust)
        assertTrue(pins.markForked(pins.get(c.server.instance.origin)!!))
        c.alice.content!!.refresh()
        assertTrue(c.alice.content!!.state.serverStopped, "the copy is stopped at the fork")
        assertEquals(emptyList(), c.alice.snapshot.account!!.restoredStop, "no jump")
        assertTrue(!c.alice.vault!!.items.stoppedAtJump)
    }

    private fun Course.sentByAlice() = server.seen.filter { it.first == aliceId }.map { it.second }

    private fun assertJumpAnswer(r: VaultActionResult, what: String = "") {
        assertEquals(VaultActionResult.SERVER_STOPPED, r, "$what: the result's own stopped member")
        assertEquals(Trouble.SERVER_STOPPED, r.trouble, what)
        assertEquals(CopyKey.RESTORED_NOT_ASKED, r.sentence, what)
    }

    private fun assertForkAnswer(r: VaultActionResult, what: String = "") {
        assertEquals(VaultActionResult.FAILED, r, "$what: a fork answers as before")
        assertNotEquals(Trouble.SERVER_STOPPED, r.trouble, what)
        assertNotEquals(CopyKey.RESTORED_NOT_ASKED, r.sentence, "$what: never the line that says to sign out and in")
    }

    @Test
    fun anAcceptOverACopyStoppedAtAJumpSaysTheStopsOwnLineAndKeepsTheInvitation() = runBlocking<Unit> {
        val c = stoppedAtAJump()
        val prompt = assertNotNull(c.alice.invitation(c.vaultId), "the invitation still shows over the stopped copy")
        c.server.seen.clear()
        // The offered vault shows as a row while it is offered; a refused accept leaves that row as it was.
        val rowBefore = c.alice.family()?.let { it.role to it.writable }
        assertJumpAnswer(c.alice.vaults.acceptIncoming(prompt))
        assertEquals(emptyList(), c.sentByAlice(), "nothing sent")
        assertTrue(c.files.deleted.isEmpty(), "nothing deleted")
        assertEquals(rowBefore, c.alice.family()?.let { it.role to it.writable }, "nothing adopted")
        val still = assertNotNull(c.alice.invitation(c.vaultId), "the invitation stays")
        assertJumpAnswer(c.alice.vaults.acceptIncoming(still))
        assertEquals(emptyList(), c.sentByAlice(), "nothing sent at a second try either")
    }

    @Test
    fun aDeclineOverACopyStoppedAtAJumpSaysTheStopsOwnLineAndKeepsTheInvitation() = runBlocking<Unit> {
        val c = stoppedAtAJump()
        val prompt = assertNotNull(c.alice.invitation(c.vaultId))
        c.server.seen.clear()
        assertJumpAnswer(c.alice.vaults.declineIncoming(prompt))
        assertEquals(emptyList(), c.sentByAlice(), "nothing sent")
        assertTrue(c.files.deleted.isEmpty(), "nothing deleted")
        assertNotNull(c.alice.invitation(c.vaultId), "the invitation stays")
    }

    @Test
    fun aSignedActOverACopyStoppedAtAJumpSaysTheStopsOwnLine() = runBlocking<Unit> {
        val c = stoppedAtAJump()
        c.server.seen.clear()
        assertJumpAnswer(c.alice.vaults.createVault("Work"))
        assertEquals(emptyList(), c.sentByAlice(), "nothing sent")
        assertTrue(c.files.deleted.isEmpty(), "nothing deleted")
        assertTrue(c.alice.snapshot.account!!.vaults.none { it.name == "Work" }, "no vault made")
    }

    @Test
    fun anAcceptAndADeclineOverACopyStoppedAtAForkAnswerAsBefore() = runBlocking<Unit> {
        val c = stoppedAtAFork()
        val prompt = assertNotNull(c.alice.invitation(c.vaultId))
        c.server.seen.clear()
        assertForkAnswer(c.alice.vaults.acceptIncoming(prompt))
        assertForkAnswer(c.alice.vaults.declineIncoming(assertNotNull(c.alice.invitation(c.vaultId), "the invitation stays")))
        assertEquals(emptyList(), c.sentByAlice(), "nothing sent")
        assertTrue(c.files.deleted.isEmpty(), "nothing deleted")
        assertNotNull(c.alice.invitation(c.vaultId), "the invitation stays")
    }

    @Test
    fun aSignedActOverACopyStoppedAtAForkAnswersAsBefore() = runBlocking<Unit> {
        val c = stoppedAtAFork()
        c.server.seen.clear()
        assertForkAnswer(c.alice.vaults.createVault("Work"))
        assertEquals(emptyList(), c.sentByAlice(), "nothing sent")
    }

    @Test
    fun aCopyThatStopsAtAJumpWhileTheAcceptIsOutNeverAnswersFailed() = runBlocking<Unit> {
        val c = withAnInvitation()
        val prompt = assertNotNull(c.alice.invitation(c.vaultId))
        c.server.seen.clear()
        val logBefore = c.server.logs.getValue(c.vaultId).size
        // The accept's first request is out when the copy meets the jump (the server's rules carried it).
        c.server.atNextRequestOf = c.aliceId to {
            c.server.rev += jump
            c.server.lastJumpRev = c.server.rev
            assertEquals(true, c.alice.vault!!.items.stopAtServedJump(c.server.rev))
        }
        val r = c.alice.vaults.acceptIncoming(prompt)
        val sent = c.sentByAlice()
        println("accept with a stop meanwhile: $r, sent $sent")
        assertTrue(c.alice.vault!!.items.stoppedAtJump, "the copy stopped meanwhile")
        assertTrue(r == VaultActionResult.SERVER_STOPPED || r == VaultActionResult.DONE, "the stop's own member or done, never FAILED: $r")
        if (r == VaultActionResult.SERVER_STOPPED) assertEquals(CopyKey.RESTORED_NOT_ASKED, r.sentence)
        assertEquals(1, sent.size, "only the request that was out left the device: $sent")
        assertTrue(sent.count { it == WireRoute.LOG_APPEND } <= 1, "nothing applied twice: $sent")
        assertTrue(c.server.logs.getValue(c.vaultId).size <= logBefore + 1, "at most one entry of the accept")
        assertTrue(c.files.deleted.isEmpty(), "nothing deleted")
        // Asked again over the stopped copy: the early answer, with nothing sent.
        c.server.seen.clear()
        val again = c.alice.invitation(c.vaultId)
        if (again != null) {
            assertJumpAnswer(c.alice.vaults.acceptIncoming(again))
            assertEquals(emptyList(), c.sentByAlice(), "nothing sent at a second try")
        } else {
            assertEquals(VaultActionResult.DONE, r, "the invitation goes only with an accept that was done")
        }
    }

    @Test
    fun anAcceptWhoseFirstRequestIsOutWhenTheCopyStopsSendsExactlyThatRequest() = runBlocking<Unit> {
        val c = withAnInvitation()
        val prompt = assertNotNull(c.alice.invitation(c.vaultId))
        c.server.seen.clear()
        c.server.atNextRequestOf = c.aliceId to {
            c.server.rev += jump
            c.server.lastJumpRev = c.server.rev
            assertEquals(true, c.alice.vault!!.items.stopAtServedJump(c.server.rev))
        }
        c.alice.vaults.acceptIncoming(prompt)
        assertEquals(listOf(WireRoute.ACCOUNT_STATE_GET), c.sentByAlice(), "only the request that was out left the device")
    }

    /** Each ask twice over a copy stopped at a jump; nothing sent, deleted or changed. */
    private suspend fun twiceAtAJump(what: String, ask: suspend (Course) -> VaultActionResult) {
        val c = stoppedRichBed()
        val before = c.picture()
        c.server.seen.clear()
        val first = ask(c)
        val second = ask(c)
        assertJumpAnswer(first, "$what first")
        assertJumpAnswer(second, "$what second")
        assertEquals(emptyList(), c.sentByAlice(), "$what: nothing sent")
        assertTrue(c.files.deleted.isEmpty(), "$what: nothing deleted")
        assertEquals(before, c.picture(), "$what: no row, member, invitation or log changed")
    }

    private suspend fun stoppedRichBed(): Course = bed(rich = true).atAJump()

    /** What a screen draws and what the server holds of the account's vaults, as one line. */
    private fun Course.picture(): String {
        val acc = alice.snapshot.account!!
        val rows = acc.vaults.map { "${it.vaultId}|${it.name}|${it.role}|${it.writable}|${it.deleted}" }.sorted()
        val prompts = acc.prompts.filterIsInstance<AccountPrompt.IncomingVault>().map { it.vaultId }.sorted()
        val members = acc.members?.members?.map { "${it.userId}|${it.role}" }?.sorted()
        val logs = server.logs.mapValues { it.value.size }
        return "rows=$rows prompts=$prompts members=$members logs=$logs grants=${server.grants.keys.sortedBy { it.toString() }} stateSeq=${server.states[aliceId]?.second}"
    }

    @Test
    fun aLeaveOverACopyStoppedAtAJumpSaysTheStopsOwnLine() = runBlocking<Unit> {
        twiceAtAJump("leave") { c -> c.alice.vaults.leaveVault(c.alice.named("Family")!!) }
    }

    @Test
    fun aDeleteOfAnOwnedVaultOverACopyStoppedAtAJumpSaysTheStopsOwnLine() = runBlocking<Unit> {
        twiceAtAJump("deleteVault") { c -> c.alice.vaults.deleteVault(c.alice.named("Mine")!!) }
    }

    @Test
    fun aChangeOfARoleOverACopyStoppedAtAJumpSaysTheStopsOwnLine() = runBlocking<Unit> {
        twiceAtAJump("changeRole") { c ->
            val m = assertNotNull(c.alice.snapshot.account!!.members?.members?.singleOrNull { it.userId == c.bobId }, "Bob shows on Mine's members")
            c.alice.vaults.changeRole(m, MemberRole.WRITER)
        }
    }

    @Test
    fun aRemovalOfAMemberOverACopyStoppedAtAJumpSaysTheStopsOwnLine() = runBlocking<Unit> {
        twiceAtAJump("removeMember") { c ->
            val m = assertNotNull(c.alice.snapshot.account!!.members?.members?.singleOrNull { it.userId == c.bobId }, "Bob shows on Mine's members")
            c.alice.vaults.removeMember(m)
        }
    }

    /** A rename is recorded as a waiting change and does not reach the signed acts: nothing is sent. */
    @Test
    fun aRenameOverACopyStoppedAtAJumpSendsNothingAndChangesNothingShown() = runBlocking<Unit> {
        val c = stoppedRichBed()
        val before = c.picture()
        c.server.seen.clear()
        c.alice.vaults.renameVault(c.alice.named("Mine")!!, "Renamed")
        assertEquals(emptyList(), c.sentByAlice(), "rename: nothing sent")
        assertEquals(before, c.picture(), "rename: nothing changed")
    }

    @Test
    fun aDamagedPinStopsTheCopyAndTheAsksAnswerAsBefore() = runBlocking<Unit> {
        val c = bed(rich = true)
        c.trust.set("ovh.pin|" + c.server.instance.origin, "not a pin")
        c.alice.content!!.refresh()
        assertTrue(c.alice.content!!.state.serverStopped, "the copy is stopped at the damaged pin")
        assertEquals(emptyList(), c.alice.snapshot.account!!.restoredStop, "no jump")
        assertTrue(!c.alice.vault!!.items.stoppedAtJump)
        val before = c.picture()
        c.server.seen.clear()
        assertForkAnswer(c.alice.vaults.acceptIncoming(c.alice.invitation(c.other!!)!!), "accept")
        assertForkAnswer(c.alice.vaults.declineIncoming(c.alice.invitation(c.other)!!), "decline")
        assertForkAnswer(c.alice.vaults.createVault("Work"), "createVault")
        assertForkAnswer(c.alice.vaults.deleteVault(c.alice.named("Mine")!!), "deleteVault")
        assertEquals(emptyList(), c.sentByAlice(), "nothing sent")
        assertTrue(c.files.deleted.isEmpty(), "nothing deleted")
        assertEquals(before, c.picture(), "nothing changed")
    }

    @Test
    fun aLeaveAndADeleteOverACopyStoppedAtAForkAnswerAsBefore() = runBlocking<Unit> {
        val c = bed(rich = true)
        val pins = PinStore(c.trust)
        assertTrue(pins.markForked(pins.get(c.server.instance.origin)!!))
        c.alice.content!!.refresh()
        assertTrue(c.alice.content!!.state.serverStopped)
        assertTrue(!c.alice.vault!!.items.stoppedAtJump)
        c.server.seen.clear()
        assertForkAnswer(c.alice.vaults.leaveVault(c.alice.named("Family")!!), "leave")
        assertForkAnswer(c.alice.vaults.deleteVault(c.alice.named("Mine")!!), "deleteVault")
        assertEquals(emptyList(), c.sentByAlice(), "nothing sent")
    }

    private val asks: List<Pair<String, suspend (Course) -> VaultActionResult?>> = listOf(
        "accept" to { c -> c.alice.invitation(c.other!!)?.let { c.alice.vaults.acceptIncoming(it) } },
        "decline" to { c -> c.alice.invitation(c.other!!)?.let { c.alice.vaults.declineIncoming(it) } },
        "createVault" to { c -> c.alice.vaults.createVault("Work") },
        "leave" to { c -> c.alice.named("Family")?.let { c.alice.vaults.leaveVault(it) } },
    )

    /** What one ask did when the stop was made inside the server's handling of its n-th request. */
    private class StopAtRequest(val fired: Boolean, val afterTheStop: List<WireRoute>)

    /** Runs [ask] on a fresh bed and makes the stop inside the server's handling of the [n]-th request of Alice. */
    private suspend fun stopAtNthRequest(what: String, n: Int, ask: suspend (Course) -> VaultActionResult?): StopAtRequest {
        val c = bed(rich = true)
        c.server.seen.clear()
        var count = 0
        var fired = false
        fun arm() {
            c.server.atNextRequestOf = c.aliceId to {
                count++
                if (count < n) arm() else {
                    fired = true
                    c.server.rev += jump
                    c.server.lastJumpRev = c.server.rev
                    assertEquals(true, c.alice.vault!!.items.stopAtServedJump(c.server.rev))
                }
            }
        }
        arm()
        val answer = ask(c)
        val sent = c.sentByAlice()
        if (!fired) return StopAtRequest(false, emptyList())
        assertTrue(c.alice.vault!!.items.stoppedAtJump, "$what n=$n: the copy is stopped")
        assertTrue(sent.size >= n, "$what n=$n: the request the stop was made in is on the record: $sent")
        val after = sent.drop(n)
        val forbidden = after.filter { !StoppedCopyRule.allows(it) }
        assertEquals(emptyList(), forbidden, "$what n=$n: every request after the stop is on an allowed route (answer $answer, sent $sent)")
        assertTrue(c.files.deleted.isEmpty(), "$what n=$n: nothing deleted")
        c.server.seen.clear()
        val again = ask(c)
        assertEquals(emptyList(), c.sentByAlice(), "$what n=$n: nothing sent at a second try (answer $again)")
        return StopAtRequest(true, after)
    }

    @Test
    fun aStopAtAnyRequestOfAnAskLetsNothingButAllowedRoutesLeaveAfterIt() = runBlocking<Unit> {
        var pairsWithALaterRequest = 0
        for ((what, ask) in asks) {
            var firedFor = 0
            for (n in 1..30) {
                val run = stopAtNthRequest(what, n, ask)
                if (!run.fired) break
                firedFor++
                if (run.afterTheStop.isNotEmpty()) pairsWithALaterRequest++
            }
            assertTrue(firedFor >= 5, "$what: the stop fired at n = 1 to 5 at least, fired at $firedFor")
        }
        assertTrue(pairsWithALaterRequest >= 4, "at least four (ask, n) pairs had a request after the n-th: $pairsWithALaterRequest")
    }

    /** Only the jump is served from the [n]-th request on; the engine finds it itself in its own sync. */
    private suspend fun theEngineFindsTheJump(what: String, n: Int) {
        val ask = asks.first { it.first == what }.second
        val c = bed(rich = true)
        c.server.seen.clear()
        var count = 0
        fun arm() {
            c.server.atNextRequestOf = c.aliceId to {
                count++
                if (count < n) arm() else {
                    c.server.rev += jump
                    c.server.lastJumpRev = c.server.rev
                }
            }
        }
        arm()
        ask(c)
        val sent = c.sentByAlice()
        assertTrue(c.alice.vault!!.items.stoppedAtJump, "$what n=$n: the copy ends stopped")
        val lastSync = sent.lastIndexOf(WireRoute.SYNC)
        assertTrue(lastSync >= 0, "$what n=$n: the engine pulled: $sent")
        val forbidden = sent.drop(lastSync + 1).filter { !StoppedCopyRule.allows(it) }
        assertEquals(emptyList(), forbidden, "$what n=$n: after the last sync only allowed routes left: $sent")
        assertTrue(c.files.deleted.isEmpty(), "$what n=$n: nothing deleted")
    }

    @Test
    fun aJumpServedFromARequestOnIsFoundByTheEnginesOwnSyncAndNothingForbiddenLeavesAfterIt() = runBlocking<Unit> {
        theEngineFindsTheJump("accept", 1)
        theEngineFindsTheJump("accept", 7)
        theEngineFindsTheJump("accept", 8)
        theEngineFindsTheJump("decline", 9)
        theEngineFindsTheJump("leave", 6)
    }
}
