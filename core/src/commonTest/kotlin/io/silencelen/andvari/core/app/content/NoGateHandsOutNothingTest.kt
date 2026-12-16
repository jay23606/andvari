package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A content whose gate is not set fails closed: every road that hands out a secret's value hands out nothing (a show, a
 * fill, a file, an export's file). The engine sets its ask on every content it builds; a content with no gate can only
 * be a test's. Each case then sets a test's open gate on the same content, to show that the gate alone held the value.
 */
class NoGateHandsOutNothingTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private val passphrase = "correct horse battery staple"

    private fun bank() = LoginInput("Bank", "me", "pw-a1", listOf("https://bank.example.com"), "", "", false)

    @Test
    fun withNoGate_aShowAndAFillHandOutNothing() = runBlocking<Unit> {
        val r = ItemRig()
        val c = EngineVaultContent(r.engine, r.crypto, TestHost(r))
        assertNull(c.gate, "the rig: a content built on its own has no gate")
        assertEquals(ActionResult.Ok, c.saveLogin(null, bank(), null), "the rig: the login is saved")
        val id = c.state.items.single { it.name == "Bank" }.itemId
        assertNotNull(c.itemDetail(id), "the rig: the login opens")
        assertNull(c.revealSecret(id, SecretField.PASSWORD), "a show hands out nothing")
        assertNull(c.fillCredential(id), "a fill hands out nothing")
        c.gate = TestOnlyOpenGate
        assertEquals("pw-a1", c.revealSecret(id, SecretField.PASSWORD), "the rig: the gate alone held the value")
    }

    @Test
    fun withNoGate_aFileIsNotRead() = runBlocking<Unit> {
        val r = ItemRig()
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, TestHost(r))
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("a.bin", ByteArray(16) { 7 }), "the rig: the file is added")
        assertEquals(ActionResult.Ok, c.saveLogin(null, bank(), null), "the rig: the login is saved with its file")
        val id = c.state.items.single { it.name == "Bank" }.itemId
        val file = assertNotNull(c.itemDetail(id)).attachments.single()
        assertNull(c.readAttachment(id, file.id).bytes, "a file is not read")
        c.gate = TestOnlyOpenGate
        assertContentEquals(ByteArray(16) { 7 }, c.readAttachment(id, file.id).bytes, "the rig: the gate alone held the file")
    }

    @Test
    fun withNoGate_anExportHandsOutNoFile() = runBlocking<Unit> {
        val r = ItemRig()
        val c = EngineVaultContent(r.engine, r.crypto, TestHost(r))
        assertEquals(ActionResult.Ok, c.saveLogin(null, bank(), null), "the rig: the login is saved")
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the rig: the export opens")
        assertNull(c.backupFile(passphrase, passphrase), "a backup hands out no file")
        c.closeExport()
        c.gate = TestOnlyOpenGate
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the rig: the export opens again")
        assertNotNull(c.backupFile(passphrase, passphrase), "the rig: the gate alone held the file")
    }
}
