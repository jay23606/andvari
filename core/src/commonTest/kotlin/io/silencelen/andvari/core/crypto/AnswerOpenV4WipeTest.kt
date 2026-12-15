package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The opened answer is zeroed (spec 04 section 7 step 4; spec 01 section 6.8): the frame the hybrid open gave back holds
 * the account's vault key in the clear, so the device's opener zeroes it before it returns, on success and on every
 * refusal after the seal opened, and leaves no secret of the open behind.
 *
 * The provider is wrapped ([CopySpy]) so that the test holds the very arrays the code under test was handed: every
 * plaintext the AEAD gave back (the opened frame, then the identity seed), and every key and shared secret of the open.
 * The hybrid open returns the AEAD's own array, so the first opened plaintext is the frame the opener parsed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class AnswerOpenV4WipeTest {
    private val plain = createCryptoProvider()
    private val b = AnswerBench(plain)
    private val honest = b.frame()

    /** Opens [part] through a fresh spy; checks every opened plaintext and every secret is zero now. */
    private fun watched(what: String, part: ByteArray, opensTheSeal: Boolean, open: (CryptoProvider, ByteArray) -> AnswerOpen = { c, p -> b.open(c, p) }): Pair<AnswerOpen, CopySpy> {
        val spy = CopySpy(plain)
        val r = open(spy, part)
        if (opensTheSeal) {
            assertTrue(spy.openedPlaintexts.isNotEmpty(), "$what: the seal did open (else the wipe proves nothing)")
        } else {
            assertEquals(0, spy.openedPlaintexts.size, "$what: nothing was opened")
        }
        assertTrue(spy.plaintextsWiped(), "$what: every plaintext the open decrypted is zero now")
        assertEquals(emptyList(), spy.h.unwiped(), "$what: no key or shared secret of the open is left unwiped")
        assertTrue(spy.noSealedBox(), "$what: no crypto_box_seal_open")
        return r to spy
    }

    private fun refusedWiped(code: String, what: String, part: ByteArray, frame: ByteArray?, open: (CryptoProvider, ByteArray) -> AnswerOpen = { c, p -> b.open(c, p) }) {
        val (r, spy) = watched(what, part, frame != null, open)
        assertEquals(code, assertIs<AnswerOpen.Refused>(r, what).code, what)
        if (frame != null) assertContentEquals(frame, spy.openedPlaintexts.first().atCall, "$what: the array zeroed is the frame the seal held")
    }

    @Test
    fun theOpenedFrameIsZeroed_onSuccess_control() {
        val (r, spy) = watched("success", b.seal(honest), opensTheSeal = true)
        val o = assertIs<AnswerOpen.Opened>(r).opened
        assertContentEquals(b.ann.uvk, o.uvk)
        assertContentEquals(honest, spy.openedPlaintexts.first().atCall, "the array zeroed is the frame the seal held")
        o.wipe()
        assertTrue(RecoverySpec.allZero(o.uvk), "the caller's wipe zeroes the delivered key")
    }

    @Test
    fun theOpenedFrameIsZeroed_onEveryRefusalAfterTheSealOpened() {
        val signer = b.sheet.signer
        val cases: List<Triple<String, String, ByteArray>> = listOf(
            Triple("bad_frame", "the rotation's code", HandFrames.resigned(plain, signer, honest, code = 0x08)),
            Triple("bad_frame", "a statement of one byte", honest.copyOf(HandFrames.STATEMENT_AT + 1)),
            Triple("unknown_format", "another magic", HandFrames.withMagic(honest, byteArrayOf(0x61, 0x76, 0x73, 0x01))),
            Triple("non_canonical", "a space after a colon", HandFrames.resigned(plain, signer, honest) { it.replace("{\"v\":3,", "{\"v\": 3,") }),
            Triple("non_canonical", "500 nested arrays", HandFrames.sign(plain, signer, 0x09, ("{\"v\":" + "[".repeat(500) + "]".repeat(500) + "}").encodeToByteArray())),
            Triple("bad_statement", "a version-2 answer", b.v2Frame()),
            Triple("bad_signature", "a changed signature", RecoverySpec.flip(honest, HandFrames.SIGNATURE_AT)),
            Triple("signer_not_pinned_key", "another signer", b.frame(signer = b.otherSheet.signer)),
            Triple("request_mismatch", "another instance", b.frame(instance = b.otherInstanceId)),
            Triple("request_mismatch", "another request key", b.frame(requestKey = b.otherReq.rPub)),
            Triple("identity_mismatch", "another key delivered", b.frame(uvk = b.bob.uvk)),
        )
        for ((code, what, frame) in cases) refusedWiped(code, what, b.seal(frame), frame)
        // Refusals decided by what the device was handed, after the seal opened.
        val part = b.seal(honest)
        refusedWiped("signer_not_pinned_key", "no served ML-KEM key", part, honest) { c, p -> b.open(c, p, servedEkSha256 = ByteArray(0)) }
        refusedWiped("request_mismatch", "another typed address", part, honest) { c, p -> b.open(c, p, typed = "someone@example.com") }
        refusedWiped("request_mismatch", "another held account id", part, honest) { c, p -> b.open(c, p, userId = b.bob.userId) }
        refusedWiped("identity_mismatch", "another identity file", part, honest) { c, p -> b.open(c, p, identity = b.bob.identity) }
    }

    @Test
    fun nothingIsLeftBehind_whenTheSealDoesNotOpen_orIsNeverOpened() {
        val part = b.seal(honest)
        refusedWiped("unopenable", "a changed byte", RecoverySpec.flip(part, 40), null)
        refusedWiped("unopenable", "another request's secret", part, null) { c, p -> b.open(c, p, r = b.keys(rSec = b.otherReq.rSec)) }
        refusedWiped("unopenable", "another ML-KEM secret", part, null) { c, p -> b.open(c, p, r = b.keys(rKemSecret = b.otherReq.rKemSecret)) }
        val (r, spy) = watched("a version-3 token", part, opensTheSeal = false) { c, p -> b.open(c, p, version = "3") }
        assertEquals("old_seal", assertIs<AnswerOpen.Refused>(r).code)
        assertEquals(0, spy.h.engineCalls(), "a version-3 token: no ML-KEM call")
        assertEquals(0, spy.h.x25519Calls, "a version-3 token: no X25519 call")
    }
}
