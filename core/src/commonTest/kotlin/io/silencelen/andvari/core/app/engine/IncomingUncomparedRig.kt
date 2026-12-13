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
 * What the incoming-vault tests share: one stand-in server, an app per account on it, the sign-up, and a contact written
 * into an account's own record (as the account state holds it, with its `compared` flag).
 *
 * The server: the vault routes over [FakeInstance] for everything else. `/sync` serves the caller's personal vault, its
 * shared vaults, its grants and their items; the log routes store and serve each vault's chain and refuse an entry that
 * does not verify; each account's state is kept by caller. Nothing it serves names whether anyone compared codes with
 * anyone: no route of the protocol carries that.
 */
internal class IncomingUncomparedRig {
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

    private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

    private fun client(caller: () -> String?): WireClient = object : WireClient {
        override val origin: String = instance.origin

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            instance.callBytes(route, pathParams, query, body, authenticated, decode)

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
            instance.fetchBytes(route, pathParams, query, authenticated)

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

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

    /** Typed address, Trust Gate, sign-up, kit: the vault is open. */
    suspend fun open(a: EngineAppApi, email: String) {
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

    /** The account's user id and its real identity key. */
    fun me(a: EngineAppApi): Pair<String, String> = a.keeper.established!!.let { it.userId to Bytes.toB64(it.account.identity.publicKey) }

    /**
     * [userId], with their real identity key [key], written into the account's own record of contacts on [a] with
     * [compared] as given, and made current on [a] (as a link there would have made them, and as the person's own
     * confirmation on this device does).
     */
    suspend fun knows(a: EngineAppApi, userId: String, key: String, label: String, compared: Boolean): ContactRow {
        writeContact(a, userId, key, label, compared)
        return current(a, userId)
    }

    /**
     * The record of [userId] on [a] replaced by one with the same key and [compared] as given, dated now, as another
     * device of the account leaves it when its state arrives: compared, after its own typed match there; not compared,
     * after the contact was removed and made again through a new link that answered under the same key. The contact is
     * current on [a] afterwards (confirmed again on this device if the new record asks for it).
     */
    suspend fun rewrite(a: EngineAppApi, userId: String, key: String, label: String, compared: Boolean): ContactRow {
        instance.now += 1000
        writeContact(a, userId, key, label, compared)
        return current(a, userId).also { assertEquals(compared, it.compared, "the record now says compared=$compared") }
    }

    private suspend fun writeContact(a: EngineAppApi, userId: String, key: String, label: String, compared: Boolean) {
        val ek = Bytes.toB64(apps.single { it.keeper.established?.userId == userId }.keeper.established!!.account.kemPublicKeyCopy())
        a.vault!!.store.update { doc ->
            doc.copy(contacts = doc.contacts + (userId to ContactRecord(userId, key, TrustGrammar.encodeName(label)!!, verifiedAt = instance.now, compared = compared,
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

    fun row(a: EngineAppApi, name: String): SharedVaultRow = a.snapshot.account!!.vaults.single { !it.deleted && it.name == name }

    /**
     * [owner] creates [name] and adds [member] (a contact current on [owner]) as a reader. Where [owner]'s own record of
     * [member] is not compared, the add goes through the warning, confirmed (the owner's word). Answers the vault id.
     */
    suspend fun share(owner: EngineAppApi, member: ContactRow, name: String): String {
        assertEquals(VaultActionResult.DONE, owner.vaults.createVault(name))
        instance.now += 1000
        val v = row(owner, name).vaultId
        assertEquals(VaultActionResult.DONE, owner.vaults.openMembers(row(owner, name)))
        val added = owner.vaults.addMember(owner.snapshot.account!!.members!!, member, MemberRole.READER)
        if (member.compared) {
            assertEquals(VaultActionResult.DONE, added)
        } else {
            assertEquals(VaultActionResult.NEEDS_UNCOMPARED_WARNING, added)
            assertEquals(VaultActionResult.DONE, owner.vaults.confirmUncomparedShare(assertNotNull(owner.snapshot.account!!.shareWarning)))
        }
        owner.vaults.closeMembers()
        return v
    }

    /** The invitation to [vaultId] on show on [a], or null. */
    fun invitation(a: EngineAppApi, vaultId: String): AccountPrompt.IncomingVault? =
        a.snapshot.account!!.prompts.filterIsInstance<AccountPrompt.IncomingVault>().singleOrNull { it.vaultId == vaultId }

    /** [vaultId] is a vault [a] holds the key of and uses (adopted). */
    fun live(a: EngineAppApi, vaultId: String): Boolean = a.vault!!.items.vaults().any { it.vaultId == vaultId }
}
