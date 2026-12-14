package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.trust.CsvWarnFirstAndroidSeam.GATE_CALL
import io.silencelen.andvari.app.trust.CsvWarnFirstAndroidSeam.PLAIN_TICK_NAME
import io.silencelen.andvari.app.trust.CsvWarnFirstAndroidSeam.TICK_KEY_REF
import io.silencelen.andvari.app.trust.CsvWarnFirstAndroidSeam.WARNING_KEY_REF
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Android's CSV export asks for the plain-text warning's tick before anything is saved (spec 07 section 1, spec 06): the
 * picker, which makes the new document, opens only after the tick; a pick without it writes nothing; the tick is the
 * dialog's own, drawn from the shared copy keys above the main action, and a saved file clears it; the encrypted
 * backup asks for no tick.
 */
class CsvWarnFirstAndroidTest {
    /** One document of the picker, in memory: every open for writing and every removal recorded. */
    private class MemoryDocument : PickedDocument {
        var bytes = ByteArray(0)
        var gone = false
        val opensForWriting = ArrayList<String>()
        var removals = 0

        override fun holdsBytes(): Boolean? = if (gone) null else bytes.isNotEmpty()

        override fun openForWriting(mode: String): OutputStream? {
            if (gone) return null
            opensForWriting += mode
            if ('t' in mode) bytes = ByteArray(0)
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    bytes += toByteArray()
                }
            }
        }

        override fun openForReading(): InputStream? = if (gone) null else ByteArrayInputStream(bytes.copyOf())

        override fun name(): String? = if (gone) null else "picked.csv"

        override fun removeIfStillEmpty(): Boolean {
            if (gone || bytes.isNotEmpty()) return false
            removals++
            gone = true
            return true
        }

        override fun stillThere(): Boolean? = !gone
    }

    /** The vault open on Android's fake with a login (and one a spreadsheet would run, with [formula]), [kind]'s export open. */
    private fun opened(kind: ExportKind, formula: Boolean = false): Pair<VaultContent, ExportView> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
        val fake = assertNotNull(api.fakeContent)
        fake.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example.com")
        if (formula) fake.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Calc", "=1+1", "pw", "https://calc.example.com")
        val c = assertNotNull(m.content.value)
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(kind) })
        return c to assertNotNull(c.state.exporting)
    }

    /** The names the picker was asked to open with, by [CsvWarnFirstAndroidSeam.choosePlace]. */
    private fun launches(v: ExportView, formulaTick: Boolean, plainTick: Boolean, passphrase: String = "", confirm: String = ""): List<String> {
        val asked = ArrayList<String>()
        CsvWarnFirstAndroidSeam.choosePlace(v, formulaTick, plainTick, passphrase, confirm) { asked += it }
        return asked
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    /** The text of [name]'s body in [text]: from its declaration to the first line that closes a top-level block. */
    private fun body(text: String, name: String): String {
        val start = text.indexOf("fun $name(")
        assertTrue(start >= 0, "control: $name is found")
        val end = text.indexOf("\n}\n", start)
        return text.substring(start, if (end < 0) text.length else end)
    }

    // ---- before the picker ----

    @Test
    fun aCsvWithoutThePlainTickOpensNoPicker() {
        val (_, v) = opened(ExportKind.CSV)
        assertEquals(emptyList(), v.formulaCells, "the bed: nothing for the formula tick")
        assertEquals(emptyList(), launches(v, formulaTick = false, plainTick = false), "no picker, so no document is made")
        assertEquals(emptyList(), launches(v, formulaTick = true, plainTick = false))
        val (_, cells) = opened(ExportKind.CSV, formula = true)
        assertEquals(emptyList(), launches(cells, formulaTick = true, plainTick = false), "the formula tick does not stand in for it")
    }

    @Test
    fun aCsvWithThePlainTickOpensThePickerOnce() {
        val (_, v) = opened(ExportKind.CSV)
        val asked = launches(v, formulaTick = false, plainTick = true)
        assertEquals(1, asked.size, "control: the picker opens once")
        assertTrue(asked.single().endsWith(".csv"))
        val (_, cells) = opened(ExportKind.CSV, formula = true)
        assertEquals(1, launches(cells, formulaTick = true, plainTick = true).size, "control: both ticks")
    }

    @Test
    fun thePlainTickDoesNotStandInForTheFormulaTick() {
        val (_, cells) = opened(ExportKind.CSV, formula = true)
        assertEquals(emptyList(), launches(cells, formulaTick = false, plainTick = true))
    }

    @Test
    fun theBackupAsksForNoPlainTick() {
        val (_, v) = opened(ExportKind.BACKUP)
        val asked = launches(v, formulaTick = false, plainTick = false, passphrase = FakeScenes.PASSWORD, confirm = FakeScenes.PASSWORD)
        assertEquals(1, asked.size, "the backup's picker opens with no tick")
        assertTrue(asked.single().endsWith(".andvari"))
    }

    // ---- after a pick ----

    @Test
    fun aPickWithoutThePlainTickWritesNothing() = runBlocking<Unit> {
        val (c, _) = opened(ExportKind.CSV)
        val doc = MemoryDocument()
        val end = CsvWarnFirstAndroidSeam.afterPick(c, ExportKind.CSV, formulaTick = true, plainTick = false, doc = doc)
        assertNotEquals(ExportEnd.SAVED, end)
        assertEquals(emptyList(), doc.opensForWriting, "the picked document is never opened for writing")
        assertEquals(0, doc.bytes.size, "it holds no byte")
        assertNull(assertNotNull(c.state.exporting).done, "nothing is said to be saved")
        assertNotNull(assertNotNull(c.state.exporting).error, "the dialog says why")
    }

    @Test
    fun anHonestPickAfterTheTickWritesTheCsvOnce() = runBlocking<Unit> {
        val (c, _) = opened(ExportKind.CSV)
        val doc = MemoryDocument()
        val end = CsvWarnFirstAndroidSeam.afterPick(c, ExportKind.CSV, formulaTick = false, plainTick = true, doc = doc)
        assertEquals(ExportEnd.SAVED, end)
        assertEquals(1, doc.opensForWriting.size, "opened for writing once")
        assertTrue(doc.bytes.decodeToString().contains("bank.example.com"), "the CSV is written")
        assertEquals(0, doc.removals)
        assertNotNull(assertNotNull(c.state.exporting).done, "the saved line")
    }

    @Test
    fun aSavedFileClearsTheTick() {
        assertFalse(CsvWarnFirstAndroidSeam.tickAfter(true, ExportEnd.SAVED), "the next CSV asks again")
        for (end in ExportEnd.values()) assertFalse(CsvWarnFirstAndroidSeam.tickAfter(false, end), "an unticked dialog stays unticked: $end")
    }

    // ---- the dialog ----

    @Test
    fun theSeamReadsTheKeysTheDialogNames() {
        assertFalse(WARNING_KEY_REF.startsWith("PLACEHOLDER") || TICK_KEY_REF.startsWith("PLACEHOLDER"), "the keys are named")
        val words = assertNotNull(CsvWarnFirstAndroidSeam.WARNING_WORDS)
        val tick = assertNotNull(CsvWarnFirstAndroidSeam.TICK_WORDS)
        assertNotEquals(words, tick)
        val seam = File("src/test/kotlin/io/silencelen/andvari/app/trust/CsvWarnFirstAndroidSeam.kt").readText()
        assertTrue("val WARNING_WORDS: String? = $WARNING_KEY_REF" in seam, "the warning's words are the key the dialog names")
        assertTrue("val TICK_WORDS: String? = $TICK_KEY_REF" in seam, "the tick's words are the key the dialog names")
        assertFalse(seam.contains("// TODAY MIRROR"), "every seam entry calls product code")
    }

    @Test
    fun theDialogDrawsTheWarningThenItsTickFromTheSharedKeys() {
        val text = src("VaultTransferScreens.kt")
        val shown = body(text, "ExportBody")
        val warning = shown.indexOf(WARNING_KEY_REF)
        val tick = shown.indexOf(TICK_KEY_REF)
        assertTrue(warning >= 0, "the dialog's body draws the warning by its key: $WARNING_KEY_REF")
        assertTrue(tick > warning, "then the tick by its key: $TICK_KEY_REF")
        // The body is the dialog's text, which the dialog lays out above its main action.
        assertFalse("confirmButton" in shown, "control: the main action is not inside the body")
    }

    @Test
    fun theMainActionGoesThroughTheGateWithTheDialogsOwnTick() {
        val panel = body(src("VaultTransferScreens.kt"), "ExportPanel")
        assertTrue(Regex("""var\s+${Regex.escape(PLAIN_TICK_NAME)}\s+by\s+remember\(""").containsMatchIn(panel),
            "the tick is the dialog's own state, started unticked each time it opens: $PLAIN_TICK_NAME")
        assertTrue(PLAIN_TICK_NAME in GATE_CALL, "the gate is handed the tick")
        val main = panel.substringAfter("confirmButton", "").substringBefore("dismissButton")
        val gate = main.indexOf(GATE_CALL)
        assertTrue(gate >= 0, "the main action goes through the gate: $GATE_CALL")
        val launch = main.indexOf("saver.launch(")
        assertTrue(launch > gate, "the picker launches only from the gate's answer")
        assertEquals(1, Regex("""saver\.launch\(""").findAll(panel).count(), "no other road opens the picker")
    }
}
