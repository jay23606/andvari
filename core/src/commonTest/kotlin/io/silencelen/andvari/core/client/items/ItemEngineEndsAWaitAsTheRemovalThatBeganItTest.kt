package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.log.VaultLogHost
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
 * A person whom the owner removed from a shared vault and then added again declines the later add. However this device
 * came to read that history (the removal in a read of its own, or the removal and the add in one read, so that the vault
 * waits for the person's answer), and wherever the decline is given (in the app on this device, or on another device),
 * the kept copy carries the owner's removal as its reason and the person is told of it once. A first invitation that is
 * declined keeps nothing and says nothing; a person's own leave of an open vault stays quiet from the app; a later
 * membership is not marked by an older removal; and a quiet departure the app expected but that was never used does not
 * keep a later removal quiet.
 *
 * Real: the item engine over a durable cache and the trust engine on a stand-in log server ([TrustBed]). Stand-in: the
 * item server.
 */
class ItemEngineEndsAWaitAsTheRemovalThatBeganItTest {

    private val crypto = createCryptoProvider()

    private class Bed(val bed: TrustBed, val s: TrustBed.Shared) {
        val r: ItemRig get() = bed.rig
        val v: String get() = s.vaultId
        val engine: ItemEngine get() = r.engine

        fun notices(): List<String> = engine.notices().filter { it.vaultId == v }.map { it.kind }

        /** The kept copy as the person sees it: its reason, its items, how many changes are parked, how many wait. */
        fun kept(): List<Any?> {
            val held = engine.heldVaults().singleOrNull { it.vaultId == v } ?: return listOf("nothing kept")
            return listOf(held.reason, engine.heldItems(v).map { it.doc.name }.sorted(), held.parkedCount, engine.waitingChanges(v).size)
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

    /** The server's next answer says the grant of [v] ended; the item engine pulls it. */
    private fun ItemRig.grantEnded(v: String) = runBlocking {
        server.queue.add(response(server.rev + 1, removed = listOf(v)))
        engine.sync().ok()
    }

    /** The server serves [s]'s vault row and grant again (with [items]); the item engine pulls it. */
    private fun TrustBed.served(s: TrustBed.Shared, items: List<io.silencelen.andvari.core.model.wire.SyncItem> = emptyList()) = runBlocking {
        rig.server.queue.add(rig.response(rig.server.rev + 1, vaults = listOf(vaultRow(s)), grants = listOf(grantRow(s)), items = items))
        rig.engine.sync().ok()
    }

    /** The person declines the add [v] waits on as the app declines: the item engine is told first to expect a quiet departure. */
    private fun Bed.declinedInTheApp() = runBlocking {
        engine.expectDeparture(v)
        val ask = bed.logs.adoption(v) as Adoption.AskAccept
        check(bed.logs.answerIncoming(ask, accept = false) is Adoption.Declined) { "the decline is recorded" }
        r.grantEnded(v)
    }

    /** The person accepts the add [v] waits on; the server serves the vault again and the vault opens. */
    private fun Bed.accepted() = runBlocking {
        bed.logs.refresh(v, null, null, force = true)
        val ask = bed.logs.adoption(v) as Adoption.AskAccept
        check(bed.logs.answerIncoming(ask, accept = true) is Adoption.Adopted) { "the accept is recorded" }
        bed.served(s)
        check(engine.vaults().any { it.vaultId == v }) { "the vault opens again" }
    }

    /** The person leaves the open vault [v] from the app: the item engine is told first; the grant then ends. */
    private fun Bed.leftInTheApp() = runBlocking {
        engine.expectDeparture(v)
        check(bed.logs.append(v, LogAction.Leave) is AppendOutcome.Appended) { "the leave is recorded" }
        r.grantEnded(v)
    }

    /**
     * Shared with `wifi` and open here, with a change of the person's waiting in the queue. The owner removes the person
     * and adds them again; one read shows both; the next pull of the item engine closes the vault while the add waits.
     */
    private fun removedAndAddedInOneRead(): Bed = runBlocking {
        val bed = TrustBed(DurableCache())
        val r = bed.rig
        val s = bed.share { listOf(bed.row(it, r.id(), "wifi", 7)) }
        r.queuedChange(s.vaultId)
        bed.ownerDoes(s.vaultId, LogAction.Remove(r.userId))
        bed.ownerDoes(s.vaultId, LogAction.Add(r.userId, "writer"))
        bed.logs.refresh(s.vaultId, null, null, force = true)
        check(bed.logs.adoption(s.vaultId) is Adoption.AskAccept) { "the later add is asked" }
        bed.served(s)
        check(r.engine.vaults().none { it.vaultId == s.vaultId }) { "the vault is closed while the add waits" }
        check(r.engine.heldVaults().isEmpty()) { "nothing is held yet" }
        Bed(bed, s)
    }

    /**
     * Shared with `wifi` and open here, with a change waiting. The owner removes the person and this device reads the
     * removal by itself (the copy is kept, the person told); the owner then adds the person again and this device reads
     * the add.
     */
    private fun removedReadThenAdded(): Pair<Bed, List<Any?>> = runBlocking {
        val bed = TrustBed(DurableCache())
        val r = bed.rig
        val s = bed.share { listOf(bed.row(it, r.id(), "wifi", 7)) }
        r.queuedChange(s.vaultId)
        bed.ownerDoes(s.vaultId, LogAction.Remove(r.userId))
        bed.logs.refresh(s.vaultId, null, null, force = true)
        r.grantEnded(s.vaultId)
        val b = Bed(bed, s)
        val first = b.kept()
        check(first == listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 1, 1)) { "the removal's read keeps the copy: $first" }
        check(b.notices() == listOf(VaultDeparture.REMOVED.code)) { "the removal's read tells the person: ${b.notices()}" }
        bed.ownerDoes(s.vaultId, LogAction.Add(r.userId, "writer"))
        bed.logs.refresh(s.vaultId, null, null, force = true)
        check(bed.logs.adoption(s.vaultId) is Adoption.AskAccept) { "the later add is asked" }
        bed.served(s, listOf(bed.row(s, r.id(), "later", 9)))
        b to first
    }

    /** A vault the owner made and added this account to for the first time; this device reads the add, not answered. */
    private fun firstInvitation(): Bed = runBlocking {
        val bed = TrustBed(DurableCache())
        val r = bed.rig
        val made = bed.owner.append(null, LogAction.Create("Family")) as AppendOutcome.Appended
        val v = made.state.vaultId
        bed.ownerDoes(v, LogAction.Add(r.userId, "writer"))
        val s = TrustBed.Shared(v, bed.owner.withKey(v) { KeyCopy(it.copyOf()) }!!.bytes)
        bed.served(s, listOf(bed.row(s, r.id(), "wifi", 7)))
        check(bed.logs.adoption(v) is Adoption.AskAccept) { "the add is asked" }
        Bed(bed, s)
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

    @Test
    fun aDeclineInTheAppOfTheAddAfterARemovalReadTogetherKeepsTheRemovalAsReasonAndTellsItOnce() {
        val b = removedAndAddedInOneRead()
        b.declinedInTheApp()
        assertEquals(listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 1, 1), b.kept(), "the kept copy, with the unsent change")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the removal's notice, once")
    }

    @Test
    fun aDeclineOnAnotherDeviceOfTheAddAfterARemovalReadTogetherKeepsTheRemovalAsReasonAndTellsItOnce() = runBlocking<Unit> {
        val b = removedAndAddedInOneRead()
        val other = otherDevice(b)
        other.refresh(b.v, null, null, force = true)
        val ask = other.adoption(b.v)
        check(ask is Adoption.AskAccept) { "the other device asks: $ask" }
        check(other.answerIncoming(ask, accept = false) is Adoption.Declined) { "declined there" }
        b.r.grantEnded(b.v)
        assertEquals(listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 1, 1), b.kept(), "the kept copy, with the unsent change")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the removal's notice, once")
    }

    @Test
    fun aDeclineInTheAppAfterTheRemovalWasReadByItselfKeepsTheFirstRecordAndSaysNothingMore() {
        val (b, first) = removedReadThenAdded()
        b.declinedInTheApp()
        assertEquals(first, b.kept(), "the record of the removal's read")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "no second notice")
    }

    @Test
    fun aFirstInvitationDeclinedInTheAppKeepsNothingAndSaysNothing() {
        val b = firstInvitation()
        b.declinedInTheApp()
        assertEquals(listOf("nothing kept"), b.kept())
        assertEquals(emptyList(), b.notices())
    }

    @Test
    fun aPersonsOwnLeaveOfAnOpenVaultFromTheAppIsQuietWithTheLeaveAsReason() = runBlocking<Unit> {
        val bed = TrustBed(DurableCache())
        val s = bed.share { listOf(bed.row(it, bed.rig.id(), "wifi", 7)) }
        val b = Bed(bed, s)
        b.leftInTheApp()
        assertEquals(listOf(VaultDeparture.LEFT.code, listOf("wifi"), 0, 0), b.kept())
        assertEquals(emptyList(), b.notices())
    }

    @Test
    fun aLeaveAfterTheLaterAddWasAcceptedHasTheLeaveAsReasonNotTheOlderRemoval() {
        val b = removedAndAddedInOneRead()
        b.accepted()
        b.leftInTheApp()
        assertEquals(VaultDeparture.LEFT.code, b.kept().first(), "the person's own leave is the reason")
        assertEquals(emptyList(), b.notices())
    }

    @Test
    fun aRemovalAfterADeclinedFirstInvitationAndALaterAcceptIsTold() {
        val b = firstInvitation()
        b.declinedInTheApp()
        b.bed.ownerDoes(b.v, LogAction.Add(b.r.userId, "writer"))
        b.accepted()
        b.bed.removeMe(b.s)
        runBlocking { b.engine.sync().ok() }
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the removal's notice")
    }

    @Test
    fun aRemovalAfterADeclineOfAKeptVaultAndALaterAcceptIsTold() {
        val (b, _) = removedReadThenAdded()
        b.declinedInTheApp()
        b.bed.ownerDoes(b.v, LogAction.Add(b.r.userId, "writer"))
        b.accepted()
        b.bed.removeMe(b.s)
        runBlocking { b.engine.sync().ok() }
        val told = b.notices()
        assertEquals(VaultDeparture.REMOVED.code, told.last(), "the second removal's notice: $told")
        assertEquals(2, told.count { it == VaultDeparture.REMOVED.code }, "each removal told once: $told")
    }
}
