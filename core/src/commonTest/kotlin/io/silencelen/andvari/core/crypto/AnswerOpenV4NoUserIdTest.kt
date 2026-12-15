package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.trust.AnswerToken
import io.silencelen.andvari.core.trust.AssistedRecovery
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.OpenedAssistedRecovery
import io.silencelen.andvari.core.trust.RecoveryVerdict
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The version-4 answer opened by a device that holds no account id (a fresh install: `userId` null; spec 04 §7 step 4
 * item 4 compares `userId` only when given). The answer's own account id is then the one the recovery key signed, and
 * the identity seed's AD still binds the account: an answer that names another account id with this account's key is
 * `identity_mismatch` there, and `request_mismatch` on a device that holds this account's id. Every other request field
 * and the typed address are still compared. A held id that is empty or no uuid is a verdict, never a throw.
 *
 * Every answer is honest (signed by the pinned recovery key, sealed to both request keys) but for the one change named.
 */
class AnswerOpenV4NoUserIdTest {
    private val crypto = createCryptoProvider()
    private val instanceId = "12345678-1234-4234-8234-123456789abc"
    private val otherInstanceId = "87654321-4321-4321-8321-cba987654321"
    private val requestId = Bytes.toB64(crypto.randomBytes(16))
    private val request = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
    private val requestKem = RecoveryKeys.kemFromSeed(crypto, crypto.randomBytes(32))

    /** The recovery key the pinned card names: its seed's X25519 and ML-KEM keys, and its signing key. */
    private val recoverySeed = crypto.randomBytes(32)
    private val recoveryEk = RecoveryKeys.kemFromSeed(crypto, recoverySeed).publicKey
    private val recoveryFp = Escrow.recoveryFingerprint(crypto, crypto.boxKeypairFromSeed(recoverySeed).publicKey, recoveryEk)
    private val recoverySigner = crypto.signKeypairFromSeed(recoverySeed)

    private val annId = "11111111-1111-4111-8111-111111111111"
    private val bobId = "22222222-2222-4222-8222-222222222222"
    private val email = "ann@family.example"
    private val idSeed = crypto.randomBytes(32)
    private val uvk = crypto.randomBytes(32)
    private val commit = crypto.randomBytes(32)

    /** Ann's identity file and stored genesis, as the server serves them. */
    private val check = EscrowAnchorRig.check(crypto, idSeed, annId, Envelope.sealB64(crypto, uvk, idSeed, Ad.idkey(annId)))

    private fun sealed(userId: String = annId, instance: String = instanceId, key: ByteArray = uvk): ByteArray {
        val fields = AssistedRecoveryFields(instance, userId, requestId, Bytes.toB64(request.publicKey), key.copyOf(), 1_800_000_000_000L, email = email, commit = commit.copyOf())
        return AssistedRecovery.seal(crypto, request.publicKey, requestKem.publicKey, AssistedRecovery.sign(crypto, recoverySigner, fields))
    }

    private fun open(part: ByteArray, userId: String?, typed: String = email): Checked<OpenedAssistedRecovery, RecoveryVerdict> =
        AssistedRecovery.openV4(
            crypto, request.publicKey, request.privateKey.copyOf(), requestKem.publicKey, requestKem.privateKey.copyOf(), AnswerToken.VERSION, part,
            recoveryFp, crypto.sha256(recoveryEk), instanceId, requestId, typed, check, userId,
        )

    private fun opens(r: Checked<OpenedAssistedRecovery, RecoveryVerdict>, what: String) {
        val o = assertIs<Checked.Ok<OpenedAssistedRecovery>>(r, what).value
        assertEquals(annId, o.userId, "$what: the account id the recovery key signed")
        assertContentEquals(uvk, o.uvk, "$what: the account's vault key")
        assertEquals(email, o.email, "$what: the address the answer names")
        assertEquals(Bytes.toB64(commit), o.commitB64, "$what: the commit value")
        o.wipe()
    }

    private fun says(verdict: RecoveryVerdict, r: Checked<OpenedAssistedRecovery, RecoveryVerdict>, what: String) {
        assertEquals(verdict, assertIs<Checked.Refused<RecoveryVerdict>>(r, what).verdict, what)
    }

    @Test
    fun anHonestAnswerOpens_onAFreshInstall_andOnADeviceThatHoldsTheId() {
        val part = sealed()
        opens(open(part, null), "a fresh install (no account id)")
        opens(open(part, annId), "a device that holds the account id")
    }

    @Test
    fun anotherAccountIdWithThisAccountsKey_isIdentityMismatchOnAFreshInstall_andRequestMismatchWhereTheIdIsHeld() {
        val part = sealed(userId = bobId)
        says(RecoveryVerdict.IDENTITY_MISMATCH, open(part, null), "fresh install: the seed does not open under the other id's AD")
        says(RecoveryVerdict.REQUEST_MISMATCH, open(part, annId), "the device holds this account's id")
    }

    @Test
    fun aFreshInstallStillComparesTheOtherRequestFields_andTheTypedAddress() {
        says(RecoveryVerdict.REQUEST_MISMATCH, open(sealed(instance = otherInstanceId), null), "another instance")
        says(RecoveryVerdict.REQUEST_MISMATCH, open(sealed(), null, typed = "someone@example.com"), "another typed address")
        says(RecoveryVerdict.IDENTITY_MISMATCH, open(sealed(key = crypto.randomBytes(32)), null), "another key")
    }

    @Test
    fun aHeldIdThatIsEmptyOrNoUuid_isAVerdict_neverAThrow() {
        val part = sealed()
        for ((what, held) in listOf("an empty held account id" to "", "a held account id that is no uuid" to "not-a-uuid")) {
            assertIs<Checked.Refused<RecoveryVerdict>>(open(part, held), what)
        }
    }
}
