package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.log.VaultLogHost
import io.silencelen.andvari.core.client.log.VaultLogStatus
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A person whom the owner removed from a shared vault and added again, whose device adopted that later add, and who
 * then left or was removed. This device reads the vault's log again from its genesis, and that read COMPLETES: the server
 * serves one entry of another vault after the head in the first fetch of a read only, so the read starts again from the
 * genesis, and the fetch from the genesis gets the true log. A leave stays the person's own leave, an owner's removal
 * stays the owner's removal, and a later add is asked, never adopted on the strength of the earlier one.
 *
 * Real: the item engine over a durable cache and the trust engine on a stand-in log server ([TrustBed]). Stand-in: the
 * item server, and a wrapper of the log server that adds the foreign entry to one fetch.
 */
class ItemEngineLeaveCompletedRereadTest {

    private val crypto = createCryptoProvider()

    /** Wraps the log server: while [foreign] is set, the next fetch of [vault] with an `after=` sees it appended, once. */
    private class OneShotForeign(val inner: WireClient, val log: () -> MutableList<String>, val vault: String) : WireClient by inner {
        var foreign: String? = null
        var fired = 0
        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val f = foreign
            if (f != null && route == WireRoute.LOG_FETCH && pathParams["vaultId"] == vault && query != null) {
                foreign = null
                fired++
                val l = log()
                l.add(f)
                try {
                    return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                } finally {
                    l.removeAt(l.size - 1)
                }
            }
            return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
    }

    private class Bed(val bed: TrustBed, val s: TrustBed.Shared) {
        val r: ItemRig get() = bed.rig
        val v: String get() = s.vaultId
        var engine: ItemEngine = bed.rig.engine
        var logs: StoredVaultLogs = bed.logs
        var hostile: OneShotForeign? = null
        fun notices(): List<String> = engine.notices().filter { it.vaultId == v }.map { it.kind }
        fun kept(): List<Any?> {
            val held = engine.heldVaults().singleOrNull { it.vaultId == v } ?: return listOf("nothing kept")
            return listOf(held.reason, engine.heldItems(v).map { it.doc.name }.sorted(), held.parkedCount, engine.waitingChanges(v).size)
        }
        fun removedByOwner(): Boolean? = (logs.status(v) as? VaultLogStatus.Removed)?.byOwner
        fun adoptionStored(): Boolean = bed.device.get("ovh.log|${r.userId}|adopted")?.contains("\"$v\"") == true
        fun readsTheEnd() = runBlocking {
            logs.refresh(v, null, null, force = true)
            r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(v)))
            engine.sync().ok()
        }
        fun served() = runBlocking {
            r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(bed.vaultRow(s)), grants = listOf(bed.grantRow(s))))
            engine.sync().ok()
        }
        fun plainPass() = runBlocking {
            r.server.queue.add(r.response(r.server.rev + 1))
            engine.sync().ok()
        }
    }

    private fun TrustBed.ownerDoes(v: String, action: LogAction) = runBlocking {
        rig.now += 1000
        owner.refresh(v, null, null, force = true)
        val out = owner.append(v, action)
        check(out is AppendOutcome.Appended) { "the owner's $action: $out" }
    }

    private fun ItemRig.queuedChange(v: String) = runBlocking {
        server.offline = true
        engine.save(null, doc.copy(name = "mine"), v)
        server.offline = false
        check(engine.waitingChanges(v).size == 1) { "the change waits in the queue" }
    }

    private fun TrustBed.served(s: TrustBed.Shared) = runBlocking {
        rig.server.queue.add(rig.response(rig.server.rev + 1, vaults = listOf(vaultRow(s)), grants = listOf(grantRow(s))))
        rig.engine.sync().ok()
    }

    private fun Bed.accepted() = runBlocking {
        logs.refresh(v, null, null, force = true)
        val ask = logs.adoption(v) as Adoption.AskAccept
        check(logs.answerIncoming(ask, accept = true) is Adoption.Adopted) { "the accept is recorded" }
        bed.served(s)
        check(engine.vaults().any { it.vaultId == v }) { "the vault opens again" }
    }

    private fun TrustBed.removedAndAddedAgain(s: TrustBed.Shared) = runBlocking {
        ownerDoes(s.vaultId, LogAction.Remove(rig.userId))
        ownerDoes(s.vaultId, LogAction.Add(rig.userId, "writer"))
        logs.refresh(s.vaultId, null, null, force = true)
        check(logs.adoption(s.vaultId) is Adoption.AskAccept) { "the later add is asked" }
        served(s)
        check(rig.engine.vaults().none { it.vaultId == s.vaultId }) { "the vault is closed while the add waits" }
    }

    /** A shared vault with a change waiting in the queue, then removed and added again: the later add waits for an answer. */
    private fun waitingAfterARemoval(): Bed {
        val bed = TrustBed(DurableCache())
        val s = bed.share { listOf(bed.row(it, bed.rig.id(), "wifi", 7)) }
        bed.rig.queuedChange(s.vaultId)
        bed.removedAndAddedAgain(s)
        return Bed(bed, s)
    }

    private fun account(r: ItemRig): OpenedAccount {
        val box = crypto.boxKeypairFromSeed(ByteArray(32) { 5 })
        val sign = crypto.signKeypairFromSeed(ByteArray(32) { 5 })
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(box.publicKey), "instance", r.personal, 0), "00".repeat(32))
        val kem = io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(crypto, ByteArray(32) { 5 })
        return OpenedAccount(r.userId, ByteArray(32) { 6 }, box, sign, kem, genesis, r.personal, r.personalKey.copyOf())
    }

    private fun hostHere(b: Bed) = object : VaultLogHost {
        override fun grantRow(vaultId: String) = b.bed.logServer.grants[vaultId to b.r.userId]
        override fun isCurrentContact(userId: String, identityPub: String) = b.bed.contacts[userId] == identityPub
        override fun currentContact(userId: String) = b.bed.contacts[userId]?.let { io.silencelen.andvari.core.client.log.CurrentContact(it, true) }
        override fun labelFor(userId: String, identityPub: String) = if (b.bed.contacts[userId] == identityPub) "Owner" else null
        override fun vaultName(vaultId: String, vk: ByteArray) = "Family"
        override fun sealMeta(vaultId: String, vk: ByteArray, name: String) = "meta"
        override fun serverOwnerName(vaultId: String) = "someone"
    }

    /** A new start of this device, over the same stored state, whose trust engine talks to the one-shot wrapper. */
    private fun Bed.startedAgainOverHostile() {
        val r = this.r
        val h = OneShotForeign(bed.logServer.client(r.userId), { bed.logServer.logs.getValue(v) }, v)
        hostile = h
        logs = StoredVaultLogs.forAccount(account(r), h, crypto, bed.device, bed.accountState, hostHere(this), { r.now }, { null })
        engine = ItemEngine(r.server, SessionVaultKeys(account(r), logs, VaultRows(crypto), bed.device), r.gate, r.cache, r.userId, r.crypto, { r.now })
    }

    /** Another device of the same account, with a device state of its own. */
    private fun otherDevice(b: Bed): StoredVaultLogs =
        StoredVaultLogs.forAccount(account(b.r), b.bed.logServer.client(b.r.userId), crypto, MemoryDeviceState(), b.bed.accountState, hostHere(b), { b.r.now }, { null })

    /** The other device leaves [b]'s vault: it reads the log first, leaves, and reads its own leave before this device does. */
    private fun StoredVaultLogs.leaves(b: Bed) = runBlocking {
        refresh(b.v, null, null, force = true)
        b.r.now += 1000
        val out = append(b.v, LogAction.Leave)
        check(out is AppendOutcome.Appended) { "the other device's leave: $out" }
        refresh(b.v, null, null, force = true)
    }

    /** A validly signed entry of another vault at position [seq]: served after this vault's head, it chains onto nothing here. */
    private fun Bed.foreignFrameAt(seq: Int): String = runBlocking {
        val made = bed.owner.append(null, LogAction.Create("Other")) as AppendOutcome.Appended
        val o = made.state.vaultId
        var add = true
        var steps = 0
        while (bed.logServer.logs.getValue(o).size <= seq) {
            check(++steps < 64) { "the other vault's log reaches position $seq within 64 entries" }
            bed.ownerDoes(o, if (add) LogAction.Add(r.userId, "writer") else LogAction.Remove(r.userId))
            add = !add
        }
        bed.logServer.logs.getValue(o)[seq]
    }

    /**
     * One read whose first fetch sees an entry of another vault after the head, so it starts again from the genesis; the
     * fetch from the genesis gets the true log, and the read completes. Then a pass of the item engine.
     */
    private fun Bed.completedReadFromTheGenesis() {
        val log = bed.logServer.logs.getValue(v)
        val h = checkNotNull(hostile) { "this device was started again over the wrapper" }
        h.foreign = foreignFrameAt(log.size)
        val before = h.fired
        val st = runBlocking { logs.refresh(v, null, null, force = true) }
        check(h.fired == before + 1) { "the foreign entry was served: $st" }
        plainPass()
    }

    /** Accepted here, left on another device, and the leave read here: the person's own leave. */
    private fun leftAfterAnAcceptHere(): Bed {
        val b = waitingAfterARemoval()
        b.accepted()
        otherDevice(b).leaves(b)
        b.readsTheEnd()
        check(b.kept().first() == VaultDeparture.LEFT.code && b.removedByOwner() == false) { "the leave: ${b.kept()} ${b.removedByOwner()}" }
        return b
    }

    /**
     * The person is told they left, and is told nothing more however often the log is read again from its genesis: the
     * device keeps its record of the add it adopted past the leave, so the replayed leave is the person's own leave, never
     * a removal by the owner, which would tell the person something the owner never did.
     */
    @Test
    fun completedReadsFromTheGenesisAfterTheLeaveStillTellTheSameLeave() {
        val b = leftAfterAnAcceptHere()
        val kept = b.kept()
        b.startedAgainOverHostile()
        b.plainPass()
        val told = b.notices()
        b.completedReadFromTheGenesis()
        assertEquals(false, b.removedByOwner(), "after one completed read from the genesis: ${b.logs.status(b.v)}")
        assertEquals(true, b.adoptionStored(), "the record outlives a completed read whose last exit is the leave")
        b.completedReadFromTheGenesis()
        assertEquals(false, b.removedByOwner(), "after two completed reads from the genesis: ${b.logs.status(b.v)}")
        assertEquals(kept.first(), b.kept().first(), "the kept reason is still the leave")
        assertEquals(told, b.notices(), "nothing more is told")
    }

    /**
     * After the leave, the owner adds the person again: the person is asked to accept, and the vault does not open on the
     * record kept from the earlier add, so the person is never let in again without their own answer. A removal by the owner after
     * that is told as the owner's removal, also after a later read from the genesis.
     */
    @Test
    fun aLaterAddAfterTheLeaveIsAskedThroughACompletedReadFromTheGenesis() {
        val b = leftAfterAnAcceptHere()
        b.startedAgainOverHostile()
        b.plainPass()
        b.completedReadFromTheGenesis()
        b.bed.ownerDoes(b.v, LogAction.Add(b.r.userId, "writer"))
        // The read of the later add is itself a completed read from the genesis.
        b.completedReadFromTheGenesis()
        b.served()
        val a = runBlocking { b.logs.adoption(b.v) }
        assertTrue(a is Adoption.AskAccept, "the later add is asked: $a")
        assertTrue(b.engine.vaults().none { it.vaultId == b.v }, "the vault does not open on the kept record")
        assertEquals(false, b.adoptionStored(), "a later add takes the record out")
        b.bed.ownerDoes(b.v, LogAction.Remove(b.r.userId))
        b.readsTheEnd()
        assertEquals(true, b.removedByOwner(), "the owner's removal: ${b.logs.status(b.v)}")
        b.completedReadFromTheGenesis()
        assertEquals(true, b.removedByOwner(), "the owner's removal after a completed read from the genesis: ${b.logs.status(b.v)}")
    }

    /**
     * With no leave, the owner removes the person after the adopted add: the person is told the owner removed them, and
     * completed reads from the genesis tell nothing more and never turn it into a leave of their own.
     */
    @Test
    fun theOwnersRemovalAfterAnAdoptedAddStaysTheRemovalThroughCompletedReads() {
        val b = waitingAfterARemoval()
        b.accepted()
        b.bed.ownerDoes(b.v, LogAction.Remove(b.r.userId))
        b.readsTheEnd()
        assertEquals(true, b.removedByOwner(), "the owner's removal: ${b.logs.status(b.v)}")
        assertEquals(false, b.adoptionStored(), "the owner's removal takes the record out")
        b.startedAgainOverHostile()
        b.plainPass()
        val told = b.notices()
        b.completedReadFromTheGenesis()
        b.completedReadFromTheGenesis()
        assertEquals(true, b.removedByOwner(), "still the owner's removal: ${b.logs.status(b.v)}")
        assertEquals(told, b.notices(), "nothing more is told")
    }
}
