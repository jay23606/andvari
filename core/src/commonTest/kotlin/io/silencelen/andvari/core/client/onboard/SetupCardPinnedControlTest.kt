package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.pin.PinRoot
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.InstanceSetup
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Controls for the "Finish setting up this server" pin tests: what must keep working as it does today. Each is green
 * before the change and stays green after it. The card-signature spy is proven here to see a card being signed.
 */
class SetupCardPinnedControlTest {
    private val crypto = createCryptoProvider()

    /**
     * No pin, no kept offer, and a valid setup block for the session's origin: card 0 is signed from the block (exactly
     * one card signature, carrying the block's instanceId), uploaded once, and pinned through the setup root.
     */
    @Test
    fun control_aDeviceWithNoPinAndAValidSetupBlockSignsUploadsAndPinsCardZero() = runBlocking<Unit> {
        val e = interruptedSetup(crypto)
        SetupOffers(e.state).remove(e.origin)
        val block = InstanceSetup(e.server.instanceId, e.origin, TrustGrammar.encodeName("Family")!!, "private", "none")
        e.server.setupBlock = block
        assertEquals(PinState.None, e.trust.pinState(e.origin), "fixture: no pin")
        val spy = CardSignSpy(crypto)
        val resume = e.resume(signer = spy)
        assertEquals(SetupDue.Due("Family", e.origin, "private", fromKeptOffer = false), resume.due())
        val putsBefore = e.putsSent()
        val pw = pinnedStrong.toCharArray()
        val hash = assertIs<Reauthed.Done<String>>(resume.finish(pw)).value
        assertTrue(wiped(pw), "the password is wiped")
        assertEquals(1, spy.cardsSignedSince(0).size, "exactly one card signed")
        assertTrue(spy.carriedSince(0, block.instanceId), "the spy sees the block's instanceId in the signed card")
        assertEquals(putsBefore + 1, e.putsSent(), "uploaded once")
        assertEquals(SignedFrame.hash(crypto, e.server.cards.single()), hash)
        val card = InstanceCard.verifyChain(crypto, e.server.cards).chain.cards.single().fields
        assertEquals(e.session.userId, card.operator)
        assertEquals(Bytes.toB64(e.session.account.signing.publicKey), card.operatorSignKey)
        val pin = e.trust.pinFor(e.origin)
        assertEquals(PinRoot.SETUP, pin?.root)
        assertEquals(hash, pin?.card0Hash)
    }

    /**
     * No pin, and the server already holds the card 0 this account signed (an upload that was stored and whose answer
     * was lost): finish pins it, with no card signed and nothing sent.
     */
    @Test
    fun control_aServedCardZeroThisAccountSignedIsPinnedOnADeviceWithNoPin() = runBlocking<Unit> {
        val e = interruptedSetup(crypto)
        assertIs<Reauthed.Unknown>(e.resume(LostCardAnswer(e.server)).finish(pinnedStrong.toCharArray()), "fixture: stored, the answer lost")
        assertEquals(1, e.server.cards.size, "fixture: the server holds card 0")
        assertEquals(PinState.None, e.trust.pinState(e.origin), "fixture: nothing pinned yet")
        val spy = CardSignSpy(crypto)
        val putsBefore = e.putsSent()
        val hash = assertIs<Reauthed.Done<String>>(e.resume(signer = spy).finish(pinnedStrong.toCharArray())).value
        assertEquals(e.server.card0Hash, hash)
        assertEquals(0, spy.cardsSignedSince(0).size, "no card signed")
        assertEquals(putsBefore, e.putsSent(), "nothing sent")
        assertEquals(PinRoot.SETUP, e.trust.pinFor(e.origin)?.root)
        assertEquals(e.server.card0Hash, e.trust.pinFor(e.origin)?.card0Hash)
    }

    /** A pinned device served its own chain: not due, finish refuses as today, nothing signed or sent, the pin as it was. */
    @Test
    fun control_aPinnedDeviceServedItsOwnChainIsLeftAsItIs() = runBlocking<Unit> {
        val e = interruptedSetup(crypto)
        e.finishHonestly()
        val records = pinRecords(e.state)
        val spy = CardSignSpy(crypto)
        val resume = e.resume(signer = spy)
        assertEquals(SetupDue.No, resume.due())
        val putsBefore = e.putsSent()
        val pw = pinnedStrong.toCharArray()
        assertEquals(Reauthed.Refused(SetupResume.SETUP_DONE), resume.finish(pw))
        assertTrue(wiped(pw), "the password is wiped")
        assertEquals(0, spy.cardsSignedSince(0).size, "no card signed")
        assertEquals(putsBefore, e.putsSent(), "nothing sent")
        assertEquals(records, pinRecords(e.state), "the pin as it was")
    }
}
