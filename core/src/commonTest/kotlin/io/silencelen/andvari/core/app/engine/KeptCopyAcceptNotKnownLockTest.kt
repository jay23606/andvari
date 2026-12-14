package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountPrompt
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
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An accept whose outcome the device cannot tell opens the kept copy for the add it answers,
 * and that stretch ends at a lock and an unlock: the apps build the trust engine again for each opened session,
 * so what it remembered of the answer is gone, and the copy is closed again while the invitation shows. A decline then
 * opens it.
 *
 * The course: Bob shares "Family" with Alice, who accepts and holds x; Bob removes her and her device keeps the copy;
 * Bob adds her again and the copy is closed while the invitation shows. Alice accepts while the server gives the
 * account state's PUT no answer the client can read (what the wire client makes of a 503 with no body): the copy opens.
 * She locks and unlocks over the same device state and the same cache file; after the unlock's sync the copy is closed
 * and she is asked again.
 * She declines, and the copy opens and copies out.
 *
 * The end of the stretch (closed after the unlock) holds by construction, as at a start of the app: a new trust engine
 * remembers no answer, whatever the line that opens the copy does. What this case can turn red is the opening before
 * the lock and the decline's after the unlock.
 *
 * Real: both apps' engines (the item engine, the trust engine, the account state, the composition per opened session),
 * over a stand-in server.
 */
class KeptCopyAcceptNotKnownLockTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /**
     * The vault routes of a server over [FakeInstance] for everything else: `/sync` serves the caller's personal vault, its
     * shared vaults, its grants and every item of them, and the vaults whose grant a `remove` ended once; the log routes
     * store and serve each vault's chain; each account's state is kept by caller.
     */
    private inner class Server(val instance: FakeInstance) {
        val logs = LinkedHashMap<String, MutableList<String>>()
        val meta = HashMap<String, String>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        /** Vaults whose grant a `remove` ended, by member, served once as removed. */
        val removedFor = HashMap<String, MutableList<String>>()

        /** Answers that replace a route's own. */
        val override = HashMap<WireRoute, WireResult<String>>()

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

            @Suppress("UNCHECKED_CAST")
            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                override[route]?.let { o -> return if (o is WireResult.Ok) WireResult.Ok(decode(o.value), o.status) else o as WireResult<T> }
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
                        val removed = removedFor.remove(user).orEmpty()
                        ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, mine, served, removed, emptyList(), 0, 0)))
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
                    WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                }
            }
        }
    }

    /** Cache files by name, as a platform keeps them: the same name opens the same cache until it is deleted. */
    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache = caches.getOrPut(fileName) { InMemoryVaultCache() }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    /**
     * An app on [server], its device state its own across locks and unlocks; with [files], its copy is a file (the
     * platform's consent given), so that a kept copy is there again after an unlock.
     */
    private fun appOn(server: Server, files: Files? = null): EngineAppApi {
        var self: EngineAppApi? = null
        val client = server.client { self?.keeper?.session?.userId }
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.instance.origin to client)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return app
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

    private fun EngineAppApi.me(): Triple<String, String, String> = keeper.established!!.let {
        Triple(it.userId, Bytes.toB64(it.account.identity.publicKey), Bytes.toB64(it.account.kemPublicKeyCopy()))
    }

    /** [userId] with their real identity key [key] and ML-KEM key [ek], compared and confirmed on [a] (as a link there would have made them). */
    private suspend fun knows(a: EngineAppApi, server: Server, userId: String, key: String, ek: String, label: String): io.silencelen.andvari.core.app.ContactRow {
        a.vault!!.store.update { doc ->
            doc.copy(contacts = doc.contacts + (userId to ContactRecord(userId, key, TrustGrammar.encodeName(label)!!, verifiedAt = server.instance.now, compared = true,
                madeOn = "44444444-4444-4444-8444-444444444444",
                kemKey = ek, pqSig = ContactRecord.PQ_SIG_NONE)))
        }
        assertEquals(io.silencelen.andvari.core.app.PlainResult.DONE, a.contacts.openContacts())
        assertEquals(io.silencelen.andvari.core.app.PlainResult.DONE, a.contacts.confirmOnThisDevice(a.snapshot.account!!.contacts!!.contacts.single { it.userId == userId }))
        return a.snapshot.account!!.contacts!!.contacts.single { it.userId == userId }.also { a.contacts.closeContacts() }
    }

    private fun EngineAppApi.family() = snapshot.account!!.vaults.single { !it.deleted && it.name == "Family" }

    private fun EngineAppApi.names(vaultId: String): List<String> = vault!!.items.items().filter { it.vaultId == vaultId }.map { it.doc.name }.sorted()

    private fun EngineAppApi.held(vaultId: String) = vault!!.items.heldVaults().singleOrNull { it.vaultId == vaultId }

    private fun EngineAppApi.invitation(vaultId: String) =
        snapshot.account!!.prompts.singleOrNull { it is AccountPrompt.IncomingVault && it.vaultId == vaultId } as AccountPrompt.IncomingVault?

    private fun EngineAppApi.live(vaultId: String): Boolean = vault!!.items.vaults().any { it.vaultId == vaultId }

    /** The kept copy of [vaultId] on [a] is open: it reads, it is not closed for an invitation, and the vault is not live. */
    private fun assertOpen(a: EngineAppApi, vaultId: String, what: String) {
        val h = assertNotNull(a.held(vaultId), "$what: the kept copy is there")
        assertTrue(h.readable && !h.addedAgain, "$what: open (readable ${h.readable}, addedAgain ${h.addedAgain})")
        assertTrue(!a.live(vaultId), "$what: not a vault the account may use")
    }

    /** The kept copy of [vaultId] on [a] is closed for the invitation, which is shown. */
    private fun assertClosedAndAsked(a: EngineAppApi, vaultId: String, what: String) {
        val h = assertNotNull(a.held(vaultId), "$what: the kept copy is there")
        assertTrue(!h.readable && h.addedAgain, "$what: closed (readable ${h.readable}, addedAgain ${h.addedAgain})")
        assertNotNull(a.invitation(vaultId), "$what: the invitation is shown: ${a.snapshot.account!!.prompts}")
        assertTrue(!a.live(vaultId), "$what: not a vault the account may use")
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    private suspend fun addAgain(bob: EngineAppApi, alice: io.silencelen.andvari.core.app.ContactRow, server: Server) {
        server.instance.now += 1000
        assertEquals(VaultActionResult.DONE, bob.vaults.openMembers(bob.family()))
        assertEquals(VaultActionResult.DONE, bob.vaults.addMember(bob.snapshot.account!!.members!!, alice, MemberRole.READER))
        bob.vaults.closeMembers()
    }

    @Test
    fun anAcceptNotKnownOpensTheCopyUntilALockAndAnUnlockAfterWhichItIsClosedAndADeclineOpensIt() = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val bob = appOn(server)
        open(bob, "bob@example.com")
        val alice = appOn(server, Files())
        open(alice, "alice@example.com")
        // The policy is read by now: the next opening's copy is a file.
        alice.lock()
        assertEquals(VaultUnlockResult.DONE, alice.unlock(alice.snapshot.locked!!, strong))
        assertTrue(alice.vault!!.keptAtRest, "the copy is a file")
        val (aliceId, aliceKey, aliceEk) = alice.me()
        val (bobId, bobKey, bobEk) = bob.me()
        val aliceRow = knows(bob, server, aliceId, aliceKey, aliceEk, "Alice")
        knows(alice, server, bobId, bobKey, bobEk, "Bob")

        // Bob shares "Family" with Alice, who accepts and holds x.
        assertEquals(VaultActionResult.DONE, bob.vaults.createVault("Family"))
        val v = bob.family().vaultId
        addAgain(bob, aliceRow, server)
        alice.content!!.refresh()
        assertEquals(VaultActionResult.DONE, alice.vaults.acceptIncoming(assertNotNull(alice.invitation(v), "the first invitation")))
        assertEquals(ActionResult.Ok, bob.content!!.saveLogin(null, login("x"), v))
        alice.content!!.refresh()
        assertEquals(listOf("x"), alice.names(v), "Alice holds x")

        // Bob removes Alice: her device keeps its copy, open.
        server.instance.now += 1000
        assertEquals(VaultActionResult.DONE, bob.vaults.openMembers(bob.family()))
        assertEquals(VaultActionResult.DONE, bob.vaults.removeMember(bob.snapshot.account!!.members!!.members.single { it.userId == aliceId }))
        bob.vaults.closeMembers()
        alice.content!!.refresh()
        assertOpen(alice, v, "removed")

        // Bob adds Alice again: closed while the invitation shows.
        addAgain(bob, aliceRow, server)
        alice.content!!.refresh()
        assertClosedAndAsked(alice, v, "added again")

        // The accept, its write given no answer the client can read: not known, and the copy opens for the add.
        server.override[WireRoute.ACCOUNT_STATE_PUT] = WireResult.NoAnswer(NoAnswerKind.SERVER_ERROR)
        assertEquals(VaultActionResult.FAILED, alice.vaults.acceptIncoming(assertNotNull(alice.invitation(v), "the invitation")), "the accept, not known")
        server.override.remove(WireRoute.ACCOUNT_STATE_PUT)
        alice.content!!.refresh()
        assertOpen(alice, v, "open before the lock")
        assertNotNull(alice.invitation(v), "open before the lock: asked again")

        // A lock and an unlock over the same device state: the new session remembers no answer.
        alice.lock()
        assertEquals(VaultUnlockResult.DONE, alice.unlock(alice.snapshot.locked!!, strong))
        alice.content!!.refresh()
        assertClosedAndAsked(alice, v, "after the unlock's sync")

        // A decline opens it, and its item copies out.
        val declined = alice.vaults.declineIncoming(assertNotNull(alice.invitation(v), "the invitation after the unlock"))
        assertTrue(declined == VaultActionResult.DONE || declined == VaultActionResult.SENT_PENDING, "the decline: $declined")
        alice.content!!.refresh()
        assertOpen(alice, v, "the decline, after its sync")
        assertEquals(null, alice.invitation(v), "the decline, after its sync: nothing asked")
        val personal = alice.vault!!.personalVaultId
        assertEquals(ActionResult.Ok, alice.content!!.saveVaultItemsToPersonal(v), "the copy-out after the decline")
        assertEquals(listOf("x"), alice.names(personal), "x copied into the personal vault")
    }
}
