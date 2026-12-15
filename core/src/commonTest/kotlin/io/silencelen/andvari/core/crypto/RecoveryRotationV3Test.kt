package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.trust.RotationFields
import io.silencelen.andvari.core.trust.SignedFrame
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Rotations of the recovery key in their version-3 form (spec 04 section 5; spec 01 section 5.1): the statement names the
 * outgoing ML-KEM key's hash as `fromKem` and `fromPqSig` `none`, so a verifier can recompute the fingerprint over both
 * keys from the signer. One rotation is checked in order (the parse, `fromFp`, `fromPqSig`, the signer with `fromKem`, the
 * signature, the instance); a chain links them oldest first; the served rotations, in any order, decide whether a card's
 * change of fingerprint is covered.
 *
 * Every wrong input is a harmless value made from genuine parts; nothing in the product is changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryRotationV3Test {
    private val crypto = createCryptoProvider()
    private val seam = RecoveryCopyTestSeam
    private val gaps = RecoveryGapsSeam
    private val instanceId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val otherInstanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    private val issuedAt = 1_794_000_000_000L
    private val a = Sheet(crypto)
    private val b = Sheet(crypto)
    private val c = Sheet(crypto)

    private fun kemHex(s: Sheet): String = Bytes.toHexLower(s.ekSha256)

    /** The rotation from [from] to [to], signed by [from]'s seed, through the product's sealer of rotations. */
    private fun rotation(from: Sheet, to: Sheet, instance: String = instanceId): ByteArray = seam.signRotation(crypto, from.seed, instance, from.fp, to.fp, issuedAt)

    /** The version-2 rotation of spec 01 section 5.1 (no `fromKem`), signed by [from]'s seed. */
    private fun v2Rotation(from: Sheet, to: Sheet): ByteArray = HandFrames.sign(
        crypto, from.signer, 0x08,
        "{\"v\":2,\"purpose\":\"recovery-rotation\",\"instanceId\":\"$instanceId\",\"fromFp\":\"${from.fp}\",\"toFp\":\"${to.fp}\",\"issuedAt\":$issuedAt}".encodeToByteArray(),
    )

    private fun verdict(frame: ByteArray, current: String, instance: String = instanceId): String? = gaps.verifyRotation(crypto, frame, instance, current).code

    private val ab = rotation(a, b)
    private val bc = rotation(b, c)

    /** Spec 04 section 5 and spec 01 section 5.1 write the version-3 rotation with its keys in exactly this order. */
    @Test
    fun theVersion3StatementIsTheSpecsTemplateInItsKeyOrder() {
        val expected = "{\"v\":3,\"purpose\":\"recovery-rotation\",\"instanceId\":\"$instanceId\",\"fromFp\":\"${a.fp}\",\"fromKem\":\"${kemHex(a)}\"," +
            "\"fromPqSig\":\"none\",\"toFp\":\"${b.fp}\",\"issuedAt\":$issuedAt}"
        assertEquals(expected, HandFrames.statementText(ab), "the rotation statement, key for key")
        assertEquals(0x08, ab[4].toInt(), "purpose code 0x08")
        assertContentEquals(a.signer.publicKey, ab.copyOfRange(HandFrames.SIGNER_AT, HandFrames.SIGNATURE_AT), "signed by the outgoing seed's signing key")
        assertTrue(HandFrames.signatureHolds(crypto, ab), "the signature verifies over spec 01 section 5.1's M")
        // The same fields through the product's own encoder give the same frame (the seam's rotation is the product's).
        assertContentEquals(ab, gaps.signRotationFields(crypto, a.signer, RotationFields(instanceId, a.fp, b.fp, issuedAt, kemHex(a))))
    }

    @Test
    fun anHonestVersion3RotationVerifies_control() {
        val r = gaps.verifyRotation(crypto, ab, instanceId, a.fp)
        assertNull(r.code, "an honest rotation verifies")
        assertEquals(b.fp, r.toFp, "consent moves to toFp")
        assertEquals(kemHex(a), r.fromKem, "fromKem is the outgoing ML-KEM key's hash")
        assertEquals(SignedFrame.hash(crypto, ab), r.hash, "the rotation's hash is the frame's")
    }

    @Test
    fun eachFailureHasItsVerdict() {
        assertNull(verdict(ab, a.fp), "control")
        assertEquals("fp_mismatch", verdict(ab, c.fp), "the verifier stands at another fingerprint")
        assertEquals("fp_mismatch", verdict(ab, "none"), "a card that names none: no rotation turns operator recovery on")
        assertEquals("fp_mismatch", verdict(ab, a.oldFp), "the one-key form of the outgoing fingerprint")
        assertEquals("signer_not_pinned_key", verdict(HandFrames.resigned(crypto, a.signer, ab) { it.replace(kemHex(a), kemHex(b)) }, a.fp), "fromKem names another ML-KEM key")
        assertEquals("signer_not_pinned_key", verdict(HandFrames.resigned(crypto, b.signer, ab), a.fp), "signed by another sheet")
        assertEquals("bad_signature", verdict(RecoverySpec.flip(ab, HandFrames.SIGNATURE_AT), a.fp), "a changed signature")
        assertEquals("bad_signature", verdict(RecoverySpec.flip(ab, HandFrames.STATEMENT_AT - 1), a.fp), "the signature's last byte changed")
        assertEquals("instance_mismatch", verdict(ab, a.fp, otherInstanceId), "verified for another instance")
        assertEquals("instance_mismatch", verdict(rotation(a, b, otherInstanceId), a.fp), "signed by the outgoing seed for another instance")
        assertEquals("non_canonical", verdict(HandFrames.resigned(crypto, a.signer, ab) { it.replace("\"v\":3,", "\"v\": 3,") }, a.fp), "white space")
        assertEquals("non_canonical", verdict(HandFrames.resigned(crypto, a.signer, ab) { it.replace(kemHex(a), kemHex(a).uppercase()) }, a.fp), "fromKem in upper case")
        assertEquals("bad_statement", verdict(v2Rotation(a, b), a.fp), "a version-2 rotation, which names no fromKem")
        assertEquals("bad_statement", verdict(HandFrames.resigned(crypto, a.signer, ab) { it.replace("\"v\":3,", "\"v\":2,") }, a.fp), "the version-3 key set marked 2")
        assertEquals("bad_frame", verdict(HandFrames.resigned(crypto, a.signer, ab, code = 0x09), a.fp), "under the answer's code")
        assertEquals("needs_newer_andvari", verdict(HandFrames.resigned(crypto, a.signer, ab) { it.replace("\"fromPqSig\":\"none\"", "\"fromPqSig\":\"ml-dsa-65:AAAA\"") }, a.fp), "a filled fromPqSig")
    }

    @Test
    fun twoFaultsAtOnce_theEarlierCheckDecides() {
        assertNull(verdict(ab, a.fp), "control")
        assertEquals("bad_statement", verdict(v2Rotation(b, c), a.fp), "a version-2 rotation from another key: the parse first")
        assertEquals("fp_mismatch", verdict(HandFrames.resigned(crypto, b.signer, ab), c.fp), "another fingerprint and another signer: fromFp decides which key must sign")
        assertEquals(
            "fp_mismatch",
            verdict(HandFrames.resigned(crypto, a.signer, ab) { it.replace("\"fromPqSig\":\"none\"", "\"fromPqSig\":\"ml-dsa-65:AAAA\"") }, c.fp),
            "another fingerprint and a filled fromPqSig",
        )
        assertEquals("signer_not_pinned_key", verdict(RecoverySpec.flip(HandFrames.resigned(crypto, b.signer, ab), HandFrames.SIGNATURE_AT), a.fp), "another signer and a changed signature")
        assertEquals("bad_signature", verdict(RecoverySpec.flip(ab, HandFrames.SIGNATURE_AT), a.fp, otherInstanceId), "a changed signature and another instance")
    }

    @Test
    fun aChainOfOneAndOfTwoLinksHolds_andABrokenLinkIsTheFirstFailure() {
        assertNull(gaps.verifyChain(crypto, listOf(ab), instanceId, a.fp, b.fp), "a chain of one link")
        assertNull(gaps.verifyChain(crypto, listOf(ab, bc), instanceId, a.fp, c.fp), "a chain of two links, oldest first")
        assertNull(gaps.verifyChain(crypto, emptyList(), instanceId, a.fp, a.fp), "no link: already at the fingerprint")
        assertEquals("fp_mismatch", gaps.verifyChain(crypto, emptyList(), instanceId, a.fp, b.fp), "no link to another fingerprint")
        assertEquals("fp_mismatch", gaps.verifyChain(crypto, listOf(ab), instanceId, a.fp, c.fp), "the chain ends at another fingerprint")
        assertEquals("fp_mismatch", gaps.verifyChain(crypto, listOf(bc, ab), instanceId, a.fp, c.fp), "the links out of order")
        val bcByA = HandFrames.resigned(crypto, a.signer, bc)
        assertEquals("signer_not_pinned_key", gaps.verifyChain(crypto, listOf(ab, bcByA), instanceId, a.fp, c.fp), "the second link signed by the first key")
        assertEquals("bad_signature", gaps.verifyChain(crypto, listOf(ab, RecoverySpec.flip(bc, HandFrames.SIGNATURE_AT), byteArrayOf(1, 2, 3)), instanceId, a.fp, c.fp), "the first failing link decides; nothing after it is read")
        assertEquals("bad_statement", gaps.verifyChain(crypto, listOf(ab, v2Rotation(b, c)), instanceId, a.fp, c.fp), "a version-2 second link")
        assertEquals("instance_mismatch", gaps.verifyChain(crypto, listOf(ab, rotation(b, c, otherInstanceId)), instanceId, a.fp, c.fp), "a second link for another instance")
        assertEquals("bad_statement", gaps.verifyChain(crypto, listOf(v2Rotation(a, b)), instanceId, a.fp, b.fp), "a one-link chain of the old form")
    }

    @Test
    fun followsTakesTheServedRotationsInAnyOrder_andOnlyVerifiedOnes() {
        assertTrue(gaps.follows(crypto, listOf(bc, ab), instanceId, a.fp, c.fp), "two links served newest first")
        assertTrue(gaps.follows(crypto, listOf(byteArrayOf(1, 2, 3), ab, bc), instanceId, a.fp, c.fp), "a frame that does not parse is passed over")
        assertTrue(gaps.follows(crypto, emptyList(), instanceId, a.fp, a.fp), "the same fingerprint")
        assertFalse(gaps.follows(crypto, listOf(ab), instanceId, a.fp, c.fp), "a link is missing")
        assertFalse(gaps.follows(crypto, listOf(ab, HandFrames.resigned(crypto, a.signer, bc)), instanceId, a.fp, c.fp), "the second link is not signed by its fromFp's key")
        assertFalse(gaps.follows(crypto, listOf(ab, bc), instanceId, c.fp, a.fp), "no way back")
        assertFalse(gaps.follows(crypto, listOf(ab), otherInstanceId, a.fp, b.fp), "rotations of this instance for another")
        assertFalse(gaps.follows(crypto, listOf(v2Rotation(a, b)), instanceId, a.fp, b.fp), "a version-2 rotation covers nothing")
        val chain = assertNotNull(gaps.chainOf(crypto, listOf(bc, byteArrayOf(9), ab), instanceId, a.fp, c.fp), "the chain a re-seal carries")
        assertEquals(2, chain.size)
        assertContentEquals(ab, chain[0], "oldest first")
        assertContentEquals(bc, chain[1])
        assertNull(gaps.verifyChain(crypto, chain, instanceId, a.fp, c.fp), "and the chain verifies")
    }

    /** The first-consent walk: a change of the card's fingerprint is covered only by verified rotations that link the two values. */
    @Test
    fun aVersion3RotationCoversACardsChangeOfFingerprint() {
        val cards = listOf<String?>(a.fp, b.fp, c.fp)
        assertEquals(emptyList(), gaps.unsignedChanges(crypto, instanceId, cards, listOf(ab, bc)), "both changes covered")
        assertEquals(listOf(Triple(2L, b.fp, c.fp)), gaps.unsignedChanges(crypto, instanceId, cards, listOf(ab)), "the second change uncovered")
        assertEquals(listOf(Triple(1L, a.fp, b.fp), Triple(2L, b.fp, c.fp)), gaps.unsignedChanges(crypto, instanceId, cards, emptyList()), "no rotation")
        assertEquals(emptyList(), gaps.unsignedChanges(crypto, instanceId, listOf(a.fp, c.fp), listOf(bc, ab)), "two rotations between two cards")
        assertEquals(listOf(Triple(1L, a.fp, b.fp)), gaps.unsignedChanges(crypto, instanceId, listOf(a.fp, b.fp), listOf(v2Rotation(a, b))), "a version-2 rotation covers nothing")
        assertEquals(listOf(Triple(1L, a.fp, b.fp)), gaps.unsignedChanges(crypto, instanceId, listOf(a.fp, b.fp), listOf(HandFrames.resigned(crypto, b.signer, ab))), "a rotation not signed by the outgoing key covers nothing")
        assertEquals(listOf(Triple(1L, a.fp, b.fp)), gaps.unsignedChanges(crypto, instanceId, listOf(a.fp, b.fp), listOf(rotation(a, b, otherInstanceId))), "a rotation for another instance covers nothing")
        assertEquals(
            listOf(Triple(1L, a.fp, null), Triple(2L, null, b.fp)),
            gaps.unsignedChanges(crypto, instanceId, listOf(a.fp, null, b.fp), listOf(ab)),
            "a change from or to none cannot be covered",
        )
    }
}
