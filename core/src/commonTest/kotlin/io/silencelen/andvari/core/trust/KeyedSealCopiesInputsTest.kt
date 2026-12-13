package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import io.silencelen.andvari.core.client.link.PinRig as R

/**
 * The keyed link sealers seal exactly the frame and the key they checked (spec 03 section 15.1, "Keyed frame"): each
 * takes its own copy of the caller's frame and key BEFORE any check, so a caller's array that changes while the sealer
 * runs (another thread, a buffer reused) can never put into the envelope a key or a frame that was not the one checked.
 * And once the call returns, nothing the caller does to its arrays changes the envelope.
 *
 * The change is made by the test, from inside the SHA-256 the sealer runs over the 1,184-byte key: a harmless wrong
 * input, never a change to the product. Change an assertion only with a written security review.
 */
class KeyedSealCopiesInputsTest {
    private val crypto = R.crypto

    /** The base provider, with a hook run once right after the SHA-256 of a 1,184-byte input (the key check's hash). */
    private class KeyHashHook(private val base: CryptoProvider) : CryptoProvider by base {
        var hook: (() -> Unit)? = null

        override fun sha256(data: ByteArray): ByteArray {
            val out = base.sha256(data)
            if (data.size == R.EK_BYTES) {
                val h = hook
                hook = null
                h?.invoke()
            }
            return out
        }
    }

    private class Signed(val secret: ByteArray, val frame: ByteArray, val ek: ByteArray)

    /** A real signed offer of Alice's and its key, as the engine made them. */
    private suspend fun offer(): Signed {
        val (a, _) = R.pair()
        val made = R.create(a)
        val secret = assertNotNull(LinkUrl.parse(made.url)).secret
        val plaintext = KeyedLinks.openOfferEnvelope(crypto, secret, Bytes.fromB64(a.server.rows.getValue(made.linkId).offer))
        return Signed(secret, plaintext.copyOf(plaintext.size - R.EK_BYTES), plaintext.copyOfRange(plaintext.size - R.EK_BYTES, plaintext.size))
    }

    /** A real signed answer of Bob's and his key, as the engine made them. */
    private suspend fun answer(): Signed {
        val (a, b) = R.pair()
        val made = R.create(a)
        R.answer(b, made.url)
        val secret = assertNotNull(LinkUrl.parse(made.url)).secret
        val plaintext = KeyedLinks.openAnswerEnvelope(crypto, secret, Bytes.fromB64(assertNotNull(a.server.rows.getValue(made.linkId).answer)))
        return Signed(secret, plaintext.copyOf(plaintext.size - R.EK_BYTES), plaintext.copyOfRange(plaintext.size - R.EK_BYTES, plaintext.size))
    }

    private fun sealOffer(spy: CryptoProvider, s: Signed, frame: ByteArray, ek: ByteArray): ByteArray =
        LinkOffer.sealKeyed(spy, Links.deriveKeys(crypto, s.secret), frame, ek)

    private fun sealAnswer(spy: CryptoProvider, s: Signed, frame: ByteArray, ek: ByteArray): ByteArray =
        LinkAnswer.sealKeyed(spy, Links.deriveKeys(crypto, s.secret), frame, ek)

    /** Seals [s] with the hook [change] (given the caller's own frame and key arrays); returns the envelope's plaintext. */
    private fun sealedWith(s: Signed, answerSide: Boolean, change: (frame: ByteArray, ek: ByteArray) -> Unit): ByteArray {
        val spy = KeyHashHook(crypto)
        val frame = s.frame.copyOf()
        val ek = s.ek.copyOf()
        spy.hook = { change(frame, ek) }
        val envelope = if (answerSide) sealAnswer(spy, s, frame, ek) else sealOffer(spy, s, frame, ek)
        assertNull(spy.hook, "the sealer hashed the key it carries")
        return if (answerSide) KeyedLinks.openAnswerEnvelope(crypto, s.secret, envelope) else KeyedLinks.openOfferEnvelope(crypto, s.secret, envelope)
    }

    @Test fun theOfferSealerCarriesTheKeyItChecked() = runBlocking<Unit> {
        val s = offer()
        val plaintext = sealedWith(s, answerSide = false) { _, ek -> R.otherEk.copyInto(ek) }
        assertContentEquals(s.frame + s.ek, plaintext, "the key checked against fromKem is the key carried")
    }

    @Test fun theOfferSealerCarriesTheFrameItChecked() = runBlocking<Unit> {
        val s = offer()
        val plaintext = sealedWith(s, answerSide = false) { frame, _ -> frame[frame.size - 1] = 'x'.code.toByte() }
        assertContentEquals(s.frame + s.ek, plaintext, "the frame parsed is the frame sealed")
    }

    @Test fun theAnswerSealerCarriesTheKeyItChecked() = runBlocking<Unit> {
        val s = answer()
        val plaintext = sealedWith(s, answerSide = true) { _, ek -> R.otherEk.copyInto(ek) }
        assertContentEquals(s.frame + s.ek, plaintext)
    }

    @Test fun theAnswerSealerCarriesTheFrameItChecked() = runBlocking<Unit> {
        val s = answer()
        val plaintext = sealedWith(s, answerSide = true) { frame, _ -> frame[frame.size - 1] = 'x'.code.toByte() }
        assertContentEquals(s.frame + s.ek, plaintext)
    }

    @Test fun nothingTheCallerDoesAfterwardsChangesTheEnvelope() = runBlocking<Unit> {
        for (answerSide in listOf(false, true)) {
            val s = if (answerSide) answer() else offer()
            val frame = s.frame.copyOf()
            val ek = s.ek.copyOf()
            val envelope = if (answerSide) sealAnswer(crypto, s, frame, ek) else sealOffer(crypto, s, frame, ek)
            val kept = envelope.copyOf()
            frame.fill(0)
            ek.fill(0)
            assertContentEquals(kept, envelope)
            val plaintext = if (answerSide) KeyedLinks.openAnswerEnvelope(crypto, s.secret, envelope) else KeyedLinks.openOfferEnvelope(crypto, s.secret, envelope)
            assertContentEquals(s.frame + s.ek, plaintext)
        }
    }
}
