package io.silencelen.andvari.core.app.content

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every content that shipped code builds carries a gate, so a content with none (which hands out nothing) can only be a
 * test's. The engine builds its content with its own ask at once. The one exception is the demo app's content: the
 * fake app builds [FakeVaultContent] over the pretend data the demo seeds, never a real vault, and that content carries
 * its own gate, which lets every value through.
 */
class EveryBuiltContentHasAGateTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    /** The Kotlin files of every source set that ships (one whose name names no test), in every module. */
    private fun shipped(): List<File> {
        val modules = repo.listFiles().orEmpty().toList() + File(repo, "tools").listFiles().orEmpty().toList()
        return modules.map { File(it, "src") }.filter { it.isDirectory }
            .flatMap { src -> src.listFiles().orEmpty().filter { it.isDirectory && !it.name.contains("test", ignoreCase = true) } }
            .flatMap { set -> set.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
    }

    private fun rel(f: File): String = f.relativeTo(repo).invariantSeparatorsPath

    /** Each line of shipped code that builds [name] (its declaration and comments aside): the file and the line. */
    private fun builds(name: String): List<Pair<String, String>> {
        val call = Regex("""\b$name\s*\(""")
        return shipped().flatMap { f ->
            f.readLines().map { it.trim() }
                .filter { call.containsMatchIn(it) && !it.startsWith("*") && !it.startsWith("//") && !it.contains("class $name") }
                .map { rel(f) to it }
        }.sortedBy { it.first }
    }

    @Test fun theEngineIsTheOnlyShippedBuilderOfAnEngineContent_andSetsItsAskOnIt() {
        val found = builds("EngineVaultContent")
        assertEquals(listOf(ENGINE_VAULT), found.map { it.first }, "an engine content built elsewhere in shipped code: $found")
        assertTrue(found.all { ".also { it.gate = app.ask }" in it.second }, "the engine sets its ask on the content it builds: $found")
    }

    @Test fun aContentControllerIsBuiltOnlyByTheEnginesContent_orByTheDemoAppsContentWithItsOwnGate() {
        val found = builds("ContentController")
        assertEquals(listOf(ENGINE_CONTENT, ENGINE_CONTENT, FAKE_CONTENT), found.map { it.first }, "a content built elsewhere in shipped code: $found")
        assertTrue(
            found.filter { it.first == ENGINE_CONTENT }.all { "this(ContentController(" in it.second },
            "the engine content's own two constructors only, whose one shipped builder sets the ask: $found",
        )
        assertTrue(found.filter { it.first == FAKE_CONTENT }.all { ".also { it.gate = FakeContentOpenGate }" in it.second }, DEMO_APP_EXCEPTION)
    }

    @Test fun theDemoAppsContentIsBuiltOnlyByTheFakeApp() {
        val found = builds("FakeVaultContent")
        assertEquals(setOf(FAKE_APP, FAKE_CONTENT), found.map { it.first }.toSet(), "the demo app's content built elsewhere in shipped code: $found")
    }

    private companion object {
        const val ENGINE_VAULT = "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/engine/EngineVault.kt"
        const val ENGINE_CONTENT = "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/EngineVaultContent.kt"
        const val FAKE_CONTENT = "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/FakeVaultContent.kt"
        const val FAKE_APP = "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/fake/FakeAppApi.kt"

        const val DEMO_APP_EXCEPTION = "the one exception: the demo app's content holds only the pretend data the demo seeds, never a " +
            "real vault, and carries its own open gate, set where its controller is built"
    }
}
