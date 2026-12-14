package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.trust.CsvWarnFirstDesktopSeam.GATE_CALL
import io.silencelen.andvari.desktop.trust.CsvWarnFirstDesktopSeam.MAKE_CALL
import io.silencelen.andvari.desktop.trust.CsvWarnFirstDesktopSeam.TICK_KEY_REF
import io.silencelen.andvari.desktop.trust.CsvWarnFirstDesktopSeam.TICK_WORDS
import io.silencelen.andvari.desktop.trust.CsvWarnFirstDesktopSeam.WARNING_KEY_REF
import io.silencelen.andvari.desktop.trust.CsvWarnFirstDesktopSeam.WARNING_WORDS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The computer's CSV export asks for the plain-text warning's tick before anything is saved (spec 07 section 1, spec 06): the
 * warning and its tick are drawn from the shared copy keys above "Choose where to save", unticked each time the screen
 * opens; no Save dialog opens without the tick; a saved file clears it; the encrypted backup asks for no tick.
 */
class CsvWarnFirstDesktopTest {
    private class At(val m: TrustModel, val c: VaultContent)

    private fun unlocked(): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example.com")
        return At(m, assertNotNull(m.content.value))
    }

    private fun At.open(kind: ExportKind): ExportView {
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(kind) })
        return assertNotNull(c.state.exporting)
    }

    /** The export screen as the vault page draws it: while the content holds an export open, and gone once it closes. */
    private fun At.drawn(): RestoreTestKit.Drawn = RestoreTestKit.Drawn {
        val s by c.states.collectAsState()
        s.exporting?.let { ExportPanel(m, c, it) }
    }

    private val mainLabel: String get() = UiText.ph(Placeholder.EXPORT_CHOOSE_PLACE).shown()

    private fun picks(v: ExportView, formulaTick: Boolean, plainTick: Boolean): List<String> {
        val asked = ArrayList<String>()
        CsvWarnFirstDesktopSeam.choosePlace(v, formulaTick, plainTick) { asked += it }
        return asked
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()

    private fun panel(): String {
        val text = src("VaultTransferScreens.kt")
        val start = text.indexOf("internal fun ExportPanel(")
        assertTrue(start >= 0, "control: the export screen is found")
        val end = text.indexOf("\n}\n", start)
        return text.substring(start, if (end < 0) text.length else end)
    }

    // ---- drawn ----

    @Test
    fun theCsvScreenDrawsTheWarningAndAnUntickedTickAboveTheMainAction() {
        val a = unlocked()
        a.open(ExportKind.CSV)
        val d = a.drawn()
        try {
            val lines = d.lines()
            val warning = lines.indexOf(assertNotNull(WARNING_WORDS, "the warning's shared copy key"))
            val tick = lines.indexOf(assertNotNull(TICK_WORDS, "the tick's shared copy key"))
            val main = lines.indexOf(mainLabel)
            assertTrue(main >= 0, "control: the main action is drawn: $lines")
            assertTrue(warning in 0 until main, "the warning stands above the main action: $lines")
            assertTrue(tick in (warning + 1) until main, "then its tick, above the main action: $lines")
            assertEquals(false, d.ticked(TICK_WORDS!!), "a tick, unticked")
        } finally {
            d.close()
        }
    }

    @Test
    fun theTickTakesAPressAndEveryOpeningStartsUnticked() {
        val a = unlocked()
        a.open(ExportKind.CSV)
        val d = a.drawn()
        try {
            val tick = assertNotNull(TICK_WORDS, "the tick's shared copy key")
            assertEquals(false, d.ticked(tick))
            assertTrue(d.press(tick), "the tick takes a press")
            assertEquals(true, d.ticked(tick))
            a.c.closeExport()
            assertFalse(mainLabel in d.lines(), "the screen is gone")
            a.open(ExportKind.CSV)
            assertEquals(false, d.ticked(tick), "opened again: unticked")
        } finally {
            d.close()
        }
    }

    @Test
    fun theBackupScreenDrawsNoPlainTextWarningOrTick() {
        val a = unlocked()
        a.open(ExportKind.BACKUP)
        val d = a.drawn()
        try {
            val lines = d.lines()
            assertTrue(mainLabel in lines, "control: the backup screen is drawn: $lines")
            WARNING_WORDS?.let { assertFalse(it in lines, "no plain-text warning on the backup screen") }
            TICK_WORDS?.let { assertFalse(it in lines, "no plain-text tick on the backup screen") }
        } finally {
            d.close()
        }
    }

    // ---- the main action ----

    @Test
    fun aCsvWithoutThePlainTickOpensNoSaveDialog() {
        val a = unlocked()
        val v = a.open(ExportKind.CSV)
        assertEquals(emptyList(), picks(v, formulaTick = false, plainTick = false), "no Save dialog, so nothing is written")
        assertEquals(emptyList(), picks(v, formulaTick = true, plainTick = false))
    }

    @Test
    fun aCsvWithThePlainTickOpensTheSaveDialogOnce() {
        val a = unlocked()
        val v = a.open(ExportKind.CSV)
        val asked = picks(v, formulaTick = false, plainTick = true)
        assertEquals(1, asked.size, "control: once")
        assertTrue(asked.single().endsWith(".csv"))
    }

    @Test
    fun theBackupAsksForNoPlainTick() {
        val a = unlocked()
        val v = a.open(ExportKind.BACKUP)
        val asked = picks(v, formulaTick = false, plainTick = false)
        assertEquals(1, asked.size)
        assertTrue(asked.single().endsWith(".andvari"))
    }

    @Test
    fun aSavedFileClearsTheTick() {
        assertFalse(CsvWarnFirstDesktopSeam.tickAfter(true, ExportWrite.SAVED), "the next CSV asks again")
        for (r in ExportWrite.values()) assertFalse(CsvWarnFirstDesktopSeam.tickAfter(false, r), "an unticked screen stays unticked: $r")
    }

    // ---- the source ----

    @Test
    fun theSeamReadsTheKeysTheScreenNames() {
        assertFalse(WARNING_KEY_REF.startsWith("PLACEHOLDER") || TICK_KEY_REF.startsWith("PLACEHOLDER"), "the keys are named")
        assertNotEquals(assertNotNull(WARNING_WORDS), assertNotNull(TICK_WORDS))
        val seam = File("src/test/kotlin/io/silencelen/andvari/desktop/trust/CsvWarnFirstDesktopSeam.kt").readText()
        assertTrue("val WARNING_WORDS: String? = $WARNING_KEY_REF" in seam, "the warning's words are the key the screen names")
        assertTrue("val TICK_WORDS: String? = $TICK_KEY_REF" in seam, "the tick's words are the key the screen names")
        assertFalse(seam.contains("// TODAY MIRROR"), "every seam entry calls product code")
        val p = panel()
        assertTrue(WARNING_KEY_REF in p && TICK_KEY_REF in p, "the export screen draws both keys")
    }

    @Test
    fun theMainActionGoesThroughTheGateBeforeTheSaveDialog() {
        val p = panel()
        val gate = p.indexOf(GATE_CALL)
        assertTrue(gate >= 0, "the main action goes through the gate: $GATE_CALL")
        val dialog = p.indexOf("FilePicker.save(")
        assertTrue(dialog > gate, "the Save dialog opens only after the gate")
        assertEquals(1, Regex("""FilePicker\.save\(""").findAll(p).count(), "no other road opens the Save dialog")
    }

    @Test
    fun theCsvIsAskedForWithBothTicksAsTheScreenHoldsThem() {
        val p = panel()
        assertTrue("csvFile(" in MAKE_CALL && MAKE_CALL in p, "the screen's CSV call: $MAKE_CALL")
        assertFalse(Regex("""\btrue\b""").containsMatchIn(MAKE_CALL), "no tick is given as a constant")
        assertFalse("c.csvFile(ack)" in p, "the formula tick alone no longer asks for the CSV")
    }
}
