package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.RestoreKind
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A restore from the trash of an item this device keeps deleted (an older version of it was served live again) says
 * how many of its files were left out in the trash's own line, and the state counts the same number for the trash:
 * one line and one number for one restore.
 */
class KeptDeletedRestoreCountsItsLineTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private class Restored(val notice: String?, val count: Int, val kind: RestoreKind?, val engineCount: Int)

    private fun fileOnServer(rig: ItemCounterRig, name: String, size: Int): AttachmentRef {
        val plain = ByteArray(size) { (it * 7 + name.length).toByte() }
        val key = rig.r.crypto.randomBytes(32)
        val id = rig.r.id()
        val enc = Attachments.encrypt(rig.r.crypto, key, plain.copyOf())
        rig.server.attachments[id] = enc.header + enc.ciphertext
        return AttachmentRef(id, name, plain.size.toLong(), Bytes.toB64(key))
    }

    /** An item kept deleted whose kept version names two files its live row does not, [gone] of them no longer held. */
    private fun restoredFromTheTrash(gone: Int): Restored = runBlocking {
        val rig = ItemCounterRig()
        val a = rig.a
        val files = listOf(fileOnServer(rig, "lease.pdf", 1_500), fileOnServer(rig, "keys.txt", 900))
        val x = rig.r.id()
        rig.peerWrites(x, itemAt(3), 3)
        a.syncOk()
        rig.peerWrites(x, itemAt(5).copy(attachments = files), 5)
        a.syncOk()
        rig.peerDeletes(x)
        a.syncOk()
        rig.replay(x, 3)
        a.syncOk()
        assertNull(a.password(x), "rig: the older version served live again stays deleted")
        for (f in files.take(gone)) rig.server.attachments.remove(f.id)
        val c = EngineVaultContent(a.engine, rig.r.crypto, Host(rig.r))
        assertEquals(ActionResult.Ok, c.openTrash())
        assertEquals(ActionResult.Ok, c.restoreFromTrash(x))
        Restored(c.state.notice, c.state.restoreFilesLeftOut, c.state.restoreFilesLeftOutKind, a.engine.keptDeletedFilesLeftOut)
    }

    @Test
    fun aKeptDeletedRestore_thatLeftNoFileOut_saysItWasRestored_andCountsNothing() {
        val r = restoredFromTheTrash(gone = 0)
        assertEquals(ContentCopy.TRASH_RESTORED, r.notice)
        assertEquals(0, r.count)
        assertNull(r.kind)
    }

    @Test
    fun aKeptDeletedRestore_thatLeftFilesOut_countsForTheTrashTheNumberItsLineNames() {
        for (gone in 1..2) {
            val r = restoredFromTheTrash(gone)
            assertEquals(gone, r.engineCount, "rig: $gone left out")
            assertEquals(ContentCopy.trashRestored(gone), r.notice, "$gone: the trash's own line")
            assertEquals(gone, r.count, "$gone: the state counts the number the line names")
            assertEquals(RestoreKind.TRASH, r.kind, "$gone: for the trash")
        }
    }
}
