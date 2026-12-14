package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ImportCopy
import io.silencelen.andvari.core.client.ImportsKeepAndNameSeam.Skip
import io.silencelen.andvari.core.client.ImportsKeepAndNameSeam.advisesDelete
import io.silencelen.andvari.core.client.ImportsKeepAndNameSeam.shownSkipped
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The CSV import as every app meets it: Android, the computer and the iPhone all hand the picked file's raw bytes to
 * the shared content's importCsv and draw its [io.silencelen.andvari.core.app.CsvImportView] (the fake runs the same
 * controller as the engine), so these hold all three at once.
 */
class ImportsKeepAndNameContentTest {
    private val bw = "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n"

    @Test
    fun aLoginHoldingOnlyATwoStepKeyLands() = runBlocking<Unit> {
        val c = FakeVaultContent()
        assertEquals(ActionResult.Ok, c.importCsv((bw + ",,login,Bank 2FA,,,0,,,,JBSWY3DPEHPK3PXP\n").encodeToByteArray()))
        assertEquals(1, assertNotNull(c.state.csvImport).toImport, "the row holding only a two-step key is planned as an item")
        assertEquals(ActionResult.Ok, c.confirmImport())
        val summary = c.state.items.singleOrNull { it.name == "Bank 2FA" }
        assertNotNull(summary, "the item is in the vault")
        val detail = assertNotNull(c.itemDetail(summary.itemId))
        assertTrue(detail.hasTotp, "it carries the two-step key")
        assertFalse(detail.hasPassword, "and nothing it did not hold")
    }

    @Test
    fun aFileThatIsNotUtf8IsRefusedAndNothingIsPlannedOrAdded() = runBlocking<Unit> {
        val c = FakeVaultContent()
        val bytes = "name,url,username,password,note\nBank,https://bank.example,anna,Gr".encodeToByteArray() +
            byteArrayOf(0xFC.toByte(), 0xDF.toByte()) + "e-2024,\n".encodeToByteArray()
        val r = c.importCsv(bytes)
        assertTrue(r is ActionResult.Failed, "the file is refused: $r")
        assertEquals(ImportCopy.forCode("not_utf8"), r.message, "the refusal is the not_utf8 line")
        assertNotEquals(ImportCopy.forCode("not a known code"), r.message, "a line of its own, not the generic could-not-read line")
        assertNull(c.state.csvImport, "no plan is open")
        assertTrue(c.state.items.isEmpty(), "nothing was added")
    }

    /** Control: a BOM and valid UTF-8 import unchanged through the shared content. */
    @Test
    fun control_aBomAndValidUtf8ImportUnchanged() = runBlocking<Unit> {
        val c = FakeVaultContent()
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "name,url,username,password,note\nBank,https://bank.example,anna,Gr\u00fc\u00dfe-2024,\n".encodeToByteArray()
        assertEquals(ActionResult.Ok, c.importCsv(bytes))
        assertEquals(1, assertNotNull(c.state.csvImport).toImport)
        assertEquals(ActionResult.Ok, c.confirmImport())
        assertEquals(listOf("Bank"), c.state.items.map { it.name })
    }

    @Test
    fun theImportScreenNamesEverySkippedRowByLineAndTheDoneStepListsThemWithNoDeleteAdvice() = runBlocking<Unit> {
        val c = FakeVaultContent()
        // line 2 imports; line 3 is a card (a kind not read); line 4 holds nothing.
        val csv = (bw + ",,login,Shop,,,0,https://shop.example,ana,pw1,\n,,card,Visa,,,0,,,,\n,,login,,,,0,,,,\n").encodeToByteArray()
        val want = listOf(Skip(3, "unknown_type"), Skip(4, "empty"))
        assertEquals(ActionResult.Ok, c.importCsv(csv))
        val plan = assertNotNull(c.state.csvImport)
        assertEquals(1, plan.toImport)
        assertEquals(want, shownSkipped(plan).sortedBy { it.line }, "the plan step names every row it will not import")
        assertEquals(ActionResult.Ok, c.confirmImport())
        val done = assertNotNull(c.state.csvImport)
        assertNotNull(done.done, "the import is done")
        assertEquals(want, shownSkipped(done).sortedBy { it.line }, "the done step lists every skipped row by line and reason")
        assertFalse(advisesDelete(done), "a row that held something was not imported: no advice to delete the file")
    }

    /** Only an empty row skipped: the done step lists it and still advises deleting the file. */
    @Test
    fun onlyAnEmptyRowSkippedTheDoneStepListsItAndStillAdvisesDeletion() = runBlocking<Unit> {
        val c = FakeVaultContent()
        val csv = (bw + ",,login,Shop,,,0,https://shop.example,ana,pw1,\n,,login,,,,0,,,,\n").encodeToByteArray()
        assertEquals(ActionResult.Ok, c.importCsv(csv))
        assertEquals(ActionResult.Ok, c.confirmImport())
        val done = assertNotNull(c.state.csvImport)
        assertNotNull(done.done)
        assertEquals(listOf(Skip(3, "empty")), shownSkipped(done).sortedBy { it.line })
        assertTrue(advisesDelete(done), "only an empty row was left out: the plain-text file is still to be deleted")
    }

    /** Control: with nothing skipped, the done step still advises deleting the file. */
    @Test
    fun control_withNothingSkippedTheDoneStepAdvisesDeletingTheFile() = runBlocking<Unit> {
        val c = FakeVaultContent()
        assertEquals(ActionResult.Ok, c.importCsv("name,url,username,password,note\nShop,https://shop.example,ana,pw1,\n".encodeToByteArray()))
        assertEquals(ActionResult.Ok, c.confirmImport())
        val done = assertNotNull(c.state.csvImport)
        assertNotNull(done.done)
        assertTrue(advisesDelete(done), "the plain-text file is still to be deleted")
        assertTrue(shownSkipped(done).isEmpty(), "no row is named as skipped")
    }
}
