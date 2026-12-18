package io.silencelen.andvari.app.passkey

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * scripts/passkeys-switch.sh and the closed-test bundle.
 *
 * The plain check (`passkeys-switch.sh <file>`, `passkeys_switch_on <file>`), which the public APK road and every
 * release check run, refuses any APK or bundle that carries the closed-test mark at all, with any value, in any
 * configuration, under any resource type, in any module: so a closed-test bundle can never pass for a release.
 *
 * The closed-test form (`passkeys-switch.sh <EXPECT_FLAG> <file.aab>`, and its function for callers that source the
 * file) answers yes only for an app bundle whose every module has the switch on and the mark true in every
 * configuration, with the provider's manifest as the app has it, and refuses everything else: an ordinary release (switch
 * on, no mark), an older build with the switch off, an APK, a file that is no plain zip, a file it cannot read, a missing
 * tool. Every refusal is the check's own: its refusal line on stderr, never a shell error or a missing function.
 */
class ClosedTestSwitchCheckTest {
    private val script: File = listOf(File("../scripts/passkeys-switch.sh"), File("scripts/passkeys-switch.sh")).firstOrNull { it.isFile }
        ?: error("scripts/passkeys-switch.sh is missing")

    private val dir: File = File("build/tmp/closed-test-switch-cases").apply { mkdirs() }
        .let { Files.createTempDirectory(it.toPath(), "case").toFile() }

    private val flag = ClosedTestSeam.EXPECT_FLAG
    private val mark = ClosedTestSeam.MARK

    /** How every refusal of the check begins on stderr; a shell error or a missing function never prints it. */
    private val refusing = "[passkeys_switch] refusing:"

    private class Ran(val code: Int, val out: String, val err: String)

    private fun shell(shell: String, args: List<String>, env: Map<String, String> = emptyMap()): Ran {
        val out = File.createTempFile("out", ".txt", dir)
        val err = File.createTempFile("err", ".txt", dir)
        val builder = ProcessBuilder(listOf(shell) + args).directory(dir).redirectOutput(out).redirectError(err)
        builder.environment().apply {
            clear()
            put("PATH", "/usr/bin:/bin")
            put("HOME", dir.absolutePath)
            for (name in listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")) System.getenv(name)?.let { put(name, it) }
            putAll(env)
        }
        val process = builder.start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("the check did not end within two minutes")
        }
        return Ran(process.exitValue(), out.readText(), err.readText())
    }

    /** The plain check, as the public road runs it. */
    private fun plainCheck(file: File): Ran = shell("bash", listOf(script.absolutePath, file.absolutePath))

    /** The closed-test form. */
    private fun closed(file: File, sh: String = "bash", env: Map<String, String> = emptyMap()): Ran =
        shell(sh, listOf(script.absolutePath, flag, file.absolutePath), env)

    /** The plain check said no, and said it because of the mark. */
    private fun assertPlainCheckRefusesTheMark(ran: Ran, how: String) {
        assertEquals(1, ran.code, "$how: the plain check refuses the file: ${ran.err}")
        assertTrue(refusing in ran.err, "$how: it says it refuses: ${ran.err}")
        assertTrue(mark in ran.err, "$how: it names the mark: ${ran.err}")
    }

    /**
     * The closed-test form said no, as a refusal of the file and not of its own command line: it was read in this form
     * (no usage refusal), and it says why on stderr.
     */
    private fun assertClosedRefused(ran: Ran, how: String) {
        assertEquals(1, ran.code, "$how: the closed-test form refuses the file: ${ran.err}")
        assertTrue(refusing in ran.err, "$how: it says it refuses: ${ran.err}")
        assertFalse("exactly one file" in ran.err || "usage:" in ran.err, "$how: refused for the file, not as an unknown command line: ${ran.err}")
    }

    // ---- The plain check refuses the mark -----------------------------------------------------------------------------

    @Test
    fun thePlainCheck_refusesTheClosedTestBundle() {
        assertPlainCheckRefusesTheMark(plainCheck(ClosedTestArtifacts.aab(dir, "closed.aab", ClosedTestArtifacts.CLOSED)), "the closed-test bundle")
        assertPlainCheckRefusesTheMark(plainCheck(ClosedTestArtifacts.apk(dir, "closed.apk", ClosedTestArtifacts.CLOSED)), "an APK like it")
    }

    /**
     * The mark refuses on its own, whatever the switch says and whatever the mark's value: a bundle or APK with the switch
     * on everywhere that carries the mark, true or false, is refused. Only a file with no mark at all can pass.
     */
    @Test
    fun thePlainCheck_refusesTheMarkWithTheSwitchOnAndAnyValue() {
        val onEverywhere = mapOf("values" to "true", "values-v34" to "true")
        for (value in listOf("true", "false")) {
            val module = ClosedTestArtifacts.Module(switch = onEverywhere, mark = mapOf("values" to value))
            assertPlainCheckRefusesTheMark(plainCheck(ClosedTestArtifacts.aab(dir, "mark-$value.aab", module)), "a bundle, switch on, mark $value")
            assertPlainCheckRefusesTheMark(plainCheck(ClosedTestArtifacts.apk(dir, "mark-$value.apk", module)), "an APK, switch on, mark $value")
        }
        val plain = plainCheck(ClosedTestArtifacts.aab(dir, "no-mark.aab", ClosedTestArtifacts.Module(switch = onEverywhere)))
        assertEquals(0, plain.code, "the same bundle without the mark passes: ${plain.err}")
    }

    /**
     * The mark is found wherever it is: false by default and true from Android 14 on; under another resource type than
     * bool; in a second module of a bundle whose base is ordinary.
     */
    @Test
    fun thePlainCheck_findsTheMarkInAnyConfigurationTypeOrModule() {
        val onEverywhere = mapOf("values" to "true", "values-v34" to "true")
        val v34 = ClosedTestArtifacts.Module(switch = onEverywhere, mark = mapOf("values" to "false", "values-v34" to "true"))
        assertPlainCheckRefusesTheMark(plainCheck(ClosedTestArtifacts.aab(dir, "mark-v34.aab", v34)), "the mark true from Android 14 only")
        for ((type, value) in listOf("string" to "true", "integer" to "1")) {
            val typed = ClosedTestArtifacts.Module(switch = onEverywhere, mark = mapOf("values" to value), markType = type)
            assertPlainCheckRefusesTheMark(plainCheck(ClosedTestArtifacts.aab(dir, "mark-$type.aab", typed)), "the mark as a $type")
            assertPlainCheckRefusesTheMark(plainCheck(ClosedTestArtifacts.apk(dir, "mark-$type.apk", typed)), "the mark as a $type, in an APK")
        }
        val second = ClosedTestArtifacts.aab(
            dir, "mark-feature.aab",
            mapOf("base" to ClosedTestArtifacts.ORDINARY, "feature" to ClosedTestArtifacts.Module(switch = mapOf("values" to "true"), mark = mapOf("values" to "true"))),
        )
        assertPlainCheckRefusesTheMark(plainCheck(second), "the mark in a second module only")
    }

    /** Signed as a release is signed, the closed-test APK is still refused by the plain check. */
    @Test
    fun thePlainCheck_refusesASignedFileWithTheMark() {
        val module = ClosedTestArtifacts.Module(switch = mapOf("values" to "true"), mark = mapOf("values" to "true"))
        val signed = PasskeysSwitchArtifacts.signed(dir, ClosedTestArtifacts.apk(dir, "unsigned-mark.apk", module), "signed-mark.apk")
        assertPlainCheckRefusesTheMark(plainCheck(signed), "a signed APK with the mark")
    }

    /** Sourced for its functions, the plain check refuses the closed-test bundle by its return code; the caller goes on. */
    @Test
    fun thePlainFunction_refusesTheClosedTestBundleWithoutEndingItsCaller() {
        val caller = File(dir, "plain-caller.sh").apply {
            writeText(
                "set -euo pipefail\nPASSKEYS_SWITCH_LIB_ONLY=1\nsource \"\$1\"\n" +
                    "if passkeys_switch_on \"\$2\"; then echo answer=on; else echo answer=refused; fi\necho caller-goes-on\n",
            )
        }
        val closedBundle = ClosedTestArtifacts.aab(dir, "fn-closed.aab", ClosedTestArtifacts.CLOSED)
        val ran = shell("bash", listOf(caller.absolutePath, script.absolutePath, closedBundle.absolutePath))
        assertEquals(0, ran.code, ran.err)
        assertTrue("answer=refused" in ran.out && "caller-goes-on" in ran.out, ran.out)
        assertTrue(refusing in ran.err && mark in ran.err, "the function itself refuses, naming the mark: ${ran.err}")
        val ordinary = shell("bash", listOf(caller.absolutePath, script.absolutePath, ClosedTestArtifacts.aab(dir, "fn-ordinary.aab", ClosedTestArtifacts.ORDINARY).absolutePath))
        assertTrue("answer=on" in ordinary.out && "caller-goes-on" in ordinary.out, "the same function says yes to an ordinary release: ${ordinary.out}${ordinary.err}")
    }

    // ---- The closed-test form -----------------------------------------------------------------------------------------

    /** The closed-test bundle passes the closed-test form, run by bash or sh. */
    @Test
    fun theClosedTestForm_passesTheClosedTestBundle() {
        val bundle = ClosedTestArtifacts.aab(dir, "pass-closed.aab", ClosedTestArtifacts.CLOSED)
        for (sh in listOf("bash", "sh")) {
            val ran = closed(bundle, sh)
            assertEquals(0, ran.code, "$sh: the closed-test bundle passes: ${ran.err}")
        }
    }

    /**
     * The mirror cases: an ordinary release (switch on, no mark) and an older build (switch off, no mark) are no
     * closed-test bundle; nor is one with the mark false, the mark and the switch off, or the mark as another type.
     */
    @Test
    fun theClosedTestForm_refusesEveryOtherBuild() {
        val cases = mapOf(
            "an ordinary release: switch on, no mark" to ClosedTestArtifacts.ORDINARY,
            "an older build: switch off, no mark" to ClosedTestArtifacts.Module(switch = mapOf("values" to "false")),
            "switch off, mark true" to ClosedTestArtifacts.Module(switch = mapOf("values" to "false"), mark = mapOf("values" to "true")),
            "switch on, mark false" to ClosedTestArtifacts.Module(switch = mapOf("values" to "true"), mark = mapOf("values" to "false")),
            "switch on, mark a string" to ClosedTestArtifacts.Module(switch = mapOf("values" to "true"), mark = mapOf("values" to "true"), markType = "string"),
        )
        for ((index, case) in cases.entries.withIndex()) {
            assertClosedRefused(closed(ClosedTestArtifacts.aab(dir, "other-$index.aab", case.value)), case.key)
        }
    }

    /** On and true in every configuration, or it is refused: a switch or a mark that is false in one folder is not on. */
    @Test
    fun theClosedTestForm_refusesASwitchOrMarkOffInOneConfiguration() {
        val cases = mapOf(
            "switch off by default, on from Android 14" to ClosedTestArtifacts.Module(
                switch = mapOf("values" to "false", "values-v34" to "true"), mark = mapOf("values" to "true"),
            ),
            "switch on by default, off from Android 14" to ClosedTestArtifacts.Module(
                switch = mapOf("values" to "true", "values-v34" to "false"), mark = mapOf("values" to "true"),
            ),
            "mark false by default, true from Android 14" to ClosedTestArtifacts.Module(
                switch = mapOf("values" to "true"), mark = mapOf("values" to "false", "values-v34" to "true"),
            ),
        )
        for ((index, case) in cases.entries.withIndex()) {
            assertClosedRefused(closed(ClosedTestArtifacts.aab(dir, "partial-$index.aab", case.value)), case.key)
        }
    }

    /**
     * Passkeys are on only when the provider follows the switch: a manifest whose provider is off by its own value, or a
     * `passkeys_enabled` that is false from Android 14 on, is refused even with the switch on and the mark true.
     */
    @Test
    fun theClosedTestForm_refusesAProviderThatDoesNotFollowTheSwitch() {
        val serviceOff = ClosedTestArtifacts.Module(switch = mapOf("values" to "true"), mark = mapOf("values" to "true"), serviceEnabled = "false")
        assertClosedRefused(closed(ClosedTestArtifacts.aab(dir, "service-off.aab", serviceOff)), "the provider off in the manifest")
        val enabledOff = ClosedTestArtifacts.Module(
            switch = mapOf("values" to "true"), mark = mapOf("values" to "true"), enabled = mapOf("values" to "false", "values-v34" to "false"),
        )
        assertClosedRefused(closed(ClosedTestArtifacts.aab(dir, "enabled-off.aab", enabledOff)), "passkeys_enabled false from Android 14 on")
    }

    /** Every module of the bundle is a closed-test module, or the bundle is refused. */
    @Test
    fun theClosedTestForm_refusesABundleWithAModuleThatIsNotClosedTest() {
        val mixed = ClosedTestArtifacts.aab(dir, "mixed.aab", mapOf("base" to ClosedTestArtifacts.CLOSED, "feature" to ClosedTestArtifacts.ORDINARY))
        assertClosedRefused(closed(mixed), "a closed-test base beside an ordinary module")
        val both = closed(ClosedTestArtifacts.aab(dir, "both.aab", mapOf("base" to ClosedTestArtifacts.CLOSED, "feature" to ClosedTestArtifacts.CLOSED)))
        assertEquals(0, both.code, "two closed-test modules pass: ${both.err}")
    }

    /** The closed test takes an app bundle only: an APK, even one with the switch on and the mark true, is refused. */
    @Test
    fun theClosedTestForm_refusesAnApk() {
        assertClosedRefused(closed(ClosedTestArtifacts.apk(dir, "closed-form.apk", ClosedTestArtifacts.CLOSED)), "an APK with the switch on and the mark true")
    }

    /**
     * The closed-test form reads only plain zips, as the plain check does. unzip names an entry by its Unicode Path field
     * where Play's own reader takes the header's name, so an ordinary bundle could show unzip a closed-test table while
     * Play installs the ordinary one: refused before anything is read, as is any file with a Unicode Comment field.
     */
    @Test
    fun theClosedTestForm_refusesAFileThatIsNoPlainZip() {
        val ordinary = PasskeysSwitchArtifacts.entries(ClosedTestArtifacts.aab(dir, "zip-ordinary.aab", ClosedTestArtifacts.ORDINARY))
        val closedEntries = PasskeysSwitchArtifacts.entries(ClosedTestArtifacts.aab(dir, "zip-closed.aab", ClosedTestArtifacts.CLOSED))
        val table = "base/resources.pb"
        val closedTable = closedEntries.single { it.name == table }.bytes
        val upath = { header: String, name: String -> PasskeysSwitchArtifacts.unicodeField(0x7075, header, name) }
        val swap = ordinary.map { if (it.name == table) PasskeysSwitchArtifacts.Entry(table, it.bytes, upath(table, "base/assets/q")) else it } +
            PasskeysSwitchArtifacts.Entry("base/assets/p", closedTable, upath("base/assets/p", table))
        assertClosedRefused(closed(PasskeysSwitchArtifacts.zip(dir, "swap.aab", swap)), "an ordinary table and a closed-test table swapped by Unicode Path")
        val comment = closedEntries + PasskeysSwitchArtifacts.Entry("base/assets/c", byteArrayOf(1), PasskeysSwitchArtifacts.unicodeField(0x6375, "", "c"))
        assertClosedRefused(closed(PasskeysSwitchArtifacts.zip(dir, "comment.aab", comment)), "a closed-test bundle with a Unicode Comment field")
        val plain = closed(PasskeysSwitchArtifacts.zip(dir, "plain-closed.aab", closedEntries))
        assertEquals(0, plain.code, "the closed-test bundle written again as a plain zip passes: ${plain.err}")
    }

    /** Whatever cannot be read is refused: no file, a text file named .aab, a name like an option or a pattern. */
    @Test
    fun theClosedTestForm_refusesWhatItCannotRead() {
        assertClosedRefused(closed(File(dir, "absent.aab")), "no file")
        assertClosedRefused(closed(File(dir, "text.aab").apply { writeText("not a bundle\n") }), "a text file named .aab")
        val bundle = ClosedTestArtifacts.aab(dir, "named.aab", ClosedTestArtifacts.CLOSED)
        for (name in listOf("b[1].aab", "-x.aab")) {
            val odd = bundle.copyTo(File(dir, name))
            val ran = shell("bash", listOf(script.absolutePath, flag, odd.name))
            assertEquals(1, ran.code, "'$name' is refused, though it holds a closed-test bundle: ${ran.out}${ran.err}")
            assertTrue(refusing in ran.err && "file name" in ran.err, "'$name': refused for its name: ${ran.err}")
        }
    }

    /** No aapt2 that works means no yes: a stand-in that fails, and one that answers nothing and exits 0. */
    @Test
    fun theClosedTestForm_neverPassesWithoutAWorkingAapt2() {
        val bundle = ClosedTestArtifacts.aab(dir, "tools.aab", ClosedTestArtifacts.CLOSED)
        for ((name, body) in listOf("failing" to "exit 2", "silent" to "exit 0")) {
            val sdk = File(dir, "sdk-$name/build-tools/99.0.0").apply { mkdirs() }
            File(sdk, "aapt2").apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
            val ran = closed(bundle, env = mapOf("ANDROID_HOME" to sdk.parentFile.parentFile.absolutePath))
            assertEquals(1, ran.code, "a $name aapt2: refused: ${ran.out}${ran.err}")
            assertTrue(refusing in ran.err, "a $name aapt2: the check's own refusal: ${ran.err}")
        }
    }

    /**
     * The command line of the closed-test form is exact: the flag first, then one file. Anything else, given a
     * closed-test bundle, is never a yes: the flag after the file, the flag twice, two files, the flag joined to its
     * file with '=', the flag alone.
     */
    @Test
    fun theClosedTestForm_takesExactlyTheFlagThenOneFile() {
        val bundle = ClosedTestArtifacts.aab(dir, "exact.aab", ClosedTestArtifacts.CLOSED).absolutePath
        val lines = listOf(
            listOf(bundle, flag),
            listOf(flag, flag, bundle),
            listOf(flag, bundle, bundle),
            listOf("$flag=$bundle"),
            listOf(flag),
            listOf(flag.uppercase(), bundle),
            listOf(flag.removePrefix("-"), bundle),
        )
        for (args in lines) {
            val ran = shell("bash", listOf(script.absolutePath) + args)
            assertNotEquals(0, ran.code, "${args.joinToString(" ")}: no yes: ${ran.out}")
            assertTrue(refusing in ran.err, "${args.joinToString(" ")}: the check's own refusal: ${ran.err}")
        }
    }

    /**
     * For callers that source the file (PASSKEYS_SWITCH_LIB_ONLY=1, not exported), the closed-test function answers by its
     * return code and never ends the caller: yes for the closed-test bundle, no for an ordinary release.
     */
    @Test
    fun theClosedTestFunction_answersWithoutEndingItsCaller() {
        val caller = File(dir, "closed-caller.sh").apply {
            writeText(
                "set -euo pipefail\nPASSKEYS_SWITCH_LIB_ONLY=1\nsource \"\$1\"\n" +
                    "if ${ClosedTestSeam.EXPECT_FUNCTION} \"\$2\"; then echo answer=closed; else echo answer=refused; fi\necho caller-goes-on\n",
            )
        }
        val yes = shell("bash", listOf(caller.absolutePath, script.absolutePath, ClosedTestArtifacts.aab(dir, "lib-closed.aab", ClosedTestArtifacts.CLOSED).absolutePath))
        assertTrue("answer=closed" in yes.out && "caller-goes-on" in yes.out, yes.out + yes.err)
        val no = shell("bash", listOf(caller.absolutePath, script.absolutePath, ClosedTestArtifacts.aab(dir, "lib-ordinary.aab", ClosedTestArtifacts.ORDINARY).absolutePath))
        assertTrue("answer=refused" in no.out && "caller-goes-on" in no.out, no.out + no.err)
        assertTrue(refusing in no.err, "the function itself refuses: ${no.err}")
    }

    /** The plain check passes an ordinary build, a bundle or an APK with the switch on and no mark. */
    @Test
    fun thePlainCheck_stillPassesAnOrdinaryBuild() {
        for (file in listOf(ClosedTestArtifacts.aab(dir, "ordinary.aab", ClosedTestArtifacts.ORDINARY), ClosedTestArtifacts.apk(dir, "ordinary.apk", ClosedTestArtifacts.ORDINARY))) {
            val ran = plainCheck(file)
            assertEquals(0, ran.code, "${file.name}: ${ran.err}")
        }
        val older = plainCheck(ClosedTestArtifacts.aab(dir, "switch-off.aab", ClosedTestArtifacts.Module(switch = mapOf("values" to "false"))))
        assertEquals(1, older.code, "an older build with the switch off is refused: ${older.err}")
        assertTrue(refusing in older.err && "not proved on" in older.err, "refused as not on: ${older.err}")
    }
}
