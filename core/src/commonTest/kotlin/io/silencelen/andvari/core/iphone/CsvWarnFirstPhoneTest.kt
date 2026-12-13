package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.CsvWarnFirstSeam.TICK_WORDS
import io.silencelen.andvari.core.app.content.CsvWarnFirstSeam.WARNING_WORDS
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's CSV export page, as the shared code builds it for the phone (the rows are the screen: the phone draws
 * them as handed), over the fake's real content: the plain-text warning and its tick come from the shared copy keys and
 * stand above the save press; the press stays disabled and no file reaches the phone until the tick is on; every file
 * asks again; Cancel hands nothing; the formula tick stays its own; the backup page asks for no tick.
 */
class CsvWarnFirstPhoneTest {
    private class Bed(formula: Boolean = false) {
        val crashes = Crashes()
        val api: FakeAppApi = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            val content = assertNotNull(api.fakeContent, "the bed: the vault is open")
            content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example.com")
            if (formula) content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Calc", "=1+1", "pw", "https://calc.example.com")
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun view(): ExportView? = api.content?.state?.exporting

        /** Settings, then its press for an export of [kind]: the export's page stands. */
        fun open(kind: ExportKind) {
            actions.openSettings()
            seen()
            press(if (kind == ExportKind.CSV) CSV else BACKUP).tap.press(emptyMap())
            seen()
            assertTrue(TITLE in ids(), "the bed: the export's page: ${ids()}")
            assertEquals(kind, assertNotNull(view(), "the bed: the export is open").kind)
        }

        /** Where the row whose words are [words] stands in the list; -1 where none. */
        fun indexOfWords(words: String?): Int = if (words == null) -1 else all().indexOfFirst { r ->
            when (r) {
                is IphoneRow.Line -> r.text.shown() == words
                is IphoneRow.Tick -> r.label.shown() == words
                is IphoneRow.Notice -> r.text.shown() == words
                else -> false
            }
        }

        /** The plain-text warning's tick, found by its shared words. */
        fun plainTick(): IphoneRow.Tick {
            val words = assertNotNull(TICK_WORDS, "the tick's shared copy key")
            return all().filterIsInstance<IphoneRow.Tick>().singleOrNull { it.label.shown() == words }
                ?: throw AssertionError("no tick drawn with the shared tick words: ${ids()}")
        }

        fun formulaTick(): IphoneRow.Tick = assertIs<IphoneRow.Tick>(row(ACK))

        fun tickPlain(on: Boolean) {
            plainTick().tap.tick(on)
            seen()
        }

        fun save() {
            press(SAVE).tap.press(emptyMap())
            seen()
        }

        /** The file a list offers the phone now, taken once; null where none waits. */
        fun taken(): IphoneFile? = screens.rows.takeFile()
    }

    private companion object {
        const val TITLE = "vault.export.title"
        const val ACK = "vault.export.ack"
        const val SAVE = "vault.export.save"
        const val CANCEL = "vault.export.cancel"
        const val CSV = "vault.settings.backup.csv"
        const val BACKUP = "vault.settings.backup.backup"
    }

    @Test
    fun theCsvPageDrawsTheWarningAndItsTickAboveTheSavePress() {
        val b = Bed()
        b.open(ExportKind.CSV)
        val warning = b.indexOfWords(assertNotNull(WARNING_WORDS, "the warning's shared copy key"))
        assertTrue(warning >= 0, "the warning is drawn with the shared words: ${b.ids()}")
        val tick = b.ids().indexOf(b.plainTick().id)
        assertTrue(tick >= 0, "the tick is drawn: ${b.ids()}")
        val save = b.ids().indexOf(SAVE)
        assertTrue(save >= 0, "the save press is drawn")
        assertTrue(warning < save, "the warning stands above the save press")
        assertTrue(tick < save, "the tick stands above the save press")
        assertTrue(warning < tick, "the warning, then its tick")
        assertFalse(b.plainTick().on, "a new export starts unticked")
        assertTrue(b.plainTick().enabled)
        b.crashes.none()
    }

    @Test
    fun theSavePressWaitsForThePlainTickAndNoFileReachesThePhoneBefore() {
        val b = Bed()
        b.open(ExportKind.CSV)
        assertFalse(b.plainTick().on)
        assertFalse(b.press(SAVE).enabled, "the save press is disabled until the tick is on")

        // A tap of the disabled press, and a kept tap of an older list asked directly, hand nothing.
        b.save()
        assertNull(b.taken(), "no file reaches the phone")
        val opening = assertNotNull(b.m.exportOpeningNow())
        var answered: IphoneFile? = null
        CsvWarnFirstPhoneSeam.saveDirect(b.actions, formulaTick = true, plainTick = false, opening = opening) { answered = it }
        b.seen()
        assertNull(answered, "nothing made without the plain tick")
        assertNull(b.taken())
        assertNull(assertNotNull(b.view()).done)

        // The tick, then the press: the file is made once and handed once.
        b.tickPlain(true)
        assertTrue(b.plainTick().on)
        assertTrue(b.press(SAVE).enabled, "enabled once the tick is on")
        b.save()
        val file = assertNotNull(b.taken(), "the file reaches the phone after the tick")
        assertNull(b.taken(), "once")
        assertTrue(file.bytes.decodeToString().contains("bank.example.com"))
        file.copied()
        file.saved("picked.csv")
        b.seen()
        assertNotNull(assertNotNull(b.view()).done, "the saved line follows the file")
        b.crashes.none()
    }

    @Test
    fun everyFileAsksAgain() {
        val b = Bed()
        b.open(ExportKind.CSV)
        b.tickPlain(true)
        b.save()
        val first = assertNotNull(b.taken())
        first.copied()
        first.saved("picked.csv")
        b.seen()
        assertFalse(b.plainTick().on, "after a saved file the tick is off again")
        assertFalse(b.press(SAVE).enabled, "and the press waits for it again")
        b.save()
        assertNull(b.taken(), "no second file on the first tick")

        b.tickPlain(true)
        b.save()
        val second = assertNotNull(b.taken(), "a fresh tick, a second file")
        second.notSaved()
        b.seen()
        assertFalse(b.plainTick().on, "a file the phone did not save asks again too")
        assertFalse(b.press(SAVE).enabled)

        // A new opening of the export starts unticked.
        b.tickPlain(true)
        b.press(CANCEL).tap.press(emptyMap())
        b.seen()
        b.open(ExportKind.CSV)
        assertFalse(b.plainTick().on, "a new opening starts unticked")
        assertFalse(b.press(SAVE).enabled)
        b.crashes.none()
    }

    @Test
    fun cancelAtTheWarningHandsNothingAndLeavesNoExport() {
        val b = Bed()
        b.open(ExportKind.CSV)
        assertTrue(b.indexOfWords(WARNING_WORDS) >= 0, "the warning is on show: ${b.ids()}")
        assertFalse(b.plainTick().on)
        b.press(CANCEL).tap.press(emptyMap())
        b.seen()
        assertNull(b.taken(), "no file reaches the phone")
        assertNull(b.view(), "the export is closed")
        assertFalse(TITLE in b.ids(), "the page is gone")
        b.crashes.none()
    }

    @Test
    fun theFormulaTickStaysItsOwn() {
        val b = Bed(formula = true)
        b.open(ExportKind.CSV)
        assertEquals(1, assertNotNull(b.view()).formulaCells.size, "the bed: one formula cell")
        b.tickPlain(true)
        assertFalse(b.formulaTick().on)
        b.save()
        assertNull(b.taken(), "the plain tick alone does not cover the formula cells")
        assertEquals(ExportCopy.FORMULA_ACK_NEEDED, assertNotNull(b.view()).error)

        b.formulaTick().tap.tick(true)
        b.seen()
        if (!b.plainTick().on) b.tickPlain(true)
        b.save()
        val file = assertNotNull(b.taken(), "both ticks: the file")
        assertTrue(file.bytes.decodeToString().contains("calc.example.com"))
        file.notSaved()

        // The formula tick alone, with the plain tick off, hands nothing.
        b.seen()
        if (b.plainTick().on) b.tickPlain(false)
        if (!b.formulaTick().on) {
            b.formulaTick().tap.tick(true)
            b.seen()
        }
        b.save()
        assertNull(b.taken(), "the formula tick does not cover the plain-text warning")
        b.crashes.none()
    }

    @Test
    fun theBackupPageAsksForNoPlainTick() {
        val b = Bed()
        b.open(ExportKind.BACKUP)
        WARNING_WORDS?.let { assertEquals(-1, b.indexOfWords(it), "no plain-text warning on the backup page") }
        TICK_WORDS?.let { words ->
            assertTrue(b.all().filterIsInstance<IphoneRow.Tick>().none { it.label.shown() == words }, "no plain-text tick")
        }
        assertTrue(b.press(SAVE).enabled, "the backup's press waits for no tick")
        b.crashes.none()
    }
}
