package io.silencelen.andvari.core.client.link

import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.KeyedLinks
import io.silencelen.andvari.core.trust.LinkUrl
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.link.PinRig as R
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam as Seam

/**
 * Every place a pin is written checks the ML-KEM key it writes (spec 01 section 5.6; spec 03 section 15.9), through the
 * real link engine against an honest server, with the tampering done by the test:
 *
 * 1. The recipient's pin: an offer signed with a pinned contact's own signing key that names another ML-KEM key for the
 *    same identity key (what a forger of that signature could make) is never taken without a prompt, and nothing pinned
 *    or anchored changes when the person goes on.
 * 2. The creator's pin: an answer of that kind is never processed as an ordinary answer, and nothing pinned or anchored
 *    changes.
 * 3. A comparison record carries the other side's full ML-KEM key, the one its verified statement named.
 * 4. The pin made at the match from a comparison record: a key in the record that is not the one its link carried (another
 *    valid key, a key FIPS 203 refuses, a cut key) pins nothing, whether or not a pin existed before.
 * 5. The pin made at the reveal from a comparison record: the same three keys pin nothing.
 *
 * Change an assertion only with a written security review.
 */
class PinSitesTest {
    private val crypto = R.crypto

    /** The anchor and the record of [owner]'s pin on [p] are exactly the owner's own. */
    private fun assertPinnedAsLinked(p: LinkPerson, owner: LinkPerson, why: String) {
        val r = assertNotNull(R.recordOf(p, owner.userId), why)
        assertEquals(owner.identityPubB64, r.identityPub, why)
        assertEquals(Bytes.toB64(R.ekOf(owner)), Seam.kemKeyOf(r), "$why: the pinned key never changed")
        R.assertSealsOnlyTo(owner, Seam.currentContact(Seam.book(p), owner.userId), why)
    }

    @Test fun theRecipientsPinOfAKnownIdentityNeverTakesAnotherKey() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        val swapped = R.otherEk
        // Alice's next link, re-signed with her own signing key so that it names another ML-KEM key, with that key carried
        // and the link's F made over it: a whole offer that verifies.
        val made = R.create(a)
        val secret = assertNotNull(LinkUrl.parse(made.url)).secret
        val plaintext = KeyedLinks.openOfferEnvelope(crypto, secret, Bytes.fromB64(a.server.rows.getValue(made.linkId).offer))
        val frame = plaintext.copyOf(plaintext.size - R.EK_BYTES)
        val statement = R.replaceField(R.statementOf(frame), "fromKem", R.hex(R.sha(R.ekOf(a))), R.hex(R.sha(swapped)))
        val forged = R.signedFrame(a.signing, statement, purpose = 0x06)
        R.replaceOffer(a.server, made.linkId, Bytes.toB64(KeyedLinks.offerEnvelope(crypto, secret, forged + swapped)))
        val url = made.url.substringBeforeLast('.') + "." + KeyedLinks.linkF(crypto, a.identity.publicKey, R.sha(swapped))
        val step = b.flows.open(url, GateEntry.SCAN_INVITE)
        assertFalse(step is RecipientStep.Confirm, "the same identity key with another ML-KEM key is never taken without a prompt: $step")
        assertPinnedAsLinked(b, a, "at the open")
        if (step is RecipientStep.KeyChanged) {
            // The person goes on: the answer is sent, and nothing pinned changes before this device's own match.
            val confirm = assertIs<RecipientStep.Confirm>(b.flows.proceed(step))
            b.flows.confirm(confirm)
            assertPinnedAsLinked(b, a, "after the answer")
            R.restart(b)
            assertPinnedAsLinked(b, a, "after a restart")
        }
    }

    @Test fun theCreatorsPinOfAKnownIdentityNeverTakesAnotherKey() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        val swapped = R.otherEk
        val made = R.create(a)
        R.answer(b, made.url)
        // Bob's answer re-signed with his own signing key, naming and carrying another ML-KEM key.
        val secret = assertNotNull(LinkUrl.parse(made.url)).secret
        val row = a.server.rows.getValue(made.linkId)
        val plaintext = KeyedLinks.openAnswerEnvelope(crypto, secret, Bytes.fromB64(assertNotNull(row.answer)))
        val frame = plaintext.copyOf(plaintext.size - R.EK_BYTES)
        val statement = R.replaceField(R.statementOf(frame), "fromKem", R.hex(R.sha(R.ekOf(b))), R.hex(R.sha(swapped)))
        row.answer = Bytes.toB64(KeyedLinks.answerEnvelope(crypto, secret, R.signedFrame(b.signing, statement, purpose = 0x07) + swapped))
        val step = a.flows.processAnswers().single()
        assertFalse(step is CreatorStep.Processed, "never an ordinary answer: $step")
        assertPinnedAsLinked(a, b, "after processing")
        R.restart(a)
        assertPinnedAsLinked(a, b, "after a restart")
    }

    @Test fun aComparisonRecordCarriesTheOtherSidesKey() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.link(a, b)
        assertContentEquals(R.ekOf(b), R.codeEk(a, R.BOB), "the creator's record holds the answerer's key")
        assertContentEquals(R.ekOf(a), R.codeEk(b, R.ALICE), "the answerer's record holds the creator's key")
    }

    /** Three keys a comparison record must never pin for [owner]: another account's, one FIPS 203 refuses, one cut short. */
    private fun badKeys(owner: LinkPerson): List<Pair<String, ByteArray>> = listOf(
        "another account's key" to R.otherEk,
        "a key FIPS 203 refuses" to R.fipsRefused(R.ekOf(owner)),
        "a key one byte short" to R.ekOf(owner).copyOf(R.EK_BYTES - 1),
    )

    @Test fun theMatchPinsNothingFromAComparisonRecordWithAnotherKeyWhenNoPinExists() = runBlocking<Unit> {
        for (case in 0 until 3) {
            val (a, b) = R.pair()
            val (what, bad) = badKeys(b)[case]
            val made = R.create(a)
            val answered = R.answer(b, made.url)
            // Alice's first pin of Bob does not land (her account-state write is refused), so the match is the pin site.
            a.store.refuse = "not now"
            a.flows.processAnswers()
            a.store.refuse = null
            assertNull(R.recordOf(a, R.BOB), "$what: no pin yet")
            assertIs<RecipientStep.CodeReady>(b.flows.awaitReveal(answered))
            assertContentEquals(R.ekOf(b), R.codeEk(a, R.BOB), "$what: the record held Bob's key")
            R.editCode(a, R.BOB) { R.withCodeEk(it, bad) }
            a.flows.typeCode(R.BOB, assertNotNull(b.flows.code(R.ALICE)))
            val r = R.recordOf(a, R.BOB)
            if (r != null) assertEquals(Bytes.toB64(R.ekOf(b)), Seam.kemKeyOf(r), "$what: only Bob's own key is ever pinned")
            R.assertNeverSealsTo(bad, Seam.currentContact(Seam.book(a), R.BOB), what)
        }
    }

    @Test fun theMatchNeverSwapsAPinnedKeyForTheOneInAComparisonRecord() = runBlocking<Unit> {
        for (case in 0 until 3) {
            val (a, b) = R.pair()
            val (what, bad) = badKeys(b)[case]
            R.link(a, b)
            R.assertSealsOnlyTo(b, Seam.currentContact(Seam.book(a), R.BOB), "$what: pinned at the answer")
            R.editCode(a, R.BOB) { R.withCodeEk(it, bad) }
            a.flows.typeCode(R.BOB, assertNotNull(b.flows.code(R.ALICE)))
            assertPinnedAsLinked(a, b, "$what: after the match")
            R.assertNeverSealsTo(bad, Seam.currentContact(Seam.book(a), R.BOB), what)
        }
    }

    @Test fun theRevealPinsNothingFromAComparisonRecordWithAnotherKey() = runBlocking<Unit> {
        for (case in 0 until 3) {
            val (a, b) = R.pair()
            val (what, bad) = badKeys(a)[case]
            val made = R.create(a)
            // Bob's pin at his answer does not land, so the reveal is the pin site.
            b.store.refuse = "not now"
            val answered = R.answer(b, made.url)
            b.store.refuse = null
            assertNull(R.recordOf(b, R.ALICE), "$what: no pin yet")
            assertContentEquals(R.ekOf(a), R.codeEk(b, R.ALICE), "$what: the record held Alice's key")
            R.editCode(b, R.ALICE) { R.withCodeEk(it, bad) }
            assertTrue(a.flows.processAnswers().isNotEmpty())
            b.flows.awaitReveal(answered)
            val r = R.recordOf(b, R.ALICE)
            if (r != null) assertEquals(Bytes.toB64(R.ekOf(a)), Seam.kemKeyOf(r), "$what: only Alice's own key is ever pinned")
            R.assertNeverSealsTo(bad, Seam.currentContact(Seam.book(b), R.ALICE), what)
        }
    }
}
