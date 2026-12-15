package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.MlKem768
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The offline recovery tool and the recovery copies under the hybrid seal (spec 04 sections 1, 4 and 7):
 * - the sheet shows the fingerprint over BOTH recovery keys, never the one over the X25519 key alone;
 * - `assist` opens only a copy of the hybrid form; a copy of the form before it is refused as old_seal and never opened;
 * - the request key is both request keys, and the typed request code is checked against both BEFORE the seed is asked
 *   for, so a server that swapped either half is caught with nothing opened;
 * - the answer is the version-4 token whose sealed part is the hybrid seal under recovery-answer, exactly 1,613 + E bytes,
 *   and opens with the request's two keys only;
 * - the fleet check fails a copy of the old form as old_seal.
 *
 * Every wrong input is what a server or a stale download can hand the operator; nothing in the tool is changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryCopyAssistTest {
    private val seam = RecoveryCopyCliSeam

    /** A run whose download is [member]'s copy and whose request is [rKem]-carrying, with the code over both keys. */
    private fun ready(oldForm: Boolean = false): Triple<AssistRun, HybridMember, ByteArray> {
        val run = AssistRun()
        val ek = seam.recoveryKemOf(run.crypto, run.seed).publicKey
        val m = HybridMember(run.crypto, run.org.publicKey, ek, "ann@example.com", oldForm)
        run.download = m.download
        return Triple(run, m, ek)
    }

    private fun AssistRun.argsFor(m: HybridMember, rKem: ByteArray, vararg over: Pair<String, String>) = args(
        "--email" to m.email, "--user" to m.userId, "--identity-fp" to m.identityFp.take(32),
        "--request-key" to seam.requestKeyText(request.publicKey, rKem),
        "--request-code" to seam.requestCodeOf(crypto, request.publicKey, rKem),
        *over,
    )

    /** One run as the operator runs it, typing the confirmation line of [m]. */
    private fun AssistRun.go(m: HybridMember, args: List<String>) = run(args, listOf("RECOVER ${m.userId.take(8)}"))

    private fun e(address: String) = (4 * address.encodeToByteArray().size + 2) / 3

    @Test
    fun theSheetShowsTheFingerprintOverBothKeysAndNotTheOneKeyForm() {
        val run = AssistRun()
        val ek = seam.recoveryKemOf(run.crypto, run.seed).publicKey
        val text = seam.sheetText(run.seed)
        val fp = seam.recoveryFpOf(run.crypto, run.org.publicKey, ek)
        val spec = Bytes.toHexLower(run.crypto.sha256("andvari/v2|recovery-f3".encodeToByteArray() + byteArrayOf(0) + run.org.publicKey + run.crypto.sha256(ek) + byteArrayOf(0, 0, 0)))
        assertEquals(spec, fp, "the shared fingerprint is the specification's construction")
        assertTrue(fp in text, "the sheet shows the fingerprint over both keys")
        assertTrue(fp.take(32) in text, "and its short form")
        val oneKey = Bytes.toHexLower(run.crypto.sha256(run.org.publicKey))
        assertFalse(oneKey in text, "never the fingerprint over the X25519 key alone")
        assertFalse(oneKey.take(32) in text, "nor its short form")
    }

    @Test
    fun assistOpensAHybridCopyAndAnswersWithAVersionFourTokenOfExactlyItsSize() {
        val (run, m, _) = ready()
        val rKemPair = MlKem768.keypairFromSeed(run.crypto, run.crypto.randomBytes(64))
        val seen = run.go(m, run.argsFor(m, rKemPair.publicKey))
        assertEquals(0, seen.status, seen.toString())
        val token = seen.out.toString().trimEnd().lines().last()
        val parts = token.split(":")
        assertEquals(listOf("andvari-answer", "4", run.requestId, Bytes.toB64(run.request.publicKey)), parts.take(4), "a version-4 token for this request")
        assertEquals(6, parts.size)
        val sealedPart = Bytes.fromB64(parts[5])
        assertEquals(1_613 + e(m.email), sealedPart.size, "the sealed part: exactly 1,613 + E bytes")
        val blob = byteArrayOf(HybridSeal.ID.toByte()) + sealedPart
        val frame = HybridSeal.open(run.crypto, HybridPurpose.RECOVERY_ANSWER, run.request.privateKey, run.request.publicKey, rKemPair.privateKey, rKemPair.publicKey, blob)
        assertTrue(frame.isNotEmpty(), "it opens under recovery-answer with the request's two keys")
        for (other in HybridPurpose.entries - HybridPurpose.RECOVERY_ANSWER) {
            assertTrue(runCatching { HybridSeal.open(run.crypto, other, run.request.privateKey, run.request.publicKey, rKemPair.privateKey, rKemPair.publicKey, blob) }.isFailure, "never under $other")
        }
        val another = MlKem768.keypairFromSeed(run.crypto, run.crypto.randomBytes(64))
        assertTrue(runCatching { HybridSeal.open(run.crypto, HybridPurpose.RECOVERY_ANSWER, run.request.privateKey, run.request.publicKey, another.privateKey, another.publicKey, blob) }.isFailure, "not with another ML-KEM key")
        assertFalse(Bytes.toB64(m.uvk) in seen.out.toString() + seen.err.toString(), "the vault key is never printed")
    }

    @Test
    fun aCopyOfTheFormBeforeTheHybridSealIsRefusedAsOldSealAndNeverOpened() {
        val (run, m, _) = ready(oldForm = true)
        assertEquals(1, m.sealedBytes[0].toInt(), "control: the copy is a genuine one of the old form")
        val rKem = MlKem768.keypairFromSeed(run.crypto, run.crypto.randomBytes(64)).publicKey
        val seen = run.go(m, run.argsFor(m, rKem))
        assertNotEquals(0, seen.status, seen.toString())
        assertTrue("REFUSED (old_seal)" in seen.err.toString(), seen.toString())
        assertFalse("andvari-answer:" in seen.out.toString(), "no answer is produced")
        assertEquals(0, seen.linesAsked, "nothing is confirmed: the copy was never opened")
    }

    @Test
    fun theRequestCodeIsCheckedAgainstBothRequestKeysBeforeTheSeedIsAskedFor() {
        val (run, m, _) = ready()
        val rKem = MlKem768.keypairFromSeed(run.crypto, run.crypto.randomBytes(64)).publicKey
        val swapped = MlKem768.keypairFromSeed(run.crypto, run.crypto.randomBytes(64)).publicKey
        val otherPub = run.crypto.boxKeypairFromSeed(run.crypto.randomBytes(32)).publicKey
        val cases = listOf(
            "the ML-KEM half swapped by the server" to run.argsFor(m, rKem, "--request-key" to seam.requestKeyText(run.request.publicKey, swapped)),
            "the X25519 half swapped by the server" to run.argsFor(m, rKem, "--request-key" to seam.requestKeyText(otherPub, rKem)),
            "the code over the X25519 key alone, the old form" to run.argsFor(m, rKem, "--request-code" to seam.oneKeyRequestCodeOf(run.crypto, run.request.publicKey)),
            "the X25519 key alone, without its ML-KEM half" to run.argsFor(m, rKem, "--request-key" to Bytes.toB64(run.request.publicKey)),
        )
        for ((what, args) in cases) {
            val seen = run.go(m, args)
            assertNotEquals(0, seen.status, "$what: $seen")
            assertTrue("REFUSED (" in seen.err.toString(), "$what: a named refusal")
            assertEquals(0, seen.secretsAsked, "$what: the seed is never asked for")
            assertFalse("andvari-answer:" in seen.out.toString(), "$what: no answer")
        }
        // Control: the same run with both halves right answers.
        assertEquals(0, run.go(m, run.argsFor(m, rKem)).status)
    }

    @Test
    fun theFleetCheckFailsACopyOfTheOldFormAsOldSealAndPassesTheHybridCopy() {
        val (run, good, ek) = ready()
        val old = HybridMember(run.crypto, run.org.publicKey, ek, "bob@example.com", oldForm = true)
        val fp = seam.recoveryFpOf(run.crypto, run.org.publicKey, ek)
        fun row(m: HybridMember) = EscrowDumpRow(m.userId, Bytes.toB64(m.sealedBytes), fp, 1L, encryptedIdentitySeed = m.download.encryptedIdentitySeed, identityPub = m.download.identityPub)
        val results = EscrowVerify.verify(run.crypto, run.seed, listOf(row(good), row(old)))
        assertEquals(2, results.size)
        assertTrue(results[0].pass, results[0].detail)
        assertFalse(results[1].pass, results[1].detail)
        assertTrue("old_seal" in results[1].detail, results[1].detail)
        assertContentEquals(byteArrayOf(2, 1), byteArrayOf(good.sealedBytes[0], old.sealedBytes[0]), "control: one copy of each form")
    }
}
