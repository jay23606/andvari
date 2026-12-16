package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.ok
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shared backup writer over items a co-member of a shared vault wrote with a modified client. The server sees only
 * the list of file ids sent beside an item (`attachmentIds`), which binds each file to one item of one vault; it never
 * sees the document. So a document can name one file twice while its row lists it once, and a document in one shared
 * vault can name a file of another shared vault while its row lists nothing.
 *
 * Whatever such documents say, the writer never makes a file the restore refuses: it writes each (item, file) once, writes
 * a file only under an item the server binds it to (a file of another vault is never fetched for this item and is named
 * as left out), and the file it hands over opens for a restore (the restore's own check, not only the container's).
 *
 * Bed: [ItemRig] (the real item engine over the scripted server) under [EngineVaultContent], as the export tests use it.
 * The vault "Alpha" sorts before "Family" on purpose: a plan that gives a file to the first item naming it gets it wrong.
 */
class BackupDupRefsWriterTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private val alpha = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    private val alphaKey = ByteArray(32) { 13 }

    /** [bytes] sealed under a key of their own and held by the server under a fresh id: the reference a document holds. */
    private fun stored(r: ItemRig, name: String, bytes: ByteArray): AttachmentRef {
        val key = r.crypto.randomBytes(32)
        val enc = Attachments.encrypt(r.crypto, key, bytes)
        val id = r.id()
        r.server.attachments[id] = enc.header + enc.ciphertext
        return AttachmentRef(id, name, bytes.size.toLong(), Bytes.toB64(key))
    }

    /** The second shared vault "Alpha", writable here, with [rows] delivered. */
    private fun openAlpha(r: ItemRig, rows: List<io.silencelen.andvari.core.model.wire.SyncItem>) {
        r.keys.put(alpha, alphaKey, "writer")
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(r.vaultRow(alpha, alphaKey, "shared", "Alpha")), grants = listOf(r.grantRow(alpha, "writer")), items = rows))
        runBlocking { r.engine.sync().ok() }
    }

    /** Counts the downloads the scripted server is asked for. */
    private class Downloads(r: ItemRig) {
        var count = 0
        init {
            r.server.hold = { route -> if (route == "download") count++ }
        }
    }

    private suspend fun backup(c: EngineVaultContent, exclude: Set<String> = emptySet()): ExportFile {
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        for (v in exclude) c.setExportVault(v, false)
        c.setExportAttachments(true)
        return assertNotNull(c.backupFile(PHRASE, PHRASE), "the backup is made: ${c.state.exporting?.error}")
    }

    private fun payload(r: ItemRig, f: ExportFile): BackupPayload = Backup.open(r.crypto, PHRASE, f.bytes).payload

    /** The item ids whose entries carry the file [fileId], in the file's order. */
    private fun entriesOf(p: BackupPayload, fileId: String): List<String> = p.attachments.filter { it.attachmentId == fileId }.map { it.itemId }

    // ---- one file named twice by one document ----

    @Test
    fun aDocumentNamingOneFileTwice_isWrittenWithTheFileOnce_andTheFileOpensForARestore() = runBlocking<Unit> {
        val r = ItemRig()
        val plan = stored(r, "plan.pdf", PLAN)
        val own = stored(r, "own.txt", OWN)
        val gate = r.id()
        val mine = r.id()
        // The co-member's document names the file twice; the server's row lists it once (it refuses a list naming one file twice).
        val gateRow = r.itemRow(gate, r.shared, r.sharedKey, r.doc.copy(name = "Garden gate", attachments = listOf(plan, plan))).copy(attachmentIds = listOf(plan.id))
        r.openShared(items = listOf(gateRow))
        r.serve(r.itemRow(mine, r.personal, r.personalKey, r.doc.copy(name = "Own", attachments = listOf(own)), rev = 20))
        r.engine.sync().ok()
        val c = EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }

        val file = backup(c)
        val p = payload(r, file)
        assertEquals(listOf(gate), entriesOf(p, plan.id), "one entry for the item and its file")
        assertEquals(listOf(mine), entriesOf(p, own.id), "the person's own file is in the file")
        assertTrue(p.items.any { it.itemId == gate } && p.items.any { it.itemId == mine }, "both items are in the file")
        assertNull(BackupDupRefsTestSeam.restoreRefusal(r.crypto, PHRASE, file.bytes), "the file opens for a restore")
    }

    // ---- a file of another vault ----

    /**
     * "Garden gate" in Family names the file the server holds for it; a co-member in Family and Alpha planted "Alpha copy"
     * in Alpha, naming the same file (its key copied from Family), with no file listed on its row.
     */
    private class Foreign(val r: ItemRig, val c: EngineVaultContent, val plan: AttachmentRef, val gate: String, val copy: String, val downloads: Downloads)

    private fun foreign(): Foreign {
        val r = ItemRig()
        val plan = stored(r, "plan.pdf", PLAN)
        val gate = r.id()
        val copy = r.id()
        r.openShared(items = listOf(r.itemRow(gate, r.shared, r.sharedKey, r.doc.copy(name = "Garden gate", attachments = listOf(plan)))))
        openAlpha(r, listOf(r.itemRow(copy, alpha, alphaKey, r.doc.copy(name = "Alpha copy", attachments = listOf(plan)), rev = 30).copy(attachmentIds = emptyList())))
        val downloads = Downloads(r)
        return Foreign(r, EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }, plan, gate, copy, downloads)
    }

    @Test
    fun aFileOfAnotherVault_isWrittenOnlyUnderItsOwnVaultsItem_andTheOtherReferenceIsNamed() = runBlocking<Unit> {
        val f = foreign()
        val file = backup(f.c)
        val p = payload(f.r, file)
        assertEquals(listOf(f.gate), entriesOf(p, f.plan.id), "the file is written under the item the server binds it to, and only there")
        assertTrue(f.downloads.count <= 1, "the file is fetched once at most: ${f.downloads.count}")
        assertTrue(p.items.any { it.itemId == f.copy }, "the planted item itself is in the file")
        assertNull(BackupDupRefsTestSeam.restoreRefusal(f.r.crypto, PHRASE, file.bytes), "the file opens for a restore")
        val named = BackupDupRefsTestSeam.writerLeftOut(f.c, file, f.r.crypto, PHRASE)
        assertTrue(WriterLeftOut(f.copy, "plan.pdf", WriterLeftOutReason.OTHER_VAULT) in named, "the reference left out is named: $named")
        assertTrue(named.none { it.itemId == f.gate }, "nothing of the owning item is named as left out: $named")
        f.c.exportSaved("b.andvari", "Documents")
        val done = assertNotNull(f.c.state.exporting?.done)
        assertTrue("plan.pdf" in done, "the person is told the file's name: $done")
    }

    @Test
    fun aFileOfAVaultNotChosen_isNeverFetched_andTheReferenceIsNamed() = runBlocking<Unit> {
        val f = foreign()
        // The person backs up the personal vault and Alpha: Family, which the file belongs to, is not chosen.
        val file = backup(f.c, exclude = setOf(f.r.shared))
        val p = payload(f.r, file)
        assertEquals(0, f.downloads.count, "nothing of another vault is fetched")
        assertEquals(emptyList(), entriesOf(p, f.plan.id), "the file is in no section of this backup")
        assertTrue(p.items.any { it.itemId == f.copy }, "the planted item itself is in the file")
        assertTrue(p.items.none { it.itemId == f.gate }, "nothing of the vault not chosen is in the file")
        assertNull(BackupDupRefsTestSeam.restoreRefusal(f.r.crypto, PHRASE, file.bytes), "the file opens for a restore")
        val named = BackupDupRefsTestSeam.writerLeftOut(f.c, file, f.r.crypto, PHRASE)
        assertTrue(WriterLeftOut(f.copy, "plan.pdf", WriterLeftOutReason.OTHER_VAULT) in named, "the reference left out is named: $named")
    }

    // ---- control: what an honest pair of items makes stays as it is ----

    @Test
    fun control_anItemAndItsConflictCopyInOneVault_eachCarryTheFile() = runBlocking<Unit> {
        val r = ItemRig()
        val plan = stored(r, "plan.pdf", PLAN)
        val a = r.id()
        val b = r.id()
        r.openShared(
            items = listOf(
                r.itemRow(a, r.shared, r.sharedKey, r.doc.copy(name = "Bank", attachments = listOf(plan))),
                r.itemRow(b, r.shared, r.sharedKey, r.doc.copy(name = "Bank (conflict copy)", attachments = listOf(plan)), rev = 7),
            ),
        )
        val c = EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
        val file = backup(c)
        assertEquals(setOf(a, b), entriesOf(payload(r, file), plan.id).toSet(), "one entry per item")
        assertNull(BackupDupRefsTestSeam.restoreRefusal(r.crypto, PHRASE, file.bytes))
        assertEquals(emptyList(), BackupDupRefsTestSeam.writerLeftOut(c, file, r.crypto, PHRASE), "nothing is left out")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
        val PLAN = "the gate's plan, page 1".encodeToByteArray()
        val OWN = "my own file".encodeToByteArray()
    }
}
