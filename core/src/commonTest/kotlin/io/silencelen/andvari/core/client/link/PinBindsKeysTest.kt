package io.silencelen.andvari.core.client.link

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.LinkUrl
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.link.PinRig as R
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam as Seam

/**
 * A contact pin binds the contact's identity key AND its ML-KEM key (spec 01 section 5.6; spec 02 section 9):
 *
 * 1. A pin made through a link keeps the identity key, the full ML-KEM key the link carried and the empty place, and the
 *    identity fingerprint recomputed from what the record keeps is the one the link named (its `F`) and the one the
 *    contact's own seed gives.
 * 2. This device's anchor (the SHA-256 of the ML-KEM key it pinned) survives a restart unchanged, and a seal made from what
 *    the shared reader hands over opens for the contact and only with the contact's own keys.
 * 3. A record whose ML-KEM key is not the one this device anchored for the same identity key (rewritten by any holder of
 *    the account key) is "link again": nothing is sealed to it, nothing from the contact counts as theirs, and neither the
 *    person's tap nor the one-tap list moves the anchor. Put back, the true record is current again with the same anchor.
 * 4. The anchor is this device's own: a device that never pinned the contact holds no anchor, whatever the account state says.
 * 5. Damaged device state fails closed: no anchor reads as present.
 * 6. A record that names a post-quantum signature key is kept as found and never used, and an unusable place is never
 *    hashed as empty.
 * 7. What the shared reader hands over is copies: changing a returned key or anchor changes nothing held.
 *
 * Change an assertion only with a written security review.
 */
class PinBindsKeysTest {
    private val crypto = R.crypto

    @Test fun aLinkPinsBothKeysAndTheirFingerprintIsTheOneTheLinkNamed() = runBlocking<Unit> {
        val (a, b) = R.pair()
        val made = R.linked(a, b)
        val ekA = R.ekOf(a)
        val ekB = R.ekOf(b)
        // Bob's pin of Alice: her identity key, her own ML-KEM key, the empty place.
        val ofA = assertNotNull(R.recordOf(b, R.ALICE))
        assertEquals(a.identityPubB64, ofA.identityPub)
        assertEquals(Bytes.toB64(ekA), Seam.kemKeyOf(ofA), "the full key the link carried, never its hash")
        assertEquals(1579, Seam.kemKeyOf(ofA)!!.length, "unpadded base64url of 1,184 bytes")
        assertEquals(Seam.PQ_SIG_NONE, Seam.pqSigOf(ofA))
        // The fingerprint of what the record keeps is the link's F, and the one Alice's seed gives.
        val kept = R.identityFingerprint(Bytes.fromB64(ofA.identityPub), R.sha(Bytes.fromB64(Seam.kemKeyOf(ofA)!!)))
        assertContentEquals(R.identityFingerprint(a.identity.publicKey, R.sha(ekA)), kept)
        assertEquals(assertNotNull(LinkUrl.parse(made.url)).creatorFp, Bytes.toB64(kept.copyOf(16)), "the link's F covers both kept keys")
        // Alice's pin of Bob, from his answer.
        val ofB = assertNotNull(R.recordOf(a, R.BOB))
        assertEquals(b.identityPubB64, ofB.identityPub)
        assertEquals(Bytes.toB64(ekB), Seam.kemKeyOf(ofB))
        assertEquals(Seam.PQ_SIG_NONE, Seam.pqSigOf(ofB))
        // Both are current, and the reader hands over the pinned key with an anchor over it.
        assertEquals(Standing.CURRENT, Seam.standing(Seam.book(a), R.BOB))
        assertEquals(Standing.CURRENT, Seam.standing(Seam.book(b), R.ALICE))
        R.assertSealsOnlyTo(b, Seam.currentContact(Seam.book(a), R.BOB), "Alice to Bob")
        R.assertSealsOnlyTo(a, Seam.currentContact(Seam.book(b), R.ALICE), "Bob to Alice")
        val held = assertNotNull(Seam.currentContact(Seam.book(a), R.BOB))
        assertEquals(b.identityPubB64, Seam.identityPubOf(held))
        assertTrue(Seam.comparedOf(held))
    }

    @Test fun thePinAndItsAnchorOutliveARestart() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        R.restart(a)
        R.restart(b)
        assertEquals(Standing.CURRENT, Seam.standing(Seam.book(a), R.BOB))
        assertEquals(Bytes.toB64(R.ekOf(b)), Seam.kemKeyOf(assertNotNull(R.recordOf(a, R.BOB))), "the key read back from the sealed document")
        R.assertSealsOnlyTo(b, Seam.currentContact(Seam.book(a), R.BOB), "after a restart")
        R.assertSealsOnlyTo(a, Seam.currentContact(Seam.book(b), R.ALICE), "after a restart, the other side")
    }

    @Test fun aRecordWhoseKeyIsNotTheAnchoredOneIsLinkAgainAndNeverReanchored() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        val honest = assertNotNull(R.recordOf(a, R.BOB))
        val swapped = R.otherEk
        // Any holder of the account key rewrites Bob's record: same identity key, same label and times, another ML-KEM key.
        R.rewrite(a, R.BOB) { Seam.withKeys(it, Bytes.toB64(swapped), Seam.PQ_SIG_NONE) }
        R.restart(a)
        val book = Seam.book(a, passwordOnly = true)
        assertEquals(Standing.LINK_AGAIN, Seam.standing(book, R.BOB), "the same identity key can never come with another ML-KEM key")
        assertNull(book.currentFor(R.BOB, b.identityPubB64), "nothing from Bob counts as his: no label, no adoption")
        R.assertNeverSealsTo(swapped, Seam.currentContact(book, R.BOB), "on read")
        R.assertNoSeal(Seam.currentContact(book, R.BOB), "nothing is sealed to a contact that must link again")
        // Neither the person's own tap (the app makes the prompt from the record as held now) nor the one-tap list moves it.
        book.confirmHere(ContactPrompt(assertNotNull(R.recordOf(a, R.BOB)), null, ""))
        if (book.oneTapListDue()) book.confirmOneTap(setOf(R.BOB))
        for (p in book.prompts().filter { it.record.userId == R.BOB }) book.confirmHere(p)
        val again = Seam.book(a, passwordOnly = true)
        assertEquals(Standing.LINK_AGAIN, Seam.standing(again, R.BOB))
        R.assertNeverSealsTo(swapped, Seam.currentContact(again, R.BOB), "after the taps")
        R.assertNoSeal(Seam.currentContact(again, R.BOB), "after the taps")
        // The true record put back: current again, under the anchor this device made at the link.
        R.put(a, honest)
        R.restart(a)
        assertEquals(Standing.CURRENT, Seam.standing(Seam.book(a), R.BOB))
        R.assertSealsOnlyTo(b, Seam.currentContact(Seam.book(a), R.BOB), "the anchor was never moved")
    }

    @Test fun theAnchorIsThisDevicesOwnAndNeverTakenFromTheAccountState() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        val second = R.otherDevice(a)
        val book = Seam.book(second)
        assertEquals(Bytes.toB64(R.ekOf(b)), Seam.kemKeyOf(assertNotNull(R.recordOf(second, R.BOB))), "the account state holds the key")
        assertEquals(Standing.NOT_CURRENT, Seam.standing(book, R.BOB), "a record alone makes nothing current")
        assertNull(book.currentFor(R.BOB, b.identityPubB64))
        R.assertNoSeal(Seam.currentContact(book, R.BOB), "no anchor on a device that never pinned or confirmed Bob")
    }

    @Test fun damagedDeviceStateFailsClosed() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        R.damageDeviceState(a)
        val book = Seam.book(a)
        assertNotEquals(Standing.CURRENT, Seam.standing(book, R.BOB))
        assertNull(book.currentFor(R.BOB, b.identityPubB64))
        R.assertNoSeal(Seam.currentContact(book, R.BOB), "an anchor that does not read is no anchor")
    }

    @Test fun aRecordNamingAPostQuantumSignatureKeyIsKeptAndNeverUsed() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        val honest = assertNotNull(R.recordOf(a, R.BOB))
        val filled = "later"
        R.rewrite(a, R.BOB) { Seam.withKeys(it, Seam.kemKeyOf(it), filled) }
        R.restart(a)
        val r = assertNotNull(R.recordOf(a, R.BOB), "kept as found, not dropped")
        assertEquals(filled, Seam.pqSigOf(r))
        assertEquals(Seam.kemKeyOf(honest), Seam.kemKeyOf(r))
        val book = Seam.book(a)
        assertEquals(Standing.NEEDS_NEWER, Seam.standing(book, R.BOB))
        assertNull(book.currentFor(R.BOB, b.identityPubB64))
        R.assertNoSeal(Seam.currentContact(book, R.BOB), "a place this build cannot check is never read as empty")
        // Put back with the empty place: current again under the same anchor.
        R.put(a, honest)
        assertEquals(Standing.CURRENT, Seam.standing(Seam.book(a), R.BOB))
        R.assertSealsOnlyTo(b, Seam.currentContact(Seam.book(a), R.BOB), "the place put back")
    }

    @Test fun whatTheReaderHandsOverIsCopies() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        val book = Seam.book(a)
        val first = assertNotNull(Seam.currentContact(book, R.BOB))
        assertNotNull(Seam.ekOf(first)).fill(0)
        assertNotNull(Seam.anchorOf(first)).fill(0)
        assertContentEquals(R.ekOf(b), Seam.ekOf(first), "a second read of the same value is unchanged")
        assertContentEquals(R.sha(R.ekOf(b)), Seam.anchorOf(first))
        R.assertSealsOnlyTo(b, Seam.currentContact(book, R.BOB), "nothing held changed")
    }
}
