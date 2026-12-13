package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.state.AccountDocument
import io.silencelen.andvari.core.client.state.AccountStateRead
import io.silencelen.andvari.core.client.state.AccountStateStore
import io.silencelen.andvari.core.client.state.AccountStateWrite
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.SelfWrapPut
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.VaultMemberSummary
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A bed for the rule of a sent place over the real log engine: a trimmed server whose answers a case chooses (a store that
 * refuses what it keeps, a refusal before or after the look, an answer lost, a head named that is not served, an entry
 * served altered, a hook while an append is out), and people with fixed keys.
 */
abstract class SentPlaceBed {
    protected val crypto = createCryptoProvider()

    protected class Person(crypto: CryptoProvider, val userId: String, seed: Byte) {
        val sign = crypto.signKeypairFromSeed(ByteArray(32) { seed })
        val box = crypto.boxKeypairFromSeed(ByteArray(32) { seed })
        val kem = io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(crypto, ByteArray(32) { seed })
        val uvk = ByteArray(32) { (seed + 1).toByte() }
        val pub: String = Bytes.toB64(box.publicKey)
    }

    protected val alice = Person(crypto, "11111111-1111-4111-8111-111111111111", 3)
    protected val bob = Person(crypto, "22222222-2222-4222-8222-222222222222", 5)

    /** The people whose ML-KEM keys a contact record carries. */
    protected open val people: List<Person> get() = listOf(alice, bob)

    protected inner class Server {
        val logs = HashMap<String, MutableList<String>>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        var fetches = 0
        var appends = 0
        var selfWraps = 0
        var dropAppends = 0
        var loseAppendAnswers = 0
        var down = false

        /** The entry at this place is served with one bit changed: a history that cannot be verified. */
        var forgeAt: Int? = null

        /** The next append refused with this status and code, nothing stored. */
        var refuse: Pair<Int, String>? = null

        /** The next append stored, then answered with this refusal (a hostile server that keeps what it refuses). */
        var storeThenRefuse: Pair<Int, String>? = null

        /** The next append answered `409 log_head_moved` naming this head, nothing stored. */
        var headMoved: LogHead? = null

        /** Run once (then cleared) when the next append arrives, before anything is decided. */
        var onAppend: (suspend () -> Unit)? = null

        /** Run once (then cleared) when the next read of a vault's history arrives, before it is answered. */
        var onFetch: (suspend () -> Unit)? = null

        /** Every entry posted, in order, whatever its answer. */
        val posted = ArrayList<String>()

        /** Reads of a vault's history get no answer; the rest of the server answers. */
        var logReadsDown = false

        /** The origin is stopped on this device ([WireClient.stopped]): its pin is no longer in force (a fork, a move). */
        var stopped = false

        private fun <T> lost(answer: WireResult<T>): WireResult<T> =
            if (loseAppendAnswers > 0) { loseAppendAnswers--; WireResult.NoAnswer(NoAnswerKind.TIMEOUT) } else answer

        fun client(user: String): WireClient = object : WireClient {
            override val origin = "https://h.example"
            override val stopped: Boolean get() = this@Server.stopped
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                val vaultId = pathParams.getValue("vaultId")
                val log = logs.getOrPut(vaultId) { ArrayList() }
                return when (route) {
                    WireRoute.LOG_FETCH -> {
                        if (logReadsDown) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        fetches++
                        onFetch?.let { onFetch = null; it() }
                        val served = log.toMutableList()
                        forgeAt?.let { i -> if (i < served.size) served[i] = Bytes.fromB64(served[i]).let { f -> f[40] = (f[40].toInt() xor 1).toByte(); Bytes.toB64(f) } }
                        val after = query?.removePrefix("after=")?.toLong()
                        val from = ((after ?: -1) + 1).toInt()
                        val page = if (from < served.size) served.subList(from, served.size).toList() else emptyList()
                        val head = LogHead(log.size - 1L, if (log.isEmpty()) "0".repeat(64) else Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last()))), 0)
                        WireResult.Ok(decode(WireJson.json.encodeToString(LogPage.serializer(), LogPage(page, head, null))), 200)
                    }
                    WireRoute.LOG_APPEND -> {
                        appends++
                        val req = WireJson.json.decodeFromString(LogAppendRequest.serializer(), bodyJson!!)
                        posted += req.entry
                        onAppend?.let { onAppend = null; it() }
                        if (dropAppends > 0) {
                            dropAppends--
                            return WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
                        }
                        refuse?.let { (s, c) -> refuse = null; return WireResult.Refused(s, WireError(c, "m")) }
                        headMoved?.let { h -> headMoved = null; return WireResult.Refused(409, WireError("log_head_moved", "m", seq = h.seq, hash = h.hash, at = h.at)) }
                        val frame = Bytes.fromB64(req.entry)
                        if (req.entry in log) return lost(WireResult.Ok(decode(appended(log)), 200))
                        val prior = VaultLog.replay(crypto, vaultId, log.map { Bytes.fromB64(it) }, from = null, known = KnownHashes.NONE_HELD).state
                        val entry = VaultLog.parse(crypto, frame).valueOrNull()?.entry
                        if (entry != null && entry.seq != log.size.toLong()) {
                            val h = prior!!.head
                            return WireResult.Refused(409, WireError("log_head_moved", "m", seq = h.seq, hash = h.hash, at = prior.at))
                        }
                        when (val v = VaultLog.verify(crypto, vaultId, prior, frame, KnownHashes.NONE_HELD)) {
                            is Checked.Refused -> return WireResult.Refused(400, WireError(v.verdict.code, "m"))
                            is Checked.Ok -> {}
                        }
                        log += req.entry
                        if (entry is LogEntry.Genesis) grants[vaultId to user] = SyncGrant(vaultId, user, "owner", req.wrappedVk!!, 1)
                        if (entry is LogEntry.Add) grants[vaultId to entry.member] = SyncGrant(vaultId, entry.member, entry.role.literal, "", 1, req.grant)
                        storeThenRefuse?.let { (s, c) -> storeThenRefuse = null; return WireResult.Refused(s, WireError(c, "m")) }
                        lost(WireResult.Ok(decode(appended(log)), 200))
                    }
                    WireRoute.VAULT_MEMBERS -> {
                        val raw = WireJson.json.encodeToString(ListSerializer(VaultMemberSummary.serializer()),
                            grants.values.filter { it.vaultId == vaultId }.map { VaultMemberSummary(it.userId, "e@x.example", "N", it.role, "", 1) })
                        WireResult.Ok(decode(raw), 200)
                    }
                    WireRoute.VAULT_SELF_WRAP -> {
                        selfWraps++
                        val w = WireJson.json.decodeFromString(SelfWrapPut.serializer(), bodyJson!!)
                        grants[vaultId to user] = grants.getValue(vaultId to user).copy(wrappedVk = w.wrappedVk)
                        WireResult.Ok(decode("{\"rev\":1}"), 200)
                    }
                    else -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                }
            }
        }

        private fun appended(log: List<String>) = WireJson.json.encodeToString(LogAppendResponse.serializer(),
            LogAppendResponse(1, LogHead(log.size - 1L, Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last()))), 0)))
    }

    /**
     * The account's state on the server, as one device's store; [loseNext]: the next write's answer is lost, nothing
     * recorded; [afterWrite]: run once (then cleared) when the next write has been recorded, before its answer is handed up.
     */
    protected class SharedState : AccountStateStore {
        var doc = AccountDocument.EMPTY
        var loseNext = false
        var afterWrite: (() -> Unit)? = null
        override fun local() = doc
        override suspend fun read(): AccountStateRead = AccountStateRead.Ok(doc, emptyList())
        override suspend fun update(change: (AccountDocument) -> AccountDocument): AccountStateWrite {
            if (loseNext) {
                loseNext = false
                return AccountStateWrite.Unknown
            }
            val n = change(doc)
            if (n == doc) return AccountStateWrite.Unchanged(doc)
            doc = n.copy(seq = doc.seq + 1)
            afterWrite?.let { afterWrite = null; it() }
            return AccountStateWrite.Written(doc)
        }
    }

    private inner class Host(val server: Server, val user: Person, val contacts: Map<String, String>) : VaultLogHost {
        override fun grantRow(vaultId: String) = server.grants[vaultId to user.userId]
        override fun isCurrentContact(userId: String, identityPub: String) = contacts[userId] == identityPub
        override fun currentContact(userId: String) = contacts[userId]?.let {
            val ek = people.firstOrNull { p -> p.userId == userId }?.kem?.publicKey
            io.silencelen.andvari.core.client.log.CurrentContact(it, true, ek, ek?.let { k -> crypto.sha256(k) })
        }
        override fun labelFor(userId: String, identityPub: String) = if (contacts[userId] == identityPub) "Alice" else null
        override fun vaultName(vaultId: String, vk: ByteArray) = "Family"
        override fun sealMeta(vaultId: String, vk: ByteArray, name: String) = "meta"
        override fun serverOwnerName(vaultId: String) = "someone"
    }

    protected var now = 1_763_164_800_000L

    protected fun engine(server: Server, p: Person, account: AccountStateStore, contacts: Map<String, String>, device: DeviceState = MemoryDeviceState()) =
        StoredVaultLogs(p.userId, p.sign, p.box, p.kem, p.uvk, server.client(p.userId), crypto, device, account, Host(server, p, contacts), { now }, { null })

    /** The different entries posted for [vaultId] at [seq], whatever their answers. */
    protected fun signedAt(server: Server, vaultId: String, seq: Long): Int = server.posted.filter {
        VaultLog.parse(crypto, Bytes.fromB64(it)).valueOrNull()?.entry?.let { e -> e.vaultId == vaultId && e.seq == seq } == true
    }.toSet().size

    /** A vault Alice owns, shared with Bob (a reader), at head 2. */
    protected suspend fun family(server: Server): String {
        val owner = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(owner.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(owner.append(v, LogAction.Add(bob.userId, "writer")))
        now += 1000
        assertIs<AppendOutcome.Appended>(owner.append(v, LogAction.Role(bob.userId, "reader")))
        return v
    }

    /** Alice's engine of a device of her own over [device], with [family]'s vault read and adopted. */
    protected suspend fun reading(server: Server, v: String, device: DeviceState, account: AccountStateStore = SharedState()): StoredVaultLogs {
        val x = engine(server, alice, account, mapOf(bob.userId to bob.pub), device)
        assertIs<VaultLogStatus.Verified>(x.refresh(v, null, null, force = true))
        assertEquals(Adoption.Adopted(v, KeySource.OWNER_WRAP), x.adoption(v))
        return x
    }
}
