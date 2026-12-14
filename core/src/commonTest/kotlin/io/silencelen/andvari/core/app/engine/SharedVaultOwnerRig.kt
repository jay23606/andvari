package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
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
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the shared-vault owner tests share: one stand-in server, an app per account on it, the sign-up, and a contact
 * written into an account's own record (as the account state holds it) and made current on the device.
 *
 * The server: the vault routes over [FakeInstance] for everything else. `/sync` serves the caller's personal vault, its
 * shared vaults, its grants and their items; the log routes store and serve each vault's chain and refuse an entry that does not verify;
 * each account's state is kept by caller. It also says what a server may say about people and owners, none of which a
 * device may take as its own word: [displayNames] is the name its member list gives each user (the name a person goes
 * by on the server, which they choose themselves), and [claimsOwner], where set, is the user its member list calls the
 * owner of every vault, whatever the vault's log says.
 */
internal class SharedVaultOwnerRig {
    val crypto = createCryptoProvider()
    val strong = "correct horse Battery 9 staple"
    val instance = FakeInstance(crypto)

    val logs = LinkedHashMap<String, MutableList<String>>()
    private val meta = HashMap<String, String>()
    private val grants = HashMap<Pair<String, String>, SyncGrant>()
    private val items = LinkedHashMap<String, SyncItem>()
    private val states = HashMap<String, Pair<String?, Long>>()
    private var rev = 1L
    private val apps = ArrayList<EngineAppApi>()

    /** The name the server's member list gives each user it names (none: an empty name). */
    val displayNames = HashMap<String, String>()

    /** Where set, the server's member list calls this user the owner of every vault and everyone else a writer. */
    var claimsOwner: String? = null

    private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

    private fun client(caller: () -> String?): WireClient = object : WireClient {
        override val origin: String = instance.origin

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            instance.callBytes(route, pathParams, query, body, authenticated, decode)

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
            instance.fetchBytes(route, pathParams, query, authenticated)

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val user = caller()
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> {
                    if (user == null) return instance.call(route, pathParams, query, bodyJson, authenticated, decode)
                    val (sealed, seq) = states[user] ?: (null to 0L)
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    if (user == null) return instance.call(route, pathParams, query, bodyJson, authenticated, decode)
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    val seq = states[user]?.second ?: 0L
                    if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                    states[user] = put.sealedState to seq + 1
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
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, mine, served, emptyList(), emptyList(), 0, 0)))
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
                            is LogEntry.Remove -> grants.remove(vaultId to entry.member)
                            else -> {}
                        }
                        req.metaBlob?.let { meta[vaultId] = it }
                    }
                    ok(WireJson.json.encodeToString(LogAppendResponse.serializer(), LogAppendResponse(rev++, LogHead(log.size - 1L, head(log), 0), null)))
                }
                WireRoute.VAULT_MEMBERS -> {
                    val vaultId = pathParams.getValue("vaultId")
                    val claimed = claimsOwner
                    val members = grants.keys.filter { it.first == vaultId }.map { it.second } + listOfNotNull(claimed)
                    val rows = members.distinct().map { u ->
                        val role = if (claimed != null) (if (u == claimed) "owner" else "writer") else grants.getValue(vaultId to u).role
                        VaultMemberSummary(u, "$u@example.com", displayNames[u].orEmpty(), role, Bytes.toB64(ByteArray(32)), 0)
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
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    /** An app of its own on this server: its own device state, signed in as nobody yet. */
    fun appOn(): EngineAppApi {
        var self: EngineAppApi? = null
        val client = client { self?.keeper?.session?.userId }
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to client)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = null),
        )
        self = app
        apps += app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return app
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Typed address, Trust Gate, sign-up as [name], kit: the vault is open. */
    suspend fun open(a: EngineAppApi, email: String, name: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", name, strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    /** The account's user id, its identity key and its ML-KEM key, as a link would have handed them to a contact. */
    fun me(a: EngineAppApi): Triple<String, String, String> = a.keeper.established!!.let {
        Triple(it.userId, Bytes.toB64(it.account.identity.publicKey), Bytes.toB64(it.account.kemPublicKeyCopy()))
    }

    /**
     * [userId] with identity key [key] and ML-KEM key [ek] written into the account's own record of contacts on [a] under
     * [label], compared, and made current on [a] (as a link there and the person's own confirmation on this device do).
     */
    suspend fun knows(a: EngineAppApi, userId: String, key: String, ek: String, label: String): ContactRow {
        write(a, userId, key, ek, label)
        return current(a, userId)
    }

    /** [b] as a contact of [a] under [label], with [b]'s real keys. */
    suspend fun knows(a: EngineAppApi, b: EngineAppApi, label: String): ContactRow {
        val (id, key, ek) = me(b)
        return knows(a, id, key, ek, label)
    }

    /** Someone who is no account here, as a contact of [a] under [label]: a fresh identity key and the ML-KEM key of it. */
    suspend fun knowsSomeone(a: EngineAppApi, userId: String, label: String): ContactRow {
        val key = Bytes.toB64(crypto.randomBytes(32))
        val ek = Bytes.toB64(io.silencelen.andvari.core.trust.GenesisFieldsRig.ekOfSeed(crypto, Bytes.fromB64(key)))
        return knows(a, userId, key, ek, label)
    }

    /** [userId]'s record on [a] now reads [label] (the same keys, still current here), as the account's record leaves it. */
    suspend fun relabel(a: EngineAppApi, userId: String, label: String) {
        instance.now += 1000
        a.vault!!.store.update { doc ->
            doc.copy(contacts = doc.contacts + (userId to doc.contacts.getValue(userId).copy(label = TrustGrammar.encodeName(label)!!)))
        }
        a.content!!.refresh()
    }

    /** [userId]'s record on [a] replaced with [change]'s (as another device of the account leaves it), then a refresh. */
    suspend fun rewrite(a: EngineAppApi, userId: String, change: (ContactRecord) -> ContactRecord) {
        instance.now += 1000
        a.vault!!.store.update { doc -> doc.copy(contacts = doc.contacts + (userId to change(doc.contacts.getValue(userId)))) }
        a.content!!.refresh()
    }

    private suspend fun write(a: EngineAppApi, userId: String, key: String, ek: String, label: String) {
        a.vault!!.store.update { doc ->
            doc.copy(contacts = doc.contacts + (userId to ContactRecord(userId, key, TrustGrammar.encodeName(label)!!, verifiedAt = instance.now, compared = true,
                madeOn = "44444444-4444-4444-8444-444444444444", kemKey = ek, pqSig = ContactRecord.PQ_SIG_NONE)))
        }
    }

    private suspend fun current(a: EngineAppApi, userId: String): ContactRow {
        assertEquals(PlainResult.DONE, a.contacts.openContacts())
        val row = a.snapshot.account!!.contacts!!.contacts.single { it.userId == userId }
        if (!row.currentHere) assertEquals(PlainResult.DONE, a.contacts.confirmOnThisDevice(row))
        val now = a.snapshot.account!!.contacts!!.contacts.single { it.userId == userId }
        a.contacts.closeContacts()
        assertTrue(now.currentHere, "the rig: current on this device")
        return now
    }

    fun row(a: EngineAppApi, vaultId: String): SharedVaultRow = a.snapshot.account!!.vaults.single { it.vaultId == vaultId }

    /** [owner] creates the shared vault [name]; answers its id. */
    suspend fun create(owner: EngineAppApi, name: String): String {
        val before = owner.snapshot.account!!.vaults.map { it.vaultId }.toSet()
        assertEquals(VaultActionResult.DONE, owner.vaults.createVault(name))
        instance.now += 1000
        return owner.snapshot.account!!.vaults.map { it.vaultId }.single { it !in before }
    }

    /** [owner] adds [member] (a compared contact current on [owner]) to [vaultId] as a writer. */
    suspend fun add(owner: EngineAppApi, vaultId: String, member: ContactRow) {
        assertEquals(VaultActionResult.DONE, owner.vaults.openMembers(row(owner, vaultId)))
        assertEquals(VaultActionResult.DONE, owner.vaults.addMember(owner.snapshot.account!!.members!!, member, MemberRole.WRITER))
        owner.vaults.closeMembers()
        instance.now += 1000
    }

    /** [a] takes [vaultId] in through the invitation on show, and holds its key. */
    suspend fun accept(a: EngineAppApi, vaultId: String) {
        a.content!!.refresh()
        val prompt = assertNotNull(
            a.snapshot.account!!.prompts.filterIsInstance<AccountPrompt.IncomingVault>().singleOrNull { it.vaultId == vaultId },
            "the rig: an invitation to $vaultId is on show: ${a.snapshot.account!!.prompts}",
        )
        assertEquals(VaultActionResult.DONE, a.vaults.acceptIncoming(prompt))
        a.content!!.refresh()
        assertTrue(a.vault!!.items.vaults().any { it.vaultId == vaultId }, "the rig: $vaultId is taken in")
    }
}
