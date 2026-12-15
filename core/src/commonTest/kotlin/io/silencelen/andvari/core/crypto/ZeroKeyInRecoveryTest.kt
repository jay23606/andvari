package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.trust.AnswerToken
import io.silencelen.andvari.core.trust.AssistedRecovery
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import io.silencelen.andvari.core.trust.RecoveryVerdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A key taken out of a signed and sealed structure is checked before it is used: a recovery copy, or an answer signed by
 * the recovery key, that holds an all-zero account key holds no account's key. It is refused where it is taken out, by the
 * verdict the specification gives a copy or an answer whose key does not open the account's identity (spec 04 §4 step 6:
 * `identity_check_failed`; §7 step 4: `identity_mismatch`), and nothing is opened under it.
 */
class ZeroKeyInRecoveryTest {
    private val crypto = createCryptoProvider()
    private val org = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
    private val orgKem = RecoveryKeys.kemFromSeed(crypto, crypto.randomBytes(32))
    private val orgFp = Escrow.recoveryFingerprint(crypto, org.publicKey, orgKem.publicKey)
    private val userId = "11111111-1111-4111-8111-111111111111"
    private val email = "ann@family.example"
    private val idSeed = crypto.randomBytes(32)
    private val identityPub = crypto.boxKeypairFromSeed(idSeed).publicKey
    private val uvk = crypto.randomBytes(32)
    /** The account's identity file with its stored genesis beside it, as the server serves them. */
    private val check = EscrowAnchorRig.check(crypto, idSeed, userId, Envelope.sealB64(crypto, uvk, idSeed, Ad.idkey(userId)))

    /** [block], with every refusal of the key floor heard (and still passed on): nothing may be attempted under the key. */
    private fun <T> floorSilent(block: () -> T): T {
        val heard = ArrayList<String>()
        val before = KeyFloor.onRefusal
        KeyFloor.onRefusal = { heard += it; before?.invoke(it) }
        try {
            return block().also { assertEquals(emptyList<String>(), heard, "nothing is opened under an all-zero key") }
        } finally {
            KeyFloor.onRefusal = before
        }
    }

    /**
     * The hostile holder of the recovery key: an answer it signed and sealed to the request, whatever key [fields] hold.
     * Sealing a frame that holds an all-zero key is what the zero-key tripwire counts at the provider, and this function
     * is the one place it lists as expected for this class. Everything the device does with the answer happens outside
     * it, so a line from the code under test still fails the run.
     */
    private fun sealedByTheRecoveryKey(rPub: ByteArray, rKem: ByteArray, signer: KeyPairBytes, fields: AssistedRecoveryFields): ByteArray =
        AssistedRecovery.seal(crypto, rPub, rKem, AssistedRecovery.sign(crypto, signer, fields))

    @Test
    fun aCopyHoldingAnAllZeroKey_isIdentityCheckFailed_fromEveryOpener() {
        for (v3 in listOf(true, false)) {
            // Signed by the account, sealed to both recovery keys: everything about it is right except the key it holds.
            val frame = SignedStatement.build(
                crypto, crypto.signKeypairFromSeed(idSeed),
                Statement.EscrowUvk(userId, identityPub, orgFp, 1_791_590_400_000L, ByteArray(32), if (v3) email else null),
            )
            // In the form a copy is written in: the hybrid seal, purpose recovery-copy, its id byte first.
            val sealed = HybridSeal.seal(crypto, HybridPurpose.RECOVERY_COPY, org.publicKey, orgKem.publicKey, crypto.sha256(orgKem.publicKey), frame)
            floorSilent {
                assertEquals(EscrowVerdict.IDENTITY_CHECK_FAILED, assertFailsWith<EscrowOpenException> { Escrow.open(crypto, org, orgKem, sealed, userId, null, check, Escrow.UNANCHORED_ACK) }.verdict)
                assertEquals(EscrowVerdict.IDENTITY_CHECK_FAILED, assertFailsWith<EscrowOpenException> { Escrow.openForFleet(crypto, org, orgKem, sealed, userId, check) }.verdict)
                assertEquals(
                    EscrowVerdict.IDENTITY_CHECK_FAILED,
                    assertFailsWith<EscrowOpenException> { Escrow.openForAssist(crypto, org, orgKem, sealed, userId, email, EscrowAnchorRig.accountF3(crypto, idSeed), check) }.verdict,
                )
            }
        }
    }

    @Test
    fun anAnswerHoldingAnAllZeroKey_isIdentityMismatch() {
        val instanceId = "12345678-1234-4234-8234-123456789abc"
        val requestId = Bytes.toB64(crypto.randomBytes(16))
        val request = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val requestKem = RecoveryKeys.kemFromSeed(crypto, crypto.randomBytes(32))
        // The recovery key that signs: its seed's X25519 key and ML-KEM key are the ones the pinned card names.
        val recoverySeed = crypto.randomBytes(32)
        val recoveryEk = RecoveryKeys.kemFromSeed(crypto, recoverySeed).publicKey
        val recoveryFp = Escrow.recoveryFingerprint(crypto, crypto.boxKeypairFromSeed(recoverySeed).publicKey, recoveryEk)
        val recoverySigner = crypto.signKeypairFromSeed(recoverySeed)
        val fields = AssistedRecoveryFields(instanceId, userId, requestId, Bytes.toB64(request.publicKey), ByteArray(32), 1_800_000_000_000L, email = email, commit = crypto.randomBytes(32))
        val sealed = sealedByTheRecoveryKey(request.publicKey, requestKem.publicKey, recoverySigner, fields)
        assertEquals(
            RecoveryVerdict.IDENTITY_MISMATCH,
            floorSilent {
                AssistedRecovery.openV4(
                    crypto, request.publicKey, request.privateKey, requestKem.publicKey, requestKem.privateKey, AnswerToken.VERSION, sealed,
                    recoveryFp, crypto.sha256(recoveryEk), instanceId, requestId, email, check, null,
                ).verdictOrNull()
            },
        )
    }
}
