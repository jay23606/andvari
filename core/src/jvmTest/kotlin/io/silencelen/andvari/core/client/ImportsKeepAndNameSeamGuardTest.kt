package io.silencelen.andvari.core.client

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The import keep-and-name seams, read from the sources (JVM only): no stand-in from before the change is left in the
 * core seam or the web seam, so every test reads the product and not a mirror of today.
 */
class ImportsKeepAndNameSeamGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile
    private val seams = listOf(
        "core/src/commonTest/kotlin/io/silencelen/andvari/core/client/ImportsKeepAndNameSeam.kt",
        "web/src/import/importsKeepAndNameSeam.ts",
    ).map { repo.resolve(it) }

    @Test
    fun theSeamsHoldNoStandInFromBeforeTheChange() {
        for (f in seams) {
            assertTrue(f.isFile, "the seam is in place: $f")
            val text = f.readText()
            assertFalse(text.contains("// PLACEHOLDER"), "${f.name}: an entry is still a placeholder")
            assertFalse(text.contains("// TODAY MIRROR"), "${f.name}: an entry still mirrors today's code")
        }
    }
}
