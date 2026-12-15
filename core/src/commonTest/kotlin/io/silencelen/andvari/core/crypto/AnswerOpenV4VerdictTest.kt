package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The requesting device's checks on a version-4 answer (spec 04 section 7 step 4), one verdict per case: every case is an
 * honest hybrid answer with exactly one thing wrong, and each refusal follows the control that opens the same answer.
 * Then two faults at once: the verdict is the one of the check that comes first in step 4's order (the token's version,
 * the hybrid open, the frame and its parse, the signer, the signature, the request fields, the identity seed).
 *
 * The served values (the recovery ML-KEM key's hash, the identity file) are the server's word and are handed over as
 * they came; a device that holds no account id (a fresh install) passes none.
 *
 * Every wrong input is a harmless value made from genuine parts; nothing in the product is changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class AnswerOpenV4VerdictTest {
    private val plain = createCryptoProvider()
    private val b = AnswerBench(plain)
    private val honest = b.frame()
    private val part = b.seal(honest)

    private fun says(code: String, r: AnswerOpen, what: String) {
        assertEquals(code, assertIs<AnswerOpen.Refused>(r, what).code, what)
    }

    /** [frame] sealed honestly to the request: what the device says. */
    private fun sealedSays(code: String, frame: ByteArray, what: String) = says(code, b.open(plain, b.seal(frame)), what)

    private fun opens(r: AnswerOpen, what: String) {
        val o = assertIs<AnswerOpen.Opened>(r, what).opened
        assertContentEquals(b.ann.uvk, o.uvk, "$what: the account's vault key")
        assertEquals(b.ann.userId, o.userId, "$what: the account the answer names")
        assertEquals(b.ann.emailNorm, o.email, "$what: the address the answer names")
        assertEquals(Bytes.toB64(b.commit), o.commitB64, "$what: the commit value")
        o.wipe()
    }

    @Test
    fun anHonestAnswerOpens_withAndWithoutAHeldAccountId_control() {
        opens(b.open(plain, part), "a fresh install (no account id)")
        opens(b.open(plain, part, userId = b.ann.userId), "a device that holds the account id")
        // The statement is spec 04 section 7 step 3 item 4's template, keys in exactly that order, 376 + E bytes in a frame of 477 + E.
        val email = Bytes.toB64(b.ann.emailNorm.encodeToByteArray())
        val expected = "{\"v\":3,\"purpose\":\"assisted-recovery\",\"instanceId\":\"${b.instanceId}\",\"userId\":\"${b.ann.userId}\",\"email\":\"$email\"," +
            "\"requestId\":\"${b.requestId}\",\"requestKey\":\"${Bytes.toB64(b.req.rPub)}\",\"commit\":\"${Bytes.toB64(b.commit)}\"," +
            "\"uvk\":\"${Bytes.toB64(b.ann.uvk)}\",\"issuedAt\":${b.issuedAt}}"
        assertEquals(expected, HandFrames.statementText(honest))
        val e = RecoverySpec.e(b.ann.emailNorm.encodeToByteArray().size)
        assertEquals(376 + e, honest.size - HandFrames.STATEMENT_AT, "the statement is 376 + E bytes")
        assertEquals(477 + e, honest.size, "the frame is 477 + E bytes")
        assertEquals(RecoverySpec.answerPartBytes(b.ann.emailNorm), part.size, "the sealed part is 1,613 + E bytes")
    }

    @Test
    fun unopenable_wrongRequestSecret_wrongKemSecret_cut_changed_orAnUnknownVersion() {
        opens(b.open(plain, part), "control")
        says("unopenable", b.open(plain, part, r = b.keys(rSec = b.otherReq.rSec)), "another X25519 secret")
        says("unopenable", b.open(plain, part, r = b.keys(rKemSecret = b.otherReq.rKemSecret)), "another ML-KEM secret")
        says("unopenable", b.open(plain, part, r = b.otherReq), "another request's keys")
        for (n in listOf(0, 1, RecoverySpec.OVERHEAD - 2, part.size - 1)) says("unopenable", b.open(plain, part.copyOf(n)), "cut to $n bytes")
        says("unopenable", b.open(plain, part + byteArrayOf(0)), "one byte added")
        for (at in listOf(0, 31, 32, 32 + 1_087, 32 + 1_088, part.size - 1)) says("unopenable", b.open(plain, RecoverySpec.flip(part, at)), "byte $at flipped")
        for (v in listOf("5", "", "04", "4 ")) says("unopenable", b.open(plain, part, version = v), "a token version of '$v'")
        says("old_seal", b.open(plain, part, version = "3"), "a version-3 token: never opened")
    }

    @Test
    fun badFrame_shortOfTheMagic_outsideTheLengths_orAnotherPurpose() {
        opens(b.open(plain, part), "control")
        sealedSays("bad_frame", byteArrayOf(0x61, 0x76, 0x73), "three bytes, shorter than the magic")
        sealedSays("bad_frame", honest.copyOf(HandFrames.STATEMENT_AT + 1), "102 bytes: a statement of one byte")
        sealedSays("bad_frame", honest + ByteArray(1_126 - honest.size) { 0x20 }, "1,126 bytes: over the longest frame")
        sealedSays("bad_frame", HandFrames.resigned(plain, b.sheet.signer, honest, code = 0x08), "the answer's statement under the rotation's code")
        sealedSays("bad_frame", HandFrames.resigned(plain, b.sheet.signer, honest, code = 0x0A), "under the veto's code")
        sealedSays("bad_frame", HandFrames.resigned(plain, b.sheet.signer, honest, code = 0x0C), "under a code outside the statement purposes")
        sealedSays("bad_frame", HandFrames.resigned(plain, b.sheet.signer, honest, code = 0xFF), "under a reserved code")
    }

    @Test
    fun unknownFormat_anotherMagic_readBeforeTheLength() {
        opens(b.open(plain, part), "control")
        sealedSays("unknown_format", HandFrames.withMagic(honest, byteArrayOf(0x61, 0x76, 0x73, 0x01)), "the version byte of another format")
        sealedSays("unknown_format", HandFrames.withMagic(honest, "abcd".encodeToByteArray()), "another magic")
        sealedSays("unknown_format", "abcd".encodeToByteArray(), "four bytes of another magic")
        sealedSays("unknown_format", ByteArray(50) { 0x41 }, "a short text of another magic: the magic is read first")
    }

    @Test
    fun nonCanonical_whiteSpace_aByteOutsidePrintableAscii_nesting_anExtraKey_orAnotherKeyOrder() {
        opens(b.open(plain, part), "control")
        val signer = b.sheet.signer
        sealedSays("non_canonical", HandFrames.resigned(plain, signer, honest) { it.replace("{\"v\":3,", "{\"v\": 3,") }, "a space after a colon")
        val raw = honest.copyOfRange(HandFrames.STATEMENT_AT, honest.size)
        val at = HandFrames.statementText(honest).indexOf(b.ann.userId)
        sealedSays("non_canonical", HandFrames.sign(plain, signer, 0x09, raw.copyOf().also { it[at] = 0x80.toByte() }), "a byte outside printable ASCII")
        sealedSays("non_canonical", HandFrames.sign(plain, signer, 0x09, ("{\"v\":" + "[".repeat(500) + "]".repeat(500) + "}").encodeToByteArray()), "500 nested arrays")
        sealedSays("non_canonical", HandFrames.resigned(plain, signer, honest) { it.dropLast(1) + ",\"x\":1}" }, "an extra key")
        sealedSays("non_canonical", HandFrames.resigned(plain, signer, honest) { it.replace(Regex("(\"email\":\"[^\"]*\",)(\"requestId\":\"[^\"]*\",)"), "$2$1") }, "email and requestId swapped")
    }

    @Test
    fun badStatement_aVersionTwoAnswerInsideTheVersionFourSeal_orAnotherVersionOrPurpose() {
        opens(b.open(plain, part), "control")
        val signer = b.sheet.signer
        sealedSays("bad_statement", b.v2Frame(), "an honest version-2 answer, signed by the recovery key, inside the hybrid seal")
        sealedSays("bad_statement", HandFrames.resigned(plain, signer, b.v2Frame()) { it.replace("\"v\":2,", "\"v\":3,") }, "the version-2 key set marked 3")
        sealedSays("bad_statement", HandFrames.resigned(plain, signer, honest) { it.replace("\"v\":3,", "\"v\":2,") }, "the version-3 key set marked 2")
        sealedSays("bad_statement", HandFrames.resigned(plain, signer, honest) { it.replace("\"purpose\":\"assisted-recovery\"", "\"purpose\":\"recovery-veto\"") }, "another purpose's literal")
    }

    @Test
    fun badSignature_aChangedSignatureByte() {
        opens(b.open(plain, part), "control")
        for (at in listOf(HandFrames.SIGNATURE_AT, HandFrames.SIGNATURE_AT + 31, HandFrames.STATEMENT_AT - 1)) {
            sealedSays("bad_signature", RecoverySpec.flip(honest, at), "signature byte $at flipped")
        }
    }

    /**
     * The signer must map, with the served recovery ML-KEM key's hash, to the pinned card's fingerprint over both keys. A
     * served key that is absent or does not give the pin is the same verdict: the answer opened with the device's own keys,
     * and nothing it holds is taken.
     */
    @Test
    fun signerNotPinnedKey_anotherSigner_aServedKemHashThatIsAbsentOrNotThePins_orAPinThatNamesNoKey() {
        opens(b.open(plain, part), "control")
        sealedSays("signer_not_pinned_key", b.frame(signer = b.otherSheet.signer), "signed by another sheet")
        says("signer_not_pinned_key", b.open(plain, part, servedEkSha256 = ByteArray(0)), "no served ML-KEM key")
        says("signer_not_pinned_key", b.open(plain, part, servedEkSha256 = b.otherSheet.ekSha256.copyOf()), "another sheet's ML-KEM key served beside the pin")
        says("signer_not_pinned_key", b.open(plain, part, servedEkSha256 = b.sheet.ekSha256.copyOf(31)), "a served hash of 31 bytes")
        says("signer_not_pinned_key", b.open(plain, part, pin = b.otherSheet.fp), "a pin that names another sheet")
        says("signer_not_pinned_key", b.open(plain, part, pin = b.sheet.oldFp), "a pin in the one-key form")
        says("signer_not_pinned_key", b.open(plain, part, pin = "none"), "a card that names none")
        says("signer_not_pinned_key", b.open(plain, part, pin = b.sheet.fp.uppercase()), "the pin in upper case")
    }

    @Test
    fun requestMismatch_eachRequestFieldAndTheAddress() {
        opens(b.open(plain, part), "control")
        sealedSays("request_mismatch", b.frame(instance = b.otherInstanceId), "another instance")
        sealedSays("request_mismatch", b.frame(request = b.otherRequestId), "another request id")
        sealedSays("request_mismatch", b.frame(requestKey = b.otherReq.rPub), "another request key named inside, sealed to this one")
        says("request_mismatch", b.open(plain, b.seal(b.frame(userId = b.bob.userId)), userId = b.ann.userId), "another account id, the device holding this one")
        says("request_mismatch", b.open(plain, part, typed = "someone@example.com"), "another typed address")
        says("request_mismatch", b.open(plain, part, typed = "not an address"), "a typed text that is no address")
        says("request_mismatch", b.open(plain, b.seal(b.frame(email = b.bob.emailNorm))), "an answer naming another address, on a fresh install")
    }

    @Test
    fun identityMismatch_theSeedDoesNotOpenUnderTheKeyOrGivesAnotherKey() {
        opens(b.open(plain, part), "control")
        says("identity_mismatch", b.open(plain, part, identity = b.bob.identity), "another account's identity file")
        says("identity_mismatch", b.open(plain, part, identity = IdentityCheck(b.bob.identity.encryptedIdentitySeedB64, b.ann.identity.identityPubB64)), "another account's seed")
        says("identity_mismatch", b.open(plain, part, identity = IdentityCheck(b.ann.identity.encryptedIdentitySeedB64, b.bob.identity.identityPubB64)), "another account's key")
        says("identity_mismatch", b.open(plain, part, identity = IdentityCheck("!!", "!!")), "values that are not base64url")
        sealedSays("identity_mismatch", b.frame(uvk = b.bob.uvk), "an answer that delivers another key")
    }

    /**
     * A device that holds no account id skips the userId comparison; the identity seed's AD still binds the account: an
     * answer naming another account id with this account's key is `identity_mismatch` there, and `request_mismatch` on a
     * device that holds the id.
     */
    @Test
    fun aFreshInstallSkipsTheUserIdComparison_andTheSeedsAdStillBindsTheAccount() {
        val p = b.seal(b.frame(userId = b.bob.userId))
        opens(b.open(plain, part), "control: the honest answer on a fresh install")
        val o = assertIs<AnswerOpen.Opened>(b.open(plain, part, userId = null)).opened
        assertEquals(b.ann.userId, o.userId, "the account id comes from the answer the recovery key signed")
        o.wipe()
        says("identity_mismatch", b.open(plain, p, userId = null), "another account id, fresh install: the seed does not open under its AD")
        says("request_mismatch", b.open(plain, p, userId = b.ann.userId), "the same answer on a device that holds the id")
    }

    /** Two faults at once: the earlier check in spec 04 section 7 step 4 decides. */
    @Test
    fun twoFaultsAtOnce_theEarlierCheckDecides() {
        opens(b.open(plain, part), "control")
        says("old_seal", b.open(plain, RecoverySpec.flip(part, 40), version = "3"), "version 3 and a changed byte")
        says("unopenable", b.open(plain, b.seal(b.v2Frame(signer = b.otherSheet.signer)), r = b.keys(rSec = b.otherReq.rSec)), "the wrong secret and a version-2 statement inside")
        sealedSays("bad_frame", HandFrames.resigned(plain, b.otherSheet.signer, honest, code = 0x08), "another purpose and another signer")
        sealedSays("unknown_format", ByteArray(50) { 0x41 }, "another magic and too short")
        sealedSays("non_canonical", HandFrames.resigned(plain, b.otherSheet.signer, honest) { it.replace("{\"v\":3,", "{\"v\": 3,") }, "not canonical and another signer")
        sealedSays("bad_statement", b.v2Frame(signer = b.otherSheet.signer), "a version-2 statement and another signer")
        sealedSays("signer_not_pinned_key", RecoverySpec.flip(b.frame(signer = b.otherSheet.signer), HandFrames.SIGNATURE_AT), "another signer and a changed signature")
        says("signer_not_pinned_key", b.open(plain, b.seal(b.frame(instance = b.otherInstanceId)), servedEkSha256 = b.otherSheet.ekSha256.copyOf()), "a served key not the pin's and another instance")
        sealedSays("bad_signature", RecoverySpec.flip(b.frame(instance = b.otherInstanceId), HandFrames.SIGNATURE_AT), "a changed signature and another instance")
        says("request_mismatch", b.open(plain, b.seal(b.frame(instance = b.otherInstanceId)), identity = b.bob.identity), "another instance and another identity file")
        says("request_mismatch", b.open(plain, b.seal(b.frame(userId = b.bob.userId)), userId = b.ann.userId, identity = b.bob.identity), "another account id and another identity file")
        says("request_mismatch", b.open(plain, b.seal(b.frame(uvk = b.bob.uvk)), typed = "someone@example.com"), "another typed address and another key")
    }

    @Test
    fun theControlsSignatureHolds_soEveryRefusalAboveIsTheOneChange() {
        assertTrue(HandFrames.signatureHolds(plain, honest), "the product's answer frame verifies under spec 01 section 5.1's M")
        val again = HandFrames.resigned(plain, b.sheet.signer, honest)
        assertContentEquals(honest, again, "signing the honest statement by hand gives the product's own frame (Ed25519 is deterministic)")
    }
}
