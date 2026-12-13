package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.InstanceSetup
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Finish setting up this server" on a device that already pins a card for the origin (design section 6.7 Resume;
 * spec 03 section 17.1: a served `setup` block is never a pin).
 *
 * Attack: the server withholds its cards from the operator's device that pins its chain (`GET /instance` answers no card
 * and a `setup` block naming the session's own origin, with an instanceId, a name and a recovery key fingerprint the
 * server chose). Today SetupResume signs a rival card 0 from that block with the genuine operator key and sends it; only
 * the prompt is gated by the pin, and only the stored-card branch of finish checks it.
 *
 * Must hold: on such a device (pin in force, forked, or damaged) finish signs no card, sends no card, changes no pin
 * record, answers the seam's refusal and still wipes the password; due() answers the seam's "not due". A kept setup
 * offer on that device is no reason to sign either.
 */
class SetupCardPinnedRefusedTest {
    private val crypto = createCryptoProvider()

    /** The three kinds of pin record a device can hold for the origin, each made from a fresh honest setup. */
    private enum class Held { PINNED, FORKED, DAMAGED }

    /** A fresh device that finished its setup honestly, then holds its pin record for the origin as [held] says. */
    private suspend fun holding(held: Held): PinnedEnv {
        val e = interruptedSetup(crypto)
        e.finishHonestly()
        when (held) {
            Held.PINNED -> assertIs<PinState.Pinned>(e.trust.pinState(e.origin), "fixture: pinned")
            Held.FORKED -> {
                // Another card 0 served at the origin: the judge marks the pin forked, durably.
                e.server.cards.clear()
                e.server.cards += FakeInstance(crypto).cards[0]
                assertIs<CardStatus.Fork>(e.trust.refresh(e.origin), "fixture: a fork is seen")
                assertIs<PinState.Forked>(e.trust.pinState(e.origin), "fixture: forked")
            }
            Held.DAMAGED -> {
                e.state.set(PinStore.KEY_PREFIX + e.origin, "{not a pin")
                assertEquals(PinState.Damaged, e.trust.pinState(e.origin), "fixture: damaged")
            }
        }
        assertTrue(SetupOffers(e.state).get(e.origin) == null, "fixture: the kept offer went with the honest finish")
        return e
    }

    /** finish on [e] behind a server that withholds every card and serves [block]: nothing signed, sent or changed. */
    private suspend fun refusedWithNothingSignedOrSent(e: PinnedEnv, block: InstanceSetup?, what: String) {
        val records = pinRecords(e.state)
        val putsBefore = e.putsSent()
        val spy = CardSignSpy(crypto)
        val front = Withholding(crypto, e.server, block)
        val pw = pinnedStrong.toCharArray()
        val answer = e.resume(front, spy).finish(pw)
        assertTrue(wiped(pw), "$what: the password is wiped")
        assertEquals(0, spy.cardsSignedSince(0).size, "$what: a card was signed")
        assertEquals(emptyList(), front.puts, "$what: a card was sent")
        assertEquals(putsBefore, e.putsSent(), "$what: a card reached the server")
        assertEquals(records, pinRecords(e.state), "$what: a pin record changed")
        assertEquals(SetupCardPinnedSeam.refusedHere, answer, "$what: the answer")
    }

    /**
     * The finding's case: the device pins the operator's own card 0 (setup root), and the server serves no card and a
     * setup block of its choosing.
     */
    @Test
    fun aPinnedDeviceServedNoCardAndASetupBlockSignsNothingSendsNothingAndKeepsItsPin() = runBlocking<Unit> {
        val e = holding(Held.PINNED)
        refusedWithNothingSignedOrSent(e, rivalBlock(e.origin), "pinned, served a setup block")
        assertEquals(1, e.server.cards.size, "the server still holds the one card 0")
    }

    /** A forked pin and a damaged pin record are pin records too: the same refusal, with nothing signed or sent. */
    @Test
    fun aForkedOrDamagedPinRecordIsRefusedTheSameWay() = runBlocking<Unit> {
        for (held in listOf(Held.FORKED, Held.DAMAGED)) {
            val e = holding(held)
            refusedWithNothingSignedOrSent(e, rivalBlock(e.origin), "$held, served a setup block")
        }
    }

    /** A kept setup offer under a pin (no setup block served) is no reason to sign over the pin either. */
    @Test
    fun aKeptOfferIsNoReasonToSignOverAPin() = runBlocking<Unit> {
        for (held in Held.entries) {
            val e = holding(held)
            SetupOffers(e.state).put(KeptSetup(e.origin, uuidOf('d'), RIVAL_NAME, "private", "none"))
            assertNotNull(SetupOffers(e.state).get(e.origin), "fixture: an offer is kept")
            refusedWithNothingSignedOrSent(e, null, "$held, a kept offer")
        }
    }

    /** The prompt and the act agree: on each of those devices "Finish setting up this server" is not due. */
    @Test
    fun theFinishIsNotDueOnADeviceThatHoldsAPinRecord() = runBlocking<Unit> {
        for (held in Held.entries) {
            val e = holding(held)
            assertEquals(SetupCardPinnedSeam.dueHere, e.resume(Withholding(crypto, e.server, rivalBlock(e.origin))).due(), "$held, served a setup block")
            SetupOffers(e.state).put(KeptSetup(e.origin, uuidOf('d'), RIVAL_NAME, "private", "none"))
            assertEquals(SetupCardPinnedSeam.dueHere, e.resume(Withholding(crypto, e.server, null)).due(), "$held, a kept offer")
        }
    }

    /**
     * The served block's fields never reach a signature on a pinned device: no message signed during the finish, of
     * any purpose, carries the block's instanceId, its name as the card writes it, or its recovery key fingerprint.
     */
    @Test
    fun theServedSetupBlocksFieldsNeverReachASignatureOnAPinnedDevice() = runBlocking<Unit> {
        val e = holding(Held.PINNED)
        val block = rivalBlock(e.origin)
        val spy = CardSignSpy(crypto)
        e.resume(Withholding(crypto, e.server, block), spy).finish(pinnedStrong.toCharArray())
        assertEquals(0, spy.cardsSignedSince(0).size, "InstanceCard.sign was reached")
        assertTrue(!spy.carriedSince(0, block.instanceId), "the served instanceId was signed")
        assertTrue(!spy.carriedSince(0, block.name), "the served name was signed")
        assertTrue(!spy.carriedSince(0, block.recoveryFp), "the served recovery key fingerprint was signed")
    }
}
