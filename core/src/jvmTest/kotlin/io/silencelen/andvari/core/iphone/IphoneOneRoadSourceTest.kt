package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The one road of the iPhone's shared screens, read from their real sources ([IphoneOneRoadRule], proved on planted text
 * in [IphoneOneRoadTest]): no file of the package calls `revealSecret(`, `oneTimeCode(`, `historyPassword(` or
 * `pendingSavePassword(` but the pass-throughs of `IphoneContained.kt`. The repository's root is found as the other
 * source scans find it, from the system property `andvari.vectors.dir`.
 */
class IphoneOneRoadSourceTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    @Test
    fun noFileOfTheIphoneScreensReadsASecretButThroughTheAsk() {
        val dir = repo.resolve("core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone")
        assertTrue(dir.isDirectory, "the scan found the package")
        val files = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.any { it.name == "IphoneTrustModel.kt" } && files.any { it.name == "IphoneContained.kt" }, "the scan found the model and the wrapper")
        val bad = files.flatMap { IphoneOneRoadRule.breaks(it.relativeTo(repo).invariantSeparatorsPath, it.readLines()) }
        assertEquals(emptyList(), bad, "a secret read past the ask")
    }
}
