package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ExportKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The base a sheet's list carries is built in the same build as the sheet's own page, yet it is no page read of its own:
 * a tap of the sheet's list acts, from the list just read and kept across another read of the same page, at each key and
 * on a page opened inside Settings. A tap kept from Settings' own list from before a page was opened inside it does
 * nothing.
 */
class IphoneSheetFreshTapsTest {
    /**
     * Attack: a build that says its sheet twice keeping the first key or the first base, a base's own page name taken for
     * the sheet's page, or a call outside a build leaving a sheet on the next list.
     */
    @Test
    fun theLastSheetOfABuildWinsAndACallOutsideABuildDoesNothing() {
        val crashes = Crashes()
        val form = IphoneForm(model(fake(io.silencelen.andvari.core.app.fake.FakeScene.FIRST_RUN), crashes), null, {}, {})
        fun line(id: String): IphoneRow = IphoneRow.Line(id, IphoneText.Plain(id), IphoneLineLook.QUIET)
        form.sheet(IphoneSheet.EDIT) { listOf(line("outside.base")) }
        val l = form.list("case", false, false, false) {
            form.page("own")
            form.sheet(IphoneSheet.SETTINGS) {
                form.page("first.base")
                listOf(line("first.base.row"))
            }
            form.sheet(IphoneSheet.NEW) {
                form.page("second.base")
                listOf(line("second.base.row"))
            }
            listOf(line("own.row"))
        }
        assertEquals<String?>(IphoneSheet.NEW.key, sheetOf(l), "the last key of the build")
        val base = assertNotNull(sheetBaseOf(l), "a base with the key")
        assertEquals<List<String>>(listOf("second.base.row"), base.rows.map { it.id }, "the last base of the build")
        assertEquals<String>("case/page:own", l.pageMark, "the sheet's page keeps its own name")
        assertEquals<String>("case/page:second.base", base.pageMark, "the base keeps the name it gave itself")
        assertEquals<List<String>>(listOf("own.row"), l.rows.map { it.id }, "the sheet's own rows")
        val next = form.list("case", false, false, false) { listOf(line("own.row")) }
        assertEquals<String?>(null, sheetOf(next), "no sheet on a list whose build says none")
        assertEquals<IphoneRowList?>(null, sheetBaseOf(next), "and no base")
        crashes.none()
    }

    /** One sheet: its key, how it opens, the id of its own way back, and whether that way back acted. */
    private class Opens(val key: String, val open: (SheetBed) -> Unit, val back: (SheetBed) -> String, val acted: (SheetBed) -> Boolean)

    /** One page opened inside Settings: how it opens, its own press that leaves it, and whether it is gone. */
    private class Push(val what: String, val open: (SheetBed) -> Unit, val out: String, val gone: (SheetBed) -> Boolean)

    /** The root of the editor that stands: the item's, else the new item's. */
    private fun editorRoot(b: SheetBed): String {
        val edit = b.m.itemOnShow.value?.editor
        if (edit != null) return SheetKeys.EDIT_ROOT + edit.number
        return SheetKeys.NEW_ROOT + assertNotNull(b.m.addingItem, "the bed: an editor stands").number
    }

    private val sheets = listOf(
        Opens(SheetKeys.SETTINGS, { it.settings() }, { IphoneVaultRows.SETTINGS_BACK }, { !it.m.settingsOnShow() }),
        Opens(SheetKeys.EDIT, { it.edit(it.login) }, { "${editorRoot(it)}.back" }, { "${editorRoot(it)}.leave.ask" in it.ids() }),
        Opens(SheetKeys.NEW, { it.add("login") }, { "${editorRoot(it)}.back" }, { "${editorRoot(it)}.leave.ask" in it.ids() }),
    )

    private val pushes = listOf(
        Push("an item's page", { b ->
            b.actions.openItem(b.login)
            b.seen()
        }, IphoneItemRows.BACK, { it.m.itemOnShow.value == null }),
        Push("the export", { b ->
            b.actions.openExport(ExportKind.CSV) {}
            b.seen()
        }, IphoneExportRows.CANCEL, { it.m.contentState.value?.exporting == null }),
    )

    /** The tap of the way back or the press [id] that [l] draws. */
    private fun tapIn(b: SheetBed, l: IphoneRowList, id: String): IphoneTap = when (val r = b.rows(l).single { it.id == id }) {
        is IphoneRow.Back -> r.tap
        is IphoneRow.Press -> r.tap
        else -> fail("$id: neither a way back nor a press")
    }

    /** Attack: the base's build counted as a page read of its own, so that a tap of the sheet's list just read does nothing. */
    @Test
    fun aTapOfTheSheetsListJustReadActsAtEveryKey() {
        for (s in sheets) {
            val b = SheetBed()
            s.open(b)
            val l = b.list()
            assertEquals<String?>(s.key, sheetOf(l), "${s.key}: the bed: the sheet")
            assertNotNull(sheetBaseOf(l), "${s.key}: the bed: its base")
            tapIn(b, l, s.back(b)).press(emptyMap())
            b.seen()
            assertTrue(s.acted(b), "${s.key}: the way back of the list just read acts")
            b.crashes.none()
        }
    }

    /** Attack: a read of the same sheet's page again, its base built again, refusing the taps of the list read before it. */
    @Test
    fun aTapKeptAcrossAReadOfTheSamePageActsAtEveryKey() {
        for (s in sheets) {
            val b = SheetBed()
            s.open(b)
            val kept = b.list()
            val again = b.list()
            assertEquals<String>(kept.pageMark, again.pageMark, "${s.key}: the bed: the same page")
            assertEquals<String?>(s.key, sheetOf(again), "${s.key}: the bed: the sheet")
            assertNotNull(sheetBaseOf(again), "${s.key}: the bed: the base built again")
            tapIn(b, kept, s.back(b)).press(emptyMap())
            b.seen()
            assertTrue(s.acted(b), "${s.key}: the way back kept across a read of the same page acts")
            b.crashes.none()
        }
    }

    /**
     * Attack: a page opened inside Settings whose own taps do nothing (its base counted as another page read); a tap kept
     * from Settings' list from before the page was opened acting on it; Settings' own taps dead once the page is gone.
     */
    @Test
    fun insideSettingsThePagesOwnTapsActAndSettingsTapsKeptFromBeforeDoNot() {
        for (p in pushes) {
            val b = SheetBed()
            b.settings()
            val settings = b.list()
            val keptBack = tapIn(b, settings, IphoneVaultRows.SETTINGS_BACK)
            p.open(b)
            assertFalse(p.gone(b), "${p.what}: the bed: opened inside Settings")
            val pushed = b.list()
            assertEquals<String?>(SheetKeys.SETTINGS, sheetOf(pushed), "${p.what}: the bed: in Settings' sheet")
            assertNotEquals<String>(settings.pageMark, pushed.pageMark, "${p.what}: the bed: another page of the sheet")

            keptBack.press(emptyMap())
            b.seen()
            assertTrue(b.m.settingsOnShow(), "${p.what}: Settings' way back kept from before the page does nothing")
            assertFalse(p.gone(b), "${p.what}: the page still stands")
            assertEquals<String>(pushed.pageMark, b.list().pageMark, "${p.what}: the same page")

            tapIn(b, b.list(), p.out).press(emptyMap())
            b.seen()
            assertTrue(p.gone(b), "${p.what}: its own press of the list just read acts")
            val again = b.list()
            assertEquals<String?>(SheetKeys.SETTINGS, sheetOf(again), "${p.what}: Settings again, in its sheet")
            assertEquals<String>(settings.pageMark, again.pageMark, "${p.what}: Settings' own page again")

            tapIn(b, again, IphoneVaultRows.SETTINGS_BACK).press(emptyMap())
            b.seen()
            assertFalse(b.m.settingsOnShow(), "${p.what}: Settings' way back of the list just read acts")
            b.noSheet("${p.what}: Settings left")
            b.crashes.none()
        }
    }
}
