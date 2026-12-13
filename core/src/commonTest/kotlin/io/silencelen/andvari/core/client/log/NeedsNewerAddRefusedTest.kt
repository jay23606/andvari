package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam
import io.silencelen.andvari.core.client.link.Standing
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.trust.GrantBytes
import io.silencelen.andvari.core.trust.GrantSpy
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An addition to a contact whose record names a signature key this build cannot check is refused as `needs_newer`, at
 * the log engine's own gate, through the contact book every host hands it: never as "not a current contact", which
 * would point to a confirm no screen offers for such a contact. Nothing is signed, sent, held or sealed.
 */
class NeedsNewerAddRefusedTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 60_000L
        const val ORIGIN = "https://h.example"
        const val OWNER = "11111111-1111-4111-8111-111111111111"
        const val MEMBER = "22222222-2222-4222-8222-222222222222"
        const val NEEDS_NEWER = "needs_newer"
    }

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    private val owner = Person(crypto, OWNER, 61)
    private val member = Person(crypto, MEMBER, 62)
    private fun kemOf(seed: Int): KeyPairBytes = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { seed.toByte() })
    private val ownerKem = kemOf(61)
    private val memberKem = kemOf(62)

    private fun refusedAsNeedsNewer(setUp: suspend (SharedState, MemoryDeviceState) -> Unit, releaseUncompared: Boolean, why: String) = bounded {
        val server = Server()
        val spy = GrantSpy(crypto)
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
        spy.reset()
        assertEquals(Standing.NEEDS_NEWER, PinsLinkAgainSeam.standing(book, MEMBER), "$why: the book reads the contact as needs-newer")
        val before = server.appends
        assertEquals(AppendOutcome.NotAllowed(NEEDS_NEWER), e.append(v, LogAction.Add(MEMBER, "writer", releaseUncompared = releaseUncompared)), why)
        assertEquals(before, server.appends, "$why: no request was sent")
        assertEquals(1, server.logs.getValue(v).size, "$why: the log holds the genesis only")
        assertNull(server.grants[v to MEMBER], "$why: no grant row")
        assertNull(e.heldChange(v), "$why: nothing is held to be sent later")
        assertEquals(0, spy.h.engineEncaps, "$why: no encapsulation")
        assertEquals(0, spy.h.sealTos, "$why: no X25519-only seal")
        assertTrue(spy.sealedPlaintexts.none { GrantBytes.isGrantFrame(it.atCall) }, "$why: no grant frame was sealed")
    }

    @Test
    fun aKeyedAnchoredContactNamingAKeyThisBuildCannotCheck_isRefusedAsNeedsNewer_andNothingIsSent() = refusedAsNeedsNewer(
        { store, device ->
            S.putContact(store, S.contactRecord(MEMBER, member.pub, memberKem.publicKey, "later", true))
            S.anchorHere(crypto, device, ORIGIN, OWNER, MEMBER, member.pub, memberKem.publicKey)
        },
        releaseUncompared = false, why = "a keyed, anchored, compared record with a filled signature place",
    )

    @Test
    fun aKeylessContactNamingAKeyThisBuildCannotCheck_isRefusedAsNeedsNewer_neverLinkAgain() = refusedAsNeedsNewer(
        { store, _ -> S.putContact(store, S.contactRecord(MEMBER, member.pub, null, "ml-dsa-65", false)) },
        releaseUncompared = true, why = "a keyless, uncompared record with a filled signature place, released behind the warning",
    )
}
