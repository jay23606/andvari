package io.silencelen.andvari.app.passkey

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * scripts/passkeys-switch.sh reads the passkeys switch out of a built APK or app bundle with the Android SDK's aapt2 and
 * answers yes (exit 0) only when it proves the provider on: the switch on in every configuration, the provider following
 * it (off below Android 14), and no closed-test mark. It refuses a file with the switch off anywhere, and what it cannot
 * prove on: a file without the switch, a file that is no APK or bundle. Release scripts run it as a command or source it
 * and call `passkeys_switch_on <file>`; either way it says why it refuses.
 */
class PasskeysSwitchCheckTest {
    private val script: File = listOf(File("../scripts/passkeys-switch.sh"), File("scripts/passkeys-switch.sh")).firstOrNull { it.isFile }
        ?: error("scripts/passkeys-switch.sh is missing")

    private val dir: File = File("build/tmp/passkeys-switch-cases").apply { mkdirs() }
        .let { Files.createTempDirectory(it.toPath(), "case").toFile() }

    private class Ran(val code: Int, val out: String, val err: String)

    private fun bash(args: List<String>): Ran = shell("bash", args)

    private fun shell(shell: String, args: List<String>, path: String = "/usr/bin:/bin", env: Map<String, String> = emptyMap()): Ran {
        val out = File.createTempFile("out", ".txt", dir)
        val err = File.createTempFile("err", ".txt", dir)
        val builder = ProcessBuilder(listOf(shell) + args).directory(dir).redirectOutput(out).redirectError(err)
        builder.environment().apply {
            clear()
            put("PATH", path)
            put("HOME", dir.absolutePath)
            for (name in listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")) System.getenv(name)?.let { put(name, it) }
            putAll(env)
        }
        val process = builder.start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("the check did not end within a minute")
        }
        return Ran(process.exitValue(), out.readText(), err.readText())
    }

    private fun check(file: File): Ran = bash(listOf(script.absolutePath, file.absolutePath))

    /** How every refusal of the check begins on stderr; a shell error or a missing function never prints it. */
    private val refusing = "[passkeys_switch] refusing:"

    private fun assertRefused(ran: Ran, how: String) {
        assertNotEquals(0, ran.code, "$how: the check says no")
        assertTrue(refusing in ran.err, "$how: the check itself says why: ${ran.err}")
    }

    @Test
    fun anApkWithTheSwitchOn_passes() {
        val apk = PasskeysSwitchArtifacts.make(dir, "on.apk", mapOf("values" to "true", "values-v34" to "true"))
        val ran = check(apk)
        assertEquals(0, ran.code, "on in every configuration: ${ran.err}")
    }

    @Test
    fun anApkWithTheSwitchOff_isRefused() {
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "off.apk", mapOf("values" to "false"))), "off")
    }

    @Test
    fun anApkWithTheSwitchOffInOneConfigurationOnly_isRefused() {
        val apk = PasskeysSwitchArtifacts.make(dir, "off-v34.apk", mapOf("values" to "true", "values-v34" to "false"))
        assertRefused(check(apk), "off from Android 14 only")
    }

    @Test
    fun anApkWithoutTheSwitch_isRefused() {
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "none.apk", emptyMap())), "no switch in the file")
    }

    @Test
    fun anAppBundleIsReadToo() {
        val on = check(PasskeysSwitchArtifacts.make(dir, "on.aab", mapOf("values" to "true", "values-v34" to "true")))
        assertEquals(0, on.code, "a bundle with the switch on: ${on.err}")
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "off.aab", mapOf("values" to "true", "values-v34" to "false"))), "a bundle with it off")
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "none.aab", emptyMap())), "a bundle without it")
    }

    @Test
    fun whatIsNoApkOrBundle_isRefused() {
        val text = File(dir, "text.apk").apply { writeText("not an apk\n") }
        assertRefused(check(text), "a text file named .apk")
        val zip = File(dir, "other.zip").apply { writeText("not a zip\n") }
        assertRefused(check(zip), "neither .apk nor .aab")
        assertRefused(check(File(dir, "absent.apk")), "no file at all")
    }

    /**
     * Sourced into a script under `set -euo pipefail` that first sets PASSKEYS_SWITCH_LIB_ONLY=1, the file only defines;
     * the function answers by its exit code and the caller goes on.
     */
    @Test
    fun theFunctionAnswersWithoutEndingTheScriptThatCallsIt() {
        val caller = File(dir, "caller.sh").apply {
            writeText(
                "set -euo pipefail\n" +
                    "PASSKEYS_SWITCH_LIB_ONLY=1\n" +
                    "source \"\$1\"\n" +
                    "if passkeys_switch_on \"\$2\"; then echo answer=on; else echo answer=refused; fi\n" +
                    "echo caller-goes-on\n",
            )
        }
        val off = bash(listOf(caller.absolutePath, script.absolutePath, PasskeysSwitchArtifacts.make(dir, "f-off.apk", mapOf("values" to "false")).absolutePath))
        assertEquals(0, off.code, off.err)
        assertTrue("answer=refused" in off.out && "caller-goes-on" in off.out, off.out)
        assertTrue(refusing in off.err && "not proved on" in off.err, off.err)
        val on = bash(listOf(caller.absolutePath, script.absolutePath, PasskeysSwitchArtifacts.make(dir, "f-on.apk", mapOf("values" to "true")).absolutePath))
        assertTrue("answer=on" in on.out && "caller-goes-on" in on.out, on.out + on.err)
    }

    /**
     * The manifest switches the provider on through `bool/passkeys_enabled`, so that value is read as well, each value
     * with its own configuration: false in any configuration, `@bool/passkeys_switch` only in one for Android 14 or later
     * (v34 or more), a value in the default configuration, and the switch in at least one.
     */
    @Test
    fun anApkWithTheSwitchOnButAProviderThatDoesNotFollowIt_isRefused() {
        val on = mapOf("values" to "true")
        val trueFrom14 = PasskeysSwitchArtifacts.make(dir, "enabled-v34.apk", on, enabled = mapOf("values" to "false", "values-v34" to "true"))
        assertRefused(check(trueFrom14), "passkeys_enabled true from Android 14 instead of the switch")
        val onEverywhere = PasskeysSwitchArtifacts.make(dir, "enabled.apk", on, enabled = mapOf("values" to "true"))
        assertRefused(check(onEverywhere), "passkeys_enabled true below Android 14 too")
        val otherBool = PasskeysSwitchArtifacts.make(dir, "enabled-other.apk", on, enabled = mapOf("values" to "false", "values-v34" to "@bool/another_switch"))
        assertRefused(check(otherBool), "passkeys_enabled names another bool")
        val neverOn = PasskeysSwitchArtifacts.make(dir, "enabled-off.apk", on, enabled = mapOf("values" to "false", "values-v34" to "false"))
        assertRefused(check(neverOn), "passkeys_enabled false from Android 14 on, so the provider never follows the switch")
        val aabTrue = PasskeysSwitchArtifacts.make(dir, "enabled-v34.aab", on, enabled = mapOf("values" to "false", "values-v34" to "true"))
        assertRefused(check(aabTrue), "a bundle with passkeys_enabled true from Android 14 instead of the switch")
    }

    /** The provider service's own `android:enabled` in the manifest must name `bool/passkeys_enabled`, as the app's does. */
    @Test
    fun anApkWhoseProviderServiceDoesNotFollowTheSwitch_isRefused() {
        val on = mapOf("values" to "true")
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "service-true.apk", on, serviceEnabled = "true")), "android:enabled true")
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "service-default.apk", on, serviceEnabled = null)), "no android:enabled")
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "service-other.apk", on, serviceEnabled = "@bool/another_switch")), "android:enabled names another bool")
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "service-true.aab", on, serviceEnabled = "true")), "a bundle's android:enabled true")
        assertRefused(check(PasskeysSwitchArtifacts.make(dir, "service-false.apk", on, serviceEnabled = "false")), "android:enabled false")
        val follows = check(PasskeysSwitchArtifacts.make(dir, "service-follows.apk", on, serviceEnabled = PasskeysSwitchArtifacts.APP_SERVICE_ENABLED))
        assertEquals(0, follows.code, "android:enabled names bool/passkeys_enabled: ${follows.err}")
    }

    /**
     * A folder for the PATH that holds a link to each program the check runs, except those named in [leave]; each one
     * named in [failing] is a stand-in that exits 2 instead.
     */
    private fun tools(leave: Set<String> = emptySet(), failing: Set<String> = emptySet()): File {
        val bin = Files.createTempDirectory(dir.toPath(), "bin").toFile()
        for (name in listOf("sh", "bash", "ls", "sort", "tail", "mktemp", "rm", "mkdir", "tr", "awk", "unzip", "zip")) {
            if (name in leave) continue
            val at = File(bin, name)
            if (name in failing) {
                at.writeText("#!/bin/sh\nexit 2\n")
                at.setExecutable(true)
                continue
            }
            val real = listOf("/usr/bin", "/bin").map { File(it, name) }.firstOrNull { it.canExecute() } ?: error("no $name in /usr/bin or /bin")
            Files.createSymbolicLink(at.toPath(), real.toPath())
        }
        return bin
    }

    /** An SDK folder whose only aapt2 is a stand-in that exits 2. */
    private fun failingAapt2(): File {
        val sdk = Files.createTempDirectory(dir.toPath(), "sdk").toFile()
        File(sdk, "build-tools/99.0.0").mkdirs()
        File(sdk, "build-tools/99.0.0/aapt2").apply { writeText("#!/bin/sh\nexit 2\n"); setExecutable(true) }
        return sdk
    }

    /**
     * A missing or failing awk, unzip or aapt2 never lets a file through, whatever its switch, and a missing or failing
     * zip never lets a bundle through: run as a command or sourced (with errexit), by bash or sh, the check refuses or
     * ends its caller, with its own refusal line, and never answers on. With every program in place the same folder of
     * links lets a file with the switch on pass, so each road is the one tool.
     */
    @Test
    fun aMissingOrFailingAwkUnzipZipOrAapt2_neverLetsAFileThrough() {
        val off = PasskeysSwitchArtifacts.make(dir, "tool-off.apk", mapOf("values" to "false"))
        val onFile = PasskeysSwitchArtifacts.make(dir, "tool-on.apk", mapOf("values" to "true"))
        val bundle = PasskeysSwitchArtifacts.make(dir, "tool-on.aab", mapOf("values" to "true"))
        val emptySdk = Files.createTempDirectory(dir.toPath(), "nosdk").toFile()
        val everything = tools()
        for (file in listOf(onFile, bundle)) {
            val passes = shell("bash", listOf(script.absolutePath, file.absolutePath), everything.absolutePath)
            assertEquals(0, passes.code, "every program in place, ${file.name}: ${passes.err}")
        }
        val sdkHomes = { sdk: File -> mapOf("ANDROID_HOME" to sdk.absolutePath, "ANDROID_SDK_ROOT" to sdk.absolutePath) }
        val roads = listOf(
            Triple("no awk", tools(leave = setOf("awk")), emptyMap()),
            Triple("an awk that exits 2", tools(failing = setOf("awk")), emptyMap()),
            Triple("no unzip", tools(leave = setOf("unzip")), emptyMap()),
            Triple("an unzip that exits 2", tools(failing = setOf("unzip")), emptyMap()),
            // With no ls the build-tools folders cannot be listed, so no aapt2 is found in any SDK folder.
            Triple("no aapt2 to be found", tools(leave = setOf("ls")), sdkHomes(emptySdk)),
            Triple("an aapt2 that exits 2", everything, sdkHomes(failingAapt2())),
        )
        for ((road, bin, env) in roads) {
            for (sh in listOf("bash", "sh")) {
                for (file in listOf(off, onFile, bundle)) {
                    val how = "$road, $sh, ${file.name}"
                    assertRefused(shell(sh, listOf(script.absolutePath, file.absolutePath), bin.absolutePath, env), "$how, as a command")
                    val caller = File(dir, "tool-caller.sh").apply {
                        writeText("set -eu\nPASSKEYS_SWITCH_LIB_ONLY=1\n. \"\$1\"\nif passkeys_switch_on \"\$2\"; then echo answer=on; else echo answer=refused; fi\n")
                    }
                    val sourced = shell(sh, listOf(caller.absolutePath, script.absolutePath, file.absolutePath), bin.absolutePath, env)
                    assertTrue("answer=on" !in sourced.out, "$how, sourced: ${sourced.out}${sourced.err}")
                    assertTrue(
                        ("answer=refused" in sourced.out || sourced.code != 0) && refusing in sourced.err,
                        "$how, sourced, the check itself refuses or ends its caller: ${sourced.out}${sourced.err}",
                    )
                }
            }
        }
        // zip gathers a bundle's modules and an APK needs none: with no zip, or a zip that exits 2, an APK with the switch
        // on still passes, and a bundle with it on is refused.
        for ((road, bin) in listOf("no zip" to tools(leave = setOf("zip")), "a zip that exits 2" to tools(failing = setOf("zip")))) {
            for (sh in listOf("bash", "sh")) {
                val apk = shell(sh, listOf(script.absolutePath, onFile.absolutePath), bin.absolutePath)
                assertEquals(0, apk.code, "$road, $sh, ${onFile.name} needs no zip: ${apk.err}")
                val how = "$road, $sh, ${bundle.name}"
                assertRefused(shell(sh, listOf(script.absolutePath, bundle.absolutePath), bin.absolutePath), "$how, as a command")
                val sourced = shell(sh, listOf(File(dir, "tool-caller.sh").absolutePath, script.absolutePath, bundle.absolutePath), bin.absolutePath)
                assertTrue("answer=on" !in sourced.out, "$how, sourced: ${sourced.out}${sourced.err}")
                assertTrue(
                    ("answer=refused" in sourced.out || sourced.code != 0) && refusing in sourced.err,
                    "$how, sourced, the check itself refuses or ends its caller: ${sourced.out}${sourced.err}",
                )
            }
        }
        // With every program in place the same caller says yes to the on file: the function it calls exists.
        val sourcedOn = shell("bash", listOf(File(dir, "tool-caller.sh").absolutePath, script.absolutePath, onFile.absolutePath), everything.absolutePath)
        assertTrue("answer=on" in sourcedOn.out, "every program in place, sourced: ${sourcedOn.out}${sourcedOn.err}")
    }

    /**
     * unzip reads the name of the file it is given as a pattern, and reads it as it is only when nothing matches. So a
     * bundle with the switch off named b[1].aab, beside one with it on named b1.aab, would be read as the one beside it.
     * A file name holding [ ] * ? or a backslash is refused before any tool reads it.
     */
    @Test
    fun aBundleNamedLikeAPatternBesideAnOnOne_isRefused() {
        val on = mapOf("values" to "true", "values-v34" to "true")
        val sibling = PasskeysSwitchArtifacts.make(dir, "b1.aab", on)
        assertEquals(0, check(sibling).code, "the bundle with the switch on, by its own name")
        val off = PasskeysSwitchArtifacts.make(dir, "b[1].aab", mapOf("values" to "false"))
        for (sh in listOf("bash", "sh")) {
            val ran = shell(sh, listOf(script.absolutePath, off.absolutePath))
            assertRefused(ran, "$sh, b[1].aab with the switch off, beside b1.aab with it on")
            assertTrue("file name" in ran.err, "$sh, refused for its name: ${ran.err}")
        }
    }

    /**
     * The check takes one file. Two names, an empty file, a path holding a character unzip reads as a pattern (in the
     * file's name or in a folder's), or a name that starts with a dash (which a tool would read as an option) are each
     * refused, though each file is on; the pattern and dash cases run under bash and sh.
     */
    @Test
    fun twoNamesAnEmptyFileAPatternCharacterOrALeadingDash_areRefused() {
        val on = mapOf("values" to "true", "values-v34" to "true")
        val one = PasskeysSwitchArtifacts.make(dir, "one.apk", on)
        val two = PasskeysSwitchArtifacts.make(dir, "two.apk", on)
        val both = bash(listOf(script.absolutePath, one.absolutePath, two.absolutePath))
        assertEquals(2, both.code, "two names: ${both.err}")
        assertTrue("exactly one file" in both.err, both.err)
        for (name in listOf("empty.apk", "empty.aab")) assertRefused(check(File(dir, name).apply { writeBytes(ByteArray(0)) }), "an empty $name")
        val patterned = listOf("q?.apk", "q*.apk", "q[1].apk", "q]1.apk", "q\\1.apk", "q?.aab").map { PasskeysSwitchArtifacts.make(dir, it, on) }
        // The same characters in a folder of the path, given whole or relative to the working folder.
        val plain = PasskeysSwitchArtifacts.make(dir, "folder-on.apk", on)
        val inFolders = listOf("d?", "d*", "d[1]", "d]1", "d\\1").map { folder -> plain.copyTo(File(dir, "$folder/on.apk")) }
        val names = patterned.map { it.absolutePath } + inFolders.map { it.absolutePath } + inFolders.map { it.relativeTo(dir).path }
        for (sh in listOf("bash", "sh")) {
            for (name in names) {
                val ran = shell(sh, listOf(script.absolutePath, name))
                assertRefused(ran, "$sh, the name $name")
                assertTrue("file name" in ran.err, "$sh, $name: refused for its name: ${ran.err}")
            }
        }
        val inPlainFolder = plain.copyTo(File(dir, "d1/on.apk")).relativeTo(dir).path
        for (sh in listOf("bash", "sh")) {
            val ran = shell(sh, listOf(script.absolutePath, inPlainFolder))
            assertEquals(0, ran.code, "$sh, the same file in a plain folder: ${ran.err}")
        }
        PasskeysSwitchArtifacts.make(dir, "-on.apk", on)
        for (sh in listOf("bash", "sh")) {
            val ran = shell(sh, listOf(script.absolutePath, "-on.apk"))
            assertRefused(ran, "$sh, the name -on.apk")
            assertTrue("file name" in ran.err, "$sh, -on.apk: refused for its name: ${ran.err}")
        }
        assertEquals(0, check(one).code, "the same file under a plain name")
    }

    /**
     * A release build signs its APK (v1, v2 and v3, after zipalign), so the check judges signed APKs: signed with the
     * switch on it passes, and signed with the switch off, everywhere or from Android 14 only, it is refused.
     */
    @Test
    fun aSignedApk_isJudgedByItsSwitch() {
        val on = PasskeysSwitchArtifacts.make(dir, "unsigned-on.apk", mapOf("values" to "true", "values-v34" to "true"))
        val signedOn = check(PasskeysSwitchArtifacts.signed(dir, on, "signed-on.apk"))
        assertEquals(0, signedOn.code, "signed, switch on: ${signedOn.err}")
        assertTrue("on in every configuration" in signedOn.out, signedOn.out)
        for ((name, values) in listOf("signed-off.apk" to mapOf("values" to "false"), "signed-off-v34.apk" to mapOf("values" to "true", "values-v34" to "false"))) {
            val unsigned = PasskeysSwitchArtifacts.make(dir, "unsigned-$name", values)
            assertRefused(check(PasskeysSwitchArtifacts.signed(dir, unsigned, name)), "signed, $values")
        }
    }

    /** A module named like a pattern could be read in place of another; such a bundle is refused. */
    @Test
    fun aBundleWithAModuleNamedLikeAPattern_isRefused() {
        val on = mapOf("values" to "true")
        val pattern = PasskeysSwitchArtifacts.bundle(dir, "pattern.aab", mapOf("a" to on, "[a]" to mapOf("values" to "false")))
        assertRefused(check(pattern), "modules a (on) and [a] (off)")
        assertRefused(check(PasskeysSwitchArtifacts.bundle(dir, "dot.aab", mapOf("base" to on, "a.b" to on))), "a module name with a dot")
        val plain = check(PasskeysSwitchArtifacts.bundle(dir, "two.aab", mapOf("base" to on, "feature_2" to on)))
        assertEquals(0, plain.code, "two plainly named modules, both on: ${plain.err}")
    }

    /** Copied or linked under any other name and run by sh or bash, the file still checks its one argument. */
    @Test
    fun aCopyOrALinkUnderAnotherName_stillChecks() {
        val off = PasskeysSwitchArtifacts.make(dir, "name-off.apk", mapOf("values" to "false"))
        val on = PasskeysSwitchArtifacts.make(dir, "name-on.apk", mapOf("values" to "true"))
        val copy = File(dir, "passkeys-switch-on.sh").apply { writeText(script.readText()) }
        val link = File(dir, "pkcheck").also { Files.createSymbolicLink(it.toPath(), script.absoluteFile.toPath()) }
        for (file in listOf(copy, link)) {
            for (sh in listOf("sh", "bash")) {
                assertRefused(shell(sh, listOf(file.absolutePath, off.absolutePath)), "$sh ${file.name}, switch off")
                assertRefused(shell(sh, listOf(file.absolutePath)), "$sh ${file.name}, no file named")
                val passes = shell(sh, listOf(file.absolutePath, on.absolutePath))
                assertEquals(0, passes.code, "$sh ${file.name}, switch on: ${passes.err}")
                assertTrue("on in every configuration" in passes.out, "$sh ${file.name} read the file: ${passes.out}")
            }
        }
    }

    /**
     * Sourced by a caller that did not set PASSKEYS_SWITCH_LIB_ONLY=1, the file checks the caller's arguments and a refusal
     * ends the caller; with no file among them it refuses. Exported, the variable is not honoured, so it never turns the
     * check off for a command run of the file.
     */
    @Test
    fun sourcedWithoutTheLibraryVariable_theFileChecksAndARefusalEndsTheCaller() {
        val on = PasskeysSwitchArtifacts.make(dir, "src-on.apk", mapOf("values" to "true"))
        val off = PasskeysSwitchArtifacts.make(dir, "src-off.apk", mapOf("values" to "false"))
        val caller = File(dir, "plain-caller.sh").apply { writeText("s=\"\$1\"\nshift\n. \"\$s\"\necho caller-goes-on\n") }
        for (sh in listOf("sh", "bash")) {
            for ((how, args) in listOf("no file" to emptyList<String>(), "switch off" to listOf(off.absolutePath))) {
                val ran = shell(sh, listOf(caller.absolutePath, script.absolutePath) + args)
                assertRefused(ran, "$sh, sourced, $how")
                assertTrue("caller-goes-on" !in ran.out, "$sh, sourced, $how: the caller stops: ${ran.out}")
            }
            val passes = shell(sh, listOf(caller.absolutePath, script.absolutePath, on.absolutePath))
            assertEquals(0, passes.code, "$sh, sourced, switch on: ${passes.err}")
            assertTrue("caller-goes-on" in passes.out, "$sh, sourced, switch on: ${passes.out}")
            val exported = shell(sh, listOf(script.absolutePath, off.absolutePath), env = mapOf("PASSKEYS_SWITCH_LIB_ONLY" to "1"))
            assertRefused(exported, "$sh, run with the variable in its environment, switch off")
        }
    }

    /**
     * aapt2 prints a newline inside a manifest value as it is, so a crafted label can print lines that look like the
     * provider's own attributes, or like a new element that takes the provider's real attributes away from it. A manifest
     * with a value that spans lines is refused, however whole each printed line looks.
     */
    @Test
    fun aManifestValueThatSpansLines_isRefused() {
        val on = mapOf("values" to "true")
        val android = "http://schemas.android.com/apk/res/android"
        val attribute = " ".repeat(12)
        val enabledLine = "andvari&#10;${attribute}A: $android:enabled(0x0101000e)=@bool/passkeys_enabled x"
        val oneLine = PasskeysSwitchArtifacts.make(dir, "label-enabled.apk", on, serviceEnabled = null, serviceLabel = enabledLine)
        assertRefused(check(oneLine), "a label that prints an enabled line under a provider without one")
        val bundle = PasskeysSwitchArtifacts.make(dir, "label-enabled.aab", on, serviceEnabled = null, serviceLabel = enabledLine)
        assertRefused(check(bundle), "a bundle whose label prints an enabled line")
        val wholeLines = listOf(
            "x&quot; (Raw: &quot;x&quot;)",
            "${attribute}A: $android:permission(0x01010006)=&quot;android.permission.BIND_CREDENTIAL_PROVIDER_SERVICE&quot;",
            "${attribute}A: $android:enabled(0x0101000e)=@bool/passkeys_enabled",
            "${" ".repeat(10)}E: activity (line=3)",
            "${attribute}A: $android:name(0x01010003)=&quot;x&quot; (Raw: &quot;x",
        ).joinToString("&#10;")
        val element = PasskeysSwitchArtifacts.make(dir, "label-element.apk", on, serviceEnabled = null, serviceLabel = wholeLines)
        assertRefused(check(element), "a label whose printed lines each look whole and open another element")
        val quoted = check(PasskeysSwitchArtifacts.make(dir, "label-quoted.apk", on, serviceLabel = "andvari &quot;x&quot; (Raw: y)"))
        assertEquals(0, quoted.code, "a label on one line with quotes in it: ${quoted.err}")
    }

    /**
     * In a bundle's manifest a reference keeps a name beside its id, and aapt2 prints that name, not a string of the
     * pool. A name rewritten in the file's bytes can print a line that looks like the provider's android:enabled, under
     * a provider that has none. Each module is checked as the binary APK it converts to, which keeps only the id.
     */
    @Test
    fun aBundleWhoseStoredReferenceNamePrintsAnEnabledLine_isRefused() {
        val on = mapOf("values" to "true")
        val bool = "pk" + "q".repeat(130)
        val fake = "android:bool/x\n" + " ".repeat(15) +
            "A: http://schemas.android.com/apk/res/android:enabled(0x0101000e)=@bool/passkeys_enabled "
        val rewritten = PasskeysSwitchArtifacts.bundle(
            dir, "stored-name.aab", mapOf("base" to on), serviceEnabled = null, serviceLabel = "@bool/$bool",
            extraBools = mapOf(bool to "false"),
            patchManifest = { PasskeysSwitchArtifacts.replaceStoredName(it, "bool/$bool", fake) },
        )
        assertRefused(check(rewritten), "a stored reference name that prints an enabled line")
        val plain = PasskeysSwitchArtifacts.bundle(
            dir, "stored-name-plain.aab", mapOf("base" to on), serviceEnabled = null, serviceLabel = "@bool/$bool",
            extraBools = mapOf(bool to "false"),
        )
        assertRefused(check(plain), "the same bundle as linked, with no android:enabled")
    }

    /**
     * A bundle module is checked only as the binary APK aapt2 converts it to, so a module that does not convert, because
     * it lacks the res/ files or the resource table it needs, is refused, alone or beside a module that is on.
     */
    @Test
    fun aBundleWithAModuleThatDoesNotConvert_isRefused() {
        val on = mapOf("values" to "true")
        val noFiles = PasskeysSwitchArtifacts.bundle(dir, "no-files.aab", mapOf("base" to on), leaveOut = mapOf("base" to setOf("res")))
        assertRefused(check(noFiles), "a module without its res/ files")
        val beside = PasskeysSwitchArtifacts.bundle(
            dir, "no-files-beside.aab", mapOf("base" to on, "feature" to on), leaveOut = mapOf("feature" to setOf("res")),
        )
        assertRefused(check(beside), "a module that is on beside one without its res/ files")
        val noTable = PasskeysSwitchArtifacts.bundle(
            dir, "no-table.aab", mapOf("base" to on, "feature" to on), leaveOut = mapOf("feature" to setOf("res", "resources.pb")),
        )
        assertRefused(check(noTable), "a module that is on beside one with only a manifest")
        val whole = check(PasskeysSwitchArtifacts.bundle(dir, "whole.aab", mapOf("base" to on, "feature" to on)))
        assertEquals(0, whole.code, "two whole modules, both on: ${whole.err}")
    }

    private fun assertNotPlain(ran: Ran, how: String) {
        assertRefused(ran, how)
        assertTrue("not a plain zip" in ran.err, "$how: refused as not a plain zip: ${ran.err}")
    }

    private fun upath(header: String, name: String): ByteArray = PasskeysSwitchArtifacts.unicodeField(0x7075, header, name)

    /**
     * unzip names an entry by its Unicode Path field when it has one, where aapt2 and the Java zip readers of bundletool
     * and Play take the header's own name, so unzip could unpack an on table from a bundle that installs with the switch
     * off. A bundle of this app's own build is a plain zip: one with such a field or a Unicode Comment field, a name listed
     * twice, a name with a NUL or control byte, a `..` segment or a leading `/` is refused before anything is unpacked.
     */
    @Test
    fun aBundleThatIsNoPlainZip_isRefused() {
        val on = mapOf("values" to "true")
        val off = PasskeysSwitchArtifacts.entries(PasskeysSwitchArtifacts.make(dir, "zip-off.aab", mapOf("values" to "false")))
        val onEntries = PasskeysSwitchArtifacts.entries(PasskeysSwitchArtifacts.make(dir, "zip-on.aab", on))
        val table = "base/resources.pb"
        val onTable = onEntries.single { it.name == table }.bytes
        val swap = off.map { if (it.name == table) PasskeysSwitchArtifacts.Entry(table, it.bytes, upath(table, "base/assets/q")) else it } +
            PasskeysSwitchArtifacts.Entry("base/assets/p", onTable, upath("base/assets/p", table))
        assertNotPlain(check(PasskeysSwitchArtifacts.zip(dir, "swap.aab", swap)), "the off table and the on table swap names by Unicode Path")
        val beside = off + PasskeysSwitchArtifacts.Entry("base/assets/p", onTable, upath("base/assets/p", table))
        assertNotPlain(check(PasskeysSwitchArtifacts.zip(dir, "upath.aab", beside)), "the on table named the table by Unicode Path, beside the off table")
        val twice = off + PasskeysSwitchArtifacts.Entry("base/resources.qb", onTable)
        assertNotPlain(check(PasskeysSwitchArtifacts.zip(dir, "twice.aab", twice, mapOf("base/resources.qb" to table))), "the table listed twice, on the second time")
        val nul = off + PasskeysSwitchArtifacts.Entry(table + Char(0), onTable)
        assertNotPlain(check(PasskeysSwitchArtifacts.zip(dir, "nul.aab", nul)), "the on table named the table and a NUL byte")
        val tricks = listOf(
            "a control byte in a name" to PasskeysSwitchArtifacts.Entry("base/assets/a" + Char(1), byteArrayOf(1)),
            "a Unicode Comment field" to PasskeysSwitchArtifacts.Entry("base/assets/c", byteArrayOf(1), PasskeysSwitchArtifacts.unicodeField(0x6375, "", "c")),
            "a name with a .. segment" to PasskeysSwitchArtifacts.Entry("base/../outside", byteArrayOf(1)),
            "a name that starts with /" to PasskeysSwitchArtifacts.Entry("/base/assets/x", byteArrayOf(1)),
        )
        for ((index, trick) in tricks.withIndex()) {
            assertNotPlain(check(PasskeysSwitchArtifacts.zip(dir, "trick-$index.aab", onEntries + trick.second)), "an on bundle with ${trick.first}")
        }
        val plain = check(PasskeysSwitchArtifacts.zip(dir, "plain-on.aab", onEntries))
        assertEquals(0, plain.code, "the on bundle written again as a plain zip: ${plain.err}")
        assertRefused(check(PasskeysSwitchArtifacts.zip(dir, "plain-off.aab", off)), "the off bundle written again as a plain zip")
    }

    /** An APK is held to the same rule: one that is not a plain zip is refused, even with the switch on. */
    @Test
    fun anApkThatIsNoPlainZip_isRefused() {
        val apk = PasskeysSwitchArtifacts.entries(PasskeysSwitchArtifacts.make(dir, "zip-on.apk", mapOf("values" to "true")))
        val named = apk + PasskeysSwitchArtifacts.Entry("assets/p", byteArrayOf(1), upath("assets/p", "resources.arsc"))
        assertNotPlain(check(PasskeysSwitchArtifacts.zip(dir, "upath.apk", named)), "an entry named the table by Unicode Path")
        val table = apk.single { it.name == "resources.arsc" }
        val twice = apk + PasskeysSwitchArtifacts.Entry("resources.arsx", table.bytes)
        assertNotPlain(check(PasskeysSwitchArtifacts.zip(dir, "twice.apk", twice, mapOf("resources.arsx" to "resources.arsc"))), "the table listed twice")
        val plain = check(PasskeysSwitchArtifacts.zip(dir, "plain-on.apk", apk))
        assertEquals(0, plain.code, "the on APK written again as a plain zip: ${plain.err}")
    }

    /** The id of [process]: the JDK's own Process.pid(), which the Android library these tests compile against lacks. */
    private fun pidOf(process: Process): Long = Process::class.java.getMethod("pid").invoke(process) as Long

    /** The ids of the processes whose parent is [pid], read from /proc. */
    private fun childrenOf(pid: Long): List<Long> = File("/proc").listFiles().orEmpty().mapNotNull { proc ->
        val id = proc.name.toLongOrNull() ?: return@mapNotNull null
        val stat = runCatching { File(proc, "stat").readText() }.getOrNull() ?: return@mapNotNull null
        id.takeIf { stat.substringAfterLast(") ").split(" ").getOrNull(1)?.toLongOrNull() == pid }
    }

    /**
     * Sends the signal [name] to [pid], which must be a child of [started], the check's own process this test started:
     * never a group, never the id -1 or 1, never a process found by its name.
     */
    private fun signal(started: Process, pid: Long, name: String) {
        require(pid > 1 && pid != pidOf(started) && pid in childrenOf(pidOf(started))) {
            "only a child of the check's own process gets a signal"
        }
        val kill = ProcessBuilder("kill", "-$name", pid.toString()).redirectErrorStream(true).start()
        assertTrue(kill.waitFor(10, TimeUnit.SECONDS), "kill ended")
        assertEquals(0, kill.exitValue(), kill.inputStream.bufferedReader().readText())
    }

    /**
     * The check does its work in a subshell of its own, whose traps remove its temporary folder however it ends. A TERM
     * or an INT signal sent to that subshell, not to the check's own process, while aapt2 runs, ends it through its own
     * trap (exit 143 or 130, where a refusal would exit 1), and nothing is left in the temporary folder. The check runs
     * under bash and under sh, with both signals at their default action, as a shell started from a terminal has them.
     */
    @Test
    fun aSignalToTheChecksOwnSubshell_endsItAndLeavesNoTemporaryFolder() {
        val apk = PasskeysSwitchArtifacts.make(dir, "signal.apk", mapOf("values" to "true"))
        for ((sh, name, code) in listOf("bash", "sh").flatMap { sh -> listOf(Triple(sh, "TERM", 143), Triple(sh, "INT", 130)) }) {
            val sdk = Files.createTempDirectory(dir.toPath(), "sdk").toFile()
            val started = File(sdk, "aapt2-started")
            File(sdk, "build-tools/99.0.0").mkdirs()
            File(sdk, "build-tools/99.0.0/aapt2").apply {
                writeText("#!/bin/sh\n: > \"${started.absolutePath}\"\nsleep 3\nexit 1\n")
                setExecutable(true)
            }
            val temp = Files.createTempDirectory(dir.toPath(), "tmp").toFile()
            val err = File(dir, "signal-$sh-$name.err")
            val builder = ProcessBuilder("env", "--default-signal=INT,TERM", sh, script.absolutePath, apk.absolutePath).directory(dir)
                .redirectOutput(File(dir, "signal-$sh-$name.out")).redirectError(err)
            builder.environment().apply {
                clear()
                put("PATH", "/usr/bin:/bin")
                put("HOME", dir.absolutePath)
                put("ANDROID_HOME", sdk.absolutePath)
                put("ANDROID_SDK_ROOT", sdk.absolutePath)
                put("TMPDIR", temp.absolutePath)
            }
            val process = builder.start()
            var looks = 0
            while (!started.exists() && looks < 400) { Thread.sleep(50); looks++ }
            val how = "$sh, $name"
            assertTrue(started.exists(), "$how: aapt2 started within 20 seconds")
            val children = childrenOf(pidOf(process))
            assertEquals(1, children.size, "$how: the check's process has one child, its subshell: $children")
            signal(process, children.single(), name)
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "$how: the check ended")
            assertEquals(code, process.exitValue(), "$how: the subshell's own trap ended it: ${err.readText()}")
            assertEquals(emptyList(), temp.list().orEmpty().toList(), "$how: nothing is left in the temporary folder")
        }
    }
}
