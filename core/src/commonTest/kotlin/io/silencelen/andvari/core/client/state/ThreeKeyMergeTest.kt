package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam as Seam

/**
 * The contact merge over the three keys (spec 02 section 9: "the key below is the three of identityPub, kemKey and pqSig
 * together"; "a different key for the same userId is never merged silently: the record keeping the key this device already
 * uses stays, and the other goes to the key-change prompt"; "compared merges as OR between records with the same key; a
 * record with a different key starts at false"):
 *
 * 1. Two records with the same three keys merge as one, the same in either order, `compared` as OR.
 * 2. Another ML-KEM key for the same identity key is a key change: the local record stays whole, the other is reported,
 *    in either order; no merged record ever takes a key from one record and anything from the other.
 * 3. Another identity key (with the same or another ML-KEM key) is the same.
 * 4. No downgrade: a record that holds an ML-KEM key is never replaced by one that holds none for the same identity key,
 *    whichever is newer and whichever side it is on, and it keeps its own `compared`.
 * 5. A filled post-quantum signature place is another key, kept apart the same way.
 *
 * Change an assertion only with a written security review.
 */
class ThreeKeyMergeTest {
    private val crypto = createCryptoProvider()

    private fun uuid(c: Char): String = "$c".repeat(8) + "-" + "$c".repeat(4) + "-4" + "$c".repeat(3) + "-8" + "$c".repeat(3) + "-" + "$c".repeat(12)

    private val contact = uuid('c')
    private val device = uuid('d')

    private fun seed(first: Int) = ByteArray(32) { (first + it).toByte() }
    private fun pub(first: Int): String = Bytes.toB64(crypto.boxKeypairFromSeed(seed(first)).publicKey)
    private fun ek(first: Int): String = Bytes.toB64(AccountKem.fromIdentitySeed(crypto, seed(first)).also { it.privateKey.fill(0) }.publicKey)

    private val x = pub(0x10)
    private val y = pub(0x20)
    private val ekX = ek(0x10)
    private val ekOther = ek(0x4D)

    private fun name(text: String) = TrustGrammar.encodeName(text)!!

    private fun rec(identityPub: String, kemKey: String?, at: Long, compared: Boolean = false, label: String = "Carol", pqSig: String? = kemKey?.let { Seam.PQ_SIG_NONE }) =
        Seam.record(contact, identityPub, kemKey, pqSig, name(label), at, compared, device)

    private fun doc(seq: Long, r: ContactRecord) = AccountDocument(seq, mapOf(r.userId to r), emptyMap(), emptyMap(), emptyMap(), null, emptyMap())

    private fun merge(local: ContactRecord, served: ContactRecord): MergeResult = AccountMerge.merge(doc(3, local), doc(4, served))

    private fun keyChanges(m: MergeResult) = m.anomalies.filterIsInstance<MergeAnomaly.ContactKeyChange>()

    /** In both orders: the local record stays whole, and the other is reported as a key change. */
    private fun assertKeptApart(one: ContactRecord, other: ContactRecord, why: String) {
        for ((local, served) in listOf(one to other, other to one)) {
            val m = merge(local, served)
            assertEquals(local, m.document.contacts.getValue(contact), "$why: the local record stays whole")
            val change = keyChanges(m).single()
            assertEquals(local, change.local, why)
            assertEquals(served, change.served, why)
        }
    }

    @Test fun theSameThreeKeysMergeAsOneInEitherOrder() {
        val older = rec(x, ekX, at = 100, compared = true, label = "Carol")
        val newer = rec(x, ekX, at = 200, compared = false, label = "Carol B")
        val one = merge(older, newer)
        val two = merge(newer, older)
        assertEquals(one.document.contacts, two.document.contacts, "the same in either order")
        val r = one.document.contacts.getValue(contact)
        assertEquals(200L, r.verifiedAt)
        assertEquals(ekX, Seam.kemKeyOf(r))
        assertEquals(Seam.PQ_SIG_NONE, Seam.pqSigOf(r))
        assertTrue(r.compared, "compared merges as OR between records with the same key")
        assertTrue(keyChanges(one).isEmpty() && keyChanges(two).isEmpty())
    }

    @Test fun anotherKemKeyForTheSameIdentityKeyIsAKeyChangeNeverAMix() {
        val pinned = rec(x, ekX, at = 100, compared = true, label = "Carol")
        val other = rec(x, ekOther, at = 999, compared = false, label = "Carol B")
        assertKeptApart(pinned, other, "same identity key, another ML-KEM key")
    }

    @Test fun anotherIdentityKeyIsAKeyChangeWhateverTheKemKey() {
        assertKeptApart(rec(x, ekX, at = 100, compared = true), rec(y, ekX, at = 999), "another identity key, the same ML-KEM key")
        assertKeptApart(rec(x, ekX, at = 100, compared = true), rec(y, ekOther, at = 999), "both keys other")
    }

    @Test fun aRecordWithAKemKeyIsNeverReplacedByOneWithout() {
        val keyed = rec(x, ekX, at = 100, compared = false)
        val bare = rec(x, null, at = 999, compared = true, label = "Carol B")
        for ((local, served) in listOf(keyed to bare, bare to keyed)) {
            val r = merge(local, served).document.contacts.getValue(contact)
            assertEquals(x, r.identityPub)
            assertEquals(ekX, Seam.kemKeyOf(r), "no downgrade, local ${Seam.kemKeyOf(local) != null}")
            assertEquals(Seam.PQ_SIG_NONE, Seam.pqSigOf(r))
            assertFalse(r.compared, "the record without a key is another key: its compared never carries over")
        }
    }

    @Test fun aFilledSignaturePlaceIsAnotherKey() {
        val pinned = rec(x, ekX, at = 100, compared = true)
        val filled = rec(x, ekX, at = 999, compared = true, label = "Carol B", pqSig = "later")
        assertKeptApart(pinned, filled, "the same two keys with a filled place")
    }
}
