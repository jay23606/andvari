package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What is so, mended by nobody: a backup of a copy stopped at a jump of the server's counter with the files tick set
 * fetches no file from the server and names the files as left out; the same backup of a copy that is not stopped fetches
 * the file.
 */
class RestoredStopExportFilesTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private val passphrase = "correct horse battery staple"

    @Test
    fun aBackupOfAStoppedCopyWithTheFilesTickFetchesNoFileAndNamesItLeftOut() = runBlocking<Unit> {
        val r = ItemRig()
        r.server.echo = true
        val routes = ArrayList<String>()
        r.server.hold = { routes += it }
        val c = EngineVaultContent(r.engine, r.crypto, TestHost(r)).also { it.gate = TestOnlyOpenGate }
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("a.bin", ByteArray(16) { 7 }))
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Doc", "me", "pw", listOf("https://example.com"), "", "", false), null))

        // Not stopped: the backup with the files tick fetches the file.
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        c.setExportAttachments(true)
        routes.clear()
        assertNotNull(c.backupFile(passphrase, passphrase))
        assertTrue("download" in routes, "the file is fetched: $routes")
        c.exportSaved("f.andvari", "here")
        val whole = assertNotNull(assertNotNull(c.state.exporting).done)
        assertTrue(ExportCopy.filesSkipped(listOf("a.bin")) !in whole, whole)
        c.closeExport()

        // The pull answered far above the cursor: the copy stops.
        r.server.queue.add(r.response(r.server.rev + 1 + 1_000_000_000L).let { it.copy(lastJumpRev = it.rev) })
        c.refresh()
        assertTrue(r.engine.stoppedAtJump)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        c.setExportAttachments(true)
        routes.clear()
        assertNotNull(c.backupFile(passphrase, passphrase))
        assertTrue("download" !in routes, "no file is asked of the stopped server: $routes")
        c.exportSaved("f.andvari", "here")
        val done = assertNotNull(assertNotNull(c.state.exporting).done)
        assertTrue(ExportCopy.filesSkipped(listOf("a.bin")) in done, done)
    }
}
