package io.silencelen.andvari.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The release build is shrunk, optimized and obfuscated by R8, with keep rules that name each road a class is reached by
 * name at run time, and the test build for a real phone (devRelease) is that same release build, differing only in its
 * application id suffix, its visible name and its signing key. Read from the build file and the rules file as text.
 */
class ReleaseMinifyBuildFileTest {
    private val gradle = File("build.gradle.kts").readText()
    private val rulesFile = File("proguard-rules.pro")

    private fun block(header: Regex): String {
        val start = header.find(gradle) ?: error("no block for $header")
        var depth = 0
        var i = start.range.last
        while (i < gradle.length) {
            when (gradle[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return gradle.substring(start.range.first, i + 1)
            }
            i++
        }
        error("unclosed block for $header")
    }

    private fun release() = block(Regex("""\n\s*release\s*\{"""))
    private fun devRelease() = block(Regex("""\n\s*create\("devRelease"\)\s*\{"""))

    @Test
    fun theReleaseBuildRunsR8WithTheOptimizingDefaultsAndTheAppRules() {
        val release = release()
        assertTrue(Regex("""isMinifyEnabled\s*=\s*true""").containsMatchIn(release), "R8 is on for release")
        assertTrue(release.contains("""getDefaultProguardFile("proguard-android-optimize.txt")"""), "the optimizing defaults")
        assertTrue(release.contains(""""proguard-rules.pro""""), "the app's own rules")
        // Resource shrinking stays off: the closed-test mark is a resource no code reads, and the release scripts look for it.
        assertTrue(Regex("""isShrinkResources\s*=\s*false""").containsMatchIn(release), "resource shrinking stays off")
    }

    @Test
    fun theDevBuildIsTheReleaseBuildWithItsOwnIdNameAndKey() {
        val dev = devRelease()
        assertTrue(dev.contains("""initWith(getByName("release"))"""), "the dev build starts from the release build")
        assertTrue(Regex("""applicationIdSuffix\s*=\s*"\.dev"""").containsMatchIn(dev), "the dev build adds .dev to the id")
        assertTrue(Regex("""manifestPlaceholders\["appLabel"]\s*=\s*"andvari dev"""").containsMatchIn(dev), "its own visible name")
        assertTrue(dev.contains("""signingConfig = signingConfigs.getByName("debug")"""), "the test key signs it")
        for (own in listOf("isMinifyEnabled", "isShrinkResources", "proguardFiles", "isDebuggable")) {
            assertFalse(dev.contains(own), "the dev build takes $own from the release build, never its own")
        }
    }

    @Test
    fun theRulesKeepOnlyWhatIsReachedByNameAndNeverTurnR8Off() {
        assertTrue(rulesFile.isFile, "app-android/proguard-rules.pro exists")
        val lines = rulesFile.readLines()
        val rules = lines.filter { it.trimStart().startsWith("-") }
        assertTrue(rules.isNotEmpty(), "the file holds rules")
        for (off in listOf("-dontobfuscate", "-dontoptimize", "-dontshrink")) {
            assertFalse(rules.any { it.trim().startsWith(off) }, "no $off")
        }
        assertFalse(rules.any { Regex("""\.andvari\.\*\*""").containsMatchIn(it) }, "no keep of the whole app")
        lines.forEachIndexed { i, line ->
            if (line.trimStart().startsWith("-")) {
                assertTrue(i > 0 && lines[i - 1].trimStart().startsWith("#"), "the rule on line ${i + 1} has its comment above it")
            }
        }
        for (road in listOf("com.sun.jna.**", "com.sun.jna.Structure", "com.goterl.lazysodium.Sodium", "io.ktor.client.network.sockets.ConnectTimeoutException")) {
            assertTrue(rules.any { it.contains(road) }, "a rule keeps $road")
        }
    }

    @Test
    fun theMappingIsArchivedBesideTheBuildWithItsDigest() {
        assertTrue(gradle.contains("SingleArtifact.OBFUSCATION_MAPPING_FILE"), "the mapping is taken from the variant's own artifact")
        assertTrue(gradle.contains("outputs/r8-mapping/"), "and archived under build/outputs/r8-mapping")
        assertTrue(gradle.contains("mapping.txt.sha256"), "with its SHA-256 beside it")
        assertTrue(gradle.contains("""val mappingInBundle = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map""""), "the bundle's mapping entry")
        assertTrue(gradle.contains("if (entry.name == mappingInBundle) continue"), "is left out when the bundle is written again")
    }
}
