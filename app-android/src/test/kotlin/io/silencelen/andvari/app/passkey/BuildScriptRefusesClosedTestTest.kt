package io.silencelen.andvari.app.passkey

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * scripts/build.sh makes the APK people install, and every APK it makes (release and debug) ends with passkeys on.
 * It never takes the closed-test mode: given as an argument in any spelling, or through the environment in any form, it
 * is refused before any build starts, with a line that names it. An APK the build wrote that carries the closed-test
 * mark is refused after the build, and nothing reaches dist/. The script makes APKs only, never an app bundle.
 * Each case runs a copy of the script in a folder of its own, with no Gradle beside it and a stand-in `flock` first on
 * the PATH that only records that a build would have started.
 */
class BuildScriptRefusesClosedTestTest {
    private val script: File = listOf(File("../scripts/build.sh"), File("scripts/build.sh")).first { it.isFile }
    private val mode = ClosedTestSeam.PROPERTY
    private val mark = ClosedTestSeam.MARK

    private class Ran(val code: Int, val err: String, val buildStarted: Boolean, val dist: List<String>)

    private fun run(
        args: List<String>,
        env: Map<String, String> = emptyMap(),
        buildExit: Int = 3,
        builtApk: ((File) -> File)? = null,
        variant: String = "debug",
        more: (File) -> Map<String, String> = { emptyMap() },
    ): Ran {
        val base = File("build/tmp/build-script-closed-cases").apply { mkdirs() }
        val dir = Files.createTempDirectory(base.toPath(), "case").toFile()
        File(dir, "scripts").mkdirs()
        val copy = script.copyTo(File(dir, "scripts/build.sh"))
        script.resolveSibling("passkeys-switch.sh").takeIf { it.isFile }?.copyTo(File(dir, "scripts/passkeys-switch.sh"))
        File(dir, "app-android").mkdirs()
        File(dir, "app-android/build.gradle.kts").writeText("        versionName = \"0.0.1\"\n")
        if (builtApk != null) {
            val output = File(dir, "app-android/build/outputs/apk/$variant/app-android-$variant.apk")
            output.parentFile.mkdirs()
            builtApk(dir).copyTo(output)
        }
        val temp = File(dir, "tmp").apply { mkdirs() }
        val bin = File(dir, "bin").apply { mkdirs() }
        val marker = File(dir, "build-started")
        File(bin, "flock").apply {
            writeText("#!/bin/sh\n: > '${marker.absolutePath}'\nexit $buildExit\n")
            setExecutable(true)
        }
        val err = File(dir, "err.txt")
        val builder = ProcessBuilder(listOf("bash", copy.absolutePath) + args)
            .directory(dir).redirectOutput(File(dir, "out.txt")).redirectError(err)
        builder.environment().apply {
            clear()
            put("PATH", "${bin.absolutePath}:/usr/bin:/bin")
            put("HOME", dir.absolutePath)
            for (name in listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")) System.getenv(name)?.let { put(name, it) }
            put("TMPDIR", temp.absolutePath)
            putAll(env)
            putAll(more(dir))
        }
        val process = builder.start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("the script did not end within two minutes")
        }
        return Ran(process.exitValue(), err.readText(), marker.exists(), File(dir, "dist").list().orEmpty().sorted())
    }

    private fun assertRefusedBeforeTheBuild(ran: Ran, how: String) {
        assertFalse(ran.buildStarted, "$how: no build starts")
        assertEquals(1, ran.code, "$how: the script refuses: ${ran.err}")
        assertTrue(mode in ran.err && "refus" in ran.err, "$how: it names the closed-test mode and refuses: ${ran.err}")
        assertEquals(emptyList(), ran.dist, "$how: nothing in dist/")
    }

    /** Every way Gradle's command line takes a project property, any value, before or after the variant, for both variants. */
    @Test
    fun theModeAsAnArgument_isRefused() {
        val spellings = listOf(
            listOf("release", "-P$mode=true"),
            listOf("release", "-P$mode=false"),
            listOf("release", "-P$mode"),
            listOf("release", "-P", "$mode=true"),
            listOf("release", "--project-prop", "$mode=true"),
            listOf("release", "--project-prop=$mode=true"),
            listOf("debug", "-P$mode=true"),
            listOf("-P$mode=true"),
            listOf("-P$mode=true", "release"),
            listOf("--project-prop", "$mode=true", "debug"),
        )
        for (args in spellings) assertRefusedBeforeTheBuild(run(args), args.joinToString(" "))
    }

    /**
     * The environment: the build script's own variable for it, Gradle's project-property variable, a system property in
     * GRADLE_OPTS, JAVA_OPTS or JAVA_TOOL_OPTIONS. Gradle reads none of these as the mode; the script refuses them anyway,
     * so that nobody can believe they asked for anything.
     */
    @Test
    fun theModeThroughTheEnvironment_isRefused() {
        val ways = listOf(
            ClosedTestSeam.BUILD_SCRIPT_ENV to "1",
            ClosedTestSeam.BUILD_SCRIPT_ENV to "true",
            "ORG_GRADLE_PROJECT_$mode" to "true",
            "GRADLE_OPTS" to "-Dorg.gradle.project.$mode=true",
            "JAVA_OPTS" to "-Dorg.gradle.project.$mode=true",
            "JAVA_TOOL_OPTIONS" to "-D$mode=true",
        )
        for ((name, value) in ways) {
            for (variant in listOf("release", "debug")) assertRefusedBeforeTheBuild(run(listOf(variant), mapOf(name to value)), "$variant, $name=$value")
        }
    }

    /**
     * The APK the build wrote is read before anything is published: one that carries the closed-test mark, true or false,
     * with the switch on as every build has it, is refused and nothing reaches dist/.
     */
    @Test
    fun aBuiltApkWithTheMark_isRefused_andNothingIsPublished() {
        val cases = listOf(
            ClosedTestArtifacts.Module(switch = mapOf("values" to "true", "values-v34" to "true"), mark = mapOf("values" to "true")),
            ClosedTestArtifacts.Module(switch = mapOf("values" to "true"), mark = mapOf("values" to "false")),
            ClosedTestArtifacts.CLOSED,
        )
        for ((index, module) in cases.withIndex()) {
            val ran = run(listOf("debug"), buildExit = 0, builtApk = { ClosedTestArtifacts.apk(it, "built-$index.apk", module) })
            assertTrue(ran.buildStarted, "case $index: the build ran")
            assertEquals(1, ran.code, "case $index: the script fails: ${ran.err}")
            assertTrue(mark in ran.err && "[passkeys_switch] refusing:" in ran.err, "case $index: the check names the mark and refuses: ${ran.err}")
            assertEquals(emptyList(), ran.dist, "case $index: nothing in dist/")
        }
    }

    /** The release APK is held to the same rule: signed, switch on, carrying the mark, it is refused. */
    @Test
    fun aSignedReleaseApkWithTheMark_isRefused_andNothingIsPublished() {
        val module = ClosedTestArtifacts.Module(switch = mapOf("values" to "true", "values-v34" to "true"), mark = mapOf("values" to "true"))
        val ran = run(
            listOf("release"),
            buildExit = 0,
            builtApk = { PasskeysSwitchArtifacts.signed(it, ClosedTestArtifacts.apk(it, "unsigned-mark.apk", module), "built.apk") },
            variant = "release",
            more = { dir ->
                val stand = File(dir, "apksigner-stand-in").apply {
                    writeText("#!/bin/sh\nexec ${PasskeysSwitchArtifacts.apksigner.joinToString(" ") { "'$it'" }} \"\$@\"\n")
                    setExecutable(true)
                }
                mapOf("APKSIGNER" to stand.absolutePath)
            },
        )
        assertTrue(ran.buildStarted, "the build ran")
        assertEquals(1, ran.code, "the script fails: ${ran.err}")
        assertTrue(mark in ran.err && "[passkeys_switch] refusing:" in ran.err, "the check names the mark and refuses: ${ran.err}")
        assertEquals(emptyList(), ran.dist, "nothing in dist/")
    }

    /** Without the mode, and with an ordinary APK, the script goes on as before. */
    @Test
    fun withoutTheMode_anOrdinaryApkIsPublishedAsBefore() {
        val ran = run(listOf("debug"), buildExit = 0, builtApk = { ClosedTestArtifacts.apk(it, "built.apk", ClosedTestArtifacts.ORDINARY) })
        assertEquals(0, ran.code, ran.err)
        assertTrue("latest-debug.json" in ran.dist && ran.dist.any { it.startsWith("Andvari-debug-") && it.endsWith(".apk") }, "${ran.dist}")
        for (variant in listOf("release", "debug")) assertTrue(run(listOf(variant)).buildStarted, "$variant: the build starts")
    }

    /**
     * The script makes APKs only: no variant word gives a bundle or a closed-test build, and its only Gradle tasks are
     * the two APK tasks.
     */
    @Test
    fun theScriptNeverMakesABundle() {
        for (word in listOf("bundle", "closed", "closed-test", "bundleRelease", "aab", "releaseClosed")) {
            val ran = run(listOf(word))
            assertFalse(ran.buildStarted, "'$word': no build")
            assertEquals(1, ran.code, "'$word': the script refuses the word: ${ran.err}")
        }
        val text = script.readText()
        val tasks = Regex(""":app-android:(\w+)""").findAll(text).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("assembleRelease", "assembleDebug"), tasks, "the only Gradle tasks the script names")
    }
}
