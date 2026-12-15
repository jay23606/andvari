package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.core.crypto.SignedStatement
import io.silencelen.andvari.core.crypto.Statement
import io.silencelen.andvari.core.model.AdminEscrowDownload
import io.silencelen.andvari.core.trust.AccountGenesis
import io.silencelen.andvari.core.trust.GenesisFields
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A recovery copy sealed with the hybrid seal (0x02, purpose recovery-copy, to both keys of the sheet) whose statement is
 * the version-2 form, which names no address (spec 04 §4 steps 3, 7 and 8; spec 01 §5.1). `assist` and the fleet
 * `verify` refuse it as `no_address`, with the specification's sentence, and say so before any typed address is
 * compared: another typed address is still `no_address`, never `email_mismatch`. Nothing is produced.
 *
 * Each copy is a genuine copy of the account: signed by its identity key, sealed to the sheet's two keys, with the
 * account's identity file and stored genesis; only the statement's form differs from the control.
 */
class AssistV2StatementCopyTest {
    private val r = AssistRun()
    private val crypto = r.crypto

    /** One account; [copy] seals its statement, with the address ([email]) or without it (null: version 2). */
    private inner class Account(val email: String) {
        private val seed = crypto.randomBytes(32)
        val userId: String = Bytes.uuidV4FromBytes(crypto.randomBytes(16))
        private val uvk = crypto.randomBytes(32)
        private val identityPub = crypto.boxKeypairFromSeed(seed).publicKey
        private val accountEk = AccountKem.fromIdentitySeed(crypto, seed).publicKey
        val identityFp: String = Bytes.toHexLower(IdentityF3.ofEmptyPlace(crypto, identityPub, accountEk))
        private val genesis = Bytes.toB64(
            AccountGenesis.sign(
                crypto, crypto.signKeypairFromSeed(seed),
                GenesisFields(userId, Bytes.toB64(identityPub), AccountGenesis.kemKeyOf(crypto, accountEk), Bytes.uuidV4FromBytes(crypto.randomBytes(16)), Bytes.uuidV4FromBytes(crypto.randomBytes(16)), 1_791_590_400_000L),
            ),
        )
        private val encryptedSeed = Envelope.sealB64(crypto, uvk, seed, Ad.idkey(userId))

        fun copy(statementEmail: String?): ByteArray {
            val frame = SignedStatement.build(
                crypto, crypto.signKeypairFromSeed(seed),
                Statement.EscrowUvk(userId, identityPub, r.sheet.fp, 1_791_590_400_000L, uvk.copyOf(), statementEmail),
            )
            return HybridSeal.seal(crypto, HybridPurpose.RECOVERY_COPY, r.sheet.box.publicKey, r.sheet.kem.publicKey, crypto.sha256(r.sheet.kem.publicKey), frame)
        }

        fun download(copy: ByteArray) = AdminEscrowDownload(userId, Bytes.toB64(copy), encryptedSeed, Bytes.toB64(identityPub), genesis = genesis)
        fun row(copy: ByteArray) = EscrowDumpRow(userId, Bytes.toB64(copy), r.sheet.fp, 1L, encryptedIdentitySeed = encryptedSeed, identityPub = Bytes.toB64(identityPub), genesis = genesis)
    }

    private val ann = Account("ann@family.example")
    private val v3Copy = ann.copy(ann.email)
    private val v2Copy = ann.copy(null)

    private fun assist(copy: ByteArray, typedEmail: String = ann.email): AssistRun.Seen {
        r.download = ann.download(copy)
        return r.run(r.args("--email" to typedEmail, "--user" to ann.userId, "--identity-fp" to ann.identityFp.take(32)), typed = listOf("RECOVER ${ann.userId.take(8)}"))
    }

    @Test
    fun theVersion3CopyIsAnswered_andPassesTheFleetVerify_control() {
        assertEquals(HybridSeal.ID.toByte(), v2Copy[0], "control: the version-2 statement is inside the hybrid seal")
        assertEquals(HybridSeal.ID.toByte(), v3Copy[0])
        val seen = assist(v3Copy)
        assertEquals(0, seen.status, seen.toString())
        assertTrue(seen.out.lines().last { it.isNotEmpty() }.startsWith("andvari-answer:4:"), seen.toString())
        val result = EscrowVerify.verify(crypto, r.seed, listOf(ann.row(v3Copy))).single()
        assertTrue(result.pass, result.detail)
    }

    @Test
    fun assistRefusesAVersion2StatementCopyAsNoAddress_withItsSentence_whateverAddressIsTyped() {
        for ((what, typed) in listOf("the account's own address" to ann.email, "another address" to "someone@example.com")) {
            val seen = assist(v2Copy, typed)
            assertEquals(1, seen.status, "$what: $seen")
            assertTrue("REFUSED (no_address): ${RecoverCommand.NO_ADDRESS_SENTENCE}" in seen.err, "$what: no_address and its sentence: $seen")
            assertFalse("email_mismatch" in seen.err, "$what: no address is compared: $seen")
            assertEquals(1, seen.secretsAsked, "$what: the seed opened the copy: $seen")
            assertFalse("andvari-answer:" in seen.out, "$what: nothing is produced: $seen")
        }
    }

    @Test
    fun theFleetVerifyRefusesAVersion2StatementCopyAsNoAddress_withItsSentence() {
        val results = EscrowVerify.verify(crypto, r.seed, listOf(ann.row(v3Copy), ann.row(v2Copy)))
        assertEquals(2, results.size)
        assertTrue(results[0].pass, "control: ${results[0].detail}")
        assertFalse(results[1].pass, results[1].detail)
        assertEquals("refused: no_address (${RecoverCommand.NO_ADDRESS_SENTENCE})", results[1].detail)
    }
}
