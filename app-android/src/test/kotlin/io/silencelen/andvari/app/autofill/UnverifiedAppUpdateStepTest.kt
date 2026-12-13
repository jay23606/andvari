package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.app.autofill.AppSaveGateRig.Companion.BANK
import io.silencelen.andvari.app.autofill.AppSaveGateRig.Companion.BANK_LABEL
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.app.trust.UiText
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.client.autofill.AppFillGate
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The update step names both the saved login and the app that asks (by its label, with its package), in the approved
 * words for it, drawn before the control that updates the password. The words are the app's copy keys; these tests
 * name the keys and never read their words, only that each has approved words and which values it takes.
 *
 * Control: a capture listed for any other reason is not drawn as the update step.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class UnverifiedAppUpdateStepTest {
    private val rig = AppSaveGateRig()

    @Before
    fun setUp() = rig.setUp()

    @After
    fun tearDown() = rig.tearDown()

    private fun key(name: String): Placeholder =
        Placeholder.entries.firstOrNull { it.name == name } ?: fail("no copy key named $name for the update step")

    private val stepKeyNames = listOf(AppSaveGateSeam.KEY_TITLE, AppSaveGateSeam.KEY_LINE, AppSaveGateSeam.KEY_NOT_VERIFIED, AppSaveGateSeam.KEY_UPDATE, AppSaveGateSeam.KEY_KEEP)

    /** The values a line shows: its own text, or the values a copy key line is given. */
    private fun shownValues(line: UiText): List<String> = when (line) {
        is UiText.Plain -> listOf(line.text)
        is UiText.Ph -> line.args
    }

    private fun placeholderOf(line: UiText): Placeholder? = (line as? UiText.Ph)?.placeholder

    /** The listed capture a save from the sheet left, with the bank's package standing as [arrange] made it. */
    private fun listedAfterASave(arrange: () -> Unit): PendingSaveView {
        arrange()
        assertTrue(AppSaveGateSeam.gateVerdict(rig.ctx, BANK) != AppFillGate.Verdict.SILENT, "rig: the gate asks about this case")
        val v = rig.vault()
        assertEquals(AutofillSave.Outcome.QUEUED, rig.saveOnTheSheet(v), "rig: queued")
        rig.appReads(v)
        val listed = v.c.state.pendingSaves
        assertEquals(1, listed.size, "the save waits as one step (it was applied by itself if nothing is listed): $listed")
        return listed.single()
    }

    @Test
    fun theStepNamesTheLoginAndTheAppInTheApprovedWordsBeforeItsControls() {
        class Case(val name: String, val label: String?, val arrange: () -> Unit)
        val cases = listOf(
            Case("an app from the downloads, signed by another", BANK_LABEL) { rig.install(BANK, AppSaveGateRig.Source.PACKAGE_INSTALLER, rig.takenSigner) },
            Case("not installed: known only by its package", null) { rig.uninstall(BANK) },
        )
        for (c in cases) {
            val case = c.name
            val label = c.label
            val arrange = c.arrange
            val view = listedAfterASave(arrange)
            val step = assertNotNull(AppSaveGateSeam.stepOf(view), "$case: the listed capture is not the update step")
            assertEquals(BANK, step.appPackage, "$case: the step's app")

            val title = key(AppSaveGateSeam.KEY_TITLE)
            val line = key(AppSaveGateSeam.KEY_LINE)
            val notVerified = key(AppSaveGateSeam.KEY_NOT_VERIFIED)
            val update = key(AppSaveGateSeam.KEY_UPDATE)
            val keep = key(AppSaveGateSeam.KEY_KEEP)
            for (k in listOf(title, line, notVerified, update, keep)) {
                val words = assertNotNull(k.words, "$case: ${k.name} has no approved words (a placeholder would show)")
                val slots = Regex("\\{(\\d)}").findAll(words).map { it.groupValues[1] }.toSet()
                val want = when (k) {
                    line -> setOf("0", "1")
                    notVerified -> setOf("0")
                    else -> emptySet()
                }
                assertEquals(want, slots, "$case: the values ${k.name} takes")
            }

            val lines = AppSaveGateSeam.stepLines(view)
            val keys = lines.map { placeholderOf(it) }
            val at = { p: Placeholder -> keys.indexOf(p) }
            assertTrue(at(title) >= 0, "$case: the step's title is drawn: $keys")
            assertTrue(at(line) > at(title), "$case: the line naming the app and the login comes under the title: $keys")
            assertTrue(at(notVerified) > at(line), "$case: the line saying the app is not verified comes under it: $keys")
            assertFalse(Placeholder.PENDING_SAVE_REPLACES in keys, "$case: the step's line says what it replaces; the list's own line is not drawn beside it")

            val appShown = AppFillGate.oneLine(label) ?: BANK
            val lineArgs = assertIs<UiText.Ph>(lines[at(line)]).args
            assertEquals(listOf(appShown, "Bank"), lineArgs, "$case: the line names the app (its label made safe, else its package) and the saved login")
            assertEquals(listOf(appShown), assertIs<UiText.Ph>(lines[at(notVerified)]).args, "$case: the not verified line names the same app")
            assertTrue(
                lines.drop(at(line)).any { l -> shownValues(l).any { it.contains(BANK) } },
                "$case: the app's package is shown with it: ${lines.map { shownValues(it) }}",
            )

            val controls = AppSaveGateSeam.stepControls(view)
            assertTrue(update in controls, "$case: the step's update control: $controls")
            assertTrue(keep in controls, "$case: the step's keep control: $controls")
            assertFalse(Placeholder.PENDING_SAVE_SAVE in controls || Placeholder.PENDING_SAVE_DISCARD in controls, "$case: the list's own Save and Discard are not drawn beside the step's controls: $controls")
            rig.uninstall(BANK)
        }
    }

    @Test
    fun theScreenDrawsTheRowsLinesBeforeTheConfirmControl() {
        val src = File("src/main/kotlin/" + AppSaveGateSeam.SCREEN_FILE).readText()
        assertTrue(src.contains(AppSaveGateSeam.SCREEN_SECTION), "the section that draws the listed captures")
        val section = src.substringAfter(AppSaveGateSeam.SCREEN_SECTION).substringBefore("\n}\n")
        assertTrue(section.contains(AppSaveGateSeam.ROWS_LOOP), "the loop over the listed captures")
        val rows = section.substringAfter(AppSaveGateSeam.ROWS_LOOP)
        val lines = rows.indexOf(AppSaveGateSeam.STEP_LINES_CALL)
        val controls = rows.indexOf(AppSaveGateSeam.STEP_CONTROLS_CALL)
        val confirm = rows.indexOf(AppSaveGateSeam.CONFIRM_CALL)
        assertTrue(lines >= 0, "each row draws its lines from ${AppSaveGateSeam.STEP_LINES_CALL}")
        assertTrue(controls >= 0, "each row draws its controls from ${AppSaveGateSeam.STEP_CONTROLS_CALL}")
        assertTrue(confirm >= 0, "the row's confirm control calls ${AppSaveGateSeam.CONFIRM_CALL}")
        assertTrue(lines < confirm, "the lines are drawn before the confirm control")
    }

    @Test
    fun aCaptureListedForAnyOtherReasonIsNotDrawnAsTheStep() {
        // An app the gate fills without asking; its capture is held only because it is not newer than the login.
        rig.install(BANK, AppSaveGateRig.Source.PLAY_STORE, rig.realSigner)
        assertEquals(AppFillGate.Verdict.SILENT, AppSaveGateSeam.gateVerdict(rig.ctx, BANK), "rig: the Play Store's install")
        val v = rig.vault()
        v.c.nowMs -= 60_000
        assertEquals(AutofillSave.Outcome.QUEUED, rig.saveOnTheSheet(v), "rig: queued")
        rig.appReads(v)
        val view = v.c.state.pendingSaves.single()
        assertNull(AppSaveGateSeam.stepOf(view), "a capture the gate does not hold back is never the update step")
        val names = AppSaveGateSeam.stepLines(view).mapNotNull { placeholderOf(it)?.name } + AppSaveGateSeam.stepControls(view).map { it.name }
        assertTrue(names.none { it in stepKeyNames }, "drawn with the step's words: $names")
    }
}
