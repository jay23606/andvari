package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a person's copy shows once its engine stopped at a jump of the server's change counter: readable, no saves, and
 * a backup file made from it holds what it holds, a save the server took just before the jump included.
 */
class RestoredStopContentTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    @Test
    fun aSaveTakenJustBeforeTheJumpIsInTheStoppedCopyAndInABackupFileMadeAfterTheStop() = runBlocking<Unit> {
        val r = ItemRig()
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, TestHost(r)).also { it.gate = TestOnlyOpenGate }
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        // The next save is taken by the server, and the pull after it is answered with a jumped number.
        val jumped = r.server.rev + 1 + 1_000_000_000L
        r.server.queue.add(r.response(jumped).copy(lastJumpRev = jumped))
        val saved = c.saveLogin(null, login("Taken"), null)
        println("the save whose pull met the jump answered: $saved")
        assertTrue(r.engine.stoppedAtJump)
        assertEquals(setOf("Bank", "Taken"), r.engine.items().mapTo(HashSet()) { it.doc.name }, "the taken version is in the copy")
        assertTrue(r.engine.pendingSyncItemIds().isEmpty(), "nothing waits: it was taken")
        c.refresh()
        val st = c.state
        assertTrue(st.serverStopped, "readable, nothing can be saved")
        assertEquals(VaultSyncState.STOPPED, st.sync)
        assertEquals(setOf("Bank", "Taken"), st.items.mapTo(HashSet()) { it.name })

        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "a backup file is made from the stopped copy")
        val file = c.backupFile("correct horse battery staple", "correct horse battery staple")!!
        val opened = io.silencelen.andvari.core.client.Backup.open(r.crypto, "correct horse battery staple", file.bytes)
        assertEquals(listOf("Bank", "Taken"), opened.payload.items.map { it.doc.name }.sorted(), "and holds the taken save")
    }
}
