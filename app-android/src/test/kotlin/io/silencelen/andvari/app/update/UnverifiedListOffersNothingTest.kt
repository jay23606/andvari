package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.Answer
import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.FRESH
import io.silencelen.andvari.app.update.UpdateLists.GITHUB_LIST
import io.silencelen.andvari.app.update.UpdateLists.GITHUB_SIG
import io.silencelen.andvari.app.update.UpdateLists.INSTALLED
import io.silencelen.andvari.app.update.UpdateLists.NEWER
import io.silencelen.andvari.app.update.UpdateLists.RELEASES_PAGE
import io.silencelen.andvari.app.update.UpdateLists.SERVER_LIST
import io.silencelen.andvari.app.update.UpdateLists.SERVER_SIG
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.forger
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A list the phone cannot verify offers nothing. Core's verifier is handed the exact bytes fetched and the signature's
 * own bytes, and a list is read only once it verified. A forged signature, a list changed after it was signed, a
 * missing or unreadable signature and a signed list that does not parse are each Unverified ("couldn't verify"): no
 * update is offered, nothing is said as up to date, and nothing is kept. And the check as the app ships it believes
 * only core's own pinned key.
 *
 * In every bed here the attached server serves the list and GitHub has none, so the server's answer is the outcome.
 */
class UnverifiedListOffersNothingTest {
    /** A phone whose attached server serves [raw] with [sig] beside it (null: no signature file). */
    private fun served(raw: ByteArray, sig: ByteArray?, floor: Long = 3): UpdateBed =
        UpdateBed(answers = buildMap {
            put(SERVER_LIST, Answer.Body(raw))
            if (sig != null) put(SERVER_SIG, Answer.Body(sig))
        }, floor = floor)

    private fun assertOffersNothing(bed: UpdateBed, state: State, what: String) {
        assertEquals(State.Unverified, state, "$what: a list that does not verify is Unverified (couldn't verify): never an offer, never up to date")
        assertEquals(emptyList(), bed.kept.writes.toList(), "$what: nothing is kept from a list that did not verify")
        assertEquals(3L, bed.kept.floor, "$what: the floor stays")
    }

    @Test
    fun aForgedSignatureIsUnverifiedOffersNothingAndKeepsNothing() {
        val raw = list(seq = 9, android = entry("99.0.0"))
        val forged = served(raw, sign(raw, by = forger))
        assertOffersNothing(forged, forged.check(), "a list signed by another key")
        // The pinned key's signature, but over another list.
        val other = served(raw, sign(list(seq = 9, android = entry("98.0.0"))))
        assertOffersNothing(other, other.check(), "a genuine signature of another list")
        // The same list with its own genuine signature is offered: the rig reaches the check.
        assertEquals(State.Available("99.0.0", RELEASES_PAGE, FRESH), served(raw, sign(raw)).check(), "the same list with its own genuine signature is offered, so Unverified above is the signature's doing")
    }

    @Test
    fun oneByteChangedAfterSigningIsUnverified() {
        val raw = list(seq = 9, android = entry(INSTALLED))
        val sig = sign(raw)
        val text = raw.decodeToString()
        // The phone's version, raised after signing: the last digit of "1.0.0" in the android entry becomes "1.0.1".
        val at = text.indexOf("\"version\":\"$INSTALLED\"", text.indexOf("\"android\"")) + "\"version\":\"$INSTALLED".length - 1
        val raised = raw.copyOf().also { it[at] = '1'.code.toByte() }
        assertEquals(1, raw.indices.count { raw[it] != raised[it] }, "rig: one byte differs")
        assertTrue(raised.decodeToString().contains("\"version\":\"$NEWER\""), "rig: the change makes a newer android entry")
        val bed = served(raised, sig)
        assertOffersNothing(bed, bed.check(), "the android version changed after signing")
        // A byte of a field no check reads: one letter of the android entry's sha256, in another case.
        val sha = text.indexOf("\"sha256\":\"aa\"", text.indexOf("\"android\"")) + "\"sha256\":\"".length
        val quiet = raw.copyOf().also { it[sha] = 'A'.code.toByte() }
        val bed2 = served(quiet, sig)
        assertOffersNothing(bed2, bed2.check(), "a byte no check reads, changed after signing")
        // One byte added at the end.
        val longer = raw + " ".toByteArray()
        val bed3 = served(longer, sig)
        assertOffersNothing(bed3, bed3.check(), "a byte added after signing")
    }

    @Test
    fun aMissingOrUnreadableSignatureIsUnverified() {
        val raw = list(seq = 9, android = entry("99.0.0"))
        for ((what, sig) in listOf(
            "no signature beside the list" to null,
            "an empty signature" to ByteArray(0),
            "a signature that is not base64url" to "not a signature!".toByteArray(),
            "a signature cut short" to sign(raw).copyOf(40),
            "the list's own bytes as its signature" to raw,
        )) {
            val bed = served(raw, sig)
            assertOffersNothing(bed, bed.check(), what)
        }
    }

    @Test
    fun aSignedListThatDoesNotParseIsUnverified() {
        for ((what, raw) in listOf(
            "words, not a list" to "this is not a list".toByteArray(),
            "an empty list file" to ByteArray(0),
            "a list cut short" to list(seq = 9, android = entry("99.0.0")).copyOf(30),
            "an android entry that is not an entry" to "{\"seq\":9,\"signedAt\":\"$FRESH\",\"android\":5}".toByteArray(),
            "a seq that is not a number" to "{\"seq\":\"nine\",\"signedAt\":\"$FRESH\",\"android\":${entry("99.0.0")}}".toByteArray(),
        )) {
            val bed = served(raw, sign(raw))
            assertOffersNothing(bed, bed.check(), "$what, genuinely signed")
        }
    }

    @Test
    fun theSignatureIsCheckedOverTheExactBytesFetched() {
        // Written as no serializer would write it again: another order, spaces, line breaks, and a field this app does
        // not know (a list may gain fields; the phone ignores them, as the desktop does).
        val text = "{\n  \"android\" : { \"url\": \"\", \"version\": \"$NEWER\", \"sha256\": \"aa\" },\n" +
            "  \"note\": \"a field the phone does not know\",\n  \"signedAt\": \"$FRESH\", \"seq\": 9\n}\n"
        val raw = text.toByteArray()
        val sig = sign(raw)
        val bed = served(raw, sig)
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), bed.check(), "a list verified over its exact bytes is read as it is")
        val first = bed.verified.firstOrNull()
        assertContentEquals(raw, first?.raw, "core's verifier is handed the exact bytes fetched, never a list written again")
        assertContentEquals(Bytes.fromB64(sig.decodeToString()), first?.signature, "and the signature's own bytes, decoded from its file")
        assertEquals(listOf(true), bed.verified.map { it.yes }, "the one list fetched went through core's verifier once, and it said yes: ${bed.events}")
    }

    @Test
    fun theCheckAsShippedBelievesOnlyCoresPinnedKey() {
        // Signed by the tests' key, which the app does not pin: the app as shipped must not believe it, from any source.
        val raw = list(seq = 9, android = entry("99.0.0"))
        val sig = sign(raw)
        val bed = UpdateBed(answers = serve(UpdateLists.SERVER, raw, sig) + mapOf(GITHUB_LIST to Answer.Body(raw), GITHUB_SIG to Answer.Body(sig)), floor = 3)
        val state = bed.checkAsShipped()
        assertEquals(State.Unverified, state, "the app's own verifier is core's, over core's pinned keys: a list signed by any other key is Unverified")
        assertEquals(emptyList(), bed.kept.writes.toList(), "nothing is kept")
        assertEquals(listOf(SERVER_LIST, SERVER_SIG, GITHUB_LIST, GITHUB_SIG), bed.net.urls, "both sources were asked, and neither was believed")
    }
}
