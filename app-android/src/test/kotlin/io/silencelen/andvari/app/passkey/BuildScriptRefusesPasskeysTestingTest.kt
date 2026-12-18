package io.silencelen.andvari.app.passkey

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * scripts/build.sh makes the APK people install. It never builds with the retired passkeys testing property, whether
 * that comes as an argument or through the environment, and it says why before any build starts; with no such property
 * it goes on to the build as before. After the build it reads the passkeys switch out of the APK itself and publishes
 * nothing unless the switch is on. Each case runs a copy of the script in a folder of its own, with no Gradle beside it and a stand-in
 * `flock` first on the PATH that only records that a build would have started.
 */
class BuildScriptRefusesPasskeysTestingTest {
    private val script: File = listOf(File("../scripts/build.sh"), File("scripts/build.sh")).first { it.isFile }

    private class Ran(val code: Int, val err: String, val buildStarted: Boolean, val dist: List<String>, val dir: File, val tempLeft: List<String>)

    /**
     * Runs the copy. The stand-in `flock` ends with [buildExit]: 3 stops the script at its build; 0 lets it go on as if
     * the build had written [builtApk], which the case puts where the build of [variant] writes its APK. [prepare] is
     * given the case's folder and the path of that APK, and returns more environment for the script.
     */
    private fun run(
        args: List<String>,
        env: Map<String, String> = emptyMap(),
        buildExit: Int = 3,
        builtApk: ((File) -> File)? = null,
        variant: String = "debug",
        prepare: (File, File) -> Map<String, String> = { _, _ -> emptyMap() },
    ): Ran {
        val base = File("build/tmp/build-script-cases").apply { mkdirs() }
        val dir = Files.createTempDirectory(base.toPath(), "case").toFile()
        File(dir, "scripts").mkdirs()
        val copy = script.copyTo(File(dir, "scripts/build.sh"))
        script.resolveSibling("passkeys-switch.sh").takeIf { it.isFile }?.copyTo(File(dir, "scripts/passkeys-switch.sh"))
        File(dir, "app-android").mkdirs()
        File(dir, "app-android/build.gradle.kts").writeText("        versionName = \"0.0.1\"\n")
        val output = File(dir, "app-android/build/outputs/apk/$variant/app-android-$variant.apk")
        if (builtApk != null) {
            output.parentFile.mkdirs()
            builtApk(dir).copyTo(output)
        }
        val temp = File(dir, "tmp").apply { mkdirs() }
        val more = prepare(dir, output)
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
            putAll(more)
        }
        val process = builder.start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("the script did not end within a minute")
        }
        val dist = File(dir, "dist").list().orEmpty().sorted()
        return Ran(process.exitValue(), err.readText(), marker.exists(), dist, dir, temp.list().orEmpty().sorted())
    }

    private fun assertRefused(ran: Ran, how: String) {
        assertFalse(ran.buildStarted, "$how: no build starts")
        assertEquals(1, ran.code, "$how: the script refuses: ${ran.err}")
        assertTrue("andvari.passkeysForTesting" in ran.err && "retired" in ran.err && "refus" in ran.err, "$how: it says why: ${ran.err}")
    }

    @Test
    fun withoutTheProperty_theBuildStartsAsBefore() {
        for (variant in listOf("release", "debug")) {
            val ran = run(listOf(variant))
            assertTrue(ran.buildStarted, "$variant: the build starts: ${ran.err}")
            assertFalse("andvari.passkeysForTesting" in ran.err, variant)
        }
    }

    @Test
    fun thePropertyAsAnArgument_isRefused() {
        for (variant in listOf("release", "debug")) {
            assertRefused(run(listOf(variant, "-Pandvari.passkeysForTesting=true")), "$variant with -P")
        }
    }

    @Test
    fun thePropertyThroughTheEnvironment_isRefused() {
        val ways = mapOf(
            "ANDVARI_PASSKEYS_FOR_TESTING" to "1",
            "ORG_GRADLE_PROJECT_andvari.passkeysForTesting" to "true",
            "GRADLE_OPTS" to "-Dorg.gradle.project.andvari.passkeysForTesting=true",
        )
        for ((name, value) in ways) assertRefused(run(listOf("release"), mapOf(name to value)), name)
    }

    /** Every way Gradle's command line takes a project property, and the property before the variant as well as after. */
    @Test
    fun thePropertyInEveryCommandLineSpelling_isRefused() {
        val spellings = listOf(
            listOf("release", "-P", "andvari.passkeysForTesting=true"),
            listOf("release", "--project-prop", "andvari.passkeysForTesting=true"),
            listOf("release", "--project-prop=andvari.passkeysForTesting=true"),
            listOf("debug", "-Pandvari.passkeysForTesting=false"),
            listOf("-Pandvari.passkeysForTesting=true"),
            listOf("--project-prop", "andvari.passkeysForTesting=true", "release"),
            listOf("--project-prop=andvari.passkeysForTesting=true", "debug"),
        )
        for (args in spellings) assertRefused(run(args), args.joinToString(" "))
    }

    /** The APK the build wrote is read before anything else: with the passkeys switch off, nothing reaches dist/. */
    @Test
    fun aBuiltApkWithTheSwitchOff_isRefused_andNothingIsPublished() {
        for (values in listOf(mapOf("values" to "false"), mapOf("values" to "true", "values-v34" to "false"), emptyMap())) {
            val ran = run(listOf("debug"), buildExit = 0, builtApk = { PasskeysSwitchArtifacts.make(it, "built.apk", values) })
            assertTrue(ran.buildStarted, "$values: the build ran")
            assertEquals(1, ran.code, "$values: the script refuses: ${ran.err}")
            assertTrue("[passkeys_switch] refusing:" in ran.err && "not proved on" in ran.err, "$values: the check itself says why: ${ran.err}")
            assertEquals(emptyList(), ran.dist, "$values: no APK and no manifest in dist/")
        }
    }

    @Test
    fun aBuiltApkWithTheSwitchOn_isPublished() {
        val values = mapOf("values" to "true", "values-v34" to "true")
        val ran = run(listOf("debug"), buildExit = 0, builtApk = { PasskeysSwitchArtifacts.make(it, "built.apk", values) })
        assertEquals(0, ran.code, ran.err)
        assertEquals(2, ran.dist.size, "${ran.dist}")
        assertTrue("latest-debug.json" in ran.dist && ran.dist.any { it.startsWith("Andvari-debug-") && it.endsWith(".apk") }, "${ran.dist}")
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * A release build's APK is signed; the script copies it once, right after the build, and checks, verifies, publishes
     * and describes that one private copy. Stand-ins first on the PATH play another build and another writer in the same
     * tree: a `cp` writes an unsigned APK with the switch off over Gradle's output right after each copy, and a
     * `sha256sum` keeps what dist/ was given, then adds a byte to the APK in dist/ before hashing what it is asked to. A
     * stand-in apksigner notes the hash of the file it is asked to verify, then runs the real one. The check passes and
     * the real apksigner accepts the file, so neither read Gradle's output; the verified file, the APK given to dist/ and
     * the sha256 and size in latest.json are all the bytes that were copied; the private copy is gone at the end.
     */
    @Test
    fun aReleaseApk_isPublishedAsTheBytesThatWereChecked() {
        val on = mapOf("values" to "true", "values-v34" to "true")
        var checked: ByteArray? = null
        val ran = run(
            listOf("release"),
            buildExit = 0,
            builtApk = { dir ->
                PasskeysSwitchArtifacts.signed(dir, PasskeysSwitchArtifacts.make(dir, "unsigned-on.apk", on), "built.apk")
                    .also { checked = it.readBytes() }
            },
            variant = "release",
            prepare = { dir, output ->
                val off = PasskeysSwitchArtifacts.make(dir, "unsigned-off.apk", mapOf("values" to "false"))
                val bin = File(dir, "bin").apply { mkdirs() }
                File(bin, "cp").apply {
                    writeText("#!/bin/sh\n/bin/cp \"\$@\" || exit \$?\n/bin/cp -- '${off.absolutePath}' '${output.absolutePath}'\n")
                    setExecutable(true)
                }
                File(bin, "sha256sum").apply {
                    writeText(
                        "#!/bin/sh\nfor f in '${dir.absolutePath}/dist/'Andvari-*.apk; do\n  [ -f \"\$f\" ] || continue\n" +
                            "  /bin/cp -- \"\$f\" '${dir.absolutePath}/dist-as-given.apk' || exit 1\n  printf x >> \"\$f\" || exit 1\ndone\n" +
                            "exec /usr/bin/sha256sum \"\$@\"\n",
                    )
                    setExecutable(true)
                }
                val stand = File(dir, "apksigner-noting-its-file").apply {
                    writeText(
                        "#!/bin/sh\nfor a in \"\$@\"; do last=\$a; done\n" +
                            "/usr/bin/sha256sum -- \"\$last\" >> '${dir.absolutePath}/apksigner-read.txt' || exit 1\n" +
                            "exec ${PasskeysSwitchArtifacts.apksigner.joinToString(" ") { "'$it'" }} \"\$@\"\n",
                    )
                    setExecutable(true)
                }
                mapOf("APKSIGNER" to stand.absolutePath)
            },
        )
        val bytes = checked ?: error("no APK was built")
        assertEquals(0, ran.code, "the check passed though Gradle's output had the switch off: ${ran.err}")
        val output = File(ran.dir, "app-android/build/outputs/apk/release/app-android-release.apk")
        assertFalse(bytes.contentEquals(output.readBytes()), "the stand-in cp wrote over Gradle's output")
        val verified = File(ran.dir, "apksigner-read.txt").readLines()
        assertEquals(1, verified.size, "apksigner ran once: $verified")
        assertEquals(sha256(bytes), verified.single().substringBefore(" "), "apksigner verified the bytes that were copied")
        val apks = ran.dist.filter { it.startsWith("Andvari-release-") && it.endsWith(".apk") }
        assertEquals(1, apks.size, "${ran.dist}")
        assertTrue("latest.json" in ran.dist, "${ran.dist}")
        assertContentEquals(bytes, File(ran.dir, "dist-as-given.apk").readBytes(), "dist/ was given the APK that was checked")
        assertEquals(bytes.size + 1L, File(ran.dir, "dist/${apks.single()}").length(), "the stand-in sha256sum changed dist/")
        val manifest = File(ran.dir, "dist/latest.json").readText()
        assertEquals(sha256(bytes), Regex("\"sha256\": \"([0-9a-f]{64})\"").find(manifest)?.groupValues?.get(1), "latest.json: $manifest")
        assertEquals(bytes.size.toString(), Regex("\"sizeBytes\": ([0-9]+)").find(manifest)?.groupValues?.get(1), "latest.json: $manifest")
        assertEquals(emptyList(), ran.tempLeft, "nothing is left in the temporary folder")
    }
}
