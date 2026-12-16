package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a backup's done line says it left out, and what the file holds, over the real item engine and a fake server: the
 * items of the chosen vaults this device cannot open are counted on the done line (they are in no backup this device
 * makes), and a change of the person's that the server refused for good, which this device keeps, is in the file.
 */
class BackupLeftOutLinesTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private fun content(r: ItemRig): EngineVaultContent {
        r.server.echo = true
        return EngineVaultContent(r.engine, r.crypto, TestHost(r)).also { it.gate = TestOnlyOpenGate }
    }

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    /** [count] items of the personal vault sealed in a format newer than this device reads, served in one pull. */
    private suspend fun newerItems(r: ItemRig, c: EngineVaultContent, count: Int) {
        if (count == 0) return
        val rows = (1..count).map { n ->
            r.itemRow(r.id(), r.personal, r.personalKey, r.doc.copy(name = "Newer $n"), rev = 6L + n)
                .copy(formatVersion = ItemCodec.ITEM_FORMAT_VERSION + 1)
        }
        rows.forEach { r.server.itemRows[it.itemId] = it }
        r.server.queue.add(r.response(6L + count, items = rows))
        assertEquals(ActionResult.Ok, c.refresh())
    }

    /** A backup made and saved: the done line, the file's items' names, and the line on what the file holds. */
    private suspend fun backUp(r: ItemRig, c: EngineVaultContent): Triple<String, List<String>, String> {
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        val file = c.backupFile(PHRASE, PHRASE)!!
        val names = Backup.open(r.crypto, PHRASE, file.bytes).payload.items.map { it.doc.name }.sorted()
        c.exportSaved(file.fileName, "Downloads")
        return Triple(c.state.exporting!!.done!!, names, ContentCopy.backupSaved(file.fileName, "Downloads", names.size, 1, 0))
    }

    private fun unopenedCase(count: Int, line: String?) = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        newerItems(r, c, count)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Mail"), null))
        assertEquals(listOf("Mail"), c.state.items.map { it.name }, "only the item this device opens is listed")
        val (done, names, holds) = backUp(r, c)
        assertEquals(listOf("Mail"), names)
        assertEquals(if (line == null) holds else "$holds $line", done)
    }

    @Test
    fun oneItemThisDeviceCannotOpen_isNamedOnTheDoneLine() =
        unopenedCase(1, "Not in the backup: 1 item that this device can't open.")

    @Test
    fun twoItemsThisDeviceCannotOpen_areCountedOnTheDoneLine() =
        unopenedCase(2, "Not in the backup: 2 items that this device can't open.")

    @Test
    fun everyItemOpens_theDoneLineSaysNothingMore() = unopenedCase(0, null)

    /**
     * A change the server refused for good, kept on this device and shown nowhere else, is in the backup as the person
     * made it: before, a backup of a copy not stopped held the server's older version only. The count the screen and the
     * done line give is what the file holds.
     */
    @Test
    fun aKeptRefusedChange_isInTheBackupFile() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Mail"), null))
        val id = c.state.items.single().itemId
        r.server.rejectItems[id] = "item_too_large"
        assertTrue(c.saveLogin(id, login("Mail renamed"), null) is ActionResult.Failed, "the server refuses the change")
        assertEquals(listOf("Mail renamed"), r.engine.refusedChanges().map { it.doc.name }, "this device keeps it")
        assertEquals(listOf("Mail"), c.state.items.map { it.name }, "the list shows the server's version")
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        assertEquals(1, c.state.exporting!!.count)
        val (done, names, holds) = backUp(r, c)
        assertEquals(listOf("Mail renamed"), names, "the file holds the kept change")
        assertEquals(holds, done, "the done line counts the one item the file holds")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
    }
}
