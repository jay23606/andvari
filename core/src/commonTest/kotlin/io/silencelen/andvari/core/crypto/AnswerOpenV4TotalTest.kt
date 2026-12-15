package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The device's opener of a version-4 answer is total (spec 04 section 7 step 4; spec 01 section 6.8): whatever the sealed
 * part holds, and whatever the server serves beside it, it answers with one named verdict and never throws. Every prefix
 * of a valid sealed part, single-bit changes over a spread of positions, every short prefix of a valid frame sealed
 * honestly, and served values of the wrong length or form all come back as a verdict.
 *
 * An exception from the product reaches the test (the seam catches nothing) and fails it.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class AnswerOpenV4TotalTest {
    private val plain = createCryptoProvider()
    private val b = AnswerBench(plain)
    private val honest = b.frame()
    private val part = b.seal(honest)

    @Test
    fun everyPrefixOfAValidSealedPartIsAVerdict() {
        val whole = b.open(plain, part)
        assertIs<AnswerOpen.Opened>(whole, "control: the whole part opens").opened.wipe()
        for (n in 0 until part.size) {
            val r = assertIs<AnswerOpen.Refused>(b.open(plain, part.copyOf(n)), "a prefix of $n bytes")
            assertEquals("unopenable", r.code, "a prefix of $n bytes")
        }
    }

    @Test
    fun aSingleBitChangedAtASpreadOfPositionsIsAVerdict() {
        assertIs<AnswerOpen.Opened>(b.open(plain, part), "control").opened.wipe()
        val edges = listOf(0, 1, 31, 32, 33, 32 + 1_087, 32 + 1_088, part.size - 17, part.size - 16, part.size - 1)
        val positions = (edges + (0 until part.size step 13)).distinct().sorted()
        for (at in positions) {
            val bit = at % 8
            val r = assertIs<AnswerOpen.Refused>(b.open(plain, RecoverySpec.flip(part, at, bit)), "bit $bit of byte $at")
            assertEquals("unopenable", r.code, "bit $bit of byte $at")
        }
    }

    /** The parse inside the seal is total too: every short prefix of the honest frame, sealed honestly, is a verdict. */
    @Test
    fun aPrefixOfTheFrameSealedHonestlyIsAVerdict() {
        assertIs<AnswerOpen.Opened>(b.open(plain, b.seal(honest)), "control").opened.wipe()
        val lengths = ((0..HandFrames.STATEMENT_AT + 4) + (HandFrames.STATEMENT_AT + 5 until honest.size step 29)).distinct()
        for (n in lengths) {
            assertIs<AnswerOpen.Refused>(b.open(plain, b.seal(honest.copyOf(n))), "the frame cut to $n bytes")
        }
        // Eight bytes of each frame region changed, one at a time, then sealed honestly: refused, never thrown.
        for (at in listOf(0, 3, 4, 5, 36, 37, 100, 101, 102, honest.size - 2, honest.size - 1)) {
            assertIs<AnswerOpen.Refused>(b.open(plain, b.seal(RecoverySpec.flip(honest, at, 7))), "frame byte $at changed")
        }
    }

    /** What the server serves beside the answer, and what the device kept, of the wrong length or form: a verdict each. */
    @Test
    fun badServedOrKeptValuesAreAVerdict() {
        assertIs<AnswerOpen.Opened>(b.open(plain, part), "control").opened.wipe()
        val ek = b.req.rKem
        // A coefficient of 3,329 in the first place of the ML-KEM key: a key the FIPS 203 checks refuse.
        val coefficientOverQ = ek.copyOf().also { it[0] = 0x01; it[1] = ((it[1].toInt() and 0xf0) or 0x0d).toByte() }
        val cases: List<Pair<String, () -> AnswerOpen>> = listOf(
            "an X25519 request key of 31 bytes" to { b.open(plain, part, r = b.keys(rPub = b.req.rPub.copyOf(31))) },
            "an X25519 request key of 33 bytes" to { b.open(plain, part, r = b.keys(rPub = b.req.rPub + byteArrayOf(1))) },
            "an empty X25519 request key" to { b.open(plain, part, r = b.keys(rPub = ByteArray(0))) },
            "an X25519 secret of 31 bytes" to { b.open(plain, part, r = b.keys(rSec = b.req.rSec.copyOf(31))) },
            "an empty X25519 secret" to { b.open(plain, part, r = b.keys(rSec = ByteArray(0))) },
            "an ML-KEM request key of 1,183 bytes" to { b.open(plain, part, r = b.keys(rKem = ek.copyOf(1_183))) },
            "an ML-KEM request key of 1,185 bytes" to { b.open(plain, part, r = b.keys(rKem = ek + byteArrayOf(1))) },
            "an ML-KEM request key the FIPS 203 checks refuse" to { b.open(plain, part, r = b.keys(rKem = coefficientOverQ)) },
            "an empty ML-KEM request key" to { b.open(plain, part, r = b.keys(rKem = ByteArray(0))) },
            "an ML-KEM secret of 100 bytes" to { b.open(plain, part, r = b.keys(rKemSecret = b.req.rKemSecret.copyOf(100))) },
            "an empty ML-KEM secret" to { b.open(plain, part, r = b.keys(rKemSecret = ByteArray(0))) },
            "an empty served ML-KEM hash" to { b.open(plain, part, servedEkSha256 = ByteArray(0)) },
            "a served ML-KEM hash of 33 bytes" to { b.open(plain, part, servedEkSha256 = b.sheet.ekSha256 + byteArrayOf(1)) },
            "an empty pin" to { b.open(plain, part, pin = "") },
            "a pin of 63 hex" to { b.open(plain, part, pin = b.sheet.fp.drop(1)) },
            "a pin that is not text of the grammar" to { b.open(plain, part, pin = "\u0000".repeat(64)) },
            "an empty instance id" to { b.open(plain, part, instance = "") },
            "an empty request id" to { b.open(plain, part, request = "") },
            "an empty typed address" to { b.open(plain, part, typed = "") },
            "a typed address with a control character" to { b.open(plain, part, typed = "ann\u0000@example.com") },
            "an empty identity file" to { b.open(plain, part, identity = IdentityCheck("", "", null)) },
            "an identity file that is not base64url" to { b.open(plain, part, identity = IdentityCheck("%%%", "\$\$\$", "&&&")) },
            "an identity key of 31 bytes" to { b.open(plain, part, identity = IdentityCheck(b.ann.identity.encryptedIdentitySeedB64, Bytes.toB64(ByteArray(31) { 9 }))) },
            "an identity seed of one byte" to { b.open(plain, part, identity = IdentityCheck("AA", b.ann.identity.identityPubB64)) },
            "an empty token version" to { b.open(plain, part, version = "") },
            "a token version with a control character" to { b.open(plain, part, version = "4\u0000") },
            "an empty held account id" to { b.open(plain, part, userId = "") },
            "a held account id that is no uuid" to { b.open(plain, part, userId = "not-a-uuid") },
            "an empty sealed part" to { b.open(plain, ByteArray(0)) },
        )
        for ((what, call) in cases) assertIs<AnswerOpen.Refused>(call(), what)
    }
}
