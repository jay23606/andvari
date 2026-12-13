package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.trust.GrantSpy
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An addition held to be sent again whose grant is still in the old 0x01 form (made by a build that sealed grants
 * that way) is let go, never sent again:
 *
 * - it is not posted, nothing stays held, no grant row appears, and one finding says so, under a reason of its own
 *   (not the contact-changed one);
 * - whether that finding says "known not made" or "an earlier try may have reached the server" follows the same
 *   [HeldFinding.final] the contact-changed let-go records for the same held state;
 * - a member such an earlier try did add shows in the vault's members list;
 * - an owner's new addition of someone who is already a member is refused, so the way back is to remove them first.
 */
class OldFormHeldAdditionTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 60_000L
        const val ORIGIN = "https://h.example"
        const val OWNER = "11111111-1111-4111-8111-111111111111"
        const val MEMBER = "22222222-2222-4222-8222-222222222222"
    }

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    private val owner = Person(crypto, OWNER, 61)
    private val member = Person(crypto, MEMBER, 62)
    private fun kemOf(seed: Int): KeyPairBytes = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { seed.toByte() })
    private val ownerKem = kemOf(61)
    private val memberKem = kemOf(62)
    private val otherEk = kemOf(63).publicKey

    private class Owner(val engine: StoredVaultLogs, val store: SharedState, val device: MemoryDeviceState, val vaultId: String)

    /** The owner's engine over the real contact book, the member current on this device, and a new vault. */
    private suspend fun ownerWith(server: Server): Owner {
        val store = SharedState()
        val device = MemoryDeviceState()
        S.putContact(store, S.contactRecord(MEMBER, member.pub, memberKem.publicKey, PinsLinkAgainSeam.PQ_SIG_NONE, true))
        S.anchorHere(crypto, device, ORIGIN, OWNER, MEMBER, member.pub, memberKem.publicKey)
        val book = S.contactBook(crypto, ORIGIN, owner.userId, store, device, owner.sign, owner.box, ownerKem, owner.uvk)
        val e = S.engine(
            owner.userId, owner.sign, owner.box, ownerKem, owner.uvk, server.client(owner.userId), GrantSpy(crypto), device, store,
            S.bookHost({ v -> server.grants[v to owner.userId] }, book), { now },
        )
        val v = assertIs<AppendOutcome.Appended>(e.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        return Owner(e, store, device, v)
    }

    /** How the addition's first try goes: its answer lost after the server stored it, or never answered at all. */
    private enum class FirstTry { STORED_ANSWER_LOST, SERVER_DOWN }

    private suspend fun heldAddition(server: Server, how: FirstTry): Owner {
        val o = ownerWith(server)
        when (how) {
            FirstTry.STORED_ANSWER_LOST -> server.loseAppendAnswers = 1
            FirstTry.SERVER_DOWN -> server.down = true
        }
        val out = o.engine.append(o.vaultId, LogAction.Add(MEMBER, "writer"))
        assertTrue(out !is AppendOutcome.Appended, "the first try has no answer: $out")
        assertNotNull(o.engine.heldChange(o.vaultId), "the addition is held to be sent again")
        server.down = false
        return o
    }

    /** The held record's grant replaced by a grant in the old 0x01 form, as a build that sealed grants so left it. */
    private fun grantToOldForm(o: Owner) {
        val key = StoredVaultLogs.recordKey(OWNER, o.vaultId, "pending")
        val held = Json.parseToJsonElement(assertNotNull(o.device.get(key), "a held record")).jsonObject
        assertNotNull(held["grant"], "the held addition carries a grant")
        val old = S.oldFormSignedGrant(crypto, owner.sign, OWNER, MEMBER, member.box.publicKey, o.vaultId, ByteArray(32) { 7 })
        assertEquals(0x01, old[0].toInt() and 0xff)
        o.device.set(key, JsonObject(held + ("grant" to JsonPrimitive(Bytes.toB64(old)))).toString())
    }

    /** The [HeldFinding.final] the contact-changed let-go records for the same held state: the reference. */
    private suspend fun finalOfContactChangedLetGo(how: FirstTry): Boolean {
        val server = Server()
        val o = heldAddition(server, how)
        S.putContact(o.store, S.contactRecord(MEMBER, member.pub, otherEk, PinsLinkAgainSeam.PQ_SIG_NONE, true))
        assertIs<HeldResend.ContactChanged>(o.engine.resendHeld().single(), "the reference let-go")
        return o.engine.heldFindings().single { it.vaultId == o.vaultId }.final
    }

    private suspend fun oldFormIsLetGo(how: FirstTry) {
        val expectedFinal = finalOfContactChangedLetGo(how)
        val server = Server()
        val o = heldAddition(server, how)
        grantToOldForm(o)
        val posted = server.posted.size
        val out = o.engine.resendHeld().single()
        assertTrue(out !is HeldResend.Stored, "$how: never sent again: $out")
        assertEquals(posted, server.posted.size, "$how: the held addition is not posted again")
        assertNull(o.engine.heldChange(o.vaultId), "$how: nothing is held any more")
        val f = o.engine.heldFindings().single { it.vaultId == o.vaultId }
        assertNotEquals(FoundKind.CONTACT_CHANGED, f.what, "$how: a reason of its own, not a changed contact")
        assertEquals(expectedFinal, f.final, "$how: known-not-made or may-have-reached, as the contact-changed let-go says")
    }

    @Test
    fun aHeldOldFormAdditionThatMayHaveReachedTheServer_isLetGo_withTheSameFinalAsAContactChange() = bounded {
        oldFormIsLetGo(FirstTry.STORED_ANSWER_LOST)
    }

    @Test
    fun aHeldOldFormAdditionThatNeverGotAnAnswer_isLetGo_withTheSameFinalAsAContactChange() = bounded {
        oldFormIsLetGo(FirstTry.SERVER_DOWN)
    }

    @Test
    fun aMemberAnEarlierTryAdded_showsInTheVaultsMembers() = bounded {
        val server = Server()
        val o = heldAddition(server, FirstTry.STORED_ANSWER_LOST)
        assertEquals(2, server.logs.getValue(o.vaultId).size, "the server stored the addition")
        val st = assertIs<VaultLogStatus.Verified>(o.engine.refresh(o.vaultId, null, null, force = true))
        assertTrue(MEMBER in st.state.members, "the member shows in the vault's members")
    }

    @Test
    fun anAdditionOfSomeoneAlreadyAMember_isRefused_soTheyAreRemovedFirst() = bounded {
        val server = Server()
        val o = ownerWith(server)
        assertIs<AppendOutcome.Appended>(o.engine.append(o.vaultId, LogAction.Add(MEMBER, "writer")))
        val entries = server.logs.getValue(o.vaultId).size
        val again = o.engine.append(o.vaultId, LogAction.Add(MEMBER, "writer"))
        assertTrue(again !is AppendOutcome.Appended, "a second addition of a member is refused: $again")
        assertEquals(entries, server.logs.getValue(o.vaultId).size, "the log is unchanged")
        assertNull(o.engine.heldChange(o.vaultId), "nothing is held to be sent later")
    }
}
