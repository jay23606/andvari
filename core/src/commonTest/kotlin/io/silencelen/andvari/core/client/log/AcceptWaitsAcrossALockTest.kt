package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.client.state.AccountStateStore
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/**
 * An accept that waits for a read of the vault's log keeps waiting across a lock and an unlock, or a restart: a vault this
 * account has not adopted, whose accept is recorded, waits until a read of its log completes in the new run (one read for
 * each such vault at a start, none for any other). And only a read whose fetch began after the accept counts for it: a read
 * already on its way when the accept is given says nothing of a leave stored since.
 */
class AcceptWaitsAcrossALockTest : SentPlaceBed() {

    private companion object {
        /** The longest a case waits for a read held on its way back: past it the case fails instead of waiting on. */
        const val AWAIT_MS = 10_000L
    }

    /** [read]'s result, or a failure (the read cancelled) where it has not completed within [AWAIT_MS]. */
    private suspend fun bounded(read: Deferred<VaultLogStatus>): VaultLogStatus =
        withTimeoutOrNull(AWAIT_MS) { read.await() } ?: run {
            read.cancel()
            fail("a read held on its way back was never let go")
        }

    private fun served(server: Server, v: String): Pair<Long, String> {
        val log = server.logs.getValue(v)
        return (log.size - 1L) to Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))
    }

    /** What the app's sync does for this vault: a look against the served head, then the adoption rules. */
    private suspend fun sync(server: Server, b: StoredVaultLogs, v: String): Adoption {
        val (seq, hash) = served(server, v)
        b.refresh(v, seq, hash, force = false)
        return b.adoption(v)
    }

    private fun describe(st: VaultLogStatus): String = when (st) {
        is VaultLogStatus.Verified -> "Verified:${st.state.headSeq}"
        else -> st::class.simpleName.toString()
    }

    private fun notKnown(v: String) = Adoption.AcceptWaits(v).toString()

    /** A client over the bed's server whose reads of a vault's history a case can fail or hold on their way back. */
    private class Tap(val inner: WireClient) : WireClient {
        override val origin: String get() = inner.origin
        override val stopped: Boolean get() = inner.stopped

        /** Once: run after the server answered a read and before the answer is handed up. */
        var afterFetch: (suspend () -> Unit)? = null

        /** Once: the next read runs this, then gets no answer. */
        var failNextAfter: (suspend () -> Unit)? = null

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
        val two: StoredVaultLogs, val ask2: Adoption.AskAccept, val state: SharedState, val device: MemoryDeviceState)

    /**
     * Alice adds Bob (a reader, the add at seq 1); both of Bob's devices read the add and are asked. Device 1's writes to
     * the account's record never reach device 2 (its own store). Where [decline], device 1 declines and its leave is stored.
     */
    private suspend fun secondDevice(server: Server, decline: Boolean = true, makeTwo: ((SharedState, MemoryDeviceState) -> StoredVaultLogs)? = null): Two {
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val one = engine(server, bob, SharedState(), mapOf(alice.userId to alice.pub), MemoryDeviceState())
        val state = SharedState()
        val device = MemoryDeviceState()
        val two = makeTwo?.invoke(state, device) ?: engine(server, bob, state, mapOf(alice.userId to alice.pub), device)
        assertIs<VaultLogStatus.Verified>(one.refresh(v, null, null, force = true))
        assertIs<VaultLogStatus.Verified>(two.refresh(v, null, null, force = true))
        val ask1 = assertIs<Adoption.AskAccept>(one.adoption(v))
        val ask2 = assertIs<Adoption.AskAccept>(two.adoption(v))
        now += 1000
        if (decline) {
            one.answerIncoming(ask1, accept = false)
            assertEquals(3, server.logs.getValue(v).size, "device 1's leave is stored")
        }
        return Two(server, v, a, one, ask1, two, ask2, state, device)
    }

    /** A lock and an unlock: a new engine over the same records. */
    private fun unlocked(server: Server, state: SharedState, device: MemoryDeviceState) = engine(server, bob, state, mapOf(alice.userId to alice.pub), device)

    /** A restart: a new engine over a copy of the records as they were stored, the earlier engine never used again. */
    private fun restarted(server: Server, state: SharedState, device: MemoryDeviceState): StoredVaultLogs {
        val copy = MemoryDeviceState()
        for (key in device.keys()) copy.set(key, device.get(key))
        val account = SharedState()
        account.doc = state.doc
        return engine(server, bob, account, mapOf(alice.userId to alice.pub), copy)
    }

    /**
     * Device 1 declines and its leave is stored; the person accepts on device 2 while reads of the log fail. A new engine
     * over device 2's records: its first sync, reads still failing, does not take the accept. Once reads work, the sync
     * reads the log first and follows it: out.
     */
    private suspend fun acceptAcross(again: (Two) -> StoredVaultLogs) {
        val t = secondDevice(Server())
        t.server.logReadsDown = true
        val accepted = t.two.answerIncoming(t.ask2, accept = true)
        val b = again(t)
        val down = sync(t.server, b, t.v)
        t.server.logReadsDown = false
        val fetches = t.server.fetches
        val up = sync(t.server, b, t.v)
        assertEquals(
            listOf("the accept" to notKnown(t.v), "first sync, reads failing" to notKnown(t.v), "read first" to true, "then adopted" to false,
                "then" to "Removed").toString(),
            listOf("the accept" to accepted.toString(), "first sync, reads failing" to down.toString(), "read first" to (t.server.fetches > fetches),
                "then adopted" to (up is Adoption.Adopted), "then" to describe(b.status(t.v))).toString(),
            "then: $up",
        )
    }

    @Test fun anAcceptWaitingForItsReadStillWaitsAfterALockAndAnUnlock() = runBlocking<Unit> {
        acceptAcross { unlocked(it.server, it.state, it.device) }
    }

    @Test fun anAcceptWaitingForItsReadStillWaitsAfterARestart() = runBlocking<Unit> {
        acceptAcross { restarted(it.server, it.state, it.device) }
    }

    /**
     * A read of device 2 is answered before device 1's leave is stored and is still on its way back when the person
     * accepts there; the accept's own read gets no answer, and the earlier read completes meanwhile. It began before the
     * accept: it does not count, and the accept is not taken. The next read shows the leave.
     */
    @Test fun aReadBegunBeforeTheAcceptDoesNotTakeIt() = runBlocking<Unit> {
        var tap: Tap? = null
        val server = Server()
        val t = secondDevice(server, decline = false) { s, d -> tapped(server, s, d).also { tap = it.second }.first }
        val gate = CompletableDeferred<Unit>()
        tap!!.afterFetch = { gate.await() }
        val early = async { t.two.refresh(t.v, null, null, force = true) }
        yield()
        t.one.answerIncoming(t.ask1, accept = false)
        val stored = server.logs.getValue(t.v).size == 3
        tap!!.failNextAfter = {
            gate.complete(Unit)
            repeat(5) { yield() }
        }
        val accepted = t.two.answerIncoming(t.ask2, accept = true)
        // Bounded: where the accept made no read of its own, the early read is never let go, and the case fails here.
        val earlyDone = describe(bounded(early))
        val after = describe(t.two.refresh(t.v, null, null, force = true))
        assertEquals(
            listOf("leave stored" to true, "early read" to "Verified:1", "the accept" to notKnown(t.v), "after" to "Removed").toString(),
            listOf("leave stored" to stored, "early read" to earlyDone, "the accept" to accepted.toString(), "after" to after).toString(),
        )
    }

    /** Alice's vault with Bob added (a reader), read by Bob's engine [b]. */
    private suspend fun invited(server: Server, b: StoredVaultLogs): String {
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        return v
    }

    /**
     * An honest server: a plain accept while reads fail, then a lock. With no connection the new engine keeps the accept
     * waiting and sends nothing; once the server answers, a read completes with no leave and the accept is taken, with
     * nothing signed, the account's answer written once and the self-wrap posted once.
     */
    @Test fun afterALockAReadWithNoLeaveTakesTheAcceptAndNothingIsSentTwice() = runBlocking<Unit> {
        val server = Server()
        val state = SharedState()
        val device = MemoryDeviceState()
        val first = unlocked(server, state, device)
        val v = invited(server, first)
        val ask = assertIs<Adoption.AskAccept>(first.adoption(v))
        val appends = server.appends
        server.logReadsDown = true
        val accepted = first.answerIncoming(ask, accept = true)
        val record = state.doc.accepted[v]
        server.logReadsDown = false
        val b = unlocked(server, state, device)
        server.down = true
        val offline = sync(server, b, v)
        val wrapsOffline = server.selfWraps
        server.down = false
        val fetches = server.fetches
        val up = sync(server, b, v)
        assertEquals(
            listOf("the accept" to notKnown(v), "the record" to AcceptedRecord.ACCEPT, "no connection" to notKnown(v), "self-wraps then" to 0,
                "once it answers" to Adoption.Adopted(v, KeySource.GRANT).toString(), "reads" to 1, "sent" to 0, "record written once" to true,
                "self-wraps" to 1).toString(),
            listOf("the accept" to accepted.toString(), "the record" to record?.decision, "no connection" to offline.toString(), "self-wraps then" to wrapsOffline,
                "once it answers" to up.toString(), "reads" to (server.fetches - fetches), "sent" to (server.appends - appends),
                "record written once" to (state.doc.accepted[v] == record), "self-wraps" to server.selfWraps).toString(),
        )
    }

    /**
     * The price at a start: three of Alice's vaults with Bob added, on one device of Bob's. The accept of the first is
     * recorded and not taken (reads failed), the second is accepted and adopted, the third not answered. After a lock, the
     * first sync of each reads the first vault's log once, and neither of the others; a second sync reads nothing.
     */
    @Test fun atAStartOnlyAVaultWhoseAcceptWaitsIsReadOnce() = runBlocking<Unit> {
        val server = Server()
        val state = SharedState()
        val device = MemoryDeviceState()
        val first = unlocked(server, state, device)
        val waiting = invited(server, first)
        val adopted = invited(server, first)
        val asked = invited(server, first)
        server.logReadsDown = true
        assertEquals(notKnown(waiting), first.answerIncoming(assertIs<Adoption.AskAccept>(first.adoption(waiting)), accept = true).toString())
        server.logReadsDown = false
        assertIs<Adoption.Adopted>(first.answerIncoming(assertIs<Adoption.AskAccept>(first.adoption(adopted)), accept = true))
        assertIs<Adoption.AskAccept>(first.adoption(asked))
        val b = unlocked(server, state, device)
        val reads = LinkedHashMap<String, Int>()
        val answers = LinkedHashMap<String, String>()
        for ((name, v) in listOf("accept waits" to waiting, "adopted" to adopted, "no accept" to asked)) {
            val before = server.fetches
            answers[name] = sync(server, b, v)::class.simpleName.toString()
            reads[name] = server.fetches - before
        }
        val before = server.fetches
        for (v in listOf(waiting, adopted, asked)) sync(server, b, v)
        assertEquals(
            listOf("reads" to mapOf("accept waits" to 1, "adopted" to 0, "no accept" to 0), "answers" to mapOf("accept waits" to "Adopted", "adopted" to "Adopted",
                "no accept" to "AskAccept"), "second sync reads" to 0).toString(),
            listOf("reads" to reads, "answers" to answers, "second sync reads" to (server.fetches - before)).toString(),
        )
    }

    /**
     * Two reads of one vault at once: one is answered before Alice's next entry and is still on its way back when the
     * person accepts; the accept's own read gets no answer; a later read (begun after the accept) completes, and the earlier
     * one completes last. The earlier read verified less than what is stored by then: it is not saved and not counted, and
     * its caller gets the stored, later answer. The later read, begun after the accept, stays the one that counts, so the
     * accept is taken at once, and the next read keeps it.
     */
    @Test fun anOlderReadThatCompletesLastDoesNotCountAsBegunAfterTheAccept() = runBlocking<Unit> {
        var tap: Tap? = null
        val server = Server()
        val t = secondDevice(server, decline = false) { s, d -> tapped(server, s, d).also { tap = it.second }.first }
        val gate = CompletableDeferred<Unit>()
        tap!!.afterFetch = { gate.await() }
        val older = async { t.two.refresh(t.v, null, null, force = true) }
        yield()
        now += 1000
        assertIs<AppendOutcome.Appended>(t.owner.append(t.v, LogAction.Role(bob.userId, "writer")))
        tap!!.failNextAfter = {}
        val accepted = t.two.answerIncoming(t.ask2, accept = true)
        val newer = describe(t.two.refresh(t.v, null, null, force = true))
        gate.complete(Unit)
        val olderDone = describe(bounded(older))
        val then = t.two.adoption(t.v)
        val after = describe(t.two.refresh(t.v, null, null, force = true))
        val taken = t.two.adoption(t.v)
        assertEquals(
            listOf("the accept" to notKnown(t.v), "newer read" to "Verified:2", "older read last" to "Verified:2", "then" to true,
                "next read" to "Verified:2", "taken" to true).toString(),
            listOf("the accept" to accepted.toString(), "newer read" to newer, "older read last" to olderDone, "then" to (then is Adoption.Adopted),
                "next read" to after, "taken" to (taken is Adoption.Adopted)).toString(),
        )
    }
}
