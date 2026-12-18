package io.silencelen.andvari.app.passkey

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals

/**
 * Small real APKs and app bundles for the closed-test checks, made with the Android SDK's own aapt2 (the tool the check
 * reads them with), shaped like the app's: `bool/passkeys_switch` per values folder, `bool/passkeys_enabled` (false, and
 * from Android 14 on the switch), a manifest whose passkey provider service takes its `android:enabled` from it, another
 * bool that is true, and one XML file resource. Beside them, the closed-test mark (ClosedTestSeam.MARK) per values
 * folder, of the type given, or none at all.
 */
internal object ClosedTestArtifacts {
    /** One module's resources: the switch and the mark per values folder ("values", "values-v34", ...). */
    class Module(
        val switch: Map<String, String>,
        val mark: Map<String, String> = emptyMap(),
        val markType: String = "bool",
        val enabled: Map<String, String> = PasskeysSwitchArtifacts.APP_ENABLED,
        val serviceEnabled: String = PasskeysSwitchArtifacts.APP_SERVICE_ENABLED,
    )

    /** The closed-test bundle's resources, as the build is to write them: switch on, mark true, default folder. */
    val CLOSED: Module = Module(switch = mapOf("values" to "true"), mark = mapOf("values" to "true"))

    /** An ordinary release: switch on, no mark. */
    val ORDINARY: Module = Module(switch = mapOf("values" to "true"))

    private val homes: List<File>
        get() = listOfNotNull(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"), "/opt/android-sdk").map(::File)

    private val aapt2: File by lazy {
        homes.flatMap { home -> File(home, "build-tools").listFiles().orEmpty().sortedBy { it.name }.map { File(it, "aapt2") } }
            .firstOrNull { it.canExecute() }
            ?: error("no aapt2 under build-tools of ANDROID_HOME, ANDROID_SDK_ROOT or /opt/android-sdk")
    }

    private val androidJar: File by lazy {
        homes.flatMap { home -> File(home, "platforms").listFiles().orEmpty().sortedBy { it.name }.reversed().map { File(it, "android.jar") } }
            .firstOrNull { it.isFile }
            ?: error("no platforms/*/android.jar under ANDROID_HOME, ANDROID_SDK_ROOT or /opt/android-sdk")
    }

    private fun aapt2(args: List<String>) {
        val process = ProcessBuilder(listOf(aapt2.path) + args).redirectErrorStream(true).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("aapt2 did not end within a minute")
        }
        val said = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.exitValue(), "aapt2 ${args.take(2)}: $said")
    }

    private fun values(res: File, file: String, type: String, name: String, byFolder: Map<String, String>) {
        for ((folder, value) in byFolder) {
            File(res, folder).mkdirs()
            File(res, "$folder/$file.xml").writeText("<resources><$type name=\"$name\">$value</$type></resources>\n")
        }
    }

    /** Links [module] in [dir] to [out]: binary (an APK) or, with [proto], the protocol buffer form a bundle keeps. */
    private fun link(dir: File, out: File, proto: Boolean, module: Module) {
        val work = Files.createTempDirectory(dir.toPath(), "res").toFile()
        val res = File(work, "res")
        File(res, "values").mkdirs()
        File(res, "values/other.xml").writeText("<resources><bool name=\"another_switch\">true</bool></resources>\n")
        File(res, "xml").mkdirs()
        File(res, "xml/switch_case.xml").writeText("<switch-case xmlns:android=\"http://schemas.android.com/apk/res/android\"/>\n")
        values(res, "passkeys", "bool", "passkeys_switch", module.switch)
        values(res, "passkeys_enabled", "bool", "passkeys_enabled", module.enabled)
        values(res, "closed_mark", module.markType, ClosedTestSeam.MARK, module.mark)
        val manifest = File(work, "AndroidManifest.xml")
        manifest.writeText(
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.example.closedcase\">\n" +
                "  <application>\n" +
                "    <service android:name=\"com.example.closedcase.Provider\" android:enabled=\"${module.serviceEnabled}\"" +
                " android:exported=\"true\"\n" +
                "        android:permission=\"android.permission.BIND_CREDENTIAL_PROVIDER_SERVICE\">\n" +
                "      <intent-filter><action android:name=\"android.service.credentials.CredentialProviderService\"/></intent-filter>\n" +
                "    </service>\n" +
                "  </application>\n" +
                "</manifest>\n",
        )
        val compiled = File(work, "compiled.zip")
        aapt2(listOf("compile", "--dir", res.path, "-o", compiled.path))
        val format = if (proto) listOf("--proto-format") else emptyList()
        aapt2(listOf("link") + format + listOf("-I", androidJar.path, "-o", out.path, "--manifest", manifest.path, compiled.path))
    }

    /** The APK [name] in [dir], unsigned, holding [module]. */
    fun apk(dir: File, name: String, module: Module): File = File(dir, name).also { link(dir, it, proto = false, module) }

    /**
     * The app bundle [name] in [dir] with one module per entry of [modules] (its name and its resources), each keeping its
     * manifest, its resource table and its res/ files where a bundle keeps them.
     */
    fun aab(dir: File, name: String, modules: Map<String, Module>): File {
        val out = File(dir, name)
        ZipOutputStream(out.outputStream()).use { bundle ->
            for ((moduleName, module) in modules) {
                val linked = File(Files.createTempDirectory(dir.toPath(), "mod").toFile(), "proto.zip")
                link(dir, linked, proto = true, module)
                ZipFile(linked).use { zip ->
                    for (entry in zip.entries().toList().filter { !it.isDirectory }) {
                        val to = when {
                            entry.name == "AndroidManifest.xml" -> "$moduleName/manifest/AndroidManifest.xml"
                            entry.name == "resources.pb" -> "$moduleName/resources.pb"
                            entry.name.startsWith("res/") -> "$moduleName/${entry.name}"
                            else -> null
                        } ?: continue
                        bundle.putNextEntry(ZipEntry(to))
                        bundle.write(zip.getInputStream(entry).use { it.readBytes() })
                        bundle.closeEntry()
                    }
                }
            }
        }
        return out
    }

    /** The one-module bundle [name] in [dir] holding [module] as its base. */
    fun aab(dir: File, name: String, module: Module): File = aab(dir, name, mapOf("base" to module))
}
