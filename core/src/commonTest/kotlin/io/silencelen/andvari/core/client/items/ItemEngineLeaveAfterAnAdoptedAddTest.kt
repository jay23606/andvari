package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.log.VaultLogHost
import io.silencelen.andvari.core.client.log.VaultLogStatus
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A person whom the owner removed from a shared vault and then added again, and whose device adopted that later add
 * (accepted on this device, or adopted at the sight of an accept given on another), later leaves the vault. Wherever the
 * leave is made, and however the account's record of the answer reads by the time this device reads the leave, it is
 * the person's own leave: kept and told as a leave, and the vault's status does not say the owner removed them. The
 * older removal's mark stands only until this device adopts an add; a later removal brings it back, and the mark of one
 * vault says nothing of another. A read of the log again from its genesis, after a new start too, tells the same leave.
 *
 * Real: the item engine over a durable cache and the trust engine on a stand-in log server ([TrustBed]). Stand-in: the
 * item server.
 */
class ItemEngineLeaveAfterAnAdoptedAddTest {

    private val crypto = createCryptoProvider()

    private class Bed(val bed: TrustBed, val s: TrustBed.Shared) {
        val r: ItemRig get() = bed.rig
        val v: String get() = s.vaultId

        /** The item engine and the trust engine this device runs now; a new start replaces both. */
        var engine: ItemEngine = bed.rig.engine
        var logs: StoredVaultLogs = bed.logs

        fun notices(): List<String> = engine.notices().filter { it.vaultId == v }.map { it.kind }

        /** The kept copy as the person sees it: its reason, its items, how many changes are parked, how many wait. */
        fun kept(): List<Any?> {
            val held = engine.heldVaults().singleOrNull { it.vaultId == v } ?: return listOf("nothing kept")
            return listOf(held.reason, engine.heldItems(v).map { it.doc.name }.sorted(), held.parkedCount, engine.waitingChanges(v).size)
        }

        /** Whether the trust engine's status of the vault says the owner removed this account (null: it says no removal). */
        fun removedByOwner(): Boolean? = (logs.status(v) as? VaultLogStatus.Removed)?.byOwner

        /** Whether this device's stored record of the adds it adopted a key for still names the vault. */
        fun adoptionStored(): Boolean = bed.device.get("ovh.log|${r.userId}|adopted")?.contains("\"$v\"") == true

        /** This device reads the vault's log; the server's next answer says the grant ended; the item engine pulls it. */
        fun readsTheEnd() = runBlocking {
            logs.refresh(v, null, null, force = true)
            r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(v)))
            engine.sync().ok()
        }

        /** The server serves the vault row and grant again; the item engine this device runs now pulls it. */
        fun served() = runBlocking {
            r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(bed.vaultRow(s)), grants = listOf(bed.grantRow(s))))
            engine.sync().ok()
        }

        /** A pass of the item engine whose answer changes nothing. */
        fun plainPass() = runBlocking {
            r.server.queue.add(r.response(r.server.rev + 1))
            engine.sync().ok()
        }
    }

    private fun TrustBed.ownerDoes(v: String, action: LogAction) = runBlocking {
        rig.now += 1000
        owner.refresh(v, null, null, force = true) // the owner's device reads what the person's devices wrote
        val out = owner.append(v, action)
        check(out is AppendOutcome.Appended) { "the owner's $action: $out" }
    }

    /** A change of the person's to [v], sealed and queued while the item server cannot be reached. */
    private fun ItemRig.queuedChange(v: String) = runBlocking {
        server.offline = true
        engine.save(null, doc.copy(name = "mine"), v)
        server.offline = false
        check(engine.waitingChanges(v).size == 1) { "the change waits in the queue" }
    }

    /** The server serves [s]'s vault row and grant again; the item engine pulls it. */
    private fun TrustBed.served(s: TrustBed.Shared) = runBlocking {
        rig.server.queue.add(rig.response(rig.server.rev + 1, vaults = listOf(vaultRow(s)), grants = listOf(grantRow(s))))
        rig.engine.sync().ok()
    }

    /** The person declines the add [Bed.v] waits on as the app declines: the item engine is told first to expect it. */
    private fun Bed.declinedInTheApp() = runBlocking {
        engine.expectDeparture(v)
        val ask = logs.adoption(v) as Adoption.AskAccept
        check(logs.answerIncoming(ask, accept = false) is Adoption.Declined) { "the decline is recorded" }
        readsTheEnd()
    }

    /** The person accepts the add [Bed.v] waits on, on this device; the server serves the vault again and it opens. */
    private fun Bed.accepted() = runBlocking {
        logs.refresh(v, null, null, force = true)
        val ask = logs.adoption(v) as Adoption.AskAccept
        check(logs.answerIncoming(ask, accept = true) is Adoption.Adopted) { "the accept is recorded" }
        bed.served(s)
        check(engine.vaults().any { it.vaultId == v }) { "the vault opens again" }
    }

    /** The person leaves the open vault from the app on this device: the item engine is told first; the grant then ends. */
    private fun Bed.leftInTheApp() = runBlocking {
        engine.expectDeparture(v)
        check(logs.append(v, LogAction.Leave) is AppendOutcome.Appended) { "the leave is recorded" }
        readsTheEnd()
    }

    /** The owner removes this account from [s] and adds it again; this device reads both in one read and the vault waits. */
    private fun TrustBed.removedAndAddedAgain(s: TrustBed.Shared) = runBlocking {
        ownerDoes(s.vaultId, LogAction.Remove(rig.userId))
        ownerDoes(s.vaultId, LogAction.Add(rig.userId, "writer"))
        logs.refresh(s.vaultId, null, null, force = true)
        check(logs.adoption(s.vaultId) is Adoption.AskAccept) { "the later add is asked" }
        served(s)
        check(rig.engine.vaults().none { it.vaultId == s.vaultId }) { "the vault is closed while the add waits" }
    }

    /** Shared with `wifi` and open here, a change of the person's queued; removed and added again, the vault waits. */
    private fun waitingAfterARemoval(): Bed {
        val bed = TrustBed(DurableCache())
        val s = bed.share { listOf(bed.row(it, bed.rig.id(), "wifi", 7)) }
        bed.rig.queuedChange(s.vaultId)
        bed.removedAndAddedAgain(s)
        check(bed.rig.engine.heldVaults().isEmpty()) { "nothing is held yet" }
        return Bed(bed, s)
    }

    /** This account's trust engine on another of its devices: its own device state, the account's shared state. */
    private fun otherDevice(b: Bed): StoredVaultLogs {
        val r = b.r
        val box = crypto.boxKeypairFromSeed(ByteArray(32) { 5 })
        val sign = crypto.signKeypairFromSeed(ByteArray(32) { 5 })
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(box.publicKey), "instance", r.personal, 0), "00".repeat(32))
        val kem = io.silencelen.andvari.core.crypto.AccountKem.fromIdentitySeed(crypto, ByteArray(32) { 5 })
        val account = OpenedAccount(r.userId, ByteArray(32) { 6 }, box, sign, kem, genesis, r.personal, r.personalKey.copyOf())
        val host = object : VaultLogHost {
            override fun grantRow(vaultId: String) = b.bed.logServer.grants[vaultId to r.userId]
            override fun isCurrentContact(userId: String, identityPub: String) = b.bed.contacts[userId] == identityPub
            override fun currentContact(userId: String) = b.bed.contacts[userId]?.let { io.silencelen.andvari.core.client.log.CurrentContact(it, true) }
            override fun labelFor(userId: String, identityPub: String) = if (b.bed.contacts[userId] == identityPub) "Owner" else null
            override fun vaultName(vaultId: String, vk: ByteArray) = "Family"
            override fun sealMeta(vaultId: String, vk: ByteArray, name: String) = "meta"
            override fun serverOwnerName(vaultId: String) = "someone"
        }
        return StoredVaultLogs.forAccount(account, b.bed.logServer.client(r.userId), crypto, MemoryDeviceState(), b.bed.accountState, host, { r.now }, { null })
    }

    /** The other device leaves [b]'s vault: it reads the log first, leaves, and reads its own leave before this device does. */
    private fun StoredVaultLogs.leaves(b: Bed) = runBlocking {
        refresh(b.v, null, null, force = true)
        b.r.now += 1000
        val out = append(b.v, LogAction.Leave)
        check(out is AppendOutcome.Appended) { "the other device's leave: $out" }
        refresh(b.v, null, null, force = true)
    }

    /** A new start of this device: a trust engine and an item engine over the same stored state, holding nothing in memory. */
    private fun Bed.startedAgain() {
        val r = this.r
        val box = crypto.boxKeypairFromSeed(ByteArray(32) { 5 })
        val sign = crypto.signKeypairFromSeed(ByteArray(32) { 5 })
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(box.publicKey), "instance", r.personal, 0), "00".repeat(32))
        val account = OpenedAccount(r.userId, ByteArray(32) { 6 }, box, sign, genesis, r.personal, r.personalKey.copyOf())
        logs = bed.logsAfterRestart()
        engine = ItemEngine(r.server, SessionVaultKeys(account, logs, VaultRows(crypto), bed.device), r.gate, r.cache, r.userId, r.crypto, { r.now })
    }

    /** A validly signed entry of another vault at position [seq]: served after this vault's head, it chains onto nothing here. */
    private fun Bed.foreignFrameAt(seq: Int): String = runBlocking {
        val made = bed.owner.append(null, LogAction.Create("Other")) as AppendOutcome.Appended
        val o = made.state.vaultId
        var add = true
        while (bed.logServer.logs.getValue(o).size <= seq) {
            bed.ownerDoes(o, if (add) LogAction.Add(r.userId, "writer") else LogAction.Remove(r.userId))
            add = !add
        }
        bed.logServer.logs.getValue(o)[seq]
    }

    /**
     * The server serves one entry of another vault after this vault's head, so this device reads the log again from its
     * genesis (and that read fails at the entry); the server then serves its log as before, and this device reads it.
     */
    private fun Bed.servedAForeignEntryThenTheLogAsBefore() {
        val log = bed.logServer.logs.getValue(v)
        log.add(foreignFrameAt(log.size))
        served()
        log.removeAt(log.size - 1)
        served()
        runBlocking { logs.refresh(v, null, null, force = true) }
        served()
    }

    /** Accepted here, left on another device, and the leave read here: the person's own leave, told once. */
    private fun leftAfterAnAcceptHere(): Bed {
        val b = waitingAfterARemoval()
        b.accepted()
        otherDevice(b).leaves(b)
        b.readsTheEnd()
        check(b.kept().first() == VaultDeparture.LEFT.code && b.removedByOwner() == false) { "the leave: ${b.kept()}" }
        return b
    }

    /** The case the old removal's mark got wrong: accepted here, left on another device that read its leave first. */
    @Test
    fun aLeaveOnAnotherDeviceAfterAnAcceptHereIsThePersonsOwnLeave() {
        val b = waitingAfterARemoval()
        b.accepted()
        otherDevice(b).leaves(b)
        b.readsTheEnd()
        assertEquals(VaultDeparture.LEFT.code, b.kept().first(), "the person's own leave is the reason: ${b.kept()}")
        assertEquals(listOf(VaultDeparture.LEFT.code), b.notices(), "the leave is told once")
        assertEquals(false, b.removedByOwner(), "the vault's status is a leave")
    }

    @Test
    fun aLeaveOnAnotherDeviceAfterAnAdoptionAtTheSightOfItsAcceptIsThePersonsOwnLeave() = runBlocking<Unit> {
        val b = waitingAfterARemoval()
        val other = otherDevice(b)
        other.refresh(b.v, null, null, force = true)
        val ask = other.adoption(b.v)
        check(ask is Adoption.AskAccept) { "the other device asks: $ask" }
        check(other.answerIncoming(ask, accept = true) is Adoption.Adopted) { "accepted there" }
        b.bed.served(b.s)
        check(b.engine.vaults().any { it.vaultId == b.v }) { "this device adopts the add at the sight of the accept" }
        other.leaves(b)
        b.readsTheEnd()
        assertEquals(VaultDeparture.LEFT.code, b.kept().first(), "the person's own leave is the reason: ${b.kept()}")
        assertEquals(listOf(VaultDeparture.LEFT.code), b.notices(), "the leave is told once")
        assertEquals(false, b.removedByOwner(), "the vault's status is a leave")
    }

    @Test
    fun aDeclineHereOfTheAddAfterARemovalStillEndsAsTheRemoval() {
        val b = waitingAfterARemoval()
        b.declinedInTheApp()
        assertEquals(listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 1, 1), b.kept(), "the kept copy, with the unsent change")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the removal's notice, once")
        assertEquals(true, b.removedByOwner(), "the vault's status is the owner's removal")
    }

    @Test
    fun aDeclineOnAnotherDeviceOfTheAddAfterARemovalStillEndsAsTheRemoval() = runBlocking<Unit> {
        val b = waitingAfterARemoval()
        val other = otherDevice(b)
        other.refresh(b.v, null, null, force = true)
        val ask = other.adoption(b.v)
        check(ask is Adoption.AskAccept) { "the other device asks: $ask" }
        check(other.answerIncoming(ask, accept = false) is Adoption.Declined) { "declined there" }
        b.readsTheEnd()
        assertEquals(listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 1, 1), b.kept(), "the kept copy, with the unsent change")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the removal's notice, once")
        assertEquals(true, b.removedByOwner(), "the vault's status is the owner's removal")
    }

    @Test
    fun aNewRemovalAfterAnAdoptedAddBringsTheMarkBackForTheNextDecline() {
        val b = waitingAfterARemoval()
        b.accepted()
        b.bed.removedAndAddedAgain(b.s)
        b.declinedInTheApp()
        assertEquals(VaultDeparture.REMOVED.code, b.kept().first(), "the second removal is the reason: ${b.kept()}")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the removal's notice, once")
        assertEquals(true, b.removedByOwner(), "the vault's status is the owner's removal")
    }

    @Test
    fun aLeaveFromTheAppAfterAnAcceptHereIsQuietWithTheLeaveAsReason() {
        val b = waitingAfterARemoval()
        b.accepted()
        b.leftInTheApp()
        assertEquals(VaultDeparture.LEFT.code, b.kept().first(), "the person's own leave is the reason: ${b.kept()}")
        assertEquals(emptyList(), b.notices())
        assertEquals(false, b.removedByOwner(), "the vault's status is a leave")
    }

    @Test
    fun aNewStartBetweenTheAdoptionAndTheReadOfALeaveElsewhereStillReadsTheLeave() {
        val b = waitingAfterARemoval()
        b.accepted()
        b.startedAgain()
        otherDevice(b).leaves(b)
        b.readsTheEnd()
        assertEquals(VaultDeparture.LEFT.code, b.kept().first(), "the person's own leave is the reason: ${b.kept()}")
        assertEquals(listOf(VaultDeparture.LEFT.code), b.notices(), "the leave is told once")
        assertEquals(false, b.removedByOwner(), "the vault's status is a leave")
    }

    @Test
    fun anAdoptedAddOfOneVaultLeavesTheRemovalOfAnotherAsItWas() {
        val bed = TrustBed(DurableCache())
        val one = bed.share { listOf(bed.row(it, bed.rig.id(), "wifi", 7)) }
        val two = bed.share { listOf(bed.row(it, bed.rig.id(), "router", 8)) }
        val a = Bed(bed, one)
        val other = Bed(bed, two)
        bed.ownerDoes(two.vaultId, LogAction.Remove(bed.rig.userId))
        other.readsTheEnd()
        check(other.removedByOwner() == true) { "the second vault's removal is read" }
        bed.removedAndAddedAgain(one)
        a.accepted()
        assertEquals(true, other.removedByOwner(), "the second vault still says the owner removed this account")
        assertEquals(VaultDeparture.REMOVED.code, other.kept().first(), "its kept copy keeps the removal: ${other.kept()}")
        otherDevice(a).leaves(a)
        a.readsTheEnd()
        assertEquals(false, a.removedByOwner(), "the first vault's status is a leave")
        assertEquals(true, other.removedByOwner(), "and the second's is still the owner's removal")
        assertTrue(other.notices() == listOf(VaultDeparture.REMOVED.code), "the second vault's removal was told once: ${other.notices()}")
    }

    /** A server put back from a backup, or hostile, makes this device replay the leave: it tells the same leave again. */
    @Test
    fun aReadFromTheGenesisAfterTheLeaveWasReadStillTellsTheLeave() {
        val b = leftAfterAnAcceptHere()
        b.servedAForeignEntryThenTheLogAsBefore()
        assertEquals(VaultDeparture.LEFT.code, b.kept().first(), "the person's own leave is the reason: ${b.kept()}")
        assertEquals(listOf(VaultDeparture.LEFT.code), b.notices(), "the leave is told once")
        assertEquals(false, b.removedByOwner(), "the vault's status is still a leave")
    }

    @Test
    fun aNewStartBetweenTheLeaveAndAReadFromTheGenesisStillTellsTheLeave() {
        val b = leftAfterAnAcceptHere()
        assertEquals(true, b.adoptionStored(), "the record of the adopted add outlives the leave in this device's store")
        b.startedAgain()
        b.plainPass()
        val told = b.notices()
        b.servedAForeignEntryThenTheLogAsBefore()
        assertEquals(VaultDeparture.LEFT.code, b.kept().first(), "the person's own leave is the reason: ${b.kept()}")
        assertEquals(told, b.notices(), "nothing more is told")
        assertEquals(false, b.removedByOwner(), "the vault's status is still a leave, from this device's stored record")
    }

    @Test
    fun aReadFromTheGenesisBeforeTheLeaveIsReadEndsAsTheLeave() {
        val b = waitingAfterARemoval()
        b.accepted()
        val log = b.bed.logServer.logs.getValue(b.v)
        log.add(b.foreignFrameAt(log.size))
        runBlocking { b.logs.refresh(b.v, null, null, force = true) }
        val during = b.logs.status(b.v)
        log.removeAt(log.size - 1)
        runBlocking { b.logs.refresh(b.v, null, null, force = true) }
        b.plainPass()
        otherDevice(b).leaves(b)
        b.readsTheEnd()
        assertEquals(VaultDeparture.LEFT.code, b.kept().first(), "the person's own leave is the reason: ${b.kept()} (during $during)")
        assertEquals(listOf(VaultDeparture.LEFT.code), b.notices(), "the leave is told once (during $during)")
        assertEquals(false, b.removedByOwner(), "the vault's status is a leave (during $during)")
    }

    /** After the leave, the owner adds the person again and removes them before the add is accepted here. */
    @Test
    fun anAddAfterTheLeaveThenTheOwnersRemovalIsTheOwnersRemoval() {
        val apart = leftAfterAnAcceptHere()
        apart.bed.ownerDoes(apart.v, LogAction.Add(apart.r.userId, "writer"))
        runBlocking { apart.logs.refresh(apart.v, null, null, force = true) }
        check(runBlocking { apart.logs.adoption(apart.v) } is Adoption.AskAccept) { "the later add is asked" }
        apart.served()
        apart.bed.ownerDoes(apart.v, LogAction.Remove(apart.r.userId))
        apart.readsTheEnd()
        assertEquals(true, apart.removedByOwner(), "read apart, the vault's status is the owner's removal: ${apart.kept()} ${apart.notices()}")
        assertEquals(VaultDeparture.LEFT.code, apart.kept().first(), "the copy kept at the leave keeps its own reason")
        assertEquals(listOf(VaultDeparture.LEFT.code), apart.notices(), "and its one notice")
        assertEquals(false, apart.adoptionStored(), "the record of the adopted add is taken out")

        val together = leftAfterAnAcceptHere()
        together.bed.ownerDoes(together.v, LogAction.Add(together.r.userId, "writer"))
        together.bed.ownerDoes(together.v, LogAction.Remove(together.r.userId))
        together.readsTheEnd()
        assertEquals(true, together.removedByOwner(), "read in one pass, the vault's status is the owner's removal: ${together.kept()} ${together.notices()}")
        assertEquals(VaultDeparture.LEFT.code, together.kept().first(), "the copy kept at the leave keeps its own reason")
        assertEquals(listOf(VaultDeparture.LEFT.code), together.notices(), "and its one notice")
        assertEquals(false, together.adoptionStored(), "the record of the adopted add is taken out")
    }

    @Test
    fun aChangeThatWaitedIsSentOnceAfterAnAdoptionAtTheSightOfAnAcceptGivenElsewhere() = runBlocking<Unit> {
        val b = waitingAfterARemoval()
        val other = otherDevice(b)
        other.refresh(b.v, null, null, force = true)
        val ask = other.adoption(b.v)
        check(ask is Adoption.AskAccept) { "the other device asks: $ask" }
        check(other.answerIncoming(ask, accept = true) is Adoption.Adopted) { "accepted there" }
        b.served()
        check(b.engine.vaults().any { it.vaultId == b.v }) { "this device adopts the add at the sight of the accept" }
        val atOpen = b.engine.waitingChanges(b.v).size
        val sentBefore = b.r.server.pushes.flatten().count { it.vaultId == b.v }
        b.plainPass()
        b.plainPass()
        b.plainPass()
        val sent = b.r.server.pushes.flatten().filter { it.vaultId == b.v }
        assertEquals(0, b.engine.waitingChanges(b.v).size, "nothing waits: at the open $atOpen, sent before $sentBefore, sent $sent")
        assertEquals(1, sent.size, "the change is sent once: at the open $atOpen, sent before $sentBefore")
        assertTrue(sent.single().op == "put", "a put: $sent")
    }
}
