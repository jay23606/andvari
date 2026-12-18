package io.silencelen.andvari.app.passkey

/**
 * What the Android build makes of the closed-test mode on its own command line.
 */
internal sealed interface ClosedTestDecision {
    /** The command line does not ask for the closed-test mode: the build is exactly as it was without it. */
    data object NotAsked : ClosedTestDecision

    /**
     * The release-variant app bundle for the Google Play closed test: the passkey provider on, and the closed-test mark
     * (`bool/closed_test_build` = true) beside the switch, both in the release variant only.
     */
    data object ClosedTestBundle : ClosedTestDecision

    /** The build stops at configuration, before any task runs, with this one line. */
    data class Refused(val message: String) : ClosedTestDecision
}

/**
 * THE ONE PLACE where the closed-test passkey tests name what the change adds: the mode's name, the mark it writes into
 * the bundle, the check's new form, and the text of the few build lines the tests read.
 *
 * Every right-hand side below marked PLACEHOLDER was chosen before the code existed. Whoever builds the change replaces
 * each one with the real name, call or text and changes nothing else in these tests: no assertion, no input, no list.
 * What each entry must MEAN is written above it; a real build that cannot keep that meaning is a question for a written
 * review, not an edit here. A seam entry never filters, retries, merges or re-checks anything: the answer is the build's.
 *
 * Until the change lands, everything here compiles and answers as the build does today (no closed-test mode at all), so
 * the tests that need the mode fail for that reason and no other.
 */
internal object ClosedTestSeam {
    /**
     * The Gradle project property that asks for the closed-test bundle, and the one value that asks for it. It is read
     * from the build's own command line only (`gradle.startParameter.projectProperties`, `-P` / `--project-prop`): never
     * from a gradle.properties file, an environment variable, a system property or any file.
     *
     * PLACEHOLDERS: `"andvari.closedTestPasskeys"` and `"true"`.
     */
    const val PROPERTY: String = "andvari.closedTestPasskeys"
    const val VALUE: String = "true"

    /** The one task, spelt as the release tooling spells it, that the mode may be given with. PLACEHOLDER: `":app-android:bundleRelease"`. */
    const val BUNDLE_TASK: String = ":app-android:bundleRelease"

    /**
     * The resource the closed-test bundle carries beside `bool/passkeys_switch`, as `bool/<name>` = true. No other build
     * carries it at all, in any configuration, with any value.
     *
     * PLACEHOLDER: `"closed_test_build"`.
     */
    const val MARK: String = "closed_test_build"

    /**
     * The command form of scripts/passkeys-switch.sh that answers yes (exit 0) only for a closed-test bundle:
     * `passkeys-switch.sh <EXPECT_FLAG> <file.aab>`.
     *
     * PLACEHOLDER: `"--expect-closed-test"`.
     */
    const val EXPECT_FLAG: String = "--expect-closed-test"

    /**
     * The function the same file defines for callers that source it with PASSKEYS_SWITCH_LIB_ONLY=1, beside
     * `passkeys_switch_on`: `<EXPECT_FUNCTION> <file.aab>` returns 0 only for a closed-test bundle, never ends the caller.
     *
     * PLACEHOLDER: `"passkeys_switch_closed_test"`.
     */
    const val EXPECT_FUNCTION: String = "passkeys_switch_closed_test"

    /**
     * The environment variable name scripts/build.sh refuses beside any environment value that names [PROPERTY]. Gradle
     * never reads it; build.sh refuses it so that no one can think it asks for anything. PLACEHOLDER: `"ANDVARI_CLOSED_TEST_PASSKEYS"`.
     */
    const val BUILD_SCRIPT_ENV: String = "ANDVARI_CLOSED_TEST_PASSKEYS"

    // ---- The decision, as app-android/build.gradle.kts makes it ------------------------------------------------------

    /**
     * The name of the build's decision function, and the mark around it: app-android/build.gradle.kts holds it between
     * the lines `// BEGIN <DECISION_MARK>` and `// END <DECISION_MARK>`, and [DECISION_TWIN] (a file of the unit tests,
     * relative to app-android) holds the same text between the same marks, character for character, so the copy the
     * tests call is the copy the build runs (the way ReleaseSigningCheck.kt twins releaseCertificateMismatch). The
     * marked text uses the Kotlin standard library only: no Gradle API, no file, no environment, no system property.
     *
     * PLACEHOLDERS: `"closedTestPasskeysDecision"` (both) and
     * `"src/test/kotlin/io/silencelen/andvari/app/passkey/ClosedTestPasskeysDecision.kt"`.
     */
    const val DECISION_FUNCTION: String = "closedTestPasskeysDecision"
    const val DECISION_MARK: String = "closedTestPasskeysDecision"
    const val DECISION_TWIN: String = "src/test/kotlin/io/silencelen/andvari/app/passkey/ClosedTestPasskeysDecision.kt"

    /**
     * The one line of app-android/build.gradle.kts that calls the decision, word for word. Its arguments are the three
     * parts of the build's own command line and nothing else: the project properties given with -P, the task names asked
     * for, the task names excluded with -x.
     *
     * PLACEHOLDER: `"val closedTestPasskeys = closedTestPasskeysDecision(gradle.startParameter.projectProperties,
     * gradle.startParameter.taskNames, gradle.startParameter.excludedTaskNames)"` (one line).
     */
    const val DECISION_CALL: String =
        "val closedTestPasskeys = closedTestPasskeysDecision(gradle.startParameter.projectProperties, gradle.startParameter.taskNames, gradle.startParameter.excludedTaskNames)"

    /**
     * The one line, after [DECISION_CALL] and before `android {`, that stops the build with the decision's refusal.
     *
     * PLACEHOLDER: `"closedTestPasskeys.refusal?.let { throw GradleException(it) }"`.
     */
    const val REFUSAL_LINE: String = "closedTestPasskeys.refusal?.let { throw GradleException(it) }"

    /**
     * The lines inside `buildTypes { release { ... } }`, word for word with their indentation, that turn the passkey
     * switch on and write the mark for the closed-test bundle and for nothing else. The first line is the `if (` on the
     * decision's answer; inside it the two resource values, true. The default configuration's existing line
     * `resValue("bool", "passkeys_switch", PASSKEYS_ENABLED.toString())` stays as it is, so the testers' road is unchanged.
     *
     * PLACEHOLDER: the four lines below.
     */
    val RELEASE_LINES: String =
        "            if (closedTestPasskeys.closedTestBundle) {\n" +
            "                resValue(\"bool\", \"passkeys_switch\", \"true\")\n" +
            "                resValue(\"bool\", \"closed_test_build\", \"true\")\n" +
            "            }\n"

    /**
     * The decision for a command line with the project properties [projectProperties], the tasks [taskNames] and the
     * excluded tasks [excludedTaskNames]: [DECISION_FUNCTION] of [DECISION_TWIN], its answer told as a
     * [ClosedTestDecision] and nothing more.
     *
     * - [ClosedTestDecision.NotAsked] when [PROPERTY] is not a key of the properties.
     * - [ClosedTestDecision.ClosedTestBundle] only when the properties are exactly { [PROPERTY] = [VALUE] }, the tasks are
     *   exactly [ [BUNDLE_TASK] ], and nothing is excluded.
     * - [ClosedTestDecision.Refused] for every other command line that names [PROPERTY]: one line that names [PROPERTY].
     *
     * PLACEHOLDER: today's build, which has no such mode: always NotAsked. Aligned, it is the twin's call, mapped.
     */
    fun decide(projectProperties: Map<String, String>, taskNames: List<String>, excludedTaskNames: Set<String>): ClosedTestDecision {
        val answer = closedTestPasskeysDecision(projectProperties, taskNames, excludedTaskNames)
        val refusal = answer.refusal
        return when {
            refusal != null -> ClosedTestDecision.Refused(refusal)
            answer.closedTestBundle -> ClosedTestDecision.ClosedTestBundle
            else -> ClosedTestDecision.NotAsked
        }
    }
}
