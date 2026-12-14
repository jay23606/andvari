package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.state.AccountStateStore
import io.silencelen.andvari.core.client.state.VaultRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/**
 * Two or more reads of one vault's history can be under way at once (the sync's read, a forced read, the read at an
 * accept), and a server can make an older one complete last by holding its answer back. What a read verified is saved
 * only where the state stored by then is not further on: a save never goes back, and never drops the hash of an entry
 * this device verified, so a server that later serves the history only up to the older head is found out (withheld). A
 * read whose result was not saved answers from what is stored and does not count as a completed read. Two reads served
 * other entries at one position save nothing of the second: the vault is frozen there, whichever head is higher.
 */
class ReadsAtOnceNeverGoBackTest : SentPlaceBed() {

    private companion object {
        /** The longest a case waits for a read held on its way back: past it the case fails instead of waiting on. */
        const val AWAIT_MS = 10_000L

        /** The longest a whole case runs. */
        const val CASE_MS = 60_000L
    }

    /** [read]'s result, or a failure (the read cancelled) where it has not completed within [AWAIT_MS]. */
    private suspend fun bounded(read: Deferred<VaultLogStatus>): VaultLogStatus =
        withTimeoutOrNull(AWAIT_MS) { read.await() } ?: run {
            read.cancel()
            fail("a read held on its way back was never let go")
        }

    /** Waits, at most [AWAIT_MS], until the read that took [h] has its answer from the server. */
    private suspend fun reached(h: Hold) {
        withTimeoutOrNull(AWAIT_MS) { h.reached.await() } ?: fail("a read never reached the server")
    }

    private fun served(server: Server, v: String): Pair<Long, String> {
        val log = server.logs.getValue(v)
        return (log.size - 1L) to hashAt(server, v, log.size - 1)
    }

    private fun hashAt(server: Server, v: String, i: Int): String = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(server.logs.getValue(v)[i])))

    /** What the app's sync does for this vault: a look against the served head, then the adoption rules. */
    private suspend fun sync(server: Server, b: StoredVaultLogs, v: String): Adoption {
        val (seq, hash) = served(server, v)
        b.refresh(v, seq, hash, force = false)
        return b.adoption(v)
    }

    private fun describe(st: VaultLogStatus): String = when (st) {
        is VaultLogStatus.Verified -> "Verified:${st.state.headSeq}"
        is VaultLogStatus.Frozen -> "Frozen:${st.seq}"
        else -> st::class.simpleName.toString()
    }

    private fun notKnown(v: String) = Adoption.AcceptWaits(v).toString()

    /** The hashes this device stores as verified for [v], by position. */
    private fun storedHashes(device: DeviceState, v: String): Map<Long, String> =
        device.get(StoredVaultLogs.recordKey(bob.userId, v, "hashes"))
            ?.let { WireJson.json.decodeFromString(MapSerializer(Long.serializer(), String.serializer()), it) } ?: emptyMap()

    /** A read held after the server answered it: [reached] once the answer is in, handed up when [release] completes. */
    private class Hold {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }

    /** A client over the bed's server whose reads of a vault's history a case can fail or hold on their way back. */
    private class Tap(val inner: WireClient) : WireClient {
        override val origin: String get() = inner.origin
        override val stopped: Boolean get() = inner.stopped

        /** Once: run after the server answered a read and before the answer is handed up. */
        var afterFetch: (suspend () -> Unit)? = null

        /** Once: the next read runs this, then gets no answer. */
        var failNextAfter: (suspend () -> Unit)? = null

        /** Each read of a vault's history takes the first of these and is held with it. */
        val holds = ArrayDeque<Hold>()

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route != WireRoute.LOG_FETCH) return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            failNextAfter?.let { f ->
                failNextAfter = null
                f()
                return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
            val r = inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            holds.removeFirstOrNull()?.let { h ->
                h.reached.complete(Unit)
                h.release.await()
            }
            afterFetch?.let { f ->
                afterFetch = null
                f()
            }
            return r
        }
    }

    /** Bob's engine over [account] and [device] through a [Tap]. */
    private fun tapped(server: Server, account: AccountStateStore, device: DeviceState): Pair<StoredVaultLogs, Tap> {
        val tap = Tap(server.client(bob.userId))
        val host = object : VaultLogHost {
            override fun grantRow(vaultId: String) = server.grants[vaultId to bob.userId]
            override fun isCurrentContact(userId: String, identityPub: String) = userId == alice.userId && identityPub == alice.pub
            override fun currentContact(userId: String) = if (userId == alice.userId) io.silencelen.andvari.core.client.log.CurrentContact(alice.pub, true) else null
            override fun labelFor(userId: String, identityPub: String) = if (isCurrentContact(userId, identityPub)) "Alice" else null
            override fun vaultName(vaultId: String, vk: ByteArray) = "Family"
            override fun sealMeta(vaultId: String, vk: ByteArray, name: String) = "meta"
            override fun serverOwnerName(vaultId: String) = "someone"
        }
        return StoredVaultLogs(bob.userId, bob.sign, bob.box, bob.kem, bob.uvk, tap, crypto, device, account, host, { now }, { null }) to tap
    }

    private inner class Two(val server: Server, val v: String, val owner: StoredVaultLogs, val one: StoredVaultLogs, val ask1: Adoption.AskAccept,
        val two: StoredVaultLogs, val ask2: Adoption.AskAccept, val device: MemoryDeviceState, val tap: Tap)

    /** Alice adds Bob (a reader, the add at seq 1); both of Bob's devices read the add and are asked. Device 2 reads through a [Tap]. */
    private suspend fun secondDevice(server: Server): Two {
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val one = engine(server, bob, SharedState(), mapOf(alice.userId to alice.pub), MemoryDeviceState())
        val device = MemoryDeviceState()
        val (two, tap) = tapped(server, SharedState(), device)
        assertIs<VaultLogStatus.Verified>(one.refresh(v, null, null, force = true))
        assertIs<VaultLogStatus.Verified>(two.refresh(v, null, null, force = true))
        val ask1 = assertIs<Adoption.AskAccept>(one.adoption(v))
        val ask2 = assertIs<Adoption.AskAccept>(two.adoption(v))
        now += 1000
        return Two(server, v, a, one, ask1, two, ask2, device, tap)
    }

    /** What the course of two reads at once came to. */
    private class Course(val accepted: String, val newer: String, val older: String, val saved: String, val leaveKept: Boolean,
        val nextAdopted: Boolean, val next: String, val nextFetches: Int)

    /**
     * Device 2 starts a read that the server answers at the add (seq 1) and holds; device 1 declines and its leave is stored
     * (seq 2); device 2 accepts, its own read gets no answer; a later read verifies the leave; the held read completes last.
     * Where [hide], the server then serves the history only up to the add; then a sync.
     */
    private suspend fun CoroutineScope.twoReads(hide: Boolean): Course {
        val server = Server()
        val t = secondDevice(server)
        val gate = CompletableDeferred<Unit>()
        t.tap.afterFetch = { gate.await() }
        val older = async { t.two.refresh(t.v, null, null, force = true) }
        yield()
        t.one.answerIncoming(t.ask1, accept = false)
        assertEquals(3, server.logs.getValue(t.v).size, "device 1's leave is stored")
        val leave = 2L to hashAt(server, t.v, 2)
        t.tap.failNextAfter = {}
        val accepted = t.two.answerIncoming(t.ask2, accept = true)
        val newer = describe(t.two.refresh(t.v, null, null, force = true))
        gate.complete(Unit)
        val olderDone = describe(bounded(older))
        val saved = describe(t.two.status(t.v))
        val leaveKept = storedHashes(t.device, t.v)[leave.first] == leave.second
        if (hide) server.logs[t.v] = server.logs.getValue(t.v).take(2).toMutableList()
        val before = server.fetches
        val next = sync(server, t.two, t.v)
        val course = Course(accepted.toString(), newer, olderDone, saved, leaveKept, next is Adoption.Adopted, describe(t.two.status(t.v)), server.fetches - before)
        println("RAO|twoReads hide=$hide accepted=${course.accepted} newer=$newer older=$olderDone saved=$saved leaveKept=$leaveKept " +
            "nextAdopted=${course.nextAdopted} next=${course.next} nextFetches=${course.nextFetches}")
        assertEquals(notKnown(t.v), course.accepted, "the accept waits for a read")
        return course
    }

    /** The older read completes last, then the server hides the leave: the saved state keeps the leave, and the hide is found out. */
    @Test fun theOlderReadLastKeepsTheVerifiedLeaveAndItsHidingIsWithheld() = runBlocking<Unit> {
        val c = twoReads(hide = true)
        assertEquals(
            listOf("newer read" to "Removed", "saved after the older" to "Removed", "leave's hash kept" to true, "next adopted" to false, "next status" to "Withheld").toString(),
            listOf("newer read" to c.newer, "saved after the older" to c.saved, "leave's hash kept" to c.leaveKept, "next adopted" to c.nextAdopted, "next status" to c.next).toString(),
        )
    }

    /** The same course with an honest server: the device ends out of the vault, with nothing opened. */
    @Test fun theOlderReadLastWithAnHonestServerEndsRemoved() = runBlocking<Unit> {
        val c = twoReads(hide = false)
        assertEquals(
            listOf("newer read" to "Removed", "next adopted" to false, "next status" to "Removed").toString(),
            listOf("newer read" to c.newer, "next adopted" to c.nextAdopted, "next status" to c.next).toString(),
        )
    }

    /** The older read's caller gets what is stored (the leave read by the later one), so the next read repairs nothing. */
    @Test fun theOlderReadsCallerGetsTheStoredLaterAnswer() = runBlocking<Unit> {
        val c = twoReads(hide = false)
        assertEquals(
            listOf("older read's answer" to "Removed", "saved after the older" to "Removed", "next sync reads" to 0).toString(),
            listOf("older read's answer" to c.older, "saved after the older" to c.saved, "next sync reads" to c.nextFetches).toString(),
        )
    }

    /** A vault Alice made, with Bob added (seq 1), read by Bob's engine [b] through [tap]. */
    private inner class One(val server: Server, val a: StoredVaultLogs, val v: String, val b: StoredVaultLogs, val tap: Tap, val device: MemoryDeviceState,
        val account: SharedState)

    private suspend fun oneDevice(): One {
        val server = Server()
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val device = MemoryDeviceState()
        val account = SharedState()
        val (b, tap) = tapped(server, account, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        return One(server, a, v, b, tap, device, account)
    }

    /** Alice writes the next entry, then Bob's engine starts a read that the server answers and that is held with the hold returned. */
    private suspend fun CoroutineScope.heldRead(o: One, role: String, reads: MutableList<Deferred<VaultLogStatus>>): Hold {
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, role)))
        val h = Hold()
        o.tap.holds.addLast(h)
        reads += async { o.b.refresh(o.v, null, null, force = true) }
        reached(h)
        return h
    }

    /** Three reads at once, read i answered at seq 2 + i, let go in every one of the six orders. */
    @Test fun threeReadsAtOnceInEveryOrderKeepTheHighestHeadAndEveryHash() = runBlocking<Unit> {
        val orders = listOf(listOf(0, 1, 2), listOf(0, 2, 1), listOf(1, 0, 2), listOf(1, 2, 0), listOf(2, 0, 1), listOf(2, 1, 0))
        val expected = ArrayList<String>()
        val actual = ArrayList<String>()
        for (order in orders) {
            val o = oneDevice()
            val reads = ArrayList<Deferred<VaultLogStatus>>()
            val holds = listOf("writer", "reader", "writer").map { heldRead(o, it, reads) }
            var highest = 1L
            val answers = ArrayList<String>()
            for (i in order) {
                holds[i].release.complete(Unit)
                answers += describe(bounded(reads[i]))
                highest = maxOf(highest, 2L + i)
                expected += "$order read $i: Verified:$highest"
            }
            order.forEachIndexed { n, i -> actual += "$order read $i: ${answers[n]}" }
            val all = (0..4).associate { it.toLong() to hashAt(o.server, o.v, it) }
            expected += "$order saved: Verified:4, every hash"
            actual += "$order saved: ${describe(o.b.status(o.v))}, ${if (storedHashes(o.device, o.v) == all) "every hash" else "hashes ${storedHashes(o.device, o.v).keys}"}"
        }
        println("RAO|threeReads $actual")
        assertEquals(expected.toString(), actual.toString())
    }

    /**
     * Two reads at one position with other content: read A is answered with Alice's entry X at seq 2 and held; the server
     * then serves another validly signed entry Y at seq 2, which read B verifies and saves; A completes last. A's hash at
     * seq 2 is not the stored one, so nothing of A is saved and the vault is frozen there, as is the next read, served Y.
     */
    @Test fun twoReadsAtOneHeadWithOtherContentFreezeAtThatPlaceAndKeepTheFirstSave() = runBlocking<Unit> {
        val o = oneDevice()
        val a2 = engine(o.server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        assertIs<VaultLogStatus.Verified>(a2.refresh(o.v, null, null, force = true))
        val reads = ArrayList<Deferred<VaultLogStatus>>()
        val h = heldRead(o, "writer", reads)
        val x = hashAt(o.server, o.v, 2)
        o.server.logs[o.v] = o.server.logs.getValue(o.v).take(2).toMutableList()
        now += 1000
        assertIs<AppendOutcome.Appended>(a2.append(o.v, LogAction.Role(bob.userId, "writer")))
        val y = hashAt(o.server, o.v, 2)
        val newer = describe(o.b.refresh(o.v, null, null, force = true))
        val afterNewer = storedHashes(o.device, o.v)[2L]
        h.release.complete(Unit)
        val older = describe(bounded(reads[0]))
        val afterOlder = storedHashes(o.device, o.v)[2L]
        sync(o.server, o.b, o.v)
        val next = describe(o.b.status(o.v))
        println("RAO|sameHead x!=y=${x != y} newer=$newer afterNewerIsY=${afterNewer == y} older=$older afterOlderIsX=${afterOlder == x} next=$next")
        assertEquals(
            listOf("two entries" to true, "newer read" to "Verified:2", "saved after it" to "Y", "older read" to "Frozen:2", "saved after the older" to "Y", "next read" to "Frozen:2").toString(),
            listOf("two entries" to (x != y), "newer read" to newer, "saved after it" to (if (afterNewer == y) "Y" else "$afterNewer"), "older read" to older,
                "saved after the older" to (when (afterOlder) { x -> "X"; y -> "Y"; else -> "$afterOlder" }), "next read" to next).toString(),
        )
    }

    /** A read served an entry that does not verify leaves the stored state and its hashes as they were. */
    @Test fun aReadThatFailsItsVerificationLeavesTheStoredStateAsItWas() = runBlocking<Unit> {
        val o = oneDevice()
        val state = o.device.get(StoredVaultLogs.recordKey(bob.userId, o.v, StoredVaultLogs.STATE_PART))
        val hashes = storedHashes(o.device, o.v)
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, "writer")))
        o.server.forgeAt = 2
        val read = o.b.refresh(o.v, null, null, force = true)
        assertEquals(
            listOf("read" to "Failed", "state as it was" to true, "hashes as they were" to true).toString(),
            listOf("read" to describe(read), "state as it was" to (o.device.get(StoredVaultLogs.recordKey(bob.userId, o.v, StoredVaultLogs.STATE_PART)) == state),
                "hashes as they were" to (storedHashes(o.device, o.v) == hashes)).toString(),
        )
    }

    /** An older read that fails its verification and completes last leaves what a later read saved as it was. */
    @Test fun anOlderReadThatFailsItsVerificationLastLeavesTheLaterSaveAsItWas() = runBlocking<Unit> {
        val o = oneDevice()
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, "writer")))
        o.server.forgeAt = 2
        val h = Hold()
        o.tap.holds.addLast(h)
        val reads = listOf(async { o.b.refresh(o.v, null, null, force = true) })
        reached(h)
        o.server.forgeAt = null
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, "reader")))
        val newer = describe(o.b.refresh(o.v, null, null, force = true))
        val state = o.device.get(StoredVaultLogs.recordKey(bob.userId, o.v, StoredVaultLogs.STATE_PART))
        val hashes = storedHashes(o.device, o.v)
        h.release.complete(Unit)
        val older = describe(bounded(reads[0]))
        assertEquals(
            listOf("newer read" to "Verified:3", "older read" to "Failed", "state as it was" to true, "hashes as they were" to true, "hashes" to 4).toString(),
            listOf("newer read" to newer, "older read" to older, "state as it was" to (o.device.get(StoredVaultLogs.recordKey(bob.userId, o.v, StoredVaultLogs.STATE_PART)) == state),
                "hashes as they were" to (storedHashes(o.device, o.v) == hashes), "hashes" to storedHashes(o.device, o.v).size).toString(),
        )
    }

    /** A case that runs at most [CASE_MS]. */
    private fun caseBound(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(CASE_MS) { body() } }

    private fun storedState(o: One): String? = o.device.get(StoredVaultLogs.recordKey(bob.userId, o.v, StoredVaultLogs.STATE_PART))

    /** Starts a read of [o]'s vault while the server serves [log], held once the server answered it. */
    private suspend fun CoroutineScope.heldOn(o: One, log: List<String>): Pair<Hold, Deferred<VaultLogStatus>> {
        o.server.logs[o.v] = log.toMutableList()
        val h = Hold()
        o.tap.holds.addLast(h)
        val read = async { o.b.refresh(o.v, null, null, force = true) }
        reached(h)
        return h to read
    }

    /**
     * Two branches of [o]'s vault that part at seq 2: Alice's entries up to [xHead] (branch X), and those of another of
     * Alice's devices up to [yHead] over the same seq 1 (branch Y). The server serves Y when this returns.
     */
    private suspend fun branches(o: One, xHead: Int, yHead: Int): Pair<List<String>, List<String>> {
        val a2 = engine(o.server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        assertIs<VaultLogStatus.Verified>(a2.refresh(o.v, null, null, force = true))
        for (i in 2..xHead) {
            now += 1000
            assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, if (i % 2 == 0) "writer" else "reader")))
        }
        val x = o.server.logs.getValue(o.v).toList()
        o.server.logs[o.v] = x.take(2).toMutableList()
        for (i in 2..yHead) {
            now += 1000
            assertIs<AppendOutcome.Appended>(a2.append(o.v, LogAction.Role(bob.userId, if (i % 2 == 0) "writer" else "reader")))
        }
        val y = o.server.logs.getValue(o.v).toList()
        assertEquals(true, x[2] != y[2], "the branches part at seq 2")
        return x to y
    }

    /** After a freeze: each branch served in turn, a sync and a forced read of each. */
    private suspend fun laterReads(o: One, logs: List<List<String>>): List<String> {
        val later = ArrayList<String>()
        for (log in logs) {
            o.server.logs[o.v] = log.toMutableList()
            sync(o.server, o.b, o.v)
            later += describe(o.b.status(o.v))
            later += describe(o.b.refresh(o.v, null, null, force = true))
        }
        return later
    }

    /**
     * Two reads at once, each served another branch at seq 2 (X up to [xHead], Y up to [yHead]); X's read completes first
     * where [xFirst]. The read that completes first is saved; the other saves nothing and freezes the vault at seq 2, its
     * head equal to, above or below the stored one. Then neither branch reads as verified, and the entry verified first
     * keeps its hash.
     */
    private fun twoBranchesAtOnce(xHead: Int, yHead: Int, xFirst: Boolean) = caseBound {
        val o = oneDevice()
        val (x, y) = branches(o, xHead, yHead)
        val (hx, rx) = heldOn(o, x)
        val (hy, ry) = heldOn(o, y)
        val (h1, r1) = if (xFirst) hx to rx else hy to ry
        val (h2, r2) = if (xFirst) hy to ry else hx to rx
        val firstLog = if (xFirst) x else y
        h1.release.complete(Unit)
        val first = describe(bounded(r1))
        val state = storedState(o)
        val hashes = storedHashes(o.device, o.v)
        h2.release.complete(Unit)
        val second = describe(bounded(r2))
        val nothingWritten = storedState(o) == state && storedHashes(o.device, o.v) == hashes
        val later = laterReads(o, listOf(x, y, x))
        val firstKept = storedHashes(o.device, o.v)[2L] == hashOf(firstLog[2])
        val out = listOf("first" to first, "second" to second, "nothing written" to nothingWritten, "later" to later, "first's entry kept" to firstKept,
            "writeAllowed" to o.b.writeAllowed(o.v))
        println("RAO|twoBranches x=$xHead y=$yHead xFirst=$xFirst $out")
        assertEquals(
            listOf("first" to "Verified:${firstLog.size - 1}", "second" to "Frozen:2", "nothing written" to true, "later" to List(6) { "Frozen:2" },
                "first's entry kept" to true, "writeAllowed" to false).toString(),
            out.toString(),
        )
    }

    private fun hashOf(frame: String): String = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(frame)))

    @Test fun twoBranchesAtOneHeadTheOtherLast() = twoBranchesAtOnce(xHead = 2, yHead = 2, xFirst = false)

    @Test fun twoBranchesAtOneHeadTheOtherFirst() = twoBranchesAtOnce(xHead = 2, yHead = 2, xFirst = true)

    @Test fun twoBranchesTheHigherLast() = twoBranchesAtOnce(xHead = 3, yHead = 2, xFirst = false)

    @Test fun twoBranchesTheHigherFirst() = twoBranchesAtOnce(xHead = 3, yHead = 2, xFirst = true)

    @Test fun twoBranchesTheLowerLast() = twoBranchesAtOnce(xHead = 2, yHead = 3, xFirst = false)

    @Test fun twoBranchesTheLowerFirst() = twoBranchesAtOnce(xHead = 2, yHead = 3, xFirst = true)

    /**
     * Three reads at once: two of branch X (served up to seq 2 and up to seq 3) and one of branch Y (up to seq 2), let go
     * in every order. Once both branches have completed, the vault is frozen at seq 2, and it stays frozen.
     */
    @Test fun threeReadsOneOfAnotherBranchFreezeInEveryOrder() = caseBound {
        val orders = listOf(listOf(0, 1, 2), listOf(0, 2, 1), listOf(1, 0, 2), listOf(1, 2, 0), listOf(2, 0, 1), listOf(2, 1, 0))
        val expected = ArrayList<String>()
        val actual = ArrayList<String>()
        for (order in orders) {
            val o = oneDevice()
            val (x, y) = branches(o, xHead = 3, yHead = 2)
            val reads = listOf(x.take(3), x, y).map { heldOn(o, it) }
            val answers = ArrayList<String>()
            for (i in order) {
                reads[i].first.release.complete(Unit)
                answers += describe(bounded(reads[i].second))
            }
            val later = laterReads(o, listOf(x, y))
            expected += "$order last: Frozen:2, then ${List(4) { "Frozen:2" }}, writeAllowed false"
            actual += "$order last: ${answers.last()}, then $later, writeAllowed ${o.b.writeAllowed(o.v)}"
        }
        println("RAO|threeBranchReads $actual")
        assertEquals(expected.toString(), actual.toString())
    }

    /**
     * No false freeze where a read holds only a part of the places: read A begins holding the hashes at seq 0 and 1 and is
     * served the history up to seq 3; the device's record then holds only the hash at seq 1 (as a state saved with fewer
     * hashes), and read B, begun with it, is served the history up to seq 2 and saved. A completes last: only the places
     * both hold are compared, so A is saved, verified, with every hash.
     */
    @Test fun aReadThatHoldsOnlyAPartOfThePlacesFreezesNothing() = caseBound {
        val o = oneDevice()
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, "writer")))
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, "reader")))
        val full = o.server.logs.getValue(o.v).toList()
        val (h, older) = heldOn(o, full)
        o.device.set(StoredVaultLogs.recordKey(bob.userId, o.v, "hashes"),
            WireJson.json.encodeToString(MapSerializer(Long.serializer(), String.serializer()), mapOf(1L to hashOf(full[1]))))
        o.server.logs[o.v] = full.take(3).toMutableList()
        val newer = describe(o.b.refresh(o.v, null, null, force = true))
        val afterNewer = storedHashes(o.device, o.v).keys.sorted()
        o.server.logs[o.v] = full.toMutableList()
        h.release.complete(Unit)
        val olderDone = describe(bounded(older))
        val every = storedHashes(o.device, o.v) == full.indices.associate { it.toLong() to hashOf(full[it]) }
        val out = listOf("newer" to newer, "saved after it" to afterNewer, "older" to olderDone, "every hash" to every, "then" to describe(o.b.status(o.v)))
        println("RAO|partOfThePlaces $out")
        assertEquals(
            listOf("newer" to "Verified:2", "saved after it" to listOf(1L, 2L), "older" to "Verified:3", "every hash" to true, "then" to "Verified:3").toString(),
            out.toString(),
        )
    }

    /** A read held while the device's hash record turns unreadable saves nothing over it: the vault stays failed. */
    @Test fun aHashRecordThatCannotBeReadIsNotWrittenOverByAReadUnderWay() = caseBound {
        val o = oneDevice()
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, "writer")))
        val (h, read) = heldOn(o, o.server.logs.getValue(o.v).toList())
        val key = StoredVaultLogs.recordKey(bob.userId, o.v, "hashes")
        o.device.set(key, "not a record")
        h.release.complete(Unit)
        val done = describe(bounded(read))
        assertEquals(
            listOf("read" to "Failed", "record as it was" to true).toString(),
            listOf("read" to done, "record as it was" to (o.device.get(key) == "not a record")).toString(),
        )
    }

    /** The account's record of the vault at [seq], as another device of Bob's account writes it. */
    private fun record(o: One, seq: Long, hash: String) {
        o.account.doc = o.account.doc.copy(vaults = o.account.doc.vaults + (o.v to VaultRecord(o.v, hashAt(o.server, o.v, 0), seq, hash)))
    }

    /**
     * An older read that comes out withheld after a later read saved further: the account's record names seq 3; read A is
     * served only up to seq 2 and held; read B is served seq 3 and saved; A completes last, withheld. The later save stays;
     * then a server serving only up to seq 2 is withheld, and the whole history verifies again.
     */
    @Test fun anOlderReadWithheldAfterALaterSaveLeavesTheLaterSave() = caseBound {
        val o = oneDevice()
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, "writer")))
        now += 1000
        assertIs<AppendOutcome.Appended>(o.a.append(o.v, LogAction.Role(bob.userId, "reader")))
        val full = o.server.logs.getValue(o.v).toList()
        record(o, 3, hashOf(full[3]))
        val (h, older) = heldOn(o, full.take(3))
        o.server.logs[o.v] = full.toMutableList()
        val newer = describe(o.b.refresh(o.v, null, null, force = true))
        val state = storedState(o)
        val hashes = storedHashes(o.device, o.v)
        h.release.complete(Unit)
        val olderDone = describe(bounded(older))
        val kept = storedState(o) == state && storedHashes(o.device, o.v) == hashes
        o.server.logs[o.v] = full.take(3).toMutableList()
        sync(o.server, o.b, o.v)
        val shorter = describe(o.b.status(o.v))
        o.server.logs[o.v] = full.toMutableList()
        sync(o.server, o.b, o.v)
        val honest = describe(o.b.status(o.v))
        val out = listOf("newer" to newer, "hashes after newer" to hashes.size, "older" to olderDone, "kept" to kept, "then served to seq 2" to shorter, "then honest" to honest)
        println("RAO|withheldOlder $out")
        assertEquals(
            listOf("newer" to "Verified:3", "hashes after newer" to 4, "older" to "Withheld", "kept" to true, "then served to seq 2" to "Withheld", "then honest" to "Verified:3").toString(),
            out.toString(),
        )
    }
}
