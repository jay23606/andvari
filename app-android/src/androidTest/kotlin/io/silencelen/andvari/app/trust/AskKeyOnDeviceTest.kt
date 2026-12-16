package io.silencelen.andvari.app.trust

import android.os.Build
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyStore
import java.security.Signature
import java.security.interfaces.ECPublicKey
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The fingerprint ask key on a real phone: the app makes it by its own key-making function
 * ([AskKeyDeviceTestSeam.makeAskKey]) and the phone's Keystore says, in the key's KeyInfo, how it was made.
 *
 * It CANNOT run on a build host: instrumentation needs a phone over adb. Use a real arm64 phone, unlocked, with
 * at least one fingerprint enrolled (the APK carries arm64-v8a only):
 *
 * ```
 * ./gradlew :app-android:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.silencelen.andvari.app.trust.AskKeyOnDeviceTest
 * ./gradlew :app-android:compileDebugAndroidTestKotlin     # build host: proves it still compiles
 * ```
 *
 * It enrols nothing, removes nothing and changes no setting: it makes one key, reads it, tries one signature without a
 * prompt, and deletes the key. Each assertion pins required behaviour; one changes only on purpose, with a reason.
 */
class AskKeyOnDeviceTest {
    /** The order of the P-256 group (secp256r1). */
    private val p256Order = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)

    /**
     * PROVES: the key the app makes for the fingerprint ask is an EC key on P-256 (256 bits), for signing only, with
     *   SHA-256 only; the person must authenticate for it, for every use (API 30 and later: the authentication type is
     *   BIOMETRIC_STRONG alone and the time window is 0; API 29: the window is -1, a biometric for every use); a new
     *   fingerprint enrolment makes it unusable (the KeyInfo flag); it lives inside secure hardware (API 31 and later:
     *   its level is the TEE, StrongBox or a secure level the phone does not name, never software); and signing with it
     *   without the prompt gives no signature. The key is deleted afterwards.
     * FAILS WHEN: the seam's makeAskKey makes no key (the phone's Keystore holds no key under the alias it answers), or
     *   the key it makes breaks one of the rules above.
     * GREEN WITH: the app's key-making function makes the ask key by these rules, on a phone with secure hardware.
     */
    @Test
    fun theAskKeyIsMadeByTheRulesInSecureHardware_andSignsNothingWithoutThePrompt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = AskKeyDeviceTestSeam.makeAskKey(context)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            assertTrue(store.containsAlias(alias), "the app made the ask key under the alias it answered: $alias")
            val entry = assertIs<KeyStore.PrivateKeyEntry>(store.getEntry(alias, null), "the ask key is a key pair")
            val key = entry.privateKey
            assertEquals(KeyProperties.KEY_ALGORITHM_EC, key.algorithm, "an EC key")
            val pub = assertIs<ECPublicKey>(entry.certificate.publicKey, "an EC public key")
            assertEquals(256, pub.params.curve.field.fieldSize, "on a 256-bit curve")
            assertEquals(p256Order, pub.params.order, "on P-256")

            val info = KeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java)
            assertEquals(256, info.keySize, "256 bits")
            assertEquals(KeyProperties.PURPOSE_SIGN, info.purposes, "for signing only")
            assertEquals(setOf(KeyProperties.DIGEST_SHA256), info.digests.toSet(), "with SHA-256 only")
            assertTrue(info.isUserAuthenticationRequired, "the person must authenticate for the key")
            if (Build.VERSION.SDK_INT >= 30) {
                assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, info.userAuthenticationType, "by a strong biometric only, never the screen lock")
                assertEquals(0, info.userAuthenticationValidityDurationSeconds, "for every use: no time window")
            } else {
                assertEquals(-1, info.userAuthenticationValidityDurationSeconds, "API 29: a biometric for every use")
            }
            assertTrue(info.isInvalidatedByBiometricEnrollment, "a new fingerprint enrolment makes the key unusable")
            if (Build.VERSION.SDK_INT >= 31) {
                val inHardware = setOf(
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT,
                    KeyProperties.SECURITY_LEVEL_STRONGBOX,
                    KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE,
                )
                assertTrue(info.securityLevel in inHardware, "inside secure hardware, never software: level ${info.securityLevel}")
            } else {
                @Suppress("DEPRECATION")
                assertTrue(info.isInsideSecureHardware, "inside secure hardware")
            }

            val signed = runCatching {
                Signature.getInstance("SHA256withECDSA").run {
                    initSign(key)
                    update(ByteArray(32) { it.toByte() })
                    sign()
                }
            }
            assertTrue(signed.isFailure, "the key gave a signature without the prompt (${signed.getOrNull()?.size} bytes)")
        } finally {
            runCatching { store.deleteEntry(alias) }
        }
        assertFalse(store.containsAlias(alias), "the test deleted the key")
    }
}
