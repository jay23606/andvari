package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.CsvWarnFirstSeam.TICK_WORDS
import io.silencelen.andvari.core.app.content.CsvWarnFirstSeam.WARNING_WORDS
import io.silencelen.andvari.core.app.content.CsvWarnFirstSeam.csvFile
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Spec 07 §1 and spec 06: a CSV export holds every password in plain text, so the content makes no CSV until the
 * plain-text warning's tick is given, with or without formula cells; the formula cells' tick stays its own; the
 * encrypted backup asks for no tick. One content serves Android, the computer and the iPhone (the fake runs the same
 * controller as the engine), so these hold all three at once.
 */
class CsvWarnFirstEngineTest {
    private val personal = FakeVaultContent.PERSONAL_VAULT_ID

    /** A content with one login, and a second whose username a spreadsheet would run as a formula when [formula]. */
    private fun content(formula: Boolean = false): FakeVaultContent {
        val c = FakeVaultContent()
        c.seedLogin(personal, "Bank", "me", "pw", "https://bank.example.com")
        if (formula) c.seedLogin(personal, "Calc", "=1+1", "pw", "https://calc.example.com")
        return c
    }

    private fun FakeVaultContent.openCsv() {
        assertEquals(ActionResult.Ok, runBlocking { openExport(ExportKind.CSV) })
        assertNotNull(state.exporting, "the bed: the CSV export is open")
    }

    /** The refusal left nothing made: a later "saved" from the platform says nothing, and the screen says why. */
    private fun FakeVaultContent.assertNothingMade(what: String, file: ExportFile?) {
        assertNull(file, "$what: no CSV is made")
        val v = assertNotNull(state.exporting, "$what: the screen stays open")
        assertNotNull(v.error, "$what: the screen says why nothing was made")
        exportSaved("picked.csv", "")
        assertNull(state.exporting?.done, "$what: no file was handed over, so none is said to be saved")
    }

    @Test
    fun theWarningAndItsTickHaveSharedWordsOfTheirOwn() {
        val warning = assertNotNull(WARNING_WORDS, "the warning's shared copy key")
        val tick = assertNotNull(TICK_WORDS, "the tick's shared copy key")
        assertTrue(warning.isNotBlank() && tick.isNotBlank())
        assertNotEquals(warning, tick, "the tick is not the warning")
        assertNotEquals(ExportCopy.FORMULA_ACK, tick, "the plain-text tick is not the formula tick")
        assertNotEquals(ExportCopy.FORMULA_WARNING, warning)
    }

    @Test
    fun noPlainTickMakesNoCsvWhereNoCellIsListed() {
        for (formulaTick in listOf(false, true)) {
            val c = content()
            c.openCsv()
            assertEquals(emptyList(), assertNotNull(c.state.exporting).formulaCells, "the bed: no formula cell")
            c.assertNothingMade("formula tick $formulaTick", csvFile(c, formulaTick = formulaTick, plainTick = false))
        }
    }

    @Test
    fun noPlainTickMakesNoCsvWhereCellsAreListed() {
        for (formulaTick in listOf(false, true)) {
            val c = content(formula = true)
            c.openCsv()
            assertEquals(1, assertNotNull(c.state.exporting).formulaCells.size, "the bed: one formula cell")
            c.assertNothingMade("formula tick $formulaTick", csvFile(c, formulaTick = formulaTick, plainTick = false))
        }
    }

    @Test
    fun aRefusalWithoutThePlainTickIsNotUndoneByAskingAgainWithoutIt() {
        val c = content()
        c.openCsv()
        repeat(3) { c.assertNothingMade("ask ${it + 1}", csvFile(c, formulaTick = true, plainTick = false)) }
    }

    @Test
    fun thePlainTickWithoutTheFormulaTickStillMakesNothingWhereCellsAreListed() {
        val c = content(formula = true)
        c.openCsv()
        c.assertNothingMade("cells not ticked", csvFile(c, formulaTick = false, plainTick = true))
        assertEquals(ExportCopy.FORMULA_ACK_NEEDED, assertNotNull(c.state.exporting).error, "the formula refusal, as today")
    }

    @Test
    fun thePlainTickMakesTheCsvWhereNoCellIsListed() {
        val c = content()
        c.openCsv()
        val file = assertNotNull(csvFile(c, formulaTick = false, plainTick = true), "made with the plain tick alone")
        val text = file.bytes.decodeToString()
        assertTrue(text.contains("Bank") && text.contains("bank.example.com"), "the login is in the file")
        c.exportSaved(file.fileName, "")
        assertNotNull(assertNotNull(c.state.exporting).done, "the saved line follows the file")
    }

    @Test
    fun bothTicksMakeTheCsvOnceWithEveryLogin() {
        val c = content(formula = true)
        c.openCsv()
        val file = assertNotNull(csvFile(c, formulaTick = true, plainTick = true))
        val rows = file.bytes.decodeToString().lines().filter { it.isNotBlank() }
        assertEquals(3, rows.size, "a heading, then Bank and Calc")
        assertTrue(rows.drop(1).any { it.contains("Bank") } && rows.drop(1).any { it.contains("Calc") })
        assertNull(assertNotNull(c.state.exporting).error)
    }

    @Test
    fun aClosedExportMakesNothingEvenWithBothTicks() {
        val c = content()
        c.openCsv()
        c.closeExport()
        assertNull(csvFile(c, formulaTick = true, plainTick = true))
        assertNull(c.state.exporting)
    }

    @Test
    fun theEncryptedBackupAsksForNoTick() = runBlocking<Unit> {
        val c = content(formula = true)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        val v = assertNotNull(c.state.exporting)
        assertEquals(ExportKind.BACKUP, v.kind)
        assertEquals(emptyList(), v.formulaCells, "a backup lists no cell")
        val made = assertNotNull(c.backupFile(FakeScenes.PASSWORD, FakeScenes.PASSWORD), "the backup is made with no tick")
        assertTrue(made.fileName.endsWith(".andvari"))
        assertFalse(made.bytes.decodeToString().contains("bank.example.com"), "the backup holds no login in plain text")
        assertNull(assertNotNull(c.state.exporting).error)
    }
}
