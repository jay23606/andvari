package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.counterIn
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A save kept to finish, made while an edit of the same item over a flagged row waits, is still the later one after the
 * check before a drain seals that edit again above the item's archived versions (a new envelope under the same change
 * id) and the edit lands: the server ends with the kept save's content and its file, never with its file alone.
 */
class KeptSaveOverARowSealedAgainTest {
    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://example.com"), "", "", false)

    private fun bank(k: Long, name: String = "Bank") = ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw-$name at $k"))

    /** A row of [id] the server holds as another device of the account wrote it, sealed at counter [k]; the row before it is archived. */
    private fun ItemRig.peerWrites(id: String, doc: ItemDoc, k: Long, conflict: Boolean = false): SyncItem {
        val prev = server.itemRows[id]
        prev?.blob?.let { server.versions.getOrPut(id) { ArrayList() }.add(0, ItemVersion(prev.rev, it, prev.formatVersion, server.rev + 1)) }
        val rev = ++server.rev
        val row = SyncItem(id, personal, rev, prev?.createdAt ?: rev, rev, false, conflict, 1, emptyList(), sealWithCounter(crypto, personalKey, personal, id, doc, k.toString()))
        server.itemRows[id] = row
        return row
    }

    @Test
    fun aWaitingEditOverAFlaggedRow_thenAKeptSave_theEditSealedAgainLands_andTheKeptSaveIsStillTheLaterOne() = runBlocking<Unit> {
        val cache = DurableCache()
        val r = ItemRig(cache)
        r.server.echo = true
        val s = Stores()
        var c = EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue))
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        val id = c.state.items.single { it.name == "Bank" }.itemId
        // Another device of the account took it to 5 while this one did not pull; then a late edit of a third won as the
        // flagged row at 2, and its copy is on the server already.
        for (k in 2L..5L) r.peerWrites(id, bank(k), k)
        val flagged = r.peerWrites(id, bank(2), 2, conflict = true)
        r.peerWrites(ConflictCopy.id(r.crypto, id, flagged.rev), bank(5, "Bank (conflict)"), 1)
        // This device takes the flagged row while the versions cannot be read.
        r.server.hold = { route -> r.server.offline = route == "versions" }
        assertEquals(ActionResult.Ok, c.syncQuietly())
        r.server.hold = null

        // Offline, the versions route too: a person's edit of the flagged row is the change that waits, then a save with
        // a new file is kept to finish.
        r.server.offline = true
        assertEquals(ActionResult.Ok, c.saveLogin(id, login("Bank later"), null))
        val waiting = cache.pending().single { it.itemId == id }
        val waitingBlob = assertNotNull(waiting.item).blob
        assertTrue(assertNotNull(counterIn(r.crypto, r.personalKey, r.personal, id, 1, waitingBlob)) <= 5L, "rig: the waiting edit is sealed at or below the archived version at 5")
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("note.txt", "one".encodeToByteArray()))
        val fileId = assertNotNull(c.state.attachmentDraft).added.single().id
        assertNotEquals(ActionResult.Ok, c.saveLogin(id, login("Bank kept"), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
        // The app is closed and opened again: the kept save stays, its editor does not.
        c.close()
        c = EngineVaultContent(r.restarted(), r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue))

        // Back online, the versions read: the waiting edit is sealed again above them under its own change id, and lands.
        r.server.offline = false
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val edit = r.server.pushes.flatten().single { it.mutationId == waiting.mutationId }
        val editBlob = assertNotNull(edit.item).blob
        assertNotEquals(waitingBlob, editBlob, "rig: the waiting edit was sealed again")
        assertEquals(6L, counterIn(r.crypto, r.personalKey, r.personal, id, 1, editBlob), "rig: above the archived version at 5")

        // The kept save is the later one: the server holds its content, with its file.
        val row = r.server.itemRows.getValue(id)
        val doc: ItemDoc = r.codec.open(r.personalKey, row)
        assertEquals("Bank kept", doc.name, "the kept save's content, not its file alone")
        assertEquals("pw-Bank kept", doc.login?.password)
        assertEquals(listOf(fileId), row.attachmentIds, "with its file")
        assertTrue(r.server.attachments.containsKey(fileId), "and the server holds it")
        assertTrue(cache.pending().isEmpty(), "nothing waits")
        assertEquals(0, c.keptSavesWaiting(), "nothing stays kept")
    }
}
