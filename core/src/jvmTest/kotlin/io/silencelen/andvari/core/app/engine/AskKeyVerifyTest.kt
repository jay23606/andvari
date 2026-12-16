package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.BiometricAnswer
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Asking before showing or copying, second set, the ask key in the engine: THE ASK KEY's tests (they go green with the ask key, not
 * with the ask's engine alone). A biometric yes is a signature the engine VERIFIES: the Android app's ask key is an EC P-256
 * signing key in the Keystore (auth per use, BIOMETRIC_STRONG, invalidated by a new enrolment); the engine keeps its
 * public key; each ask has a fresh challenge from the CSPRNG; the app signs it after the prompt
 * ([BiometricAnswer.useKey], SHA256withECDSA, DER); the engine checks that signature with the kept key over the
 * challenge it made before it counts a yes. Never a yes:
 *  - a signature over another challenge, a replayed signature of an earlier ask, a signature by another key, a
 *    well-formed signature that does not verify, an answer made for an earlier challenge of the same ask;
 *  - a key that cannot be used (the Keystore's KeyPermanentlyInvalidatedException after a new enrolment reaches the
 *    engine as `useKey` throwing): the ask stays, nothing is counted, and the master password answers it.
 * A failed biometric answer is not a wrong answer (the count is for the master password).
 *
 * Plain JVM: the Keystore is played by java.security's EC P-256 (the same algorithm and encoding). Uses the first set's
 * rig unchanged and the seam's [KeptEditorTestSeam.keepAskPublicKey]. These cases pin required behaviour; change
 * one only with a written security review.
 */
class AskKeyVerifyTest {
    private val ec = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }

    private fun sign(kp: KeyPair, input: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private)
            update(input)
            sign()
        }

    /** An answer to [challenge] whose key use is [use] (what the app's authenticated Keystore key would do). */
    private class Answer(override val challenge: AskChallenge, private val use: (ByteArray) -> ByteArray) : BiometricAnswer {
        override fun useKey(input: ByteArray): ByteArray = use(input)
    }

    private class Bio(val w: AskWorld, val s: AskWorld.Seeded, val key: KeyPair)

    /** A phone with quick unlock on and the ask key made: an ask is answered with the biometric. */
    private suspend fun phone(): Bio {
        val w = AskWorld(AppPlatform.ANDROID, quick = true)
        w.start()
        w.signUp()
        val s = w.seed()
        w.turnOnQuickUnlock()
        val key = ec.generateKeyPair()
        KeptEditorTestSeam.keepAskPublicKey(w.app, key.public.encoded)
        return Bio(w, s, key)
    }

    /** A show of the login's password, asked by the biometric: what it hands over, and the ask's fresh challenge. */
    private fun Bio.ask(): Pair<AskWorld.Got, AskChallenge> {
        val got = w.request(s.loginId)
        assertTrue(got.values.isEmpty(), "a show outside the grace was handed over with no ask")
        assertEquals(AskMethod.BIOMETRIC, w.asking().method, "with quick unlock on and the ask key made, the phone asks by biometric")
        return got to assertNotNull(w.gate.askChallenge(), "a biometric ask has a challenge")
    }

    /** The ask stays on show, nothing was handed over, and the failed biometric was not counted as a wrong answer. */
    private fun Bio.noYes(got: AskWorld.Got, what: String, triesBefore: Int) {
        assertTrue(got.values.isEmpty(), "$what: counted as a yes")
        assertEquals(triesBefore, w.asking().wrongTries, "$what: a failed biometric was counted as a wrong master-password answer")
    }

    /** A DER ECDSA signature of random r and s: well formed, and verifying under no key. */
    private fun randomDerSignature(): ByteArray {
        val r = BigInteger(255, SecureRandom()).add(BigInteger.ONE).toByteArray()
        val s = BigInteger(255, SecureRandom()).add(BigInteger.ONE).toByteArray()
        val body = byteArrayOf(0x02, r.size.toByte()) + r + byteArrayOf(0x02, s.size.toByte()) + s
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    @Test fun aSignatureByTheKeptKeyOverTheFreshChallengeIsTheYes() = runBlocking<Unit> {
        val b = phone()
        val (got, challenge) = b.ask()
        b.w.gate.answerAskWithBiometric(Answer(challenge) { sign(b.key, it) })
        assertEquals(listOf<String?>(AskCanary.PASSWORD), got.values, "the verified signature is the yes")
        b.w.noAsk()
    }

    @Test fun aSignatureOverAnotherChallengeIsNeverAYes() = runBlocking<Unit> {
        val b = phone()
        val (got, challenge) = b.ask()
        val other = ByteArray(32).also { SecureRandom().nextBytes(it) }
        b.w.gate.answerAskWithBiometric(Answer(challenge) { sign(b.key, other) })
        b.noYes(got, "a signature over another challenge", 0)
    }

    @Test fun aReplayedSignatureOfAnEarlierAskIsNeverAYes() = runBlocking<Unit> {
        val b = phone()
        val (first, c1) = b.ask()
        var captured: ByteArray? = null
        b.w.gate.answerAskWithBiometric(Answer(c1) { sign(b.key, it).also { sig -> captured = sig } })
        assertEquals(listOf<String?>(AskCanary.PASSWORD), first.values, "the first ask's yes")
        b.w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
        val (second, c2) = b.ask()
        assertTrue(!c1.bytes().contentEquals(c2.bytes()), "the second ask's challenge is fresh")
        val old = assertNotNull(captured)
        b.w.gate.answerAskWithBiometric(Answer(c2) { old })
        b.noYes(second, "a replayed signature", 0)
    }

    @Test fun aSignatureByAnotherKeyIsNeverAYes() = runBlocking<Unit> {
        val b = phone()
        val (got, challenge) = b.ask()
        val stranger = ec.generateKeyPair()
        b.w.gate.answerAskWithBiometric(Answer(challenge) { sign(stranger, it) })
        b.noYes(got, "a signature by another key", 0)
    }

    @Test fun aWellFormedSignatureThatDoesNotVerifyIsNeverAYes() = runBlocking<Unit> {
        val b = phone()
        val (got, challenge) = b.ask()
        b.w.gate.answerAskWithBiometric(Answer(challenge) { randomDerSignature() })
        b.noYes(got, "a well-formed signature that does not verify (a DER-shape check is not a verification)", 0)
        b.w.gate.answerAskWithBiometric(Answer(challenge) { ByteArray(0) })
        b.noYes(got, "an empty signature", 0)
    }

    @Test fun anAnswerMadeForAnEarlierChallengeOfTheSameAskIsNeverAYes() = runBlocking<Unit> {
        val b = phone()
        val (got, c1) = b.ask()
        val c2 = assertNotNull(b.w.gate.askChallenge(), "each call makes a new challenge")
        assertTrue(!c1.bytes().contentEquals(c2.bytes()))
        b.w.gate.answerAskWithBiometric(Answer(c1) { sign(b.key, it) })
        b.noYes(got, "an answer for a challenge the ask moved past", 0)
        b.w.gate.answerAskWithBiometric(Answer(c2) { sign(b.key, it) })
        assertEquals(listOf<String?>(AskCanary.PASSWORD), got.values, "the current challenge's answer is the yes")
    }

    @Test fun aKeyThatCannotBeUsedIsNeverAYes_andTheMasterPasswordAnswersTheAsk() = runBlocking<Unit> {
        val b = phone()
        val (got, challenge) = b.ask()
        // What the Keystore throws after a new enrolment (KeyPermanentlyInvalidatedException), or after a cancelled prompt.
        b.w.gate.answerAskWithBiometric(Answer(challenge) { throw IllegalStateException("key permanently invalidated") })
        b.noYes(got, "a key that cannot be used", 0)
        b.w.gate.useMasterPasswordForAsk()
        assertEquals(AskMethod.PASSWORD, b.w.asking().method, "the fallback is the master password")
        assertNull(b.w.gate.askChallenge(), "a password ask has no challenge")
        b.w.yes()
        assertEquals(listOf<String?>(AskCanary.PASSWORD), got.values, "the master password answers the ask")
    }

    @Test fun everyChallengeIsFreshLongEnoughAndNeverZero() = runBlocking<Unit> {
        val b = phone()
        val seen = HashSet<String>()
        repeat(24) { i ->
            val (_, c) = b.ask()
            val bytes = c.bytes()
            assertTrue(bytes.size >= 16, "challenge $i: at least 16 bytes")
            assertTrue(bytes.any { it.toInt() != 0 }, "challenge $i: all zeros")
            assertTrue(seen.add(bytes.joinToString(",")), "challenge $i was made before")
            // A second call in the same ask is new too.
            assertTrue(seen.add(assertNotNull(b.w.gate.askChallenge()).bytes().joinToString(",")), "challenge $i: the next call repeated it")
            b.w.gate.cancelAsk()
        }
        // The challenge hands out a copy: changing it changes nothing the engine checks.
        val (got, c) = b.ask()
        c.bytes().fill(0)
        b.w.gate.answerAskWithBiometric(Answer(c) { sign(b.key, it) })
        assertEquals(listOf<String?>(AskCanary.PASSWORD), got.values)
    }

    @Test fun noChallengeWithoutABiometricAsk() = runBlocking<Unit> {
        val computer = AskWorld(AppPlatform.LINUX)
        computer.start()
        computer.signUp()
        val s = computer.seed()
        computer.request(s.loginId)
        assertEquals(AskMethod.PASSWORD, computer.asking().method, "a computer asks for the master password")
        assertNull(computer.gate.askChallenge(), "a password ask has no challenge")
        computer.gate.cancelAsk()
        assertNull(computer.gate.askChallenge(), "no ask on show, no challenge")
    }
}
