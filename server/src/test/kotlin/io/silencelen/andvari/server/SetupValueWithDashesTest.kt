package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A key or a mail secret given to `andvari setup` may begin with two dashes: its text is taken as the flag's value. */
class SetupValueWithDashesTest {
    private fun run(vararg argv: String): Pair<Int, String> {
        val buf = ByteArrayOutputStream()
        val oldErr = System.err
        System.setErr(PrintStream(buf))
        val code = try {
            HostCli.run(argv.toList(), PrintStream(buf)) { null }
        } finally {
            System.setErr(oldErr)
        }
        return code to buf.toString()
    }

    /** The recovery key's two-part text, `<x25519>.<mlkem>`, whose X25519 part (so the whole text) begins with two dashes. */
    private fun dashedKey(): String {
        val bytes = ByteArray(32) { (it * 7 + 3).toByte() }
        bytes[0] = 0xFB.toByte()
        bytes[1] = 0xEF.toByte()
        val text = Bytes.toB64(bytes) + "." + Bytes.toB64(TestKit.DEFAULT_RECOVERY_KEM)
        assertTrue(text.startsWith("--"), text)
        return text
    }

    private fun envLines(env: File): Map<String, String> =
        env.readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    @Test
    fun aKeyThatBeginsWithTwoDashesIsTakenAsTheValueOfTheFlag() {
        val key = dashedKey()
        val env = File(TestKit.tempDir(), "andvari.env")
        assertEquals(0, run("setup", "--test", "--stop-at-setup", "--env-file", env.path, "--recovery-pubkey", key).first)
        val lines = envLines(env)
        assertEquals(key, lines["ANDVARI_RECOVERY_PUBKEY"])
        assertTrue(lines.containsKey("ANDVARI_RECOVERY_FINGERPRINT"))
    }

    @Test
    fun theSameKeyInTheEqualsFormIsTaken() {
        val key = dashedKey()
        val env = File(TestKit.tempDir(), "andvari.env")
        assertEquals(0, run("setup", "--test", "--stop-at-setup", "--env-file", env.path, "--recovery-pubkey=$key").first)
        val lines = envLines(env)
        assertEquals(key, lines["ANDVARI_RECOVERY_PUBKEY"])
        assertTrue(lines.containsKey("ANDVARI_RECOVERY_FINGERPRINT"))
    }

    @Test
    fun theKeyFlagFollowedByAnotherOptionIsRefusedAndNothingIsWritten() {
        val env = File(TestKit.tempDir(), "andvari.env")
        val (code, out) = run("setup", "--test", "--stop-at-setup", "--env-file", env.path, "--recovery-pubkey", "--yes")
        assertEquals(1, code, out)
        assertTrue(out.contains("--recovery-pubkey must be the recovery key's two parts, <x25519>.<mlkem>"), out)
        assertFalse(env.exists())
    }

    @Test
    fun aMailSecretThatBeginsWithTwoDashesReachesTheSettingsFileAsGiven() {
        for ((flag, name) in listOf("smtp-pass" to "ANDVARI_SMTP_PASS", "graph-client-secret" to "ANDVARI_GRAPH_CLIENT_SECRET")) {
            val given = "--" + "x".repeat(12) + "-y"
            val env = File(TestKit.tempDir(), "andvari.env")
            assertEquals(0, run("setup", "--test", "--stop-at-setup", "--env-file", env.path, "--$flag", given).first, flag)
            assertEquals(given, envLines(env)[name], flag)
        }
    }

    @Test
    fun theOtherFlagsAndSwitchesParseAsBefore() {
        val a = HostCli.Args(listOf("setup", "--kind", "private", "--test", "--port", "8123", "--stop-at-setup", "--name=Home", "--yes"))
        assertEquals(listOf("setup"), a.positional)
        assertEquals("private", a.opt("kind"))
        assertEquals("8123", a.opt("port"))
        assertEquals("Home", a.opt("name"))
        assertTrue(a.has("test") && a.has("stop-at-setup") && a.has("yes"))
        assertEquals(null, a.opt("test"))
    }

    @Test
    fun aMailSecretFlagWithNoValueBeforeAnotherOptionLeavesThatOptionAlone() {
        val a = HostCli.Args(listOf("setup", "--smtp-pass", "--kind", "private"))
        assertEquals(listOf("setup"), a.positional)
        assertEquals("private", a.opt("kind"))
        assertEquals(null, a.opt("smtp-pass"))
        val env = File(TestKit.tempDir(), "andvari.env")
        run("setup", "--test", "--stop-at-setup", "--env-file", env.path, "--smtp-pass", "--kind", "private")
        assertFalse(envLines(env).values.any { it.startsWith("--kind") })
    }

    @Test
    fun aMailSecretFlagBeforeASwitchLeavesTheSwitchActedOn() {
        val env = File(TestKit.tempDir(), "andvari.env")
        val code = run("setup", "--stop-at-setup", "--env-file", env.path, "--graph-client-secret", "--test").first
        assertEquals(0, code)
        assertFalse(envLines(env).values.any { it.startsWith("--test") })
    }

    @Test
    fun aMailSecretFlagBeforeAnOptionInTheEqualsFormLeavesThatOptionAlone() {
        val a = HostCli.Args(listOf("setup", "--smtp-pass", "--kind=private"))
        assertEquals("private", a.opt("kind"))
        assertEquals(null, a.opt("smtp-pass"))
        val env = File(TestKit.tempDir(), "andvari.env")
        run("setup", "--test", "--stop-at-setup", "--env-file", env.path, "--graph-client-secret", "--kind=private")
        assertFalse(envLines(env).values.any { it.startsWith("--kind") })
    }

    @Test
    fun aMailSecretThatOnlyBeginsLikeAnOptionIsWrittenAsGiven() {
        for (given in listOf("--kindly", "--test9")) {
            val env = File(TestKit.tempDir(), "andvari.env")
            assertEquals(0, run("setup", "--test", "--stop-at-setup", "--env-file", env.path, "--smtp-pass", given).first, given)
            assertEquals(given, envLines(env)["ANDVARI_SMTP_PASS"], given)
        }
    }

    @Test
    fun theKeyFlagAsTheLastArgumentIsRefusedLikeAnyOtherBadKey() {
        val env = File(TestKit.tempDir(), "andvari.env")
        val (code, out) = run("setup", "--test", "--stop-at-setup", "--env-file", env.path, "--recovery-pubkey")
        assertEquals(1, code, out)
        assertTrue(out.contains("--recovery-pubkey must be the recovery key's two parts, <x25519>.<mlkem>"), out)
        assertFalse(env.exists())
    }
}
