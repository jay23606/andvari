package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The core sign-in (the road of every native app and the command-line tool) after the server moved.
 *
 * The device still signs for the old address; the server answers `origin_moved`. The device never moves on that answer
 * alone: it reads the instance card chain and verifies it from its pinned card. Only when a verified card, chained by
 * signatures back to the pinned operator key, names another origin does the sign-in answer the move to follow, which the
 * person follows with one tap; the sign-in itself moves nothing and sends nothing more than card reads. In every other
 * case (the chain still names this address; a card naming the new address signed by another key, with a broken
 * signature, not chained from the pinned card, or no card at all; a new chain under another key; an empty chain; a
 * chain that cannot be fetched; a refusal that names an address of its own) the sign-in answers the "server has moved"
 * stop, sends nothing else, and the device stays where it is, never at the address the refusal or a forged card names.
 */
class SignInAfterMoveTest {
    private val crypto = createCryptoProvider()
    private val seam = OriginMovedClientSeam
    private val old = MovedRig.OLD
    private val new = MovedRig.NEW

    @Test
    fun aVerifiedCardNamingTheNewAddress_offersTheMove_andNothingMovesOrIsSentUntilThePersonFollowsIt() = runBlocking<Unit> {
        val e = MovedRig.env(crypto)
        val before = e.trust.pinFor(old)!!
        val sessionsBefore = e.sessions.size
        // The operator signed the move, then set the new address as the canonical origin.
        e.fake.cards += e.card(new)
        e.server.moved = true

        val start = e.log.size
        val r = e.onboarding.signIn(MovedRig.EMAIL, MovedRig.PASSWORD.toCharArray())
        assertTrue(seam.moveToFollow(r), "the answer is the move to follow: $r")
        assertFalse(seam.moveNotProven(r), "not the unproven stop: $r")
        MovedRig.assertNothingButCardReadsAfterTheLastProof(e.log.drop(start), "the sign-in")
        assertEquals(before, e.trust.pinFor(old), "the answer alone moved nothing: the pin is where it was")
        assertIs<PinState.None>(e.trust.pinState(new), "nothing is pinned at the new address yet")
        assertEquals(sessionsBefore, e.sessions.size, "no session")

        // The move the device learned is the operator's: the served chain verifies to a card naming the new address.
        val moved = assertIs<CardStatus.Moved>(e.trust.refresh(old), "the chain verifies to a move")
        assertEquals(new, moved.newest.origin)
        assertEquals(before.card0Hash, moved.newest.card0Hash)

        // The person follows it: the namespace moves to the new address, and the same password signs in there, its proof
        // signed for the new address.
        val there = FakeInstance(crypto, origin = new)
        there.cards.clear()
        there.cards.addAll(e.fake.cards)
        there.accounts.putAll(e.fake.accounts)
        val thereServer = MovedServer(there, e.log)
        e.dial[new] = thereServer
        val followed = assertIs<CardStatus.Ok>(e.trust.followMove(moved), "followed")
        assertEquals(new, followed.pin.origin)
        assertTrue(followed.newKitDue, "a kit names the old address: a new kit is due")
        assertEquals(before.card0Hash, e.trust.pinFor(new)!!.card0Hash, "the same instance")
        val at = MovedRig.onboarding(crypto, new, thereServer, e.trust, e.state, e.sessions, there)
        assertIs<SignIn.SignedIn>(at.signIn(MovedRig.EMAIL, MovedRig.PASSWORD.toCharArray()), "signed in at the new address")
    }

    private class Case(val name: String, val forkMayBlock: Boolean = false, val arrange: (MovedEnv) -> Unit)

    @Test
    fun withoutAVerifiedMove_theSignInStops_sendsNothingElse_andTheDeviceStaysPut() = runBlocking<Unit> {
        val other = crypto.signKeypairFromSeed(ByteArray(32) { 9 })
        val cases = listOf(
            Case("the chain still names this address") { },
            Case("a card naming the new address, signed by another key") { e ->
                e.server.afterRefusal = { e.fake.cards += e.card(new, signer = other) }
            },
            Case("a card naming the new address, naming another operator key and signed by it") { e ->
                e.server.afterRefusal = { e.fake.cards += e.card(new, signer = other, operatorSignKey = Bytes.toB64(other.publicKey)) }
            },
            Case("a card naming the new address with a broken signature") { e ->
                e.server.afterRefusal = {
                    val f = e.card(new)
                    val at = 5 + 32 + 7
                    f[at] = (f[at].toInt() xor 1).toByte()
                    e.fake.cards += f
                }
            },
            Case("a frame that is no card at all") { e -> e.server.afterRefusal = { e.fake.cards += ByteArray(160) { 0x41 } } },
            Case("a card naming the new address that does not chain from the pinned card") { e ->
                e.server.afterRefusal = { e.fake.cards += e.card(new, prev = "ab".repeat(32)) }
            },
            Case("a new chain under another key naming the new address", forkMayBlock = true) { e ->
                e.server.afterRefusal = {
                    val card0 = e.card(new, signer = other, seq = 0, prev = TrustGrammar.ZERO_HASH, operatorSignKey = Bytes.toB64(other.publicKey))
                    e.fake.cards.clear()
                    e.fake.cards += card0
                }
            },
            Case("no card at all") { e -> e.server.afterRefusal = { e.fake.cards.clear() } },
            Case("the chain could not be fetched") { e ->
                e.server.afterRefusal = { e.fake.override[WireRoute.INSTANCE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
            },
            Case("the refusal names an address of its own, the chain names this one") { e ->
                e.server.movedError = WireError(seam.MOVED_CODE, "this server moved to ${MovedRig.ELSEWHERE}")
            },
        )
        for (case in cases) {
            val e = MovedRig.env(crypto)
            val before = e.trust.pinFor(old)!!
            val sessionsBefore = e.sessions.size
            case.arrange(e)
            e.server.moved = true

            val start = e.log.size
            val r = e.onboarding.signIn(MovedRig.EMAIL, MovedRig.PASSWORD.toCharArray())
            val blocked = case.forkMayBlock && r == SignIn.Refused(WireOnboarding.INSTANCE_BLOCKED)
            assertTrue(seam.moveNotProven(r) || blocked, "${case.name}: the \"server has moved\" stop: $r")
            assertFalse(seam.moveToFollow(r), "${case.name}: no move to follow: $r")
            MovedRig.assertProofThenOnlyCardReads(e.log.drop(start), case.name)
            assertEquals(sessionsBefore, e.sessions.size, "${case.name}: no session")

            // The device stays where it is.
            for (o in listOf(new, MovedRig.ELSEWHERE)) {
                assertIs<PinState.None>(e.trust.pinState(o), "${case.name}: nothing pinned at $o")
                assertNull(e.trust.pinFor(o), "${case.name}: no pin at $o")
            }
            when (val st = e.trust.pinState(old)) {
                is PinState.Pinned -> assertEquals(before, st.pin, "${case.name}: the pin is where it was")
                is PinState.Forked -> assertTrue(case.forkMayBlock, "${case.name}: forked")
                else -> throw AssertionError("${case.name}: the pin at the old address is $st")
            }
            // Nothing the server serves now is a move the person could follow.
            assertFalse(e.trust.refresh(old) is CardStatus.Moved, "${case.name}: no move to follow")
        }
    }
}
