package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The recovery copy's sealer (spec 04 sections 1 to 3; spec 01 sections 6.7 to 6.9): every copy a client writes is the
 * hybrid seal under the purpose `recovery-copy`, binding the account's id and the copy's kind inside a statement the
 * account signs, and it goes only to the two keys whose recovery fingerprint is the one the account verified.
 *
 * Every wrong input here is a harmless value a malicious server could hand a client (another key, a changed fingerprint,
 * a key the FIPS 203 checks refuse); nothing in the product is changed to make a test fail.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryCopySealTest {
    private val plain = createCryptoProvider()
    private val sheet = Sheet(plain)
    private val other = Sheet(plain)
    private val ann = CopyAccount(plain, "ann@example.com")
    private val at = 1_794_000_000_000L
    private val seam = RecoveryCopyTestSeam

    private fun seal(
        crypto: CryptoProvider, pub: ByteArray = sheet.pub, ek: ByteArray = sheet.ek, fp: String = sheet.fp, who: CopyAccount = ann,
    ): CopySeal = seam.sealCopy(crypto, pub, ek, fp, who.userId, who.emailNorm, who.identityPub, who.signer, who.uvk, at)

    private fun blob(s: CopySeal): ByteArray = assertIs<CopySeal.Blob>(s, "the copy was sealed").blob

    @Test
    fun theProductsRecoveryKeysAreTheOnesTheSheetGivesBySpecification() {
        val kem = seam.recoveryKemOf(plain, sheet.seed)
        assertContentEquals(sheet.ek, kem.publicKey, "the recovery ML-KEM key is FIPS 203 KeyGen_internal over HKDF(seed, andvari/v2|recovery-mlkem768, 64)")
        assertContentEquals(sheet.kem.privateKey, kem.privateKey)
        assertEquals(sheet.fp, seam.recoveryFpOf(plain, sheet.pub, sheet.ek), "the fingerprint covers both keys")
        assertTrue(sheet.fp != sheet.oldFp, "the fingerprint over both keys is never the old form")
        assertTrue(seam.recoveryFpOf(plain, sheet.pub, other.ek) != sheet.fp, "another ML-KEM key gives another fingerprint")
        assertTrue(seam.recoveryFpOf(plain, other.pub, sheet.ek) != sheet.fp, "another X25519 key gives another fingerprint")
    }

    @Test
    fun aCopyIsTheHybridSealUnderItsOwnPurposeAtExactlyItsSize() {
        for (address in listOf("a@example.com", "ann@example.com", "x".repeat(64) + "@example.com")) {
            val who = CopyAccount(plain, address)
            val spy = CopySpy(plain)
            val b = blob(seal(spy, who = who))
            assertEquals(HybridSeal.ID, b[0].toInt(), "$address: id 0x02")
            assertEquals(RecoverySpec.copyBytes(address), b.size, "$address: exactly 1,544 + E bytes")
            assertTrue(b.size != RecoverySpec.oldCopyBytes(address), "$address: never the old size")
            assertEquals(1, spy.h.engineEncaps, "$address: one encapsulation")
            assertEquals(1, spy.h.aeadEncrypts, "$address: one AEAD")
            assertTrue(spy.noSealedBox(), "$address: no crypto_box_seal")
            // It opens with both halves under its own purpose, to the very statement the account signs for its id and this kind.
            val opened = HybridSeal.open(plain, HybridPurpose.RECOVERY_COPY, sheet.box.privateKey, sheet.pub, sheet.kem.privateKey, sheet.ek, b)
            assertContentEquals(who.frame(plain, sheet.fp, at), opened, "$address: the version-3 escrow statement of this account")
        }
    }

    @Test
    fun aCopyOpensUnderNoOtherPurposeAndNotWithEitherHalfAlone() {
        val b = blob(seal(plain))
        for (p in HybridPurpose.entries.filter { it != HybridPurpose.RECOVERY_COPY }) {
            assertFailsWith<HybridUnopenableException>(p.ascii) { HybridSeal.open(plain, p, sheet.box.privateKey, sheet.pub, sheet.kem.privateKey, sheet.ek, b) }
        }
        assertFailsWith<HybridUnopenableException>("the X25519 half alone") {
            HybridSeal.open(plain, HybridPurpose.RECOVERY_COPY, sheet.box.privateKey, sheet.pub, other.kem.privateKey, other.ek, b)
        }
        assertFailsWith<HybridUnopenableException>("the ML-KEM half alone") {
            HybridSeal.open(plain, HybridPurpose.RECOVERY_COPY, other.box.privateKey, other.pub, sheet.kem.privateKey, sheet.ek, b)
        }
        // Control: the right keys and the right purpose open it.
        HybridSeal.open(plain, HybridPurpose.RECOVERY_COPY, sheet.box.privateKey, sheet.pub, sheet.kem.privateKey, sheet.ek, b).fill(0)
    }

    /** A served key the verified fingerprint does not cover is never sealed to: nothing encapsulated, nothing encrypted, no fall-back. */
    @Test
    fun aCopyIsSealedOnlyToTheKeysTheVerifiedFingerprintCovers() {
        val cases = listOf(
            Triple("another X25519 key beside the right ML-KEM key", other.pub to sheet.ek, sheet.fp),
            Triple("the right X25519 key beside another ML-KEM key", sheet.pub to other.ek, sheet.fp),
            Triple("both keys of another sheet", other.pub to other.ek, sheet.fp),
            Triple("the right keys under the old form of the fingerprint", sheet.pub to sheet.ek, sheet.oldFp),
            Triple("the right keys under a fingerprint one hex digit off", sheet.pub to sheet.ek, sheet.fp.dropLast(1) + (if (sheet.fp.last() == '0') '1' else '0')),
            Triple("the right keys under the fingerprint of another sheet", sheet.pub to sheet.ek, other.fp),
        )
        for ((what, keys, fp) in cases) {
            val spy = CopySpy(plain)
            val r = seal(spy, keys.first, keys.second, fp)
            val refused = assertIs<CopySeal.Refused>(r, what)
            assertEquals(CopySealRefusal.NOT_VERIFIED, refused.kind, "$what: ${refused.refusalType}")
            assertEquals(0, spy.h.engineEncaps, "$what: no encapsulation")
            assertEquals(0, spy.h.aeadEncrypts, "$what: no AEAD")
            assertTrue(spy.noSealedBox(), "$what: no fall-back to crypto_box_seal")
            assertEquals(emptyList(), spy.h.unwiped(), "$what: nothing left unwiped")
        }
        // A fingerprint that is not 64 lowercase hex is not a verified fingerprint: refused, nothing sealed.
        for (fp in listOf(sheet.fp.take(32), sheet.fp.uppercase(), "", sheet.fp + "0")) {
            val spy = CopySpy(plain)
            assertIs<CopySeal.Refused>(seal(spy, fp = fp), "fingerprint of ${fp.length} characters")
            assertEquals(0, spy.h.engineEncaps)
            assertEquals(0, spy.h.aeadEncrypts)
            assertTrue(spy.noSealedBox())
        }
    }

    @Test
    fun aKemKeyTheFipsChecksRefuseIsNotSealedToEvenUnderItsOwnFingerprint() {
        val badCoefficient = sheet.ek.also { it[0] = 0x01; it[1] = ((it[1].toInt() and 0xf0) or 0x0d).toByte() } // 0xd01 = 3,329
        for ((what, ek) in listOf("a coefficient of 3,329" to badCoefficient, "1,183 bytes" to sheet.ek.copyOf(1_183))) {
            val spy = CopySpy(plain)
            val r = seal(spy, sheet.pub, ek, RecoverySpec.recoveryFp(plain, sheet.pub, ek))
            val refused = assertIs<CopySeal.Refused>(r, what)
            assertTrue(refused.kind == CopySealRefusal.KEM_INPUT || refused.kind == CopySealRefusal.ARGUMENT, "$what: ${refused.refusalType}")
            assertEquals(0, spy.h.engineEncaps, "$what: no engine call")
            assertEquals(0, spy.h.aeadEncrypts, "$what: no AEAD")
            assertTrue(spy.noSealedBox(), what)
        }
    }

    @Test
    fun aRecoveryKeyOfSmallOrderIsNotSealedTo() {
        val smallOrder = ByteArray(32).also { it[0] = 1 } // u = 1
        val spy = CopySpy(plain)
        val r = seal(spy, smallOrder, sheet.ek, RecoverySpec.recoveryFp(plain, smallOrder, sheet.ek))
        assertEquals(CopySealRefusal.RECIPIENT_KEY, assertIs<CopySeal.Refused>(r).kind)
        assertEquals(0, spy.h.aeadEncrypts)
        assertTrue(spy.noSealedBox())
    }

    @Test
    fun aSealLeavesNoSecretAndNoCopyOfTheStatementUnwiped() {
        val spy = CopySpy(plain)
        blob(seal(spy))
        assertEquals(emptyList(), spy.h.unwiped(), "every secret of the seal is wiped")
        assertTrue(spy.sealedPlaintexts.isNotEmpty())
        assertTrue(spy.plaintextsWiped(), "the statement handed to the AEAD (it holds the vault key in base64) is wiped")
    }

    @Test
    fun aSealedCopyHoldsNoPlaintextKeyAndTwoSealsShareNothing() {
        val a = blob(seal(plain))
        val b = blob(seal(plain))
        assertFalse(RecoverySpec.contains(a, ann.uvk), "the vault key does not appear in the copy")
        assertFalse(RecoverySpec.contains(a, Bytes.toB64(ann.uvk).encodeToByteArray()), "nor its base64 text")
        assertFalse(RecoverySpec.contains(a, ann.userId.encodeToByteArray()), "nor the account's id in the clear")
        assertFalse(a.copyOfRange(1, 33).contentEquals(b.copyOfRange(1, 33)), "each seal has its own ephemeral key")
        assertFalse(a.copyOfRange(33, 33 + 1_088).contentEquals(b.copyOfRange(33, 33 + 1_088)), "each seal has its own ML-KEM ciphertext")
    }
}
