package io.silencelen.andvari.app.passkey

import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The closed-test passkey mode, as the Android build decides it from its own command line (ClosedTestSeam.decide, the
 * build's decision function twinned into the tests). One command line makes the closed-test bundle: the mode's property
 * with its one value, alone, on the release bundle task alone, with nothing excluded. Any other command line that names
 * the mode stops the build before any task runs; a command line that does not name it builds as before.
 */
class ClosedTestDecisionTest {
    private val mode = ClosedTestSeam.PROPERTY
    private val on = ClosedTestSeam.VALUE
    private val bundle = listOf(ClosedTestSeam.BUNDLE_TASK)

    /** The decision, given read-only copies, so a decision that changes its arguments fails here. */
    private fun decide(properties: Map<String, String>, tasks: List<String> = bundle, excluded: Set<String> = emptySet()): ClosedTestDecision =
        ClosedTestSeam.decide(
            Collections.unmodifiableMap(LinkedHashMap(properties)),
            Collections.unmodifiableList(ArrayList(tasks)),
            Collections.unmodifiableSet(LinkedHashSet(excluded)),
        )

    private fun assertRefused(decision: ClosedTestDecision, how: String) {
        val refused = assertIs<ClosedTestDecision.Refused>(decision, "$how: the build stops")
        assertTrue(mode in refused.message, "$how: the line names the mode's property: ${refused.message}")
        assertEquals(1, refused.message.trim().lines().size, "$how: one line: ${refused.message}")
    }

    @Test
    fun theModeAloneOnTheReleaseBundleTask_makesTheClosedTestBundle() {
        assertEquals(ClosedTestDecision.ClosedTestBundle, decide(mapOf(mode to on)))
    }

    /** Without the mode's property nothing changes, whatever else the command line holds. */
    @Test
    fun withoutTheMode_theBuildIsAsBefore() {
        val lines: List<Triple<Map<String, String>, List<String>, Set<String>>> = listOf(
            Triple(emptyMap(), bundle, emptySet()),
            Triple(emptyMap(), listOf(":app-android:assembleRelease"), emptySet()),
            Triple(emptyMap(), listOf(":app-android:testDebugUnitTest"), emptySet()),
            Triple(emptyMap(), emptyList(), emptySet()),
            Triple(emptyMap(), bundle, setOf(":checkReleaseWording")),
            Triple(emptyMap(), listOf(":app-android:assembleDebug"), emptySet()),
            Triple(mapOf("andvariApplicationId" to "com.example.other"), bundle, emptySet()),
            Triple(mapOf("andvariScreens" to ""), listOf(":app-android:testDebugUnitTest"), emptySet()),
        )
        for ((properties, tasks, excluded) in lines) {
            assertEquals(ClosedTestDecision.NotAsked, decide(properties, tasks, excluded), "$properties $tasks -x $excluded")
        }
    }

    /**
     * Only the one value asks for the bundle. Any other, `-P<mode>` with no value (which Gradle reads as the empty value)
     * and "false" among them, is a refusal: never silently on, never silently off.
     */
    @Test
    fun theModeWithAnyOtherValue_isRefused() {
        for (value in listOf("", "false", "TRUE", "True", "1", "yes", "on", " true", "true ", "true\n", "\"true\"", "true,true")) {
            assertRefused(decide(mapOf(mode to value)), "value '$value'")
        }
    }

    /**
     * The mode makes the release bundle and nothing else: never an APK (the release one people install, or any other),
     * never a debug build, never a test run, never a task spelt another way (Gradle accepts abbreviations and names
     * without a path, which would let the mode reach tasks the release tooling never asks for), and never the bundle
     * task beside another task.
     */
    @Test
    fun theModeWithAnyOtherTask_isRefused() {
        val others = listOf(
            listOf(":app-android:assembleRelease"),
            listOf(":app-android:packageRelease"),
            listOf(":app-android:assembleDebug"),
            listOf(":app-android:bundleDebug"),
            listOf(":app-android:installRelease"),
            listOf(":app-android:testDebugUnitTest"),
            listOf(":app-android:testReleaseUnitTest"),
            listOf(":app-android:writeReleaseResValuesForTests"),
            listOf("bundleRelease"),
            listOf("app-android:bundleRelease"),
            listOf(":app-android:bR"),
            listOf(":app-android:bundleR"),
            listOf("bR"),
            listOf("assemble"),
            listOf("build"),
            emptyList(),
            listOf(ClosedTestSeam.BUNDLE_TASK, ":app-android:assembleRelease"),
            listOf(":app-android:assembleRelease", ClosedTestSeam.BUNDLE_TASK),
            listOf(ClosedTestSeam.BUNDLE_TASK, ":app-android:bundleDebug"),
            listOf(ClosedTestSeam.BUNDLE_TASK, "assemble"),
            listOf(ClosedTestSeam.BUNDLE_TASK + " "),
            listOf(ClosedTestSeam.BUNDLE_TASK.uppercase()),
        )
        for (tasks in others) assertRefused(decide(mapOf(mode to on), tasks), "tasks $tasks")
    }

    /**
     * Nothing is left out of the closed-test bundle's build: not the words check, not the store constants' check, not the
     * release key's check, nor any other task. `-x` given at all is a refusal.
     */
    @Test
    fun theModeWithAnyTaskLeftOut_isRefused() {
        val leftOut = listOf(
            setOf(":checkReleaseWording"),
            setOf("checkReleaseWording"),
            setOf(":checkReleaseWordingScan"),
            setOf(":app-android:checkStoreConstants"),
            setOf(":app-android:checkReleaseSigningKey"),
            setOf(":app-android:lintVitalRelease"),
            setOf(":app-android:generateAndvariBuildConstants"),
            setOf("anything"),
        )
        for (excluded in leftOut) assertRefused(decide(mapOf(mode to on), bundle, excluded), "-x $excluded")
    }

    /**
     * The mode is the only property on its command line. An application id, of this app or another, never goes with it,
     * nor the screen-drawing properties, nor any other property at all, with any value.
     */
    @Test
    fun theModeWithAnyOtherProperty_isRefused() {
        val others = listOf(
            "someOther" to "",
            "andvariApplicationId" to "com.andvaripass.app",
            "andvariApplicationId" to "com.example.other",
            "andvariScreens" to "",
            "andvariScreensOnly" to "a",
            "android.injected.signing.store.file" to "/tmp/k.jks",
            "someOther" to "1",
        )
        for ((name, value) in others) assertRefused(decide(mapOf(mode to on, name to value)), "with $name=$value")
    }

    /**
     * A property only like the mode's name never makes the closed-test bundle: another case, a space, a missing or extra
     * part, the prefixes Gradle uses for environment variables and system properties, a letter from another alphabet, an
     * invisible character. Either nothing is asked or the build stops; it is never the bundle.
     */
    @Test
    fun aNameOnlyLikeTheMode_neverMakesTheClosedTestBundle() {
        val alike = listOf(
            mode.lowercase(),
            mode.uppercase(),
            mode.replaceFirstChar { it.uppercase() },
            " $mode",
            "$mode ",
            mode.dropLast(1),
            "$mode.x",
            mode.replace('.', '_'),
            "org.gradle.project.$mode",
            "ORG_GRADLE_PROJECT_$mode",
            ClosedTestSeam.BUILD_SCRIPT_ENV,
            mode.replaceFirst("a", "\u0430"),
            mode + "\u200B",
            "\uFEFF" + mode,
        )
        for (name in alike) {
            for (properties in listOf(mapOf(name to on), mapOf(name to on, "someOther" to "false"))) {
                val decision = decide(properties)
                assertFalse(decision == ClosedTestDecision.ClosedTestBundle, "'$name' made the closed-test bundle")
            }
        }
    }

    /** The answer depends on the command line alone: asked twice, the same answer, and the arguments untouched. */
    @Test
    fun theDecisionIsTheSameEveryTime() {
        val lines = listOf(
            mapOf(mode to on) to bundle,
            mapOf(mode to "yes") to bundle,
            mapOf(mode to on) to listOf(":app-android:assembleRelease"),
            emptyMap<String, String>() to bundle,
        )
        for ((properties, tasks) in lines) {
            assertEquals(decide(properties, tasks), decide(properties, tasks), "$properties $tasks")
        }
    }
}
