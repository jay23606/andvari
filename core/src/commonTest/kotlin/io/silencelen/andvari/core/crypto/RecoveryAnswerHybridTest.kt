package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.trust.AssistedRecovery
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The assisted-recovery answer, the one recovery copy of the vault key that travels to a device (spec 04 section 7;
 * spec 01 sections 6.8 and 6.9): the hybrid seal under the purpose `recovery-answer`, to the request's X25519 key AND
 * its ML-KEM key, both covered by the request code the person reads to the operator; the token names version 4 and
 * carries the seal without its id byte, exactly 1,613 + E bytes. A version-3 answer is refused, and the device opens
 * nothing another way.
 *
 * Every wrong input is a harmless value (another request's key, a changed byte, the old form); nothing in the product is
 * changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryAnswerHybridTest {
    private val plain = createCryptoProvider()
    private val sheet = Sheet(plain)
    private val otherSheet = Sheet(plain)
    private val ann = CopyAccount(plain, "ann@example.com")
    private val seam = RecoveryCopyTestSeam
    private val instanceId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val requestId = Bytes.toB64(plain.randomBytes(16))

    private fun requestKeys(): RequestKeys =
        RequestKeys(plain.boxKeypairFromSeed(plain.randomBytes(32)), MlKem768.keypairFromSeed(plain, plain.randomBytes(64)))

    private val req = requestKeys()
    private val otherReq = requestKeys()
    private val commit = plain.randomBytes(32)

    private fun frame(signer: KeyPairBytes = sheet.signer, r: RequestKeys = req): ByteArray = seam.signAnswer(
        plain, signer, AssistedRecoveryFields(instanceId, ann.userId, requestId, Bytes.toB64(r.rPub), ann.uvk, 1_794_000_000_000L, ann.emailNorm, commit),
    )

    private fun part(s: CopySeal): ByteArray = assertIs<CopySeal.Blob>(s, "the answer was sealed").blob

    private fun open(crypto: CryptoProvider, sealedPart: ByteArray, version: String = "4", typed: String = ann.emailNorm, r: RequestKeys = req): AnswerOpen =
        seam.openAnswer(crypto, r, version, sealedPart, sheet.fp, sheet.ekSha256, instanceId, requestId, typed, ann.identity, null)

    private fun assertDeviceSays(code: String, sealedPart: ByteArray, what: String, version: String = "4"): CopySpy {
        val spy = CopySpy(plain)
        assertEquals(code, assertIs<AnswerOpen.Refused>(open(spy, sealedPart, version), what).code, what)
        assertTrue(spy.noSealedBox(), "$what: no crypto_box_seal_open")
        assertTrue(spy.plaintextsWiped(), "$what: whatever opened is wiped")
        assertEquals(emptyList(), spy.h.unwiped(), "$what: no secret left unwiped")
        return spy
    }

    @Test
    fun theRequestCodeCoversBothRequestKeys() {
        val code = seam.requestCodeOf(plain, req.rPub, req.rKem)
        assertEquals(RecoverySpec.requestCode(plain, req.rPub, req.rKem), code)
        assertTrue(seam.requestCodeOf(plain, req.rPub, otherReq.rKem) != code, "another ML-KEM key gives another code")
        assertTrue(seam.requestCodeMatches(plain, code.chunked(4).joinToString("-").uppercase(), req.rPub, req.rKem), "read out and typed in groups")
        assertFalse(seam.requestCodeMatches(plain, code, req.rPub, otherReq.rKem), "a server that swapped the ML-KEM key is caught by the code")
        assertFalse(seam.requestCodeMatches(plain, code, otherReq.rPub, req.rKem), "a server that swapped the X25519 key is caught by the code")
    }

    @Test
    fun anAnswerIsTheHybridSealUnderItsOwnPurposeWithoutItsIdAtExactlyItsSize() {
        val spy = CopySpy(plain)
        val p = part(seam.sealAnswer(spy, req.rPub, req.rKem, frame()))
        assertEquals(RecoverySpec.answerPartBytes(ann.emailNorm), p.size, "exactly 1,613 + E bytes")
        assertEquals(RecoverySpec.answerPartBytes(ann.emailNorm), seam.answerSealedBytes(ann.emailNorm), "the reader's and the server's one size")
        assertEquals("4", seam.ANSWER_TOKEN_VERSION)
        assertEquals(1, spy.h.engineEncaps)
        assertTrue(spy.noSealedBox(), "no crypto_box_seal")
        assertEquals(emptyList(), spy.h.unwiped(), "every secret of the seal is wiped")
        val blob = byteArrayOf(HybridSeal.ID.toByte()) + p
        val opened = HybridSeal.open(plain, HybridPurpose.RECOVERY_ANSWER, req.rSec, req.rPub, req.rKemSecret, req.rKem, blob)
        assertContentEquals(frame(), opened, "the id put back, it opens with both request keys to the signed answer")
        for (other in HybridPurpose.entries.filter { it != HybridPurpose.RECOVERY_ANSWER }) {
            assertFailsWith<HybridUnopenableException>(other.ascii) { HybridSeal.open(plain, other, req.rSec, req.rPub, req.rKemSecret, req.rKem, blob) }
        }
    }

    @Test
    fun anAnswerIsNotSealedToARequestKeyNoSealMayGoTo() {
        val smallOrder = ByteArray(32).also { it[0] = 1 }
        val badKem = req.rKem.also { it[0] = 0x01; it[1] = ((it[1].toInt() and 0xf0) or 0x0d).toByte() }
        for ((what, keys) in listOf("an X25519 key of small order" to (smallOrder to req.rKem), "an ML-KEM key with a coefficient of 3,329" to (req.rPub to badKem))) {
            val spy = CopySpy(plain)
            val r = assertIs<CopySeal.Refused>(seam.sealAnswer(spy, keys.first, keys.second, frame()), what)
            assertTrue(r.kind == CopySealRefusal.RECIPIENT_KEY || r.kind == CopySealRefusal.KEM_INPUT || r.kind == CopySealRefusal.ARGUMENT, "$what: ${r.refusalType}")
            assertEquals(0, spy.h.aeadEncrypts, "$what: nothing encrypted")
            assertTrue(spy.noSealedBox(), "$what: no fall-back")
        }
    }

    @Test
    fun theDeviceOpensTheHybridAnswer_control() {
        val spy = CopySpy(plain)
        val o = assertIs<AnswerOpen.Opened>(open(spy, part(seam.sealAnswer(plain, req.rPub, req.rKem, frame())))).opened
        assertContentEquals(ann.uvk, o.uvk)
        assertEquals(Bytes.toB64(commit), o.commitB64)
        o.wipe()
        assertTrue(RecoverySpec.allZero(o.uvk), "wipe() zeroes the delivered key")
        assertTrue(spy.noSealedBox())
        assertTrue(spy.plaintextsWiped(), "the opened answer is wiped")
    }

    @Test
    fun anAnswerUnderAnotherPurposeOrToOtherKeysNeverOpens() {
        val f = frame()
        val strip = { b: ByteArray -> b.copyOfRange(1, b.size) }
        assertDeviceSays("unopenable", strip(CopyBytes.hybrid(plain, HybridPurpose.RECOVERY_COPY, req.rPub, req.rKem, f)), "sealed for recovery-copy")
        assertDeviceSays("unopenable", strip(CopyBytes.hybrid(plain, HybridPurpose.GRANT, req.rPub, req.rKem, f)), "sealed for grant")
        assertDeviceSays("unopenable", strip(CopyBytes.hybrid(plain, HybridPurpose.RECOVERY_ANSWER, otherReq.rPub, otherReq.rKem, f)), "sealed to another request")
        assertDeviceSays("unopenable", strip(CopyBytes.hybrid(plain, HybridPurpose.RECOVERY_ANSWER, req.rPub, otherReq.rKem, f)), "the right X25519 key, a swapped ML-KEM key")
        assertDeviceSays("unopenable", strip(CopyBytes.hybrid(plain, HybridPurpose.RECOVERY_ANSWER, otherReq.rPub, req.rKem, f)), "a swapped X25519 key, the right ML-KEM key")
    }

    @Test
    fun aChangedOrCutAnswerIsUnopenable() {
        val p = part(seam.sealAnswer(plain, req.rPub, req.rKem, frame()))
        for (at in listOf(0, 31, 32, 32 + 1_087, 32 + 1_088, p.size - 17, p.size - 1)) assertDeviceSays("unopenable", RecoverySpec.flip(p, at), "byte $at flipped")
        assertDeviceSays("unopenable", p.copyOf(p.size - 1), "one byte short")
        assertDeviceSays("unopenable", p + byteArrayOf(0), "one byte added")
        assertDeviceSays("unopenable", p.copyOf(RecoverySpec.OVERHEAD - 2), "under the shortest seal")
    }

    @Test
    fun anAnswerSignedByAKeyThePinnedCardDoesNotNameIsRefused() {
        val p = part(seam.sealAnswer(plain, req.rPub, req.rKem, frame(signer = otherSheet.signer)))
        assertDeviceSays("signer_not_pinned_key", p, "an answer signed by another sheet")
        // The served ML-KEM key's hash is the server's word: one that, with the right signer, does not give the card's fingerprint names no key.
        val spy = CopySpy(plain)
        val good = part(seam.sealAnswer(plain, req.rPub, req.rKem, frame()))
        val r = seam.openAnswer(spy, req, "4", good, sheet.fp, otherSheet.ekSha256, instanceId, requestId, ann.emailNorm, ann.identity, null)
        assertEquals("signer_not_pinned_key", assertIs<AnswerOpen.Refused>(r).code)
        assertTrue(spy.plaintextsWiped())
    }

    /** An answer in the form before the hybrid seal, under a version-3 token, is `old_seal`: never opened, no key used. */
    @Test
    fun aVersionThreeAnswerIsOldSealAndIsNeverOpened() {
        val old = plain.sealTo(req.rPub, frame())
        val spy = assertDeviceSays("old_seal", old, "a working crypto_box_seal answer under version 3", version = "3")
        assertEquals(0, spy.h.engineCalls())
        assertEquals(0, spy.h.x25519Calls)
        assertEquals(0, spy.h.aeadDecrypts)
        // And a hybrid sealed part under a version-3 token is refused the same way: the version names the form.
        assertDeviceSays("old_seal", part(seam.sealAnswer(plain, req.rPub, req.rKem, frame())), "a hybrid part under version 3", version = "3")
    }

    @Test
    fun theReaderTakesOnlyAVersionFourTokenOfTheNewSize() {
        val p = part(seam.sealAnswer(plain, req.rPub, req.rKem, frame()))
        val hash = AssistedRecovery.commitHash(plain, commit)
        val rPubText = Bytes.toB64(req.rPub)
        fun token(v: String, sealed: ByteArray) = listOf("andvari-answer", v, requestId, rPubText, hash, Bytes.toB64(sealed)).joinToString(":")
        assertNull(seam.readToken(token("4", p), requestId, rPubText, ann.emailNorm), "a version-4 token of 1,613 + E bytes is read")
        assertEquals("not_an_answer", seam.readToken(token("3", p), requestId, rPubText, ann.emailNorm), "a version-3 token is not an answer")
        val oldSized = plain.randomBytes(RecoverySpec.oldAnswerPartBytes(ann.emailNorm))
        assertEquals("answer_cut_short", seam.readToken(token("4", oldSized), requestId, rPubText, ann.emailNorm), "a part of the old size is cut short")
        assertNotNull(seam.readToken(token("4", p + byteArrayOf(0)), requestId, rPubText, ann.emailNorm), "one byte over is refused")
    }

    /** A refusal after the answer opened (an answer for another address than the one typed) still wipes what it opened. */
    @Test
    fun aRefusalAfterTheAnswerOpenedWipesWhatItOpened() {
        val spy = CopySpy(plain)
        val r = open(spy, part(seam.sealAnswer(plain, req.rPub, req.rKem, frame())), typed = "someone@example.com")
        assertEquals("request_mismatch", assertIs<AnswerOpen.Refused>(r).code)
        assertTrue(spy.openedPlaintexts.isNotEmpty(), "the seal did open")
        assertTrue(spy.plaintextsWiped(), "the opened answer is wiped")
        assertEquals(emptyList(), spy.h.unwiped())
    }
}
