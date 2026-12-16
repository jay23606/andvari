package io.silencelen.andvari.app.trust

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.BiometricAnswer
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.spec.ECGenParameterSpec
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Asking before showing or copying, second set, the ask key on Android: THE ASK KEY's tests (they go green with the ask key). The ask's
 * Keystore key is made to these rules (Robolectric, the real framework's KeyGenParameterSpec):
 *  - an EC P-256 key (secp256r1) for SIGNING only, with SHA-256;
 *  - the person must authenticate for it (setUserAuthenticationRequired), for EVERY use (timeout 0) and only with a
 *    strong biometric (AUTH_BIOMETRIC_STRONG); a new enrolment makes it unusable (setInvalidatedByBiometricEnrollment);
 *    it works only while the device is unlocked;
 *  - in StrongBox when the device has it, and the same key without StrongBox when it says it has none
 *    (StrongBoxUnavailableException); any other failure is not retried and not swallowed.
 * When the key cannot be used (KeyPermanentlyInvalidatedException, or any other error readying it), the ask moves to
 * the master password: never a yes, never a biometric answer sent.
 *
 * Reached only through [AskKeyAndEditorTestSeam]. These cases pin required behaviour; one changes only on purpose,
 * with a reason.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class AskKeySpecTest {
    private class Made(val algorithm: String, val spec: KeyGenParameterSpec)

    private fun make(strongBoxAvailable: Boolean, failWith: (Int) -> Exception? = { null }): List<Made> {
        val made = ArrayList<Made>()
        AskKeyAndEditorTestSeam.makeAskKey(strongBoxAvailable) { algorithm, spec ->
            made += Made(algorithm, spec)
            failWith(made.size)?.let { throw it }
        }
        return made
    }

    private fun assertTheRules(m: Made, what: String) {
        val s = m.spec
        assertEquals(KeyProperties.KEY_ALGORITHM_EC, m.algorithm, "$what: an EC key")
        assertEquals("secp256r1", (s.algorithmParameterSpec as? ECGenParameterSpec)?.name, "$what: on P-256")
        assertEquals(KeyProperties.PURPOSE_SIGN, s.purposes, "$what: for signing only")
        assertTrue(KeyProperties.DIGEST_SHA256 in s.digests, "$what: with SHA-256")
        assertTrue(s.isUserAuthenticationRequired, "$what: the person must authenticate for the key")
        assertEquals(0, s.userAuthenticationValidityDurationSeconds, "$what: for every use (no time window)")
        assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, s.userAuthenticationType, "$what: by a strong biometric only (no device credential)")
        assertTrue(s.isInvalidatedByBiometricEnrollment, "$what: a new enrolment makes the key unusable")
        assertTrue(s.isUnlockedDeviceRequired, "$what: only while the device is unlocked")
        assertFalse(s.isUserAuthenticationValidWhileOnBody, "$what: no on-body window")
    }

    @Test fun theKeyIsMadeByTheRules_inStrongBoxWhenTheDeviceHasIt() {
        val made = make(strongBoxAvailable = true)
        assertEquals(1, made.size, "one key")
        assertTheRules(made.single(), "with StrongBox")
        assertTrue(made.single().spec.isStrongBoxBacked, "in StrongBox when the device has it")
    }

    @Test fun withoutStrongBoxTheKeyIsMadeByTheSameRules() {
        val made = make(strongBoxAvailable = false)
        assertEquals(1, made.size)
        assertTheRules(made.single(), "without StrongBox")
        assertFalse(made.single().spec.isStrongBoxBacked)
    }

    @Test fun whenStrongBoxSaysItHasNoneTheKeyIsMadeAgainWithoutIt_byTheSameRules() {
        val made = make(strongBoxAvailable = true) { n -> if (n == 1) StrongBoxUnavailableException() else null }
        assertEquals(2, made.size, "made again once without StrongBox")
        assertTrue(made[0].spec.isStrongBoxBacked)
        assertFalse(made[1].spec.isStrongBoxBacked)
        assertTheRules(made[1], "the second try")
        assertEquals(made[0].spec.keystoreAlias, made[1].spec.keystoreAlias, "the same key")
    }

    @Test fun anyOtherFailureIsNotRetriedAndNotSwallowed() {
        val made = ArrayList<Made>()
        assertFailsWith<IllegalStateException> {
            AskKeyAndEditorTestSeam.makeAskKey(true) { a, s ->
                made += Made(a, s)
                throw IllegalStateException("the Keystore failed")
            }
        }
        assertEquals(1, made.size, "not retried")
    }

    /** An AskAgainApi that records what the app did with the ask on show. */
    private class Recording : AskAgainApi {
        val calls = ArrayList<String>()
        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
            calls += "requestSecret"
        }
        override fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) {
            calls += "requestOneTimeCode"
        }
        override fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) {
            calls += "requestHistoryPassword"
        }
        override fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) {
            calls += "requestPendingSavePassword"
        }
        override fun answerAskWithPassword(password: CharArray) {
            calls += "answerAskWithPassword"
        }
        override fun askChallenge(): AskChallenge? {
            calls += "askChallenge"
            return null
        }
        override fun answerAskWithBiometric(result: BiometricAnswer) {
            calls += "answerAskWithBiometric"
        }
        override fun useMasterPasswordForAsk() {
            calls += "useMasterPasswordForAsk"
        }
        override fun cancelAsk() {
            calls += "cancelAsk"
        }
        override fun setAskAgain(on: Boolean) {
            calls += "setAskAgain($on)"
        }
    }

    @Test fun anUnusableKeyMovesTheAskToTheMasterPassword_neverABiometricAnswer() {
        for (error in listOf<Exception>(KeyPermanentlyInvalidatedException(), IllegalStateException("the key could not be readied"))) {
            val gate = Recording()
            AskKeyAndEditorTestSeam.askKeyUnusable(gate, error)
            assertTrue("useMasterPasswordForAsk" in gate.calls, "${error::class.simpleName}: the ask moves to the master password")
            assertFalse("answerAskWithBiometric" in gate.calls, "${error::class.simpleName}: a biometric answer was sent")
            assertFalse("answerAskWithPassword" in gate.calls, "${error::class.simpleName}: an answer was made up")
            assertFalse(gate.calls.any { it.startsWith("setAskAgain") }, "${error::class.simpleName}: the setting was changed")
        }
    }
}
