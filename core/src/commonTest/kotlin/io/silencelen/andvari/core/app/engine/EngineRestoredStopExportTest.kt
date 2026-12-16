package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The backup screen of a copy stopped at a jump of the server's counter says what is so ([CopyKey.RESTORED_EXPORT_NOTE])
 * in place of the line that the server could not be reached; a copy that is only offline keeps that line.
 */
class EngineRestoredStopExportTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    /** A stopped copy opened over the app interface: the backup screen's note is the stop's, and the file holds the copy. */
    @Test fun theBackupScreenOfAStoppedCopySaysWhatIsSo() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        e.app.answerTheAskForSetup(RestoredStopRig.STRONG)
        val view = assertNotNull(c.state.exporting)
        assertEquals(CopyKey.RESTORED_EXPORT_NOTE.english, view.offlineNote)
        val file = assertNotNull(c.backupFile(passphrase, passphrase))
        val opened = io.silencelen.andvari.core.client.Backup.open(crypto, passphrase, file.bytes)
        assertEquals(listOf("Bank"), opened.payload.items.map { it.doc.name }, "the item saved before the stop is in the file")
    }

    /** The same after the stop's own course. */
    @Test fun theSameAfterTheStopsOwnCourse() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedThroughCourse()
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        assertEquals(CopyKey.RESTORED_EXPORT_NOTE.english, assertNotNull(c.state.exporting).offlineNote)
    }

    /** An offline copy that is not stopped keeps the line that the server could not be reached. */
    @Test fun anOfflineCopyThatIsNotStoppedKeepsTheOfflineLine() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        val note = assertNotNull(assertNotNull(c.state.exporting).offlineNote)
        assertNotEquals(CopyKey.RESTORED_EXPORT_NOTE.english, note)
        assertTrue(note.startsWith(ExportCopy.offline(null).removeSuffix(".")), "the offline line: $note")
    }
}
