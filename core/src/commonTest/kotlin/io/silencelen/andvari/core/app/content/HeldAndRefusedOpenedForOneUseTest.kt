package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasswordHistoryEntry
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.VaultDeparture
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The items of a vault this device only holds a copy of, and the changes the server refused that this device keeps, are
 * listed closed like every other item. Showing a held item's password or its earlier passwords opens that one item for
 * that one use, and a backup file opens each refused change it takes: neither list hands out a whole document.
 */
class HeldAndRefusedOpenedForOneUseTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private fun content(r: ItemRig): EngineVaultContent {
        r.server.echo = true
        return EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
    }

    @Test
    fun aHeldVaultsItem_isListedClosed_andOpensForItsPasswordAndHistory() = runBlocking<Unit> {
        val r = ItemRig()
        val id = r.id()
        val doc = r.doc.copy(notes = "note-held", login = LoginData(username = "admin", password = PW_NOW, passwordHistory = listOf(PasswordHistoryEntry(PW_OLD, 1_000L))))
        r.openShared(items = listOf(r.itemRow(id, r.shared, r.sharedKey, doc)))
        val c = content(r)
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, VaultDeparture.DELETED) }
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(r.shared)))
        c.refresh()
        assertTrue(c.state.held.single().readable, "the vault is held and can be read")

        val held = r.engine.heldItems(r.shared)
        assertEquals(listOf(id), held.map { it.itemId }, "the held copy lists its item")
        for (i in held) {
            assertTrue(ItemClosed.isClosed(i.doc), "a held item is listed closed")
            assertTrue(i.doc.login?.password.isNullOrEmpty(), "the list keeps no password")
            assertTrue(i.doc.login?.passwordHistory.orEmpty().isEmpty(), "the list keeps no earlier passwords")
            assertTrue(i.doc.notes.isNullOrEmpty(), "the list keeps no notes")
        }
        assertNotNull(c.itemDetail(id), "the held item's detail is shown")
        assertEquals(PW_NOW, c.revealSecret(id, SecretField.PASSWORD), "its password is shown when asked for")
        assertEquals("note-held", c.revealSecret(id, SecretField.NOTES), "its notes are shown when asked for")
        assertEquals(1, c.passwordHistory(id).size, "its earlier passwords are counted")
        assertEquals(PW_OLD, c.previousPassword(id, 0), "an earlier password is shown when asked for")
    }

    @Test
    fun aRefusedChange_isListedClosed_andTheBackupFileOpensItWhole() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Mail", "me", PW_OLD, listOf("https://example.com"), "", "", false), null))
        val id = c.state.items.single().itemId
        r.server.rejectItems[id] = "item_too_large"
        val renamed = LoginInput("Mail renamed", "me", PW_NOW, listOf("https://example.com"), "note-kept", "", false)
        assertTrue(c.saveLogin(id, renamed, null) is ActionResult.Failed, "the server refuses the change")

        for (list in listOf(r.engine.refusedChanges(), r.engine.keptRefusedChanges())) {
            assertEquals(listOf("Mail renamed"), list.map { it.doc.name }, "this device keeps the change")
            for (i in list) {
                assertTrue(ItemClosed.isClosed(i.doc), "a refused change is listed closed")
                assertTrue(i.doc.login?.password.isNullOrEmpty(), "the list keeps no password")
                assertTrue(i.doc.notes.isNullOrEmpty(), "the list keeps no notes")
            }
        }

        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        val file = assertNotNull(c.backupFile(PHRASE, PHRASE))
        val items = Backup.open(r.crypto, PHRASE, file.bytes).payload.items
        val kept = items.single { it.doc.name == "Mail renamed" }
        assertEquals(PW_NOW, kept.doc.login?.password, "the file holds the change whole")
        assertEquals("note-kept", kept.doc.notes)
        assertTrue(!ItemClosed.isClosed(kept.doc))
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
        const val PW_NOW = "pw-now1"
        const val PW_OLD = "pw-old1"
    }
}
