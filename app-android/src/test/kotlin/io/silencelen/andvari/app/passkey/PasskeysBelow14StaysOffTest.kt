package io.silencelen.andvari.app.passkey

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * scripts/passkeys-switch.sh keeps the passkey provider off below Android 14, in the plain check and in the closed-test
 * form alike. The provider service's `android:enabled` reads `bool/passkeys_enabled`, so each of its values is judged
 * with its own configuration: it may name `@bool/passkeys_switch` only in a configuration for Android 14 (v34) or later,
 * it is false in every other one, and the default configuration holds a value. The switch in the default configuration,
 * or in one such as night mode below Android 14, turns the provider on below Android 14; with no default value a device
 * below Android 14 may find none. Each such file is refused with the check's own line and exit 1.
 */
class PasskeysBelow14StaysOffTest {
    private val script: File = listOf(File("../scripts/passkeys-switch.sh"), File("scripts/passkeys-switch.sh")).firstOrNull { it.isFile }
        ?: error("scripts/passkeys-switch.sh is missing")

    private val dir: File = File("build/tmp/passkeys-below-14-cases").apply { mkdirs() }
        .let { Files.createTempDirectory(it.toPath(), "case").toFile() }

    /** How every refusal of the check begins on stderr; a shell error or a missing function never prints it. */
    private val refusing = "[passkeys_switch] refusing:"

    /** The switch, true in the default configuration and so in every one. */
    private val on = mapOf("values" to "true")

    private class Ran(val code: Int, val out: String, val err: String)

    private fun check(args: List<String>): Ran {
        val out = File.createTempFile("out", ".txt", dir)
        val err = File.createTempFile("err", ".txt", dir)
        val builder = ProcessBuilder(listOf("bash", script.absolutePath) + args).directory(dir).redirectOutput(out).redirectError(err)
        builder.environment().apply {
            clear()
            put("PATH", "/usr/bin:/bin")
            put("HOME", dir.absolutePath)
            for (name in listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")) System.getenv(name)?.let { put(name, it) }
        }
        val process = builder.start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("the check did not end within two minutes")
        }
        return Ran(process.exitValue(), out.readText(), err.readText())
    }

    /**
     * The check's answers for files whose `bool/passkeys_enabled` is [enabled], by how each was checked: the plain check
     * of an APK and of a bundle (switch on, no mark), and the closed-test form of a closed-test bundle (switch on, mark
     * true).
     */
    private fun answers(name: String, enabled: Map<String, String>): List<Pair<String, Ran>> {
        val closedTest = ClosedTestArtifacts.Module(switch = on, mark = mapOf("values" to "true"), enabled = enabled)
        return listOf(
            "the plain check of an APK" to check(listOf(PasskeysSwitchArtifacts.make(dir, "$name.apk", on, enabled).absolutePath)),
            "the plain check of a bundle" to check(listOf(PasskeysSwitchArtifacts.make(dir, "$name.aab", on, enabled).absolutePath)),
            "the closed-test form" to check(listOf(ClosedTestSeam.EXPECT_FLAG, ClosedTestArtifacts.aab(dir, "$name-closed.aab", closedTest).absolutePath)),
        )
    }

    /** Every check refuses, exit 1, with its own refusal line, saying [why]. */
    private fun assertRefused(name: String, enabled: Map<String, String>, why: String) {
        for ((how, ran) in answers(name, enabled)) {
            assertEquals(1, ran.code, "$how refuses $enabled: ${ran.out}${ran.err}")
            assertTrue(refusing in ran.err, "$how says it refuses: ${ran.err}")
            assertTrue(why in ran.err, "$how says why: ${ran.err}")
        }
    }

    /** Every check answers yes. */
    private fun assertPasses(name: String, enabled: Map<String, String>) {
        for ((how, ran) in answers(name, enabled)) assertEquals(0, ran.code, "$how passes $enabled: ${ran.out}${ran.err}")
    }

    @Test
    fun theSwitchInTheDefaultConfiguration_isRefused() {
        assertRefused(
            "in-default",
            mapOf("values" to "@bool/passkeys_switch"),
            "bool/passkeys_enabled is @bool/passkeys_switch in configuration (), which is not v34 or later",
        )
    }

    @Test
    fun theSwitchFromAndroid14WithNoDefaultValue_isRefused() {
        assertRefused(
            "no-default",
            mapOf("values-v34" to "@bool/passkeys_switch"),
            "bool/passkeys_enabled has no value in the default configuration",
        )
    }

    @Test
    fun theSwitchAtNightBelowAndroid14_isRefused() {
        assertRefused(
            "night",
            mapOf("values" to "false", "values-night" to "@bool/passkeys_switch"),
            "bool/passkeys_enabled is @bool/passkeys_switch in configuration (night",
        )
    }

    @Test
    fun theAppsOwnValues_pass() {
        assertPasses("app", PasskeysSwitchArtifacts.APP_ENABLED)
    }

    @Test
    fun theSwitchAtNightFromAndroid14_passes() {
        assertPasses("night-v34", mapOf("values" to "false", "values-night-v34" to "@bool/passkeys_switch"))
    }
}
