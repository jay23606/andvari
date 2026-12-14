package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.state.AccountDocument
import io.silencelen.andvari.core.client.state.AccountStateRead
import io.silencelen.andvari.core.client.state.AccountStateStore
import io.silencelen.andvari.core.client.state.AccountStateWrite
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/**
 * A read of a vault's history takes the verified state and its hashes as one look. Another read of the same vault on
 * another thread saves the two records one after the other; a look between them would start from the new head with the
 * older hashes, and its save would then drop the hash of the newest entry this device verified. These cases stop a save
 * between its two records, start a second read on another thread, and let the save go on only once that read waits for
 * the lock.
 */
class ReadStartsFromOneLookTest : SentPlaceBed() {

    private companion object {
        /** The longest any wait of these cases lasts: past it the case fails, naming what did not come. */
        const val AWAIT_MS = 10_000L
    }

    /** A device store that can stop one thread inside the write of one record, and run a hook on a read. */
    private class StoppingStore : DeviceState {
        private val map = ConcurrentHashMap<String, String>()

        @Volatile var stopThread: Thread? = null
        @Volatile var stopKey: String? = null
        val stopped = CountDownLatch(1)
        val goOn = CountDownLatch(1)

        /** Run on every read of a record, with the key, before it is answered. */
        @Volatile var onGet: ((String) -> Unit)? = null

        override fun get(key: String): String? {
            onGet?.invoke(key)
            return map[key]
        }

        override fun set(key: String, value: String?) {
            if (Thread.currentThread() === stopThread && key == stopKey) {
                stopThread = null
                stopped.countDown()
                if (!goOn.await(AWAIT_MS, TimeUnit.MILLISECONDS)) error("a write stopped between two records was never let go on")
            }
            if (value == null) map.remove(key) else map[key] = value
        }

        override fun keys(): Set<String> = map.keys.toSet()
    }

    /** The account's state as one store that two threads may use at once. */
    private class LockedAccount : AccountStateStore {
        @Volatile private var doc = AccountDocument.EMPTY
        override fun local() = doc
        override suspend fun read(): AccountStateRead = AccountStateRead.Ok(doc, emptyList())
        override suspend fun update(change: (AccountDocument) -> AccountDocument): AccountStateWrite = synchronized(this) {
            val n = change(doc)
            if (n == doc) return@synchronized AccountStateWrite.Unchanged(doc)
            doc = n.copy(seq = doc.seq + 1)
            AccountStateWrite.Written(doc)
        }
    }

    /** A client whose reads of a vault's history wait, before they reach the server, while [hold] is set. */
    private class HeldFetches(val inner: WireClient) : WireClient {
        override val origin: String get() = inner.origin
        override val stopped: Boolean get() = inner.stopped

        @Volatile var hold: CountDownLatch? = null
        val reached = CountDownLatch(1)

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route == WireRoute.LOG_FETCH) hold?.let { h ->
                hold = null
                reached.countDown()
                if (!h.await(AWAIT_MS, TimeUnit.MILLISECONDS)) error("a held read of the history was never let go")
            }
            return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
    }

    private fun hostOf(server: Server) = object : VaultLogHost {
        override fun grantRow(vaultId: String) = server.grants[vaultId to alice.userId]
        override fun isCurrentContact(userId: String, identityPub: String) = userId == bob.userId && identityPub == bob.pub
        override fun currentContact(userId: String) = if (userId == bob.userId) io.silencelen.andvari.core.client.log.CurrentContact(bob.pub, true) else null
        override fun labelFor(userId: String, identityPub: String) = if (isCurrentContact(userId, identityPub)) "Bob" else null
        override fun vaultName(vaultId: String, vk: ByteArray) = "Family"
        override fun sealMeta(vaultId: String, vk: ByteArray, name: String) = "meta"
        override fun serverOwnerName(vaultId: String) = "someone"
    }

    /** Alice's engine of the device over [device] and [account], talking to [server] through [client]. */
    private fun over(server: Server, device: DeviceState, account: AccountStateStore, client: WireClient = server.client(alice.userId)) =
        StoredVaultLogs(alice.userId, alice.sign, alice.box, alice.kem, alice.uvk, client, crypto, device, account, hostOf(server), { now }, { null })

    /** A body run on a thread of its own, its result or its failure kept. */
    private class Run<T>(name: String, body: suspend () -> T) {
        @Volatile var result: T? = null
        @Volatile var failure: Throwable? = null
        val thread = Thread({
            try { result = runBlocking { body() } } catch (t: Throwable) { failure = t }
        }, name)

        fun start(): Run<T> = also { thread.start() }

        /** Waits, at most [AWAIT_MS], for the body to end, and gives its result. */
        fun ended(what: String): T? {
            thread.join(AWAIT_MS)
            if (thread.isAlive) fail("$what did not end")
            return result
        }
    }

    /** Waits, at most [AWAIT_MS], until [run]'s thread waits for a lock held by another. */
    private fun waitsForTheLock(run: Run<*>, what: String) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(AWAIT_MS)
        while (run.thread.state != Thread.State.BLOCKED) {
            if (!run.thread.isAlive) fail("$what ended without waiting for the lock: ${run.failure ?: run.result}")
            if (System.nanoTime() > end) fail("$what was never seen waiting for the lock")
            LockSupport.parkNanos(1_000_000)
        }
    }

    private fun latch(l: CountDownLatch, what: String) {
        if (!l.await(AWAIT_MS, TimeUnit.MILLISECONDS)) fail("$what did not come")
    }

    private fun storedHashes(device: DeviceState, v: String): Map<Long, String> =
        device.get(StoredVaultLogs.recordKey(alice.userId, v, "hashes"))
            ?.let { WireJson.json.decodeFromString(MapSerializer(Long.serializer(), String.serializer()), it) } ?: emptyMap()

    private fun hashAt(server: Server, v: String, i: Int): String = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(server.logs.getValue(v)[i])))

    private class Bed(val server: Server, val v: String, val owner: StoredVaultLogs, val device: StoppingStore, val account: LockedAccount, val reader: StoredVaultLogs)

    /** The family vault, Alice's device over a [StoppingStore] with it read and adopted, and Alice's first device to write more. */
    private fun bed(): Bed = runBlocking {
        val server = Server()
        val v = family(server)
        val owner = reading(server, v, io.silencelen.andvari.core.client.MemoryDeviceState())
        val device = StoppingStore()
        val account = LockedAccount()
        val reader = over(server, device, account)
        assertIs<VaultLogStatus.Verified>(reader.refresh(v, null, null, force = true))
        assertEquals(Adoption.Adopted(v, KeySource.OWNER_WRAP), reader.adoption(v))
        Bed(server, v, owner, device, account, reader)
    }

    /** Starts a read on a thread of its own that is stopped after its state is written and before its hashes are. */
    private fun stoppedRead(b: Bed): Run<VaultLogStatus> {
        val a = over(b.server, b.device, b.account)
        val run = Run("read-a") { a.refresh(b.v, null, null, force = true) }
        b.device.stopKey = StoredVaultLogs.recordKey(alice.userId, b.v, "hashes")
        b.device.stopThread = run.thread
        run.start()
        latch(b.device.stopped, "the first read's stop between its two records")
        return run
    }

    @Test fun aReadThatLooksBetweenAnotherReadsTwoWritesKeepsTheNewestVerifiedHash() {
        val b = bed()
        runBlocking { assertIs<AppendOutcome.Appended>(b.owner.append(b.v, LogAction.Role(bob.userId, "writer"))) }
        val newest = 3L to hashAt(b.server, b.v, 3)
        // Made before the stop: making an engine takes the lock too.
        val other = over(b.server, b.device, b.account)
        val first = stoppedRead(b)
        val second = Run("read-b") { other.refresh(b.v, null, null, force = true) }.start()
        waitsForTheLock(second, "the second read")
        b.device.goOn.countDown()
        val one = first.ended("the first read")
        val two = second.ended("the second read")
        val out = listOf("first" to one?.let { it::class.simpleName }, "second" to two?.let { it::class.simpleName },
            "newest kept" to (storedHashes(b.device, b.v)[newest.first] == newest.second), "positions" to storedHashes(b.device, b.v).keys.sorted())
        println("ROL|twoReads $out failures=${first.failure} ${second.failure}")
        assertEquals(
            listOf("first" to "Verified", "second" to "Verified", "newest kept" to true, "positions" to listOf(0L, 1L, 2L, 3L)).toString(),
            out.toString(),
        )
    }

    @Test fun anAppendAnsweredStoredWhileAnotherReadSavesSettlesAsAppended() {
        val b = bed()
        val flagKey = StoredVaultLogs.recordKey(alice.userId, b.v, "flag")
        val atLook = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val armed = AtomicBoolean(false)
        lateinit var appender: Run<AppendOutcome>
        b.server.onAppend = { armed.set(true) }
        b.device.onGet = { key ->
            val here = Thread.currentThread() === appender.thread
            if (here && key == flagKey && armed.get() && Thread.currentThread().stackTrace.any { it.className == StoredVaultLogs::class.java.name && it.methodName == "refresh" }) {
                armed.set(false)
                atLook.countDown()
                if (!goOn.await(AWAIT_MS, TimeUnit.MILLISECONDS)) error("the append's read was never let go on")
            }
        }
        appender = Run("append") { b.reader.append(b.v, LogAction.Role(bob.userId, "writer")) }
        appender.start()
        latch(atLook, "the append's own read after the stored answer")
        val first = stoppedRead(b)
        goOn.countDown()
        waitsForTheLock(appender, "the append's own read")
        b.device.goOn.countDown()
        first.ended("the other read")
        val outcome = appender.ended("the append")
        val frame = 3L to hashAt(b.server, b.v, 3)
        val out = listOf("outcome" to (if (outcome is AppendOutcome.Appended) "Appended" else outcome.toString()), "frame's hash kept" to (storedHashes(b.device, b.v)[frame.first] == frame.second),
            "stored entries" to b.server.logs.getValue(b.v).size)
        println("ROL|append $out failures=${first.failure} ${appender.failure}")
        assertEquals(
            listOf("outcome" to "Appended", "frame's hash kept" to true, "stored entries" to 4).toString(),
            out.toString(),
        )
    }

    @Test fun aReadWaitingOnItsFetchKeepsNoReadAppendOrForgettingFromTheLock() {
        val b = bed()
        val client = HeldFetches(b.server.client(alice.userId))
        val hold = CountDownLatch(1)
        client.hold = hold
        val waiting = Run("read-held") { over(b.server, b.device, b.account, client).refresh(b.v, null, null, force = true) }.start()
        latch(client.reached, "the held read's fetch")
        val others = Run("others") {
            val read = over(b.server, b.device, b.account).refresh(b.v, null, null, force = true)
            val appended = b.reader.append(b.v, LogAction.Role(bob.userId, "writer"))
            listOf(read::class.simpleName, appended::class.simpleName, StoredVaultLogs.forgetAccount(b.device, alice.userId))
        }.start()
        val got = others.ended("a read, an append and a forgetting beside a read waiting on its fetch")
        hold.countDown()
        waiting.ended("the held read")
        println("ROL|beside $got failure=${others.failure}")
        assertEquals(listOf("Verified", "Appended", true), got)
    }
}
