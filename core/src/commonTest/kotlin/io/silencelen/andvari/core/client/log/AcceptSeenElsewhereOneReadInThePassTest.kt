package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ServedVaults
import io.silencelen.andvari.core.client.items.SessionVaultKeys
import io.silencelen.andvari.core.client.items.VaultRows
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.SelfWrapPut
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.SyncLogHead
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * An accept of the account given on another device waits for a read of the vault's history begun after this device first
 * saw it. The sync's own pass over the vaults ([SessionVaultKeys]) makes that read itself, once for each sight (a vault
 * and the add the accept belongs to), and asks the adoption rules again, so the vault opens in the same pass instead of
 * at the next sync. A read that fails, ends short or finds nothing new leaves the wait to the next sync; nothing is read
 * where nothing waits, nor for an accept given on this device. Each device here has its own device state and its own
 * copy of the account state (the real [StoredAccountState] over a scripted `/account/state`).
 */
class AcceptSeenElsewhereOneReadInThePassTest {
    private val crypto = createCryptoProvider()

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(20_000L) { body() } }

    private inner class Person(val userId: String, val seed: Byte, val personalVaultId: String) {
        val pub: String = Bytes.toB64(crypto.boxKeypairFromSeed(ByteArray(32) { seed }).publicKey)

        fun opened(): OpenedAccount {
            val box = crypto.boxKeypairFromSeed(ByteArray(32) { seed })
            val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(box.publicKey), "instance", personalVaultId, 0), "00".repeat(32))
            return OpenedAccount(userId, ByteArray(32) { (seed + 1).toByte() }, box, crypto.signKeypairFromSeed(ByteArray(32) { seed }), genesis, personalVaultId, ByteArray(32) { (seed + 2).toByte() })
        }
    }

    private val alice = Person("11111111-1111-4111-8111-111111111111", 3, "aaaaaaaa-0000-4000-8000-000000000001")
    private val bob = Person("22222222-2222-4222-8222-222222222222", 5, "bbbbbbbb-0000-4000-8000-000000000002")

    private var now = 1_763_164_800_000L

    private inner class Server {
        var rev = 0L
        val logs = HashMap<String, MutableList<String>>()
        val vaultRev = HashMap<String, Long>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        val states = HashMap<String, Pair<String?, Long>>()

        /** Every log fetch asked of the server, answered or not. */
        var fetches = 0

        /** While set, a log fetch gets no answer (0) or this status. */
        var logFail: Int? = null

        /** While set, a log fetch is served only the first entries of the history, as a server put back from a backup. */
        var serveFirst: Int? = null

        /** Run once, at the next log fetch, before it is answered. */
        var onFetch: (() -> Unit)? = null

        fun head(vaultId: String): SyncLogHead {
            val log = logs.getValue(vaultId)
            return SyncLogHead(log.size - 1L, Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last()))))
        }

        fun vaultRow(vaultId: String) = SyncVault(vaultId, "shared", vaultRev.getValue(vaultId), "meta", 0, head(vaultId))

        fun client(user: String): WireClient = object : WireClient {
            override val origin = "https://h.example"
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                when (route) {
                    WireRoute.ACCOUNT_STATE_GET -> {
                        val (blob, cas) = states[user] ?: (null to 0L)
                        WireResult.Ok(decode(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(blob, cas))), 200)
                    }
                    WireRoute.ACCOUNT_STATE_PUT -> {
                        val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                        val cas = states[user]?.second ?: 0L
                        if (put.baseSeq != cas) WireResult.Refused(409, WireError(WireErrors.STALE_STATE, "m"))
                        else {
                            states[user] = put.sealedState to cas + 1
                            WireResult.Ok(decode(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, cas + 1))), 200)
                        }
                    }
                    WireRoute.LOG_FETCH -> fetch(pathParams.getValue("vaultId"), query, decode)
                    WireRoute.LOG_APPEND -> append(user, pathParams.getValue("vaultId"), bodyJson!!, decode)
                    WireRoute.VAULT_SELF_WRAP -> {
                        val vaultId = pathParams.getValue("vaultId")
                        val w = WireJson.json.decodeFromString(SelfWrapPut.serializer(), bodyJson!!)
                        grants[vaultId to user] = grants.getValue(vaultId to user).copy(wrappedVk = w.wrappedVk, rev = ++rev)
                        WireResult.Ok(decode("{\"rev\":$rev}"), 200)
                    }
                    else -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                }
        }

        private fun <T> fetch(vaultId: String, query: String?, decode: (String) -> T): WireResult<T> {
            fetches++
            onFetch?.let { hook -> onFetch = null; hook() }
            when (val fail = logFail) {
                null -> {}
                0 -> return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> return WireResult.Refused(fail, WireError("internal", "m"))
            }
            val log = logs.getValue(vaultId).let { all -> serveFirst?.let { all.take(it) } ?: all }
            val from = ((query?.removePrefix("after=")?.toLong() ?: -1L) + 1).toInt()
            val page = if (from < log.size) log.subList(from, log.size).toList() else emptyList()
            val h = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))
            return WireResult.Ok(decode(WireJson.json.encodeToString(LogPage.serializer(), LogPage(page, LogHead(log.size - 1L, h, 0)))), 200)
        }

        private fun <T> append(user: String, vaultId: String, bodyJson: String, decode: (String) -> T): WireResult<T> {
            val log = logs.getOrPut(vaultId) { ArrayList() }
            val req = WireJson.json.decodeFromString(LogAppendRequest.serializer(), bodyJson)
            val frame = Bytes.fromB64(req.entry)
            if (req.entry !in log) {
                val prior = VaultLog.replay(crypto, vaultId, log.map { Bytes.fromB64(it) }, from = null, known = KnownHashes.NONE_HELD).state
                when (val v = VaultLog.verify(crypto, vaultId, prior, frame, KnownHashes.NONE_HELD)) {
                    is Checked.Refused -> return WireResult.Refused(400, WireError(v.verdict.code, "m"))
                    is Checked.Ok -> {}
                }
                log += req.entry
                when (val e = VaultLog.parse(crypto, frame).valueOrNull()?.entry) {
                    is LogEntry.Genesis -> grants[vaultId to user] = SyncGrant(vaultId, user, "owner", req.wrappedVk!!, ++rev)
                    is LogEntry.Add -> grants[vaultId to e.member] = SyncGrant(vaultId, e.member, e.role.literal, "", ++rev, req.grant)
                    else -> {}
                }
                vaultRev[vaultId] = ++rev
            }
            val h = head(vaultId)
            return WireResult.Ok(decode(WireJson.json.encodeToString(LogAppendResponse.serializer(), LogAppendResponse(1, LogHead(h.seq, h.hash, 0)))), 200)
        }
    }

    /**
     * The engine, with every adoption's outcome kept, a hook run once after the next adoption, a count of the forced
     * reads made, and a hook run once after the next forced read made.
     */
    private class Recording(val engine: StoredVaultLogs) : VaultLogEngine by engine {
        val outcomes = HashMap<String, Adoption>()
        var afterAdoption: (suspend () -> Unit)? = null
        var forcedReads = 0
        var afterForcedRead: (() -> Unit)? = null
        override suspend fun adoption(vaultId: String): Adoption = engine.adoption(vaultId).also {
            outcomes[vaultId] = it
            afterAdoption?.let { hook -> afterAdoption = null; hook() }
        }
        override suspend fun readForAcceptSeenElsewhere(vaultId: String): Boolean = engine.readForAcceptSeenElsewhere(vaultId).also {
            if (it) {
                forcedReads++
                afterForcedRead?.let { hook -> afterForcedRead = null; hook() }
            }
        }
    }

    /** One device of [p] over its own device state [state] (one kept across a lock and an unlock). */
    private inner class Device(val server: Server, val p: Person, val contacts: Map<String, String> = emptyMap(), val state: MemoryDeviceState = MemoryDeviceState()) {
        val account = p.opened()
        val client = server.client(p.userId)
        val store = StoredAccountState(p.userId, account.uvk, client, crypto, state)
        val rows = VaultRows(crypto)
        val host = object : VaultLogHost {
            override fun grantRow(vaultId: String) = rows.grantRow(vaultId)
            override fun isCurrentContact(userId: String, identityPub: String) = contacts[userId] == identityPub
            override fun currentContact(userId: String) = contacts[userId]?.let {
                val ek = io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(crypto, crypto.sha256(Bytes.fromB64(it))).publicKey
                io.silencelen.andvari.core.client.log.CurrentContact(it, true, ek, crypto.sha256(ek))
            }
            override fun labelFor(userId: String, identityPub: String) = if (contacts[userId] == identityPub) "Alice" else null
            override fun vaultName(vaultId: String, vk: ByteArray) = "Family"
            override fun sealMeta(vaultId: String, vk: ByteArray, name: String) = "meta"
            override fun serverOwnerName(vaultId: String) = "someone"
        }
        val engine = StoredVaultLogs.forAccount(account, client, crypto, state, store, host, { now }, { null })
        val logs = Recording(engine)
        val keys = SessionVaultKeys(account, logs, rows, state)
        private var cursor = 0L

        /** One delta sync and its pass over the vaults; the log fetches it asked for. */
        suspend fun sync(): Int {
            val before = server.fetches
            val v = server.vaultRev.filter { (id, r) -> r > cursor && server.grants.containsKey(id to p.userId) }.keys.sorted().map { server.vaultRow(it) }
            val g = server.grants.values.filter { it.userId == p.userId && it.rev > cursor }.sortedBy { it.vaultId }
            cursor = server.rev
            keys.served(ServedVaults(false, v, g, emptySet(), null))
            return server.fetches - before
        }

        /** The latest verdict of the pass for [vaultId]. */
        fun shown(vaultId: String): String = logs.outcomes[vaultId].toString()

        fun taken(vaultId: String): Boolean = keys.access(vaultId) != null && engine.keyFor(vaultId) != null

        /** A lock: the account's keys and the engine's keys are wiped. */
        fun lock() {
            account.wipe()
            engine.wipeKeys()
        }
    }

    private fun waiting(v: String) = Adoption.AcceptWaits(v).toString()

    private fun selfWrap(v: String) = Adoption.Adopted(v, KeySource.SELF_WRAP).toString()

    /** Alice creates a vault and adds Bob as a writer. */
    private suspend fun aliceShares(server: Server, a: Device = Device(server, alice, mapOf(bob.userId to bob.pub))): String {
        val v = assertIs<AppendOutcome.Appended>(a.logs.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.logs.append(v, LogAction.Add(bob.userId, "writer")))
        now += 1000
        return v
    }

    /** Bob's first device, with Alice current on it, syncs and accepts every vault it is asked about. */
    private suspend fun acceptOnFirst(b1: Device, vararg vaults: String) {
        b1.sync()
        for (v in vaults) assertIs<Adoption.Adopted>(b1.logs.answerIncoming(assertIs<Adoption.AskAccept>(b1.logs.outcomes.getValue(v)), accept = true))
        now += 1000
    }

    /** E1: the accept given elsewhere is taken in the same pass, with one read besides the sync's own. */
    @Test fun anAcceptGivenElsewhereIsTakenInTheSamePassWithOneRead() = bounded {
        val server = Server()
        val v = aliceShares(server)
        acceptOnFirst(Device(server, bob, mapOf(alice.userId to alice.pub)), v)
        val b2 = Device(server, bob)
        val reads = b2.sync()
        assertEquals(
            listOf("shown" to selfWrap(v), "taken" to true, "reads" to 2).toString(),
            listOf("shown" to b2.shown(v), "taken" to b2.taken(v), "reads" to reads).toString(),
        )
    }

    /**
     * E2: the forced read gets no answer, or a server error. The wait stays and one read was tried; the next pass for
     * the same sight tries none; the next sync whose read completes takes the vault.
     */
    @Test fun aForcedReadThatFailsLeavesTheWaitAndIsNotMadeAgainForThatSight() = bounded {
        for (fail in listOf(0, 500)) {
            val server = Server()
            val v = aliceShares(server)
            acceptOnFirst(Device(server, bob, mapOf(alice.userId to alice.pub)), v)
            val b2 = Device(server, bob)
            b2.logs.afterAdoption = { server.logFail = fail }
            val first = b2.sync()
            val firstShown = b2.shown(v)
            val again = b2.sync()
            val againShown = b2.shown(v)
            server.logFail = null
            val up = b2.sync()
            assertEquals(
                listOf("fail" to fail, "first" to waiting(v), "reads" to 2, "again" to waiting(v), "its reads" to 1, "up" to selfWrap(v), "its reads" to 1,
                    "taken" to true).toString(),
                listOf("fail" to fail, "first" to firstShown, "reads" to first, "again" to againShown, "its reads" to again, "up" to b2.shown(v), "its reads" to up,
                    "taken" to b2.taken(v)).toString(),
            )
        }
    }

    /**
     * E3: the server answers the forced read with a copy of the history from before the add. The pass makes that one
     * read and ends: no second read, no fault, and nothing that can be written.
     */
    @Test fun aForcedReadAnsweredWithAnOlderCopyIsMadeOnceAndThePassEnds() = bounded {
        val server = Server()
        val v = aliceShares(server)
        acceptOnFirst(Device(server, bob, mapOf(alice.userId to alice.pub)), v)
        val b2 = Device(server, bob)
        b2.logs.afterAdoption = { server.serveFirst = 1 }
        val reads = b2.sync()
        assertEquals(
            listOf("reads" to 2, "writes" to false).toString(),
            listOf("reads" to reads, "writes" to b2.engine.writeAllowed(v)).toString(),
            "shown: ${b2.shown(v)}",
        )
    }

    /**
     * E4: nothing waits. With no accept anywhere, and for an accept given on this device whose own read got no answer,
     * the pass makes no read besides the sync's own.
     */
    @Test fun whereNothingWaitsOrTheAcceptWasGivenHereThePassReadsNothingMore() = bounded {
        val server = Server()
        val v = aliceShares(server)
        val b2 = Device(server, bob)
        val noAnswer = b2.sync()
        val noAnswerAgain = b2.sync()
        val b1 = Device(server, bob, mapOf(alice.userId to alice.pub))
        b1.sync()
        val ask = assertIs<Adoption.AskAccept>(b1.logs.outcomes.getValue(v))
        server.logFail = 0
        val given = b1.logs.answerIncoming(ask, accept = true).toString()
        val here = b1.sync()
        assertEquals(
            listOf("no answer, reads" to 1, "again" to 0, "given here" to waiting(v), "sync while no answer, reads" to 1, "shown" to waiting(v)).toString(),
            listOf("no answer, reads" to noAnswer, "again" to noAnswerAgain, "given here" to given, "sync while no answer, reads" to here, "shown" to b1.shown(v)).toString(),
        )
    }

    /** E5: the account's record turns to a decline while the accept waits: nothing is taken and no read is owed. */
    @Test fun aDeclineRecordedWhileTheAcceptWaitsOwesNoRead() = bounded {
        val server = Server()
        val v = aliceShares(server)
        val b1 = Device(server, bob, mapOf(alice.userId to alice.pub))
        acceptOnFirst(b1, v)
        val b2 = Device(server, bob)
        b2.logs.afterAdoption = {
            b1.store.update { d -> d.copy(accepted = d.accepted + (v to d.accepted.getValue(v).copy(decision = AcceptedRecord.DECLINE))) }
            b2.store.read()
        }
        val reads = b2.sync()
        val next = b2.sync()
        assertEquals(
            listOf("reads" to 1, "taken" to false, "next sync reads" to 0, "then taken" to false).toString(),
            listOf("reads" to reads, "taken" to b2.taken(v), "next sync reads" to next, "then taken" to b2.taken(v)).toString(),
            "shown: ${b2.shown(v)}",
        )
    }

    /** A sync that a lock ends: the fault that reached the sync's caller (null when none did). */
    private suspend fun Device.syncFault(): Exception? = try {
        sync()
        null
    } catch (e: Exception) {
        e
    }

    /**
     * What a lock left behind on [state]: the same device state, unlocked, with every log fetch unanswered, shows the
     * vault and whether it is taken, so a key adopted or stored after the lock would show here.
     */
    private suspend fun leftBehind(server: Server, state: MemoryDeviceState, v: String): List<Pair<String, Any>> {
        server.logFail = 0
        val unlocked = Device(server, bob, state = state)
        unlocked.sync()
        server.logFail = null
        return listOf("left shown" to unlocked.shown(v), "left taken" to unlocked.taken(v))
    }

    /**
     * E6: the device locks while the forced read is on its way. The sync ends with the lock's own fault, as a locked
     * sync does; nothing is taken after the lock; after an unlock the next sync takes the vault.
     */
    @Test fun aLockWhileTheForcedReadIsOnItsWayEndsTheSyncWithTheLocksFaultAndTheUnlockTakesTheVault() = bounded {
        val server = Server()
        val v = aliceShares(server)
        acceptOnFirst(Device(server, bob, mapOf(alice.userId to alice.pub)), v)
        val b2 = Device(server, bob)
        b2.logs.afterAdoption = { server.onFetch = { b2.lock() } }
        val fault = b2.syncFault()
        val shown = b2.shown(v)
        val left = leftBehind(server, b2.state, v)
        val unlocked = Device(server, bob, state = b2.state)
        unlocked.sync()
        assertEquals(
            listOf("lock's fault" to true, "shown" to waiting(v), "left shown" to waiting(v), "left taken" to false, "after the unlock" to selfWrap(v),
                "taken" to true).toString(),
            (listOf("lock's fault" to (fault is io.silencelen.andvari.core.crypto.KeysGoneException), "shown" to shown) + left +
                listOf("after the unlock" to unlocked.shown(v), "taken" to unlocked.taken(v))).toString(),
            "fault: $fault",
        )
    }

    /**
     * E8: the keys go after a forced read that was answered. The sync ends with the lock's own fault, as a locked sync
     * does; the rules are not asked again and nothing is taken; after an unlock the next sync takes the vault.
     */
    @Test fun aLockAfterAnAnsweredForcedReadEndsTheSyncWithTheLocksFaultAndTakesNothing() = bounded {
        val server = Server()
        val v = aliceShares(server)
        acceptOnFirst(Device(server, bob, mapOf(alice.userId to alice.pub)), v)
        val b2 = Device(server, bob)
        b2.logs.afterForcedRead = { b2.lock() }
        val fault = b2.syncFault()
        val shown = b2.shown(v)
        val left = leftBehind(server, b2.state, v)
        val unlocked = Device(server, bob, state = b2.state)
        unlocked.sync()
        assertEquals(
            listOf("lock's fault" to true, "forced reads" to 1, "shown" to waiting(v), "left shown" to waiting(v), "left taken" to false,
                "after the unlock" to selfWrap(v), "taken" to true).toString(),
            (listOf("lock's fault" to (fault is io.silencelen.andvari.core.crypto.KeysGoneException), "forced reads" to b2.logs.forcedReads, "shown" to shown) +
                left + listOf("after the unlock" to unlocked.shown(v), "taken" to unlocked.taken(v))).toString(),
            "fault: $fault",
        )
    }

    /** E7: two vaults wait at once: one read each in one pass; a later add of one of them is a new sight with its own read. */
    @Test fun twoVaultsWaitingGetOneReadEachAndALaterAddIsANewSight() = bounded {
        val server = Server()
        val a = Device(server, alice, mapOf(bob.userId to bob.pub))
        val v1 = aliceShares(server, a)
        val v2 = aliceShares(server, a)
        val b1 = Device(server, bob, mapOf(alice.userId to alice.pub))
        acceptOnFirst(b1, v1, v2)
        val b2 = Device(server, bob)
        val both = b2.sync()
        val bothTaken = b2.taken(v1) && b2.taken(v2)
        assertIs<AppendOutcome.Appended>(a.logs.append(v1, LogAction.Remove(bob.userId)))
        now += 1000
        assertIs<AppendOutcome.Appended>(a.logs.append(v1, LogAction.Add(bob.userId, "writer")))
        now += 1000
        acceptOnFirst(b1, v1)
        val later = b2.sync()
        assertEquals(
            listOf("reads" to 4, "both taken" to true, "later add, reads" to 2, "shown" to selfWrap(v1), "taken" to true).toString(),
            listOf("reads" to both, "both taken" to bothTaken, "later add, reads" to later, "shown" to b2.shown(v1), "taken" to b2.taken(v1)).toString(),
        )
    }
}
