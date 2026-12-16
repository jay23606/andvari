package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.AskKeyKit.Answer
import io.silencelen.andvari.core.app.AskKeyKit.madeUpChallenge
import io.silencelen.andvari.core.app.AskKeyKit.newKey
import io.silencelen.andvari.core.app.AskKeyKit.sign
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fingerprint ask's key in the engine, when there is no key to verify with: after the Android app reports the
 * key unusable for good (the Keystore's KeyPermanentlyInvalidatedException after a new fingerprint was enrolled), and
 * on a phone where no key was ever made.
 *
 * The rule: the engine keeps the ask key's public key from the key's creation and counts a fingerprint yes only when a
 * signature over its own fresh challenge verifies with that key. Once the key is reported gone for good the engine
 * forgets it: the ask goes to the master password, and a signature by the old key is never a yes again. Only the
 * key-creation road (a new key's public key handed in, [AskKeyTestSeam.keepAskPublicKey]) brings the fingerprint
 * back. With no public key kept (never made, or forgotten) the ask is by master password, no challenge is handed out,
 * and no biometric answer is ever a yes.
 *
 * Plain JVM: the phone's Keystore key is played by the JVM's own EC P-256 with SHA256withECDSA (the same algorithm
 * and encoding). Reached through [AskKeyTestSeam] and the contract only. Each case pins required behaviour; a
 * case changes only on purpose, with a reason.
 */
class AskKeyForgottenTest {
    /**
     * PROVES: when the key is reported gone for good while a fingerprint ask is on show, that ask moves to the master
     *   password at once: no challenge is handed out, a signature by the old key over the challenge the ask had, or
     *   over any other, is not a yes and is not counted as a wrong answer, and the master password answers the ask.
     * FAILS WHEN: nothing takes the report (the seam's askKeyGoneForGood does nothing), so the ask on show stays a
     *   fingerprint ask: its method is BIOMETRIC where PASSWORD is required.
     * GREEN WITH: the engine forgets the kept public key on the report and moves the ask on show to the master password.
     */
    @Test
    fun theAskOnShowMovesToTheMasterPassword_whenTheKeyIsReportedGoneForGood() {
        val p = AskKeyTestSeam.phone()
        p.ready()
        val old = newKey()
        AskKeyTestSeam.keepAskPublicKey(p, old.public.encoded)
        val got = p.show()
        assertEquals(AskMethod.BIOMETRIC, p.asking().method, "the rig: with a key kept, the phone asks by fingerprint")
        val before = assertNotNull(p.gate.askChallenge(), "the rig: a fingerprint ask hands out a challenge")

        AskKeyTestSeam.askKeyGoneForGood(p)

        assertEquals(AskMethod.PASSWORD, p.asking().method, "once the key is gone for good, the ask on show is answered by the master password")
        assertNull(p.gate.askChallenge(), "once the key is gone for good, no challenge is handed out")
        p.gate.answerAskWithBiometric(Answer(before) { sign(old, it) })
        p.gate.answerAskWithBiometric(Answer(madeUpChallenge()) { sign(old, it) })
        assertTrue(got.values.isEmpty(), "a signature by the forgotten key was a yes")
        assertEquals(0, p.asking().wrongTries, "a refused fingerprint answer was counted as a wrong master-password answer")
        p.answerWithMasterPassword()
        assertEquals(listOf<String?>(p.storedPassword), got.values, "the master password answers the ask")
    }

    /**
     * PROVES: once the key is gone for good, every later ask is by the master password and hands out no challenge, and
     *   no signature over a fresh challenge is a yes, by the old key or by any other, ask after ask.
     * FAILS WHEN: nothing forgets the key, so the next ask is a fingerprint ask again: its method is BIOMETRIC where
     *   PASSWORD is required.
     * GREEN WITH: a forgotten key stays forgotten until a new key's public key is handed in.
     */
    @Test
    fun everyLaterAskIsByMasterPassword_afterTheKeyIsGoneForGood() {
        val p = AskKeyTestSeam.phone()
        p.ready()
        val old = newKey()
        val stranger = newKey()
        AskKeyTestSeam.keepAskPublicKey(p, old.public.encoded)
        val first = p.show()
        AskKeyTestSeam.askKeyGoneForGood(p)
        p.yesByMasterPassword()
        assertEquals(listOf<String?>(p.storedPassword), first.values, "the rig: the master password answers the ask the report came in")
        p.endGrace()

        repeat(3) { round ->
            val got = p.show()
            assertEquals(AskMethod.PASSWORD, p.asking().method, "ask $round after the key is gone: by the master password")
            assertNull(p.gate.askChallenge(), "ask $round after the key is gone: no challenge is handed out")
            p.gate.answerAskWithBiometric(Answer(madeUpChallenge()) { sign(old, it) })
            p.gate.answerAskWithBiometric(Answer(madeUpChallenge()) { sign(stranger, it) })
            assertTrue(got.values.isEmpty(), "ask $round after the key is gone: a signature was a yes")
            p.answerWithMasterPassword()
            assertEquals(listOf<String?>(p.storedPassword), got.values, "ask $round after the key is gone: the master password answers")
            p.endGrace()
        }
    }

    /**
     * PROVES: only the key-creation road brings the fingerprint back: after the key is gone, a new key's public key
     *   handed in makes the next ask a fingerprint ask again; there a signature by the old key over the fresh
     *   challenge is still not a yes, and a signature by the new key over the next fresh challenge is.
     * FAILS WHEN: the engine keeps no key and takes any output that has the form of a signature, so the old key's
     *   signature over the fresh challenge is a yes.
     * GREEN WITH: the engine verifies with the key it kept last, and with no other.
     */
    @Test
    fun onlyANewKeysPublicKeyMakesAFingerprintYesPossibleAgain() {
        val p = AskKeyTestSeam.phone()
        p.ready()
        val old = newKey()
        AskKeyTestSeam.keepAskPublicKey(p, old.public.encoded)
        val first = p.show()
        AskKeyTestSeam.askKeyGoneForGood(p)
        p.yesByMasterPassword()
        assertEquals(listOf<String?>(p.storedPassword), first.values, "the rig: the master password answers the ask the report came in")
        p.endGrace()

        val made = newKey()
        AskKeyTestSeam.keepAskPublicKey(p, made.public.encoded)
        val got = p.show()
        assertEquals(AskMethod.BIOMETRIC, p.asking().method, "with a new key kept, the phone asks by fingerprint again")
        val c1 = assertNotNull(p.gate.askChallenge(), "with a new key kept, a fingerprint ask hands out a challenge")
        p.gate.answerAskWithBiometric(Answer(c1) { sign(old, it) })
        assertTrue(got.values.isEmpty(), "a signature by the forgotten key over the fresh challenge was a yes after a new key was kept")
        assertEquals(0, p.asking().wrongTries, "a refused fingerprint answer was counted as a wrong master-password answer")
        val c2 = assertNotNull(p.gate.askChallenge(), "the ask stays a fingerprint ask with a fresh challenge")
        p.gate.answerAskWithBiometric(Answer(c2) { sign(made, it) })
        assertEquals(listOf<String?>(p.storedPassword), got.values, "a signature by the new key over the fresh challenge is the yes")
    }

    /**
     * PROVES: on a phone where no ask key was ever made (quick unlock on, the fingerprint ask never turned on), an ask
     *   is by the master password (the contract's askChallenge answers null for such an ask) and hands out no
     *   challenge, and the master password answers it.
     * FAILS WHEN: the engine asks by fingerprint whenever quick unlock is on: the method is BIOMETRIC where PASSWORD is
     *   required (and a challenge is handed out).
     * GREEN WITH: the engine asks by fingerprint only while it keeps an ask key's public key.
     */
    @Test
    fun withNoKeyEverMade_theAskIsByMasterPasswordAndHandsOutNoChallenge() {
        val p = AskKeyTestSeam.phone()
        p.ready()
        val got = p.show()
        assertEquals(AskMethod.PASSWORD, p.asking().method, "with no key kept, the ask is by the master password")
        assertNull(p.gate.askChallenge(), "with no key kept, no challenge is handed out")
        p.answerWithMasterPassword()
        assertEquals(listOf<String?>(p.storedPassword), got.values, "the master password answers the ask")
    }

    /**
     * PROVES: with no ask key's public key kept (never made), no biometric answer is ever a yes: a signature by a key
     *   the engine never saw, over whatever challenge the engine hands out (none is right) or over a made-up one, opens
     *   nothing; the ask stays on show and the refused answers are not counted as wrong answers.
     * FAILS WHEN: the engine takes any output that has the form of a signature over the challenge it hands out, so a
     *   signature by a key the engine never saw is a yes.
     * GREEN WITH: the engine has no key to verify with, so it counts no biometric answer.
     */
    @Test
    fun withNoKeyKept_noBiometricAnswerIsEverAYes() {
        val p = AskKeyTestSeam.phone()
        p.ready()
        val stranger = newKey()
        val got = p.show()
        val handed = p.gate.askChallenge()
        p.gate.answerAskWithBiometric(Answer(handed ?: madeUpChallenge()) { sign(stranger, it) })
        p.gate.answerAskWithBiometric(Answer(madeUpChallenge()) { sign(stranger, it) })
        assertTrue(got.values.isEmpty(), "with no key kept, a signature by a key the engine never saw was a yes")
        assertEquals(0, p.asking().wrongTries, "a refused biometric answer was counted as a wrong master-password answer")
    }
}
