package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.ImportCopy
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [s] with [view] as the import it holds open. */
private fun doneStepState(s: ContentState, view: CsvImportView): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = view, exporting = s.exporting, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/**
 * The iPhone's finished import, drawn from the views the shared content really makes for a file (the fake runs the same
 * controller as the engine): the rows not imported stay in the open, the unreadable ones named by their place in the
 * file, and the delete advice is given only when the view gives it; when it is withheld, the content's closing line
 * stands once, last.
 */
class IphoneImportDoneStepTest {
    private class Api(val ends: Ends) : AppApi by ends {
        var view: CsvImportView? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = view?.let { doneStepState(inner.state, it) } ?: inner.state
        }

        override val content: VaultContent?
            get() = ends.content?.let { Wrapped(it) }
    }

    private class Bed {
        val crashes = Crashes()
        val ends = Ends(fake(FakeScene.VAULTS))
        val api = Api(ends)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun pageRows(): List<IphoneRow> = all().filter { it.id.startsWith(ROOT) }
        fun page(): List<String> = pageRows().map { it.id }
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)

        fun show(v: CsvImportView) {
            api.view = v
            seen()
        }
    }

    private companion object {
        const val ROOT = "vault.import."
        const val COUNTS = "vault.import.counts"
        const val DONE = "vault.import.done"
        const val CLOSING = "vault.import.closing"
        const val CLOSE = "vault.import.close"
        const val BOUND = 20
        const val UNREADABLE = 25

        const val BW = "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n"
        const val GOOD = ",,login,Shop,,,0,https://shop.example,ana,pw1,\n"

        /** The view the shared content holds for [csv] once it is imported (or only planned, where not [run]). */
        fun realView(csv: String, run: Boolean = true): CsvImportView = runBlocking {
            val c = FakeVaultContent()
            assertEquals(ActionResult.Ok, c.importCsv(csv.encodeToByteArray()), "the bed: the file is read")
            if (run) assertEquals(ActionResult.Ok, c.confirmImport(), "the bed: the import runs")
            assertNotNull(c.state.csvImport, "the bed: the import is open")
        }

        fun textOf(r: IphoneRow): String? = when (r) {
            is IphoneRow.Line -> r.text.shown()
            is IphoneRow.Title -> r.text.shown()
            is IphoneRow.Press -> r.label.shown()
            else -> null
        }
    }

    @Test
    fun aRowNotImportedListsTheUnreadableRowsByTheirPlaceAndEndsWithTheClosingLineInsteadOfTheAdvice() {
        // Line 2 imports; lines 3 to 27 have the wrong number of fields.
        val csv = BW + GOOD + (1..UNREADABLE).joinToString("") { "x$it,y\n" }
        val v = realView(csv)
        assertNotNull(v.done, "the bed: done")
        assertFalse(v.advisesDelete, "the bed: a row that may hold something was not imported")
        val unreadableLines = v.skipped.filter { it.reason == "unreadable" }.map { it.line }
        assertEquals((3..UNREADABLE + 2).toList(), unreadableLines, "the bed: every bad row is in the view's list")

        val b = Bed()
        b.show(v)
        val rows = b.pageRows()

        // The unreadable rows stand in the open: the group's title with the count, then each row's place in the file.
        val title = rows.single { textOf(it) == ImportCopy.UNREADABLE_SKIPPED + " (" + UNREADABLE + ")" }
        assertIs<IphoneRow.Line>(title)
        val names = b.line(title.id + ".names").text.shown().split(", ")
        assertEquals(BOUND, names.size, "capped at $BOUND like the other groups, the count in the title")
        names.zip(unreadableLines.take(BOUND)).forEach { (name, line) ->
            assertTrue("line $line of the file" in name, "named by its place: $name")
            assertTrue(name.endsWith(": " + ImportCopy.rowError("wrong_field_count")), "and why: $name")
        }

        // No delete advice: the done line is the view's own, without it, and no other row gives it.
        assertEquals(v.done, b.line(DONE).text.shown())
        val closing = CsvImportView.NOT_IMPORTED_CLOSING
        for (r in rows) {
            val t = textOf(r) ?: continue
            if (r.id != CLOSING) assertFalse("delete" in t.lowercase(), "no advice to delete the file: ${r.id}: $t")
        }

        // The closing line, once and last, before the press that closes the page.
        assertEquals(1, rows.count { textOf(it) == closing }, "the closing line stands once")
        assertEquals(closing, b.line(CLOSING).text.shown())
        assertEquals(IphoneLineLook.PLAIN, b.line(CLOSING).look)
        assertEquals(listOf(DONE, CLOSING, CLOSE), b.page().takeLast(3), "the closing line stands last")
        b.crashes.none()
    }

    /**
     * Attack: a person who uses a screen reader deletes a file that still holds rows that were never imported, because
     * the closing line appears on the done step and nothing says it. It is a status line: it carries its announce key,
     * and a drawing again keeps that key, so the row list says it once. Its own words say that rows were left out; the
     * done line above it stays a plain line, so the two are not said over each other.
     */
    @Test
    fun theClosingLineIsAStatusLineSaidOnce() {
        val v = realView(BW + GOOD + GOOD)
        assertFalse(v.advisesDelete, "the bed: a row was left out")
        val b = Bed()
        b.show(v)
        val first = b.line(CLOSING).announceKey
        assertEquals(IphoneImportRows.CLOSING_ANNOUNCED, first, "the closing line is a status line")
        assertNull(b.line(DONE).announceKey, "the done line is not a status line")
        b.show(v)
        assertEquals(first, b.line(CLOSING).announceKey, "a drawing again keeps the first drawing's key: said once")
        b.crashes.none()
    }

    @Test
    fun aDuplicateRowStaysTheCountLineAndStillWithholdsTheAdvice() {
        val v = realView(BW + GOOD + GOOD)
        assertFalse(v.advisesDelete, "the bed: a duplicate row withholds the advice")
        val b = Bed()
        b.show(v)
        assertEquals(ImportCopy.collapsed(1), b.line("$COUNTS.0").text.shown())
        assertEquals(listOf(DONE, CLOSING, CLOSE), b.page().takeLast(3))
        b.crashes.none()
    }

    @Test
    fun withNothingLostTheAdviceStandsAndTheClosingLineDoesNot() {
        val cases = listOf(
            "nothing skipped" to (BW + GOOD),
            "only an empty row skipped" to (BW + GOOD + ",,login,,,,0,,,,\n"),
        )
        for ((what, csv) in cases) {
            val v = realView(csv)
            assertTrue(v.advisesDelete, "the bed: $what")
            val b = Bed()
            b.show(v)
            assertEquals(v.done, b.line(DONE).text.shown(), what)
            assertTrue("delete" in b.line(DONE).text.shown().lowercase(), "the advice stands: $what")
            assertFalse(CLOSING in b.page(), what)
            assertFalse(b.pageRows().any { textOf(it) == CsvImportView.NOT_IMPORTED_CLOSING }, what)
            assertEquals(listOf(DONE, CLOSE), b.page().takeLast(2), what)
            b.crashes.none()
        }
    }

    @Test
    fun beforeTheImportRunsThereIsNoClosingLine() {
        val v = realView(BW + GOOD + "x,y\n", run = false)
        assertTrue(v.skipped.isNotEmpty(), "the bed: a row is skipped")
        val b = Bed()
        b.show(v)
        assertFalse(CLOSING in b.page())
        b.crashes.none()
    }
}
