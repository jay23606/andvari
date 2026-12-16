package io.silencelen.andvari.app.trust

import android.security.keystore.KeyProperties
import java.io.File
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The ask key's KeyInfo line in the log: written once when the key is made, on the test build only. A release build is
 * never debuggable, so it never reads the key's KeyInfo and never writes the line.
 */
class AskKeyInfoLineTest {
    private val before = isDebugBuild

    @After fun back() {
        isDebugBuild = before
    }

    private class Sink {
        val lines = ArrayList<Pair<String, String>>()
        val log: (String, String) -> Unit = { tag, line -> lines += tag to line }
    }

    @Test fun aReleaseBuildNeitherReadsTheKeyNorLogsTheLine() {
        isDebugBuild = false
        val sink = Sink()
        var read = 0
        AskKeyInfoLine.logIfDevBuild({ read++; "KEYINFO" }, sink.log)
        assertEquals(0, read, "the key's KeyInfo is not read")
        assertTrue(sink.lines.isEmpty(), "nothing is logged")
    }

    @Test fun theTestBuildLogsOneLineUnderItsTag() {
        isDebugBuild = true
        val sink = Sink()
        AskKeyInfoLine.logIfDevBuild({ "KEYINFO x" }, sink.log)
        assertEquals(listOf(AskKeyInfoLine.TAG to "KEYINFO x"), sink.lines)
    }

    @Test fun theLineNamesEachRuleOfTheKey() {
        val line = AskKeyInfoLine.line(
            invalidatedByEnrollment = true,
            authenticationRequired = true,
            validitySeconds = 0,
            authenticationType = KeyProperties.AUTH_BIOMETRIC_STRONG,
            purposes = KeyProperties.PURPOSE_SIGN,
            algorithm = KeyProperties.KEY_ALGORITHM_EC,
            securityLevel = KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT,
        )
        assertEquals(
            "KEYINFO invalidatedByBiometricEnrollment=true userAuthenticationRequired=true validitySeconds=0 " +
                "authenticationType=BIOMETRIC_STRONG purposes=SIGN algorithm=EC securityLevel=TEE",
            line,
        )
        val other = AskKeyInfoLine.line(false, false, 30, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY, "RSA", KeyProperties.SECURITY_LEVEL_SOFTWARE)
        assertEquals(
            "KEYINFO invalidatedByBiometricEnrollment=false userAuthenticationRequired=false validitySeconds=30 " +
                "authenticationType=3 purposes=12 algorithm=RSA securityLevel=SOFTWARE",
            other,
            "anything but the rule is written as its number",
        )
    }

    @Test fun theReleaseBuildTypeIsNeverDebuggable() {
        val build = sequenceOf(File("build.gradle.kts"), File("app-android/build.gradle.kts")).first { it.isFile }.readText()
        assertFalse(Regex("""isDebuggable\s*=\s*true""").containsMatchIn(build), "no build type of the app is made debuggable by hand")
    }
}
