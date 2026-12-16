package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An item's earlier versions and the trash are read as closed forms: what the open history and the open trash hold
 * between two uses has no password in it. A version's password is opened from the version as served when the person
 * asks for it, and a restore opens the whole version or the whole deleted item for that one write.
 */
class HistoryAndTrashClosedTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun content(r: ItemRig): EngineVaultContent = runBlocking {
        r.server.echo = true
        EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }.also { it.syncQuietly() }
    }

    private fun assertHeldClosed(c: EngineVaultContent, vararg values: String) {
        for (d in c.heldHistoryAndTrashDocs) {
            assertTrue(ItemClosed.isClosed(d), "${d.name} is held closed")
            val text = d.toString()
            for (v in values) assertFalse(v in text, "nothing held keeps $v: $text")
        }
    }

    @Test
    fun theHistoryHoldsNoPassword_oneOpensWhenAskedFor_andARestoreWritesItWhole() = runBlocking<Unit> {
        val r = ItemRig(keepClosed = true)
        val c = content(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Site", "me", "pw-v1", listOf("https://site.test"), "", "", false), null))
        val id = c.state.items.single().itemId
        r.now += 60_000L
        assertEquals(ActionResult.Ok, c.saveLogin(id, LoginInput("Site", "me", "pw-v2", listOf("https://site.test"), "", "", false), r.personal))

        assertEquals(ActionResult.Ok, c.openItemHistory(id))
        val v = assertNotNull(c.state.history).versions.single()
        assertTrue(v.hasPassword, "the version says it has a password")
        assertEquals("me", v.detail)
        assertTrue(c.heldHistoryAndTrashDocs.isNotEmpty(), "the open history holds its versions")
        assertHeldClosed(c, "pw-v1", "pw-v2")

        assertEquals("pw-v1", c.historyPassword(id, v.rev), "the version's password opens when asked for")
        assertHeldClosed(c, "pw-v1", "pw-v2")
        assertEquals(ActionResult.Ok, c.restoreItemVersion(id, v.rev))
        assertEquals("pw-v1", c.revealSecret(id, SecretField.PASSWORD), "the restore wrote the version whole")
        assertHeldClosed(c, "pw-v1", "pw-v2")

        c.close()
        assertTrue(c.heldHistoryAndTrashDocs.isEmpty(), "a lock drops the history")
    }

    @Test
    fun theTrashHoldsNoPassword_andARestoreWritesTheItemWhole() = runBlocking<Unit> {
        val r = ItemRig(keepClosed = true)
        val c = content(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Binned", "me", "pw-bin1", listOf("https://bin.test"), "", "", false), null))
        val id = c.state.items.single().itemId
        assertEquals(ActionResult.Ok, c.deleteItem(id))

        assertEquals(ActionResult.Ok, c.openTrash())
        val row = assertNotNull(c.state.trash).single()
        assertEquals("Binned", row.name)
        assertEquals("me", row.detail)
        assertTrue(row.canRestore, "the row can be restored")
        assertTrue(c.heldHistoryAndTrashDocs.isNotEmpty(), "the open trash holds its rows")
        assertHeldClosed(c, "pw-bin1")

        assertEquals(ActionResult.Ok, c.restoreFromTrash(id))
        assertEquals("pw-bin1", c.revealSecret(id, SecretField.PASSWORD), "the restore wrote the item whole")
        assertHeldClosed(c, "pw-bin1")
        for (i in r.cache.allItems()) assertTrue(ItemClosed.isClosed(i.doc), "cache row ${i.doc.name} is closed")
    }
}
