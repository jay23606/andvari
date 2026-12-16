package io.silencelen.andvari.app.passkey

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * How the closed-test mode reaches the build, read off the build's own files without starting a build:
 *
 * - the decision the build runs is the one the tests call (the marked text is the same in both files);
 * - the decision reads its arguments only, and its arguments are the build's own command line only, so no environment
 *   variable, gradle.properties file (the project's or the build host's), local.properties, system property or file left
 *   in the tree or the build folder can ask for the mode;
 * - a refusal stops the build at configuration, before any task;
 * - the mark is written, and the switch turned on, inside the release build type only, under the decision's answer;
 * - nothing else in the tree names the mode or the mark; the app itself never reads the mark;
 * - an ordinary build (the one running these tests) carries no mark in its debug or release resource values.
 */
class ClosedTestBuildFileTest {
    private val buildFile: File = File("build.gradle.kts").also { assertTrue(it.isFile, "run from app-android") }
    private val build: String = buildFile.readText()

    /**
     * [text] without its comments (line comments, and block and doc comments, nested or not). Strings and character
     * literals are kept as they are, or, with [blankStrings], their contents are dropped (the quotes stay).
     */
    private fun code(text: String, blankStrings: Boolean = false): String {
        val out = StringBuilder()
        var i = 0
        var depth = 0
        var raw = false
        var plain = false
        fun keep(s: String) { if (!blankStrings) out.append(s) }
        while (i < text.length) {
            val c = text[i]
            val next = if (i + 1 < text.length) text[i + 1] else ' '
            when {
                depth > 0 -> {
                    if (c == '*' && next == '/') { depth--; i += 2 }
                    else if (c == '/' && next == '*') { depth++; i += 2 }
                    else { if (c == '\n') out.append('\n'); i++ }
                }
                raw -> {
                    if (text.startsWith("\"\"\"", i)) { out.append("\"\"\""); raw = false; i += 3 }
                    else { keep(c.toString()); i++ }
                }
                plain -> {
                    if (c == '\\') { keep(text.substring(i, minOf(i + 2, text.length))); i += 2 }
                    else if (c == '"' || c == '\n') { out.append(c); plain = false; i++ }
                    else { keep(c.toString()); i++ }
                }
                text.startsWith("\"\"\"", i) -> { out.append("\"\"\""); raw = true; i += 3 }
                c == '"' -> { out.append(c); plain = true; i++ }
                c == '\'' -> {
                    var j = i + 1
                    if (j < text.length && text[j] == '\\') j += 2 else j += 1
                    while (j < text.length && text[j] != '\'' && text[j] != '\n') j++
                    val end = minOf(j + 1, text.length)
                    out.append(text, i, end)
                    i = end
                }
                c == '/' && next == '/' -> { while (i < text.length && text[i] != '\n') i++ }
                c == '/' && next == '*' -> { depth++; i += 2 }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    /** How many times [part] occurs in [text], overlapping occurrences included. */
    private fun count(text: String, part: String): Int {
        if (part.isEmpty()) return 0
        var n = 0
        var at = text.indexOf(part)
        while (at >= 0) { n++; at = text.indexOf(part, at + 1) }
        return n
    }

    private val begin = "// BEGIN ${ClosedTestSeam.DECISION_MARK}\n"
    private val end = "// END ${ClosedTestSeam.DECISION_MARK}\n"

    /** The marked text of [text], or a failure saying which file lacks the marks. */
    private fun marked(text: String, what: String): String {
        assertEquals(1, count(text, begin), "$what has the line ${begin.trim()} once")
        assertEquals(1, count(text, end), "$what has the line ${end.trim()} once")
        val inside = text.substringAfter(begin).substringBefore(end)
        assertTrue(inside.isNotBlank(), "$what: the marked text is not empty")
        return inside
    }

    /** The build file with the marked decision cut out. */
    private fun buildOutsideTheDecision(): String = build.substringBefore(begin) + build.substringAfter(end)

    @Test
    fun theBuildRunsTheDecisionTheTestsCall() {
        val twin = File(ClosedTestSeam.DECISION_TWIN)
        assertTrue(twin.isFile, "the tests' copy of the decision exists: ${ClosedTestSeam.DECISION_TWIN}")
        val inBuild = marked(build, "build.gradle.kts")
        assertEquals(marked(twin.readText(), ClosedTestSeam.DECISION_TWIN), inBuild, "the build's copy is the tested one, character for character")
        assertTrue(Regex("""\bfun\s+${ClosedTestSeam.DECISION_FUNCTION}\s*\(""").containsMatchIn(code(inBuild)), "the marked text defines the decision")
        val seam = File("src/test/kotlin/io/silencelen/andvari/app/passkey/ClosedTestSeam.kt").readText()
        val decide = code(seam).substringAfter("fun decide(")
        assertTrue("${ClosedTestSeam.DECISION_FUNCTION}(" in decide, "the seam's decide calls the twinned decision")
    }

    /**
     * The decision reads nothing but its arguments: no environment, no system property, no file, no Gradle object, no
     * property lookup of any kind. Checked on its code, its comments left out.
     */
    @Test
    fun theDecisionReadsNothingButItsArguments() {
        val text = marked(build, "build.gradle.kts")
        val inside = code(text, blankStrings = true)
        val reads = listOf(
            """\bSystem\b""", """\bgetenv\b""", """\bgetProperty\b""", """\bProperties\b""", """\bFiles?\b""",
            """\bfile\s*\(""", """\bPaths?\b""", """\bproviders\b""", """\bfindProperty\b""", """\bhasProperty\b""",
            """\bproperty\s*\(""", """\bextra\b""", """\bgradle\b""", """\bproject\b""",
            """\brootProject\b""", """\bstartParameter\b""", """\breadText\b""", """\breadLines\b""",
            """\bProcessBuilder\b""", """\bRuntime\b""", """\bjava\.""", """\bjavax\.""", """\bkotlin\.io\b""",
            """\bimport\b""", """\bClass\.forName\b""", """\bThread\b""", """\blazy\b""", """\bby\s""",
        )
        val found = reads.filter { Regex(it).containsMatchIn(inside) }
        assertEquals(emptyList(), found, "the marked decision reads only its arguments")
        assertEquals(1, count(code(text), "\"${ClosedTestSeam.PROPERTY}\""), "the mode's name is written once, in the decision")
    }

    /**
     * The decision is called once, with the build's own command line (the -P properties, the tasks asked for, the tasks
     * left out) and nothing else; outside the marked text, the mode's name is in no line of code at all.
     */
    @Test
    fun theModeIsReadFromTheCommandLineThroughTheOneCall() {
        val outside = code(buildOutsideTheDecision())
        assertEquals(1, count(build, ClosedTestSeam.DECISION_CALL), "the call is in the build once: ${ClosedTestSeam.DECISION_CALL}")
        assertEquals(1, count(outside, ClosedTestSeam.DECISION_FUNCTION), "outside its own text the decision is named only in its call")
        val arguments = ClosedTestSeam.DECISION_CALL.substringAfter("${ClosedTestSeam.DECISION_FUNCTION}(").substringBeforeLast(")")
            .split(",").map { it.trim() }.toSet()
        assertEquals(
            setOf("gradle.startParameter.projectProperties", "gradle.startParameter.taskNames", "gradle.startParameter.excludedTaskNames"),
            arguments,
            "the decision is given the command line and nothing else",
        )
        assertEquals(0, count(outside, ClosedTestSeam.PROPERTY), "no other line of the build reads or names the mode")
        val androidBlock = build.indexOf("\nandroid {\n")
        assertTrue(androidBlock > 0, "the build has its android block")
        val call = build.indexOf(ClosedTestSeam.DECISION_CALL)
        val refusal = build.indexOf(ClosedTestSeam.REFUSAL_LINE)
        assertEquals(1, count(build, ClosedTestSeam.REFUSAL_LINE), "the refusal line is in the build once")
        assertTrue(call in 0 until refusal && refusal < androidBlock, "the decision and its refusal come before the android block, in that order")
        val lineStart = build.lastIndexOf('\n', refusal) + 1
        assertTrue(build.substring(lineStart, refusal).isBlank(), "the refusal line is a line of its own, not inside a comment")
        assertEquals(1, count(code(build), ClosedTestSeam.REFUSAL_LINE), "and it is code, not a comment")
    }

    /** The release build type's block of the build file, from its opening line to its closing brace. */
    private fun releaseBlock(): String {
        val types = build.indexOf("\n    buildTypes {\n")
        assertTrue(types > 0, "the build has its buildTypes block")
        val start = build.indexOf("\n        release {\n", types)
        assertTrue(start > types, "buildTypes has a release block")
        val stop = build.indexOf("\n        }\n", start + 1)
        assertTrue(stop > start, "the release block closes")
        return build.substring(start, stop + "\n        }\n".length)
    }

    /**
     * The mark is written, and the switch turned on for the closed-test bundle, by the release build type's lines under
     * the decision's answer and nowhere else: not in the default configuration (which every build shares), not in the
     * debug build type. The default configuration keeps the testers' switch line as it is.
     */
    @Test
    fun theMarkAndTheSwitchForTheClosedTestAreWrittenInTheReleaseBuildTypeOnly() {
        val lines = ClosedTestSeam.RELEASE_LINES
        val release = releaseBlock()
        assertEquals(1, count(release, lines), "the release block holds the closed-test lines")
        assertEquals(1, count(build, lines), "the closed-test lines are in the build once")
        val valueName = Regex("""^val\s+(\w+)\s*=""").find(ClosedTestSeam.DECISION_CALL)?.groupValues?.get(1) ?: fail("the call names its value")
        val first = lines.lines().first().trim()
        assertTrue(first.startsWith("if (") && valueName in first, "the lines are under the decision's answer: $first")
        assertTrue("resValue(\"bool\", \"${ClosedTestSeam.MARK}\", \"true\")" in lines, "they write the mark, true")
        assertTrue("resValue(\"bool\", \"passkeys_switch\", \"true\")" in lines, "they turn the switch on")
        val buildCode = code(build)
        assertEquals(1, count(buildCode, "\"${ClosedTestSeam.MARK}\""), "the mark is named in one line of code, in the release block")
        assertEquals(
            1,
            count(buildCode, "resValue(\"bool\", \"passkeys_switch\", PASSKEYS_ENABLED.toString())"),
            "the default configuration's switch line, the testers' road, is as it was",
        )
        assertEquals(2, count(buildCode, "\"passkeys_switch\""), "the switch is set in the default configuration and in the closed-test lines, nowhere else")
        val defaultConfig = build.substringAfter("\n    defaultConfig {\n").substringBefore("\n    }\n")
        assertFalse(ClosedTestSeam.MARK in defaultConfig, "the default configuration never names the mark")
        val debug = build.substringAfter("\n        debug {\n").substringBefore("\n        }\n")
        assertFalse(ClosedTestSeam.MARK in debug || "passkeys_switch" in debug, "the debug build type names neither")
    }

    /** The repository's root, from app-android. */
    private val root: File = File("..").canonicalFile

    private val skipped = setOf(".git", "build", ".gradle", "node_modules", ".idea", ".kotlin", "dist", ".cxx", "DerivedData", "Pods", ".build")

    private fun walk(dir: File): Sequence<File> =
        dir.walkTopDown().onEnter { it == dir || it.name !in skipped }.filter { it.isFile }

    /**
     * No file of the build's configuration names the mode: no gradle.properties or local.properties anywhere in the tree,
     * no other build script, settings script, version catalog or init script. A property file would not reach the
     * decision (it reads the command line only); naming the mode in one is a sign that someone expects it to.
     */
    @Test
    fun noOtherBuildFileNamesTheMode() {
        val buildFiles = Regex(""".*(\.properties|\.kts|\.gradle|\.toml|\.env|\.init)$""")
        val naming = walk(root)
            .filter { file ->
                val rel = "/" + file.relativeTo(root).path
                buildFiles.matches(file.name) || listOf("/gradle/", "/buildSrc/", "/init.d/").any { it in rel }
            }
            .filter { it.canonicalFile != buildFile.canonicalFile }
            .filter { file -> file.length() < 4_000_000 && file.readText(Charsets.ISO_8859_1).lowercase().let { "closedtestpasskeys" in it || ClosedTestSeam.PROPERTY.lowercase() in it } }
            .map { it.relativeTo(root).path }
            .sorted()
            .toList()
        assertEquals(emptyList(), naming, "no other build file names the mode")
    }

    /**
     * No product file of the app names the mode or the mark, in any source set but the unit tests': no resource file can
     * declare the mark (so no build carries it unless the decision writes it), and no Kotlin or manifest reads it (the
     * one reader of the mark is the bundle check, scripts/passkeys-switch.sh).
     */
    @Test
    fun noFileOfTheAppNamesTheModeOrTheMark() {
        // The unit tests' source sets: test, the variant ones (testDebug) and testStandIns.
        val sets = File("src").listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("test") }
        assertTrue(sets.any { it.name == "main" }, "the main source set is read")
        val naming = sets.flatMap { set -> walk(set).toList() }
            .filter { file -> file.readText(Charsets.ISO_8859_1).let { ClosedTestSeam.MARK in it || ClosedTestSeam.PROPERTY in it } }
            .map { it.path }
            .sorted()
        assertEquals(emptyList(), naming, "no app source names the mode or the mark")
    }

    private fun builtFile(property: String): File {
        val path = System.getProperty(property) ?: fail("the test task names no $property")
        return File(path).also { assertTrue(it.isFile, "the built file is missing: $path") }
    }

    /**
     * The build that runs these tests is an ordinary one (the mode stops every test run). Its debug resource values and
     * its release variant's resource values carry no mark, and the switch is what the testers' property says, in both.
     */
    @Test
    fun anOrdinaryBuildCarriesNoMark() {
        val given = System.getProperty("andvari.passkeysForTestingGiven") ?: fail("the test task names no andvari.passkeysForTestingGiven")
        val expected = (given == "true").toString()
        val debug = builtFile("andvari.debugResValues").readText()
        assertFalse(ClosedTestSeam.MARK in debug, "the debug build carries no mark: $debug")
        assertTrue(Regex("""<bool name="passkeys_switch">$expected</bool>""").containsMatchIn(debug), "the debug switch is $expected: $debug")
        val release = builtFile("andvari.releaseResValues").readLines().filter { "=" in it }.associate { it.substringBefore("=") to it.substringAfter("=") }
        assertFalse(release.keys.any { ClosedTestSeam.MARK in it }, "the release variant carries no mark: $release")
        assertEquals(expected, release["bool.passkeys_switch"], "the release switch is $expected")
    }
}
