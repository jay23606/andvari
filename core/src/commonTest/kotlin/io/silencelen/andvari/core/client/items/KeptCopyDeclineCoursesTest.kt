package io.silencelen.andvari.core.client.items

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.http.HttpStatusCode
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.HeldVaultRow
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.HeldKind
import io.silencelen.andvari.core.client.log.HeldLook
import io.silencelen.andvari.core.client.log.HeldResend
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.log.VaultLogHost
import io.silencelen.andvari.core.client.net.KtorWireClient
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.client.state.AccountMerge
import io.silencelen.andvari.core.client.state.AccountStateWrite
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A decline opens the kept copy of a shared vault for the invitation it answers, whatever
 * the server answered, did not answer or stored, and also when this device's own store throws while the decline is
 * written. An accept whose outcome this device cannot tell, and which did not take the vault back, opens it too, as a
 * decline does, until the vault is adopted, a later add is asked or the app starts again.
 *
 * Each course: the person is removed from a shared vault holding `wifi`, the device keeps the copy with its day, three
 * days on the owner adds the person again, and the invitation shows: the copy is closed. The server then answers the two
 * writes that carry the person's answer (the account state's PUT and this account's log appends) as the case says, and
 * everything else honestly. The person answers four times, a decline first or an accept first, the two in turn; each answer is followed by the app's
 * sync and, an hour on, by a later sync. The screen's copy-out is tried until it has copied once; after that only the
 * engine's gate is read, so that the count on the copy's day is exact. On its day the copy goes from the device, and the
 * personal vault holds the one item copied out of it.
 *
 * Real: the item engine and the content layer the screens draw ([EngineVaultContent]: `refresh` is the app's sync,
 * `saveVaultItemsToPersonal` the screen's copy-out); the trust engine ([StoredVaultLogs] behind [SessionVaultKeys]); the
 * account state ([StoredAccountState]); and, for each broken write, the wire client ([KtorWireClient]) over a mock
 * engine, so the product's own reading of a status and a body decides what the engine sees. Stand-ins: the log server
 * ([LogServerStandIn]), the item server ([FakeItemServer]) and an honest account-state server in memory.
 *
 * A decline whose leave the server does not answer leaves that leave waiting on the device. The person's last answer
 * counts: once an accept of the same add is taken, here or on another device of the
 * account, the waiting leave is let go of unsent; any other leave, a later one the person asks for included, is sent.
 */
class KeptCopyDeclineCoursesTest {
    /** How the server answers the writes that carry the person's answer. */
    private sealed class Writes {
        class Http(val status: Int, val body: String) : Writes()

        /** No answer: the client's timeout. */
        object Timeout : Writes()

        /** No answer: a broken connection. */
        object Reset : Writes()

        /** The answer an honest server gives, for a write it then does not keep. */
        object Lie : Writes()

        /** No answer ever: the request waits until the client's own bound ends it (a client with the HttpTimeout plugin). */
        object Hang : Writes()
    }

    /** This device's own records, whose writes can be made to throw (a full or failing disk). */
    private class Store : DeviceState {
        private val d = MemoryDeviceState()
        var refusing = false
        override fun get(key: String): String? = d.get(key)
        override fun keys(): Set<String>? = d.keys()
        override fun set(key: String, value: String?) {
            if (refusing) throw IllegalStateException(REFUSED)
            d.set(key, value)
        }
    }

    /**
     * This account's wire: the account state honestly in memory (GET, and PUT with its compare-and-set), the log routes of
     * the stand-in log server, and, while [writes] is set, the account state's PUT and every log append answered as it
     * says, through the real [KtorWireClient] over a mock engine.
     */
    private class Wire(private val logServer: LogServerStandIn, user: String, private val crypto: CryptoProvider) : WireClient {
        override val origin = "https://h.example"
        private val logs = logServer.client(user)
        private var sealed: String? = null
        private var seq = 0L
        var writes: Writes? = null

        /** How many log appends any device of this account sent, answered or not. */
        var appends = 0

        /** The server unreachable: every route of this account gets no answer. */
        var down = false

        /** Every log append gets no answer, and is not stored; the other routes are as set. */
        var appendsDown = false

        /** Every log append is stored and its answer lost. */
        var appendsStoredAnswerLost = false

        /**
         * Every log append is stored and its answer lost on the connection; the HTTP engine below the client sends the same
         * bytes again on a new connection, and the server answers that request `429 rate_limited` (it draws its rate limit
         * before it looks for a frame it already holds). The client sees one call, answered `429`.
         */
        var appendsStoredThenRateLimited = false

        /** Every log append is answered `429 rate_limited` and not stored; its entry is kept in [refusedEntries]. */
        var appendsRateLimited = false
        val refusedEntries = ArrayList<String>()

        /** The account state's GET gets no answer; every other route is as set. */
        var accountReadsDown = false

        /** The account state's GET serves a sealed record that does not open; every other route is as set. */
        var garbleReads = false

        /** Every route this account's wire is asked, answered or not, in order. */
        val calls = ArrayList<WireRoute>()

        /** The account state's PUT is stored and its answer lost; then the server is unreachable ([down]) when [downAfterPut]. */
        var putAnswerLost = false
        var downAfterPut = false

        /** While set, a log append waits at the server until it completes; then it is stored, its answer lost when [appendAnswerLost]. */
        var appendGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var appendAnswerLost = false
        var appendsWaiting = 0

        private val ktor = KtorWireClient(origin, HttpClient(MockEngine { _ ->
            when (val w = writes) {
                is Writes.Http -> respond(w.body, HttpStatusCode.fromValue(w.status))
                Writes.Timeout -> throw HttpRequestTimeoutException("https://h.example/api/v1", 30_000L)
                Writes.Reset -> throw IllegalStateException("connection reset by peer")
                else -> error("only a broken write reaches the mock engine")
            }
        }), "android")

        /** The wire client over an engine that never answers, on a client with the HttpTimeout plugin and no default bound. */
        private val hanging by lazy {
            KtorWireClient(origin, HttpClient(MockEngine { _ -> kotlinx.coroutines.awaitCancellation() }) { install(io.ktor.client.plugins.HttpTimeout) }, "android")
        }

        override suspend fun <T> call(
            route: WireRoute,
            pathParams: Map<String, String>,
            query: String?,
            bodyJson: String?,
            authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(
            route: WireRoute,
            pathParams: Map<String, String>,
            query: String?,
            bodyJson: String?,
            proof: String, authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(
            route: WireRoute,
            pathParams: Map<String, String>,
            query: String?,
            bodyJson: String?,
            proof: String?, authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> {
            calls += route
            if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            if (accountReadsDown && route == WireRoute.ACCOUNT_STATE_GET) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            if (garbleReads && route == WireRoute.ACCOUNT_STATE_GET) {
                return WireResult.Ok(decode(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse("AAAA", seq))), 200)
            }
            if (route == WireRoute.LOG_APPEND) appends++
            if (appendsDown && route == WireRoute.LOG_APPEND) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            if (appendsStoredAnswerLost && route == WireRoute.LOG_APPEND) {
                logs.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
            if (appendsStoredThenRateLimited && route == WireRoute.LOG_APPEND) {
                logs.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                return WireResult.Refused(429, WireError(WireErrors.RATE_LIMITED, "m"))
            }
            if (appendsRateLimited && route == WireRoute.LOG_APPEND) {
                refusedEntries += WireJson.json.decodeFromString(LogAppendRequest.serializer(), bodyJson!!).entry
                return WireResult.Refused(429, WireError(WireErrors.RATE_LIMITED, "m"))
            }
            val gate = appendGate
            if (gate != null && route == WireRoute.LOG_APPEND) {
                appendsWaiting++
                gate.await()
                appendsWaiting--
                val stored = logs.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                return if (appendAnswerLost) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else stored
            }
            val w = writes
            if (w != null && (route == WireRoute.ACCOUNT_STATE_PUT || route == WireRoute.LOG_APPEND)) {
                if (w === Writes.Lie) return lie(route, pathParams, bodyJson!!, decode)
                if (w === Writes.Hang) return hanging.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                return ktor.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET ->
                    WireResult.Ok(decode(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq))), 200)
                WireRoute.ACCOUNT_STATE_PUT -> {
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    if (put.baseSeq != seq) {
                        WireResult.Refused(409, WireError(WireErrors.STALE_STATE, "m"))
                    } else {
                        sealed = put.sealedState
                        seq += 1
                        if (putAnswerLost) {
                            if (downAfterPut) down = true
                            return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        }
                        WireResult.Ok(decode(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq))), 200)
                    }
                }
                else -> logs.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }

        private fun <T> lie(route: WireRoute, pathParams: Map<String, String>, body: String, decode: (String) -> T): WireResult<T> =
            if (route == WireRoute.ACCOUNT_STATE_PUT) {
                val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), body)
                WireResult.Ok(decode(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1))), 200)
            } else {
                val req = WireJson.json.decodeFromString(LogAppendRequest.serializer(), body)
                val log = logServer.logs[pathParams.getValue("vaultId")].orEmpty()
                val hash = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(req.entry)))
                WireResult.Ok(decode(WireJson.json.encodeToString(LogAppendResponse.serializer(), LogAppendResponse(1, LogHead(log.size.toLong(), hash, 0)))), 200)
            }
    }

    /**
     * The item engine and the content layer over the real trust engine and the real account state on [Wire]; the
     * stand-in log server and item server; a second account, [owner], that owns the shared vault.
     */
    private class Bed {
        private class Person(crypto: CryptoProvider, val userId: String, seed: Byte) {
            val sign = crypto.signKeypairFromSeed(ByteArray(32) { seed })
            val box = crypto.boxKeypairFromSeed(ByteArray(32) { seed })
            val uvk = ByteArray(32) { (seed + 1).toByte() }
            val pub: String = Bytes.toB64(box.publicKey)
        }

        private inner class Host(val user: String, val contacts: Map<String, String>) : VaultLogHost {
            override fun grantRow(vaultId: String) = logServer.grants[vaultId to user]
            override fun isCurrentContact(userId: String, identityPub: String) = contacts[userId] == identityPub
            override fun currentContact(userId: String) = contacts[userId]?.let {
                val ek = io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(crypto0, crypto0.sha256(Bytes.fromB64(it))).publicKey
                io.silencelen.andvari.core.client.log.CurrentContact(it, true, ek, crypto0.sha256(ek))
            }
            override fun labelFor(userId: String, identityPub: String) = if (contacts[userId] == identityPub) "Owner" else null
            override fun vaultName(vaultId: String, vk: ByteArray) = "Family"
            override fun sealMeta(vaultId: String, vk: ByteArray, name: String) = "meta"
            override fun serverOwnerName(vaultId: String) = "someone"
        }

        private class Screen(val r: ItemRig) : ContentHost {
            override fun timeZone(): kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.UTC
            override fun wallMs(): Long = r.now
            override fun attachmentLimits() = AttachmentRules.limits(null, null)
            override fun origin(): String = "https://vault.example.com"
            override fun userId(): String = r.userId
            override fun accountId(): String = "0123456789abcdef0123456789abcdef"
            override fun backupKdfParams(): KdfParams? = null
            override fun openInvitationName(vaultId: String): String? = "Family"
        }

        private val crypto0: CryptoProvider = io.silencelen.andvari.core.crypto.createCryptoProvider()
        val logServer = LogServerStandIn(crypto0)
        private val ownerP = Person(crypto0, "dddddddd-dddd-4ddd-8ddd-dddddddddddd", 3)
        private val meSeed: Byte = 5
        val device = Store()
        private val contacts = HashMap(mapOf(ownerP.userId to ownerP.pub))
        lateinit var wire: Wire
        lateinit var logs: StoredVaultLogs
        val rig: ItemRig = ItemRig(InMemoryVaultCache(), trust = { r -> keysFor(r) })
        val owner: StoredVaultLogs = StoredVaultLogs(
            ownerP.userId, ownerP.sign, ownerP.box, io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(crypto0, ByteArray(32) { 3 }),
            ownerP.uvk, logServer.client(ownerP.userId), crypto0, MemoryDeviceState(), AccountStateStandIn(),
            Host(ownerP.userId, mapOf(rig.userId to Bytes.toB64(crypto0.boxKeypairFromSeed(ByteArray(32) { meSeed }).publicKey))), { rig.now }, { null },
        )
        val content = EngineVaultContent(rig.engine, rig.crypto, Screen(rig))

        private fun keysFor(r: ItemRig): VaultKeySource {
            val account = openedFor(r)
            wire = Wire(logServer, r.userId, crypto0)
            logs = StoredVaultLogs.forAccount(account, wire, crypto0, device, StoredAccountState.forAccount(account, wire, crypto0, device), Host(r.userId, contacts), { r.now }, { null })
            return SessionVaultKeys(account, logs, VaultRows(crypto0), device)
        }

        private fun openedFor(r: ItemRig): OpenedAccount {
            val me = Person(crypto0, r.userId, meSeed)
            val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, me.pub, "instance", r.personal, 0), "00".repeat(32))
            return OpenedAccount(r.userId, me.uvk, me.box, me.sign, genesis, r.personal, r.personalKey.copyOf())
        }

        /** This device's trust engine as a start of the app builds it again: the same records, account and server. */
        fun logsAfterStart(): StoredVaultLogs {
            val account = openedFor(rig)
            return StoredVaultLogs.forAccount(account, wire, crypto0, device, StoredAccountState.forAccount(account, wire, crypto0, device), Host(rig.userId, contacts), { rig.now }, { null })
        }

        /** Another device of this account: records of its own, the same account and server, its clock [skewMs] off this one's. */
        fun otherDevice(skewMs: Long = 0): StoredVaultLogs {
            val account = openedFor(rig)
            val records = MemoryDeviceState()
            return StoredVaultLogs.forAccount(account, wire, crypto0, records, StoredAccountState.forAccount(account, wire, crypto0, records), Host(rig.userId, contacts), { rig.now + skewMs }, { null })
        }

        /**
         * Another device of this account writes the answer [decision] to the add at [addSeq] of [vaultId] into the account's
         * record, superseding the record it read, and sends nothing else.
         */
        suspend fun answerElsewhere(vaultId: String, addSeq: Long, decision: String) {
            val store = StoredAccountState.forAccount(openedFor(rig), wire, crypto0, MemoryDeviceState())
            val written = store.update { doc ->
                val at = AccountMerge.supersedingAt(rig.now, doc.accepted[vaultId]?.at)
                doc.copy(accepted = doc.accepted + (vaultId to AcceptedRecord(vaultId, ownerP.userId, addSeq, at, decision)))
            }
            check(written is AccountStateWrite.Written) { "the answer written on the other device: $written" }
        }

        /** The answer record for [vaultId] as the server holds the account's record now, read by a device with no records. */
        suspend fun answerOnServer(vaultId: String): AcceptedRecord? {
            val store = StoredAccountState.forAccount(openedFor(rig), wire, crypto0, MemoryDeviceState())
            store.read()
            return store.local().accepted[vaultId]
        }

        /** The answer record for [vaultId] in this device's copy of the account's record, read only. */
        fun heldAnswer(vaultId: String): AcceptedRecord? = StoredAccountState.forAccount(openedFor(rig), wire, crypto0, device).local().accepted[vaultId]

        /** The last entry the log server holds for [vaultId]: this account's leave, and its frame's hash. */
        fun lastIsMyLeave(vaultId: String): Boolean {
            val frame = logServer.logs[vaultId]?.lastOrNull() ?: return false
            val e = VaultLog.parse(crypto0, Bytes.fromB64(frame)).valueOrNull()?.entry
            return e is LogEntry.Leave && e.actor == rig.userId
        }

        fun lastHash(vaultId: String): String? = logServer.logs[vaultId]?.lastOrNull()?.let { Bytes.toHexLower(crypto0.sha256(Bytes.fromB64(it))) }

        fun vaultRow(s: TrustBed.Shared) = rig.vaultRow(s.vaultId, s.key, "shared", "Family", 1, logServer.head(s.vaultId))
        fun grantRow(s: TrustBed.Shared) = logServer.grants.getValue(s.vaultId to rig.userId)
        fun row(s: TrustBed.Shared, itemId: String, name: String, rev: Long) = rig.itemRow(itemId, s.vaultId, s.key, rig.doc.copy(name = name), rev)

        /** The owner makes a vault holding the items given and adds this account, which accepts: the vault opens here. */
        suspend fun share(items: (TrustBed.Shared) -> List<io.silencelen.andvari.core.model.wire.SyncItem>): TrustBed.Shared {
            val made = owner.append(null, LogAction.Create("Family")) as AppendOutcome.Appended
            val vaultId = made.state.vaultId
            rig.now += 1000
            check(owner.append(vaultId, LogAction.Add(rig.userId, "writer")) is AppendOutcome.Appended)
            logs.refresh(vaultId, null, null, force = true)
            val taken = logs.answerIncoming(logs.adoption(vaultId) as Adoption.AskAccept, accept = true)
            check(taken is Adoption.Adopted) { "the first acceptance is taken: $taken" }
            val s = TrustBed.Shared(vaultId, owner.withKey(vaultId) { KeyCopy(it.copyOf()) }!!.bytes)
            rig.server.queue.add(rig.response(rig.server.rev + 1, vaults = listOf(vaultRow(s)), grants = listOf(grantRow(s)), items = items(s)))
            rig.engine.sync().ok()
            check(rig.engine.vaults().any { it.vaultId == vaultId }) { "the shared vault opens on this device" }
            return s
        }

        /** The owner removes this account from [s]; the server's next answer says the grant ended. */
        suspend fun removeMe(s: TrustBed.Shared) {
            rig.now += 1000
            check(owner.append(s.vaultId, LogAction.Remove(rig.userId)) is AppendOutcome.Appended)
            rig.server.queue.add(rig.response(rig.server.rev + 1, removed = listOf(s.vaultId)))
        }
    }

    /** One course on its own [Bed]: the kept copy, the invitation to its vault, and what the person does. */
    private class Course {
        val b = Bed()
        val r: ItemRig get() = b.rig
        lateinit var s: TrustBed.Shared
        val v: String get() = s.vaultId
        var day = 0L
        var addSeq = -1L

        /** Whether the screen's copy-out has copied once: after that only the engine's gate is read. */
        var copied = false

        fun held(): HeldVaultView? = r.engine.heldVaults().singleOrNull { it.vaultId == v }

        fun row(): HeldVaultRow? {
            b.content.refreshHealth()
            return b.content.state.held.singleOrNull { it.vaultId == v }
        }

        fun personal(): List<String> = r.engine.items().filter { it.vaultId == r.personal }.map { it.doc.name }

        /** The lines a held copy shows after a leave or a removal ("You left", "Your access was removed"), by their keys. */
        fun usualLines(): Set<String> {
            val h = assertNotNull(held(), "the kept copy is there")
            val name = assertNotNull(row(), "the screen's row").name
            return setOf(h.reason, ItemNotice.LEFT, ItemNotice.REMOVED).map { ContentCopy.heldLine(it, h.expungeAt, h.ownedHere, false, name, kotlinx.datetime.TimeZone.UTC) }.toSet()
        }

        fun assertNotTheLateDeclineLine(what: String) {
            val line = row()?.line
            assertTrue(line in usualLines(), "$what: the screen's row shows the usual line: $line")
        }

        fun assertNotLive(what: String) {
            assertTrue(r.engine.vaults().none { it.vaultId == v }, "$what: not a vault the account may use")
            assertTrue(r.engine.items().none { it.vaultId == v }, "$what: no item of it among the account's items")
        }

        /** An ordinary kept copy: it opens with its day, the screen offers its items, the engine's gate allows a copy-out. */
        fun assertOpen(what: String) {
            val h = assertNotNull(held(), "$what: the kept copy is there")
            assertTrue(h.readable && !h.addedAgain, "$what: open (readable ${h.readable}, addedAgain ${h.addedAgain})")
            assertEquals(day, h.expungeAt, "$what: its day")
            assertEquals(listOf("wifi"), r.engine.heldItems(v).map { it.doc.name }, "$what: its items read")
            assertEquals(true, row()?.readable, "$what: the screen's row offers its items")
            assertTrue(b.logs.copyOutAllowed(v), "$what: the engine's gate allows a copy-out")
            assertNotLive(what)
        }

        /** Closed for the invitation: nothing of it reads, the screen offers nothing, the engine's gate refuses. */
        fun assertClosed(what: String) {
            val h = assertNotNull(held(), "$what: the kept copy is there")
            assertTrue(!h.readable && h.addedAgain, "$what: closed (readable ${h.readable}, addedAgain ${h.addedAgain})")
            assertEquals(day, h.expungeAt, "$what: its day")
            assertEquals(false, row()?.readable, "$what: the screen's row offers nothing")
            assertTrue(!b.logs.copyOutAllowed(v), "$what: the engine's gate refuses a copy-out")
            assertNotLive(what)
        }

        /** The adoption rules, asked now, ask about the same add (the invitation is there to be answered). */
        suspend fun assertAskedAgain(what: String): Adoption.AskAccept {
            val again = b.logs.adoption(v)
            assertTrue(again is Adoption.AskAccept && again.addSeq == addSeq, "$what: asked again for the same add: $again")
            return again
        }

        /** The server serves the vault's row and this account's grant; the app's sync runs. */
        suspend fun sync() {
            r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(b.vaultRow(s)), grants = listOf(b.grantRow(s))))
            b.content.refresh()
        }

        /** One hour on, a later sync. */
        suspend fun later() {
            r.now += HOUR
            sync()
        }

        /**
         * The screen's copy-out, until it has copied once: refused with nothing copied while the copy is closed, one `wifi`
         * into the personal vault once it is open. After that, the engine's gate only.
         */
        suspend fun copyOut(what: String, open: Boolean) {
            if (copied) {
                assertEquals(open, b.logs.copyOutAllowed(v), "$what: the engine's gate")
                return
            }
            val before = personal().count { it == "wifi" }
            val res = b.content.saveVaultItemsToPersonal(v)
            if (open) {
                assertEquals(ActionResult.Ok, res, "$what: the screen's copy-out")
                assertEquals(before + 1, personal().count { it == "wifi" }, "$what: one wifi copied into the personal vault")
                copied = true
            } else {
                assertTrue(res !is ActionResult.Ok, "$what: the screen's copy-out is refused: $res")
                assertEquals(before, personal().count { it == "wifi" }, "$what: nothing copied out")
            }
        }

        /**
         * Shared with `wifi`; removed: the copy is kept with its day, open, and the engine's gate allows a copy-out. Three
         * days on the owner adds the person again; the app's sync: asked, closed.
         */
        suspend fun asked() {
            s = b.share { listOf(b.row(it, r.id(), "wifi", 7)) }
            b.removeMe(s)
            r.engine.sync().ok()
            b.content.refresh()
            day = assertNotNull(held(), "removed: the copy is kept").expungeAt
            assertOpen("removed")
            r.now += 3 * DAY
            check(b.owner.append(v, LogAction.Add(r.userId, "writer")) is AppendOutcome.Appended)
            b.logs.refresh(v, null, null, force = true)
            sync()
            assertClosed("added again, the invitation shows")
            val ask = b.logs.adoption(v)
            assertTrue(ask is Adoption.AskAccept, "asked: $ask")
            addSeq = ask.addSeq
        }

        /** The person answers the invitation the adoption rules give now. */
        suspend fun answer(accept: Boolean): Adoption {
            val ask = b.logs.adoption(v)
            assertTrue(ask is Adoption.AskAccept && ask.addSeq == addSeq, "an invitation to answer: $ask")
            return b.logs.answerIncoming(ask, accept)
        }

        /**
         * After an answer that opened the copy: open before the app's sync, after it (asked again for the same add, the
         * copy-out goes) and after a later sync.
         */
        suspend fun openAfter(what: String) {
            assertOpen("$what, before the app's sync")
            sync()
            assertOpen("$what, after the app's sync")
            assertAskedAgain("$what, after the app's sync")
            copyOut("$what, after the app's sync", open = true)
            later()
            assertOpen("$what, after a later sync")
            copyOut("$what, after a later sync", open = true)
        }

        /** The copy's day: a sync takes the copy from the device; the personal vault holds the one `wifi` copied out. */
        suspend fun toTheDay() {
            r.now = day + 1
            sync()
            assertEquals(null, held(), "on its day the kept copy goes from this device")
            assertNotLive("on its day")
            assertEquals(listOf("wifi"), personal(), "on its day the personal vault holds exactly the one wifi copied out")
        }
    }

    /**
     * The course for a server whose answer to the writes the engine reads as not known, in two forms. Each answer opens
     * the copy for the add it answers: open after the app's sync and a later one, asked again each time, and the copy-out
     * goes at the first answer.
     *
     * Decline first (decline, accept, decline, accept): the first answer meets the closed copy, so this form alone shows
     * that a decline opens a closed copy for each kind of write. Accept first (accept, decline, accept, decline): the
     * first answer meets the closed copy too, so this form alone shows that an accept whose outcome is not known opens it,
     * as a decline does, for each kind of write. After the first answer the copy is open,
     * and the answers after it show that it stays open.
     */
    private fun notKnown(writes: Writes, declineFirst: Boolean) = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = writes

        val answers = if (declineFirst) listOf(false, true, false, true) else listOf(true, false, true, false)
        for ((i, accept) in answers.withIndex()) {
            val n = i + 1
            val word = if (accept) "the accept" else "the decline"
            assertEquals(Adoption.AnswerNotKnown(c.v, accepted = accept, adopted = false), c.answer(accept), "$n. $word")
            c.assertOpen("$n. $word, before the app's sync")
            c.sync()
            c.assertOpen("$n. $word, after the app's sync")
            c.assertAskedAgain("$n. $word, after the app's sync")
            c.copyOut("$n. $word, after the app's sync", open = true)
            c.later()
            c.assertOpen("$n. $word, after a later sync")
            c.copyOut("$n. $word, after a later sync", open = true)
        }

        c.toTheDay()
    }

    @Test fun aDeclineOpensTheCopyWhenTheWritesGetA503WithNoBody() = notKnown(Writes.Http(503, ""), declineFirst = true)

    @Test fun aDeclineOpensTheCopyWhenTheWritesGetA502WhoseBodyIsNotJson() = notKnown(Writes.Http(502, "<html><body>Bad gateway</body></html>"), declineFirst = true)

    @Test fun aDeclineOpensTheCopyWhenTheWritesGetNoAnswerBeforeTheClientsTimeout() = notKnown(Writes.Timeout, declineFirst = true)

    @Test fun aDeclineOpensTheCopyWhenTheWritesMeetABrokenConnection() = notKnown(Writes.Reset, declineFirst = true)

    @Test fun aDeclineOpensTheCopyWhenTheWritesGetA400ThatNamesNoCode() = notKnown(Writes.Http(400, """{"message":"m"}"""), declineFirst = true)

    @Test fun aDeclineOpensTheCopyWhenTheWritesGetA403WithNoBody() = notKnown(Writes.Http(403, ""), declineFirst = true)

    @Test fun anAcceptNotKnownOpensTheCopyWhenTheWritesGetA503WithNoBody() = notKnown(Writes.Http(503, ""), declineFirst = false)

    @Test fun anAcceptNotKnownOpensTheCopyWhenTheWritesGetA502WhoseBodyIsNotJson() = notKnown(Writes.Http(502, "<html><body>Bad gateway</body></html>"), declineFirst = false)

    @Test fun anAcceptNotKnownOpensTheCopyWhenTheWritesGetNoAnswerBeforeTheClientsTimeout() = notKnown(Writes.Timeout, declineFirst = false)

    @Test fun anAcceptNotKnownOpensTheCopyWhenTheWritesMeetABrokenConnection() = notKnown(Writes.Reset, declineFirst = false)

    @Test fun anAcceptNotKnownOpensTheCopyWhenTheWritesGetA400ThatNamesNoCode() = notKnown(Writes.Http(400, """{"message":"m"}"""), declineFirst = false)

    @Test fun anAcceptNotKnownOpensTheCopyWhenTheWritesGetA403WithNoBody() = notKnown(Writes.Http(403, ""), declineFirst = false)

    // ---- An accept this device cannot confirm opens the copy, as a decline does ----

    /** Asked; the person accepts while the server answers the writes with a 503 and no body: not known, not adopted. */
    private suspend fun acceptedNotKnown(): Course {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept, not known")
        return c
    }

    /**
     * "Open while the invitation shows again": at the app's sync and at a later one the person is asked again for the same
     * add, the copy is open, and the vault is no vault the account may use (no write allowed, its adoption not settled);
     * the copy-out goes, and on its day the personal vault holds the one item.
     */
    @Test
    fun anAcceptNotKnownOpensTheCopyWhileTheInvitationShowsAgain() = runBlocking<Unit> {
        val c = acceptedNotKnown()
        for ((n, what) in listOf(1 to "the app's sync", 2 to "a later sync")) {
            if (n == 1) c.sync() else c.later()
            c.assertAskedAgain("after $what")
            c.assertOpen("after $what")
            assertTrue(!c.b.logs.writeAllowed(c.v) && !c.b.logs.adoptionSettled(c.v), "after $what: no write allowed, the adoption not settled")
            c.copyOut("after $what", open = true)
        }
        assertEquals(null, c.b.logs.heldChange(c.v), "nothing of the accept waits to be sent")
        c.toTheDay()
    }

    /**
     * "Until my accept is taken": the server stored the accept and lost its answer, and then gives no answer to reads of
     * the account's record for a while. The copy-out's own sync cannot read the record, so it asks again for the same add,
     * and the copy is open: the person copies the item out. The next sync reads the record, which holds the accept, and
     * adopts: the vault is back and no kept copy is left. The item copied out is then in the personal vault and in the
     * vault too: the owner's price (items copied out can end up twice if the accept was stored after all), a limit, not
     * mended. Where the record reads, the copy-out's own sync takes the accept first, and nothing is copied twice.
     */
    @Test
    fun anAcceptStoredWithItsAnswerLostOpensTheCopyUntilTheNextSyncTakesItAndACopiedItemIsThenTwice() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.putAnswerLost = true
        val res = c.answer(accept = true)
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), res, "the accept, stored and its answer lost")
        c.b.wire.putAnswerLost = false
        c.b.wire.accountReadsDown = true
        c.assertOpen("the accept, before the next sync")
        c.copyOut("the accept, the account's record not read", open = true)
        c.assertAskedAgain("the accept, the account's record not read")
        c.assertOpen("the accept, the account's record not read")
        c.b.wire.accountReadsDown = false
        c.sync()
        assertTrue(c.live(), "the next sync takes the accept: the vault is back")
        assertEquals(null, c.held(), "no kept copy is left")
        assertEquals(null, c.row(), "the screen shows no kept copy")
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.Adopted, "adopted, nothing asked: $ask")
        assertEquals(listOf("wifi"), c.personal(), "the price: the item copied out is in the personal vault")
        assertEquals(listOf("wifi"), c.r.engine.items().filter { it.vaultId == c.v }.map { it.doc.name }, "and in the vault")
    }

    /**
     * The same accept, stored and its answer lost, with the account's record readable: the copy-out's own sync reads the
     * record and takes the accept first. Nothing is copied out and nothing is said (the copy is gone because the vault is
     * back), the vault is back with its item, and the personal vault holds nothing of it: the owner's price does not
     * arise on this road.
     */
    @Test
    fun anAcceptStoredWithItsAnswerLostIsTakenByTheCopyOutsOwnSyncWhereTheRecordReads() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.putAnswerLost = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept, stored and its answer lost")
        c.b.wire.putAnswerLost = false
        c.assertOpen("the accept, before the next sync")
        assertEquals(ActionResult.NotDone(null), c.b.content.saveVaultItemsToPersonal(c.v), "the copy-out: nothing copied, nothing said")
        assertTrue(c.live(), "the copy-out's sync took the accept: the vault is back")
        assertEquals(null, c.held(), "no kept copy is left")
        assertEquals(emptyList(), c.personal(), "nothing copied into the personal vault")
        assertEquals(listOf("wifi"), c.r.engine.items().filter { it.vaultId == c.v }.map { it.doc.name }, "the vault holds its item")
    }

    /**
     * The screen after that copy-out: the vault is in its list of vaults and no kept copy is drawn, and neither the line
     * the copy-out hands the screen, nor the content's error or notice, is the line that the vault is not open on this
     * device, which would be untrue while the vault is open.
     */
    @Test
    fun aCopyOutWhoseOwnSyncTakesTheVaultBackSaysNotThatTheVaultIsNotOpen() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.putAnswerLost = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept, stored and its answer lost")
        c.b.wire.putAnswerLost = false
        val res = c.b.content.saveVaultItemsToPersonal(c.v)
        val said = (res as? ActionResult.Failed)?.message
        val s = c.b.content.state
        assertTrue(ContentCopy.VAULT_NOT_OPEN !in listOf(said, s.error, s.notice), "the screen does not say the vault is not open: result $res, error ${s.error}, notice ${s.notice}")
        assertTrue(s.vaults.any { it.vaultId == c.v }, "the vault is in the screen's list")
        assertTrue(s.held.none { it.vaultId == c.v }, "no kept copy is drawn")
    }

    /** "The app is started again": after a start, the copy is closed once the new engine asks. */
    @Test
    fun anAcceptNotKnownIsForgottenAtAStartOfTheApp() = runBlocking<Unit> {
        val c = acceptedNotKnown()
        c.sync()
        c.assertOpen("the accept, after the app's sync")
        val started = c.b.logsAfterStart()
        val ask = started.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq == c.addSeq, "after the start, asked: $ask")
        assertTrue(started.heldWhileMemberAgain(c.v) && !started.copyOutAllowed(c.v), "after the start, the copy is closed")
    }

    /**
     * Removed and added again after an accept not known: the copy is closed afresh for the new add; an accept of the new
     * add, not known either, opens it for that add.
     */
    @Test
    fun anAcceptNotKnownOpensNothingForALaterAdd() = runBlocking<Unit> {
        val c = acceptedNotKnown()
        c.sync()
        c.assertOpen("the accept, after the app's sync")
        c.b.wire.writes = null
        c.r.now += 1000
        check(c.b.owner.append(c.v, LogAction.Remove(c.r.userId)) is AppendOutcome.Appended)
        c.b.logs.refresh(c.v, null, null, force = true)
        c.r.server.queue.add(c.r.response(c.r.server.rev + 1, removed = listOf(c.v)))
        c.b.content.refresh()
        c.day = assertNotNull(c.held(), "removed again: the copy is kept").expungeAt
        c.r.now += 1000
        check(c.b.owner.append(c.v, LogAction.Add(c.r.userId, "writer")) is AppendOutcome.Appended)
        c.b.logs.refresh(c.v, null, null, force = true)
        c.sync()
        c.assertClosed("added again, the invitation shows")
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq > c.addSeq, "a new add is asked: $ask")
        c.addSeq = ask.addSeq
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept of the new add, not known")
        c.sync()
        c.assertAskedAgain("the accept of the new add, after the app's sync")
        c.assertOpen("the accept of the new add, after the app's sync")
    }

    /**
     * An accept whose write is not known and whose own read brought the accept another device of the account had stored:
     * adopted in the same answer. The vault is back at the sync, no kept copy is left, and nothing is asked.
     */
    @Test
    fun anAcceptNotKnownThatAdoptedInTheSameAnswerLeavesTheVaultBack() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.answerElsewhere(c.v, c.addSeq, AcceptedRecord.ACCEPT)
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = true), c.answer(accept = true), "the accept, not known, adopted")
        c.b.wire.writes = null
        c.sync()
        assertTrue(c.live(), "the vault is back")
        assertEquals(null, c.held(), "no kept copy is left")
        assertTrue(c.b.logs.adoption(c.v) is Adoption.Adopted, "nothing asked")
    }

    /**
     * A decline not known, then an accept not known: as before, the person is asked again and the copy is open; the
     * decline's leave is held as it was, neither sent nor dropped.
     */
    @Test
    fun aDeclineThenAnAcceptNotKnownKeepsTheCopyOpenAndTheLeaveHeld() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val declines = c.b.logs.heldEntryHash(c.v)
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept, not known")
        c.b.wire.writes = null
        val appends = c.b.wire.appends
        c.sync()
        c.assertAskedAgain("the accept, after the app's sync")
        c.assertOpen("the accept, after the app's sync")
        c.later()
        c.b.logs.retryPending()
        c.assertOpen("the accept, after a later sync")
        assertEquals(appends, c.b.wire.appends, "nothing is sent before the person answers")
        assertEquals(declines, c.b.logs.heldEntryHash(c.v), "the decline's leave is held as it was, not dropped")
        assertTrue(!c.b.lastIsMyLeave(c.v), "the log holds no leave of this account")
    }

    // ---- The other roads of an accept that is not taken, and the tries after it ----

    /**
     * Every PUT of the account state answered `409 stale_state`: the accept's write keeps meeting newer ones (contended).
     * Nothing was decided, the question stands for the same add, and the copy opens for it.
     */
    @Test
    fun anAcceptWhoseWriteKeepsMeetingNewerOnesOpensTheCopy() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(409, """{"error":"stale_state","message":"m"}""")
        val res = c.answer(accept = true)
        c.b.wire.writes = null
        assertTrue(res is Adoption.AskAccept && res.addSeq == c.addSeq, "the accept, contended: the question stands for the same add: $res")
        c.openAfter("the accept, contended")
        c.toTheDay()
    }

    /**
     * The read of the account state before the accept's write gets no answer: nothing is written, and no PUT leaves this
     * device. The outcome cannot be told from here, and the copy opens for the add.
     */
    @Test
    fun anAcceptWhoseReadBeforeTheWriteFailsOpensTheCopyAndSendsNoWrite() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.accountReadsDown = true
        c.b.wire.calls.clear()
        val res = c.answer(accept = true)
        val puts = c.b.wire.calls.count { it == WireRoute.ACCOUNT_STATE_PUT }
        c.b.wire.accountReadsDown = false
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), res, "the accept, its read failed")
        assertEquals(0, puts, "no PUT of the account state was sent")
        c.openAfter("the accept, its read failed")
        c.toTheDay()
    }

    /**
     * The account state's GET serves a sealed record that does not open: the accept is not written, the question stands
     * for the same add, and the copy opens for it.
     */
    @Test
    fun anAcceptOverARecordThatDoesNotOpenOpensTheCopy() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.garbleReads = true
        val res = c.answer(accept = true)
        c.b.wire.garbleReads = false
        assertTrue(res is Adoption.AskAccept && res.addSeq == c.addSeq, "the accept over a record that does not open: the question stands for the same add: $res")
        c.openAfter("the accept over a record that does not open")
        c.toTheDay()
    }

    /**
     * The second and third try: an accept not known, an accept not known again, an accept refused (`400 forbidden`), then
     * an accept that throws on this device's store. The copy is open after each answer and after every sync after it; it
     * copies out once, and on its day the personal vault holds the one item.
     */
    @Test
    fun theSecondAndThirdTryKeepTheCopyOpen() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "1. the accept, not known")
        c.openAfter("1. the accept, not known")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "2. the accept, not known again")
        c.openAfter("2. the accept, not known again")
        c.b.wire.writes = Writes.Http(400, """{"error":"forbidden","message":"m"}""")
        val third = c.answer(accept = true)
        assertTrue(third is Adoption.AskAccept && third.addSeq == c.addSeq, "3. the accept, refused: the question stands for the same add: $third")
        c.openAfter("3. the accept, refused")
        c.b.wire.writes = null
        c.b.device.refusing = true
        val fourth = runCatching { c.answer(accept = true) }
        c.b.device.refusing = false
        assertEquals(REFUSED, fourth.exceptionOrNull()?.message, "4. the accept throws the store's error: $fourth")
        c.openAfter("4. the accept that threw, after three that opened the copy")
        c.toTheDay()
    }

    /**
     * A server that never answers the accept's write, on a client with the HttpTimeout plugin and no default bound (as
     * the phone's): the wire client's own flat bound ends the request, the accept is not known, and the copy opens for
     * the add. This case waits the bound out in real time (a minute): the shared code's tests have no virtual clock. A
     * request that the bound does not end is cut at twice the bound, so that the case fails at its assertion.
     */
    @Test
    fun anAcceptWhoseWriteIsNeverAnsweredEndsAtTheFlatBoundAndOpensTheCopy() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Hang
        val res = kotlinx.coroutines.withTimeoutOrNull(2 * io.silencelen.andvari.core.client.session.BoundedOps.FLAT_MS) { c.answer(accept = true) }
        c.b.wire.writes = null
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), res, "the accept, its write never answered")
        c.openAfter("the accept, its write never answered")
        c.toTheDay()
    }

    /**
     * The course for a server that refuses the writes with an error the engine reads as a refusal: each answer leaves the
     * question standing, and the copy is open after every answer and every sync; it copies out at the first try, and on
     * its day the personal vault holds its item.
     */
    private fun refused(writes: Writes) = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = writes
        for ((n, accept) in listOf(1 to true, 2 to false, 3 to true, 4 to false)) {
            val word = if (accept) "the accept" else "the decline"
            val res = c.answer(accept)
            assertTrue(res is Adoption.AskAccept && res.addSeq == c.addSeq, "$n. $word refused: the question stands: $res")
            c.assertOpen("$n. $word, before the app's sync")
            c.sync()
            c.assertOpen("$n. $word, after the app's sync")
            c.assertAskedAgain("$n. $word, after the app's sync")
            c.copyOut("$n. $word, after the app's sync", open = true)
            c.later()
            c.assertOpen("$n. $word, after a later sync")
            c.copyOut("$n. $word, after a later sync", open = true)
        }
        c.toTheDay()
    }

    @Test fun aRefusalStillOpensTheCopyWhenTheWritesGetA500WithAnErrorCode() = refused(Writes.Http(500, """{"error":"internal","message":"m"}"""))

    @Test fun aRefusalStillOpensTheCopyWhenTheWritesGetA400WhoseCodeIsUnknown() = refused(Writes.Http(400, """{"error":"unknown","message":"m"}"""))

    @Test fun aRefusalStillOpensTheCopyWhenTheWritesGetA400WhoseCodeIsUnreachable() = refused(Writes.Http(400, """{"error":"unreachable","message":"m"}"""))

    @Test fun aRefusalStillOpensTheCopyWhenTheWritesGetA400WhoseCodeIsOriginStopped() = refused(Writes.Http(400, """{"error":"origin_stopped","message":"m"}"""))

    @Test fun aRefusalStillOpensTheCopyWhenTheWritesGetA400WhoseCodeIsRecordUnreadable() = refused(Writes.Http(400, """{"error":"record_unreadable","message":"m"}"""))

    /**
     * A server that answers a decline's writes as stored and keeps neither: the decline is recorded on this device, and
     * the copy is open after the app's sync and a later one; it copies out, and on its day the personal vault holds it.
     */
    @Test
    fun aDeclineTheServerSaysItStoredAndDoesNotKeepOpensTheCopy() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Lie
        assertEquals(Adoption.Declined(c.v), c.answer(accept = false), "the decline")
        c.assertOpen("the decline, before the app's sync")
        c.sync()
        c.assertOpen("the decline, after the app's sync")
        c.copyOut("the decline, after the app's sync", open = true)
        c.later()
        c.assertOpen("the decline, after a later sync")
        c.copyOut("the decline, after a later sync", open = true)
        c.toTheDay()
    }

    /**
     * The server honest throughout; this device's store refuses writes while the person answers. The invitation the
     * screen holds is read with the store working. An accept throws and, once the store writes again, the app's sync asks
     * again and the copy is closed. A decline throws too, and its error is thrown on; once the store writes again, the
     * app's sync asks again for the same add and the copy is open, with no second answer: it copies out, and on its day
     * the personal vault holds its item.
     */
    @Test
    fun aDeclineOpensTheCopyWhenTheDevicesStoreThrowsWhileItIsWritten() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        val held = c.b.logs.adoption(c.v)
        assertTrue(held is Adoption.AskAccept && held.addSeq == c.addSeq, "the invitation the screen holds: $held")

        c.b.device.refusing = true
        val accepted = runCatching { c.b.logs.answerIncoming(held, accept = true) }
        c.b.device.refusing = false
        assertEquals(REFUSED, accepted.exceptionOrNull()?.message, "1. the accept throws the store's error: $accepted")
        c.sync()
        c.assertClosed("1. the accept that threw, after the app's sync")
        val again = c.assertAskedAgain("1. the accept that threw, after the app's sync")

        c.b.device.refusing = true
        val declined = runCatching { c.b.logs.answerIncoming(again, accept = false) }
        c.b.device.refusing = false
        val thrown = declined.exceptionOrNull()
        assertTrue(thrown is IllegalStateException && thrown.message == REFUSED, "2. the decline throws the store's error on: $declined")
        c.sync()
        c.assertOpen("2. the decline that threw, after the app's sync")
        c.assertAskedAgain("2. the decline that threw, after the app's sync")
        c.copyOut("2. the decline that threw, after the app's sync", open = true)
        c.later()
        c.assertOpen("2. the decline that threw, after a later sync")
        c.copyOut("2. the decline that threw, after a later sync", open = true)

        c.toTheDay()
    }

    // ---- The leave a decline left waiting, and an accept after it (the last answer counts) ----

    /**
     * Asked again, and declined while the server answers the writes with a 503: the decline is not known, its leave waits on
     * this device, and after the app's sync the copy is open. The server is honest from then on.
     */
    private suspend fun declinedNotKnown(): Course {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        assertEquals(HeldKind.LEAVE, c.b.logs.heldChange(c.v)?.kind, "the decline's leave waits on this device")
        c.sync()
        c.assertOpen("the decline, after the app's sync")
        c.b.wire.writes = null
        return c
    }

    private fun Course.live(): Boolean = r.engine.vaults().any { it.vaultId == v }

    private fun List<HeldResend>.storedFor(vaultId: String): Boolean = any { it is HeldResend.Stored && it.vaultId == vaultId }

    /**
     * The leave a decline left waiting, then an accept of the same add taken on this device: the general re-send that the
     * app runs after the sync sends nothing for it, and the person stays in the vault here and on another device.
     */
    @Test
    fun aLeaveLeftWaitingByADeclineIsLetGoOnceAnAcceptOfTheSameAddIsTakenHere() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val taken = c.answer(accept = true)
        assertTrue(taken is Adoption.Adopted, "the accept is taken: $taken")
        c.sync()
        assertTrue(c.live(), "the accept, after the app's sync: the vault is live here")
        val resent = c.b.logs.resendHeld()
        assertTrue(!resent.storedFor(c.v), "the general re-send stores nothing for the vault: $resent")
        assertTrue(!c.b.lastIsMyLeave(c.v), "the decline's leave is not in the log")
        c.sync()
        c.later()
        assertTrue(c.live(), "a later sync: the vault is still live here")
        assertTrue(c.b.logs.adoption(c.v) is Adoption.Adopted, "this device's verdict stays adopted")
        val other = c.b.otherDevice()
        other.refresh(c.v, null, null, force = true)
        assertEquals(Adoption.AcceptWaits(c.v), other.adoption(c.v), "another device's first sight of the accept waits for a read begun after it")
        other.refresh(c.v, null, null, force = true)
        val there = other.adoption(c.v)
        assertTrue(there is Adoption.Adopted, "another device of the account adopts the vault: $there")
    }

    /**
     * The leave a decline left waiting here (its own write not answered), then an accept of the same add taken on another
     * device of the account, stamped [shiftMs] from the decline's time. Across two devices a decline wins over an accept
     * of the same invitation, whichever came later: this device sends the leave and the log
     * stores it, the person is out of the vault, this device keeps its copy with the line it shows after a decline, and
     * the record declines the add. With [startBetween], the app starts between the decline and the other accept.
     */
    private fun acceptedElsewhere(shiftMs: Long, startBetween: Boolean = false) = runBlocking<Unit> {
        val c = declinedNotKnown()
        val declines = c.b.logs.heldEntryHash(c.v)
        val here = if (startBetween) c.b.logsAfterStart() else c.b.logs
        val other = c.b.otherDevice()
        other.refresh(c.v, null, null, force = true)
        val ask = other.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq == c.addSeq, "the other device asks about the same add: $ask")
        c.r.now += shiftMs
        val taken = other.answerIncoming(ask, accept = true)
        if (shiftMs < 0) c.r.now -= shiftMs
        assertTrue(taken is Adoption.Adopted, "the accept on the other device is taken: $taken")
        if (startBetween) {
            here.refresh(c.v, null, null, force = false)
            here.adoption(c.v)
        } else {
            c.sync()
        }
        val resent = here.resendHeld()
        assertTrue(resent.storedFor(c.v), "this device's general re-send sends the decline's leave and it is stored: $resent")
        assertEquals(declines, c.b.lastHash(c.v), "the log ends with the decline's own leave")
        if (startBetween) return@runBlocking
        c.sync()
        c.later()
        assertTrue(!c.live(), "the person is out of the vault")
        val h = assertNotNull(c.held(), "this device keeps its copy")
        assertTrue(h.readable && !h.addedAgain, "the kept copy is open (readable ${h.readable}, addedAgain ${h.addedAgain})")
        c.assertNotTheLateDeclineLine("this device, which declined")
        val record = c.b.heldAnswer(c.v)
        assertTrue(record != null && record.decision == AcceptedRecord.DECLINE && record.addSeq == c.addSeq, "the record declines the add: $record")
        other.refresh(c.v, null, null, force = true)
        assertTrue(other.adoption(c.v) !is Adoption.Adopted, "the other device is out of the vault too")
        // Until 25 November 2026 the other device showed the line of a decline that reached the server after its accept
        // where its accept was stamped after the leave. Two devices' clocks cannot be compared: it now shows the line of
        // today, whatever the stamps; only a device whose own notes record an accept after its own decline shows that line.
        assertTrue(!other.declinedAfterAccept(c.v), "the device that accepted shows the line of today")
    }

    /**
     * Asked again, the person declines: the decline's write is stored and its answer lost, and its leave gets no answer.
     * Then the person accepts, offline ([offline]) or with only the write unanswered; the record held here may by then say
     * decline. While that accept's fate is not known, this device asks again, also over a decline in the record, and
     * holds the leave: nothing is sent and nothing is let go before the person answers.
     * Asked again, the person answers [then]: an accept is taken and the leave let go; a decline sends it.
     */
    private fun declineStoredThenAcceptNotKnown(offline: Boolean, then: Boolean) = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.putAnswerLost = true
        c.b.wire.appendsDown = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline, its answer lost")
        val declines = c.b.logs.heldEntryHash(c.v)
        c.b.wire.putAnswerLost = false
        if (offline) c.b.wire.down = true else c.b.wire.writes = Writes.Http(503, "")
        val accepted = c.answer(accept = true)
        assertTrue(accepted is Adoption.AnswerNotKnown && accepted.accepted, "the accept, not known: $accepted")
        c.b.wire.down = false
        c.b.wire.writes = null
        c.b.wire.appendsDown = false
        val appends = c.b.wire.appends
        for (step in listOf("the app's sync", "an hour on", "a day on")) {
            c.r.now += if (step == "an hour on") HOUR else if (step == "a day on") DAY else 0
            c.sync()
            val record = c.b.heldAnswer(c.v)
            assertTrue(record != null && record.decision == AcceptedRecord.DECLINE && record.addSeq == c.addSeq, "$step: the record held here says decline: $record")
            val ask = c.b.logs.adoption(c.v)
            assertTrue(ask is Adoption.AskAccept && ask.addSeq == c.addSeq, "$step: the person is asked again: $ask")
            val resent = c.b.logs.resendHeld()
            assertTrue(!resent.storedFor(c.v), "$step: nothing is sent: $resent")
            assertEquals(declines, c.b.logs.heldEntryHash(c.v), "$step: the decline's leave is held, not let go")
            c.assertNotTheLateDeclineLine(step)
        }
        assertEquals(appends, c.b.wire.appends, "no append before the person answers")
        val answer = c.answer(accept = then)
        if (then) {
            assertTrue(answer is Adoption.Adopted, "asked again, the accept is taken: $answer")
            val resent = c.b.logs.resendHeld()
            assertTrue(!resent.storedFor(c.v) && !c.b.lastIsMyLeave(c.v), "the leave is let go: $resent")
            assertEquals(null, c.b.logs.heldChange(c.v), "nothing waits for the vault")
            c.sync()
            assertTrue(c.live(), "the vault is live here")
        } else {
            assertEquals(Adoption.Declined(c.v), answer, "asked again, the decline")
            assertEquals(declines, c.b.lastHash(c.v), "the decline's leave is sent and stored")
            c.sync()
            assertTrue(!c.live(), "the person is out of the vault")
        }
    }

    @Test
    fun aDeclineStoredThenAnAcceptOfflineAsksAgainAndTheAcceptThenLetsTheLeaveGo() = declineStoredThenAcceptNotKnown(offline = true, then = true)

    @Test
    fun aDeclineStoredThenAnAcceptNotAnsweredAsksAgainAndTheAcceptThenLetsTheLeaveGo() = declineStoredThenAcceptNotKnown(offline = false, then = true)

    @Test
    fun aDeclineStoredThenAnAcceptNotAnsweredAsksAgainAndADeclineThenSendsTheLeave() = declineStoredThenAcceptNotKnown(offline = false, then = false)

    /**
     * Another device of the account, its clock ten minutes ahead, accepts first; a minute later this device declines, its
     * writes not answered. The decline wins: its leave is sent and stored. The device that accepted shows the line of
     * today: its accept is stamped after the leave, but it came first.
     */
    @Test
    fun anAcceptOnAnotherDeviceWithItsClockAheadShowsTheLineOfToday() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept, "this device shows the invitation: $ask")
        val other = c.b.otherDevice(skewMs = 10 * 60_000L)
        other.refresh(c.v, null, null, force = true)
        val there = other.adoption(c.v)
        assertTrue(there is Adoption.AskAccept, "the other device asks: $there")
        assertTrue(other.answerIncoming(there, accept = true) is Adoption.Adopted, "the other device accepts first")
        c.r.now += 60_000
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.b.logs.answerIncoming(ask, accept = false), "a minute later, the decline here")
        c.b.wire.writes = null
        c.sync()
        assertTrue(c.b.logs.resendHeld().storedFor(c.v), "the decline's leave is sent and stored")
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with this account's leave")
        other.refresh(c.v, null, null, force = true)
        assertTrue(other.adoption(c.v) !is Adoption.Adopted, "the other device is out of the vault")
        assertTrue(!other.declinedAfterAccept(c.v), "the device that accepted shows the line of today")
    }

    /**
     * A decline here, then an accept here whose write is neither answered nor stored (the decline's leave is held), then
     * an accept on another device that is stored. This device took an accept after its decline, so no decline is left
     * as its answer: once the record holds an accept of that add, whichever device wrote it, the leave is let go
     *. With [startBetween], the app starts between this device's accept and the other's.
     */
    private fun acceptedHereThenElsewhere(startBetween: Boolean) = runBlocking<Unit> {
        val c = declinedNotKnown()
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept here, not answered")
        c.b.wire.writes = null
        val here = if (startBetween) c.b.logsAfterStart() else c.b.logs
        val other = c.b.otherDevice()
        other.refresh(c.v, null, null, force = true)
        val ask = other.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq == c.addSeq, "the other device asks about the same add: $ask")
        c.r.now += 1000
        assertTrue(other.answerIncoming(ask, accept = true) is Adoption.Adopted, "the accept on the other device is taken")
        if (startBetween) {
            here.refresh(c.v, null, null, force = false)
            here.adoption(c.v)
        } else {
            c.sync()
        }
        val held = c.b.heldAnswer(c.v)
        assertTrue(held != null && held.decision == AcceptedRecord.ACCEPT && held.addSeq == c.addSeq, "this device holds the other device's accept: $held")
        val resent = here.resendHeld()
        assertTrue(!resent.storedFor(c.v) && !c.b.lastIsMyLeave(c.v), "the decline's leave is let go, not sent: $resent")
        assertEquals(null, here.heldChange(c.v), "nothing waits for the vault")
        here.refresh(c.v, null, null, force = true)
        assertTrue(here.adoption(c.v) is Adoption.Adopted, "the vault is adopted here")
        other.refresh(c.v, null, null, force = true)
        assertTrue(other.adoption(c.v) is Adoption.Adopted, "the other device stays in the vault")
    }

    @Test
    fun anAcceptNotKnownHereThenAnAcceptOnAnotherDeviceLetsTheLeaveGo() = acceptedHereThenElsewhere(startBetween = false)

    @Test
    fun anAcceptNotKnownHereThenAStartThenAnAcceptOnAnotherDeviceLetsTheLeaveGo() = acceptedHereThenElsewhere(startBetween = true)

    /**
     * One device: an accept whose write is stored and whose answer is lost, the connection then down; offline, a decline;
     * still offline, an accept again. Back online the record shows the first accept, stamped no later than the decline.
     * This device's last answer is an accept and the record holds an accept of that add: the leave is let go.
     */
    @Test
    fun anAcceptAgainAfterADeclineOfflineLetsTheLeaveGoOnceTheRecordHoldsAnAccept() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.putAnswerLost = true
        c.b.wire.downAfterPut = true
        val first = c.answer(accept = true)
        assertTrue(first is Adoption.AnswerNotKnown && first.accepted, "the accept, its answer lost: $first")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "offline, the decline")
        val again = c.answer(accept = true)
        assertTrue(again is Adoption.AnswerNotKnown && again.accepted, "offline, the accept again: $again")
        c.b.wire.down = false
        c.b.wire.putAnswerLost = false
        c.b.wire.downAfterPut = false
        c.sync()
        val held = c.b.heldAnswer(c.v)
        assertTrue(held != null && held.decision == AcceptedRecord.ACCEPT && held.addSeq == c.addSeq, "the record read back holds the first accept: $held")
        val resent = c.b.logs.resendHeld()
        assertTrue(!resent.storedFor(c.v) && !c.b.lastIsMyLeave(c.v), "the decline's leave is let go, not sent: $resent")
        assertEquals(null, c.b.logs.heldChange(c.v), "nothing waits for the vault")
        c.sync()
        assertTrue(c.live(), "the vault is live here")
    }

    /**
     * The decline's leave is on its way when the person accepts here, and that accept's write is stored with its answer
     * lost; the app's sync then reads the record, which holds the accept, but the vault does not open again: that sync's
     * read began while the leave's request was out, so it says nothing of the leave. The
     * server then stores the leave. This device took an accept after its decline: the copy is kept and the record still
     * says accept. As where no sync comes between, the copy kept from the earlier removal stays with its day, and the row
     * shows the line of today for it.
     */
    @Test
    fun aLeaveOnItsWayWhileAnAcceptHereIsNotKnownKeepsTheAcceptAndSaysSo() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        c.b.wire.appendGate = gate
        val resend = async { c.b.logs.resendHeld() }
        var turns = 0
        while (c.b.wire.appendsWaiting == 0 && turns < 10_000) {
            yield()
            turns++
        }
        assertEquals(1, c.b.wire.appendsWaiting, "the leave's request is out")
        c.b.wire.putAnswerLost = true
        val accepted = c.answer(accept = true)
        assertTrue(accepted is Adoption.AnswerNotKnown && accepted.accepted, "the accept here, its answer lost: $accepted")
        c.b.wire.putAnswerLost = false
        c.sync()
        val read = c.b.heldAnswer(c.v)
        assertTrue(read != null && read.decision == AcceptedRecord.ACCEPT && read.addSeq == c.addSeq, "the sync read the stored accept: $read")
        c.b.wire.appendGate = null
        gate.complete(Unit)
        resend.await()
        c.sync()
        c.later()
        assertTrue(c.b.lastIsMyLeave(c.v), "the server stored the decline's leave")
        assertTrue(!c.live(), "the person is out of the vault")
        val h = assertNotNull(c.held(), "the kept copy is there")
        assertTrue(h.readable && !h.addedAgain, "the kept copy is open (readable ${h.readable}, addedAgain ${h.addedAgain})")
        val here = c.b.heldAnswer(c.v)
        assertTrue(here != null && here.decision == AcceptedRecord.ACCEPT && here.addSeq == c.addSeq, "this device's record still says accept: $here")
        c.assertNotTheLateDeclineLine("the accept's outcome was not known")
        assertTrue(!h.declinedAfterAccept, "the kept copy does not say that the decline reached the server after the accept")
        assertEquals(c.day, h.expungeAt, "the copy keeps its day")
        assertEquals("Your access was removed. Kept on this device until December 15.", c.row()?.line, "the screen's row, word for word")
    }

    /**
     * The decline's leave is on its way when the person accepts here, and that accept's write is stored with its answer
     * lost; no sync comes between: the server stores the leave, and only then does the app's sync read the record and
     * the log. The person is out, the copy kept from the earlier removal stays with its day, and the row shows the line
     * of today for it.
     */
    @Test
    fun aLeaveOnItsWayWhileAnAcceptHereIsNotKnownWithNoSyncBetweenShowsTheLineOfToday() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        c.b.wire.appendGate = gate
        val resend = async { c.b.logs.resendHeld() }
        var turns = 0
        while (c.b.wire.appendsWaiting == 0 && turns < 10_000) {
            yield()
            turns++
        }
        assertEquals(1, c.b.wire.appendsWaiting, "the leave's request is out")
        c.b.wire.putAnswerLost = true
        val accepted = c.answer(accept = true)
        assertTrue(accepted is Adoption.AnswerNotKnown && accepted.accepted, "the accept here, its answer lost: $accepted")
        c.b.wire.putAnswerLost = false
        c.b.wire.appendGate = null
        gate.complete(Unit)
        resend.await()
        assertTrue(c.b.lastIsMyLeave(c.v), "the server stored the decline's leave")
        c.sync()
        c.later()
        assertTrue(!c.live(), "the person is out of the vault")
        val h = assertNotNull(c.held(), "the kept copy is there")
        assertTrue(h.readable && !h.addedAgain, "the kept copy is open (readable ${h.readable}, addedAgain ${h.addedAgain})")
        assertEquals(c.day, h.expungeAt, "the copy keeps its day")
        assertTrue(!h.declinedAfterAccept, "the kept copy does not say that the decline reached the server after the accept")
        assertEquals("Your access was removed. Kept on this device until December 15.", c.row()?.line, "the screen's row, word for word")
    }

    /**
     * The owner's removal, whose decline record this device writes, is not answered: the record keeps the accept of the
     * earlier add. Added again, the person declines and then accepts, neither write answered: the decline's leave is held
     * with its note. The record read back holds only that earlier accept: no accept of the declined add, so the leave
     * is neither sent nor let go.
     */
    @Test
    fun anAcceptOfAnEarlierAddInTheRecordLetsNoHeldLeaveGo() = runBlocking<Unit> {
        val c = Course()
        c.s = c.b.share { listOf(c.b.row(it, c.r.id(), "wifi", 7)) }
        c.b.removeMe(c.s)
        c.b.wire.writes = Writes.Http(503, "")
        c.r.engine.sync().ok()
        c.b.content.refresh()
        c.b.wire.writes = null
        val earlier = assertNotNull(c.b.heldAnswer(c.v), "the record of the vault")
        assertEquals(AcceptedRecord.ACCEPT, earlier.decision, "the removal's decline record was lost: the record keeps the accept: $earlier")
        c.day = assertNotNull(c.held(), "removed: the copy is kept").expungeAt
        c.r.now += 3 * DAY
        check(c.b.owner.append(c.v, LogAction.Add(c.r.userId, "writer")) is AppendOutcome.Appended)
        c.b.logs.refresh(c.v, null, null, force = true)
        c.sync()
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq > earlier.addSeq, "asked about a later add: $ask")
        c.addSeq = ask.addSeq
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        val declines = c.b.logs.heldEntryHash(c.v)
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept")
        c.b.wire.writes = null
        c.sync()
        val record = c.b.heldAnswer(c.v)
        assertTrue(record != null && record.decision == AcceptedRecord.ACCEPT && record.addSeq == earlier.addSeq, "the record read back holds the earlier add's accept: $record")
        val resent = c.b.logs.resendHeld()
        assertTrue(!resent.storedFor(c.v), "nothing is sent: $resent")
        assertEquals(declines, c.b.logs.heldEntryHash(c.v), "the decline's leave is held, not let go")
    }

    /**
     * The decline's leave of one add is held with the note of an accept not known; the owner removes the person and adds
     * them again, and another device declines the new add, its leave not sent. Read here before any re-send drops the
     * old leave, the new add is answered declined: the note of the older add asks nothing again for the new one.
     */
    @Test
    fun aNoteOfAnEarlierAddDoesNotAskAgainOverADeclineOfALaterAdd() = runBlocking<Unit> {
        val c = declinedNotKnown()
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept, not known")
        c.b.wire.writes = null
        c.r.now += 1000
        check(c.b.owner.append(c.v, LogAction.Remove(c.r.userId)) is AppendOutcome.Appended)
        c.r.now += 1000
        check(c.b.owner.append(c.v, LogAction.Add(c.r.userId, "writer")) is AppendOutcome.Appended)
        val other = c.b.otherDevice()
        other.refresh(c.v, null, null, force = true)
        val there = other.adoption(c.v)
        assertTrue(there is Adoption.AskAccept && there.addSeq > c.addSeq, "the other device asks about the new add: $there")
        c.b.wire.appendsDown = true
        assertEquals(Adoption.Declined(c.v), other.answerIncoming(there, accept = false), "the other device declines the new add")
        c.b.wire.appendsDown = false
        c.b.logs.refresh(c.v, null, null, force = false)
        assertTrue(c.b.logs.heldEntryHash(c.v) != null, "the old leave is still held, before any re-send")
        assertEquals(Adoption.Declined(c.v), c.b.logs.adoption(c.v), "the new add is answered declined here")
    }

    /**
     * The decline's leave is held here with the note of an accept not known; on another device the person accepts and
     * then leaves the vault. Read here before any re-send, that leave is the other device's own, not this device's
     * decline: it is told as a plain leave, and the record declines the add.
     */
    @Test
    fun anotherDevicesLeaveReadWhileThisDevicesNotedLeaveIsHeldIsAPlainLeave() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val declines = c.b.logs.heldEntryHash(c.v)
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept, not known")
        c.b.wire.writes = null
        val other = c.b.otherDevice()
        other.refresh(c.v, null, null, force = true)
        val there = other.adoption(c.v)
        assertTrue(there is Adoption.AskAccept && there.addSeq == c.addSeq, "the other device asks about the same add: $there")
        c.r.now += 1000
        assertTrue(other.answerIncoming(there, accept = true) is Adoption.Adopted, "the other device's accept is taken")
        c.b.logs.refresh(c.v, null, null, force = false)
        c.b.logs.adoption(c.v)
        val read = c.b.heldAnswer(c.v)
        assertTrue(read != null && read.decision == AcceptedRecord.ACCEPT && read.addSeq == c.addSeq, "this device read the accept: $read")
        c.r.now += 1000
        assertTrue(other.append(c.v, LogAction.Leave) is AppendOutcome.Appended, "on the other device the person leaves")
        c.b.logs.refresh(c.v, null, null, force = false)
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with this account's leave")
        assertTrue(c.b.lastHash(c.v) != declines, "a leave signed on the other device, not this device's decline")
        assertTrue(!c.b.logs.declinedAfterAccept(c.v), "told as a plain leave")
        val record = c.b.heldAnswer(c.v)
        assertTrue(record != null && record.decision == AcceptedRecord.DECLINE && record.addSeq == c.addSeq, "the record declines the add: $record")
    }

    /**
     * Asked again, the person declines: the account's write gets no answer, and the leave's append is stored by the server
     * with its answer lost, so this device holds the leave as "cannot tell". The person accepts: the accept is recorded,
     * and since the leave has left the device, the log is read before the accept is taken as a way back in;
     * that read shows the leave, stored before the accept, so the accept adopts nothing. The person is out,
     * the copy is kept, and the row shows the line of today for a person's own leave.
     */
    @Test
    fun aLeaveStoredWithItsAnswerLostBeforeTheAcceptShowsTheLineOfToday() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        c.b.wire.appendsStoredAnswerLost = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        c.b.wire.writes = null
        c.b.wire.appendsStoredAnswerLost = false
        assertTrue(c.b.lastIsMyLeave(c.v), "the server stored the decline's leave")
        assertEquals(HeldKind.LEAVE, c.b.logs.heldChange(c.v)?.kind, "this device holds it as cannot tell")
        assertTrue(c.answer(accept = true) !is Adoption.Adopted, "the accept reads the log first and finds the leave: no way back in")
        c.sync()
        c.later()
        assertTrue(!c.live(), "the person is out of the vault")
        val h = assertNotNull(c.held(), "the kept copy is there")
        assertTrue(h.readable && !h.addedAgain, "the kept copy is open (readable ${h.readable}, addedAgain ${h.addedAgain})")
        c.assertNotTheLateDeclineLine("the leave reached the server before the accept")
        assertTrue(!h.declinedAfterAccept, "the kept copy does not say that the decline reached the server after the accept")
        val here = c.b.heldAnswer(c.v)
        assertTrue(here != null && here.decision == AcceptedRecord.ACCEPT && here.addSeq == c.addSeq, "this device's record says accept: $here")
        val served = c.b.answerOnServer(c.v)
        assertTrue(served != null && served.decision == AcceptedRecord.ACCEPT && served.addSeq == c.addSeq, "the server's record says accept: $served")
        assertEquals("Your access was removed. Kept on this device until December 15.", c.row()?.line, "the screen's row, word for word")
    }

    /**
     * The course before: once the next sync's read verified the leave in the log, its held record is gone from this
     * device, and a later sending sends nothing and reports nothing for the vault.
     */
    @Test
    fun aHeldLeaveFoundInTheVerifiedLogLeavesNoRecordBehind() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        c.b.wire.appendsStoredAnswerLost = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        c.b.wire.writes = null
        c.b.wire.appendsStoredAnswerLost = false
        c.answer(accept = true)
        c.sync()
        c.later()
        assertTrue(!c.live(), "the person is out of the vault")
        val key = StoredVaultLogs.recordKey(c.r.userId, c.v, "pending")
        val record = c.b.device.get(key)
        val sent = c.b.wire.appends
        val resent = c.b.logs.resendHeld().filter { it.vaultId == c.v }
        assertEquals(
            listOf("record" to null, "sent" to 0, "reported" to emptyList<HeldResend>()).toString(),
            listOf("record" to record, "sent" to c.b.wire.appends - sent, "reported" to resent).toString(),
        )
    }

    /**
     * The decline given twice: the first decline's leave is stored and the HTTP engine's second request of it answered
     * "slow down" (the client sees one call answered so); asked again, the person declines again (that send answered "slow
     * down", not stored); then accepts. A "slow down" says nothing of what the server holds, so the device reads the log
     * before it takes the accept for a way back in: the person is not shown the vault as theirs, and the record keeps the
     * accept, here and on the server.
     */
    @Test
    fun aDeclineGivenTwiceThenAnAcceptIsNotShownLiveWhereTheLogHoldsTheLeave() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        c.b.wire.appendsStoredThenRateLimited = true
        c.answer(accept = false)
        c.b.wire.appendsStoredThenRateLimited = false
        c.b.wire.appendsRateLimited = true
        val ask = c.b.logs.adoption(c.v)
        if (ask is Adoption.AskAccept) c.b.logs.answerIncoming(ask, false)
        c.b.wire.appendsRateLimited = false
        c.b.wire.writes = null
        val again = c.b.logs.adoption(c.v)
        val taken = if (again is Adoption.AskAccept) c.b.logs.answerIncoming(again, true) else null
        val liveAfterAccept = c.live()
        c.sync()
        c.later()
        val here = c.b.heldAnswer(c.v)
        val served = c.b.answerOnServer(c.v)
        assertEquals(
            listOf("asked again" to true, "the accept adopted" to false, "live after the accept" to false, "live after the sync" to false,
                "record here" to AcceptedRecord.ACCEPT, "record on the server" to AcceptedRecord.ACCEPT,
                "line" to "Your access was removed. Kept on this device until December 15.").toString(),
            listOf("asked again" to (again is Adoption.AskAccept), "the accept adopted" to (taken is Adoption.Adopted), "live after the accept" to liveAfterAccept,
                "live after the sync" to c.live(), "record here" to here?.decision, "record on the server" to served?.decision, "line" to c.row()?.line).toString(),
            "the accept: $taken",
        )
    }

    /**
     * Asked again, the person declines: the account's write gets no answer, and the leave's append is answered "slow
     * down", which tells nothing of what the server holds, so this device holds the leave as "cannot tell".
     * The person accepts; the read before the accept finds no leave, and the accept is taken. A server
     * that stores the leave after that (the entry it refused) takes the person out, and the row shows the line of today
     * for the copy kept from the earlier removal: the line of a decline that reached the server after the accept is shown
     * on no road.
     */
    @Test
    fun aLeaveAnsweredSlowDownAtTheAcceptAndStoredLaterShowsTheLineOfToday() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        c.b.wire.appendsRateLimited = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        c.b.wire.writes = null
        c.b.wire.appendsRateLimited = false
        assertEquals(io.silencelen.andvari.core.client.log.HeldKnown.CANNOT_TELL, c.b.logs.heldChange(c.v)?.known, "a slow-down tells nothing: cannot tell")
        assertTrue(c.answer(accept = true) is Adoption.Adopted, "the accept is taken")
        c.b.logServer.logs.getValue(c.v).add(c.b.wire.refusedEntries.last())
        c.sync()
        c.later()
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with the decline's leave")
        assertTrue(!c.live(), "the person is out of the vault")
        val h = assertNotNull(c.held(), "the kept copy is there")
        assertTrue(!h.declinedAfterAccept, "the kept copy does not say that the decline reached the server after the accept")
        assertEquals("Your access was removed. Kept on this device until December 15.", c.row()?.line, "the screen's row, word for word")
    }

    /**
     * A held leave's record stored by an earlier build can carry the field `"unsentAtAccept":true`, which nothing writes
     * or reads now. The course of the case before: the leave answered "slow down", the accept taken; the record's stored
     * text then carries that field; the server stores the refused entry. The record still reads (the leave is held, and
     * is found in the log as this device's own), and the row shows the line of today.
     */
    @Test
    fun aHeldLeavesRecordThatCarriesAnOldFieldStillReadsAndShowsTheLineOfToday() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        c.b.wire.appendsRateLimited = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        c.b.wire.writes = null
        c.b.wire.appendsRateLimited = false
        assertTrue(c.answer(accept = true) is Adoption.Adopted, "the accept is taken")
        val key = StoredVaultLogs.recordKey(c.r.userId, c.v, "pending")
        val stored = assertNotNull(c.b.device.get(key), "the held leave's record")
        val old = if (stored.contains("\"unsentAtAccept\":true")) stored else stored.removeSuffix("}") + ",\"unsentAtAccept\":true}"
        assertTrue(old.endsWith(",\"unsentAtAccept\":true}") || old.contains("\"unsentAtAccept\":true,"), "the stored text carries the field: $old")
        c.b.device.set(key, old)
        assertEquals(HeldKind.LEAVE, c.b.logs.heldChange(c.v)?.kind, "the record that carries the field reads: the leave is held")
        c.b.logServer.logs.getValue(c.v).add(c.b.wire.refusedEntries.last())
        c.sync()
        c.later()
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with the decline's leave")
        assertTrue(!c.live(), "the person is out of the vault")
        val record = c.b.heldAnswer(c.v)
        assertTrue(record != null && record.decision == AcceptedRecord.ACCEPT && record.addSeq == c.addSeq, "found as this device's own leave behind its accept: the record still says accept: $record")
        val h = assertNotNull(c.held(), "the kept copy is there")
        assertTrue(!h.declinedAfterAccept, "the kept copy does not say that the decline reached the server after the accept")
        assertEquals("Your access was removed. Kept on this device until December 15.", c.row()?.line, "the screen's row, word for word")
    }

    /**
     * Asked again, the person declines: the account's write gets no answer. The leave's append is stored by the server and
     * its answer lost on the connection; the HTTP engine sends the same bytes again on a new connection, and the server
     * answers that request "slow down". The client sees one call answered "slow down", which tells nothing. The person
     * accepts: the log is read before the accept is taken as a way back in, and that read
     * finds the leave, stored before the accept: the person is out, the copy is kept, and the row shows the line of today
     * for it.
     */
    @Test
    fun aLeaveStoredAndItsResendAnsweredSlowDownBeforeTheAcceptShowsTheLineOfToday() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        c.b.wire.appendsStoredThenRateLimited = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        c.b.wire.writes = null
        c.b.wire.appendsStoredThenRateLimited = false
        assertTrue(c.b.lastIsMyLeave(c.v), "the server stored the decline's leave before the accept")
        assertEquals(HeldKind.LEAVE, c.b.logs.heldChange(c.v)?.kind, "this device holds the leave")
        assertTrue(c.answer(accept = true) !is Adoption.Adopted, "the accept reads the log first and finds the leave: no way back in")
        c.sync()
        c.later()
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with the decline's leave")
        assertTrue(!c.live(), "the person is out of the vault")
        val h = assertNotNull(c.held(), "the kept copy is there")
        assertTrue(h.readable && !h.addedAgain, "the kept copy is open (readable ${h.readable}, addedAgain ${h.addedAgain})")
        assertTrue(!h.declinedAfterAccept, "the kept copy does not say that the decline reached the server after the accept")
        assertEquals("Your access was removed. Kept on this device until December 15.", c.row()?.line, "the screen's row, word for word")
    }

    /** The other device's accept is stamped a second after the decline. */
    @Test
    fun aLeaveLeftWaitingByADeclineIsSentThoughAnAcceptIsTakenLaterOnAnotherDevice() = acceptedElsewhere(shiftMs = 1000)

    /** The other device's accept is stamped at the decline's own millisecond. */
    @Test
    fun aLeaveLeftWaitingByADeclineIsSentThoughAnAcceptIsTakenAtTheSameStampOnAnotherDevice() = acceptedElsewhere(shiftMs = 0)

    /** The other device's clock is behind: its accept is stamped a second before the decline. */
    @Test
    fun aLeaveLeftWaitingByADeclineIsSentThoughAnAcceptIsTakenAtAnEarlierStampOnAnotherDevice() = acceptedElsewhere(shiftMs = -1000)

    /** The app starts between the decline and the other device's accept; the leave is read back from the store. */
    @Test
    fun aLeaveReadBackAfterAStartIsSentThoughAnAcceptIsTakenOnAnotherDevice() = acceptedElsewhere(shiftMs = 1000, startBetween = true)

    /**
     * As above, with a start of the app between the decline and the accept: the leave is read back from this device's
     * store, and once the accept is taken the general re-send sends nothing for it.
     */
    @Test
    fun aLeaveReadBackAfterAStartIsLetGoOnceAnAcceptOfTheSameAddIsTaken() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val started = c.b.logsAfterStart()
        assertEquals(HeldKind.LEAVE, started.heldChange(c.v)?.kind, "after the start, the leave read back from the store waits")
        started.refresh(c.v, null, null, force = false)
        val ask = started.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq == c.addSeq, "after the start, the invitation is asked: $ask")
        val taken = started.answerIncoming(ask, accept = true)
        assertTrue(taken is Adoption.Adopted, "the accept is taken: $taken")
        val resent = started.resendHeld()
        assertTrue(!resent.storedFor(c.v), "the general re-send stores nothing for the vault: $resent")
        assertTrue(!c.b.lastIsMyLeave(c.v), "the decline's leave is not in the log")
        assertEquals(null, started.heldChange(c.v), "nothing waits for the vault")
        started.refresh(c.v, null, null, force = true)
        assertTrue(started.adoption(c.v) is Adoption.Adopted, "the vault stays adopted")
    }

    /**
     * Once the leave is let go, nothing of it is left: no held change, no held entry, no finding, nothing to look at; the
     * next syncs and the next general re-sends send no append, and the log stays as it was.
     */
    @Test
    fun aLeaveLetGoLeavesNothingOfItBehind() = runBlocking<Unit> {
        val c = declinedNotKnown()
        assertTrue(c.answer(accept = true) is Adoption.Adopted, "the accept is taken")
        c.sync()
        val logSize = c.b.logServer.logs.getValue(c.v).size
        val resent = c.b.logs.resendHeld()
        assertTrue(!resent.storedFor(c.v), "the general re-send stores nothing for the vault: $resent")
        assertEquals(null, c.b.logs.heldChange(c.v), "no held change for the vault")
        assertTrue(c.b.logs.heldChanges().none { it.vaultId == c.v }, "none among the held changes")
        assertEquals(null, c.b.logs.heldEntryHash(c.v), "no held entry at rest")
        assertTrue(c.b.logs.heldFindings().none { it.vaultId == c.v }, "no finding about it")
        val appends = c.b.wire.appends
        c.sync()
        assertTrue(c.b.logs.resendHeld().none { it.vaultId == c.v }, "the next general re-send has nothing for the vault")
        c.later()
        c.b.logs.retryPending()
        assertEquals(appends, c.b.wire.appends, "no append is sent after the leave was let go")
        assertEquals(logSize, c.b.logServer.logs.getValue(c.v).size, "the log is as it was")
        assertEquals(HeldLook.NothingHeld(c.v), c.b.logs.lookHeld(c.v), "a look at the vault finds nothing held")
        assertTrue(c.live(), "the vault is live here")
    }

    /** Only the accepted vault's leave goes: a decline's leave waiting for another vault is still sent and stored. */
    @Test
    fun aLeaveLeftWaitingForAnotherVaultIsStillSent() = runBlocking<Unit> {
        val c = Course()
        val other = c.b.share { listOf(c.b.row(it, c.r.id(), "notes", 3)) }
        c.asked()
        c.r.now += 1000
        check(c.b.owner.append(other.vaultId, LogAction.Remove(c.r.userId)) is AppendOutcome.Appended)
        c.b.logs.refresh(other.vaultId, null, null, force = true)
        c.r.now += 1000
        check(c.b.owner.append(other.vaultId, LogAction.Add(c.r.userId, "writer")) is AppendOutcome.Appended)
        c.b.logs.refresh(other.vaultId, null, null, force = true)
        val askOther = c.b.logs.adoption(other.vaultId)
        assertTrue(askOther is Adoption.AskAccept, "the other vault asks: $askOther")
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(other.vaultId, accepted = false, adopted = false), c.b.logs.answerIncoming(askOther, accept = false), "the other vault's decline")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "this vault's decline")
        c.b.wire.writes = null
        assertTrue(c.answer(accept = true) is Adoption.Adopted, "this vault's accept is taken")
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(other.vaultId), "the other vault's leave is sent and stored: $resent")
        assertTrue(c.b.lastIsMyLeave(other.vaultId), "the other vault's log ends with this account's leave")
        assertTrue(!resent.storedFor(c.v) && !c.b.lastIsMyLeave(c.v), "the accepted vault's leave is not sent: $resent")
    }

    /**
     * Only the accepted add's leave goes: the accept of one add taken, the person removed and added again, a decline of
     * the later add not known: its leave is still sent and stored.
     */
    @Test
    fun aLeaveLeftWaitingForALaterAddIsStillSent() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        assertTrue(c.answer(accept = true) is Adoption.Adopted, "the accept of the add is taken")
        c.sync()
        assertTrue(c.live(), "the vault is live here")
        c.b.removeMe(c.s)
        c.r.engine.sync().ok()
        c.b.content.refresh()
        c.day = assertNotNull(c.held(), "removed again: the copy is kept").expungeAt
        c.r.now += DAY
        check(c.b.owner.append(c.v, LogAction.Add(c.r.userId, "writer")) is AppendOutcome.Appended)
        c.b.logs.refresh(c.v, null, null, force = true)
        c.sync()
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq > c.addSeq, "a later add is asked: $ask")
        c.addSeq = ask.addSeq
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline of the later add")
        c.b.wire.writes = null
        c.sync()
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "the later add's leave is sent and stored: $resent")
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with this account's leave")
    }

    /**
     * The accept shields nothing after it: the person leaves the vault they accepted while the server does not answer,
     * that leave waits, and once the server answers it is sent and stored. The decline's older leave is not the one sent.
     */
    @Test
    fun aLeaveAskedForAfterTheAcceptIsSentAndStored() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val declines = c.b.logs.heldEntryHash(c.v)
        assertTrue(c.answer(accept = true) is Adoption.Adopted, "the accept is taken")
        // A second on: signed at the same place and time, the person's leave would be the decline's entry byte for byte.
        c.r.now += 1000
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(AppendOutcome.Pending, c.b.logs.append(c.v, LogAction.Leave), "the person's leave, not answered: it waits")
        val leaves = c.b.logs.heldEntryHash(c.v)
        assertTrue(leaves != null && leaves != declines, "the leave that waits is the person's own, signed after the accept")
        c.b.wire.writes = null
        c.sync()
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "the person's leave is sent and stored: $resent")
        assertEquals(leaves, c.b.lastHash(c.v), "the log ends with the person's own leave")
        assertTrue(c.b.lastIsMyLeave(c.v), "an entry of this account's leave")
        c.sync()
        assertTrue(!c.live(), "the person is out of the vault they left")
        // A leave signed after the accept is the person's own: the record declines the add, and the line is the usual one.
        val record = c.b.heldAnswer(c.v)
        assertTrue(record != null && record.decision == AcceptedRecord.DECLINE && record.addSeq == c.addSeq, "the record declines the add: $record")
        c.assertNotTheLateDeclineLine("the person's own leave")
    }

    /**
     * An accept that is not taken (the server refuses its write, or does not answer it) leaves the decline's leave waiting
     * as it was; once the server answers, the leave is sent and stored. The person then sees the kept copy, open, and no
     * invitation: the vault is left.
     */
    private fun anAcceptNotTaken(writes: Writes, notTaken: (Course, Adoption) -> Boolean) = runBlocking<Unit> {
        val c = declinedNotKnown()
        val declines = c.b.logs.heldEntryHash(c.v)
        c.b.wire.writes = writes
        val res = c.answer(accept = true)
        assertTrue(notTaken(c, res), "the accept is not taken: $res")
        assertEquals(declines, c.b.logs.heldEntryHash(c.v), "the decline's leave waits as it was")
        assertEquals(HeldKind.LEAVE, c.b.logs.heldChange(c.v)?.kind, "a held leave")
        c.b.wire.writes = null
        c.sync()
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "once the server answers, the decline's leave is sent and stored: $resent")
        assertEquals(declines, c.b.lastHash(c.v), "the log ends with the decline's leave")
        c.sync()
        val h = assertNotNull(c.held(), "the kept copy is there")
        assertTrue(h.readable && !h.addedAgain, "the kept copy is open (readable ${h.readable}, addedAgain ${h.addedAgain})")
        assertTrue(c.b.logs.copyOutAllowed(c.v), "the engine's gate allows a copy-out")
        val after = c.b.logs.adoption(c.v)
        assertTrue(after !is Adoption.AskAccept, "no invitation is shown: $after")
        assertTrue(!c.live(), "the vault is not live here")
    }

    @Test
    fun anAcceptWhoseWriteIsRefusedLeavesTheLeaveWaiting() =
        anAcceptNotTaken(Writes.Http(500, """{"error":"internal","message":"m"}""")) { c, res -> res is Adoption.AskAccept && res.addSeq == c.addSeq }

    /**
     * An accept whose write the server does not answer, and does not store: the decline's
     * leave is held, neither sent nor dropped. At the next read of the account's record the accept is not there: the
     * person is asked again, and nothing is sent before they answer. They accept again, the accept is taken, and the
     * leave is let go.
     */
    @Test
    fun anAcceptWhoseWriteIsNotAnsweredLeavesTheLeaveWaiting() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val declines = c.b.logs.heldEntryHash(c.v)
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept, not answered")
        c.b.wire.writes = null
        val appends = c.b.wire.appends
        c.sync()
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq == c.addSeq, "the accept was not stored: the person is asked again: $ask")
        val resent = c.b.logs.resendHeld()
        assertTrue(!resent.storedFor(c.v), "the general re-send stores nothing: $resent")
        c.later()
        c.b.logs.retryPending()
        assertEquals(appends, c.b.wire.appends, "nothing is sent before the person answers")
        assertEquals(declines, c.b.logs.heldEntryHash(c.v), "the decline's leave is held as it was, not dropped")
        assertTrue(!c.b.lastIsMyLeave(c.v), "the log holds no leave of this account")
        assertTrue(c.answer(accept = true) is Adoption.Adopted, "asked again, the person accepts: taken")
        val after = c.b.logs.resendHeld()
        assertTrue(!after.storedFor(c.v) && !c.b.lastIsMyLeave(c.v), "the decline's leave is let go: $after")
        assertEquals(null, c.b.logs.heldChange(c.v), "nothing waits for the vault")
        c.sync()
        assertTrue(c.live(), "the vault is live here")
    }

    /** As above, but asked again the person declines: the decline's leave held for the accept is sent and stored. */
    @Test
    fun afterAnAcceptNotKnownADeclineGivenAgainSendsTheLeave() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val declines = c.b.logs.heldEntryHash(c.v)
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false), c.answer(accept = true), "the accept, not answered")
        c.b.wire.writes = null
        c.sync()
        assertTrue(c.b.logs.adoption(c.v) is Adoption.AskAccept, "asked again")
        assertTrue(!c.b.logs.resendHeld().storedFor(c.v), "nothing is sent before the person answers")
        val again = c.answer(accept = false)
        assertEquals(Adoption.Declined(c.v), again, "asked again, the person declines")
        assertEquals(declines, c.b.lastHash(c.v), "the decline's leave is stored")
        c.sync()
        assertTrue(!c.live(), "the person is out of the vault")
    }

    /**
     * An accept whose write the server stores and whose answer is lost: the decline's leave is held until the next read
     * of the account's record, which holds the accept: the leave is let go, and the person is in the vault.
     */
    @Test
    fun anAcceptStoredWhoseAnswerWasLostLetsTheLeaveGoAtTheNextRead() = runBlocking<Unit> {
        val c = declinedNotKnown()
        c.b.wire.putAnswerLost = true
        val res = c.answer(accept = true)
        assertTrue(res is Adoption.AnswerNotKnown && res.accepted, "the accept, its answer lost: $res")
        c.b.wire.putAnswerLost = false
        c.sync()
        val resent = c.b.logs.resendHeld()
        assertTrue(!resent.storedFor(c.v) && !c.b.lastIsMyLeave(c.v), "the general re-send after that read lets the leave go: $resent")
        assertEquals(null, c.b.logs.heldChange(c.v), "nothing waits for the vault")
        c.sync()
        assertTrue(c.live(), "the vault is live here")
    }

    /**
     * A decline, an accept stored whose answer is lost, then a decline again whose own write is not answered (its read
     * brings this device the stored accept): the decline came last, so its leave is sent and stored.
     */
    @Test
    fun aDeclineAfterAnAcceptStoredButNotKnownSendsTheLeave() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val declines = c.b.logs.heldEntryHash(c.v)
        c.b.wire.putAnswerLost = true
        val res = c.answer(accept = true)
        assertTrue(res is Adoption.AnswerNotKnown && res.accepted, "the accept, its answer lost: $res")
        c.b.wire.putAnswerLost = false
        c.r.now += 1000
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline again, not answered")
        val held = c.b.heldAnswer(c.v)
        assertTrue(held != null && held.decision == AcceptedRecord.ACCEPT && held.addSeq == c.addSeq, "this device now holds the stored accept: $held")
        c.b.wire.writes = null
        c.sync()
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "the leave of the last answer is sent and stored: $resent")
        // The leave held since the first decline, byte for byte: never a second entry signed for its place.
        assertEquals(declines, c.b.lastHash(c.v), "the log ends with the decline's own leave")
    }

    /**
     * One device, an honest server: the person accepts, the write is stored and the connection drops before its answer;
     * still offline, asked again, they decline. The decline came last: back online, its leave is sent and stored.
     */
    @Test
    fun aLeaveOfADeclineGivenAfterAnAcceptWhoseAnswerWasLostIsSent() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.putAnswerLost = true
        c.b.wire.downAfterPut = true
        val accepted = c.answer(accept = true)
        assertTrue(accepted is Adoption.AnswerNotKnown && accepted.accepted, "the accept, its answer lost: $accepted")
        val declined = c.answer(accept = false)
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), declined, "offline, the decline")
        assertEquals(HeldKind.LEAVE, c.b.logs.heldChange(c.v)?.kind, "the decline's leave waits")
        c.b.wire.down = false
        c.b.wire.putAnswerLost = false
        c.b.wire.downAfterPut = false
        c.sync()
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "back online, the decline's leave is sent and stored: $resent")
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with this account's leave")
        c.sync()
        c.later()
        assertTrue(!c.live(), "the person is out of the vault")
    }

    /**
     * Two devices, an honest server: another device of the account accepts; a minute later this device declines from the
     * invitation it showed, while the server is unreachable. The decline came last: its leave is sent and stored.
     */
    @Test
    fun aLeaveOfADeclineGivenHereAfterAnAcceptOnAnotherDeviceIsSent() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept, "this device shows the invitation: $ask")
        val other = c.b.otherDevice()
        other.refresh(c.v, null, null, force = true)
        val there = other.adoption(c.v)
        assertTrue(there is Adoption.AskAccept, "the other device asks: $there")
        c.r.now += 1000
        assertTrue(other.answerIncoming(there, accept = true) is Adoption.Adopted, "the other device's accept is taken")
        c.r.now += 60_000
        c.b.wire.down = true
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.b.logs.answerIncoming(ask, accept = false), "here, the server unreachable, the decline")
        c.b.wire.down = false
        c.sync()
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "the decline's leave is sent and stored: $resent")
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with this account's leave")
    }

    /**
     * The decline's leave is on its way when the person accepts: the accept is recorded, but not taken as a way back in
     * while a request of the leave is out; the server then stores the leave. The copy is kept
     * and open, and the account's record still says accept (here and on the server). This device
     * could not tell, when it took the accept, whether the leave had reached the server: the screen's row shows the line
     * of today for a person's own leave (until then it showed the line of a decline that
     * reached the server after the accept).
     */
    private fun aLeaveOnItsWay(answerLost: Boolean) = runBlocking<Unit> {
        val c = declinedNotKnown()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        c.b.wire.appendGate = gate
        c.b.wire.appendAnswerLost = answerLost
        val resend = async { c.b.logs.resendHeld() }
        var turns = 0
        while (c.b.wire.appendsWaiting == 0 && turns < 10_000) {
            yield()
            turns++
        }
        assertEquals(1, c.b.wire.appendsWaiting, "the leave's request is out")
        assertEquals(Adoption.AcceptWaits(c.v), c.answer(accept = true), "the accept is not taken while the leave is out")
        c.b.wire.appendGate = null
        gate.complete(Unit)
        resend.await()
        c.sync()
        c.later()
        assertTrue(c.b.lastIsMyLeave(c.v), "the server stored the decline's leave")
        assertTrue(!c.live(), "the person is out of the vault")
        val h = assertNotNull(c.held(), "the kept copy is there")
        assertTrue(h.readable && !h.addedAgain, "the kept copy is open (readable ${h.readable}, addedAgain ${h.addedAgain})")
        assertTrue(c.b.logs.copyOutAllowed(c.v), "the engine's gate allows a copy-out")
        val here = c.b.heldAnswer(c.v)
        assertTrue(here != null && here.decision == AcceptedRecord.ACCEPT && here.addSeq == c.addSeq, "this device's record still says accept: $here")
        val served = c.b.answerOnServer(c.v)
        assertTrue(served != null && served.decision == AcceptedRecord.ACCEPT && served.addSeq == c.addSeq, "the server's record still says accept: $served")
        c.assertNotTheLateDeclineLine("the leave was on its way at the accept")
        assertTrue(!h.declinedAfterAccept, "the kept copy does not say that the decline reached the server after the accept")
        assertEquals("Your access was removed. Kept on this device until December 15.", c.row()?.line, "the screen's row, word for word")
    }

    @Test
    fun aLeaveStoredBehindAnAcceptKeepsTheCopyAndTheAcceptAndSaysSo() = aLeaveOnItsWay(answerLost = false)

    @Test
    fun aLeaveStoredBehindAnAcceptWithItsAnswerLostKeepsTheCopyAndTheAcceptAndSaysSo() = aLeaveOnItsWay(answerLost = true)

    /**
     * A decline given after an accept that another device of the account recorded since this device last read the record
     * (it reaches this device only with the decline's own write, which the server does not answer): the decline came last,
     * so its leave is sent and stored.
     */
    @Test
    fun aLeaveOfADeclineGivenAfterAnAcceptElsewhereIsStillSent() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.answerElsewhere(c.v, c.addSeq, AcceptedRecord.ACCEPT)
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        assertEquals(HeldKind.LEAVE, c.b.logs.heldChange(c.v)?.kind, "the decline's leave waits")
        val held = c.b.heldAnswer(c.v)
        assertTrue(held != null && held.decision == AcceptedRecord.ACCEPT && held.addSeq == c.addSeq, "as the leave was signed, this device held the accept written elsewhere: $held")
        c.b.wire.writes = null
        c.sync()
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "the decline's leave is sent and stored: $resent")
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with this account's leave")
    }

    /** Another device records a decline of the same add after this device's leave was signed: the leave is still sent. */
    @Test
    fun aDeclineRecordedElsewhereLetsNoLeaveGo() = runBlocking<Unit> {
        val c = declinedNotKnown()
        c.r.now += 1000
        c.b.answerElsewhere(c.v, c.addSeq, AcceptedRecord.DECLINE)
        c.sync()
        assertEquals(Adoption.Declined(c.v), c.b.logs.adoption(c.v), "this device reads the decline recorded elsewhere")
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "the decline's leave is sent and stored: $resent")
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with this account's leave")
        c.sync()
        c.assertNotTheLateDeclineLine("a leave behind a decline recorded after it")
    }

    /** Another device records an accept of another add after this device's leave was signed: the leave is still sent. */
    @Test
    fun anAcceptOfAnotherAddRecordedElsewhereLetsNoLeaveGo() = runBlocking<Unit> {
        val c = declinedNotKnown()
        val before = assertNotNull(c.b.heldAnswer(c.v), "the record held when the leave was signed")
        // An add this device has not verified: only a higher add wins over the record held here (spec 02 §9).
        val another = c.addSeq + 1
        c.b.answerElsewhere(c.v, another, AcceptedRecord.ACCEPT)
        c.sync()
        val first = c.b.logs.adoption(c.v)
        assertTrue(first is Adoption.AskAccept && first.addSeq == c.addSeq, "the pass that sees the accept makes the read itself, and the add is asked: $first")
        c.b.logs.refresh(c.v, null, null, force = true)
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq == c.addSeq, "the add is still asked: $ask")
        val now = c.b.heldAnswer(c.v)
        assertTrue(now != null && now.decision == AcceptedRecord.ACCEPT && now.addSeq == another && now.at > before.at, "this device holds the later accept of the other add: $now after $before")
        val resent = c.b.logs.resendHeld()
        assertTrue(resent.storedFor(c.v), "the decline's leave is sent and stored: $resent")
        assertTrue(c.b.lastIsMyLeave(c.v), "the log ends with this account's leave")
    }

    /**
     * After a start of the app the copy is closed again (the decline is forgotten with the program); a decline given to
     * the new engine, the server still not answering, opens it again.
     */
    @Test
    fun afterAStartADeclineGivenAgainOpensTheCopyAgain() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        c.sync()
        c.assertOpen("the decline, after the app's sync")
        val started = c.b.logsAfterStart()
        val ask = started.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq == c.addSeq, "after the start, asked: $ask")
        assertTrue(started.heldWhileMemberAgain(c.v) && !started.copyOutAllowed(c.v), "after the start, the copy is closed")
        val again = started.answerIncoming(ask, accept = false)
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), again, "the decline given again")
        assertTrue(started.adoption(c.v) is Adoption.AskAccept, "the next pass asks again")
        assertTrue(!started.heldWhileMemberAgain(c.v) && started.copyOutAllowed(c.v), "the decline given again opens the copy")
    }

    /**
     * A decline not known; the owner removes the person and adds them again: the copy is closed for the new add. A decline
     * of the new add, the server still not answering, opens it: it copies out, and on its day the personal vault holds it.
     */
    @Test
    fun aNewAddAfterADeclineNotKnownCanBeDeclinedToo() = runBlocking<Unit> {
        val c = Course()
        c.asked()
        c.b.wire.writes = Writes.Http(503, "")
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline")
        c.sync()
        c.assertOpen("the decline, after the app's sync")
        c.r.now += 1000
        check(c.b.owner.append(c.v, LogAction.Remove(c.r.userId)) is AppendOutcome.Appended)
        c.b.logs.refresh(c.v, null, null, force = true)
        c.r.server.queue.add(c.r.response(c.r.server.rev + 1, removed = listOf(c.v)))
        c.b.content.refresh()
        c.day = assertNotNull(c.held(), "removed again: the copy is kept").expungeAt
        c.r.now += 1000
        check(c.b.owner.append(c.v, LogAction.Add(c.r.userId, "writer")) is AppendOutcome.Appended)
        c.b.logs.refresh(c.v, null, null, force = true)
        c.sync()
        c.assertClosed("added a third time, the invitation shows")
        val ask = c.b.logs.adoption(c.v)
        assertTrue(ask is Adoption.AskAccept && ask.addSeq > c.addSeq, "a new add is asked: $ask")
        c.addSeq = ask.addSeq
        assertEquals(Adoption.AnswerNotKnown(c.v, accepted = false, adopted = false), c.answer(accept = false), "the decline of the new add")
        c.sync()
        c.assertOpen("the decline of the new add, after the app's sync")
        c.copyOut("the decline of the new add, after the app's sync", open = true)
        c.toTheDay()
    }

    private companion object {
        const val DAY = 86_400_000L
        const val HOUR = 3_600_000L
        const val REFUSED = "the disk refused the write"
    }
}
