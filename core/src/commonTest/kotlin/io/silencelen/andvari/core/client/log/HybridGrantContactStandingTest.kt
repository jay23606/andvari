package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.AccountContactBook
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam
import io.silencelen.andvari.core.client.link.Standing
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.trust.GrantBytes
import io.silencelen.andvari.core.trust.GrantSpy
import io.silencelen.andvari.core.trust.PinAsHeld
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A grant goes only to a contact that is current on this device, through the contact book every host hands the engine
 * (its one shared reader `currentContact`, and `currentFor`), over [SentPlaceBed]'s trimmed server:
 *
 * - control first: a current contact (a record holding the ML-KEM key this device anchored) gets a 0x02 grant that
 *   opens with the member's two keys;
 * - a contact that must be linked again (its record holds no ML-KEM key, or one this device's anchor does not cover)
 *   gets NO grant and the addition is refused as "link again";
 * - a contact not current here (no anchor on this device, an anchor from before keys were bound that covers no ML-KEM
 *   key) gets NO grant and is refused as not current;
 * - a contact whose record names a post-quantum signature key needs a newer build: it gets NO grant and is refused as
 *   "needs newer";
 * - in every refusal NOTHING is sent: no request, no log entry, no grant row, nothing held, no encapsulation, no
 *   X25519-only seal, no grant frame sealed;
 * - a key fault the seal finds at the add (an `ek` the anchor does not cover, a key FIPS 203 refuses, no anchor) is
 *   refused as "link again" too, not as a rule of the vault;
 * - a held addition to a contact that became "link again" before it was sent again is let go, never sent.
 *
 * Each refusal first reads the contact's standing from the book (a positive signal that the case is the one it names).
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridGrantContactStandingTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 60_000L
        const val ORIGIN = "https://h.example"
        const val OWNER = "11111111-1111-4111-8111-111111111111"
        const val MEMBER = "22222222-2222-4222-8222-222222222222"
    }

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    private val owner = Person(crypto, OWNER, 51)
    private val member = Person(crypto, MEMBER, 52)
    private fun kemOf(seed: Int): KeyPairBytes = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { seed.toByte() })
    private val ownerKem = kemOf(51)
    private val memberKem = kemOf(52)

    /** Another valid ML-KEM key, of no account here: what an account-key holder could write into the member's record. */
    private val otherEk = kemOf(53).publicKey

    private class Owner(val engine: StoredVaultLogs, val book: AccountContactBook, val store: SharedState, val device: MemoryDeviceState, val vaultId: String)

    /** The owner's engine over the real contact book, with the member set up by [setUp], and a new vault it created. */
    private suspend fun ownerWith(server: Server, spy: GrantSpy, setUp: suspend (SharedState, MemoryDeviceState) -> Unit): Owner {
        val store = SharedState()
        val device = MemoryDeviceState()
        setUp(store, device)
        val book = S.contactBook(crypto, ORIGIN, owner.userId, store, device, owner.sign, owner.box, ownerKem, owner.uvk)
        val e = S.engine(
            owner.userId, owner.sign, owner.box, ownerKem, owner.uvk, server.client(owner.userId), spy, device, store,
            S.bookHost({ v -> server.grants[v to owner.userId] }, book), { now },
        )
        val v = assertIs<AppendOutcome.Appended>(e.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        spy.reset() // what the vault's creation drew is not the addition's
        return Owner(e, book, store, device, v)
    }

    private suspend fun record(store: SharedState, ek: ByteArray?, pqSig: String? = if (ek != null) PinsLinkAgainSeam.PQ_SIG_NONE else null, compared: Boolean = true) =
        S.putContact(store, S.contactRecord(MEMBER, member.pub, ek, pqSig, compared))

    private fun anchor(device: MemoryDeviceState, ek: ByteArray) = S.anchorHere(crypto, device, ORIGIN, OWNER, MEMBER, member.pub, ek)

    /** Nothing about an addition reached the server, nothing is held, and nothing was sealed. */
    private fun nothingSent(server: Server, o: Owner, appendsBefore: Int, spy: GrantSpy, why: String) {
        assertEquals(appendsBefore, server.appends, "$why: no request was sent")
        assertEquals(1, server.logs.getValue(o.vaultId).size, "$why: the log holds the genesis only")
        assertNull(server.grants[o.vaultId to MEMBER], "$why: no grant row")
        assertNull(o.engine.heldChange(o.vaultId), "$why: nothing is held to be sent later")
        assertEquals(0, spy.h.engineEncaps, "$why: no encapsulation")
        assertEquals(0, spy.h.sealTos, "$why: no X25519-only seal in its place")
        assertTrue(spy.sealedPlaintexts.none { GrantBytes.isGrantFrame(it.atCall) }, "$why: no grant frame was sealed")
    }

    private suspend fun refusedAdd(o: Owner, server: Server, spy: GrantSpy, standing: Standing, reason: String, why: String, releaseUncompared: Boolean = false) {
        assertEquals(standing, PinsLinkAgainSeam.standing(o.book, MEMBER), "$why: the book reads the contact as the case says")
        val before = server.appends
        val out = o.engine.append(o.vaultId, LogAction.Add(MEMBER, "writer", releaseUncompared = releaseUncompared))
        assertEquals(AppendOutcome.NotAllowed(reason), out, why)
        nothingSent(server, o, before, spy, why)
    }

    // ------------------------------------------------------------------ control

    @Test
    fun aCurrentContactThroughTheBook_getsA02GrantToItsAnchoredKeys_control() = bounded {
        val server = Server()
        val spy = GrantSpy(crypto)
        val o = ownerWith(server, spy) { store, device -> record(store, memberKem.publicKey); anchor(device, memberKem.publicKey) }
        assertEquals(Standing.CURRENT, PinsLinkAgainSeam.standing(o.book, MEMBER))
        val c = assertNotNull(PinsLinkAgainSeam.currentContact(o.book, MEMBER), "the book hands the current contact over")
        assertNotNull(PinsLinkAgainSeam.ekOf(c), "with its ML-KEM key")
        assertIs<AppendOutcome.Appended>(o.engine.append(o.vaultId, LogAction.Add(MEMBER, "writer")))
        val blob = Bytes.fromB64(assertNotNull(server.grants.getValue(o.vaultId to MEMBER).signedGrant))
        assertEquals(0x02, blob[0].toInt() and 0xff, "the hybrid seal")
        assertEquals(1, spy.h.engineEncaps, "one encapsulation")
        HybridSeal.open(crypto, HybridPurpose.GRANT, member.box.privateKey, member.box.publicKey, memberKem.privateKey, memberKem.publicKey, blob).fill(0)
    }

    // ------------------------------------------------------------------ link again

    @Test
    fun aContactWhoseRecordHoldsNoKey_isLinkAgain_andNothingIsSent() = bounded {
        for (compared in listOf(true, false)) {
            val server = Server()
            val spy = GrantSpy(crypto)
            val o = ownerWith(server, spy) { store, device ->
                record(store, null, compared = compared)
                S.anchorIdentityOnly(crypto, device, ORIGIN, OWNER, MEMBER, member.pub)
            }
            val c = assertNotNull(PinsLinkAgainSeam.currentContact(o.book, MEMBER), "a contact to link again is handed over, not null")
            assertNull(PinsLinkAgainSeam.ekOf(c), "with no ML-KEM key")
            assertNull(PinsLinkAgainSeam.anchorOf(c), "and no anchor")
            refusedAdd(o, server, spy, Standing.LINK_AGAIN, S.LINK_AGAIN, "a record with no key (compared = $compared)", releaseUncompared = !compared)
        }
    }

    @Test
    fun aContactWhoseRecordNamesAKeyTheAnchorDoesNotCover_isLinkAgain_andNothingIsSent() = bounded {
        val cases = listOf(
            "the record rewritten to another key after the link" to (otherEk to memberKem.publicKey),
            "this device anchored another key than the record holds" to (memberKem.publicKey to otherEk),
        )
        for ((why, keys) in cases) {
            val (recordEk, anchoredEk) = keys
            val server = Server()
            val spy = GrantSpy(crypto)
            val o = ownerWith(server, spy) { store, device -> record(store, recordEk); anchor(device, anchoredEk) }
            refusedAdd(o, server, spy, Standing.LINK_AGAIN, S.LINK_AGAIN, why)
        }
    }

    @Test
    fun aContactThatBecomesLinkAgainAfterAGrant_getsNoFurtherGrant() = bounded {
        val server = Server()
        val spy = GrantSpy(crypto)
        val o = ownerWith(server, spy) { store, device -> record(store, memberKem.publicKey); anchor(device, memberKem.publicKey) }
        assertIs<AppendOutcome.Appended>(o.engine.append(o.vaultId, LogAction.Add(MEMBER, "writer")), "the first vault is shared")
        val second = assertIs<AppendOutcome.Appended>(o.engine.append(null, LogAction.Create("Second"))).state.vaultId
        now += 1000
        record(o.store, otherEk) // an account-key holder rewrites the member's record
        spy.reset()
        assertEquals(Standing.LINK_AGAIN, PinsLinkAgainSeam.standing(o.book, MEMBER))
        val before = server.appends
        assertEquals(AppendOutcome.NotAllowed(S.LINK_AGAIN), o.engine.append(second, LogAction.Add(MEMBER, "writer")))
        assertEquals(before, server.appends, "no request was sent")
        assertNull(server.grants[second to MEMBER], "no grant row for the second vault")
        assertEquals(0, spy.h.engineEncaps + spy.h.sealTos, "nothing sealed")
    }

    // ------------------------------------------------------------------ not current here

    @Test
    fun aContactNotCurrentHere_isRefusedAsNotCurrent_neverLinkAgain_andNothingIsSent() = bounded {
        val cases = listOf<Pair<String, suspend (SharedState, MemoryDeviceState) -> Unit>>(
            "a keyed record made on another device, no anchor here" to { store, _ -> record(store, memberKem.publicKey) },
            "a keyed record, this device's anchor from before keys were bound (it covers no ML-KEM key)" to { store, device ->
                record(store, memberKem.publicKey)
                S.anchorIdentityOnly(crypto, device, ORIGIN, OWNER, MEMBER, member.pub)
            },
        )
        for ((why, setUp) in cases) {
            val server = Server()
            val spy = GrantSpy(crypto)
            val o = ownerWith(server, spy, setUp)
            refusedAdd(o, server, spy, Standing.NOT_CURRENT, S.NOT_CURRENT, why)
        }
    }

    @Test
    fun aContactNamingAPostQuantumSignatureKey_isNeverSealedTo() = bounded {
        val server = Server()
        val spy = GrantSpy(crypto)
        val o = ownerWith(server, spy) { store, device -> record(store, memberKem.publicKey, pqSig = "later"); anchor(device, memberKem.publicKey) }
        assertEquals(Standing.NEEDS_NEWER, PinsLinkAgainSeam.standing(o.book, MEMBER))
        val before = server.appends
        assertEquals(AppendOutcome.NotAllowed("needs_newer"), o.engine.append(o.vaultId, LogAction.Add(MEMBER, "writer")), "a key this build cannot check")
        nothingSent(server, o, before, spy, "a filled signature place")
    }

    // ------------------------------------------------------------------ a key fault at the add is "link again"

    @Test
    fun aKeyFaultTheSealFindsAtTheAdd_isLinkAgain_andNothingIsSent() = bounded {
        val badCoefficient = GrantBytes.withFirstCoefficient(memberKem.publicKey, 3_329)
        val sha = crypto::sha256
        val cases = listOf(
            "an ek the anchor does not cover" to PinAsHeld(member.pub, true, otherEk, sha(memberKem.publicKey)),
            "an ek but no anchor" to PinAsHeld(member.pub, true, memberKem.publicKey, null),
            "an ek FIPS 203 refuses, its own hash as anchor" to PinAsHeld(member.pub, true, badCoefficient, sha(badCoefficient)),
        )
        for ((why, pin) in cases) {
            val server = Server()
            val spy = GrantSpy(crypto)
            val store = SharedState()
            val device = MemoryDeviceState()
            val e = S.engine(
                owner.userId, owner.sign, owner.box, ownerKem, owner.uvk, server.client(owner.userId), spy, device, store,
                S.host({ v -> server.grants[v to owner.userId] }, { u -> if (u == MEMBER) pin else null }), { now },
            )
            val v = assertIs<AppendOutcome.Appended>(e.append(null, LogAction.Create("Family"))).state.vaultId
            now += 1000
            spy.reset()
            val before = server.appends
            assertEquals(AppendOutcome.NotAllowed(S.LINK_AGAIN), e.append(v, LogAction.Add(MEMBER, "writer")), why)
            assertEquals(before, server.appends, "$why: no request was sent")
            assertNull(server.grants[v to MEMBER], "$why: no grant row")
            assertNull(e.heldChange(v), "$why: nothing held")
            assertEquals(0, spy.h.engineEncaps + spy.h.sealTos, "$why: nothing sealed")
        }
    }

    // ------------------------------------------------------------------ held additions

    @Test
    fun aHeldAdditionToAContactThatBecameLinkAgain_isLetGo_andNotSentAgain() = bounded {
        val server = Server()
        val spy = GrantSpy(crypto)
        val o = ownerWith(server, spy) { store, device -> record(store, memberKem.publicKey); anchor(device, memberKem.publicKey) }
        server.dropAppends = 1
        val out = o.engine.append(o.vaultId, LogAction.Add(MEMBER, "writer"))
        assertTrue(out !is AppendOutcome.Appended, "the answer was lost: $out")
        assertNotNull(o.engine.heldChange(o.vaultId), "the addition is held to be sent again")
        val posted = server.posted.size
        record(o.store, otherEk) // the record now names a key this device's anchor does not cover
        assertEquals(Standing.LINK_AGAIN, PinsLinkAgainSeam.standing(o.book, MEMBER))
        assertIs<HeldResend.ContactChanged>(o.engine.resendHeld().single(), "let go")
        assertEquals(posted, server.posted.size, "the held addition is not sent again")
        assertNull(server.grants[o.vaultId to MEMBER], "no grant row")
        assertNull(o.engine.heldChange(o.vaultId), "nothing is held any more")
    }
}
