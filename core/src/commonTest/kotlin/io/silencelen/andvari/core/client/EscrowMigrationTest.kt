package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.EscrowAnchorRig
import io.silencelen.andvari.core.crypto.EscrowFormat
import io.silencelen.andvari.core.crypto.EscrowOpenException
import io.silencelen.andvari.core.crypto.EscrowVerdict
import io.silencelen.andvari.core.crypto.IdentityCheck
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.Keys
import io.silencelen.andvari.core.crypto.RecoveryKeys
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.AccountKeys
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The recovery copy's round trip and the recovered-member backstop (§2.4). A member's copy (the hybrid seal to
 * both recovery keys, spec 04 section 3) recovers the SAME UVK and identity, end to end through a temp-password
 * re-wrap and an unlock, exactly the way the recovery CLI and the member's next sign-in consume it. The older
 * one-key re-seal (the v1 → v2 migration path) is refused.
 */
class EscrowMigrationTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)
    private val password = "correct horse battery staple"

    private class Member(val userId: String, val keys: AccountKeys, val account: Account)

    /** An enrolled member (a waived invite: the older line seals no recovery copy). */
    private fun legacyMember(): Member {
        val r = Account.enroll("inv", "m@x.com", "m", password, kdf, null, null, "dev", crypto)
        val keys = AccountKeys(r.request.kdfSalt, r.request.kdfParams, r.request.wrappedUvk, r.request.encryptedIdentitySeed, r.request.identityPub, "")
        return Member(r.request.userId, keys, r.account)
    }

    /** A recovery key from one seed: the X25519 pair and the ML-KEM pair (spec 04 section 1), and its fingerprint. */
    private class Org(val box: io.silencelen.andvari.core.crypto.KeyPairBytes, val kem: io.silencelen.andvari.core.crypto.KeyPairBytes, val fp: String)
    private fun org(): Org {
        val seed = crypto.randomBytes(32)
        val box = crypto.boxKeypairFromSeed(seed)
        val kem = RecoveryKeys.kemFromSeed(crypto, seed)
        return Org(box, kem, Escrow.recoveryFingerprint(crypto, box.publicKey, kem.publicKey))
    }

    /** [m]'s recovery copy as the client seals it (the version-3 statement, signed with the member's joint key). */
    private fun copyOf(m: Member, org: Org): ByteArray {
        val seed = seedOf(m)
        try {
            val uvk = m.account.uvkCopyForPlatformWrap()
            return Escrow.sealUvkV3(crypto, org.box.publicKey, org.kem.publicKey, org.fp, m.userId, "m@x.com",
                crypto.boxKeypairFromSeed(seed).publicKey, crypto.signKeypairFromSeed(seed), uvk, 1_791_590_400_000L)
        } finally {
            seed.fill(0)
        }
    }

    // The member's own account ID (F3) as the anchor, and its identity file with its stored genesis beside it.
    private fun seedOf(m: Member) = EscrowAnchorRig.seedOf(crypto, m.account.uvkCopyForPlatformWrap(), m.userId, m.keys.encryptedIdentitySeed)
    private fun anchorOf(m: Member) = seedOf(m).let { s -> EscrowAnchorRig.accountF3(crypto, s).take(32).also { s.fill(0) } }
    private fun idCheck(m: Member) = seedOf(m).let { s -> EscrowAnchorRig.check(crypto, s, m.userId, m.keys.encryptedIdentitySeed).also { s.fill(0) } }

    /** What `recovery-cli recover` does after a successful open, then the member's sign-in with the temp password. */
    private fun recoverAndUnlock(m: Member, uvk: ByteArray, selfIdentityPub: ByteArray?): Account {
        val tempPassword = "temp password for the drill"
        val salt = crypto.randomBytes(KdfParams.SALT_BYTES)
        val mk = Keys.masterKey(crypto, tempPassword, salt, kdf)
        val wrapped = Envelope.sealB64(crypto, Keys.wrapKey(crypto, mk), uvk, Ad.uvk(m.userId))
        val recoveredKeys = m.keys.copy(kdfSalt = Bytes.toB64(salt), kdfParams = kdf, wrappedUvk = wrapped)
        return Account.unlock(m.userId, tempPassword, recoveredKeys, crypto, selfIdentityPub)
    }

    @Test
    fun aRecoveryCopyRecoversTheSameAccount_endToEnd() {
        val org = org()
        val m = legacyMember()
        val realUvk = m.account.uvkCopyForPlatformWrap()

        val opened = Escrow.open(crypto, org.box, org.kem, copyOf(m, org), m.userId, anchorOf(m), idCheck(m))
        assertEquals(EscrowFormat.V3, opened.format)
        assertContentEquals(realUvk, opened.uvk, "the copy recovers the SAME UVK")
        assertContentEquals(m.account.identityPub, opened.identityKey, "…bound to the SAME identity")

        // The recovered account unlocks under a temp password and derives the same identity; the
        // member's own device (holding the pin) accepts it.
        val recovered = recoverAndUnlock(m, opened.uvk, selfIdentityPub = m.account.identityPub)
        assertContentEquals(m.account.identityPub, recovered.identityPub)
        assertContentEquals(m.account.signPub, recovered.signPub)
    }

    @Test
    fun migrationSeal_isRefusedOnTheOldLine() {
        val org = org()
        val swapped = org()
        val m = legacyMember()
        // The older one-key re-seal is gone: refused before any key is touched, for the confirmed key and for a swapped one.
        assertFailsWith<RequiredInviteOldLineException> { m.account.resealEscrowFor(Bytes.toB64(org.box.publicKey), org.fp) }
        assertFailsWith<RequiredInviteOldLineException> { m.account.resealEscrowFor(Bytes.toB64(swapped.box.publicKey), org.fp) }
    }

    @Test
    fun aCopy_ofOneMember_cannotRecoverAnother() {
        val org = org()
        val a = legacyMember()
        val x = legacyMember()
        val aBlob = copyOf(a, org)
        // The admin asks for X (with X's anchor and identity file); the server serves A's genuine blob.
        val e = assertFailsWith<EscrowOpenException> { Escrow.open(crypto, org.box, org.kem, aBlob, x.userId, anchorOf(x), idCheck(x)) }
        assertEquals(EscrowVerdict.USER_MISMATCH, e.verdict)
    }

    @Test
    fun backstop_aDeviceThatKnewTheRealIdentityRefusesAForgedRecovery() {
        val m = legacyMember()
        // A forged recovery (A-3, unanchored): the server mints UVK' and a self-consistent seed' / identity'.
        val forgedUvk = crypto.randomBytes(32)
        val forgedSeed = crypto.randomBytes(32)
        val forgedPub = crypto.boxKeypairFromSeed(forgedSeed).publicKey
        val forged = Member(
            m.userId,
            m.keys.copy(
                encryptedIdentitySeed = Envelope.sealB64(crypto, forgedUvk, forgedSeed, Ad.idkey(m.userId)),
                identityPub = Bytes.toB64(forgedPub),
            ),
            m.account,
        )
        // A device with no record (a brand-new device) cannot tell: that is the documented Q2 residual.
        recoverAndUnlock(forged, forgedUvk, selfIdentityPub = null)
        // The member's existing device holds the real identity and hard-fails with the spec 01 §5 copy.
        val e = assertFailsWith<CryptoException> { recoverAndUnlock(forged, forgedUvk, selfIdentityPub = m.account.identityPub) }
        assertEquals(Account.IDENTITY_MISMATCH_MESSAGE, e.message)
        // And the genuine account still unlocks on that device.
        Account.unlock(m.userId, password, m.keys, crypto, selfIdentityPub = m.account.identityPub)
    }

    @Test
    fun selfIdentityPin_decodesOnlyA32ByteRecord() {
        assertEquals(null, SelfIdentityPin.decode(null))
        assertEquals(null, SelfIdentityPin.decode("not base64 !!"))
        assertEquals(null, SelfIdentityPin.decode(Bytes.toB64(ByteArray(31))))
        val m = legacyMember()
        assertContentEquals(m.account.identityPub, SelfIdentityPin.decode(SelfIdentityPin.encode(m.account)))
    }
}
