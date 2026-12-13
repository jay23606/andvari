package io.silencelen.andvari.core.client.link

import io.silencelen.andvari.core.client.state.AccountDocumentCodec
import io.silencelen.andvari.core.client.state.AccountMerge
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.link.PinRig as R
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam as Seam

/**
 * "Link again" (spec 01 section 5.6, "a contact pinned before [key binding] holds no ML-KEM key; it is shown as link
 * again, never matched ... and never re-pinned without a new link"; spec 03 section 15, contacts linked before must link
 * again):
 *
 * 1. A pin without an ML-KEM key, current here by this device's record as the build before key binding wrote it, is
 *    "link again": nothing is sealed to the contact, nothing from them counts as theirs, and the shared reader hands it
 *    over with no key and no anchor (so the engine says "link again", not "not a contact").
 * 2. It outlives a restart (the record read back from the sealed document), and no key is invented for it.
 * 3. Neither the person's tap, nor the one-tap list, nor a merge with another copy of the record clears it.
 * 4. A fresh link clears it: the record then holds the contact's own key, starts uncompared (a record with another key
 *    starts at false, spec 02 section 9), and is current after the comparison.
 * 5. A record whose key this device did not anchor is cleared the same way, and only that way.
 * 6. The line a person sees is plain words.
 *
 * Change an assertion only with a written security review.
 */
class LinkAgainTest {

    /** [b] holds [a] as the build before key binding pinned and marked her: no ML-KEM key, compared, current here. */
    private fun pinnedBefore(b: LinkPerson, a: LinkPerson) {
        R.put(b, Seam.record(a.userId, a.identityPubB64, null, null, assertNotNull(TrustGrammar.encodeName("Alice")), 1, true, b.account.deviceId))
        R.currencyAsBefore(b, a.userId, a.identityPubB64)
    }

    private fun assertLinkAgain(b: LinkPerson, a: LinkPerson, why: String) {
        val book = Seam.book(b)
        assertEquals(Standing.LINK_AGAIN, Seam.standing(book, a.userId), why)
        assertNull(book.currentFor(a.userId, a.identityPubB64), "$why: nothing from the contact counts as theirs")
        val held = assertNotNull(Seam.currentContact(book, a.userId), "$why: handed over, so the engine can say link again")
        assertNull(Seam.ekOf(held), "$why: no key")
        assertNull(Seam.anchorOf(held), "$why: no anchor")
        R.assertNoSeal(held, why)
    }

    @Test fun aPinWithoutAKeyIsLinkAgainAndNothingFromTheContactCounts() = runBlocking<Unit> {
        val (a, b) = R.pair()
        pinnedBefore(b, a)
        assertLinkAgain(b, a, "as found")
    }

    @Test fun linkAgainOutlivesARestartAndNoKeyIsInvented() = runBlocking<Unit> {
        val (a, b) = R.pair()
        pinnedBefore(b, a)
        R.restart(b)
        assertLinkAgain(b, a, "after a restart")
        assertNull(Seam.kemKeyOf(assertNotNull(R.recordOf(b, R.ALICE))))
        val written = Json.parseToJsonElement(AccountDocumentCodec.encode(b.userId, b.store.doc)).jsonObject
        val contact = written.getValue("contacts").jsonObject.getValue(R.ALICE).jsonObject
        assertFalse(Seam.KEM_KEY_FIELD in contact, "no key is written for a record that holds none")
    }

    @Test fun neitherATapNorTheOneTapListNorAMergeClearsLinkAgain() = runBlocking<Unit> {
        val (a, b) = R.pair()
        pinnedBefore(b, a)
        val book = Seam.book(b, passwordOnly = true)
        book.confirmHere(ContactPrompt(assertNotNull(R.recordOf(b, R.ALICE)), null, ""))
        if (book.oneTapListDue()) book.confirmOneTap(setOf(R.ALICE))
        for (p in book.prompts().filter { it.record.userId == R.ALICE }) book.confirmHere(p)
        assertLinkAgain(b, a, "after the taps")
        // Another copy of the record, newer, still without a key (another device that has not linked again either).
        val other = b.store.doc.copy(seq = b.store.doc.seq + 5, contacts = b.store.doc.contacts + (R.ALICE to
            Seam.record(R.ALICE, a.identityPubB64, null, null, assertNotNull(TrustGrammar.encodeName("Alice A")), 99, true, b.account.deviceId)))
        b.store.doc = AccountMerge.merge(b.store.doc, other).document
        assertLinkAgain(b, a, "after a merge")
        R.restart(b)
        assertLinkAgain(b, a, "after the merge and a restart")
    }

    @Test fun aFreshLinkClearsLinkAgain() = runBlocking<Unit> {
        val (a, b) = R.pair()
        pinnedBefore(b, a)
        R.link(a, b)
        val before = assertNotNull(R.recordOf(b, R.ALICE))
        if (Seam.kemKeyOf(before) != null) {
            assertEquals(Bytes.toB64(R.ekOf(a)), Seam.kemKeyOf(before), "the link's own key")
            assertFalse(before.compared, "a record with another key starts uncompared, whatever the old one said")
        }
        R.compare(a, b)
        val after = assertNotNull(R.recordOf(b, R.ALICE))
        assertEquals(a.identityPubB64, after.identityPub)
        assertEquals(Bytes.toB64(R.ekOf(a)), Seam.kemKeyOf(after))
        assertEquals(Seam.PQ_SIG_NONE, Seam.pqSigOf(after))
        assertTrue(after.compared)
        assertEquals(Standing.CURRENT, Seam.standing(Seam.book(b), R.ALICE))
        R.assertSealsOnlyTo(a, Seam.currentContact(Seam.book(b), R.ALICE), "linked again")
        R.restart(b)
        assertEquals(Standing.CURRENT, Seam.standing(Seam.book(b), R.ALICE))
        R.assertSealsOnlyTo(a, Seam.currentContact(Seam.book(b), R.ALICE), "linked again, after a restart")
    }

    @Test fun anUnanchoredKeyIsClearedOnlyByAFreshLink() = runBlocking<Unit> {
        val (a, b) = R.pair()
        R.linked(a, b)
        val swapped = R.otherEk
        R.rewrite(a, R.BOB) { Seam.withKeys(it, Bytes.toB64(swapped), Seam.PQ_SIG_NONE) }
        assertEquals(Standing.LINK_AGAIN, Seam.standing(Seam.book(a), R.BOB))
        R.link(a, b)
        R.compare(a, b)
        val after = assertNotNull(R.recordOf(a, R.BOB))
        assertEquals(Bytes.toB64(R.ekOf(b)), Seam.kemKeyOf(after), "the fresh link's key replaced the one never anchored")
        assertEquals(Standing.CURRENT, Seam.standing(Seam.book(a), R.BOB))
        R.assertSealsOnlyTo(b, Seam.currentContact(Seam.book(a), R.BOB), "after the fresh link")
        R.assertNeverSealsTo(swapped, Seam.currentContact(Seam.book(a), R.BOB), "after the fresh link")
    }

    @Test fun theLinkAgainLineIsPlainWords() {
        val line = Seam.LINK_AGAIN_LINE
        assertTrue(line.isNotBlank())
        assertTrue(line.all { it.code in 0x20..0x7E || it.code >= 0xA0 }, "no control characters")
        val lower = line.lowercase()
        assertTrue("link" in lower, "it tells the person what to do: link again")
        for (internal in listOf("ml-kem", "kem", "pqsig", "fingerprint", "anchor", "link_again", "identity key", "post-quantum", "hash")) {
            assertFalse(internal in lower, "no internal name in the line: $internal")
        }
        assertFalse(Regex("""\bek\b""").containsMatchIn(lower), "no internal name in the line: ek")
    }
}
