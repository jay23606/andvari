package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The account's kit-wrapped copy of the vault key (the member-recovery row; spec 01 section 2.1, spec 04 section 6.1).
 * The specification keeps it a SYMMETRIC envelope under a key derived from the kit's generated secret: there is no
 * public key for a server to substitute, so the hybrid seal does not apply to it (spec 01 section 6.8, "Not covered,
 * unchanged"). The work that moves the other recovery copies to the hybrid seal must leave this copy exactly so, and
 * the copy keeps its own binding to the account's id.
 *
 * Every wrong input is a harmless value (another account's id, another secret, a changed byte).
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryKitCopyTest {
    private val plain = createCryptoProvider()
    private val ann = "11111111-1111-4111-8111-111111111111"
    private val bob = "22222222-2222-4222-8222-222222222222"

    @Test
    fun theKitCopyIsTheSymmetricEnvelopeBoundToTheAccountsId() {
        val uvk = plain.randomBytes(32)
        val spy = CopySpy(plain)
        val made = MemberRecovery.generate(spy, ann, uvk)
        assertEquals(0, spy.h.sealTos, "no crypto_box_seal")
        assertEquals(0, spy.h.engineCalls(), "no ML-KEM: nothing is sealed to a public key")
        assertEquals(0, spy.h.x25519Calls, "no X25519")
        val wrap = MemberRecovery.wrapKey(plain, made.recoverySecret)
        assertContentEquals(uvk, Envelope.openB64(plain, wrap, made.recoveryWrappedUvk, Ad.recovery(ann)), "it is Envelope(recoveryWrapKey, UVK, recovery-uvk AD of the account)")
        assertContentEquals(uvk, MemberRecovery.openUvk(plain, made.recoverySecret, made.recoveryWrappedUvk, ann))
        assertFalse(RecoverySpec.contains(Bytes.fromB64(made.recoveryWrappedUvk), uvk), "the copy holds no plaintext key")
        made.recoverySecret.fill(0)
    }

    @Test
    fun aKitCopyNeverOpensForAnotherAccountOrWithAnotherSecret() {
        val uvk = plain.randomBytes(32)
        val anns = MemberRecovery.generate(plain, ann, uvk)
        val bobs = MemberRecovery.generate(plain, bob, plain.randomBytes(32))
        assertFailsWith<CryptoException>("ann's copy under bob's id") { MemberRecovery.openUvk(plain, anns.recoverySecret, anns.recoveryWrappedUvk, bob) }
        assertFailsWith<CryptoException>("bob's copy served for ann, with ann's secret") { MemberRecovery.openUvk(plain, anns.recoverySecret, bobs.recoveryWrappedUvk, ann) }
        assertFailsWith<CryptoException>("ann's copy with bob's secret") { MemberRecovery.openUvk(plain, bobs.recoverySecret, anns.recoveryWrappedUvk, ann) }
        // A UVK wrap under the same key but the password slot's AD is never taken as the kit's copy.
        val wrap = MemberRecovery.wrapKey(plain, anns.recoverySecret)
        val otherSlot = Envelope.sealB64(plain, wrap, uvk, Ad.uvk(ann))
        assertFailsWith<CryptoException>("the password slot's wrap in the kit's slot") { MemberRecovery.openUvk(plain, anns.recoverySecret, otherSlot, ann) }
        // Control.
        assertContentEquals(uvk, MemberRecovery.openUvk(plain, anns.recoverySecret, anns.recoveryWrappedUvk, ann))
    }

    @Test
    fun aChangedOrCutKitCopyFailsClosed() {
        val made = MemberRecovery.generate(plain, ann, plain.randomBytes(32))
        val bytes = Bytes.fromB64(made.recoveryWrappedUvk)
        for (at in listOf(bytes.size - 1, bytes.size - 17, bytes.size / 2)) {
            assertFailsWith<CryptoException>("byte $at flipped") { MemberRecovery.openUvk(plain, made.recoverySecret, Bytes.toB64(RecoverySpec.flip(bytes, at)), ann) }
        }
        assertFailsWith<CryptoException>("one byte short") { MemberRecovery.openUvk(plain, made.recoverySecret, Bytes.toB64(bytes.copyOf(bytes.size - 1)), ann) }
        assertTrue(bytes.size < RecoverySpec.OVERHEAD, "the kit copy is a symmetric envelope, far below any hybrid seal's size")
    }
}
