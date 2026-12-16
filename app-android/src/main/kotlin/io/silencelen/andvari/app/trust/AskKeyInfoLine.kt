package io.silencelen.andvari.app.trust

import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey

/**
 * One log line with the ask key's KeyInfo, written when the key is made, on the test build only (the debuggable
 * `.dev` build): the key's rules can then be read on a real phone without a finger. A release build is never
 * debuggable, so it never reads the KeyInfo and never writes the line.
 */
internal object AskKeyInfoLine {
    const val TAG = "AndvariAskKey"

    /** Writes the line [read] makes under [TAG] through [log], on the test build only; a release build reads nothing. */
    fun logIfDevBuild(read: () -> String, log: (tag: String, line: String) -> Unit) {
        if (!isDebugBuild) return
        val line = try {
            read()
        } catch (e: Exception) {
            "KEYINFO unreadable: ${e::class.java.simpleName}"
        }
        log(TAG, line)
    }

    /** The system log. */
    val logcat: (String, String) -> Unit = { tag, line -> Log.i(tag, line) }

    /** The line for the ask key under [alias], from the Keystore's KeyInfo of its private key. */
    fun read(alias: String): String {
        val key = KeyStore.getInstance(AskKey.KEYSTORE).apply { load(null) }.getKey(alias, null) as? PrivateKey
            ?: throw AskKeyMissingException(alias)
        val info = KeyFactory.getInstance(key.algorithm, AskKey.KEYSTORE).getKeySpec(key, KeyInfo::class.java)
        val type = if (android.os.Build.VERSION.SDK_INT >= 30) info.userAuthenticationType else -1
        val level = if (android.os.Build.VERSION.SDK_INT >= 31) {
            info.securityLevel
        } else {
            @Suppress("DEPRECATION")
            if (info.isInsideSecureHardware) KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE else KeyProperties.SECURITY_LEVEL_SOFTWARE
        }
        return line(
            info.isInvalidatedByBiometricEnrollment,
            info.isUserAuthenticationRequired,
            info.userAuthenticationValidityDurationSeconds,
            type,
            info.purposes,
            key.algorithm,
            level,
        )
    }

    /** The line: each rule of the key by name where it is the rule's value, else by its number. */
    fun line(
        invalidatedByEnrollment: Boolean,
        authenticationRequired: Boolean,
        validitySeconds: Int,
        authenticationType: Int,
        purposes: Int,
        algorithm: String,
        securityLevel: Int,
    ): String {
        val type = if (authenticationType == KeyProperties.AUTH_BIOMETRIC_STRONG) "BIOMETRIC_STRONG" else "$authenticationType"
        val purpose = if (purposes == KeyProperties.PURPOSE_SIGN) "SIGN" else "$purposes"
        val level = when (securityLevel) {
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE"
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "STRONGBOX"
            KeyProperties.SECURITY_LEVEL_SOFTWARE -> "SOFTWARE"
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> "UNKNOWN_SECURE"
            else -> "$securityLevel"
        }
        return "KEYINFO invalidatedByBiometricEnrollment=$invalidatedByEnrollment userAuthenticationRequired=$authenticationRequired " +
            "validitySeconds=$validitySeconds authenticationType=$type purposes=$purpose algorithm=$algorithm securityLevel=$level"
    }
}
