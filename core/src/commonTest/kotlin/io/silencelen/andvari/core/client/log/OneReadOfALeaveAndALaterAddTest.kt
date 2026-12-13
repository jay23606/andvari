package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.client.state.VaultRecord
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * One read of a vault's history that shows this account removed and then added again leaves the device as two reads would,
 * the first showing the removal and the second the add: the key adopted for the earlier add leaves the adopted set, and the
 * later add is answered and read as any new add is. Nothing else moves a key out.
 */
class OneReadOfALeaveAndALaterAddTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 20_000L
    }

    /** A case that runs at most [BOUND_MS]. */
    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    private val carol = Person(crypto, "33333333-3333-4333-8333-333333333333", 7)

    override val people: List<Person> get() = super.people + carol

    private val fromAlice get() = mapOf(alice.userId to alice.pub)

    private fun hashOf(frame: String) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(frame)))

    private fun nk(v: String) = Adoption.AcceptWaits(v).toString()

    private fun name(a: Any?) = a?.let { it::class.simpleName.toString() }

    /** The account's record of the person's answer to the add at [add] of [v], as another device of Bob's writes it there. */
    private fun answer(state: SharedState, v: String, add: Long, decision: String = AcceptedRecord.ACCEPT) {
        state.doc = state.doc.copy(accepted = state.doc.accepted + (v to AcceptedRecord(v, alice.userId, add, now, decision)))
    }

    private inner class Bed(val server: Server, val v: String, val a: StoredVaultLogs, val state: SharedState, val device: MemoryDeviceState, var two: StoredVaultLogs) {
        val genesis: String get() = hashOf(server.logs.getValue(v)[0])
        suspend fun read(): VaultLogStatus = two.refresh(v, null, null, force = true)
        fun settled() = two.adoptionSettled(v)
        fun writes() = two.writeAllowed(v)
    }

    /** Alice adds Bob (a reader, the add at seq 1) to her vault; a device of Bob's reads the add to completion and is asked. */
    private suspend fun invited(): Bed {
        val server = Server()
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub, carol.userId to carol.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val state = SharedState()
        val device = MemoryDeviceState()
        val two = engine(server, bob, state, fromAlice, device)
        assertIs<VaultLogStatus.Verified>(two.refresh(v, null, null, force = true))
        assertIs<Adoption.AskAccept>(two.adoption(v))
        return Bed(server, v, a, state, device, two)
    }

    /** As [invited], and the person accepts on this device: the vault is adopted for the add at seq 1. */
    private suspend fun adopted(): Bed {
        val b = invited()
        assertIs<Adoption.Adopted>(b.two.answerIncoming(assertIs<Adoption.AskAccept>(b.two.adoption(b.v)), accept = true))
        assertEquals(listOf(true, true), listOf(b.settled(), b.writes()), "adopted for the first add")
        return b
    }

    private suspend fun alice(b: Bed, action: LogAction) {
        now += 1000
        assertIs<AppendOutcome.Appended>(b.a.append(b.v, action))
    }

    /** Alice removes Bob and adds him again: the later add is at seq 3. */
    private suspend fun removedAndAddedAgain(b: Bed) {
        alice(b, LogAction.Remove(bob.userId))
        alice(b, LogAction.Add(bob.userId, "reader"))
    }

    /** A restart: a new engine over a copy of the device's records and the account's record as they were stored. */
    private fun restarted(b: Bed): Bed {
        val copy = MemoryDeviceState()
        for (key in b.device.keys()) copy.set(key, b.device.get(key))
        val account = SharedState()
        account.doc = b.state.doc
        return Bed(b.server, b.v, b.a, account, copy, engine(b.server, bob, account, fromAlice, copy))
    }

    private fun record(b: Bed, seq: Long, hash: String) {
        b.state.doc = b.state.doc.copy(vaults = b.state.doc.vaults + (b.v to VaultRecord(b.v, b.genesis, seq, hash)))
    }

    @Test fun oneReadOfTheRemovalAndTheLaterAddTakesTheEarlierKeyOutAndALaterReadTakesTheVaultForTheLaterAdd() = bounded {
        val b = adopted()
        removedAndAddedAgain(b)
        val later = assertIs<VaultLogStatus.Verified>(b.read()).state.members.getValue(bob.userId).addSeq!!
        val afterRead = listOf(b.settled(), b.writes())
        now += 1000
        answer(b.state, b.v, later)
        val look = b.two.adoption(b.v)
        val whileWaiting = listOf(b.settled(), b.writes())
        assertIs<VaultLogStatus.Verified>(b.read())
        val taken = b.two.adoption(b.v)
        assertEquals(
            listOf(3L, listOf(false, false), nk(b.v), listOf(false, false), "Adopted", listOf(true, true)).toString(),
            listOf(later, afterRead, look.toString(), whileWaiting, name(taken), listOf(b.settled(), b.writes())).toString(),
        )
    }

    @Test fun withNoAnswerRecordedTheLaterAddIsAskedAndNothingIsWrittenUnderTheEarlierKey() = bounded {
        val b = adopted()
        removedAndAddedAgain(b)
        assertIs<VaultLogStatus.Verified>(b.read())
        val afterRead = listOf(b.settled(), b.writes())
        val asked = b.two.adoption(b.v)
        assertEquals(
            listOf(listOf(false, false), "AskAccept", 3L, listOf(false, false)).toString(),
            listOf(afterRead, name(asked), (asked as? Adoption.AskAccept)?.addSeq, listOf(b.settled(), b.writes())).toString(),
        )
    }

    /** Every answer the engine gives for the vault after one read of the removal and the later add, or after two reads. */
    private suspend fun answersAfter(twoReads: Boolean, acceptLater: Boolean): String {
        val b = adopted()
        alice(b, LogAction.Remove(bob.userId))
        if (twoReads) assertIs<VaultLogStatus.Removed>(b.read())
        alice(b, LogAction.Add(bob.userId, "reader"))
        val read = b.read()
        if (acceptLater) {
            now += 1000
            answer(b.state, b.v, 3)
        }
        val first = listOf(b.settled(), b.writes(), b.two.copyOutAllowed(b.v))
        val adoption = b.two.adoption(b.v).let { "${name(it)}/${(it as? Adoption.AskAccept)?.addSeq}" }
        val second = listOf(b.settled(), b.writes(), b.two.copyOutAllowed(b.v))
        val recorded = b.state.doc.accepted[b.v]?.let { "${it.addSeq}/${it.decision}" }
        return listOf(name(read), first, adoption, second, recorded, name(b.two.status(b.v))).toString().replace(b.v, "V")
    }

    @Test fun afterOneReadEveryAnswerForTheVaultIsTheAnswerAfterTwoReads() = bounded {
        assertEquals(answersAfter(twoReads = true, acceptLater = false), answersAfter(twoReads = false, acceptLater = false), "no answer recorded")
        assertEquals(answersAfter(twoReads = true, acceptLater = true), answersAfter(twoReads = false, acceptLater = true), "the later add accepted")
    }

    @Test fun afterARestartTheEarlierAddsKeyOpenedAgainOfflineLeavesAtTheOneRead() = bounded {
        val first = adopted()
        val b = restarted(first)
        val reopened = b.two.reopenAdopted(b.v)
        val beforeRead = listOf(b.settled(), b.writes())
        removedAndAddedAgain(b)
        assertIs<VaultLogStatus.Verified>(b.read())
        val afterRead = listOf(b.settled(), b.writes())
        now += 1000
        answer(b.state, b.v, 3)
        val look = b.two.adoption(b.v)
        val whileWaiting = listOf(b.settled(), b.writes())
        assertIs<VaultLogStatus.Verified>(b.read())
        val taken = b.two.adoption(b.v)
        assertEquals(
            listOf("Adopted", listOf(true, true), listOf(false, false), nk(b.v), listOf(false, false), "Adopted", listOf(true, true)).toString(),
            listOf(name(reopened), beforeRead, afterRead, look.toString(), whileWaiting, name(taken), listOf(b.settled(), b.writes())).toString(),
        )
    }

    @Test fun theSameAddReadAgainLeavesTheKeyWhereItIs() = bounded {
        val b = adopted()
        alice(b, LogAction.Role(bob.userId, "writer"))
        assertIs<VaultLogStatus.Verified>(b.read())
        val once = listOf(b.settled(), b.writes())
        alice(b, LogAction.Role(bob.userId, "reader"))
        assertIs<VaultLogStatus.Verified>(b.read())
        assertIs<VaultLogStatus.Verified>(b.read())
        assertEquals(listOf(true, true, true, true).toString(), (once + listOf(b.settled(), b.writes())).toString())
    }

    @Test fun anotherMembersRemovalAndAddLeavesTheKeyWhereItIs() = bounded {
        val b = adopted()
        alice(b, LogAction.Add(carol.userId, "reader"))
        alice(b, LogAction.Remove(carol.userId))
        alice(b, LogAction.Add(carol.userId, "reader"))
        assertIs<VaultLogStatus.Verified>(b.read())
        assertEquals(listOf(true, true, "Adopted").toString(), listOf(b.settled(), b.writes(), name(b.two.adoption(b.v))).toString())
    }

    @Test fun aShortReadOfTheRemovalAndTheLaterAddLeavesTheKeyUntilAReadCompletes() = bounded {
        val b = adopted()
        removedAndAddedAgain(b)
        val kept = b.state.doc.vaults.getValue(b.v)
        record(b, 9, "a".repeat(64))
        val short = b.read()
        // The key stays in the adopted set; the withheld log is what keeps every write out.
        val afterShort = listOf(b.settled(), b.writes())
        b.state.doc = b.state.doc.copy(vaults = b.state.doc.vaults + (b.v to kept))
        alice(b, LogAction.Role(bob.userId, "writer"))
        val complete = b.read()
        assertEquals(
            listOf("Withheld", listOf(true, false), "Verified", listOf(false, false)).toString(),
            listOf(name(short), afterShort, name(complete), listOf(b.settled(), b.writes())).toString(),
        )
    }

    @Test fun aForkedReadOfTheRemovalAndTheLaterAddLeavesTheKeyWhereItIs() = bounded {
        val b = adopted()
        removedAndAddedAgain(b)
        alice(b, LogAction.Role(bob.userId, "writer"))
        record(b, 4, "b".repeat(64))
        val forked = b.read()
        assertEquals(listOf("Frozen", true, false).toString(), listOf(name(forked), b.settled(), b.writes()).toString())
    }

    @Test fun aReadThatDoesNotVerifyPastTheLaterAddLeavesTheKeyWhereItIs() = bounded {
        val b = adopted()
        removedAndAddedAgain(b)
        alice(b, LogAction.Role(bob.userId, "writer"))
        b.server.forgeAt = 4
        val failed = b.read()
        b.server.forgeAt = null
        assertEquals(listOf("Failed", true, false).toString(), listOf(name(failed), b.settled(), b.writes()).toString())
    }

    @Test fun aReadBegunAfterTheFirstSightAndCompletedBeforeAnOlderReadEndsStillCounts() = bounded {
        val b = invited()
        var inner: VaultLogStatus? = null
        b.server.onFetch = { answer(b.state, b.v, 1); inner = b.read() }
        val outer = b.read()
        val f0 = b.server.fetches
        val after = b.two.adoption(b.v)
        assertEquals(
            listOf("Verified", "Verified", "Adopted", 0).toString(),
            listOf(name(inner), name(outer), name(after), b.server.fetches - f0).toString(),
            "after: $after",
        )
    }

    @Test fun anAcceptSeenAgainAfterADeclineOfTheSameAddWaitsForAReadBegunAfterIt() = bounded {
        val b = invited()
        now += 1000
        answer(b.state, b.v, 1)
        val firstLook = b.two.adoption(b.v)
        now += 1000
        answer(b.state, b.v, 1, AcceptedRecord.DECLINE)
        val declined = b.two.adoption(b.v)
        assertIs<VaultLogStatus.Verified>(b.read())
        now += 1000
        answer(b.state, b.v, 1)
        val f0 = b.server.fetches
        val again = b.two.adoption(b.v)
        val looksRead = b.server.fetches - f0
        assertIs<VaultLogStatus.Verified>(b.read())
        val taken = b.two.adoption(b.v)
        assertEquals(
            listOf(nk(b.v), "Declined", nk(b.v), 0, "Adopted").toString(),
            listOf(firstLook.toString(), name(declined), again.toString(), looksRead, name(taken)).toString(),
        )
    }

    /** Bob's own leave, signed while he is a member and held unanswered, then what one or two reads leave of it. */
    private suspend fun heldAfter(twoReads: Boolean): String {
        val b = adopted()
        b.server.dropAppends = 1
        now += 1000
        val left = b.two.append(b.v, LogAction.Leave)
        val heldBefore = b.two.heldChange(b.v)?.kind
        alice(b, LogAction.Remove(bob.userId))
        if (twoReads) b.read()
        alice(b, LogAction.Add(bob.userId, "reader"))
        b.read()
        val held = b.two.heldChanges().filter { it.vaultId == b.v }.map { "${it.kind}/${it.known}/${it.requestOut}/${it.withdrawable}" }
        val found = b.two.heldFindings().filter { it.vaultId == b.v }.map { "${it.change}/${it.what}/${it.letGo}/${it.final}/${it.absentAtRead}/${it.code}" }
        return listOf(name(left), heldBefore, held, found, b.server.logs.getValue(b.v).size).toString()
    }

    @Test fun aChangeOfThePersonsWaitingAtTheOneReadIsWhereARemovalLeavesIt() = bounded {
        val two = heldAfter(twoReads = true)
        assertEquals(two, heldAfter(twoReads = false))
        assertEquals("LEAVE", two.removePrefix("[").split(", ")[1], "the leave was held before the reads: $two")
    }
}
